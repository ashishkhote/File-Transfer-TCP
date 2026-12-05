package com.flashtransfer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flashtransfer.app.model.DiscoveredReceiver
import com.flashtransfer.app.model.TransferStatus
import com.flashtransfer.app.model.formatBytes
import com.flashtransfer.app.model.formatSpeed

private val BgDark = Color(0xFF0F172A)
private val CardDark = Color(0xFF1E293B)
private val AccentBlue = Color(0xFF2563EB)
private val AccentGreen = Color(0xFF22C55E)
private val MutedSlate = Color(0xFF94A3B8)
private val BorderSlate = Color(0xFF334155)

@Composable
fun MainScreen(
    uiState: MainUiState,
    onScanClick: () -> Unit,
    onSelectReceiver: (DiscoveredReceiver) -> Unit,
    onManualIpChange: (String) -> Unit,
    onManualPortChange: (String) -> Unit,
    onPickFilesClick: () -> Unit,
    onClearFilesClick: () -> Unit,
    onSendClick: () -> Unit,
) {
    Scaffold(containerColor = BgDark) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "⚡ FlashTransfer",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Text(
                text = "Send files from Android to your Windows PC over Wi-Fi",
                style = MaterialTheme.typography.bodyMedium,
                color = MutedSlate,
            )

            // 1. Windows PC Discovery Card
            SectionCard(title = "1. Select Windows PC") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (uiState.isScanning) {
                            "Scanning Wi-Fi for PC..."
                        } else if (uiState.receivers.isEmpty()) {
                            "No PC found automatically"
                        } else {
                            "Found ${uiState.receivers.size} PC(s)"
                        },
                        color = MutedSlate,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = onScanClick, enabled = !uiState.isScanning) {
                        if (uiState.isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .height(14.dp)
                                    .width(14.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text("Scan Wi-Fi")
                    }
                }

                uiState.receivers.forEach { receiver ->
                    val isSelected = uiState.manualIp.isBlank() &&
                        uiState.selectedReceiver == receiver
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectReceiver(receiver) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSelected) Color(0xFF1D4ED8).copy(alpha = 0.25f) else BgDark,
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) AccentBlue else BorderSlate,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = receiver.deviceName,
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "${receiver.ip}:${receiver.tcpPort}",
                                color = MutedSlate,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Or enter PC IP manually (shown on Windows screen):",
                    color = MutedSlate,
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = uiState.manualIp,
                        onValueChange = onManualIpChange,
                        label = { Text("PC IP Address") },
                        placeholder = { Text("192.168.1.50") },
                        singleLine = true,
                        modifier = Modifier.weight(2f),
                    )
                    OutlinedTextField(
                        value = uiState.manualPort,
                        onValueChange = onManualPortChange,
                        label = { Text("Port") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // 2. File Picker Card
            SectionCard(title = "2. Choose Files") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onPickFilesClick,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Pick Files")
                    }
                    if (uiState.selectedFiles.isNotEmpty()) {
                        TextButton(onClick = onClearFilesClick) {
                            Text("Clear (${uiState.selectedFiles.size})", color = MutedSlate)
                        }
                    }
                }

                if (uiState.selectedFiles.isEmpty()) {
                    Text(
                        text = "Tip: You can also use Android's Share menu from Gallery or Files.",
                        color = MutedSlate,
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    val totalSize = uiState.selectedFiles.sumOf { it.sizeBytes }
                    Text(
                        text = "${uiState.selectedFiles.size} file(s) • Total ${formatBytes(totalSize)}",
                        color = Color.White,
                        fontWeight = FontWeight.Medium,
                    )
                    uiState.selectedFiles.take(5).forEach { file ->
                        Text(
                            text = "• ${file.name} (${formatBytes(file.sizeBytes)})",
                            color = MutedSlate,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (uiState.selectedFiles.size > 5) {
                        Text(
                            text = "• ...and ${uiState.selectedFiles.size - 5} more",
                            color = MutedSlate,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            // 3. Send & Live Progress Card
            SectionCard(title = "3. Transfer") {
                Button(
                    onClick = onSendClick,
                    enabled = uiState.canSend,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentGreen),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Send to Windows PC",
                        color = Color.Black,
                        fontWeight = FontWeight.Bold,
                    )
                }

                TransferStatusPanel(status = uiState.transferStatus)
            }
        }
    }
}

@Composable
private fun TransferStatusPanel(status: TransferStatus) {
    when (status) {
        TransferStatus.Idle -> {
            Text(
                text = "Ready to send.",
                color = MutedSlate,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        is TransferStatus.AwaitingAccept -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .height(18.dp)
                        .width(18.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    text = "Waiting for ${status.targetLabel} to accept on Windows...",
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        is TransferStatus.Transferring -> {
            val p = status.progress
            val fraction = if (p.totalBytes > 0L) {
                (p.bytesSent.toFloat() / p.totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                1f
            }
            Text(
                text = "Sending (${p.fileIndex}/${p.totalFiles}): ${p.fileName}",
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp),
                color = AccentGreen,
                trackColor = BgDark,
            )
            Text(
                text = "${formatSpeed(p.speedBytesPerSec)} • ${formatBytes(p.bytesSent)} / ${formatBytes(p.totalBytes)}",
                color = MutedSlate,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        is TransferStatus.Completed -> {
            Text(
                text = "✔ Sent ${status.savedNames.size} file(s) (${formatBytes(status.totalBytes)}) @ ${formatSpeed(status.avgSpeedBytesPerSec)}",
                color = AccentGreen,
                fontWeight = FontWeight.SemiBold,
            )
        }
        is TransferStatus.Error -> {
            Text(
                text = "✖ ${status.message}",
                color = Color(0xFFF87171),
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = CardDark),
        border = BorderStroke(1.dp, BorderSlate),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleSmall,
            )
            content()
        }
    }
}
