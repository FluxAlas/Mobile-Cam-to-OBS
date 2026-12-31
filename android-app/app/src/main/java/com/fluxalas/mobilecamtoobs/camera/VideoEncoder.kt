package com.fluxalas.mobilecamtoobs.camera

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Surface
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware MediaCodec Surface encoder producing Annex-B H.264 / H.265 frames.
 * Prepends cached SPS/PPS/VPS codec config before every IDR keyframe.
 */
class VideoEncoder(
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val bitrateKbps: Int,
    codecName: String,
    private val onFrame: (pktType: Byte, flags: Int, ptsUs: Long, data: ByteArray) -> Unit
) {
    companion object {
        private const val TAG = "MCamEncoder"
    }

    val isHevc: Boolean = codecName.equals("hevc", ignoreCase = true) || codecName.equals("h265", ignoreCase = true)
    private val mimeType: String = if (isHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
    val packetType: Byte = if (isHevc) StreamProtocol.PKT_VIDEO_HEVC else StreamProtocol.PKT_VIDEO_H264

    private var codec: MediaCodec? = null
    private var drainThread: Thread? = null
    private val running = AtomicBoolean(false)
    @Volatile
    private var cachedConfig: ByteArray? = null

    var inputSurface: Surface? = null
        private set

    fun start(): Boolean {
        return try {
            val format = MediaFormat.createVideoFormat(mimeType, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateKbps * 1000)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(
                    MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
                }
            }

            val mc = MediaCodec.createEncoderByType(mimeType)
            try {
                mc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e: Exception) {
                Log.w(TAG, "CBR mode rejected, retrying with VBR: ${e.message}")
                format.setInteger(
                    MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                )
                mc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }

            inputSurface = mc.createInputSurface()
            mc.start()
            codec = mc
            running.set(true)
            drainThread = Thread({ drainLoop(mc) }, "mcam-enc-drain").apply { start() }
            Log.i(TAG, "Started $mimeType encoder ${width}x${height} @ ${fps}fps, ${bitrateKbps}kbps")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start encoder: ${e.message}", e)
            stop()
            false
        }
    }

    fun requestKeyFrame() {
        val mc = codec ?: return
        try {
            val b = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            mc.setParameters(b)
        } catch (e: Exception) {
            Log.w(TAG, "requestKeyFrame failed: ${e.message}")
        }
    }

    fun stop() {
        running.set(false)
        try {
            drainThread?.join(1000)
        } catch (_: InterruptedException) {
        }
        drainThread = null
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null
        try {
            inputSurface?.release()
        } catch (_: Exception) {
        }
        inputSurface = null
        cachedConfig = null
    }

    private fun drainLoop(mc: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running.get()) {
            try {
                val outIdx = mc.dequeueOutputBuffer(info, 15_000L)
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    continue
                }
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val fmt = mc.outputFormat
                    val csd0 = fmt.getByteBuffer("csd-0")
                    val csd1 = fmt.getByteBuffer("csd-1")
                    if (csd0 != null) {
                        val b0 = ByteArray(csd0.remaining())
                        csd0.duplicate().get(b0)
                        val b1 = if (csd1 != null) {
                            ByteArray(csd1.remaining()).also { csd1.duplicate().get(it) }
                        } else {
                            ByteArray(0)
                        }
                        cachedConfig = b0 + b1
                    }
                    continue
                }
                if (outIdx >= 0) {
                    val buf = mc.getOutputBuffer(outIdx)
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size)
                        buf.get(bytes)

                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0

                        if (isConfig) {
                            cachedConfig = bytes
                        } else {
                            var flags = 0
                            val payload = if (isKey) {
                                flags = flags or StreamProtocol.FLAG_KEYFRAME
                                val cfg = cachedConfig
                                if (cfg != null && cfg.isNotEmpty() && !startsWithConfig(bytes, cfg)) {
                                    cfg + bytes
                                } else {
                                    bytes
                                }
                            } else {
                                bytes
                            }
                            onFrame(packetType, flags, info.presentationTimeUs, payload)
                        }
                    }
                    mc.releaseOutputBuffer(outIdx, false)
                }
            } catch (e: Exception) {
                if (running.get()) {
                    Log.e(TAG, "Encoder drain error: ${e.message}")
                }
                break
            }
        }
    }

    private fun startsWithConfig(frame: ByteArray, cfg: ByteArray): Boolean {
        if (frame.size < cfg.size) return false
        for (i in cfg.indices) {
            if (frame[i] != cfg[i]) return false
        }
        return true
    }
}
