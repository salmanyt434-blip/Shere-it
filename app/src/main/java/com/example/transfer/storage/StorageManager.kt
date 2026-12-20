package com.example.transfer.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.example.transfer.model.SelectedFile
import com.example.util.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID

object IntegrityManager {
    private const val BUFFER_SIZE = 64 * 1024 // 64 KB bounded buffer
    const val MAX_SYNC_HASH_BYTES: Long = 250L * 1024L * 1024L // 250 MB

    suspend fun computeSha256(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file), BUFFER_SIZE).use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().toHex()
    }

    suspend fun computeSha256(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { raw ->
                BufferedInputStream(raw, BUFFER_SIZE).use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        digest.update(buffer, 0, read)
                    }
                }
            } ?: return@runCatching null
            digest.digest().toHex()
        }.getOrNull()
    }

    fun streamCopyAndHash(
        inputStream: java.io.InputStream,
        outputStream: java.io.OutputStream
    ): CopyResult {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        BufferedInputStream(inputStream, BUFFER_SIZE).use { input ->
            BufferedOutputStream(outputStream, BUFFER_SIZE).use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    total += read
                }
                output.flush()
            }
        }
        return CopyResult(totalBytes = total, sha256 = digest.digest().toHex())
    }

    data class CopyResult(val totalBytes: Long, val sha256: String)

    private fun ByteArray.toHex(): String = buildString(size * 2) {
        for (b in this@toHex) {
            append(HEX[(b.toInt() ushr 4) and 0xF])
            append(HEX[b.toInt() and 0xF])
        }
    }

    private val HEX = "0123456789abcdef".toCharArray()
}

data class FinalizedFile(
    val uriString: String,
    val finalFileName: String,
    val bytesWritten: Long,
    val sha256: String,
    val verified: Boolean
)

class StorageManager(private val context: Context) {

