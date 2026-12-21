package com.example.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BeamDropApplication
import com.example.billing.BillingUiState
import com.example.data.db.TransferItemEntity
import com.example.data.db.TransferSessionEntity
import com.example.data.preferences.DeviceVisibility
import com.example.data.preferences.UserPreferences
import com.example.transfer.model.ActiveTransferSnapshot
import com.example.transfer.model.DiscoveredDevice
import com.example.transfer.model.IncomingConnectionRequest
import com.example.transfer.model.SelectedFile
import com.example.transfer.qr.QrPairingManager
import com.example.transfer.qr.QrPairingSession
import com.example.transfer.qr.QrParseResult
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class BeamDropViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as BeamDropApplication
    private val prefsRepo = app.preferencesRepository
    private val historyRepo = app.transferRepository
    private val storageManager = app.storageManager
    private val transferManager = app.transferManager
    private val billingManager = app.billingManager

    val preferences: StateFlow<UserPreferences> = prefsRepo.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, UserPreferences())

    val billingState: StateFlow<BillingUiState> = billingManager.uiState

    private val _preferencesLoaded = MutableStateFlow(false)
    val preferencesLoaded: StateFlow<Boolean> = _preferencesLoaded.asStateFlow()

    val historySessions: StateFlow<List<TransferSessionEntity>> = historyRepo.sessions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val discoveredDevices: StateFlow<List<DiscoveredDevice>> = transferManager.discoveredDevices
    val isDiscovering: StateFlow<Boolean> = transferManager.isDiscovering
    val isAdvertising: StateFlow<Boolean> = transferManager.isAdvertising
    val discoveryError: StateFlow<String?> = transferManager.discoveryError
    val incomingRequest: StateFlow<IncomingConnectionRequest?> = transferManager.incomingRequest
    val activeTransfer: StateFlow<ActiveTransferSnapshot> = transferManager.activeTransfer
    val expectedQrPairing: StateFlow<QrPairingSession?> = transferManager.expectedQrPairing

    private val _selectedFiles = MutableStateFlow<List<SelectedFile>>(emptyList())
    val selectedFiles: StateFlow<List<SelectedFile>> = _selectedFiles.asStateFlow()

    private val _isInspectingFiles = MutableStateFlow(false)
    val isInspectingFiles: StateFlow<Boolean> = _isInspectingFiles.asStateFlow()

    private val _currentQrSession = MutableStateFlow<QrPairingSession?>(null)
    val currentQrSession: StateFlow<QrPairingSession?> = _currentQrSession.asStateFlow()

    private val _currentQrBitmap = MutableStateFlow<Bitmap?>(null)
    val currentQrBitmap: StateFlow<Bitmap?> = _currentQrBitmap.asStateFlow()

    private val _qrScanStatus = MutableStateFlow<String?>(null)
    val qrScanStatus: StateFlow<String?> = _qrScanStatus.asStateFlow()

    init {
        viewModelScope.launch {
            prefsRepo.preferencesFlow.first()
            _preferencesLoaded.value = true
        }
    }

    // --- Profile & Settings ---
    fun saveProfile(name: String, avatarId: Int, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            prefsRepo.saveProfile(name, avatarId)
            onDone()
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { prefsRepo.setThemeMode(mode) }
    }

    fun setDeviceVisibility(visibility: DeviceVisibility) {
        viewModelScope.launch { prefsRepo.setDeviceVisibility(visibility) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setNotificationsEnabled(enabled) }
    }

    fun setReceiveFolder(uri: Uri?, label: String) {
        viewModelScope.launch { prefsRepo.setReceiveFolder(uri?.toString(), label) }
    }

    // --- File Selection ---
    fun addSelectedUris(uris: List<Uri>, onComplete: () -> Unit = {}) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _isInspectingFiles.value = true
            val inspected = storageManager.inspectSelectedUris(uris)
            _selectedFiles.update { existing ->
                val existingUris = existing.map { it.uri }.toSet()
                existing + inspected.filterNot { it.uri in existingUris }
            }
            _isInspectingFiles.value = false
            onComplete()
        }
    }

    fun removeSelectedFile(fileId: String) {
        _selectedFiles.update { list -> list.filterNot { it.id == fileId } }
    }

    fun clearSelectedFiles() {
        _selectedFiles.value = emptyList()
    }

    // --- Discovery & Receiving ---
    fun startDiscovery(qrSession: QrPairingSession? = null) {
        transferManager.startDiscovery(qrSession)
    }

    fun stopDiscovery() {
        transferManager.stopDiscovery()
    }

    fun startReceiving(withQrSession: Boolean = false) {
        if (withQrSession) {
            refreshQrSession()
        } else {
            transferManager.startAdvertising(null)
        }
    }

    fun stopReceiving() {
        transferManager.stopAdvertising()
        _currentQrSession.value = null
        _currentQrBitmap.value = null
    }

    fun refreshQrSession() {
        viewModelScope.launch {
            val prefs = prefsRepo.preferencesFlow.first()
            val session = QrPairingManager.createShortLivedSession(prefs.deviceName, prefs.avatarId)
            val bitmap = QrPairingManager.generateQrBitmap(session.toPayloadJson())
            _currentQrSession.value = session
            _currentQrBitmap.value = bitmap
            transferManager.startAdvertising(session.pairingCode)
        }
    }

    fun handleQrScanned(rawText: String, onValidPairing: (QrPairingSession) -> Unit) {
        when (val res = QrPairingManager.parseAndValidate(rawText)) {
            is QrParseResult.Valid -> {
                _qrScanStatus.value = null
                transferManager.startDiscovery(res.session)
                onValidPairing(res.session)
            }
            is QrParseResult.Expired -> {
                _qrScanStatus.value = "This QR code from ${res.deviceName} has expired. Ask them to refresh it."
            }
            is QrParseResult.Invalid -> {
                _qrScanStatus.value = res.reason
            }
        }
    }

    fun clearQrScanStatus() {
        _qrScanStatus.value = null
    }

    fun clearExpectedQr() {
        transferManager.clearExpectedQr()
    }

    // --- Transfer Controls ---
    fun sendSelectedFilesTo(device: DiscoveredDevice) {
        val files = _selectedFiles.value
        if (files.isEmpty()) return
        transferManager.connectAndSend(device, files)
    }

    fun acceptIncomingTransfer() {
        transferManager.acceptIncomingTransfer()
    }

    fun declineIncomingTransfer() {
        transferManager.declineIncomingTransfer()
    }

    fun cancelActiveTransfer() {
        transferManager.cancelActiveTransfer()
    }

    fun retryFailedItems() {
        transferManager.retryFailedItems()
    }

    fun resetTransferAndSelection() {
        transferManager.resetTransferState()
        _selectedFiles.value = emptyList()
    }

    fun resetTransferState() {
        transferManager.resetTransferState()
    }

    // --- History ---
    fun observeHistorySession(sessionId: String): Flow<TransferSessionEntity?> =
        historyRepo.observeSession(sessionId)

    fun observeHistoryItems(sessionId: String): Flow<List<TransferItemEntity>> =
        historyRepo.observeItems(sessionId)

    fun deleteHistorySession(sessionId: String) {
        viewModelScope.launch { historyRepo.deleteSession(sessionId) }
    }

    fun clearAllHistory() {
        viewModelScope.launch { historyRepo.clearAllHistory() }
    }

    // --- Billing ---
    fun purchaseRemoveAds(activity: Activity) {
        billingManager.launchPurchase(activity)
    }

    fun restorePurchases() {
        billingManager.restorePurchases(silent = false)
    }
}
