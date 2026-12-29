package com.example.cloud.lan

import androidx.room.withTransaction
import com.example.cloud.AffectedEntities
import com.example.cloud.CloudStoreMeta
import com.example.cloud.HlcTimestamp
import com.example.cloud.HybridLogicalClock
import com.example.cloud.LedgerRecomputer
import com.example.cloud.StoreDataSummary
import com.example.cloud.SyncLocalApplier
import com.example.cloud.SyncLogLine
import com.example.cloud.SyncLogStore
import com.example.cloud.SyncTableRegistry
import com.example.data.local.AppDatabase
import com.example.data.model.AuditLogEntity
import com.example.data.model.LanDeviceRole
import com.example.data.model.LanPeerEntity
import com.example.data.model.LanRejectedOperationEntity
import com.example.data.model.LanSyncLogEntity
import com.example.data.model.SyncStateEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.util.InvoiceNumbering
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

enum class LanConnectionState {
    CONNECTED,
    RETRYING,
    DISCONNECTED
}

data class LanRuntimeStatus(
    val isSyncing: Boolean = false,
    val isPaired: Boolean = false,
    val isHubModeEnabled: Boolean = false,
    val hubReachable: Boolean? = null,
    val lastSyncAtMs: Long = 0L,
    val lastErrorAr: String? = null,
    val connectionState: LanConnectionState = LanConnectionState.DISCONNECTED,
    val retryAttempt: Int = 0,
    val nextRetryDelayMs: Long = 0L,
    val lastFailureReasonAr: String? = null
)

data class LanSyncCycleResult(
    val ok: Boolean,
    val pushedCount: Int = 0,
    val pulledCount: Int = 0,
    val rejectedCount: Int = 0,
    val errorCode: String? = null,
    val messageAr: String,
    val errorType: String? = null
)

/**
 * المنسّق المركزي للمزامنة المحلية (LAN) — يخدم دور الجهاز الرئيسي (Hub) والفرعي (Peer).
 *
 * المبادئ:
 * - يعيد استخدام [SyncLogLine] و[SyncLocalApplier] و[LedgerRecomputer] مباشرةً دون أي منطق دمج جديد.
 * - لا يعتمد على `sync_outbox.uploaded` لأن Drive يحذف الصفوف بعد الرفع؛ يستخدم جدول `lan_sync_log`
 *   المستقل ومؤشرات `lan_peers` الخاصة بكل جهاز.
 * - ينفذ [LanDriveSyncBridge] لترحيل تغييرات LAN إلى Drive مرة واحدة وتوزيع تغييرات Drive على LAN دون تكرار.
 */
