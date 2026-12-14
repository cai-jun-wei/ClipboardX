package com.clipboardx.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.KeyGenerator

class CryptoTest {
    @Test
    fun hChaCha20MatchesDraftVector() {
        // draft-irtf-cfrg-xchacha-03 §2.2.1
        val key = (0 until 32).map { it.toByte() }.toByteArray()
        val nonce = "000000090000004a0000000031415927".hexToBytes()
        assertEquals(
            "82413b4227b27bfed30e42508a877d73a0f9e4d58a74a853c12ec41326d3ecdc",
            XChaCha20Poly1305.hChaCha20(key, nonce).toHex(),
        )
    }

    @Test
    fun xChaCha20Poly1305MatchesDraftVector() {
        // draft-irtf-cfrg-xchacha-03 §A.3.1
        val pt = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
            .toByteArray()
        val aad = "50515253c0c1c2c3c4c5c6c7".hexToBytes()
        val key = "808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f".hexToBytes()
        val iv = "404142434445464748494a4b4c4d4e4f5051525354555657".hexToBytes()
        val expected = "bd6d179d3e83d43b9576579493c0e939572a1700252bfaccbed2902c21396cbb" +
            "731c7f1b0b4aa6440bf3a82f4eda7e39ae64c6708c54c216cb96b72e1213b452" +
            "2f8c9ba40db5d945b11b69b982c1bb9e3f3fac2bc369488f76b2383565d3fff9" +
            "21f9664c97637da9768812f615c68b13b52e" + "c0875924c1c7987947deafd8780acf49"
        val ct = XChaCha20Poly1305.encrypt(key, iv, pt, aad)
        assertEquals(expected, ct.toHex())
        assertArrayEquals(pt, XChaCha20Poly1305.decrypt(key, iv, ct, aad))
        ct[3] = (ct[3].toInt() xor 1).toByte()
        try {
            XChaCha20Poly1305.decrypt(key, iv, ct, aad)
            fail("tampered ciphertext must not decrypt")
        } catch (_: CryptoException) {
        }
    }

    @Test
    fun argon2idMatchesReferenceVector() {
        // Reference values computed with libargon2 (argon2-cffi `hash_secret_raw`).
        val params = org.bouncycastle.crypto.params.Argon2Parameters.Builder(
            org.bouncycastle.crypto.params.Argon2Parameters.ARGON2_id,
        ).withVersion(org.bouncycastle.crypto.params.Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(2).withMemoryAsKB(65536).withParallelism(4)
            .withSalt("somesalt".toByteArray()).build()
        val gen = org.bouncycastle.crypto.generators.Argon2BytesGenerator().apply { init(params) }
        val out = ByteArray(24)
        gen.generateBytes("password".toByteArray(), out)
        assertEquals("1758c6d82577fcdafec91b88b0f2b0d09f6be2cedc247054", out.toHex())
        assertEquals(
            "09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7",
            Argon2Kdf.deriveArchiveKey("password".toByteArray(), "somesalt".toByteArray(), iterations = 2).toHex(),
        )
        // Archive KDF is deterministic for a given salt.
        val salt = ByteArray(16) { 7 }
        assertArrayEquals(Argon2Kdf.deriveArchiveKey("pw".toByteArray(), salt), Argon2Kdf.deriveArchiveKey("pw".toByteArray(), salt))
    }

    @Test
    fun fieldCryptoRoundTripsAndDetectsTampering() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val fc = FieldCrypto { key }
        val token = fc.encrypt("hunter2-密码", aad = "password")
        assertTrue(token.startsWith("v1:"))
        assertTrue(!token.contains("hunter2"))
        assertEquals("hunter2-密码", fc.decrypt(token, aad = "password"))
        assertNotEquals(token, fc.encrypt("hunter2-密码", aad = "password"))
        assertEquals("", fc.decrypt(""))
        try {
            fc.decrypt(token, aad = "username")
            fail("wrong AAD must fail")
        } catch (_: CryptoException) {
        }
        val other = FieldCrypto { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
        try {
            other.decrypt(token, aad = "password")
            fail("wrong key must fail")
        } catch (_: CryptoException) {
        }
    }

    @Test
    fun generatedPasswordsHaveEveryClass() {
        repeat(50) {
            val pw = PasswordGenerator.generate(8)
            assertEquals(12, pw.length)
            assertTrue(pw.any { it.isUpperCase() })
            assertTrue(pw.any { it.isLowerCase() })
            assertTrue(pw.any { it.isDigit() })
            assertTrue(pw.any { !it.isLetterOrDigit() })
        }
        assertEquals(32, PasswordGenerator.generate(32).length)
    }

    @Test
    fun sha256Hex() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Hashing.sha256Hex(ByteArray(0)),
        )
    }
}
