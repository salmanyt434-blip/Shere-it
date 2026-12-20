package com.example.transfer

import android.content.Context
import android.os.SystemClock
import com.example.data.db.TransferItemEntity
import com.example.data.db.TransferRepository
import com.example.data.db.TransferSessionEntity
import com.example.data.preferences.PreferencesRepository
import com.example.service.TransferForegroundService
import com.example.transfer.model.ActiveTransferSnapshot
import com.example.transfer.model.DiscoveredDevice
import com.example.transfer.model.IncomingConnectionRequest
import com.example.transfer.model.ManifestFileEntry
import com.example.transfer.model.SelectedFile
import com.example.transfer.model.TransferControlMessage
import com.example.transfer.model.TransferDirection
import com.example.transfer.model.TransferItemProgress
import com.example.transfer.model.TransferState
import com.example.transfer.qr.QrPairingSession
import com.example.transfer.storage.IntegrityManager
import com.example.transfer.storage.StorageManager
import com.example.transfer.transport.NearbyTransportProvider
import com.example.transfer.transport.PayloadTransferState
import com.example.transfer.transport.TransportCallbacks
import com.example.transfer.transport.TransportProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Orchestrates real device discovery, authenticated connections, queued streaming multi-file transfers,
 * foreground-service progress notifications, integrity checks, and Room history recording.
 *
 * UI never touches sockets, Nearby callbacks, or file streams directly.
 */
