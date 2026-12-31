package com.fluxalas.mobilecamtoobs.protocol

import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object StreamProtocol {
    const val MAGIC: Int = 0x4D43414D // "MCAM"
    const val VERSION: Byte = 1
    const val HEADER_SIZE: Int = 20
    const val MAX_PAYLOAD_LEN: Int = 8 * 1024 * 1024

    const val DEFAULT_PORT: Int = 47470
    const val DISCOVERY_PORT: Int = 47471

    const val PKT_VIDEO_H264: Byte = 0x01
    const val PKT_VIDEO_HEVC: Byte = 0x02
    const val PKT_VIDEO_MJPEG: Byte = 0x03
    const val PKT_AUDIO_PCM16: Byte = 0x10
    const val PKT_CONTROL_JSON: Byte = 0x20
    const val PKT_PING: Byte = 0x30
    const val PKT_PONG: Byte = 0x31

    const val FLAG_KEYFRAME: Int = 1 shl 0
    const val FLAG_CODEC_CONFIG: Int = 1 shl 1
    const val FLAG_MIRRORED: Int = 1 shl 2
    const val FLAG_ROT_SHIFT: Int = 3
    const val FLAG_ROT_MASK: Int = 0x3 shl FLAG_ROT_SHIFT
    const val FLAG_CH_MASK: Int = 0x0003

    fun encodeRotationFlags(streamRotCw: Int): Int {
        val norm = ((streamRotCw % 360) + 360) % 360
        val step = when (norm) {
            90 -> 1
            180 -> 2
            270 -> 3
            else -> 0
        }
        return (step shl FLAG_ROT_SHIFT) and FLAG_ROT_MASK
    }

    data class PacketHeader(
        val magic: Int,
        val version: Byte,
        val type: Byte,
        val flags: Int,
        val payloadLen: Int,
        val ptsUs: Long
    )

    data class Packet(
        val header: PacketHeader,
        val payload: ByteArray
    )

    data class CameraConfig(
        val camera: String = "back",
        val width: Int = 1920,
        val height: Int = 1080,
        val fps: Int = 30,
        val bitrateKbps: Int = 4500,
        val codec: String = "h264",
        val audio: Boolean = false,
        val audioRate: Int = 48000,
        val audioChannels: Int = 1,
        val antibanding: String = "50hz",
        val aeLock: Boolean = false,
        val afLock: Boolean = false,
        val ev: Int = 0,
        val wb: String = "auto",
        val zoom: Float = 1.0f,
        val torch: Boolean = false,
        val rotation: Int = 0,
        val mirror: Boolean = false,
        val landscapeLock: Boolean = false
    ) {
        fun sanitized(): CameraConfig {
            return copy(
                camera = camera.ifBlank { "back" },
                width = width.coerceIn(160, 4096),
                height = height.coerceIn(120, 2160),
                fps = if (fps == 25 || fps == 30 || fps == 60) fps else 30,
                bitrateKbps = bitrateKbps.coerceIn(500, 25000),
                codec = codec.lowercase().ifBlank { "h264" }.let {
                    if (it == "h264" || it == "hevc" || it == "h265" || it == "mjpeg") it else "h264"
                },
                audioRate = if (audioRate > 0) audioRate else 48000,
                audioChannels = if (audioChannels == 2) 2 else 1,
                antibanding = antibanding.lowercase().ifBlank { "50hz" },
                ev = ev.coerceIn(-12, 12),
                wb = wb.lowercase().ifBlank { "auto" },
                zoom = if (zoom.isFinite()) zoom.coerceIn(1.0f, 5.0f) else 1.0f
            )
        }

        /**
         * Bitrate is intentionally excluded: live bitrate updates use
         * MediaCodec PARAMETER_KEY_VIDEO_BITRATE without restarting Camera2.
         */
        fun requiresSessionRestart(other: CameraConfig): Boolean {
            return camera != other.camera ||
                width != other.width ||
                height != other.height ||
                fps != other.fps ||
                codec != other.codec
        }
    }

    sealed class ControlCommand {
        data class Configure(val config: CameraConfig) : ControlCommand()
        object Keyframe : ControlCommand()
        object Autofocus : ControlCommand()
        data class Unknown(val raw: String) : ControlCommand()
    }

    fun packHeader(
        type: Byte,
        flags: Int,
        payloadLen: Int,
        ptsUs: Long,
        out: ByteArray = ByteArray(HEADER_SIZE)
    ): ByteArray {
        val bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(MAGIC)
        bb.put(VERSION)
        bb.put(type)
        bb.putShort((flags and 0xFFFF).toShort())
        bb.putInt(payloadLen)
        bb.putLong(ptsUs)
        return out
    }

    fun unpackHeader(input: ByteArray): PacketHeader? {
        if (input.size < HEADER_SIZE) return null
        val bb = ByteBuffer.wrap(input, 0, HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        val magic = bb.int
        val version = bb.get()
        val type = bb.get()
        val flags = bb.short.toInt() and 0xFFFF
        val payloadLen = bb.int
        val ptsUs = bb.long
        if (magic != MAGIC || version != VERSION || payloadLen < 0 || payloadLen > MAX_PAYLOAD_LEN) {
            return null
        }
        return PacketHeader(magic, version, type, flags, payloadLen, ptsUs)
    }

    @Throws(IOException::class)
    fun writePacket(
        out: OutputStream,
        type: Byte,
        flags: Int,
        ptsUs: Long,
        payload: ByteArray?,
        length: Int = payload?.size ?: 0,
        reusableHeaderBuf: ByteArray? = null,
        flush: Boolean = true
    ) {
        if (length < 0 || length > MAX_PAYLOAD_LEN) {
            throw IOException("Invalid MCAM payload length: $length")
        }
        val hdr = reusableHeaderBuf ?: ByteArray(HEADER_SIZE)
        packHeader(type, flags, length, ptsUs, hdr)
        out.write(hdr, 0, HEADER_SIZE)
        if (length > 0 && payload != null) {
            out.write(payload, 0, length)
        }
        if (flush) {
            out.flush()
        }
    }

    @Throws(IOException::class)
    fun readPacket(input: DataInputStream): Packet? {
        val hdrBuf = ByteArray(HEADER_SIZE)
        input.readFully(hdrBuf)
        val hdr = unpackHeader(hdrBuf) ?: return null
        val payload = if (hdr.payloadLen > 0) {
            ByteArray(hdr.payloadLen).also { input.readFully(it) }
        } else {
            ByteArray(0)
        }
        return Packet(hdr, payload)
    }

    fun parseControlCommand(jsonStr: String, current: CameraConfig): ControlCommand {
        val obj = JSONObject(jsonStr)
        return when (obj.optString("cmd", "")) {
            "configure" -> {
                val cfg = current.copy(
                    camera = obj.optString("camera", current.camera).ifBlank { current.camera },
                    width = obj.optInt("width", current.width).coerceIn(160, 4096),
                    height = obj.optInt("height", current.height).coerceIn(120, 2160),
                    fps = obj.optInt("fps", current.fps).let { if (it == 25 || it == 30 || it == 60) it else 30 },
                    bitrateKbps = obj.optInt("bitrate_kbps", current.bitrateKbps).coerceIn(500, 25000),
                    codec = obj.optString("codec", current.codec).lowercase(),
                    audio = obj.optBoolean("audio", current.audio),
                    audioRate = obj.optInt("audio_rate", 48000).let { if (it > 0) it else 48000 },
                    audioChannels = if (obj.optInt("audio_channels", current.audioChannels) == 2) 2 else 1,
                    antibanding = obj.optString("antibanding", current.antibanding).lowercase(),
                    aeLock = obj.optBoolean("ae_lock", current.aeLock),
                    afLock = obj.optBoolean("af_lock", current.afLock),
                    ev = obj.optInt("ev", current.ev).coerceIn(-12, 12),
                    wb = obj.optString("wb", current.wb).lowercase(),
                    zoom = obj.optDouble("zoom", current.zoom.toDouble()).toFloat(),
                    torch = obj.optBoolean("torch", current.torch),
                    rotation = obj.optInt("rotation", current.rotation),
                    mirror = obj.optBoolean("mirror", current.mirror),
                    landscapeLock = obj.optBoolean("landscape_lock", current.landscapeLock)
                ).sanitized()
                ControlCommand.Configure(cfg)
            }
            "keyframe" -> ControlCommand.Keyframe
            "autofocus" -> ControlCommand.Autofocus
            else -> ControlCommand.Unknown(jsonStr)
        }
    }

    fun buildHelloJson(
        model: String,
        cameras: List<String>,
        batteryPct: Int,
        tempC: Double
    ): String {
        val arr = JSONArray()
        cameras.forEach { arr.put(it) }
        return JSONObject()
            .put("type", "hello")
            .put("ver", VERSION.toInt())
            .put("model", model)
            .put("cameras", arr)
            .put("battery", batteryPct)
            .put("temp_c", tempC)
            .toString()
    }

    fun buildStatsJson(
        fps: Double,
        bitrateKbps: Int,
        batteryPct: Int,
        tempC: Double
    ): String {
        return JSONObject()
            .put("type", "stats")
            .put("fps", (fps * 10.0).toInt() / 10.0)
            .put("bitrate_kbps", bitrateKbps)
            .put("battery", batteryPct)
            .put("temp_c", tempC)
            .toString()
    }

    fun buildBeaconJson(model: String, port: Int): String {
        return JSONObject()
            .put("app", "MobileCamToOBS")
            .put("ver", VERSION.toInt())
            .put("name", model)
            .put("port", port)
            .put("cameras", JSONArray().put("back").put("front"))
            .toString()
    }
}
