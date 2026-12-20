package com.example.util.media

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * مدير تخزين الملفات الخاصة بالوسائط داخل مجلد التطبيق الخاص (`filesDir`).
 * - الملفات الكاملة: `filesDir/media/<contentHash>`
 * - المصغّرات: `filesDir/media_thumbs/<thumbHash>`
 * - يتحقق بصرامة من أن كل hash عبارة عن SHA-256 hex بطول 64 لمنع أي path traversal.
 * - الكتابة ذرية عبر ملف مؤقت ثم rename.
 */
class MediaStorage(private val baseDir: File) {

    constructor(context: Context) : this(context.filesDir)

    val fullDir: File = File(baseDir, FULL_DIR_NAME).apply { mkdirs() }
    val thumbDir: File = File(baseDir, THUMB_DIR_NAME).apply { mkdirs() }

    fun fullFile(hash: String): File {
        requireValidHash(hash)
        if (!fullDir.exists()) fullDir.mkdirs()
        return File(fullDir, hash)
    }

    fun thumbFile(hash: String): File {
        requireValidHash(hash)
        if (!thumbDir.exists()) thumbDir.mkdirs()
        return File(thumbDir, hash)
    }

    fun fullFileOrNull(hash: String?): File? {
        if (hash.isNullOrBlank() || !isValidHash(hash)) return null
        val f = File(fullDir, hash)
        return f.takeIf { it.exists() && it.isFile && it.length() > 0L }
    }

    fun thumbFileOrNull(hash: String?): File? {
        if (hash.isNullOrBlank() || !isValidHash(hash)) return null
        val f = File(thumbDir, hash)
        return f.takeIf { it.exists() && it.isFile && it.length() > 0L }
    }

    fun hasFull(hash: String): Boolean = isValidHash(hash) && File(fullDir, hash).let { it.exists() && it.length() > 0L }

    fun hasThumb(hash: String): Boolean = isValidHash(hash) && File(thumbDir, hash).let { it.exists() && it.length() > 0L }

    /**
     * يكتب بايتات الملف الكامل ذرياً باسم `<hash>` مع التحقق من مطابقة SHA-256.
     */
    fun writeFullBytes(hash: String, bytes: ByteArray): File {
        requireValidHash(hash)
        val actualHash = sha256Hex(bytes)
        if (!actualHash.equals(hash, ignoreCase = true)) {
            throw SecurityException("بصمة الملف الكامل غير مطابقة (متوقع $hash، فعلي $actualHash)")
        }
        return writeAtomic(fullFile(hash), bytes)
    }

    fun writeThumbBytes(hash: String, bytes: ByteArray): File {
        requireValidHash(hash)
        val actualHash = sha256Hex(bytes)
        if (!actualHash.equals(hash, ignoreCase = true)) {
            throw SecurityException("بصمة المصغّرة غير مطابقة (متوقع $hash، فعلي $actualHash)")
        }
        return writeAtomic(thumbFile(hash), bytes)
    }

