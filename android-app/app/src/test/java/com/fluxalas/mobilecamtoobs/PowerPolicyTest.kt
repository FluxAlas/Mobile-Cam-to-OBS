package com.fluxalas.mobilecamtoobs

import com.fluxalas.mobilecamtoobs.audio.AudioStreamer
import com.fluxalas.mobilecamtoobs.network.PowerPolicy
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerPolicyTest {

    @Test
    fun bitrateChangeDoesNotRestartSession() {
        val base = StreamProtocol.CameraConfig(width = 1920, height = 1080, fps = 30, bitrateKbps = 4500)
        val changedBitrate = base.copy(bitrateKbps = 8000)
        assertFalse(base.requiresSessionRestart(changedBitrate))

        assertTrue(base.requiresSessionRestart(base.copy(width = 1280, height = 720)))
        assertTrue(base.requiresSessionRestart(base.copy(fps = 60)))
        assertTrue(base.requiresSessionRestart(base.copy(codec = "hevc")))
        assertTrue(base.requiresSessionRestart(base.copy(camera = "front")))
    }

    @Test
    fun encodesOnlyWhenClientConnectedAndNotStandby() {
        assertFalse(PowerPolicy.shouldEncode(serverRunning = false, clientConnected = false, standby = false))
        assertFalse(PowerPolicy.shouldEncode(serverRunning = true, clientConnected = false, standby = false))
        assertFalse(PowerPolicy.shouldEncode(serverRunning = true, clientConnected = true, standby = true))
        assertTrue(PowerPolicy.shouldEncode(serverRunning = true, clientConnected = true, standby = false))
    }

    @Test
    fun wifiLockSkippedForUsbLoopback() {
        assertFalse(PowerPolicy.needsWifiLowLatencyLock(clientConnected = false, isLoopback = false))
        assertFalse(PowerPolicy.needsWifiLowLatencyLock(clientConnected = true, isLoopback = true))
        assertTrue(PowerPolicy.needsWifiLowLatencyLock(clientConnected = true, isLoopback = false))
    }

    @Test
    fun thermalGovernorAppliesHysteresis() {
        val t0 = PowerPolicy.computeThermalState(tempC = 35.0, androidThermalStatus = 0, currentTier = PowerPolicy.ThermalTier.NONE)
        assertEquals(PowerPolicy.ThermalTier.NONE, t0.tier)
        assertEquals(1.0f, t0.bitrateFactor, 0.001f)
        assertFalse(t0.forceBlackout)

        val t1 = PowerPolicy.computeThermalState(tempC = 40.5, androidThermalStatus = 0, currentTier = PowerPolicy.ThermalTier.NONE)
        assertEquals(PowerPolicy.ThermalTier.MODERATE, t1.tier)
        assertEquals(0.70f, t1.bitrateFactor, 0.001f)
        assertTrue(t1.forceBlackout)

        // Stay in MODERATE at 38°C (hysteresis deadband)
        val hold = PowerPolicy.computeThermalState(tempC = 38.0, androidThermalStatus = 0, currentTier = PowerPolicy.ThermalTier.MODERATE)
        assertEquals(PowerPolicy.ThermalTier.MODERATE, hold.tier)

        // Recover cleanly at <= 36°C
        val rec = PowerPolicy.computeThermalState(tempC = 35.8, androidThermalStatus = 0, currentTier = PowerPolicy.ThermalTier.MODERATE)
        assertEquals(PowerPolicy.ThermalTier.NONE, rec.tier)

        // Android thermal SEVERE (>= 3) jumps directly to SEVERE
        val sev = PowerPolicy.computeThermalState(tempC = 39.0, androidThermalStatus = 3, currentTier = PowerPolicy.ThermalTier.NONE)
        assertEquals(PowerPolicy.ThermalTier.SEVERE, sev.tier)
        assertEquals(0.55f, sev.bitrateFactor, 0.001f)
    }

    @Test
    fun rotationFlagsEncodeIntoBits3And4() {
        assertEquals(0, StreamProtocol.encodeRotationFlags(0))
        assertEquals(1 shl 3, StreamProtocol.encodeRotationFlags(90))
        assertEquals(2 shl 3, StreamProtocol.encodeRotationFlags(180))
        assertEquals(3 shl 3, StreamProtocol.encodeRotationFlags(270))
        assertEquals(0, StreamProtocol.encodeRotationFlags(360))
    }

    @Test
    fun sanitizedConfigClampsInvalidPersistedValues() {
        val dirty = StreamProtocol.CameraConfig(
            camera = "",
            width = 0,
            height = -1,
            fps = 99,
            bitrateKbps = 0,
            codec = "",
            ev = 99,
            zoom = 0f
        )
        val clean = dirty.sanitized()
        assertEquals("back", clean.camera)
        assertTrue(clean.width >= 160)
        assertTrue(clean.height >= 120)
        assertEquals(30, clean.fps)
        assertTrue(clean.bitrateKbps in 500..25000)
        assertEquals("h264", clean.codec)
        assertEquals(12, clean.ev)
        assertEquals(1.0f, clean.zoom, 0.001f)
    }

    @Test
    fun coldLaunchWarmBatteryTransitionsToModerate() {
        val state = PowerPolicy.computeThermalState(
            tempC = 41.0,
            androidThermalStatus = 0,
            currentTier = PowerPolicy.ThermalTier.NONE
        )
        assertEquals(PowerPolicy.ThermalTier.MODERATE, state.tier)
        assertEquals(0.70f, state.bitrateFactor, 0.001f)
        assertTrue(state.forceBlackout)
    }

    @Test
    fun parseLandscapeLockInConfigureCommand() {
        val json = """{"cmd":"configure","landscape_lock":true}"""
        val cmd = StreamProtocol.parseControlCommand(json, StreamProtocol.CameraConfig())
        assertTrue(cmd is StreamProtocol.ControlCommand.Configure)
        assertTrue((cmd as StreamProtocol.ControlCommand.Configure).config.landscapeLock)
    }

    @Test
    fun omittedLandscapeLockInConfigurePreservesPhoneSetting() {
        val current = StreamProtocol.CameraConfig(landscapeLock = true)
        val omitted = StreamProtocol.parseControlCommand(
            """{"cmd":"configure","width":1920,"height":1080}""",
            current
        )
        assertTrue(omitted is StreamProtocol.ControlCommand.Configure)
        assertTrue((omitted as StreamProtocol.ControlCommand.Configure).config.landscapeLock)

        val explicitFalse = StreamProtocol.parseControlCommand(
            """{"cmd":"configure","landscape_lock":false}""",
            current
        )
        assertTrue(explicitFalse is StreamProtocol.ControlCommand.Configure)
        assertFalse((explicitFalse as StreamProtocol.ControlCommand.Configure).config.landscapeLock)
    }

    @Test
    fun audioPeakLevelComputesNormalizedPcm16() {
        assertEquals(0f, AudioStreamer.computePeakLevel(ByteArray(0), 0), 0.001f)
        assertEquals(0f, AudioStreamer.computePeakLevel(byteArrayOf(0), 1), 0.001f)
        val silence = ByteArray(8)
        assertEquals(0f, AudioStreamer.computePeakLevel(silence, silence.size), 0.001f)
        // Little-endian +32767 (0xFF, 0x7F) and -32768 (0x00, 0x80)
        val fullPos = byteArrayOf(0xFF.toByte(), 0x7F.toByte(), 0x00, 0x00)
        assertEquals(1.0f, AudioStreamer.computePeakLevel(fullPos, fullPos.size), 0.01f)
        val halfNeg = byteArrayOf(0x00, 0xC0.toByte()) // -16384
        assertEquals(0.5f, AudioStreamer.computePeakLevel(halfNeg, halfNeg.size), 0.01f)
    }
}
