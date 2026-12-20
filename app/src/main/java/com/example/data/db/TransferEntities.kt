package com.example.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "transfer_sessions")
data class TransferSessionEntity(
    @PrimaryKey val sessionId: String,
    val direction: String, // "SENT" or "RECEIVED"
    val peerDeviceName: String,
    val peerAvatarId: Int = 0,
    val timestampMs: Long,
    val fileCount: Int,
    val completedCount: Int,
    val failedCount: Int,
    val totalBytes: Long,
    val transferredBytes: Long,
    val durationMs: Long,
    val averageSpeedBytesPerSec: Long,
    val status: String // TransferState name
)

@Entity(
    tableName = "transfer_items",
    foreignKeys = [
        ForeignKey(
            entity = TransferSessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("sessionId")]
)
data class TransferItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val transferredBytes: Long,
    val status: String,
    val savedUri: String? = null,
    val checksumSha256: String? = null,
    val verified: Boolean = false,
    val errorMessage: String? = null
)
