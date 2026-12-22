package com.example.cloud

import com.example.data.local.AppDatabase
import com.example.data.model.MediaLocalStateEntity
import com.example.util.media.MediaPrefs
import com.example.util.media.MediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

data class MediaSyncSummary(
    val skippedDisabled: Boolean = false,
    val reconciledMissingCount: Int = 0,
    val uploadedThumbs: Int = 0,
    val uploadedFulls: Int = 0,
    val dedupedUploads: Int = 0,
    val downloadedThumbs: Int = 0,
    val downloadedFulls: Int = 0,
    val deletedOrphans: Int = 0,
    val failedCount: Int = 0,
    val driveBytesEstimate: Long = 0L,
    val lastErrorAr: String? = null
)

data class MediaSyncStatusSnapshot(
    val mediaEnabled: Boolean = false,
    val pendingUploadCount: Int = 0,
    val pendingDownloadThumbCount: Int = 0,
    val pendingDownloadFullCount: Int = 0,
    val erroredCount: Int = 0,
    val lastErrorAr: String? = null,
    val driveBytesEstimate: Long = 0L,
    val showSizeWarning: Boolean = false,
    val lastSyncAt: Long = 0L
)

/**
 * منسّق مزامنة الوسائط المشفّرة مع Google Drive (`appDataFolder`) — منفصل عن مزامنة الأحداث:
 * - كل ملف يُخزَّن مشفراً بـ [MediaBlobCrypto] بالاسم `media_<hash>` أو `thumb_<hash>` (`application/octet-stream`).
 * - إزالة التكرار بالمحتوى (content-addressed dedupe): نفس البصمة تُرفع مرة واحدة فقط.
 * - مطابقة دورية بين `media_local_state` (`uploadedFull`/`uploadedThumb`) والملفات الفعلية على Drive لإعادة رفع أي ملف حي مفقود عن بُعد.
 * - تنزيل كسول للمصغّرات، وتنزيل الصور الكاملة عند الطلب أو تلقائياً حسب `prefs.autoDownloadFullImages`.
 * - التحقق من SHA-256 بعد فك التشفير قبل الحفظ الذري على القرص.
 * - تنظيف الأيتام بعد 30 يوماً من حذف آخر مرجع (دون حذف أي ملف غير مسجّل قد يكون قيد الرفع من جهاز آخر).
 */
