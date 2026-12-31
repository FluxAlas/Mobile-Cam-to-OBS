package com.fluxalas.mobilecamtoobs.network

import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Single-client low-latency TCP server implementing MCAM v1.
 * Reuses a 20-byte header buffer, batches flushes across queued packets,
 * reports loopback (USB ADB) vs Wi-Fi transport, and triggers keyframe
 * recovery on congestion drops.
 */
class StreamServer(
    private val port: Int,
    private val getCurrentConfig: () -> StreamProtocol.CameraConfig,
    private val getCameras: () -> List<String>,
    private val getBatteryInfo: () -> Pair<Int, Double>,
    private val onClientConnected: (remote: String, isLoopback: Boolean) -> Unit,
    private val onClientDisconnected: () -> Unit,
    private val onControlCommand: (StreamProtocol.ControlCommand) -> Unit,
    private val onCongestionDrop: () -> Unit,
    private val onStats: (fps: Double, bitrateKbps: Int) -> Unit
) {
    companion object {
        private const val TAG = "MCamServer"
        private const val QUEUE_CAP = 32
    }

    private data class OutPacket(
        val type: Byte,
        val flags: Int,
        val ptsUs: Long,
        val payload: ByteArray
    )

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    @Volatile
    private var activeClient: Socket? = null
    private val clientActive = AtomicBoolean(false)
    private val sendQueue = ArrayBlockingQueue<OutPacket>(QUEUE_CAP)

    private val frameCounter = AtomicLong(0)
    private val byteCounter = AtomicLong(0)

    val isClientConnected: Boolean
        get() = clientActive.get()

    fun start() {
        if (running.getAndSet(true)) return
        acceptThread = Thread({ acceptLoop() }, "mcam-server").apply { start() }
    }

    fun stop() {
        running.set(false)
        closeClient()
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        try {
            acceptThread?.join(1000)
        } catch (_: InterruptedException) {
        }
        acceptThread = null
    }

    fun sendMedia(type: Byte, flags: Int, ptsUs: Long, data: ByteArray) {
        if (!clientActive.get()) return
        val pkt = OutPacket(type, flags, ptsUs, data)
        if (!sendQueue.offer(pkt)) {
            val isKey = (flags and StreamProtocol.FLAG_KEYFRAME) != 0
            val iter = sendQueue.iterator()
            var dropped = false
            while (iter.hasNext()) {
                val p = iter.next()
                val pVideo = p.type == StreamProtocol.PKT_VIDEO_H264 ||
                    p.type == StreamProtocol.PKT_VIDEO_HEVC ||
                    p.type == StreamProtocol.PKT_VIDEO_MJPEG
                val pKey = (p.flags and StreamProtocol.FLAG_KEYFRAME) != 0
                if (pVideo && !pKey) {
                    iter.remove()
                    dropped = true
                    break
                }
            }
            if (dropped) {
                onCongestionDrop()
                sendQueue.offer(pkt)
            } else if (isKey) {
                sendQueue.offer(pkt)
            }
        }
    }

    private fun enqueueControl(type: Byte, flags: Int, ptsUs: Long, data: ByteArray) {
        if (!clientActive.get()) return
        if (!sendQueue.offer(OutPacket(type, flags, ptsUs, data))) {
            sendQueue.poll()
            sendQueue.offer(OutPacket(type, flags, ptsUs, data))
        }
    }

    private fun closeClient() {
        clientActive.set(false)
        sendQueue.clear()
        try {
            activeClient?.close()
        } catch (_: Exception) {
        }
        activeClient = null
    }

    private fun acceptLoop() {
        try {
            val srv = ServerSocket()
            srv.reuseAddress = true
            srv.bind(InetSocketAddress("0.0.0.0", port))
            serverSocket = srv
            Log.i(TAG, "Listening on 0.0.0.0:$port")

            while (running.get()) {
                val sock = try {
                    srv.accept()
                } catch (e: IOException) {
                    if (running.get()) Log.w(TAG, "accept error: ${e.message}")
                    break
                }
                closeClient()
                handleClient(sock)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Server fatal error: ${e.message}", e)
        } finally {
            closeClient()
        }
    }

    private fun handleClient(sock: Socket) {
        try {
            sock.tcpNoDelay = true
            sock.sendBufferSize = 1024 * 1024
            sock.soTimeout = 4000
            activeClient = sock
            sendQueue.clear()
            frameCounter.set(0)
            byteCounter.set(0)
            clientActive.set(true)

            val isLoopback = sock.inetAddress?.isLoopbackAddress == true
            val remote = sock.remoteSocketAddress?.toString() ?: "client"
            Log.i(TAG, "Client connected: $remote (loopback=$isLoopback)")
            onClientConnected(remote, isLoopback)

            val (bat, temp) = getBatteryInfo()
            val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            val helloJson = StreamProtocol.buildHelloJson(model, getCameras(), bat, temp)
            enqueueControl(
                StreamProtocol.PKT_CONTROL_JSON,
                0,
                SystemClock.elapsedRealtimeNanos() / 1000L,
                helloJson.toByteArray(Charsets.UTF_8)
            )

            val outStream = BufferedOutputStream(sock.getOutputStream(), 65536)
            val writerThread = Thread({
                val headerBuf = ByteArray(StreamProtocol.HEADER_SIZE)
                var statsStart = SystemClock.elapsedRealtime()
                try {
                    while (running.get() && clientActive.get()) {
                        val first = sendQueue.poll(250, TimeUnit.MILLISECONDS)
                        if (first != null) {
                            var pkt: OutPacket? = first
                            var wroteAny = false
                            while (pkt != null) {
                                StreamProtocol.writePacket(
                                    out = outStream,
                                    type = pkt.type,
                                    flags = pkt.flags,
                                    ptsUs = pkt.ptsUs,
                                    payload = pkt.payload,
                                    reusableHeaderBuf = headerBuf,
                                    flush = false
                                )
                                wroteAny = true
                                byteCounter.addAndGet(pkt.payload.size.toLong())
                                if (pkt.type == StreamProtocol.PKT_VIDEO_H264 ||
                                    pkt.type == StreamProtocol.PKT_VIDEO_HEVC ||
                                    pkt.type == StreamProtocol.PKT_VIDEO_MJPEG
                                ) {
                                    frameCounter.incrementAndGet()
                                }
                                pkt = sendQueue.poll()
                            }
                            if (wroteAny) {
                                outStream.flush()
                            }
                        }

                        val now = SystemClock.elapsedRealtime()
                        if (now - statsStart >= 1500) {
                            val dtSec = (now - statsStart) / 1000.0
                            val fps = frameCounter.getAndSet(0) / dtSec
                            val kbps = ((byteCounter.getAndSet(0) * 8.0) / 1000.0 / dtSec).toInt()
                            statsStart = now
                            onStats(fps, kbps)
                            val (b, t) = getBatteryInfo()
                            val statsJson = StreamProtocol.buildStatsJson(fps, kbps, b, t)
                            enqueueControl(
                                StreamProtocol.PKT_CONTROL_JSON,
                                0,
                                SystemClock.elapsedRealtimeNanos() / 1000L,
                                statsJson.toByteArray(Charsets.UTF_8)
                            )
                        }
                    }
                } catch (e: Exception) {
                    if (clientActive.get()) {
                        Log.w(TAG, "Writer stopped: ${e.message}")
                    }
                } finally {
                    clientActive.set(false)
                }
            }, "mcam-writer").apply { start() }

            val inStream = DataInputStream(BufferedInputStream(sock.getInputStream(), 16384))
            var lastRxMs = SystemClock.elapsedRealtime()
            while (running.get() && clientActive.get()) {
                val pkt = try {
                    StreamProtocol.readPacket(inStream)
                } catch (_: java.net.SocketTimeoutException) {
                    if (SystemClock.elapsedRealtime() - lastRxMs > 8000) {
                        Log.w(TAG, "Client keepalive timeout")
                        break
                    }
                    continue
                } catch (_: IOException) {
                    break
                } ?: break

                lastRxMs = SystemClock.elapsedRealtime()
                when (pkt.header.type) {
                    StreamProtocol.PKT_PING -> {
                        enqueueControl(StreamProtocol.PKT_PONG, 0, pkt.header.ptsUs, ByteArray(0))
                    }
                    StreamProtocol.PKT_PONG -> {
                        // alive
                    }
                    StreamProtocol.PKT_CONTROL_JSON -> {
                        try {
                            val text = String(pkt.payload, Charsets.UTF_8)
                            val cmd = StreamProtocol.parseControlCommand(text, getCurrentConfig())
                            onControlCommand(cmd)
                        } catch (e: Exception) {
                            Log.w(TAG, "Malformed control JSON: ${e.message}")
                        }
                    }
                }
            }

            clientActive.set(false)
            try {
                writerThread.join(600)
            } catch (_: InterruptedException) {
            }
        } catch (e: Exception) {
            Log.w(TAG, "Client error: ${e.message}")
        } finally {
            closeClient()
            onClientDisconnected()
            Log.i(TAG, "Client disconnected")
        }
    }
}
