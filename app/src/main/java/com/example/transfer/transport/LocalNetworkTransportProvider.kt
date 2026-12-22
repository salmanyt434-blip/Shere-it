package com.example.transfer.transport

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.ParcelFileDescriptor

/**
 * Modular NSD/mDNS local-network transport interface seam.
 * Ready to serve as an optional Wi-Fi fallback behind TransportProvider without modifying UI or ViewModels.
 */
class LocalNetworkTransportProvider(
    context: Context
) : TransportProvider {
    override val name: String = "Local Network (NSD)"
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    override fun startAdvertising(
        localDeviceName: String,
        avatarId: Int,
        pairingCode: String?,
        callbacks: TransportCallbacks,
        onStarted: (Result<Unit>) -> Unit
    ) {
        onStarted(Result.failure(UnsupportedOperationException("Use Nearby Connections as primary transport.")))
    }

    override fun stopAdvertising() {
        registrationListener?.let { listener ->
            runCatching { nsdManager?.unregisterService(listener) }
        }
        registrationListener = null
    }

    override fun startDiscovery(
        callbacks: TransportCallbacks,
        onStarted: (Result<Unit>) -> Unit
    ) {
        onStarted(Result.failure(UnsupportedOperationException("Use Nearby Connections as primary transport.")))
    }

    override fun stopDiscovery() {
        discoveryListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        discoveryListener = null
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
        onResult(Result.failure(UnsupportedOperationException("Local network direct socket transport is disabled in v1.")))
    }

    override fun acceptConnection(endpointId: String, callbacks: TransportCallbacks) = Unit
    override fun rejectConnection(endpointId: String) = Unit
    override fun disconnect(endpointId: String) = Unit
    override fun stopAll() {
        stopAdvertising()
        stopDiscovery()
    }

    override fun sendBytes(endpointId: String, bytes: ByteArray, onSent: ((Boolean) -> Unit)?) {
        onSent?.invoke(false)
    }
    override fun sendFile(
        endpointId: String,
        pfd: ParcelFileDescriptor,
        onPayloadCreated: (Long) -> Unit,
        onError: (String) -> Unit
    ) {
        runCatching { pfd.close() }
        onError("Local network streaming is not active.")
    }

    override fun cancelPayload(payloadId: Long) = Unit

    @Suppress("unused")
    private fun buildServiceInfo(name: String, port: Int): NsdServiceInfo =
        NsdServiceInfo().apply {
            serviceName = name
            serviceType = "_beamdrop._tcp."
            setPort(port)
        }
}
