package com.flashtransfer.app.network

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.Locale

class MdnsResponder(
    private val context: Context,
    private val hostname: String = "flashskull.local",
) {
    private var socket: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var scope: CoroutineScope? = null
    private var listenJob: Job? = null
    private var ipv4Bytes: ByteArray? = null

    @Volatile
    var isActiveResponder: Boolean = false
        private set

    fun start(ipAddress: String): Boolean {
        stop()
        val addr = try {
            InetAddress.getByName(ipAddress) as? Inet4Address
        } catch (_: Exception) {
            null
        } ?: return false
        ipv4Bytes = addr.address

        val wifiManager = context.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
        multicastLock = wifiManager?.createMulticastLock("FlashSkullMdns")?.apply {
            setReferenceCounted(false)
            acquire()
        }

        val group = InetAddress.getByName(MDNS_GROUP)
        val sock = try {
            MulticastSocket(MDNS_PORT).apply {
                reuseAddress = true
                timeToLive = 255
                soTimeout = 500
                val iface = findInterfaceForAddress(addr)
                if (iface != null) {
                    try {
                        networkInterface = iface
                        joinGroup(InetSocketAddress(group, MDNS_PORT), iface)
                    } catch (_: Exception) {
                        @Suppress("DEPRECATION")
                        joinGroup(group)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    joinGroup(group)
                }
            }
        } catch (_: Exception) {
            releaseLock()
            return false
        }

        socket = sock
        isActiveResponder = true

        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        listenJob = newScope.launch {
            val announce = buildAResponsePacket(
                txId = 0,
                hostname = hostname,
                ipv4 = addr.address,
                ttlSeconds = DEFAULT_TTL_SECONDS,
            )
            repeat(2) {
                sendMulticast(sock, group, announce)
                delay(250L)
            }

            val buf = ByteArray(1500)
            while (isActive && !sock.isClosed) {
                try {
                    val packet = DatagramPacket(buf, buf.size)
                    sock.receive(packet)
                    handleIncomingPacket(sock, group, packet, addr.address)
                } catch (_: SocketTimeoutException) {
                    // Poll cancellation cleanly.
                } catch (_: Exception) {
                    if (sock.isClosed) break
                }
            }
        }
        return true
    }

    fun stop() {
        val currentSock = socket
        val currentIp = ipv4Bytes
        isActiveResponder = false

        if (currentSock != null && !currentSock.isClosed && currentIp != null) {
            try {
                val group = InetAddress.getByName(MDNS_GROUP)
                val goodbye = buildAResponsePacket(
                    txId = 0,
                    hostname = hostname,
                    ipv4 = currentIp,
                    ttlSeconds = 0,
                )
                currentSock.send(DatagramPacket(goodbye, goodbye.size, group, MDNS_PORT))
            } catch (_: Exception) {
            }
        }

        listenJob?.cancel()
        listenJob = null
        try {
            currentSock?.close()
        } catch (_: Exception) {
        }
        socket = null
        scope?.cancel()
        scope = null
        ipv4Bytes = null
        releaseLock()
    }

    private fun handleIncomingPacket(
        sock: MulticastSocket,
        group: InetAddress,
        packet: DatagramPacket,
        ipv4: ByteArray,
    ) {
        val data = packet.data
        val length = packet.length
        if (length < 12) return

        val txId = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
        val flags = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
        // Must be a standard query (QR=0, Opcode=0).
        if ((flags and 0xF800) != 0) return

        val qdCount = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
        if (qdCount <= 0) return

        var offset = 12
        var matchedMulticast = false
        var matchedUnicast = false

        for (i in 0 until qdCount) {
            val (name, nextOffset) = readDnsName(data, length, offset) ?: return
            offset = nextOffset
            if (offset + 4 > length) return

            val qType = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
            val qClassRaw = ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
            offset += 4

            val qClass = qClassRaw and 0x7FFF
            val wantsUnicast = (qClassRaw and 0x8000) != 0

            if (
                name.equals(hostname, ignoreCase = true) &&
                (qClass == 1 || qClass == 255) &&
                (qType == 1 || qType == 255)
            ) {
                if (wantsUnicast) matchedUnicast = true else matchedMulticast = true
            }
        }

        if (matchedUnicast) {
            val unicastResp = buildAResponsePacket(
                txId = txId,
                hostname = hostname,
                ipv4 = ipv4,
                ttlSeconds = DEFAULT_TTL_SECONDS,
            )
            try {
                sock.send(DatagramPacket(unicastResp, unicastResp.size, packet.socketAddress))
            } catch (_: Exception) {
            }
        }
        if (matchedMulticast || matchedUnicast) {
            val multicastResp = buildAResponsePacket(
                txId = 0,
                hostname = hostname,
                ipv4 = ipv4,
                ttlSeconds = DEFAULT_TTL_SECONDS,
            )
            sendMulticast(sock, group, multicastResp)
        }
    }

    private fun sendMulticast(sock: MulticastSocket, group: InetAddress, payload: ByteArray) {
        try {
            sock.send(DatagramPacket(payload, payload.size, group, MDNS_PORT))
        } catch (_: Exception) {
        }
    }

    private fun releaseLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    private fun findInterfaceForAddress(target: Inet4Address): NetworkInterface? {
        return try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().firstOrNull { iface ->
                iface.isUp && !iface.isLoopback &&
                    iface.inetAddresses.toList().any { it == target }
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val MDNS_GROUP = "224.0.0.251"
        private const val MDNS_PORT = 5353
        private const val DEFAULT_TTL_SECONDS = 60

        fun buildAResponsePacket(
            txId: Int,
            hostname: String,
            ipv4: ByteArray,
            ttlSeconds: Int,
        ): ByteArray {
            val baos = ByteArrayOutputStream()
            val out = DataOutputStream(baos)

            // Header: QR=1, AA=1 (0x8400), QD=0, AN=1, NS=0, AR=0
            out.writeShort(txId and 0xFFFF)
            out.writeShort(0x8400)
            out.writeShort(0)
            out.writeShort(1)
            out.writeShort(0)
            out.writeShort(0)

            // Answer NAME
            for (label in hostname.lowercase(Locale.US).split('.')) {
                if (label.isEmpty()) continue
                val bytes = label.toByteArray(Charsets.UTF_8)
                out.writeByte(bytes.size)
                out.write(bytes)
            }
            out.writeByte(0)

            // TYPE = A (1), CLASS = IN (1) + Cache-Flush bit (0x8000)
            out.writeShort(1)
            out.writeShort(0x8001)
            out.writeInt(ttlSeconds)
            out.writeShort(ipv4.size)
            out.write(ipv4)
            out.flush()
            return baos.toByteArray()
        }

        private fun readDnsName(data: ByteArray, length: Int, startOffset: Int): Pair<String, Int>? {
            val labels = mutableListOf<String>()
            var pos = startOffset
            var jumped = false
            var nextOffsetAfterName = -1
            var steps = 0

            while (pos < length && steps < 64) {
                steps++
                val len = data[pos].toInt() and 0xFF
                if (len == 0) {
                    if (!jumped) nextOffsetAfterName = pos + 1
                    return labels.joinToString(".") to nextOffsetAfterName
                }
                if ((len and 0xC0) == 0xC0) {
                    if (pos + 1 >= length) return null
                    if (!jumped) nextOffsetAfterName = pos + 2
                    val ptr = ((len and 0x3F) shl 8) or (data[pos + 1].toInt() and 0xFF)
                    if (ptr >= length) return null
                    pos = ptr
                    jumped = true
                } else {
                    pos++
                    if (pos + len > length) return null
                    labels += String(data, pos, len, Charsets.UTF_8)
                    pos += len
                }
            }
            return null
        }
    }
}
