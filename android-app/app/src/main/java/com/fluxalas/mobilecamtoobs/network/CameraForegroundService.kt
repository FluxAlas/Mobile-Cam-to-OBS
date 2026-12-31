package com.fluxalas.mobilecamtoobs.network

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.util.Size
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.fluxalas.mobilecamtoobs.MainActivity
import com.fluxalas.mobilecamtoobs.R
import com.fluxalas.mobilecamtoobs.audio.AudioStreamer
import com.fluxalas.mobilecamtoobs.camera.CameraController
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol

/**
 * Power-optimized, thread-safe ForegroundService:
 * - Client-gated encoding & audio (idle server burns ~0 encoder/camera power)
 * - USB-aware Wi-Fi low-latency lock (skipped over ADB loopback 127.0.0.1)
 * - Pauses UDP discovery beacons while a client is connected
 * - Event-driven BatteryManager receiver + ThermalStatusListener governor
 * - Non-blocking shutdown worker for UI responsiveness
 */
class CameraForegroundService : Service() {
    companion object {
        const val ACTION_STOP = "com.fluxalas.mobilecamtoobs.ACTION_STOP"
        private const val CHANNEL_ID = "mcam_streaming"
        private const val NOTIF_ID = 1047
    }

    inner class LocalBinder : Binder() {
        val service: CameraForegroundService
            get() = this@CameraForegroundService
    }

    interface StatusListener {
        fun onStatusChanged(
            serverRunning: Boolean,
            clientConnected: Boolean,
            clientInfo: String,
            fps: Double,
            bitrateKbps: Int,
            batteryPct: Int,
            tempC: Double,
            thermalTier: PowerPolicy.ThermalTier,
            lastError: String?
        )
        fun onConfigUpdated(cfg: StreamProtocol.CameraConfig)
        fun onCameraMetricsChanged(
            previewSize: Size,
            streamSize: Size,
            sensorOrientation: Int,
            isFrontCamera: Boolean
        )
        fun onAudioLevel(level: Float)
        fun onThermalBlackoutRequested()
    }

    private val binder = LocalBinder()
    private val stateLock = Any()

    @Volatile
    var statusListener: StatusListener? = null

    lateinit var cameraController: CameraController
        private set

    private var server: StreamServer? = null
    private var discovery: LanDiscovery? = null
    private var audioStreamer: AudioStreamer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    var isServerRunning: Boolean = false
        private set

    @Volatile
    var listenPort: Int = StreamProtocol.DEFAULT_PORT
        private set

    @Volatile
    private var cachedBatteryPct: Int = -1

    @Volatile
    private var cachedTempC: Double = 0.0

    @Volatile
    private var androidThermalStatus: Int = 0

    @Volatile
    private var thermalTier: PowerPolicy.ThermalTier = PowerPolicy.ThermalTier.NONE

    @Volatile
    private var vuMeterEnabled: Boolean = true

