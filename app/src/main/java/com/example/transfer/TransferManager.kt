package com.example.transfer

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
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
import com.example.transfer.transport.ReceivedFileSource
import com.example.transfer.transport.TransportCallbacks
import com.example.transfer.transport.TransportProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Orchestrates real device discovery, authenticated connections, high-speed pipelined multi-file
 * transfers, Wi-Fi/CPU wake locks during active transfers, foreground-service progress notifications,
 * single-pass integrity checks, and Room history recording.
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
    private val receivedSources = ConcurrentHashMap<Long, ReceivedFileSource>()
    private val completedIncomingPayloads = ConcurrentHashMap.newKeySet<Long>()
    private val finalizingIncomingPayloads = ConcurrentHashMap.newKeySet<Long>()
    private val manifestMap = ConcurrentHashMap<String, ManifestFileEntry>()
    private val payloadProgressBytes = ConcurrentHashMap<Long, Long>()
    private val dispatchedFileIds = ConcurrentHashMap.newKeySet<String>()

    // Real speed calculation tracking
    private var transferStartedRealMs: Long = 0L
    private var lastSpeedSampleTimeMs: Long = 0L
    private var lastSpeedSampleBytes: Long = 0L
    private var smoothedSpeedBytesPerSec: Long = 0L
    private var lastNotificationTimeMs: Long = 0L
    private var pendingOutgoingIndex: Int = 0
    private var isSendingManifestActive: Boolean = false
    private var sessionRecorded: Boolean = false
    private var disconnectScheduled: Boolean = false

    // Keep Wi-Fi radio and CPU at full throughput during active transfers
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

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
        resetSessionTracking()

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
        acquirePerformanceLocks()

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
                    releasePerformanceLocks()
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
        resetSessionTracking()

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
        acquirePerformanceLocks()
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
        if (endpoint != null && snap.state != TransferState.COMPLETED) {
            runCatching {
                val msg = TransferControlMessage(type = "CANCEL_SESSION")
                transport.sendBytes(endpoint, json.encodeToString(msg).encodeToByteArray())
            }
            payloadToFileId.keys.forEach { pid -> transport.cancelPayload(pid) }
            transport.disconnect(endpoint)
        }
        isSendingManifestActive = false
        releasePerformanceLocks()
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

        dispatchedFileIds.removeAll(failedIds)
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
        acquirePerformanceLocks()
        sendNextFileInQueue()
    }

    fun resetTransferState() {
        releasePerformanceLocks()
        TransferForegroundService.stop(appContext)
        _activeTransfer.value = ActiveTransferSnapshot()
        _incomingRequest.value = null
        isSendingManifestActive = false
        cleanupTempFiles()
    }

    fun releaseAll() {
        releasePerformanceLocks()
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
        releasePerformanceLocks()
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

        // If every file is already completed (or currently finishing final write), never show a false error!
        val allCompleted = snap.items.isNotEmpty() && snap.completedCount == snap.items.size
        if (allCompleted || finalizingIncomingPayloads.isNotEmpty()) {
            if (allCompleted) {
                finalizeSessionCompleted(disconnectPeer = false)
            }
            return
        }

        releasePerformanceLocks()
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
            "FILE_BIND" -> handleFileBindReceived(endpointId, msg)
            "FILE_ACK" -> handleFileAckReceived(msg)
            "CANCEL_SESSION" -> {
                isSendingManifestActive = false
                releasePerformanceLocks()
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
                // Only complete immediately if no incoming files are still being written to disk
                if (finalizingIncomingPayloads.isEmpty()) {
                    finalizeSessionCompleted(disconnectPeer = false)
                }
            }
        }
    }

    override fun onFilePayloadReceived(endpointId: String, payloadId: Long, source: ReceivedFileSource) {
        receivedSources[payloadId] = source
        // Handle out-of-order arrival where SUCCESS or FILE_BIND fired first
        tryFinalizeIncomingPayload(endpointId, payloadId)
    }

    override fun onPayloadTransferProgress(
        endpointId: String,
        payloadId: Long,
        bytesTransferred: Long,
        totalBytes: Long,
        state: PayloadTransferState
    ) {
        val snapBefore = _activeTransfer.value
        if (snapBefore.state == TransferState.COMPLETED || snapBefore.state == TransferState.CANCELLED) {
            return
        }

        val safeBytes = bytesTransferred.coerceAtLeast(0L)
        if (safeBytes > 0L && transferStartedRealMs == 0L) {
            transferStartedRealMs = System.currentTimeMillis()
            lastSpeedSampleTimeMs = SystemClock.elapsedRealtime()
            lastSpeedSampleBytes = 0L
        }

        val fileId = payloadToFileId[payloadId]
        payloadProgressBytes[payloadId] = safeBytes

        val sumTransferred = payloadProgressBytes.values.sum()
        val speed = updateSpeedSample(sumTransferred)

        val currentItemSize = fileId?.let { id ->
            snapBefore.items.firstOrNull { it.fileId == id }?.sizeBytes
        } ?: totalBytes

        val updatedItems = if (fileId != null) {
            snapBefore.items.map { item ->
                if (item.fileId == fileId) {
                    val itemState = when (state) {
                        PayloadTransferState.IN_PROGRESS -> TransferState.TRANSFERRING
                        PayloadTransferState.SUCCESS -> TransferState.TRANSFERRING // waits for ACK / disk save
                        PayloadTransferState.FAILURE -> TransferState.FAILED
                        PayloadTransferState.CANCELLED -> TransferState.CANCELLED
                    }
                    val displayBytes = if (item.sizeBytes > 0L) {
                        safeBytes.coerceAtMost(item.sizeBytes)
                    } else safeBytes
                    item.copy(
                        bytesTransferred = maxOf(item.bytesTransferred, displayBytes),
                        status = if (item.status == TransferState.COMPLETED) item.status else itemState
                    )
                } else item
            }
        } else snapBefore.items

        val currentItem = if (fileId != null) updatedItems.firstOrNull { it.fileId == fileId } else null
        val overallState = when {
            state == PayloadTransferState.CANCELLED -> TransferState.CANCELLED
            snapBefore.state == TransferState.CANCELLED -> TransferState.CANCELLED
            else -> TransferState.TRANSFERRING
        }

        _activeTransfer.update {
            it.copy(
                state = overallState,
                items = updatedItems,
                currentFileName = currentItem?.fileName ?: it.currentFileName,
                currentFileBytes = if (currentItemSize > 0L) safeBytes.coerceAtMost(currentItemSize) else safeBytes,
                currentFileTotalBytes = currentItemSize,
                totalBytesTransferred = maxOf(it.totalBytesTransferred, sumTransferred),
                speedBytesPerSec = speed
            )
        }

        maybeUpdateForegroundNotification()

        if (state == PayloadTransferState.SUCCESS) {
            if (snapBefore.direction == TransferDirection.RECEIVED) {
                completedIncomingPayloads.add(payloadId)
                tryFinalizeIncomingPayload(endpointId, payloadId)
            } else {
                // Sender pipelining: dispatch the next file immediately while receiver finishes disk write/ACK
                sendNextFileInQueue()
            }
        } else if (state == PayloadTransferState.FAILURE) {
            if (snapBefore.direction == TransferDirection.SENT) {
                if (fileId != null) {
                    markItemStatus(fileId, TransferState.FAILED, error = "File transfer interrupted.")
                }
                sendNextFileInQueue()
                checkSenderSessionComplete(endpointId)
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
            // Hash only smaller files (<= 25 MB) before starting so large videos/APKs begin instantaneously
            val entries = outgoingQueue.map { file ->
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
            transferStartedRealMs = System.currentTimeMillis()
            lastSpeedSampleTimeMs = SystemClock.elapsedRealtime()
            lastSpeedSampleBytes = 0L
            _activeTransfer.update { it.copy(state = TransferState.TRANSFERRING, startedAtMs = transferStartedRealMs) }
            maybeUpdateForegroundNotification(force = true)
            pendingOutgoingIndex = 0
            sendNextFileInQueue()
        }
    }

    @Synchronized
    private fun sendNextFileInQueue() {
        if (!isSendingManifestActive) return
        val snap = _activeTransfer.value
        val endpointId = snap.peerEndpointId ?: return

        while (pendingOutgoingIndex < outgoingQueue.size) {
            val file = outgoingQueue[pendingOutgoingIndex]
            pendingOutgoingIndex++

            val itemState = snap.items.firstOrNull { it.fileId == file.id }?.status
            if (itemState == TransferState.COMPLETED || !dispatchedFileIds.add(file.id)) {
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
                continue
            }

            _activeTransfer.update {
                it.copy(
                    currentFileIndex = (pendingOutgoingIndex - 1).coerceAtLeast(0),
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
                    sendNextFileInQueue()
                    checkSenderSessionComplete(endpointId)
                }
            )
            return
        }

        checkSenderSessionComplete(endpointId)
    }

    private fun handleFileAckReceived(msg: TransferControlMessage) {
        if (msg.ok) {
            markItemStatus(msg.fileId, TransferState.COMPLETED, verified = msg.verified)
        } else {
            markItemStatus(msg.fileId, TransferState.FAILED, error = msg.error ?: "Receiver failed to save file.")
        }
        val endpointId = _activeTransfer.value.peerEndpointId
        if (endpointId != null) {
            checkSenderSessionComplete(endpointId)
        }
    }

    private fun checkSenderSessionComplete(endpointId: String) {
        val snap = _activeTransfer.value
        if (snap.state == TransferState.COMPLETED || snap.state == TransferState.CANCELLED) return
        val allDone = snap.items.isNotEmpty() && snap.items.all {
            it.status == TransferState.COMPLETED ||
                it.status == TransferState.FAILED ||
                it.status == TransferState.PERMISSION_ERROR ||
                it.status == TransferState.STORAGE_ERROR
        }
        if (allDone) {
            val doneBytes = json.encodeToString(TransferControlMessage(type = "SESSION_DONE")).encodeToByteArray()
            transport.sendBytes(endpointId, doneBytes) {
                scheduleGracefulDisconnect(endpointId)
            }
            finalizeSessionCompleted(disconnectPeer = false)
            scheduleGracefulDisconnect(endpointId)
        }
    }

    private fun scheduleGracefulDisconnect(endpointId: String) {
        if (disconnectScheduled) return
        disconnectScheduled = true
        scope.launch {
            // Allow SESSION_DONE and final progress updates to flush completely before disconnecting
            delay(850L)
            transport.disconnect(endpointId)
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
        transferStartedRealMs = System.currentTimeMillis()
        lastSpeedSampleTimeMs = SystemClock.elapsedRealtime()
        lastSpeedSampleBytes = 0L
        _activeTransfer.update {
            it.copy(
                sessionId = msg.sessionId.ifBlank { it.sessionId },
                state = TransferState.TRANSFERRING,
                items = items,
                totalBytes = totalBytes,
                startedAtMs = transferStartedRealMs
            )
        }
        maybeUpdateForegroundNotification(force = true)

        // If any payload already arrived before MANIFEST, try finalizing them now
        val endpointId = _activeTransfer.value.peerEndpointId ?: return
        completedIncomingPayloads.toList().forEach { pid ->
            tryFinalizeIncomingPayload(endpointId, pid)
        }
    }

    private fun handleFileBindReceived(endpointId: String, msg: TransferControlMessage) {
        payloadToFileId[msg.payloadId] = msg.fileId
        fileIdToPayload[msg.fileId] = msg.payloadId
        // Handle out-of-order arrival where SUCCESS fired before FILE_BIND
        tryFinalizeIncomingPayload(endpointId, msg.payloadId)
    }

    private fun tryFinalizeIncomingPayload(endpointId: String, payloadId: Long) {
        if (!completedIncomingPayloads.contains(payloadId)) return
        val fileId = payloadToFileId[payloadId] ?: return
        val entry = manifestMap[fileId] ?: return
        val source = receivedSources[payloadId] ?: return
        if (!finalizingIncomingPayloads.add(payloadId)) return

        receivedSources.remove(payloadId)
        scope.launch {
            try {
                val prefs = preferencesRepository.preferencesFlow.first()
                val result = storageManager.finalizeReceivedFile(
                    source = source,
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
            } finally {
                finalizingIncomingPayloads.remove(payloadId)
                checkReceiverSessionComplete()
            }
        }
    }

    private fun checkReceiverSessionComplete() {
        val snap = _activeTransfer.value
        if (snap.direction != TransferDirection.RECEIVED) return
        if (snap.state == TransferState.COMPLETED || snap.state == TransferState.CANCELLED) return
        if (manifestMap.isEmpty()) return
        val allSettled = snap.items.size >= manifestMap.size && snap.items.all {
            it.status == TransferState.COMPLETED ||
                it.status == TransferState.FAILED ||
                it.status == TransferState.STORAGE_ERROR ||
                it.status == TransferState.PERMISSION_ERROR
        }
        if (allSettled && finalizingIncomingPayloads.isEmpty()) {
            // Brief grace so the final FILE_ACK flushes smoothly before UI transitions
            scope.launch {
                delay(250L)
                finalizeSessionCompleted(disconnectPeer = false)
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
                        bytesTransferred = bytes ?: if (status == TransferState.COMPLETED) maxOf(item.bytesTransferred, item.sizeBytes) else item.bytesTransferred,
                        errorMessage = error
                    )
                } else item
            }
            snap.copy(items = updated)
        }
    }

    @Synchronized
    private fun finalizeSessionCompleted(disconnectPeer: Boolean) {
        val snap = _activeTransfer.value
        if (snap.state == TransferState.COMPLETED || snap.state == TransferState.IDLE) return

        isSendingManifestActive = false
        releasePerformanceLocks()
        TransferForegroundService.stop(appContext)

        val startRef = transferStartedRealMs.takeIf { it > 0L } ?: snap.startedAtMs
        val durationMs = (System.currentTimeMillis() - startRef).coerceAtLeast(1L)
        val total = maxOf(
            snap.totalBytesTransferred,
            snap.items.filter { it.status == TransferState.COMPLETED }.sumOf { it.bytesTransferred.coerceAtLeast(it.sizeBytes) }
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
                averageSpeedBytesPerSec = avgSpeed,
                errorMessage = if (finalState == TransferState.COMPLETED) null else it.errorMessage
            )
        }
        persistSessionIfNeeded()
        if (disconnectPeer) {
            snap.peerEndpointId?.let { transport.disconnect(it) }
        }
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

    private fun resetSessionTracking() {
        sessionRecorded = false
        disconnectScheduled = false
        transferStartedRealMs = 0L
        lastSpeedSampleTimeMs = SystemClock.elapsedRealtime()
        lastSpeedSampleBytes = 0L
        smoothedSpeedBytesPerSec = 0L
        lastNotificationTimeMs = 0L
        payloadToFileId.clear()
        fileIdToPayload.clear()
        receivedSources.clear()
        completedIncomingPayloads.clear()
        finalizingIncomingPayloads.clear()
        manifestMap.clear()
        payloadProgressBytes.clear()
        dispatchedFileIds.clear()
    }

    private fun updateSpeedSample(totalTransferred: Long): Long {
        val now = SystemClock.elapsedRealtime()
        val dt = now - lastSpeedSampleTimeMs
        if (dt >= 300L) {
            val deltaBytes = (totalTransferred - lastSpeedSampleBytes).coerceAtLeast(0L)
            val instantSpeed = (deltaBytes * 1000L) / dt
            smoothedSpeedBytesPerSec = if (smoothedSpeedBytesPerSec == 0L) {
                instantSpeed
            } else {
                ((smoothedSpeedBytesPerSec * 6) + (instantSpeed * 4)) / 10
            }
            lastSpeedSampleTimeMs = now
            lastSpeedSampleBytes = totalTransferred
        }
        return smoothedSpeedBytesPerSec
    }

    private fun maybeUpdateForegroundNotification(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotificationTimeMs < 750L) return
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

    private fun acquirePerformanceLocks() {
        runCatching {
            if (wifiLock == null) {
                val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wifiManager?.createWifiLock(mode, "BeamDrop:HighSpeedTransfer")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
        runCatching {
            if (wakeLock == null) {
                val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = powerManager?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "BeamDrop:TransferWakeLock"
                )?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(30 * 60 * 1000L) // Max 30 min safety timeout
            }
        }
    }

    private fun releasePerformanceLocks() {
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    private fun cleanupTempFiles() {
        receivedSources.values.forEach { source ->
            runCatching { source.pfd?.close() }
            runCatching { source.file?.delete() }
        }
        receivedSources.clear()
        completedIncomingPayloads.clear()
        finalizingIncomingPayloads.clear()
        payloadToFileId.clear()
        fileIdToPayload.clear()
        payloadProgressBytes.clear()
        dispatchedFileIds.clear()
    }
}
