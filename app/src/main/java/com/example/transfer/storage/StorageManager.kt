package com.example.transfer.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.example.transfer.model.SelectedFile
import com.example.transfer.transport.ReceivedFileSource
import com.example.util.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

object IntegrityManager {
    const val BUFFER_SIZE = 512 * 1024 // 512 KB high-throughput streaming buffer
    const val MAX_SYNC_HASH_BYTES: Long = 25L * 1024L * 1024L // 25 MB (keeps large video/APK transfers instant)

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

    /**
     * Streams bytes directly from [inputStream] to [outputStream] in a single pass
     * while optionally computing SHA-256. Eliminates extra temp file copies.
     */
    fun streamCopyAndHash(
        inputStream: InputStream,
        outputStream: OutputStream,
        computeHash: Boolean
    ): CopyResult {
        val digest = if (computeHash) MessageDigest.getInstance("SHA-256") else null
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        BufferedInputStream(inputStream, BUFFER_SIZE).use { input ->
            BufferedOutputStream(outputStream, BUFFER_SIZE).use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest?.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    total += read
                }
                output.flush()
            }
        }
        return CopyResult(
            totalBytes = total,
            sha256 = digest?.digest()?.toHex().orEmpty()
        )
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
            val reserve = 8L * 1024L * 1024L // Keep modest 8 MB headroom for single-pass commit
            available > requiredBytes + reserve
        }.getOrDefault(true)
    }

    /**
     * Streams a received Nearby file payload DIRECTLY into its final atomic destination
     * (MediaStore IS_PENDING=1 -> IS_PENDING=0 in Downloads/BeamDrop, or chosen SAF folder)
     * in ONE single pass with a 512 KB buffer — avoiding double copies and false completion errors.
     */
    suspend fun finalizeReceivedFile(
        source: ReceivedFileSource,
        rawFileName: String,
        mimeType: String,
        expectedBytes: Long,
        expectedSha256: String?,
        customTreeUriString: String?
    ): Result<FinalizedFile> = withContext(Dispatchers.IO) {
        try {
            runCatching {
                val safeName = Formatters.sanitizeFileName(rawFileName)
                val safeMime = mimeType.ifBlank { "application/octet-stream" }
                val shouldHash = !expectedSha256.isNullOrBlank()
                val sourceKnownLen = source.file?.takeIf { it.exists() }?.length()
                    ?: runCatching { source.pfd?.statSize?.takeIf { it > 0L } }.getOrNull()
                    ?: 0L

                val spaceCheckBytes = maxOf(expectedBytes, sourceKnownLen)
                if (spaceCheckBytes > 0L && !hasSufficientStorage(spaceCheckBytes)) {
                    throw IOException("Insufficient storage space on device.")
                }

                val openInputStream = {
                    openBestInputStream(source)
                        ?: throw IOException("Received file stream is unavailable.")
                }

                val (destUri, finalName, copyStats) = if (!customTreeUriString.isNullOrBlank()) {
                    writeDirectToCustomSafFolder(
                        openInput = openInputStream,
                        baseName = safeName,
                        mimeType = safeMime,
                        treeUri = Uri.parse(customTreeUriString),
                        computeHash = shouldHash
                    )
                } else {
                    writeDirectToDownloadsBeamDrop(
                        openInput = openInputStream,
                        baseName = safeName,
                        mimeType = safeMime,
                        computeHash = shouldHash
                    )
                }

                // Detect real empty/truncated transfers without falsely failing on slightly inaccurate
                // OpenableColumns.SIZE metadata from third-party content providers.
                if (expectedBytes > 0L && copyStats.totalBytes == 0L) {
                    cleanupFailedUri(destUri)
                    throw IOException("Received file was empty.")
                }
                if (sourceKnownLen > 0L && copyStats.totalBytes < sourceKnownLen) {
                    cleanupFailedUri(destUri)
                    throw IOException(
                        "Transfer incomplete: saved ${Formatters.bytes(copyStats.totalBytes)} of ${Formatters.bytes(sourceKnownLen)}."
                    )
                }

                val hashVerified = if (shouldHash) {
                    if (!copyStats.sha256.equals(expectedSha256, ignoreCase = true)) {
                        cleanupFailedUri(destUri)
                        throw IOException("File integrity check failed (checksum mismatch).")
                    }
                    true
                } else {
                    expectedBytes <= 0L || copyStats.totalBytes == expectedBytes
                }

                // Publish atomically on Android Q+ now that bytes & optional hash are verified
                if (customTreeUriString.isNullOrBlank() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val doneValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    runCatching { context.contentResolver.update(destUri, doneValues, null, null) }
                }

                FinalizedFile(
                    uriString = destUri.toString(),
                    finalFileName = finalName,
                    bytesWritten = copyStats.totalBytes,
                    sha256 = copyStats.sha256,
                    verified = hashVerified
                )
            }
        } finally {
            runCatching { source.pfd?.close() }
            runCatching { source.file?.delete() }
        }
    }

    private fun openBestInputStream(source: ReceivedFileSource): InputStream? {
        source.uri?.let { uri ->
            runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()?.let { return it }
        }
        source.pfd?.let { pfd ->
            runCatching { ParcelFileDescriptor.AutoCloseInputStream(pfd) }.getOrNull()?.let { return it }
        }
        source.file?.takeIf { it.exists() && it.canRead() }?.let { file ->
            runCatching { FileInputStream(file) }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun cleanupFailedUri(uri: Uri) {
        runCatching { context.contentResolver.delete(uri, null, null) }
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
    }

    private data class DirectWriteOutcome(
        val uri: Uri,
        val finalName: String,
        val copyResult: IntegrityManager.CopyResult
    )

    private fun writeDirectToDownloadsBeamDrop(
        openInput: () -> InputStream,
        baseName: String,
        mimeType: String,
        computeHash: Boolean
    ): DirectWriteOutcome {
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

            fun tryInsert(mime: String): Uri? = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, uniqueName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/BeamDrop")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            }.getOrNull()

            // Fallback to octet-stream if a device's MediaStore rejects an unusual MIME string
            val uri = tryInsert(mimeType)
                ?: tryInsert("application/octet-stream")
                ?: throw IOException("Could not create destination file in Downloads/BeamDrop.")

            try {
                val out = resolver.openOutputStream(uri)
                    ?: throw IOException("Could not open destination output stream.")
                val copyStats = openInput().use { input ->
                    out.use { output ->
                        IntegrityManager.streamCopyAndHash(input, output, computeHash)
                    }
                }
                return DirectWriteOutcome(uri, uniqueName, copyStats)
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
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
            val copyStats = openInput().use { input ->
                FileOutputStream(partialDest).use { output ->
                    IntegrityManager.streamCopyAndHash(input, output, computeHash)
                }
            }
            if (!partialDest.renameTo(finalDest)) {
                partialDest.delete()
                throw IOException("Failed to finalize file $uniqueName")
            }
            return DirectWriteOutcome(Uri.fromFile(finalDest), uniqueName, copyStats)
        }
    }

    private fun writeDirectToCustomSafFolder(
        openInput: () -> InputStream,
        baseName: String,
        mimeType: String,
        treeUri: Uri,
        computeHash: Boolean
    ): DirectWriteOutcome {
        val resolver = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)

        val uniqueName = resolveUniqueDisplayName(baseName) { false }
        val docUri = runCatching {
            DocumentsContract.createDocument(resolver, parentDocUri, mimeType, uniqueName)
        }.getOrNull() ?: runCatching {
            DocumentsContract.createDocument(resolver, parentDocUri, "application/octet-stream", uniqueName)
        }.getOrNull() ?: throw IOException(
            "Unable to write to the selected receive folder. Check permissions in Settings."
        )

        try {
            val out = resolver.openOutputStream(docUri)
                ?: throw IOException("Unable to open output stream for selected folder.")
            val copyStats = openInput().use { input ->
                out.use { output ->
                    IntegrityManager.streamCopyAndHash(input, output, computeHash)
                }
            }
            return DirectWriteOutcome(docUri, uniqueName, copyStats)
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
