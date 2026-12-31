package com.fluxalas.mobilecamtoobs.network

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.fluxalas.mobilecamtoobs.MainActivity
import com.fluxalas.mobilecamtoobs.R
import com.fluxalas.mobilecamtoobs.audio.AudioStreamer
import com.fluxalas.mobilecamtoobs.camera.CameraController
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol

/**
 * Foreground service keeping camera, encoder, TCP server, LAN beacon, wake lock,
 * and Wi-Fi lock alive for uninterrupted 90+ minute sessions.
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
            lastError: String?
        )
        fun onConfigUpdated(cfg: StreamProtocol.CameraConfig)
    }

    private val binder = LocalBinder()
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

    private var clientInfo: String = ""
    private var lastFps: Double = 0.0
    private var lastBitrateKbps: Int = 0
    private var lastError: String? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        cameraController = CameraController(
            context = this,
            onEncodedFrame = { type, flags, ptsUs, data ->
                server?.sendMedia(type, flags, ptsUs, data)
            },
            onError = { err ->
                lastError = err
                emitStatus()
            }
        )
        cameraController.startThread()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServer()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    fun getBatteryInfo(): Pair<Int, Double> {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        return pct to (tempTenths / 10.0)
    }

    fun startServer(port: Int, initialConfig: StreamProtocol.CameraConfig) {
        if (isServerRunning) return
        listenPort = port
        lastError = null
        isServerRunning = true

        // Promote to foreground service with only currently granted types (Android 14 safe)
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

        acquireLocks()

        cameraController.startCamera(initialConfig, streaming = true)
        updateAudioState(initialConfig)

        discovery = LanDiscovery(port).also { it.start() }
        server = StreamServer(
            port = port,
            getCurrentConfig = { cameraController.currentConfig },
            getCameras = { cameraController.listCameraLabels() },
            getBatteryInfo = { getBatteryInfo() },
            onClientConnected = { remote ->
                clientInfo = remote
                updateNotification("Streaming live to OBS Studio")
                cameraController.requestKeyFrame()
                emitStatus()
            },
            onClientDisconnected = {
                clientInfo = ""
                lastFps = 0.0
                lastBitrateKbps = 0
                updateNotification("Waiting for OBS Studio on port $port...")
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
            onStats = { fps, kbps ->
                lastFps = fps
                lastBitrateKbps = kbps
                emitStatus()
            }
        ).also { it.start() }

        emitStatus()
    }

    fun stopServer() {
        if (!isServerRunning) return
        isServerRunning = false
        clientInfo = ""
        lastFps = 0.0
        lastBitrateKbps = 0

        server?.stop()
        server = null

        discovery?.stop()
        discovery = null

        audioStreamer?.stop()
        audioStreamer = null

        cameraController.setStreaming(false)
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        emitStatus()
    }

    fun applyConfigFromUi(cfg: StreamProtocol.CameraConfig) {
        cameraController.updateConfig(cfg)
        if (isServerRunning) {
            updateAudioState(cfg)
        }
    }

    private fun updateAudioState(cfg: StreamProtocol.CameraConfig) {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (cfg.audio && hasMic && isServerRunning) {
            if (audioStreamer == null) {
                audioStreamer = AudioStreamer(
                    sampleRate = cfg.audioRate,
                    channels = cfg.audioChannels
                ) { flags, ptsUs, data ->
                    server?.sendMedia(StreamProtocol.PKT_AUDIO_PCM16, flags, ptsUs, data)
                }.also { it.start() }
            }
        } else {
            audioStreamer?.stop()
            audioStreamer = null
        }
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MobileCamToOBS::StreamLock")
                .apply { acquire(4 * 60 * 60 * 1000L) }
        } catch (_: Exception) {
        }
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

    private fun releaseLocks() {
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
        statusListener?.onStatusChanged(
            serverRunning = isServerRunning,
            clientConnected = server?.isClientConnected == true,
            clientInfo = clientInfo,
            fps = lastFps,
            bitrateKbps = lastBitrateKbps,
            batteryPct = bat,
            tempC = temp,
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
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        stopServer()
        cameraController.stopThread()
        super.onDestroy()
    }
}
