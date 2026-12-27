package com.example.cloud

import android.util.Base64
import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.SyncConflictEntity
import com.example.data.model.SyncStateEntity
import com.example.data.model.UserEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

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
    val snapshotCreated: Boolean = false,
    val segmentsGarbageCollected: Int = 0,
    val clockSkewWarningAr: String? = null,
    val currentUserInvalidated: Boolean = false,
    val deviceIndexAssigned: Int? = null,
    val storeMeta: CloudStoreMeta? = null,
    val safetyBackupPath: String? = null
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
    private val lanBridge: com.example.cloud.lan.LanDriveSyncBridge? = null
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
            latestSnapshotHlc = snapHlc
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
            keyVersion = 1
        )
        uploadDeviceState(accessToken, keyBytes, 1, devState, existingFileId = null)

        lanBridge?.onRemoteLinesPulledFromDrive(myDeviceId, now, snapshotLines)
        db.syncDao().deleteAllOutbox()
        db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L)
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
                val deltaBatch = downloadAllPeerSegmentsInMemory(accessToken, meta, derivedKey)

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

                // Mandatory verified safety backup BEFORE any overwrite when both sides have data
                val safetyBackupPath: String? = if (localHasData && cloudHasData) {
                    onProgress?.invoke(SyncProgress(phaseLabelAr = "حفظ نسخة أمان محلية قبل الاستبدال...", completedSteps = 3, totalSteps = 5))
                    requireVerifiedSafetyBackup("pre_sync_overwrite", createSafetyBackup)
                } else {
                    null
                }

                // Persist key ONLY after choice is confirmed and backup (if needed) succeeded
                keyStore.saveKey(derivedKey, meta.keyVersion)

                val myDeviceId = deviceIdProvider()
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
                    for ((devId, seq) in deltaBatch.maxSeqByDevice) {
                        setAppliedSeqForDevice(devId, seq)
                    }
                    db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, hlc.current().encode()))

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
                        lastUploadedSeq = 0L,
                        lastSeenAt = clock(),
                        keyVersion = meta.keyVersion
                    )
                    val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                    uploadDeviceState(accessToken, derivedKey, meta.keyVersion, myState, existingStateFile?.id)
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
                        latestSnapshotHlc = snapHlc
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

                    lanBridge?.onRemoteLinesPulledFromDrive(myDeviceId, now, localLines)
                    db.syncDao().deleteAllOutbox()
                    db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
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
                        lastUploadedSeq = 0L,
                        lastSeenAt = clock(),
                        keyVersion = meta.keyVersion
                    )
                    val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                    uploadDeviceState(accessToken, derivedKey, meta.keyVersion, myState, existingStateFile?.id)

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
                    latestSnapshotHlc = snapHlc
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

                pruneOldSnapshotsKeepingLatest(
                    accessToken = accessToken,
                    keepCount = MAX_RETAINED_SNAPSHOTS,
                    protectedFileId = snapFile.id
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
                    keyVersion = newKeyVersion
                )
                val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                uploadDeviceState(accessToken, newKey, newKeyVersion, devState, existingStateFile?.id)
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

    suspend fun syncNow(
        accessToken: String,
        forceSnapshotAndGc: Boolean = false,
        createSafetyBackup: (suspend () -> String?)? = null,
        onProgress: ((SyncProgress) -> Unit)? = null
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
                val pullRes = pullNewSegmentsInternal(accessToken, meta, keyBytes, createSafetyBackup)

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

                // C) Update encrypted device_<myDeviceId>.json (only bump state protocol once upgrade can proceed cleanly)
                onProgress?.invoke(SyncProgress(phaseLabelAr = "تحديث حالة الجهاز على Google Drive...", completedSteps = 3, totalSteps = 4))
                val upgradeBlockedByCorrupt = upgradingFromProtocol != null && pullRes.corruptFilesSkipped > 0
                val myUploadedSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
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
                    keyVersion = meta.keyVersion
                )
                val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                uploadDeviceState(accessToken, keyBytes, meta.keyVersion, myState, existingStateFile?.id)

                // D) In-place protocol upgrade (snapshot WITHOUT deleting any file, then bump store_meta.protocolVersion)
                //    OR periodic Snapshot & Safe Garbage Collection for already-upgraded stores.
                var snapshotCreated = false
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
                } else if (forceSnapshotAndGc || segsSinceSnap >= snapshotIntervalSegments) {
                    val snapOutcome = createSnapshotAndSafeGc(accessToken, metaFile.id, meta, keyBytes)
                    meta = snapOutcome.updatedMeta
                    snapshotCreated = true
                    gcCount = snapOutcome.deletedSegments
                    db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L)
                }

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
                    snapshotCreated = snapshotCreated,
                    segmentsGarbageCollected = gcCount,
                    clockSkewWarningAr = pullRes.clockSkewWarningAr,
                    currentUserInvalidated = pullRes.currentUserInvalidated,
                    deviceIndexAssigned = effectiveDeviceIndex,
                    storeMeta = meta,
                    safetyBackupPath = pullRes.safetyBackupPath ?: upgradeSafetyBackupPath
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
                val myDevId = deviceIdProvider()
                val snapLines = applier.exportFullSnapshotLines(myDevId, hlc.tick().encode())
                lanBridge?.onRemoteLinesPulledFromDrive(myDevId, clock(), snapLines)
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
        val clockSkewWarningAr: String?
    )

    private suspend fun downloadAllPeerSegmentsInMemory(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray
    ): DownloadedJoinDelta {
        val myDeviceId = deviceIdProvider()
        val allLogFiles = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.LOG_SEGMENT_PREFIX)
        val candidates = allLogFiles
            .mapNotNull { file ->
                val parsed = DriveProtocolCodec.parseLogSegmentName(file.name) ?: return@mapNotNull null
                if (parsed.deviceId == myDeviceId) return@mapNotNull null
                Triple(file, parsed.deviceId, parsed.seq)
            }
            .sortedWith(compareBy<Triple<DriveSyncFile, String, Long>>({ it.second }, { it.third }))

        val segments = ArrayList<SourcedSyncSegment>()
        val maxSeqByDevice = LinkedHashMap<String, Long>()
        val blockedDevices = mutableSetOf<String>()
        var downloadedCount = 0
        var corruptFilesSkipped = 0
        var failedLinesCount = 0
        var corruptWarningMsg: String? = null

        for ((file, remoteDevId, seq) in candidates) {
            if (remoteDevId in blockedDevices) continue
            val rawBytes = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
            val decrypted = try {
                SyncCrypto.decryptEnvelope(keyBytes, rawBytes, expectedKeyVersion = meta.keyVersion)
            } catch (e: WrongKeyVersionException) {
                if (e.envelopeKeyVersion < meta.keyVersion) {
                    maxSeqByDevice[remoteDevId] = maxOf(maxSeqByDevice[remoteDevId] ?: 0L, seq)
                    continue
                }
                throw e
            }
            if (decrypted.header.deviceId != remoteDevId) {
                maxSeqByDevice[remoteDevId] = maxOf(maxSeqByDevice[remoteDevId] ?: 0L, seq)
                continue
            }
            val parsedResult = parseLinesLogged(decrypted.plaintext, file.name)
            if (parsedResult.failedLineCount > 0) {
                corruptFilesSkipped++
                failedLinesCount += parsedResult.failedLineCount
                blockedDevices.add(remoteDevId)
                corruptWarningMsg = recordCorruptSegmentAlert(file.name, parsedResult.failedLineCount)
                continue
            }
            segments.add(SourcedSyncSegment(fileName = file.name, lines = parsedResult.lines))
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
            clockSkewWarningAr = null
        )
    }

    private suspend fun pullNewSegmentsInternal(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray,
        createSafetyBackup: (suspend () -> String?)? = null
    ): PullOutcome {
        resumePendingRecomputeIfNeeded()
        val myDeviceId = deviceIdProvider()
        val allLogFiles = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.LOG_SEGMENT_PREFIX)

        val candidates = allLogFiles
            .mapNotNull { file ->
                val parsed = DriveProtocolCodec.parseLogSegmentName(file.name) ?: return@mapNotNull null
                if (parsed.deviceId == myDeviceId) return@mapNotNull null
                val appliedSeq = getAppliedSeqForDevice(parsed.deviceId)
                if (parsed.seq <= appliedSeq) return@mapNotNull null
                Triple(file, parsed.deviceId, parsed.seq)
            }
            .sortedWith(compareBy<Triple<DriveSyncFile, String, Long>>({ it.second }, { it.third }))

        var totalPulled = 0
        var downloadedCount = 0
        var corruptCount = 0
        var failedLinesCount = 0
        var corruptWarningMsg: String? = null
        var clockSkewMsg: String? = null
        var userInvalidated = false
        val totalAffected = AffectedEntities()
        val blockedDevices = mutableSetOf<String>()
        val preparedSegments = ArrayList<PreparedPullSegment>(candidates.size)
        val skippedSeqUpdates = ArrayList<Pair<String, Long>>()

        // Phase 1: Download & decrypt candidate segments in memory to inspect delete volume BEFORE touching local DB
        for ((file, remoteDevId, seq) in candidates) {
            if (remoteDevId in blockedDevices) {
                continue
            }
            val rawBytes = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
            val decrypted = try {
                SyncCrypto.decryptEnvelope(keyBytes, rawBytes, expectedKeyVersion = meta.keyVersion)
            } catch (e: WrongKeyVersionException) {
                if (e.envelopeKeyVersion < meta.keyVersion) {
                    skippedSeqUpdates.add(remoteDevId to seq)
                    continue
                }
                throw e
            } catch (e: CorruptEnvelopeException) {
                corruptCount++
                blockedDevices.add(remoteDevId)
                logStore?.append("all", "corrupt_segment_skipped", "تجاهل ملف غير مكتمل/تالف (${file.name}): ${e.message}")
                corruptWarningMsg = recordCorruptSegmentAlert(file.name, 1)
                continue
            } catch (e: DecryptionFailedException) {
                corruptCount++
                blockedDevices.add(remoteDevId)
                logStore?.append("all", "corrupt_segment_skipped", "تعذر فك تشفير الملف (${file.name}) وستتم إعادة المحاولة لاحقاً")
                corruptWarningMsg = recordCorruptSegmentAlert(file.name, 1)
                continue
            }

            if (decrypted.header.deviceId != remoteDevId) {
                corruptCount++
                skippedSeqUpdates.add(remoteDevId to seq)
                continue
            }

            val parsedResult = parseLinesLogged(decrypted.plaintext, file.name)
            if (parsedResult.failedLineCount > 0) {
                corruptCount++
                failedLinesCount += parsedResult.failedLineCount
                blockedDevices.add(remoteDevId)
                corruptWarningMsg = recordCorruptSegmentAlert(file.name, parsedResult.failedLineCount)
                continue
            }

            preparedSegments.add(PreparedPullSegment(file, remoteDevId, seq, parsedResult.lines))
        }

        // Phase 2: If this batch contains a large number of DELETE operations, create & verify a local safety backup FIRST.
        // If safety backup fails, ABORT immediately without applying a single remote delete or advancing appliedSeq!
        val incomingDeleteCount = preparedSegments.sumOf { seg ->
            seg.lines.count { line ->
                line.deviceId == seg.remoteDevId &&
                    line.op.equals("DELETE", ignoreCase = true) &&
                    SyncTableRegistry.BY_TABLE_NAME[line.table] != null
            }
        }
        val safetyBackupPath: String? = if (incomingDeleteCount >= LARGE_DELETE_BATCH_THRESHOLD) {
            requireVerifiedSafetyBackup("pre_large_delete_sync", createSafetyBackup)
        } else {
            null
        }

        // Phase 3: Commit skipped old/spoofed sequence markers and apply validated segments
        for ((devId, seq) in skippedSeqUpdates) {
            setAppliedSeqForDevice(devId, seq)
        }

        val deviceIndexMap = meta.devices.associate { it.deviceId to it.deviceIndex }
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
            totalPulled += applyRes.appliedCount
            if (applyRes.currentUserInvalidated) userInvalidated = true
            totalAffected.productIds.addAll(applyRes.affected.productIds)
            totalAffected.customerIds.addAll(applyRes.affected.customerIds)
            totalAffected.supplierIds.addAll(applyRes.affected.supplierIds)
            totalAffected.accountIds.addAll(applyRes.affected.accountIds)
            totalAffected.saleIds.addAll(applyRes.affected.saleIds)
            totalAffected.purchaseIds.addAll(applyRes.affected.purchaseIds)
            totalAffected.orderIds.addAll(applyRes.affected.orderIds)

            lanBridge?.onRemoteLinesPulledFromDrive(seg.remoteDevId, seg.seq, seg.lines)
            downloadedCount++
        }

        return PullOutcome(
            pulledRecords = totalPulled,
            segmentsDownloaded = downloadedCount,
            corruptFilesSkipped = corruptCount,
            failedLinesCount = failedLinesCount,
            corruptSegmentWarningAr = corruptWarningMsg,
            clockSkewWarningAr = clockSkewMsg,
            currentUserInvalidated = userInvalidated,
            safetyBackupPath = safetyBackupPath
        )
    }

    private data class PushOutcome(
        val pushedRecords: Int,
        val segmentsUploaded: Int
    )

    private suspend fun pushPendingOutboxInternal(
        accessToken: String,
        keyBytes: ByteArray,
        keyVersion: Int
    ): PushOutcome {
        val myDeviceId = deviceIdProvider()
        var totalPushed = 0
        var totalSegments = 0

        while (true) {
            val batch = db.syncDao().getPendingOutboxBatch(MAX_OUTBOX_BATCH_SIZE)
            if (batch.isEmpty()) break

            val maxSeq = batch.maxOf { it.seq }
            val dedup = LinkedHashMap<Pair<String, String>, com.example.data.model.SyncOutboxEntity>()
            for (item in batch) {
                dedup[item.tableName to item.entityId] = item
            }

            val lines = ArrayList<SyncLogLine>(dedup.size)
            val pushedWithOutboxSeq = ArrayList<Pair<Long, SyncLogLine>>(dedup.size)
            for (item in dedup.values) {
                if (SyncTableRegistry.BY_TABLE_NAME[item.tableName] == null) continue

                val tickHlc = hlc.tick().encode()
                if (item.opType == "DELETE") {
                    val deleteTs = db.syncDao().getTombstone(item.tableName, item.entityId)?.deletedAt ?: item.createdAt
                    val line = SyncLogLine(
                        table = item.tableName,
                        id = item.entityId,
                        op = "DELETE",
                        hlc = tickHlc,
                        deviceId = myDeviceId,
                        updatedAt = deleteTs,
                        payload = null
                    )
                    lines.add(line)
                    pushedWithOutboxSeq.add(item.seq to line)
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
                    val line = SyncLogLine(
                        table = item.tableName,
                        id = item.entityId,
                        op = item.opType,
                        hlc = tickHlc,
                        deviceId = myDeviceId,
                        updatedAt = ts,
                        payload = payload,
                        originHlc = originHlc
                    )
                    lines.add(line)
                    pushedWithOutboxSeq.add(item.seq to line)
                }
            }

            if (lines.isNotEmpty()) {
                val nextSegSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L) + 1L
                val plainBytes = lines.joinToString("\n") { it.toJsonLine() }.toByteArray(Charsets.UTF_8)
                val encBytes = SyncCrypto.encryptEnvelope(
                    keyBytes = keyBytes,
                    plaintext = plainBytes,
                    keyVersion = keyVersion,
                    deviceId = myDeviceId,
                    seq = nextSegSeq,
                    payloadType = "SEGMENT"
                )
                val fileName = DriveProtocolCodec.logSegmentFileName(myDeviceId, nextSegSeq)
                retryWithBackoff {
                    transport.uploadFile(
                        accessToken = accessToken,
                        name = fileName,
                        mimeType = DriveProtocolCodec.MIME_MSYNC,
                        bytes = encBytes
                    )
                }
                db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, nextSegSeq)
                totalPushed += lines.size
                totalSegments++
            }

            // Preserve local changes in lan_sync_log BEFORE Drive prunes sync_outbox
            lanBridge?.onLocalOutboxPushedToDrive(pushedWithOutboxSeq, maxSeq)

            db.syncDao().markOutboxUploadedUpTo(maxSeq)
            db.syncDao().pruneUploadedOutboxUpTo(maxSeq)
        }

        // Hub-only relay: upload LAN peer changes that have not reached Drive yet
        if (lanBridge != null) {
            while (true) {
                val relayBatch = lanBridge.getPendingLanRelayLines(MAX_OUTBOX_BATCH_SIZE)
                if (relayBatch.lines.isEmpty()) break

                val nextSegSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L) + 1L
                val plainBytes = relayBatch.lines.joinToString("\n") { it.toJsonLine() }.toByteArray(Charsets.UTF_8)
                val encBytes = SyncCrypto.encryptEnvelope(
                    keyBytes = keyBytes,
                    plaintext = plainBytes,
                    keyVersion = keyVersion,
                    deviceId = myDeviceId,
                    seq = nextSegSeq,
                    payloadType = "SEGMENT"
                )
                val fileName = DriveProtocolCodec.logSegmentFileName(myDeviceId, nextSegSeq)
                retryWithBackoff {
                    transport.uploadFile(
                        accessToken = accessToken,
                        name = fileName,
                        mimeType = DriveProtocolCodec.MIME_MSYNC,
                        bytes = encBytes
                    )
                }
                db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, nextSegSeq)
                lanBridge.markLanRelayLinesUploaded(relayBatch.maxLanSeq)
                totalPushed += relayBatch.lines.size
                totalSegments++
            }
        }

        return PushOutcome(pushedRecords = totalPushed, segmentsUploaded = totalSegments)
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
            latestSnapshotHlc = snapHlc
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

        // After store_meta.json commits the new snapshot, prune old snapshots keeping the newest 2.
        pruneOldSnapshotsKeepingLatest(
            accessToken = accessToken,
            keepCount = MAX_RETAINED_SNAPSHOTS,
            protectedFileId = snapFile.id
        )

        // Safe Garbage Collection: delete old log_<dev>_<seq>.msync ONLY if ALL active (non-removed) peer devices
        // (other than <dev>) have confirmed lastAppliedSeqByDevice[<dev>] >= <seq>.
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

        var deleted = 0
        if (deviceStates.size == allPeers.size) {
            val allLogs = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.LOG_SEGMENT_PREFIX)
            for (file in allLogs) {
                val parsed = DriveProtocolCodec.parseLogSegmentName(file.name) ?: continue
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

    private suspend fun resumePendingRecomputeIfNeeded() {
        val raw = db.syncDao().getStateValue(KEY_PENDING_RECOMPUTE_AFFECTED) ?: return
        val affected = decodeAffectedEntities(raw)
        db.withTransaction {
            db.syncDao().setApplyingRemote(true)
            try {
                if (!affected.isEmpty()) {
                    recomputer.recomputeAffectedInCurrentTransaction(affected)
                }
                db.syncDao().deleteStateKey(KEY_PENDING_RECOMPUTE_AFFECTED)
            } finally {
                db.syncDao().setApplyingRemote(false)
            }
        }
    }

    private suspend fun pruneOldSnapshotsKeepingLatest(
        accessToken: String,
        keepCount: Int = MAX_RETAINED_SNAPSHOTS,
        protectedFileId: String? = null
    ): Int {
        val safeKeep = keepCount.coerceAtLeast(1)
        val snapshots = runCatching {
            listAllFilesWithPrefix(accessToken, DriveProtocolCodec.SNAPSHOT_PREFIX)
                .filter { it.name.startsWith(DriveProtocolCodec.SNAPSHOT_PREFIX) && it.name.endsWith(".msync") }
        }.getOrNull() ?: return 0

        if (snapshots.size <= safeKeep) return 0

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
            if (!protectedFileId.isNullOrBlank() && oldSnapshot.id == protectedFileId) continue
            runCatching {
                transport.deleteFile(accessToken, oldSnapshot.id)
                deleted++
            }
        }
        return deleted
    }

    companion object {
        const val KEY_APPLIED_SEQ_PREFIX = "applied_seq_"
        const val KEY_SEGMENTS_SINCE_SNAPSHOT = "segments_since_snapshot"
        const val KEY_PENDING_RECOMPUTE_AFFECTED = "pending_recompute_affected"
        const val MAX_OUTBOX_BATCH_SIZE = 1000
        const val DEFAULT_SNAPSHOT_INTERVAL_SEGMENTS = 20
        const val MAX_RETAINED_SNAPSHOTS = 2
        const val DEFAULT_RETRY_BASE_DELAY_MS = 500L
        const val MAX_BACKOFF_ATTEMPTS = 4
        const val LARGE_DELETE_BATCH_THRESHOLD = 10

        internal fun encodeAffectedEntities(affected: AffectedEntities): String {
            fun Set<String>.toJsonArray(): JSONArray = JSONArray().apply { forEach { put(it) } }
            return JSONObject().apply {
                put("productIds", affected.productIds.toJsonArray())
                put("customerIds", affected.customerIds.toJsonArray())
                put("supplierIds", affected.supplierIds.toJsonArray())
                put("accountIds", affected.accountIds.toJsonArray())
                put("saleIds", affected.saleIds.toJsonArray())
                put("purchaseIds", affected.purchaseIds.toJsonArray())
                put("orderIds", affected.orderIds.toJsonArray())
            }.toString()
        }

        internal fun decodeAffectedEntities(raw: String?): AffectedEntities {
            val out = AffectedEntities()
            if (raw.isNullOrBlank()) return out
            runCatching {
                val obj = JSONObject(raw)
                fun readInto(key: String, target: MutableSet<String>) {
                    val arr = obj.optJSONArray(key) ?: return
                    for (i in 0 until arr.length()) {
                        val id = arr.optString(i)
                        if (id.isNotBlank()) target.add(id)
                    }
                }
                readInto("productIds", out.productIds)
                readInto("customerIds", out.customerIds)
                readInto("supplierIds", out.supplierIds)
                readInto("accountIds", out.accountIds)
                readInto("saleIds", out.saleIds)
                readInto("purchaseIds", out.purchaseIds)
                readInto("orderIds", out.orderIds)
            }
            return out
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
