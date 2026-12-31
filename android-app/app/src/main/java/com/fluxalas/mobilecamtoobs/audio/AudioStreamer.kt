package com.fluxalas.mobilecamtoobs.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional 48kHz signed 16-bit LE PCM audio streamer over MCAM protocol.
 */
class AudioStreamer(
    private val sampleRate: Int = 48000,
    private val channels: Int = 1,
    private val onAudio: (flags: Int, ptsUs: Long, pcmData: ByteArray) -> Unit
) {
    companion object {
        private const val TAG = "MCamAudio"
    }

    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    private var record: AudioRecord? = null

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

        return try {
            val rec = AudioRecord(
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
            rec.startRecording()
            record = rec
            running.set(true)
            thread = Thread({
                val chunk = ByteArray(frameBytes)
                val flagCh = if (channels == 2) 2 else 1
                while (running.get()) {
                    val n = rec.read(chunk, 0, chunk.size)
                    if (n > 0) {
                        val copy = chunk.copyOf(n)
                        val ptsUs = SystemClock.elapsedRealtimeNanos() / 1000L
                        onAudio(flagCh and StreamProtocol.FLAG_CH_MASK, ptsUs, copy)
                    } else if (n < 0) {
                        break
                    }
                }
            }, "mcam-audio").apply { start() }
            Log.i(TAG, "Started audio capture ${sampleRate}Hz, ch=$channels")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio: ${e.message}")
            stop()
            false
        }
    }

    fun stop() {
        running.set(false)
        try {
            record?.stop()
        } catch (_: Exception) {
        }
        try {
            thread?.join(600)
        } catch (_: InterruptedException) {
        }
        thread = null
        try {
            record?.release()
        } catch (_: Exception) {
        }
        record = null
    }
}
