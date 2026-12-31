package com.fluxalas.mobilecamtoobs.camera

import android.graphics.Matrix

/**
 * Pure JVM geometry helpers for zero-stretch, orientation-accurate Camera2
 * TextureView transforms, tap-to-focus coordinate mapping, and zero-GPU
 * stream rotation metadata for OBS.
 */
object PreviewTransform {

    data class TransformParams(
        val natW: Float,
        val natH: Float,
        val dispW: Float,
        val dispH: Float,
        val rotateDeg: Float,
        val uniformScale: Float,
        val preScaleX: Float,
        val preScaleY: Float
    )

    fun compute(
        viewW: Float,
        viewH: Float,
        bufW: Float,
        bufH: Float,
        sensorOrientation: Int,
        displayRotationDeg: Int,
        centerCrop: Boolean = false
    ): TransformParams {
        val normSensor = ((sensorOrientation % 360) + 360) % 360
        val normDisp = ((displayRotationDeg % 360) + 360) % 360

        val sensorSwapped = (normSensor == 90 || normSensor == 270)
        val natW = if (sensorSwapped) bufH else bufW
        val natH = if (sensorSwapped) bufW else bufH

        val rotateDeg = ((360 - normDisp) % 360).toFloat()

        val displaySwapped = (normDisp == 90 || normDisp == 270)
        val dispW = if (displaySwapped) natH else natW
        val dispH = if (displaySwapped) natW else natH

        val scaleX = viewW / dispW
        val scaleY = viewH / dispH
        val uniformScale = if (centerCrop) maxOf(scaleX, scaleY) else minOf(scaleX, scaleY)

        return TransformParams(
            natW = natW,
            natH = natH,
            dispW = dispW,
            dispH = dispH,
            rotateDeg = rotateDeg,
            uniformScale = uniformScale,
            preScaleX = natW / viewW,
            preScaleY = natH / viewH
        )
    }

    fun buildMatrix(
        viewW: Float,
        viewH: Float,
        bufW: Float,
        bufH: Float,
        sensorOrientation: Int,
        displayRotationDeg: Int,
        centerCrop: Boolean = false
    ): Matrix {
        val p = compute(viewW, viewH, bufW, bufH, sensorOrientation, displayRotationDeg, centerCrop)
        val cx = viewW / 2f
        val cy = viewH / 2f
        return Matrix().apply {
            setScale(p.preScaleX, p.preScaleY, cx, cy)
            postRotate(p.rotateDeg, cx, cy)
            postScale(p.uniformScale, p.uniformScale, cx, cy)
        }
    }

    /**
     * Resolve effective display rotation respecting landscapeLock.
     * When locked, updates smoothly between 90° and 270° landscape orientations
     * and ignores portrait tilts (0° / 180°), keeping lastLandscapeRotDeg (default 90°).
     */
    fun resolveEffectiveDisplayRotation(
        currentDisplayRotDeg: Int,
        lastLandscapeRotDeg: Int,
        landscapeLock: Boolean
    ): Int {
        val normCur = ((currentDisplayRotDeg % 360) + 360) % 360
        if (!landscapeLock) return normCur
        if (normCur == 90 || normCur == 270) return normCur
        val normLast = ((lastLandscapeRotDeg % 360) + 360) % 360
        return if (normLast == 90 || normLast == 270) normLast else 90
    }

    /**
     * Clockwise rotation (0, 90, 180, or 270) needed on the OBS host to render
     * the raw physical MediaCodec/ImageReader sensor buffer upright.
     */
    fun computeStreamRotationCw(
        sensorOrientation: Int,
        displayRotationDeg: Int,
        isFront: Boolean
    ): Int {
        val normSensor = ((sensorOrientation % 360) + 360) % 360
        val normDisp = ((displayRotationDeg % 360) + 360) % 360
        val raw = if (isFront) {
            (normSensor + normDisp) % 360
        } else {
            (normSensor - normDisp + 360) % 360
        }
        return when (raw) {
            90, 180, 270 -> raw
            else -> 0
        }
    }

    /**
     * Effective clockwise rotation (0, 90, 180, or 270) applied to the raw
     * sensor stream on OBS. When [landscapeLock] is true, output is clamped
     * directly to {0, 180} so Camera2 W>H buffers stay landscape on BOTH
     * portrait-natural phones and landscape-natural tablets/foldables.
     */
    fun computeEffectiveStreamRotationCw(
        sensorOrientation: Int,
        displayRotationDeg: Int,
        lastLandscapeStreamRotCw: Int,
        isFront: Boolean,
        landscapeLock: Boolean
    ): Int {
        val raw = computeStreamRotationCw(sensorOrientation, displayRotationDeg, isFront)
        if (!landscapeLock) return raw
        if (raw == 0 || raw == 180) return raw
        return if (lastLandscapeStreamRotCw == 180) 180 else 0
    }

    /**
     * Map normalized natural-orientation (ROTATION_0) preview coordinates
     * (uNat, vNat) in [0, 1] into normalized raw sensor buffer coordinates (sx, sy).
     */
    fun mapNormalizedTouchToSensor(
        uNat: Float,
        vNat: Float,
        sensorOrientation: Int,
        isFront: Boolean
    ): Pair<Float, Float> {
        val u = if (isFront) 1f - uNat else uNat
        val v = vNat
        return when (((sensorOrientation % 360) + 360) % 360) {
            90 -> v to (1f - u)
            180 -> (1f - u) to (1f - v)
            270 -> (1f - v) to u
            else -> u to v
        }
    }
}
