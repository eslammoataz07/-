package com.example.util.media

import com.example.data.local.AppDatabase
import com.example.data.model.AuditLogEntity
import com.example.data.model.MediaLocalStateEntity
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.util.SecurityUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class MediaBackupEstimate(
    val fullCount: Int,
    val thumbCount: Int,
    val totalBytes: Long
)

data class MediaBackupExportResult(
    val fullCount: Int,
    val thumbCount: Int,
    val totalBytes: Long,
    val encrypted: Boolean,
    val outputFile: File
)

data class MediaBackupImportResult(
    val restoredFullCount: Int,
    val restoredThumbCount: Int,
    val skippedExistingCount: Int,
    val ignoredOrphanCount: Int,
    val rejectedCorruptCount: Int
)

/**
 * مدير النسخة الاحتياطية المنفصلة للوسائط (Streaming ZIP + تشفير اختياري MTGBKP v2 Chunked AEAD):
 * - يعمل بذاكرة ثابتة تماماً (مناسب لآلاف الصور بدون OOM).
 * - يتحقق من صلاحية `BACKUP_RESTORE` داخل المدير نفسه.
 * - عند الاستعادة: يتحقق من SHA-256 لكل ملف، ويستعيد فقط البصمات الناقصة المرتبطة بصفوف حية في `media_assets`،
 *   ويتجاهل الملفات اليتيمة والـ path traversal.
 */
object MediaBackupManager {

    private const val MANIFEST_NAME = "manifest.json"
    private const val FULL_PREFIX = "full/"
    private const val THUMB_PREFIX = "thumb/"
    private const val BUFFER_SIZE = 16 * 1024
    private const val MANIFEST_VERSION = 1

    private suspend fun requireBackupPermission(db: AppDatabase, user: UserEntity?, action: String): UserEntity {
        val actor = user ?: throw SecurityException("يجب تسجيل الدخول لتنفيذ ($action)")
        val dbUser = db.userDao().getUserById(actor.id)
            ?: throw SecurityException("المستخدم غير مسجل")
        if (!dbUser.isActive) {
            throw SecurityException("حساب المستخدم معطّل")
        }
        val allowed = dbUser.role == UserRole.ADMIN.name || dbUser.hasPermission(Permissions.BACKUP_RESTORE)
        if (!allowed) {
            throw SecurityException("ليست لديك صلاحية النسخ الاحتياطي والاستعادة لتنفيذ: $action")
        }
        return dbUser
    }

    suspend fun estimateBackupSize(db: AppDatabase, storage: MediaStorage): MediaBackupEstimate = withContext(Dispatchers.IO) {
        val live = db.mediaDao().getAllLiveAssetsSync()
        val fullHashes = live.map { it.contentHash }.filter { MediaStorage.isValidHash(it) }.distinct()
        val thumbHashes = live.map { it.thumbHash }.filter { MediaStorage.isValidHash(it) }.distinct()
        var fullCount = 0
        var thumbCount = 0
        var bytes = 0L
        for (h in fullHashes) {
            val f = storage.fullFileOrNull(h)
            if (f != null) {
                fullCount++
                bytes += f.length()
            }
        }
        for (h in thumbHashes) {
            val f = storage.thumbFileOrNull(h)
            if (f != null) {
                thumbCount++
                bytes += f.length()
            }
        }
        MediaBackupEstimate(fullCount, thumbCount, bytes)
    }

    suspend fun exportMediaArchive(
        db: AppDatabase,
        storage: MediaStorage,
        outputFile: File,
        password: String? = null,
        currentUser: UserEntity?,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): MediaBackupExportResult = withContext(Dispatchers.IO) {
        val actor = requireBackupPermission(db, currentUser, "تصدير نسخة احتياطية للوسائط")
        val cleanPwd = password?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanPwd != null && !SecurityUtils.isValidBackupPassword(cleanPwd)) {
            throw IllegalArgumentException("كلمة مرور التشفير يجب ألا تقل عن ${SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH} أحرف")
        }

        val live = db.mediaDao().getAllLiveAssetsSync()
        val fullFiles = live.map { it.contentHash }.filter { MediaStorage.isValidHash(it) }.distinct()
            .mapNotNull { h -> storage.fullFileOrNull(h)?.let { h to it } }
        val thumbFiles = live.map { it.thumbHash }.filter { MediaStorage.isValidHash(it) }.distinct()
            .mapNotNull { h -> storage.thumbFileOrNull(h)?.let { h to it } }

        val totalEntries = fullFiles.size + thumbFiles.size
        var doneEntries = 0

        val parentDir = outputFile.parentFile ?: storage.fullDir
        if (!parentDir.exists()) parentDir.mkdirs()
        val rawZipTmp = File(parentDir, ".tmp_media_zip_${System.nanoTime()}.zip")
        val finalTmp = File(parentDir, ".tmp_media_out_${System.nanoTime()}")

