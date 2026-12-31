package com.fluxalas.mobilecamtoobs.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.media.MediaCodec
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import java.util.concurrent.Executor
import kotlin.math.abs

/**
 * Low-power, orientation-accurate Camera2 controller:
 * - Independent low-res preview surface (<= 960x540 while streaming)
 * - Zero-GPU stream rotation signaled in MCAM header flags bits 3-4
 * - Single reusable handler-backed Executor (no thread leaks)
 * - EIS/TNR/Edge disabled for tripod lectures
 * - Dynamic live bitrate updates without session restart
 */
class CameraController(
    context: Context,
    private val onEncodedFrame: (pktType: Byte, flags: Int, ptsUs: Long, data: ByteArray) -> Unit,
    private val onCameraMetricsChanged: (
        previewSize: Size,
        streamSize: Size,
        sensorOrientation: Int,
        isFrontCamera: Boolean
    ) -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "MCamCamera"
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val threadLock = Any()
    private var bgThread: HandlerThread? = null
    @Volatile
    private var bgHandler: Handler? = null
    private val sessionExecutor = Executor { cmd ->
        bgHandler?.post(cmd)
    }

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    private var activeCharacteristics: CameraCharacteristics? = null
    private var activeCameraId: String = "0"

    private var previewTexture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var videoEncoder: VideoEncoder? = null
    private var mjpegReader: ImageReader? = null

    @Volatile
    var currentConfig: StreamProtocol.CameraConfig = StreamProtocol.CameraConfig()
        private set

    @Volatile
    var actualSize: Size = Size(1920, 1080)
        private set

    @Volatile
    var previewSize: Size = Size(960, 540)
        private set

    @Volatile
    var sensorOrientation: Int = 90
        private set

    @Volatile
    var isFrontCamera: Boolean = false
        private set

    @Volatile
    var displayRotationDeg: Int = 90

    @Volatile
    private var bitrateFactor: Float = 1.0f

    @Volatile
    private var maxFpsOverride: Int = 60

    private var isRunning = false
    private var isStreaming = false
    private val afRestoreRunnable = Runnable { applyLiveControls() }

    private fun effectiveBitrateKbps(cfg: StreamProtocol.CameraConfig): Int =
        (cfg.bitrateKbps * bitrateFactor).toInt().coerceIn(500, 25000)

    private fun effectiveFps(cfg: StreamProtocol.CameraConfig): Int =
        minOf(cfg.fps, maxFpsOverride)

    private fun currentRotFlags(): Int {
        val rotCw = PreviewTransform.computeStreamRotationCw(
            sensorOrientation = sensorOrientation,
            displayRotationDeg = displayRotationDeg,
            isFront = isFrontCamera
        )
        return StreamProtocol.encodeRotationFlags(rotCw)
    }

    fun listCameraLabels(): List<String> {
        return try {
            cameraManager.cameraIdList.map { id ->
                val ch = cameraManager.getCameraCharacteristics(id)
                val facing = when (ch.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_FRONT -> "front"
                    CameraCharacteristics.LENS_FACING_BACK -> "back"
                    else -> "external"
                }
                "$id:$facing"
            }
        } catch (_: Exception) {
            listOf("0:back", "1:front")
        }
    }

    fun startThread() {
        synchronized(threadLock) {
            if (bgThread != null) return
            bgThread = HandlerThread("mcam-camera").also {
                it.start()
                bgHandler = Handler(it.looper)
            }
        }
    }

    fun stopThread() {
        closeCameraSync()
        val oldThread: HandlerThread?
        synchronized(threadLock) {
            oldThread = bgThread
            bgThread = null
            bgHandler = null
        }
        oldThread?.quitSafely()
        try {
            oldThread?.join(1000)
        } catch (_: InterruptedException) {
        }
    }

    fun setThermalLimits(newBitrateFactor: Float, newMaxFps: Int) {
        startThread()
        bgHandler?.post {
            val prevFps = effectiveFps(currentConfig)
            bitrateFactor = newBitrateFactor.coerceIn(0.4f, 1.0f)
            maxFpsOverride = newMaxFps.coerceIn(15, 60)
            videoEncoder?.updateBitrate(effectiveBitrateKbps(currentConfig))
            if (isRunning && effectiveFps(currentConfig) != prevFps) {
                applyLiveControls()
            }
        }
    }

    fun setDisplayRotation(rotDeg: Int) {
        displayRotationDeg = ((rotDeg % 360) + 360) % 360
    }

    fun attachPreview(surfaceTexture: SurfaceTexture?) {
        startThread()
        bgHandler?.post {
            if (previewTexture === surfaceTexture) return@post
            previewTexture = surfaceTexture
            if (!isRunning) return@post
            if (previewTexture == null && !isStreaming) {
                // Neither preview nor streaming active -> close camera completely
                closeCameraInternal()
            } else {
                recreateSession()
            }
        }
    }

    fun startCamera(config: StreamProtocol.CameraConfig, streaming: Boolean) {
        startThread()
        bgHandler?.post {
            val needReopen = !isRunning ||
                currentConfig.camera != config.camera ||
                cameraDevice == null
            val needSession = needReopen ||
                isStreaming != streaming ||
                currentConfig.requiresSessionRestart(config)

            val bitrateChanged = currentConfig.bitrateKbps != config.bitrateKbps
            currentConfig = config
            isRunning = true
            isStreaming = streaming

            if (needReopen) {
                openCameraInternal(config.camera)
            } else if (needSession) {
                recreateSession()
            } else {
                if (bitrateChanged) {
                    videoEncoder?.updateBitrate(effectiveBitrateKbps(config))
                }
                applyLiveControls()
            }
        }
    }

    fun updateConfig(config: StreamProtocol.CameraConfig) {
        startThread()
        bgHandler?.post {
            val prev = currentConfig
            currentConfig = config
            if (!isRunning) return@post

            when {
                prev.camera != config.camera || cameraDevice == null -> openCameraInternal(config.camera)
                prev.requiresSessionRestart(config) -> recreateSession()
                else -> {
                    if (prev.bitrateKbps != config.bitrateKbps) {
                        videoEncoder?.updateBitrate(effectiveBitrateKbps(config))
                    }
                    applyLiveControls()
                }
            }
        }
    }

    fun setStreaming(streaming: Boolean) {
        startThread()
        bgHandler?.post {
            if (isStreaming == streaming) return@post
            isStreaming = streaming
            if (!isStreaming && previewTexture == null) {
                isRunning = false
                closeCameraInternal()
            } else if (streaming && cameraDevice == null) {
                isRunning = true
                openCameraInternal(currentConfig.camera)
            } else if (isRunning) {
                recreateSession()
            }
        }
    }

    fun stopCamera() {
        bgHandler?.post {
            bgHandler?.removeCallbacks(afRestoreRunnable)
            isRunning = false
            isStreaming = false
            closeCameraInternal()
        }
    }

    fun requestKeyFrame() {
        bgHandler?.post {
            videoEncoder?.requestKeyFrame()
        }
    }

    /**
     * Trigger AF/AE around normalized natural-orientation preview coords (uNat, vNat).
     * Holds AF_MODE_AUTO for 1.5s so focus converges instead of immediately cancelling.
     */
    fun triggerAutoFocus(uNat: Float = 0.5f, vNat: Float = 0.5f) {
        bgHandler?.post {
            val builder = previewRequestBuilder ?: return@post
            val session = captureSession ?: return@post
            val chars = activeCharacteristics ?: return@post
            try {
                val (sx, sy) = PreviewTransform.mapNormalizedTouchToSensor(
                    uNat = uNat.coerceIn(0f, 1f),
                    vNat = vNat.coerceIn(0f, 1f),
                    sensorOrientation = sensorOrientation,
                    isFront = isFrontCamera
                )
                val maxAf = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
                val activeRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                if (maxAf > 0 && activeRect != null) {
                    val z = currentConfig.zoom.coerceIn(1.0f, 5.0f)
                    val zoomW = activeRect.width() / z
                    val zoomH = activeRect.height() / z
                    val bufAspect = actualSize.width.toFloat() / actualSize.height.toFloat()
                    val visW: Float
                    val visH: Float
                    if (zoomW / zoomH > bufAspect) {
                        visH = zoomH
                        visW = zoomH * bufAspect
                    } else {
                        visW = zoomW
                        visH = zoomW / bufAspect
                    }
                    val visLeft = activeRect.centerX() - visW / 2f
                    val visTop = activeRect.centerY() - visH / 2f

                    val cx = (visLeft + sx * visW).toInt()
                    val cy = (visTop + sy * visH).toInt()
                    val rw = (visW / 6f).toInt().coerceAtLeast(1)
                    val rh = (visH / 6f).toInt().coerceAtLeast(1)
                    val left = (cx - rw / 2).coerceIn(0, activeRect.width() - rw)
                    val top = (cy - rh / 2).coerceIn(0, activeRect.height() - rh)
                    val mr = MeteringRectangle(Rect(left, top, left + rw, top + rh), MeteringRectangle.METERING_WEIGHT_MAX)
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(mr))
                    builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(mr))
                }
                bgHandler?.removeCallbacks(afRestoreRunnable)
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                session.capture(builder.build(), null, bgHandler)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                session.setRepeatingRequest(builder.build(), null, bgHandler)
                if (!currentConfig.afLock) {
                    bgHandler?.postDelayed(afRestoreRunnable, 1500L)
                }
            } catch (e: Exception) {
                Log.w(TAG, "AF trigger failed: ${e.message}")
            }
        }
    }

    private fun resolveCameraId(spec: String): String {
        val ids = cameraManager.cameraIdList
        if (ids.isEmpty()) return "0"
        if (ids.contains(spec)) return spec

        val targetFacing = when {
            spec.equals("front", ignoreCase = true) -> CameraCharacteristics.LENS_FACING_FRONT
            spec.equals("back", ignoreCase = true) -> CameraCharacteristics.LENS_FACING_BACK
            else -> CameraCharacteristics.LENS_FACING_BACK
        }
        for (id in ids) {
            val ch = cameraManager.getCameraCharacteristics(id)
            if (ch.get(CameraCharacteristics.LENS_FACING) == targetFacing) {
                return id
            }
        }
        return ids[0]
    }

    private fun pickClosestSize(
        chars: CameraCharacteristics,
        reqW: Int,
        reqH: Int,
        isMjpeg: Boolean,
        forPreview: Boolean = false
    ): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return Size(1280, 720)
        val sizes: Array<Size> = when {
            forPreview -> map.getOutputSizes(SurfaceTexture::class.java) ?: return Size(960, 540)
            isMjpeg -> map.getOutputSizes(ImageFormat.JPEG) ?: return Size(1280, 720)
            else -> {
                val encSizes = map.getOutputSizes(MediaCodec::class.java)
                val texSizes = map.getOutputSizes(SurfaceTexture::class.java)
                if (encSizes != null && texSizes != null) {
                    val texSet = texSizes.toSet()
                    val both = encSizes.filter { texSet.contains(it) }.toTypedArray()
                    if (both.isNotEmpty()) both else encSizes
                } else {
                    encSizes ?: texSizes ?: return Size(1280, 720)
                }
            }
        }

        val targetAspect = reqW.toFloat() / reqH.toFloat()
        if (!forPreview) {
            sizes.firstOrNull { it.width == reqW && it.height == reqH }?.let { return it }
        }

        return sizes.minByOrNull { s ->
            val aspectErr = abs((s.width.toFloat() / s.height.toFloat()) - targetAspect) * 4000f
            val sizeErr = abs(s.width - reqW) + abs(s.height - reqH)
            val overPenalty = if (forPreview && (s.width > reqW || s.height > reqH)) 1500f else 0f
            aspectErr + sizeErr + overPenalty
        } ?: Size(if (forPreview) 960 else 1280, if (forPreview) 540 else 720)
    }

    private fun pickFpsRange(chars: CameraCharacteristics, reqFps: Int, streaming: Boolean): Range<Int>? {
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: return null
        if (!streaming) {
            // Allow lower frame rate during idle preview to save ISP & sensor power
            ranges.filter { it.upper <= minOf(30, reqFps) && it.lower <= 15 }
                .maxByOrNull { it.upper }?.let { return it }
        }
        ranges.firstOrNull { it.lower == reqFps && it.upper == reqFps }?.let { return it }
        ranges.filter { it.upper == reqFps }.maxByOrNull { it.lower }?.let { return it }
        return ranges.minByOrNull { abs(it.upper - reqFps) * 10 + abs(it.lower - reqFps) }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraInternal(cameraSpec: String) {
        closeCameraInternal()
        try {
            activeCameraId = resolveCameraId(cameraSpec)
            val chars = cameraManager.getCameraCharacteristics(activeCameraId)
            activeCharacteristics = chars
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            isFrontCamera = chars.get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_FRONT

            cameraManager.openCamera(activeCameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!isRunning) {
                        try {
                            camera.close()
                        } catch (_: Exception) {
                        }
                        return
                    }
                    cameraDevice = camera
                    recreateSession()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    try {
                        closeCameraInternal()
                    } catch (_: Exception) {
                    }
                    try {
                        camera.close()
                    } catch (_: Exception) {
                    }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    try {
                        closeCameraInternal()
                    } catch (_: Exception) {
                    }
                    try {
                        camera.close()
                    } catch (_: Exception) {
                    }
                    onError("Camera error code $error")
                }
            }, bgHandler)
        } catch (e: Exception) {
            Log.e(TAG, "openCamera failed: ${e.message}", e)
            onError("Failed to open camera: ${e.message}")
        }
    }

    private fun closeSessionAndEncoders() {
        bgHandler?.removeCallbacks(afRestoreRunnable)
        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null
        previewRequestBuilder = null

        videoEncoder?.stop()
        videoEncoder = null

        try {
            mjpegReader?.close()
        } catch (_: Exception) {
        }
        mjpegReader = null

        try {
            previewSurface?.release()
        } catch (_: Exception) {
        }
        previewSurface = null
    }

    private fun closeCameraInternal() {
        closeSessionAndEncoders()
        try {
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        cameraDevice = null
    }

    private fun closeCameraSync() {
        val h = bgHandler ?: run {
            closeCameraInternal()
            return
        }
        val lock = Object()
        var done = false
        h.post {
            closeCameraInternal()
            synchronized(lock) {
                done = true
                lock.notifyAll()
            }
        }
        synchronized(lock) {
            val end = System.currentTimeMillis() + 1500
            while (!done && System.currentTimeMillis() < end) {
                try {
                    lock.wait(200)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun recreateSession() {
        val dev = cameraDevice ?: return
        val chars = activeCharacteristics ?: return
        closeSessionAndEncoders()

        try {
            val cfg = currentConfig
            val useMjpeg = cfg.codec.equals("mjpeg", ignoreCase = true)
            val streamSize = pickClosestSize(chars, cfg.width, cfg.height, useMjpeg, forPreview = false)
            actualSize = streamSize

            // Independent lower-resolution preview surface cuts ISP scaler & GPU cost significantly
            val maxPrevW = if (isStreaming) 960 else 1280
            val maxPrevH = if (isStreaming) 540 else 720
            val pSize = pickClosestSize(
                chars,
                minOf(streamSize.width, maxPrevW),
                minOf(streamSize.height, maxPrevH),
                isMjpeg = false,
                forPreview = true
            )
            previewSize = pSize
            onCameraMetricsChanged(pSize, streamSize, sensorOrientation, isFrontCamera)

            val surfaces = mutableListOf<Surface>()
            val targetSurfaces = mutableListOf<Surface>()

            previewTexture?.let { st ->
                if (!st.isReleased) {
                    st.setDefaultBufferSize(pSize.width, pSize.height)
                    val ps = Surface(st)
                    previewSurface = ps
                    surfaces.add(ps)
                    targetSurfaces.add(ps)
                } else {
                    previewTexture = null
                }
            }

            if (isStreaming) {
                if (useMjpeg) {
                    val reader = ImageReader.newInstance(streamSize.width, streamSize.height, ImageFormat.JPEG, 3)
                    reader.setOnImageAvailableListener({ r ->
                        val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                        try {
                            val buf = img.planes[0].buffer
                            val jpeg = ByteArray(buf.remaining())
                            buf.get(jpeg)
                            val ptsUs = SystemClock.elapsedRealtimeNanos() / 1000L
                            onEncodedFrame(
                                StreamProtocol.PKT_VIDEO_MJPEG,
                                StreamProtocol.FLAG_KEYFRAME or currentRotFlags(),
                                ptsUs,
                                jpeg
                            )
                        } finally {
                            img.close()
                        }
                    }, bgHandler)
                    mjpegReader = reader
                    surfaces.add(reader.surface)
                    targetSurfaces.add(reader.surface)
                } else {
                    val enc = VideoEncoder(
                        width = streamSize.width,
                        height = streamSize.height,
                        fps = effectiveFps(cfg),
                        bitrateKbps = effectiveBitrateKbps(cfg),
                        codecName = cfg.codec,
                        onFrame = { pktType, flags, ptsUs, data ->
                            onEncodedFrame(pktType, flags or currentRotFlags(), ptsUs, data)
                        }
                    )
                    if (enc.start()) {
                        videoEncoder = enc
                        enc.inputSurface?.let { es ->
                            surfaces.add(es)
                            targetSurfaces.add(es)
                        }
                    } else {
                        onError("Hardware encoder failed for ${cfg.codec} ${streamSize.width}x${streamSize.height}")
                    }
                }
            }

            if (surfaces.isEmpty()) return

            val template = if (isStreaming) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
            val builder = dev.createCaptureRequest(template)
            targetSurfaces.forEach { builder.addTarget(it) }
            previewRequestBuilder = builder

            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (!isRunning || cameraDevice == null) {
                        try {
                            session.close()
                        } catch (_: Exception) {
                        }
                        return
                    }
                    captureSession = session
                    applyLiveControls()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    onError("Camera session configuration failed")
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val configs = surfaces.map { OutputConfiguration(it) }
                val sessCfg = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    configs,
                    sessionExecutor,
                    callback
                )
                dev.createCaptureSession(sessCfg)
            } else {
                @Suppress("DEPRECATION")
                dev.createCaptureSession(surfaces, callback, bgHandler)
            }
        } catch (e: Exception) {
            Log.e(TAG, "recreateSession failed: ${e.message}", e)
            closeSessionAndEncoders()
            onError("Session error: ${e.message}")
        }
    }

    private fun applyLiveControls() {
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        val chars = activeCharacteristics ?: return
        val cfg = currentConfig

        try {
            // FPS range (variable/lower when idle preview)
            pickFpsRange(chars, effectiveFps(cfg), isStreaming)?.let {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
            }

            // Disable heavy EIS/TNR/Edge Enhancement only when advertised by HAL
            val availStab = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            if (availStab != null && availStab.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)) {
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                )
            }
            val availNr = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
            if (availNr != null && availNr.contains(CameraMetadata.NOISE_REDUCTION_MODE_FAST)) {
                builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_FAST)
            }
            val availEdge = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
            if (availEdge != null && availEdge.contains(CameraMetadata.EDGE_MODE_FAST)) {
                builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_FAST)
            }

            // Anti-banding (50Hz prevents flicker under Iran/EU lights)
            val abMode = when (cfg.antibanding) {
                "50hz" -> CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_50HZ
                "60hz" -> CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_60HZ
                "off" -> CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_OFF
                else -> CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO
            }
            val availAb = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)
            if (availAb != null && availAb.contains(abMode)) {
                builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, abMode)
            }

            // AE Lock & Exposure Compensation (EV)
            if (chars.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true) {
                builder.set(CaptureRequest.CONTROL_AE_LOCK, cfg.aeLock)
            }
            val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            if (evRange != null) {
                val clampedEv = cfg.ev.coerceIn(evRange.lower, evRange.upper)
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clampedEv)
            }

            // AF Lock vs Continuous Video AF (only if supported by HAL)
            val afMode = if (cfg.afLock) {
                CaptureRequest.CONTROL_AF_MODE_OFF
            } else {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            }
            val availAf = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            if (availAf != null && availAf.contains(afMode)) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
            }

            // White Balance
            val awbMode = when (cfg.wb) {
                "daylight" -> CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT
                "cloudy" -> CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
                "tungsten", "incandescent" -> CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT
                "fluorescent" -> CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT
                "warm_fluorescent" -> CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT
                else -> CaptureRequest.CONTROL_AWB_MODE_AUTO
            }
            val availAwb = chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
            if (availAwb != null && availAwb.contains(awbMode)) {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, awbMode)
            }

            // Zoom
            val z = cfg.zoom.coerceIn(1.0f, 5.0f)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val zRange = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                if (zRange != null) {
                    builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, z.coerceIn(zRange.lower, zRange.upper))
                }
            } else {
                val activeRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                if (activeRect != null) {
                    val cropW = (activeRect.width() / z).toInt()
                    val cropH = (activeRect.height() / z).toInt()
                    val dx = (activeRect.width() - cropW) / 2
                    val dy = (activeRect.height() - cropH) / 2
                    builder.set(
                        CaptureRequest.SCALER_CROP_REGION,
                        Rect(dx, dy, dx + cropW, dy + cropH)
                    )
                }
            }

            // Torch LED
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            if (hasFlash) {
                builder.set(
                    CaptureRequest.FLASH_MODE,
                    if (cfg.torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
                )
            }

            if (cfg.codec.equals("mjpeg", ignoreCase = true)) {
                builder.set(CaptureRequest.JPEG_QUALITY, 82.toByte())
            }

            session.setRepeatingRequest(builder.build(), null, bgHandler)
        } catch (e: Exception) {
            Log.w(TAG, "applyLiveControls failed: ${e.message}")
        }
    }
}
