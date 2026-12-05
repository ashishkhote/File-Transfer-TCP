package com.flashtransfer.app.network

import android.content.Context
import android.os.Build
import com.flashtransfer.app.model.SelectedFile
import com.flashtransfer.app.model.TransferProgressState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class SendResult(
    val savedNames: List<String>,
    val totalBytes: Long,
    val avgSpeedBytesPerSec: Double,
)

object FileSender {

    suspend fun sendFiles(
        context: Context,
        host: String,
        port: Int,
        files: List<SelectedFile>,
        onWaitingForAccept: () -> Unit,
        onProgress: (TransferProgressState) -> Unit,
    ): SendResult = withContext(Dispatchers.IO) {
        require(files.isNotEmpty()) { "Select at least one file to send." }

        val totalSessionBytes = files.sumOf { it.sizeBytes }
        val senderName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android-Phone"

        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            socket.sendBufferSize = ProtocolFraming.SOCKET_BUFFER_BYTES
            socket.receiveBufferSize = ProtocolFraming.SOCKET_BUFFER_BYTES
            socket.connect(InetSocketAddress(host, port), 10_000)

            val dataOut = DataOutputStream(socket.getOutputStream())
            val dataIn = DataInputStream(socket.getInputStream())

            val manifest = JSONArray()
            for (file in files) {
                manifest.put(
                    JSONObject()
                        .put("name", file.name)
                        .put("size", file.sizeBytes)
                )
            }

            ProtocolFraming.sendJson(
                dataOut,
                JSONObject()
                    .put("type", "OFFER")
                    .put("version", ProtocolFraming.PROTOCOL_VERSION)
                    .put("sender_name", senderName)
                    .put("files", manifest),
            )

            onWaitingForAccept()

            val reply = ProtocolFraming.recvJson(dataIn)
            when (val replyType = reply.optString("type")) {
                "REJECT" -> {
                    val reason = reply.optString("reason").ifBlank { "Declined on Windows PC" }
                    throw IllegalStateException(reason)
                }
                "ACCEPT" -> Unit
                else -> throw IllegalStateException("Unexpected reply from PC: $replyType")
            }

            val startNs = System.nanoTime()
            var totalSent = 0L
            var lastEmitMs = 0L
            val savedNames = mutableListOf<String>()
            val buffer = ByteArray(ProtocolFraming.CHUNK_SIZE)
            val rawOut = BufferedOutputStream(socket.getOutputStream(), ProtocolFraming.CHUNK_SIZE)

            files.forEachIndexed { index, file ->
                val fileNumber = index + 1
                val digest = MessageDigest.getInstance("SHA-256")
                var fileRemaining = file.sizeBytes

                context.contentResolver.openInputStream(file.uri)?.use { input ->
                    while (fileRemaining > 0L) {
                        coroutineContext.ensureActive()
                        val toRead = minOf(buffer.size.toLong(), fileRemaining).toInt()
                        val bytesRead = input.read(buffer, 0, toRead)
                        if (bytesRead <= 0) {
                            throw IllegalStateException(
                                "Unexpected end of file while reading ${file.name}"
                            )
                        }
                        rawOut.write(buffer, 0, bytesRead)
                        digest.update(buffer, 0, bytesRead)
                        totalSent += bytesRead
                        fileRemaining -= bytesRead

                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastEmitMs >= 60L) {
                            lastEmitMs = nowMs
                            val elapsedSec = ((System.nanoTime() - startNs).coerceAtLeast(1L)) / 1e9
                            onProgress(
                                TransferProgressState(
                                    fileIndex = fileNumber,
                                    totalFiles = files.size,
                                    fileName = file.name,
                                    bytesSent = totalSent,
                                    totalBytes = totalSessionBytes,
                                    speedBytesPerSec = totalSent / elapsedSec,
                                )
                            )
                        }
                    }
                } ?: throw IllegalStateException("Cannot open ${file.name}")

                // Flush all raw file bytes before sending the framed FILE_END JSON message.
                rawOut.flush()

                val elapsedSec = ((System.nanoTime() - startNs).coerceAtLeast(1L)) / 1e9
                onProgress(
                    TransferProgressState(
                        fileIndex = fileNumber,
                        totalFiles = files.size,
                        fileName = file.name,
                        bytesSent = totalSent,
                        totalBytes = totalSessionBytes,
                        speedBytesPerSec = totalSent / elapsedSec,
                    )
                )

                val sha256Hex = digest.digest().joinToString("") { "%02x".format(it) }
                ProtocolFraming.sendJson(
                    dataOut,
                    JSONObject()
                        .put("type", "FILE_END")
                        .put("sha256", sha256Hex),
                )

                val ack = ProtocolFraming.recvJson(dataIn)
                when (val ackType = ack.optString("type")) {
                    "FILE_ERROR" -> {
                        val err = ack.optString("error").ifBlank { "Verification failed on PC" }
                        throw IllegalStateException(err)
                    }
                    "FILE_OK" -> {
                        savedNames += ack.optString("saved_name").ifBlank { file.name }
                    }
                    else -> throw IllegalStateException("Unexpected ACK from PC: $ackType")
                }
            }

            val totalSec = ((System.nanoTime() - startNs).coerceAtLeast(1L)) / 1e9
            SendResult(
                savedNames = savedNames,
                totalBytes = totalSent,
                avgSpeedBytesPerSec = totalSent / totalSec,
            )
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }
}