        try {
            val manifestArr = JSONArray()
            for ((h, f) in fullFiles) {
                manifestArr.put(JSONObject().put("kind", "full").put("hash", h).put("size", f.length()))
            }
            for ((h, f) in thumbFiles) {
                manifestArr.put(JSONObject().put("kind", "thumb").put("hash", h).put("size", f.length()))
            }
            val manifestBytes = JSONObject()
                .put("version", MANIFEST_VERSION)
                .put("createdAt", System.currentTimeMillis())
                .put("entries", manifestArr)
                .toString()
                .toByteArray(Charsets.UTF_8)

            val buf = ByteArray(BUFFER_SIZE)
            ZipOutputStream(BufferedOutputStream(FileOutputStream(rawZipTmp), BUFFER_SIZE)).use { zos ->
                // Images/PDFs are already compressed; STORE is faster and uses zero extra CPU
                zos.setLevel(Deflater.NO_COMPRESSION)
                zos.putNextEntry(ZipEntry(MANIFEST_NAME))
                zos.write(manifestBytes)
                zos.closeEntry()

                for ((h, file) in fullFiles) {
                    if (isCancelled()) throw CancellationException("تم إلغاء التصدير")
                    writeZipFileEntry(zos, "$FULL_PREFIX$h", file, buf)
                    doneEntries++
                    if (doneEntries % 10 == 0 || doneEntries == totalEntries) {
                        onProgress?.invoke(doneEntries, totalEntries)
                    }
                }
                for ((h, file) in thumbFiles) {
                    if (isCancelled()) throw CancellationException("تم إلغاء التصدير")
                    writeZipFileEntry(zos, "$THUMB_PREFIX$h", file, buf)
                    doneEntries++
                    if (doneEntries % 10 == 0 || doneEntries == totalEntries) {
                        onProgress?.invoke(doneEntries, totalEntries)
                    }
                }
            }

            if (isCancelled()) throw CancellationException("تم إلغاء التصدير")

            if (cleanPwd != null) {
                FileInputStream(rawZipTmp).use { input ->
                    BufferedOutputStream(FileOutputStream(finalTmp), BUFFER_SIZE).use { output ->
                        SecurityUtils.encryptBackupStream(
                            input = input,
                            output = output,
                            password = cleanPwd,
                            checkCancelled = {
                                if (isCancelled()) throw CancellationException("تم إلغاء التصدير")
                            }
                        )
                    }
                }
                rawZipTmp.delete()
                moveAtomically(finalTmp, outputFile)
            } else {
                moveAtomically(rawZipTmp, outputFile)
            }

            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "تصدير نسخة الوسائط",
                    details = "كاملة=${fullFiles.size}، مصغّرات=${thumbFiles.size}، مشفّرة=${cleanPwd != null}",
                    timestamp = System.currentTimeMillis()
                )
            )

            MediaBackupExportResult(
                fullCount = fullFiles.size,
                thumbCount = thumbFiles.size,
                totalBytes = outputFile.length(),
                encrypted = cleanPwd != null,
                outputFile = outputFile
            )
        } catch (t: Throwable) {
            rawZipTmp.delete()
            finalTmp.delete()
            if (t is CancellationException) {
                outputFile.delete()
            }
            throw t
        }
    }

    suspend fun importMediaArchive(
        db: AppDatabase,
        storage: MediaStorage,
        inputFile: File,
        password: String? = null,
        currentUser: UserEntity?,
        onProgress: ((done: Int) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): MediaBackupImportResult = withContext(Dispatchers.IO) {
        val actor = requireBackupPermission(db, currentUser, "استعادة نسخة احتياطية للوسائط")
        if (!inputFile.exists() || !inputFile.isFile) {
            throw IllegalArgumentException("ملف النسخة الاحتياطية غير موجود")
        }

        val liveAssets = db.mediaDao().getAllLiveAssetsSync()
        val liveFullHashes = liveAssets.map { it.contentHash }.filter { MediaStorage.isValidHash(it) }.toSet()
        val liveThumbHashes = liveAssets.map { it.thumbHash }.filter { MediaStorage.isValidHash(it) }.toSet()

        val isEncrypted = SecurityUtils.isEncryptedBackupFile(inputFile)

        val cleanPwd = password?.trim()?.takeIf { it.isNotEmpty() }
        if (isEncrypted && cleanPwd.isNullOrEmpty()) {
            throw IllegalArgumentException("هذه النسخة مشفّرة — أدخل كلمة المرور للاستعادة")
        }

        var restoredFull = 0
        var restoredThumb = 0
        var skippedExisting = 0
        var ignoredOrphan = 0
        var rejectedCorrupt = 0
        var processed = 0
        val now = System.currentTimeMillis()
        val buf = ByteArray(BUFFER_SIZE)

        val stream: InputStream = FileInputStream(inputFile).let { raw ->
            if (isEncrypted) {
                SecurityUtils.openDecryptingBackupStream(
                    input = raw,
                    password = cleanPwd,
                    checkCancelled = {
                        if (isCancelled()) throw CancellationException("تم إلغاء الاستعادة")
                    }
                )
            } else {
                BufferedInputStream(raw, BUFFER_SIZE)
            }
        }

        // Write into staged temp dir first so a truncated/corrupt encrypted archive leaves ZERO partial files on restore!
        val stagingFull = ArrayList<Pair<String, File>>()
        val stagingThumb = ArrayList<Pair<String, File>>()
        val stageDir = File(storage.fullDir.parentFile ?: storage.fullDir, ".stage_restore_${System.nanoTime()}").apply { mkdirs() }

        try {
            ZipInputStream(stream).use { zis ->
                while (true) {
                    if (isCancelled()) throw CancellationException("تم إلغاء الاستعادة")
                    val entry = zis.nextEntry ?: break
                    val name = entry.name
                    if (entry.isDirectory || name == MANIFEST_NAME) {
                        zis.closeEntry()
                        continue
                    }
                    // Reject any path traversal attempts
                    if (name.contains("..") || name.startsWith("/") || name.contains("\\")) {
                        rejectedCorrupt++
                        zis.closeEntry()
                        continue
                    }

                    val isFull = name.startsWith(FULL_PREFIX)
                    val isThumb = name.startsWith(THUMB_PREFIX)
                    if (!isFull && !isThumb) {
                        ignoredOrphan++
                        zis.closeEntry()
                        continue
                    }
                    val hash = name.removePrefix(if (isFull) FULL_PREFIX else THUMB_PREFIX).lowercase()
                    if (!MediaStorage.isValidHash(hash)) {
                        rejectedCorrupt++
                        zis.closeEntry()
                        continue
                    }

                    val allowedSet = if (isFull) liveFullHashes else liveThumbHashes
                    if (hash !in allowedSet) {
                        ignoredOrphan++
                        zis.closeEntry()
                        continue
                    }

                    val alreadyHas = if (isFull) storage.hasFull(hash) else storage.hasThumb(hash)
                    if (alreadyHas) {
                        skippedExisting++
                        zis.closeEntry()
                        continue
                    }

                    val tmpFile = File(stageDir, "${if (isFull) "f_" else "t_"}$hash")
                    val digest = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    FileOutputStream(tmpFile).use { out ->
                        while (true) {
                            val r = zis.read(buf)
                            if (r < 0) break
                            size += r
                            if (size > MediaBackupLimitBytes) {
                                throw SecurityException("حجم ملف داخل النسخة يتجاوز الحد المسموح")
                            }
                            digest.update(buf, 0, r)
                            out.write(buf, 0, r)
                        }
                    }
                    val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualHash.equals(hash, ignoreCase = true)) {
                        tmpFile.delete()
                        rejectedCorrupt++
                    } else if (isFull) {
                        stagingFull.add(hash to tmpFile)
                    } else {
                        stagingThumb.add(hash to tmpFile)
                    }

                    zis.closeEntry()
                    processed++
                    if (processed % 10 == 0) onProgress?.invoke(processed)
                }
            }

            // Stream & AEAD trailer verified cleanly — now commit staged files atomically!
            for ((hash, staged) in stagingFull) {
                val target = storage.fullFile(hash)
                val size = staged.length()
                moveAtomically(staged, target)
                val existing = db.mediaDao().getLocalState(hash)
                db.mediaDao().upsertLocalState(
                    (existing ?: MediaLocalStateEntity(hash = hash)).copy(
                        hasFull = true,
                        sizeBytes = size,
                        lastAccess = now,
                        error = null,
                        retryCount = 0
                    )
                )
                restoredFull++
            }
            for ((hash, staged) in stagingThumb) {
                val target = storage.thumbFile(hash)
                moveAtomically(staged, target)
                val existing = db.mediaDao().getLocalState(hash)
                db.mediaDao().upsertLocalState(
                    (existing ?: MediaLocalStateEntity(hash = hash)).copy(
                        hasThumb = true,
                        lastAccess = now,
                        error = null,
                        retryCount = 0
                    )
                )
                restoredThumb++
            }

            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "استعادة نسخة الوسائط",
                    details = "كاملة=$restoredFull، مصغّرات=$restoredThumb، متجاهل=$ignoredOrphan، تالف=$rejectedCorrupt",
                    timestamp = System.currentTimeMillis()
                )
            )

            MediaBackupImportResult(
                restoredFullCount = restoredFull,
                restoredThumbCount = restoredThumb,
                skippedExistingCount = skippedExisting,
                ignoredOrphanCount = ignoredOrphan,
                rejectedCorruptCount = rejectedCorrupt
            )
        } finally {
            stageDir.deleteRecursively()
        }
    }

    private fun writeZipFileEntry(zos: ZipOutputStream, entryName: String, file: File, buf: ByteArray) {
        zos.putNextEntry(ZipEntry(entryName))
        FileInputStream(file).use { input ->
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                zos.write(buf, 0, r)
            }
        }
        zos.closeEntry()
    }

    private fun moveAtomically(src: File, dst: File) {
        if (dst.exists()) dst.delete()
        if (!src.renameTo(dst)) {
            src.copyTo(dst, overwrite = true)
            src.delete()
        }
    }

    private const val MediaBackupLimitBytes = 20L * 1024L * 1024L
}
