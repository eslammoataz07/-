package com.example.cloud

import android.util.Base64
import com.example.data.local.AppDatabase
import com.example.data.model.SyncConflictEntity
import com.example.data.model.SyncStateEntity
import com.example.data.model.UserEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    val snapshotCreated: Boolean = false,
    val segmentsGarbageCollected: Int = 0,
    val clockSkewWarningAr: String? = null,
    val currentUserInvalidated: Boolean = false,
    val storeMeta: CloudStoreMeta? = null
)

/**
 * محرك المزامنة الكامل عبر Google Drive (`appDataFolder`) بتشفير طرف-لطرف (AES-256-GCM + PBKDF2 310k).
 *
 * المبادئ المعمارية:
 * - كل جهاز يكتب ملفاته فقط (`log_<deviceId>_<seq>.msync` و `device_<deviceId>.json`) -> لا تعارض كتابة على Drive.
 * - ملف `store_meta.json` يكتبه الجهاز الأساسي فقط (قائمة الأجهزة المعتمدة + `deviceIndex` + ملح ومُتحقّق كلمة مرور المزامنة).
 * - الأجهزة غير المعتمدة تكتب `join_request_<deviceId>.json` فقط ولا تطبّق ولا ترفع أي بيانات تجارية قبل موافقة الأساسي.
 * - بعد كل سحب، يُعيد [LedgerRecomputer] حساب الأرصدة والمخزون والحقول المشتقة للفواتير في معاملة Room واحدة.
 */