    /**
     * Reads real file metadata from ContentResolver for Photo Picker / SAF URIs.
     * Never loads the file into memory.
     */
    suspend fun inspectSelectedUris(uris: List<Uri>): List<SelectedFile> = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        uris.mapNotNull { uri ->
            runCatching {
                var displayName: String? = null
                var size = 0L
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx)
                        }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            size = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                        }
                    }
                }
                // Try AssetFileDescriptor length if OpenableColumns.SIZE was missing
                if (size == 0L) {
                    runCatching {
                        resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                            if (afd.length >= 0L) size = afd.length
                        }
                    }
                }
                val mime = resolver.getType(uri) ?: "application/octet-stream"
                val safeName = Formatters.sanitizeFileName(
                    displayName ?: uri.lastPathSegment ?: "file_${System.currentTimeMillis()}"
                )
                // Attempt persistable read permission for SAF URIs if offered
                runCatching {
                    resolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                SelectedFile(
                    id = UUID.randomUUID().toString(),
                    uri = uri,
                    displayName = safeName,
                    mimeType = mime,
                    sizeBytes = size,
                    isReadable = true
                )
            }.getOrNull()
        }
    }

    fun hasSufficientStorage(requiredBytes: Long): Boolean {
        return runCatching {
            val path = context.getExternalFilesDir(null) ?: context.filesDir
            val stat = StatFs(path.absolutePath)
            val available = stat.availableBytes
            val reserve = 32L * 1024L * 1024L // Keep 32 MB headroom
            available > requiredBytes + reserve
        }.getOrDefault(true)
    }

    /**
     * Stages an incoming file via a .partial temporary file, verifies byte count and optional SHA-256,
     * then commits atomically to MediaStore (Downloads/BeamDrop on API 29+) or a chosen SAF folder.
     */
    suspend fun finalizeReceivedFile(
        tempSource: File,
        rawFileName: String,
        mimeType: String,
        expectedBytes: Long,
        expectedSha256: String?,
        customTreeUriString: String?
    ): Result<FinalizedFile> = withContext(Dispatchers.IO) {
        runCatching {
            if (!tempSource.exists()) {
                throw IOException("Received temporary file is missing.")
            }
            val safeName = Formatters.sanitizeFileName(rawFileName)
            val safeMime = mimeType.ifBlank { "application/octet-stream" }

            // Ensure storage headroom before copying
            if (!hasSufficientStorage(expectedBytes.coerceAtLeast(tempSource.length()))) {
                throw IOException("Insufficient storage space on device.")
            }

            // Stage through .partial file first inside app cache to guarantee integrity before publishing
            val partialDir = File(context.cacheDir, "beamdrop_partial").apply { mkdirs() }
            val partialFile = File(partialDir, "${UUID.randomUUID()}.partial")
            try {
                val copyStats = FileInputStream(tempSource).use { input ->
                    FileOutputStream(partialFile).use { output ->
                        IntegrityManager.streamCopyAndHash(input, output)
                    }
                }

                // Validate expected size (allow 0-byte files cleanly)
                if (expectedBytes > 0L && copyStats.totalBytes != expectedBytes) {
                    throw IOException(
                        "Transfer incomplete: expected ${Formatters.bytes(expectedBytes)} but received ${Formatters.bytes(copyStats.totalBytes)}."
                    )
                }

                // Validate SHA-256 when provided
                val hashVerified = if (!expectedSha256.isNullOrBlank()) {
                    if (!copyStats.sha256.equals(expectedSha256, ignoreCase = true)) {
                        throw IOException("File integrity check failed (checksum mismatch).")
                    }
                    true
                } else {
                    expectedBytes == copyStats.totalBytes
                }

                // Commit to custom SAF tree folder if user selected one, else Downloads/BeamDrop
                val destination = if (!customTreeUriString.isNullOrBlank()) {
                    saveToCustomSafFolder(
                        partialFile = partialFile,
                        baseName = safeName,
                        mimeType = safeMime,
                        treeUri = Uri.parse(customTreeUriString)
                    )
                } else {
                    saveToDownloadsBeamDrop(
                        partialFile = partialFile,
                        baseName = safeName,
                        mimeType = safeMime
                    )
                }

                FinalizedFile(
                    uriString = destination.first.toString(),
                    finalFileName = destination.second,
                    bytesWritten = copyStats.totalBytes,
                    sha256 = copyStats.sha256,
                    verified = hashVerified
                )
            } finally {
                partialFile.delete()
                tempSource.delete()
            }
        }
    }

    private fun saveToDownloadsBeamDrop(
        partialFile: File,
        baseName: String,
        mimeType: String
    ): Pair<Uri, String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val uniqueName = resolveUniqueDisplayName(baseName) { candidate ->
                val cursor = resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                    arrayOf(candidate, "${Environment.DIRECTORY_DOWNLOADS}/BeamDrop/"),
                    null
                )
                val exists = (cursor?.count ?: 0) > 0
                cursor?.close()
                exists
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, uniqueName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/BeamDrop")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Could not create destination file in Downloads/BeamDrop.")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    BufferedInputStream(FileInputStream(partialFile), 64 * 1024).use { input ->
                        input.copyTo(out, 64 * 1024)
                    }
                } ?: throw IOException("Could not open destination output stream.")

                val doneValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
                return uri to uniqueName
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            val targetDir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                "BeamDrop"
            ).apply { mkdirs() }
            val uniqueName = resolveUniqueDisplayName(baseName) { candidate ->
                File(targetDir, candidate).exists()
            }
            val partialDest = File(targetDir, "$uniqueName.partial")
            val finalDest = File(targetDir, uniqueName)
            FileInputStream(partialFile).use { input ->
                FileOutputStream(partialDest).use { output ->
                    input.copyTo(output, 64 * 1024)
                }
            }
            if (!partialDest.renameTo(finalDest)) {
                partialDest.delete()
                throw IOException("Failed to finalize file $uniqueName")
            }
            return Uri.fromFile(finalDest) to uniqueName
        }
    }

    private fun saveToCustomSafFolder(
        partialFile: File,
        baseName: String,
        mimeType: String,
        treeUri: Uri
    ): Pair<Uri, String> {
        val resolver = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)

        val uniqueName = resolveUniqueDisplayName(baseName) { false }
        val docUri = DocumentsContract.createDocument(
            resolver,
            parentDocUri,
            mimeType,
            uniqueName
        ) ?: throw IOException("Unable to write to the selected receive folder. Check permissions in Settings.")

        try {
            resolver.openOutputStream(docUri)?.use { out ->
                BufferedInputStream(FileInputStream(partialFile), 64 * 1024).use { input ->
                    input.copyTo(out, 64 * 1024)
                }
            } ?: throw IOException("Unable to open output stream for selected folder.")
            return docUri to uniqueName
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, docUri) }
            throw e
        }
    }

    private fun resolveUniqueDisplayName(
        baseName: String,
        existsCheck: (String) -> Boolean
    ): String {
        if (!existsCheck(baseName)) return baseName
        val dotIdx = baseName.lastIndexOf('.')
        val stem = if (dotIdx > 0) baseName.substring(0, dotIdx) else baseName
        val ext = if (dotIdx > 0) baseName.substring(dotIdx) else ""
        for (i in 1..999) {
            val candidate = "$stem ($i)$ext"
            if (!existsCheck(candidate)) return candidate
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }
}
