package com.clipboardx.core

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class CryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)

object Hashing {
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
}

fun ByteArray.toHex(): String {
    val hex = "0123456789abcdef"
    val sb = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        sb.append(hex[v ushr 4]).append(hex[v and 0x0F])
    }
    return sb.toString()
}

fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "odd hex length" }
    return ByteArray(length / 2) { i ->
        ((Character.digit(this[2 * i], 16) shl 4) or Character.digit(this[2 * i + 1], 16)).toByte()
    }
}

/**
 * XChaCha20-Poly1305 (draft-irtf-cfrg-xchacha): HChaCha20 derives a sub-key from the first
 * 16 nonce bytes, then IETF ChaCha20-Poly1305 runs with `0x00000000 || nonce[16..24]`.
 * Byte-compatible with the RustCrypto `chacha20poly1305::XChaCha20Poly1305` the desktop uses.
 */
object XChaCha20Poly1305 {
    const val KEY_LEN = 32
    const val NONCE_LEN = 24
    const val TAG_LEN = 16

    fun encrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray =
        run(true, key, nonce, plaintext, aad)

    fun decrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray =
        run(false, key, nonce, ciphertext, aad)

    private fun run(enc: Boolean, key: ByteArray, nonce: ByteArray, input: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == KEY_LEN) { "key must be 32 bytes" }
        require(nonce.size == NONCE_LEN) { "nonce must be 24 bytes" }
        val subKey = hChaCha20(key, nonce.copyOfRange(0, 16))
        val ietfNonce = ByteArray(12)
        System.arraycopy(nonce, 16, ietfNonce, 4, 8)
        val aead = ChaCha20Poly1305()
        aead.init(enc, AEADParameters(KeyParameter(subKey), TAG_LEN * 8, ietfNonce, aad))
        val out = ByteArray(aead.getOutputSize(input.size))
        var len = aead.processBytes(input, 0, input.size, out, 0)
        try {
            len += aead.doFinal(out, len)
        } catch (e: InvalidCipherTextException) {
            throw CryptoException("authentication failed", e)
        }
        return if (len == out.size) out else out.copyOf(len)
    }

    fun hChaCha20(key: ByteArray, nonce16: ByteArray): ByteArray {
        val s = IntArray(16)
        s[0] = 0x61707865; s[1] = 0x3320646e; s[2] = 0x79622d32; s[3] = 0x6b206574
        for (i in 0 until 8) s[4 + i] = le32(key, i * 4)
        for (i in 0 until 4) s[12 + i] = le32(nonce16, i * 4)
        repeat(10) {
            qr(s, 0, 4, 8, 12); qr(s, 1, 5, 9, 13); qr(s, 2, 6, 10, 14); qr(s, 3, 7, 11, 15)
            qr(s, 0, 5, 10, 15); qr(s, 1, 6, 11, 12); qr(s, 2, 7, 8, 13); qr(s, 3, 4, 9, 14)
        }
        val out = ByteArray(32)
        for (i in 0 until 4) putLe32(out, i * 4, s[i])
        for (i in 0 until 4) putLe32(out, 16 + i * 4, s[12 + i])
        return out
    }

    private fun qr(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
        s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 16)
        s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 12)
        s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 8)
        s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 7)
    }

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun putLe32(b: ByteArray, o: Int, v: Int) {
        b[o] = v.toByte(); b[o + 1] = (v ushr 8).toByte(); b[o + 2] = (v ushr 16).toByte(); b[o + 3] = (v ushr 24).toByte()
    }
}

/** Argon2id with the desktop archive parameters (m = 64 MiB, t = 3, p = 1, 32-byte output). */
object Argon2Kdf {
    fun deriveArchiveKey(passphrase: ByteArray, salt: ByteArray, memoryKiB: Int = 64 * 1024, iterations: Int = 3): ByteArray {
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withMemoryAsKB(memoryKiB)
            .withIterations(iterations)
            .withParallelism(1)
            .withSalt(salt)
            .build()
        val gen = Argon2BytesGenerator()
        gen.init(params)
        val out = ByteArray(32)
        gen.generateBytes(passphrase, out)
        return out
    }
}

/**
 * Field-level AES-256-GCM used for vault secrets on Android. The key lives in the Android
 * Keystore; this class only needs a [SecretKey], so it is testable on the JVM.
 * Output: `v1:` + Base64(iv(12) || ciphertext || tag(16)).
 */
class FieldCrypto(private val keyProvider: () -> SecretKey) {
    fun encrypt(plain: String, aad: String = ""): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
        if (aad.isNotEmpty()) cipher.updateAAD(aad.toByteArray())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        return "v1:" + Base64.getEncoder().encodeToString(iv + ct)
    }

    fun decrypt(token: String, aad: String = ""): String {
        if (token.isEmpty()) return ""
        if (!token.startsWith("v1:")) throw CryptoException("unknown vault field format")
        val raw = Base64.getDecoder().decode(token.substring(3))
        if (raw.size < 12 + 16) throw CryptoException("vault field too short")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(128, raw, 0, 12))
        if (aad.isNotEmpty()) cipher.updateAAD(aad.toByteArray())
        return try {
            String(cipher.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
        } catch (e: Exception) {
            throw CryptoException("vault field authentication failed", e)
        }
    }
}

/** Port of `generate_strong_password`: at least 12 chars with upper, lower, digit and symbol. */
object PasswordGenerator {
    private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val LOWER = "abcdefghijkmnopqrstuvwxyz"
    private const val DIGIT = "23456789"
    private const val SYMBOL = "!@#\$%^&*-_+=?"
    private const val ALL = UPPER + LOWER + DIGIT + SYMBOL

    fun generate(length: Int = 20, rng: SecureRandom = SecureRandom()): String {
        val target = maxOf(length, 12)
        val chars = mutableListOf(
            UPPER[rng.nextInt(UPPER.length)],
            LOWER[rng.nextInt(LOWER.length)],
            DIGIT[rng.nextInt(DIGIT.length)],
            SYMBOL[rng.nextInt(SYMBOL.length)],
        )
        while (chars.size < target) chars.add(ALL[rng.nextInt(ALL.length)])
        for (i in chars.size - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            val t = chars[i]; chars[i] = chars[j]; chars[j] = t
        }
        return chars.joinToString("")
    }
}
