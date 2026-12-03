package com.callrec.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.crypto.KeyGenerator

class CryptoTest {

    private fun testKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun encryptsAndDecryptsMultiChunkStreamRoundTrip() {
        val key = testKey()
        // 150 KB spans multiple 64 KB chunks
        val plain = ByteArray(150 * 1024 + 137) { (it * 31 + 7).toByte() }
        val encOut = ByteArrayOutputStream()
        Crypto.encryptStream(key, ByteArrayInputStream(plain), encOut)

        val encBytes = encOut.toByteArray()
        assertTrue(encBytes.size > plain.size)

        val decOut = ByteArrayOutputStream()
        Crypto.decryptStream(key, ByteArrayInputStream(encBytes), decOut)
        assertArrayEquals(plain, decOut.toByteArray())
    }

    @Test(expected = java.security.GeneralSecurityException::class)
    fun detectsTamperedCiphertext() {
        val key = testKey()
        val plain = "secret call audio payload".toByteArray()
        val encOut = ByteArrayOutputStream()
        Crypto.encryptStream(key, ByteArrayInputStream(plain), encOut)

        val tampered = encOut.toByteArray()
        tampered[tampered.size - 5] = (tampered[tampered.size - 5].toInt() xor 0xFF).toByte()

        Crypto.decryptStream(key, ByteArrayInputStream(tampered), ByteArrayOutputStream())
    }

    @Test(expected = java.io.EOFException::class)
    fun detectsTruncatedStreamBeforeFinalChunk() {
        val key = testKey()
        val plain = ByteArray(100_000) { it.toByte() }
        val encOut = ByteArrayOutputStream()
        Crypto.encryptStream(key, ByteArrayInputStream(plain), encOut)

        val encBytes = encOut.toByteArray()
        // Truncate before the final chunk ends
        val truncated = encBytes.copyOf(encBytes.size - 32)
        Crypto.decryptStream(key, ByteArrayInputStream(truncated), ByteArrayOutputStream())
    }
}
