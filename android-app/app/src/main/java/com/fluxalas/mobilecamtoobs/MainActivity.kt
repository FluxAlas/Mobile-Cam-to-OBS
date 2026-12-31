package com.fluxalas.mobilecamtoobs

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Size
import android.view.Display
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.fluxalas.mobilecamtoobs.camera.PreviewTransform
import com.fluxalas.mobilecamtoobs.network.CameraForegroundService
import com.fluxalas.mobilecamtoobs.network.LanDiscovery
import com.fluxalas.mobilecamtoobs.network.PowerPolicy
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity(), CameraForegroundService.StatusListener {

    private lateinit var previewView: TextureView
    private lateinit var focusRing: View
    private lateinit var statusDot: View
    private lateinit var statusDotDrawable: GradientDrawable
    private lateinit var tvStatus: TextView
    private lateinit var tvEndpoint: TextView
    private lateinit var tvTelemetry: TextView
    private lateinit var btnToggleServer: MaterialButton
    private lateinit var btnTorch: MaterialButton
    private lateinit var btnLockAeAf: MaterialButton
    private lateinit var blackoutOverlay: View

    private var service: CameraForegroundService? = null
    private var bound = false
    @Volatile
    private var config = StreamProtocol.CameraConfig()
    private var listenPort = StreamProtocol.DEFAULT_PORT
    private var keepScreenOn = false
    @Volatile
    private var isBlackout = false
    @Volatile
    private var isClientConnected = false
    @Volatile
    private var cachedLocalIp: String? = null
    private var savedBrightness = -1f

    // Preview geometry state for zero-stretch Matrix transform & tap-to-focus inverse
    private var previewBufferSize = Size(960, 540)
    private var sensorOrientation = 90
    private var isFrontCamera = false
    private var previewMatrix = Matrix()

    private val displayManager by lazy { getSystemService(Context.DISPLAY_SERVICE) as DisplayManager }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                onDisplayRotationChanged()
            }
        }
    }

    private val prefs by lazy { getSharedPreferences("mcam_prefs", Context.MODE_PRIVATE) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.CAMERA] == true && !isBlackout) {
            service?.cameraController?.startCamera(config, streaming = service?.isServerRunning == true && isClientConnected)
        } else if (results[Manifest.permission.CAMERA] != true) {
            Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as CameraForegroundService.LocalBinder).service
            service = svc
            bound = true
            svc.statusListener = this@MainActivity
            svc.cameraController.setDisplayRotation(currentDisplayRotationDeg())
            if (!isBlackout && previewView.isAvailable) {
                svc.cameraController.attachPreview(previewView.surfaceTexture)
            }
            if (!isBlackout && hasCameraPermission() && previewView.isAvailable && !svc.isServerRunning) {
                svc.cameraController.startCamera(config, streaming = false)
            }
            configurePreviewTransform()
            refreshQuickButtons()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service?.statusListener = null
            service = null
            bound = false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        loadPrefs()
        updateKeepScreenOn()
        Thread {
            val ip = LanDiscovery.getLocalIpv4()
            cachedLocalIp = ip
            runOnUiThread { updateEndpointLabel() }
        }.start()

        previewView = findViewById(R.id.previewView)
        focusRing = findViewById(R.id.focusRing)
        statusDot = findViewById(R.id.statusDot)
        statusDotDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
        }
        statusDot.background = statusDotDrawable

        tvStatus = findViewById(R.id.tvStatus)
        tvEndpoint = findViewById(R.id.tvEndpoint)
        tvTelemetry = findViewById(R.id.tvTelemetry)
        btnToggleServer = findViewById(R.id.btnToggleServer)
        btnTorch = findViewById(R.id.btnTorch)
        btnLockAeAf = findViewById(R.id.btnLockAeAf)
        blackoutOverlay = findViewById(R.id.blackoutOverlay)

        updateEndpointLabel()

        previewView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) {
                configurePreviewTransform()
                if (!isBlackout) {
                    service?.cameraController?.attachPreview(surface)
                }
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) {
                configurePreviewTransform()
            }
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                service?.cameraController?.attachPreview(null)
                return true
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }

        previewView.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP && v.width > 0 && v.height > 0) {
                val inv = Matrix()
                if (previewMatrix.invert(inv)) {
                    val pt = floatArrayOf(event.x, event.y)
                    inv.mapPoints(pt)
                    val uNat = pt[0] / v.width.toFloat()
                    val vNat = pt[1] / v.height.toFloat()
                    if (uNat in 0f..1f && vNat in 0f..1f) {
                        showFocusRing(event.x, event.y)
                        service?.cameraController?.triggerAutoFocus(uNat, vNat)
                    }
                }
            }
            true
        }

        val blackoutGesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                setBlackoutMode(false)
                return true
            }
        })
        blackoutOverlay.setOnTouchListener { _, event ->
            blackoutGesture.onTouchEvent(event)
            true
        }

        btnToggleServer.setOnClickListener {
            if (!hasCameraPermission()) {
                requestNeededPermissions()
                return@setOnClickListener
            }
            val svc = service ?: return@setOnClickListener
            if (svc.isServerRunning) {
                svc.stopServer()
            } else {
                cachedLocalIp = LanDiscovery.getLocalIpv4()
                ContextCompat.startForegroundService(
                    this,
                    Intent(this, CameraForegroundService::class.java)
                )
                svc.startServer(listenPort, config)
            }
            updateEndpointLabel()
            refreshQuickButtons()
        }

        findViewById<MaterialButton>(R.id.btnSwitchCam).setOnClickListener {
            val next = if (config.camera == "back") "front" else "back"
            config = config.copy(camera = next, torch = false)
            savePrefs()
            service?.applyConfigFromUi(config)
            refreshQuickButtons()
        }

        btnTorch.setOnClickListener {
            config = config.copy(torch = !config.torch)
            savePrefs()
            service?.applyConfigFromUi(config)
            refreshQuickButtons()
        }

        btnLockAeAf.setOnClickListener {
            val lock = !(config.aeLock || config.afLock)
            config = config.copy(aeLock = lock, afLock = lock)
            savePrefs()
            service?.applyConfigFromUi(config)
            refreshQuickButtons()
        }

        findViewById<MaterialButton>(R.id.btnBlackout).setOnClickListener {
            setBlackoutMode(true)
        }

        findViewById<MaterialButton>(R.id.btnSettings).setOnClickListener {
            showSettingsSheet()
        }

        requestNeededPermissions()
        // Bind only — do NOT promote to a sticky background service until user taps Start Server
        bindService(
            Intent(this, CameraForegroundService::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE
        )
    }

    override fun onStart() {
        super.onStart()
        displayManager.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        onDisplayRotationChanged()
        if (!isBlackout && previewView.isAvailable) {
            service?.cameraController?.attachPreview(previewView.surfaceTexture)
            if (hasCameraPermission() && service?.isServerRunning == false) {
                service?.cameraController?.startCamera(config, streaming = false)
            }
        }
    }

    override fun onStop() {
        displayManager.unregisterDisplayListener(displayListener)
        // Detach preview surface so ISP/GPU stop completely while screen is off or backgrounded
        service?.cameraController?.attachPreview(null)
        if (service?.isServerRunning == false) {
            service?.cameraController?.stopCamera()
        }
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onDisplayRotationChanged()
    }

    override fun onDestroy() {
        if (bound) {
            service?.statusListener = null
            unbindService(serviceConnection)
            bound = false
        }
        super.onDestroy()
    }

    private fun currentDisplayRotationDeg(): Int {
        val rot = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display?.rotation
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay?.rotation
            } ?: displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        } catch (_: Exception) {
            try {
                displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
            } catch (_: Exception) {
                Surface.ROTATION_0
            }
        }
        return when (rot) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    private fun onDisplayRotationChanged() {
        val deg = currentDisplayRotationDeg()
        service?.cameraController?.setDisplayRotation(deg)
        previewView.post { configurePreviewTransform() }
    }

    private fun configurePreviewTransform() {
        if (!previewView.isAvailable) return
        val vw = previewView.width.toFloat()
        val vh = previewView.height.toFloat()
        if (vw <= 0f || vh <= 0f) return
        val m = PreviewTransform.buildMatrix(
            viewW = vw,
            viewH = vh,
            bufW = previewBufferSize.width.toFloat(),
            bufH = previewBufferSize.height.toFloat(),
            sensorOrientation = sensorOrientation,
            displayRotationDeg = currentDisplayRotationDeg(),
            centerCrop = false
        )
        previewMatrix = m
        previewView.setTransform(m)
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestNeededPermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun setBlackoutMode(enable: Boolean) {
        isBlackout = enable
        val lp = window.attributes
        if (enable) {
            savedBrightness = lp.screenBrightness
            lp.screenBrightness = 0.01f
            window.attributes = lp
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            // Detach preview surface so ISP stops generating a second stream & GPU stops compositing
            service?.cameraController?.attachPreview(null)
            previewView.visibility = View.INVISIBLE
            blackoutOverlay.visibility = View.VISIBLE
        } else {
            lp.screenBrightness = savedBrightness
            window.attributes = lp
            updateKeepScreenOn()
            blackoutOverlay.visibility = View.GONE
            previewView.visibility = View.VISIBLE
            if (previewView.isAvailable) {
                service?.cameraController?.attachPreview(previewView.surfaceTexture)
                configurePreviewTransform()
            }
        }
    }

    private fun updateKeepScreenOn() {
        if (keepScreenOn && !isBlackout) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun showFocusRing(x: Float, y: Float) {
        val halfW = (if (focusRing.width > 0) focusRing.width else focusRing.layoutParams.width) / 2f
        val halfH = (if (focusRing.height > 0) focusRing.height else focusRing.layoutParams.height) / 2f
        focusRing.x = x - halfW
        focusRing.y = y - halfH
        focusRing.alpha = 1f
        focusRing.scaleX = 1.25f
        focusRing.scaleY = 1.25f
        focusRing.visibility = View.VISIBLE
        focusRing.animate()
            .scaleX(0.95f)
            .scaleY(0.95f)
            .alpha(0f)
            .setDuration(750)
            .withEndAction { focusRing.visibility = View.GONE }
            .start()
    }

    private fun updateDotColor(color: Int) {
        statusDotDrawable.setColor(color)
    }

    private fun updateEndpointLabel() {
        val ip = cachedLocalIp
        tvEndpoint.text = if (ip != null) "Wi-Fi $ip:$listenPort  |  USB Ready" else "USB Ready  |  Port $listenPort"
    }

    private fun refreshQuickButtons() {
        val running = service?.isServerRunning == true
        btnToggleServer.text = getString(if (running) R.string.stop_server else R.string.start_server)
        btnToggleServer.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (running) R.color.accent_stop else R.color.accent_steel)
        )
        btnTorch.setTextColor(
            ContextCompat.getColor(this, if (config.torch) R.color.accent_wait else R.color.text_primary)
        )
        val locked = config.aeLock || config.afLock
        btnLockAeAf.setTextColor(
            ContextCompat.getColor(this, if (locked) R.color.accent_wait else R.color.text_primary)
        )
        btnLockAeAf.text = if (locked) "AE/AF Locked" else "AE/AF"
        if (!isClientConnected) {
            tvTelemetry.text = "${config.width}×${config.height} | ${config.fps} fps | ${config.codec.uppercase()}"
        }
    }

    override fun onStatusChanged(
        serverRunning: Boolean,
        clientConnected: Boolean,
        clientInfo: String,
        fps: Double,
        bitrateKbps: Int,
        batteryPct: Int,
        tempC: Double,
        thermalTier: PowerPolicy.ThermalTier,
        lastError: String?
    ) {
        isClientConnected = clientConnected
        // Skip UI invalidations completely while screen is dimmed/blacked out
        if (isBlackout) return

        runOnUiThread {
            if (isBlackout) return@runOnUiThread
            when {
                lastError != null -> {
                    tvStatus.text = lastError
                    updateDotColor(ContextCompat.getColor(this, R.color.accent_stop))
                }
                clientConnected -> {
                    val thermalTag = when (thermalTier) {
                        PowerPolicy.ThermalTier.SEVERE -> " (Thermal Saver)"
                        PowerPolicy.ThermalTier.MODERATE -> " (Cool Mode)"
                        PowerPolicy.ThermalTier.NONE -> ""
                    }
                    tvStatus.text = getString(R.string.status_connected) + thermalTag
                    updateDotColor(ContextCompat.getColor(this, R.color.accent_live))
                }
                serverRunning -> {
                    tvStatus.text = getString(R.string.status_waiting)
                    updateDotColor(ContextCompat.getColor(this, R.color.accent_wait))
                }
                else -> {
                    tvStatus.text = getString(R.string.status_idle)
                    updateDotColor(ContextCompat.getColor(this, R.color.text_secondary))
                }
            }
            val batStr = if (batteryPct >= 0) " | ${batteryPct}% ${tempC.toInt()}°C" else ""
            if (clientConnected) {
                tvTelemetry.text = String.format(
                    "%dx%d | %.1f fps | %d kbps%s",
                    config.width, config.height, fps, bitrateKbps, batStr
                )
            } else {
                tvTelemetry.text = "${config.width}×${config.height} | ${config.fps} fps | ${config.codec.uppercase()}$batStr"
            }
            refreshQuickButtons()
        }
    }

    override fun onConfigUpdated(cfg: StreamProtocol.CameraConfig) {
        config = cfg
        savePrefs()
        if (!isBlackout) {
            runOnUiThread { refreshQuickButtons() }
        }
    }

    override fun onCameraMetricsChanged(
        previewSize: Size,
        streamSize: Size,
        sensorOrientation: Int,
        isFrontCamera: Boolean
    ) {
        runOnUiThread {
            this.previewBufferSize = previewSize
            this.sensorOrientation = sensorOrientation
            this.isFrontCamera = isFrontCamera
            configurePreviewTransform()
        }
    }

    override fun onThermalBlackoutRequested() {
        runOnUiThread {
            if (!isBlackout) {
                Toast.makeText(this, "Thermal saver enabled: screen dimmed", Toast.LENGTH_SHORT).show()
                setBlackoutMode(true)
            }
        }
    }

    private fun showSettingsSheet() {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_settings, null)
        dialog.setContentView(view)

        val resOptions = listOf("1920x1080", "1280x720", "2560x1440", "3840x2160", "854x480")
        val fpsOptions = listOf("25", "30", "60")
        val codecOptions = listOf("h264", "hevc", "mjpeg")
        val abOptions = listOf("50hz", "60hz", "auto", "off")
        val wbOptions = listOf("auto", "daylight", "cloudy", "tungsten", "fluorescent", "warm_fluorescent")

        fun setupSpinner(id: Int, items: List<String>, selected: String): Spinner {
            return view.findViewById<Spinner>(id).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
                setSelection(items.indexOf(selected).coerceAtLeast(0))
            }
        }

        val spRes = setupSpinner(R.id.spResolution, resOptions, "${config.width}x${config.height}")
        val spFps = setupSpinner(R.id.spFps, fpsOptions, config.fps.toString())
        val spCodec = setupSpinner(R.id.spCodec, codecOptions, config.codec)
        val spAb = setupSpinner(R.id.spAntibanding, abOptions, config.antibanding)
        val spWb = setupSpinner(R.id.spWhiteBalance, wbOptions, config.wb)

        val sbBitrate = view.findViewById<SeekBar>(R.id.sbBitrate)
        val tvBitrate = view.findViewById<TextView>(R.id.tvBitrateLabel)
        sbBitrate.progress = ((config.bitrateKbps / 1000) - 1).coerceIn(0, 24)
        tvBitrate.text = "Bitrate: ${(sbBitrate.progress + 1) * 1000} kbps"
        sbBitrate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                tvBitrate.text = "Bitrate: ${(p + 1) * 1000} kbps"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        val sbEv = view.findViewById<SeekBar>(R.id.sbEv)
        val tvEv = view.findViewById<TextView>(R.id.tvEvLabel)
        sbEv.progress = (config.ev + 12).coerceIn(0, 24)
        tvEv.text = "Exposure (EV): ${config.ev}"
        sbEv.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                tvEv.text = "Exposure (EV): ${p - 12}"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        val sbZoom = view.findViewById<SeekBar>(R.id.sbZoom)
        val tvZoom = view.findViewById<TextView>(R.id.tvZoomLabel)
        sbZoom.progress = ((config.zoom - 1.0f) * 10f).toInt().coerceIn(0, 40)
        tvZoom.text = String.format("Zoom: %.1fx", 1.0f + sbZoom.progress / 10f)
        sbZoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                tvZoom.text = String.format("Zoom: %.1fx", 1.0f + p / 10f)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        val swMic = view.findViewById<SwitchMaterial>(R.id.swMic).apply { isChecked = config.audio }
        val swKeep = view.findViewById<SwitchMaterial>(R.id.swKeepAwake).apply { isChecked = keepScreenOn }
        val etPort = view.findViewById<EditText>(R.id.etPort).apply { setText(listenPort.toString()) }

        view.findViewById<MaterialButton>(R.id.btnApplySettings).setOnClickListener {
            val resParts = resOptions[spRes.selectedItemPosition].split("x")
            val newPort = etPort.text.toString().toIntOrNull()?.coerceIn(1024, 65535) ?: StreamProtocol.DEFAULT_PORT
            listenPort = newPort
            keepScreenOn = swKeep.isChecked
            updateKeepScreenOn()
            config = config.copy(
                width = resParts[0].toInt(),
                height = resParts[1].toInt(),
                fps = fpsOptions[spFps.selectedItemPosition].toInt(),
                codec = codecOptions[spCodec.selectedItemPosition],
                bitrateKbps = (sbBitrate.progress + 1) * 1000,
                antibanding = abOptions[spAb.selectedItemPosition],
                wb = wbOptions[spWb.selectedItemPosition],
                ev = sbEv.progress - 12,
                zoom = 1.0f + sbZoom.progress / 10f,
                audio = swMic.isChecked
            )
            savePrefs()
            service?.applyConfigFromUi(config)
            cachedLocalIp = LanDiscovery.getLocalIpv4()
            updateEndpointLabel()
            refreshQuickButtons()
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun safeInt(key: String, def: Int): Int =
        try { prefs.getInt(key, def) } catch (_: ClassCastException) { def }

    private fun safeBool(key: String, def: Boolean): Boolean =
        try { prefs.getBoolean(key, def) } catch (_: ClassCastException) { def }

    private fun safeFloat(key: String, def: Float): Float =
        try { prefs.getFloat(key, def) } catch (_: ClassCastException) { def }

    private fun safeString(key: String, def: String): String =
        try { prefs.getString(key, def) ?: def } catch (_: ClassCastException) { def }

    private fun loadPrefs() {
        listenPort = safeInt("port", StreamProtocol.DEFAULT_PORT).coerceIn(1024, 65535)
        keepScreenOn = safeBool("keep_awake", false)
        config = StreamProtocol.CameraConfig(
            camera = safeString("camera", "back"),
            width = safeInt("width", 1920),
            height = safeInt("height", 1080),
            fps = safeInt("fps", 30),
            bitrateKbps = safeInt("bitrate_kbps", 4500),
            codec = safeString("codec", "h264"),
            antibanding = safeString("antibanding", "50hz"),
            wb = safeString("wb", "auto"),
            ev = safeInt("ev", 0),
            zoom = safeFloat("zoom", 1.0f),
            audio = safeBool("audio", false)
        ).sanitized()
    }

    private fun savePrefs() {
        prefs.edit()
            .putInt("port", listenPort)
            .putBoolean("keep_awake", keepScreenOn)
            .putString("camera", config.camera)
            .putInt("width", config.width)
            .putInt("height", config.height)
            .putInt("fps", config.fps)
            .putInt("bitrate_kbps", config.bitrateKbps)
            .putString("codec", config.codec)
            .putString("antibanding", config.antibanding)
            .putString("wb", config.wb)
            .putInt("ev", config.ev)
            .putFloat("zoom", config.zoom)
            .putBoolean("audio", config.audio)
            .apply()
    }
}
