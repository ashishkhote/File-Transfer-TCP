package com.flashtransfer.app.model

import android.net.Uri
import java.util.Locale

data class DiscoveredReceiver(
    val ip: String,
    val tcpPort: Int,
    val deviceName: String,
)

data class SelectedFile(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
)

data class TransferProgressState(
    val fileIndex: Int,
    val totalFiles: Int,
    val fileName: String,
    val bytesSent: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Double,
)

sealed interface TransferStatus {
    data object Idle : TransferStatus
    data class AwaitingAccept(val targetLabel: String) : TransferStatus
    data class Transferring(val progress: TransferProgressState) : TransferStatus
    data class Completed(
        val savedNames: List<String>,
        val totalBytes: Long,
        val avgSpeedBytesPerSec: Double,
    ) : TransferStatus
    data class Error(val message: String) : TransferStatus
}

fun formatBytes(numBytes: Long): String {
    if (numBytes < 1024L) return "$numBytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = numBytes.toDouble() / 1024.0
    var unitIdx = 0
    while (value >= 1024.0 && unitIdx < units.lastIndex) {
        value /= 1024.0
        unitIdx++
    }
    return String.format(Locale.US, "%.2f %s", value, units[unitIdx])
}

fun formatSpeed(bytesPerSec: Double): String {
    if (bytesPerSec <= 0.0) return "0.00 MB/s"
    return when {
        bytesPerSec >= 1024.0 * 1024.0 ->
            String.format(Locale.US, "%.2f MB/s", bytesPerSec / (1024.0 * 1024.0))
        bytesPerSec >= 1024.0 ->
            String.format(Locale.US, "%.1f KB/s", bytesPerSec / 1024.0)
        else ->
            String.format(Locale.US, "%.0f B/s", bytesPerSec)
    }
}