class TransferManager(
    context: Context,
    private val preferencesRepository: PreferencesRepository,
    private val transferRepository: TransferRepository,
    private val transport: TransportProvider = NearbyTransportProvider(context)
) : TransportCallbacks {

    private val appContext = context.applicationContext
    private val storageManager = StorageManager(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    private val _discoveryError = MutableStateFlow<String?>(null)
    val discoveryError: StateFlow<String?> = _discoveryError.asStateFlow()

    private val _incomingRequest = MutableStateFlow<IncomingConnectionRequest?>(null)
    val incomingRequest: StateFlow<IncomingConnectionRequest?> = _incomingRequest.asStateFlow()

    private val _activeTransfer = MutableStateFlow(ActiveTransferSnapshot())
    val activeTransfer: StateFlow<ActiveTransferSnapshot> = _activeTransfer.asStateFlow()

    private val _expectedQrPairing = MutableStateFlow<QrPairingSession?>(null)
    val expectedQrPairing: StateFlow<QrPairingSession?> = _expectedQrPairing.asStateFlow()

    private var outgoingQueue: List<SelectedFile> = emptyList()
    private val payloadToFileId = ConcurrentHashMap<Long, String>()
    private val fileIdToPayload = ConcurrentHashMap<String, Long>()
    private val receivedTempFiles = ConcurrentHashMap<Long, File>()
    private val manifestMap = ConcurrentHashMap<String, ManifestFileEntry>()
    private val payloadProgressBytes = ConcurrentHashMap<Long, Long>()

    // Real speed calculation tracking
    private var lastSpeedSampleTimeMs: Long = 0L
    private var lastSpeedSampleBytes: Long = 0L
    private var smoothedSpeedBytesPerSec: Long = 0L
    private var lastNotificationTimeMs: Long = 0L
    private var pendingOutgoingIndex: Int = 0
    private var isSendingManifestActive: Boolean = false
    private var sessionRecorded: Boolean = false

    init {
        TransferForegroundService.onCancelCallback = {
            cancelActiveTransfer()
        }
    }

    fun startDiscovery(expectedQrSession: QrPairingSession? = null) {
        _discoveryError.value = null
        _expectedQrPairing.value = expectedQrSession
        _discoveredDevices.value = emptyList()
        if (!PermissionHelper.hasNearbyPermissions(appContext)) {
            _discoveryError.value = "Nearby permissions are required to find devices."
            _isDiscovering.value = false
            return
        }
        transport.stopDiscovery()
        transport.startDiscovery(this) { result ->
            result.onSuccess {
                _isDiscovering.value = true
                _discoveryError.value = null
            }.onFailure { err ->
                _isDiscovering.value = false
                _discoveryError.value = err.localizedMessage
                    ?: "Could not start nearby discovery. Check Wi-Fi and Bluetooth."
            }
        }
    }

    fun stopDiscovery() {
        transport.stopDiscovery()
        _isDiscovering.value = false
        _discoveredDevices.value = emptyList()
    }

    fun startAdvertising(pairingCode: String? = null) {
        _discoveryError.value = null
        if (!PermissionHelper.hasNearbyPermissions(appContext)) {
            _discoveryError.value = "Nearby permissions are required to receive files."
            _isAdvertising.value = false
            return
        }
        scope.launch {
            val prefs = preferencesRepository.preferencesFlow.first()
            transport.stopAdvertising()
            transport.startAdvertising(
                localDeviceName = prefs.deviceName,
                avatarId = prefs.avatarId,
                pairingCode = pairingCode,
                callbacks = this@TransferManager
            ) { result ->
                result.onSuccess {
                    _isAdvertising.value = true
                    _discoveryError.value = null
                }.onFailure { err ->
                    _isAdvertising.value = false
                    _discoveryError.value = err.localizedMessage
                        ?: "Could not make this device visible. Check Wi-Fi and Bluetooth."
                }
            }
        }
    }

    fun stopAdvertising() {
        transport.stopAdvertising()
        _isAdvertising.value = false
    }

    fun clearExpectedQr() {
        _expectedQrPairing.value = null
    }

    fun connectAndSend(device: DiscoveredDevice, files: List<SelectedFile>) {
        if (files.isEmpty()) return
        outgoingQueue = files
        sessionRecorded = false
        resetSpeedTracking()
        payloadToFileId.clear()
        fileIdToPayload.clear()
        payloadProgressBytes.clear()
        manifestMap.clear()

        val totalBytes = files.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val sessionId = UUID.randomUUID().toString()
        val items = files.map { file ->
            TransferItemProgress(
                fileId = file.id,
                fileName = file.displayName,
                mimeType = file.mimeType,
                sizeBytes = file.sizeBytes,
                status = TransferState.QUEUED
            )
        }

        _activeTransfer.value = ActiveTransferSnapshot(
            sessionId = sessionId,
            direction = TransferDirection.SENT,
            state = TransferState.CONNECTING,
            peerEndpointId = device.endpointId,
            peerName = device.displayName,
            peerAvatarId = device.avatarId,
            items = items,
            totalBytes = totalBytes,
            startedAtMs = System.currentTimeMillis()
        )

        scope.launch {
            val prefs = preferencesRepository.preferencesFlow.first()
            transport.stopDiscovery()
            _isDiscovering.value = false
            transport.requestConnection(
                remoteEndpointId = device.endpointId,
                localDeviceName = prefs.deviceName,
                avatarId = prefs.avatarId,
                fileCount = files.size,
                totalBytes = totalBytes,
                pairingCode = _expectedQrPairing.value?.pairingCode,
                callbacks = this@TransferManager
            ) { result ->
                result.onFailure { err ->
                    _activeTransfer.update {
                        it.copy(
                            state = TransferState.FAILED,
                            errorMessage = err.localizedMessage ?: "Failed to connect to ${device.displayName}."
                        )
                    }
                }
            }
        }
    }

    fun acceptIncomingTransfer() {
        val req = _incomingRequest.value ?: return
        _incomingRequest.value = null
        sessionRecorded = false
        resetSpeedTracking()
        payloadToFileId.clear()
        fileIdToPayload.clear()
        receivedTempFiles.clear()
        manifestMap.clear()
        payloadProgressBytes.clear()

        _activeTransfer.value = ActiveTransferSnapshot(
            sessionId = UUID.randomUUID().toString(),
            direction = TransferDirection.RECEIVED,
            state = TransferState.CONNECTING,
            peerEndpointId = req.endpointId,
            peerName = req.deviceName,
            peerAvatarId = req.avatarId,
            authDigits = req.authDigits,
            totalBytes = req.declaredTotalBytes,
            startedAtMs = System.currentTimeMillis()
        )
        transport.acceptConnection(req.endpointId, this)
    }

    fun declineIncomingTransfer() {
        val req = _incomingRequest.value ?: return
        _incomingRequest.value = null
        transport.rejectConnection(req.endpointId)
    }

    fun cancelActiveTransfer() {
        val snap = _activeTransfer.value
        val endpoint = snap.peerEndpointId
        if (endpoint != null) {
            runCatching {
                val msg = TransferControlMessage(type = "CANCEL_SESSION")
                transport.sendBytes(endpoint, json.encodeToString(msg).encodeToByteArray())
            }
            payloadToFileId.keys.forEach { pid -> transport.cancelPayload(pid) }
            transport.disconnect(endpoint)
        }
        isSendingManifestActive = false
        TransferForegroundService.stop(appContext)
        _incomingRequest.value = null
        _activeTransfer.update {
            if (it.state == TransferState.IDLE || it.state == TransferState.COMPLETED) it
            else it.copy(
                state = TransferState.CANCELLED,
                speedBytesPerSec = 0L,
                durationMs = (System.currentTimeMillis() - it.startedAtMs).coerceAtLeast(0L)
            )
        }
        persistSessionIfNeeded()
        cleanupTempFiles()
    }

    fun retryFailedItems() {
        val snap = _activeTransfer.value
        if (snap.direction != TransferDirection.SENT || snap.peerEndpointId == null) return
        val failedIds = snap.items.filter {
            it.status == TransferState.FAILED || it.status == TransferState.STORAGE_ERROR
        }.map { it.fileId }.toSet()
        if (failedIds.isEmpty()) return

        _activeTransfer.update { current ->
            current.copy(
                state = TransferState.RETRYING,
                errorMessage = null,
                items = current.items.map { item ->
                    if (item.fileId in failedIds) {
                        item.copy(status = TransferState.QUEUED, bytesTransferred = 0L, errorMessage = null)
                    } else item
                }
            )
        }
        pendingOutgoingIndex = 0
        sendNextFileInQueue()
    }

    fun resetTransferState() {
        TransferForegroundService.stop(appContext)
        _activeTransfer.value = ActiveTransferSnapshot()
        _incomingRequest.value = null
        isSendingManifestActive = false
        cleanupTempFiles()
    }

    fun releaseAll() {
        TransferForegroundService.stop(appContext)
        transport.stopAll()
        _isDiscovering.value = false
        _isAdvertising.value = false
        _discoveredDevices.value = emptyList()
        cleanupTempFiles()
    }

    // --- TransportCallbacks ---

    override fun onDeviceFound(device: DiscoveredDevice) {
        _discoveredDevices.update { list ->
            val filtered = list.filterNot { it.endpointId == device.endpointId }
            filtered + device
        }
        // If user scanned a valid QR code and this discovered device matches the short-lived pairing code,
        // promote it to the top of the list (user still confirms connection clearly).
        val qr = _expectedQrPairing.value
        if (qr != null && !qr.isExpired() && device.pairingCode == qr.pairingCode) {
            _discoveredDevices.update { list ->
                val match = list.firstOrNull { it.endpointId == device.endpointId }
                if (match != null) listOf(match) + list.filterNot { it.endpointId == device.endpointId }
                else list
            }
        }
    }

    override fun onDeviceLost(endpointId: String) {
        _discoveredDevices.update { list -> list.filterNot { it.endpointId == endpointId } }
    }

    override fun onConnectionInitiated(
        request: IncomingConnectionRequest,
        initiatedBySelf: Boolean
    ) {
        if (initiatedBySelf) {
            // Sender side: automatically open transport channel once user tapped the peer;
            // receiver still MUST manually tap Accept/Decline before any file transfers.
            _activeTransfer.update {
                it.copy(
                    state = TransferState.WAITING_FOR_ACCEPT,
                    authDigits = request.authDigits,
                    peerName = request.deviceName.ifBlank { it.peerName }
                )
            }
            transport.acceptConnection(request.endpointId, this)
        } else {
            // Receiver side: NEVER auto-accept normal incoming transfers!
            _incomingRequest.value = request
        }
    }

    override fun onConnectionAccepted(endpointId: String) {
        val snap = _activeTransfer.value
        if (snap.direction == TransferDirection.SENT) {
            _activeTransfer.update {
                it.copy(
                    state = TransferState.ACCEPTED,
                    peerEndpointId = endpointId,
                    startedAtMs = System.currentTimeMillis()
                )
            }
            sendManifestAndStartQueue(endpointId)
        } else {
            _activeTransfer.update {
                it.copy(
                    state = TransferState.ACCEPTED,
                    peerEndpointId = endpointId,
                    startedAtMs = System.currentTimeMillis()
                )
            }
        }
    }

    override fun onConnectionRejected(endpointId: String, reason: String) {
        TransferForegroundService.stop(appContext)
        _activeTransfer.update {
            it.copy(
                state = TransferState.FAILED,
                errorMessage = reason,
                speedBytesPerSec = 0L
            )
        }
        persistSessionIfNeeded()
    }

    override fun onDisconnected(endpointId: String) {
        val snap = _activeTransfer.value
        if (snap.peerEndpointId != endpointId) return
        if (snap.state == TransferState.COMPLETED || snap.state == TransferState.CANCELLED) return
        TransferForegroundService.stop(appContext)
        isSendingManifestActive = false
        _activeTransfer.update {
            it.copy(
                state = TransferState.CONNECTION_LOST,
                speedBytesPerSec = 0L,
                errorMessage = "Connection to ${it.peerName.ifBlank { "device" }} was lost."
            )
        }
        persistSessionIfNeeded()
        cleanupTempFiles()
    }

    override fun onBytesReceived(endpointId: String, bytes: ByteArray) {
        val text = runCatching { bytes.decodeToString() }.getOrNull() ?: return
        val msg = runCatching { json.decodeFromString<TransferControlMessage>(text) }.getOrNull() ?: return
        when (msg.type) {
            "MANIFEST" -> handleManifestReceived(msg)
            "FILE_BIND" -> handleFileBindReceived(msg)
            "FILE_ACK" -> handleFileAckReceived(msg)
            "CANCEL_SESSION" -> {
                isSendingManifestActive = false
                TransferForegroundService.stop(appContext)
                _activeTransfer.update {
                    it.copy(
                        state = TransferState.CANCELLED,
                        speedBytesPerSec = 0L,
                        durationMs = (System.currentTimeMillis() - it.startedAtMs).coerceAtLeast(0L)
                    )
                }
                persistSessionIfNeeded()
                cleanupTempFiles()
            }
            "SESSION_DONE" -> {
                finalizeSessionCompleted()
            }
        }
    }

    override fun onFilePayloadReceived(endpointId: String, payloadId: Long, tempFile: File) {
        receivedTempFiles[payloadId] = tempFile
        // If FILE_BIND already arrived before file payload, finalize once status hits SUCCESS.
    }

    override fun onPayloadTransferProgress(
        endpointId: String,
        payloadId: Long,
        bytesTransferred: Long,
        totalBytes: Long,
        state: PayloadTransferState
    ) {
        val fileId = payloadToFileId[payloadId] ?: return
        payloadProgressBytes[payloadId] = bytesTransferred.coerceAtLeast(0L)
        val snap = _activeTransfer.value
        val sumTransferred = payloadProgressBytes.values.sum()
        val speed = updateSpeedSample(sumTransferred)

        val updatedItems = snap.items.map { item ->
            if (item.fileId == fileId) {
                val itemState = when (state) {
                    PayloadTransferState.IN_PROGRESS -> TransferState.TRANSFERRING
                    PayloadTransferState.SUCCESS ->
                        if (snap.direction == TransferDirection.SENT) TransferState.TRANSFERRING // wait for ACK
                        else TransferState.TRANSFERRING // finalizing
                    PayloadTransferState.FAILURE -> TransferState.FAILED
                    PayloadTransferState.CANCELLED -> TransferState.CANCELLED
                }
                item.copy(
                    bytesTransferred = bytesTransferred.coerceAtLeast(0L),
                    status = if (item.status == TransferState.COMPLETED) item.status else itemState
                )
            } else item
        }

        val currentItem = updatedItems.firstOrNull { it.fileId == fileId }
        val overallState = when {
            state == PayloadTransferState.CANCELLED -> TransferState.CANCELLED
            snap.state == TransferState.CANCELLED -> TransferState.CANCELLED
            else -> TransferState.TRANSFERRING
        }

        _activeTransfer.update {
            it.copy(
                state = overallState,
                items = updatedItems,
                currentFileName = currentItem?.fileName ?: it.currentFileName,
                currentFileBytes = bytesTransferred.coerceAtLeast(0L),
                currentFileTotalBytes = currentItem?.sizeBytes ?: totalBytes,
                totalBytesTransferred = sumTransferred.coerceAtLeast(it.totalBytesTransferred),
                speedBytesPerSec = speed
            )
        }

        maybeUpdateForegroundNotification()

        if (state == PayloadTransferState.SUCCESS) {
            if (snap.direction == TransferDirection.RECEIVED) {
                finalizeIncomingPayload(endpointId, payloadId, fileId)
            }
        } else if (state == PayloadTransferState.FAILURE) {
            if (snap.direction == TransferDirection.SENT) {
                pendingOutgoingIndex++
                sendNextFileInQueue()
            }
        }
    }

    override fun onError(message: String) {
        _discoveryError.value = message
    }

    // --- Sender Logic ---

    private fun sendManifestAndStartQueue(endpointId: String) {
        scope.launch {
            isSendingManifestActive = true
            val snap = _activeTransfer.value
            val entries = outgoingQueue.map { file ->
                // Stream SHA-256 for files <= 250 MB so huge 1-5 GB+ transfers don't stall before starting
                val sha = if (file.sizeBytes in 0L..IntegrityManager.MAX_SYNC_HASH_BYTES) {
                    IntegrityManager.computeSha256(appContext, file.uri)
                } else null
                ManifestFileEntry(
                    id = file.id,
                    name = file.displayName,
                    mime = file.mimeType,
                    size = file.sizeBytes,
                    sha256 = sha
                )
            }
            val manifestMsg = TransferControlMessage(
                type = "MANIFEST",
                sessionId = snap.sessionId ?: UUID.randomUUID().toString(),
                files = entries
            )
            transport.sendBytes(endpointId, json.encodeToString(manifestMsg).encodeToByteArray())
            _activeTransfer.update { it.copy(state = TransferState.TRANSFERRING) }
            pendingOutgoingIndex = 0
            sendNextFileInQueue()
        }
    }

    private fun sendNextFileInQueue() {
        if (!isSendingManifestActive) return
        val snap = _activeTransfer.value
        val endpointId = snap.peerEndpointId ?: return

        while (pendingOutgoingIndex < outgoingQueue.size) {
            val file = outgoingQueue[pendingOutgoingIndex]
            val itemState = snap.items.firstOrNull { it.fileId == file.id }?.status
            if (itemState == TransferState.COMPLETED) {
                pendingOutgoingIndex++
                continue
            }
            val pfd = runCatching {
                appContext.contentResolver.openFileDescriptor(file.uri, "r")
            }.getOrNull()

            if (pfd == null) {
                markItemStatus(
                    file.id,
                    TransferState.PERMISSION_ERROR,
                    error = "Could not open ${file.displayName}. Permission may have expired."
                )
                pendingOutgoingIndex++
                continue
            }

            _activeTransfer.update {
                it.copy(
                    currentFileIndex = pendingOutgoingIndex,
                    currentFileName = file.displayName,
                    currentFileBytes = 0L,
                    currentFileTotalBytes = file.sizeBytes
                )
            }

            transport.sendFile(
                endpointId = endpointId,
                pfd = pfd,
                onPayloadCreated = { payloadId ->
                    payloadToFileId[payloadId] = file.id
                    fileIdToPayload[file.id] = payloadId
                    val bind = TransferControlMessage(
                        type = "FILE_BIND",
                        fileId = file.id,
                        payloadId = payloadId
                    )
                    transport.sendBytes(endpointId, json.encodeToString(bind).encodeToByteArray())
                },
                onError = { err ->
                    markItemStatus(file.id, TransferState.FAILED, error = err)
                    pendingOutgoingIndex++
                    sendNextFileInQueue()
                }
            )
            return
        }

        // All files dispatched; check completion once all ACKs return.
        if (snap.items.isNotEmpty() && snap.items.all {
                it.status == TransferState.COMPLETED ||
                    it.status == TransferState.FAILED ||
                    it.status == TransferState.PERMISSION_ERROR
            }
        ) {
            transport.sendBytes(
                endpointId,
                json.encodeToString(TransferControlMessage(type = "SESSION_DONE")).encodeToByteArray()
            )
            finalizeSessionCompleted()
        }
    }

    private fun handleFileAckReceived(msg: TransferControlMessage) {
        if (msg.ok) {
            markItemStatus(msg.fileId, TransferState.COMPLETED, verified = msg.verified)
        } else {
            markItemStatus(msg.fileId, TransferState.FAILED, error = msg.error ?: "Receiver failed to save file.")
        }

        val snap = _activeTransfer.value
        val allDone = snap.items.isNotEmpty() && snap.items.all {
            it.status == TransferState.COMPLETED ||
                it.status == TransferState.FAILED ||
                it.status == TransferState.PERMISSION_ERROR ||
                it.status == TransferState.STORAGE_ERROR
        }
        if (allDone) {
            snap.peerEndpointId?.let { endpoint ->
                transport.sendBytes(
                    endpoint,
                    json.encodeToString(TransferControlMessage(type = "SESSION_DONE")).encodeToByteArray()
                )
            }
            finalizeSessionCompleted()
        } else {
            pendingOutgoingIndex++
            sendNextFileInQueue()
        }
    }

    // --- Receiver Logic ---

    private fun handleManifestReceived(msg: TransferControlMessage) {
        val entries = msg.files
        manifestMap.clear()
        entries.forEach { manifestMap[it.id] = it }
        val totalBytes = entries.sumOf { it.size.coerceAtLeast(0L) }
        val items = entries.map { entry ->
            TransferItemProgress(
                fileId = entry.id,
                fileName = entry.name,
                mimeType = entry.mime,
                sizeBytes = entry.size,
                sha256 = entry.sha256,
                status = TransferState.QUEUED
            )
        }
        _activeTransfer.update {
            it.copy(
                sessionId = msg.sessionId.ifBlank { it.sessionId },
                state = TransferState.TRANSFERRING,
                items = items,
                totalBytes = totalBytes
            )
        }
    }

    private fun handleFileBindReceived(msg: TransferControlMessage) {
        payloadToFileId[msg.payloadId] = msg.fileId
        fileIdToPayload[msg.fileId] = msg.payloadId
    }

    private fun finalizeIncomingPayload(endpointId: String, payloadId: Long, fileId: String) {
        val entry = manifestMap[fileId] ?: return
        val tempFile = receivedTempFiles.remove(payloadId) ?: return
        scope.launch {
            val prefs = preferencesRepository.preferencesFlow.first()
            val result = storageManager.finalizeReceivedFile(
                tempSource = tempFile,
                rawFileName = entry.name,
                mimeType = entry.mime,
                expectedBytes = entry.size,
                expectedSha256 = entry.sha256,
                customTreeUriString = prefs.receiveFolderUri
            )
            result.onSuccess { finalized ->
                markItemStatus(
                    fileId = fileId,
                    status = TransferState.COMPLETED,
                    verified = finalized.verified,
                    savedUri = finalized.uriString,
                    bytes = finalized.bytesWritten
                )
                val ack = TransferControlMessage(
                    type = "FILE_ACK",
                    fileId = fileId,
                    ok = true,
                    verified = finalized.verified
                )
                transport.sendBytes(endpointId, json.encodeToString(ack).encodeToByteArray())
            }.onFailure { err ->
                val state = if (err.message?.contains("storage", ignoreCase = true) == true) {
                    TransferState.STORAGE_ERROR
                } else TransferState.FAILED
                markItemStatus(
                    fileId = fileId,
                    status = state,
                    error = err.localizedMessage ?: "Failed to save received file."
                )
                val ack = TransferControlMessage(
                    type = "FILE_ACK",
                    fileId = fileId,
                    ok = false,
                    verified = false,
                    error = err.localizedMessage
                )
                transport.sendBytes(endpointId, json.encodeToString(ack).encodeToByteArray())
            }
        }
    }

    private fun markItemStatus(
        fileId: String,
        status: TransferState,
        verified: Boolean = false,
        savedUri: String? = null,
        bytes: Long? = null,
        error: String? = null
    ) {
        _activeTransfer.update { snap ->
            val updated = snap.items.map { item ->
                if (item.fileId == fileId) {
                    item.copy(
                        status = status,
                        verified = verified || item.verified,
                        savedUri = savedUri ?: item.savedUri,
                        bytesTransferred = bytes ?: if (status == TransferState.COMPLETED) item.sizeBytes else item.bytesTransferred,
                        errorMessage = error
                    )
                } else item
            }
            snap.copy(items = updated)
        }
    }

    private fun finalizeSessionCompleted() {
        isSendingManifestActive = false
        TransferForegroundService.stop(appContext)
        val snap = _activeTransfer.value
        val durationMs = (System.currentTimeMillis() - snap.startedAtMs).coerceAtLeast(1L)
        val total = snap.totalBytesTransferred.coerceAtLeast(
            snap.items.filter { it.status == TransferState.COMPLETED }.sumOf { it.sizeBytes }
        )
        val avgSpeed = if (durationMs > 0L) (total * 1000L) / durationMs else 0L
        val finalState = if (snap.failedCount > 0 && snap.completedCount == 0) {
            TransferState.FAILED
        } else {
            TransferState.COMPLETED
        }
        _activeTransfer.update {
            it.copy(
                state = finalState,
                totalBytesTransferred = total,
                durationMs = durationMs,
                speedBytesPerSec = 0L,
                averageSpeedBytesPerSec = avgSpeed
            )
        }
        persistSessionIfNeeded()
        snap.peerEndpointId?.let { transport.disconnect(it) }
    }

    private fun persistSessionIfNeeded() {
        if (sessionRecorded) return
        val snap = _activeTransfer.value
        val sessionId = snap.sessionId ?: return
        if (snap.items.isEmpty()) return
        sessionRecorded = true
        val durationMs = if (snap.durationMs > 0L) snap.durationMs
        else (System.currentTimeMillis() - snap.startedAtMs).coerceAtLeast(1L)
        val totalTransferred = snap.totalBytesTransferred
        val avgSpeed = if (durationMs > 0L) (totalTransferred * 1000L) / durationMs else 0L

        val sessionEntity = TransferSessionEntity(
            sessionId = sessionId,
            direction = snap.direction.name,
            peerDeviceName = snap.peerName.ifBlank { "Nearby Device" },
            peerAvatarId = snap.peerAvatarId,
            timestampMs = snap.startedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
            fileCount = snap.items.size,
            completedCount = snap.completedCount,
            failedCount = snap.failedCount,
            totalBytes = snap.totalBytes,
            transferredBytes = totalTransferred,
            durationMs = durationMs,
            averageSpeedBytesPerSec = avgSpeed,
            status = snap.state.name
        )
        val itemEntities = snap.items.map { item ->
            TransferItemEntity(
                sessionId = sessionId,
                fileName = item.fileName,
                mimeType = item.mimeType,
                sizeBytes = item.sizeBytes,
                transferredBytes = item.bytesTransferred,
                status = item.status.name,
                savedUri = item.savedUri,
                checksumSha256 = item.sha256,
                verified = item.verified,
                errorMessage = item.errorMessage
            )
        }
        scope.launch {
            transferRepository.recordSession(sessionEntity, itemEntities)
        }
    }

    private fun resetSpeedTracking() {
        lastSpeedSampleTimeMs = SystemClock.elapsedRealtime()
        lastSpeedSampleBytes = 0L
        smoothedSpeedBytesPerSec = 0L
        lastNotificationTimeMs = 0L
    }

    private fun updateSpeedSample(totalTransferred: Long): Long {
        val now = SystemClock.elapsedRealtime()
        val dt = now - lastSpeedSampleTimeMs
        if (dt >= 400L) {
            val deltaBytes = (totalTransferred - lastSpeedSampleBytes).coerceAtLeast(0L)
            val instantSpeed = (deltaBytes * 1000L) / dt
            smoothedSpeedBytesPerSec = if (smoothedSpeedBytesPerSec == 0L) {
                instantSpeed
            } else {
                ((smoothedSpeedBytesPerSec * 7) + (instantSpeed * 3)) / 10
            }
            lastSpeedSampleTimeMs = now
            lastSpeedSampleBytes = totalTransferred
        }
        return smoothedSpeedBytesPerSec
    }

    private fun maybeUpdateForegroundNotification() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotificationTimeMs < 750L) return
        lastNotificationTimeMs = now
        scope.launch {
            val prefs = preferencesRepository.preferencesFlow.first()
            if (!prefs.notificationsEnabled) return@launch
            val snap = _activeTransfer.value
            val title = if (snap.direction == TransferDirection.SENT) "Sending files" else "Receiving files"
            TransferForegroundService.updateProgress(
                context = appContext,
                title = title,
                bytesTransferred = snap.totalBytesTransferred,
                totalBytes = snap.totalBytes,
                speedBytesPerSec = snap.speedBytesPerSec
            )
        }
    }

    private fun cleanupTempFiles() {
        receivedTempFiles.values.forEach { runCatching { it.delete() } }
        receivedTempFiles.clear()
        payloadToFileId.clear()
        fileIdToPayload.clear()
        payloadProgressBytes.clear()
    }
}
