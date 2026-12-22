package com.example.transfer.transport

import android.net.Uri
import android.os.ParcelFileDescriptor
import com.example.transfer.model.DiscoveredDevice
import com.example.transfer.model.IncomingConnectionRequest
import java.io.File

/**
 * Represents a received file payload from Nearby Connections without forcing
 * an extra staging copy or relying solely on deprecated asJavaFile().
 */
data class ReceivedFileSource(
    val uri: Uri? = null,
    val pfd: ParcelFileDescriptor? = null,
    val file: File? = null
)

interface TransportCallbacks {
    fun onDeviceFound(device: DiscoveredDevice)
    fun onDeviceLost(endpointId: String)
    fun onConnectionInitiated(request: IncomingConnectionRequest, initiatedBySelf: Boolean)
    fun onConnectionAccepted(endpointId: String)
    fun onConnectionRejected(endpointId: String, reason: String)
    fun onDisconnected(endpointId: String)
    fun onBytesReceived(endpointId: String, bytes: ByteArray)
    fun onFilePayloadReceived(endpointId: String, payloadId: Long, source: ReceivedFileSource)
    fun onPayloadTransferProgress(
        endpointId: String,
        payloadId: Long,
        bytesTransferred: Long,
        totalBytes: Long,
        state: PayloadTransferState
    )
    fun onError(message: String)
}

enum class PayloadTransferState {
    IN_PROGRESS,
    SUCCESS,
    FAILURE,
    CANCELLED
}

/**
 * Clean transport abstraction so Nearby Connections is primary and NSD/mDNS local-network
 * fallback can be plugged in without rewriting UI or business logic.
 */
interface TransportProvider {
    val name: String
    fun startAdvertising(
        localDeviceName: String,
        avatarId: Int,
        pairingCode: String?,
        callbacks: TransportCallbacks,
        onStarted: (Result<Unit>) -> Unit
    )
    fun stopAdvertising()

    fun startDiscovery(
        callbacks: TransportCallbacks,
        onStarted: (Result<Unit>) -> Unit
    )
    fun stopDiscovery()

    fun requestConnection(
        remoteEndpointId: String,
        localDeviceName: String,
        avatarId: Int,
        fileCount: Int,
        totalBytes: Long,
        pairingCode: String?,
        callbacks: TransportCallbacks,
        onResult: (Result<Unit>) -> Unit
    )

    fun acceptConnection(endpointId: String, callbacks: TransportCallbacks)
    fun rejectConnection(endpointId: String)
    fun disconnect(endpointId: String)
    fun stopAll()

    fun sendBytes(endpointId: String, bytes: ByteArray, onSent: ((Boolean) -> Unit)? = null)
    fun sendFile(
        endpointId: String,
        pfd: ParcelFileDescriptor,
        onPayloadCreated: (Long) -> Unit,
        onError: (String) -> Unit
    )
    fun cancelPayload(payloadId: Long)
}
