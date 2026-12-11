package com.flashtransfer.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.flashtransfer.app.model.SelectedFile
import com.flashtransfer.app.network.BrowserServerStats
import com.flashtransfer.app.network.BrowserShareServer
import com.flashtransfer.app.util.UriFileHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MainUiState(
    val selectedFiles: List<SelectedFile> = emptyList(),
    val isBrowserServerRunning: Boolean = false,
    val browserUrl: String? = null,
    val browserFallbackUrl: String? = null,
    val browserMdnsActive: Boolean = false,
    val browserPinEnabled: Boolean = false,
    val browserPin: String = "",
    val browserStats: BrowserServerStats = BrowserServerStats(),
    val browserError: String? = null,
)

class TransferViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val browserServer = BrowserShareServer(application) { stats ->
        _uiState.update { it.copy(browserStats = stats) }
    }

    fun addFilesFromUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val resolved = UriFileHelper.resolveSelectedFiles(getApplication(), uris)
            _uiState.update { state ->
                val existingUris = state.selectedFiles.map { it.uri }.toSet()
                val merged = state.selectedFiles + resolved.filter { it.uri !in existingUris }
                if (browserServer.isRunning) {
                    browserServer.updateFiles(merged)
                }
                state.copy(
                    selectedFiles = merged,
                    browserError = null,
                )
            }
        }
    }

    fun clearFiles() {
        if (browserServer.isRunning) {
            browserServer.stop()
        }
        _uiState.update {
            it.copy(
                selectedFiles = emptyList(),
                isBrowserServerRunning = false,
                browserUrl = null,
                browserFallbackUrl = null,
                browserMdnsActive = false,
                browserStats = BrowserServerStats(),
                browserError = null,
            )
        }
    }

    fun toggleBrowserPin(enabled: Boolean) {
        val newPin = if (enabled) {
            _uiState.value.browserPin.ifBlank { (1000..9999).random().toString() }
        } else {
            ""
        }
        if (browserServer.isRunning) {
            browserServer.updatePin(newPin.ifBlank { null })
        }
        _uiState.update {
            it.copy(
                browserPinEnabled = enabled,
                browserPin = newPin,
            )
        }
    }

    fun startBrowserShare() {
        val state = _uiState.value
        if (state.selectedFiles.isEmpty()) {
            _uiState.update { it.copy(browserError = "Pick at least one file first.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pin = if (state.browserPinEnabled) {
                    state.browserPin.ifBlank { (1000..9999).random().toString() }
                } else {
                    null
                }
                val started = browserServer.start(
                    files = state.selectedFiles,
                    requiredPin = pin,
                )
                _uiState.update {
                    it.copy(
                        isBrowserServerRunning = true,
                        browserUrl = started.primaryUrl,
                        browserFallbackUrl = started.fallbackIpUrl,
                        browserMdnsActive = started.mdnsActive,
                        browserPin = pin ?: "",
                        browserStats = BrowserServerStats(),
                        browserError = null,
                    )
                }
            } catch (exc: Exception) {
                _uiState.update {
                    it.copy(
                        isBrowserServerRunning = false,
                        browserUrl = null,
                        browserFallbackUrl = null,
                        browserMdnsActive = false,
                        browserError = exc.message ?: "Failed to start browser server",
                    )
                }
            }
        }
    }

    fun stopBrowserShare() {
        browserServer.stop()
        _uiState.update {
            it.copy(
                isBrowserServerRunning = false,
                browserUrl = null,
                browserFallbackUrl = null,
                browserMdnsActive = false,
                browserError = null,
            )
        }
    }

    override fun onCleared() {
        browserServer.stop()
        super.onCleared()
    }
}
