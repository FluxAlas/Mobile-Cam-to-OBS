package com.fluxalas.mobilecamtoobs

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.GestureDetector
import android.view.MotionEvent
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
import com.fluxalas.mobilecamtoobs.network.CameraForegroundService
import com.fluxalas.mobilecamtoobs.network.LanDiscovery
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity(), CameraForegroundService.StatusListener {

    private lateinit var previewView: TextureView
    private lateinit var focusRing: View
    private lateinit var statusDot: View
    private lateinit var tvStatus: TextView
    private lateinit var tvEndpoint: TextView
    private lateinit var tvTelemetry: TextView
    private lateinit var btnToggleServer: MaterialButton
    private lateinit var btnTorch: MaterialButton
    private lateinit var btnLockAeAf: MaterialButton
    private lateinit var blackoutOverlay: View

    private var service: CameraForegroundService? = null
    private var bound = false
    private var config = StreamProtocol.CameraConfig()
    private var listenPort = StreamProtocol.DEFAULT_PORT
    private var keepScreenOn = true
    private var savedBrightness = -1f

    private val prefs by lazy { getSharedPreferences("mcam_prefs", Context.MODE_PRIVATE) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.CAMERA] == true) {
            service?.cameraController?.startCamera(config, streaming = service?.isServerRunning == true)
        } else {
            Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as CameraForegroundService.LocalBinder).service
            service = svc
            bound = true
            svc.statusListener = this@MainActivity
            if (previewView.isAvailable) {
                svc.cameraController.attachPreview(previewView.surfaceTexture)
            }
            if (hasCameraPermission()) {
                svc.cameraController.startCamera(config, streaming = svc.isServerRunning)
            }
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

        previewView = findViewById(R.id.previewView)
        focusRing = findViewById(R.id.focusRing)
        statusDot = findViewById(R.id.statusDot)
        tvStatus = findViewById(R.id.tvStatus)
        tvEndpoint = findViewById(R.id.tvEndpoint)
        tvTelemetry = findViewById(R.id.tvTelemetry)
        btnToggleServer = findViewById(R.id.btnToggleServer)
        btnTorch = findViewById(R.id.btnTorch)
        btnLockAeAf = findViewById(R.id.btnLockAeAf)
        blackoutOverlay = findViewById(R.id.blackoutOverlay)

        updateEndpointLabel()
        updateDotColor(ContextCompat.getColor(this, R.color.text_secondary))

        previewView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) {
                service?.cameraController?.attachPreview(surface)
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                service?.cameraController?.attachPreview(null)
                return true
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }

        previewView.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val nx = (event.x / v.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                val ny = (event.y / v.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                showFocusRing(event.x, event.y)
                service?.cameraController?.triggerAutoFocus(nx, ny)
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
                ContextCompat.startForegroundService(
                    this,
                    Intent(this, CameraForegroundService::class.java)
                )
                svc.startServer(listenPort, config)
            }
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
        val svcIntent = Intent(this, CameraForegroundService::class.java)
        startService(svcIntent)
        bindService(svcIntent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    override fun onDestroy() {
        if (bound) {
            service?.statusListener = null
            unbindService(serviceConnection)
            bound = false
        }
        super.onDestroy()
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
        val lp = window.attributes
        if (enable) {
            savedBrightness = lp.screenBrightness
            lp.screenBrightness = 0.01f
            window.attributes = lp
            blackoutOverlay.visibility = View.VISIBLE
        } else {
            lp.screenBrightness = savedBrightness
            window.attributes = lp
            blackoutOverlay.visibility = View.GONE
        }
    }

    private fun updateKeepScreenOn() {
        if (keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun showFocusRing(x: Float, y: Float) {
        focusRing.x = x - focusRing.width / 2f
        focusRing.y = y - focusRing.height / 2f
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
        val gd = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        statusDot.background = gd
    }

    private fun updateEndpointLabel() {
        val ip = LanDiscovery.getLocalIpv4()
        tvEndpoint.text = if (ip != null) "Wi-Fi $ip:$listenPort  |  USB Ready" else "USB Ready  |  Port $listenPort"
    }

    private fun refreshQuickButtons() {
        val running = service?.isServerRunning == true
        btnToggleServer.text = getString(if (running) R.string.stop_server else R.string.start_server)
        btnToggleServer.setBackgroundColor(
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
        tvTelemetry.text = "${config.width}×${config.height} | ${config.fps} fps | ${config.codec.uppercase()}"
    }

    override fun onStatusChanged(
        serverRunning: Boolean,
        clientConnected: Boolean,
        clientInfo: String,
        fps: Double,
        bitrateKbps: Int,
        batteryPct: Int,
        tempC: Double,
        lastError: String?
    ) {
        runOnUiThread {
            updateEndpointLabel()
            when {
                lastError != null -> {
                    tvStatus.text = lastError
                    updateDotColor(ContextCompat.getColor(this, R.color.accent_stop))
                }
                clientConnected -> {
                    tvStatus.text = getString(R.string.status_connected)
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
        runOnUiThread { refreshQuickButtons() }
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
            updateEndpointLabel()
            refreshQuickButtons()
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun loadPrefs() {
        listenPort = prefs.getInt("port", StreamProtocol.DEFAULT_PORT)
        keepScreenOn = prefs.getBoolean("keep_awake", true)
        config = StreamProtocol.CameraConfig(
            camera = prefs.getString("camera", "back") ?: "back",
            width = prefs.getInt("width", 1920),
            height = prefs.getInt("height", 1080),
            fps = prefs.getInt("fps", 30),
            bitrateKbps = prefs.getInt("bitrate_kbps", 8000),
            codec = prefs.getString("codec", "h264") ?: "h264",
            antibanding = prefs.getString("antibanding", "50hz") ?: "50hz",
            wb = prefs.getString("wb", "auto") ?: "auto",
            ev = prefs.getInt("ev", 0),
            zoom = prefs.getFloat("zoom", 1.0f),
            audio = prefs.getBoolean("audio", false)
        )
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
