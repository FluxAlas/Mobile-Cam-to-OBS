package com.fluxalas.mobilecamtoobs

import com.fluxalas.mobilecamtoobs.camera.PreviewTransform
import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewTransformTest {

    @Test
    fun fitCenterLandscape90ZeroStretch() {
        val p = PreviewTransform.compute(
            viewW = 2400f,
            viewH = 1080f,
            bufW = 1920f,
            bufH = 1080f,
            sensorOrientation = 90,
            displayRotationDeg = 90,
            centerCrop = false
        )
        assertEquals(1080f, p.natW, 0.01f)
        assertEquals(1920f, p.natH, 0.01f)
        assertEquals(270f, p.rotateDeg, 0.01f)
        assertEquals(1920f, p.dispW, 0.01f)
        assertEquals(1080f, p.dispH, 0.01f)
        assertEquals(1.0f, p.uniformScale, 0.001f)
    }

    @Test
    fun fitCenterReverseLandscape270() {
        val p = PreviewTransform.compute(
            viewW = 2400f,
            viewH = 1080f,
            bufW = 1920f,
            bufH = 1080f,
            sensorOrientation = 90,
            displayRotationDeg = 270,
            centerCrop = false
        )
        assertEquals(90f, p.rotateDeg, 0.01f)
        assertEquals(1920f, p.dispW, 0.01f)
        assertEquals(1080f, p.dispH, 0.01f)
        assertEquals(1.0f, p.uniformScale, 0.001f)
    }

    @Test
    fun fitCenterPortrait0() {
        val p = PreviewTransform.compute(
            viewW = 1080f,
            viewH = 2400f,
            bufW = 1920f,
            bufH = 1080f,
            sensorOrientation = 90,
            displayRotationDeg = 0,
            centerCrop = false
        )
        assertEquals(0f, p.rotateDeg, 0.01f)
        assertEquals(1080f, p.dispW, 0.01f)
        assertEquals(1920f, p.dispH, 0.01f)
        assertEquals(1.0f, p.uniformScale, 0.001f)
    }

    @Test
    fun streamRotationCwStandardBackAndFront() {
        // Back sensorOrientation = 90
        assertEquals(0, PreviewTransform.computeStreamRotationCw(90, 90, isFront = false))
        assertEquals(180, PreviewTransform.computeStreamRotationCw(90, 270, isFront = false))
        assertEquals(90, PreviewTransform.computeStreamRotationCw(90, 0, isFront = false))
        assertEquals(270, PreviewTransform.computeStreamRotationCw(90, 180, isFront = false))

        // Front sensorOrientation = 270
        assertEquals(0, PreviewTransform.computeStreamRotationCw(270, 90, isFront = true))
        assertEquals(180, PreviewTransform.computeStreamRotationCw(270, 270, isFront = true))
        assertEquals(270, PreviewTransform.computeStreamRotationCw(270, 0, isFront = true))
        assertEquals(90, PreviewTransform.computeStreamRotationCw(270, 180, isFront = true))
    }

    @Test
    fun mapTouchToSensorRespectsOrientationAndMirror() {
        val (bx, by) = PreviewTransform.mapNormalizedTouchToSensor(0.2f, 0.3f, sensorOrientation = 90, isFront = false)
        assertEquals(0.3f, bx, 0.001f)
        assertEquals(0.8f, by, 0.001f)

        val (fx, fy) = PreviewTransform.mapNormalizedTouchToSensor(0.2f, 0.3f, sensorOrientation = 270, isFront = true)
        assertEquals(0.7f, fx, 0.001f)
        assertEquals(0.8f, fy, 0.001f)
    }

    @Test
    fun landscapeLockKeepsEffectiveRotationHorizontal() {
        // Unlocked: passes every orientation through
        assertEquals(0, PreviewTransform.resolveEffectiveDisplayRotation(0, 90, landscapeLock = false))
        assertEquals(90, PreviewTransform.resolveEffectiveDisplayRotation(90, 90, landscapeLock = false))
        assertEquals(180, PreviewTransform.resolveEffectiveDisplayRotation(180, 270, landscapeLock = false))
        assertEquals(270, PreviewTransform.resolveEffectiveDisplayRotation(270, 90, landscapeLock = false))

        // Locked: updates between 90 and 270, holds last landscape when tilted to 0 or 180
        assertEquals(90, PreviewTransform.resolveEffectiveDisplayRotation(90, 270, landscapeLock = true))
        assertEquals(270, PreviewTransform.resolveEffectiveDisplayRotation(270, 90, landscapeLock = true))
        assertEquals(90, PreviewTransform.resolveEffectiveDisplayRotation(0, 90, landscapeLock = true))
        assertEquals(90, PreviewTransform.resolveEffectiveDisplayRotation(180, 90, landscapeLock = true))
        assertEquals(270, PreviewTransform.resolveEffectiveDisplayRotation(0, 270, landscapeLock = true))
        assertEquals(270, PreviewTransform.resolveEffectiveDisplayRotation(180, 270, landscapeLock = true))
        // Fallback if lastLandscapeRotDeg was somehow portrait
        assertEquals(90, PreviewTransform.resolveEffectiveDisplayRotation(0, 0, landscapeLock = true))
    }

    @Test
    fun effectiveStreamRotationCwLocksLandscapeAcrossPhonesAndTablets() {
        // Back phone (sensor=90), locked: stream rotation stays in {0, 180}
        assertEquals(0, PreviewTransform.computeEffectiveStreamRotationCw(90, 90, 180, isFront = false, landscapeLock = true))
        assertEquals(180, PreviewTransform.computeEffectiveStreamRotationCw(90, 270, 0, isFront = false, landscapeLock = true))
        assertEquals(0, PreviewTransform.computeEffectiveStreamRotationCw(90, 0, 0, isFront = false, landscapeLock = true))
        assertEquals(180, PreviewTransform.computeEffectiveStreamRotationCw(90, 180, 180, isFront = false, landscapeLock = true))
        assertEquals(0, PreviewTransform.computeEffectiveStreamRotationCw(90, 0, 90, isFront = false, landscapeLock = true))

        // Front phone (sensor=270), locked
        assertEquals(0, PreviewTransform.computeEffectiveStreamRotationCw(270, 90, 180, isFront = true, landscapeLock = true))
        assertEquals(180, PreviewTransform.computeEffectiveStreamRotationCw(270, 270, 0, isFront = true, landscapeLock = true))
        assertEquals(180, PreviewTransform.computeEffectiveStreamRotationCw(270, 0, 180, isFront = true, landscapeLock = true))

        // Landscape-natural tablet (sensor=0), locked
        assertEquals(0, PreviewTransform.computeEffectiveStreamRotationCw(0, 0, 180, isFront = false, landscapeLock = true))
        assertEquals(180, PreviewTransform.computeEffectiveStreamRotationCw(0, 180, 0, isFront = false, landscapeLock = true))
        assertEquals(0, PreviewTransform.computeEffectiveStreamRotationCw(0, 90, 0, isFront = false, landscapeLock = true))
        assertEquals(180, PreviewTransform.computeEffectiveStreamRotationCw(0, 270, 180, isFront = false, landscapeLock = true))

        // Unlocked: portrait rotations pass through
        assertEquals(90, PreviewTransform.computeEffectiveStreamRotationCw(90, 0, 0, isFront = false, landscapeLock = false))
        assertEquals(270, PreviewTransform.computeEffectiveStreamRotationCw(270, 0, 0, isFront = true, landscapeLock = false))
    }
}
