package com.flashtransfer.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.flashtransfer.app.ui.MainScreen
import com.flashtransfer.app.ui.TransferViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: TransferViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lightBgArgb = Color(0xFFF4F6FA).toArgb()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(lightBgArgb, lightBgArgb),
            navigationBarStyle = SystemBarStyle.light(lightBgArgb, lightBgArgb),
        )
        handleIncomingShareIntent(intent)

        setContent {
            val uiState by viewModel.uiState.collectAsState()
            val filePickerLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenMultipleDocuments(),
            ) { uris ->
                viewModel.addFilesFromUris(uris)
            }

            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Color(0xFF162235),
                    onPrimary = Color.White,
                    background = Color(0xFFF4F6FA),
                    surface = Color.White,
                    onBackground = Color(0xFF111827),
                    onSurface = Color(0xFF111827),
                    outline = Color(0xFFCBD5E1),
                )
            ) {
                MainScreen(
                    uiState = uiState,
                    onPickFilesClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                    onClearFilesClick = { viewModel.clearFiles() },
                    onToggleBrowserPin = { viewModel.toggleBrowserPin(it) },
                    onStartBrowserShare = { viewModel.startBrowserShare() },
                    onStopBrowserShare = { viewModel.stopBrowserShare() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent == null) return
        val sharedUris = when (intent.action) {
            Intent.ACTION_SEND -> {
                listOfNotNull(extractParcelableUri(intent, Intent.EXTRA_STREAM))
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                extractParcelableUriList(intent, Intent.EXTRA_STREAM)
            }
            else -> emptyList()
        }
        if (sharedUris.isNotEmpty()) {
            viewModel.addFilesFromUris(sharedUris)
        }
    }

    @Suppress("DEPRECATION")
    private fun extractParcelableUri(intent: Intent, key: String): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, Uri::class.java)
        } else {
            intent.getParcelableExtra(key)
        }
    }

    @Suppress("DEPRECATION")
    private fun extractParcelableUriList(intent: Intent, key: String): List<Uri> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(key, Uri::class.java).orEmpty()
        } else {
            intent.getParcelableArrayListExtra<Uri>(key).orEmpty()
        }
    }
}