    /**
     * يكتب مجرى بيانات (streaming) إلى ملف كامل بذاكرة ثابتة، ويحسب SHA-256 أثناء الكتابة،
     * ويرفض إن تجاوز [maxBytes] أو لم تطابق البصمة [expectedHash].
     */
    fun writeFullStreamVerified(
        expectedHash: String,
        input: InputStream,
        maxBytes: Long = MediaPrefs.DEFAULT_MAX_PDF_BYTES
    ): Long {
        requireValidHash(expectedHash)
        if (!fullDir.exists()) fullDir.mkdirs()
        val target = File(fullDir, expectedHash)
        val tmp = File(fullDir, ".tmp_${expectedHash}_${System.nanoTime()}")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        throw IllegalArgumentException("حجم الملف يتجاوز الحد المسموح (${maxBytes / (1024 * 1024)} ميجابايت)")
                    }
                    digest.update(buf, 0, read)
                    out.write(buf, 0, read)
                }
                out.flush()
            }
            val actualHash = digest.digest().toHex()
            if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                tmp.delete()
                throw SecurityException("بصمة التحقق للملف غير مطابقة (الملف تالف أو معدل)")
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            return total
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    fun writeFullTempAndCommit(input: InputStream, maxBytes: Long): Pair<String, Long> {
        if (!fullDir.exists()) fullDir.mkdirs()
        val tmp = File(fullDir, ".tmp_in_${System.nanoTime()}")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        throw IllegalArgumentException("حجم الملف يتجاوز الحد الأقصى (${maxBytes / (1024 * 1024)} ميجابايت)")
                    }
                    digest.update(buf, 0, read)
                    out.write(buf, 0, read)
                }
                out.flush()
            }
            val hash = digest.digest().toHex()
            val target = File(fullDir, hash)
            if (target.exists() && target.length() == total) {
                tmp.delete()
            } else if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            return hash to total
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    fun readFullBytes(hash: String): ByteArray? = fullFileOrNull(hash)?.readBytes()

    fun readThumbBytes(hash: String): ByteArray? = thumbFileOrNull(hash)?.readBytes()

    fun deleteFull(hash: String): Boolean {
        if (!isValidHash(hash)) return false
        val f = File(fullDir, hash)
        return if (f.exists()) f.delete() else false
    }

    fun deleteThumb(hash: String): Boolean {
        if (!isValidHash(hash)) return false
        val f = File(thumbDir, hash)
        return if (f.exists()) f.delete() else false
    }

    fun listFullHashes(): List<String> =
        fullDir.listFiles()?.filter { it.isFile && isValidHash(it.name) }?.map { it.name }.orEmpty()

    fun listThumbHashes(): List<String> =
        thumbDir.listFiles()?.filter { it.isFile && isValidHash(it.name) }?.map { it.name }.orEmpty()

    fun totalFullBytes(): Long =
        fullDir.listFiles()?.filter { it.isFile && isValidHash(it.name) }?.sumOf { it.length() } ?: 0L

    fun totalThumbBytes(): Long =
        thumbDir.listFiles()?.filter { it.isFile && isValidHash(it.name) }?.sumOf { it.length() } ?: 0L

    fun cleanupTempFiles() {
        fullDir.listFiles()?.filter { it.isFile && it.name.startsWith(".tmp_") }?.forEach { it.delete() }
        thumbDir.listFiles()?.filter { it.isFile && it.name.startsWith(".tmp_") }?.forEach { it.delete() }
    }

    fun clearAllFullFiles(): Long {
        var freed = 0L
        fullDir.listFiles()?.filter { it.isFile }?.forEach { f ->
            freed += f.length()
            f.delete()
        }
        return freed
    }

    fun createTempCameraFile(context: Context): File {
        val dir = File(context.cacheDir, "camera_tmp").apply { mkdirs() }
        return File(dir, "capture_${System.currentTimeMillis()}_${System.nanoTime()}.jpg")
    }

    private fun writeAtomic(target: File, bytes: ByteArray): File {
        val tmp = File(target.parentFile, ".tmp_${target.name}_${System.nanoTime()}")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            return target
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    companion object {
        const val FULL_DIR_NAME = "media"
        const val THUMB_DIR_NAME = "media_thumbs"
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

        fun isValidHash(hash: String): Boolean = SHA256_REGEX.matches(hash)

        fun requireValidHash(hash: String) {
            require(isValidHash(hash)) { "بصمة SHA-256 غير صالحة للملف" }
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    digest.update(buf, 0, r)
                }
            }
            return digest.digest().toHex()
        }

        private fun ByteArray.toHex(): String {
            val chars = CharArray(size * 2)
            val hex = "0123456789abcdef"
            for (i in indices) {
                val v = this[i].toInt() and 0xFF
                chars[i * 2] = hex[v ushr 4]
                chars[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(chars)
        }
    }
}
