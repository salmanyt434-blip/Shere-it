package com.example.transfer.qr

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

data class QrPairingSession(
    val version: Int,
    val pairingCode: String,
    val deviceName: String,
    val avatarId: Int,
    val expiresAtMs: Long,
    val nonce: String,
    val signature: String
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs > expiresAtMs

    fun remainingSeconds(nowMs: Long = System.currentTimeMillis()): Int =
        ((expiresAtMs - nowMs) / 1000L).toInt().coerceAtLeast(0)

    fun toPayloadJson(): String = JSONObject().apply {
        put("v", version)
        put("code", pairingCode)
        put("name", deviceName.take(28))
        put("avatar", avatarId.coerceIn(0, 9))
        put("exp", expiresAtMs)
        put("nonce", nonce)
        put("sig", signature)
    }.toString()
}

sealed class QrParseResult {
    data class Valid(val session: QrPairingSession) : QrParseResult()
    data class Expired(val deviceName: String) : QrParseResult()
    data class Invalid(val reason: String) : QrParseResult()
}

/**
 * Real short-lived QR fallback pairing session generator, validator, bitmap renderer, and scanner decoder.
 * Embeds zero permanent secrets; tokens expire automatically after 2 minutes.
 */
object QrPairingManager {
    private const val TTL_MS = 120_000L // 2 minutes
    private const val SESSION_VERSION = 1
    private const val INTEGRITY_TAG = "beamdrop-pairing-v1"
    private val random = SecureRandom()

    fun createShortLivedSession(deviceName: String, avatarId: Int): QrPairingSession {
        val code = generateBase32Code(6)
        val nonce = generateHexNonce(8)
        val expiresAt = System.currentTimeMillis() + TTL_MS
        val sig = computeSignature(code, expiresAt, nonce)
        return QrPairingSession(
            version = SESSION_VERSION,
            pairingCode = code,
            deviceName = deviceName.trim().take(28).ifBlank { "Android Device" },
            avatarId = avatarId.coerceIn(0, 9),
            expiresAtMs = expiresAt,
            nonce = nonce,
            signature = sig
        )
    }

    fun parseAndValidate(rawText: String, nowMs: Long = System.currentTimeMillis()): QrParseResult {
        return try {
            val trimmed = rawText.trim()
            if (trimmed.length > 512) return QrParseResult.Invalid("QR payload is too large.")
            val obj = JSONObject(trimmed)
            val version = obj.optInt("v", -1)
            if (version != SESSION_VERSION) return QrParseResult.Invalid("Unsupported QR pairing version.")
            val code = obj.optString("code").trim()
            val name = obj.optString("name").trim().ifBlank { "Nearby Device" }
            val avatar = obj.optInt("avatar", 0).coerceIn(0, 9)
            val exp = obj.optLong("exp", 0L)
            val nonce = obj.optString("nonce").trim()
            val sig = obj.optString("sig").trim()

            if (code.length != 6 || nonce.length < 8 || sig.isEmpty() || exp <= 0L) {
                return QrParseResult.Invalid("QR code is missing required pairing fields.")
            }

            // Guard against absurd future timestamps (>10 min)
            if (exp - nowMs > 10L * 60_000L) {
                return QrParseResult.Invalid("QR session lifetime is invalid.")
            }

            val expectedSig = computeSignature(code, exp, nonce)
            if (!MessageDigest.isEqual(expectedSig.toByteArray(), sig.toByteArray())) {
                return QrParseResult.Invalid("QR code signature failed verification.")
            }

            val session = QrPairingSession(version, code, name, avatar, exp, nonce, sig)
            if (session.isExpired(nowMs)) {
                QrParseResult.Expired(name)
            } else {
                QrParseResult.Valid(session)
            }
        } catch (_: Exception) {
            QrParseResult.Invalid("This is not a valid BeamDrop QR code.")
        }
    }

    suspend fun generateQrBitmap(content: String, sizePx: Int = 640): Bitmap =
        withContext(Dispatchers.Default) {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val pixels = IntArray(sizePx * sizePx)
            val dark = Color.parseColor("#101828")
            val light = Color.WHITE
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) dark else light
                }
            }
            Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
            }
        }

    fun decodeFromYuv(
        yData: ByteArray,
        width: Int,
        height: Int
    ): String? {
        return runCatching {
            val source = PlanarYUVLuminanceSource(
                yData, width, height, 0, 0, width, height, false
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val reader = MultiFormatReader().apply {
                setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
            }
            reader.decode(bitmap).text
        }.getOrNull()
    }

    private fun computeSignature(code: String, exp: Long, nonce: String): String {
        val raw = "$INTEGRITY_TAG|$code|$exp|$nonce"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun generateBase32Code(len: Int): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return buildString(len) {
            repeat(len) { append(alphabet[random.nextInt(alphabet.length)]) }
        }
    }

    private fun generateHexNonce(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
