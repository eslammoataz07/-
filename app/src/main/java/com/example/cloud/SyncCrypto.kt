package com.example.cloud

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * تشفير طرف-لطرف (E2EE) لجميع بيانات المزامنة المرفوعة إلى Google Drive:
 * - اشتقاق المفتاح: PBKDF2WithHmacSHA256 بعدد >= 310,000 دورة وملح عشوائي 16 بايت.
 * - التشفير: AES-256-GCM بـ IV عشوائي 12 بايت لكل ملف + وسم مصادقة 128 بت.
 * - ضغط GZIP قبل التشفير لتقليل استهلاك البيانات والمساحة.
 * - التحقق من SHA-256 قبل فك التشفير لاكتشاف أي ملف تالف أو غير مكتمل.
 */
object SyncCrypto {

    const val FORMAT_VERSION = 1
    const val PBKDF2_ITERATIONS = 310_000
    const val SALT_BYTES = 16
    const val IV_BYTES = 12
    const val KEY_BITS = 256
    const val GCM_TAG_BITS = 128
    const val MIN_SYNC_PASSWORD_LENGTH = 6

    private const val VERIFIER_DOMAIN = "matgari-e2ee-drive-sync-verifier-v1"
    private val secureRandom = SecureRandom()

    fun generateSalt(): ByteArray = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }

    fun generateIv(): ByteArray = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }

    fun validateSyncPassword(password: String): Result<String> {
        val trimmed = password.trim()
        if (trimmed.length < MIN_SYNC_PASSWORD_LENGTH) {
            return Result.failure(
                IllegalArgumentException("كلمة مرور المزامنة يجب أن لا تقل عن $MIN_SYNC_PASSWORD_LENGTH أحرف أو أرقام")
            )
        }
        return Result.success(trimmed)
    }

    /**
     * اشتقاق مفتاح AES-256 من كلمة مرور المزامنة عبر PBKDF2WithHmacSHA256 (310,000 دورة).
     */
    fun deriveKey(password: String, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): ByteArray {
        require(iterations >= PBKDF2_ITERATIONS) {
            "PBKDF2 iterations must be at least $PBKDF2_ITERATIONS"
        }
        require(salt.size >= SALT_BYTES) {
            "Salt must be at least $SALT_BYTES bytes"
        }
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    /**
     * إنشاء مُتحقّق (Verifier) يُحفظ في `store_meta.json` للتحقق من صحة كلمة مرور المزامنة
     * دون كشف المفتاح أو كلمة المرور إطلاقاً.
     */
    fun createVerifier(keyBytes: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        val digest = mac.doFinal(VERIFIER_DOMAIN.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(digest, Base64.NO_WRAP)
    }

    /**
     * التحقق الزمني الثابت (Constant-time) من مطابقة كلمة مرور المزامنة مع `verifierB64`.
     */
    fun verifyPassword(
        password: String,
        saltB64: String,
        expectedVerifierB64: String
    ): ByteArray? {
        if (password.isBlank() || saltB64.isBlank() || expectedVerifierB64.isBlank()) return null
        return try {
            val salt = Base64.decode(saltB64, Base64.NO_WRAP)
            val derived = deriveKey(password, salt)
            val actualVerifier = createVerifier(derived)
            val expectedBytes = Base64.decode(expectedVerifierB64, Base64.NO_WRAP)
            val actualBytes = Base64.decode(actualVerifier, Base64.NO_WRAP)
            if (MessageDigest.isEqual(expectedBytes, actualBytes)) {
                derived
            } else {
                derived.fill(0)
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    data class EncryptedEnvelopeHeader(
        val formatVersion: Int,
        val keyVersion: Int,
        val deviceId: String,
        val seq: Long,
        val payloadType: String,
        val plaintextSize: Int,
        val sha256: String,
        val previousSeq: Long? = null
    )

    data class DecryptedEnvelope(
        val header: EncryptedEnvelopeHeader,
        val plaintext: ByteArray
    )

    /**
     * ضغط (GZIP) ثم تشفير (AES-256-GCM) مع IV عشوائي جديد لكل ملف وتضمين SHA-256 في الترويسة.
     */
    fun encryptEnvelope(
        keyBytes: ByteArray,
        plaintext: ByteArray,
        keyVersion: Int,
        deviceId: String,
        seq: Long,
        payloadType: String, // "SEGMENT", "SNAPSHOT", "DEVICE_STATE"
        previousSeq: Long? = null
    ): ByteArray {
        val compressed = gzipCompress(plaintext)
        val iv = generateIv()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val keySpec = SecretKeySpec(keyBytes, "AES")
        val aad = "v$FORMAT_VERSION|$keyVersion|$deviceId|$seq|$payloadType".toByteArray(Charsets.UTF_8)
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(compressed)

        val sha256 = sha256Hex(ciphertext)
        val envelope = JSONObject().apply {
            put("v", FORMAT_VERSION)
            put("kv", keyVersion)
            put("dev", deviceId)
            put("seq", seq)
            if (previousSeq != null && previousSeq >= 0L) put("prevSeq", previousSeq)
            put("type", payloadType)
            put("ptSize", plaintext.size)
            put("ctSize", ciphertext.size)
            put("sha256", sha256)
            put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            put("ct", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
        }
        return envelope.toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * التحقق من سلامة الغلاف (SHA-256 + حجم النص المشفر + وسم AES-GCM) ثم فك التشفير وفك الضغط.
     * يرمي [CorruptEnvelopeException] عند تلف/نقص الملف و [WrongKeyVersionException] عند اختلاف keyVersion.
     */
    fun decryptEnvelope(
        keyBytes: ByteArray,
        envelopeBytes: ByteArray,
        expectedKeyVersion: Int? = null
    ): DecryptedEnvelope {
        val root = try {
            JSONObject(String(envelopeBytes, Charsets.UTF_8))
        } catch (e: Exception) {
            throw CorruptEnvelopeException("CORRUPT_SEGMENT: invalid JSON envelope", e)
        }

        val v = root.optInt("v", -1)
        if (v != FORMAT_VERSION) {
            throw CorruptEnvelopeException("CORRUPT_SEGMENT: unsupported format version $v")
        }
        val kv = root.optInt("kv", -1)
        if (expectedKeyVersion != null && kv != expectedKeyVersion) {
            throw WrongKeyVersionException(
                "SYNC_KEY_ROTATED: envelope keyVersion=$kv expected=$expectedKeyVersion",
                envelopeKeyVersion = kv
            )
        }
        val dev = root.optString("dev", "")
        val seq = root.optLong("seq", -1L)
        val payloadType = root.optString("type", "")
        val ptSize = root.optInt("ptSize", -1)
        val ctSize = root.optInt("ctSize", -1)
        val expectedSha = root.optString("sha256", "")
        val ivB64 = root.optString("iv", "")
        val ctB64 = root.optString("ct", "")

        if (expectedSha.isBlank() || ivB64.isBlank() || ctB64.isBlank()) {
            throw CorruptEnvelopeException("CORRUPT_SEGMENT: missing envelope fields")
        }

        val iv = try {
            Base64.decode(ivB64, Base64.NO_WRAP)
        } catch (e: Exception) {
            throw CorruptEnvelopeException("CORRUPT_SEGMENT: invalid iv", e)
        }
        val ciphertext = try {
            Base64.decode(ctB64, Base64.NO_WRAP)
        } catch (e: Exception) {
            throw CorruptEnvelopeException("CORRUPT_SEGMENT: invalid ciphertext", e)
        }

        if (ctSize >= 0 && ciphertext.size != ctSize) {
            throw CorruptEnvelopeException("CORRUPT_SEGMENT: size mismatch expected=$ctSize actual=${ciphertext.size}")
        }
        val actualSha = sha256Hex(ciphertext)
        if (!actualSha.equals(expectedSha, ignoreCase = true)) {
            throw CorruptEnvelopeException("SHA256_MISMATCH: expected=$expectedSha actual=$actualSha")
        }

        val aad = "v$v|$kv|$dev|$seq|$payloadType".toByteArray(Charsets.UTF_8)
        val compressed = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (e: Exception) {
            throw DecryptionFailedException("SYNC_PASSWORD_INVALID or tampered ciphertext", e)
        }

        val plaintext = try {
            gzipDecompress(compressed)
        } catch (e: Exception) {
            throw CorruptEnvelopeException("CORRUPT_SEGMENT: invalid gzip stream", e)
        }

        if (ptSize >= 0 && plaintext.size != ptSize) {
            throw CorruptEnvelopeException("CORRUPT_SEGMENT: plaintext size mismatch")
        }

        val previousSeq = if (root.has("prevSeq") && !root.isNull("prevSeq")) {
            root.optLong("prevSeq", -1L).takeIf { it >= 0L }
        } else {
            null
        }

        return DecryptedEnvelope(
            header = EncryptedEnvelopeHeader(
                formatVersion = v,
                keyVersion = kv,
                deviceId = dev,
                seq = seq,
                payloadType = payloadType,
                plaintextSize = plaintext.size,
                sha256 = expectedSha,
                previousSeq = previousSeq
            ),
            plaintext = plaintext
        )
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun gzipCompress(input: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(input) }
        return baos.toByteArray()
    }

    private fun gzipDecompress(input: ByteArray): ByteArray {
        return GZIPInputStream(ByteArrayInputStream(input)).use { it.readBytes() }
    }
}

class CorruptEnvelopeException(message: String, cause: Throwable? = null) : Exception(message, cause)
class DecryptionFailedException(message: String, cause: Throwable? = null) : Exception(message, cause)
class WrongKeyVersionException(message: String, val envelopeKeyVersion: Int) : Exception(message)

/**
 * مخزن آمن لمفتاح المزامنة المشتق (AES-256) محمياً بـ Android Keystore،
 * ليتمكن WorkManager من تشغيل المزامنة بالخلفية دون مطالبة المستخدم بكلمة مرور المزامنة في كل مرة.
 */
class SyncKeyStore(
    appContext: Context,
    prefsName: String = PREFS_NAME
) {
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    @Volatile
    private var inMemoryKey: ByteArray? = null

    @Volatile
    private var inMemoryKeyVersion: Int = 0

    fun hasStoredKey(): Boolean = loadKey() != null

    fun getKeyVersion(): Int {
        if (inMemoryKeyVersion > 0) return inMemoryKeyVersion
        return prefs.getInt(KEY_VERSION, 0)
    }

    fun saveKey(keyBytes: ByteArray, keyVersion: Int) {
        val copy = keyBytes.copyOf()
        inMemoryKey = copy
        inMemoryKeyVersion = keyVersion
        val wrapped = wrapWithKeystore(copy)
        if (wrapped != null) {
            prefs.edit()
                .putString(KEY_WRAPPED_AES, wrapped)
                .putBoolean(KEY_USES_KEYSTORE, true)
                .putInt(KEY_VERSION, keyVersion)
                .apply()
        } else {
            // Robolectric / بيئة JVM بدون AndroidKeyStore
            prefs.edit()
                .putString(KEY_WRAPPED_AES, Base64.encodeToString(copy, Base64.NO_WRAP))
                .putBoolean(KEY_USES_KEYSTORE, false)
                .putInt(KEY_VERSION, keyVersion)
                .apply()
        }
    }

    fun loadKey(): ByteArray? {
        inMemoryKey?.let { return it.copyOf() }
        val stored = prefs.getString(KEY_WRAPPED_AES, null) ?: return null
        val usesKeystore = prefs.getBoolean(KEY_USES_KEYSTORE, true)
        val raw = if (usesKeystore) {
            unwrapWithKeystore(stored)
        } else {
            try {
                Base64.decode(stored, Base64.NO_WRAP)
            } catch (_: Throwable) {
                null
            }
        } ?: return null
        inMemoryKey = raw
        inMemoryKeyVersion = prefs.getInt(KEY_VERSION, 1)
        return raw.copyOf()
    }

    fun clear() {
        inMemoryKey?.fill(0)
        inMemoryKey = null
        inMemoryKeyVersion = 0
        prefs.edit().clear().apply()
    }

    private fun getOrCreateWrapperKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) return existing
            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        } catch (_: Throwable) {
            null
        }
    }

    private fun wrapWithKeystore(rawKey: ByteArray): String? {
        return try {
            val wrapper = getOrCreateWrapperKey() ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, wrapper)
            val iv = cipher.iv
            val enc = cipher.doFinal(rawKey)
            val combined = ByteArray(1 + iv.size + enc.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(enc, 0, combined, 1 + iv.size, enc.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        }
    }

    private fun unwrapWithKeystore(encoded: String): ByteArray? {
        return try {
            val wrapper = getOrCreateWrapperKey() ?: return null
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 14) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen <= 0 || 1 + ivLen >= combined.size) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val enc = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, wrapper, GCMParameterSpec(128, iv))
            cipher.doFinal(enc)
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        private const val PREFS_NAME = "matgari_sync_e2ee_keystore"
        private const val KEY_WRAPPED_AES = "wrapped_aes_key"
        private const val KEY_USES_KEYSTORE = "uses_keystore"
        private const val KEY_VERSION = "key_version"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "matgari_e2ee_sync_wrapper_v1"
    }
}
