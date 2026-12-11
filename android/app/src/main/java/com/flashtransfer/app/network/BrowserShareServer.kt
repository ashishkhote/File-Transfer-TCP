package com.flashtransfer.app.network

import android.content.Context
import com.flashtransfer.app.model.SelectedFile
import com.flashtransfer.app.model.formatBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class BrowserServerStats(
    val activeFileName: String? = null,
    val bytesServed: Long = 0L,
    val speedBytesPerSec: Double = 0.0,
    val downloadsCompleted: Int = 0,
    val lastClientIp: String? = null,
)

data class BrowserStartResult(
    val primaryUrl: String,
    val fallbackIpUrl: String,
    val mdnsActive: Boolean,
)

class BrowserShareServer(
    private val context: Context,
    private val onStatsChanged: (BrowserServerStats) -> Unit,
) {
    private var serverSocket: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private var acceptJob: Job? = null
    private val mdnsResponder = MdnsResponder(context, hostname = "flashskull.local")

    private val sharedFilesRef = AtomicReference<List<SelectedFile>>(emptyList())
    private val pinRef = AtomicReference<String?>(null)
    private val statsLock = Any()
    private var stats = BrowserServerStats()

    val isRunning: Boolean
        get() = serverSocket?.let { !it.isClosed } == true

    fun start(
        files: List<SelectedFile>,
        requiredPin: String?,
        preferredPort: Int = 8080,
    ): BrowserStartResult {
        stop()
        sharedFilesRef.set(files)
        pinRef.set(requiredPin?.takeIf { it.isNotBlank() })
        synchronized(statsLock) {
            stats = BrowserServerStats()
        }

        val boundSocket = try {
            ServerSocket(preferredPort)
        } catch (_: IOException) {
            ServerSocket(0)
        }
        serverSocket = boundSocket

        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        acceptJob = newScope.launch {
            while (isActive && !boundSocket.isClosed) {
                try {
                    val client = boundSocket.accept()
                    launch { handleClient(client) }
                } catch (_: IOException) {
                    break
                }
            }
        }

        val ip = getLocalWifiIpAddress() ?: "127.0.0.1"
        val port = boundSocket.localPort
        val fallbackIpUrl = "http://$ip:$port"
        val mdnsActive = mdnsResponder.start(ip)
        val primaryUrl = if (mdnsActive) "http://flashskull.local:$port" else fallbackIpUrl
        return BrowserStartResult(
            primaryUrl = primaryUrl,
            fallbackIpUrl = fallbackIpUrl,
            mdnsActive = mdnsActive,
        )
    }

    fun updateFiles(files: List<SelectedFile>) {
        sharedFilesRef.set(files)
    }

    fun updatePin(requiredPin: String?) {
        pinRef.set(requiredPin?.takeIf { it.isNotBlank() })
    }

    fun stop() {
        mdnsResponder.stop()
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null
        scope?.cancel()
        scope = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 30_000
            val input = BufferedInputStream(client.getInputStream())
            val output = BufferedOutputStream(client.getOutputStream(), ProtocolFraming.CHUNK_SIZE)

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.US)
            val rawTarget = parts[1]

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase(Locale.US)
                    val value = line.substring(colon + 1).trim()
                    headers[key] = value
                }
            }

            if (method != "GET" && method != "HEAD") {
                sendTextResponse(output, 405, "Method Not Allowed", "text/plain", "Method Not Allowed")
                return
            }

            val pathOnly = rawTarget.substringBefore('?')
            val queryParams = parseQueryParams(rawTarget.substringAfter('?', ""))
            val requiredPin = pinRef.get()
            val providedPin = queryParams["pin"] ?: extractPinFromCookie(headers["cookie"])

            if (requiredPin != null && providedPin != requiredPin) {
                val wrongPin = queryParams.containsKey("pin")
                sendTextResponse(
                    output = output,
                    statusCode = 200,
                    statusText = "OK",
                    contentType = "text/html; charset=utf-8",
                    body = buildPinHtml(wrongPin = wrongPin),
                )
                return
            }

            val files = sharedFilesRef.get()
            val setCookieHeader = if (requiredPin != null && queryParams["pin"] == requiredPin) {
                "flashskull_pin=$requiredPin; Path=/; SameSite=Lax"
            } else {
                null
            }

            when {
                pathOnly == "/" -> {
                    sendTextResponse(
                        output = output,
                        statusCode = 200,
                        statusText = "OK",
                        contentType = "text/html; charset=utf-8",
                        body = buildIndexHtml(files),
                        setCookie = setCookieHeader,
                    )
                }
                pathOnly == "/all.zip" && files.isNotEmpty() -> {
                    streamZipArchive(
                        output = output,
                        files = files,
                        clientIp = client.inetAddress.hostAddress ?: "PC",
                        headOnly = (method == "HEAD"),
                    )
                }
                pathOnly.startsWith("/file/") -> {
                    val index = pathOnly.removePrefix("/file/").toIntOrNull()
                    val selected = if (index != null && index in files.indices) files[index] else null
                    if (selected == null) {
                        sendTextResponse(output, 404, "Not Found", "text/plain", "File not found")
                    } else {
                        streamSingleFile(
                            output = output,
                            file = selected,
                            rangeHeader = headers["range"],
                            clientIp = client.inetAddress.hostAddress ?: "PC",
                            headOnly = (method == "HEAD"),
                        )
                    }
                }
                else -> {
                    sendTextResponse(output, 404, "Not Found", "text/plain", "Not Found")
                }
            }
        }
    }

    private fun streamSingleFile(
        output: BufferedOutputStream,
        file: SelectedFile,
        rangeHeader: String?,
        clientIp: String,
        headOnly: Boolean,
    ) {
        val totalSize = file.sizeBytes
        val parsedRange = parseByteRange(rangeHeader, totalSize)
        if (rangeHeader != null && parsedRange == null) {
            val header = buildString {
                append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                append("Content-Range: bytes */$totalSize\r\n")
                append("Connection: close\r\n\r\n")
            }
            output.write(header.toByteArray(Charsets.US_ASCII))
            output.flush()
            return
        }

        val start = parsedRange?.first ?: 0L
        val end = parsedRange?.second ?: (totalSize - 1L).coerceAtLeast(0L)
        val contentLength = if (totalSize == 0L) 0L else (end - start + 1L)
        val isPartial = parsedRange != null

        val asciiName = file.name.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "file" }
        val encodedName = URLEncoder.encode(file.name, "UTF-8").replace("+", "%20")

        val header = buildString {
            append(if (isPartial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Content-Length: $contentLength\r\n")
            append("Accept-Ranges: bytes\r\n")
            if (isPartial) {
                append("Content-Range: bytes $start-$end/$totalSize\r\n")
            }
            append("Content-Disposition: attachment; filename=\"$asciiName\"; filename*=UTF-8''$encodedName\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        output.flush()

        if (headOnly || contentLength == 0L) {
            if (!headOnly) recordDownloadCompleted(file.name, clientIp)
            return
        }

        val buffer = ByteArray(ProtocolFraming.CHUNK_SIZE)
        val startNs = System.nanoTime()
        var remaining = contentLength
        var lastEmitMs = 0L

        updateActiveTransfer(file.name, clientIp)

        context.contentResolver.openInputStream(file.uri)?.use { stream ->
            skipFully(stream, start)
            while (remaining > 0L) {
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val read = stream.read(buffer, 0, toRead)
                if (read <= 0) break
                output.write(buffer, 0, read)
                remaining -= read

                val nowMs = System.currentTimeMillis()
                val speedBps = computeSpeed(contentLength - remaining, startNs)
                if (nowMs - lastEmitMs >= 80L) {
                    lastEmitMs = nowMs
                    recordBytes(read.toLong(), speedBps)
                } else {
                    recordBytesOnly(read.toLong())
                }
            }
            output.flush()
        } ?: throw IOException("Unable to open ${file.name}")

        recordDownloadCompleted(file.name, clientIp)
    }

    private fun streamZipArchive(
        output: BufferedOutputStream,
        files: List<SelectedFile>,
        clientIp: String,
        headOnly: Boolean,
    ) {
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/zip\r\n")
            append("Content-Disposition: attachment; filename=\"FlashSkull_Files.zip\"\r\n")
            append("Transfer-Encoding: chunked\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        output.flush()
        if (headOnly) return

        updateActiveTransfer("FlashSkull_Files.zip", clientIp)
        val startNs = System.nanoTime()
        var zippedBytes = 0L
        var lastEmitMs = 0L
        val buffer = ByteArray(ProtocolFraming.CHUNK_SIZE)
        val usedNames = mutableSetOf<String>()

        ChunkedHttpOutputStream(output).use { chunkedOut ->
            ZipOutputStream(BufferedOutputStream(chunkedOut, ProtocolFraming.CHUNK_SIZE)).use { zip ->
                zip.setLevel(0) // Store uncompressed for maximum Wi-Fi speed.
                for (file in files) {
                    val entryName = deduplicateZipName(file.name, usedNames)
                    zip.putNextEntry(ZipEntry(entryName))
                    context.contentResolver.openInputStream(file.uri)?.use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            zip.write(buffer, 0, read)
                            zippedBytes += read

                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastEmitMs >= 80L) {
                                lastEmitMs = nowMs
                                recordBytes(read.toLong(), computeSpeed(zippedBytes, startNs))
                            } else {
                                recordBytesOnly(read.toLong())
                            }
                        }
                    }
                    zip.closeEntry()
                }
                zip.finish()
            }
        }
        recordDownloadCompleted("FlashSkull_Files.zip", clientIp)
    }

    private fun updateActiveTransfer(fileName: String, clientIp: String) {
        val snapshot = synchronized(statsLock) {
            stats = stats.copy(activeFileName = fileName, lastClientIp = clientIp)
            stats
        }
        onStatsChanged(snapshot)
    }

    private fun recordBytesOnly(delta: Long) {
        synchronized(statsLock) {
            stats = stats.copy(bytesServed = stats.bytesServed + delta)
        }
    }

    private fun recordBytes(delta: Long, speedBps: Double) {
        val snapshot = synchronized(statsLock) {
            stats = stats.copy(
                bytesServed = stats.bytesServed + delta,
                speedBytesPerSec = speedBps,
            )
            stats
        }
        onStatsChanged(snapshot)
    }

    private fun recordDownloadCompleted(fileName: String, clientIp: String) {
        val snapshot = synchronized(statsLock) {
            stats = stats.copy(
                activeFileName = fileName,
                downloadsCompleted = stats.downloadsCompleted + 1,
                lastClientIp = clientIp,
            )
            stats
        }
        onStatsChanged(snapshot)
    }

    private fun computeSpeed(bytes: Long, startNs: Long): Double {
        val elapsedSec = ((System.nanoTime() - startNs).coerceAtLeast(1L)) / 1e9
        return bytes / elapsedSec
    }

    private fun sendTextResponse(
        output: BufferedOutputStream,
        statusCode: Int,
        statusText: String,
        contentType: String,
        body: String,
        setCookie: String? = null,
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            if (setCookie != null) {
                append("Set-Cookie: $setCookie\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun buildIndexHtml(files: List<SelectedFile>): String {
        val totalSize = files.sumOf { it.sizeBytes }
        val fileRows = if (files.isEmpty()) {
            """<p class="muted">No files are currently selected on the phone.</p>"""
        } else {
            files.mapIndexed { index, file ->
                val escapedName = escapeHtml(file.name)
                """
                <div class="file-row">
                  <div class="file-meta">
                    <div class="file-name">$escapedName</div>
                    <div class="file-size">${formatBytes(file.sizeBytes)}</div>
                  </div>
                  <a class="btn-dl" href="/file/$index">Download</a>
                </div>
                """.trimIndent()
            }.joinToString("\n")
        }

        val zipBanner = if (files.size > 1) {
            """<a class="btn-zip" href="/all.zip">Download All (${files.size} files • ${formatBytes(totalSize)}) as ZIP</a>"""
        } else {
            ""
        }

        return """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>Flash Skull 💀 — Download Files</title>
              <style>
                * { box-sizing: border-box; font-family: "Segoe UI", system-ui, sans-serif; }
                body { margin: 0; padding: 24px 16px; background: #f4f6fa; color: #111827; }
                .wrap { max-width: 640px; margin: 0 auto; }
                .title { font-size: 26px; font-weight: 800; margin: 0 0 4px; }
                .sub { color: #64748b; font-size: 14px; margin: 0 0 20px; }
                .card { background: #ffffff; border: 1px solid #e5e9f2; border-radius: 18px; padding: 18px; box-shadow: 0 1px 3px rgba(15,23,42,0.04); }
                .btn-zip { display: block; text-align: center; background: #162235; color: #ffffff; text-decoration: none; font-weight: 600; padding: 12px 16px; border-radius: 999px; margin-bottom: 14px; font-size: 14px; }
                .file-row { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 12px 0; border-bottom: 1px solid #eef2f7; }
                .file-row:last-child { border-bottom: none; padding-bottom: 2px; }
                .file-meta { min-width: 0; }
                .file-name { font-weight: 600; font-size: 14px; word-break: break-word; }
                .file-size { color: #64748b; font-size: 12px; margin-top: 2px; }
                .btn-dl { flex-shrink: 0; background: #16a34a; color: #ffffff; text-decoration: none; font-weight: 600; font-size: 13px; padding: 8px 16px; border-radius: 999px; }
                .muted { color: #64748b; font-size: 14px; margin: 0; }
              </style>
            </head>
            <body>
              <div class="wrap">
                <h1 class="title">Flash Skull 💀</h1>
                <p class="sub">Direct Wi-Fi transfer from your Android phone.</p>
                <div class="card">
                  $zipBanner
                  $fileRows
                </div>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun buildPinHtml(wrongPin: Boolean): String {
        val errorNote = if (wrongPin) {
            """<p style="color:#dc2626;font-size:13px;margin:0 0 12px;">Incorrect PIN. Check the PIN on your phone screen.</p>"""
        } else {
            ""
        }
        return """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>Flash Skull 💀 — Enter PIN</title>
              <style>
                * { box-sizing: border-box; font-family: "Segoe UI", system-ui, sans-serif; }
                body { margin: 0; padding: 48px 16px; background: #f4f6fa; color: #111827; }
                .card { max-width: 380px; margin: 0 auto; background: #fff; border: 1px solid #e5e9f2; border-radius: 18px; padding: 22px; }
                h1 { font-size: 22px; margin: 0 0 6px; }
                p { color: #64748b; font-size: 13px; margin: 0 0 16px; }
                input { width: 100%; padding: 10px 12px; border: 1px solid #cbd5e1; border-radius: 10px; font-size: 16px; margin-bottom: 12px; }
                button { width: 100%; background: #162235; color: #fff; border: none; border-radius: 999px; padding: 12px; font-weight: 600; font-size: 14px; cursor: pointer; }
              </style>
            </head>
            <body>
              <div class="card">
                <h1>Flash Skull 💀</h1>
                <p>Enter the 4-digit PIN shown on your Android phone to download files.</p>
                $errorNote
                <form method="GET" action="/">
                  <input type="text" name="pin" placeholder="4-digit PIN" maxlength="8" autofocus required />
                  <button type="submit">Unlock Files</button>
                </form>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    companion object {
        fun getLocalWifiIpAddress(): String? {
            return try {
                val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                val candidates = mutableListOf<Pair<Int, String>>()
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val name = iface.name.lowercase(Locale.US)
                    val priority = when {
                        name.startsWith("wlan") -> 0
                        name.startsWith("ap") || name.startsWith("swlan") -> 1
                        name.startsWith("rndis") || name.startsWith("eth") -> 2
                        else -> 3
                    }
                    for (addr in iface.inetAddresses.toList()) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            candidates += priority to (addr.hostAddress ?: continue)
                        }
                    }
                }
                candidates.minByOrNull { it.first }?.second
            } catch (_: Exception) {
                null
            }
        }
    }
}

private class ChunkedHttpOutputStream(private val target: OutputStream) : FilterOutputStream(target) {
    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        val sizeHeader = "${len.toString(16)}\r\n".toByteArray(Charsets.US_ASCII)
        target.write(sizeHeader)
        target.write(b, off, len)
        target.write("\r\n".toByteArray(Charsets.US_ASCII))
    }

    override fun close() {
        try {
            target.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
            target.flush()
        } catch (_: IOException) {
        }
    }
}

private fun readAsciiLine(input: BufferedInputStream): String? {
    val sb = StringBuilder()
    var prev = -1
    while (true) {
        val b = input.read()
        if (b == -1) return if (sb.isEmpty()) null else sb.toString()
        if (b == '\n'.code) {
            if (prev == '\r'.code && sb.isNotEmpty()) {
                sb.setLength(sb.length - 1)
            }
            return sb.toString()
        }
        sb.append(b.toChar())
        prev = b
    }
}

private fun skipFully(stream: java.io.InputStream, bytesToSkip: Long) {
    var remaining = bytesToSkip
    val discard = ByteArray(64 * 1024)
    while (remaining > 0L) {
        val skipped = stream.skip(remaining)
        if (skipped > 0L) {
            remaining -= skipped
            continue
        }
        val read = stream.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
        if (read <= 0) break
        remaining -= read
    }
}

private fun parseByteRange(rangeHeader: String?, totalSize: Long): Pair<Long, Long>? {
    if (rangeHeader == null || totalSize <= 0L) return null
    if (!rangeHeader.startsWith("bytes=")) return null
    val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
    val dash = spec.indexOf('-')
    if (dash < 0) return null
    val startStr = spec.substring(0, dash).trim()
    val endStr = spec.substring(dash + 1).trim()
    val start = if (startStr.isEmpty()) {
        val suffix = endStr.toLongOrNull() ?: return null
        (totalSize - suffix).coerceAtLeast(0L)
    } else {
        startStr.toLongOrNull() ?: return null
    }
    val end = if (startStr.isEmpty()) {
        totalSize - 1L
    } else if (endStr.isEmpty()) {
        totalSize - 1L
    } else {
        (endStr.toLongOrNull() ?: return null).coerceAtMost(totalSize - 1L)
    }
    return if (start in 0L..end && end < totalSize) start to end else null
}

private fun parseQueryParams(query: String): Map<String, String> {
    if (query.isBlank()) return emptyMap()
    val map = mutableMapOf<String, String>()
    for (pair in query.split('&')) {
        val eq = pair.indexOf('=')
        if (eq > 0) {
            val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
            val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
            map[k] = v
        }
    }
    return map
}

private fun extractPinFromCookie(cookieHeader: String?): String? {
    if (cookieHeader.isNullOrBlank()) return null
    for (part in cookieHeader.split(';')) {
        val trimmed = part.trim()
        if (trimmed.startsWith("flashskull_pin=")) {
            return trimmed.removePrefix("flashskull_pin=").trim()
        }
    }
    return null
}

private fun deduplicateZipName(rawName: String, used: MutableSet<String>): String {
    val clean = rawName.replace('/', '_').replace('\\', '_').ifBlank { "file" }
    if (used.add(clean)) return clean
    val dot = clean.lastIndexOf('.')
    val stem = if (dot > 0) clean.substring(0, dot) else clean
    val ext = if (dot > 0) clean.substring(dot) else ""
    var counter = 1
    while (true) {
        val candidate = "$stem ($counter)$ext"
        if (used.add(candidate)) return candidate
        counter++
    }
}

private fun escapeHtml(text: String): String {
    return text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
