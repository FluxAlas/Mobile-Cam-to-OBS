package com.fluxalas.mobilecamtoobs.network

import android.os.Build
import android.util.Log
import com.fluxalas.mobilecamtoobs.protocol.StreamProtocol
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Broadcasts a UDP JSON discovery beacon every 2s on port 47471 so OBS Studio
 * automatically populates this device under "Wi-Fi (Auto-Discovered)".
 */
class LanDiscovery(private val port: Int) {
    companion object {
        private const val TAG = "MCamDiscovery"

        fun getLocalIpv4(): String? {
            return try {
                NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { nif ->
                    if (!nif.isUp || nif.isLoopback) return@forEach
                    nif.inetAddresses.toList().forEach { addr ->
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            return addr.hostAddress
                        }
                    }
                }
                null
            } catch (_: Exception) {
                null
            }
        }
    }

    private val running = AtomicBoolean(false)
    private var thread: Thread? = null

    fun start() {
        if (running.getAndSet(true)) return
        thread = Thread({
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket().apply { broadcast = true }
                val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                val payload = StreamProtocol.buildBeaconJson(model, port).toByteArray(Charsets.UTF_8)
                val targets = mutableListOf(InetAddress.getByName("255.255.255.255"))
                try {
                    NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { nif ->
                        if (!nif.isUp || nif.isLoopback) return@forEach
                        nif.interfaceAddresses.forEach { ia ->
                            ia.broadcast?.let { b ->
                                if (!targets.contains(b)) targets.add(b)
                            }
                        }
                    }
                } catch (_: Exception) {
                }

                while (running.get()) {
                    for (t in targets) {
                        try {
                            val pkt = DatagramPacket(payload, payload.size, t, StreamProtocol.DISCOVERY_PORT)
                            sock.send(pkt)
                        } catch (_: Exception) {
                        }
                    }
                    try {
                        Thread.sleep(2000)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Discovery beacon stopped: ${e.message}")
            } finally {
                sock?.close()
            }
        }, "mcam-discovery").apply { start() }
    }

    fun stop() {
        running.set(false)
        thread?.interrupt()
        try {
            thread?.join(500)
        } catch (_: InterruptedException) {
        }
        thread = null
    }
}
