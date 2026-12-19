package com.example.util

import android.util.Base64
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object SecurityUtils {
    private const val ITERATIONS = 120_000
    const val BACKUP_PBKDF2_ITERATIONS = 310_000
    private const val KEY_LENGTH = 256
    private const val ALGORITHM = "PBKDF2WithHmacSHA256"

    const val RECOVERY_CUSTOM_QUESTION_HINT =
        "الأسئلة المكتوبة بنفسك أصعب في التخمين من الأسئلة الجاهزة"

    val PREDEFINED_RECOVERY_QUESTIONS: List<String> = listOf(
        "ما اسم أول مدرسة التحقت بها؟",
        "ما اسم أول محل أو مشروع عملت فيه؟",
        "ما اسم صديق طفولتك المقرب؟",
        "ما اسم الشارع أو الحي الذي نشأت فيه؟",
        "ما اسم والدتك؟",
        "ما لونك المفضل؟",
        "ما سنة ميلادك؟"
    )

    private val ARABIC_DIACRITICS_REGEX =
        Regex("[\\u064B-\\u065F\\u0670\\u06D6-\\u06ED\\u0640]")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun generateSalt(numBytes: Int = 16): String {
        val random = SecureRandom()
        val salt = ByteArray(numBytes)
        random.nextBytes(salt)
        return Base64.encodeToString(salt, Base64.NO_WRAP)
    }

    fun generateRandomBytes(numBytes: Int): ByteArray {
        val bytes = ByteArray(numBytes)
        SecureRandom().nextBytes(bytes)
        return bytes
    }

    fun hashPin(pin: String, saltBase64: String): String {
        val salt = Base64.decode(saltBase64, Base64.NO_WRAP)
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, KEY_LENGTH)
        val factory = SecretKeyFactory.getInstance(ALGORITHM)
        val hash = factory.generateSecret(spec).encoded
        return Base64.encodeToString(hash, Base64.NO_WRAP)
    }

    fun verifyPin(pin: String, saltBase64: String, expectedHashBase64: String): Boolean {
        if (saltBase64.isBlank() || expectedHashBase64.isBlank() || pin.isBlank()) return false
        return try {
            val computedHash = hashPin(pin, saltBase64)
            val computedBytes = Base64.decode(computedHash, Base64.NO_WRAP)
            val expectedBytes = Base64.decode(expectedHashBase64, Base64.NO_WRAP)
            MessageDigest.isEqual(computedBytes, expectedBytes)
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /**
     * Normalizes a recovery answer before hashing or verification:
     * 1. Removes Arabic diacritics (tashkeel) and tatweel/kashida
     * 2. Unifies أ / إ / آ / ٱ -> ا, ة -> ه, ى -> ي
     * 3. Converts Arabic-Indic (٠-٩) and Extended Arabic-Indic (۰-۹) digits to 0-9
     * 4. Lowercases English letters (Locale.ROOT)
     * 5. Trims leading/trailing spaces and collapses internal whitespace into a single space
     */
    fun normalizeRecoveryAnswer(raw: String): String {
        if (raw.isBlank()) return ""
        val withoutDiacritics = ARABIC_DIACRITICS_REGEX.replace(raw, "")
        val sb = StringBuilder(withoutDiacritics.length)
        for (ch in withoutDiacritics) {
            val mapped = when (ch) {
                'أ', 'إ', 'آ', 'ٱ' -> 'ا'
                'ة' -> 'ه'
                'ى' -> 'ي'
                in '\u0660'..'\u0669' -> ('0'.code + (ch.code - '\u0660'.code)).toChar()
                in '\u06F0'..'\u06F9' -> ('0'.code + (ch.code - '\u06F0'.code)).toChar()
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString()
            .lowercase(Locale.ROOT)
            .trim()
            .replace(MULTI_SPACE_REGEX, " ")
    }

    fun isValidRecoveryAnswer(raw: String): Boolean {
        return normalizeRecoveryAnswer(raw).length >= 3
    }

    fun hashRecoveryAnswer(rawAnswer: String, saltBase64: String): String {
        val normalized = normalizeRecoveryAnswer(rawAnswer)
        require(normalized.length >= 3) { "يجب ألا تقل الإجابة عن 3 أحرف" }
        return hashPin(normalized, saltBase64)
    }

    fun verifyRecoveryAnswer(
        rawAnswer: String,
        saltBase64: String,
        expectedHashBase64: String
    ): Boolean {
        val normalized = normalizeRecoveryAnswer(rawAnswer)
        if (normalized.length < 3 || saltBase64.isBlank() || expectedHashBase64.isBlank()) {
            return false
        }
        return verifyPin(normalized, saltBase64, expectedHashBase64)
    }

    // ---------------------------------------------------------
    // Backup Encryption (AES-256-GCM + PBKDF2WithHmacSHA256)
    // Legacy v1 header format:
    //   Bytes 0..5   : Magic "MTGBKP" (6 bytes ASCII)
    //   Byte  6      : Format version = 1 (1 byte)
    //   Bytes 7..10  : PBKDF2 iterations (4 bytes big-endian Int, default 310,000)
    //   Bytes 11..26 : Random Salt (16 bytes)
    //   Bytes 27..38 : Random IV (12 bytes)
    //   Bytes 39..end: Ciphertext + 128-bit GCM auth tag
    //
    // Chunked AEAD v2 header format:
    //   Bytes 0..5   : Magic "MTGBKP" (6 bytes ASCII)
    //   Byte  6      : Format version = 2 (1 byte)
    //   Bytes 7..10  : PBKDF2 iterations (4 bytes big-endian Int, default 310,000)
    //   Bytes 11..26 : Random Salt (16 bytes)
    //   Bytes 27..34 : Random Nonce Prefix (8 bytes; nonce = prefix || chunkIndex(4B BE))
    //   Bytes 35..38 : Max plaintext chunk size (4 bytes BE Int, default 1,048,576 = 1MB)
    //   Followed by repeated frames until isFinal == 1:
    //     Byte  0        : isFinal (0x00 = non-final, 0x01 = final)
    //     Bytes 1..4     : plainLen (4 bytes BE Int)
    //     Bytes 5..end   : Ciphertext + 16-byte GCM tag (length = plainLen + 16)
    //   Per-chunk AAD (52 bytes):
    //     header(39) || chunkIndex(8B BE Long) || isFinal(1B) || plainLen(4B BE Int)
    // ---------------------------------------------------------
    private val BACKUP_MAGIC = "MTGBKP".toByteArray(Charsets.US_ASCII)
    const val BACKUP_FORMAT_VERSION_V1: Byte = 1
    const val BACKUP_FORMAT_VERSION_V2: Byte = 2
    private const val BACKUP_FORMAT_VERSION: Byte = BACKUP_FORMAT_VERSION_V1
    private const val BACKUP_SALT_BYTES = 16
    private const val BACKUP_IV_BYTES = 12
    private const val BACKUP_NONCE_PREFIX_BYTES = 8
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8 // 16 bytes
    private const val HEADER_SIZE = 6 + 1 + 4 + BACKUP_SALT_BYTES + BACKUP_IV_BYTES // 39 bytes
    const val BACKUP_HEADER_SIZE_V2 = 6 + 1 + 4 + BACKUP_SALT_BYTES + BACKUP_NONCE_PREFIX_BYTES + 4 // 39 bytes
    private const val CHUNK_FRAME_HEADER_BYTES = 1 + 4 // isFinal(1) + plainLen(4)
    private const val CHUNK_AAD_BYTES = BACKUP_HEADER_SIZE_V2 + 8 + 1 + 4 // 52 bytes
    const val DEFAULT_BACKUP_CHUNK_SIZE = 1024 * 1024 // 1 MB
    const val MIN_BACKUP_CHUNK_SIZE = 4 * 1024
    const val MAX_BACKUP_CHUNK_SIZE = 4 * 1024 * 1024
    private const val MAX_CHUNK_INDEX = 0xFFFF_FFFEL
    const val TEXT_ENCRYPTED_PREFIX = "MTGBKP_ENC_V1:"
    const val MIN_BACKUP_PASSWORD_LENGTH = 8

    fun isValidBackupPassword(password: String): Boolean {
        return password.length >= MIN_BACKUP_PASSWORD_LENGTH
    }

    fun generateBackupSaltBytes(): ByteArray = generateRandomBytes(BACKUP_SALT_BYTES)

    fun generateBackupSalt(): ByteArray = generateBackupSaltBytes()

    fun deriveBackupKey(
        password: String,
        salt: ByteArray,
        iterations: Int = BACKUP_PBKDF2_ITERATIONS
    ): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_LENGTH)
        val factory = SecretKeyFactory.getInstance(ALGORITHM)
        return factory.generateSecret(spec).encoded
    }

    fun deriveBackupKeyBytes(
        password: String,
        salt: ByteArray,
        iterations: Int = BACKUP_PBKDF2_ITERATIONS
    ): ByteArray = deriveBackupKey(password, salt, iterations)

    private fun hasMagic(data: ByteArray): Boolean {
        if (data.size < BACKUP_MAGIC.size) return false
        for (i in BACKUP_MAGIC.indices) {
            if (data[i] != BACKUP_MAGIC[i]) return false
        }
        return true
    }

    /**
     * Checks whether a header prefix (at least 7 bytes) starts with magic "MTGBKP" and a supported version (1 or 2).
     */
    fun hasEncryptedBackupHeaderPrefix(slice: ByteArray): Boolean {
        if (slice.size < BACKUP_MAGIC.size + 1) return false
        if (!hasMagic(slice)) return false
        val version = slice[6]
        return version == BACKUP_FORMAT_VERSION_V1 || version == BACKUP_FORMAT_VERSION_V2
    }

    fun isEncryptedBackupV1Bytes(data: ByteArray): Boolean {
        if (data.size <= HEADER_SIZE) return false
        return hasMagic(data) && data[6] == BACKUP_FORMAT_VERSION_V1
    }

    fun isEncryptedBackupV2Bytes(data: ByteArray): Boolean {
        if (data.size < BACKUP_HEADER_SIZE_V2 + CHUNK_FRAME_HEADER_BYTES + GCM_TAG_BYTES) return false
        return hasMagic(data) && data[6] == BACKUP_FORMAT_VERSION_V2
    }

    fun isEncryptedBackupBytes(data: ByteArray): Boolean {
        return isEncryptedBackupV1Bytes(data) || isEncryptedBackupV2Bytes(data)
    }

    fun isEncryptedBackupFile(file: java.io.File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < BACKUP_MAGIC.size + 1) return false
        return try {
            val prefix = ByteArray(64)
            val read = file.inputStream().use { it.read(prefix) }
            if (read <= 0) return false
            val slice = if (read == prefix.size) prefix else prefix.copyOf(read)
            if (hasEncryptedBackupHeaderPrefix(slice)) return true
            val asText = String(slice, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            asText.startsWith(TEXT_ENCRYPTED_PREFIX)
        } catch (_: Exception) {
            false
        }
    }

    fun isEncryptedBackupText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.startsWith(TEXT_ENCRYPTED_PREFIX)) return true
        return try {
            val bytes = Base64.decode(trimmed, Base64.DEFAULT)
            isEncryptedBackupBytes(bytes)
        } catch (_: Exception) {
            false
        }
    }

    fun encryptBackupBytes(
        plainBytes: ByteArray,
        password: String,
        iterations: Int = BACKUP_PBKDF2_ITERATIONS
    ): ByteArray {
        require(password.length >= 8) { "كلمة مرور النسخة الاحتياطية يجب ألا تقل عن 8 أحرف" }
        val salt = generateRandomBytes(BACKUP_SALT_BYTES)
        val keyBytes = deriveBackupKey(password, salt, iterations)
        return try {
            encryptBackupBytesWithDerivedKey(plainBytes, keyBytes, salt, iterations)
        } finally {
            keyBytes.fill(0)
        }
    }

    fun encryptBackupBytesWithDerivedKey(
        plainBytes: ByteArray,
        derivedKeyBytes: ByteArray,
        salt: ByteArray,
        iterations: Int = BACKUP_PBKDF2_ITERATIONS
    ): ByteArray {
        require(derivedKeyBytes.size == 32) { "مفتاح التشفير غير صالح" }
        require(salt.size == BACKUP_SALT_BYTES) { "طول الملح غير صالح" }
        val iv = generateRandomBytes(BACKUP_IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val secretKey = SecretKeySpec(derivedKeyBytes, "AES")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val cipherText = cipher.doFinal(plainBytes)

        val buffer = ByteBuffer.allocate(HEADER_SIZE + cipherText.size)
        buffer.put(BACKUP_MAGIC)
        buffer.put(BACKUP_FORMAT_VERSION)
        buffer.putInt(iterations)
        buffer.put(salt)
        buffer.put(iv)
        buffer.put(cipherText)
        return buffer.array()
    }

    fun decryptBackupBytes(encryptedBytes: ByteArray, password: String): ByteArray {
        if (isEncryptedBackupV2Bytes(encryptedBytes)) {
            val out = java.io.ByteArrayOutputStream()
            decryptBackupStream(java.io.ByteArrayInputStream(encryptedBytes), out, password)
            return out.toByteArray()
        }
        if (!isEncryptedBackupV1Bytes(encryptedBytes)) {
            throw IllegalArgumentException("ملف النسخة الاحتياطية ليس بتنسيق مشفر صالح")
        }
        val buffer = ByteBuffer.wrap(encryptedBytes)
        val magic = ByteArray(6)
        buffer.get(magic)
        val version = buffer.get()
        if (version != BACKUP_FORMAT_VERSION_V1) {
            throw IllegalArgumentException("إصدار تشفير النسخة الاحتياطية غير مدعوم ($version)")
        }
        val iterations = buffer.int
        if (iterations !in 10_000..2_000_000) {
            throw IllegalArgumentException("معاملات تشفير الملف تالفة")
        }
        val salt = ByteArray(BACKUP_SALT_BYTES)
        buffer.get(salt)
        val iv = ByteArray(BACKUP_IV_BYTES)
        buffer.get(iv)
        val cipherText = ByteArray(buffer.remaining())
        buffer.get(cipherText)

        val keyBytes = deriveBackupKey(password, salt, iterations)
        return try {
            decryptCipherTextWithKey(cipherText, keyBytes, iv)
        } finally {
            keyBytes.fill(0)
        }
    }

    fun decryptBackupBytesWithDerivedKey(
        encryptedBytes: ByteArray,
        derivedKeyBytes: ByteArray
    ): ByteArray {
        if (isEncryptedBackupV2Bytes(encryptedBytes)) {
            val out = java.io.ByteArrayOutputStream()
            decryptBackupStreamWithDerivedKey(java.io.ByteArrayInputStream(encryptedBytes), out, derivedKeyBytes)
            return out.toByteArray()
        }
        if (!isEncryptedBackupV1Bytes(encryptedBytes)) {
            throw IllegalArgumentException("ملف النسخة الاحتياطية ليس بتنسيق مشفر صالح")
        }
        val buffer = ByteBuffer.wrap(encryptedBytes)
        buffer.position(6 + 1 + 4 + BACKUP_SALT_BYTES) // skip magic, version, iterations, salt
        val iv = ByteArray(BACKUP_IV_BYTES)
        buffer.get(iv)
        val cipherText = ByteArray(buffer.remaining())
        buffer.get(cipherText)
        return decryptCipherTextWithKey(cipherText, derivedKeyBytes, iv)
    }

    private fun decryptCipherTextWithKey(
        cipherText: ByteArray,
        keyBytes: ByteArray,
        iv: ByteArray
    ): ByteArray {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val secretKey = SecretKeySpec(keyBytes, "AES")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(cipherText)
        } catch (e: Exception) {
            throw SecurityException("كلمة مرور النسخة الاحتياطية غير صحيحة أو الملف تالف وتم التلاعب به", e)
        }
    }

    private fun buildChunkNonce(noncePrefix: ByteArray, chunkIndex: Long): ByteArray {
        if (chunkIndex < 0L || chunkIndex > MAX_CHUNK_INDEX) {
            throw SecurityException("تجاوز عداد المقاطع المشفرة الحد الآمن")
        }
        val nonce = ByteArray(BACKUP_IV_BYTES)
        System.arraycopy(noncePrefix, 0, nonce, 0, BACKUP_NONCE_PREFIX_BYTES)
        val idx = chunkIndex.toInt()
        nonce[8] = (idx ushr 24).toByte()
        nonce[9] = (idx ushr 16).toByte()
        nonce[10] = (idx ushr 8).toByte()
        nonce[11] = idx.toByte()
        return nonce
    }

    private fun buildChunkAad(
        headerBytes: ByteArray,
        chunkIndex: Long,
        isFinal: Boolean,
        plainLen: Int
    ): ByteArray {
        val buf = ByteBuffer.allocate(CHUNK_AAD_BYTES)
        buf.put(headerBytes)
        buf.putLong(chunkIndex)
        buf.put(if (isFinal) 1.toByte() else 0.toByte())
        buf.putInt(plainLen)
        return buf.array()
    }

    private fun readFullyOrEof(input: java.io.InputStream, buffer: ByteArray, offset: Int, length: Int): Int {
        var total = 0
        while (total < length) {
            val n = input.read(buffer, offset + total, length - total)
            if (n < 0) return if (total == 0) -1 else total
            total += n
        }
        return total
    }

    private fun readExactOrThrow(input: java.io.InputStream, buffer: ByteArray, offset: Int, length: Int, message: String) {
        val read = readFullyOrEof(input, buffer, offset, length)
        if (read != length) {
            throw SecurityException(message)
        }
    }

    /**
     * Streaming OutputStream encrypting plaintext using Chunked AEAD v2 (`MTGBKP` v2).
     * Holds at most ~1 chunk (~1 MB) in memory.
     * IMPORTANT: Call [finish] cleanly after writing all data. If [close] is called before [finish]
     * (e.g. due to cancellation or error), NO final frame is emitted so the incomplete file is always rejected.
     */
    class ChunkedAeadOutputStream(
        private val target: java.io.OutputStream,
        derivedKeyBytes: ByteArray,
        salt: ByteArray,
        iterations: Int = BACKUP_PBKDF2_ITERATIONS,
        private val chunkSize: Int = DEFAULT_BACKUP_CHUNK_SIZE,
        private val checkCancelled: () -> Unit = {}
    ) : java.io.OutputStream() {
        private val secretKey: SecretKeySpec
        private val headerBytes: ByteArray
        private val noncePrefix: ByteArray
        private val buffer: ByteArray
        private var bufPos = 0
        private var chunkIndex = 0L
        private var headerWritten = false
        private var finished = false
        private val frameHeader = ByteArray(CHUNK_FRAME_HEADER_BYTES)

        init {
            require(derivedKeyBytes.size == 32) { "مفتاح التشفير غير صالح" }
            require(salt.size == BACKUP_SALT_BYTES) { "طول الملح غير صالح" }
            require(iterations in 10_000..2_000_000) { "معاملات التشفير غير صالحة" }
            require(chunkSize in MIN_BACKUP_CHUNK_SIZE..MAX_BACKUP_CHUNK_SIZE) { "حجم المقطع غير صالح" }
            secretKey = SecretKeySpec(derivedKeyBytes.copyOf(), "AES")
            noncePrefix = generateRandomBytes(BACKUP_NONCE_PREFIX_BYTES)
            buffer = ByteArray(chunkSize)
            headerBytes = ByteBuffer.allocate(BACKUP_HEADER_SIZE_V2).apply {
                put(BACKUP_MAGIC)
                put(BACKUP_FORMAT_VERSION_V2)
                putInt(iterations)
                put(salt)
                put(noncePrefix)
                putInt(chunkSize)
            }.array()
        }

        private fun ensureHeaderWritten() {
            if (!headerWritten) {
                target.write(headerBytes)
                headerWritten = true
            }
        }

        private fun emitChunk(plainLen: Int, isFinal: Boolean) {
            checkCancelled()
            ensureHeaderWritten()
            val nonce = buildChunkNonce(noncePrefix, chunkIndex)
            val aad = buildChunkAad(headerBytes, chunkIndex, isFinal, plainLen)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(aad)
            val cipherText = if (plainLen > 0) cipher.doFinal(buffer, 0, plainLen) else cipher.doFinal()

            frameHeader[0] = if (isFinal) 1.toByte() else 0.toByte()
            frameHeader[1] = (plainLen ushr 24).toByte()
            frameHeader[2] = (plainLen ushr 16).toByte()
            frameHeader[3] = (plainLen ushr 8).toByte()
            frameHeader[4] = plainLen.toByte()

            target.write(frameHeader)
            target.write(cipherText)
            chunkIndex++
            bufPos = 0
        }

        override fun write(b: Int) {
            check(!finished) { "المجرى المشفر مُغلق بالفعل" }
            if (bufPos == chunkSize) {
                emitChunk(chunkSize, isFinal = false)
            }
            buffer[bufPos++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            check(!finished) { "المجرى المشفر مُغلق بالفعل" }
            if (off < 0 || len < 0 || off + len > b.size) {
                throw IndexOutOfBoundsException()
            }
            var offset = off
            var remaining = len
            while (remaining > 0) {
                if (bufPos == chunkSize) {
                    emitChunk(chunkSize, isFinal = false)
                }
                val toCopy = minOf(remaining, chunkSize - bufPos)
                System.arraycopy(b, offset, buffer, bufPos, toCopy)
                bufPos += toCopy
                offset += toCopy
                remaining -= toCopy
            }
        }

        override fun flush() {
            target.flush()
        }

        fun finish() {
            if (finished) return
            emitChunk(bufPos, isFinal = true)
            target.flush()
            finished = true
        }

        override fun close() {
            try {
                buffer.fill(0)
            } finally {
                target.close()
            }
        }
    }

    /**
     * Streaming InputStream decrypting Chunked AEAD v2 (`MTGBKP` v2) frame-by-frame with constant memory.
     * Verifies every chunk's GCM tag, AAD (header, chunkIndex, isFinal, plainLen), rejects truncation
     * before `isFinal == 1`, and rejects ANY trailing bytes after `isFinal == 1`.
     */
    class ChunkedAeadInputStream(
        private val source: java.io.InputStream,
        private val headerBytes: ByteArray,
        private val secretKey: SecretKeySpec,
        private val noncePrefix: ByteArray,
        private val chunkSize: Int,
        private val checkCancelled: () -> Unit = {}
    ) : java.io.InputStream() {
        private val frameHeader = ByteArray(CHUNK_FRAME_HEADER_BYTES)
        private var currentPlain: ByteArray = ByteArray(0)
        private var plainPos = 0
        private var plainLen = 0
        private var chunkIndex = 0L
        private var seenFinal = false
        private var eofVerified = false

        private fun loadNextChunk(): Boolean {
            if (seenFinal) {
                if (!eofVerified) {
                    val trailing = source.read()
                    eofVerified = true
                    if (trailing != -1) {
                        throw SecurityException("تم اكتشاف بيانات زائدة غير مصرح بها بعد نهاية الملف المشفر")
                    }
                }
                return false
            }

            checkCancelled()
            val headerRead = readFullyOrEof(source, frameHeader, 0, CHUNK_FRAME_HEADER_BYTES)
            if (headerRead == -1) {
                throw SecurityException("الملف المشفر مقطوع أو تالف (نهاية الملف مفقودة)")
            }
            if (headerRead != CHUNK_FRAME_HEADER_BYTES) {
                throw SecurityException("ترويسة مقطع التشفير مقطوعة أو تالفة")
            }

            val finalFlag = frameHeader[0]
            if (finalFlag != 0.toByte() && finalFlag != 1.toByte()) {
                throw SecurityException("علامة نهاية المقطع المشفر غير صالحة")
            }
            val isFinal = finalFlag == 1.toByte()

            val expectedPlainLen = ((frameHeader[1].toInt() and 0xFF) shl 24) or
                ((frameHeader[2].toInt() and 0xFF) shl 16) or
                ((frameHeader[3].toInt() and 0xFF) shl 8) or
                (frameHeader[4].toInt() and 0xFF)

            if (expectedPlainLen < 0 || expectedPlainLen > chunkSize || (!isFinal && expectedPlainLen == 0)) {
                throw SecurityException("طول المقطع المشفر خارج الحدود المسموحة")
            }

            val cipherFrameLen = expectedPlainLen + GCM_TAG_BYTES
            val cipherBuf = ByteArray(cipherFrameLen)
            readExactOrThrow(
                source,
                cipherBuf,
                0,
                cipherFrameLen,
                "الملف المشفر مقطوع أثناء قراءة مقطع البيانات"
            )

            val nonce = buildChunkNonce(noncePrefix, chunkIndex)
            val aad = buildChunkAad(headerBytes, chunkIndex, isFinal, expectedPlainLen)
            val decrypted = try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, nonce))
                cipher.updateAAD(aad)
                cipher.doFinal(cipherBuf)
            } catch (e: Exception) {
                throw SecurityException("كلمة مرور النسخة الاحتياطية غير صحيحة أو الملف تالف وتم التلاعب به", e)
            }

            if (decrypted.size != expectedPlainLen) {
                throw SecurityException("حجم البيانات المفكوكة لا يطابق ترويسة المقطع")
            }

            chunkIndex++
            currentPlain = decrypted
            plainPos = 0
            plainLen = decrypted.size
            if (isFinal) {
                seenFinal = true
                // Immediately verify no trailing bytes exist after final frame
                val trailing = source.read()
                eofVerified = true
                if (trailing != -1) {
                    currentPlain.fill(0)
                    currentPlain = ByteArray(0)
                    plainLen = 0
                    throw SecurityException("تم اكتشاف بيانات زائدة غير مصرح بها بعد نهاية الملف المشفر")
                }
            }
            return true
        }

        override fun read(): Int {
            while (plainPos >= plainLen) {
                if (!loadNextChunk()) return -1
            }
            return currentPlain[plainPos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (off < 0 || len < 0 || off + len > b.size) throw IndexOutOfBoundsException()
            if (len == 0) return 0
            while (plainPos >= plainLen) {
                if (!loadNextChunk()) return -1
            }
            val toCopy = minOf(len, plainLen - plainPos)
            System.arraycopy(currentPlain, plainPos, b, off, toCopy)
            plainPos += toCopy
            return toCopy
        }

        override fun close() {
            currentPlain.fill(0)
            source.close()
        }
    }

    /**
     * Encrypts [input] stream into [output] stream using Chunked AEAD v2 (`MTGBKP` v2) and PBKDF2-SHA256.
     */
    fun encryptBackupStream(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        password: String,
        iterations: Int = BACKUP_PBKDF2_ITERATIONS,
        chunkSize: Int = DEFAULT_BACKUP_CHUNK_SIZE,
        checkCancelled: () -> Unit = {}
    ) {
        require(isValidBackupPassword(password)) {
            "كلمة مرور النسخة الاحتياطية يجب ألا تقل عن $MIN_BACKUP_PASSWORD_LENGTH أحرف"
        }
        val salt = generateRandomBytes(BACKUP_SALT_BYTES)
        val keyBytes = deriveBackupKey(password, salt, iterations)
        try {
            encryptBackupStreamWithDerivedKey(
                input = input,
                output = output,
                derivedKeyBytes = keyBytes,
                salt = salt,
                iterations = iterations,
                chunkSize = chunkSize,
                checkCancelled = checkCancelled
            )
        } finally {
            keyBytes.fill(0)
        }
    }

    fun encryptBackupStreamWithDerivedKey(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        derivedKeyBytes: ByteArray,
        salt: ByteArray,
        iterations: Int = BACKUP_PBKDF2_ITERATIONS,
        chunkSize: Int = DEFAULT_BACKUP_CHUNK_SIZE,
        checkCancelled: () -> Unit = {}
    ) {
        val encOut = ChunkedAeadOutputStream(
            target = output,
            derivedKeyBytes = derivedKeyBytes,
            salt = salt,
            iterations = iterations,
            chunkSize = chunkSize,
            checkCancelled = checkCancelled
        )
        val buf = ByteArray(64 * 1024)
        while (true) {
            checkCancelled()
            val n = input.read(buf)
            if (n < 0) break
            encOut.write(buf, 0, n)
        }
        encOut.finish()
    }

    /**
     * Opens a streaming decrypting [java.io.InputStream] that supports both Chunked AEAD v2 (`MTGBKP` v2)
     * in constant memory AND legacy v1 (`MTGBKP` v1).
     */
    fun openDecryptingBackupStream(
        input: java.io.InputStream,
        password: String? = null,
        derivedKeyBytes: ByteArray? = null,
        checkCancelled: () -> Unit = {}
    ): java.io.InputStream {
        val buffered = if (input is java.io.BufferedInputStream) input else java.io.BufferedInputStream(input, 8192)
        val header = ByteArray(BACKUP_HEADER_SIZE_V2)
        val headerRead = readFullyOrEof(buffered, header, 0, BACKUP_HEADER_SIZE_V2)
        if (headerRead < BACKUP_HEADER_SIZE_V2 || !hasMagic(header)) {
            throw IllegalArgumentException("ملف النسخة الاحتياطية ليس بتنسيق مشفر صالح")
        }

        val version = header[6]
        val buf = ByteBuffer.wrap(header)
        buf.position(7)
        val iterations = buf.int
        if (iterations !in 10_000..2_000_000) {
            throw IllegalArgumentException("معاملات تشفير الملف تالفة")
        }
        val salt = ByteArray(BACKUP_SALT_BYTES)
        buf.get(salt)

        return when (version) {
            BACKUP_FORMAT_VERSION_V2 -> {
                val noncePrefix = ByteArray(BACKUP_NONCE_PREFIX_BYTES)
                buf.get(noncePrefix)
                val chunkSize = buf.int
                if (chunkSize !in MIN_BACKUP_CHUNK_SIZE..MAX_BACKUP_CHUNK_SIZE) {
                    throw SecurityException("حجم المقطع في ترويسة التشفير غير صالح")
                }
                val resolvedKey = when {
                    derivedKeyBytes != null -> {
                        require(derivedKeyBytes.size == 32) { "مفتاح التشفير غير صالح" }
                        derivedKeyBytes.copyOf()
                    }
                    !password.isNullOrBlank() -> deriveBackupKey(password, salt, iterations)
                    else -> throw BackupPasswordRequiredException()
                }
                val secretKey = try {
                    SecretKeySpec(resolvedKey, "AES")
                } finally {
                    resolvedKey.fill(0)
                }
                ChunkedAeadInputStream(
                    source = buffered,
                    headerBytes = header.copyOf(),
                    secretKey = secretKey,
                    noncePrefix = noncePrefix,
                    chunkSize = chunkSize,
                    checkCancelled = checkCancelled
                )
            }
            BACKUP_FORMAT_VERSION_V1 -> {
                val iv = ByteArray(BACKUP_IV_BYTES)
                buf.get(iv)
                val remaining = buffered.readBytes()
                if (remaining.size < GCM_TAG_BYTES) {
                    throw SecurityException("ملف النسخة الاحتياطية المشفر (v1) مقطوع أو تالف")
                }
                val resolvedKey = when {
                    derivedKeyBytes != null -> {
                        require(derivedKeyBytes.size == 32) { "مفتاح التشفير غير صالح" }
                        derivedKeyBytes.copyOf()
                    }
                    !password.isNullOrBlank() -> deriveBackupKey(password, salt, iterations)
                    else -> throw BackupPasswordRequiredException()
                }
                val plain = try {
                    decryptCipherTextWithKey(remaining, resolvedKey, iv)
                } finally {
                    resolvedKey.fill(0)
                }
                java.io.ByteArrayInputStream(plain)
            }
            else -> throw IllegalArgumentException("إصدار تشفير النسخة الاحتياطية غير مدعوم ($version)")
        }
    }

    fun decryptBackupStream(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        password: String,
        checkCancelled: () -> Unit = {}
    ) {
        openDecryptingBackupStream(input, password = password, checkCancelled = checkCancelled).use { decIn ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                checkCancelled()
                val n = decIn.read(buf)
                if (n < 0) break
                output.write(buf, 0, n)
            }
            output.flush()
        }
    }

    fun decryptBackupStreamWithDerivedKey(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        derivedKeyBytes: ByteArray,
        checkCancelled: () -> Unit = {}
    ) {
        openDecryptingBackupStream(input, derivedKeyBytes = derivedKeyBytes, checkCancelled = checkCancelled).use { decIn ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                checkCancelled()
                val n = decIn.read(buf)
                if (n < 0) break
                output.write(buf, 0, n)
            }
            output.flush()
        }
    }

    fun encryptBackupText(
        plainJson: String,
        password: String,
        iterations: Int = BACKUP_PBKDF2_ITERATIONS
    ): String {
        val encrypted = encryptBackupBytes(plainJson.toByteArray(Charsets.UTF_8), password, iterations)
        return TEXT_ENCRYPTED_PREFIX + Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    fun decryptBackupText(encryptedText: String, password: String): String {
        val trimmed = encryptedText.trim()
        val base64Part = if (trimmed.startsWith(TEXT_ENCRYPTED_PREFIX)) {
            trimmed.removePrefix(TEXT_ENCRYPTED_PREFIX).trim()
        } else {
            trimmed
        }
        val encryptedBytes = try {
            Base64.decode(base64Part, Base64.DEFAULT)
        } catch (e: Exception) {
            throw IllegalArgumentException("تنسيق البيانات المشفرة غير صالح", e)
        }
        val plainBytes = decryptBackupBytes(encryptedBytes, password)
        return String(plainBytes, Charsets.UTF_8)
    }
}

