package com.example.transfer.transport

import android.content.Context
import android.os.ParcelFileDescriptor
import com.example.transfer.model.DiscoveredDevice
import com.example.transfer.model.IncomingConnectionRequest
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Primary real transport powered by Google Nearby Connections API.
 * Uses Strategy.P2P_POINT_TO_POINT for maximum real Wi-Fi Direct/LAN bandwidth on 1-to-1 transfers.
 * Zero simulation, zero fake devices, zero auto-accept of incoming requests.
 */
class NearbyTransportProvider(
    context: Context
) : TransportProvider {

    override val name: String = "Nearby Connections"

    private val appContext = context.applicationContext
    private val client: ConnectionsClient by lazy { Nearby.getConnectionsClient(appContext) }
    private val strategy = Strategy.P2P_POINT_TO_POINT

    private var activeCallbacks: TransportCallbacks? = null
    private val initiatedBySelfEndpoints = ConcurrentHashMap.newKeySet<String>()
    private val endpointMetaCache = ConcurrentHashMap<String, EndpointMeta>()

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val cb = activeCallbacks ?: return
            when (payload.type) {
                Payload.Type.BYTES -> {
                    payload.asBytes()?.let { cb.onBytesReceived(endpointId, it) }
                }
                Payload.Type.FILE -> {
                    val javaFile = payload.asFile()?.asJavaFile()
                    if (javaFile != null) {
                        cb.onFilePayloadReceived(endpointId, payload.id, javaFile)
                    } else {
                        // Fallback when only ParcelFileDescriptor is provided
                        val pfd = payload.asFile()?.asParcelFileDescriptor()
                        if (pfd != null) {
                            val staging = File(appContext.cacheDir, "nearby_${payload.id}.tmp")
                            runCatching {
                                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                                    staging.outputStream().use { output ->
                                        input.copyTo(output, 64 * 1024)
                                    }
                                }
                                cb.onFilePayloadReceived(endpointId, payload.id, staging)
                            }.onFailure {
                                cb.onError("Failed to read incoming file payload.")
                            }
                        }
                    }
                }
                else -> Unit
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            val cb = activeCallbacks ?: return
            val state = when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS -> PayloadTransferState.IN_PROGRESS
                PayloadTransferUpdate.Status.SUCCESS -> PayloadTransferState.SUCCESS
                PayloadTransferUpdate.Status.FAILURE -> PayloadTransferState.FAILURE
                PayloadTransferUpdate.Status.CANCELED -> PayloadTransferState.CANCELLED
                else -> PayloadTransferState.IN_PROGRESS
            }
            cb.onPayloadTransferProgress(
                endpointId = endpointId,
                payloadId = update.payloadId,
                bytesTransferred = update.bytesTransferred,
                totalBytes = update.totalBytes,
                state = state
            )
        }
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, connectionInfo: ConnectionInfo) {
            val cb = activeCallbacks ?: return
            val meta = parseEndpointName(connectionInfo.endpointName)
            endpointMetaCache[endpointId] = meta
            val request = IncomingConnectionRequest(
                endpointId = endpointId,
                deviceName = meta.deviceName,
                avatarId = meta.avatarId,
                authDigits = connectionInfo.authenticationDigits,
                declaredFileCount = meta.fileCount,
                declaredTotalBytes = meta.totalBytes,
                pairingCode = meta.pairingCode
            )
            val isOutgoing = initiatedBySelfEndpoints.contains(endpointId)
            cb.onConnectionInitiated(request, initiatedBySelf = isOutgoing)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            val cb = activeCallbacks ?: return
            when (result.status.statusCode) {
                ConnectionsStatusCodes.STATUS_OK -> {
                    cb.onConnectionAccepted(endpointId)
                }
                ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED -> {
                    initiatedBySelfEndpoints.remove(endpointId)
                    cb.onConnectionRejected(endpointId, "The other device declined the transfer.")
                }
                ConnectionsStatusCodes.STATUS_ERROR -> {
                    initiatedBySelfEndpoints.remove(endpointId)
                    cb.onConnectionRejected(endpointId, "Connection failed. Make sure both devices are nearby.")
                }
                else -> {
                    initiatedBySelfEndpoints.remove(endpointId)
                    cb.onConnectionRejected(
                        endpointId,
                        ConnectionsStatusCodes.getStatusCodeString(result.status.statusCode)
                    )
                }
            }
        }

        override fun onDisconnected(endpointId: String) {
            initiatedBySelfEndpoints.remove(endpointId)
            activeCallbacks?.onDisconnected(endpointId)
        }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val meta = parseEndpointName(info.endpointName)
            endpointMetaCache[endpointId] = meta
            activeCallbacks?.onDeviceFound(
                DiscoveredDevice(
                    endpointId = endpointId,
                    displayName = meta.deviceName,
                    avatarId = meta.avatarId,
                    deviceType = "Android",
                    pairingCode = meta.pairingCode,
                    connectionStatus = "Nearby",
                    transportName = name
                )
            )
        }

        override fun onEndpointLost(endpointId: String) {
            endpointMetaCache.remove(endpointId)
            activeCallbacks?.onDeviceLost(endpointId)
        }
    }

    override fun startAdvertising(
        localDeviceName: String,
        avatarId: Int,
        pairingCode: String?,
        callbacks: TransportCallbacks,
        onStarted: (Result<Unit>) -> Unit
    ) {
        activeCallbacks = callbacks
        val encoded = encodeEndpointName(
            deviceName = localDeviceName,
            avatarId = avatarId,
            fileCount = 0,
            totalBytes = 0L,
            pairingCode = pairingCode
        )
        val options = AdvertisingOptions.Builder()
            .setStrategy(strategy)
            .build()
        client.startAdvertising(encoded, SERVICE_ID, connectionLifecycleCallback, options)
            .addOnSuccessListener { onStarted(Result.success(Unit)) }
            .addOnFailureListener { e -> onStarted(Result.failure(e)) }
    }

    override fun stopAdvertising() {
        client.stopAdvertising()
    }

    override fun startDiscovery(
        callbacks: TransportCallbacks,
        onStarted: (Result<Unit>) -> Unit
    ) {
        activeCallbacks = callbacks
        val options = DiscoveryOptions.Builder()
            .setStrategy(strategy)
            .build()
        client.startDiscovery(SERVICE_ID, discoveryCallback, options)
            .addOnSuccessListener { onStarted(Result.success(Unit)) }
            .addOnFailureListener { e -> onStarted(Result.failure(e)) }
    }

    override fun stopDiscovery() {
        client.stopDiscovery()
    }

    override fun requestConnection(
        remoteEndpointId: String,
        localDeviceName: String,
        avatarId: Int,
        fileCount: Int,
        totalBytes: Long,
        pairingCode: String?,
        callbacks: TransportCallbacks,
        onResult: (Result<Unit>) -> Unit
    ) {
        activeCallbacks = callbacks
        initiatedBySelfEndpoints.add(remoteEndpointId)
        val encoded = encodeEndpointName(
            deviceName = localDeviceName,
            avatarId = avatarId,
            fileCount = fileCount,
            totalBytes = totalBytes,
            pairingCode = pairingCode
        )
        client.requestConnection(encoded, remoteEndpointId, connectionLifecycleCallback)
            .addOnSuccessListener { onResult(Result.success(Unit)) }
            .addOnFailureListener { e ->
                initiatedBySelfEndpoints.remove(remoteEndpointId)
                onResult(Result.failure(e))
            }
    }

    override fun acceptConnection(endpointId: String, callbacks: TransportCallbacks) {
        activeCallbacks = callbacks
        client.acceptConnection(endpointId, payloadCallback)
            .addOnFailureListener { e ->
                callbacks.onError(e.localizedMessage ?: "Failed to accept connection.")
            }
    }

    override fun rejectConnection(endpointId: String) {
        client.rejectConnection(endpointId)
    }

    override fun disconnect(endpointId: String) {
        initiatedBySelfEndpoints.remove(endpointId)
        client.disconnectFromEndpoint(endpointId)
    }

    override fun stopAll() {
        initiatedBySelfEndpoints.clear()
        endpointMetaCache.clear()
        runCatching { client.stopDiscovery() }
        runCatching { client.stopAdvertising() }
        runCatching { client.stopAllEndpoints() }
    }

    override fun sendBytes(endpointId: String, bytes: ByteArray) {
        client.sendPayload(endpointId, Payload.fromBytes(bytes))
    }

    override fun sendFile(
        endpointId: String,
        pfd: ParcelFileDescriptor,
        onPayloadCreated: (Long) -> Unit,
        onError: (String) -> Unit
    ) {
        try {
            val payload = Payload.fromFile(pfd)
            onPayloadCreated(payload.id)
            client.sendPayload(endpointId, payload)
                .addOnFailureListener { e ->
                    onError(e.localizedMessage ?: "Failed to send file payload.")
                }
        } catch (e: Exception) {
            runCatching { pfd.close() }
            onError(e.localizedMessage ?: "Failed to open file for streaming.")
        }
    }

    override fun cancelPayload(payloadId: Long) {
        client.cancelPayload(payloadId)
    }

    private data class EndpointMeta(
        val avatarId: Int,
        val deviceName: String,
        val fileCount: Int,
        val totalBytes: Long,
        val pairingCode: String?
    )

    companion object {
        const val SERVICE_ID = "com.aistudio.beamdrop.qktvxn.NEARBY_V1"
        private const val PREFIX = "BD1"

        fun encodeEndpointName(
            deviceName: String,
            avatarId: Int,
            fileCount: Int,
            totalBytes: Long,
            pairingCode: String?
        ): String {
            val cleanName = deviceName
                .replace("|", " ")
                .trim()
                .take(28)
                .ifBlank { "Android Device" }
            val cleanCode = pairingCode?.replace("|", "")?.take(12).orEmpty()
            return "$PREFIX|$avatarId|$fileCount|$totalBytes|$cleanCode|$cleanName"
        }

        private fun parseEndpointName(raw: String): EndpointMeta {
            val parts = raw.split("|", limit = 6)
            return if (parts.size == 6 && parts[0] == PREFIX) {
                EndpointMeta(
                    avatarId = parts[1].toIntOrNull()?.coerceIn(0, 9) ?: 0,
                    fileCount = parts[2].toIntOrNull()?.coerceAtLeast(0) ?: 0,
                    totalBytes = parts[3].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                    pairingCode = parts[4].takeIf { it.isNotBlank() },
                    deviceName = parts[5].trim().ifBlank { "Nearby Device" }
                )
            } else {
                EndpointMeta(
                    avatarId = 0,
                    fileCount = 0,
                    totalBytes = 0L,
                    pairingCode = null,
                    deviceName = raw.trim().ifBlank { "Nearby Device" }
                )
            }
        }
    }
}