class MediaSyncCoordinator(
    private val db: AppDatabase,
    private val storage: MediaStorage,
    private val prefs: MediaPrefs,
    private val transport: DriveSyncTransport,
    private val keyStore: SyncKeyStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxRetryAttempts: Int = 3,
    private val retryBaseDelayMs: Long = 150L,
    private val logStore: SyncLogStore? = null
) {
    private val mutex = Mutex()

    suspend fun getStatusSnapshot(): MediaSyncStatusSnapshot = withContext(Dispatchers.IO) {
        val enabled = db.storeSettingsDao().getSettings()?.mediaEnabled == true
        val liveAssets = db.mediaDao().getAllLiveAssetsSync()
        val statesByHash = db.mediaDao().getAllLocalStates().associateBy { it.hash }

        val liveThumbHashes = liveAssets.map { it.thumbHash }.filter { MediaStorage.isValidHash(it) }.toSet()
        val liveFullHashes = liveAssets.map { it.contentHash }.filter { MediaStorage.isValidHash(it) }.toSet()

        val pendingUploads = statesByHash.values.count {
            (it.hasThumb && !it.uploadedThumb && it.hash in liveThumbHashes) ||
                (it.hasFull && !it.uploadedFull && it.hash in liveFullHashes)
        }
        val missingThumbs = liveThumbHashes.count { h -> !storage.hasThumb(h) }
        val missingFulls = liveFullHashes.count { h -> !storage.hasFull(h) }
        val errored = statesByHash.values.filter { !it.error.isNullOrBlank() }
        val driveEstimate = prefs.driveMediaBytesEstimate

        MediaSyncStatusSnapshot(
            mediaEnabled = enabled,
            pendingUploadCount = pendingUploads,
            pendingDownloadThumbCount = missingThumbs,
            pendingDownloadFullCount = missingFulls,
            erroredCount = errored.size,
            lastErrorAr = errored.maxByOrNull { it.lastAttemptAt }?.error,
            driveBytesEstimate = driveEstimate,
            showSizeWarning = driveEstimate >= MediaPrefs.DRIVE_MEDIA_WARNING_BYTES,
            lastSyncAt = prefs.driveMediaLastSyncAt
        )
    }

    suspend fun syncMedia(
        accessToken: String,
        forceDownloadFull: Boolean = false
    ): Result<MediaSyncSummary> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val enabled = db.storeSettingsDao().getSettings()?.mediaEnabled == true
                if (!enabled) {
                    return@runCatching MediaSyncSummary(skippedDisabled = true)
                }

                val keyBytes = keyStore.loadKey()
                    ?: throw IllegalStateException("مفتاح تشفير المزامنة غير متوفر؛ أدخل كلمة مرور المزامنة أولاً")
                val keyVersion = keyStore.getKeyVersion().coerceAtLeast(1)

                try {
                    syncMediaLocked(
                        accessToken = accessToken,
                        keyBytes = keyBytes,
                        keyVersion = keyVersion,
                        forceDownloadFull = forceDownloadFull
                    )
                } finally {
                    keyBytes.fill(0)
                }
            }
        }
    }

    private suspend fun syncMediaLocked(
        accessToken: String,
        keyBytes: ByteArray,
        keyVersion: Int,
        forceDownloadFull: Boolean
    ): MediaSyncSummary {
        var reconciledMissingCount = 0
        var uploadedThumbs = 0
        var uploadedFulls = 0
        var dedupedUploads = 0
        var downloadedThumbs = 0
        var downloadedFulls = 0
        var deletedOrphans = 0
        var failedCount = 0
        var lastErrorAr: String? = null

        val remoteMediaFiles = listAllWithPrefix(accessToken, DriveProtocolCodec.MEDIA_FILE_PREFIX)
            .associateBy { it.name }.toMutableMap()
        val remoteThumbFiles = listAllWithPrefix(accessToken, DriveProtocolCodec.THUMB_FILE_PREFIX)
            .associateBy { it.name }.toMutableMap()

        val liveAssets = db.mediaDao().getAllLiveAssetsSync()
        val liveFullHashes = liveAssets.map { it.contentHash }.filter { MediaStorage.isValidHash(it) }.toSet()
        val liveThumbHashes = liveAssets.map { it.thumbHash }.filter { MediaStorage.isValidHash(it) }.toSet()

        // 0. Reconcile media_local_state upload flags against what actually exists on Drive.
        //    If a live asset (deleted = false) has a local file whose remote blob/thumb is missing
        //    (e.g., cleaned up earlier by orphan retention after another device deleted its copy),
        //    reset its uploaded flag once so steps 1 & 2 re-upload it idempotently with backoff.
        val reconciledThumbHashes = mutableSetOf<String>()
        val reconciledFullHashes = mutableSetOf<String>()
        val existingStates = db.mediaDao().getAllLocalStates().associateBy { it.hash }.toMutableMap()
        val reconcileNow = clock()

        for (hash in liveThumbHashes) {
            val remoteName = DriveProtocolCodec.thumbFileName(hash)
            if (remoteThumbFiles.containsKey(remoteName)) continue
            val localFile = storage.thumbFile(hash)
            if (!localFile.exists() || localFile.length() <= 0L) continue
            val state = existingStates[hash]
            if (state == null) {
                val created = MediaLocalStateEntity(
                    hash = hash,
                    hasThumb = true,
                    uploadedThumb = false,
                    lastAccess = reconcileNow
                )
                db.mediaDao().upsertLocalState(created)
                existingStates[hash] = created
                reconciledThumbHashes.add(hash)
                reconciledMissingCount++
                logStore?.append(
                    SyncTableRegistry.TABLE_MEDIA_ASSETS,
                    "reconcile_thumb",
                    "إعادة جدولة رفع مصغّرة حية مفقودة على Drive (${hash.take(8)})"
                )
            } else if (state.uploadedThumb || !state.hasThumb) {
                val wasUploaded = state.uploadedThumb
                if (wasUploaded) {
                    db.mediaDao().markUploadedThumb(hash, false)
                }
                if (!state.hasThumb) {
                    db.mediaDao().updateHasThumb(hash, true, reconcileNow)
                }
                existingStates[hash] = state.copy(hasThumb = true, uploadedThumb = false, lastAccess = reconcileNow)
                if (wasUploaded) {
                    reconciledThumbHashes.add(hash)
                    reconciledMissingCount++
                    logStore?.append(
                        SyncTableRegistry.TABLE_MEDIA_ASSETS,
                        "reconcile_thumb",
                        "إعادة ضبط علم الرفع وإعادة رفع مصغّرة مفقودة على Drive (${hash.take(8)})"
                    )
                }
            }
        }

        for (hash in liveFullHashes) {
            val remoteName = DriveProtocolCodec.mediaFileName(hash)
            if (remoteMediaFiles.containsKey(remoteName)) continue
            val localFile = storage.fullFile(hash)
            if (!localFile.exists() || localFile.length() <= 0L) continue
            val state = existingStates[hash]
            if (state == null) {
                val created = MediaLocalStateEntity(
                    hash = hash,
                    hasFull = true,
                    uploadedFull = false,
                    sizeBytes = localFile.length(),
                    lastAccess = reconcileNow
                )
                db.mediaDao().upsertLocalState(created)
                existingStates[hash] = created
                reconciledFullHashes.add(hash)
                reconciledMissingCount++
                logStore?.append(
                    SyncTableRegistry.TABLE_MEDIA_ASSETS,
                    "reconcile_full",
                    "إعادة جدولة رفع ملف وسائط حي مفقود على Drive (${hash.take(8)})"
                )
            } else if (state.uploadedFull || !state.hasFull) {
                val wasUploaded = state.uploadedFull
                if (wasUploaded) {
                    db.mediaDao().markUploadedFull(hash, false)
                }
                if (!state.hasFull) {
                    db.mediaDao().updateHasFull(hash, true, localFile.length(), reconcileNow)
                }
                existingStates[hash] = state.copy(
                    hasFull = true,
                    uploadedFull = false,
                    sizeBytes = if (state.sizeBytes > 0L) state.sizeBytes else localFile.length(),
                    lastAccess = reconcileNow
                )
                if (wasUploaded) {
                    reconciledFullHashes.add(hash)
                    reconciledMissingCount++
                    logStore?.append(
                        SyncTableRegistry.TABLE_MEDIA_ASSETS,
                        "reconcile_full",
                        "إعادة ضبط علم الرفع وإعادة رفع ملف وسائط مفقود على Drive (${hash.take(8)})"
                    )
                }
            }
        }

        // 1. Upload pending thumbs first (small, fast UI availability on peers)
        val pendingThumbs = db.mediaDao().getPendingUploadThumbStates()
            .filter { it.hash in liveThumbHashes }
        for (state in pendingThumbs) {
            val remoteName = DriveProtocolCodec.thumbFileName(state.hash)
            if (remoteThumbFiles.containsKey(remoteName)) {
                db.mediaDao().markUploadedThumb(state.hash, true)
                dedupedUploads++
                continue
            }
            val file = storage.thumbFile(state.hash)
            if (!file.exists()) {
                db.mediaDao().updateHasThumb(state.hash, false, clock())
                continue
            }
            try {
                val plain = file.readBytes()
                val actualHash = MediaStorage.sha256Hex(plain)
                if (!actualHash.equals(state.hash, ignoreCase = true)) {
                    throw CorruptEnvelopeException("بصمة المصغّرة المحلية لا تطابق اسمها")
                }
                val enc = MediaBlobCrypto.encryptBlob(
                    keyBytes = keyBytes,
                    keyVersion = keyVersion,
                    kind = MediaBlobCrypto.KIND_THUMB,
                    contentHash = state.hash,
                    plaintext = plain
                )
                val uploaded = retryWithBackoff {
                    transport.uploadFile(
                        accessToken = accessToken,
                        name = remoteName,
                        mimeType = DriveProtocolCodec.MIME_MSYNC,
                        bytes = enc,
                        appProperties = mapOf("kind" to "thumb", "hash" to state.hash, "kv" to keyVersion.toString())
                    )
                }
                remoteThumbFiles[remoteName] = uploaded
                db.mediaDao().markUploadedThumb(state.hash, true)
                uploadedThumbs++
                if (state.hash in reconciledThumbHashes) {
                    logStore?.append(
                        SyncTableRegistry.TABLE_MEDIA_ASSETS,
                        "reupload_thumb_ok",
                        "نجح إعادة رفع المصغّرة المفقودة (${state.hash.take(8)})"
                    )
                }
            } catch (e: Exception) {
                val msg = formatErrorAr("رفع مصغّرة", e)
                db.mediaDao().markError(state.hash, msg, clock())
                failedCount++
                lastErrorAr = msg
                if (state.hash in reconciledThumbHashes) {
                    logStore?.append(
                        SyncTableRegistry.TABLE_MEDIA_ASSETS,
                        "reupload_thumb_failed",
                        "فشل إعادة رفع المصغّرة (${state.hash.take(8)}): $msg"
                    )
                }
            }
        }

        // 2. Upload pending full images/PDFs
        val pendingFulls = db.mediaDao().getPendingUploadFullStates()
            .filter { it.hash in liveFullHashes }
        for (state in pendingFulls) {
            val remoteName = DriveProtocolCodec.mediaFileName(state.hash)
            if (remoteMediaFiles.containsKey(remoteName)) {
                db.mediaDao().markUploadedFull(state.hash, true)
                dedupedUploads++
                continue
            }
            val file = storage.fullFile(state.hash)
            if (!file.exists()) {
                db.mediaDao().updateHasFull(state.hash, false, 0L, clock())
                continue
            }
            try {
                val plain = file.readBytes()
                val actualHash = MediaStorage.sha256Hex(plain)
                if (!actualHash.equals(state.hash, ignoreCase = true)) {
                    throw CorruptEnvelopeException("بصمة الملف المحلي لا تطابق اسمه")
                }
                val enc = MediaBlobCrypto.encryptBlob(
                    keyBytes = keyBytes,
                    keyVersion = keyVersion,
                    kind = MediaBlobCrypto.KIND_FULL,
                    contentHash = state.hash,
                    plaintext = plain
                )
                val uploaded = retryWithBackoff {
                    transport.uploadFile(
                        accessToken = accessToken,
                        name = remoteName,
                        mimeType = DriveProtocolCodec.MIME_MSYNC,
                        bytes = enc,
                        appProperties = mapOf("kind" to "media", "hash" to state.hash, "kv" to keyVersion.toString())
                    )
                }
                remoteMediaFiles[remoteName] = uploaded
                db.mediaDao().markUploadedFull(state.hash, true)
                uploadedFulls++
                if (state.hash in reconciledFullHashes) {
                    logStore?.append(
                        SyncTableRegistry.TABLE_MEDIA_ASSETS,
                        "reupload_full_ok",
                        "نجح إعادة رفع ملف الوسائط المفقود (${state.hash.take(8)})"
                    )
                }
            } catch (e: Exception) {
                val msg = formatErrorAr("رفع وسائط", e)
                db.mediaDao().markError(state.hash, msg, clock())
                failedCount++
                lastErrorAr = msg
                if (state.hash in reconciledFullHashes) {
                    logStore?.append(
                        SyncTableRegistry.TABLE_MEDIA_ASSETS,
                        "reupload_full_failed",
                        "فشل إعادة رفع ملف الوسائط (${state.hash.take(8)}): $msg"
                    )
                }
            }
        }

        // 3. Download missing thumbs for live assets
        for (hash in liveThumbHashes) {
            if (storage.hasThumb(hash)) {
                ensureLocalStateExists(hash, isThumb = true, sizeBytes = 0L, uploaded = remoteThumbFiles.containsKey(DriveProtocolCodec.thumbFileName(hash)))
                continue
            }
            val remote = remoteThumbFiles[DriveProtocolCodec.thumbFileName(hash)] ?: continue
            try {
                val encBytes = retryWithBackoff { transport.downloadFile(accessToken, remote.id) }
                val decrypted = MediaBlobCrypto.decryptBlob(
                    keyBytes = keyBytes,
                    ciphertext = encBytes,
                    expectedKeyVersion = null,
                    expectedHash = hash
                )
                storage.writeThumbBytes(hash, decrypted.bytes)
                upsertLocalAfterDownload(hash, isThumb = true, sizeBytes = decrypted.bytes.size.toLong())
                downloadedThumbs++
            } catch (e: Exception) {
                val msg = formatErrorAr("تنزيل مصغّرة", e)
                ensureLocalStateError(hash, msg)
                failedCount++
                lastErrorAr = msg
            }
        }

        // 4. Download missing full files (only when auto-download enabled or explicitly forced)
        if (forceDownloadFull || prefs.autoDownloadFullImages) {
            for (hash in liveFullHashes) {
                if (storage.hasFull(hash)) continue
                val remote = remoteMediaFiles[DriveProtocolCodec.mediaFileName(hash)] ?: continue
                try {
                    val encBytes = retryWithBackoff { transport.downloadFile(accessToken, remote.id) }
                    val decrypted = MediaBlobCrypto.decryptBlob(
                        keyBytes = keyBytes,
                        ciphertext = encBytes,
                        expectedKeyVersion = null,
                        expectedHash = hash
                    )
                    storage.writeFullStreamVerified(hash, ByteArrayInputStream(decrypted.bytes), MediaBlobCrypto.MAX_DECRYPT_BLOB_BYTES)
                    upsertLocalAfterDownload(hash, isThumb = false, sizeBytes = decrypted.bytes.size.toLong())
                    downloadedFulls++
                } catch (e: Exception) {
                    val msg = formatErrorAr("تنزيل وسائط", e)
                    ensureLocalStateError(hash, msg)
                    failedCount++
                    lastErrorAr = msg
                }
            }
        }

        // 5. Cleanup orphaned deleted blobs older than 30 days
        val cutoff = clock() - MediaPrefs.ORPHAN_TOMBSTONE_RETENTION_MS
        val deletedCandidates = (db.mediaDao().getDeletedContentHashes() + db.mediaDao().getDeletedThumbHashes())
            .filter { MediaStorage.isValidHash(it) }
            .distinct()
        for (hash in deletedCandidates) {
            if (db.mediaDao().countLiveReferencesToHash(hash) > 0) continue
            val latestDelAt = db.mediaDao().getLatestDeletedAtForHash(hash) ?: continue
            if (latestDelAt > cutoff) continue

            val mediaName = DriveProtocolCodec.mediaFileName(hash)
            val thumbName = DriveProtocolCodec.thumbFileName(hash)
            var cleanedAny = false
            remoteMediaFiles[mediaName]?.let { remote ->
                runCatching {
                    transport.deleteFile(accessToken, remote.id)
                    remoteMediaFiles.remove(mediaName)
                    cleanedAny = true
                }.onFailure { e ->
                    if (e is DriveApiException && e.httpCode == 404) {
                        remoteMediaFiles.remove(mediaName)
                        cleanedAny = true
                    }
                }
            }
            remoteThumbFiles[thumbName]?.let { remote ->
                runCatching {
                    transport.deleteFile(accessToken, remote.id)
                    remoteThumbFiles.remove(thumbName)
                    cleanedAny = true
                }.onFailure { e ->
                    if (e is DriveApiException && e.httpCode == 404) {
                        remoteThumbFiles.remove(thumbName)
                        cleanedAny = true
                    }
                }
            }
            if (storage.deleteFull(hash)) cleanedAny = true
            if (storage.deleteThumb(hash)) cleanedAny = true
            db.mediaDao().deleteLocalState(hash)
            if (cleanedAny) deletedOrphans++
        }

        val totalEstimate = remoteMediaFiles.values.sumOf { it.size.coerceAtLeast(0L) } +
            remoteThumbFiles.values.sumOf { it.size.coerceAtLeast(0L) }
        prefs.driveMediaBytesEstimate = totalEstimate
        prefs.driveMediaLastSyncAt = clock()

        return MediaSyncSummary(
            reconciledMissingCount = reconciledMissingCount,
            uploadedThumbs = uploadedThumbs,
            uploadedFulls = uploadedFulls,
            dedupedUploads = dedupedUploads,
            downloadedThumbs = downloadedThumbs,
            downloadedFulls = downloadedFulls,
            deletedOrphans = deletedOrphans,
            failedCount = failedCount,
            driveBytesEstimate = totalEstimate,
            lastErrorAr = lastErrorAr
        )
    }

    /**
     * تنزيل ملف كامل عند الطلب (مثلاً عند فتح صورة كاملة أو مستند PDF غير مخزّن محلياً).
     */
    suspend fun downloadFullOnDemand(
        accessToken: String,
        contentHash: String
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (!MediaStorage.isValidHash(contentHash)) {
                throw IllegalArgumentException("بصمة الملف غير صالحة")
            }
            val existing = storage.fullFile(contentHash)
            if (existing.exists() && existing.length() > 0L) {
                db.mediaDao().touchLastAccess(contentHash, clock())
                return@runCatching existing
            }
            val keyBytes = keyStore.loadKey()
                ?: throw IllegalStateException("مفتاح تشفير المزامنة غير متوفر")
            try {
                val remoteName = DriveProtocolCodec.mediaFileName(contentHash)
                val files = listAllWithPrefix(accessToken, remoteName)
                val remote = files.firstOrNull { it.name == remoteName }
                    ?: throw IOException("الملف غير موجود على Google Drive بعد")
                val encBytes = retryWithBackoff { transport.downloadFile(accessToken, remote.id) }
                val decrypted = MediaBlobCrypto.decryptBlob(
                    keyBytes = keyBytes,
                    ciphertext = encBytes,
                    expectedHash = contentHash
                )
                storage.writeFullStreamVerified(contentHash, ByteArrayInputStream(decrypted.bytes), MediaBlobCrypto.MAX_DECRYPT_BLOB_BYTES)
                upsertLocalAfterDownload(contentHash, isThumb = false, sizeBytes = decrypted.bytes.size.toLong())
                storage.fullFile(contentHash)
            } finally {
                keyBytes.fill(0)
            }
        }
    }

    private suspend fun ensureLocalStateExists(
        hash: String,
        isThumb: Boolean,
        sizeBytes: Long,
        uploaded: Boolean
    ) {
        val now = clock()
        val existing = db.mediaDao().getLocalState(hash)
        if (existing == null) {
            db.mediaDao().upsertLocalState(
                MediaLocalStateEntity(
                    hash = hash,
                    hasFull = !isThumb,
                    hasThumb = isThumb,
                    uploadedFull = if (!isThumb) uploaded else false,
                    uploadedThumb = if (isThumb) uploaded else false,
                    sizeBytes = sizeBytes,
                    lastAccess = now
                )
            )
        } else if (isThumb && (!existing.hasThumb || (uploaded && !existing.uploadedThumb))) {
            db.mediaDao().upsertLocalState(
                existing.copy(
                    hasThumb = true,
                    uploadedThumb = existing.uploadedThumb || uploaded,
                    lastAccess = now
                )
            )
        }
    }

    private suspend fun upsertLocalAfterDownload(hash: String, isThumb: Boolean, sizeBytes: Long) {
        val now = clock()
        val existing = db.mediaDao().getLocalState(hash)
        if (existing == null) {
            db.mediaDao().upsertLocalState(
                MediaLocalStateEntity(
                    hash = hash,
                    hasFull = !isThumb,
                    hasThumb = isThumb,
                    uploadedFull = !isThumb,
                    uploadedThumb = isThumb,
                    sizeBytes = if (!isThumb) sizeBytes else 0L,
                    lastAccess = now,
                    error = null,
                    retryCount = 0
                )
            )
        } else {
            db.mediaDao().upsertLocalState(
                existing.copy(
                    hasFull = existing.hasFull || !isThumb,
                    hasThumb = existing.hasThumb || isThumb,
                    uploadedFull = existing.uploadedFull || !isThumb,
                    uploadedThumb = existing.uploadedThumb || isThumb,
                    sizeBytes = if (!isThumb) sizeBytes else existing.sizeBytes,
                    lastAccess = now,
                    error = null,
                    retryCount = 0
                )
            )
        }
    }

    private suspend fun ensureLocalStateError(hash: String, errorMsg: String) {
        val now = clock()
        val existing = db.mediaDao().getLocalState(hash)
        if (existing == null) {
            db.mediaDao().upsertLocalState(
                MediaLocalStateEntity(
                    hash = hash,
                    error = errorMsg,
                    retryCount = 1,
                    lastAttemptAt = now
                )
            )
        } else {
            db.mediaDao().markError(hash, errorMsg, now)
        }
    }

    private suspend fun listAllWithPrefix(accessToken: String, prefix: String): List<DriveSyncFile> {
        val out = ArrayList<DriveSyncFile>()
        var pageToken: String? = null
        do {
            val page = retryWithBackoff {
                transport.listFiles(accessToken, namePrefix = prefix, pageToken = pageToken)
            }
            out.addAll(page.files.filter { it.name.startsWith(prefix) })
            pageToken = page.nextPageToken
        } while (!pageToken.isNullOrBlank())
        return out
    }

    private suspend fun <T> retryWithBackoff(block: suspend () -> T): T {
        var attempt = 0
        var lastError: Throwable? = null
        while (attempt < maxRetryAttempts) {
            try {
                return block()
            } catch (e: DriveApiException) {
                lastError = e
                if (!e.isRetryable || attempt == maxRetryAttempts - 1) throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt == maxRetryAttempts - 1) throw e
            }
            delay(retryBaseDelayMs * (1L shl attempt))
            attempt++
        }
        throw (lastError ?: IOException("فشل الاتصال بـ Google Drive"))
    }

    private fun formatErrorAr(opLabel: String, error: Throwable): String {
        val detail = when (error) {
            is WrongKeyVersionException -> "اختلاف نسخة مفتاح التشفير"
            is DecryptionFailedException -> "تعذر فك التشفير (تحقق من كلمة مرور المزامنة)"
            is CorruptEnvelopeException -> "ملف تالف أو بصمة غير مطابقة"
            is DriveApiException -> "خطأ Drive (${error.httpCode})"
            else -> error.message?.take(80) ?: "خطأ غير متوقع"
        }
        return "$opLabel: $detail"
    }
}
