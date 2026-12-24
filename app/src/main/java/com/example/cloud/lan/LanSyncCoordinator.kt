package com.example.cloud.lan

import com.example.cloud.AffectedEntities
import com.example.cloud.HlcTimestamp
import com.example.cloud.HybridLogicalClock
import com.example.cloud.LedgerRecomputer
import com.example.cloud.SyncLocalApplier
import com.example.cloud.SyncLogLine
import com.example.cloud.SyncTableRegistry
import com.example.data.local.AppDatabase
import com.example.data.model.LanDeviceRole
import com.example.data.model.LanPeerEntity
import com.example.data.model.LanRejectedOperationEntity
import com.example.data.model.LanSyncLogEntity
import com.example.data.model.SyncStateEntity
import com.example.util.InvoiceNumbering
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

data class LanSyncCycleResult(
    val ok: Boolean,
    val pushedCount: Int = 0,
    val pulledCount: Int = 0,
    val rejectedCount: Int = 0,
    val errorCode: String? = null,
    val messageAr: String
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
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val batchSize: Int = DEFAULT_BATCH_SIZE
) : LanDriveSyncBridge {

    val applier = SyncLocalApplier(
        db = db,
        currentUserIdProvider = currentUserIdProvider
    )
    val recomputer = LedgerRecomputer(db = db)

    private val mutex = Mutex()
    private val hlc by lazy { HybridLogicalClock(deviceIdProvider(), clock) }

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

    suspend fun countPendingDriveRelay(): Int = withContext(Dispatchers.IO) {
        db.lanSyncDao().countPendingDriveRelay(deviceIdProvider())
    }

    suspend fun countLocalPendingPush(): Int = withContext(Dispatchers.IO) {
        val myId = deviceIdProvider()
        db.lanSyncDao().getLocalEntriesToPush(myId, prefs.lastLocalPeerUploadedSeq, 10_000).size
    }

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
        return if (item.opType.equals("DELETE", ignoreCase = true)) {
            val deleteTs = db.syncDao().getTombstone(item.tableName, item.entityId)?.deletedAt ?: item.createdAt
            SyncLogLine(
                table = item.tableName,
                id = item.entityId,
                op = "DELETE",
                hlc = tickHlc,
                deviceId = myDeviceId,
                updatedAt = deleteTs,
                payload = null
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
                payload = payload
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

    suspend fun handleHubRequest(request: LanRequest): LanResponse = withContext(Dispatchers.IO) {
        try {
            when (request.command) {
                LanCommand.PAIR -> handlePair(request)
                LanCommand.PUSH -> handlePush(request)
                LanCommand.PULL -> handlePull(request)
                LanCommand.ACK -> handleAck(request)
                LanCommand.STATUS -> handleStatus(request)
            }
        } catch (t: Throwable) {
            LanResponse.error(
                LanResponse.ERR_INTERNAL,
                "خطأ داخلي في الجهاز الرئيسي: ${t.message ?: "غير معروف"}"
            )
        }
    }

    private suspend fun handlePair(request: LanRequest): LanResponse = mutex.withLock {
        val myDeviceId = deviceIdProvider()
        if (request.deviceId.isBlank() || request.deviceId == myDeviceId) {
            return@withLock LanResponse.error(LanResponse.ERR_BAD_REQUEST, "معرّف الجهاز غير صالح")
        }

        val pairOutcome = pairingManager.consumeTokenWithRole(request.pairingToken)
        when (pairOutcome.result) {
            PairingTokenResult.ACCEPTED -> Unit
            PairingTokenResult.EXPIRED ->
                return@withLock LanResponse.error(LanResponse.ERR_PAIRING_EXPIRED, "انتهت صلاحية رمز الربط، أنشئ رمزاً جديداً")
            PairingTokenResult.LOCKED_OUT ->
                return@withLock LanResponse.error(LanResponse.ERR_PAIRING_LOCKED, "تم إقفال الربط مؤقتاً بعد محاولات خاطئة متكررة")
            PairingTokenResult.NO_ACTIVE_SESSION,
            PairingTokenResult.INVALID_TOKEN ->
                return@withLock LanResponse.error(LanResponse.ERR_PAIRING_INVALID, "رمز الربط غير صحيح أو سبق استخدامه")
        }

        val dao = db.lanSyncDao()
        val existingPeer = dao.getPeerById(request.deviceId)
        val assignedIndex = allocateDeviceIndexLocked(request.deviceId, existingPeer)
            ?: return@withLock LanResponse.error(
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
            deviceIndexMap = buildDeviceIndexMapLocked()
        )
    }

    private suspend fun authenticatePeerLocked(request: LanRequest): Pair<LanPeerEntity?, LanResponse?> {
        if (request.deviceId.isBlank() || request.authToken.isBlank()) {
            return null to LanResponse.error(LanResponse.ERR_UNAUTHORIZED, "هذا الجهاز غير مربوط بالجهاز الرئيسي")
        }
        val peer = db.lanSyncDao().getPeerById(request.deviceId)
            ?: return null to LanResponse.error(LanResponse.ERR_UNAUTHORIZED, "هذا الجهاز غير مربوط بالجهاز الرئيسي")
        if (peer.revoked) {
            return null to LanResponse.error(LanResponse.ERR_REVOKED, "تم إلغاء ربط هذا الجهاز من الجهاز الرئيسي")
        }
        val presentedHash = LanTlsIdentity.sha256Hex(request.authToken)
        if (!LanTlsIdentity.constantTimeEquals(presentedHash, peer.tokenHash)) {
            return null to LanResponse.error(LanResponse.ERR_UNAUTHORIZED, "بيانات مصادقة الجهاز غير صحيحة")
        }
        db.lanSyncDao().touchPeerLastSeen(peer.deviceId, clock())
        return peer to null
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
            // Enforce anti-spoofing: a peer can only push its own authored lines.
            if (line.deviceId != peer.deviceId) {
                dao.insertRejectedOperationIgnore(
                    LanRejectedOperationEntity(
                        eventKey = item.eventKey,
                        deviceId = peer.deviceId,
                        deviceName = peer.deviceName,
                        deviceRole = peerRole.name,
                        userId = request.actingUserId.takeIf { it.isNotBlank() },
                        tableName = line.table,
                        entityId = line.id,
                        opType = line.op,
                        requiredPermission = "DEVICE_IDENTITY",
                        reasonAr = "مرفوض: محاولة إرسال عملية منسوبة لجهاز آخر (${line.deviceId})",
                        createdAt = clock()
                    )
                )
                continue
            }
            val payloadUserId = line.payload?.optString("userId", "")
                ?.takeIf { it.isNotBlank() && it != "null" }
            if (payloadUserId != null) {
                batchParentUserIds["${line.table}:${line.id}"] = payloadUserId
            }
            parsedCandidates.add(item to line)
        }

        // Hub-side intersection authorization: effective = deviceRole ∩ actingUser
        val newItems = ArrayList<Pair<LanLogItem, SyncLogLine>>()
        var rejectedCount = 0
        var firstRejectedReason: String? = null
        val userCache = HashMap<String, com.example.data.model.UserEntity?>()
        val now = clock()

        for ((item, line) in parsedCandidates) {
            val actingUserId = resolveActingUserIdLocked(line, batchParentUserIds, request.actingUserId)
            val actingUser = if (actingUserId != null) {
                userCache.getOrPut(actingUserId) { db.userDao().getUserById(actingUserId) }
            } else {
                null
            }
            val decision = LanDevicePermissionPolicy.evaluate(
                line = line,
                deviceRole = peerRole,
                actingUser = actingUser
            )
            if (!decision.allowed) {
                rejectedCount++
                if (firstRejectedReason == null) firstRejectedReason = decision.reasonAr
                dao.insertRejectedOperationIgnore(
                    LanRejectedOperationEntity(
                        eventKey = item.eventKey,
                        deviceId = peer.deviceId,
                        deviceName = peer.deviceName,
                        deviceRole = peerRole.name,
                        userId = actingUserId,
                        tableName = line.table,
                        entityId = line.id,
                        opType = line.op,
                        requiredPermission = decision.requiredPermission,
                        reasonAr = decision.reasonAr,
                        createdAt = now
                    )
                )
                continue
            }

            val remoteHlc = HlcTimestamp.parse(line.hlc)
            if (remoteHlc != null) hlc.receive(remoteHlc)
            newItems.add(item to line)
        }

        if (newItems.isNotEmpty()) {
            val applyRes = applier.applyLinesChunked(
                lines = newItems.map { it.second },
                isSnapshot = false,
                sourceFileName = null,
                deviceIndexByDeviceId = devIndexMap
            )
            if (!applyRes.affected.isEmpty()) {
                recomputer.recomputeAffected(applyRes.affected)
            }
            val applyTime = clock()
            for ((item, line) in newItems) {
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
            if (applyRes.currentUserInvalidated) {
                onCurrentUserInvalidated?.invoke()
            }
        }

        val maxBatchSeq = maxOf(
            request.batchSeq,
            request.items.maxOfOrNull { it.originSeq } ?: 0L
        )
        if (maxBatchSeq > 0L) {
            dao.advancePeerReceivedSeq(peer.deviceId, maxBatchSeq, clock())
        }
        val effectiveRecvSeq = maxOf(peer.lastReceivedPeerSeq, maxBatchSeq)

        val rejSummary = if (rejectedCount > 0) {
            "تم رفض $rejectedCount عملية لعدم كفاية الصلاحيات: ${firstRejectedReason.orEmpty()}"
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
            rejectedCount = rejectedCount,
            rejectedSummaryAr = rejSummary,
            deviceIndexMap = devIndexMap
        )
    }

    private suspend fun resolveActingUserIdLocked(
        line: SyncLogLine,
        batchParentUserIds: Map<String, String>,
        fallbackRequestUserId: String
    ): String? {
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
            deviceIndexMap = buildDeviceIndexMapLocked()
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
            hubMaxSeq = hubMax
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
            deviceIndexMap = buildDeviceIndexMapLocked()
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
            pairingToken = payload.pairingToken
        )
        val resp = try {
            transport.send(req)
        } catch (e: IOException) {
            val msg = "تعذّر الاتصال الآمن بالجهاز الرئيسي: ${e.message ?: "فشل TLS أو الشبكة"}"
            prefs.lastErrorAr = msg
            return@withContext LanSyncCycleResult(ok = false, errorCode = "CONNECT_FAILED", messageAr = msg)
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
        prefs.lastErrorAr = null
        val roleLabel = LanDeviceRole.fromString(resp.deviceRole).labelAr
        prefs.lastSyncStatusAr = "تم الربط بالجهاز الرئيسي (جهاز #${resp.assignedDeviceIndex} • $roleLabel)"
        LanSyncCycleResult(
            ok = true,
            messageAr = "تم الربط بنجاح — رقم الجهاز: ${resp.assignedDeviceIndex} ($roleLabel)"
        )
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

        val myDeviceId = deviceIdProvider()
        val myDeviceName = deviceNameProvider()
        val myUserId = currentUserIdProvider().orEmpty()
        var totalPushed = 0
        var totalPulled = 0
        var totalRejected = 0
        var lastRejectedSummary: String? = null

        try {
            // Step 1: Capture any new local changes from sync_outbox into lan_sync_log
            harvestLocalOutboxIntoLanLog()

            // Step 2: Push pending local entries to Hub (advance cursor ONLY after Hub ACK)
            val dao = db.lanSyncDao()
            while (true) {
                val pending = dao.getLocalEntriesToPush(myDeviceId, prefs.lastLocalPeerUploadedSeq, batchSize)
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
                        items = items
                    )
                )
                if (!pushResp.ok) {
                    val msg = pushResp.errorMessageAr ?: "رفض الجهاز الرئيسي استلام التغييرات"
                    prefs.lastErrorAr = msg
                    return@withContext LanSyncCycleResult(ok = false, errorCode = pushResp.errorCode, messageAr = msg)
                }
                if (pushResp.rejectedCount > 0) {
                    totalRejected += pushResp.rejectedCount
                    if (lastRejectedSummary == null) lastRejectedSummary = pushResp.rejectedSummaryAr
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
                        maxItems = batchSize
                    )
                )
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
                val allAffected = AffectedEntities()
                for (item in pullResp.items) {
                    val line = SyncLogLine.fromJsonLine(item.lineJson) ?: continue
                    if (SyncTableRegistry.BY_TABLE_NAME[line.table] == null) continue
                    linesToApply.add(line)
                }

                if (linesToApply.isNotEmpty()) {
                    val applyRes = applier.applyLinesChunked(
                        lines = linesToApply,
                        isSnapshot = false,
                        sourceFileName = null,
                        deviceIndexByDeviceId = pullResp.deviceIndexMap
                    )
                    totalPulled += applyRes.appliedCount
                    allAffected.productIds.addAll(applyRes.affected.productIds)
                    allAffected.customerIds.addAll(applyRes.affected.customerIds)
                    allAffected.supplierIds.addAll(applyRes.affected.supplierIds)
                    allAffected.accountIds.addAll(applyRes.affected.accountIds)
                    allAffected.saleIds.addAll(applyRes.affected.saleIds)
                    allAffected.purchaseIds.addAll(applyRes.affected.purchaseIds)
                    allAffected.orderIds.addAll(applyRes.affected.orderIds)

                    if (!allAffected.isEmpty()) {
                        recomputer.recomputeAffected(allAffected)
                    }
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
                        ackedHubSeq = batchMaxHubSeq
                    )
                )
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
            LanSyncCycleResult(
                ok = true,
                pushedCount = totalPushed,
                pulledCount = totalPulled,
                rejectedCount = totalRejected,
                messageAr = lastRejectedSummary ?: statusMsg
            )
        } catch (e: IOException) {
            val msg = "الجهاز الرئيسي غير متاح — سيتم الإرسال عند الاتصال"
            prefs.lastSyncStatusAr = msg
            prefs.lastErrorAr = e.message
            LanSyncCycleResult(
                ok = false,
                pushedCount = totalPushed,
                pulledCount = totalPulled,
                errorCode = "HUB_UNREACHABLE",
                messageAr = msg
            )
        }
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 250

        fun localEventKey(
            deviceId: String,
            outboxSeq: Long,
            table: String,
            entityId: String,
            op: String
        ): String = "outbox:$deviceId:$outboxSeq:$table:$entityId:$op"
    }
}