class SyncEngine(
    val db: AppDatabase,
    private val transport: DriveSyncTransport,
    private val keyStore: SyncKeyStore,
    private val deviceIdProvider: () -> String,
    private val deviceNameProvider: () -> String = { "جهاز متجري" },
    private val appVersionProvider: () -> String = { "1.0" },
    private val onDeviceIndexAssigned: (Int) -> Unit = {},
    private val logStore: SyncLogStore? = null,
    private val currentUserIdProvider: () -> String? = { null },
    private val onCurrentUserInvalidated: (suspend () -> Unit)? = null,
    private val onJoinCompletedPostReset: (suspend () -> Unit)? = null,
    private val isAppLockEnabledProvider: () -> Boolean = { true },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val retryBaseDelayMs: Long = DEFAULT_RETRY_BASE_DELAY_MS,
    private val snapshotIntervalSegments: Int = DEFAULT_SNAPSHOT_INTERVAL_SEGMENTS
) {
    val applier = SyncLocalApplier(db = db, currentUserIdProvider = currentUserIdProvider)
    val recomputer = LedgerRecomputer(db = db)

    private val syncMutex = Mutex()
    private val pausedForRestore = AtomicBoolean(false)
    private val hlc by lazy { HybridLogicalClock(deviceIdProvider(), clock) }

    val isApplyingRemote: Boolean
        get() = applier.isApplyingRemote

    fun pauseForRestore() {
        pausedForRestore.set(true)
    }

    fun resumeAfterRestore() {
        pausedForRestore.set(false)
    }

    fun isPausedForRestore(): Boolean = pausedForRestore.get()

    private fun requireGuardsSatisfied() {
        if (pausedForRestore.get()) throw IllegalStateException("SYNC_PAUSED_FOR_RESTORE")
        if (!isAppLockEnabledProvider()) throw IllegalStateException("APP_LOCK_REQUIRED")
    }

    /**
     * يضمن قبل رفع اللقطة الأولية من الجهاز الأساسي أن جميع المستخدمين النشطين لديهم
     * `pinHash` و `pinSalt` مشتقّان بـ PBKDF2 (مع ترقية تلقائية محلية لأي `pinCode` نصي قديم إن وُجد).
     */
    private suspend fun ensureActiveUsersHaveHashedPins() {
        val activeUsers = db.userDao().getAllUsersList().filter { it.isActive }
        for (user in activeUsers) {
            if ((user.pinHash.isBlank() || user.pinSalt.isBlank()) && user.pinCode.isNotBlank()) {
                val salt = com.example.util.SecurityUtils.generateSalt()
                val hash = com.example.util.SecurityUtils.hashPin(user.pinCode, salt)
                db.userDao().insertUser(
                    user.copy(
                        pinCode = "",
                        pinHash = hash,
                        pinSalt = salt,
                        updatedAt = clock()
                    )
                )
            }
        }
        val refreshed = db.userDao().getAllUsersList().filter { it.isActive }
        if (refreshed.any { it.pinHash.isBlank() || it.pinSalt.isBlank() }) {
            throw IllegalStateException("USERS_PIN_REQUIRED")
        }
    }

    // =========================================================================
    // 1. Primary Store Setup (إنشاء المتجر كجهاز أساسي + E2EE + لقطة أولية)
    // =========================================================================

    suspend fun createStoreAsPrimary(
        accessToken: String,
        storeId: String,
        storeName: String,
        syncPassword: String,
        actor: UserEntity? = null,
        onProgress: ((SyncProgress) -> Unit)? = null
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireGuardsSatisfied()
                val validPass = SyncCrypto.validateSyncPassword(syncPassword).getOrThrow()
                ensureActiveUsersHaveHashedPins()

                // Check if store_meta.json already exists on Drive
                val existingMetaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                if (existingMetaFile != null) {
                    throw IllegalStateException("STORE_ALREADY_EXISTS")
                }

                onProgress?.invoke(SyncProgress(phaseLabelAr = "تجهيز القيود الافتتاحية للأرصدة والمخزون...", completedSteps = 1, totalSteps = 5))
                recomputer.ensureOpeningMovementsForPrimary(actor)

                onProgress?.invoke(SyncProgress(phaseLabelAr = "اشتقاق مفتاح التشفير (PBKDF2)...", completedSteps = 2, totalSteps = 5))
                val salt = SyncCrypto.generateSalt()
                val keyBytes = SyncCrypto.deriveKey(validPass, salt)
                val verifier = SyncCrypto.createVerifier(keyBytes)
                val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
                keyStore.saveKey(keyBytes, keyVersion = 1)

                val myDeviceId = deviceIdProvider()
                val myDeviceName = deviceNameProvider()
                onDeviceIndexAssigned(0)
                db.syncDao().setDeviceId(myDeviceId)

                val now = clock()
                val snapHlc = hlc.tick().encode()
                db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, snapHlc))

                onProgress?.invoke(SyncProgress(phaseLabelAr = "تصدير وتشفير اللقطة الأولية للمتجر...", completedSteps = 3, totalSteps = 5))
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

                onProgress?.invoke(SyncProgress(phaseLabelAr = "حفظ بيانات المتجر (store_meta.json) على Google Drive...", completedSteps = 4, totalSteps = 5))
                val primaryDevice = CloudDevice(
                    deviceId = myDeviceId,
                    name = myDeviceName,
                    role = CloudDeviceRole.PRIMARY,
                    deviceIndex = 0,
                    active = true,
                    appVersion = appVersionProvider(),
                    createdAt = now,
                    lastSeenAt = now
                )
                val meta = CloudStoreMeta(
                    storeId = storeId,
                    name = storeName.ifBlank { "متجري" },
                    createdAt = now,
                    schemaVersion = CloudStoreMeta.CURRENT_SYNC_SCHEMA_VERSION,
                    primaryDeviceId = myDeviceId,
                    primaryDeviceName = myDeviceName,
                    requiresAppLock = true,
                    bootstrapCompleted = true,
                    approvedDevices = listOf(primaryDevice),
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

                // Upload encrypted device_<primaryId>.json
                val devState = RemoteDeviceState(
                    deviceId = myDeviceId,
                    deviceName = myDeviceName,
                    lastAppliedSeqByDevice = emptyMap(),
                    lastUploadedSeq = 0L,
                    lastSeenAt = now,
                    keyVersion = 1
                )
                uploadDeviceState(accessToken, keyBytes, 1, devState, existingFileId = null)

                // Clear pre-bootstrap outbox since everything is already in snapshot
                db.syncDao().deleteAllOutbox()
                db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
                db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L)
                val startToken = retryWithBackoff { transport.getStartPageToken(accessToken) }
                db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_DRIVE_START_PAGE_TOKEN, startToken))

                onProgress?.invoke(SyncProgress(phaseLabelAr = "تم تفعيل المزامنة السحابية على Google Drive", completedSteps = 5, totalSteps = 5))
                logStore?.append("all", "bootstrap_primary", "تم إنشاء المتجر على Google Drive ورفع اللقطة الأولية (${snapshotLines.size} سجل)")
                meta
            }
        }
    }

    /**
     * ربط ومزامنة فورية بضغطة واحدة عبر حساب Gmail فقط (بدون كلمة مرور مزامنة إضافية وبدون خطوة موافقة يدوية):
     * - إذا كان هذا أول جهاز على حساب Gmail: ينشئ المتجر تلقائياً كجهاز أساسي ويرفع لقطة أولية مشفّرة.
     * - إذا كان المتجر موجوداً بالفعل على نفس حساب Gmail: يسجّل الجهاز تلقائياً ويسحب كافة بيانات المتجر ويعيد حساب الأرصدة والمخزون فوراً.
     */
    suspend fun autoConnectWithGmail(
        accessToken: String,
        storeId: String,
        storeName: String,
        actor: UserEntity? = null,
        onProgress: ((SyncProgress) -> Unit)? = null
    ): Result<SyncCycleReport> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                if (pausedForRestore.get()) throw IllegalStateException("SYNC_PAUSED_FOR_RESTORE")
                val autoPassword = deriveAutoSyncPassword(storeId)
                val myDeviceId = deviceIdProvider()
                val myDeviceName = deviceNameProvider()
                val now = clock()

                val existingMetaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                if (existingMetaFile == null) {
                    // أول جهاز على حساب Gmail -> إنشاء المتجر تلقائياً ورفع اللقطة الأولية
                    ensureActiveUsersHaveHashedPins()
                    onProgress?.invoke(SyncProgress(phaseLabelAr = "تجهيز بيانات المتجر للرفع الأولي...", completedSteps = 1, totalSteps = 4))
                    recomputer.ensureOpeningMovementsForPrimary(actor)

                    val salt = SyncCrypto.generateSalt()
                    val keyBytes = SyncCrypto.deriveKey(autoPassword, salt)
                    val verifier = SyncCrypto.createVerifier(keyBytes)
                    val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
                    keyStore.saveKey(keyBytes, keyVersion = 1)

                    onDeviceIndexAssigned(0)
                    db.syncDao().setDeviceId(myDeviceId)
                    val snapHlc = hlc.tick().encode()
                    db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, snapHlc))

                    onProgress?.invoke(SyncProgress(phaseLabelAr = "رفع بيانات المتجر على Google Drive...", completedSteps = 2, totalSteps = 4))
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

                    onProgress?.invoke(SyncProgress(phaseLabelAr = "تفعيل المزامنة على هذا الجهاز...", completedSteps = 3, totalSteps = 4))
                    val primaryDevice = CloudDevice(
                        deviceId = myDeviceId,
                        name = myDeviceName,
                        role = CloudDeviceRole.PRIMARY,
                        deviceIndex = 0,
                        active = true,
                        appVersion = appVersionProvider(),
                        createdAt = now,
                        lastSeenAt = now
                    )
                    val meta = CloudStoreMeta(
                        storeId = storeId,
                        name = storeName.ifBlank { "متجري" },
                        createdAt = now,
                        schemaVersion = CloudStoreMeta.CURRENT_SYNC_SCHEMA_VERSION,
                        primaryDeviceId = myDeviceId,
                        primaryDeviceName = myDeviceName,
                        requiresAppLock = false,
                        bootstrapCompleted = true,
                        approvedDevices = listOf(primaryDevice),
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
                        lastAppliedSeqByDevice = emptyMap(),
                        lastUploadedSeq = 0L,
                        lastSeenAt = now,
                        keyVersion = 1
                    )
                    uploadDeviceState(accessToken, keyBytes, 1, devState, existingFileId = null)
                    db.syncDao().deleteAllOutbox()
                    db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
                    db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L)
                    val startToken = retryWithBackoff { transport.getStartPageToken(accessToken) }
                    db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_DRIVE_START_PAGE_TOKEN, startToken))

                    onProgress?.invoke(SyncProgress(phaseLabelAr = "تم ربط الجهاز وتفعيل المزامنة بنجاح", completedSteps = 4, totalSteps = 4))
                    logStore?.append("all", "gmail_auto_primary", "تم ربط الجهاز الأول بحساب Gmail ورفع ${snapshotLines.size} سجل")
                    return@runCatching SyncCycleReport(
                        pushedRecords = snapshotLines.size,
                        segmentsUploaded = 1,
                        snapshotCreated = true,
                        storeMeta = meta
                    )
                }

                // المتجر موجود بالفعل على نفس حساب Gmail -> تسجيل تلقائي + سحب كامل البيانات
                onProgress?.invoke(SyncProgress(phaseLabelAr = "جاري ربط الجهاز بالمتجر...", completedSteps = 1, totalSteps = 4))
                var meta = DriveProtocolCodec.decodeStoreMeta(
                    retryWithBackoff { transport.downloadFile(accessToken, existingMetaFile.id) }
                )

                val derivedKey = SyncCrypto.verifyPassword(
                    password = autoPassword,
                    saltB64 = meta.encryptionSaltB64,
                    expectedVerifierB64 = meta.encryptionVerifierB64
                ) ?: keyStore.loadKey()?.takeIf { keyStore.getKeyVersion() == meta.keyVersion }
                    ?: throw SecurityException("SYNC_PASSWORD_INVALID")

                keyStore.saveKey(derivedKey, meta.keyVersion)

                val existingDevice = meta.findDevice(myDeviceId)
                val myDeviceEntry = if (existingDevice != null) {
                    if (!existingDevice.active) throw SecurityException("DEVICE_DISABLED")
                    existingDevice
                } else {
                    val assignedIndex = meta.nextFreeDeviceIndex()
                    val added = CloudDevice(
                        deviceId = myDeviceId,
                        name = myDeviceName,
                        role = CloudDeviceRole.SECONDARY,
                        deviceIndex = assignedIndex,
                        active = true,
                        appVersion = appVersionProvider(),
                        createdAt = now,
                        lastSeenAt = now
                    )
                    meta = meta.copy(approvedDevices = meta.approvedDevices + added)
                    retryWithBackoff {
                        transport.uploadFile(
                            accessToken = accessToken,
                            name = DriveProtocolCodec.STORE_META_FILE_NAME,
                            mimeType = DriveProtocolCodec.MIME_JSON,
                            bytes = DriveProtocolCodec.encodeStoreMeta(meta),
                            existingFileId = existingMetaFile.id
                        )
                    }
                    added
                }

                onDeviceIndexAssigned(myDeviceEntry.deviceIndex)
                db.syncDao().setDeviceId(myDeviceId)

                onProgress?.invoke(SyncProgress(phaseLabelAr = "جاري تحميل بيانات المتجر والمستخدمين...", completedSteps = 2, totalSteps = 4))
                val isFirstFreshPull = existingDevice == null || existingDevice.role == CloudDeviceRole.SECONDARY
                val snapId = meta.latestSnapshotFileId
                val snapshotLines: List<SyncLogLine> = if (!snapId.isNullOrBlank()) {
                    val snapBytes = retryWithBackoff { transport.downloadFile(accessToken, snapId) }
                    val decrypted = SyncCrypto.decryptEnvelope(derivedKey, snapBytes, expectedKeyVersion = meta.keyVersion)
                    String(decrypted.plaintext, Charsets.UTF_8)
                        .lineSequence()
                        .mapNotNull { SyncLogLine.fromJsonLine(it) }
                        .toList()
                } else {
                    emptyList()
                }
                val deltaBatch = downloadPendingSegmentsForJoin(accessToken, meta, derivedKey)
                meta.latestSnapshotHlc?.let { hlc.restore(it) }
                for (seg in deltaBatch.segments) {
                    val segDevId = DriveProtocolCodec.parseLogSegmentName(seg.fileName)?.deviceId
                    for (line in seg.lines) {
                        if (segDevId != null && line.deviceId == segDevId) {
                            HlcTimestamp.parse(line.hlc)?.let { hlc.receive(it) }
                        }
                    }
                }

                onProgress?.invoke(SyncProgress(phaseLabelAr = "تطبيق بيانات المتجر والمستخدمين وإعادة حساب الأرصدة...", completedSteps = 3, totalSteps = 4))
                val pulledRecords: Int
                if (isFirstFreshPull) {
                    val requireActiveUser = snapshotLines.any { it.table == SyncTableRegistry.TABLE_USERS } ||
                        deltaBatch.segments.any { seg -> seg.lines.any { it.table == SyncTableRegistry.TABLE_USERS } } ||
                        db.userDao().getAllUsersList().any { it.isActive }
                    val applyRes = applier.replaceAllDataAtomicallyForJoin(
                        snapshotLines = snapshotLines,
                        deltaSegments = deltaBatch.segments,
                        primaryDeviceId = meta.primaryDeviceId,
                        requireAtLeastOneActiveUser = requireActiveUser
                    ) {
                        recomputer.recomputeAllInCurrentTransaction()
                    }
                    pulledRecords = applyRes.appliedCount
                } else {
                    var count = 0
                    if (snapshotLines.isNotEmpty()) {
                        count += applier.applyLinesChunked(snapshotLines, meta.primaryDeviceId, isSnapshot = true).appliedCount
                    }
                    for (seg in deltaBatch.segments) {
                        if (seg.lines.isNotEmpty()) {
                            count += applier.applyLinesChunked(
                                lines = seg.lines,
                                primaryDeviceId = meta.primaryDeviceId,
                                isSnapshot = false,
                                sourceFileName = seg.fileName
                            ).appliedCount
                        }
                    }
                    recomputer.recomputeAll()
                    pulledRecords = count
                }
                for ((devId, seq) in deltaBatch.maxSeqByDevice) {
                    setAppliedSeqForDevice(devId, seq)
                }
                db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, hlc.current().encode()))

                val myState = RemoteDeviceState(
                    deviceId = myDeviceId,
                    deviceName = myDeviceName,
                    lastAppliedSeqByDevice = loadAppliedSeqMap(),
                    lastUploadedSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L),
                    lastSeenAt = clock(),
                    keyVersion = meta.keyVersion
                )
                val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                uploadDeviceState(accessToken, derivedKey, meta.keyVersion, myState, existingStateFile?.id)
                db.syncDao().deleteAllOutbox()

                val startToken = retryWithBackoff { transport.getStartPageToken(accessToken) }
                db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_DRIVE_START_PAGE_TOKEN, startToken))

                onProgress?.invoke(SyncProgress(phaseLabelAr = "تم ربط الجهاز ومزامنة البيانات بنجاح", completedSteps = 4, totalSteps = 4))
                if (isFirstFreshPull) {
                    (onJoinCompletedPostReset ?: onCurrentUserInvalidated)?.invoke()
                }
                logStore?.append("all", "gmail_auto_join", "تم ربط الجهاز تلقائياً بحساب Gmail وسحب $pulledRecords سجل (فهرس #${myDeviceEntry.deviceIndex})")
                SyncCycleReport(
                    pulledRecords = pulledRecords,
                    segmentsDownloaded = deltaBatch.segmentsDownloaded + if (!snapId.isNullOrBlank()) 1 else 0,
                    corruptFilesSkipped = 0,
                    clockSkewWarningAr = deltaBatch.clockSkewWarningAr,
                    currentUserInvalidated = isFirstFreshPull,
                    storeMeta = meta
                )
            }
        }
    }

    // =========================================================================
    // 2. Fetch store_meta.json & Join Request Flow (Secondary Device)
    // =========================================================================

    suspend fun fetchStoreMeta(accessToken: String): Result<CloudStoreMeta?> = withContext(Dispatchers.IO) {
        runCatching {
            val file = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                ?: return@runCatching null
            val bytes = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
            DriveProtocolCodec.decodeStoreMeta(bytes)
        }
    }

    /**
     * يرسل الجهاز الثانوي طلب انضمام `join_request_<deviceId>.json` بعد التحقق من كلمة مرور المزامنة محلياً.
     * عند كلمة مرور خاطئة: يرفض فوراً بـ `SYNC_PASSWORD_INVALID` دون أي تعديل على قاعدة البيانات المحلية!
     */
    suspend fun requestJoinAsSecondary(
        accessToken: String,
        syncPassword: String
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireGuardsSatisfied()
                val meta = fetchStoreMeta(accessToken).getOrThrow()
                    ?: throw IllegalStateException("STORE_NOT_FOUND")

                val derivedKey = SyncCrypto.verifyPassword(
                    password = syncPassword.trim(),
                    saltB64 = meta.encryptionSaltB64,
                    expectedVerifierB64 = meta.encryptionVerifierB64
                ) ?: throw SecurityException("SYNC_PASSWORD_INVALID")

                keyStore.saveKey(derivedKey, meta.keyVersion)

                val myDeviceId = deviceIdProvider()
                val alreadyApproved = meta.findDevice(myDeviceId)
                if (alreadyApproved == null) {
                    val req = JoinRequestEntry(
                        deviceId = myDeviceId,
                        deviceName = deviceNameProvider(),
                        appVersion = appVersionProvider(),
                        requestedAt = clock()
                    )
                    val fileName = DriveProtocolCodec.joinRequestFileName(myDeviceId)
                    val existing = findFileByExactName(accessToken, fileName)
                    retryWithBackoff {
                        transport.uploadFile(
                            accessToken = accessToken,
                            name = fileName,
                            mimeType = DriveProtocolCodec.MIME_JSON,
                            bytes = DriveProtocolCodec.encodeJoinRequest(req),
                            existingFileId = existing?.id
                        )
                    }
                    logStore?.append("all", "join_request_sent", "تم إرسال طلب انضمام بانتظار موافقة الجهاز الأساسي")
                }
                meta
            }
        }
    }

    /**
     * يستكمل الجهاز الثانوي الانضمام بعد موافقة مدير الجهاز الأساسي:
     * يمسح البيانات المحلية، ينزّل آخر لقطة مشفّرة + السجلات الأحدث، ويعيد حساب الأرصدة والمخزون.
     * يرفض تماماً أي تنفيذ إذا لم يكن الجهاز معتمداً ونشطاً في `store_meta.json`!
     */
    suspend fun completeJoinIfApproved(
        accessToken: String,
        onProgress: ((SyncProgress) -> Unit)? = null
    ): Result<SyncCycleReport> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireGuardsSatisfied()
                val meta = fetchStoreMeta(accessToken).getOrThrow()
                    ?: throw IllegalStateException("STORE_NOT_FOUND")
                val myDeviceId = deviceIdProvider()
                val myEntry = meta.findDevice(myDeviceId)
                    ?: throw SecurityException("DEVICE_NOT_APPROVED")
                if (!myEntry.active) {
                    throw SecurityException("DEVICE_DISABLED")
                }

                val keyBytes = keyStore.loadKey()
                    ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                if (keyStore.getKeyVersion() != meta.keyVersion) {
                    throw SecurityException("SYNC_KEY_ROTATED")
                }

                onProgress?.invoke(SyncProgress(phaseLabelAr = "جاري تحميل بيانات المتجر والمستخدمين...", completedSteps = 1, totalSteps = 4))

                // 1) Download & decrypt snapshot + all post-snapshot segments into memory FIRST.
                //    Local DB stays 100% untouched if network/decryption fails!
                val snapId = meta.latestSnapshotFileId
                val snapshotLines: List<SyncLogLine> = if (!snapId.isNullOrBlank()) {
                    val snapBytes = retryWithBackoff { transport.downloadFile(accessToken, snapId) }
                    val decrypted = SyncCrypto.decryptEnvelope(keyBytes, snapBytes, expectedKeyVersion = meta.keyVersion)
                    String(decrypted.plaintext, Charsets.UTF_8)
                        .lineSequence()
                        .mapNotNull { SyncLogLine.fromJsonLine(it) }
                        .toList()
                } else {
                    emptyList()
                }

                onProgress?.invoke(SyncProgress(phaseLabelAr = "جاري تحميل التعديلات اللاحقة...", completedSteps = 2, totalSteps = 4))
                val deltaBatch = downloadPendingSegmentsForJoin(accessToken, meta, keyBytes)

                // 2) Atomically wipe local data (including local default admin), apply snapshot + deltas,
                //    verify active users exist, and recompute balances/stock inside ONE Room transaction.
                onProgress?.invoke(SyncProgress(phaseLabelAr = "تطبيق بيانات المتجر والمستخدمين وإعادة حساب الأرصدة...", completedSteps = 3, totalSteps = 4))
                val requireActiveUser = snapshotLines.any { it.table == SyncTableRegistry.TABLE_USERS } ||
                    deltaBatch.segments.any { seg -> seg.lines.any { it.table == SyncTableRegistry.TABLE_USERS } } ||
                    db.userDao().getAllUsersList().any { it.isActive }
                val applyRes = applier.replaceAllDataAtomicallyForJoin(
                    snapshotLines = snapshotLines,
                    deltaSegments = deltaBatch.segments,
                    primaryDeviceId = meta.primaryDeviceId,
                    requireAtLeastOneActiveUser = requireActiveUser
                ) {
                    recomputer.recomputeAllInCurrentTransaction()
                }
                val pulledRecords = applyRes.appliedCount

                // 3) Persist device index, HLC, applied segment cursors, and Drive state AFTER atomic DB commit
                onDeviceIndexAssigned(myEntry.deviceIndex)
                db.syncDao().setDeviceId(myDeviceId)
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
                    deviceName = deviceNameProvider(),
                    lastAppliedSeqByDevice = loadAppliedSeqMap(),
                    lastUploadedSeq = 0L,
                    lastSeenAt = clock(),
                    keyVersion = meta.keyVersion
                )
                val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                uploadDeviceState(accessToken, keyBytes, meta.keyVersion, myState, existingStateFile?.id)

                val startToken = retryWithBackoff { transport.getStartPageToken(accessToken) }
                db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_DRIVE_START_PAGE_TOKEN, startToken))

                onProgress?.invoke(SyncProgress(phaseLabelAr = "اكتمل انضمام الجهاز الثانوي بنجاح", completedSteps = 4, totalSteps = 4))
                (onJoinCompletedPostReset ?: onCurrentUserInvalidated)?.invoke()
                logStore?.append("all", "join_completed", "اكتمل سحب اللقطة والبيانات ($pulledRecords سجل، deviceIndex=${myEntry.deviceIndex})")

                SyncCycleReport(
                    pulledRecords = pulledRecords,
                    segmentsDownloaded = deltaBatch.segmentsDownloaded,
                    corruptFilesSkipped = 0,
                    clockSkewWarningAr = deltaBatch.clockSkewWarningAr,
                    currentUserInvalidated = true,
                    storeMeta = meta
                )
            }
        }
    }

    // =========================================================================
    // 3. Primary Device Admin Operations (Approve/Reject/Transfer/Remove)
    // =========================================================================

    suspend fun listPendingJoinRequests(accessToken: String): Result<List<JoinRequestEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val page = retryWithBackoff {
                transport.listFiles(accessToken, namePrefix = DriveProtocolCodec.JOIN_REQUEST_PREFIX)
            }
            val list = mutableListOf<JoinRequestEntry>()
            for (file in page.files) {
                try {
                    val bytes = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
                    list.add(DriveProtocolCodec.decodeJoinRequest(bytes))
                } catch (_: Exception) {
                    // Skip malformed join request file
                }
            }
            list.sortedByDescending { it.requestedAt }
        }
    }

    suspend fun approveJoinRequest(
        accessToken: String,
        request: JoinRequestEntry
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                    ?: throw IllegalStateException("STORE_NOT_FOUND")
                val meta = DriveProtocolCodec.decodeStoreMeta(retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) })
                val myDeviceId = deviceIdProvider()
                if (meta.primaryDeviceId != myDeviceId) {
                    throw SecurityException("ONLY_PRIMARY_CAN_APPROVE")
                }

                val existing = meta.findDevice(request.deviceId)
                val now = clock()
                val updatedDevices = if (existing != null) {
                    meta.approvedDevices.map {
                        if (it.deviceId == request.deviceId) it.copy(active = true, name = request.deviceName, lastSeenAt = now)
                        else it
                    }
                } else {
                    val assignedIndex = meta.nextFreeDeviceIndex()
                    meta.approvedDevices + CloudDevice(
                        deviceId = request.deviceId,
                        name = request.deviceName,
                        role = CloudDeviceRole.SECONDARY,
                        deviceIndex = assignedIndex,
                        active = true,
                        appVersion = request.appVersion,
                        createdAt = now,
                        lastSeenAt = now
                    )
                }

                val updatedMeta = meta.copy(approvedDevices = updatedDevices)
                retryWithBackoff {
                    transport.uploadFile(
                        accessToken = accessToken,
                        name = DriveProtocolCodec.STORE_META_FILE_NAME,
                        mimeType = DriveProtocolCodec.MIME_JSON,
                        bytes = DriveProtocolCodec.encodeStoreMeta(updatedMeta),
                        existingFileId = metaFile.id
                    )
                }

                // Delete join_request_<deviceId>.json
                findFileByExactName(accessToken, DriveProtocolCodec.joinRequestFileName(request.deviceId))?.let {
                    runCatching { transport.deleteFile(accessToken, it.id) }
                }

                logStore?.append("all", "approve_device", "تمت الموافقة على انضمام الجهاز «${request.deviceName}»")
                updatedMeta
            }
        }
    }

    suspend fun rejectJoinRequest(accessToken: String, deviceId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            findFileByExactName(accessToken, DriveProtocolCodec.joinRequestFileName(deviceId))?.let {
                retryWithBackoff { transport.deleteFile(accessToken, it.id) }
            }
            Unit
        }
    }

    suspend fun setDeviceActive(
        accessToken: String,
        targetDeviceId: String,
        active: Boolean
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                    ?: throw IllegalStateException("STORE_NOT_FOUND")
                val meta = DriveProtocolCodec.decodeStoreMeta(retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) })
                if (meta.primaryDeviceId != deviceIdProvider()) {
                    throw SecurityException("ONLY_PRIMARY_CAN_MANAGE_DEVICES")
                }
                if (targetDeviceId == meta.primaryDeviceId && !active) {
                    throw IllegalStateException("لا يمكن تعطيل الجهاز الأساسي قبل نقل الدور الأساسي لجهاز آخر")
                }
                val updated = meta.copy(
                    approvedDevices = meta.approvedDevices.map {
                        if (it.deviceId == targetDeviceId) it.copy(active = active) else it
                    }
                )
                retryWithBackoff {
                    transport.uploadFile(
                        accessToken = accessToken,
                        name = DriveProtocolCodec.STORE_META_FILE_NAME,
                        mimeType = DriveProtocolCodec.MIME_JSON,
                        bytes = DriveProtocolCodec.encodeStoreMeta(updated),
                        existingFileId = metaFile.id
                    )
                }
                updated
            }
        }
    }

    /**
     * نقل صريح لدور الجهاز الأساسي بموافقة الجهاز الأساسي الحالي مع الحفاظ على `deviceIndex` لكل جهاز
     * لمنع أي تضارب في نطاقات ترقيم الفواتير (`InvoiceNumbering`)!
     */
    suspend fun transferPrimaryRole(
        accessToken: String,
        newPrimaryDeviceId: String
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                    ?: throw IllegalStateException("STORE_NOT_FOUND")
                val meta = DriveProtocolCodec.decodeStoreMeta(retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) })
                if (meta.primaryDeviceId != deviceIdProvider()) {
                    throw SecurityException("ONLY_PRIMARY_CAN_TRANSFER_ROLE")
                }
                val target = meta.findDevice(newPrimaryDeviceId)
                    ?: throw IllegalArgumentException("الجهاز المستهدف غير موجود في قائمة الأجهزة المعتمدة")
                if (!target.active) {
                    throw IllegalStateException("لا يمكن نقل الدور الأساسي لجهاز معطّل")
                }
                val updatedDevices = meta.approvedDevices.map { dev ->
                    when (dev.deviceId) {
                        newPrimaryDeviceId -> dev.copy(role = CloudDeviceRole.PRIMARY)
                        meta.primaryDeviceId -> dev.copy(role = CloudDeviceRole.SECONDARY)
                        else -> dev
                    }
                }
                val updatedMeta = meta.copy(
                    primaryDeviceId = newPrimaryDeviceId,
                    primaryDeviceName = target.name,
                    approvedDevices = updatedDevices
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
                logStore?.append("all", "transfer_primary", "تم نقل الدور الأساسي إلى «${target.name}» مع الحفاظ على نطاقات الفواتير")
                updatedMeta
            }
        }
    }

    /**
     * تغيير كلمة مرور المزامنة (من الجهاز الأساسي فقط):
     * يشتق مفتاحاً جديداً بملح عشوائي جديد (PBKDF2 310k)، يرفع لقطة كاملة مشفّرة بالمفتاح الجديد،
     * ويرفع `keyVersion` في `store_meta.json` لتنبيه الأجهزة الأخرى.
     */
    suspend fun changeSyncPassword(
        accessToken: String,
        newSyncPassword: String
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireGuardsSatisfied()
                val validPass = SyncCrypto.validateSyncPassword(newSyncPassword).getOrThrow()
                val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                    ?: throw IllegalStateException("STORE_NOT_FOUND")
                val meta = DriveProtocolCodec.decodeStoreMeta(retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) })
                val myDeviceId = deviceIdProvider()
                if (meta.primaryDeviceId != myDeviceId) {
                    throw SecurityException("ONLY_PRIMARY_CAN_CHANGE_SYNC_PASSWORD")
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

                keyStore.saveKey(newKey, newKeyVersion)
                val devState = RemoteDeviceState(
                    deviceId = myDeviceId,
                    deviceName = deviceNameProvider(),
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

    /**
     * تحديث كلمة مرور المزامنة على جهاز ثانوي بعد تغييرها على الأساسي،
     * وسحب اللقطة المُعاد تشفيرها بالمفتاح الجديد تلقائياً لتجاوز المقاطع القديمة المشفرة بالإصدار السابق.
     */
    suspend fun updateLocalSyncPasswordAfterRotation(
        accessToken: String,
        newSyncPassword: String
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                val meta = fetchStoreMeta(accessToken).getOrThrow()
                    ?: throw IllegalStateException("STORE_NOT_FOUND")
                val derived = SyncCrypto.verifyPassword(
                    password = newSyncPassword.trim(),
                    saltB64 = meta.encryptionSaltB64,
                    expectedVerifierB64 = meta.encryptionVerifierB64
                ) ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                keyStore.saveKey(derived, meta.keyVersion)

                // سحب اللقطة المُعاد تشفيرها بالمفتاح الجديد (تتضمن كامل حالة المتجر حتى لحظة التدوير)
                val snapId = meta.latestSnapshotFileId
                if (!snapId.isNullOrBlank()) {
                    val snapBytes = retryWithBackoff { transport.downloadFile(accessToken, snapId) }
                    val decrypted = SyncCrypto.decryptEnvelope(derived, snapBytes, expectedKeyVersion = meta.keyVersion)
                    val lines = String(decrypted.plaintext, Charsets.UTF_8)
                        .lineSequence()
                        .mapNotNull { SyncLogLine.fromJsonLine(it) }
                        .toList()
                    applier.applyLinesChunked(
                        lines = lines,
                        primaryDeviceId = meta.primaryDeviceId,
                        isSnapshot = true
                    )
                    recomputer.recomputeAll()
                }
                meta
            }
        }
    }

    // =========================================================================
    // 4. Full Incremental Sync Cycle (Pull -> Recompute -> Push -> Snapshot & GC)
    // =========================================================================

    suspend fun syncNow(
        accessToken: String,
        forceSnapshotAndGc: Boolean = false,
        onProgress: ((SyncProgress) -> Unit)? = null
    ): Result<SyncCycleReport> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireGuardsSatisfied()
                val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                    ?: throw IllegalStateException("STORE_NOT_FOUND")
                var meta = DriveProtocolCodec.decodeStoreMeta(retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) })

                val myDeviceId = deviceIdProvider()
                val myEntry = meta.findDevice(myDeviceId)
                    ?: throw SecurityException("DEVICE_NOT_APPROVED")
                if (!myEntry.active) {
                    throw SecurityException("DEVICE_DISABLED")
                }
                onDeviceIndexAssigned(myEntry.deviceIndex)
                db.syncDao().setDeviceId(myDeviceId)

                val keyBytes = keyStore.loadKey()
                    ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                if (keyStore.getKeyVersion() != meta.keyVersion) {
                    throw SecurityException("SYNC_KEY_ROTATED")
                }

                // Restore HLC
                hlc.restore(db.syncDao().getStateValue(SyncStateEntity.KEY_HLC_LAST))

                // A) PULL new segments from other devices
                onProgress?.invoke(SyncProgress(phaseLabelAr = "جاري سحب التغييرات من Google Drive...", completedSteps = 1, totalSteps = 4))
                val pullRes = pullNewSegmentsInternal(accessToken, meta, keyBytes)

                // B) PUSH local outbox changes as ONE immutable encrypted segment
                onProgress?.invoke(SyncProgress(phaseLabelAr = "جاري رفع التغييرات المحلية المشفّرة...", completedSteps = 2, totalSteps = 4))
                val isPrimary = meta.primaryDeviceId == myDeviceId
                val pushRes = pushPendingOutboxInternal(accessToken, keyBytes, meta.keyVersion, isPrimary)

                // C) Update encrypted device_<myDeviceId>.json
                onProgress?.invoke(SyncProgress(phaseLabelAr = "تحديث حالة الجهاز على Google Drive...", completedSteps = 3, totalSteps = 4))
                val myUploadedSeq = db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
                val myState = RemoteDeviceState(
                    deviceId = myDeviceId,
                    deviceName = deviceNameProvider(),
                    lastAppliedSeqByDevice = loadAppliedSeqMap(),
                    lastUploadedSeq = myUploadedSeq,
                    lastSeenAt = clock(),
                    keyVersion = meta.keyVersion
                )
                val existingStateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(myDeviceId))
                uploadDeviceState(accessToken, keyBytes, meta.keyVersion, myState, existingStateFile?.id)

                // D) Periodic Snapshot & Safe Garbage Collection (Primary Only)
                var snapshotCreated = false
                var gcCount = 0
                if (isPrimary) {
                    val segsSinceSnap = db.syncDao().getStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L) +
                        pullRes.segmentsDownloaded + pushRes.segmentsUploaded
                    db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, segsSinceSnap)
                    if (forceSnapshotAndGc || segsSinceSnap >= snapshotIntervalSegments) {
                        val snapOutcome = createSnapshotAndSafeGc(accessToken, metaFile.id, meta, keyBytes)
                        meta = snapOutcome.updatedMeta
                        snapshotCreated = true
                        gcCount = snapOutcome.deletedSegments
                        db.syncDao().putStateLong(KEY_SEGMENTS_SINCE_SNAPSHOT, 0L)
                    }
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
                    snapshotCreated = snapshotCreated,
                    segmentsGarbageCollected = gcCount,
                    clockSkewWarningAr = pullRes.clockSkewWarningAr,
                    currentUserInvalidated = pullRes.currentUserInvalidated,
                    storeMeta = meta
                )
            }
        }
    }

    /**
     * بعد استعادة نسخة احتياطية على الجهاز الأساسي وتأكيد المدير يدوياً إعادة رفع البيانات:
     * ينشئ قيوداً افتتاحية عند الحاجة، ويرفع لقطة جديدة كاملة مشفّرة لتتطابق مع النسخة المستعادة.
     */
    suspend fun reuploadFullSnapshotAfterRestore(
        accessToken: String,
        actor: UserEntity? = null
    ): Result<CloudStoreMeta> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                requireGuardsSatisfied()
                val metaFile = findFileByExactName(accessToken, DriveProtocolCodec.STORE_META_FILE_NAME)
                    ?: throw IllegalStateException("STORE_NOT_FOUND")
                val meta = DriveProtocolCodec.decodeStoreMeta(retryWithBackoff { transport.downloadFile(accessToken, metaFile.id) })
                val keyBytes = keyStore.loadKey() ?: throw SecurityException("SYNC_PASSWORD_INVALID")
                recomputer.ensureOpeningMovementsForPrimary(actor)
                val outcome = createSnapshotAndSafeGc(accessToken, metaFile.id, meta, keyBytes)
                db.syncDao().deleteAllOutbox()
                outcome.updatedMeta
            }
        }
    }

    // =========================================================================
    // Internal Pull / Push / Snapshot & Safe GC helpers
    // =========================================================================

    private data class PullOutcome(
        val pulledRecords: Int,
        val segmentsDownloaded: Int,
        val corruptFilesSkipped: Int,
        val clockSkewWarningAr: String?,
        val currentUserInvalidated: Boolean
    )

    private data class DownloadedJoinDelta(
        val segments: List<SourcedSyncSegment>,
        val maxSeqByDevice: Map<String, Long>,
        val segmentsDownloaded: Int,
        val clockSkewWarningAr: String?
    )

    /**
     * يُنزّل ويفك تشفير كل المقاطع اللاحقة للّقطة في الذاكرة دون تعديل قاعدة البيانات المحلية.
     * عند فشل التنزيل أو فك التشفير لأي مقطع، يُلقي الاستثناء مباشرةً بحيث تبقى قاعدة البيانات المحلية سليمة.
     */
    private suspend fun downloadPendingSegmentsForJoin(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray
    ): DownloadedJoinDelta {
        val myDeviceId = deviceIdProvider()
        val approvedIds = meta.approvedDevices.filter { it.active }.map { it.deviceId }.toSet()
        val allLogFiles = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.LOG_SEGMENT_PREFIX)
        val candidates = allLogFiles
            .mapNotNull { file ->
                val parsed = DriveProtocolCodec.parseLogSegmentName(file.name) ?: return@mapNotNull null
                if (parsed.deviceId == myDeviceId) return@mapNotNull null
                if (parsed.deviceId !in approvedIds) return@mapNotNull null
                Triple(file, parsed.deviceId, parsed.seq)
            }
            .sortedWith(compareBy<Triple<DriveSyncFile, String, Long>>({ it.second }, { it.third }))

        val segments = ArrayList<SourcedSyncSegment>()
        val maxSeqByDevice = LinkedHashMap<String, Long>()
        var downloadedCount = 0

        for ((file, remoteDevId, seq) in candidates) {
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
            // Reject segments whose authenticated envelope header deviceId differs from the filename's deviceId
            if (decrypted.header.deviceId != remoteDevId) {
                logStore?.append("all", "spoofed_segment_rejected", "تم رفض مقطع مزوّر (${file.name}): عدم تطابق deviceId في ترويسة التشفير")
                maxSeqByDevice[remoteDevId] = maxOf(maxSeqByDevice[remoteDevId] ?: 0L, seq)
                continue
            }
            val parsedLines = String(decrypted.plaintext, Charsets.UTF_8)
                .lineSequence()
                .mapNotNull { SyncLogLine.fromJsonLine(it) }
                .toList()
            segments.add(SourcedSyncSegment(fileName = file.name, lines = parsedLines))
            maxSeqByDevice[remoteDevId] = maxOf(maxSeqByDevice[remoteDevId] ?: 0L, seq)
            downloadedCount++
        }

        return DownloadedJoinDelta(
            segments = segments,
            maxSeqByDevice = maxSeqByDevice,
            segmentsDownloaded = downloadedCount,
            clockSkewWarningAr = null
        )
    }

    private suspend fun pullNewSegmentsInternal(
        accessToken: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray
    ): PullOutcome {
        val myDeviceId = deviceIdProvider()
        val approvedIds = meta.approvedDevices.filter { it.active }.map { it.deviceId }.toSet()

        // List all log_*.msync files in appDataFolder (and track Drive changes token)
        val allLogFiles = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.LOG_SEGMENT_PREFIX)

        val candidates = allLogFiles
            .mapNotNull { file ->
                val parsed = DriveProtocolCodec.parseLogSegmentName(file.name) ?: return@mapNotNull null
                if (parsed.deviceId == myDeviceId) return@mapNotNull null
                if (parsed.deviceId !in approvedIds) return@mapNotNull null
                val appliedSeq = getAppliedSeqForDevice(parsed.deviceId)
                if (parsed.seq <= appliedSeq) return@mapNotNull null
                Triple(file, parsed.deviceId, parsed.seq)
            }
            .sortedWith(compareBy<Triple<DriveSyncFile, String, Long>>({ it.second }, { it.third }))

        var totalPulled = 0
        var downloadedCount = 0
        var corruptCount = 0
        var clockSkewMsg: String? = null
        var userInvalidated = false
        val totalAffected = AffectedEntities()
        val blockedDevices = mutableSetOf<String>()

        for ((file, remoteDevId, seq) in candidates) {
            if (remoteDevId in blockedDevices) {
                // Keep strict sequential ordering per remote device if an earlier segment was corrupt!
                continue
            }
            val rawBytes = retryWithBackoff { transport.downloadFile(accessToken, file.id) }
            val decrypted = try {
                SyncCrypto.decryptEnvelope(keyBytes, rawBytes, expectedKeyVersion = meta.keyVersion)
            } catch (e: WrongKeyVersionException) {
                if (e.envelopeKeyVersion < meta.keyVersion) {
                    // مقطع قديم من إصدار مفتاح سابق تم تضمينه بالفعل داخل اللقطة المُعاد تشفيرها
                    setAppliedSeqForDevice(remoteDevId, seq)
                    continue
                }
                throw e
            } catch (e: CorruptEnvelopeException) {
                corruptCount++
                blockedDevices.add(remoteDevId)
                logStore?.append("all", "corrupt_segment_skipped", "تجاهل ملف غير مكتمل/تالف (${file.name}): ${e.message}")
                continue
            } catch (e: DecryptionFailedException) {
                corruptCount++
                blockedDevices.add(remoteDevId)
                logStore?.append("all", "corrupt_segment_skipped", "تعذر فك تشفير الملف (${file.name}) وستتم إعادة المحاولة لاحقاً")
                continue
            }

            // Reject segments whose authenticated envelope header deviceId differs from the filename's deviceId
            if (decrypted.header.deviceId != remoteDevId) {
                corruptCount++
                logStore?.append("all", "spoofed_segment_rejected", "تم رفض مقطع مزوّر (${file.name}): عدم تطابق deviceId في ترويسة التشفير")
                setAppliedSeqForDevice(remoteDevId, seq)
                continue
            }

            val lines = String(decrypted.plaintext, Charsets.UTF_8)
                .lineSequence()
                .mapNotNull { SyncLogLine.fromJsonLine(it) }
                .toList()

            // Advance HLC & detect clock skew (only from lines whose deviceId matches the segment filename)
            for (line in lines) {
                if (line.deviceId != remoteDevId) continue
                val remoteHlc = HlcTimestamp.parse(line.hlc)
                if (remoteHlc != null) {
                    val rec = hlc.receive(remoteHlc)
                    if (rec.clockSkewExceeded) {
                        val minutes = (rec.clockSkewMs / 60_000L).coerceAtLeast(1L)
                        clockSkewMsg = "تم رصد فرق ساعة يقارب $minutes دقيقة مع الجهاز الآخر. تأكد من ضبط التاريخ والوقت تلقائياً."
                        db.syncDao().upsertConflict(
                            SyncConflictEntity(
                                id = "${SyncConflictEntity.TYPE_CLOCK_SKEW}:$remoteDevId",
                                type = SyncConflictEntity.TYPE_CLOCK_SKEW,
                                entityType = "device",
                                entityId = remoteDevId,
                                titleAr = "تحذير فرق ساعة الجهاز",
                                detailsAr = clockSkewMsg,
                                createdAt = clock(),
                                resolved = false
                            )
                        )
                    }
                }
            }

            val applyRes = applier.applyLinesChunked(
                lines = lines,
                primaryDeviceId = meta.primaryDeviceId,
                isSnapshot = false,
                sourceFileName = file.name
            )
            totalPulled += applyRes.appliedCount
            if (applyRes.currentUserInvalidated) userInvalidated = true
            totalAffected.productIds.addAll(applyRes.affected.productIds)
            totalAffected.customerIds.addAll(applyRes.affected.customerIds)
            totalAffected.supplierIds.addAll(applyRes.affected.supplierIds)
            totalAffected.accountIds.addAll(applyRes.affected.accountIds)
            totalAffected.saleIds.addAll(applyRes.affected.saleIds)
            totalAffected.purchaseIds.addAll(applyRes.affected.purchaseIds)
            totalAffected.orderIds.addAll(applyRes.affected.orderIds)

            setAppliedSeqForDevice(remoteDevId, seq)
            downloadedCount++
        }

        if (!totalAffected.isEmpty()) {
            recomputer.recomputeAffected(totalAffected)
        }

        return PullOutcome(
            pulledRecords = totalPulled,
            segmentsDownloaded = downloadedCount,
            corruptFilesSkipped = corruptCount,
            clockSkewWarningAr = clockSkewMsg,
            currentUserInvalidated = userInvalidated
        )
    }

    private data class PushOutcome(
        val pushedRecords: Int,
        val segmentsUploaded: Int
    )

    private suspend fun pushPendingOutboxInternal(
        accessToken: String,
        keyBytes: ByteArray,
        keyVersion: Int,
        isPrimary: Boolean
    ): PushOutcome {
        val myDeviceId = deviceIdProvider()
        var totalPushed = 0
        var totalSegments = 0

        while (true) {
            val batch = db.syncDao().getPendingOutboxBatch(MAX_OUTBOX_BATCH_SIZE)
            if (batch.isEmpty()) break

            val maxSeq = batch.maxOf { it.seq }
            // Deduplicate by (tableName, entityId) keeping last operation in batch
            val dedup = LinkedHashMap<Pair<String, String>, com.example.data.model.SyncOutboxEntity>()
            for (item in batch) {
                dedup[item.tableName to item.entityId] = item
            }

            val lines = ArrayList<SyncLogLine>(dedup.size)
            for (item in dedup.values) {
                val spec = SyncTableRegistry.BY_TABLE_NAME[item.tableName] ?: continue
                // Secondary device NEVER uploads primaryWriteOnly tables EXCEPT `users` UPSERT (credentialsOnly PIN changes).
                if (spec.primaryWriteOnly && !isPrimary) {
                    if (item.tableName != SyncTableRegistry.TABLE_USERS || item.opType == "DELETE") continue
                }

                val tickHlc = hlc.tick().encode()
                if (item.opType == "DELETE") {
                    lines.add(
                        SyncLogLine(
                            table = item.tableName,
                            id = item.entityId,
                            op = "DELETE",
                            hlc = tickHlc,
                            deviceId = myDeviceId,
                            updatedAt = item.createdAt,
                            payload = null
                        )
                    )
                } else {
                    val payload = applier.readRowForUpload(item.tableName, item.entityId, isPrimary = isPrimary) ?: continue
                    val ts = payload.optLong("updatedAt", item.createdAt).takeIf { it > 0L } ?: item.createdAt
                    lines.add(
                        SyncLogLine(
                            table = item.tableName,
                            id = item.entityId,
                            op = item.opType,
                            hlc = tickHlc,
                            deviceId = myDeviceId,
                            updatedAt = ts,
                            payload = payload
                        )
                    )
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

            db.syncDao().markOutboxUploadedUpTo(maxSeq)
            db.syncDao().pruneUploadedOutboxUpTo(maxSeq)
        }

        return PushOutcome(pushedRecords = totalPushed, segmentsUploaded = totalSegments)
    }

    private data class SnapshotGcOutcome(
        val updatedMeta: CloudStoreMeta,
        val deletedSegments: Int
    )

    private suspend fun createSnapshotAndSafeGc(
        accessToken: String,
        metaFileId: String,
        meta: CloudStoreMeta,
        keyBytes: ByteArray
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

        // Safe Garbage Collection: delete old log_<dev>_<seq>.msync ONLY if ALL active approved devices
        // (other than <dev>) have confirmed lastAppliedSeqByDevice[<dev>] >= <seq>!
        val activeDevices = updatedMeta.approvedDevices.filter { it.active }
        val deviceStates = mutableMapOf<String, RemoteDeviceState>()
        for (dev in activeDevices) {
            val stateFile = findFileByExactName(accessToken, DriveProtocolCodec.deviceStateFileName(dev.deviceId)) ?: continue
            runCatching {
                val bytes = transport.downloadFile(accessToken, stateFile.id)
                val dec = SyncCrypto.decryptEnvelope(keyBytes, bytes, expectedKeyVersion = updatedMeta.keyVersion)
                deviceStates[dev.deviceId] = DriveProtocolCodec.decodeRemoteDeviceState(dec.plaintext)
            }
        }

        var deleted = 0
        if (deviceStates.size == activeDevices.size) {
            val allLogs = listAllFilesWithPrefix(accessToken, DriveProtocolCodec.LOG_SEGMENT_PREFIX)
            for (file in allLogs) {
                val parsed = DriveProtocolCodec.parseLogSegmentName(file.name) ?: continue
                val otherActiveDevices = activeDevices.filter { it.deviceId != parsed.deviceId }
                val allConfirmed = otherActiveDevices.all { other ->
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

    /**
     * تراجع أسي (Exponential Backoff) عند أخطاء Google Drive المؤقتة (403 / 429 / 5xx).
     */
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

    companion object {
        const val KEY_APPLIED_SEQ_PREFIX = "applied_seq_"
        const val KEY_SEGMENTS_SINCE_SNAPSHOT = "segments_since_snapshot"
        const val MAX_OUTBOX_BATCH_SIZE = 1000
        const val DEFAULT_SNAPSHOT_INTERVAL_SEGMENTS = 20
        const val DEFAULT_RETRY_BASE_DELAY_MS = 500L
        const val MAX_BACKOFF_ATTEMPTS = 4

        /**
         * يشتق سراً حتمياً للتشفير التلقائي من معرّف حساب Gmail الموحّد للمتجر،
         * بحيث لا يحتاج المستخدم لإنشاء أو حفظ كلمة مرور مزامنة إضافية مع بقاء ملفات Drive مشفّرة بالكامل.
         */
        fun deriveAutoSyncPassword(storeId: String): String =
            "MatgariGmailAutoV1#${storeId.trim()}"
    }
}
