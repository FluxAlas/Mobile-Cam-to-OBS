package com.fluxalas.mobilecamtoobs

import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamProtocolTest {

    @Test
    fun headerRoundTripBigEndian() {
        val raw = StreamProtocol.packHeader(
            type = StreamProtocol.PKT_VIDEO_H264,
            flags = StreamProtocol.FLAG_KEYFRAME or StreamProtocol.FLAG_CODEC_CONFIG,
            payloadLen = 123456,
            ptsUs = 0x0102030405060708L
        )
        assertEquals(StreamProtocol.HEADER_SIZE, raw.size)
        assertEquals(0x4D.toByte(), raw[0]) // 'M'
        assertEquals(0x43.toByte(), raw[1]) // 'C'
        assertEquals(0x41.toByte(), raw[2]) // 'A'
        assertEquals(0x4D.toByte(), raw[3]) // 'M'

        val hdr = StreamProtocol.unpackHeader(raw)
        assertNotNull(hdr)
        hdr!!
        assertEquals(StreamProtocol.MAGIC, hdr.magic)
        assertEquals(StreamProtocol.VERSION, hdr.version)
        assertEquals(StreamProtocol.PKT_VIDEO_H264, hdr.type)
        assertEquals(StreamProtocol.FLAG_KEYFRAME or StreamProtocol.FLAG_CODEC_CONFIG, hdr.flags)
        assertEquals(123456, hdr.payloadLen)
        assertEquals(0x0102030405060708L, hdr.ptsUs)
    }

    @Test
    fun rejectsMalformedHeader() {
        val raw = StreamProtocol.packHeader(StreamProtocol.PKT_PING, 0, 0, 42L)
        raw[0] = 0x00
        assertNull(StreamProtocol.unpackHeader(raw))

        val badVer = StreamProtocol.packHeader(StreamProtocol.PKT_PING, 0, 0, 42L)
        badVer[4] = 99
        assertNull(StreamProtocol.unpackHeader(badVer))

        val tooLarge = StreamProtocol.packHeader(
            StreamProtocol.PKT_VIDEO_H264,
            0,
            StreamProtocol.MAX_PAYLOAD_LEN + 1,
            42L
        )
        assertNull(StreamProtocol.unpackHeader(tooLarge))
    }

    @Test
    fun parseConfigureCommand() {
        val json = """
            {
              "cmd": "configure",
              "camera": "front",
              "width": 1280,
              "height": 720,
              "fps": 25,
              "bitrate_kbps": 6000,
              "codec": "hevc",
              "audio": true,
              "audio_channels": 2,
              "antibanding": "50hz",
              "ae_lock": true,
              "af_lock": false,
              "ev": -3,
              "wb": "daylight",
              "zoom": 2.5,
              "torch": true,
              "mirror": true
            }
        """.trimIndent()
        val cmd = StreamProtocol.parseControlCommand(json, StreamProtocol.CameraConfig())
        assertTrue(cmd is StreamProtocol.ControlCommand.Configure)
        val cfg = (cmd as StreamProtocol.ControlCommand.Configure).config
        assertEquals("front", cfg.camera)
        assertEquals(1280, cfg.width)
        assertEquals(720, cfg.height)
        assertEquals(25, cfg.fps)
        assertEquals(6000, cfg.bitrateKbps)
        assertEquals("hevc", cfg.codec)
        assertTrue(cfg.audio)
        assertEquals(2, cfg.audioChannels)
        assertEquals("50hz", cfg.antibanding)
        assertTrue(cfg.aeLock)
        assertEquals(-3, cfg.ev)
        assertEquals("daylight", cfg.wb)
        assertEquals(2.5f, cfg.zoom, 0.01f)
        assertTrue(cfg.torch)
        assertTrue(cfg.mirror)
    }

    @Test
    fun parseActionCommands() {
        assertTrue(
            StreamProtocol.parseControlCommand("""{"cmd":"keyframe"}""", StreamProtocol.CameraConfig())
                is StreamProtocol.ControlCommand.Keyframe
        )
        assertTrue(
            StreamProtocol.parseControlCommand("""{"cmd":"autofocus"}""", StreamProtocol.CameraConfig())
                is StreamProtocol.ControlCommand.Autofocus
        )
    }
}
