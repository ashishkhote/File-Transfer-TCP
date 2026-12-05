package com.flashtransfer.app.network

import android.content.Context
import android.net.wifi.WifiManager
import com.flashtransfer.app.model.DiscoveredReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

object DiscoveryClient {

    suspend fun discoverReceivers(
        context: Context,
        udpPort: Int = ProtocolFraming.DEFAULT_UDP_PORT,
        timeoutMs: Long = 2_200L,
    ): List<DiscoveredReceiver> = withContext(Dispatchers.IO) {
        val wifiManager = context.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("FlashTransferDiscovery")?.apply {
            setReferenceCounted(false)
            acquire()
        }

        val probeBytes = JSONObject()
            .put("app", ProtocolFraming.APP_NAME)
            .put("version", ProtocolFraming.PROTOCOL_VERSION)
            .put("type", "DISCOVER")
            .toString()
            .toByteArray(Charsets.UTF_8)

        val discovered = linkedMapOf<String, DiscoveredReceiver>()
        val targets = collectBroadcastAddresses()

        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 350

                val deadline = System.currentTimeMillis() + timeoutMs
                var nextProbeAt = 0L
                val recvBuf = ByteArray(2048)

                while (System.currentTimeMillis() < deadline) {
                    val now = System.currentTimeMillis()
                    if (now >= nextProbeAt) {
                        for (addr in targets) {
                            try {
                                socket.send(
                                    DatagramPacket(probeBytes, probeBytes.size, addr, udpPort)
                                )
                            } catch (_: Exception) {
                            }
                        }
                        nextProbeAt = now + 700L
                    }

                    try {
                        val packet = DatagramPacket(recvBuf, recvBuf.size)
                        socket.receive(packet)
                        val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                        val msg = JSONObject(text)
                        if (
                            msg.optString("app") == ProtocolFraming.APP_NAME &&
                            msg.optString("type") == "BEACON" &&
                            msg.optString("role") == "receiver"
                        ) {
                            val senderIp = packet.address.hostAddress ?: continue
                            val tcpPort = msg.optInt("tcp_port", ProtocolFraming.DEFAULT_TCP_PORT)
                            val deviceName = msg.optString("device_name").ifBlank { senderIp }
                            discovered["$senderIp:$tcpPort"] = DiscoveredReceiver(
                                ip = senderIp,
                                tcpPort = tcpPort,
                                deviceName = deviceName,
                            )
                        }
                    } catch (_: SocketTimeoutException) {
                        // Continue polling until deadline expires.
                    } catch (_: Exception) {
                        // Ignore malformed UDP datagrams from unrelated LAN services.
                    }
                }
            }
        } finally {
            try {
                if (multicastLock?.isHeld == true) {
                    multicastLock.release()
                }
            } catch (_: Exception) {
            }
        }

        discovered.values.toList()
    }

    private fun collectBroadcastAddresses(): List<InetAddress> {
        val addresses = linkedSetOf<InetAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ifaceAddr in iface.interfaceAddresses) {
                    ifaceAddr.broadcast?.let { addresses.add(it) }
                }
            }
        } catch (_: Exception) {
        }
        try {
            addresses.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {
        }
        return addresses.toList()
    }
}
