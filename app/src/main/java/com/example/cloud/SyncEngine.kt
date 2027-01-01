package com.example.cloud

import android.util.Base64
import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.SyncConflictEntity
import com.example.data.model.SyncStateEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.util.UnitPolicy
import com.example.util.round2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class SyncProgress(
    val currentTableName: String = "",
    val currentTableLabelAr: String = "",
    val completedSteps: Int = 0,
    val totalSteps: Int = 1,
    val phaseLabelAr: String = ""
)

data class SyncCycleReport(
    val pushedRecords: Int = 0,
    val pulledRecords: Int = 0,
    val segmentsUploaded: Int = 0,
    val segmentsDownloaded: Int = 0,
    val corruptFilesSkipped: Int = 0,
    val failedLinesCount: Int = 0,
    val corruptSegmentWarningAr: String? = null,
    val missingSegmentWarningAr: String? = null,
    val snapshotCreated: Boolean = false,
    val segmentsGarbageCollected: Int = 0,
    val clockSkewWarningAr: String? = null,
    val currentUserInvalidated: Boolean = false,
    val deviceIndexAssigned: Int? = null,
    val storeMeta: CloudStoreMeta? = null,
    val safetyBackupPath: String? = null,
    val paritySummaryUploaded: Boolean = false,
    val segmentCollisionRecovered: Boolean = false,
    val snapshotRequestFulfilled: Boolean = false,
    val deviceHealthAlerts: List<DeviceHealthAlert> = emptyList()
)

sealed class ConnectToStoreResult {
    data class Connected(
        val report: SyncCycleReport,
        val safetyBackupPath: String? = null
    ) : ConnectToStoreResult()

    data class NeedsInitialChoice(
        val conflict: InitialSyncConflict
    ) : ConnectToStoreResult()

    data object Cancelled : ConnectToStoreResult()
}

data class LegacyResetOutcome(
    val storeMeta: CloudStoreMeta,
    val safetyBackupPath: String?
)

/**
 * محرك المزامنة المتساوي بين أجهزة المالك عبر Google Drive (`appDataFolder`) بتشفير طرف-لطرف (AES-256-GCM + PBKDF2 310k).
 *
 * المبادئ المعمارية:
 * - جميع الأجهزة متساوية تماماً (Peer-to-Peer): لا جهاز أساسي ولا ثانوي ولا طلبات انضمام ولا موافقات.
 * - كل جهاز يكتب ملفاته الخاصة (`log_<deviceId>_<seq>.msync` و `device_<deviceId>.json`) -> لا تعارض كتابة.
 * - تخصيص `deviceIndex` (0..35) تلقائي وحتمي مع كشف التصادم وإعادة تعيين الجهاز الأحدث بترتيب `(registeredAt, deviceId)`.
 * - بعد كل سحب، يُعيد [LedgerRecomputer] حساب الأرصدة والمخزون والحقول المشتقة للفواتير في معاملة Room واحدة.
 */