class LanSyncCoordinator(
    private val db: AppDatabase,
    private val prefs: LanSyncPrefs,
    private val deviceIdProvider: () -> String,
    private val deviceNameProvider: () -> String,
    private val deviceIndexProvider: () -> Int,
    private val onDeviceIndexAssigned: (Int) -> Unit,
    private val storeIdProvider: () -> String? = { null },
    val pairingManager: LanPairingManager = LanPairingManager(),
    private val knownDriveDeviceIndicesProvider: () -> Map<String, Int> = { emptyMap() },
    private val currentUserIdProvider: () -> String? = { null },
    private val onCurrentUserInvalidated: (suspend () -> Unit)? = null,
    private val safetyBackupCreator: (String) -> Result<File> = {
        Result.failure(IOException("لا توجد خدمة نسخ احتياطي مهيأة على هذا الجهاز"))
    },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val protocolVersion: Int = CloudStoreMeta.CURRENT_PROTOCOL_VERSION,
    private val syncLogStore: SyncLogStore? = null
) : LanDriveSyncBridge {

    val applier = SyncLocalApplier(
        db = db,
        currentUserIdProvider = currentUserIdProvider
    )
    val recomputer = LedgerRecomputer(db = db)

    private data class CachedSnapshot(
        val snapshotId: String,
        val hubMaxSeq: Long,
        val lines: List<LanLogItem>,
        val deviceIndexMap: Map<String, Int>,
        val createdAtMs: Long
    )

    private val mutex = Mutex()
    private val hlc by lazy { HybridLogicalClock(deviceIdProvider(), clock) }
    private val activeSnapshotsByPeer = HashMap<String, CachedSnapshot>()

    private val _runtimeStatus = MutableStateFlow(
        LanRuntimeStatus(
            isSyncing = false,
            isPaired = prefs.isPairedToHub,
            isHubModeEnabled = prefs.hubModeEnabled,
            hubReachable = null,
            lastSyncAtMs = prefs.lastSyncAtMs,
            lastErrorAr = prefs.lastErrorAr
        )
    )
    val runtimeStatus: StateFlow<LanRuntimeStatus> = _runtimeStatus.asStateFlow()

    fun refreshRuntimeStatus() {
        _runtimeStatus.value = _runtimeStatus.value.copy(
            isPaired = prefs.isPairedToHub,
            isHubModeEnabled = prefs.hubModeEnabled,
            lastSyncAtMs = prefs.lastSyncAtMs,
            lastErrorAr = prefs.lastErrorAr
        )
    }

    fun updateConnectionStatus(
        connectionState: LanConnectionState,
        retryAttempt: Int = 0,
        nextRetryDelayMs: Long = 0L,
        lastFailureReasonAr: String? = null,
        hubReachable: Boolean? = when (connectionState) {
            LanConnectionState.CONNECTED -> true
            LanConnectionState.DISCONNECTED, LanConnectionState.RETRYING -> false
        }
    ) {
        _runtimeStatus.value = _runtimeStatus.value.copy(
            isPaired = prefs.isPairedToHub,
            isHubModeEnabled = prefs.hubModeEnabled,
            hubReachable = hubReachable,
            lastSyncAtMs = prefs.lastSyncAtMs,
            connectionState = connectionState,
            retryAttempt = retryAttempt,
            nextRetryDelayMs = nextRetryDelayMs,
            lastFailureReasonAr = lastFailureReasonAr,
            lastErrorAr = if (connectionState == LanConnectionState.CONNECTED) {
                prefs.lastErrorAr
            } else {
                lastFailureReasonAr ?: _runtimeStatus.value.lastErrorAr
            }
        )
    }

    fun observePeers(): Flow<List<LanPeerEntity>> = db.lanSyncDao().observeAllPeers()

    suspend fun getPeers(): List<LanPeerEntity> = withContext(Dispatchers.IO) {
        db.lanSyncDao().getAllPeers()
    }

    suspend fun revokePeer(deviceId: String) = withContext(Dispatchers.IO) {
        db.lanSyncDao().revokePeer(deviceId)
    }

    suspend fun updatePeerRole(deviceId: String, role: LanDeviceRole) = withContext(Dispatchers.IO) {
        db.lanSyncDao().updatePeerRole(deviceId, role.name)
    }

    fun observeRejectedOperations(limit: Int = 200): Flow<List<LanRejectedOperationEntity>> =
        db.lanSyncDao().observeRejectedOperations(limit)

    suspend fun getRejectedOperations(limit: Int = 200): List<LanRejectedOperationEntity> =
        withContext(Dispatchers.IO) { db.lanSyncDao().getRejectedOperations(limit) }

    fun observeUnacknowledgedRejectedCount(): Flow<Int> =
        db.lanSyncDao().observeUnacknowledgedRejectedCount()

    suspend fun acknowledgeRejectedOperation(id: Long) = withContext(Dispatchers.IO) {
        db.lanSyncDao().acknowledgeRejectedOperation(id)
    }

    suspend fun acknowledgeAllRejectedOperations() = withContext(Dispatchers.IO) {
        db.lanSyncDao().acknowledgeAllRejectedOperations()
    }

    /**
     * إعادة محاولة تقييم وتطبيق عملية مرفوضة كاملة (كوحدة واحدة) بعد تعديل صلاحية الجهاز أو المستخدم.
     */
    suspend fun retryRejectedOperation(rejectedId: Long): LanRejectedActionResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val dao = db.lanSyncDao()
            val record = dao.getRejectedOperationById(rejectedId)
                ?: return@withLock LanRejectedActionResult(ok = false, messageAr = "لم يُعثر على العملية المرفوضة")
            if (record.status == LanRejectedOperationEntity.STATUS_ACCEPTED) {
                return@withLock LanRejectedActionResult(ok = true, messageAr = "تم قبول هذه العملية بالفعل")
            }
            val items = LanAtomicOperationHelper.decodeItemsJson(record.itemsJson)
            if (items.isEmpty()) {
                return@withLock LanRejectedActionResult(
                    ok = false,
                    messageAr = "لا توجد بيانات محفوظة لإعادة المحاولة لهذه العملية"
                )
            }
            val peer = dao.getPeerById(record.deviceId)
                ?: return@withLock LanRejectedActionResult(ok = false, messageAr = "الجهاز المرسل غير موجود")
            if (peer.revoked) {
                return@withLock LanRejectedActionResult(ok = false, messageAr = "الجهاز ملغى — أعد ربطه أولاً")
            }
            val peerRole = LanDeviceRole.fromString(peer.deviceRole)
            val parsedPairs = items.mapNotNull { item ->
                val line = SyncLogLine.fromJsonLine(item.lineJson) ?: return@mapNotNull null
                if (SyncTableRegistry.BY_TABLE_NAME[line.table] == null) return@mapNotNull null
                item to line
            }
            if (parsedPairs.isEmpty()) {
                return@withLock LanRejectedActionResult(ok = false, messageAr = "بيانات العملية المحفوظة غير صالحة")
            }

            // Re-evaluate anti-spoofing and intersection policy for every row in the atomic unit
            val groupActorId = resolveGroupActorUserIdLocked(parsedPairs, emptyMap(), "")
            val actingUser = groupActorId?.let { db.userDao().getUserById(it) }
            for ((_, line) in parsedPairs) {
                if (line.deviceId != peer.deviceId) {
                    val reason = "مرفوض: محاولة إرسال عملية منسوبة لجهاز آخر (${line.deviceId})"
                    dao.updateRejectedOperationRetryResult(
                        id = record.id,
                        status = LanRejectedOperationEntity.STATUS_RETRIED_FAILED,
                        reasonAr = reason,
                        requiredPermission = "DEVICE_IDENTITY",
                        userId = groupActorId
                    )
                    return@withLock LanRejectedActionResult(ok = false, messageAr = reason)
                }
                val decision = LanDevicePermissionPolicy.evaluate(line = line, deviceRole = peerRole, actingUser = actingUser)
                if (!decision.allowed) {
                    dao.updateRejectedOperationRetryResult(
                        id = record.id,
                        status = LanRejectedOperationEntity.STATUS_RETRIED_FAILED,
                        reasonAr = decision.reasonAr,
                        requiredPermission = decision.requiredPermission,
                        userId = groupActorId
                    )
                    return@withLock LanRejectedActionResult(ok = false, messageAr = decision.reasonAr)
                }
            }

            val applied = applyAcceptedItemsLocked(peer, parsedPairs)
            dao.updateRejectedOperationStatus(record.id, LanRejectedOperationEntity.STATUS_ACCEPTED, acknowledged = true)
            LanRejectedActionResult(
                ok = true,
                appliedCount = applied,
                messageAr = "تمت إعادة المحاولة وقبول العملية كاملة ($applied سجل)"
            )
        }
    }

    /**
     * قبول استثنائي من المدير لعملية مرفوضة كاملة (كوحدة واحدة) وتطبيقها ثم بثّها لبقية الأجهزة وDrive.
     */
    suspend fun acceptRejectedOperation(
        rejectedId: Long,
        adminUser: UserEntity
    ): LanRejectedActionResult = withContext(Dispatchers.IO) {
        if (adminUser.role != UserRole.ADMIN.name || !adminUser.isActive) {
            return@withContext LanRejectedActionResult(
                ok = false,
                messageAr = "قبول العمليات المرفوضة متاح للمدير النشط فقط"
            )
        }
        mutex.withLock {
            val dao = db.lanSyncDao()
            val record = dao.getRejectedOperationById(rejectedId)
                ?: return@withLock LanRejectedActionResult(ok = false, messageAr = "لم يُعثر على العملية المرفوضة")
            if (record.status == LanRejectedOperationEntity.STATUS_ACCEPTED) {
                return@withLock LanRejectedActionResult(ok = true, messageAr = "تم قبول هذه العملية بالفعل")
            }
            val items = LanAtomicOperationHelper.decodeItemsJson(record.itemsJson)
            if (items.isEmpty()) {
                return@withLock LanRejectedActionResult(
                    ok = false,
                    messageAr = "لا توجد بيانات محفوظة لقبول هذه العملية"
                )
            }
            val parsedPairs = items.mapNotNull { item ->
                val line = SyncLogLine.fromJsonLine(item.lineJson) ?: return@mapNotNull null
                if (SyncTableRegistry.BY_TABLE_NAME[line.table] == null) return@mapNotNull null
                item to line
            }
            if (parsedPairs.isEmpty()) {
                return@withLock LanRejectedActionResult(ok = false, messageAr = "بيانات العملية المحفوظة غير صالحة")
            }
            val originPeer = dao.getPeerById(record.deviceId)
            val applied = applyAcceptedItemsLocked(originPeer, parsedPairs)
            dao.updateRejectedOperationStatus(record.id, LanRejectedOperationEntity.STATUS_ACCEPTED, acknowledged = true)
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = adminUser.id,
                    userName = adminUser.fullName.ifBlank { adminUser.username },
                    action = "قبول عملية مزامنة مرفوضة",
                    details = "تم قبول العملية (${record.tableName}:${record.entityId} — ${parsedPairs.size} سجل) من جهاز «${record.deviceName}» بعد مراجعة المدير",
                    timestamp = clock()
                )
            )
            LanRejectedActionResult(
                ok = true,
                appliedCount = applied,
                messageAr = "تم قبول العملية كاملة ($applied سجل) وإرسالها للمزامنة"
            )
        }
    }

    private suspend fun applyAcceptedItemsLocked(
        originPeer: LanPeerEntity?,
        acceptedPairs: List<Pair<LanLogItem, SyncLogLine>>
    ): Int {
        if (acceptedPairs.isEmpty()) return 0
        val dao = db.lanSyncDao()
        val devIndexMap = buildDeviceIndexMapLocked()
        hlc.restore(db.syncDao().getStateValue(SyncStateEntity.KEY_HLC_LAST))
        for ((_, line) in acceptedPairs) {
            val remoteHlc = HlcTimestamp.parse(line.hlc)
            if (remoteHlc != null) hlc.receive(remoteHlc)
        }
        val applyRes = applier.applySegmentAtomically(
            lines = acceptedPairs.map { it.second },
            isSnapshot = false,
            sourceFileName = null,
            deviceIndexByDeviceId = devIndexMap
        ) { batchRes ->
            if (!batchRes.affected.isEmpty()) {
                recomputer.recomputeAffectedInCurrentTransaction(batchRes.affected)
            }
            val applyTime = clock()
            for ((item, line) in acceptedPairs) {
                dao.insertLogIgnore(
                    LanSyncLogEntity(
                        eventKey = item.eventKey,
                        originDeviceId = originPeer?.deviceId ?: item.originDeviceId,
                        originSeq = item.originSeq,
                        lineJson = line.toJsonLine(),
                        driveRelayed = false,
                        createdAt = applyTime
                    )
                )
            }
            db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, hlc.current().encode()))
        }
        if (applyRes.currentUserInvalidated) {
            onCurrentUserInvalidated?.invoke()
        }
        return acceptedPairs.size
    }

    suspend fun countPendingDriveRelay(): Int = withContext(Dispatchers.IO) {
        db.lanSyncDao().countPendingDriveRelay(deviceIdProvider())
    }

    suspend fun countLocalPendingPush(): Int = withContext(Dispatchers.IO) {
        val myId = deviceIdProvider()
        db.lanSyncDao().getLocalEntriesToPush(myId, prefs.lastLocalPeerUploadedSeq, 10_000).size
    }

    fun observeLocalPendingPushCount(): Flow<Int> =
        db.lanSyncDao().observeLocalPendingPushCount(deviceIdProvider(), prefs.lastLocalPeerUploadedSeq)

    // =========================================================================
    // 1. Independent Outbox Harvesting (never depends on sync_outbox.uploaded)
    // =========================================================================

    suspend fun harvestLocalOutboxIntoLanLog(): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            harvestLocalOutboxLocked()
        }
    }

    private suspend fun harvestLocalOutboxLocked(): Int {
        val myDeviceId = deviceIdProvider()
        hlc.restore(db.syncDao().getStateValue(SyncStateEntity.KEY_HLC_LAST))
        var totalHarvested = 0
        val dao = db.lanSyncDao()

        while (true) {
            val batch = dao.getOutboxSinceSeq(prefs.lastOutboxHarvestSeq, batchSize)
            if (batch.isEmpty()) break

            val maxSeq = batch.maxOf { it.seq }
            val latestByEntity = LinkedHashMap<Pair<String, String>, com.example.data.model.SyncOutboxEntity>()
            for (item in batch) {
                latestByEntity[item.tableName to item.entityId] = item
            }

            for (item in latestByEntity.values) {
                if (SyncTableRegistry.BY_TABLE_NAME[item.tableName] == null) continue
                val line = buildLineForOutboxItem(item, myDeviceId) ?: continue
                val eventKey = localEventKey(myDeviceId, item.seq, item.tableName, item.entityId, item.opType)
                val inserted = dao.insertLogIgnore(
                    LanSyncLogEntity(
                        eventKey = eventKey,
                        originDeviceId = myDeviceId,
                        originSeq = item.seq,
                        lineJson = line.toJsonLine(),
                        driveRelayed = false,
                        createdAt = clock()
                    )
                )
                if (inserted > 0L) totalHarvested++
            }

            prefs.lastOutboxHarvestSeq = maxSeq
            db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, hlc.current().encode()))
        }

        return totalHarvested
    }

    private suspend fun buildLineForOutboxItem(
        item: com.example.data.model.SyncOutboxEntity,
        myDeviceId: String
    ): SyncLogLine? {
        val tickHlc = hlc.tick().encode()
        // Record the exact actor captured in sync_outbox at write time; never use sync-time currentUser!
        val changeTimeActor = item.actorUserId?.takeIf { it.isNotBlank() && it != "null" }
        return if (item.opType.equals("DELETE", ignoreCase = true)) {
            val deleteTs = db.syncDao().getTombstone(item.tableName, item.entityId)?.deletedAt ?: item.createdAt
            SyncLogLine(
                table = item.tableName,
                id = item.entityId,
                op = "DELETE",
                hlc = tickHlc,
                deviceId = myDeviceId,
                updatedAt = deleteTs,
                payload = null,
                actorUserId = changeTimeActor
            )
        } else {
            val payload = applier.readRowForUpload(item.tableName, item.entityId) ?: return null
            val ts = payload.optLong("updatedAt", item.createdAt).takeIf { it > 0L } ?: item.createdAt
            SyncLogLine(
                table = item.tableName,
                id = item.entityId,
                op = item.opType,
                hlc = tickHlc,
                deviceId = myDeviceId,
                updatedAt = ts,
                payload = payload,
                actorUserId = changeTimeActor
            )
        }
    }

    // =========================================================================
    // 2. LanDriveSyncBridge (Google Drive coexistence without duplication/echo)
    // =========================================================================

    override suspend fun onLocalOutboxPushedToDrive(
        itemsWithLines: List<Pair<Long, SyncLogLine>>,
        maxOutboxSeq: Long
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val myDeviceId = deviceIdProvider()
            val dao = db.lanSyncDao()
            val now = clock()
            for ((outboxSeq, line) in itemsWithLines) {
                if (SyncTableRegistry.BY_TABLE_NAME[line.table] == null) continue
                val eventKey = localEventKey(myDeviceId, outboxSeq, line.table, line.id, line.op)
                dao.insertLogIgnore(
                    LanSyncLogEntity(
                        eventKey = eventKey,
                        originDeviceId = myDeviceId,
                        originSeq = outboxSeq,
                        lineJson = line.toJsonLine(),
                        driveRelayed = true,
                        createdAt = now
                    )
                )
            }
            if (maxOutboxSeq > 0L) {
                dao.markDriveRelayedForOriginUpTo(myDeviceId, maxOutboxSeq)
                if (maxOutboxSeq > prefs.lastOutboxHarvestSeq) {
                    prefs.lastOutboxHarvestSeq = maxOutboxSeq
                }
            }
        }
    }

    override suspend fun onRemoteLinesPulledFromDrive(
        remoteDeviceId: String,
        segmentSeq: Long,
        lines: List<SyncLogLine>
    ) = withContext(Dispatchers.IO) {
        if (lines.isEmpty()) return@withContext
        mutex.withLock {
            val dao = db.lanSyncDao()
            val now = clock()
            for ((idx, line) in lines.withIndex()) {
                if (SyncTableRegistry.BY_TABLE_NAME[line.table] == null) continue
                val eventKey = "drive:$remoteDeviceId:$segmentSeq:$idx:${line.table}:${line.id}"
                dao.insertLogIgnore(
                    LanSyncLogEntity(
                        eventKey = eventKey,
                        originDeviceId = remoteDeviceId,
                        originSeq = segmentSeq,
                        lineJson = line.toJsonLine(),
                        // Already present on Google Drive — Hub distributes to LAN without re-uploading to Drive.
                        driveRelayed = true,
                        createdAt = now
                    )
                )
            }
        }
    }

    override suspend fun getPendingLanRelayLines(limit: Int): LanRelayBatch = withContext(Dispatchers.IO) {
        if (!prefs.hubModeEnabled) return@withContext LanRelayBatch()
        val myDeviceId = deviceIdProvider()
        val entries = db.lanSyncDao().getPendingDriveRelayEntries(myDeviceId, limit.coerceIn(1, 2000))
        if (entries.isEmpty()) return@withContext LanRelayBatch()

        val maxLanSeq = entries.maxOf { it.lanSeq }
        val lines = ArrayList<SyncLogLine>(entries.size)
        for (entry in entries) {
            val parsed = SyncLogLine.fromJsonLine(entry.lineJson) ?: continue
            if (SyncTableRegistry.BY_TABLE_NAME[parsed.table] == null) continue
            // Rewrite segment envelope/line deviceId to Hub so Drive's fileSourceDeviceId check succeeds;
            // invoiceNumber (with peer's allocated deviceIndex) and record PK id stay intact.
            lines.add(parsed.copy(deviceId = myDeviceId))
        }
        LanRelayBatch(maxLanSeq = maxLanSeq, lines = lines)
    }

    override suspend fun markLanRelayLinesUploaded(maxLanSeq: Long) = withContext(Dispatchers.IO) {
        if (maxLanSeq > 0L) {
            db.lanSyncDao().markDriveRelayedUpTo(maxLanSeq)
        }
    }

    // =========================================================================
    // 3. Hub Request Handlers (called by LanTlsServer or direct test harness)
    // =========================================================================

    private fun checkIncomingRequestProtocol(request: LanRequest): LanResponse? {
        if (request.protocolVersion == protocolVersion) return null
        val msg = if (request.protocolVersion < protocolVersion) {
            MSG_UPDATE_PEER_REQUIRED_AR
        } else {
            MSG_UPDATE_HUB_REQUIRED_AR
        }
        return LanResponse(
            ok = false,
            errorCode = LanResponse.ERR_UNSUPPORTED_PROTOCOL_VERSION,
            errorMessageAr = msg,
            hubDeviceId = deviceIdProvider(),
            hubDeviceName = deviceNameProvider(),
            protocolVersion = protocolVersion
        )
    }

    private fun checkResponseProtocol(resp: LanResponse): Pair<String, String>? {
        if (resp.errorCode == LanResponse.ERR_UNSUPPORTED_PROTOCOL_VERSION) {
            val msg = when {
                resp.protocolVersion > protocolVersion -> MSG_UPDATE_THIS_DEVICE_AR
                !resp.errorMessageAr.isNullOrBlank() -> resp.errorMessageAr
                else -> MSG_UPDATE_THIS_DEVICE_AR
            }
            return LanResponse.ERR_UNSUPPORTED_PROTOCOL_VERSION to msg
        }
        if (resp.protocolVersion != protocolVersion) {
            val msg = if (resp.protocolVersion > protocolVersion) {
                MSG_UPDATE_THIS_DEVICE_AR
            } else {
                MSG_UPDATE_HUB_REQUIRED_AR
            }
            return LanResponse.ERR_UNSUPPORTED_PROTOCOL_VERSION to msg
        }
        return null
    }

    private fun hubError(code: String, messageAr: String): LanResponse =
        LanResponse.error(code, messageAr, protocolVersion)

    suspend fun handleHubRequest(request: LanRequest): LanResponse = withContext(Dispatchers.IO) {
        try {
            val versionErr = checkIncomingRequestProtocol(request)
            if (versionErr != null) return@withContext versionErr
            when (request.command) {
                LanCommand.PAIR -> handlePair(request)
                LanCommand.SNAPSHOT -> handleSnapshot(request)
                LanCommand.PUSH -> handlePush(request)
                LanCommand.PULL -> handlePull(request)
                LanCommand.ACK -> handleAck(request)
                LanCommand.STATUS -> handleStatus(request)
            }
        } catch (t: Throwable) {
            hubError(
                LanResponse.ERR_INTERNAL,
                "خطأ داخلي في الجهاز الرئيسي: ${t.message ?: "غير معروف"}"
            )
        }
    }

    private suspend fun handlePair(request: LanRequest): LanResponse = mutex.withLock {
        val myDeviceId = deviceIdProvider()
        if (request.deviceId.isBlank() || request.deviceId == myDeviceId) {
            return@withLock hubError(LanResponse.ERR_BAD_REQUEST, "معرّف الجهاز غير صالح")
        }

        val pairOutcome = pairingManager.consumeTokenWithRole(request.pairingToken)
        when (pairOutcome.result) {
            PairingTokenResult.ACCEPTED -> Unit
            PairingTokenResult.EXPIRED ->
                return@withLock hubError(LanResponse.ERR_PAIRING_EXPIRED, "انتهت صلاحية رمز الربط، أنشئ رمزاً جديداً")
            PairingTokenResult.LOCKED_OUT ->
                return@withLock hubError(LanResponse.ERR_PAIRING_LOCKED, "تم إقفال الربط مؤقتاً بعد محاولات خاطئة متكررة")
            PairingTokenResult.NO_ACTIVE_SESSION,
            PairingTokenResult.INVALID_TOKEN ->
                return@withLock hubError(LanResponse.ERR_PAIRING_INVALID, "رمز الربط غير صحيح أو سبق استخدامه")
        }

        val dao = db.lanSyncDao()
        val existingPeer = dao.getPeerById(request.deviceId)
        val assignedIndex = allocateDeviceIndexLocked(request.deviceId, existingPeer)
            ?: return@withLock hubError(
                LanResponse.ERR_NO_FREE_INDEX,
                "لا توجد أرقام أجهزة متاحة (الحد الأقصى 36 جهازاً)"
            )

        val newPeerToken = LanTlsIdentity.generateSecureToken(24)
        val newTokenHash = LanTlsIdentity.sha256Hex(newPeerToken)
        val now = clock()
        val peerName = request.deviceName.trim().ifBlank { "جهاز فرعي $assignedIndex" }
        val assignedRole = pairOutcome.assignedRole

        dao.upsertPeer(
            LanPeerEntity(
                deviceId = request.deviceId,
                deviceName = peerName,
                deviceIndex = assignedIndex,
                tokenHash = newTokenHash,
                lastReceivedPeerSeq = 0L,
                lastAckedHubSeq = 0L,
                pairedAt = now,
                lastSeenAt = now,
                revoked = false,
                deviceRole = assignedRole.name
            )
        )

        LanResponse(
            ok = true,
            hubDeviceId = myDeviceId,
            hubDeviceName = deviceNameProvider(),
            storeId = storeIdProvider(),
            assignedDeviceIndex = assignedIndex,
            deviceRole = assignedRole.name,
            peerToken = newPeerToken,
            hubMaxSeq = dao.getMaxLanSeq(),
            deviceIndexMap = buildDeviceIndexMapLocked(),
            protocolVersion = protocolVersion
        )
    }

    private suspend fun authenticatePeerLocked(request: LanRequest): Pair<LanPeerEntity?, LanResponse?> {
        if (request.deviceId.isBlank() || request.authToken.isBlank()) {
            return null to hubError(LanResponse.ERR_UNAUTHORIZED, "هذا الجهاز غير مربوط بالجهاز الرئيسي")
        }
        val peer = db.lanSyncDao().getPeerById(request.deviceId)
            ?: return null to hubError(LanResponse.ERR_UNAUTHORIZED, "هذا الجهاز غير مربوط بالجهاز الرئيسي")
        if (peer.revoked) {
            return null to hubError(LanResponse.ERR_REVOKED, "تم إلغاء ربط هذا الجهاز من الجهاز الرئيسي")
        }
        val presentedHash = LanTlsIdentity.sha256Hex(request.authToken)
        if (!LanTlsIdentity.constantTimeEquals(presentedHash, peer.tokenHash)) {
            return null to hubError(LanResponse.ERR_UNAUTHORIZED, "بيانات مصادقة الجهاز غير صحيحة")
        }
        db.lanSyncDao().touchPeerLastSeen(peer.deviceId, clock())
        return peer to null
    }

    private suspend fun handleSnapshot(request: LanRequest): LanResponse = mutex.withLock {
        val (peer, err) = authenticatePeerLocked(request)
        if (err != null || peer == null) return@withLock err!!

        val now = clock()
        val cached = activeSnapshotsByPeer[peer.deviceId]
        val snapshot = if (request.snapshotOffset == 0 || cached == null || now - cached.createdAtMs > SNAPSHOT_CACHE_TTL_MS) {
            // Capture a single point-in-time consistent snapshot inside one DB transaction
            harvestLocalOutboxLocked()
            val myDeviceId = deviceIdProvider()
            val snapHlc = hlc.current().encode().ifBlank { HlcTimestamp(now, 0, myDeviceId).encode() }
            val (snapLines, hubMaxSeq, devIdxMap) = db.withTransaction {
                val exported = applier.exportFullSnapshotLines(myDeviceId, snapHlc)
                val maxSeq = db.lanSyncDao().getMaxLanSeq()
                val idxMap = buildDeviceIndexMapLocked()
                Triple(exported, maxSeq, idxMap)
            }
            val snapId = UUID.randomUUID().toString()
            val items = snapLines.mapIndexed { idx, line ->
                LanLogItem(
                    eventKey = "snap:$snapId:$idx",
                    originDeviceId = myDeviceId,
                    originSeq = idx.toLong() + 1L,
                    lineJson = line.toJsonLine(),
                    hubSeq = hubMaxSeq
                )
            }
            val created = CachedSnapshot(
                snapshotId = snapId,
                hubMaxSeq = hubMaxSeq,
                lines = items,
                deviceIndexMap = devIdxMap,
                createdAtMs = now
            )
            activeSnapshotsByPeer[peer.deviceId] = created
            created
        } else {
            cached
        }

        val start = request.snapshotOffset.coerceIn(0, snapshot.lines.size)
        val limit = request.maxItems.coerceIn(1, 2000)
        val end = (start + limit).coerceAtMost(snapshot.lines.size)
        val page = snapshot.lines.subList(start, end)
        val hasMore = end < snapshot.lines.size
        if (!hasMore) {
            activeSnapshotsByPeer.remove(peer.deviceId)
        }

        LanResponse(
            ok = true,
            hubDeviceId = deviceIdProvider(),
            hubDeviceName = deviceNameProvider(),
            storeId = storeIdProvider(),
            assignedDeviceIndex = peer.deviceIndex,
            deviceRole = peer.deviceRole,
            hubMaxSeq = snapshot.hubMaxSeq,
            snapshotTotal = snapshot.lines.size,
            snapshotId = snapshot.snapshotId,
            hasMore = hasMore,
            items = page,
            deviceIndexMap = snapshot.deviceIndexMap,
            protocolVersion = protocolVersion
        )
    }

    private suspend fun handlePush(request: LanRequest): LanResponse = mutex.withLock {
        val (peer, err) = authenticatePeerLocked(request)
        if (err != null || peer == null) return@withLock err!!

        // Ensure Hub's own pending local changes are captured before computing hubMaxSeq.
        harvestLocalOutboxLocked()
        hlc.restore(db.syncDao().getStateValue(SyncStateEntity.KEY_HLC_LAST))

        val dao = db.lanSyncDao()
        val devIndexMap = buildDeviceIndexMapLocked()
        val peerRole = LanDeviceRole.fromString(peer.deviceRole)
        val parsedCandidates = ArrayList<Pair<LanLogItem, SyncLogLine>>()
        val batchParentUserIds = HashMap<String, String>()

        for (item in request.items) {
            if (dao.hasEventKey(item.eventKey)) continue
            val line = SyncLogLine.fromJsonLine(item.lineJson) ?: continue
            if (SyncTableRegistry.BY_TABLE_NAME[line.table] == null) continue
            val payloadUserId = line.actorUserId?.takeIf { it.isNotBlank() && it != "null" }
                ?: line.payload?.optString("userId", "")?.takeIf { it.isNotBlank() && it != "null" }
            if (payloadUserId != null) {
                batchParentUserIds["${line.table}:${line.id}"] = payloadUserId
            }
            parsedCandidates.add(item to line)
        }

        // Group related rows (sale + items + stock/ledger/financial movements) into atomic units
        val groups = LanAtomicOperationHelper.groupAtomicOperations(parsedCandidates)
        val acceptedItems = ArrayList<Pair<LanLogItem, SyncLogLine>>()
        val rejectedSummaries = ArrayList<LanRejectedSummary>()
        var rejectedLineCount = 0
        var firstRejectedReason: String? = null
        val userCache = HashMap<String, UserEntity?>()
        val now = clock()

        for ((groupKey, unitPairs) in groups) {
            val primaryPair = LanAtomicOperationHelper.primaryPairForGroup(groupKey, unitPairs)
            val groupActorId = resolveGroupActorUserIdLocked(unitPairs, batchParentUserIds, request.actingUserId)
            val actingUser = if (groupActorId != null) {
                userCache.getOrPut(groupActorId) { db.userDao().getUserById(groupActorId) }
            } else {
                null
            }

            var denialPerm: String? = null
            var denialReason: String? = null

            // Check anti-spoofing and permission intersection for EVERY row in the unit
            for ((_, line) in unitPairs) {
                if (line.deviceId != peer.deviceId) {
                    denialPerm = "DEVICE_IDENTITY"
                    denialReason = "مرفوض: محاولة إرسال عملية منسوبة لجهاز آخر (${line.deviceId})"
                    break
                }
                val decision = LanDevicePermissionPolicy.evaluate(
                    line = line,
                    deviceRole = peerRole,
                    actingUser = actingUser
                )
                if (!decision.allowed) {
                    denialPerm = decision.requiredPermission
                    denialReason = decision.reasonAr
                    break
                }
            }

            if (denialReason != null) {
                rejectedLineCount += unitPairs.size
                val fullReason = if (unitPairs.size > 1) {
                    "تم رفض العملية كاملة (${unitPairs.size} سجل) كوحدة واحدة: $denialReason"
                } else {
                    denialReason
                }
                if (firstRejectedReason == null) firstRejectedReason = fullReason
                val allItemsJson = LanAtomicOperationHelper.encodeItemsJson(unitPairs.map { it.first })
                val rejEventKey = primaryPair.first.eventKey
                val rejEntity = LanRejectedOperationEntity(
                    eventKey = rejEventKey,
                    deviceId = peer.deviceId,
                    deviceName = peer.deviceName,
                    deviceRole = peerRole.name,
                    userId = groupActorId,
                    tableName = primaryPair.second.table,
                    entityId = primaryPair.second.id,
                    opType = primaryPair.second.op,
                    requiredPermission = denialPerm ?: "UNKNOWN",
                    reasonAr = fullReason,
                    createdAt = now,
                    acknowledged = false,
                    groupKey = groupKey,
                    itemsJson = allItemsJson,
                    itemCount = unitPairs.size,
                    status = LanRejectedOperationEntity.STATUS_PENDING
                )
                dao.insertRejectedOperationIgnore(rejEntity)
                rejectedSummaries.add(
                    LanRejectedSummary(
                        eventKey = rejEventKey,
                        groupKey = groupKey,
                        tableName = rejEntity.tableName,
                        entityId = rejEntity.entityId,
                        opType = rejEntity.opType,
                        requiredPermission = rejEntity.requiredPermission,
                        reasonAr = fullReason,
                        userId = groupActorId,
                        deviceRole = peerRole.name,
                        itemCount = unitPairs.size,
                        itemsJson = allItemsJson,
                        createdAt = now
                    )
                )
                continue
            }

            // Whole unit allowed -> add all rows atomically
            for (pair in unitPairs) {
                val remoteHlc = HlcTimestamp.parse(pair.second.hlc)
                if (remoteHlc != null) hlc.receive(remoteHlc)
                acceptedItems.add(pair)
            }
        }

        val maxBatchSeq = maxOf(
            request.batchSeq,
            request.items.maxOfOrNull { it.originSeq } ?: 0L
        )
        if (acceptedItems.isNotEmpty()) {
            val applyRes = applier.applySegmentAtomically(
                lines = acceptedItems.map { it.second },
                isSnapshot = false,
                sourceFileName = null,
                deviceIndexByDeviceId = devIndexMap
            ) { batchRes ->
                if (!batchRes.affected.isEmpty()) {
                    recomputer.recomputeAffectedInCurrentTransaction(batchRes.affected)
                }
                val applyTime = clock()
                for ((item, line) in acceptedItems) {
                    dao.insertLogIgnore(
                        LanSyncLogEntity(
                            eventKey = item.eventKey,
                            originDeviceId = peer.deviceId,
                            originSeq = item.originSeq,
                            lineJson = line.toJsonLine(),
                            driveRelayed = false,
                            createdAt = applyTime
                        )
                    )
                }
                db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, hlc.current().encode()))
                if (maxBatchSeq > 0L) {
                    dao.advancePeerReceivedSeq(peer.deviceId, maxBatchSeq, applyTime)
                }
            }
            if (applyRes.currentUserInvalidated) {
                onCurrentUserInvalidated?.invoke()
            }
        } else if (maxBatchSeq > 0L) {
            dao.advancePeerReceivedSeq(peer.deviceId, maxBatchSeq, clock())
        }
        val effectiveRecvSeq = maxOf(peer.lastReceivedPeerSeq, maxBatchSeq)

        val rejSummary = if (rejectedLineCount > 0) {
            "تم رفض $rejectedLineCount عملية لعدم كفاية الصلاحيات: ${firstRejectedReason.orEmpty()}"
        } else {
            null
        }

        LanResponse(
            ok = true,
            hubDeviceId = deviceIdProvider(),
            hubDeviceName = deviceNameProvider(),
            deviceRole = peerRole.name,
            receivedPeerSeq = effectiveRecvSeq,
            hubMaxSeq = dao.getMaxLanSeq(),
            rejectedCount = rejectedLineCount,
            rejectedSummaryAr = rejSummary,
            rejectedOps = rejectedSummaries,
            deviceIndexMap = devIndexMap,
            protocolVersion = protocolVersion
        )
    }

    private suspend fun resolveGroupActorUserIdLocked(
        unitPairs: List<Pair<LanLogItem, SyncLogLine>>,
        batchParentUserIds: Map<String, String>,
        fallbackRequestUserId: String
    ): String? {
        // 1. Prefer actorUserId captured directly in sync_outbox at exact change time
        for ((_, line) in unitPairs) {
            val captured = line.actorUserId?.takeIf { it.isNotBlank() && it != "null" }
            if (captured != null) return captured
        }
        // 2. Fallback to author userId stored on parent/row payload or existing parent record in DB
        for ((_, line) in unitPairs) {
            val resolved = resolveActingUserIdLocked(line, batchParentUserIds, "")
            if (!resolved.isNullOrBlank()) return resolved
        }
        // 3. Only if nothing was captured on the row (legacy callers), honor request field
        //    (real Peer syncWithHub() always sends "" so sync-time active user is NEVER substituted)
        return fallbackRequestUserId.takeIf { it.isNotBlank() && it != "null" }
    }

    private suspend fun resolveActingUserIdLocked(
        line: SyncLogLine,
        batchParentUserIds: Map<String, String>,
        fallbackRequestUserId: String
    ): String? {
        val captured = line.actorUserId?.takeIf { it.isNotBlank() && it != "null" }
        if (captured != null) return captured

        val payload = line.payload
        val direct = payload?.optString("userId", "")
            ?.takeIf { it.isNotBlank() && it != "null" }
        if (direct != null) return direct

        val fromParent: String? = when (line.table) {
            SyncTableRegistry.TABLE_SALE_ITEMS,
            SyncTableRegistry.TABLE_SALE_ITEM_MATERIALS -> {
                val saleId = payload?.optString("saleId", "")?.takeIf { it.isNotBlank() && it != "null" }
                saleId?.let { batchParentUserIds["sales:$it"] ?: db.saleDao().getSaleById(it)?.userId }
            }
            SyncTableRegistry.TABLE_PURCHASE_ITEMS -> {
                val purchaseId = payload?.optString("purchaseId", "")?.takeIf { it.isNotBlank() && it != "null" }
                purchaseId?.let { batchParentUserIds["purchases:$it"] ?: db.purchaseDao().getPurchaseById(it)?.userId }
            }
            SyncTableRegistry.TABLE_RETURN_ITEMS -> {
                val returnId = payload?.optString("returnId", "")?.takeIf { it.isNotBlank() && it != "null" }
                returnId?.let { batchParentUserIds["returns:$it"] ?: db.returnDao().getReturnById(it)?.userId }
            }
            SyncTableRegistry.TABLE_ORDER_ITEMS,
            SyncTableRegistry.TABLE_ORDER_ITEM_MATERIALS,
            SyncTableRegistry.TABLE_ORDER_SHIPMENTS -> {
                val orderId = payload?.optString("orderId", "")?.takeIf { it.isNotBlank() && it != "null" }
                orderId?.let { oid ->
                    batchParentUserIds["orders:$oid"]
                        ?: db.orderDao().getOrderById(oid)?.saleId?.let { sid -> db.saleDao().getSaleById(sid)?.userId }
                }
            }
            SyncTableRegistry.TABLE_INVENTORY_COUNT_ITEMS -> {
                val countId = payload?.optString("countId", "")?.takeIf { it.isNotBlank() && it != "null" }
                countId?.let { batchParentUserIds["inventory_counts:$it"] ?: db.inventoryCountDao().getCountById(it)?.userId }
            }
            SyncTableRegistry.TABLE_CUSTOMER_LEDGER,
            SyncTableRegistry.TABLE_SUPPLIER_LEDGER,
            SyncTableRegistry.TABLE_STOCK_MOVEMENTS,
            SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS -> {
                val refId = payload?.optString("referenceId", "")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: payload?.optString("refId", "")?.takeIf { it.isNotBlank() && it != "null" }
                if (refId != null) {
                    batchParentUserIds["sales:$refId"]
                        ?: batchParentUserIds["returns:$refId"]
                        ?: batchParentUserIds["purchases:$refId"]
                        ?: batchParentUserIds["orders:$refId"]
                        ?: db.saleDao().getSaleById(refId)?.userId
                        ?: db.returnDao().getReturnById(refId)?.userId
                        ?: db.purchaseDao().getPurchaseById(refId)?.userId
                        ?: db.orderDao().getOrderById(refId)?.saleId?.let { sid -> db.saleDao().getSaleById(sid)?.userId }
                } else {
                    null
                }
            }
            else -> null
        }

        if (!fromParent.isNullOrBlank()) return fromParent
        return fallbackRequestUserId.takeIf { it.isNotBlank() && it != "null" }
    }

    private suspend fun handlePull(request: LanRequest): LanResponse = mutex.withLock {
        val (peer, err) = authenticatePeerLocked(request)
        if (err != null || peer == null) return@withLock err!!

        harvestLocalOutboxLocked()

        val dao = db.lanSyncDao()
        val limit = request.maxItems.coerceIn(1, 2000)
        // Fetch limit + 1 to detect pagination cleanly
        val rows = dao.getEntriesForPeer(
            sinceHubSeq = request.sinceHubSeq,
            excludeDeviceId = peer.deviceId,
            limit = limit + 1
        )
        val hasMore = rows.size > limit
        val page = if (hasMore) rows.take(limit) else rows
        val items = page.map { entry ->
            LanLogItem(
                eventKey = entry.eventKey,
                originDeviceId = entry.originDeviceId,
                originSeq = entry.originSeq,
                lineJson = entry.lineJson,
                hubSeq = entry.lanSeq
            )
        }

        LanResponse(
            ok = true,
            hubDeviceId = deviceIdProvider(),
            hubDeviceName = deviceNameProvider(),
            hubMaxSeq = dao.getMaxLanSeq(),
            hasMore = hasMore,
            items = items,
            deviceIndexMap = buildDeviceIndexMapLocked(),
            protocolVersion = protocolVersion
        )
    }

    private suspend fun handleAck(request: LanRequest): LanResponse = mutex.withLock {
        val (peer, err) = authenticatePeerLocked(request)
        if (err != null || peer == null) return@withLock err!!

        val dao = db.lanSyncDao()
        val hubMax = dao.getMaxLanSeq()
        val clampedAck = request.ackedHubSeq.coerceIn(0L, hubMax)
        if (clampedAck > 0L) {
            dao.advancePeerAckedHubSeq(peer.deviceId, clampedAck, clock())
        }
        LanResponse(
            ok = true,
            hubDeviceId = deviceIdProvider(),
            hubDeviceName = deviceNameProvider(),
            ackedHubSeq = maxOf(peer.lastAckedHubSeq, clampedAck),
            hubMaxSeq = hubMax,
            protocolVersion = protocolVersion
        )
    }

    private suspend fun handleStatus(request: LanRequest): LanResponse = mutex.withLock {
        val (peer, err) = authenticatePeerLocked(request)
        if (err != null || peer == null) return@withLock err!!

        harvestLocalOutboxLocked()
        val dao = db.lanSyncDao()
        LanResponse(
            ok = true,
            hubDeviceId = deviceIdProvider(),
            hubDeviceName = deviceNameProvider(),
            storeId = storeIdProvider(),
            assignedDeviceIndex = peer.deviceIndex,
            deviceRole = peer.deviceRole,
            receivedPeerSeq = peer.lastReceivedPeerSeq,
            ackedHubSeq = peer.lastAckedHubSeq,
            hubMaxSeq = dao.getMaxLanSeq(),
            deviceIndexMap = buildDeviceIndexMapLocked(),
            protocolVersion = protocolVersion
        )
    }

    private suspend fun allocateDeviceIndexLocked(
        peerDeviceId: String,
        existingPeer: LanPeerEntity?
    ): Int? {
        if (existingPeer != null && existingPeer.deviceIndex in 1..InvoiceNumbering.MAX_DEVICE_INDEX) {
            return existingPeer.deviceIndex
        }
        val used = HashSet<Int>()
        used.add(deviceIndexProvider())
        for (p in db.lanSyncDao().getAllPeers()) {
            if (!p.revoked && p.deviceId != peerDeviceId) {
                used.add(p.deviceIndex)
            }
        }
        for ((devId, idx) in knownDriveDeviceIndicesProvider()) {
            if (devId != peerDeviceId) {
                used.add(idx)
            }
        }
        for (candidate in 1..InvoiceNumbering.MAX_DEVICE_INDEX) {
            if (candidate !in used) return candidate
        }
        return null
    }

    private suspend fun buildDeviceIndexMapLocked(): Map<String, Int> {
        val map = LinkedHashMap<String, Int>()
        map[deviceIdProvider()] = deviceIndexProvider()
        for ((devId, idx) in knownDriveDeviceIndicesProvider()) {
            map[devId] = idx
        }
        for (p in db.lanSyncDao().getAllPeers()) {
            if (!p.revoked) map[p.deviceId] = p.deviceIndex
        }
        return map
    }

    // =========================================================================
    // 4. Peer Operations (Pairing + Full Push/Pull/ACK Sync Cycle)
    // =========================================================================

    suspend fun pairWithHub(
        payload: LanPairingPayload,
        transport: LanClientTransport
    ): LanSyncCycleResult = withContext(Dispatchers.IO) {
        if (payload.isExpired(clock())) {
            return@withContext LanSyncCycleResult(
                ok = false,
                errorCode = LanResponse.ERR_PAIRING_EXPIRED,
                messageAr = "انتهت صلاحية رمز QR، اطلب رمزاً جديداً من الجهاز الرئيسي"
            )
        }
        val req = LanRequest(
            command = LanCommand.PAIR,
            deviceId = deviceIdProvider(),
            deviceName = deviceNameProvider(),
            pairingToken = payload.pairingToken,
            protocolVersion = protocolVersion
        )
        val resp = try {
            transport.send(req)
        } catch (e: IOException) {
            val msg = "تعذّر الاتصال الآمن بالجهاز الرئيسي: ${e.message ?: "فشل TLS أو الشبكة"}"
            prefs.lastErrorAr = msg
            return@withContext LanSyncCycleResult(ok = false, errorCode = "CONNECT_FAILED", messageAr = msg)
        }

        val verMismatch = checkResponseProtocol(resp)
        if (verMismatch != null) {
            val (errCode, msg) = verMismatch
            prefs.lastErrorAr = msg
            prefs.lastSyncStatusAr = msg
            _runtimeStatus.value = _runtimeStatus.value.copy(lastErrorAr = msg)
            return@withContext LanSyncCycleResult(ok = false, errorCode = errCode, messageAr = msg)
        }

        if (!resp.ok || resp.peerToken.isNullOrBlank() || resp.assignedDeviceIndex !in 1..InvoiceNumbering.MAX_DEVICE_INDEX) {
            val msg = resp.errorMessageAr ?: "فشل الربط بالجهاز الرئيسي"
            prefs.lastErrorAr = msg
            return@withContext LanSyncCycleResult(
                ok = false,
                errorCode = resp.errorCode ?: LanResponse.ERR_BAD_REQUEST,
                messageAr = msg
            )
        }

        onDeviceIndexAssigned(resp.assignedDeviceIndex)
        prefs.savePairing(
            hubId = resp.hubDeviceId.ifBlank { payload.hubDeviceId },
            hubName = resp.hubDeviceName.ifBlank { payload.hubDeviceName },
            host = payload.host,
            port = payload.port,
            fingerprintSha256 = payload.certFingerprintSha256,
            peerToken = resp.peerToken,
            storeId = resp.storeId ?: payload.storeId
        )
        if (resp.deviceRole.isNotBlank()) {
            prefs.pairedDeviceRole = resp.deviceRole
        }
        prefs.needsInitialSnapshot = true
        prefs.lastErrorAr = null
        val roleLabel = LanDeviceRole.fromString(resp.deviceRole).labelAr
        prefs.lastSyncStatusAr = "تم الربط بالجهاز الرئيسي (جهاز #${resp.assignedDeviceIndex} • $roleLabel)"
        _runtimeStatus.value = _runtimeStatus.value.copy(
            isPaired = true,
            hubReachable = true,
            lastErrorAr = null
        )
        LanSyncCycleResult(
            ok = true,
            messageAr = "تم الربط بنجاح — رقم الجهاز: ${resp.assignedDeviceIndex} ($roleLabel)"
        )
    }

    suspend fun inspectLocalDataForPairing(): Pair<Boolean, StoreDataSummary> =
        applier.inspectLocalBusinessData()

    /**
     * يسحب لقطة كاملة ومتسقة من الجهاز الرئيسي قبل بدء المزامنة التزايدية.
     * إذا كان الجهاز الفرعي يحتوي على بيانات، لا يمسح أي شيء إلا بعد تأكيد صريح ونجاح نسخة احتياطية موثقة.
     */
    suspend fun pullAndApplyInitialSnapshot(
        transport: LanClientTransport,
        userConfirmedOverwrite: Boolean = false
    ): LanSnapshotResult = withContext(Dispatchers.IO) {
        val peerToken = prefs.pairedPeerToken
        if (!prefs.isPairedToHub || peerToken.isNullOrBlank()) {
            return@withContext LanSnapshotResult(
                ok = false,
                errorCode = LanResponse.ERR_UNAUTHORIZED,
                messageAr = "هذا الجهاز غير مربوط بجهاز رئيسي بعد"
            )
        }

        val (hasLocalData, localSummary) = applier.inspectLocalBusinessData()
        if (hasLocalData && !userConfirmedOverwrite) {
            return@withContext LanSnapshotResult(
                ok = false,
                needsConfirmation = true,
                localSummary = localSummary,
                errorCode = "LOCAL_DATA_EXISTS",
                messageAr = "هذا الجهاز يحتوي على بيانات حالية (${localSummary.productsCount} صنف • ${localSummary.salesCount} فاتورة). لن يتم المسح إلا بعد تأكيدك وأخذ نسخة احتياطية."
            )
        }

        var backupPath: String? = null
        if (hasLocalData) {
            val backupRes = safetyBackupCreator("pre_lan_pair")
            val backupFile = backupRes.getOrElse { err ->
                val msg = "تم إيقاف استبدال البيانات لأن النسخة الاحتياطية فشلت: ${err.message ?: "خطأ غير معروف"}"
                prefs.lastErrorAr = msg
                return@withContext LanSnapshotResult(
                    ok = false,
                    errorCode = "BACKUP_FAILED",
                    messageAr = msg
                )
            }
            backupPath = backupFile.absolutePath
        }

        val myDeviceId = deviceIdProvider()
        val myDeviceName = deviceNameProvider()
        val allLines = ArrayList<SyncLogLine>()
        var expectedSnapshotId = ""
        var snapshotHubMaxSeq = 0L
        var devIndexMap: Map<String, Int> = emptyMap()
        var offset = 0

        try {
            while (true) {
                val resp = transport.send(
                    LanRequest(
                        command = LanCommand.SNAPSHOT,
                        deviceId = myDeviceId,
                        deviceName = myDeviceName,
                        authToken = peerToken,
                        snapshotOffset = offset,
                        maxItems = batchSize,
                        protocolVersion = protocolVersion
                    )
                )
                val verMismatch = checkResponseProtocol(resp)
                if (verMismatch != null) {
                    val (errCode, msg) = verMismatch
                    prefs.lastErrorAr = msg
                    prefs.lastSyncStatusAr = msg
                    _runtimeStatus.value = _runtimeStatus.value.copy(lastErrorAr = msg)
                    return@withContext LanSnapshotResult(
                        ok = false,
                        backupPath = backupPath,
                        errorCode = errCode,
                        messageAr = msg
                    )
                }
                if (!resp.ok) {
                    val msg = resp.errorMessageAr ?: "تعذّر سحب اللقطة الكاملة من الجهاز الرئيسي"
                    prefs.lastErrorAr = msg
                    return@withContext LanSnapshotResult(
                        ok = false,
                        backupPath = backupPath,
                        errorCode = resp.errorCode,
                        messageAr = msg
                    )
                }
                if (expectedSnapshotId.isEmpty()) {
                    expectedSnapshotId = resp.snapshotId
                    snapshotHubMaxSeq = resp.hubMaxSeq
                    devIndexMap = resp.deviceIndexMap
                } else if (resp.snapshotId.isNotBlank() && resp.snapshotId != expectedSnapshotId) {
                    val msg = "تغيّرت اللقطة على الجهاز الرئيسي أثناء النقل، أعد المحاولة"
                    return@withContext LanSnapshotResult(
                        ok = false,
                        backupPath = backupPath,
                        errorCode = LanResponse.ERR_SNAPSHOT_CHANGED,
                        messageAr = msg
                    )
                }
                for (item in resp.items) {
                    val line = SyncLogLine.fromJsonLine(item.lineJson) ?: continue
                    if (SyncTableRegistry.BY_TABLE_NAME[line.table] == null) continue
                    allLines.add(line)
                }
                offset += resp.items.size
                if (!resp.hasMore || resp.items.isEmpty()) break
            }

            // Replace local database atomically in a single Room transaction
            val applyRes = applier.replaceAllDataAtomicallyFromCloud(
                snapshotLines = allLines,
                deltaSegments = emptyList(),
                deviceIndexByDeviceId = devIndexMap,
                recomputeInTx = {
                    recomputer.recomputeAllInCurrentTransaction()
                }
            )

            // Reset local LAN log and advance Hub cursor strictly to the snapshot point
            db.lanSyncDao().deleteAllLogs()
            prefs.lastOutboxHarvestSeq = 0L
            prefs.lastLocalPeerUploadedSeq = 0L
            prefs.lastLocalHubAckedSeq = snapshotHubMaxSeq
            prefs.needsInitialSnapshot = false
            prefs.lastSyncAtMs = clock()
            prefs.lastErrorAr = null
            prefs.lastSyncStatusAr = "تم استلام النسخة الكاملة من المتجر (${applyRes.appliedCount} سجل)"

            // Acknowledge snapshot sequence to Hub (best effort — cursor is already saved locally)
            runCatching {
                transport.send(
                    LanRequest(
                        command = LanCommand.ACK,
                        deviceId = myDeviceId,
                        deviceName = myDeviceName,
                        authToken = peerToken,
                        ackedHubSeq = snapshotHubMaxSeq,
                        protocolVersion = protocolVersion
                    )
                )
            }

            if (applyRes.currentUserInvalidated) {
                onCurrentUserInvalidated?.invoke()
            }
            _runtimeStatus.value = _runtimeStatus.value.copy(
                isPaired = true,
                hubReachable = true,
                lastSyncAtMs = prefs.lastSyncAtMs,
                lastErrorAr = null
            )

            LanSnapshotResult(
                ok = true,
                appliedCount = applyRes.appliedCount,
                backupPath = backupPath,
                messageAr = "تم تحميل بيانات المتجر الكاملة بنجاح (${applyRes.appliedCount} سجل)"
            )
        } catch (e: IOException) {
            val msg = "انقطع الاتصال أثناء تحميل اللقطة الكاملة من الجهاز الرئيسي"
            prefs.lastErrorAr = msg
            LanSnapshotResult(
                ok = false,
                backupPath = backupPath,
                errorCode = "HUB_UNREACHABLE",
                messageAr = msg
            )
        }
    }

    suspend fun syncWithHub(
        transport: LanClientTransport
    ): LanSyncCycleResult = withContext(Dispatchers.IO) {
        val peerToken = prefs.pairedPeerToken
        if (!prefs.isPairedToHub || peerToken.isNullOrBlank()) {
            return@withContext LanSyncCycleResult(
                ok = false,
                errorCode = LanResponse.ERR_UNAUTHORIZED,
                messageAr = "هذا الجهاز غير مربوط بجهاز رئيسي بعد"
            )
        }
        if (prefs.needsInitialSnapshot) {
            return@withContext LanSyncCycleResult(
                ok = false,
                errorCode = LanResponse.ERR_SNAPSHOT_REQUIRED,
                messageAr = "يلزم تحميل النسخة الكاملة من الجهاز الرئيسي أولاً قبل المزامنة التزايدية"
            )
        }

        val myDeviceId = deviceIdProvider()
        val myDeviceName = deviceNameProvider()
        // Never send the sync-time logged-in user; Hub strictly reads each change's own actorUserId.
        val myUserId = ""
        var totalPushed = 0
        var totalPulled = 0
        var totalRejected = 0
        var lastRejectedSummary: String? = null
        _runtimeStatus.value = _runtimeStatus.value.copy(
            isSyncing = true,
            isPaired = true,
            isHubModeEnabled = prefs.hubModeEnabled
        )

        try {
            // Step 1: Capture any new local changes from sync_outbox into lan_sync_log
            harvestLocalOutboxIntoLanLog()

            // Step 2: Push pending local entries to Hub (advance cursor ONLY after Hub ACK).
            // Never split an atomic operation group (sale/return/purchase/order/count + items + movements)
            // across two PUSH batches, even if that makes the batch exceed batchSize (250).
            val dao = db.lanSyncDao()
            while (true) {
                val pending = selectAtomicPushBatch(dao, myDeviceId, prefs.lastLocalPeerUploadedSeq)
                if (pending.isEmpty()) break

                val batchMaxSeq = pending.maxOf { it.lanSeq }
                val items = pending.map { entry ->
                    LanLogItem(
                        eventKey = entry.eventKey,
                        originDeviceId = entry.originDeviceId,
                        originSeq = entry.lanSeq,
                        lineJson = entry.lineJson
                    )
                }
                val pushResp = transport.send(
                    LanRequest(
                        command = LanCommand.PUSH,
                        deviceId = myDeviceId,
                        deviceName = myDeviceName,
                        authToken = peerToken,
                        actingUserId = myUserId,
                        batchSeq = batchMaxSeq,
                        items = items,
                        protocolVersion = protocolVersion
                    )
                )
                val pushVerMismatch = checkResponseProtocol(pushResp)
                if (pushVerMismatch != null) {
                    val (errCode, msg) = pushVerMismatch
                    prefs.lastErrorAr = msg
                    prefs.lastSyncStatusAr = msg
                    _runtimeStatus.value = _runtimeStatus.value.copy(isSyncing = false, lastErrorAr = msg)
                    return@withContext LanSyncCycleResult(
                        ok = false,
                        pushedCount = totalPushed,
                        pulledCount = totalPulled,
                        errorCode = errCode,
                        messageAr = msg
                    )
                }
                if (!pushResp.ok) {
                    val msg = pushResp.errorMessageAr ?: "رفض الجهاز الرئيسي استلام التغييرات"
                    prefs.lastErrorAr = msg
                    return@withContext LanSyncCycleResult(ok = false, errorCode = pushResp.errorCode, messageAr = msg)
                }
                if (pushResp.rejectedCount > 0) {
                    totalRejected += pushResp.rejectedCount
                    if (lastRejectedSummary == null) lastRejectedSummary = pushResp.rejectedSummaryAr
                }
                // Persist rejected atomic operations locally on the Peer too (so neither side loses them silently)
                if (pushResp.rejectedOps.isNotEmpty()) {
                    for (rej in pushResp.rejectedOps) {
                        dao.insertRejectedOperationIgnore(
                            LanRejectedOperationEntity(
                                eventKey = rej.eventKey,
                                deviceId = myDeviceId,
                                deviceName = myDeviceName,
                                deviceRole = rej.deviceRole.ifBlank { prefs.pairedDeviceRole },
                                userId = rej.userId,
                                tableName = rej.tableName,
                                entityId = rej.entityId,
                                opType = rej.opType,
                                requiredPermission = rej.requiredPermission,
                                reasonAr = rej.reasonAr,
                                createdAt = if (rej.createdAt > 0L) rej.createdAt else clock(),
                                acknowledged = false,
                                groupKey = rej.groupKey,
                                itemsJson = rej.itemsJson,
                                itemCount = rej.itemCount,
                                status = LanRejectedOperationEntity.STATUS_PENDING
                            )
                        )
                    }
                }
                if (pushResp.deviceRole.isNotBlank()) {
                    prefs.pairedDeviceRole = pushResp.deviceRole
                }
                if (pushResp.receivedPeerSeq >= batchMaxSeq) {
                    prefs.lastLocalPeerUploadedSeq = batchMaxSeq
                }
                totalPushed += (items.size - pushResp.rejectedCount).coerceAtLeast(0)
            }

            // Step 3: Pull new entries from Hub, apply + recompute, then ACK.
            // Advance lastLocalHubAckedSeq ONLY after ACK succeeds (safe against mid-transfer drops).
            while (true) {
                val pullResp = transport.send(
                    LanRequest(
                        command = LanCommand.PULL,
                        deviceId = myDeviceId,
                        deviceName = myDeviceName,
                        authToken = peerToken,
                        sinceHubSeq = prefs.lastLocalHubAckedSeq,
                        maxItems = batchSize,
                        protocolVersion = protocolVersion
                    )
                )
                val pullVerMismatch = checkResponseProtocol(pullResp)
                if (pullVerMismatch != null) {
                    val (errCode, msg) = pullVerMismatch
                    prefs.lastErrorAr = msg
                    prefs.lastSyncStatusAr = msg
                    _runtimeStatus.value = _runtimeStatus.value.copy(isSyncing = false, lastErrorAr = msg)
                    return@withContext LanSyncCycleResult(
                        ok = false,
                        pushedCount = totalPushed,
                        pulledCount = totalPulled,
                        errorCode = errCode,
                        messageAr = msg
                    )
                }
                if (!pullResp.ok) {
                    val msg = pullResp.errorMessageAr ?: "تعذّر سحب التغييرات من الجهاز الرئيسي"
                    prefs.lastErrorAr = msg
                    return@withContext LanSyncCycleResult(ok = false, errorCode = pullResp.errorCode, messageAr = msg)
                }

                if (pullResp.items.isEmpty()) {
                    // Nothing new to pull
                    break
                }

                val linesToApply = ArrayList<SyncLogLine>(pullResp.items.size)
                for (item in pullResp.items) {
                    val line = SyncLogLine.fromJsonLine(item.lineJson) ?: continue
                    if (SyncTableRegistry.BY_TABLE_NAME[line.table] == null) continue
                    linesToApply.add(line)
                }

                if (linesToApply.isNotEmpty()) {
                    val applyRes = applier.applySegmentAtomically(
                        lines = linesToApply,
                        isSnapshot = false,
                        sourceFileName = null,
                        deviceIndexByDeviceId = pullResp.deviceIndexMap
                    ) { batchRes ->
                        if (!batchRes.affected.isEmpty()) {
                            recomputer.recomputeAffectedInCurrentTransaction(batchRes.affected)
                        }
                    }
                    totalPulled += applyRes.appliedCount
                    if (applyRes.currentUserInvalidated) {
                        onCurrentUserInvalidated?.invoke()
                    }
                }

                val batchMaxHubSeq = pullResp.items.maxOfOrNull { it.hubSeq } ?: prefs.lastLocalHubAckedSeq
                val ackResp = transport.send(
                    LanRequest(
                        command = LanCommand.ACK,
                        deviceId = myDeviceId,
                        deviceName = myDeviceName,
                        authToken = peerToken,
                        ackedHubSeq = batchMaxHubSeq,
                        protocolVersion = protocolVersion
                    )
                )
                val ackVerMismatch = checkResponseProtocol(ackResp)
                if (ackVerMismatch != null) {
                    val (errCode, msg) = ackVerMismatch
                    prefs.lastErrorAr = msg
                    prefs.lastSyncStatusAr = msg
                    _runtimeStatus.value = _runtimeStatus.value.copy(isSyncing = false, lastErrorAr = msg)
                    return@withContext LanSyncCycleResult(
                        ok = false,
                        pushedCount = totalPushed,
                        pulledCount = totalPulled,
                        errorCode = errCode,
                        messageAr = msg
                    )
                }
                if (!ackResp.ok) {
                    val msg = ackResp.errorMessageAr ?: "فشل تأكيد استلام الدفعة لدى الجهاز الرئيسي"
                    prefs.lastErrorAr = msg
                    return@withContext LanSyncCycleResult(ok = false, errorCode = ackResp.errorCode, messageAr = msg)
                }
                if (batchMaxHubSeq > prefs.lastLocalHubAckedSeq) {
                    prefs.lastLocalHubAckedSeq = batchMaxHubSeq
                }

                if (!pullResp.hasMore) break
            }

            val now = clock()
            prefs.lastSyncAtMs = now
            prefs.lastErrorAr = lastRejectedSummary
            val statusMsg = if (totalRejected > 0) {
                "اكتملت المزامنة (إرسال $totalPushed • استلام $totalPulled • مرفوض $totalRejected)"
            } else {
                "اكتملت المزامنة المحلية (إرسال $totalPushed • استلام $totalPulled)"
            }
            prefs.lastSyncStatusAr = statusMsg
            _runtimeStatus.value = LanRuntimeStatus(
                isSyncing = false,
                isPaired = prefs.isPairedToHub,
                isHubModeEnabled = prefs.hubModeEnabled,
                hubReachable = true,
                lastSyncAtMs = now,
                lastErrorAr = lastRejectedSummary,
                connectionState = LanConnectionState.CONNECTED,
                retryAttempt = 0,
                nextRetryDelayMs = 0L,
                lastFailureReasonAr = null
            )
            LanSyncCycleResult(
                ok = true,
                pushedCount = totalPushed,
                pulledCount = totalPulled,
                rejectedCount = totalRejected,
                messageAr = lastRejectedSummary ?: statusMsg
            )
        } catch (e: IOException) {
            val errorType = e::class.java.simpleName.ifBlank { "IOException" }
            val hostLabel = prefs.pairedHubHost ?: "unknown"
            val portLabel = prefs.pairedHubPort
            val msg = "الجهاز الرئيسي غير متاح — سيتم الإرسال عند الاتصال"
            val detailReason = "$msg ($errorType: ${e.message ?: "no details"})"
            prefs.lastSyncStatusAr = msg
            prefs.lastErrorAr = detailReason
            syncLogStore?.append(
                table = "lan_sync",
                operation = "sync_failed",
                result = "host=$hostLabel port=$portLabel errorType=$errorType msg=${e.message.orEmpty()}"
            )
            _runtimeStatus.value = LanRuntimeStatus(
                isSyncing = false,
                isPaired = prefs.isPairedToHub,
                isHubModeEnabled = prefs.hubModeEnabled,
                hubReachable = false,
                lastSyncAtMs = prefs.lastSyncAtMs,
                lastErrorAr = detailReason,
                connectionState = LanConnectionState.DISCONNECTED,
                retryAttempt = _runtimeStatus.value.retryAttempt,
                nextRetryDelayMs = _runtimeStatus.value.nextRetryDelayMs,
                lastFailureReasonAr = detailReason
            )
            LanSyncCycleResult(
                ok = false,
                pushedCount = totalPushed,
                pulledCount = totalPulled,
                errorCode = "HUB_UNREACHABLE",
                messageAr = msg,
                errorType = errorType
            )
        } finally {
            if (_runtimeStatus.value.isSyncing) {
                _runtimeStatus.value = _runtimeStatus.value.copy(isSyncing = false)
            }
        }
    }

    private suspend fun selectAtomicPushBatch(
        dao: com.example.data.local.dao.LanSyncDao,
        deviceId: String,
        afterSeq: Long
    ): List<LanSyncLogEntity> {
        val batch = dao.getLocalEntriesToPush(deviceId, afterSeq, batchSize).toMutableList()
        if (batch.isEmpty() || batch.size < batchSize) return batch

        // Extend the batch across any composite atomic operation (sale/return/purchase/order/count)
        // that crosses the batch boundary, even if the resulting batch exceeds batchSize.
        while (true) {
            val peek = dao.getLocalEntriesToPush(deviceId, batch.last().lanSeq, batchSize)
            if (peek.isEmpty()) break

            val combined = ArrayList<LanSyncLogEntity>(batch.size + peek.size)
            combined.addAll(batch)
            combined.addAll(peek)
            val groupKeyByEventKey = resolveGroupKeysForEntries(combined)

            val activeCompositeGroups = HashSet<String>()
            for (entry in batch) {
                val gk = groupKeyByEventKey[entry.eventKey] ?: continue
                if (isCompositeAtomicGroupKey(gk)) {
                    activeCompositeGroups.add(gk)
                }
            }
            if (activeCompositeGroups.isEmpty()) break

            var lastCrossingIndex = -1
            var expanded = true
            while (expanded) {
                expanded = false
                for (i in peek.indices) {
                    val gk = groupKeyByEventKey[peek[i].eventKey] ?: continue
                    if (gk in activeCompositeGroups && i > lastCrossingIndex) {
                        for (j in (lastCrossingIndex + 1)..i) {
                            val includedKey = groupKeyByEventKey[peek[j].eventKey] ?: continue
                            if (isCompositeAtomicGroupKey(includedKey)) {
                                activeCompositeGroups.add(includedKey)
                            }
                        }
                        lastCrossingIndex = i
                        expanded = true
                    }
                }
            }
            if (lastCrossingIndex < 0) break

            batch.addAll(peek.subList(0, lastCrossingIndex + 1))
            if (lastCrossingIndex < peek.lastIndex || peek.size < batchSize) {
                break
            }
        }
        return batch
    }

    private fun resolveGroupKeysForEntries(entries: List<LanSyncLogEntity>): Map<String, String> {
        val candidates = ArrayList<Pair<LanLogItem, SyncLogLine>>(entries.size)
        for (entry in entries) {
            val line = SyncLogLine.fromJsonLine(entry.lineJson) ?: continue
            if (SyncTableRegistry.BY_TABLE_NAME[line.table] == null) continue
            candidates.add(
                LanLogItem(
                    eventKey = entry.eventKey,
                    originDeviceId = entry.originDeviceId,
                    originSeq = entry.lanSeq,
                    lineJson = entry.lineJson
                ) to line
            )
        }
        val grouped = LanAtomicOperationHelper.groupAtomicOperations(candidates)
        val result = HashMap<String, String>(candidates.size)
        for ((groupKey, pairs) in grouped) {
            for ((item, _) in pairs) {
                result[item.eventKey] = groupKey
            }
        }
        return result
    }

    private fun isCompositeAtomicGroupKey(groupKey: String): Boolean =
        groupKey.startsWith("sale:") ||
            groupKey.startsWith("return:") ||
            groupKey.startsWith("purchase:") ||
            groupKey.startsWith("order:") ||
            groupKey.startsWith("count:")

    companion object {
        const val DEFAULT_BATCH_SIZE = 250
        const val SNAPSHOT_CACHE_TTL_MS = 5 * 60 * 1000L
        const val MSG_UPDATE_PEER_REQUIRED_AR =
            "حدّث التطبيق — هذا الجهاز يستخدم إصداراً أقدم من بروتوكول المزامنة المحلية. تم إيقاف المزامنة لحماية بياناتك."
        const val MSG_UPDATE_HUB_REQUIRED_AR =
            "حدّث التطبيق على الجهاز الرئيسي — الجهاز الآخر يستخدم إصداراً أحدث من بروتوكول المزامنة المحلية. تم إيقاف المزامنة لحماية بياناتك."
        const val MSG_UPDATE_THIS_DEVICE_AR =
            "حدّث التطبيق — الجهاز الرئيسي يستخدم إصداراً أحدث من بروتوكول المزامنة المحلية. تم إيقاف المزامنة لحماية بياناتك."

        fun localEventKey(
            deviceId: String,
            outboxSeq: Long,
            table: String,
            entityId: String,
            op: String
        ): String = "outbox:$deviceId:$outboxSeq:$table:$entityId:$op"
    }
}
