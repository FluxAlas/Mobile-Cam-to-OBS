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
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Complete Camera2 controller driving both live TextureView preview and
 * hardware H.264/H.265 MediaCodec encoder (or JPEG ImageReader for MJPEG).
 */
class CameraController(
    private val context: Context,
    private val onEncodedFrame: (pktType: Byte, flags: Int, ptsUs: Long, data: ByteArray) -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "MCamCamera"
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null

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

    private var isRunning = false
    private var isStreaming = false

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
        if (bgThread != null) return
        bgThread = HandlerThread("mcam-camera").also {
            it.start()
            bgHandler = Handler(it.looper)
        }
    }

    fun stopThread() {
        closeCameraSync()
        bgThread?.quitSafely()
        try {
            bgThread?.join(1000)
        } catch (_: InterruptedException) {
        }
        bgThread = null
        bgHandler = null
    }

    fun attachPreview(surfaceTexture: SurfaceTexture?) {
        startThread()
        bgHandler?.post {
            previewTexture = surfaceTexture
            if (isRunning) {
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

            currentConfig = config
            isRunning = true
            isStreaming = streaming

            if (needReopen) {
                openCameraInternal(config.camera)
            } else if (needSession) {
                recreateSession()
            } else {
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
                else -> applyLiveControls()
            }
        }
    }

    fun setStreaming(streaming: Boolean) {
        startThread()
        bgHandler?.post {
            if (isStreaming == streaming) return@post
            isStreaming = streaming
            if (isRunning) {
                recreateSession()
            }
        }
    }

    fun stopCamera() {
        bgHandler?.post {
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

    fun triggerAutoFocus(normX: Float = 0.5f, normY: Float = 0.5f) {
        bgHandler?.post {
            val builder = previewRequestBuilder ?: return@post
            val session = captureSession ?: return@post
            val chars = activeCharacteristics ?: return@post
            try {
                val maxAf = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
                val activeRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                if (maxAf > 0 && activeRect != null) {
                    val cx = (normX.coerceIn(0.05f, 0.95f) * activeRect.width()).toInt()
                    val cy = (normY.coerceIn(0.05f, 0.95f) * activeRect.height()).toInt()
                    val rw = activeRect.width() / 6
                    val rh = activeRect.height() / 6
                    val left = (cx - rw / 2).coerceIn(0, activeRect.width() - rw)
                    val top = (cy - rh / 2).coerceIn(0, activeRect.height() - rh)
                    val rect = Rect(left, top, left + rw, top + rh)
                    val mr = MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX)
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(mr))
                    builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(mr))
                }
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                session.capture(builder.build(), null, bgHandler)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                applyLiveControls()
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

    private fun pickClosestSize(chars: CameraCharacteristics, reqW: Int, reqH: Int, isMjpeg: Boolean): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return Size(1280, 720)
        val fmt = if (isMjpeg) ImageFormat.JPEG else SurfaceTexture::class.java
        val sizes = if (isMjpeg) {
            map.getOutputSizes(ImageFormat.JPEG)
        } else {
            map.getOutputSizes(SurfaceTexture::class.java)
        } ?: return Size(1280, 720)

        val exact = sizes.firstOrNull { it.width == reqW && it.height == reqH }
        if (exact != null) return exact

        return sizes.minByOrNull { s ->
            abs(s.width - reqW) * 2 + abs(s.height - reqH) * 2 +
                if (s.width * s.height > reqW * reqH) 500 else 0
        } ?: Size(1280, 720)
    }

    private fun pickFpsRange(chars: CameraCharacteristics, reqFps: Int): Range<Int>? {
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: return null
        // Prefer exact locked range [fps, fps] for steady anti-flicker framing
        ranges.firstOrNull { it.lower == reqFps && it.upper == reqFps }?.let { return it }
        // Next prefer upper == reqFps with highest lower
        ranges.filter { it.upper == reqFps }.maxByOrNull { it.lower }?.let { return it }
        // Closest upper <= reqFps or smallest diff
        return ranges.minByOrNull { abs(it.upper - reqFps) * 10 + abs(it.lower - reqFps) }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraInternal(cameraSpec: String) {
        closeCameraInternal()
        try {
            activeCameraId = resolveCameraId(cameraSpec)
            activeCharacteristics = cameraManager.getCameraCharacteristics(activeCameraId)
            cameraManager.openCamera(activeCameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    recreateSession()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    onError("Camera error code $error")
                }
            }, bgHandler)
        } catch (e: Exception) {
            Log.e(TAG, "openCamera failed: ${e.message}", e)
            onError("Failed to open camera: ${e.message}")
        }
    }

    private fun closeSessionAndEncoders() {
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

        val cfg = currentConfig
        val useMjpeg = cfg.codec.equals("mjpeg", ignoreCase = true)
        val size = pickClosestSize(chars, cfg.width, cfg.height, useMjpeg)
        actualSize = size

        val surfaces = mutableListOf<Surface>()
        val targetSurfaces = mutableListOf<Surface>()

        previewTexture?.let { st ->
            st.setDefaultBufferSize(size.width, size.height)
            val ps = Surface(st)
            previewSurface = ps
            surfaces.add(ps)
            targetSurfaces.add(ps)
        }

        if (isStreaming) {
            if (useMjpeg) {
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 3)
                reader.setOnImageAvailableListener({ r ->
                    val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                    try {
                        val buf = img.planes[0].buffer
                        val jpeg = ByteArray(buf.remaining())
                        buf.get(jpeg)
                        val ptsUs = SystemClock.elapsedRealtimeNanos() / 1000L
                        onEncodedFrame(
                            StreamProtocol.PKT_VIDEO_MJPEG,
                            StreamProtocol.FLAG_KEYFRAME,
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
                    width = size.width,
                    height = size.height,
                    fps = cfg.fps,
                    bitrateKbps = cfg.bitrateKbps,
                    codecName = cfg.codec,
                    onFrame = onEncodedFrame
                )
                if (enc.start()) {
                    videoEncoder = enc
                    enc.inputSurface?.let { es ->
                        surfaces.add(es)
                        targetSurfaces.add(es)
                    }
                } else {
                    onError("Hardware encoder failed for ${cfg.codec} ${size.width}x${size.height}")
                }
            }
        }

        if (surfaces.isEmpty()) return

        try {
            val template = if (isStreaming) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
            val builder = dev.createCaptureRequest(template)
            targetSurfaces.forEach { builder.addTarget(it) }
            previewRequestBuilder = builder

            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (cameraDevice == null) return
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
                    Executors.newSingleThreadExecutor(),
                    callback
                )
                dev.createCaptureSession(sessCfg)
            } else {
                @Suppress("DEPRECATION")
                dev.createCaptureSession(surfaces, callback, bgHandler)
            }
        } catch (e: Exception) {
            Log.e(TAG, "recreateSession failed: ${e.message}", e)
            onError("Session error: ${e.message}")
        }
    }

    private fun applyLiveControls() {
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        val chars = activeCharacteristics ?: return
        val cfg = currentConfig

        try {
            // FPS range
            pickFpsRange(chars, cfg.fps)?.let {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
            }

            // Anti-banding (50Hz prevents flicker under Iran/EU lights)
            val abMode = when (cfg.antibanding) {
                "50hz" -> CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_50HZ
                "60hz" -> CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_60HZ
                "off" -> CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_OFF
                else -> CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO
            }
            val availAb = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)
            if (availAb == null || availAb.contains(abMode)) {
                builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, abMode)
            }

            // AE Lock & Exposure Compensation (EV)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, cfg.aeLock)
            val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            if (evRange != null) {
                val clampedEv = cfg.ev.coerceIn(evRange.lower, evRange.upper)
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clampedEv)
            }

            // AF Lock vs Continuous Video AF
            if (cfg.afLock) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            } else {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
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
            if (availAwb == null || availAwb.contains(awbMode)) {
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