    private var thermalListener: Any? = null
    private var batteryReceiverRegistered = false
    @Volatile
    private var isDestroyed = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || isDestroyed) return
            try {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                cachedBatteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
                val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                cachedTempC = tempTenths / 10.0
                evaluateThermalPolicy(forceBlackoutCheck = false)
            } catch (e: Exception) {
                Log.w("MCamService", "Battery update error: ${e.message}")
            }
        }
    }

    @Volatile private var clientInfo: String = ""
    @Volatile private var lastFps: Double = 0.0
    @Volatile private var lastBitrateKbps: Int = 0
    @Volatile private var lastError: String? = null
    @Volatile private var lastCongestionKfMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        isDestroyed = false
        createNotificationChannel()

        cameraController = CameraController(
            context = this,
            onEncodedFrame = { type, flags, ptsUs, data ->
                synchronized(stateLock) { server }?.sendMedia(type, flags, ptsUs, data)
            },
            onCameraMetricsChanged = { pSize, sSize, sensorOri, isFront ->
                statusListener?.onCameraMetricsChanged(pSize, sSize, sensorOri, isFront)
            },
            onError = { err ->
                lastError = err
                emitStatus()
            }
        )
        cameraController.startThread()
        registerBatteryAndThermal()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServer()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    fun setVuMeterEnabled(enabled: Boolean) {
        vuMeterEnabled = enabled
        synchronized(stateLock) {
            audioStreamer?.meteringEnabled = enabled
        }
    }

    fun currentThermalTier(): PowerPolicy.ThermalTier = thermalTier

    fun upgradeMicFgsTypeIfNeeded() {
        if (!isServerRunning || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasCam || !hasMic) return
        try {
            val notif = buildNotification("Streaming live to OBS Studio")
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
            updateAudioState(cameraController.currentConfig)
        } catch (e: Exception) {
            Log.w("MCamService", "FGS mic upgrade skipped: ${e.message}")
        }
    }

    private fun registerBatteryAndThermal() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                androidThermalStatus = pm.currentThermalStatus
            } catch (e: Exception) {
                Log.w("MCamService", "Failed reading initial thermal status: ${e.message}")
            }
        }
        if (!batteryReceiverRegistered) {
            try {
                val sticky = ContextCompat.registerReceiver(
                    this,
                    batteryReceiver,
                    IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                batteryReceiverRegistered = true
                sticky?.let { batteryReceiver.onReceive(this, it) }
            } catch (e: Exception) {
                Log.w("MCamService", "Battery receiver registration failed: ${e.message}")
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                val listener = PowerManager.OnThermalStatusChangedListener { status ->
                    if (isDestroyed) return@OnThermalStatusChangedListener
                    try {
                        androidThermalStatus = status
                        evaluateThermalPolicy(forceBlackoutCheck = false)
                    } catch (e: Exception) {
                        Log.w("MCamService", "Thermal callback error: ${e.message}")
                    }
                }
                pm.addThermalStatusListener(ContextCompat.getMainExecutor(this), listener)
                thermalListener = listener
            } catch (e: Exception) {
                Log.w("MCamService", "Thermal listener registration failed: ${e.message}")
            }
        }
    }

    private fun unregisterBatteryAndThermal() {
        if (batteryReceiverRegistered) {
            try {
                unregisterReceiver(batteryReceiver)
            } catch (_: Exception) {
            }
            batteryReceiverRegistered = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (thermalListener as? PowerManager.OnThermalStatusChangedListener)?.let { l ->
                try {
                    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                    pm.removeThermalStatusListener(l)
                } catch (_: Exception) {
                }
            }
            thermalListener = null
        }
    }

    private fun evaluateThermalPolicy(forceBlackoutCheck: Boolean) {
        if (isDestroyed || !::cameraController.isInitialized) return
        val decision: PowerPolicy.ThermalDecision
        val changed: Boolean
        val connected: Boolean
        synchronized(stateLock) {
            decision = PowerPolicy.computeThermalState(cachedTempC, androidThermalStatus, thermalTier)
            changed = decision.tier != thermalTier
            thermalTier = decision.tier
            connected = server?.isClientConnected == true
        }
        if (changed) {
            cameraController.setThermalLimits(decision.bitrateFactor, decision.maxFps)
        }
        if ((changed || forceBlackoutCheck) && decision.forceBlackout && connected) {
            statusListener?.onThermalBlackoutRequested()
        }
        if (changed) {
            emitStatus()
        }
    }

    fun getBatteryInfo(): Pair<Int, Double> = cachedBatteryPct to cachedTempC

    fun startServer(port: Int, initialConfig: StreamProtocol.CameraConfig) {
        synchronized(stateLock) {
            if (isServerRunning) return
            val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            if (!hasCam) {
                lastError = "Camera permission missing"
                stopSelf()
                emitStatus()
                return
            }
            listenPort = port
            lastError = null
            isServerRunning = true
        }

        try {
            val notif = buildNotification("Waiting for OBS Studio on port $port...")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                val hasMic = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMic) {
                    fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                startForeground(NOTIF_ID, notif, fgsType)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (e: Exception) {
            Log.e("MCamService", "startForeground failed: ${e.message}", e)
            synchronized(stateLock) {
                isServerRunning = false
                lastError = "Unable to start foreground service: ${e.message}"
            }
            // Prevent ForegroundServiceDidNotStartInTimeException
            stopSelf()
            emitStatus()
            return
        }

        cameraController.updateConfig(initialConfig)

        val newDiscovery = LanDiscovery(port)
        val newServer = StreamServer(
            port = port,
            getCurrentConfig = { cameraController.currentConfig },
            getCameras = { cameraController.listCameraLabels() },
            getBatteryInfo = { getBatteryInfo() },
            onClientConnected = { remote, isLoopback ->
                synchronized(stateLock) {
                    if (!isServerRunning) return@StreamServer
                    clientInfo = remote
                    discovery?.stop()
                    acquireStreamingLocksLocked(isLoopback)
                }
                val shouldEnc = PowerPolicy.shouldEncode(isServerRunning, clientConnected = true, standby = false)
                cameraController.setStreaming(shouldEnc)
                updateAudioState(cameraController.currentConfig)
                updateNotification(if (isLoopback) "Streaming via USB (OBS)" else "Streaming via Wi-Fi (OBS)")
                cameraController.requestKeyFrame()
                evaluateThermalPolicy(forceBlackoutCheck = true)
                emitStatus()
            },
            onClientDisconnected = {
                val restartDisc: Boolean
                synchronized(stateLock) {
                    clientInfo = ""
                    lastFps = 0.0
                    lastBitrateKbps = 0
                    stopAudioLocked()
                    releaseLocksLocked()
                    restartDisc = isServerRunning
                }
                cameraController.setStreaming(false)
                if (restartDisc) {
                    synchronized(stateLock) { discovery }?.start()
                    updateNotification("Waiting for OBS Studio on port $port...")
                }
                emitStatus()
            },
            onControlCommand = { cmd ->
                when (cmd) {
                    is StreamProtocol.ControlCommand.Configure -> {
                        cameraController.updateConfig(cmd.config)
                        updateAudioState(cmd.config)
                        statusListener?.onConfigUpdated(cmd.config)
                    }
                    is StreamProtocol.ControlCommand.Keyframe -> cameraController.requestKeyFrame()
                    is StreamProtocol.ControlCommand.Autofocus -> cameraController.triggerAutoFocus()
                    is StreamProtocol.ControlCommand.Unknown -> {}
                }
            },
            onCongestionDrop = {
                val now = System.currentTimeMillis()
                if (now - lastCongestionKfMs >= 1000L) {
                    lastCongestionKfMs = now
                    cameraController.requestKeyFrame()
                }
            },
            onStats = { fps, kbps ->
                lastFps = fps
                lastBitrateKbps = kbps
                emitStatus()
            }
        )

        synchronized(stateLock) {
            if (!isServerRunning) return
            discovery = newDiscovery
            server = newServer
        }
        newDiscovery.start()
        newServer.start()
        emitStatus()
    }

    fun stopServer() {
        val oldServer: StreamServer?
        val oldDiscovery: LanDiscovery?
        val oldAudio: AudioStreamer?
        synchronized(stateLock) {
            if (!isServerRunning) return
            isServerRunning = false
            clientInfo = ""
            lastFps = 0.0
            lastBitrateKbps = 0
            oldServer = server
            oldDiscovery = discovery
            oldAudio = audioStreamer
            server = null
            discovery = null
            audioStreamer = null
            releaseLocksLocked()
        }

        cameraController.setStreaming(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        emitStatus()

        // Join socket/audio threads off the main thread to avoid UI freezes/ANR
        Thread({
            try { oldServer?.stop() } catch (_: Exception) {}
            try { oldDiscovery?.stop() } catch (_: Exception) {}
            try { oldAudio?.stop() } catch (_: Exception) {}
        }, "mcam-shutdown").start()
    }

    fun applyConfigFromUi(cfg: StreamProtocol.CameraConfig) {
        cameraController.updateConfig(cfg)
        if (isServerRunning) {
            updateAudioState(cfg)
        }
    }

    private fun stopAudioLocked() {
        val old = audioStreamer
        audioStreamer = null
        old?.stop()
        statusListener?.onAudioLevel(0f)
    }

    private fun updateAudioState(cfg: StreamProtocol.CameraConfig) {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        synchronized<Unit>(stateLock) {
            val active = isServerRunning && server?.isClientConnected == true
            if (cfg.audio && hasMic && active) {
                if (audioStreamer == null) {
                    audioStreamer = AudioStreamer(
                        sampleRate = cfg.audioRate,
                        channels = cfg.audioChannels,
                        onPeakLevel = { level -> statusListener?.onAudioLevel(level) }
                    ) { flags, ptsUs, data ->
                        synchronized(stateLock) { server }?.sendMedia(StreamProtocol.PKT_AUDIO_PCM16, flags, ptsUs, data)
                    }.also {
                        it.meteringEnabled = vuMeterEnabled
                        it.start()
                    }
                }
            } else if (audioStreamer != null) {
                stopAudioLocked()
            } else {
                statusListener?.onAudioLevel(0f)
            }
        }
    }

    private fun acquireStreamingLocksLocked(isLoopback: Boolean) {
        releaseLocksLocked()
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MobileCamToOBS::StreamLock")
                .apply { acquire(4 * 60 * 60 * 1000L) }
        } catch (_: Exception) {
        }
        if (PowerPolicy.needsWifiLowLatencyLock(clientConnected = true, isLoopback = isLoopback)) {
            try {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "MobileCamToOBS::WifiLock")
                    .apply { acquire() }
            } catch (_: Exception) {
            }
        }
    }

    private fun releaseLocksLocked() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wakeLock = null
        try {
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    private fun emitStatus() {
        val (bat, temp) = getBatteryInfo()
        val running: Boolean
        val connected: Boolean
        synchronized(stateLock) {
            running = isServerRunning
            connected = server?.isClientConnected == true
        }
        statusListener?.onStatusChanged(
            serverRunning = running,
            clientConnected = connected,
            clientInfo = clientInfo,
            fps = lastFps,
            bitrateKbps = lastBitrateKbps,
            batteryPct = bat,
            tempC = temp,
            thermalTier = thermalTier,
            lastError = lastError
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Mobile Cam to OBS Streaming",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, CameraForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_camera_notif)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIF_ID, buildNotification(text))
        } catch (e: Exception) {
            Log.w("MCamService", "Notification update failed: ${e.message}")
        }
    }

    override fun onDestroy() {
        isDestroyed = true
        stopServer()
        unregisterBatteryAndThermal()
        if (::cameraController.isInitialized) {
            cameraController.stopThread()
        }
        super.onDestroy()
    }
}
