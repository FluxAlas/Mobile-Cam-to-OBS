package com.fluxalas.mobilecamtoobs.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Optional 48kHz signed 16-bit LE PCM audio streamer over MCAM protocol,
 * with synchronized lifecycle, leak-safe AudioRecord handling, and
 * gated/throttled peak level metering for the HUD VU bar.
 */
class AudioStreamer(
    private val sampleRate: Int = 48000,
    private val channels: Int = 1,
    private val onPeakLevel: ((Float) -> Unit)? = null,
    private val onAudio: (flags: Int, ptsUs: Long, pcmData: ByteArray) -> Unit
) {
    companion object {
        private const val TAG = "MCamAudio"

        /**
         * Compute normalized peak amplitude in [0f, 1f] from signed 16-bit LE PCM.
         */
        fun computePeakLevel(pcm: ByteArray, length: Int): Float {
            val usable = minOf(length, pcm.size) and 0x7FFFFFFE
            if (usable <= 0) return 0f
            var maxAbs = 0
            var i = 0
            while (i < usable) {
                val lo = pcm[i].toInt() and 0xFF
                val hi = pcm[i + 1].toInt()
                val sample = (hi shl 8) or lo
                val a = if (sample == -32768) 32767 else abs(sample)
                if (a > maxAbs) maxAbs = a
                i += 2
            }
            return (maxAbs / 32767f).coerceIn(0f, 1f)
        }
    }

    @Volatile
    var meteringEnabled: Boolean = true

    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    @Synchronized
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running.get()) return true
        val chMask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, chMask, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) {
            Log.e(TAG, "AudioRecord invalid buffer size: $minBuf")
            return false
        }
        val frameBytes = 960 * 2 * channels // 20 ms chunk at 48 kHz
        val recBufSize = maxOf(minBuf * 2, frameBytes * 4)

        var rec: AudioRecord? = null
        return try {
            rec = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                chMask,
                AudioFormat.ENCODING_PCM_16BIT,
                recBufSize
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return false
            }
            record = rec
            rec.startRecording()
            running.set(true)
            thread = Thread({
                val chunk = ByteArray(frameBytes)
                val flagCh = if (channels == 2) 2 else 1
                var lastMeterMs = 0L
                var lastSentPeak = -1f
                try {
                    while (running.get()) {
                        val n = rec.read(chunk, 0, chunk.size)
                        if (n > 0) {
                            val nowMs = SystemClock.elapsedRealtime()
                            if (meteringEnabled && onPeakLevel != null && nowMs - lastMeterMs >= 66L) {
                                lastMeterMs = nowMs
                                val peak = computePeakLevel(chunk, n)
                                if (abs(peak - lastSentPeak) >= 0.02f || (peak == 0f && lastSentPeak > 0f)) {
                                    lastSentPeak = peak
                                    onPeakLevel.invoke(peak)
                                }
                            }
                            val copy = chunk.copyOf(n)
                            val ptsUs = SystemClock.elapsedRealtimeNanos() / 1000L
                            onAudio(flagCh and StreamProtocol.FLAG_CH_MASK, ptsUs, copy)
                        } else if (n < 0) {
                            Log.w(TAG, "AudioRecord.read returned $n")
                            break
                        }
                    }
                } catch (e: Exception) {
                    if (running.get()) {
                        Log.w(TAG, "Audio loop error: ${e.message}")
                    }
                } finally {
                    running.set(false)
                }
            }, "mcam-audio").apply { start() }
            Log.i(TAG, "Started audio capture ${sampleRate}Hz, ch=$channels")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio: ${e.message}")
            try {
                rec?.release()
            } catch (_: Exception) {
            }
            record = null
            stop()
            false
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        val rec = record
        record = null
        try {
            rec?.stop()
        } catch (_: Exception) {
        }
        val t = thread
        thread = null
        try {
            t?.join(600)
        } catch (_: InterruptedException) {
        }
        try {
            rec?.release()
        } catch (_: Exception) {
        }
    }
}
