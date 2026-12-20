package com.example.transfer.model

import android.net.Uri
import kotlinx.serialization.Serializable

enum class TransferState {
    IDLE,
    QUEUED,
    DISCOVERING,
    ADVERTISING,
    CONNECTING,
    AUTHENTICATING,
    WAITING_FOR_ACCEPT,
    ACCEPTED,
    TRANSFERRING,
    RETRYING,
    COMPLETED,
    FAILED,
    CANCELLED,
    CONNECTION_LOST,
    STORAGE_ERROR,
    PERMISSION_ERROR
}

enum class TransferDirection {
    SENT,
    RECEIVED
}

data class DiscoveredDevice(
    val endpointId: String,
    val displayName: String,
    val avatarId: Int,
    val deviceType: String = "Android",
    val pairingCode: String? = null,
    val connectionStatus: String = "Available",
    val transportName: String = "Nearby"
)

data class SelectedFile(
    val id: String,
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val isReadable: Boolean = true
)

data class TransferItemProgress(
    val fileId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val bytesTransferred: Long = 0L,
    val status: TransferState = TransferState.QUEUED,
    val sha256: String? = null,
    val verified: Boolean = false,
    val savedUri: String? = null,
    val errorMessage: String? = null
)

data class IncomingConnectionRequest(
    val endpointId: String,
    val deviceName: String,
    val avatarId: Int,
    val authDigits: String,
    val declaredFileCount: Int,
    val declaredTotalBytes: Long,
    val pairingCode: String? = null
)

data class ActiveTransferSnapshot(
    val sessionId: String? = null,
    val direction: TransferDirection = TransferDirection.SENT,
    val state: TransferState = TransferState.IDLE,
    val peerEndpointId: String? = null,
    val peerName: String = "",
    val peerAvatarId: Int = 0,
    val authDigits: String? = null,
    val items: List<TransferItemProgress> = emptyList(),
    val currentFileIndex: Int = 0,
    val currentFileName: String = "",
    val currentFileBytes: Long = 0L,
    val currentFileTotalBytes: Long = 0L,
    val totalBytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val averageSpeedBytesPerSec: Long = 0L,
    val startedAtMs: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null
) {
    val completedCount: Int
        get() = items.count { it.status == TransferState.COMPLETED }

    val failedCount: Int
        get() = items.count {
            it.status == TransferState.FAILED ||
                it.status == TransferState.STORAGE_ERROR ||
                it.status == TransferState.PERMISSION_ERROR
        }

    val remainingCount: Int
        get() = (items.size - completedCount - failedCount).coerceAtLeast(0)

    val overallFraction: Float
        get() = when {
            state == TransferState.COMPLETED -> 1f
            totalBytes <= 0L -> if (items.isNotEmpty()) completedCount.toFloat() / items.size else 0f
            else -> (totalBytesTransferred.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        }

    val currentFileFraction: Float
        get() = when {
            currentFileTotalBytes <= 0L -> if (currentFileName.isNotEmpty()) 1f else 0f
            else -> (currentFileBytes.toFloat() / currentFileTotalBytes.toFloat()).coerceIn(0f, 1f)
        }

    val remainingBytes: Long
        get() = (totalBytes - totalBytesTransferred).coerceAtLeast(0L)
}

@Serializable
data class TransferControlMessage(
    val type: String, // MANIFEST, FILE_BIND, FILE_ACK, CANCEL_SESSION, SESSION_DONE
    val sessionId: String = "",
    val files: List<ManifestFileEntry> = emptyList(),
    val fileId: String = "",
    val payloadId: Long = 0L,
    val ok: Boolean = true,
    val verified: Boolean = false,
    val error: String? = null
)

@Serializable
data class ManifestFileEntry(
    val id: String,
    val name: String,
    val mime: String,
    val size: Long,
    val sha256: String? = null
)
