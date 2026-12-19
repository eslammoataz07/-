package com.example.util

import android.content.Context
import android.util.JsonWriter
import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStreamWriter
import java.io.StringWriter
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class BackupPasswordRequiredException(
    message: String = "النسخة الاحتياطية مشفرة؛ يرجى إدخال كلمة مرور النسخة الاحتياطية"
) : IllegalStateException(message)

data class RestoreOutcome(
    val success: Boolean,
    val message: String,
    val safetyBackupPath: String? = null,
    val requiresBackupPassword: Boolean = false,
    val warnings: List<String> = emptyList()
)

data class BackupWriteResult(
    val file: File,
    val sizeBytes: Long,
    val jsonSha256: String,
    val recordSummary: BackupRecordSummary,
    val version: Int,
    val isEncrypted: Boolean
)

data class BackupFileVerificationResult(
    val valid: Boolean,
    val version: Int = -1,
    val jsonSha256: String? = null,
    val recordSummary: BackupRecordSummary? = null,
    val requiresPassword: Boolean = false,
    val message: String = ""
)

object BackupHelper {

    val backupMutex = Mutex()
    const val DEFAULT_BACKUP_PAGE_SIZE = BackupStreamingCodec.DEFAULT_PAGE_SIZE

    fun gzipCompress(input: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(input) }
        return bos.toByteArray()
    }

    fun gzipDecompress(compressed: ByteArray): ByteArray {
        GZIPInputStream(ByteArrayInputStream(compressed)).use { gis ->
            return gis.readBytes()
        }
    }

    fun isGzipBytes(data: ByteArray): Boolean {
        return data.size >= 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()
    }

    fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun sha256HexOfFile(file: File, checkCancelled: () -> Unit = {}): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        BufferedInputStream(FileInputStream(file), 64 * 1024).use { bis ->
            while (true) {
                checkCancelled()
                val n = bis.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun peekBytes(stream: BufferedInputStream, maxBytes: Int = 64): ByteArray {
        stream.mark(maxBytes)
        val buf = ByteArray(maxBytes)
        var total = 0
        while (total < maxBytes) {
            val n = stream.read(buf, total, maxBytes - total)
            if (n < 0) break
            total += n
        }
        stream.reset()
        return if (total == buf.size) buf else buf.copyOf(total)
    }

    private fun isTextEncryptedPrefix(prefix: ByteArray): Boolean {
        if (prefix.isEmpty()) return false
        val text = try {
            String(prefix, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        } catch (_: Exception) {
            return false
        }
        return text.startsWith(SecurityUtils.TEXT_ENCRYPTED_PREFIX)
    }

    /**
     * Checks whether a backup [File] is encrypted by reading ONLY its header prefix (constant memory).
     * Detects `MTGBKP` v1, `MTGBKP` v2, `MTGBKP_ENC_V1:` text, and GZIP-wrapped encrypted payloads.
     */
    fun isBackupPayloadEncrypted(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 2L) return false
        return try {
            BufferedInputStream(FileInputStream(file), 1024).use { bis ->
                val prefix = peekBytes(bis, 64)
                if (SecurityUtils.hasEncryptedBackupHeaderPrefix(prefix) || isTextEncryptedPrefix(prefix)) {
                    return true
                }
                if (isGzipBytes(prefix)) {
                    val innerPrefix = ByteArray(64)
                    val read = try {
                        GZIPInputStream(bis).use { gis -> gis.read(innerPrefix) }
                    } catch (_: Exception) {
                        -1
                    }
                    if (read > 0) {
                        val slice = if (read == innerPrefix.size) innerPrefix else innerPrefix.copyOf(read)
                        return SecurityUtils.hasEncryptedBackupHeaderPrefix(slice) || isTextEncryptedPrefix(slice)
                    }
                }
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isBackupPayloadEncrypted(rawBytes: ByteArray): Boolean {
        if (SecurityUtils.isEncryptedBackupBytes(rawBytes)) return true
        if (isGzipBytes(rawBytes)) {
            return try {
                val innerPrefix = ByteArray(64)
                val read = GZIPInputStream(ByteArrayInputStream(rawBytes)).use { gis ->
                    gis.read(innerPrefix)
                }
                if (read > 0) {
                    val slice = if (read == innerPrefix.size) innerPrefix else innerPrefix.copyOf(read)
                    if (SecurityUtils.hasEncryptedBackupHeaderPrefix(slice) || isTextEncryptedPrefix(slice)) {
                        return true
                    }
                }
                false
            } catch (_: Exception) {
                false
            }
        }
        val text = try {
            String(rawBytes, Charsets.UTF_8)
        } catch (_: Exception) {
            return false
        }
        return SecurityUtils.isEncryptedBackupText(text)
    }

    fun isBackupTextEncrypted(text: String): Boolean {
        return SecurityUtils.isEncryptedBackupText(text)
    }

    private fun stripUtf8BomIfPresent(stream: InputStream): InputStream {
        val bis = if (stream is BufferedInputStream) stream else BufferedInputStream(stream, 8192)
        val prefix = peekBytes(bis, 3)
        if (prefix.size >= 3 &&
            prefix[0] == 0xEF.toByte() &&
            prefix[1] == 0xBB.toByte() &&
            prefix[2] == 0xBF.toByte()
        ) {
            bis.skip(3)
        }
        return bis
    }

    /**
     * Opens a streaming plaintext UTF-8 JSON [InputStream] from ANY supported backup format:
     * - Chunked AEAD v2 (`MTGBKP` v2) — constant memory streaming decryption
     * - Legacy `MTGBKP` v1 binary
     * - Legacy `MTGBKP_ENC_V1:` text (raw or inside GZIP)
     * - GZIP-compressed JSON (`.json.gz`)
     * - Plain UTF-8 JSON (with optional BOM)
     */
    fun openDecodedJsonInputStream(
        source: InputStream,
        backupPassword: String? = null,
        derivedKey: ByteArray? = null,
        checkCancelled: () -> Unit = {}
    ): InputStream {
        var current: BufferedInputStream = if (source is BufferedInputStream) {
            source
        } else {
            BufferedInputStream(source, 64 * 1024)
        }

        // Layer 1: Optional outer GZIP (handles legacy Drive format: GZIP(MTGBKP_ENC_V1:...))
        val outerPrefix = peekBytes(current, 64)
        if (isGzipBytes(outerPrefix)) {
            current = BufferedInputStream(GZIPInputStream(current, 64 * 1024), 64 * 1024)
        }

        // Layer 2: Check encryption (MTGBKP v1/v2 binary OR MTGBKP_ENC_V1: text)
        val innerPrefix = peekBytes(current, 64)
        if (SecurityUtils.hasEncryptedBackupHeaderPrefix(innerPrefix)) {
            if (derivedKey == null && backupPassword.isNullOrBlank()) {
                throw BackupPasswordRequiredException()
            }
            val decrypted = SecurityUtils.openDecryptingBackupStream(
                input = current,
                password = backupPassword,
                derivedKeyBytes = derivedKey,
                checkCancelled = checkCancelled
            )
            current = BufferedInputStream(decrypted, 64 * 1024)
        } else if (isTextEncryptedPrefix(innerPrefix)) {
            if (backupPassword.isNullOrBlank()) {
                throw BackupPasswordRequiredException()
            }
            val text = current.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val plainJson = SecurityUtils.decryptBackupText(text, backupPassword).trimStart('\uFEFF').trim()
            return ByteArrayInputStream(plainJson.toByteArray(Charsets.UTF_8))
        }

        // Layer 3: Optional inner GZIP (standard v2 streaming format: AEADv2(GZIP(JSON)))
        val postDecryptPrefix = peekBytes(current, 16)
        if (isGzipBytes(postDecryptPrefix)) {
            current = BufferedInputStream(GZIPInputStream(current, 64 * 1024), 64 * 1024)
        }

        return stripUtf8BomIfPresent(current)
    }

    fun decodeBackupPayloadToJson(
        rawBytes: ByteArray,
        backupPassword: String? = null,
        derivedKey: ByteArray? = null
    ): String {
        openDecodedJsonInputStream(
            source = ByteArrayInputStream(rawBytes),
            backupPassword = backupPassword,
            derivedKey = derivedKey
        ).use { jsonStream ->
            return jsonStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trimStart('\uFEFF').trim()
        }
    }

    // -------------------------------------------------------------------------
    // Streaming Export & Post-Write Verification
    // -------------------------------------------------------------------------

    /**
     * Streams a full database backup directly to [outputFile] using keyset-paginated SQLite queries,
     * [JsonWriter], GZIP compression, and optional Chunked AEAD v2 (`MTGBKP` v2) encryption.
     *
     * Atomicity & Safety Guarantees:
     * - Writes strictly to a sibling `.tmp` file.
     * - On ANY error or [CancellationException], deletes `.tmp` and leaves any existing [outputFile] untouched.
     * - Streams back and verifies the written `.tmp` file (decrypt -> gunzip -> strict JSON structure ->
     *   record counts -> exact SHA-256 match) BEFORE atomically renaming `.tmp` to [outputFile].
     */
    suspend fun writeFullBackupToFile(
        db: AppDatabase,
        outputFile: File,
        backupPassword: String? = null,
        derivedKey: ByteArray? = null,
        salt: ByteArray? = null,
        iterations: Int = SecurityUtils.BACKUP_PBKDF2_ITERATIONS,
        chunkSize: Int = SecurityUtils.DEFAULT_BACKUP_CHUNK_SIZE,
        pageSize: Int = DEFAULT_BACKUP_PAGE_SIZE,
        gzipOutput: Boolean = true,
        checkCancelled: () -> Unit = {}
    ): BackupWriteResult = withContext(Dispatchers.IO) {
        val useEncryption = derivedKey != null || !backupPassword.isNullOrBlank()
        if (useEncryption && derivedKey == null) {
            require(SecurityUtils.isValidBackupPassword(backupPassword.orEmpty())) {
                "كلمة مرور النسخة الاحتياطية يجب ألا تقل عن ${SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH} أحرف"
            }
        }

        val parentDir = outputFile.parentFile
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            throw java.io.IOException("تعذر إنشاء مجلد النسخة الاحتياطية")
        }
        val tempFile = File(parentDir, "${outputFile.name}.tmp")
        if (tempFile.exists()) {
            tempFile.delete()
        }

        val ownDerivedKey: ByteArray?
        val effectiveKey: ByteArray?
        val effectiveSalt: ByteArray?
        if (useEncryption) {
            if (derivedKey != null) {
                require(salt != null) { "ملح التشفير مطلوب عند استخدام مفتاح مشتق" }
                ownDerivedKey = null
                effectiveKey = derivedKey
                effectiveSalt = salt
            } else {
                effectiveSalt = SecurityUtils.generateBackupSaltBytes()
                ownDerivedKey = SecurityUtils.deriveBackupKey(backupPassword!!, effectiveSalt, iterations)
                effectiveKey = ownDerivedKey
            }
        } else {
            ownDerivedKey = null
            effectiveKey = null
            effectiveSalt = null
        }

        val shaDigest = MessageDigest.getInstance("SHA-256")
        var writeCompleted = false
        var exportedSummary: BackupRecordSummary? = null

        try {
            FileOutputStream(tempFile).use { fos ->
                val bufferedOut = BufferedOutputStream(fos, 64 * 1024)
                val encOut = if (useEncryption) {
                    SecurityUtils.ChunkedAeadOutputStream(
                        target = bufferedOut,
                        derivedKeyBytes = effectiveKey!!,
                        salt = effectiveSalt!!,
                        iterations = iterations,
                        chunkSize = chunkSize,
                        checkCancelled = checkCancelled
                    )
                } else null

                val preGzipOut: java.io.OutputStream = encOut ?: bufferedOut
                val gzOut = if (gzipOutput) GZIPOutputStream(preGzipOut, 64 * 1024) else null
                val digestOut = DigestOutputStream(gzOut ?: preGzipOut, shaDigest)
                val osw = OutputStreamWriter(digestOut, Charsets.UTF_8)
                val jsonWriter = JsonWriter(osw)

                try {
                    exportedSummary = db.withTransaction {
                        BackupStreamingCodec.writeFullBackupJson(
                            db = db,
                            writer = jsonWriter,
                            pageSize = pageSize,
                            checkCancelled = checkCancelled
                        )
                    }
                    jsonWriter.flush()
                    osw.flush()
                    digestOut.flush()
                    gzOut?.finish()
                    gzOut?.flush()
                    encOut?.finish()
                    bufferedOut.flush()
                    try { fos.fd.sync() } catch (_: Exception) {}
                    writeCompleted = true
                } catch (t: Throwable) {
                    // Do NOT call encOut.finish() on failure/cancellation
                    throw t
                } finally {
                    // Zero encryption buffer and release resources without writing extra bytes
                    if (encOut != null) {
                        runCatching { encOut.close() }
                    } else if (writeCompleted) {
                        runCatching { bufferedOut.flush() }
                    }
                }
            }

            val expectedSha = shaDigest.digest().joinToString("") { "%02x".format(it) }
            checkCancelled()

            // Post-write streaming verification BEFORE promoting .tmp -> outputFile
            val verification = verifyBackupFile(
                file = tempFile,
                backupPassword = if (derivedKey == null) backupPassword else null,
                derivedKey = effectiveKey,
                expectedJsonSha256 = expectedSha,
                requireCoreTables = true,
                checkCancelled = checkCancelled
            )
            if (!verification.valid) {
                throw IllegalStateException(
                    verification.message.ifBlank { "فشل التحقق من سلامة ملف النسخة الاحتياطية بعد كتابته" }
                )
            }

            if (outputFile.exists()) {
                outputFile.delete()
            }
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }
            if (!outputFile.exists() || outputFile.length() == 0L) {
                throw java.io.IOException("فشل تثبيت ملف النسخة الاحتياطية النهائي")
            }

            BackupWriteResult(
                file = outputFile,
                sizeBytes = outputFile.length(),
                jsonSha256 = expectedSha,
                recordSummary = verification.recordSummary ?: exportedSummary ?: BackupRecordSummary(),
                version = verification.version,
                isEncrypted = useEncryption
            )
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            if (t is CancellationException) throw t
            throw t
        } finally {
            ownDerivedKey?.fill(0)
        }
    }

    /**
     * Streams back [file] to verify decryption (if encrypted), GZIP integrity, strict JSON syntax,
     * schema version, optional core table presence, record counts, and optional SHA-256 digest.
     */
    fun verifyBackupFile(
        file: File,
        backupPassword: String? = null,
        derivedKey: ByteArray? = null,
        expectedJsonSha256: String? = null,
        requireCoreTables: Boolean = false,
        checkCancelled: () -> Unit = {}
    ): BackupFileVerificationResult {
        if (!file.exists() || !file.isFile || file.length() == 0L) {
            return BackupFileVerificationResult(
                valid = false,
                message = "ملف النسخة الاحتياطية غير موجود أو فارغ."
            )
        }
        return try {
            BufferedInputStream(FileInputStream(file), 64 * 1024).use { bis ->
                verifyBackupStream(
                    input = bis,
                    backupPassword = backupPassword,
                    derivedKey = derivedKey,
                    expectedJsonSha256 = expectedJsonSha256,
                    requireCoreTables = requireCoreTables,
                    checkCancelled = checkCancelled
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupPasswordRequiredException) {
            BackupFileVerificationResult(
                valid = false,
                requiresPassword = true,
                message = e.message ?: "النسخة الاحتياطية مشفرة؛ يرجى إدخال كلمة مرور النسخة الاحتياطية."
            )
        } catch (e: Exception) {
            BackupFileVerificationResult(
                valid = false,
                message = e.message ?: "ملف النسخة الاحتياطية تالف أو غير صالح."
            )
        }
    }

    fun verifyBackupStream(
        input: InputStream,
        backupPassword: String? = null,
        derivedKey: ByteArray? = null,
        expectedJsonSha256: String? = null,
        requireCoreTables: Boolean = false,
        checkCancelled: () -> Unit = {}
    ): BackupFileVerificationResult {
        return try {
            openDecodedJsonInputStream(
                source = input,
                backupPassword = backupPassword,
                derivedKey = derivedKey,
                checkCancelled = checkCancelled
            ).use { jsonIn ->
                val result = BackupStreamingCodec.verifyJsonInputStream(
                    input = jsonIn,
                    expectedSha256 = expectedJsonSha256,
                    requireCoreTables = requireCoreTables,
                    checkCancelled = checkCancelled
                )
                BackupFileVerificationResult(
                    valid = true,
                    version = result.version,
                    jsonSha256 = result.jsonSha256,
                    recordSummary = result.recordSummary,
                    message = "النسخة الاحتياطية سليمة"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupPasswordRequiredException) {
            BackupFileVerificationResult(
                valid = false,
                requiresPassword = true,
                message = e.message ?: "النسخة الاحتياطية مشفرة؛ يرجى إدخال كلمة مرور النسخة الاحتياطية."
            )
        } catch (e: SecurityException) {
            BackupFileVerificationResult(
                valid = false,
                message = e.message ?: "كلمة مرور النسخة الاحتياطية غير صحيحة أو الملف تالف وتم التلاعب به."
            )
        } catch (e: IllegalArgumentException) {
            BackupFileVerificationResult(
                valid = false,
                message = e.message ?: "ملف النسخة الاحتياطية غير صالح أو تالف."
            )
        } catch (e: Exception) {
            BackupFileVerificationResult(
                valid = false,
                message = e.message ?: "ملف النسخة الاحتياطية غير صالح أو تالف."
            )
        }
    }

    // -------------------------------------------------------------------------
    // Legacy String-based Export APIs (preserved for small backups & callers)
    // -------------------------------------------------------------------------

    suspend fun createFullBackupJson(
        db: AppDatabase,
        backupPassword: String? = null
    ): String = withContext(Dispatchers.IO) {
        val plainJson = db.withTransaction {
            val sw = StringWriter(8192)
            JsonWriter(sw).use { writer ->
                BackupStreamingCodec.writeFullBackupJson(db, writer)
            }
            sw.toString()
        }
        if (!backupPassword.isNullOrBlank()) {
            require(SecurityUtils.isValidBackupPassword(backupPassword)) {
                "كلمة مرور النسخة الاحتياطية يجب ألا تقل عن ${SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH} أحرف"
            }
            SecurityUtils.encryptBackupText(plainJson, backupPassword)
        } else {
            plainJson
        }
    }

    /**
     * Creates a backup string (plain JSON if backupPassword is null/blank, or AES-256-GCM encrypted text if provided).
     */
    suspend fun createBackupPayload(
        db: AppDatabase,
        backupPassword: String? = null
    ): String = createFullBackupJson(db, backupPassword)

    // -------------------------------------------------------------------------
    // Streaming & Legacy Restore APIs
    // -------------------------------------------------------------------------

    /**
     * Backward-compatible simple restore entry point.
     */
    suspend fun restoreBackupJson(
        db: AppDatabase,
        jsonString: String,
        backupPassword: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        restoreBackupJsonWithDetails(db, jsonString, null, backupPassword).success
    }

    /**
     * Streaming, atomic restore directly from a backup [File].
     * 1. Pre-validates decryption, GZIP, strict JSON syntax to EOF, and version BEFORE touching DB or creating safety backup.
     * 2. Creates a verified safety backup if [context] is provided.
     * 3. Streams records with [android.util.JsonReader] into precompiled SQLite statements inside ONE atomic transaction.
     * 4. Suppresses sync change-tracking triggers (`setApplyingRemote(true)`) inside `try/finally`.
     */
    suspend fun restoreBackupFromFileWithDetails(
        db: AppDatabase,
        file: File,
        context: Context? = null,
        backupPassword: String? = null,
        derivedKey: ByteArray? = null,
        checkCancelled: () -> Unit = {}
    ): RestoreOutcome = withContext(Dispatchers.IO) {
        backupMutex.withLock {
            if (!file.exists() || !file.isFile || file.length() == 0L) {
                return@withLock RestoreOutcome(
                    success = false,
                    message = "ملف النسخة الاحتياطية غير موجود أو فارغ."
                )
            }

            // Step 1: Streaming pre-validation (ZERO DB mutations on failure)
            val preCheck = verifyBackupFile(
                file = file,
                backupPassword = backupPassword,
                derivedKey = derivedKey,
                expectedJsonSha256 = null,
                requireCoreTables = false,
                checkCancelled = checkCancelled
            )
            if (!preCheck.valid) {
                return@withLock RestoreOutcome(
                    success = false,
                    message = preCheck.message.ifBlank { "ملف النسخة الاحتياطية غير صالح أو تالف." },
                    requiresBackupPassword = preCheck.requiresPassword
                )
            }

            // Step 2: Automatic verified safety backup before modifying database
            val safetyBackupPath = createPreRestoreSafetyBackup(context, db)

            // Step 3: Single atomic transaction streaming restore
            val restoreWarnings = mutableListOf<String>()
            try {
                db.withTransaction {
                    db.syncDao().setApplyingRemote(true)
                    try {
                        BufferedInputStream(FileInputStream(file), 64 * 1024).use { bis ->
                            openDecodedJsonInputStream(
                                source = bis,
                                backupPassword = backupPassword,
                                derivedKey = derivedKey,
                                checkCancelled = checkCancelled
                            ).use { jsonStream ->
                                BackupStreamingCodec.restoreFromJsonStream(
                                    db = db,
                                    input = jsonStream,
                                    restoreWarnings = restoreWarnings,
                                    checkCancelled = checkCancelled
                                )
                            }
                        }
                    } finally {
                        db.syncDao().setApplyingRemote(false)
                    }
                }
                RestoreOutcome(
                    success = true,
                    message = "تمت استعادة النسخة الاحتياطية بنجاح واستبدال البيانات السابقة بنظافة.",
                    safetyBackupPath = safetyBackupPath,
                    warnings = restoreWarnings
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                RestoreOutcome(
                    success = false,
                    message = "فشلت عملية الاستعادة: ${e.message ?: "خطأ أثناء إدراج البيانات"}. تم التراجع عن جميع التغييرات تلقائيًا.",
                    safetyBackupPath = safetyBackupPath
                )
            }
        }
    }

    /**
     * Legacy String-based restore routed through the streaming decoder & atomic batch inserter.
     */
    suspend fun restoreBackupJsonWithDetails(
        db: AppDatabase,
        jsonString: String,
        context: Context? = null,
        backupPassword: String? = null
    ): RestoreOutcome = withContext(Dispatchers.IO) {
        restoreBackupBytesWithDetails(
            db = db,
            rawBytes = jsonString.toByteArray(Charsets.UTF_8),
            context = context,
            backupPassword = backupPassword
        )
    }

    /**
     * Legacy ByteArray-based restore routed through the streaming decoder & atomic batch inserter.
     */
    suspend fun restoreBackupBytesWithDetails(
        db: AppDatabase,
        rawBytes: ByteArray,
        context: Context? = null,
        backupPassword: String? = null,
        derivedKey: ByteArray? = null
    ): RestoreOutcome = withContext(Dispatchers.IO) {
        backupMutex.withLock {
            val preCheck = verifyBackupStream(
                input = ByteArrayInputStream(rawBytes),
                backupPassword = backupPassword,
                derivedKey = derivedKey,
                expectedJsonSha256 = null,
                requireCoreTables = false
            )
            if (!preCheck.valid) {
                return@withLock RestoreOutcome(
                    success = false,
                    message = preCheck.message.ifBlank { "ملف النسخة الاحتياطية غير صالح أو تالف." },
                    requiresBackupPassword = preCheck.requiresPassword
                )
            }

            val safetyBackupPath = createPreRestoreSafetyBackup(context, db)
            val restoreWarnings = mutableListOf<String>()
            try {
                db.withTransaction {
                    db.syncDao().setApplyingRemote(true)
                    try {
                        openDecodedJsonInputStream(
                            source = ByteArrayInputStream(rawBytes),
                            backupPassword = backupPassword,
                            derivedKey = derivedKey
                        ).use { jsonStream ->
                            BackupStreamingCodec.restoreFromJsonStream(
                                db = db,
                                input = jsonStream,
                                restoreWarnings = restoreWarnings
                            )
                        }
                    } finally {
                        db.syncDao().setApplyingRemote(false)
                    }
                }
                RestoreOutcome(
                    success = true,
                    message = "تمت استعادة النسخة الاحتياطية بنجاح واستبدال البيانات السابقة بنظافة.",
                    safetyBackupPath = safetyBackupPath,
                    warnings = restoreWarnings
                )
            } catch (e: Exception) {
                e.printStackTrace()
                RestoreOutcome(
                    success = false,
                    message = "فشلت عملية الاستعادة: ${e.message ?: "خطأ أثناء إدراج البيانات"}. تم التراجع عن جميع التغييرات تلقائيًا.",
                    safetyBackupPath = safetyBackupPath
                )
            }
        }
    }

    private fun createPreRestoreSafetyBackup(context: Context?, db: AppDatabase): String? {
        if (context == null) return null
        return try {
            val backupFile = DatabaseBackupUtils.backupDatabaseFile(context, "safety_pre_restore", db)
            backupFile?.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    // CSV Exports
    suspend fun exportProductsCsv(context: Context, db: AppDatabase): File = withContext(Dispatchers.IO) {
        val products = db.productDao().getAllProducts().first()
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "products_export.csv")
        val sb = StringBuilder()
        sb.append("\uFEFF") // UTF-8 Byte Order Mark for Microsoft Excel compatibility
        sb.append("م,اسم المنتج,كود SKU,الباركود,النوع,سعر الشراء,سعر البيع,الكمية الحالية,الوحدة\n")
        products.forEachIndexed { index, p ->
            val safeName = p.name.replace("\"", "\"\"")
            val safeSku = p.sku.replace("\"", "\"\"")
            val safeBarcode = p.barcode.replace("\"", "\"\"")
            val safeUnit = p.unit.replace("\"", "\"\"")
            sb.append("${index + 1},\"$safeName\",\"$safeSku\",\"$safeBarcode\",\"${p.itemType}\",${p.buyPrice},${p.sellPrice},${p.currentStock},\"$safeUnit\"\n")
        }
        FileOutputStream(file).use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
        file
    }

    suspend fun exportSalesCsv(context: Context, db: AppDatabase): File = withContext(Dispatchers.IO) {
        val sales = db.saleDao().getAllSales().first()
        val allItems = db.saleDao().getAllSaleItems().first()
        val itemsBySale = allItems.groupBy { it.saleId }
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "sales_export.csv")
        val sb = StringBuilder()
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        sb.append("\uFEFF") // UTF-8 Byte Order Mark for Microsoft Excel compatibility
        sb.append("رقم الفاتورة,التاريخ,العميل,الأصناف المبيعة,الإجمالي,الخصم,الصافي,المدفوع,المتبقي,طريقة الدفع\n")
        sales.forEach { s ->
            val dateStr = df.format(Date(s.createdAt))
            val itemsSummary = itemsBySale[s.id]?.joinToString(" ; ") { "${it.productName} × ${it.quantity.toInt()}" } ?: "-"
            val safeCust = s.customerName.replace("\"", "\"\"")
            val safeItems = itemsSummary.replace("\"", "\"\"")
            val formattedNumber = InvoiceNumbering.format(s.invoiceNumber)
            sb.append("$formattedNumber,\"$dateStr\",\"$safeCust\",\"$safeItems\",${s.totalAmount},${s.discountAmount},${s.finalAmount},${s.paidAmount},${s.remainingAmount},\"${s.paymentMethod}\"\n")
        }
        FileOutputStream(file).use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
        file
    }
}
