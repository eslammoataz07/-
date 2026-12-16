package com.example.util

import android.database.sqlite.SQLiteFullException
import android.os.StatFs
import androidx.annotation.VisibleForTesting
import java.io.File
import java.io.IOException

/**
 * مساعد التحقق من مساحة التخزين ومعالجة أخطاء امتلاء الذاكرة (ENOSPC / SQLITE_FULL).
 */
object StorageSpaceHelper {

    const val DEFAULT_MIN_EXPORT_FREE_BYTES = 512L * 1024L

    @VisibleForTesting
    internal var usableSpaceOverrideForTesting: ((File) -> Long)? = null

    fun getUsableSpaceBytes(path: File): Long {
        usableSpaceOverrideForTesting?.let { return it(path) }
        val existingDir = generateSequence(path) { it.parentFile }
            .firstOrNull { it.exists() } ?: return Long.MAX_VALUE
        val statFsBytes = runCatching {
            StatFs(existingDir.absolutePath).availableBytes
        }.getOrNull()
        return if (statFsBytes != null && statFsBytes > 0L) statFsBytes else Long.MAX_VALUE
    }

    fun ensureSufficientStorage(
        targetPath: File,
        minBytes: Long = DEFAULT_MIN_EXPORT_FREE_BYTES,
        actionLabelAr: String = "حفظ الملف"
    ) {
        val available = getUsableSpaceBytes(targetPath)
        if (available < minBytes) {
            throw IOException("مساحة التخزين غير كافية لـ$actionLabelAr. يرجى تفريغ مساحة ثم المحاولة مرة أخرى.")
        }
    }

    fun isDiskFullThrowable(t: Throwable?): Boolean {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is SQLiteFullException) return true
            val msg = cur.message.orEmpty()
            if (msg.contains("ENOSPC", ignoreCase = true) ||
                msg.contains("No space left", ignoreCase = true) ||
                msg.contains("SQLITE_FULL", ignoreCase = true) ||
                msg.contains("database or disk is full", ignoreCase = true) ||
                msg.contains("مساحة التخزين", ignoreCase = false)
            ) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    fun toArabicStorageMessage(t: Throwable, fallback: String): String {
        return if (isDiskFullThrowable(t)) {
            val raw = t.message.orEmpty()
            if (raw.contains("مساحة التخزين")) raw
            else "مساحة التخزين ممتلئة؛ تعذر حفظ الملف. يرجى تفريغ مساحة ثم المحاولة مرة أخرى."
        } else {
            val raw = t.message?.takeIf { it.isNotBlank() }
            if (raw != null && raw.any { it in '\u0600'..'\u06FF' }) raw else fallback
        }
    }

    fun toStorageIOException(t: Throwable, fallback: String): IOException {
        val msg = toArabicStorageMessage(t, fallback)
        return if (t is IOException && t.message == msg) t else IOException(msg, t)
    }
}
