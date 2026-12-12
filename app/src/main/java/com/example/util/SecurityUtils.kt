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
    // Header format:
    //   Bytes 0..5   : Magic "MTGBKP" (6 bytes ASCII)
    //   Byte  6      : Format version = 1 (1 byte)
    //   Bytes 7..10  : PBKDF2 iterations (4 bytes big-endian Int, default 310,000)
    //   Bytes 11..26 : Random Salt (16 bytes)
    //   Bytes 27..38 : Random IV (12 bytes)
    //   Bytes 39..end: Ciphertext + 128-bit GCM auth tag
    // ---------------------------------------------------------
    private val BACKUP_MAGIC = "MTGBKP".toByteArray(Charsets.US_ASCII)
    private const val BACKUP_FORMAT_VERSION: Byte = 1
    private const val BACKUP_SALT_BYTES = 16
    private const val BACKUP_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val HEADER_SIZE = 6 + 1 + 4 + BACKUP_SALT_BYTES + BACKUP_IV_BYTES // 39 bytes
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

    fun isEncryptedBackupBytes(data: ByteArray): Boolean {
        if (data.size <= HEADER_SIZE) return false
        for (i in BACKUP_MAGIC.indices) {
            if (data[i] != BACKUP_MAGIC[i]) return false
        }
        return data[6] == BACKUP_FORMAT_VERSION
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
        return encryptBackupBytesWithDerivedKey(plainBytes, keyBytes, salt, iterations)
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
        if (!isEncryptedBackupBytes(encryptedBytes)) {
            throw IllegalArgumentException("ملف النسخة الاحتياطية ليس بتنسيق مشفر صالح")
        }
        val buffer = ByteBuffer.wrap(encryptedBytes)
        val magic = ByteArray(6)
        buffer.get(magic)
        val version = buffer.get()
        if (version != BACKUP_FORMAT_VERSION) {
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
        return decryptCipherTextWithKey(cipherText, keyBytes, iv)
    }

    fun decryptBackupBytesWithDerivedKey(
        encryptedBytes: ByteArray,
        derivedKeyBytes: ByteArray
    ): ByteArray {
        if (!isEncryptedBackupBytes(encryptedBytes)) {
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