class SyncEngine(
    val db: AppDatabase,
    private val transport: DriveSyncTransport,
    private val keyStore: SyncKeyStore,
    private val deviceIdProvider: () -> String,
    private val deviceNameProvider: () -> String = { "جهاز متجري" },
    private val appVersionProvider: () -> String = { com.example.BuildConfig.VERSION_NAME },
    private val appVersionCodeProvider: () -> Int = { com.example.BuildConfig.VERSION_CODE },
    private val dbVersionProvider: () -> Int = { AppDatabase.CURRENT_DB_VERSION },
    private val maxSupportedProtocolVersion: Int = CloudStoreMeta.CURRENT_PROTOCOL_VERSION,
    private val deviceIndexProvider: () -> Int = { 0 },
    private val onDeviceIndexAssigned: (Int) -> Unit = {},
    private val registeredAtProvider: () -> Long = { 0L },
    private val onRegisteredAtAssigned: (Long) -> Unit = {},
    private val logStore: SyncLogStore? = null,
    private val currentUserIdProvider: () -> String? = { null },
    private val onCurrentUserInvalidated: (suspend () -> Unit)? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val retryBaseDelayMs: Long = DEFAULT_RETRY_BASE_DELAY_MS,
    private val snapshotIntervalSegments: Int = DEFAULT_SNAPSHOT_INTERVAL_SEGMENTS,
    private val defaultSafetyBackupCreator: (suspend (reasonTag: String) -> String?)? = null,
    private val gapRetryThreshold: Int = DEFAULT_GAP_RETRY_THRESHOLD,
    private val staleDeviceSyncThresholdMs: Long = DEFAULT_STALE_DEVICE_SYNC_THRESHOLD_MS,
    private val longPendingOutboxThresholdMs: Long = DEFAULT_LONG_PENDING_OUTBOX_THRESHOLD_MS,
    private val maxManifestAgeMs: Long = MissingRecordMergeHelper.DEFAULT_MAX_MANIFEST_AGE_MS
) {
    val applier = SyncLocalApplier(
        db = db,
        currentUserIdProvider = currentUserIdProvider,
        syncLogStore = logStore
    )
    val recomputer = LedgerRecomputer(db = db)

    private val syncMutex = Mutex()
    private val pausedForRestore = AtomicBoolean(false)
    private val hlc by lazy { HybridLogicalClock(deviceIdProvider(), clock) }

    @androidx.annotation.VisibleForTesting
    internal var beforeRecomputeInPullHookForTesting: (suspend (remoteDeviceId: String, seq: Long) -> Unit)? = null

    val isApplyingRemote: Boolean
        get() = applier.isApplyingRemote

    fun pauseForRestore() {
        pausedForRestore.set(true)
    }

    fun resumeAfterRestore() {
        pausedForRestore.set(false)
    }

    fun isPausedForRestore(): Boolean = pausedForRestore.get()

    private fun requireNotPausedForRestore() {
        if (pausedForRestore.get()) throw IllegalStateException("SYNC_PAUSED_FOR_RESTORE")
    }

    private fun findUnsupportedRemoteProtocolVersion(
        meta: CloudStoreMeta,
        remoteStates: List<RemoteDeviceState> = emptyList()
    ): Int? {
        val maxRemote = maxOf(
            meta.protocolVersion,
            meta.devices.maxOfOrNull { it.protocolVersion } ?: 0,
            remoteStates.maxOfOrNull { it.protocolVersion } ?: 0
        )
        return if (maxRemote > maxSupportedProtocolVersion) maxRemote else null
    }

    private fun isLegacyForThisEngine(meta: CloudStoreMeta): Boolean =
        meta.protocolVersion < minOf(CloudStoreMeta.MIN_SUPPORTED_PROTOCOL_VERSION, maxSupportedProtocolVersion)

    private fun needsInPlaceProtocolUpgrade(meta: CloudStoreMeta): Boolean =
        meta.protocolVersion in CloudStoreMeta.MIN_SUPPORTED_PROTOCOL_VERSION until maxSupportedProtocolVersion

    private fun requireSupportedProtocol(
        meta: CloudStoreMeta,
        remoteStates: List<RemoteDeviceState> = emptyList()
    ) {
        val unsupported = findUnsupportedRemoteProtocolVersion(meta, remoteStates)
        if (unsupported != null) {
            throw UnsupportedProtocolVersionException(
                remoteProtocolVersion = unsupported,
                supportedProtocolVersion = maxSupportedProtocolVersion
            )
        }
    }

    // =========================================================================
    // 1. Inspect Remote Store on Google Drive
    // =========================================================================

    suspend fun inspectRemoteStore(accessToken: String): Result<RemoteStoreInspection> = withContext(Dispatchers.IO) {
        runCatching {
            val file = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                ?: return@runCatching RemoteStoreInspection.NoStore
            val bytes = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
            val meta = DriveProtocolCodec.decodeStoreMeta(bytes)
            val unsupported = findUnsupportedRemoteProtocolVersion(meta)
            when {
                unsupported != null -> RemoteStoreInspection.NewerProtocolStore(
                    meta = meta,
                    remoteProtocolVersion = unsupported,
                    supportedProtocolVersion = maxSupportedProtocolVersion
                )
                isLegacyForThisEngine(meta) -> RemoteStoreInspection.LegacyStore(meta)
                else -> RemoteStoreInspection.ActiveStore(meta)
            }
        }
    }

    suspend fun fetchStoreMeta(accessToken: String): Result<CloudStoreMeta?> = withContext(Dispatchers.IO) {
        runCatching {
            val file = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                ?: return@runCatching null
            val bytes = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
            DriveProtocolCodec.decodeStoreMeta(bytes)
        }
    }

    // =========================================================================
    // 2. First Device Setup (إنشاء المتجر لأول مرة + كلمة مرور المزامنة + رفع تلقائي)
    // =========================================================================

    suspend fun createNewStore(
        accessToken: String,
        storeId: String,
        storeName: String,
        syncPassword: String,
        actor: UserEntity? = null,
        onProgress: ((SyncProgress) -> Unit)? = null
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                createNewStoreLocked(accessToken, storeId, storeName, syncPassword, actor, onProgress)
            }
        }
    }

    private suspend fun createNewStoreLocked(
        accessToken: String,
        storeId: String,
        storeName: String,
        syncPassword: String,
        actor: UserEntity? = null,
        onProgress: ((SyncProgress) -> Unit)? = null
    ): CloudStoreMeta {
        requireNotPausedForRestore()
        val validPass = SyncCrypto.validateSyncPassword(syncPassword).getOrThrow()

        val existingMetaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
        if (existingMetaFile != null) {
            val existingMeta = DriveProtocolCodec.decodeStoreMeta(
                retryWithBackoff { transport.downloadFile(accessToken, existingMetaFile.id) }
            )
            requireSupportedProtocol(existingMeta)
            if (isLegacyForThisEngine(existingMeta)) {
                throw IllegalStateException("LEGACY_PROTOCOL_STORE")
            }
            throw IllegalStateException("STORE_ALREADY_EXISTS")
        }

        onProgress?.invoke(SyncProgress(phaseLabelAr = "تجهيز الأرصدة الافتتاحية...", completedSteps = 1, totalSteps = 5))
        recomputer.ensureOpeningMovementsForPrimary(actor)

        onProgress?.invoke(SyncProgress(phaseLabelAr = "تجهيز مفتاح التشفير (PBKDF2)...", completedSteps = 2, totalSteps = 5))
        val salt = SyncCrypto.generateSalt()
        val keyBytes = SyncCrypto.deriveKey(validPass, salt)
        val verifier = SyncCrypto.createVerifier(keyBytes)
        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        keyStore.saveKey(keyBytes, keyVersion = 1)

        val myDeviceId = deviceIdProvider()
        val myDeviceName = deviceNameProvider()
        val now = clock()
        onDeviceIndexAssigned(0)
        onRegisteredAtAssigned(now)
        db.syncDao().setDeviceId(myDeviceId)

        val snapHlc = hlc.tick().encode()
        db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, snapHlc))

        onProgress?.invoke(SyncProgress(phaseLabelAr = "تشفير ورفع بيانات المتجر...", completedSteps = 3, totalSteps = 5))
        val snapshotLines = applier.exportFullSnapshotLines(myDeviceId, snapHlc)
        val snapshotPlain = snapshotLines.joinToString("\n") { it.toJsonLine() }.toByteArray(Charsets.UTF_8)
        val snapshotEnc = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = snapshotPlain,
            keyVersion = 1,
            deviceId = myDeviceId,
            seq = 0L,
            payloadType = "SNAPSHOT"
        )
        val snapshotFile = retryWithBackoff {
            transport.uploadFile(
                accessToken = accessToken,
                name = DriveProtocolCodec.snapshotFileName(now),
                mimeType = DriveProtocolCodec.MIME_MSYNC,
                bytes = snapshotEnc
            )
        }

        onProgress?.invoke(SyncProgress(phaseLabelAr = "حفظ تعريف المزامنة على Google Drive...", completedSteps = 4, totalSteps = 5))
        val firstDevice = CloudDevice(
            deviceId = myDeviceId,
            name = myDeviceName,
            deviceIndex = 0,
            appVersion = appVersionProvider(),
            appVersionCode = appVersionCodeProvider(),
            dbVersion = dbVersionProvider(),
            protocolVersion = maxSupportedProtocolVersion,
            registeredAt = now,
            lastSeenAt = now
        )
        val meta = CloudStoreMeta(
            storeId = storeId,
            name = storeName.ifBlank { "متجري" },
            createdAt = now,
            protocolVersion = maxSupportedProtocolVersion,
            schemaVersion = CloudStoreMeta.CURRENT_SYNC_SCHEMA_VERSION,
            bootstrapCompleted = true,
            devices = listOf(firstDevice),
            encryptionSaltB64 = saltB64,
            encryptionVerifierB64 = verifier,
            keyVersion = 1,
            latestSnapshotFileId = snapshotFile.id,
            latestSnapshotTime = now,
            latestSnapshotHlc = snapHlc,
            snapshotSeqByDevice = mapOf(myDeviceId to 0L)
        )
        retryWithBackoff {
            transport.uploadFile(
                accessToken = accessToken,
                name = DriveProtocolCodec.STORE_META_FILE_NAME,
                mimeType = DriveProtocolCodec.MIME_JSON,
                bytes = DriveProtocolCodec.encodeStoreMeta(meta)
            )
        }

        val devState = RemoteDeviceState(
            deviceId = myDeviceId,
            deviceName = myDeviceName,
            deviceIndex = 0,
            appVersion = appVersionProvider(),
            appVersionCode = appVersionCodeProvider(),
            dbVersion = dbVersionProvider(),
            protocolVersion = maxSupportedProtocolVersion,
            registeredAt = now,
            lastAppliedSeqByDevice = emptyMap(),
            lastUploadedSeq = 0L,
            lastSeenAt = now,
            keyVersion = 1,
            pendingOutboxCount = 0,
            reconnectBaseSeq = 0L,
            paritySummary = null
        )
        uploadDeviceState(accessToken, keyBytes, 1, devState, existingFileId = null)

        db.syncDao().deleteAllOutbox()
        db.syncDao().deleteStateKey(SyncStateEntity.KEY_PENDING_UPLOAD_SEGMENT)
        db.syncDao().deleteStateKey(SyncStateEntity.KEY_LAST_PARITY_HASH)
        db.syncDao().deleteStateByPrefix(KEY_SNAPSHOT_REQ_PREFIX)
        db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        db.syncDao().putStateLong(SyncStateEntity.KEY_LAST_RECONNECT_BASE_SEQ, 0L)
        db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L)
        uploadParitySummaryIfChanged(accessToken, keyBytes, 1, myDeviceId, computeLocalParitySummary())
        val startToken = retryWithBackoff { transport.getStartPageToken(accessToken) }
        db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_DRIVE_START_PAGE_TOKEN, startToken))

        onProgress?.invoke(SyncProgress(phaseLabelAr = "تم تفعيل المزامنة بنجاح", completedSteps = 5, totalSteps = 5))
        logStore?.append("all", "create_store", "تم إنشاء بيانات المزامنة على Google Drive ورفع ${snapshotLines.size} سجل")
        return meta
    }

    // =========================================================================
    // 3. Peer Connect to Existing Store (انضمام فوري بكلمة مرور المزامنة فقط — بلا موافقات)
    // =========================================================================

    /**
     * ربط جهاز بمتجر موجود على Google Drive:
     * - يتحقق من كلمة مرور المزامنة أولاً (الرفض الفوري بدون لمس قاعدة البيانات المحلية).
     * - جهاز فارغ + سحابة بها بيانات -> سحب صامت تلقائي.
     * - سحابة فارغة + جهاز به بيانات -> رفع صامت تلقائي.
     * - بيانات على الطرفين + `initialChoice == null` -> يرجع [ConnectToStoreResult.NeedsInitialChoice] دون تعديل أي طرف.
     * - قبل أي استبدال عند وجود بيانات على الطرفين -> ينشئ نسخة احتياطية محلية تلقائياً عبر [createSafetyBackup].
     * - عند `InitialSyncChoice.CANCEL` -> لا يغيّر شيئاً إطلاقاً.
     */
    suspend fun connectToExistingStore(
        accessToken: String,
        syncPassword: String,
        initialChoice: InitialSyncChoice? = null,
        createSafetyBackup: (suspend () -> String?)? = null,
        actor: UserEntity? = null,
        onProgress: ((SyncProgress) -> Unit)? = null
    ): Result<ConnectToStoreResult> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireNotPausedForRestore()
                if (initialChoice == InitialSyncChoice.CANCEL) {
                    return@runCatching ConnectToStoreResult.Cancelled
                }

                val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                    ?: throw IllegalStateException("CLOUD_DATA_DELETED")
                var meta = DriveProtocolCodec.decodeStoreMeta(
                    retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) }
                )
                requireSupportedProtocol(meta)
                if (isLegacyForThisEngine(meta)) {
                    throw IllegalStateException("LEGACY_PROTOCOL_STORE")
                }

                onProgress?.invoke(SyncProgress(phaseLabelAr = "التحقق من كلمة مرور المزامنة...", completedSteps = 1, totalSteps = 5))
                val derivedKey = SyncCrypto.verifyPassword(
                    password = syncPassword.trim(),
                    saltB64 = meta.encryptionSaltB64,
                    expectedVerifierB64 = meta.encryptionVerifierB64
                ) ?: throw SecurityException("SYNC_PASSWORD_INVALID")

                onProgress?.invoke(SyncProgress(phaseLabelAr = "قراءة بيانات السحابة...", completedSteps = 2, totalSteps = 5))
                val snapId = meta.latestSnapshotFileId
                val snapshotLines: List<SyncLogLine> = if (!snapId.isNullOrBlank()) {
                    val snapBytes = retryWithBackoff { transport.downloadFile(accessToken, snapId) }
                    val decrypted = SyncCrypto.decryptEnvelope(derivedKey, snapBytes, expectedKeyVersion = meta.keyVersion)
                    val snapFileName = DriveProtocolCodec.snapshotFileName(meta.latestSnapshotTime)
                    val parsedSnap = parseLinesLogged(decrypted.plaintext, snapFileName)
                    if (parsedSnap.failedLineCount > 0) {
                        val msg = recordCorruptSegmentAlert(snapFileName, parsedSnap.failedLineCount)
                        throw IllegalStateException("CORRUPT_SEGMENT: $msg")
                    }
                    parsedSnap.lines
                } else {
                    emptyList()
                }
                val deltaBatch = downloadPostSnapshotSegmentsInMemory(accessToken, meta, derivedKey)
                val restoredSeqByDevice = buildRestoredSeqMap(meta, deltaBatch)

                val (localHasData, localSummary) = applier.inspectLocalBusinessData()
                val (cloudHasData, cloudSummary) = applier.inspectCloudBusinessData(snapshotLines, deltaBatch.segments)

                val effectiveChoice: InitialSyncChoice = when {
                    localHasData && cloudHasData -> {
                        if (initialChoice == null) {
                            return@runCatching ConnectToStoreResult.NeedsInitialChoice(
                                InitialSyncConflict(
                                    storeName = meta.name,
                                    localSummary = localSummary,
                                    cloudSummary = cloudSummary
                                )
                            )
                        }
                        initialChoice
                    }
                    localHasData && !cloudHasData -> InitialSyncChoice.UPLOAD_LOCAL
                    else -> InitialSyncChoice.USE_CLOUD
                }

                val myDeviceId = deviceIdProvider()
                if (effectiveChoice == InitialSyncChoice.USE_CLOUD) {
                    val verifyFailure = verifyRestoreCompleteness(
                        deltaBatch = deltaBatch,
                        restoredSeqByDevice = restoredSeqByDevice,
                        myDeviceId = myDeviceId,
                        previousAppliedByPeer = emptyMap(),
                        ownUploadedSeq = if (meta.devices.any { it.deviceId == myDeviceId }) {
                            getOwnConfirmedUploadedSeq()
                        } else {
                            0L
                        }
                    )
                    if (verifyFailure != null) {
                        logStore?.append("all", "peer_connect_aborted", verifyFailure)
                        throw IllegalStateException("CORRUPT_OR_MISSING_SEGMENT: $verifyFailure")
                    }
                }

                // Mandatory verified safety backup BEFORE any overwrite when both sides have data
                val safetyBackupPath: String? = if (localHasData && cloudHasData) {
                    onProgress?.invoke(SyncProgress(phaseLabelAr = "حفظ نسخة أمان محلية قبل الاستبدال...", completedSteps = 3, totalSteps = 5))
                    requireVerifiedSafetyBackup("pre_sync_overwrite", createSafetyBackup)
                } else {
                    null
                }

                // Persist key ONLY after choice is confirmed and backup (if needed) succeeded
                keyStore.saveKey(derivedKey, meta.keyVersion)

                val myDeviceName = deviceNameProvider()
                val now = clock()
                db.syncDao().setDeviceId(myDeviceId)

                val joiningLegacyUpgradable = needsInPlaceProtocolUpgrade(meta)
                val registration = registerPeerAndResolveDeviceIndex(
                    accessToken = accessToken,
                    metaFileId = metaFile.id,
                    currentMeta = meta,
                    keyBytes = derivedKey,
                    now = now,
                    allowRejoinIfRemoved = true,
                    deferMetaUpload = joiningLegacyUpgradable
                )
                meta = registration.updatedMeta
                val myIndex = registration.assignedDeviceIndex
                val myRegAt = registration.registeredAt

                val prevLocalSegSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
                val resumeSegmentSeq = resolveMaxLocalSegmentSeq(
                    accessToken = accessToken,
                    meta = meta,
                    keyBytes = derivedKey,
                    myDeviceId = myDeviceId
                )
                val newReconnectBaseSeq = if (resumeSegmentSeq > prevLocalSegSeq) {
                    maxOf(db.syncDao().getStateLong(SyncStateEntity.KEY_LAST_RECONNECT_BASE_SEQ, 0L), resumeSegmentSeq)
                } else {
                    db.syncDao().getStateLong(SyncStateEntity.KEY_LAST_RECONNECT_BASE_SEQ, 0L)
                }

                if (effectiveChoice == InitialSyncChoice.USE_CLOUD) {
                    onProgress?.invoke(SyncProgress(phaseLabelAr = "تطبيق بيانات السحابة وإعادة حساب الأرصدة...", completedSteps = 4, totalSteps = 5))
                    val applyRes = applier.replaceAllDataAtomicallyFromCloud(
                        snapshotLines = snapshotLines,
                        deltaSegments = deltaBatch.segments,
                        deviceIndexByDeviceId = meta.devices.associate { it.deviceId to it.deviceIndex }
                    ) {
                        recomputer.recomputeAllInCurrentTransaction()
                    }

                    meta.latestSnapshotHlc?.let { hlc.restore(it) }
                    for (seg in deltaBatch.segments) {
                        val segDevId = DriveProtocolCodec.parseLogSegmentName(seg.fileName)?.deviceId
                        for (line in seg.lines) {
                            if (segDevId != null && line.deviceId == segDevId) {
                                HlcTimestamp.parse(line.hlc)?.let { hlc.receive(it) }
                            }
                        }
                    }
                    db.syncDao().deleteStateByPrefix(KEY_APPLIED_SEQ_PREFIX)
                    for ((devId, seq) in restoredSeqByDevice) {
                        if (devId != myDeviceId && seq > 0L) {
                            setAppliedSeqForDevice(devId, seq)
                        }
                    }
                    db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, hlc.current().encode()))
                    db.syncDao().deleteStateKey(SyncStateEntity.KEY_PENDING_UPLOAD_SEGMENT)
                    db.syncDao().deleteStateKey(SyncStateEntity.KEY_LAST_PARITY_HASH)
                    db.syncDao().deleteStateByPrefix(KEY_SNAPSHOT_REQ_PREFIX)
                    db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, resumeSegmentSeq)
                    db.syncDao().putStateLong(SyncStateEntity.KEY_LAST_RECONNECT_BASE_SEQ, newReconnectBaseSeq)

                    val myState = RemoteDeviceState(
                        deviceId = myDeviceId,
                        deviceName = myDeviceName,
                        deviceIndex = myIndex,
                        appVersion = appVersionProvider(),
                        appVersionCode = appVersionCodeProvider(),
                        dbVersion = dbVersionProvider(),
                        protocolVersion = maxSupportedProtocolVersion,
                        registeredAt = myRegAt,
                        lastAppliedSeqByDevice = loadAppliedSeqMap(),
                        lastUploadedSeq = resumeSegmentSeq,
                        lastSeenAt = clock(),
                        keyVersion = meta.keyVersion,
                        pendingOutboxCount = db.syncDao().countPendingOutbox(),
                        reconnectBaseSeq = newReconnectBaseSeq,
                        paritySummary = null,
                        oldestPendingOutboxAt = db.syncDao().getOldestPendingOutboxTimestamp() ?: 0L,
                        adoptedReferenceEpoch = db.syncDao().getStateLong(KEY_ADOPTED_REFERENCE_EPOCH, 0L)
                    )
                    val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                    uploadDeviceState(accessToken, derivedKey, meta.keyVersion, myState, existingStateFile?.id)
                    uploadParitySummaryIfChanged(accessToken, derivedKey, meta.keyVersion, myDeviceId, computeLocalParitySummary())
                    db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L)

                    if (joiningLegacyUpgradable && deltaBatch.corruptFilesSkipped == 0) {
                        val oldVer = meta.protocolVersion
                        val snapOutcome = createSnapshotAndSafeGc(
                            accessToken = accessToken,
                            metaFileId = metaFile.id,
                            meta = meta,
                            keyBytes = derivedKey,
                            runSafeGc = false,
                            targetProtocolVersion = maxSupportedProtocolVersion
                        )
                        meta = snapOutcome.updatedMeta
                        logStore?.append(
                            table = "all",
                            operation = "protocol_upgrade",
                            result = "تمت ترقية بروتوكول المتجر في مكانه من v$oldVer إلى v$maxSupportedProtocolVersion دون حذف أي ملف"
                        )
                    }

                    val startToken = retryWithBackoff { transport.getStartPageToken(accessToken) }
                    db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_DRIVE_START_PAGE_TOKEN, startToken))

                    // Only notify if current logged-in user no longer exists or is deactivated (NO forced logout!)
                    if (applyRes.currentUserInvalidated) {
                        onCurrentUserInvalidated?.invoke()
                    }

                    onProgress?.invoke(SyncProgress(phaseLabelAr = "تم ربط الجهاز ومزامنة البيانات بنجاح", completedSteps = 5, totalSteps = 5))
                    logStore?.append("all", "peer_connect_pull", "تم ربط الجهاز وسحب ${applyRes.appliedCount} سجل (فهرس #$myIndex)")
                    ConnectToStoreResult.Connected(
                        report = SyncCycleReport(
                            pulledRecords = applyRes.appliedCount,
                            segmentsDownloaded = deltaBatch.segmentsDownloaded + if (!snapId.isNullOrBlank()) 1 else 0,
                            corruptFilesSkipped = deltaBatch.corruptFilesSkipped,
                            failedLinesCount = deltaBatch.failedLinesCount,
                            corruptSegmentWarningAr = deltaBatch.corruptSegmentWarningAr,
                            clockSkewWarningAr = deltaBatch.clockSkewWarningAr,
                            currentUserInvalidated = applyRes.currentUserInvalidated,
                            deviceIndexAssigned = myIndex,
                            storeMeta = meta
                        ),
                        safetyBackupPath = safetyBackupPath
                    )
                } else {
                    // UPLOAD_LOCAL: replace cloud snapshot & segments with this device's local data
                    onProgress?.invoke(SyncProgress(phaseLabelAr = "رفع بيانات هذا الجهاز إلى Google Drive...", completedSteps = 4, totalSteps = 5))
                    recomputer.ensureOpeningMovementsForPrimary(actor)

                    // Delete old snapshots and log segments so other peers do not replay stale cloud data
                    // (except during in-place protocol upgrade, where no file may be deleted)
                    if (!joiningLegacyUpgradable) {
                        deleteFilesWithPrefix(accessToken, DriveProtocolCodec.SNAPSHOT_PREFIX)
                        deleteFilesWithPrefix(accessToken, DriveProtocolCodec.LOG_SEGMENT_PREFIX)
                    }

                    val snapHlc = hlc.tick().encode()
                    db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, snapHlc))
                    val localLines = applier.exportFullSnapshotLines(myDeviceId, snapHlc)
                    val snapPlain = localLines.joinToString("\n") { it.toJsonLine() }.toByteArray(Charsets.UTF_8)
                    val snapEnc = SyncCrypto.encryptEnvelope(
                        keyBytes = derivedKey,
                        plaintext = snapPlain,
                        keyVersion = meta.keyVersion,
                        deviceId = myDeviceId,
                        seq = 0L,
                        payloadType = "SNAPSHOT"
                    )
                    val newSnapFile = retryWithBackoff {
                        transport.uploadFile(
                            accessToken = accessToken,
                            name = DriveProtocolCodec.snapshotFileName(now),
                            mimeType = DriveProtocolCodec.MIME_MSYNC,
                            bytes = snapEnc
                        )
                    }
                    val oldVer = meta.protocolVersion
                    meta = meta.copy(
                        protocolVersion = if (joiningLegacyUpgradable) maxSupportedProtocolVersion else meta.protocolVersion,
                        latestSnapshotFileId = newSnapFile.id,
                        latestSnapshotTime = now,
                        latestSnapshotHlc = snapHlc,
                        snapshotSeqByDevice = mapOf(myDeviceId to resumeSegmentSeq)
                    )
                    retryWithBackoff {
                        transport.uploadFile(
                            accessToken = accessToken,
                            name = DriveProtocolCodec.STORE_META_FILE_NAME,
                            mimeType = DriveProtocolCodec.MIME_JSON,
                            bytes = DriveProtocolCodec.encodeStoreMeta(meta),
                            existingFileId = metaFile.id
                        )
                    }
                    if (joiningLegacyUpgradable) {
                        logStore?.append(
                            table = "all",
                            operation = "protocol_upgrade",
                            result = "تمت ترقية بروتوكول المتجر في مكانه من v$oldVer إلى v$maxSupportedProtocolVersion دون حذف أي ملف"
                        )
                    }

                    db.syncDao().deleteAllOutbox()
                    db.syncDao().deleteStateKey(SyncStateEntity.KEY_PENDING_UPLOAD_SEGMENT)
                    db.syncDao().deleteStateKey(SyncStateEntity.KEY_LAST_PARITY_HASH)
                    db.syncDao().deleteStateByPrefix(KEY_SNAPSHOT_REQ_PREFIX)
                    db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, resumeSegmentSeq)
                    db.syncDao().putStateLong(SyncStateEntity.KEY_LAST_RECONNECT_BASE_SEQ, newReconnectBaseSeq)
                    db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L)

                    val myState = RemoteDeviceState(
                        deviceId = myDeviceId,
                        deviceName = myDeviceName,
                        deviceIndex = myIndex,
                        appVersion = appVersionProvider(),
                        appVersionCode = appVersionCodeProvider(),
                        dbVersion = dbVersionProvider(),
                        protocolVersion = maxSupportedProtocolVersion,
                        registeredAt = myRegAt,
                        lastAppliedSeqByDevice = emptyMap(),
                        lastUploadedSeq = resumeSegmentSeq,
                        lastSeenAt = clock(),
                        keyVersion = meta.keyVersion,
                        pendingOutboxCount = 0,
                        reconnectBaseSeq = newReconnectBaseSeq,
                        paritySummary = null,
                        adoptedReferenceEpoch = db.syncDao().getStateLong(KEY_ADOPTED_REFERENCE_EPOCH, 0L)
                    )
                    val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                    uploadDeviceState(accessToken, derivedKey, meta.keyVersion, myState, existingStateFile?.id)
                    uploadParitySummaryIfChanged(accessToken, derivedKey, meta.keyVersion, myDeviceId, computeLocalParitySummary())

                    val startToken = retryWithBackoff { transport.getStartPageToken(accessToken) }
                    db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_DRIVE_START_PAGE_TOKEN, startToken))

                    onProgress?.invoke(SyncProgress(phaseLabelAr = "تم رفع بيانات هذا الجهاز بنجاح", completedSteps = 5, totalSteps = 5))
                    logStore?.append("all", "peer_connect_upload", "تم رفع بيانات هذا الجهاز (${localLines.size} سجل) إلى السحابة (فهرس #$myIndex)")
                    ConnectToStoreResult.Connected(
                        report = SyncCycleReport(
                            pushedRecords = localLines.size,
                            segmentsUploaded = 1,
                            snapshotCreated = true,
                            deviceIndexAssigned = myIndex,
                            storeMeta = meta
                        ),
                        safetyBackupPath = safetyBackupPath
                    )
                }
            }
        }
    }

    // =========================================================================
    // 4. Legacy Protocol Reset & Delete All Cloud Sync Data
    // =========================================================================

    /**
     * حذف جميع ملفات المزامنة من Google Drive (`appDataFolder`) دون المساس ببيانات الجهاز المحلية.
     */
    suspend fun deleteAllCloudSyncData(accessToken: String): Result<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                deleteAllCloudSyncDataLocked(accessToken)
            }
        }
    }

    private suspend fun deleteAllCloudSyncDataLocked(accessToken: String): Int {
        var deleted = 0
        val prefixes = listOf(
            DriveProtocolCodec.STORE_META_FILE_NAME,
            DriveProtocolCodec.SNAPSHOT_PREFIX,
            DriveProtocolCodec.LOG_SEGMENT_PREFIX,
            DriveProtocolCodec.DEVICE_STATE_PREFIX,
            DriveProtocolCodec.PARITY_FILE_PREFIX,
            DriveProtocolCodec.MANIFEST_FILE_PREFIX,
            DriveProtocolCodec.MERGE_REQUEST_FILE_NAME,
            DriveProtocolCodec.LEGACY_JOIN_REQUEST_PREFIX
        )
        val seenIds = mutableSetOf<String>()
        for (prefix in prefixes) {
            val files = listAllFilesWithPrefix(accessToken, prefix)
            for (file in files) {
                if (seenIds.add(file.id)) {
                    runCatching {
                        retryWithBackoff { transport.deleteFile(accessToken, file.id) }
                        deleted++
                    }
                }
            }
        }
        logStore?.append("all", "delete_cloud_data", "تم حذف $deleted ملف مزامنة من Google Drive")
        return deleted
    }

    /**
     * حذف بيانات المزامنة القديمة (بروتوكول < 3) والبدء من جديد بعد أخذ نسخة احتياطية محلية تلقائياً أولاً.
     */
    suspend fun resetLegacyStoreAndCreateFresh(
        accessToken: String,
        storeId: String,
        storeName: String,
        syncPassword: String,
        createSafetyBackup: (suspend () -> String?)? = null,
        actor: UserEntity? = null,
        onProgress: ((SyncProgress) -> Unit)? = null
    ): Result<LegacyResetOutcome> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireNotPausedForRestore()
                SyncCrypto.validateSyncPassword(syncPassword).getOrThrow()
                onProgress?.invoke(SyncProgress(phaseLabelAr = "حفظ نسخة أمان محلية قبل البدء من جديد...", completedSteps = 1, totalSteps = 6))
                val backupPath = requireVerifiedSafetyBackup("pre_legacy_reset", createSafetyBackup)
                onProgress?.invoke(SyncProgress(phaseLabelAr = "حذف بيانات المزامنة القديمة من Google Drive...", completedSteps = 2, totalSteps = 6))
                deleteAllCloudSyncDataLocked(accessToken)
                val meta = createNewStoreLocked(accessToken, storeId, storeName, syncPassword, actor, onProgress)
                LegacyResetOutcome(storeMeta = meta, safetyBackupPath = backupPath)
            }
        }
    }

    // =========================================================================
    // 5. Sync Password Rotation (callable from ANY equal peer)
    // =========================================================================

    suspend fun changeSyncPassword(
        accessToken: String,
        newSyncPassword: String
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireNotPausedForRestore()
                val validPass = SyncCrypto.validateSyncPassword(newSyncPassword).getOrThrow()
                val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                    ?: throw IllegalStateException("CLOUD_DATA_DELETED")
                val meta = DriveProtocolCodec.decodeStoreMeta(retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) })
                requireSupportedProtocol(meta)
                if (isLegacyForThisEngine(meta)) throw IllegalStateException("LEGACY_PROTOCOL_STORE")

                val myDeviceId = deviceIdProvider()
                if (myDeviceId in meta.removedDevices) {
                    throw SecurityException("DEVICE_REMOVED_REJOIN_REQUIRED")
                }
                val newSalt = SyncCrypto.generateSalt()
                val newKey = SyncCrypto.deriveKey(validPass, newSalt)
                val newVerifier = SyncCrypto.createVerifier(newKey)
                val newKeyVersion = meta.keyVersion + 1
                val now = clock()
                val snapHlc = hlc.tick().encode()

                val snapshotLines = applier.exportFullSnapshotLines(myDeviceId, snapHlc)
                val snapshotPlain = snapshotLines.joinToString("\n") { it.toJsonLine() }.toByteArray(Charsets.UTF_8)
                val snapshotEnc = SyncCrypto.encryptEnvelope(
                    keyBytes = newKey,
                    plaintext = snapshotPlain,
                    keyVersion = newKeyVersion,
                    deviceId = myDeviceId,
                    seq = 0L,
                    payloadType = "SNAPSHOT"
                )
                val snapFile = retryWithBackoff {
                    transport.uploadFile(
                        accessToken = accessToken,
                        name = DriveProtocolCodec.snapshotFileName(now),
                        mimeType = DriveProtocolCodec.MIME_MSYNC,
                        bytes = snapshotEnc
                    )
                }

                val updatedMeta = meta.copy(
                    protocolVersion = maxOf(meta.protocolVersion, maxSupportedProtocolVersion),
                    encryptionSaltB64 = Base64.encodeToString(newSalt, Base64.NO_WRAP),
                    encryptionVerifierB64 = newVerifier,
                    keyVersion = newKeyVersion,
                    latestSnapshotFileId = snapFile.id,
                    latestSnapshotTime = now,
                    latestSnapshotHlc = snapHlc,
                    snapshotSeqByDevice = computeSnapshotSeqCoverage(meta, myDeviceId)
                )
                retryWithBackoff {
                    transport.uploadFile(
                        accessToken = accessToken,
                        name = DriveProtocolCodec.STORE_META_FILE_NAME,
                        mimeType = DriveProtocolCodec.MIME_JSON,
                        bytes = DriveProtocolCodec.encodeStoreMeta(updatedMeta),
                        existingFileId = metaFile.id
                    )
                }

                val refProtectedIds = updatedMeta.referenceSnapshotFileId
                    ?.takeIf {
                        updatedMeta.referenceEpoch > 0L &&
                            (updatedMeta.referenceAt <= 0L || (now - updatedMeta.referenceAt) < REFERENCE_RETENTION_MAX_AGE_MS)
                    }
                    ?.let { setOf(it) }
                    ?: emptySet()
                pruneOldSnapshotsKeepingLatest(
                    accessToken = accessToken,
                    keepCount = MAX_RETAINED_SNAPSHOTS,
                    protectedFileId = snapFile.id,
                    extraProtectedFileIds = refProtectedIds
                )

                keyStore.saveKey(newKey, newKeyVersion)
                val myRegAt = registeredAtProvider().takeIf { it > 0L } ?: now
                val devState = RemoteDeviceState(
                    deviceId = myDeviceId,
                    deviceName = deviceNameProvider(),
                    deviceIndex = deviceIndexProvider(),
                    appVersion = appVersionProvider(),
                    appVersionCode = appVersionCodeProvider(),
                    dbVersion = dbVersionProvider(),
                    protocolVersion = maxSupportedProtocolVersion,
                    registeredAt = myRegAt,
                    lastAppliedSeqByDevice = loadAppliedSeqMap(),
                    lastUploadedSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L),
                    lastSeenAt = now,
                    keyVersion = newKeyVersion,
                    pendingOutboxCount = db.syncDao().countPendingOutbox(),
                    reconnectBaseSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LAST_RECONNECT_BASE_SEQ, 0L),
                    paritySummary = null,
                    oldestPendingOutboxAt = db.syncDao().getOldestPendingOutboxTimestamp() ?: 0L,
                    snapshotRequests = loadLocalSnapshotRequests(),
                    adoptedReferenceEpoch = db.syncDao().getStateLong(KEY_ADOPTED_REFERENCE_EPOCH, 0L)
                )
                db.syncDao().deleteStateKey(SyncStateEntity.KEY_LAST_PARITY_HASH)
                val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                uploadDeviceState(accessToken, newKey, newKeyVersion, devState, existingStateFile?.id)
                uploadParitySummaryIfChanged(accessToken, newKey, newKeyVersion, myDeviceId, computeLocalParitySummary())
                logStore?.append("all", "sync_password_changed", "تم تغيير كلمة مرور المزامنة وإعادة تشفير اللقطة (keyVersion=$newKeyVersion)")
                updatedMeta
            }
        }
    }

    suspend fun updateLocalSyncPasswordAfterRotation(
        accessToken: String,
        newSyncPassword: String
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                val meta = fetchStoreMeta(accessToken).getOrThrow()
                    ?: throw IllegalStateException("CLOUD_DATA_DELETED")
                requireSupportedProtocol(meta)
                val derived = SyncCrypto.verifyPassword(
                    password = newSyncPassword.trim(),
                    saltB64 = meta.encryptionSaltB64,
                    expectedVerifierB64 = meta.encryptionVerifierB64
                ) ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                keyStore.saveKey(derived, meta.keyVersion)

                val snapId = meta.latestSnapshotFileId
                if (!snapId.isNullOrBlank()) {
                    val snapBytes = retryWithBackoff { transport.downloadFile(accessToken, snapId) }
                    val decrypted = SyncCrypto.decryptEnvelope(derived, snapBytes, expectedKeyVersion = meta.keyVersion)
                    val snapFileName = DriveProtocolCodec.snapshotFileName(meta.latestSnapshotTime)
                    val parsedSnap = parseLinesLogged(decrypted.plaintext, snapFileName)
                    if (parsedSnap.failedLineCount > 0) {
                        val msg = recordCorruptSegmentAlert(snapFileName, parsedSnap.failedLineCount)
                        throw IllegalStateException("CORRUPT_SEGMENT: $msg")
                    }
                    applier.applyLinesChunked(
                        lines = parsedSnap.lines,
                        isSnapshot = true,
                        deviceIndexByDeviceId = meta.devices.associate { it.deviceId to it.deviceIndex }
                    )
                    recomputer.recomputeAll()
                }
                meta
            }
        }
    }

    // =========================================================================
    // 6. Full Incremental Peer Sync Cycle (Pull -> Recompute -> Push -> Collision Check -> GC)
    // =========================================================================

    suspend fun repairSync(
        accessToken: String,
        createSafetyBackup: (suspend () -> String?)? = null,
        onProgress: ((SyncProgress) -> Unit)? = null
    ): Result<SyncCycleReport> = syncNow(
        accessToken = accessToken,
        forceSnapshotAndGc = false,
        createSafetyBackup = createSafetyBackup,
        onProgress = onProgress,
        forceRepairNow = true
    )

    suspend fun syncNow(
        accessToken: String,
        forceSnapshotAndGc: Boolean = false,
        createSafetyBackup: (suspend () -> String?)? = null,
        onProgress: ((SyncProgress) -> Unit)? = null,
        forceRepairNow: Boolean = false
    ): Result<SyncCycleReport> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireNotPausedForRestore()
                val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                    ?: throw IllegalStateException("CLOUD_DATA_DELETED")
                var meta = DriveProtocolCodec.decodeStoreMeta(
                    retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) }
                )
                requireSupportedProtocol(meta)
                if (isLegacyForThisEngine(meta)) {
                    throw IllegalStateException("LEGACY_PROTOCOL_STORE")
                }

                val myDeviceId = deviceIdProvider()
                if (myDeviceId in meta.removedDevices) {
                    throw SecurityException("DEVICE_REMOVED_REJOIN_REQUIRED")
                }
                db.syncDao().setDeviceId(myDeviceId)

                val keyBytes = keyStore.loadKey()
                    ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                if (keyStore.getKeyVersion() != meta.keyVersion) {
                    throw SecurityException("SYNC_KEY_ROTATED")
                }

                val upgradingFromProtocol = if (needsInPlaceProtocolUpgrade(meta)) meta.protocolVersion else null
                val upgradeSafetyBackupPath: String? = if (upgradingFromProtocol != null) {
                    onProgress?.invoke(SyncProgress(phaseLabelAr = "حفظ نسخة أمان محلية قبل ترقية بروتوكول المزامنة...", completedSteps = 1, totalSteps = 5))
                    requireVerifiedSafetyBackup("pre_protocol_upgrade_v${upgradingFromProtocol}_to_v$maxSupportedProtocolVersion", createSafetyBackup)
                } else {
                    null
                }

                val now = clock()
                // Detect & deterministically resolve any concurrent deviceIndex collision (earlier registeredAt keeps index)
                val registration = registerPeerAndResolveDeviceIndex(
                    accessToken = accessToken,
                    metaFileId = metaFile.id,
                    currentMeta = meta,
                    keyBytes = keyBytes,
                    now = now,
                    deferMetaUpload = upgradingFromProtocol != null
                )
                meta = registration.updatedMeta
                val myDeviceIndex = registration.assignedDeviceIndex
                val myRegAt = registration.registeredAt

                // Restore HLC
                hlc.restore(db.syncDao().getStateValue(SyncStateEntity.KEY_HLC_LAST))

                // A) PULL new segments from all other peer devices
                onProgress?.invoke(SyncProgress(phaseLabelAr = "جاري سحب التغييرات من Google Drive...", completedSteps = 1, totalSteps = 4))
                val pullRes = pullNewSegmentsInternal(accessToken, meta, keyBytes, createSafetyBackup, forceRepairNow = forceRepairNow)

                // Re-verify deviceIndex collision after pulling new peer segments so any concurrent peer
                // deviceIndex conflict is resolved BEFORE any new local invoice/return number is issued.
                var effectiveDeviceIndex = myDeviceIndex
                var effectiveRegAt = myRegAt
                if (pullRes.segmentsDownloaded > 0) {
                    val refreshedMetaBytes = retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) }
                    val refreshedMeta = DriveProtocolCodec.decodeStoreMeta(refreshedMetaBytes)
                    if (myDeviceId in refreshedMeta.removedDevices) {
                        throw SecurityException("DEVICE_REMOVED_REJOIN_REQUIRED")
                    }
                    val postPullReg = registerPeerAndResolveDeviceIndex(
                        accessToken = accessToken,
                        metaFileId = metaFile.id,
                        currentMeta = refreshedMeta,
                        keyBytes = keyBytes,
                        now = clock(),
                        deferMetaUpload = upgradingFromProtocol != null
                    )
                    meta = postPullReg.updatedMeta
                    effectiveDeviceIndex = postPullReg.assignedDeviceIndex
                    effectiveRegAt = postPullReg.registeredAt
                }

                // B) PUSH local outbox changes as ONE immutable encrypted segment
                onProgress?.invoke(SyncProgress(phaseLabelAr = "جاري رفع التغييرات المحلية المشفّرة...", completedSteps = 2, totalSteps = 4))
                val pushRes = pushPendingOutboxInternal(accessToken, keyBytes, meta.keyVersion)

                // C) Update encrypted device_<myDeviceId>.json (small state file; parity lives in separate file)
                onProgress?.invoke(SyncProgress(phaseLabelAr = "تحديث حالة الجهاز على Google Drive...", completedSteps = 3, totalSteps = 4))
                val upgradeBlockedByCorrupt = upgradingFromProtocol != null && pullRes.corruptFilesSkipped > 0
                val myUploadedSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
                val myPendingCount = db.syncDao().countPendingOutbox()
                val myOldestPendingAt = if (myPendingCount > 0) db.syncDao().getOldestPendingOutboxTimestamp() ?: 0L else 0L
                val mySnapshotRequests = loadLocalSnapshotRequests()
                val myState = RemoteDeviceState(
                    deviceId = myDeviceId,
                    deviceName = deviceNameProvider(),
                    deviceIndex = effectiveDeviceIndex,
                    appVersion = appVersionProvider(),
                    appVersionCode = appVersionCodeProvider(),
                    dbVersion = dbVersionProvider(),
                    protocolVersion = if (upgradeBlockedByCorrupt) upgradingFromProtocol!! else maxSupportedProtocolVersion,
                    registeredAt = effectiveRegAt,
                    lastAppliedSeqByDevice = loadAppliedSeqMap(),
                    lastUploadedSeq = myUploadedSeq,
                    lastSeenAt = clock(),
                    keyVersion = meta.keyVersion,
                    pendingOutboxCount = myPendingCount,
                    reconnectBaseSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LAST_RECONNECT_BASE_SEQ, 0L),
                    paritySummary = null,
                    oldestPendingOutboxAt = myOldestPendingAt,
                    snapshotRequests = mySnapshotRequests,
                    adoptedReferenceEpoch = db.syncDao().getStateLong(KEY_ADOPTED_REFERENCE_EPOCH, 0L)
                )
                val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                uploadDeviceState(accessToken, keyBytes, meta.keyVersion, myState, existingStateFile?.id)

                // Upload parity summary in its own file ONLY if changed (or missing on Drive)
                val parityUploaded = uploadParitySummaryIfChanged(
                    accessToken = accessToken,
                    keyBytes = keyBytes,
                    keyVersion = meta.keyVersion,
                    myDeviceId = myDeviceId,
                    summary = computeLocalParitySummary()
                )
                // Respond ONCE per manager-published merge request (never computes manifest during normal sync!)
                runCatching {
                    fulfillPendingMergeRequestOnce(
                        accessToken = accessToken,
                        meta = meta,
                        keyBytes = keyBytes,
                        myDeviceId = myDeviceId
                    )
                }

                // Load peer device states for: (1) auto-fulfilling missing-segment snapshot requests, (2) manager stale-device alerts
                val peerStates = loadActivePeerStates(accessToken, meta, keyBytes, excludeDeviceId = myDeviceId)
                val fulfillPeerRequest = peerStates.values.any { peerState ->
                    val req = peerState.snapshotRequests[myDeviceId] ?: return@any false
                    val requiredSeq = maxOf(req.missingAfterSeq, req.observedSeq - 1L)
                    val hasSnapshot = !meta.latestSnapshotFileId.isNullOrBlank()
                    val seqCovered = (meta.snapshotSeqByDevice[myDeviceId] ?: 0L) >= requiredSeq
                    val snapshotChanged = req.baseSnapshotFileId.isNullOrBlank() ||
                        meta.latestSnapshotFileId != req.baseSnapshotFileId
                    val covered = hasSnapshot && seqCovered && snapshotChanged
                    !covered
                }

                // D) In-place protocol upgrade (snapshot WITHOUT deleting any file, then bump store_meta.protocolVersion)
                //    OR auto-snapshot requested by a peer with a missing segment with no covering snapshot
                //    OR periodic Snapshot & Safe Garbage Collection for already-upgraded stores.
                var snapshotCreated = false
                var snapshotRequestFulfilled = false
                var gcCount = 0
                val segsSinceSnap = db.syncDao().getStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L) +
                    pullRes.segmentsDownloaded + pushRes.segmentsUploaded
                db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, segsSinceSnap)
                if (upgradingFromProtocol != null) {
                    if (pullRes.corruptFilesSkipped == 0) {
                        val snapOutcome = createSnapshotAndSafeGc(
                            accessToken = accessToken,
                            metaFileId = metaFile.id,
                            meta = meta,
                            keyBytes = keyBytes,
                            runSafeGc = false,
                            targetProtocolVersion = maxSupportedProtocolVersion
                        )
                        meta = snapOutcome.updatedMeta
                        snapshotCreated = true
                        snapshotRequestFulfilled = fulfillPeerRequest
                        gcCount = 0
                        db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L)
                        logStore?.append(
                            table = "all",
                            operation = "protocol_upgrade",
                            result = "تمت ترقية بروتوكول المتجر في مكانه من v$upgradingFromProtocol إلى v$maxSupportedProtocolVersion دون حذف أي ملف"
                        )
                    } else {
                        logStore?.append(
                            table = "all",
                            operation = "protocol_upgrade_deferred",
                            result = "تم تأجيل ترقية البروتوكول من v$upgradingFromProtocol إلى v$maxSupportedProtocolVersion لوجود ${pullRes.corruptFilesSkipped} ملف غير مكتمل"
                        )
                    }
                } else if (forceSnapshotAndGc || fulfillPeerRequest || segsSinceSnap >= snapshotIntervalSegments) {
                    val snapOutcome = createSnapshotAndSafeGc(accessToken, metaFile.id, meta, keyBytes)
                    meta = snapOutcome.updatedMeta
                    snapshotCreated = true
                    gcCount = snapOutcome.deletedSegments
                    db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L)
                    if (fulfillPeerRequest) {
                        snapshotRequestFulfilled = true
                        logStore?.append(
                            table = "all",
                            operation = "snapshot_request_fulfilled",
                            result = "تم إنشاء لقطة سحابية جديدة تلقائياً استجابةً لطلب جهاز يعاني من ملف مفقود من هذا الجهاز."
                        )
                    }
                }

                // E) Evaluate manager alerts for stale devices (>24h without sync) or long-pending outbox operations
                val healthAlerts = evaluateAndPersistDeviceHealthAlerts(
                    meta = meta,
                    peerStates = peerStates,
                    localState = myState,
                    nowMs = clock()
                )

                db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, hlc.current().encode()))

                if (pullRes.currentUserInvalidated) {
                    onCurrentUserInvalidated?.invoke()
                }

                onProgress?.invoke(SyncProgress(phaseLabelAr = "اكتملت المزامنة بنجاح", completedSteps = 4, totalSteps = 4))
                SyncCycleReport(
                    pushedRecords = pushRes.pushedRecords,
                    pulledRecords = pullRes.pulledRecords,
                    segmentsUploaded = pushRes.segmentsUploaded,
                    segmentsDownloaded = pullRes.segmentsDownloaded,
                    corruptFilesSkipped = pullRes.corruptFilesSkipped,
                    failedLinesCount = pullRes.failedLinesCount,
                    corruptSegmentWarningAr = pullRes.corruptSegmentWarningAr,
                    missingSegmentWarningAr = pullRes.missingSegmentWarningAr,
                    snapshotCreated = snapshotCreated,
                    segmentsGarbageCollected = gcCount,
                    clockSkewWarningAr = pullRes.clockSkewWarningAr,
                    currentUserInvalidated = pullRes.currentUserInvalidated,
                    deviceIndexAssigned = effectiveDeviceIndex,
                    storeMeta = meta,
                    safetyBackupPath = pullRes.safetyBackupPath ?: upgradeSafetyBackupPath,
                    paritySummaryUploaded = parityUploaded,
                    segmentCollisionRecovered = pushRes.collisionRecovered,
                    snapshotRequestFulfilled = snapshotRequestFulfilled,
                    deviceHealthAlerts = healthAlerts
                )
            }
        }
    }

    suspend fun reuploadFullSnapshotAfterRestore(
        accessToken: String,
        actor: UserEntity? = null
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireNotPausedForRestore()
                val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                    ?: throw IllegalStateException("CLOUD_DATA_DELETED")
                val meta = DriveProtocolCodec.decodeStoreMeta(retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) })
                requireSupportedProtocol(meta)
                if (deviceIdProvider() in meta.removedDevices) {
                    throw SecurityException("DEVICE_REMOVED_REJOIN_REQUIRED")
                }
                val keyBytes = keyStore.loadKey() ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                recomputer.ensureOpeningMovementsForPrimary(actor)
                val outcome = createSnapshotAndSafeGc(accessToken, metaFile.id, meta, keyBytes)
                db.syncDao().deleteAllOutbox()
                outcome.updatedMeta
            }
        }
    }

    // =========================================================================
    // 7. Deterministic Automatic deviceIndex Assignment & Collision Resolution
    // =========================================================================

    private data class PeerRegistrationResult(
        val updatedMeta: CloudStoreMeta,
        val assignedDeviceIndex: Int,
        val registeredAt: Long
    )

    /**
     * تخصيص `deviceIndex` (0..35) حتمياً بلا موافقة، مع كشف أي تصادم متزامن وإعادة تعيين الجهاز الأحدث:
     * 1) يجمع كل الأجهزة المسجّلة من ملفات `device_<id>.json` المشفّرة (المصدر الأحدث لكل جهاز) ومن `store_meta.json`.
     * 2) يرتّب جميع الأجهزة حتمياً وفق `(registeredAt, deviceId)`.
     * 3) إذا اشترك جهازان في نفس `deviceIndex`، يحتفظ الأقدم بفهرسه، ويحصل الجهاز الأحدث تلقائياً على أصغر فهرس فارغ (0..35).
     */
    /**
     * إزالة جهاز من المتجر (للمدير فقط):
     * - يخرجه من قائمة `devices` حتى لا يعود شرطاً لتنظيف السجلات القديمة (GC).
     * - يضيفه إلى `removedDevices` حتى لا يُعاد تسجيله صامتاً عند عودته، ويلزمه الانضمام من جديد.
     * - يحاول حذف ملف حالته `device_<id>.json` دون المساس بسجلاته التاريخية أو البيانات المحلية.
     */
    suspend fun removeDevice(
        accessToken: String,
        targetDeviceId: String,
        actor: UserEntity? = null
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireNotPausedForRestore()
                if (actor != null && actor.role != com.example.data.model.UserRole.ADMIN.name) {
                    throw SecurityException("إزالة الأجهزة متاحة للمدير فقط")
                }
                val trimmedTarget = targetDeviceId.trim()
                if (trimmedTarget.isBlank()) {
                    throw IllegalArgumentException("معرّف الجهاز غير صالح")
                }
                val myDeviceId = deviceIdProvider()
                if (trimmedTarget == myDeviceId) {
                    throw IllegalArgumentException("لا يمكن إزالة هذا الجهاز من هنا — استخدم «فك الربط من هذا الجهاز»")
                }
                val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                    ?: throw IllegalStateException("CLOUD_DATA_DELETED")
                val meta = DriveProtocolCodec.decodeStoreMeta(
                    retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) }
                )
                requireSupportedProtocol(meta)
                if (myDeviceId in meta.removedDevices) {
                    throw SecurityException("DEVICE_REMOVED_REJOIN_REQUIRED")
                }
                val removedDev = meta.findDevice(trimmedTarget)
                val updatedRemoved = LinkedHashMap(meta.removedDevices)
                updatedRemoved[trimmedTarget] = clock()
                val updatedMeta = meta.copy(
                    devices = meta.devices.filterNot { it.deviceId == trimmedTarget },
                    removedDevices = updatedRemoved
                )
                retryWithBackoff {
                    transport.uploadFile(
                        accessToken = accessToken,
                        name = DriveProtocolCodec.STORE_META_FILE_NAME,
                        mimeType = DriveProtocolCodec.MIME_JSON,
                        bytes = DriveProtocolCodec.encodeStoreMeta(updatedMeta),
                        existingFileId = metaFile.id
                    )
                }
                runCatching {
                    val stateFile = findFileByExactName(
                        accessToken,
                        DriveProtocolCodec.deviceStateFileName(trimmedTarget)
                    )
                    if (stateFile != null) {
                        retryWithBackoff { transport.deleteFile(accessToken, stateFile.id) }
                    }
                }
                val devLabel = removedDev?.name?.takeIf { it.isNotBlank() } ?: trimmedTarget
                logStore?.append(
                    table = "devices",
                    operation = "remove_device",
                    result = "تمت إزالة الجهاز «$devLabel» ($trimmedTarget) من قائمة الأجهزة وشرط التنظيف"
                )
                updatedMeta
            }
        }
    }

    private suspend fun registerPeerAndResolveDeviceIndex(
        accessToken: String,
        metaFileId: String,
        currentMeta: CloudStoreMeta,
        keyBytes: ByteArray,
        now: Long,
        allowRejoinIfRemoved: Boolean = false,
        deferMetaUpload: Boolean = false
    ): PeerRegistrationResult {
        val myDeviceId = deviceIdProvider()
        val myDeviceName = deviceNameProvider()

        if (!allowRejoinIfRemoved && myDeviceId in currentMeta.removedDevices) {
            throw SecurityException("DEVICE_REMOVED_REJOIN_REQUIRED")
        }
        val effectiveRemoved = if (allowRejoinIfRemoved && myDeviceId in currentMeta.removedDevices) {
            LinkedHashMap(currentMeta.removedDevices).apply { remove(myDeviceId) }
        } else {
            currentMeta.removedDevices
        }

        // 1) Merge peer registry from store_meta.json + all decrypted device_*.json files (excluding removedDevices)
        val peerMap = LinkedHashMap<String, CloudDevice>()
        for (dev in currentMeta.devices) {
            if (dev.deviceId !in effectiveRemoved) {
                peerMap[dev.deviceId] = dev
            }
        }

        val stateFiles = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.DEVICE_STATE_PREFIX)
        val decodedRemoteStates = ArrayList<RemoteDeviceState>(stateFiles.size)
        for (file in stateFiles) {
            runCatching {
                val bytes = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
                val dec = SyncCrypto.decryptEnvelope(keyBytes, bytes, expectedKeyVersion = currentMeta.keyVersion)
                val st = DriveProtocolCodec.decodeRemoteDeviceState(dec.plaintext)
                if (st.deviceId in effectiveRemoved) return@runCatching
                decodedRemoteStates.add(st)
                val existing = peerMap[st.deviceId]
                val effectiveRegAt = when {
                    st.registeredAt > 0L -> st.registeredAt
                    existing != null && existing.registeredAt > 0L -> existing.registeredAt
                    else -> st.lastSeenAt.takeIf { it > 0L } ?: now
                }
                peerMap[st.deviceId] = CloudDevice(
                    deviceId = st.deviceId,
                    name = st.deviceName.ifBlank { existing?.name ?: "جهاز متجري" },
                    deviceIndex = st.deviceIndex.coerceIn(0, 35),
                    appVersion = st.appVersion.ifBlank { existing?.appVersion ?: "1.0" },
                    appVersionCode = if (st.appVersionCode > 0) st.appVersionCode else (existing?.appVersionCode ?: 0),
                    dbVersion = if (st.dbVersion > 0) st.dbVersion else (existing?.dbVersion ?: 0),
                    protocolVersion = maxOf(st.protocolVersion, existing?.protocolVersion ?: st.protocolVersion),
                    registeredAt = effectiveRegAt,
                    lastSeenAt = maxOf(st.lastSeenAt, existing?.lastSeenAt ?: 0L)
                )
            }
        }

        // Stop immediately before touching Drive or local DB if any peer runs a newer unsupported protocol
        requireSupportedProtocol(currentMeta, decodedRemoteStates)

        val wasRemovedAndRejoining = allowRejoinIfRemoved && myDeviceId in currentMeta.removedDevices
        val existingMe = if (wasRemovedAndRejoining) null else peerMap[myDeviceId]
        val localRegAt = registeredAtProvider()
        val myRegisteredAt = when {
            existingMe != null && existingMe.registeredAt > 0L -> existingMe.registeredAt
            !wasRemovedAndRejoining && localRegAt > 0L -> localRegAt
            else -> now
        }
        onRegisteredAtAssigned(myRegisteredAt)

        val initialMyIndex = if (existingMe != null) {
            existingMe.deviceIndex
        } else {
            val occupied = peerMap.values.map { it.deviceIndex }.toSet()
            currentMeta.nextFreeDeviceIndex(extraOccupied = occupied)
        }

        peerMap[myDeviceId] = CloudDevice(
            deviceId = myDeviceId,
            name = myDeviceName,
            deviceIndex = initialMyIndex,
            appVersion = appVersionProvider(),
            appVersionCode = appVersionCodeProvider(),
            dbVersion = dbVersionProvider(),
            protocolVersion = maxSupportedProtocolVersion,
            registeredAt = myRegisteredAt,
            lastSeenAt = now
        )

        // 2) Deterministic collision resolution in (registeredAt, deviceId) order
        val resolvedList = resolveDeviceIndexCollisions(peerMap.values.toList())
        val myResolved = resolvedList.first { it.deviceId == myDeviceId }
        val finalIndex = myResolved.deviceIndex

        onDeviceIndexAssigned(finalIndex)

        val metaChanged = currentMeta.removedDevices != effectiveRemoved ||
            currentMeta.devices.map {
                listOf(it.deviceId, it.deviceIndex, it.registeredAt, it.appVersion, it.appVersionCode, it.dbVersion, it.protocolVersion)
            } != resolvedList.map {
                listOf(it.deviceId, it.deviceIndex, it.registeredAt, it.appVersion, it.appVersionCode, it.dbVersion, it.protocolVersion)
            }

        val updatedMeta = if (metaChanged) {
            val nextMeta = currentMeta.copy(
                devices = resolvedList,
                removedDevices = effectiveRemoved
            )
            if (!deferMetaUpload) {
                retryWithBackoff {
                    transport.uploadFile(
                        accessToken = accessToken,
                        name = DriveProtocolCodec.STORE_META_FILE_NAME,
                        mimeType = DriveProtocolCodec.MIME_JSON,
                        bytes = DriveProtocolCodec.encodeStoreMeta(nextMeta),
                        existingFileId = metaFileId
                    )
                }
            }
            nextMeta
        } else {
            currentMeta
        }

        return PeerRegistrationResult(
            updatedMeta = updatedMeta,
            assignedDeviceIndex = finalIndex,
            registeredAt = myRegisteredAt
        )
    }

    // =========================================================================
    // Internal Pull / Push / Snapshot & Safe GC helpers
    // =========================================================================

    private data class PullOutcome(
        val pulledRecords: Int,
        val segmentsDownloaded: Int,
        val corruptFilesSkipped: Int,
        val failedLinesCount: Int,
        val corruptSegmentWarningAr: String?,
        val missingSegmentWarningAr: String? = null,
        val clockSkewWarningAr: String?,
        val currentUserInvalidated: Boolean,
        val safetyBackupPath: String? = null
    )

    private data class ParsedLinesResult(
        val lines: List<SyncLogLine>,
        val failedLineCount: Int,
        val firstError: String? = null
    )

    private fun parseLinesLogged(plaintext: ByteArray, fileName: String): ParsedLinesResult {
        val lines = ArrayList<SyncLogLine>()
        var failedCount = 0
        var firstErr: String? = null
        String(plaintext, Charsets.UTF_8).lineSequence().forEachIndexed { idx, rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) return@forEachIndexed
            try {
                val parsed = SyncLogLine.fromJsonLine(trimmed)
                    ?: throw IllegalArgumentException("سطر فارغ بعد التحليل")
                if (parsed.table.isBlank() || parsed.id.isBlank()) {
                    throw IllegalArgumentException("حقل table أو id فارغ")
                }
                lines.add(parsed)
            } catch (e: Throwable) {
                failedCount++
                val errMsg = e.message?.take(120) ?: e::class.java.simpleName
                if (firstErr == null) firstErr = "سطر ${idx + 1}: $errMsg"
                logStore?.append(
                    table = "sync_segment",
                    operation = "line_parse_failed",
                    result = "فشل قراءة السطر ${idx + 1} في الملف $fileName ($errMsg)"
                )
            }
        }
        return ParsedLinesResult(
            lines = lines,
            failedLineCount = failedCount,
            firstError = firstErr
        )
    }

    private suspend fun recordCorruptSegmentAlert(fileName: String, failedLineCount: Int): String {
        val msg = "تعذّر قراءة $failedLineCount سطر في ملف المزامنة ($fileName). لم يُعتَبر الملف مستلماً بالكامل ولم تُعدّل بياناتك المحلية. راجع سجل المزامنة أو أعد المحاولة."
        db.syncDao().upsertConflict(
            SyncConflictEntity(
                id = "${SyncConflictEntity.TYPE_CORRUPT_SYNC_SEGMENT}:$fileName",
                type = SyncConflictEntity.TYPE_CORRUPT_SYNC_SEGMENT,
                entityType = "sync_segment",
                entityId = fileName,
                titleAr = "فشل قراءة أسطر في ملف مزامنة",
                detailsAr = msg,
                createdAt = clock(),
                resolved = false
            )
        )
        return msg
    }

    /**
     * تخطّي ملف مزامنة تالف بشكل دائم (للمدير فقط):
     * يقدّم مؤشر applied_seq لهذا الجهاز لتخطي الملف المتعطل حتى تصل التغييرات الأحدث،
     * ويسجّل العملية في سجل المزامنة وسجل التدقيق دون حذف أي بيانات محلية أو على Drive.
     */
    suspend fun skipCorruptSegment(
        fileName: String,
        actor: UserEntity? = null
    ): Result<Long> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                if (actor != null && actor.role != com.example.data.model.UserRole.ADMIN.name) {
                    throw SecurityException("تخطي الملف التالف متاح للمدير فقط")
                }
                val parsed = DriveProtocolCodec.parseLogSegmentName(fileName.trim())
                    ?: throw IllegalArgumentException("اسم ملف المزامنة غير صالح: $fileName")
                val previousSeq = getAppliedSeqForDevice(parsed.deviceId)
                val newSeq = maxOf(previousSeq, parsed.seq)
                setAppliedSeqForDevice(parsed.deviceId, newSeq)
                db.syncDao().resolveConflict("${SyncConflictEntity.TYPE_CORRUPT_SYNC_SEGMENT}:${fileName.trim()}")
                val actorName = actor?.fullName?.takeIf { it.isNotBlank() } ?: "المدير"
                val detail = "تخطّى $actorName الملف التالف (${fileName.trim()}) وتقدّم مؤشر الجهاز ${parsed.deviceId} من $previousSeq إلى $newSeq — قد تكون هناك بيانات غير مستلمة من هذا الملف."
                logStore?.append(
                    table = "sync_segment",
                    operation = "corrupt_segment_skipped_by_admin",
                    result = detail
                )
                db.auditLogDao().insertLog(
                    com.example.data.model.AuditLogEntity(
                        userId = actor?.id.orEmpty(),
                        userName = actorName,
                        action = "تخطي ملف مزامنة تالف",
                        details = detail,
                        timestamp = clock()
                    )
                )
                newSeq
            }
        }
    }

    private data class PreparedPullSegment(
        val file: DriveSyncFile,
        val remoteDevId: String,
        val seq: Long,
        val lines: List<SyncLogLine>
    )

    private suspend fun requireVerifiedSafetyBackup(
        reasonTag: String,
        overrideCreator: (suspend () -> String?)?
    ): String? {
        val creator: (suspend () -> String?)? = overrideCreator
            ?: defaultSafetyBackupCreator?.let { fn -> { fn(reasonTag) } }
        if (creator == null) return null
        val backupPath = try {
            creator.invoke()
        } catch (e: Throwable) {
            throw SafetyBackupFailedException("SAFETY_BACKUP_FAILED: ${e.message}", e)
        }
        if (backupPath.isNullOrBlank()) {
            throw SafetyBackupFailedException("SAFETY_BACKUP_FAILED: empty backup path")
        }
        logStore?.append("all", "safety_backup", "تم حفظ نسخة أمان محلية ($reasonTag): $backupPath")
        return backupPath
    }

    private data class DownloadedJoinDelta(
        val segments: List<SourcedSyncSegment>,
        val maxSeqByDevice: Map<String, Long>,
        val segmentsDownloaded: Int,
        val corruptFilesSkipped: Int,
        val failedLinesCount: Int,
        val corruptSegmentWarningAr: String?,
        val clockSkewWarningAr: String?,
        val failedReasonByDevice: Map<String, String> = emptyMap(),
        val firstFailureReasonAr: String? = null
    )

    private fun buildRestoredSeqMap(
        meta: CloudStoreMeta,
        deltaBatch: DownloadedJoinDelta
    ): Map<String, Long> {
        val merged = LinkedHashMap<String, Long>()
        for ((dev, cov) in meta.snapshotSeqByDevice) {
            merged[dev] = maxOf(merged[dev] ?: 0L, cov)
        }
        for ((dev, maxSeq) in deltaBatch.maxSeqByDevice) {
            merged[dev] = maxOf(merged[dev] ?: 0L, maxSeq)
        }
        return merged
    }

    private suspend fun getOwnConfirmedUploadedSeq(): Long {
        val localSegSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        val pendingSeg = db.syncDao().getStateValue(SyncStateEntity.KEY_PENDING_UPLOAD_SEGMENT)
            ?.let { PendingUploadSegment.decode(it) }
        return if (pendingSeg != null && pendingSeg.seq == localSegSeq) {
            pendingSeg.previousSeq.coerceAtLeast(0L)
        } else {
            localSegSeq
        }
    }

    private fun verifyRestoreCompleteness(
        deltaBatch: DownloadedJoinDelta,
        restoredSeqByDevice: Map<String, Long>,
        myDeviceId: String,
        previousAppliedByPeer: Map<String, Long>,
        ownUploadedSeq: Long
    ): String? {
        if (deltaBatch.failedReasonByDevice.isNotEmpty()) {
            return deltaBatch.firstFailureReasonAr
                ?: deltaBatch.failedReasonByDevice.values.firstOrNull()
        }
        for ((peerId, prevAppliedSeq) in previousAppliedByPeer) {
            if (peerId == myDeviceId || prevAppliedSeq <= 0L) continue
            val restoredSeq = restoredSeqByDevice[peerId] ?: 0L
            if (restoredSeq < prevAppliedSeq) {
                return "تم إلغاء إعادة المزامنة دون تغيير البيانات المحلية: الملفات المطبّقة سابقاً للجهاز ($peerId) حتى الرقم #$prevAppliedSeq لن تعود كاملة من اللقطة والملفات اللاحقة (المتاح حتى #$restoredSeq)."
            }
        }
        if (ownUploadedSeq > 0L) {
            val ownRestoredSeq = restoredSeqByDevice[myDeviceId] ?: 0L
            if (ownRestoredSeq < ownUploadedSeq) {
                return "تم إلغاء إعادة المزامنة دون تغيير البيانات المحلية: ملفات هذا الجهاز ($myDeviceId) المرفوعة سابقاً حتى الرقم #$ownUploadedSeq لن تعود كاملة من اللقطة والملفات اللاحقة (المتاح حتى #$ownRestoredSeq)."
            }
        }
        return null
    }

    private data class GapInfo(
        val expectedPrevSeq: Long,
        val observedSeq: Long,
        val observedPrevSeq: Long
    )

    private suspend fun fetchPeerReconnectBaseSeq(
        accessToken: String,
        remoteDevId: String,
        keyBytes: ByteArray,
        keyVersion: Int
    ): Long {
        val stateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(remoteDevId)) ?: return 0L
        return runCatching {
            val bytes = retryWithBackoff { transport.downloadFile(accessToken, stateFile.id) }
            val dec = SyncCrypto.decryptEnvelope(keyBytes, bytes, expectedKeyVersion = keyVersion)
            DriveProtocolCodec.decodeRemoteDeviceState(dec.plaintext).reconnectBaseSeq
        }.getOrDefault(0L)
    }

    private suspend fun pullNewSegmentsInternal(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray,
        createSafetyBackup: (suspend () -> String?)? = null,
        forceRepairNow: Boolean = false
    ): PullOutcome {
        val myDeviceId = deviceIdProvider()
        val allLogFiles = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.LOG_SEGMENT_PREFIX)

        val adoptedRefEpoch = db.syncDao().getStateLong(KEY_ADOPTED_REFERENCE_EPOCH, 0L)
        val enforceRefFloor = meta.referenceEpoch > 0L && adoptedRefEpoch >= meta.referenceEpoch

        val grouped = allLogFiles
            .mapNotNull { file ->
                val parsed = DriveProtocolCodec.parseLogSegmentName(file.name) ?: return@mapNotNull null
                if (parsed.deviceId == myDeviceId) return@mapNotNull null
                val refFloor = if (enforceRefFloor) meta.referenceSnapshotSeqByDevice[parsed.deviceId] ?: 0L else 0L
                val appliedSeq = maxOf(getAppliedSeqForDevice(parsed.deviceId), refFloor)
                if (parsed.seq <= appliedSeq) return@mapNotNull null
                Triple(file, parsed.deviceId, parsed.seq)
            }
            .sortedWith(compareBy<Triple<DriveSyncFile, String, Long>>({ it.second }, { it.third }, { it.first.id }))
            .groupBy { it.second to it.third }

        var totalPulled = 0
        var downloadedCount = 0
        var corruptCount = 0
        var failedLinesCount = 0
        var corruptWarningMsg: String? = null
        var missingWarningMsg: String? = null
        var clockSkewMsg: String? = null
        var userInvalidated = false
        val totalAffected = AffectedEntities()
        val blockedDevices = mutableSetOf<String>()
        val gappedDevices = LinkedHashMap<String, GapInfo>()
        val runningAppliedSeq = mutableMapOf<String, Long>()
        val peerReconnectCache = mutableMapOf<String, Long>()
        val preparedSegments = ArrayList<PreparedPullSegment>(grouped.size)
        val skippedSeqUpdates = ArrayList<Pair<String, Long>>()

        // Phase 1: Download & decrypt candidate segments in memory (deduplicated by (deviceId, seq)),
        // checking previousSeq chaining before applying anything.
        for ((devSeqKey, duplicateFiles) in grouped) {
            val (remoteDevId, seq) = devSeqKey
            if (remoteDevId in blockedDevices) {
                continue
            }

            var chosenFile: DriveSyncFile? = null
            var chosenDecrypted: SyncCrypto.DecryptedEnvelope? = null
            var chosenLines: List<SyncLogLine>? = null
            var skippedOldOrSpoofed = false
            var lastCorruptFileName: String? = null
            var lastCorruptErrMsg: String? = null
            var lastFailedLines = 0

            for ((file, _, _) in duplicateFiles) {
                val rawBytes = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
                val decrypted = try {
                    SyncCrypto.decryptEnvelope(keyBytes, rawBytes, expectedKeyVersion = meta.keyVersion)
                } catch (e: WrongKeyVersionException) {
                    if (e.envelopeKeyVersion < meta.keyVersion) {
                        skippedSeqUpdates.add(remoteDevId to seq)
                        runningAppliedSeq[remoteDevId] = maxOf(runningAppliedSeq[remoteDevId] ?: getAppliedSeqForDevice(remoteDevId), seq)
                        skippedOldOrSpoofed = true
                        break
                    }
                    throw e
                } catch (e: CorruptEnvelopeException) {
                    lastCorruptFileName = file.name
                    lastCorruptErrMsg = "تجاهل ملف غير مكتمل/تالف (${file.name}): ${e.message}"
                    lastFailedLines = 1
                    continue
                } catch (e: DecryptionFailedException) {
                    lastCorruptFileName = file.name
                    lastCorruptErrMsg = "تعذر فك تشفير الملف (${file.name}) وستتم إعادة المحاولة لاحقاً"
                    lastFailedLines = 1
                    continue
                }

                if (decrypted.header.deviceId != remoteDevId) {
                    corruptCount++
                    skippedSeqUpdates.add(remoteDevId to seq)
                    runningAppliedSeq[remoteDevId] = maxOf(runningAppliedSeq[remoteDevId] ?: getAppliedSeqForDevice(remoteDevId), seq)
                    skippedOldOrSpoofed = true
                    break
                }

                val parsedResult = parseLinesLogged(decrypted.plaintext, file.name)
                if (parsedResult.failedLineCount > 0) {
                    lastCorruptFileName = file.name
                    lastCorruptErrMsg = null
                    lastFailedLines = parsedResult.failedLineCount
                    continue
                }

                chosenFile = file
                chosenDecrypted = decrypted
                chosenLines = parsedResult.lines
                break
            }

            if (skippedOldOrSpoofed) continue

            if (chosenFile == null || chosenDecrypted == null || chosenLines == null) {
                corruptCount++
                failedLinesCount += if (lastCorruptErrMsg != null) 0 else lastFailedLines
                blockedDevices.add(remoteDevId)
                if (lastCorruptFileName != null) {
                    if (lastCorruptErrMsg != null) {
                        logStore?.append("all", "corrupt_segment_skipped", lastCorruptErrMsg)
                    }
                    corruptWarningMsg = recordCorruptSegmentAlert(lastCorruptFileName, lastFailedLines)
                }
                continue
            }

            // Check previousSeq chaining for new segments (legacy files with previousSeq == null stay accepted)
            val prevSeq = chosenDecrypted.header.previousSeq
            if (prevSeq != null) {
                val baseApplied = runningAppliedSeq[remoteDevId] ?: getAppliedSeqForDevice(remoteDevId)
                var expectedPrev = baseApplied
                if (prevSeq > expectedPrev) {
                    val reconnectBase = peerReconnectCache.getOrPut(remoteDevId) {
                        fetchPeerReconnectBaseSeq(accessToken, remoteDevId, keyBytes, meta.keyVersion)
                    }
                    expectedPrev = maxOf(expectedPrev, reconnectBase)
                }
                if (prevSeq > expectedPrev) {
                    // Missing segment gap detected: block this device and do NOT apply this or subsequent segments!
                    // If a Drive snapshot covers the gap, Phase 4 will resync from it after retries and a safety backup.
                    blockedDevices.add(remoteDevId)
                    gappedDevices[remoteDevId] = GapInfo(
                        expectedPrevSeq = expectedPrev,
                        observedSeq = seq,
                        observedPrevSeq = prevSeq
                    )
                    continue
                }
            }

            runningAppliedSeq[remoteDevId] = maxOf(runningAppliedSeq[remoteDevId] ?: getAppliedSeqForDevice(remoteDevId), seq)
            preparedSegments.add(PreparedPullSegment(chosenFile, remoteDevId, seq, chosenLines))
        }

        // Phase 2: If this batch contains a large number of DELETE operations, create & verify a local safety backup FIRST.
        val incomingDeleteCount = preparedSegments.sumOf { seg ->
            seg.lines.count { line ->
                line.deviceId == seg.remoteDevId &&
                    line.op.equals("DELETE", ignoreCase = true) &&
                    SyncTableRegistry.BY_TABLE_NAME[line.table] != null
            }
        }
        var safetyBackupPath: String? = if (incomingDeleteCount >= LARGE_DELETE_BATCH_THRESHOLD) {
            requireVerifiedSafetyBackup("pre_large_delete_sync", createSafetyBackup)
        } else {
            null
        }

        // Phase 3: Commit skipped old/spoofed sequence markers and apply validated segments (for non-gapped/earlier seqs)
        for ((devId, seq) in skippedSeqUpdates) {
            setAppliedSeqForDevice(devId, seq)
        }

        val deviceIndexMap = meta.devices.associate { it.deviceId to it.deviceIndex }
        val appliedCleanDevices = mutableSetOf<String>()
        for (seg in preparedSegments) {
            for (line in seg.lines) {
                if (line.deviceId != seg.remoteDevId) continue
                val remoteHlc = HlcTimestamp.parse(line.hlc)
                if (remoteHlc != null) {
                    val rec = hlc.receive(remoteHlc)
                    if (rec.clockSkewExceeded) {
                        val minutes = (rec.clockSkewMs / 60_000L).coerceAtLeast(1L)
                        clockSkewMsg = "تم رصد فرق ساعة يقارب $minutes دقيقة مع الجهاز الآخر. تأكد من ضبط التاريخ والوقت تلقائياً."
                        db.syncDao().upsertConflict(
                            SyncConflictEntity(
                                id = "${SyncConflictEntity.TYPE_CLOCK_SKEW}:${seg.remoteDevId}",
                                type = SyncConflictEntity.TYPE_CLOCK_SKEW,
                                entityType = "device",
                                entityId = seg.remoteDevId,
                                titleAr = "تحذير فرق ساعة الجهاز",
                                detailsAr = clockSkewMsg,
                                createdAt = clock(),
                                resolved = false
                            )
                        )
                    }
                }
            }

            val applyRes = applier.applySegmentAtomically(
                lines = seg.lines,
                isSnapshot = false,
                sourceFileName = seg.file.name,
                deviceIndexByDeviceId = deviceIndexMap
            ) { batchRes ->
                if (!batchRes.affected.isEmpty()) {
                    beforeRecomputeInPullHookForTesting?.invoke(seg.remoteDevId, seg.seq)
                    recomputer.recomputeAffectedInCurrentTransaction(batchRes.affected)
                }
                setAppliedSeqForDevice(seg.remoteDevId, seg.seq)
                db.syncDao().resolveConflict("${SyncConflictEntity.TYPE_CORRUPT_SYNC_SEGMENT}:${seg.file.name}")
            }
            appliedCleanDevices.add(seg.remoteDevId)
            totalPulled += applyRes.appliedCount
            if (applyRes.currentUserInvalidated) userInvalidated = true
            totalAffected.productIds.addAll(applyRes.affected.productIds)
            totalAffected.customerIds.addAll(applyRes.affected.customerIds)
            totalAffected.supplierIds.addAll(applyRes.affected.supplierIds)
            totalAffected.accountIds.addAll(applyRes.affected.accountIds)
            totalAffected.saleIds.addAll(applyRes.affected.saleIds)
            totalAffected.purchaseIds.addAll(applyRes.affected.purchaseIds)
            totalAffected.orderIds.addAll(applyRes.affected.orderIds)

            downloadedCount++
        }

        // Clear gap retries, outgoing snapshot requests & auto-resolve missing-segment alerts ONLY for devices that synced without a gap
        for (devId in appliedCleanDevices) {
            if (devId !in gappedDevices) {
                db.syncDao().deleteStateKey("$KEY_GAP_RETRY_PREFIX$devId")
                deleteLocalSnapshotRequest(devId)
                db.syncDao().resolveConflict("${SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT}:$devId")
            }
        }

        // Phase 4: Handle any detected missing-segment gaps (retry, request snapshot from owner if none covers, or snapshot resync after safety backup preserving un-uploaded local outbox)
        if (gappedDevices.isNotEmpty()) {
            var resyncedFromSnapshot = false
            for ((remoteDevId, gap) in gappedDevices) {
                val retryKey = "$KEY_GAP_RETRY_PREFIX$remoteDevId"
                val retries = db.syncDao().getStateLong(retryKey, 0L) + 1L
                db.syncDao().putStateLong(retryKey, retries)

                val snapId = meta.latestSnapshotFileId
                val snapCoversGap = !snapId.isNullOrBlank() &&
                    (meta.snapshotSeqByDevice[remoteDevId] ?: 0L) >= gap.observedPrevSeq

                if (!resyncedFromSnapshot && snapCoversGap && (forceRepairNow || retries >= gapRetryThreshold)) {
                    val snapFileName = DriveProtocolCodec.snapshotFileName(meta.latestSnapshotTime)
                    val parsedSnap = try {
                        val snapBytes = retryWithBackoff { transport.downloadFile(accessToken, snapId!!) }
                        val decryptedSnap = SyncCrypto.decryptEnvelope(keyBytes, snapBytes, expectedKeyVersion = meta.keyVersion)
                        parseLinesLogged(decryptedSnap.plaintext, snapFileName)
                    } catch (e: Exception) {
                        val reason = "تم إلغاء إعادة المزامنة دون تغيير البيانات المحلية: تعذر قراءة أو فك تشفير اللقطة السحابية ($snapFileName): ${e.message ?: e::class.java.simpleName}"
                        missingWarningMsg = reason
                        corruptWarningMsg = reason
                        saveLocalSnapshotRequest(
                            targetDeviceId = remoteDevId,
                            missingAfterSeq = gap.expectedPrevSeq,
                            observedSeq = gap.observedSeq,
                            baseSnapshotFileId = snapId
                        )
                        logStore?.append("all", "gap_snapshot_resync_aborted", reason)
                        db.syncDao().upsertConflict(
                            SyncConflictEntity(
                                id = "${SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT}:$remoteDevId",
                                type = SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT,
                                entityType = "device",
                                entityId = remoteDevId,
                                titleAr = "تعذر إصلاح المزامنة (اللقطة تالفة)",
                                detailsAr = reason,
                                createdAt = clock(),
                                resolved = false
                            )
                        )
                        continue
                    }
                    if (parsedSnap.failedLineCount > 0) {
                        val corruptMsg = recordCorruptSegmentAlert(snapFileName, parsedSnap.failedLineCount)
                        val reason = "تم إلغاء إعادة المزامنة دون تغيير البيانات المحلية: $corruptMsg"
                        corruptWarningMsg = corruptMsg
                        missingWarningMsg = reason
                        saveLocalSnapshotRequest(
                            targetDeviceId = remoteDevId,
                            missingAfterSeq = gap.expectedPrevSeq,
                            observedSeq = gap.observedSeq,
                            baseSnapshotFileId = snapId
                        )
                        logStore?.append("all", "gap_snapshot_resync_aborted", reason)
                        db.syncDao().upsertConflict(
                            SyncConflictEntity(
                                id = "${SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT}:$remoteDevId",
                                type = SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT,
                                entityType = "device",
                                entityId = remoteDevId,
                                titleAr = "تعذر إصلاح المزامنة (اللقطة تالفة)",
                                detailsAr = reason,
                                createdAt = clock(),
                                resolved = false
                            )
                        )
                        continue
                    }

                    // Download & verify ALL post-snapshot segments for ALL devices (including this device itself) BEFORE any backup/wipe
                    val deltaBatch = downloadPostSnapshotSegmentsInMemory(accessToken, meta, keyBytes)
                    val restoredSeqByDevice = buildRestoredSeqMap(meta, deltaBatch)
                    val previousAppliedByPeer = loadAppliedSeqMap()
                    val ownUploadedSeq = getOwnConfirmedUploadedSeq()
                    val abortReason = verifyRestoreCompleteness(
                        deltaBatch = deltaBatch,
                        restoredSeqByDevice = restoredSeqByDevice,
                        myDeviceId = myDeviceId,
                        previousAppliedByPeer = previousAppliedByPeer,
                        ownUploadedSeq = ownUploadedSeq
                    )
                    if (abortReason != null) {
                        corruptCount += deltaBatch.corruptFilesSkipped
                        failedLinesCount += deltaBatch.failedLinesCount
                        if (deltaBatch.corruptSegmentWarningAr != null) {
                            corruptWarningMsg = deltaBatch.corruptSegmentWarningAr
                        }
                        missingWarningMsg = abortReason
                        logStore?.append("all", "gap_snapshot_resync_aborted", abortReason)
                        db.syncDao().upsertConflict(
                            SyncConflictEntity(
                                id = "${SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT}:$remoteDevId",
                                type = SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT,
                                entityType = "device",
                                entityId = remoteDevId,
                                titleAr = "تم إلغاء إصلاح المزامنة لعدم اكتمال الملفات",
                                detailsAr = abortReason,
                                createdAt = clock(),
                                resolved = false
                            )
                        )
                        continue
                    }

                    // Verified complete: take safety backup and resync preserving un-uploaded local outbox
                    val backupPath = requireVerifiedSafetyBackup("pre_gap_snapshot_resync", createSafetyBackup)
                    if (!backupPath.isNullOrBlank()) safetyBackupPath = backupPath

                    val applyRes = applier.resyncFromSnapshotPreservingLocalOutbox(
                        localDeviceId = myDeviceId,
                        snapshotLines = parsedSnap.lines,
                        deltaSegments = deltaBatch.segments,
                        deviceIndexByDeviceId = deviceIndexMap
                    ) {
                        recomputer.recomputeAllInCurrentTransaction()
                    }
                    totalPulled += applyRes.appliedCount
                    if (applyRes.currentUserInvalidated) userInvalidated = true
                    downloadedCount += deltaBatch.segmentsDownloaded + 1

                    // Set appliedSeq strictly to what was actually restored (NO maxOf with old appliedSeq!)
                    db.syncDao().deleteStateByPrefix(KEY_APPLIED_SEQ_PREFIX)
                    for ((dev, restoredSeq) in restoredSeqByDevice) {
                        if (dev != myDeviceId && restoredSeq > 0L) {
                            setAppliedSeqForDevice(dev, restoredSeq)
                        }
                    }
                    db.syncDao().deleteStateKey(retryKey)
                    deleteLocalSnapshotRequest(remoteDevId)
                    resyncedFromSnapshot = true

                    val msg = "كان هناك ملف مزامنة مفقود من الجهاز ($remoteDevId) بعد الرقم ${gap.expectedPrevSeq} (تم استلام #${gap.observedSeq} الذي يحتاج #${gap.observedPrevSeq}). تم حفظ نسخة أمان محلية وإعادة المزامنة من لقطة سحابية تغطي الفجوة دون مسح عملياتك المحلية غير المرفوعة."
                    missingWarningMsg = msg
                    logStore?.append("all", "gap_snapshot_resync", msg)
                    db.syncDao().upsertConflict(
                        SyncConflictEntity(
                            id = "${SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT}:$remoteDevId",
                            type = SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT,
                            entityType = "device",
                            entityId = remoteDevId,
                            titleAr = "تمت إعادة المزامنة بعد فقدان ملف",
                            detailsAr = msg,
                            createdAt = clock(),
                            resolved = false
                        )
                    )
                } else if (!snapCoversGap) {
                    saveLocalSnapshotRequest(
                        targetDeviceId = remoteDevId,
                        missingAfterSeq = gap.expectedPrevSeq,
                        observedSeq = gap.observedSeq,
                        baseSnapshotFileId = meta.latestSnapshotFileId
                    )
                    val msg = "يوجد ملف مزامنة مفقود من الجهاز ($remoteDevId) بين #${gap.expectedPrevSeq} و#${gap.observedSeq} ولا توجد لقطة سحابية تغطيه حالياً. تم إرسال طلب لقطة جديدة للجهاز صاحب الملف ليُنشئها تلقائياً عند اتصاله."
                    missingWarningMsg = msg
                    logStore?.append("all", "missing_segment_snapshot_requested", msg)
                    db.syncDao().upsertConflict(
                        SyncConflictEntity(
                            id = "${SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT}:$remoteDevId",
                            type = SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT,
                            entityType = "device",
                            entityId = remoteDevId,
                            titleAr = "ملف مزامنة مفقود (تم طلب لقطة من الجهاز)",
                            detailsAr = msg,
                            createdAt = clock(),
                            resolved = false
                        )
                    )
                } else {
                    deleteLocalSnapshotRequest(remoteDevId)
                    val msg = "يوجد ملف مزامنة مفقود من الجهاز ($remoteDevId) بين #${gap.expectedPrevSeq} و#${gap.observedSeq} (المحاولة $retries من $gapRetryThreshold). توجد لقطة تغطي الفجوة — يمكنك الضغط على «إصلاح المزامنة» الآن."
                    missingWarningMsg = msg
                    logStore?.append("all", "missing_segment_blocked", msg)
                    db.syncDao().upsertConflict(
                        SyncConflictEntity(
                            id = "${SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT}:$remoteDevId",
                            type = SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT,
                            entityType = "device",
                            entityId = remoteDevId,
                            titleAr = "ملف مزامنة مفقود (جاري الانتظار)",
                            detailsAr = msg,
                            createdAt = clock(),
                            resolved = false
                        )
                    )
                }
            }
        }

        return PullOutcome(
            pulledRecords = totalPulled,
            segmentsDownloaded = downloadedCount,
            corruptFilesSkipped = corruptCount,
            failedLinesCount = failedLinesCount,
            corruptSegmentWarningAr = corruptWarningMsg,
            missingSegmentWarningAr = missingWarningMsg,
            clockSkewWarningAr = clockSkewMsg,
            currentUserInvalidated = userInvalidated,
            safetyBackupPath = safetyBackupPath
        )
    }

    private suspend fun downloadPostSnapshotSegmentsInMemory(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray
    ): DownloadedJoinDelta {
        val allLogFiles = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.LOG_SEGMENT_PREFIX)
        val grouped = allLogFiles
            .mapNotNull { file ->
                val parsed = DriveProtocolCodec.parseLogSegmentName(file.name) ?: return@mapNotNull null
                val snapCov = meta.snapshotSeqByDevice[parsed.deviceId] ?: 0L
                if (parsed.seq <= snapCov) return@mapNotNull null
                Triple(file, parsed.deviceId, parsed.seq)
            }
            .sortedWith(compareBy<Triple<DriveSyncFile, String, Long>>({ it.second }, { it.third }, { it.first.id }))
            .groupBy { it.second to it.third }

        val segments = ArrayList<SourcedSyncSegment>()
        val maxSeqByDevice = LinkedHashMap<String, Long>()
        val blockedDevices = mutableSetOf<String>()
        val failedReasonByDevice = LinkedHashMap<String, String>()
        val runningApplied = mutableMapOf<String, Long>()
        var downloadedCount = 0
        var corruptFilesSkipped = 0
        var failedLinesCount = 0
        var corruptWarningMsg: String? = null
        var firstFailureReason: String? = null

        for ((devSeqKey, duplicateFiles) in grouped) {
            val (remoteDevId, seq) = devSeqKey
            if (remoteDevId in blockedDevices) continue

            val expectedPrev = maxOf(runningApplied[remoteDevId] ?: 0L, meta.snapshotSeqByDevice[remoteDevId] ?: 0L)
            var chosenFile: DriveSyncFile? = null
            var chosenLines: List<SyncLogLine>? = null
            var lastCorruptName: String? = null
            var lastFailedLines = 0
            var lastFailureDetail: String? = null
            var sawGapPrevSeq: Long? = null

            // Try EVERY duplicate copy for (deviceId, seq), never just duplicateFiles.first()
            for ((file, _, _) in duplicateFiles) {
                val rawBytes = try {
                    retryWithBackoff { transport.downloadFile(accessToken, file.id) }
                } catch (e: Exception) {
                    lastCorruptName = file.name
                    lastFailedLines = 1
                    lastFailureDetail = "تعذر تحميل الملف (${file.name}): ${e.message ?: e::class.java.simpleName}"
                    continue
                }
                val decrypted = try {
                    SyncCrypto.decryptEnvelope(keyBytes, rawBytes, expectedKeyVersion = meta.keyVersion)
                } catch (e: WrongKeyVersionException) {
                    if (e.envelopeKeyVersion < meta.keyVersion) {
                        lastCorruptName = file.name
                        lastFailedLines = 1
                        lastFailureDetail = "الملف (${file.name}) مشفّر بمفتاح قديم (v${e.envelopeKeyVersion}) وغير مغطّى باللقطة الحالية"
                        continue
                    }
                    throw e
                } catch (e: CorruptEnvelopeException) {
                    lastCorruptName = file.name
                    lastFailedLines = 1
                    lastFailureDetail = "ملف تالف أو غير مكتمل (${file.name}): ${e.message}"
                    continue
                } catch (e: DecryptionFailedException) {
                    lastCorruptName = file.name
                    lastFailedLines = 1
                    lastFailureDetail = "تعذر فك تشفير الملف (${file.name})"
                    continue
                }
                if (decrypted.header.deviceId != remoteDevId) {
                    lastCorruptName = file.name
                    lastFailedLines = 1
                    lastFailureDetail = "عدم تطابق معرّف الجهاز داخل الملف (${file.name})"
                    continue
                }
                val parsed = parseLinesLogged(decrypted.plaintext, file.name)
                if (parsed.failedLineCount > 0) {
                    lastCorruptName = file.name
                    lastFailedLines = parsed.failedLineCount
                    lastFailureDetail = "يحتوي الملف (${file.name}) على ${parsed.failedLineCount} سطر تالف"
                    continue
                }
                val prevSeq = decrypted.header.previousSeq
                if (prevSeq != null && prevSeq > expectedPrev) {
                    sawGapPrevSeq = prevSeq
                    lastCorruptName = file.name
                    lastFailureDetail = "يوجد ملف مفقود للجهاز ($remoteDevId) بين #$expectedPrev و#$seq (الملف يطلب #$prevSeq)"
                    continue
                }
                if (prevSeq == null && seq > expectedPrev + 1L) {
                    sawGapPrevSeq = seq - 1L
                    lastCorruptName = file.name
                    lastFailureDetail = "يوجد ملف مفقود للجهاز ($remoteDevId) بين #$expectedPrev و#$seq"
                    continue
                }
                chosenFile = file
                chosenLines = parsed.lines
                break
            }

            if (chosenFile == null || chosenLines == null) {
                blockedDevices.add(remoteDevId)
                val reason = if (sawGapPrevSeq != null) {
                    "تم إلغاء إعادة المزامنة دون تغيير البيانات المحلية: ${lastFailureDetail ?: "فجوة في ملفات الجهاز ($remoteDevId) بعد #$expectedPrev"}"
                } else {
                    corruptFilesSkipped++
                    failedLinesCount += lastFailedLines
                    if (lastCorruptName != null) {
                        corruptWarningMsg = recordCorruptSegmentAlert(lastCorruptName, lastFailedLines)
                    }
                    "تم إلغاء إعادة المزامنة دون تغيير البيانات المحلية: تعذّر التحقق من كل نسخ الملف (${lastCorruptName ?: "$remoteDevId#$seq"}): ${lastFailureDetail ?: "ملف غير صالح"}"
                }
                failedReasonByDevice[remoteDevId] = reason
                if (firstFailureReason == null) firstFailureReason = reason
                continue
            }

            runningApplied[remoteDevId] = maxOf(runningApplied[remoteDevId] ?: 0L, seq)
            segments.add(SourcedSyncSegment(fileName = chosenFile.name, lines = chosenLines))
            maxSeqByDevice[remoteDevId] = maxOf(maxSeqByDevice[remoteDevId] ?: 0L, seq)
            downloadedCount++
        }

        return DownloadedJoinDelta(
            segments = segments,
            maxSeqByDevice = maxSeqByDevice,
            segmentsDownloaded = downloadedCount,
            corruptFilesSkipped = corruptFilesSkipped,
            failedLinesCount = failedLinesCount,
            corruptSegmentWarningAr = corruptWarningMsg,
            clockSkewWarningAr = null,
            failedReasonByDevice = failedReasonByDevice,
            firstFailureReasonAr = firstFailureReason
        )
    }

    private data class PushOutcome(
        val pushedRecords: Int,
        val segmentsUploaded: Int,
        val collisionRecovered: Boolean = false
    )

    private class SegmentSeqCollisionException(
        val collidingSeq: Long,
        message: String
    ) : IllegalStateException(message)

    private data class PendingUploadSegment(
        val seq: Long,
        val previousSeq: Long,
        val maxOutboxSeq: Long,
        val plainSha256: String,
        val plainGzipB64: String,
        val lineCount: Int
    ) {
        fun encode(): String = JSONObject().apply {
            put("seq", seq)
            put("previousSeq", previousSeq)
            put("maxOutboxSeq", maxOutboxSeq)
            put("sha256", plainSha256)
            put("plainGzipB64", plainGzipB64)
            put("lineCount", lineCount)
        }.toString()

        companion object {
            fun decode(raw: String): PendingUploadSegment? = runCatching {
                val o = JSONObject(raw)
                PendingUploadSegment(
                    seq = o.getLong("seq"),
                    previousSeq = o.optLong("previousSeq", 0L),
                    maxOutboxSeq = o.getLong("maxOutboxSeq"),
                    plainSha256 = o.getString("sha256"),
                    plainGzipB64 = o.getString("plainGzipB64"),
                    lineCount = o.optInt("lineCount", 0)
                )
            }.getOrNull()
        }
    }

    private suspend fun pushPendingOutboxInternal(
        accessToken: String,
        keyBytes: ByteArray,
        keyVersion: Int
    ): PushOutcome {
        val myDeviceId = deviceIdProvider()
        var totalPushed = 0
        var totalSegments = 0
        var collisionRecovered = false
        var collisionRetries = 0

        while (true) {
            // 1) If a segment number was already reserved before an interruption/lost response,
            //    ALWAYS finish uploading THAT EXACT frozen segment first (never mix new local edits into it).
            val savedRaw = db.syncDao().getStateValue(SyncStateEntity.KEY_PENDING_UPLOAD_SEGMENT)
            val savedPending = savedRaw?.let { PendingUploadSegment.decode(it) }
            if (savedPending != null) {
                try {
                    uploadReservedSegment(accessToken, keyBytes, keyVersion, myDeviceId, savedPending, checkExistingFirst = true)
                    totalPushed += savedPending.lineCount
                    totalSegments++
                    continue
                } catch (e: SegmentSeqCollisionException) {
                    collisionRetries++
                    if (collisionRetries > MAX_COLLISION_RETRIES) throw e
                    reallocateCollidingReservedSegment(accessToken, keyBytes, keyVersion, myDeviceId, savedPending, e)
                    collisionRecovered = true
                    continue
                }
            }

            // 2) Otherwise read pending outbox changes and reserve a new segment atomically BEFORE uploading.
            val batch = db.syncDao().getPendingOutboxBatch(MAX_OUTBOX_BATCH_SIZE)
            if (batch.isEmpty()) break

            val maxSeq = batch.maxOf { it.seq }
            val dedup = LinkedHashMap<Pair<String, String>, com.example.data.model.SyncOutboxEntity>()
            for (item in batch) {
                dedup[item.tableName to item.entityId] = item
            }

            val lines = ArrayList<SyncLogLine>(dedup.size)
            for (item in dedup.values) {
                if (SyncTableRegistry.BY_TABLE_NAME[item.tableName] == null) continue

                val tickHlc = hlc.tick().encode()
                if (item.opType == "DELETE") {
                    val deleteTs = db.syncDao().getTombstone(item.tableName, item.entityId)?.deletedAt ?: item.createdAt
                    lines.add(
                        SyncLogLine(
                            table = item.tableName,
                            id = item.entityId,
                            op = "DELETE",
                            hlc = tickHlc,
                            deviceId = myDeviceId,
                            updatedAt = deleteTs,
                            payload = null
                        )
                    )
                } else {
                    val payload = applier.readRowForUpload(item.tableName, item.entityId) ?: continue
                    val ts = payload.optLong("updatedAt", item.createdAt).takeIf { it > 0L } ?: item.createdAt
                    val originHlc: String? = when (item.tableName) {
                        SyncTableRegistry.TABLE_SALES,
                        SyncTableRegistry.TABLE_RETURNS -> {
                            val originTs = payload.optLong("createdAt", item.createdAt).takeIf { it > 0L } ?: item.createdAt
                            resolveOrRecordLocalOriginHlc(item.tableName, item.entityId, originTs, myDeviceId)
                        }
                        SyncTableRegistry.TABLE_ORDER_SHIPMENTS -> {
                            val originTs = payload.optLong("updatedAt", item.createdAt).takeIf { it > 0L } ?: item.createdAt
                            resolveOrRecordLocalOriginHlc(item.tableName, item.entityId, originTs, myDeviceId)
                        }
                        SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS -> {
                            if (item.entityId.startsWith("tx_ord_del_") || item.entityId.startsWith("tx_ord_ship_")) {
                                val originTs = payload.optLong("date", item.createdAt).takeIf { it > 0L } ?: item.createdAt
                                resolveOrRecordLocalOriginHlc(item.tableName, item.entityId, originTs, myDeviceId)
                            } else null
                        }
                        SyncTableRegistry.TABLE_EXPENSES -> {
                            if (item.entityId.startsWith("exp_ord_ship_")) {
                                val originTs = payload.optLong("date", item.createdAt).takeIf { it > 0L } ?: item.createdAt
                                resolveOrRecordLocalOriginHlc(item.tableName, item.entityId, originTs, myDeviceId)
                            } else null
                        }
                        SyncTableRegistry.TABLE_CUSTOMER_LEDGER -> {
                            if (item.entityId.startsWith("cl_ord_del_")) {
                                val originTs = payload.optLong("date", item.createdAt).takeIf { it > 0L } ?: item.createdAt
                                resolveOrRecordLocalOriginHlc(item.tableName, item.entityId, originTs, myDeviceId)
                            } else null
                        }
                        else -> null
                    }
                    lines.add(
                        SyncLogLine(
                            table = item.tableName,
                            id = item.entityId,
                            op = item.opType,
                            hlc = tickHlc,
                            deviceId = myDeviceId,
                            updatedAt = ts,
                            payload = payload,
                            originHlc = originHlc
                        )
                    )
                }
            }

            if (lines.isEmpty()) {
                db.syncDao().markOutboxUploadedUpTo(maxSeq)
                db.syncDao().pruneUploadedOutboxUpTo(maxSeq)
                continue
            }

            val plainBytes = lines.joinToString("\n") { it.toJsonLine() }.toByteArray(Charsets.UTF_8)
            val plainSha256 = SyncCrypto.sha256Hex(plainBytes)
            val plainGzipB64 = Base64.encodeToString(gzipBytes(plainBytes), Base64.NO_WRAP)

            // Reserve & persist segment seq + frozen payload ATOMICALLY before touching Drive!
            val reserved = db.withTransaction {
                val prevSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
                val nextSeq = prevSeq + 1L
                val pending = PendingUploadSegment(
                    seq = nextSeq,
                    previousSeq = prevSeq,
                    maxOutboxSeq = maxSeq,
                    plainSha256 = plainSha256,
                    plainGzipB64 = plainGzipB64,
                    lineCount = lines.size
                )
                db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, nextSeq)
                db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_PENDING_UPLOAD_SEGMENT, pending.encode()))
                pending
            }

            try {
                uploadReservedSegment(accessToken, keyBytes, keyVersion, myDeviceId, reserved, checkExistingFirst = true)
                totalPushed += reserved.lineCount
                totalSegments++
            } catch (e: SegmentSeqCollisionException) {
                collisionRetries++
                if (collisionRetries > MAX_COLLISION_RETRIES) throw e
                reallocateCollidingReservedSegment(accessToken, keyBytes, keyVersion, myDeviceId, reserved, e)
                collisionRecovered = true
            }
        }

        return PushOutcome(
            pushedRecords = totalPushed,
            segmentsUploaded = totalSegments,
            collisionRecovered = collisionRecovered
        )
    }

    private suspend fun reallocateCollidingReservedSegment(
        accessToken: String,
        keyBytes: ByteArray,
        keyVersion: Int,
        myDeviceId: String,
        collidingPending: PendingUploadSegment,
        error: SegmentSeqCollisionException
    ) {
        val maxRemoteSeq = resolveMaxExistingSeqOnDrive(accessToken, keyBytes, keyVersion, myDeviceId)
        val newPending = db.withTransaction {
            val currentLocalSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
            val newSeq = maxOf(collidingPending.seq, maxRemoteSeq, currentLocalSeq) + 1L
            val newPrevSeq = maxRemoteSeq
            val updated = collidingPending.copy(seq = newSeq, previousSeq = newPrevSeq)
            db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, newSeq)
            db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_PENDING_UPLOAD_SEGMENT, updated.encode()))
            val msg = "تم رصد تصادم في رقم ملف المزامنة #${error.collidingSeq} (محتوى مختلف على Google Drive). لم يُكتب فوق الملف القديم، وتم حجز الرقم الجديد #$newSeq (بعد #$newPrevSeq) ورفع نفس العمليات المحجوزة بأمان."
            db.syncDao().upsertConflict(
                SyncConflictEntity(
                    id = "${SyncConflictEntity.TYPE_SEGMENT_SEQ_COLLISION}:$myDeviceId:${error.collidingSeq}",
                    type = SyncConflictEntity.TYPE_SEGMENT_SEQ_COLLISION,
                    entityType = "device",
                    entityId = myDeviceId,
                    titleAr = "تم حل تصادم رقم ملف مزامنة تلقائياً",
                    detailsAr = msg,
                    createdAt = clock(),
                    resolved = false
                )
            )
            updated
        }
        logStore?.append(
            table = "all",
            operation = "segment_seq_collision_recovered",
            result = "تم نقل المحتوى المحجوز من #${error.collidingSeq} إلى #${newPending.seq} (prev=#${newPending.previousSeq})"
        )
    }

    private suspend fun uploadReservedSegment(
        accessToken: String,
        keyBytes: ByteArray,
        keyVersion: Int,
        myDeviceId: String,
        reserved: PendingUploadSegment,
        checkExistingFirst: Boolean
    ) {
        val fileName = DriveProtocolCodec.logSegmentFileName(myDeviceId, reserved.seq)
        val plainBytes = gunzipBytes(Base64.decode(reserved.plainGzipB64, Base64.NO_WRAP))

        suspend fun alreadyUploadedWithSameContent(): Boolean {
            val existing = findFileByExactName(accessToken, fileName) ?: return false
            val remoteBytes = retryWithBackoff { transport.downloadFile(accessToken, existing.id) }
            val decrypted = runCatching {
                SyncCrypto.decryptEnvelope(keyBytes, remoteBytes, expectedKeyVersion = keyVersion)
            }.getOrNull() ?: return false
            val remoteSha = SyncCrypto.sha256Hex(decrypted.plaintext)
            if (remoteSha.equals(reserved.plainSha256, ignoreCase = true)) {
                return true
            }
            throw SegmentSeqCollisionException(
                collidingSeq = reserved.seq,
                message = "SEGMENT_SEQ_COLLISION: $fileName already exists on Drive with different content"
            )
        }

        var confirmed = false
        if (checkExistingFirst) {
            confirmed = alreadyUploadedWithSameContent()
        }

        if (!confirmed) {
            val encBytes = SyncCrypto.encryptEnvelope(
                keyBytes = keyBytes,
                plaintext = plainBytes,
                keyVersion = keyVersion,
                deviceId = myDeviceId,
                seq = reserved.seq,
                payloadType = "SEGMENT",
                previousSeq = reserved.previousSeq
            )
            var attempt = 0
            var delayMs = retryBaseDelayMs
            while (!confirmed) {
                try {
                    if (attempt > 0 && alreadyUploadedWithSameContent()) {
                        confirmed = true
                        break
                    }
                    transport.uploadFile(
                        accessToken = accessToken,
                        name = fileName,
                        mimeType = DriveProtocolCodec.MIME_MSYNC,
                        bytes = encBytes
                    )
                    confirmed = true
                } catch (e: DriveApiException) {
                    attempt++
                    if (!e.isRetryable || attempt >= MAX_BACKOFF_ATTEMPTS) throw e
                    if (delayMs > 0L) delay(delayMs)
                    delayMs = (delayMs * 2L).coerceAtMost(30_000L)
                }
            }
        }

        db.withTransaction {
            val currentSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
            if (reserved.seq > currentSeq) {
                db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, reserved.seq)
            }
            db.syncDao().markOutboxUploadedUpTo(reserved.maxOutboxSeq)
            db.syncDao().pruneUploadedOutboxUpTo(reserved.maxOutboxSeq)
            db.syncDao().deleteStateKey(SyncStateEntity.KEY_PENDING_UPLOAD_SEGMENT)
        }
    }

    private suspend fun resolveOrRecordLocalOriginHlc(
        tableName: String,
        entityId: String,
        originTsMs: Long,
        myDeviceId: String
    ): String {
        val stateKey = "${SyncLocalApplier.ORIGIN_META_PREFIX}$tableName:$entityId"
        val existing = db.syncDao().getStateValue(stateKey)
        if (!existing.isNullOrBlank()) {
            val sep = existing.indexOf('|')
            if (sep > 0) {
                val parsed = existing.substring(0, sep)
                if (HlcTimestamp.parse(parsed) != null) return parsed
            }
        }
        val encoded = HlcTimestamp(
            physicalMs = originTsMs.coerceAtLeast(0L),
            counter = 0,
            deviceId = myDeviceId
        ).encode()
        db.syncDao().putState(SyncStateEntity(stateKey, "$encoded|$myDeviceId"))
        return encoded
    }

    private data class SnapshotGcOutcome(
        val updatedMeta: CloudStoreMeta,
        val deletedSegments: Int
    )

    private suspend fun createSnapshotAndSafeGc(
        accessToken: String,
        metaFileId: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray,
        runSafeGc: Boolean = true,
        targetProtocolVersion: Int? = null
    ): SnapshotGcOutcome {
        val myDeviceId = deviceIdProvider()
        val now = clock()
        val snapHlc = hlc.tick().encode()

        val snapshotLines = applier.exportFullSnapshotLines(myDeviceId, snapHlc)
        val snapshotPlain = snapshotLines.joinToString("\n") { it.toJsonLine() }.toByteArray(Charsets.UTF_8)
        val snapshotEnc = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = snapshotPlain,
            keyVersion = meta.keyVersion,
            deviceId = myDeviceId,
            seq = 0L,
            payloadType = "SNAPSHOT"
        )
        val snapFile = retryWithBackoff {
            transport.uploadFile(
                accessToken = accessToken,
                name = DriveProtocolCodec.snapshotFileName(now),
                mimeType = DriveProtocolCodec.MIME_MSYNC,
                bytes = snapshotEnc
            )
        }

        val updatedMeta = meta.copy(
            protocolVersion = targetProtocolVersion ?: meta.protocolVersion,
            latestSnapshotFileId = snapFile.id,
            latestSnapshotTime = now,
            latestSnapshotHlc = snapHlc,
            snapshotSeqByDevice = computeSnapshotSeqCoverage(meta, myDeviceId)
        )
        retryWithBackoff {
            transport.uploadFile(
                accessToken = accessToken,
                name = DriveProtocolCodec.STORE_META_FILE_NAME,
                mimeType = DriveProtocolCodec.MIME_JSON,
                bytes = DriveProtocolCodec.encodeStoreMeta(updatedMeta),
                existingFileId = metaFileId
            )
        }

        if (!runSafeGc) {
            return SnapshotGcOutcome(updatedMeta = updatedMeta, deletedSegments = 0)
        }

        // Load active (non-removed) device states first so we know whether any active device
        // has not yet adopted the current reference snapshot.
        val allPeers = updatedMeta.devices.filterNot { it.deviceId in updatedMeta.removedDevices }
        val deviceStates = mutableMapOf<String, RemoteDeviceState>()
        for (dev in allPeers) {
            val stateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(dev.deviceId)) ?: continue
            runCatching {
                val bytes = transport.downloadFile(accessToken, stateFile.id)
                val dec = SyncCrypto.decryptEnvelope(keyBytes, bytes, expectedKeyVersion = updatedMeta.keyVersion)
                deviceStates[dev.deviceId] = DriveProtocolCodec.decodeRemoteDeviceState(dec.plaintext)
            }
        }
        val retainReference = shouldRetainReferenceFiles(updatedMeta, deviceStates, now)
        val refProtectedIds = if (retainReference && !updatedMeta.referenceSnapshotFileId.isNullOrBlank()) {
            setOf(updatedMeta.referenceSnapshotFileId)
        } else {
            emptySet()
        }

        // After store_meta.json commits the new snapshot, prune old snapshots keeping the newest 2
        // plus any reference snapshot still within its retention window.
        pruneOldSnapshotsKeepingLatest(
            accessToken = accessToken,
            keepCount = MAX_RETAINED_SNAPSHOTS,
            protectedFileId = snapFile.id,
            extraProtectedFileIds = refProtectedIds
        )

        // Safe Garbage Collection: delete old log_<dev>_<seq>.msync ONLY if ALL active (non-removed) peer devices
        // (other than <dev>) have confirmed lastAppliedSeqByDevice[<dev>] >= <seq>, AND the segment is not
        // required by a lagging device that has not yet adopted the current reference snapshot.
        var deleted = 0
        if (deviceStates.size == allPeers.size) {
            val allLogs = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.LOG_SEGMENT_PREFIX)
            for (file in allLogs) {
                val parsed = DriveProtocolCodec.parseLogSegmentName(file.name) ?: continue
                if (retainReference) {
                    val refSeq = updatedMeta.referenceSnapshotSeqByDevice[parsed.deviceId] ?: 0L
                    if (parsed.seq > refSeq) continue
                }
                val otherPeers = allPeers.filter { it.deviceId != parsed.deviceId }
                val allConfirmed = otherPeers.all { other ->
                    val applied = deviceStates[other.deviceId]?.lastAppliedSeqByDevice?.get(parsed.deviceId) ?: 0L
                    applied >= parsed.seq
                }
                if (allConfirmed) {
                    runCatching {
                        transport.deleteFile(accessToken, file.id)
                        deleted++
                    }
                }
            }
        }

        return SnapshotGcOutcome(updatedMeta = updatedMeta, deletedSegments = deleted)
    }

    private suspend fun uploadDeviceState(
        accessToken: String,
        keyBytes: ByteArray,
        keyVersion: Int,
        state: RemoteDeviceState,
        existingFileId: String?
    ) {
        val plain = DriveProtocolCodec.encodeRemoteDeviceState(state)
        val enc = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = plain,
            keyVersion = keyVersion,
            deviceId = state.deviceId,
            seq = state.lastUploadedSeq,
            payloadType = "DEVICE_STATE"
        )
        retryWithBackoff {
            transport.uploadFile(
                accessToken = accessToken,
                name = DriveProtocolCodec.deviceStateFileName(state.deviceId),
                mimeType = DriveProtocolCodec.MIME_MSYNC,
                bytes = enc,
                existingFileId = existingFileId
            )
        }
    }

    private suspend fun resolveMaxExistingSeqOnDrive(
        accessToken: String,
        keyBytes: ByteArray,
        keyVersion: Int,
        myDeviceId: String
    ): Long {
        var maxSeq = 0L
        val logFiles = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.LOG_SEGMENT_PREFIX)
        for (file in logFiles) {
            val parsed = DriveProtocolCodec.parseLogSegmentName(file.name) ?: continue
            if (parsed.deviceId == myDeviceId) {
                maxSeq = maxOf(maxSeq, parsed.seq)
            }
        }
        val stateFiles = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.DEVICE_STATE_PREFIX)
        for (file in stateFiles) {
            runCatching {
                val bytes = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
                val dec = SyncCrypto.decryptEnvelope(keyBytes, bytes, expectedKeyVersion = keyVersion)
                val st = DriveProtocolCodec.decodeRemoteDeviceState(dec.plaintext)
                if (st.deviceId == myDeviceId) {
                    maxSeq = maxOf(maxSeq, st.lastUploadedSeq)
                } else {
                    st.lastAppliedSeqByDevice[myDeviceId]?.let { applied ->
                        maxSeq = maxOf(maxSeq, applied)
                    }
                }
            }
        }
        return maxSeq
    }

    private suspend fun resolveMaxLocalSegmentSeq(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray,
        myDeviceId: String
    ): Long {
        val localMax = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        val remoteMax = resolveMaxExistingSeqOnDrive(accessToken, keyBytes, meta.keyVersion, myDeviceId)
        return maxOf(localMax, remoteMax)
    }

    // --- Local stats & cursor helpers ---

    suspend fun getTableStats(): List<SyncTableStats> = withContext(Dispatchers.IO) {
        val sqliteDb = db.openHelper.readableDatabase
        val stats = ArrayList<SyncTableStats>(SyncTableRegistry.ALL_TABLES.size)
        for (spec in SyncTableRegistry.ALL_TABLES) {
            var localCount = 0
            sqliteDb.query("SELECT COUNT(*) FROM `${spec.tableName}`").use { c ->
                if (c.moveToFirst()) localCount = c.getInt(0)
            }
            val pending = db.syncDao().countPendingOutboxForTable(spec.tableName)
            stats.add(
                SyncTableStats(
                    tableName = spec.tableName,
                    labelAr = spec.labelAr,
                    kind = spec.kind,
                    localCount = localCount,
                    pendingUploadCount = pending
                )
            )
        }
        stats
    }

    suspend fun countTotalPendingOutbox(): Int = withContext(Dispatchers.IO) {
        db.syncDao().countPendingOutbox()
    }

    private suspend fun getAppliedSeqForDevice(remoteDeviceId: String): Long =
        db.syncDao().getStateLong("$KEY_APPLIED_SEQ_PREFIX$remoteDeviceId", 0L)

    private suspend fun setAppliedSeqForDevice(remoteDeviceId: String, seq: Long) {
        db.syncDao().putStateLong("$KEY_APPLIED_SEQ_PREFIX$remoteDeviceId", seq)
    }

    private suspend fun loadAppliedSeqMap(): Map<String, Long> = withContext(Dispatchers.IO) {
        val map = mutableMapOf<String, Long>()
        db.openHelper.readableDatabase.query(
            "SELECT `key`, `value` FROM `sync_state` WHERE `key` LIKE ?",
            arrayOf("$KEY_APPLIED_SEQ_PREFIX%")
        ).use { c ->
            while (c.moveToNext()) {
                val devId = c.getString(0).removePrefix(KEY_APPLIED_SEQ_PREFIX)
                val seq = c.getString(1).toLongOrNull() ?: 0L
                map[devId] = seq
            }
        }
        map
    }

    private suspend fun findFileByExactName(accessToken: String, exactName: String): DriveSyncFile? {
        val files = listAllFilesWithPrefix(accessToken, exactName)
        return files.firstOrNull { it.name == exactName }
    }

    private suspend fun listAllFilesWithPrefix(accessToken: String, prefix: String): List<DriveSyncFile> {
        val all = mutableListOf<DriveSyncFile>()
        var token: String? = null
        do {
            val page = retryWithBackoff {
                transport.listFiles(accessToken = accessToken, namePrefix = prefix, pageToken = token)
            }
            all.addAll(page.files)
            token = page.nextPageToken
        } while (!token.isNullOrBlank())
        return all
    }

    private suspend fun deleteFilesWithPrefix(accessToken: String, prefix: String) {
        val files = listAllFilesWithPrefix(accessToken, prefix)
        for (file in files) {
            runCatching {
                retryWithBackoff { transport.deleteFile(accessToken, file.id) }
            }
        }
    }

    private suspend fun <T> retryWithBackoff(
        maxAttempts: Int = MAX_BACKOFF_ATTEMPTS,
        block: suspend () -> T
    ): T {
        var attempt = 0
        var delayMs = retryBaseDelayMs
        while (true) {
            try {
                return block()
            } catch (e: DriveApiException) {
                attempt++
                if (!e.isRetryable || attempt >= maxAttempts) throw e
                if (delayMs > 0L) delay(delayMs)
                delayMs = (delayMs * 2L).coerceAtMost(30_000L)
            }
        }
    }

    private suspend fun pruneOldSnapshotsKeepingLatest(
        accessToken: String,
        keepCount: Int = MAX_RETAINED_SNAPSHOTS,
        protectedFileId: String? = null,
        extraProtectedFileIds: Set<String> = emptySet()
    ): Int {
        val safeKeep = keepCount.coerceAtLeast(1)
        val snapshots = runCatching {
            listAllFilesWithPrefix(accessToken, DriveProtocolCodec.SNAPSHOT_PREFIX)
                .filter { it.name.startsWith(DriveProtocolCodec.SNAPSHOT_PREFIX) && it.name.endsWith(".msync") }
        }.getOrNull() ?: return 0

        if (snapshots.size <= safeKeep) return 0

        val protectedSet = buildSet {
            if (!protectedFileId.isNullOrBlank()) add(protectedFileId)
            extraProtectedFileIds.filterTo(this) { it.isNotBlank() }
        }
        val sortedNewestFirst = snapshots.sortedWith(
            compareByDescending<DriveSyncFile> { file ->
                if (!protectedFileId.isNullOrBlank() && file.id == protectedFileId) 1 else 0
            }.thenByDescending { file ->
                DriveProtocolCodec.parseSnapshotTimestamp(file.name) ?: Long.MIN_VALUE
            }.thenByDescending { file ->
                file.modifiedTime
            }.thenByDescending { file ->
                file.name
            }
        )

        var deleted = 0
        for (oldSnapshot in sortedNewestFirst.drop(safeKeep)) {
            if (oldSnapshot.id in protectedSet) continue
            runCatching {
                transport.deleteFile(accessToken, oldSnapshot.id)
                deleted++
            }
        }
        return deleted
    }

    private suspend fun computeSnapshotSeqCoverage(
        meta: CloudStoreMeta,
        myDeviceId: String
    ): Map<String, Long> {
        val merged = LinkedHashMap<String, Long>()
        merged.putAll(meta.snapshotSeqByDevice)
        val applied = loadAppliedSeqMap()
        for ((dev, seq) in applied) {
            merged[dev] = maxOf(merged[dev] ?: 0L, seq)
        }
        val mySeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        merged[myDeviceId] = maxOf(merged[myDeviceId] ?: 0L, mySeq)
        return merged
    }

    /**
     * حساب ملخص التطابق المحلي لهذا الجهاز (مبيعات، مرتجعات، تحصيلات، مخزون الأصناف، أرصدة العملاء، أرصدة الحسابات).
     */
    suspend fun computeLocalParitySummary(): DeviceParitySummary = withContext(Dispatchers.IO) {
        val sqlDb = db.openHelper.readableDatabase
        var salesCount = 0
        var salesTotal = 0.0
        sqlDb.query("SELECT COUNT(*), COALESCE(SUM(finalAmount), 0.0) FROM sales WHERE status != 'VOIDED'").use { c ->
            if (c.moveToFirst()) {
                salesCount = c.getInt(0)
                salesTotal = round2(c.getDouble(1))
            }
        }
        var returnsCount = 0
        var returnsTotal = 0.0
        sqlDb.query("SELECT COUNT(*), COALESCE(SUM(totalAmount), 0.0) FROM returns").use { c ->
            if (c.moveToFirst()) {
                returnsCount = c.getInt(0)
                returnsTotal = round2(c.getDouble(1))
            }
        }
        var collectionsCount = 0
        var collectionsTotal = 0.0
        sqlDb.query("SELECT COUNT(*), COALESCE(SUM(amount), 0.0) FROM financial_transactions WHERE type = 'CUSTOMER_PAYMENT'").use { c ->
            if (c.moveToFirst()) {
                collectionsCount = c.getInt(0)
                collectionsTotal = round2(c.getDouble(1))
            }
        }
        val products = ArrayList<NamedQtyEntry>()
        sqlDb.query("SELECT id, name, currentStock FROM products ORDER BY id ASC").use { c ->
            while (c.moveToNext()) {
                products.add(
                    NamedQtyEntry(
                        id = c.getString(0),
                        name = c.getString(1) ?: "",
                        qty = UnitPolicy.roundQty(c.getDouble(2))
                    )
                )
            }
        }
        val customers = ArrayList<NamedAmountEntry>()
        sqlDb.query("SELECT id, name, balance FROM customers ORDER BY id ASC").use { c ->
            while (c.moveToNext()) {
                customers.add(
                    NamedAmountEntry(
                        id = c.getString(0),
                        name = c.getString(1) ?: "",
                        amount = round2(c.getDouble(2))
                    )
                )
            }
        }
        val accounts = ArrayList<NamedAmountEntry>()
        sqlDb.query("SELECT id, name, balance FROM accounts ORDER BY id ASC").use { c ->
            while (c.moveToNext()) {
                accounts.add(
                    NamedAmountEntry(
                        id = c.getString(0),
                        name = c.getString(1) ?: "",
                        amount = round2(c.getDouble(2))
                    )
                )
            }
        }
        val orderItemsByOrderId = HashMap<String, MutableList<OrderItemParityEntry>>()
        sqlDb.query(
            "SELECT orderId, productId, quantity, unitPrice, discount, subtotal FROM order_items ORDER BY orderId ASC, productId ASC, id ASC"
        ).use { c ->
            while (c.moveToNext()) {
                val oid = c.getString(0) ?: continue
                orderItemsByOrderId.getOrPut(oid) { ArrayList() }.add(
                    OrderItemParityEntry(
                        productId = c.getString(1) ?: "",
                        quantity = UnitPolicy.roundQty(c.getDouble(2)),
                        unitPrice = round2(c.getDouble(3)),
                        discount = round2(c.getDouble(4)),
                        subtotal = round2(c.getDouble(5))
                    )
                )
            }
        }
        val orders = ArrayList<OrderParityEntry>()
        sqlDb.query(
            "SELECT id, orderNumber, customerId, customerName, status, paymentStatus, paymentMethod, finalAmount, depositAmount FROM orders ORDER BY id ASC"
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val items = orderItemsByOrderId[id].orEmpty().sortedWith(
                    compareBy({ it.productId }, { it.quantity }, { it.unitPrice }, { it.subtotal })
                )
                orders.add(
                    OrderParityEntry(
                        id = id,
                        orderNumber = c.getLong(1),
                        customerId = if (c.isNull(2)) null else c.getString(2)?.takeIf { it.isNotBlank() },
                        customerName = c.getString(3) ?: "",
                        status = c.getString(4) ?: "",
                        paymentStatus = c.getString(5) ?: "",
                        paymentMethod = c.getString(6) ?: "",
                        finalAmount = round2(c.getDouble(7)),
                        depositAmount = round2(c.getDouble(8)),
                        items = items
                    )
                )
            }
        }
        val ledgerEntries = ArrayList<CustomerLedgerParityEntry>()
        sqlDb.query(
            "SELECT id, customerId, type, refId, refNumber, debit, credit, date FROM customer_ledger ORDER BY id ASC"
        ).use { c ->
            while (c.moveToNext()) {
                ledgerEntries.add(
                    CustomerLedgerParityEntry(
                        id = c.getString(0) ?: "",
                        customerId = c.getString(1) ?: "",
                        type = c.getString(2) ?: "",
                        refId = if (c.isNull(3)) null else c.getString(3)?.takeIf { it.isNotBlank() },
                        refNumber = c.getString(4) ?: "",
                        debit = round2(c.getDouble(5)),
                        credit = round2(c.getDouble(6)),
                        date = c.getLong(7)
                    )
                )
            }
        }
        DeviceParitySummary(
            salesCount = salesCount,
            salesTotal = salesTotal,
            returnsCount = returnsCount,
            returnsTotal = returnsTotal,
            collectionsCount = collectionsCount,
            collectionsTotal = collectionsTotal,
            productStocks = products,
            customerBalances = customers,
            accountBalances = accounts,
            orders = orders,
            customerLedgerEntries = ledgerEntries,
            generatedAt = clock()
        )
    }

    private suspend fun loadLocalSnapshotRequests(): Map<String, SnapshotRequestInfo> {
        val rows = db.syncDao().getStatesByPrefix(KEY_SNAPSHOT_REQ_PREFIX)
        if (rows.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, SnapshotRequestInfo>()
        for (row in rows) {
            val parsed = runCatching {
                val o = JSONObject(row.value)
                val targetId = o.optString("targetDeviceId", row.key.removePrefix(KEY_SNAPSHOT_REQ_PREFIX))
                SnapshotRequestInfo(
                    targetDeviceId = targetId,
                    missingAfterSeq = o.optLong("missingAfterSeq", 0L),
                    observedSeq = o.optLong("observedSeq", 0L),
                    requestedAt = o.optLong("requestedAt", 0L),
                    requestSeq = o.optLong("requestSeq", 0L),
                    baseSnapshotFileId = o.optString("baseSnapshotFileId", "").takeIf { it.isNotBlank() }
                )
            }.getOrNull() ?: continue
            if (parsed.targetDeviceId.isNotBlank()) out[parsed.targetDeviceId] = parsed
        }
        return out
    }

    private suspend fun saveLocalSnapshotRequest(
        targetDeviceId: String,
        missingAfterSeq: Long,
        observedSeq: Long,
        baseSnapshotFileId: String? = null
    ) {
        val key = "$KEY_SNAPSHOT_REQ_PREFIX$targetDeviceId"
        val existing = db.syncDao().getStateValue(key)?.let { raw ->
            runCatching { JSONObject(raw) }.getOrNull()
        }
        val normalizedBaseSnap = baseSnapshotFileId?.takeIf { it.isNotBlank() }
        val sameRequest = existing != null &&
            existing.optLong("observedSeq", -1L) == observedSeq &&
            existing.optLong("missingAfterSeq", -1L) == missingAfterSeq &&
            existing.optString("baseSnapshotFileId", "").takeIf { it.isNotBlank() } == normalizedBaseSnap
        val keepRequestedAt = if (sameRequest) {
            existing!!.optLong("requestedAt", clock())
        } else {
            clock()
        }
        val nextRequestSeq = if (sameRequest) {
            existing!!.optLong("requestSeq", 1L).coerceAtLeast(1L)
        } else {
            (existing?.optLong("requestSeq", 0L) ?: 0L) + 1L
        }
        val json = JSONObject().apply {
            put("targetDeviceId", targetDeviceId)
            put("missingAfterSeq", missingAfterSeq)
            put("observedSeq", observedSeq)
            put("requestedAt", keepRequestedAt)
            put("requestSeq", nextRequestSeq)
            if (normalizedBaseSnap != null) {
                put("baseSnapshotFileId", normalizedBaseSnap)
            }
        }.toString()
        db.syncDao().putState(SyncStateEntity(key, json))
    }

    private suspend fun deleteLocalSnapshotRequest(targetDeviceId: String) {
        db.syncDao().deleteStateKey("$KEY_SNAPSHOT_REQ_PREFIX$targetDeviceId")
    }

    private suspend fun loadActivePeerStates(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray,
        excludeDeviceId: String
    ): Map<String, RemoteDeviceState> {
        val stateFiles = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.DEVICE_STATE_PREFIX)
        val out = LinkedHashMap<String, RemoteDeviceState>()
        for (file in stateFiles) {
            runCatching {
                val bytes = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
                val dec = SyncCrypto.decryptEnvelope(keyBytes, bytes, expectedKeyVersion = meta.keyVersion)
                val remote = DriveProtocolCodec.decodeRemoteDeviceState(dec.plaintext)
                if (remote.deviceId != excludeDeviceId && remote.deviceId !in meta.removedDevices) {
                    out[remote.deviceId] = remote
                }
            }
        }
        return out
    }

    /**
     * بصمة محتوى ملخص التطابق بدون الطابع الزمني `generatedAt` لتجنب إعادة رفعه دون تغيير فعلي.
     */
    fun computeParitySignature(summary: DeviceParitySummary): String {
        val canonical = summary.copy(
            generatedAt = 0L,
            productStocks = summary.productStocks.sortedBy { it.id }.map { it.copy(qty = UnitPolicy.roundQty(it.qty)) },
            customerBalances = summary.customerBalances.sortedBy { it.id }.map { it.copy(amount = round2(it.amount)) },
            accountBalances = summary.accountBalances.sortedBy { it.id }.map { it.copy(amount = round2(it.amount)) },
            orders = summary.orders.sortedBy { it.id }.map { o ->
                o.copy(
                    finalAmount = round2(o.finalAmount),
                    depositAmount = round2(o.depositAmount),
                    items = o.items.map {
                        it.copy(
                            quantity = UnitPolicy.roundQty(it.quantity),
                            unitPrice = round2(it.unitPrice),
                            discount = round2(it.discount),
                            subtotal = round2(it.subtotal)
                        )
                    }.sortedWith(compareBy({ it.productId }, { it.quantity }, { it.unitPrice }, { it.discount }, { it.subtotal }))
                )
            },
            customerLedgerEntries = summary.customerLedgerEntries.sortedBy { it.id }.map { l ->
                l.copy(debit = round2(l.debit), credit = round2(l.credit))
            }
        )
        return SyncCrypto.sha256Hex(DriveProtocolCodec.encodeParitySummaryBytes(canonical))
    }

    /**
     * رفع ملخص التطابق في ملف مستقل `parity_<deviceId>.msync` فقط إذا تغيّر محتواه (أو لم يكن موجوداً على Drive).
     */
    private suspend fun uploadParitySummaryIfChanged(
        accessToken: String,
        keyBytes: ByteArray,
        keyVersion: Int,
        myDeviceId: String,
        summary: DeviceParitySummary
    ): Boolean {
        val newHash = computeParitySignature(summary)
        val prevHash = db.syncDao().getStateValue(SyncStateEntity.KEY_LAST_PARITY_HASH)
        val fileName = DriveProtocolCodec.parityFileName(myDeviceId)
        val existingFile = findFileByExactName(accessToken, fileName)
        if (prevHash == newHash && existingFile != null) {
            return false
        }
        val plain = DriveProtocolCodec.encodeParitySummaryBytes(summary)
        val enc = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = plain,
            keyVersion = keyVersion,
            deviceId = myDeviceId,
            seq = 0L,
            payloadType = "PARITY_SUMMARY"
        )
        retryWithBackoff {
            transport.uploadFile(
                accessToken = accessToken,
                name = fileName,
                mimeType = DriveProtocolCodec.MIME_MSYNC,
                bytes = enc,
                existingFileId = existingFile?.id
            )
        }
        db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_LAST_PARITY_HASH, newHash))
        return true
    }

    private suspend fun isCurrentUserManagerForAlerts(): Boolean {
        val uid = currentUserIdProvider()
        if (uid.isNullOrBlank()) return true
        return db.userDao().getUserById(uid)?.role == UserRole.ADMIN.name
    }

    private suspend fun evaluateAndPersistDeviceHealthAlerts(
        meta: CloudStoreMeta,
        peerStates: Map<String, RemoteDeviceState>,
        localState: RemoteDeviceState,
        nowMs: Long
    ): List<DeviceHealthAlert> {
        val alerts = ArrayList<DeviceHealthAlert>()
        val activeDevices = meta.devices.filterNot { it.deviceId in meta.removedDevices }
        val shouldPersist = isCurrentUserManagerForAlerts()

        for (dev in activeDevices) {
            val state = if (dev.deviceId == localState.deviceId) localState else peerStates[dev.deviceId]
            val devName = (state?.deviceName ?: dev.name).ifBlank { dev.deviceId }
            val lastSeen = state?.lastSeenAt?.takeIf { it > 0L } ?: dev.lastSeenAt
            val staleId = "${SyncConflictEntity.TYPE_DEVICE_SYNC_STALE}:${dev.deviceId}"
            if (dev.deviceId != localState.deviceId && lastSeen > 0L && (nowMs - lastSeen) >= staleDeviceSyncThresholdMs) {
                val hours = ((nowMs - lastSeen) / 3_600_000L).coerceAtLeast(1L)
                val alert = DeviceHealthAlert(
                    deviceId = dev.deviceId,
                    deviceName = devName,
                    type = SyncConflictEntity.TYPE_DEVICE_SYNC_STALE,
                    titleAr = "جهاز لم يزامن منذ $hours ساعة",
                    messageAr = "الجهاز ($devName) لم يقم بالمزامنة مع Google Drive منذ $hours ساعة. تأكد من اتصاله بالإنترنت وفتح التطبيق عليه.",
                    ageHours = hours
                )
                alerts.add(alert)
                if (shouldPersist) {
                    db.syncDao().upsertConflict(
                        SyncConflictEntity(
                            id = staleId,
                            type = SyncConflictEntity.TYPE_DEVICE_SYNC_STALE,
                            entityType = "device",
                            entityId = dev.deviceId,
                            titleAr = alert.titleAr,
                            detailsAr = alert.messageAr,
                            createdAt = nowMs,
                            resolved = false
                        )
                    )
                }
            } else if (shouldPersist) {
                db.syncDao().resolveConflict(staleId)
            }

            val pendingCount = state?.pendingOutboxCount ?: 0
            val oldestPendingAt = state?.oldestPendingOutboxAt ?: 0L
            val pendingId = "${SyncConflictEntity.TYPE_DEVICE_PENDING_OUTBOX_STALE}:${dev.deviceId}"
            if (pendingCount > 0 && oldestPendingAt > 0L && (nowMs - oldestPendingAt) >= longPendingOutboxThresholdMs) {
                val hours = ((nowMs - oldestPendingAt) / 3_600_000L).coerceAtLeast(1L)
                val alert = DeviceHealthAlert(
                    deviceId = dev.deviceId,
                    deviceName = devName,
                    type = SyncConflictEntity.TYPE_DEVICE_PENDING_OUTBOX_STALE,
                    titleAr = "عمليات معلقة منذ $hours ساعة",
                    messageAr = "الجهاز ($devName) لديه $pendingCount عملية محلية معلقة منذ $hours ساعة لم تُرفع بعد إلى Google Drive.",
                    ageHours = hours
                )
                alerts.add(alert)
                if (shouldPersist) {
                    db.syncDao().upsertConflict(
                        SyncConflictEntity(
                            id = pendingId,
                            type = SyncConflictEntity.TYPE_DEVICE_PENDING_OUTBOX_STALE,
                            entityType = "device",
                            entityId = dev.deviceId,
                            titleAr = alert.titleAr,
                            detailsAr = alert.messageAr,
                            createdAt = nowMs,
                            resolved = false
                        )
                    )
                }
            } else if (shouldPersist && pendingCount == 0) {
                db.syncDao().resolveConflict(pendingId)
            }
        }
        return alerts
    }

    suspend fun getSyncRepairStatus(accessToken: String? = null): SyncRepairStatus = withContext(Dispatchers.IO) {
        val reqs = loadLocalSnapshotRequests()
        val missingConflicts = db.syncDao().getUnresolvedConflicts()
            .filter { it.type == SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT }
        val affectedIds = (reqs.keys + missingConflicts.map { it.entityId }).distinct()
        if (affectedIds.isEmpty()) {
            return@withContext SyncRepairStatus()
        }
        val remoteMeta = if (!accessToken.isNullOrBlank()) {
            fetchStoreMeta(accessToken).getOrNull()
        } else null

        var readyCount = 0
        var waitingCount = 0
        for (devId in affectedIds) {
            val req = reqs[devId]
            if (req == null) {
                if (remoteMeta != null && !remoteMeta.latestSnapshotFileId.isNullOrBlank() &&
                    (remoteMeta.snapshotSeqByDevice[devId] ?: 0L) > getAppliedSeqForDevice(devId)
                ) {
                    readyCount++
                }
            } else {
                val neededPrev = maxOf(req.missingAfterSeq, req.observedSeq - 1L)
                val snapshotChanged = req.baseSnapshotFileId.isNullOrBlank() ||
                    remoteMeta?.latestSnapshotFileId != req.baseSnapshotFileId
                val covered = remoteMeta != null &&
                    !remoteMeta.latestSnapshotFileId.isNullOrBlank() &&
                    (remoteMeta.snapshotSeqByDevice[devId] ?: 0L) >= neededPrev &&
                    snapshotChanged
                if (covered) readyCount++ else waitingCount++
            }
        }
        val devsLabel = affectedIds.joinToString("، ")
        when {
            readyCount > 0 -> SyncRepairStatus(
                hasMissingSegments = true,
                affectedDeviceIds = affectedIds,
                waitingForOwnerSnapshot = waitingCount > 0,
                snapshotReadyToApply = true,
                statusTitleAr = "جاهز لإصلاح المزامنة",
                statusDetailAr = "تتوفر الآن لقطة سحابية تغطي الفجوة للجهاز ($devsLabel). اضغط «إصلاح المزامنة» لحفظ نسخة أمان محلية وإعادة المزامنة دون مسح عملياتك غير المرفوعة."
            )
            waitingCount > 0 -> SyncRepairStatus(
                hasMissingSegments = true,
                affectedDeviceIds = affectedIds,
                waitingForOwnerSnapshot = true,
                snapshotReadyToApply = false,
                statusTitleAr = "بانتظار لقطة جديدة من الجهاز صاحب الملف",
                statusDetailAr = "لا توجد لقطة سحابية تغطي الملف المفقود من ($devsLabel). تم إرسال طلب تلقائي — افتح التطبيق على ذلك الجهاز واتصل بالإنترنت ليُنشئ اللقطة تلقائياً."
            )
            else -> SyncRepairStatus(
                hasMissingSegments = true,
                affectedDeviceIds = affectedIds,
                waitingForOwnerSnapshot = false,
                snapshotReadyToApply = false,
                statusTitleAr = "تم رصد ملف مزامنة مفقود",
                statusDetailAr = "توجد فجوة مؤقتة في ملفات الجهاز ($devsLabel). اضغط «إصلاح المزامنة» لإعادة الفحص والمحاولة."
            )
        }
    }

    /**
     * قراءة ملخصات تطابق الأجهزة الأخرى من Google Drive (من ملف `parity_<id>.msync` المنفصل مع التوافق مع الملفات القديمة)
     * ومقارنتها بالجهاز المحلي (قراءة فقط، بلا تصحيح تلقائي).
     */
    suspend fun fetchDeviceParityComparisons(accessToken: String): Result<List<DeviceParityComparison>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val meta = fetchStoreMeta(accessToken).getOrThrow()
                    ?: throw IllegalStateException("CLOUD_DATA_DELETED")
                val keyBytes = keyStore.loadKey() ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                if (keyStore.getKeyVersion() != meta.keyVersion) {
                    throw SecurityException("SYNC_KEY_ROTATED")
                }
                val myDeviceId = deviceIdProvider()
                val myPending = db.syncDao().countPendingOutbox()
                val localState = RemoteDeviceState(
                    deviceId = myDeviceId,
                    deviceName = deviceNameProvider(),
                    deviceIndex = deviceIndexProvider(),
                    appVersion = appVersionProvider(),
                    appVersionCode = appVersionCodeProvider(),
                    dbVersion = dbVersionProvider(),
                    protocolVersion = maxSupportedProtocolVersion,
                    registeredAt = registeredAtProvider(),
                    lastAppliedSeqByDevice = loadAppliedSeqMap(),
                    lastUploadedSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L),
                    lastSeenAt = clock(),
                    keyVersion = meta.keyVersion,
                    pendingOutboxCount = myPending,
                    reconnectBaseSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LAST_RECONNECT_BASE_SEQ, 0L),
                    paritySummary = computeLocalParitySummary(),
                    oldestPendingOutboxAt = if (myPending > 0) db.syncDao().getOldestPendingOutboxTimestamp() ?: 0L else 0L,
                    adoptedReferenceEpoch = db.syncDao().getStateLong(KEY_ADOPTED_REFERENCE_EPOCH, 0L)
                )
                val peerStates = loadActivePeerStates(accessToken, meta, keyBytes, excludeDeviceId = myDeviceId)
                val comparisons = ArrayList<DeviceParityComparison>()
                for (remote in peerStates.values) {
                    // Prefer separate parity_<id>.msync file; fall back to legacy embedded paritySummary if present
                    val separateSummary = runCatching {
                        val parityFile = findFileByExactName(accessToken, DriveProtocolCodec.parityFileName(remote.deviceId))
                            ?: return@runCatching null
                        val pBytes = retryWithBackoff { transport.downloadFile(accessToken, parityFile.id) }
                        val pDec = SyncCrypto.decryptEnvelope(keyBytes, pBytes, expectedKeyVersion = meta.keyVersion)
                        DriveProtocolCodec.decodeParitySummaryBytes(pDec.plaintext)
                    }.getOrNull()
                    val effectiveRemote = if (separateSummary != null) {
                        remote.copy(paritySummary = separateSummary)
                    } else {
                        remote
                    }
                    comparisons.add(compareDeviceParity(localState, effectiveRemote))
                }
                comparisons.sortedBy { it.remoteState.deviceIndex }
            }
        }

    data class ReferenceAdoptionResult(
        val referenceEpoch: Long,
        val appliedCount: Int,
        val exportedReportPath: String? = null,
        val safetyBackupPath: String? = null,
        val currentUserInvalidated: Boolean = false
    )

    /**
     * اعتماد هذا الجهاز كمرجع للمتجر (للمدير فقط):
     * 1) يزامن أولاً ويرفض المتابعة إذا فشلت المزامنة أو بقيت عمليات غير مرفوعة.
     * 2) ينشر snapshot كاملة جديدة برقم مرجع جديد `referenceEpoch`.
     * 3) يسجّل المرجع محلياً على هذا الجهاز فلا يظهر له إشعار الاعتماد.
     */
    suspend fun publishReferenceSnapshot(
        accessToken: String,
        actor: UserEntity?,
        createSafetyBackup: (suspend () -> String?)? = null
    ): Result<CloudStoreMeta> {
        if (actor?.role != UserRole.ADMIN.name) {
            return Result.failure(SecurityException("اعتماد جهاز كمرجع متاح للمدير فقط"))
        }
        val syncRes = syncNow(
            accessToken = accessToken,
            forceSnapshotAndGc = false,
            createSafetyBackup = createSafetyBackup
        )
        if (syncRes.isFailure) {
            return Result.failure(
                syncRes.exceptionOrNull() ?: IllegalStateException("تعذر إتمام المزامنة قبل نشر المرجع")
            )
        }
        return withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runCatching {
                    requireNotPausedForRestore()
                    val pendingCount = db.syncDao().countPendingOutbox()
                    if (pendingCount > 0) {
                        throw IllegalStateException("توجد $pendingCount عملية محلية لم تُرفع بعد. أعد المزامنة قبل اعتماد هذا الجهاز كمرجع.")
                    }
                    val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                        ?: throw IllegalStateException("CLOUD_DATA_DELETED")
                    val meta = DriveProtocolCodec.decodeStoreMeta(
                        retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) }
                    )
                    val keyBytes = keyStore.loadKey() ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                    if (keyStore.getKeyVersion() != meta.keyVersion) {
                        throw SecurityException("SYNC_KEY_ROTATED")
                    }
                    val myDeviceId = deviceIdProvider()
                    val now = clock()
                    val snapHlc = hlc.tick().encode()
                    val snapshotLines = applier.exportFullSnapshotLines(myDeviceId, snapHlc)
                    val snapshotPlain = snapshotLines.joinToString("\n") { it.toJsonLine() }.toByteArray(Charsets.UTF_8)
                    val snapshotEnc = SyncCrypto.encryptEnvelope(
                        keyBytes = keyBytes,
                        plaintext = snapshotPlain,
                        keyVersion = meta.keyVersion,
                        deviceId = myDeviceId,
                        seq = 0L,
                        payloadType = "SNAPSHOT"
                    )
                    val snapFile = retryWithBackoff {
                        transport.uploadFile(
                            accessToken = accessToken,
                            name = DriveProtocolCodec.snapshotFileName(now),
                            mimeType = DriveProtocolCodec.MIME_MSYNC,
                            bytes = snapshotEnc
                        )
                    }
                    val snapCov = computeSnapshotSeqCoverage(meta, myDeviceId)
                    val nextEpoch = meta.referenceEpoch + 1L
                    val updatedMeta = meta.copy(
                        latestSnapshotFileId = snapFile.id,
                        latestSnapshotTime = now,
                        latestSnapshotHlc = snapHlc,
                        snapshotSeqByDevice = snapCov,
                        referenceEpoch = nextEpoch,
                        referenceDeviceId = myDeviceId,
                        referenceDeviceName = deviceNameProvider(),
                        referenceAt = now,
                        referenceSnapshotFileId = snapFile.id,
                        referenceSnapshotSeqByDevice = snapCov
                    )
                    retryWithBackoff {
                        transport.uploadFile(
                            accessToken = accessToken,
                            name = DriveProtocolCodec.STORE_META_FILE_NAME,
                            mimeType = DriveProtocolCodec.MIME_JSON,
                            bytes = DriveProtocolCodec.encodeStoreMeta(updatedMeta),
                            existingFileId = metaFile.id
                        )
                    }
                    db.syncDao().putStateLong(KEY_ADOPTED_REFERENCE_EPOCH, nextEpoch)
                    runCatching {
                        val myPending = db.syncDao().countPendingOutbox()
                        val myState = RemoteDeviceState(
                            deviceId = myDeviceId,
                            deviceName = deviceNameProvider(),
                            deviceIndex = deviceIndexProvider(),
                            appVersion = appVersionProvider(),
                            appVersionCode = appVersionCodeProvider(),
                            dbVersion = dbVersionProvider(),
                            protocolVersion = maxSupportedProtocolVersion,
                            registeredAt = registeredAtProvider(),
                            lastAppliedSeqByDevice = loadAppliedSeqMap(),
                            lastUploadedSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L),
                            lastSeenAt = now,
                            keyVersion = updatedMeta.keyVersion,
                            pendingOutboxCount = myPending,
                            reconnectBaseSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LAST_RECONNECT_BASE_SEQ, 0L),
                            paritySummary = null,
                            oldestPendingOutboxAt = if (myPending > 0) db.syncDao().getOldestPendingOutboxTimestamp() ?: 0L else 0L,
                            snapshotRequests = loadLocalSnapshotRequests(),
                            adoptedReferenceEpoch = nextEpoch
                        )
                        val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                        uploadDeviceState(accessToken, keyBytes, updatedMeta.keyVersion, myState, existingStateFile?.id)
                    }
                    uploadParitySummaryIfChanged(
                        accessToken = accessToken,
                        keyBytes = keyBytes,
                        keyVersion = updatedMeta.keyVersion,
                        myDeviceId = myDeviceId,
                        summary = computeLocalParitySummary()
                    )
                    logStore?.append(
                        "all",
                        "reference_snapshot_published",
                        "تم اعتماد هذا الجهاز كمرجع للمتجر (رقم المرجع #$nextEpoch)"
                    )
                    updatedMeta
                }
            }
        }
    }

    /**
     * فحص وجود لقطة مرجع أحدث من جهاز آخر ومقارنتها محلياً (قراءة فقط، بلا أي تعديل).
     */
    suspend fun checkPendingReferenceSnapshot(accessToken: String): Result<ReferenceAdoptionPreview?> =
        withContext(Dispatchers.IO) {
            runCatching {
                val meta = fetchStoreMeta(accessToken).getOrThrow() ?: return@runCatching null
                val myDeviceId = deviceIdProvider()
                val localEpoch = db.syncDao().getStateLong(KEY_ADOPTED_REFERENCE_EPOCH, 0L)
                val refSnapId = meta.referenceSnapshotFileId
                if (meta.referenceEpoch <= localEpoch || refSnapId.isNullOrBlank() || meta.referenceDeviceId == myDeviceId) {
                    return@runCatching null
                }
                val keyBytes = keyStore.loadKey() ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                if (keyStore.getKeyVersion() != meta.keyVersion) {
                    throw SecurityException("SYNC_KEY_ROTATED")
                }
                val snapBytes = retryWithBackoff { transport.downloadFile(accessToken, refSnapId) }
                val snapDec = SyncCrypto.decryptEnvelope(keyBytes, snapBytes, expectedKeyVersion = meta.keyVersion)
                val parsedSnap = parseLinesLogged(snapDec.plaintext, "reference_snapshot_${meta.referenceEpoch}.msync")
                if (parsedSnap.failedLineCount > 0) {
                    throw IllegalStateException("لقطة المرجع غير مكتملة أو تالفة (${parsedSnap.failedLineCount} سطر تالف).")
                }
                val localSum = computeLocalParitySummary()
                ReferenceSnapshotHelpers.buildPreview(
                    db = db,
                    meta = meta,
                    snapshotLines = parsedSnap.lines,
                    localOrders = localSum.orders,
                    localLedger = localSum.customerLedgerEntries,
                    localProducts = localSum.productStocks,
                    localCustomers = localSum.customerBalances,
                    localAccounts = localSum.accountBalances
                )
            }
        }

    fun exportLocalOnlyRecordsReport(preview: ReferenceAdoptionPreview, targetDir: java.io.File): Result<java.io.File> =
        runCatching { ReferenceSnapshotHelpers.writeLocalOnlyRecordsReportFile(preview, targetDir, clock()) }

    /**
     * اعتماد لقطة المرجع على جهاز آخر بعد تأكيد المستخدم:
     * - يحمّل ويتحقق من لقطة المرجع وكل الملفات اللاحقة في الذاكرة أولاً.
     * - يصدّر السجلات الموجودة على هذا الجهاز فقط في ملف قبل أي حذف.
     * - يأخذ نسخة احتياطية مؤكدة؛ لو فشلت النسخة أو التحميل أو التصدير -> لا يحدث أي تغيير محلي.
     * - يحتفظ بالعمليات المحلية غير المرفوعة (`uploaded = 0`) ويعيد تطبيقها فوق المرجع.
     * - يرفع حد `appliedSeq` إلى تغطية المرجع حتى لا تُعاد تطبيق ملفات أقدم من المرجع.
     */
    suspend fun adoptReferenceSnapshot(
        accessToken: String,
        expectedEpoch: Long,
        exportDir: java.io.File? = null,
        createSafetyBackup: (suspend () -> String?)? = null,
        exportLocalOnlyReport: (suspend (ReferenceAdoptionPreview) -> java.io.File?)? = null
    ): Result<ReferenceAdoptionResult> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireNotPausedForRestore()
                val meta = fetchStoreMeta(accessToken).getOrThrow()
                    ?: throw IllegalStateException("CLOUD_DATA_DELETED")
                if (meta.referenceEpoch != expectedEpoch || meta.referenceSnapshotFileId.isNullOrBlank()) {
                    throw IllegalStateException("تغيّر رقم المرجع على Google Drive. حدّث الشاشة وراجع الفروق من جديد.")
                }
                val refSnapId = meta.referenceSnapshotFileId
                val keyBytes = keyStore.loadKey() ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                if (keyStore.getKeyVersion() != meta.keyVersion) {
                    throw SecurityException("SYNC_KEY_ROTATED")
                }

                // 1) Download, decrypt & verify reference snapshot strictly in memory
                val snapBytes = retryWithBackoff { transport.downloadFile(accessToken, refSnapId) }
                val snapDec = SyncCrypto.decryptEnvelope(keyBytes, snapBytes, expectedKeyVersion = meta.keyVersion)
                val parsedSnap = parseLinesLogged(snapDec.plaintext, "reference_snapshot_$expectedEpoch.msync")
                if (parsedSnap.failedLineCount > 0) {
                    throw IllegalStateException("لقطة المرجع تالفة (${parsedSnap.failedLineCount} سطر تالف). لم يتم تغيير أي بيانات محلية.")
                }

                // 2) Download & verify ALL post-reference segments (seq > referenceSnapshotSeqByDevice[dev])
                val metaForRef = meta.copy(
                    latestSnapshotFileId = refSnapId,
                    snapshotSeqByDevice = meta.referenceSnapshotSeqByDevice
                )
                val deltaBatch = downloadPostSnapshotSegmentsInMemory(accessToken, metaForRef, keyBytes)
                if (deltaBatch.failedReasonByDevice.isNotEmpty()) {
                    val reason = deltaBatch.firstFailureReasonAr
                        ?: deltaBatch.failedReasonByDevice.values.firstOrNull()
                        ?: "ملفات مزامنة لاحقة للمرجع تالفة أو مفقودة"
                    throw IllegalStateException("$reason — لم يتم تغيير أي بيانات محلية.")
                }

                // 3) Compute local-only records & export to file BEFORE any local wipe
                val localSum = computeLocalParitySummary()
                val preview = ReferenceSnapshotHelpers.buildPreview(
                    db = db,
                    meta = meta,
                    snapshotLines = parsedSnap.lines,
                    localOrders = localSum.orders,
                    localLedger = localSum.customerLedgerEntries,
                    localProducts = localSum.productStocks,
                    localCustomers = localSum.customerBalances,
                    localAccounts = localSum.accountBalances
                )
                var exportedPath: String? = null
                if (preview.localOnlyRecords.isNotEmpty()) {
                    val reportFile = when {
                        exportLocalOnlyReport != null -> exportLocalOnlyReport(preview)
                        exportDir != null -> ReferenceSnapshotHelpers.writeLocalOnlyRecordsReportFile(preview, exportDir, clock())
                        else -> null
                    }
                    if (reportFile == null || !reportFile.exists() || reportFile.length() == 0L) {
                        throw IllegalStateException("تعذر تصدير تقرير العمليات الموجودة على هذا الجهاز فقط. تم إلغاء العملية دون تغيير البيانات.")
                    }
                    exportedPath = reportFile.absolutePath
                }

                // 4) Verified safety backup BEFORE any local wipe
                val backupPath = requireVerifiedSafetyBackup("pre_adopt_reference_epoch_$expectedEpoch", createSafetyBackup)

                // 5) Replace synced tables with reference + post-reference deltas, preserving un-uploaded outbox
                val myDeviceId = deviceIdProvider()
                val deviceIndexMap = meta.devices.associate { it.deviceId to it.deviceIndex }
                val applyRes = applier.resyncFromSnapshotPreservingLocalOutbox(
                    localDeviceId = myDeviceId,
                    snapshotLines = parsedSnap.lines,
                    deltaSegments = deltaBatch.segments,
                    deviceIndexByDeviceId = deviceIndexMap
                ) {
                    recomputer.recomputeAllInCurrentTransaction()
                }

                // 6) Strictly replace appliedSeq with reference coverage + actually applied post-reference deltas (NO maxOf with old!)
                val restoredSeqByDevice = buildRestoredSeqMap(metaForRef, deltaBatch)
                db.syncDao().deleteStateByPrefix(KEY_APPLIED_SEQ_PREFIX)
                for ((dev, restoredSeq) in restoredSeqByDevice) {
                    if (dev != myDeviceId && restoredSeq > 0L) {
                        setAppliedSeqForDevice(dev, restoredSeq)
                    }
                }
                db.syncDao().putStateLong(KEY_ADOPTED_REFERENCE_EPOCH, expectedEpoch)
                db.syncDao().deleteStateByPrefix(KEY_GAP_RETRY_PREFIX)
                db.syncDao().deleteStateByPrefix(KEY_SNAPSHOT_REQ_PREFIX)
                db.syncDao().deleteStateKey(SyncStateEntity.KEY_LAST_PARITY_HASH)
                runCatching {
                    val myPending = db.syncDao().countPendingOutbox()
                    val myState = RemoteDeviceState(
                        deviceId = myDeviceId,
                        deviceName = deviceNameProvider(),
                        deviceIndex = deviceIndexProvider(),
                        appVersion = appVersionProvider(),
                        appVersionCode = appVersionCodeProvider(),
                        dbVersion = dbVersionProvider(),
                        protocolVersion = maxSupportedProtocolVersion,
                        registeredAt = registeredAtProvider(),
                        lastAppliedSeqByDevice = loadAppliedSeqMap(),
                        lastUploadedSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L),
                        lastSeenAt = clock(),
                        keyVersion = meta.keyVersion,
                        pendingOutboxCount = myPending,
                        reconnectBaseSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LAST_RECONNECT_BASE_SEQ, 0L),
                        paritySummary = null,
                        oldestPendingOutboxAt = if (myPending > 0) db.syncDao().getOldestPendingOutboxTimestamp() ?: 0L else 0L,
                        snapshotRequests = loadLocalSnapshotRequests(),
                        adoptedReferenceEpoch = expectedEpoch
                    )
                    val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                    uploadDeviceState(accessToken, keyBytes, meta.keyVersion, myState, existingStateFile?.id)
                }

                // Resolve stale missing-segment conflicts
                val openConflicts = db.syncDao().getAllConflicts()
                for (c in openConflicts) {
                    if (!c.resolved && c.type == SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT) {
                        db.syncDao().resolveConflict(c.id)
                    }
                }
                logStore?.append(
                    "all",
                    "reference_snapshot_adopted",
                    "تم اعتماد المرجع #$expectedEpoch (${meta.referenceDeviceName.orEmpty()})" +
                        if (exportedPath != null) " • تقرير السجلات المحلية: $exportedPath" else ""
                )
                ReferenceAdoptionResult(
                    referenceEpoch = expectedEpoch,
                    appliedCount = applyRes.appliedCount,
                    exportedReportPath = exportedPath,
                    safetyBackupPath = backupPath,
                    currentUserInvalidated = applyRes.currentUserInvalidated
                )
            }
        }
    }

    // =========================================================================
    // Missing Record Merge (دمج السجلات الناقصة عبر sync_outbox وبنفس الـ ID)
    // =========================================================================

    suspend fun computeLocalRecordManifest(requestId: String? = null): RecordManifest = withContext(Dispatchers.IO) {
        val myDeviceId = deviceIdProvider()
        val myDeviceName = deviceNameProvider().ifBlank { myDeviceId }
        val sqlDb = db.openHelper.readableDatabase
        val recordsByTable = LinkedHashMap<String, Map<String, ManifestRecordEntry>>()

        for ((tableName, _) in MissingRecordMergeHelper.MANIFEST_TABLES) {
            val ids = ArrayList<String>()
            sqlDb.query("SELECT id FROM `$tableName` ORDER BY id ASC").use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    if (!id.isNullOrBlank()) ids.add(id)
                }
            }
            val tableMap = LinkedHashMap<String, ManifestRecordEntry>(ids.size)
            for (id in ids) {
                val payload = applier.readRowForUpload(tableName, id) ?: continue
                val hash = MissingRecordMergeHelper.computeCanonicalRowHash(tableName, payload)
                val updatedAt = when {
                    payload.has("updatedAt") -> payload.optLong("updatedAt", 0L)
                    payload.has("createdAt") -> payload.optLong("createdAt", 0L)
                    payload.has("date") -> payload.optLong("date", 0L)
                    else -> 0L
                }
                val summaryAr = MissingRecordMergeHelper.buildSummaryAr(tableName, payload)
                val orderStatus = if (tableName == SyncTableRegistry.TABLE_ORDERS) {
                    payload.optString("status", "").takeIf { it.isNotBlank() && it != "null" }
                } else null
                val orderHasSale = if (tableName == SyncTableRegistry.TABLE_ORDERS) {
                    payload.optString("saleId", "").let { it.isNotBlank() && it != "null" }
                } else false
                tableMap[id] = ManifestRecordEntry(
                    hash = hash,
                    updatedAt = updatedAt,
                    summaryAr = summaryAr,
                    status = orderStatus,
                    hasSaleId = orderHasSale
                )
            }
            recordsByTable[tableName] = tableMap
        }

        val tombstones = db.syncDao().getAllTombstones()
            .mapTo(LinkedHashSet()) { MissingRecordMergeHelper.tombstoneKey(it.entityType, it.entityId) }

        RecordManifest(
            deviceId = myDeviceId,
            deviceName = myDeviceName,
            generatedAt = clock(),
            recordsByTable = recordsByTable,
            tombstones = tombstones,
            requestId = requestId
        )
    }

    private suspend fun fetchActiveMergeRequest(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray
    ): MergeManifestRequest? {
        val file = findFileByExactName(accessToken, DriveProtocolCodec.MERGE_REQUEST_FILE_NAME) ?: return null
        return runCatching {
            val enc = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
            val dec = SyncCrypto.decryptEnvelope(keyBytes, enc, expectedKeyVersion = meta.keyVersion)
            MissingRecordMergeHelper.decodeMergeManifestRequestBytes(dec.plaintext)
        }.getOrNull()
    }

    private suspend fun publishMergeRequest(
        accessToken: String,
        keyBytes: ByteArray,
        keyVersion: Int,
        myDeviceId: String
    ): MergeManifestRequest {
        val request = MergeManifestRequest(
            requestId = java.util.UUID.randomUUID().toString(),
            requestedByDeviceId = myDeviceId,
            requestedByDeviceName = deviceNameProvider().ifBlank { myDeviceId },
            requestedAt = clock()
        )
        val existingFile = findFileByExactName(accessToken, DriveProtocolCodec.MERGE_REQUEST_FILE_NAME)
        val plain = MissingRecordMergeHelper.encodeMergeManifestRequestBytes(request)
        val enc = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = plain,
            keyVersion = keyVersion,
            deviceId = myDeviceId,
            seq = 0L,
            payloadType = "MERGE_REQUEST"
        )
        retryWithBackoff {
            transport.uploadFile(
                accessToken = accessToken,
                name = DriveProtocolCodec.MERGE_REQUEST_FILE_NAME,
                mimeType = DriveProtocolCodec.MIME_MSYNC,
                bytes = enc,
                existingFileId = existingFile?.id
            )
        }
        return request
    }

    private suspend fun uploadRecordManifest(
        accessToken: String,
        keyBytes: ByteArray,
        keyVersion: Int,
        myDeviceId: String,
        manifest: RecordManifest
    ) {
        val fileName = DriveProtocolCodec.manifestFileName(myDeviceId)
        val existingFile = findFileByExactName(accessToken, fileName)
        val plain = MissingRecordMergeHelper.encodeRecordManifestBytes(manifest)
        val enc = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = plain,
            keyVersion = keyVersion,
            deviceId = myDeviceId,
            seq = 0L,
            payloadType = "RECORD_MANIFEST"
        )
        retryWithBackoff {
            transport.uploadFile(
                accessToken = accessToken,
                name = fileName,
                mimeType = DriveProtocolCodec.MIME_MSYNC,
                bytes = enc,
                existingFileId = existingFile?.id
            )
        }
        db.syncDao().putState(SyncStateEntity(KEY_LAST_MANIFEST_HASH, MissingRecordMergeHelper.computeManifestSignature(manifest)))
    }

    /**
     * يتحقق من وجود طلب دمج على Drive، وإذا وُجد طلب لم يستجب له هذا الجهاز بعد، يرفع قائمته **مرة واحدة فقط**.
     * في المزامنة العادية (بلا طلب دمج جديد) لا يُستدعى `computeLocalRecordManifest()` إطلاقاً.
     */
    private suspend fun fulfillPendingMergeRequestOnce(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray,
        myDeviceId: String
    ): Boolean {
        val request = fetchActiveMergeRequest(accessToken, meta, keyBytes) ?: return false
        val fulfilledId = db.syncDao().getStateValue(KEY_LAST_FULFILLED_MERGE_REQUEST_ID)
        if (fulfilledId == request.requestId) return false
        val manifest = computeLocalRecordManifest(requestId = request.requestId)
        uploadRecordManifest(accessToken, keyBytes, meta.keyVersion, myDeviceId, manifest)
        db.syncDao().putState(SyncStateEntity(KEY_LAST_FULFILLED_MERGE_REQUEST_ID, request.requestId))
        return true
    }

    private suspend fun loadPeerManifests(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray,
        myDeviceId: String
    ): List<RecordManifest> {
        val files = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.MANIFEST_FILE_PREFIX)
        val byDevice = LinkedHashMap<String, RecordManifest>()
        for (file in files.sortedByDescending { it.modifiedTime }) {
            if (!file.name.startsWith(DriveProtocolCodec.MANIFEST_FILE_PREFIX) || !file.name.endsWith(".msync")) continue
            val devId = file.name.removePrefix(DriveProtocolCodec.MANIFEST_FILE_PREFIX).removeSuffix(".msync")
            if (devId.isBlank() || devId == myDeviceId || devId in meta.removedDevices) continue
            if (byDevice.containsKey(devId)) continue
            runCatching {
                val enc = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
                val dec = SyncCrypto.decryptEnvelope(keyBytes, enc, expectedKeyVersion = meta.keyVersion)
                val parsed = MissingRecordMergeHelper.decodeRecordManifestBytes(dec.plaintext)
                if (parsed.deviceId.isNotBlank() && parsed.deviceId != myDeviceId) {
                    byDevice[parsed.deviceId] = parsed
                }
            }
        }
        return byDevice.values.toList()
    }

    /**
     * يبحث عن نسخة السجل المطلوبة من جهاز معيّن داخل ملفات سجل `log_<remoteDeviceId>_*.msync`
     * ثم يرجع إلى أحدث لقطة `snapshot` إذا لم يوجد في السجلات التزايدية.
     */
    private suspend fun fetchRemoteRowLineFromDrive(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray,
        tableName: String,
        entityId: String,
        preferredDeviceId: String
    ): SyncLogLine? {
        val segPrefix = "${DriveProtocolCodec.LOG_SEGMENT_PREFIX}${preferredDeviceId}_"
        val peerSegs = listAllFilesWithPrefix(accessToken, segPrefix)
            .mapNotNull { f ->
                val p = DriveProtocolCodec.parseLogSegmentName(f.name) ?: return@mapNotNull null
                if (p.deviceId != preferredDeviceId) null else (f to p.seq)
            }
            .sortedByDescending { it.second }

        for ((file, _) in peerSegs) {
            val found = runCatching {
                val enc = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
                val dec = SyncCrypto.decryptEnvelope(keyBytes, enc, expectedKeyVersion = meta.keyVersion)
                val lines = String(dec.plaintext, Charsets.UTF_8).lineSequence()
                    .mapNotNull { SyncLogLine.fromJsonLine(it) }
                    .toList()
                lines.lastOrNull { it.table == tableName && it.id == entityId && it.op != "DELETE" && it.payload != null }
            }.getOrNull()
            if (found != null) return found
        }

        val snapIds = listOfNotNull(meta.latestSnapshotFileId, meta.referenceSnapshotFileId).distinct()
        for (snapId in snapIds) {
            val found = runCatching {
                val enc = retryWithBackoff { transport.downloadFile(accessToken, snapId) }
                val dec = SyncCrypto.decryptEnvelope(keyBytes, enc, expectedKeyVersion = meta.keyVersion)
                String(dec.plaintext, Charsets.UTF_8).lineSequence()
                    .mapNotNull { SyncLogLine.fromJsonLine(it) }
                    .lastOrNull { it.table == tableName && it.id == entityId && it.op != "DELETE" && it.payload != null }
            }.getOrNull()
            if (found != null) return found
        }
        return null
    }

    private suspend fun loadAllPendingOutboxKeys(): Set<Pair<String, String>> {
        val out = HashSet<Pair<String, String>>()
        db.openHelper.readableDatabase.query("SELECT tableName, entityId FROM sync_outbox WHERE uploaded = 0").use { c ->
            while (c.moveToNext()) {
                val t = c.getString(0)
                val id = c.getString(1)
                if (!t.isNullOrBlank() && !id.isNullOrBlank()) out.add(t to id)
            }
        }
        return out
    }

    private suspend fun bumpLocalUpdatedAtForKeepLocal(
        tableName: String,
        entityId: String,
        targetUpdatedAt: Long
    ) {
        val sqlDb = db.openHelper.writableDatabase
        when (tableName) {
            SyncTableRegistry.TABLE_CUSTOMERS,
            SyncTableRegistry.TABLE_PRODUCTS,
            SyncTableRegistry.TABLE_ORDERS -> {
                sqlDb.execSQL(
                    "UPDATE `$tableName` SET updatedAt = ? WHERE id = ?",
                    arrayOf<Any>(targetUpdatedAt, entityId)
                )
            }
        }
    }

    /**
     * معاينة «دمج السجلات الناقصة»:
     * - عند طلب المدير (ولم يوجد طلب دمج ساري، أو عند `forceNewRequest = true`) يُنشر طلب `merge_request.msync` على Drive.
     * - يقرأ قوائم الأجهزة الأخرى ويُقيّم حداثة كل قائمة وزمن إنشائها.
     */
    suspend fun previewMissingRecordMerge(
        accessToken: String,
        forceNewRequest: Boolean = false
    ): Result<MissingRecordMergePreview> =
        withContext(Dispatchers.IO) {
            runCatching {
                val meta = fetchStoreMeta(accessToken).getOrThrow()
                    ?: throw IllegalStateException("CLOUD_DATA_DELETED")
                val keyBytes = keyStore.loadKey() ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                if (keyStore.getKeyVersion() != meta.keyVersion) {
                    throw SecurityException("SYNC_KEY_ROTATED")
                }
                val myDeviceId = deviceIdProvider()
                val now = clock()
                val existingRequest = fetchActiveMergeRequest(accessToken, meta, keyBytes)
                val isManager = isCurrentUserManagerForAlerts()
                val requestExpired = existingRequest != null &&
                    (existingRequest.requestedAt <= 0L || (now - existingRequest.requestedAt) > maxManifestAgeMs)

                val activeRequest = if (isManager && (forceNewRequest || existingRequest == null || requestExpired)) {
                    publishMergeRequest(accessToken, keyBytes, meta.keyVersion, myDeviceId)
                } else {
                    existingRequest
                }

                val localManifest = computeLocalRecordManifest(requestId = activeRequest?.requestId)
                if (activeRequest != null) {
                    val alreadyFulfilled = db.syncDao().getStateValue(KEY_LAST_FULFILLED_MERGE_REQUEST_ID) == activeRequest.requestId
                    if (!alreadyFulfilled) {
                        uploadRecordManifest(accessToken, keyBytes, meta.keyVersion, myDeviceId, localManifest)
                        db.syncDao().putState(SyncStateEntity(KEY_LAST_FULFILLED_MERGE_REQUEST_ID, activeRequest.requestId))
                    }
                }

                val peerManifests = loadPeerManifests(accessToken, meta, keyBytes, myDeviceId)
                val activePeers = meta.devices
                    .filterNot { it.deviceId in meta.removedDevices || it.deviceId == myDeviceId }
                    .map { it.deviceId to it.name }
                val peerStatuses = MissingRecordMergeHelper.evaluatePeerManifestStatuses(
                    activePeers = activePeers,
                    peerManifests = peerManifests,
                    activeMergeRequest = activeRequest,
                    nowMs = now,
                    maxManifestAgeMs = maxManifestAgeMs
                )
                MissingRecordMergeHelper.computeMergePreview(
                    localManifest = localManifest,
                    peerManifests = peerManifests,
                    localTombstones = localManifest.tombstones,
                    activeMergeRequest = activeRequest,
                    peerManifestStatuses = peerStatuses,
                    maxManifestAgeMs = maxManifestAgeMs
                )
            }
        }

    /**
     * تنفيذ «دمج السجلات الناقصة»:
     * 1) يرفض التنفيذ إذا كانت قائمة أي جهاز نشط قديمة أو مفقودة (قبل أي تعديل محلي).
     * 2) يأخذ نسخة احتياطية مؤكدة قبل أي تعديل.
     * 3) يجمع كل سجل ناقص عند الأجهزة الأخرى مع كامل حزمته ويعيد إرساله عبر `sync_outbox` بنفس الـ ID.
     * 4) يتجاهل تماماً أي سجل موجود في `sync_tombstones` (محلياً أو عند أي جهاز آخر).
     * 5) لا يعدّل أي سجل متعارض تلقائياً — يُنفَّذ فقط ما اختاره المدير صراحةً (ولا يُسمح بـ `KEEP_LOCAL` إلا للجداول المدعومة فعلياً).
     * 6) يرفع الحزم ويسحب التحديثات ثم يعيد حساب الأرصدة والمخزون من القيود دون تكرار أي حركة.
     */
    suspend fun executeMissingRecordMerge(
        accessToken: String,
        conflictChoices: Map<String, MergeConflictChoice> = emptyMap(),
        createSafetyBackup: (suspend () -> String?)? = null
    ): Result<MissingRecordMergeResult> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireNotPausedForRestore()
                val meta = fetchStoreMeta(accessToken).getOrThrow()
                    ?: throw IllegalStateException("CLOUD_DATA_DELETED")
                val keyBytes = keyStore.loadKey() ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                if (keyStore.getKeyVersion() != meta.keyVersion) {
                    throw SecurityException("SYNC_KEY_ROTATED")
                }
                val myDeviceId = deviceIdProvider()
                val now = clock()
                val activeRequest = fetchActiveMergeRequest(accessToken, meta, keyBytes)
                val localManifest = computeLocalRecordManifest(requestId = activeRequest?.requestId)
                val peerManifests = loadPeerManifests(accessToken, meta, keyBytes, myDeviceId)
                val activePeers = meta.devices
                    .filterNot { it.deviceId in meta.removedDevices || it.deviceId == myDeviceId }
                    .map { it.deviceId to it.name }
                val peerStatuses = MissingRecordMergeHelper.evaluatePeerManifestStatuses(
                    activePeers = activePeers,
                    peerManifests = peerManifests,
                    activeMergeRequest = activeRequest,
                    nowMs = now,
                    maxManifestAgeMs = maxManifestAgeMs
                )
                val preview = MissingRecordMergeHelper.computeMergePreview(
                    localManifest = localManifest,
                    peerManifests = peerManifests,
                    localTombstones = localManifest.tombstones,
                    activeMergeRequest = activeRequest,
                    peerManifestStatuses = peerStatuses,
                    maxManifestAgeMs = maxManifestAgeMs
                )

                // Block execution if any peer manifest is stale or missing
                if (preview.peerCount == 0 || preview.hasStaleOrMissingPeerManifests) {
                    throw IllegalStateException("MERGE_MANIFESTS_STALE: لا يمكن الدمج لأن قائمة أحد الأجهزة قديمة أو لم تُرفع بعد. نفّذ مزامنة على كل جهاز ثم أعد المعاينة.")
                }

                val allTombstones = LinkedHashSet<String>()
                allTombstones.addAll(localManifest.tombstones)
                for (p in peerManifests) allTombstones.addAll(p.tombstones)

                val resolvedChoices = preview.conflicts.associateWith { c ->
                    conflictChoices[c.key] ?: MergeConflictChoice.SKIP
                }
                val hasWork = preview.totalMissingOnPeers > 0 ||
                    resolvedChoices.values.any { it != MergeConflictChoice.SKIP }

                if (!hasWork) {
                    return@runCatching MissingRecordMergeResult(
                        enqueuedBundleRows = 0,
                        missingRecordsSent = 0,
                        skippedTombstonedCount = preview.totalSkippedTombstoned,
                        conflictsKeptLocal = 0,
                        conflictsAdoptedRemote = 0,
                        conflictsSkipped = preview.totalConflicts,
                        pulledAfterSync = 0,
                        safetyBackupPath = null,
                        recomputationOk = true
                    )
                }

                // Mandatory verified safety backup BEFORE any local mutation
                val backupPath = requireVerifiedSafetyBackup("pre_missing_record_merge", createSafetyBackup)

                val pendingKeys = loadAllPendingOutboxKeys().toMutableSet()
                val rowsToEnqueue = LinkedHashSet<Pair<String, String>>()
                var missingRootsSent = 0

                for ((tableName, ids) in preview.missingOnPeersByTable) {
                    for (id in ids) {
                        val tKey = MissingRecordMergeHelper.tombstoneKey(tableName, id)
                        if (tKey in allTombstones) continue
                        val bundle = MissingRecordMergeHelper.collectCompleteOperationBundle(db, tableName, id)
                        var addedAnyForRoot = false
                        for ((bTable, bId) in bundle) {
                            val bKey = MissingRecordMergeHelper.tombstoneKey(bTable, bId)
                            if (bKey in allTombstones) continue
                            if (rowsToEnqueue.add(bTable to bId)) {
                                addedAnyForRoot = true
                            }
                        }
                        if (addedAnyForRoot) missingRootsSent++
                    }
                }

                var keptLocalCount = 0
                var adoptedRemoteCount = 0
                var skippedConflictCount = 0
                val isManager = isCurrentUserManagerForAlerts()

                for ((conflict, choice) in resolvedChoices) {
                    if (choice == MergeConflictChoice.SKIP) {
                        skippedConflictCount++
                        continue
                    }
                    if (!isManager) {
                        skippedConflictCount++
                        continue
                    }
                    if (conflict.key in allTombstones) {
                        skippedConflictCount++
                        continue
                    }
                    when (choice) {
                        MergeConflictChoice.KEEP_LOCAL -> {
                            if (!conflict.supportsKeepLocal) {
                                skippedConflictCount++
                                continue
                            }
                            val bumpedTs = maxOf(now, conflict.localUpdatedAt + 1L, conflict.remoteUpdatedAt + 1L)
                            db.withTransaction {
                                db.syncDao().setApplyingRemote(true)
                                try {
                                    bumpLocalUpdatedAtForKeepLocal(conflict.tableName, conflict.entityId, bumpedTs)
                                } finally {
                                    db.syncDao().setApplyingRemote(false)
                                }
                            }
                            val bundle = MissingRecordMergeHelper.collectCompleteOperationBundle(db, conflict.tableName, conflict.entityId)
                            for ((bTable, bId) in bundle) {
                                if (MissingRecordMergeHelper.tombstoneKey(bTable, bId) !in allTombstones) {
                                    rowsToEnqueue.add(bTable to bId)
                                }
                            }
                            keptLocalCount++
                        }

                        MergeConflictChoice.USE_REMOTE -> {
                            val remoteLine = fetchRemoteRowLineFromDrive(
                                accessToken = accessToken,
                                meta = meta,
                                keyBytes = keyBytes,
                                tableName = conflict.tableName,
                                entityId = conflict.entityId,
                                preferredDeviceId = conflict.remoteDeviceId
                            )
                            if (remoteLine != null) {
                                val bumpedTs = maxOf(now, conflict.localUpdatedAt + 1L, remoteLine.updatedAt + 1L)
                                val applied = applier.forceApplyResolvedConflictLine(remoteLine, bumpedTs)
                                if (applied) {
                                    adoptedRemoteCount++
                                } else {
                                    skippedConflictCount++
                                }
                            } else {
                                skippedConflictCount++
                            }
                        }

                        MergeConflictChoice.SKIP -> Unit
                    }
                }

                // Enqueue collected full-bundle rows into sync_outbox with exact original IDs (dedup against pending)
                var enqueuedCount = 0
                val actorUid = currentUserIdProvider()
                db.withTransaction {
                    for ((tableName, entityId) in rowsToEnqueue) {
                        if ((tableName to entityId) in pendingKeys) continue
                        db.syncDao().insertOutboxEntry(
                            com.example.data.model.SyncOutboxEntity(
                                tableName = tableName,
                                entityId = entityId,
                                opType = "UPSERT",
                                createdAt = now,
                                uploaded = false,
                                actorUserId = actorUid
                            )
                        )
                        pendingKeys.add(tableName to entityId)
                        enqueuedCount++
                    }
                }

                // Push newly enqueued bundles and pull any peer segments
                val pushRes = pushPendingOutboxInternal(accessToken, keyBytes, meta.keyVersion)
                val pullRes = pullNewSegmentsInternal(accessToken, meta, keyBytes, createSafetyBackup = createSafetyBackup)

                // Recompute all balances and stock from ledgers without duplicating any movement
                db.withTransaction {
                    db.syncDao().setApplyingRemote(true)
                    try {
                        recomputer.recomputeAllInCurrentTransaction()
                    } finally {
                        db.syncDao().setApplyingRemote(false)
                    }
                }

                // Refresh parity summary on Drive (do NOT auto-upload manifest without an active request)
                if (activeRequest != null) {
                    val updatedManifest = computeLocalRecordManifest(requestId = activeRequest.requestId)
                    uploadRecordManifest(accessToken, keyBytes, meta.keyVersion, myDeviceId, updatedManifest)
                }
                uploadParitySummaryIfChanged(accessToken, keyBytes, meta.keyVersion, myDeviceId, computeLocalParitySummary())
                db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, hlc.current().encode()))

                logStore?.append(
                    "all",
                    "missing_record_merge",
                    "دمج السجلات الناقصة: إرسال $missingRootsSent عملية ($enqueuedCount صف)، تجاهل ${preview.totalSkippedTombstoned} محذوف، تعارضات (محلي: $keptLocalCount، آخر: $adoptedRemoteCount، متخطّى: $skippedConflictCount)، مستلم: ${pullRes.pulledRecords}"
                )

                MissingRecordMergeResult(
                    enqueuedBundleRows = enqueuedCount,
                    missingRecordsSent = missingRootsSent,
                    skippedTombstonedCount = preview.totalSkippedTombstoned,
                    conflictsKeptLocal = keptLocalCount,
                    conflictsAdoptedRemote = adoptedRemoteCount,
                    conflictsSkipped = skippedConflictCount,
                    pulledAfterSync = pullRes.pulledRecords,
                    safetyBackupPath = backupPath,
                    recomputationOk = true
                )
            }
        }
    }

    private fun gzipBytes(input: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(input) }
        return baos.toByteArray()
    }

    private fun gunzipBytes(input: ByteArray): ByteArray {
        return GZIPInputStream(ByteArrayInputStream(input)).use { it.readBytes() }
    }

    companion object {
        const val KEY_APPLIED_SEQ_PREFIX = "applied_seq_"
        const val KEY_GAP_RETRY_PREFIX = "gap_retry_"
        const val KEY_SNAPSHOT_REQ_PREFIX = "snap_req_"
        const val KEY_SEGMENTS_SINCE_SNAPSHOT = "segments_since_snapshot"
        const val KEY_ADOPTED_REFERENCE_EPOCH = "adopted_reference_epoch"
        const val KEY_LAST_MANIFEST_HASH = "last_record_manifest_hash"
        const val KEY_LAST_FULFILLED_MERGE_REQUEST_ID = "last_fulfilled_merge_request_id"
        const val MAX_OUTBOX_BATCH_SIZE = 1000
        const val MAX_COLLISION_RETRIES = 3
        const val DEFAULT_SNAPSHOT_INTERVAL_SEGMENTS = 20
        const val MAX_RETAINED_SNAPSHOTS = 2
        const val DEFAULT_RETRY_BASE_DELAY_MS = 500L
        const val DEFAULT_GAP_RETRY_THRESHOLD = 3
        const val DEFAULT_STALE_DEVICE_SYNC_THRESHOLD_MS = 24L * 60L * 60L * 1000L
        const val DEFAULT_LONG_PENDING_OUTBOX_THRESHOLD_MS = 6L * 60L * 60L * 1000L
        const val REFERENCE_RETENTION_MAX_AGE_MS = 14L * 24L * 60L * 60L * 1000L
        const val MAX_BACKOFF_ATTEMPTS = 4
        const val LARGE_DELETE_BATCH_THRESHOLD = 10

        internal fun shouldRetainReferenceFiles(
            meta: CloudStoreMeta,
            activePeerStates: Map<String, RemoteDeviceState>,
            nowMs: Long
        ): Boolean {
            if (meta.referenceEpoch <= 0L || meta.referenceSnapshotFileId.isNullOrBlank()) return false
            if (meta.referenceAt > 0L && (nowMs - meta.referenceAt) >= REFERENCE_RETENTION_MAX_AGE_MS) {
                return false
            }
            val activeDevices = meta.devices.filterNot { it.deviceId in meta.removedDevices }
            if (activeDevices.isEmpty()) return false
            if (activePeerStates.size < activeDevices.size) return true
            return activeDevices.any { dev ->
                (activePeerStates[dev.deviceId]?.adoptedReferenceEpoch ?: 0L) < meta.referenceEpoch
            }
        }

        /**
         * دالة نقية حتمية لحل أي تصادم في `deviceIndex` (0..35) بين الأجهزة المتساوية:
         * - الترتيب حسب `(registeredAt, deviceId)` بحيث يحتفظ الجهاز الأقدم بفهرسه.
         * - أي جهاز أحدث تصادف حصوله على نفس الفهرس يُعاد تعيينه تلقائياً لأصغر فهرس شاغر (0..35).
         */
        fun resolveDeviceIndexCollisions(devices: List<CloudDevice>): List<CloudDevice> {
            val sorted = devices.sortedWith(compareBy<CloudDevice>({ it.registeredAt }, { it.deviceId }))
            val claimed = mutableSetOf<Int>()
            val resolved = ArrayList<CloudDevice>(sorted.size)
            for (dev in sorted) {
                val validIdx = dev.deviceIndex in 0..35
                val finalIdx = if (validIdx && dev.deviceIndex !in claimed) {
                    dev.deviceIndex
                } else {
                    (0..35).firstOrNull { it !in claimed }
                        ?: throw IllegalStateException("تم بلوغ الحد الأقصى لعدد الأجهزة في المتجر (36 جهازاً)")
                }
                claimed.add(finalIdx)
                resolved.add(if (finalIdx == dev.deviceIndex) dev else dev.copy(deviceIndex = finalIdx))
            }
            return resolved
        }
    }
}
