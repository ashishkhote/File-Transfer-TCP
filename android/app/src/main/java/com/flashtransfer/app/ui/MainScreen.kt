package com.flashtransfer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flashtransfer.app.model.formatBytes
import com.flashtransfer.app.model.formatSpeed

private val BgLight = Color(0xFFF4F6FA)
private val CardWhite = Color(0xFFFFFFFF)
private val CardBorder = Color(0xFFE5E9F2)
private val NavyPrimary = Color(0xFF162235)
private val TextDark = Color(0xFF111827)
private val TextMuted = Color(0xFF64748B)
private val DisabledBg = Color(0xFFE2E8F0)
private val DisabledText = Color(0xFF94A3B8)
private val SuccessGreen = Color(0xFF16A34A)
private val SelectedBg = Color(0xFFEFF6FF)
private val SelectedBorder = Color(0xFF2563EB)
private val ErrorRed = Color(0xFFDC2626)

@Composable
fun MainScreen(
    uiState: MainUiState,
    onPickFilesClick: () -> Unit,
    onClearFilesClick: () -> Unit,
    onToggleBrowserPin: (Boolean) -> Unit,
    onStartBrowserShare: () -> Unit,
    onStopBrowserShare: () -> Unit,
) {
    Scaffold(containerColor = BgLight) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Flash Skull 💀",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = TextDark,
                )
                Text(
                    text = "Share files from Android to any PC browser over Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted,
                )
            }

            ChooseFilesCard(
                uiState = uiState,
                onPickFilesClick = onPickFilesClick,
                onClearFilesClick = onClearFilesClick,
            )

            BrowserShareCard(
                uiState = uiState,
                onTogglePin = onToggleBrowserPin,
                onStartClick = onStartBrowserShare,
                onStopClick = onStopBrowserShare,
            )
        }
    }
}

@Composable
private fun ChooseFilesCard(
    uiState: MainUiState,
    onPickFilesClick: () -> Unit,
    onClearFilesClick: () -> Unit,
) {
    SectionCard(title = "1. Choose Files") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onPickFilesClick,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = NavyPrimary,
                    contentColor = Color.White,
                ),
                contentPadding = PaddingValues(vertical = 13.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "Pick Files",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
            }
            if (uiState.selectedFiles.isNotEmpty()) {
                TextButton(onClick = onClearFilesClick) {
                    Text("Clear (${uiState.selectedFiles.size})", color = TextMuted)
                }
            }
        }

        if (uiState.selectedFiles.isEmpty()) {
            Text(
                text = "Tip: You can also use Android's Share menu from Gallery or Files.",
                color = TextMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            val totalSize = uiState.selectedFiles.sumOf { it.sizeBytes }
            Text(
                text = "${uiState.selectedFiles.size} file(s) • Total ${formatBytes(totalSize)}",
                color = TextDark,
                fontWeight = FontWeight.Medium,
                style = MaterialTheme.typography.bodyMedium,
            )
            uiState.selectedFiles.take(5).forEach { file ->
                Text(
                    text = "• ${file.name} (${formatBytes(file.sizeBytes)})",
                    color = TextMuted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (uiState.selectedFiles.size > 5) {
                Text(
                    text = "• ...and ${uiState.selectedFiles.size - 5} more",
                    color = TextMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun BrowserShareCard(
    uiState: MainUiState,
    onTogglePin: (Boolean) -> Unit,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current

    SectionCard(title = "2. Share in Browser") {
        Text(
            text = "Open the link below in Microsoft Edge or Chrome on any PC on the same Wi-Fi.",
            color = TextMuted,
            style = MaterialTheme.typography.bodySmall,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Require 4-digit PIN",
                    color = TextDark,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp,
                )
                if (uiState.browserPinEnabled && uiState.browserPin.isNotBlank()) {
                    Text(
                        text = "PIN: ${uiState.browserPin}",
                        color = SelectedBorder,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                    )
                }
            }
            Switch(
                checked = uiState.browserPinEnabled,
                onCheckedChange = onTogglePin,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = NavyPrimary,
                    checkedThumbColor = Color.White,
                ),
            )
        }

        if (!uiState.isBrowserServerRunning) {
            Button(
                onClick = onStartClick,
                enabled = uiState.selectedFiles.isNotEmpty(),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SuccessGreen,
                    contentColor = Color.White,
                    disabledContainerColor = DisabledBg,
                    disabledContentColor = DisabledText,
                ),
                contentPadding = PaddingValues(vertical = 13.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Start Browser Share",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
            }
        } else {
            val url = uiState.browserUrl.orEmpty()
            val fallbackUrl = uiState.browserFallbackUrl.orEmpty()
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = SelectedBg,
                border = BorderStroke(1.dp, SelectedBorder),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (uiState.browserMdnsActive) {
                            "Bookmark link (open in Edge / Chrome):"
                        } else {
                            "Open in Edge / Chrome:"
                        },
                        color = TextMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = url,
                            color = TextDark,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { clipboard.setText(AnnotatedString(url)) }) {
                            Text("Copy", color = SelectedBorder, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    if (uiState.browserMdnsActive && fallbackUrl.isNotBlank() && fallbackUrl != url) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Direct IP: $fallbackUrl",
                                color = TextMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { clipboard.setText(AnnotatedString(fallbackUrl)) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text("Copy IP", color = TextMuted, fontSize = 12.sp)
                            }
                        }
                    }

                    val stats = uiState.browserStats
                    val statusLine = if (stats.bytesServed > 0L) {
                        "Served ${formatBytes(stats.bytesServed)} @ ${formatSpeed(stats.speedBytesPerSec)} • ${stats.downloadsCompleted} download(s)"
                    } else {
                        "Waiting for PC browser to connect..."
                    }
                    Text(
                        text = statusLine,
                        color = if (stats.downloadsCompleted > 0) SuccessGreen else TextMuted,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (stats.downloadsCompleted > 0) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }

            OutlinedButton(
                onClick = onStopClick,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, ErrorRed),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = CardWhite,
                    contentColor = ErrorRed,
                ),
                contentPadding = PaddingValues(vertical = 12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Stop Sharing",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
            }
        }

        uiState.browserError?.let { err ->
            Text(
                text = "✖ $err",
                color = ErrorRed,
                style = MaterialTheme.typography.bodySmall,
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
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = CardWhite),
        border = BorderStroke(1.dp, CardBorder),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                color = TextDark,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleSmall,
            )
            content()
        }
    }
}
