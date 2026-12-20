package com.example.cloud

import com.example.util.media.MediaStorage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * تشفير مجزّأ (Chunked AEAD — AES-256-GCM) لملفات الوسائط على Google Drive (`media_<hash>` و `thumb_<hash>`):
 * - يستخدم نفس مفتاح المزامنة المشتق بـ PBKDF2-HMAC-SHA256 (310k) من `SyncKeyStore`.
 * - يقسم الملف إلى مقاطع بحجم 256 KiB مع Nonce مشتق من `baseNonce XOR chunkIndex`.
 * - يربط كل مقطع بالترويسة وترتيب المقطع وعلامة نهاية الملف (FINAL) عبر AAD لمنع الحذف أو إعادة الترتيب أو القص.
 * - لا يتم رفع أي بايت غير مشفر إطلاقاً.
 */
object MediaBlobCrypto {

    private val MAGIC = byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 'E'.code.toByte(), 'D'.code.toByte())
    const val FORMAT_VERSION: Byte = 1
    const val KIND_FULL: Byte = 1
    const val KIND_THUMB: Byte = 2
    const val CHUNK_SIZE = 256 * 1024 // 256 KiB
    private const val BASE_NONCE_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val FLAG_MORE: Byte = 0
    private const val FLAG_FINAL: Byte = 1

    private val secureRandom = SecureRandom()

    data class DecryptedMediaBlob(
        val keyVersion: Int,
        val kind: Byte,
        val contentHash: String,
        val bytes: ByteArray
    )

    fun encryptBlob(
        keyBytes: ByteArray,
        keyVersion: Int,
        kind: Byte,
        contentHash: String,
        plaintext: ByteArray
    ): ByteArray {
        val out = ByteArrayOutputStream(plaintext.size + 256)
        encryptStream(
            keyBytes = keyBytes,
            keyVersion = keyVersion,
            kind = kind,
            contentHash = contentHash,
            plaintextSize = plaintext.size.toLong(),
            input = ByteArrayInputStream(plaintext),
            output = out
        )
        return out.toByteArray()
    }

    fun encryptStream(
        keyBytes: ByteArray,
        keyVersion: Int,
        kind: Byte,
        contentHash: String,
        plaintextSize: Long,
        input: InputStream,
        output: OutputStream
    ) {
        val normalizedHash = contentHash.lowercase()
        require(MediaStorage.isValidHash(normalizedHash)) { "Invalid media content hash" }
        require(keyBytes.size == 32) { "Expected 256-bit AES key" }
        require(plaintextSize >= 0L) { "Negative plaintext size" }

        val baseNonce = ByteArray(BASE_NONCE_BYTES).also { secureRandom.nextBytes(it) }
        val hashBytes = normalizedHash.toByteArray(Charsets.US_ASCII)

        val headerOut = ByteArrayOutputStream(128)
        DataOutputStream(headerOut).use { h ->
            h.write(MAGIC)
            h.writeByte(FORMAT_VERSION.toInt())
            h.writeInt(keyVersion)
            h.write(baseNonce)
            h.writeByte(kind.toInt())
            h.writeByte(hashBytes.size)
            h.write(hashBytes)
            h.writeLong(plaintextSize)
        }
        val headerBytes = headerOut.toByteArray()

        val keySpec = SecretKeySpec(keyBytes, "AES")
        val dos = DataOutputStream(output)
        dos.write(headerBytes)

        val buffer = ByteArray(CHUNK_SIZE)
        var chunkIndex = 0
        var remaining = plaintextSize
        var wroteFinal = false

        while (true) {
            val toRead = if (remaining > 0) minOf(CHUNK_SIZE.toLong(), remaining).toInt() else 0
            val read = if (toRead > 0) readUpTo(input, buffer, toRead) else 0
            if (read > 0) remaining -= read
            val isFinal = (remaining == 0L)
            val flag = if (isFinal) FLAG_FINAL else FLAG_MORE

            val iv = deriveChunkNonce(baseNonce, chunkIndex)
            val aad = buildChunkAad(headerBytes, chunkIndex, flag)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(buffer, 0, read)

            dos.writeByte(flag.toInt())
            dos.writeInt(ct.size)
            dos.write(ct)

            chunkIndex++
            if (isFinal) {
                wroteFinal = true
                break
            }
            if (read == 0 && remaining > 0L) {
                throw IllegalStateException("Unexpected EOF while encrypting media blob")
            }
        }
        if (!wroteFinal) {
            throw IllegalStateException("Media encryption did not emit FINAL chunk")
        }
        dos.flush()
    }

    fun decryptBlob(
        keyBytes: ByteArray,
        ciphertext: ByteArray,
        expectedKeyVersion: Int? = null,
        expectedHash: String? = null
    ): DecryptedMediaBlob {
        val out = ByteArrayOutputStream(ciphertext.size.coerceAtLeast(16))
        val meta = decryptStream(
            keyBytes = keyBytes,
            input = ByteArrayInputStream(ciphertext),
            output = out,
            expectedKeyVersion = expectedKeyVersion,
            expectedHash = expectedHash
        )
        return DecryptedMediaBlob(
            keyVersion = meta.keyVersion,
            kind = meta.kind,
            contentHash = meta.contentHash,
            bytes = out.toByteArray()
        )
    }

    data class DecryptedMeta(
        val keyVersion: Int,
        val kind: Byte,
        val contentHash: String,
        val plaintextSize: Long
    )

    fun decryptStream(
        keyBytes: ByteArray,
        input: InputStream,
        output: OutputStream,
        expectedKeyVersion: Int? = null,
        expectedHash: String? = null
    ): DecryptedMeta {
        require(keyBytes.size == 32) { "Expected 256-bit AES key" }
        val dis = DataInputStream(input)

        val magic = ByteArray(4)
        try {
            dis.readFully(magic)
        } catch (e: EOFException) {
            throw CorruptEnvelopeException("CORRUPT_MEDIA: truncated header", e)
        }
        if (!magic.contentEquals(MAGIC)) {
            throw CorruptEnvelopeException("CORRUPT_MEDIA: invalid magic header")
        }

        val version = try { dis.readByte() } catch (e: EOFException) {
            throw CorruptEnvelopeException("CORRUPT_MEDIA: missing version", e)
        }
        if (version != FORMAT_VERSION) {
            throw CorruptEnvelopeException("CORRUPT_MEDIA: unsupported version $version")
        }

        val keyVersion: Int
        val baseNonce = ByteArray(BASE_NONCE_BYTES)
        val kind: Byte
        val hashLen: Int
        val hashBytes: ByteArray
        val plaintextSize: Long
        try {
            keyVersion = dis.readInt()
            dis.readFully(baseNonce)
            kind = dis.readByte()
            hashLen = dis.readUnsignedByte()
            if (hashLen != 64) {
                throw CorruptEnvelopeException("CORRUPT_MEDIA: invalid hash length $hashLen")
            }
            hashBytes = ByteArray(hashLen)
            dis.readFully(hashBytes)
            plaintextSize = dis.readLong()
        } catch (e: EOFException) {
            throw CorruptEnvelopeException("CORRUPT_MEDIA: truncated header fields", e)
        }

        if (expectedKeyVersion != null && keyVersion != expectedKeyVersion) {
            throw WrongKeyVersionException(
                "SYNC_KEY_ROTATED: media keyVersion=$keyVersion expected=$expectedKeyVersion",
                envelopeKeyVersion = keyVersion
            )
        }

        val contentHash = String(hashBytes, Charsets.US_ASCII).lowercase()
        if (!MediaStorage.isValidHash(contentHash)) {
            throw CorruptEnvelopeException("CORRUPT_MEDIA: invalid content hash")
        }
        if (expectedHash != null && !contentHash.equals(expectedHash, ignoreCase = true)) {
            throw CorruptEnvelopeException("CORRUPT_MEDIA: hash header mismatch expected=$expectedHash actual=$contentHash")
        }
        if (plaintextSize < 0L || plaintextSize > MAX_DECRYPT_BLOB_BYTES) {
            throw CorruptEnvelopeException("CORRUPT_MEDIA: invalid plaintext size $plaintextSize")
        }

        val headerOut = ByteArrayOutputStream(128)
        DataOutputStream(headerOut).use { h ->
            h.write(MAGIC)
            h.writeByte(version.toInt())
            h.writeInt(keyVersion)
            h.write(baseNonce)
            h.writeByte(kind.toInt())
            h.writeByte(hashBytes.size)
            h.write(hashBytes)
            h.writeLong(plaintextSize)
        }
        val headerBytes = headerOut.toByteArray()

        val keySpec = SecretKeySpec(keyBytes, "AES")
        val md = java.security.MessageDigest.getInstance("SHA-256")
        var chunkIndex = 0
        var totalPlaintext = 0L
        var sawFinal = false

        while (true) {
            val flagInt = dis.read()
            if (flagInt < 0) {
                throw CorruptEnvelopeException("CORRUPT_MEDIA: truncated before FINAL chunk")
            }
            val flag = flagInt.toByte()
            if (flag != FLAG_MORE && flag != FLAG_FINAL) {
                throw CorruptEnvelopeException("CORRUPT_MEDIA: invalid chunk flag $flag")
            }
            val ctLen = try { dis.readInt() } catch (e: EOFException) {
                throw CorruptEnvelopeException("CORRUPT_MEDIA: truncated chunk length", e)
            }
            if (ctLen < 16 || ctLen > CHUNK_SIZE + 1024) {
                throw CorruptEnvelopeException("CORRUPT_MEDIA: invalid chunk size $ctLen")
            }
            val ct = ByteArray(ctLen)
            try {
                dis.readFully(ct)
            } catch (e: EOFException) {
                throw CorruptEnvelopeException("CORRUPT_MEDIA: truncated chunk body", e)
            }

            val iv = deriveChunkNonce(baseNonce, chunkIndex)
            val aad = buildChunkAad(headerBytes, chunkIndex, flag)
            val plain = try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.updateAAD(aad)
                cipher.doFinal(ct)
            } catch (e: Exception) {
                throw DecryptionFailedException("SYNC_PASSWORD_INVALID or tampered media blob", e)
            }

            totalPlaintext += plain.size
            if (totalPlaintext > plaintextSize) {
                throw CorruptEnvelopeException("CORRUPT_MEDIA: plaintext overflow")
            }
            md.update(plain)
            output.write(plain)

            chunkIndex++
            if (flag == FLAG_FINAL) {
                sawFinal = true
                if (dis.read() != -1) {
                    throw CorruptEnvelopeException("CORRUPT_MEDIA: unexpected trailing bytes after FINAL chunk")
                }
                break
            }
        }

        if (!sawFinal || totalPlaintext != plaintextSize) {
            throw CorruptEnvelopeException("CORRUPT_MEDIA: plaintext size mismatch expected=$plaintextSize actual=$totalPlaintext")
        }

        val actualHash = md.digest().joinToString("") { "%02x".format(it) }
        if (!actualHash.equals(contentHash, ignoreCase = true)) {
            throw CorruptEnvelopeException("SHA256_MISMATCH: expected=$contentHash actual=$actualHash")
        }

        return DecryptedMeta(
            keyVersion = keyVersion,
            kind = kind,
            contentHash = contentHash,
            plaintextSize = plaintextSize
        )
    }

    private fun deriveChunkNonce(baseNonce: ByteArray, chunkIndex: Int): ByteArray {
        val iv = baseNonce.copyOf()
        iv[8] = (iv[8].toInt() xor ((chunkIndex ushr 24) and 0xFF)).toByte()
        iv[9] = (iv[9].toInt() xor ((chunkIndex ushr 16) and 0xFF)).toByte()
        iv[10] = (iv[10].toInt() xor ((chunkIndex ushr 8) and 0xFF)).toByte()
        iv[11] = (iv[11].toInt() xor (chunkIndex and 0xFF)).toByte()
        return iv
    }

    private fun buildChunkAad(headerBytes: ByteArray, chunkIndex: Int, flag: Byte): ByteArray {
        val aad = ByteArray(headerBytes.size + 5)
        System.arraycopy(headerBytes, 0, aad, 0, headerBytes.size)
        aad[headerBytes.size] = ((chunkIndex ushr 24) and 0xFF).toByte()
        aad[headerBytes.size + 1] = ((chunkIndex ushr 16) and 0xFF).toByte()
        aad[headerBytes.size + 2] = ((chunkIndex ushr 8) and 0xFF).toByte()
        aad[headerBytes.size + 3] = (chunkIndex and 0xFF).toByte()
        aad[headerBytes.size + 4] = flag
        return aad
    }

    private fun readUpTo(input: InputStream, buffer: ByteArray, maxBytes: Int): Int {
        var total = 0
        while (total < maxBytes) {
            val r = input.read(buffer, total, maxBytes - total)
            if (r < 0) break
            total += r
        }
        return total
    }

    const val MAX_DECRYPT_BLOB_BYTES = 30L * 1024L * 1024L // 30 MB hard safety cap
}
