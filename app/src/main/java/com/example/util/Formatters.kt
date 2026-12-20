package com.example.util

import android.text.format.DateUtils
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Formatters {
    private val oneDecimal = DecimalFormat("#,##0.#")

    fun bytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> "${oneDecimal.format(safe / 1024.0)} KB"
            safe < 1024L * 1024L * 1024L -> "${oneDecimal.format(safe / (1024.0 * 1024.0))} MB"
            else -> "${oneDecimal.format(safe / (1024.0 * 1024.0 * 1024.0))} GB"
        }
    }

    fun speed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "—"
        return "${bytes(bytesPerSec)}/s"
    }

    fun eta(remainingBytes: Long, bytesPerSec: Long): String {
        if (remainingBytes <= 0L) return "0s"
        if (bytesPerSec <= 0L) return "Calculating…"
        val seconds = (remainingBytes / bytesPerSec).coerceAtLeast(1L)
        return durationSeconds(seconds)
    }

    fun durationMs(durationMs: Long): String {
        val secs = (durationMs / 1000L).coerceAtLeast(0L)
        return durationSeconds(secs)
    }

    private fun durationSeconds(seconds: Long): String {
        return when {
            seconds < 60 -> "${seconds}s"
            seconds < 3600 -> {
                val m = seconds / 60
                val s = seconds % 60
                if (s == 0L) "${m}m" else "${m}m ${s}s"
            }
            else -> {
                val h = seconds / 3600
                val m = (seconds % 3600) / 60
                "${h}h ${m}m"
            }
        }
    }

    fun timestamp(epochMs: Long): String {
        val now = System.currentTimeMillis()
        return if (DateUtils.isToday(epochMs)) {
            "Today, " + SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(epochMs))
        } else if (now - epochMs < 7L * 24 * 60 * 60 * 1000) {
            SimpleDateFormat("EEE, h:mm a", Locale.getDefault()).format(Date(epochMs))
        } else {
            SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault()).format(Date(epochMs))
        }
    }

    /**
     * Hardened filename sanitizer: blocks path traversal, slashes, control chars,
     * leading dots, and enforces safe max byte/char length while keeping extension & Unicode.
     */
    fun sanitizeFileName(rawName: String, fallback: String = "received_file"): String {
        val stripped = rawName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001F\\u007F:*?\"<>|]"), "_")
            .replace("..", "_")
            .trim()
            .trimStart('.')
            .trimEnd(' ', '.')

        if (stripped.isBlank()) return fallback

        val maxLen = 180
        if (stripped.length <= maxLen) return stripped

        val dotIndex = stripped.lastIndexOf('.')
        return if (dotIndex > 0 && stripped.length - dotIndex <= 16) {
            val ext = stripped.substring(dotIndex)
            val base = stripped.substring(0, (maxLen - ext.length).coerceAtLeast(1))
            base + ext
        } else {
            stripped.take(maxLen)
        }
    }

    fun mimeCategory(mimeType: String, fileName: String): FileCategory {
        val lowerMime = mimeType.lowercase(Locale.US)
        val lowerName = fileName.lowercase(Locale.US)
        return when {
            lowerMime.startsWith("image/") -> FileCategory.PHOTO
            lowerMime.startsWith("video/") -> FileCategory.VIDEO
            lowerMime.startsWith("audio/") -> FileCategory.AUDIO
            lowerMime.contains("pdf") ||
                lowerMime.contains("document") ||
                lowerMime.contains("text/") ||
                lowerMime.contains("spreadsheet") ||
                lowerMime.contains("presentation") ||
                lowerName.endsWith(".pdf") ||
                lowerName.endsWith(".doc") ||
                lowerName.endsWith(".docx") ||
                lowerName.endsWith(".xls") ||
                lowerName.endsWith(".xlsx") ||
                lowerName.endsWith(".ppt") ||
                lowerName.endsWith(".pptx") ||
                lowerName.endsWith(".txt") ||
                lowerName.endsWith(".csv") -> FileCategory.DOCUMENT
            else -> FileCategory.OTHER
        }
    }
}

enum class FileCategory {
    PHOTO,
    VIDEO,
    AUDIO,
    DOCUMENT,
    OTHER
}
