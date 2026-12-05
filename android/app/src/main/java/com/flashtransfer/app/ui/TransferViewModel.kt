package com.flashtransfer.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.flashtransfer.app.model.DiscoveredReceiver
import com.flashtransfer.app.model.SelectedFile
import com.flashtransfer.app.model.TransferStatus
import com.flashtransfer.app.network.DiscoveryClient
import com.flashtransfer.app.network.FileSender
import com.flashtransfer.app.network.ProtocolFraming
import com.flashtransfer.app.util.UriFileHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MainUiState(
    val isScanning: Boolean = false,
    val receivers: List<DiscoveredReceiver> = emptyList(),
    val selectedReceiver: DiscoveredReceiver? = null,
    val manualIp: String = "",
    val manualPort: String = ProtocolFraming.DEFAULT_TCP_PORT.toString(),
    val selectedFiles: List<SelectedFile> = emptyList(),
    val transferStatus: TransferStatus = TransferStatus.Idle,
) {
    val activeTargetHost: String?
        get() = manualIp.trim().takeIf { it.isNotEmpty() } ?: selectedReceiver?.ip

    val activeTargetPort: Int
        get() = if (manualIp.trim().isNotEmpty()) {
            manualPort.toIntOrNull() ?: ProtocolFraming.DEFAULT_TCP_PORT
        } else {
            selectedReceiver?.tcpPort ?: ProtocolFraming.DEFAULT_TCP_PORT
        }

    val canSend: Boolean
        get() = selectedFiles.isNotEmpty() &&
            !activeTargetHost.isNullOrBlank() &&
            transferStatus !is TransferStatus.AwaitingAccept &&
            transferStatus !is TransferStatus.Transferring
}

class TransferViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var scanJob: Job? = null
    private var transferJob: Job? = null

    init {
        scanForReceivers()
    }

    fun scanForReceivers() {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _uiState.update { it.copy(isScanning = true) }
            val found = DiscoveryClient.discoverReceivers(getApplication())
            _uiState.update { state ->
                val keptSelection = state.selectedReceiver?.let { current ->
                    found.firstOrNull { it.ip == current.ip && it.tcpPort == current.tcpPort }
                } ?: found.firstOrNull()
                state.copy(
                    isScanning = false,
                    receivers = found,
                    selectedReceiver = keptSelection,
                )
            }
        }
    }

    fun selectReceiver(receiver: DiscoveredReceiver) {
        _uiState.update {
            it.copy(
                selectedReceiver = receiver,
                manualIp = "",
            )
        }
    }

    fun updateManualIp(value: String) {
        _uiState.update { it.copy(manualIp = value) }
    }

    fun updateManualPort(value: String) {
        _uiState.update { it.copy(manualPort = value.filter { ch -> ch.isDigit() }) }
    }

    fun addFilesFromUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val resolved = UriFileHelper.resolveSelectedFiles(getApplication(), uris)
            _uiState.update { state ->
                val existingUris = state.selectedFiles.map { it.uri }.toSet()
                val merged = state.selectedFiles + resolved.filter { it.uri !in existingUris }
                state.copy(
                    selectedFiles = merged,
                    transferStatus = TransferStatus.Idle,
                )
            }
        }
    }

    fun clearFiles() {
        _uiState.update {
            it.copy(
                selectedFiles = emptyList(),
                transferStatus = TransferStatus.Idle,
            )
        }
    }

    fun sendSelectedFiles() {
        val snapshot = _uiState.value
        val host = snapshot.activeTargetHost ?: return
        val port = snapshot.activeTargetPort
        val files = snapshot.selectedFiles
        if (files.isEmpty()) return

        transferJob?.cancel()
        transferJob = viewModelScope.launch {
            try {
                _uiState.update {
                    it.copy(transferStatus = TransferStatus.AwaitingAccept("$host:$port"))
                }
                val result = FileSender.sendFiles(
                    context = getApplication(),
                    host = host,
                    port = port,
                    files = files,
                    onWaitingForAccept = {
                        _uiState.update {
                            it.copy(transferStatus = TransferStatus.AwaitingAccept("$host:$port"))
                        }
                    },
                    onProgress = { progress ->
                        _uiState.update {
                            it.copy(transferStatus = TransferStatus.Transferring(progress))
                        }
                    },
                )
                _uiState.update {
                    it.copy(
                        transferStatus = TransferStatus.Completed(
                            savedNames = result.savedNames,
                            totalBytes = result.totalBytes,
                            avgSpeedBytesPerSec = result.avgSpeedBytesPerSec,
                        )
                    )
                }
            } catch (exc: Exception) {
                _uiState.update {
                    it.copy(
                        transferStatus = TransferStatus.Error(
                            exc.message ?: "Transfer failed"
                        )
                    )
                }
            }
        }
    }
}