/**
 * In-memory failed attempts & exponential lockout tracker
 */
class PinLockoutManager(
    private val maxAttempts: Int = 5,
    private val initialLockoutSeconds: Long = 30L
) {
    private var failedAttempts = 0
    private var lockoutUntilTimestamp = 0L
    private var currentLockoutDuration = initialLockoutSeconds

    fun isLocked(): Boolean {
        return System.currentTimeMillis() < lockoutUntilTimestamp
    }

    fun getRemainingLockoutSeconds(): Long {
        val diff = lockoutUntilTimestamp - System.currentTimeMillis()
        return if (diff > 0) (diff + 999) / 1000 else 0L
    }

    fun recordFailedAttempt(): Long {
        failedAttempts++
        if (failedAttempts >= maxAttempts) {
            lockoutUntilTimestamp = System.currentTimeMillis() + (currentLockoutDuration * 1000)
            val lockedFor = currentLockoutDuration
            currentLockoutDuration *= 2 // Doubles on repeated lockouts
            failedAttempts = 0
            return lockedFor
        }
        return 0L
    }

    fun recordSuccess() {
        failedAttempts = 0
        lockoutUntilTimestamp = 0L
        currentLockoutDuration = initialLockoutSeconds
    }

    fun getFailedAttempts(): Int = failedAttempts
}
