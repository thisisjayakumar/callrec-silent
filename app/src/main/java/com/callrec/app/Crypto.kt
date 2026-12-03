package com.callrec.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

object Crypto {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val WRAP_KEY_ALIAS = "callrec_wrap_key_v1"
    private const val DEK_FILENAME = "callrec_dek.bin"
    private const val RSA_TRANSFORM = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
    private const val AES_TRANSFORM = "AES/GCM/NoPadding"
    private const val CHUNK_SIZE = 64 * 1024
    private const val IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    private val MAGIC = byteArrayOf('C'.code.toByte(), 'R'.code.toByte(), 'E'.code.toByte(), 'C'.code.toByte(), 1)
    private val rng = SecureRandom()

    @Volatile
    private var cachedDek: SecretKey? = null

    @Synchronized
    fun ensureKeyExists(context: Context = CallRecApp.instance) {
        runCatching { getOrCreateDek(context) }
    }

    @Synchronized
    private fun getOrCreateDek(context: Context): SecretKey {
        cachedDek?.let { return it }

        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (!ks.containsAlias(WRAP_KEY_ALIAS)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                WRAP_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .build()
            kpg.initialize(spec)
            kpg.generateKeyPair()
        }

        val dekFile = File(context.filesDir, DEK_FILENAME)
        val oaepSpec = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

        val dek: SecretKey = if (dekFile.exists() && dekFile.length() > 0L) {
            val wrapped = dekFile.readBytes()
            val privKey = ks.getKey(WRAP_KEY_ALIAS, null)
            val cipher = Cipher.getInstance(RSA_TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, privKey, oaepSpec)
            val raw = cipher.doFinal(wrapped)
            SecretKeySpec(raw, "AES")
        } else {
            val raw = KeyGenerator.getInstance("AES").apply { init(256, rng) }.generateKey().encoded
            val pubKey = ks.getCertificate(WRAP_KEY_ALIAS).publicKey
            val cipher = Cipher.getInstance(RSA_TRANSFORM)
            cipher.init(Cipher.ENCRYPT_MODE, pubKey, oaepSpec)
            val wrapped = cipher.doFinal(raw)
            val tmp = File(context.filesDir, "$DEK_FILENAME.tmp")
            tmp.writeBytes(wrapped)
            if (!tmp.renameTo(dekFile)) {
                dekFile.writeBytes(wrapped)
                tmp.delete()
            }
            SecretKeySpec(raw, "AES")
        }

        cachedDek = dek
        return dek
    }

    fun encryptFile(plainFile: File, encFile: File, context: Context = CallRecApp.instance) {
        val dek = getOrCreateDek(context)
        val tmp = File(encFile.parentFile, "${encFile.name}.tmp")
        try {
            BufferedInputStream(plainFile.inputStream()).use { input ->
                BufferedOutputStream(tmp.outputStream()).use { output ->
                    encryptStream(dek, input, output)
                }
            }
            if (!tmp.renameTo(encFile)) {
                tmp.copyTo(encFile, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    fun decryptToFile(encFile: File, plainFile: File, context: Context = CallRecApp.instance) {
        val dek = getOrCreateDek(context)
        BufferedInputStream(encFile.inputStream()).use { input ->
            BufferedOutputStream(plainFile.outputStream()).use { output ->
                decryptStream(dek, input, output)
            }
        }
    }

    fun encryptStream(dek: SecretKey, input: InputStream, output: OutputStream) {
        val dos = DataOutputStream(output)
        dos.write(MAGIC)

        val buf = ByteArray(CHUNK_SIZE)
        var chunkIndex = 0L
        var nextRead = readFullyUpTo(input, buf)
        if (nextRead == 0) {
            writeChunk(dos, dek, buf, 0, chunkIndex, isFinal = true)
            dos.flush()
            return
        }

        while (true) {
            val peekBuf = ByteArray(CHUNK_SIZE)
            val peekLen = readFullyUpTo(input, peekBuf)
            val isFinal = peekLen == 0
            writeChunk(dos, dek, buf, nextRead, chunkIndex, isFinal)
            if (isFinal) break
            System.arraycopy(peekBuf, 0, buf, 0, peekLen)
            nextRead = peekLen
            chunkIndex++
        }
        dos.flush()
    }

    fun decryptStream(dek: SecretKey, input: InputStream, output: OutputStream) {
        val dis = DataInputStream(input)
        val hdr = ByteArray(MAGIC.size)
        dis.readFully(hdr)
        if (!hdr.contentEquals(MAGIC)) {
            throw GeneralSecurityException("Invalid CallRec encrypted file header")
        }

        var chunkIndex = 0L
        while (true) {
            val ctLen = dis.readInt()
            if (ctLen <= 0 || ctLen > CHUNK_SIZE + 64) {
                throw GeneralSecurityException("Invalid chunk length: $ctLen")
            }
            val iv = ByteArray(IV_LEN)
            dis.readFully(iv)
            val isFinalByte = dis.readByte()
            val isFinal = isFinalByte.toInt() != 0
            val ct = ByteArray(ctLen)
            dis.readFully(ct)

            val cipher = Cipher.getInstance(AES_TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, dek, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(buildAad(chunkIndex, isFinal))
            val pt = cipher.doFinal(ct)
            output.write(pt)

            if (isFinal) break
            chunkIndex++
        }
        output.flush()
    }

    private fun writeChunk(
        dos: DataOutputStream,
        dek: SecretKey,
        plainBuf: ByteArray,
        len: Int,
        chunkIndex: Long,
        isFinal: Boolean
    ) {
        val iv = ByteArray(IV_LEN)
        rng.nextBytes(iv)
        val cipher = Cipher.getInstance(AES_TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, dek, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(buildAad(chunkIndex, isFinal))
        val ct = cipher.doFinal(plainBuf, 0, len)

        dos.writeInt(ct.size)
        dos.write(iv)
        dos.writeByte(if (isFinal) 1 else 0)
        dos.write(ct)
    }

    private fun buildAad(chunkIndex: Long, isFinal: Boolean): ByteArray {
        return ByteBuffer.allocate(9)
            .putLong(chunkIndex)
            .put(if (isFinal) 1.toByte() else 0.toByte())
            .array()
    }

    private fun readFullyUpTo(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }
}
