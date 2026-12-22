package com.example.data.network

import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Kotlin SCRAM-SHA-256 and PBKDF2-HMAC-SHA256 implementation compatible with minSdk 24.
 * (Android's built-in SecretKeyFactory "PBKDF2WithHmacSHA256" only became available in API 26.)
 */
object ScramSha256 {

    private const val CLIENT_KEY_LABEL = "Client Key"
    private const val SERVER_KEY_LABEL = "Server Key"
    private const val NONCE_BYTE_LENGTH = 32
    private const val KEY_LENGTH_BYTES = 32

    fun generateClientNonce(): String {
        val bytes = ByteArray(NONCE_BYTE_LENGTH)
        SecureRandom().nextBytes(bytes)
        return bytesToHex(bytes)
    }

    fun computeClientProof(
        password: String,
        saltHex: String,
        iterations: Int,
        firstNonce: String,
        serverNonce: String
    ): ScramResult {
        val saltBytes = hexToBytes(saltHex.trim())
        val authMessage = "$firstNonce,$serverNonce,$serverNonce"

        val saltedPassword = pbkdf2HmacSha256(
            password = password.toByteArray(StandardCharsets.UTF_8),
            salt = saltBytes,
            iterations = iterations.coerceAtLeast(1),
            keyLengthBytes = KEY_LENGTH_BYTES
        )
        val clientKey = hmacSha256(saltedPassword, CLIENT_KEY_LABEL.toByteArray(StandardCharsets.US_ASCII))
        val serverKey = hmacSha256(saltedPassword, SERVER_KEY_LABEL.toByteArray(StandardCharsets.US_ASCII))
        val storedKey = sha256(clientKey)
        val clientSignature = hmacSha256(storedKey, authMessage.toByteArray(StandardCharsets.UTF_8))

        val clientProof = xor(clientKey, clientSignature)
        val expectedServerSignature = hmacSha256(serverKey, authMessage.toByteArray(StandardCharsets.UTF_8))

        return ScramResult(
            clientProofHex = bytesToHex(clientProof),
            expectedServerSignatureHex = bytesToHex(expectedServerSignature)
        )
    }

    /**
     * Legacy Huawei HiLink SHA-256 + Base64 password encoding fallback for password_type=4 / non-SCRAM firmware.
     */
    fun legacyEncodedPassword(
        username: String,
        password: String,
        verificationToken: String
    ): String {
        val passHashHex = bytesToHex(sha256(password.toByteArray(StandardCharsets.UTF_8)))
        val passBase64 = Base64.encodeToString(
            passHashHex.toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP
        )
        val combined = "$username$passBase64$verificationToken"
        val finalHashHex = bytesToHex(sha256(combined.toByteArray(StandardCharsets.UTF_8)))
        return Base64.encodeToString(
            finalHashHex.toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP
        )
    }

    fun pbkdf2HmacSha256(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int
    ): ByteArray {
        val hashLen = 32
        val blockCount = (keyLengthBytes + hashLen - 1) / hashLen
        val output = ByteArray(blockCount * hashLen)

        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(password, "HmacSHA256"))
        }

        for (blockIndex in 1..blockCount) {
            val blockSalt = ByteArray(salt.size + 4)
            System.arraycopy(salt, 0, blockSalt, 0, salt.size)
            blockSalt[salt.size] = ((blockIndex ushr 24) and 0xFF).toByte()
            blockSalt[salt.size + 1] = ((blockIndex ushr 16) and 0xFF).toByte()
            blockSalt[salt.size + 2] = ((blockIndex ushr 8) and 0xFF).toByte()
            blockSalt[salt.size + 3] = (blockIndex and 0xFF).toByte()

            var u = mac.doFinal(blockSalt)
            val t = u.copyOf()
            for (i in 1 until iterations) {
                u = mac.doFinal(u)
                for (j in t.indices) {
                    t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                }
            }
            System.arraycopy(t, 0, output, (blockIndex - 1) * hashLen, hashLen)
        }
        return output.copyOf(keyLengthBytes)
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun sha256(data: ByteArray): ByteArray {
        return MessageDigest.getInstance("SHA-256").digest(data)
    }

    private fun xor(a: ByteArray, b: ByteArray): ByteArray {
        val length = minOf(a.size, b.size)
        return ByteArray(length) { idx ->
            (a[idx].toInt() xor b[idx].toInt()).toByte()
        }
    }

    fun bytesToHex(bytes: ByteArray): String {
        val hexChars = "0123456789abcdef"
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = hexChars[v ushr 4]
            chars[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(chars)
    }

    fun hexToBytes(hex: String): ByteArray {
        val cleaned = hex.trim()
        require(cleaned.length % 2 == 0) { "Invalid hex length" }
        return ByteArray(cleaned.length / 2) { i ->
            val hi = cleaned[i * 2].digitToInt(16)
            val lo = cleaned[i * 2 + 1].digitToInt(16)
            ((hi shl 4) or lo).toByte()
        }
    }

    data class ScramResult(
        val clientProofHex: String,
        val expectedServerSignatureHex: String
    )
}
