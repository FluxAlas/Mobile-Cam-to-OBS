package com.fluxalas.mobilecamtoobs

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Matrix
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Size
import android.view.Display
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.fluxalas.mobilecamtoobs.camera.PreviewTransform
import com.fluxalas.mobilecamtoobs.network.CameraForegroundService
import com.fluxalas.mobilecamtoobs.network.LanDiscovery
import com.fluxalas.mobilecamtoobs.network.PowerPolicy
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import com.fluxalas.mobilecamtoobs.ui.FramingOverlayView
import com.fluxalas.mobilecamtoobs.ui.RulerSliderView
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), CameraForegroundService.StatusListener, SensorEventListener {

    private enum class ActiveRuler { NONE, EV, ZOOM }

    companion object {
        private val RES_OPTIONS = listOf("1920x1080", "1280x720", "2560x1440", "3840x2160", "854x480")
        private val FPS_OPTIONS = listOf("25", "30", "60")
        private val CODEC_OPTIONS = listOf("h264", "hevc", "mjpeg")
        private val AB_OPTIONS = listOf("50hz", "60hz", "auto", "off")
        private val WB_OPTIONS = listOf("auto", "daylight", "cloudy", "tungsten", "fluorescent", "warm_fluorescent")
        private const val BITRATE_MIN_KBPS = 1000
        private const val BITRATE_STEP_KBPS = 500
        private const val BITRATE_MAX_PROGRESS = 48 // 1000 + 48 * 500 = 25000 kbps
        private const val BURN_IN_INTERVAL_MS = 120_000L
        private const val HORIZON_PERIOD_US = 100_000 // 10 Hz
        private const val HORIZON_EMA_ALPHA = 0.2f
    }

    private lateinit var rootContainer: View
    private lateinit var hudSafeArea: ConstraintLayout
    private lateinit var previewContainer: View
    private lateinit var previewView: TextureView
    private lateinit var framingOverlay: FramingOverlayView
    private lateinit var focusRing: View
    private lateinit var topScrim: View
    private lateinit var topTelemetryBar: ConstraintLayout
    private lateinit var statusPill: View
    private lateinit var rightSideRail: View
    private lateinit var quickParamsBar: View
    private lateinit var wbChipRow: View
    private lateinit var rulerSlider: RulerSliderView
    private lateinit var sideSheetScrim: View
    private lateinit var sideSheet: View
    private lateinit var uiLockOverlay: View
    private lateinit var btnUnlockUi: TextView
    private lateinit var blackoutOverlay: View
    private lateinit var tvBlackoutStatus: TextView
    private var safeInsets: Insets = Insets.NONE
    private var syncingSideSheet = false

    private lateinit var statusDotDrawable: GradientDrawable
    private lateinit var streamCoreDrawable: GradientDrawable
    private lateinit var tvStatus: TextView
    private lateinit var tvEndpoint: TextView
    private lateinit var tvTelemetry: TextView
    private lateinit var pillEv: TextView
    private lateinit var pillZoom: TextView
    private lateinit var pillWb: TextView
    private lateinit var pillFps: TextView
    private lateinit var btnLandscapeLock: ImageButton
    private lateinit var btnUiLock: ImageButton
    private lateinit var btnFlipLens: ImageButton
    private lateinit var btnLockAeAf: ImageButton
    private lateinit var btnTorch: ImageButton
    private lateinit var btnGrid: ImageButton
    private lateinit var btnBlackout: ImageButton
    private lateinit var btnSettings: ImageButton

    // Cached colors & ColorStateLists (zero allocation per HUD refresh)
    private var colorLive = 0
    private var colorStandby = 0
    private var colorAlert = 0
    private var colorPrimary = 0
    private var colorMuted = 0
    private lateinit var activeTint: ColorStateList
    private lateinit var normalTint: ColorStateList
    private lateinit var mutedTint: ColorStateList

    // Cached last-applied HUD state to skip redundant View/Drawable invalidations
    private var lastAppliedCoreState = -1
    private var lastAppliedDotColor = 0
    private var lastAppliedStatusText: String? = null
    private var lastAppliedTelemetryText: String? = null
    private var lastAppliedEndpointText: String? = null
    private var lastAppliedEvText: String? = null
    private var lastAppliedZoomText: String? = null
    private var lastAppliedWbText: String? = null
    private var lastAppliedFpsText: String? = null
    private var lastTorchActive: Boolean? = null
    private var lastAeAfLocked: Boolean? = null
    private var lastGridActive: Boolean? = null
    private var lastLandscapeLockActive: Boolean? = null

    private var blurEffect: RenderEffect? = null
    private var service: CameraForegroundService? = null
    private var bound = false
    @Volatile private var config = StreamProtocol.CameraConfig()
    private var listenPort = StreamProtocol.DEFAULT_PORT
    private var keepScreenOn = false
    private var showGrid = false
    private var showHorizon = false
    private var cleanView = false
    private var uiLocked = false
    private var activeRuler = ActiveRuler.NONE
    @Volatile private var isBlackout = false
    @Volatile private var isStarted = false
    @Volatile private var isClientConnected = false
    @Volatile private var isServerRunningCache = false
    @Volatile private var hasError = false
    @Volatile private var lastThermalTier = PowerPolicy.ThermalTier.NONE
    @Volatile private var lastFps = 0.0
    @Volatile private var lastStreamBitrateKbps = 0
    @Volatile private var lastBatteryPct = -1
    @Volatile private var lastTempC = 0.0
    @Volatile private var cachedLocalIp: String? = null
    @Volatile private var cachedDisplayRotDeg = 90
    private var savedBrightness = -1f
    private var burnInIndex = 0
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.US)
    private val burnInOffsets = arrayOf(
        0f to 0f,
        -60f to -28f,
        60f to -24f,
        -52f to 30f,
        54f to 26f
    )

    private var previewBufferSize = Size(960, 540)
    private var sensorOrientation = 90
    private var isFrontCamera = false
    private var previewMatrix = Matrix()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val displayManager by lazy { getSystemService(Context.DISPLAY_SERVICE) as DisplayManager }
    private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as? SensorManager }
    private val horizonSensor by lazy {
        sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    }
    private var horizonRegistered = false
    private var horizonInitialized = false
    private var horizonEma = 0f

    // Zero-allocation audio VU level handoff from audio thread to UI thread
    private val pendingAudioBits = AtomicInteger(0)
    private val audioUpdateScheduled = AtomicBoolean(false)
    private val vuUpdateRunnable = Runnable {
        audioUpdateScheduled.set(false)
        if (!isStarted || isFinishing || isDestroyed) return@Runnable
        val lvl = Float.fromBits(pendingAudioBits.get())
        framingOverlay.audioLevel = if (config.audio && isClientConnected && !isBlackout) lvl else 0f
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == currentDisplayId()) {
                onDisplayRotationChanged()
            }
        }
    }

    // Moves dim stealth text gently every 2 minutes to prevent OLED burn-in
    private val burnInShiftRunnable = object : Runnable {
        override fun run() {
            if (!isStarted || !isBlackout || isFinishing || isDestroyed) return
            burnInIndex = (burnInIndex + 1) % burnInOffsets.size
            val density = resources.displayMetrics.density
            val (ox, oy) = burnInOffsets[burnInIndex]
            tvBlackoutStatus.translationX = ox * density
            tvBlackoutStatus.translationY = oy * density
            updateBlackoutLabel()
            mainHandler.postDelayed(this, BURN_IN_INTERVAL_MS)
        }
    }

    private val prefs by lazy { getSharedPreferences("mcam_prefs", Context.MODE_PRIVATE) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.RECORD_AUDIO] == true && service?.isServerRunning == true) {
            service?.upgradeMicFgsTypeIfNeeded()
        }
        if (results[Manifest.permission.CAMERA] == true) {
            if (isStarted && !isBlackout && previewView.isAvailable) {
                service?.cameraController?.ensurePreviewActive(previewView.surfaceTexture, config)
            }
        } else if (results.containsKey(Manifest.permission.CAMERA)) {
            Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
        }
        updateVuMeterState()
        refreshHudState()
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as? CameraForegroundService.LocalBinder)?.service ?: return
            service = svc
            bound = true
            svc.statusListener = this@MainActivity
            svc.cameraController.setLandscapeLock(config.landscapeLock)
            cachedDisplayRotDeg = currentDisplayRotationDeg()
            svc.cameraController.setDisplayRotation(cachedDisplayRotDeg)
            isServerRunningCache = svc.isServerRunning
            if (isStarted && !isBlackout && hasCameraPermission() && previewView.isAvailable) {
                svc.cameraController.ensurePreviewActive(previewView.surfaceTexture, config)
            }
            updateVuMeterState()
            configurePreviewTransform()
            refreshHudState()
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
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        loadPrefs()
        cachedDisplayRotDeg = currentDisplayRotationDeg()
        applyOrientationPolicy()
        updateKeepScreenOn()

        bindViews()
        setupWindowInsets()
        applyResponsiveHudLayout()
        setupListeners()
        refreshHudState()

        Thread {
            val ip = LanDiscovery.getLocalIpv4()
            cachedLocalIp = ip
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                updateEndpointLabel()
            }
        }.start()

        requestNeededPermissions()
        bindService(
            Intent(this, CameraForegroundService::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE
        )
    }

    private fun bindViews() {
        rootContainer = findViewById(R.id.rootContainer)
        hudSafeArea = findViewById(R.id.hudSafeArea)
        previewContainer = findViewById(R.id.previewContainer)
        previewView = findViewById(R.id.previewView)
        framingOverlay = findViewById(R.id.framingOverlay)
        focusRing = findViewById(R.id.focusRing)
        topScrim = findViewById(R.id.topScrim)
        topTelemetryBar = findViewById(R.id.topTelemetryBar)
        statusPill = findViewById(R.id.statusPill)
        rightSideRail = findViewById(R.id.rightSideRail)
        quickParamsBar = findViewById(R.id.quickParamsBar)
        wbChipRow = findViewById(R.id.wbChipRow)
        rulerSlider = findViewById(R.id.rulerSlider)
        sideSheetScrim = findViewById(R.id.sideSheetScrim)
        sideSheet = findViewById(R.id.sideSheet)
        uiLockOverlay = findViewById(R.id.uiLockOverlay)
        btnUnlockUi = findViewById(R.id.btnUnlockUi)
        blackoutOverlay = findViewById(R.id.blackoutOverlay)
        tvBlackoutStatus = findViewById(R.id.tvBlackoutStatus)

        colorLive = ContextCompat.getColor(this, R.color.accent_live)
        colorStandby = ContextCompat.getColor(this, R.color.accent_standby)
        colorAlert = ContextCompat.getColor(this, R.color.accent_alert)
        colorPrimary = ContextCompat.getColor(this, R.color.accent_primary)
        colorMuted = ContextCompat.getColor(this, R.color.text_muted)

        activeTint = ColorStateList.valueOf(colorStandby)
        normalTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.text_primary))
        mutedTint = ColorStateList.valueOf(colorMuted)

        val statusDot = findViewById<View>(R.id.statusDot)
        statusDotDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(colorMuted)
        }
        statusDot.background = statusDotDrawable
        lastAppliedDotColor = colorMuted

        streamCoreDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 15f * resources.displayMetrics.density
            setColor(colorPrimary)
        }
        findViewById<View>(R.id.streamActionCore).background = streamCoreDrawable

        tvStatus = findViewById(R.id.tvStatus)
        tvEndpoint = findViewById(R.id.tvEndpoint)
        tvTelemetry = findViewById(R.id.tvTelemetry)
        pillEv = findViewById(R.id.pillEv)
        pillZoom = findViewById(R.id.pillZoom)
        pillWb = findViewById(R.id.pillWb)
        pillFps = findViewById(R.id.pillFps)

        btnLandscapeLock = findViewById(R.id.btnLandscapeLock)
        btnUiLock = findViewById(R.id.btnUiLock)
        btnFlipLens = findViewById(R.id.btnFlipLens)
        btnLockAeAf = findViewById(R.id.btnLockAeAf)
        btnTorch = findViewById(R.id.btnTorch)
        btnGrid = findViewById(R.id.btnGrid)
        btnBlackout = findViewById(R.id.btnBlackout)
        btnSettings = findViewById(R.id.btnSettings)

        framingOverlay.showGrid = showGrid
        framingOverlay.showHorizon = showHorizon
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupListeners() {
        previewView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) {
                configurePreviewTransform()
                if (isStarted && !isBlackout && hasCameraPermission()) {
                    service?.cameraController?.ensurePreviewActive(surface, config)
                }
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) {
                configurePreviewTransform()
            }
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                service?.cameraController?.detachPreviewSync(surface)
                return true
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }

        // Single-tap -> focus; vertical fling -> toggle Clean View
        val previewGesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (sideSheet.visibility == View.VISIBLE) {
                    closeSideSheet()
                    return true
                }
                if (activeRuler != ActiveRuler.NONE || wbChipRow.visibility == View.VISIBLE) {
                    activeRuler = ActiveRuler.NONE
                    rulerSlider.visibility = View.GONE
                    wbChipRow.visibility = View.GONE
                    return true
                }
                val vw = previewView.width
                val vh = previewView.height
                if (vw > 0 && vh > 0) {
                    val inv = Matrix()
                    if (previewMatrix.invert(inv)) {
                        val pt = floatArrayOf(e.x, e.y)
                        inv.mapPoints(pt)
                        val uNat = pt[0] / vw.toFloat()
                        val vNat = pt[1] / vh.toFloat()
                        if (uNat in 0f..1f && vNat in 0f..1f) {
                            showFocusRing(e.x, e.y)
                            previewView.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            service?.cameraController?.triggerAutoFocus(uNat, vNat)
                        }
                    }
                }
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val dy = e2.y - e1.y
                val dx = e2.x - e1.x
                if (abs(dy) > 90f && abs(dy) > abs(dx) * 1.5f) {
                    cleanView = dy > 0f
                    applyHudVisibility()
                    return true
                }
                return false
            }
        })
        previewView.setOnTouchListener { _, event -> previewGesture.onTouchEvent(event) }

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

        // Start / Stop button with Long-Press safety guard while LIVE to prevent accidental disconnects
        val btnToggle = findViewById<View>(R.id.btnToggleServer)
        btnToggle.setOnClickListener {
            if (!hasCameraPermission()) {
                requestNeededPermissions()
                return@setOnClickListener
            }
            val svc = service ?: return@setOnClickListener
            if (svc.isServerRunning && isClientConnected) {
                Toast.makeText(this, R.string.hold_to_stop, Toast.LENGTH_SHORT).show()
                btnToggle.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            } else if (svc.isServerRunning) {
                svc.stopServer()
                isServerRunningCache = false
                hasError = false
                updateVuMeterState()
                refreshHudState()
            } else {
                startStreamingServer(svc)
            }
        }
        btnToggle.setOnLongClickListener {
            val svc = service ?: return@setOnLongClickListener false
            if (svc.isServerRunning) {
                btnToggle.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                svc.stopServer()
                isServerRunningCache = false
                hasError = false
                updateVuMeterState()
                refreshHudState()
                true
            } else {
                false
            }
        }

        btnLandscapeLock.setOnClickListener {
            setLandscapeLockEnabled(!config.landscapeLock, showToast = true)
            btnLandscapeLock.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        }

        btnUiLock.setOnClickListener {
            setUiLocked(true)
        }
        btnUnlockUi.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            setUiLocked(false)
            true
        }
        btnUnlockUi.setOnClickListener {
            Toast.makeText(this, R.string.hold_to_unlock, Toast.LENGTH_SHORT).show()
        }

        btnFlipLens.setOnClickListener {
            val next = if (config.camera == "back") "front" else "back"
            config = config.copy(camera = next, torch = false)
            savePrefs()
            service?.applyConfigFromUi(config)
            it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            refreshHudState()
        }

        btnLockAeAf.setOnClickListener {
            val lock = !(config.aeLock || config.afLock)
            config = config.copy(aeLock = lock, afLock = lock)
            savePrefs()
            service?.applyConfigFromUi(config)
            it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            refreshHudState()
        }

        btnTorch.setOnClickListener {
            if (isFrontCamera) return@setOnClickListener
            config = config.copy(torch = !config.torch)
            savePrefs()
            service?.applyConfigFromUi(config)
            refreshHudState()
        }

        btnGrid.setOnClickListener {
            showGrid = !showGrid
            framingOverlay.showGrid = showGrid
            savePrefs()
            refreshHudState()
        }

        btnBlackout.setOnClickListener { setBlackoutMode(true) }
        btnSettings.setOnClickListener { openSideSheet() }
        sideSheetScrim.setOnClickListener { closeSideSheet() }

        // Tier 2 Quick Parameter Pills + Vertical Ruler Slider
        pillEv.setOnClickListener { toggleRuler(ActiveRuler.EV) }
        pillZoom.setOnClickListener { toggleRuler(ActiveRuler.ZOOM) }
        pillWb.setOnClickListener {
            activeRuler = ActiveRuler.NONE
            rulerSlider.visibility = View.GONE
            wbChipRow.visibility = if (wbChipRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        pillFps.setOnClickListener {
            val nextFps = when (config.fps) {
                25 -> 30
                30 -> 60
                else -> 25
            }
            config = config.copy(fps = nextFps)
            savePrefs()
            service?.applyConfigFromUi(config)
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            refreshHudState()
        }

        val wbPairs = listOf(
            R.id.wbAuto to "auto",
            R.id.wbDaylight to "daylight",
            R.id.wbCloudy to "cloudy",
            R.id.wbTungsten to "tungsten",
            R.id.wbFluorescent to "fluorescent"
        )
        for ((id, mode) in wbPairs) {
            findViewById<TextView>(id).setOnClickListener {
                config = config.copy(wb = mode)
                savePrefs()
                service?.applyConfigFromUi(config)
                wbChipRow.visibility = View.GONE
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                refreshHudState()
            }
        }

        rulerSlider.onValueChanged = { v ->
            when (activeRuler) {
                ActiveRuler.EV -> {
                    config = config.copy(ev = v)
                    service?.applyConfigFromUi(config)
                }
                ActiveRuler.ZOOM -> {
                    config = config.copy(zoom = (v / 10f).coerceIn(1.0f, 5.0f))
                    service?.applyConfigFromUi(config)
                }
                ActiveRuler.NONE -> {}
            }
            refreshHudState()
        }
        rulerSlider.onGestureFinished = {
            savePrefs()
        }

        setupSideSheetControls()
    }

    private fun startStreamingServer(svc: CameraForegroundService) {
        Thread {
            val ip = LanDiscovery.getLocalIpv4()
            cachedLocalIp = ip
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                updateEndpointLabel()
            }
        }.start()
        ContextCompat.startForegroundService(this, Intent(this, CameraForegroundService::class.java))
        svc.startServer(listenPort, config)
        isServerRunningCache = svc.isServerRunning
        updateVuMeterState()
        refreshHudState()
    }

    private fun toggleRuler(target: ActiveRuler) {
        wbChipRow.visibility = View.GONE
        if (activeRuler == target) {
            activeRuler = ActiveRuler.NONE
            rulerSlider.visibility = View.GONE
            return
        }
        activeRuler = target
        when (target) {
            ActiveRuler.EV -> rulerSlider.configure("EV", -12, 12, config.ev) { v ->
                if (v > 0) "+$v" else "$v"
            }
            ActiveRuler.ZOOM -> rulerSlider.configure("ZOOM", 10, 50, (config.zoom * 10f).roundToInt()) { v ->
                String.format(Locale.US, "%.1fx", v / 10f)
            }
            ActiveRuler.NONE -> {}
        }
        rulerSlider.visibility = View.VISIBLE
    }

    private fun setupSideSheetControls() {
        fun setupSpinner(id: Int, items: List<String>): Spinner {
            return sideSheet.findViewById<Spinner>(id).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
            }
        }

        val spRes = setupSpinner(R.id.spResolution, RES_OPTIONS)
        val spFps = setupSpinner(R.id.spFps, FPS_OPTIONS)
        val spCodec = setupSpinner(R.id.spCodec, CODEC_OPTIONS)
        val spAb = setupSpinner(R.id.spAntibanding, AB_OPTIONS)
        val spWb = setupSpinner(R.id.spWhiteBalance, WB_OPTIONS)
        val sbBitrate = sideSheet.findViewById<SeekBar>(R.id.sbBitrate)
        val tvBitrate = sideSheet.findViewById<TextView>(R.id.tvBitrateLabel)

        sbBitrate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                tvBitrate.text = "Bitrate: ${BITRATE_MIN_KBPS + p * BITRATE_STEP_KBPS} kbps"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        sideSheet.findViewById<View>(R.id.btnCloseSheet).setOnClickListener { closeSideSheet() }

        // Instant-apply switches so users never lose changes by dismissing the sheet without scrolling to Apply
        sideSheet.findViewById<SwitchMaterial>(R.id.swLandscapeLock)
            .setOnCheckedChangeListener { _, isChecked ->
                if (!syncingSideSheet) {
                    setLandscapeLockEnabled(isChecked, showToast = true)
                }
            }
        sideSheet.findViewById<SwitchMaterial>(R.id.swGrid)
            .setOnCheckedChangeListener { _, isChecked ->
                if (!syncingSideSheet) {
                    showGrid = isChecked
                    framingOverlay.showGrid = showGrid
                    savePrefs()
                    refreshHudState()
                }
            }
        sideSheet.findViewById<SwitchMaterial>(R.id.swHorizon)
            .setOnCheckedChangeListener { _, isChecked ->
                if (!syncingSideSheet) {
                    showHorizon = isChecked
                    framingOverlay.showHorizon = showHorizon
                    savePrefs()
                    updateHorizonSensorState()
                }
            }
        sideSheet.findViewById<SwitchMaterial>(R.id.swMic)
            .setOnCheckedChangeListener { _, isChecked ->
                if (!syncingSideSheet) {
                    config = config.copy(audio = isChecked).sanitized()
                    savePrefs()
                    if (!config.audio) framingOverlay.audioLevel = 0f
                    service?.applyConfigFromUi(config)
                    updateVuMeterState()
                    refreshHudState()
                }
            }
        sideSheet.findViewById<SwitchMaterial>(R.id.swKeepAwake)
            .setOnCheckedChangeListener { _, isChecked ->
                if (!syncingSideSheet) {
                    keepScreenOn = isChecked
                    savePrefs()
                    updateKeepScreenOn()
                }
            }

        sideSheet.findViewById<View>(R.id.presetClass).setOnClickListener {
            applyPreset(1920, 1080, 25, "h264", 4500, "50hz")
            closeSideSheet()
        }
        sideSheet.findViewById<View>(R.id.presetUsbMax).setOnClickListener {
            applyPreset(1920, 1080, 30, "h264", 10000, "50hz")
            closeSideSheet()
        }
        sideSheet.findViewById<View>(R.id.presetWifiLite).setOnClickListener {
            applyPreset(1280, 720, 25, "h264", 3000, "50hz")
            closeSideSheet()
        }

        sideSheet.findViewById<MaterialButton>(R.id.btnApplySettings).setOnClickListener {
            val resStr = RES_OPTIONS.getOrElse(spRes.selectedItemPosition) { "1920x1080" }
            val resParts = resStr.split("x")
            val newW = resParts.getOrNull(0)?.toIntOrNull() ?: 1920
            val newH = resParts.getOrNull(1)?.toIntOrNull() ?: 1080
            val newFps = FPS_OPTIONS.getOrElse(spFps.selectedItemPosition) { "30" }.toIntOrNull() ?: 30
            val newCodec = CODEC_OPTIONS.getOrElse(spCodec.selectedItemPosition) { "h264" }
            val newAb = AB_OPTIONS.getOrElse(spAb.selectedItemPosition) { "50hz" }
            val newWb = WB_OPTIONS.getOrElse(spWb.selectedItemPosition) { "auto" }
            val newBitrate = BITRATE_MIN_KBPS + sbBitrate.progress.coerceIn(0, BITRATE_MAX_PROGRESS) * BITRATE_STEP_KBPS

            val etPort = sideSheet.findViewById<EditText>(R.id.etPort)
            val newPort = etPort.text.toString().toIntOrNull()?.coerceIn(1024, 65535) ?: StreamProtocol.DEFAULT_PORT
            if (newPort != listenPort && service?.isServerRunning == true) {
                Toast.makeText(this, "Stop and restart streaming to apply new port", Toast.LENGTH_SHORT).show()
            }
            listenPort = newPort

            keepScreenOn = sideSheet.findViewById<SwitchMaterial>(R.id.swKeepAwake).isChecked
            showGrid = sideSheet.findViewById<SwitchMaterial>(R.id.swGrid).isChecked
            showHorizon = sideSheet.findViewById<SwitchMaterial>(R.id.swHorizon).isChecked
            val newLandscapeLock = sideSheet.findViewById<SwitchMaterial>(R.id.swLandscapeLock).isChecked
            config = config.copy(
                width = newW,
                height = newH,
                fps = newFps,
                codec = newCodec,
                bitrateKbps = newBitrate,
                antibanding = newAb,
                wb = newWb,
                audio = sideSheet.findViewById<SwitchMaterial>(R.id.swMic).isChecked,
                landscapeLock = newLandscapeLock
            ).sanitized()
            savePrefs()
            applyOrientationPolicy()
            updateKeepScreenOn()
            framingOverlay.showGrid = showGrid
            framingOverlay.showHorizon = showHorizon
            if (!config.audio) framingOverlay.audioLevel = 0f
            service?.cameraController?.setLandscapeLock(config.landscapeLock)
            service?.applyConfigFromUi(config)
            closeSideSheet()
            updateVuMeterState()
            refreshHudState()
        }
    }

    private fun setLandscapeLockEnabled(enabled: Boolean, showToast: Boolean = false) {
        config = config.copy(landscapeLock = enabled).sanitized()
        savePrefs()
        applyOrientationPolicy()
        service?.cameraController?.setLandscapeLock(enabled)
        service?.applyConfigFromUi(config)
        val sw = sideSheet.findViewById<SwitchMaterial>(R.id.swLandscapeLock)
        if (sw.isChecked != enabled) {
            val prev = syncingSideSheet
            syncingSideSheet = true
            sw.isChecked = enabled
            syncingSideSheet = prev
        }
        if (showToast) {
            Toast.makeText(
                this,
                if (enabled) "Landscape locked" else "Auto-rotate enabled",
                Toast.LENGTH_SHORT
            ).show()
        }
        refreshHudState()
    }

    private fun applyPreset(w: Int, h: Int, fps: Int, codec: String, bitrate: Int, ab: String) {
        config = config.copy(
            width = w,
            height = h,
            fps = fps,
            codec = codec,
            bitrateKbps = bitrate,
            antibanding = ab
        ).sanitized()
        savePrefs()
        service?.applyConfigFromUi(config)
        Toast.makeText(this, "Preset applied: ${w}x${h} · ${fps}fps", Toast.LENGTH_SHORT).show()
        updateVuMeterState()
        refreshHudState()
    }

    private fun syncSideSheetFromConfig() {
        syncingSideSheet = true
        try {
            sideSheet.findViewById<Spinner>(R.id.spResolution)
                .setSelection(RES_OPTIONS.indexOf("${config.width}x${config.height}").coerceAtLeast(0))
            sideSheet.findViewById<Spinner>(R.id.spFps)
                .setSelection(FPS_OPTIONS.indexOf(config.fps.toString()).coerceAtLeast(0))
            sideSheet.findViewById<Spinner>(R.id.spCodec)
                .setSelection(CODEC_OPTIONS.indexOf(config.codec).coerceAtLeast(0))
            sideSheet.findViewById<Spinner>(R.id.spAntibanding)
                .setSelection(AB_OPTIONS.indexOf(config.antibanding).coerceAtLeast(0))
            sideSheet.findViewById<Spinner>(R.id.spWhiteBalance)
                .setSelection(WB_OPTIONS.indexOf(config.wb).coerceAtLeast(0))
            val p = ((config.bitrateKbps - BITRATE_MIN_KBPS) / BITRATE_STEP_KBPS).coerceIn(0, BITRATE_MAX_PROGRESS)
            sideSheet.findViewById<SeekBar>(R.id.sbBitrate).progress = p
            sideSheet.findViewById<TextView>(R.id.tvBitrateLabel).text =
                "Bitrate: ${BITRATE_MIN_KBPS + p * BITRATE_STEP_KBPS} kbps"
            sideSheet.findViewById<SwitchMaterial>(R.id.swLandscapeLock).isChecked = config.landscapeLock
            sideSheet.findViewById<SwitchMaterial>(R.id.swGrid).isChecked = showGrid
            sideSheet.findViewById<SwitchMaterial>(R.id.swHorizon).isChecked = showHorizon
            sideSheet.findViewById<SwitchMaterial>(R.id.swMic).isChecked = config.audio
            sideSheet.findViewById<SwitchMaterial>(R.id.swKeepAwake).isChecked = keepScreenOn
            sideSheet.findViewById<EditText>(R.id.etPort).setText(listenPort.toString())
        } finally {
            syncingSideSheet = false
        }
    }

    private fun openSideSheet() {
        syncSideSheetFromConfig()
        activeRuler = ActiveRuler.NONE
        rulerSlider.visibility = View.GONE
        wbChipRow.visibility = View.GONE
        sideSheetScrim.visibility = View.VISIBLE
        sideSheet.visibility = View.VISIBLE
        updateHorizonSensorState()
        updateVuMeterState()
        // Apply cached frosted glass blur strictly to previewView on Android 12+ when not thermally throttled
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !isBlackout &&
            (service?.currentThermalTier() ?: PowerPolicy.ThermalTier.NONE) == PowerPolicy.ThermalTier.NONE
        ) {
            try {
                val fx = blurEffect ?: RenderEffect.createBlurEffect(14f, 14f, Shader.TileMode.CLAMP)
                    .also { blurEffect = it }
                previewView.setRenderEffect(fx)
            } catch (_: Exception) {
            }
        }
    }

    private fun closeSideSheet() {
        sideSheet.visibility = View.GONE
        sideSheetScrim.visibility = View.GONE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                previewView.setRenderEffect(null)
            } catch (_: Exception) {
            }
        }
        updateHorizonSensorState()
        updateVuMeterState()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun setupWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            safeInsets = insets
            hudSafeArea.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            framingOverlay.safeLeftInsetPx = insets.left
            sideSheet.setPadding(
                dp(16),
                dp(14) + insets.top,
                dp(16) + insets.right,
                dp(18) + insets.bottom
            )
            (btnUnlockUi.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.topMargin = dp(14) + insets.top
                lp.marginEnd = dp(14) + insets.right
                btnUnlockUi.layoutParams = lp
            }
            applyResponsiveHudLayout()
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootContainer)
    }

    private fun applyResponsiveHudLayout() {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        // 1. Reposition top-level HUD blocks inside hudSafeArea so overlap is structurally impossible
        ConstraintSet().apply {
            clone(hudSafeArea)
            clear(R.id.rightSideRail)
            clear(R.id.topTelemetryBar)
            clear(R.id.quickParamsBar)
            clear(R.id.rulerSlider)

            constrainWidth(R.id.rightSideRail, dp(64))
            constrainHeight(R.id.rightSideRail, ConstraintSet.WRAP_CONTENT)
            constrainedHeight(R.id.rightSideRail, true)

            constrainWidth(R.id.topTelemetryBar, ConstraintSet.MATCH_CONSTRAINT)
            constrainHeight(R.id.topTelemetryBar, ConstraintSet.WRAP_CONTENT)

            constrainWidth(R.id.quickParamsBar, ConstraintSet.WRAP_CONTENT)
            constrainHeight(R.id.quickParamsBar, ConstraintSet.WRAP_CONTENT)
            constrainedWidth(R.id.quickParamsBar, true)

            constrainWidth(R.id.rulerSlider, dp(54))
            constrainHeight(R.id.rulerSlider, ConstraintSet.MATCH_CONSTRAINT)
            constrainMaxHeight(R.id.rulerSlider, dp(210))

            if (isLandscape) {
                connect(R.id.rightSideRail, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP, dp(6))
                connect(R.id.rightSideRail, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, dp(6))
                connect(R.id.rightSideRail, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, dp(10))

                connect(R.id.topTelemetryBar, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, dp(12))
                connect(R.id.topTelemetryBar, ConstraintSet.END, R.id.rightSideRail, ConstraintSet.START, dp(10))
                connect(R.id.topTelemetryBar, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP, dp(8))

                connect(R.id.quickParamsBar, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, dp(14))
                connect(R.id.quickParamsBar, ConstraintSet.END, R.id.rightSideRail, ConstraintSet.START, dp(10))
                connect(R.id.quickParamsBar, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, dp(10))
                setHorizontalBias(R.id.quickParamsBar, 0f)
            } else {
                connect(R.id.topTelemetryBar, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, dp(12))
                connect(R.id.topTelemetryBar, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, dp(12))
                connect(R.id.topTelemetryBar, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP, dp(8))

                connect(R.id.rightSideRail, ConstraintSet.TOP, R.id.topTelemetryBar, ConstraintSet.BOTTOM, dp(8))
                connect(R.id.rightSideRail, ConstraintSet.BOTTOM, R.id.quickParamsBar, ConstraintSet.TOP, dp(8))
                connect(R.id.rightSideRail, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, dp(12))

                connect(R.id.quickParamsBar, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, dp(12))
                connect(R.id.quickParamsBar, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, dp(12))
                connect(R.id.quickParamsBar, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, dp(12))
                setHorizontalBias(R.id.quickParamsBar, 0f)
            }

            connect(R.id.rulerSlider, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, dp(24))
            connect(R.id.rulerSlider, ConstraintSet.TOP, R.id.topTelemetryBar, ConstraintSet.BOTTOM, dp(8))
            connect(R.id.rulerSlider, ConstraintSet.BOTTOM, R.id.quickParamsBar, ConstraintSet.TOP, dp(8))

            applyTo(hudSafeArea)
        }

        // 2. Reflow topTelemetryBar: single row in landscape, stacked 2-row in portrait so lock buttons never clip
        ConstraintSet().apply {
            clone(topTelemetryBar)
            clear(R.id.btnUiLock)
            clear(R.id.btnLandscapeLock)
            clear(R.id.statusPill)
            clear(R.id.tvTelemetry)

            constrainWidth(R.id.btnUiLock, dp(38))
            constrainHeight(R.id.btnUiLock, dp(38))
            constrainWidth(R.id.btnLandscapeLock, dp(38))
            constrainHeight(R.id.btnLandscapeLock, dp(38))

            constrainWidth(R.id.statusPill, ConstraintSet.WRAP_CONTENT)
            constrainHeight(R.id.statusPill, dp(34))
            constrainedWidth(R.id.statusPill, true)

            constrainWidth(R.id.tvTelemetry, ConstraintSet.WRAP_CONTENT)
            constrainHeight(R.id.tvTelemetry, dp(34))
            constrainedWidth(R.id.tvTelemetry, true)

            connect(R.id.btnUiLock, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            connect(R.id.btnUiLock, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)

            connect(R.id.btnLandscapeLock, ConstraintSet.END, R.id.btnUiLock, ConstraintSet.START, dp(6))
            connect(R.id.btnLandscapeLock, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)

            connect(R.id.statusPill, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            connect(R.id.statusPill, ConstraintSet.TOP, R.id.btnUiLock, ConstraintSet.TOP)
            connect(R.id.statusPill, ConstraintSet.BOTTOM, R.id.btnUiLock, ConstraintSet.BOTTOM)
            setHorizontalBias(R.id.statusPill, 0f)

            if (isLandscape) {
                connect(R.id.statusPill, ConstraintSet.END, R.id.tvTelemetry, ConstraintSet.START, dp(8))
                connect(R.id.tvTelemetry, ConstraintSet.START, R.id.statusPill, ConstraintSet.END, dp(8))
                connect(R.id.tvTelemetry, ConstraintSet.END, R.id.btnLandscapeLock, ConstraintSet.START, dp(6))
                connect(R.id.tvTelemetry, ConstraintSet.TOP, R.id.btnLandscapeLock, ConstraintSet.TOP)
                connect(R.id.tvTelemetry, ConstraintSet.BOTTOM, R.id.btnLandscapeLock, ConstraintSet.BOTTOM)
                setHorizontalBias(R.id.tvTelemetry, 1f)
            } else {
                connect(R.id.statusPill, ConstraintSet.END, R.id.btnLandscapeLock, ConstraintSet.START, dp(6))
                connect(R.id.tvTelemetry, ConstraintSet.TOP, R.id.btnUiLock, ConstraintSet.BOTTOM, dp(6))
                connect(R.id.tvTelemetry, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
                connect(R.id.tvTelemetry, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
                setHorizontalBias(R.id.tvTelemetry, 0f)
            }

            applyTo(topTelemetryBar)
        }
    }

    private fun applyOrientationPolicy() {
        val desired = if (config.landscapeLock) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        }
        if (requestedOrientation != desired) {
            requestedOrientation = desired
        }
    }

    private fun setUiLocked(locked: Boolean) {
        uiLocked = locked
        uiLockOverlay.visibility = if (locked) View.VISIBLE else View.GONE
        applyHudVisibility()
    }

    private fun applyHudVisibility() {
        val hide = cleanView || uiLocked || isBlackout
        val v = if (hide) View.GONE else View.VISIBLE
        topScrim.visibility = v
        topTelemetryBar.visibility = v
        rightSideRail.visibility = v
        quickParamsBar.visibility = v
        if (hide) {
            activeRuler = ActiveRuler.NONE
            rulerSlider.visibility = View.GONE
            wbChipRow.visibility = View.GONE
        }
    }

    override fun onStart() {
        super.onStart()
        isStarted = true
        applyOrientationPolicy()
        displayManager.registerDisplayListener(displayListener, mainHandler)
        onDisplayRotationChanged()
        if (isBlackout) {
            updateBlackoutLabel()
            mainHandler.removeCallbacks(burnInShiftRunnable)
            mainHandler.postDelayed(burnInShiftRunnable, BURN_IN_INTERVAL_MS)
        } else {
            updateHorizonSensorState()
            if (hasCameraPermission() && previewView.isAvailable) {
                service?.cameraController?.ensurePreviewActive(previewView.surfaceTexture, config)
            }
        }
        updateVuMeterState()
        refreshHudState()
    }

    override fun onStop() {
        isStarted = false
        displayManager.unregisterDisplayListener(displayListener)
        unregisterHorizonSensor()
        mainHandler.removeCallbacks(burnInShiftRunnable)
        mainHandler.removeCallbacks(vuUpdateRunnable)
        audioUpdateScheduled.set(false)
        focusRing.animate().cancel()
        focusRing.visibility = View.GONE
        closeSideSheet()
        service?.setVuMeterEnabled(false)
        service?.cameraController?.attachPreview(null)
        if (service?.isServerRunning == false) {
            service?.cameraController?.stopCamera()
        }
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (config.landscapeLock && newConfig.orientation == Configuration.ORIENTATION_PORTRAIT) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        applyResponsiveHudLayout()
        onDisplayRotationChanged()
    }

    override fun onDestroy() {
        isStarted = false
        mainHandler.removeCallbacks(burnInShiftRunnable)
        mainHandler.removeCallbacks(vuUpdateRunnable)
        audioUpdateScheduled.set(false)
        focusRing.animate().cancel()
        unregisterHorizonSensor()
        if (bound) {
            service?.statusListener = null
            unbindService(serviceConnection)
            bound = false
        }
        super.onDestroy()
    }

    private fun updateVuMeterState() {
        val enabled = isStarted &&
            !isBlackout &&
            sideSheet.visibility != View.VISIBLE &&
            config.audio &&
            isClientConnected &&
            hasMicPermission()
        service?.setVuMeterEnabled(enabled)
        if (!enabled) {
            framingOverlay.audioLevel = 0f
        }
    }

    private fun updateHorizonSensorState() {
        val needSensor = showHorizon && isStarted && !isBlackout && sideSheet.visibility != View.VISIBLE
        if (needSensor) {
            val s = horizonSensor
            if (!horizonRegistered && s != null) {
                try {
                    horizonInitialized = false
                    horizonRegistered = sensorManager?.registerListener(this, s, HORIZON_PERIOD_US) == true
                } catch (_: Exception) {
                    horizonRegistered = false
                }
            }
        } else {
            unregisterHorizonSensor()
        }
    }

    private fun unregisterHorizonSensor() {
        if (horizonRegistered) {
            try {
                sensorManager?.unregisterListener(this)
            } catch (_: Exception) {
            }
            horizonRegistered = false
            horizonInitialized = false
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || !showHorizon || !isStarted || isBlackout || sideSheet.visibility == View.VISIBLE) return
        val vals = event.values ?: return
        if (vals.size < 2) return
        val ax = vals[0]
        val ay = vals[1]
        if (ax * ax + ay * ay < 2.25f) return
        val rawDeg = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
        val dispDeg = cachedDisplayRotDeg.toFloat()
        var delta = (rawDeg - dispDeg) % 360f
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        val target = -delta
        val smoothed = if (!horizonInitialized) {
            horizonInitialized = true
            target
        } else {
            horizonEma + HORIZON_EMA_ALPHA * (target - horizonEma)
        }
        horizonEma = smoothed
        framingOverlay.horizonAngleDeg = smoothed
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun currentDisplayId(): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display?.displayId ?: Display.DEFAULT_DISPLAY
            } else {
                Display.DEFAULT_DISPLAY
            }
        } catch (_: Exception) {
            Display.DEFAULT_DISPLAY
        }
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
        cachedDisplayRotDeg = deg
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
            displayRotationDeg = cachedDisplayRotDeg,
            centerCrop = false
        )
        previewMatrix = m
        previewView.setTransform(m)
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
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
        if (isBlackout == enable) return
        isBlackout = enable
        val lp = window.attributes
        if (enable) {
            closeSideSheet()
            unregisterHorizonSensor()
            service?.setVuMeterEnabled(false)
            framingOverlay.audioLevel = 0f
            savedBrightness = lp.screenBrightness
            lp.screenBrightness = 0.01f
            window.attributes = lp
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            service?.cameraController?.attachPreview(null)
            previewContainer.visibility = View.INVISIBLE
            applyHudVisibility()
            blackoutOverlay.visibility = View.VISIBLE
            updateBlackoutLabel()
            mainHandler.removeCallbacks(burnInShiftRunnable)
            mainHandler.postDelayed(burnInShiftRunnable, BURN_IN_INTERVAL_MS)
        } else {
            mainHandler.removeCallbacks(burnInShiftRunnable)
            lp.screenBrightness = savedBrightness
            window.attributes = lp
            updateKeepScreenOn()
            blackoutOverlay.visibility = View.GONE
            previewContainer.visibility = View.VISIBLE
            applyOrientationPolicy()
            applyHudVisibility()
            updateHorizonSensorState()
            if (hasCameraPermission() && previewView.isAvailable) {
                service?.cameraController?.ensurePreviewActive(previewView.surfaceTexture, config)
                configurePreviewTransform()
            }
            updateVuMeterState()
            refreshHudState()
        }
    }

    private fun updateBlackoutLabel() {
        val state = if (isClientConnected) "● LIVE" else if (isServerRunningCache) "● WAITING" else "IDLE"
        val bat = if (lastBatteryPct >= 0) " · ${lastBatteryPct}% · ${lastTempC.toInt()}°C" else ""
        tvBlackoutStatus.text = "$state · ${timeFmt.format(Date())}$bat\nDouble-tap to wake"
    }

    private fun updateKeepScreenOn() {
        if (keepScreenOn && !isBlackout) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun showFocusRing(x: Float, y: Float) {
        focusRing.animate().cancel()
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

    private fun updateEndpointLabel() {
        val ip = cachedLocalIp
        val text = if (ip != null) "$ip:$listenPort" else "USB :$listenPort"
        if (text != lastAppliedEndpointText) {
            lastAppliedEndpointText = text
            tvEndpoint.text = text
        }
    }

    private fun formatResShort(height: Int): String = if (height >= 2160) "4K" else "${height}p"

    private fun refreshHudState() {
        val running = service?.isServerRunning ?: isServerRunningCache
        val density = resources.displayMetrics.density

        // Core button & Tally border
        val coreState = when {
            running && isClientConnected -> 2
            running -> 1
            else -> 0
        }
        if (coreState != lastAppliedCoreState) {
            lastAppliedCoreState = coreState
            when (coreState) {
                2 -> {
                    streamCoreDrawable.cornerRadius = 7f * density
                    streamCoreDrawable.setColor(colorAlert)
                }
                1 -> {
                    streamCoreDrawable.cornerRadius = 9f * density
                    streamCoreDrawable.setColor(colorStandby)
                }
                else -> {
                    streamCoreDrawable.cornerRadius = 15f * density
                    streamCoreDrawable.setColor(colorPrimary)
                }
            }
        }

        val desiredTally = when {
            hasError -> FramingOverlayView.TallyState.ALERT
            running && isClientConnected -> FramingOverlayView.TallyState.LIVE
            running -> FramingOverlayView.TallyState.WAITING
            else -> FramingOverlayView.TallyState.IDLE
        }
        if (framingOverlay.tallyState != desiredTally) {
            framingOverlay.tallyState = desiredTally
        }

        val statusText: String
        val dotColor: Int
        when {
            hasError -> {
                statusText = "ERR"
                dotColor = colorAlert
            }
            running && isClientConnected -> {
                val tag = when (lastThermalTier) {
                    PowerPolicy.ThermalTier.SEVERE -> " · COOL!"
                    PowerPolicy.ThermalTier.MODERATE -> " · COOL"
                    PowerPolicy.ThermalTier.NONE -> ""
                }
                statusText = getString(R.string.status_connected) + tag
                dotColor = colorLive
            }
            running -> {
                statusText = getString(R.string.status_waiting)
                dotColor = colorStandby
            }
            else -> {
                statusText = getString(R.string.status_idle)
                dotColor = colorMuted
            }
        }
        if (statusText != lastAppliedStatusText) {
            lastAppliedStatusText = statusText
            tvStatus.text = statusText
        }
        if (dotColor != lastAppliedDotColor) {
            lastAppliedDotColor = dotColor
            statusDotDrawable.setColor(dotColor)
        }

        val torchActive = config.torch && !isFrontCamera
        if (torchActive != lastTorchActive) {
            lastTorchActive = torchActive
            btnTorch.imageTintList = if (torchActive) activeTint else normalTint
        }
        val aeAfLocked = config.aeLock || config.afLock
        if (aeAfLocked != lastAeAfLocked) {
            lastAeAfLocked = aeAfLocked
            btnLockAeAf.imageTintList = if (aeAfLocked) activeTint else normalTint
        }
        if (showGrid != lastGridActive) {
            lastGridActive = showGrid
            btnGrid.imageTintList = if (showGrid) activeTint else normalTint
        }
        if (config.landscapeLock != lastLandscapeLockActive) {
            lastLandscapeLockActive = config.landscapeLock
            btnLandscapeLock.imageTintList = if (config.landscapeLock) activeTint else mutedTint
        }

        val evText = if (config.ev > 0) "EV +${config.ev}" else "EV ${config.ev}"
        if (evText != lastAppliedEvText) {
            lastAppliedEvText = evText
            pillEv.text = evText
        }
        val zoomText = String.format(Locale.US, "%.1fx", config.zoom)
        if (zoomText != lastAppliedZoomText) {
            lastAppliedZoomText = zoomText
            pillZoom.text = zoomText
        }
        val wbText = "WB ${config.wb.replaceFirstChar { it.uppercase() }.take(5)}"
        if (wbText != lastAppliedWbText) {
            lastAppliedWbText = wbText
            pillWb.text = wbText
        }
        val fpsText = "${config.fps} FPS"
        if (fpsText != lastAppliedFpsText) {
            lastAppliedFpsText = fpsText
            pillFps.text = fpsText
        }

        val showVu = config.audio && isClientConnected && hasMicPermission()
        if (framingOverlay.showVuMeter != showVu) {
            framingOverlay.showVuMeter = showVu
        }
        if (!showVu) {
            framingOverlay.audioLevel = 0f
        }

        val resShort = formatResShort(config.height)
        val batStr = if (lastBatteryPct >= 0) " · ${lastBatteryPct}% · ${lastTempC.toInt()}°C" else ""
        val telemetryText = if (isClientConnected) {
            val mbps = lastStreamBitrateKbps / 1000.0
            String.format(Locale.US, "%s · %.1f fps · %.1f Mbps%s", resShort, lastFps, mbps, batStr)
        } else {
            val mbps = config.bitrateKbps / 1000.0
            String.format(Locale.US, "%s · %d fps · %.1f Mbps%s", resShort, config.fps, mbps, batStr)
        }
        if (telemetryText != lastAppliedTelemetryText) {
            lastAppliedTelemetryText = telemetryText
            tvTelemetry.text = telemetryText
        }

        updateEndpointLabel()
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
        isServerRunningCache = serverRunning
        isClientConnected = clientConnected
        lastFps = fps
        lastStreamBitrateKbps = bitrateKbps
        lastBatteryPct = batteryPct
        lastTempC = tempC
        lastThermalTier = thermalTier
        hasError = lastError != null
        if (!isStarted || isBlackout) return

        runOnUiThread {
            if (!isStarted || isBlackout || isFinishing || isDestroyed) return@runOnUiThread
            updateVuMeterState()
            refreshHudState()
        }
    }

    override fun onConfigUpdated(cfg: StreamProtocol.CameraConfig) {
        val sanitized = cfg.sanitized()
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val lockChanged = sanitized.landscapeLock != config.landscapeLock
            config = sanitized
            savePrefs()
            if (lockChanged) {
                applyOrientationPolicy()
                service?.cameraController?.setLandscapeLock(config.landscapeLock)
            }
            if (rulerSlider.visibility == View.VISIBLE) {
                when (activeRuler) {
                    ActiveRuler.EV -> rulerSlider.setCurrentValue(config.ev)
                    ActiveRuler.ZOOM -> rulerSlider.setCurrentValue((config.zoom * 10f).roundToInt())
                    ActiveRuler.NONE -> {}
                }
            }
            if (sideSheet.visibility == View.VISIBLE) {
                syncSideSheetFromConfig()
            }
            updateVuMeterState()
            if (!isBlackout) refreshHudState()
        }
    }

    override fun onCameraMetricsChanged(
        previewSize: Size,
        streamSize: Size,
        sensorOrientation: Int,
        isFrontCamera: Boolean
    ) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            this.previewBufferSize = previewSize
            this.sensorOrientation = sensorOrientation
            this.isFrontCamera = isFrontCamera
            configurePreviewTransform()
            refreshHudState()
        }
    }

    override fun onAudioLevel(level: Float) {
        if (!isStarted || isBlackout) return
        if (!config.audio && level != 0f) return
        pendingAudioBits.set(level.toRawBits())
        if (audioUpdateScheduled.compareAndSet(false, true)) {
            mainHandler.post(vuUpdateRunnable)
        }
    }

    override fun onThermalBlackoutRequested() {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (!isBlackout) {
                Toast.makeText(this, "Thermal saver enabled: OLED stealth mode", Toast.LENGTH_SHORT).show()
                setBlackoutMode(true)
            }
        }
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
        showGrid = safeBool("show_grid", false)
        showHorizon = safeBool("show_horizon", false)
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
            audio = safeBool("audio", false),
            landscapeLock = safeBool("landscape_lock", false)
        ).sanitized()
    }

    private fun savePrefs() {
        prefs.edit()
            .putInt("port", listenPort)
            .putBoolean("keep_awake", keepScreenOn)
            .putBoolean("show_grid", showGrid)
            .putBoolean("show_horizon", showHorizon)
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
            .putBoolean("landscape_lock", config.landscapeLock)
            .apply()
    }
}
