package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.SecurityUtils
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DriveSyncHardeningTest {

    private val token = "tok-drive-hardening"
    private val storeId = "store_hardening_1"
    private val syncPassword = "HardeningPassword!2026"

    private lateinit var appContext: Context
    private lateinit var rawTransport: InMemoryDriveSyncTransport
    private lateinit var transport: TrackingDriveTransport
    private val openedDbs = mutableListOf<AppDatabase>()
    private var nowMs = 1_760_000_000_000L

    private class TrackingDriveTransport(
        private val delegate: InMemoryDriveSyncTransport
    ) : DriveSyncTransport by delegate {
        val hiddenFileNames = mutableSetOf<String>()
        val uploadCountByName = mutableMapOf<String, Int>()
        val lastUploadedBytesByName = mutableMapOf<String, ByteArray>()

        override suspend fun listFiles(
            accessToken: String,
            namePrefix: String?,
            pageToken: String?
        ): DriveSyncFileListPage {
            val page = delegate.listFiles(accessToken, namePrefix, pageToken)
            return page.copy(files = page.files.filterNot { it.name in hiddenFileNames })
        }

        override suspend fun uploadFile(
            accessToken: String,
            name: String,
            mimeType: String,
            bytes: ByteArray,
            existingFileId: String?,
            appProperties: Map<String, String>
        ): DriveSyncFile {
            uploadCountByName[name] = (uploadCountByName[name] ?: 0) + 1
            lastUploadedBytesByName[name] = bytes.copyOf()
            return delegate.uploadFile(accessToken, name, mimeType, bytes, existingFileId, appProperties)
        }

        fun rawBytesFor(name: String): ByteArray? = delegate.inspectAllRawFiles()[name]
    }

    private class DeviceNode(
        val deviceId: String,
        val deviceName: String,
        val db: AppDatabase,
        val repo: StoreRepository,
        val keyStore: SyncKeyStore,
        val engine: SyncEngine,
        var index: Int = 0,
        var registeredAt: Long = 0L,
        var activeUserId: String? = null
    )

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        rawTransport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        transport = TrackingDriveTransport(rawTransport)
        nowMs = 1_760_000_000_000L
    }

    @After
    fun tearDown() {
        openedDbs.forEach { runCatching { it.close() } }
        openedDbs.clear()
    }

    private fun createNode(
        deviceId: String,
        deviceName: String,
        gapRetryThreshold: Int = 3
    ): DeviceNode {
        val db = Room.inMemoryDatabaseBuilder(appContext, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openedDbs.add(db)
        val ksPrefsName = "ks_hard_${deviceId}_${UUID.randomUUID()}"
        appContext.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val keyStore = SyncKeyStore(appContext, ksPrefsName)
        var currentIndex = 0
        var currentRegAt = 0L
        var nodeRef: DeviceNode? = null
        val repo = StoreRepository(db = db, deviceIndexProvider = { currentIndex })
        val engine = SyncEngine(
            db = db,
            transport = transport,
            keyStore = keyStore,
            deviceIdProvider = { deviceId },
            deviceNameProvider = { deviceName },
            deviceIndexProvider = { currentIndex },
            onDeviceIndexAssigned = { assigned ->
                currentIndex = assigned
                nodeRef?.index = assigned
            },
            registeredAtProvider = { currentRegAt },
            onRegisteredAtAssigned = { reg ->
                currentRegAt = reg
                nodeRef?.registeredAt = reg
            },
            currentUserIdProvider = { nodeRef?.activeUserId },
            clock = { nowMs },
            retryBaseDelayMs = 1L,
            snapshotIntervalSegments = 200,
            gapRetryThreshold = gapRetryThreshold
        )
        runBlocking { db.syncDao().setDeviceId(deviceId) }
        return DeviceNode(deviceId, deviceName, db, repo, keyStore, engine, currentIndex, currentRegAt).also {
            nodeRef = it
        }
    }

    private suspend fun seedStore(db: AppDatabase): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val admin = UserEntity(
            id = "u_admin_hard",
            username = "owner",
            fullName = "صاحب المتجر",
            role = UserRole.ADMIN.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        db.userDao().insertUser(admin)
        db.accountDao().insertAccount(
            AccountEntity(
                id = "acc_cash",
                name = "الخزينة الرئيسية",
                type = AccountType.CASH_DRAWER.name,
                balance = 5000.0,
                isDefault = true
            )
        )
        db.storeSettingsDao().upsertSettings(
            StoreSettingsEntity(id = 1, storeName = "متجر الاختبار", currencySymbol = "ج.م")
        )
        db.productDao().insertProduct(
            ProductEntity(
                id = "p_rice",
                name = "أرز",
                unit = "كجم",
                buyPrice = 20.0,
                sellPrice = 50.0,
                currentStock = 100.0
            )
        )
        db.customerDao().insertCustomer(
            CustomerEntity(
                id = "c_ali",
                name = "علي",
                phone = "01000000001",
                balance = 0.0
            )
        )
        return admin
    }

    private suspend fun makeCashSale(
        node: DeviceNode,
        admin: UserEntity,
        saleId: String,
        invoiceNo: Long,
        qty: Double
    ) {
        nowMs += 1_000L
        val total = qty * 50.0
        node.repo.createSale(
            sale = SaleEntity(
                id = saleId,
                invoiceNumber = invoiceNo,
                customerName = "عميل نقدي",
                totalAmount = total,
                finalAmount = total,
                paidAmount = total,
                paidAtSale = total,
                remainingAmount = 0.0,
                accountId = "acc_cash",
                paymentMethod = "نقدي",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_$saleId",
                    saleId = saleId,
                    productId = "p_rice",
                    productName = "أرز",
                    quantity = qty,
                    unitPrice = 50.0,
                    buyCost = 20.0,
                    subtotal = total
                )
            ),
            currentUser = admin
        )
    }

    private suspend fun findFileIdByName(name: String): String? {
        val list = rawTransport.listFiles(token, name, null).files
        return list.firstOrNull { it.name == name }?.id
    }

    @Test
    fun item1_segmentSeqCollision_reallocatesHigherSeq_preservesContentAndPrevSeqChain_andAlerts() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = seedStore(devA.db)
        devA.activeUserId = admin.id
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        val key = devA.keyStore.loadKey()!!
        val meta = devA.engine.fetchStoreMeta(token).getOrThrow()!!

        // Pre-populate Drive with colliding seg 1 and seg 2 for dev_A with different valid content
        val foreignLine1 = SyncLogLine(
            table = SyncTableRegistry.TABLE_CUSTOMERS,
            id = "c_foreign_1",
            op = "UPSERT",
            hlc = HlcTimestamp(nowMs, 1, "dev_A").encode(),
            deviceId = "dev_A",
            updatedAt = nowMs,
            payload = JSONObject().apply {
                put("id", "c_foreign_1")
                put("name", "عميل 1")
                put("phone", "01000000011")
                put("address", "")
                put("notes", "")
                put("creditLimit", 0.0)
                put("updatedAt", nowMs)
            }
        ).toJsonLine().toByteArray(Charsets.UTF_8)
        val foreignLine2 = SyncLogLine(
            table = SyncTableRegistry.TABLE_CUSTOMERS,
            id = "c_foreign_2",
            op = "UPSERT",
            hlc = HlcTimestamp(nowMs + 10, 1, "dev_A").encode(),
            deviceId = "dev_A",
            updatedAt = nowMs + 10,
            payload = JSONObject().apply {
                put("id", "c_foreign_2")
                put("name", "عميل 2")
                put("phone", "01000000012")
                put("address", "")
                put("notes", "")
                put("creditLimit", 0.0)
                put("updatedAt", nowMs + 10)
            }
        ).toJsonLine().toByteArray(Charsets.UTF_8)

        val foreignSha1 = SyncCrypto.sha256Hex(foreignLine1)
        val foreignSha2 = SyncCrypto.sha256Hex(foreignLine2)

        rawTransport.uploadFile(
            accessToken = token,
            name = DriveProtocolCodec.logSegmentFileName("dev_A", 1L),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = SyncCrypto.encryptEnvelope(key, foreignLine1, meta.keyVersion, "dev_A", 1L, "SEGMENT", previousSeq = 0L)
        )
        rawTransport.uploadFile(
            accessToken = token,
            name = DriveProtocolCodec.logSegmentFileName("dev_A", 2L),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = SyncCrypto.encryptEnvelope(key, foreignLine2, meta.keyVersion, "dev_A", 2L, "SEGMENT", previousSeq = 1L)
        )

        // Device A's local seq is still 0, so it will reserve seq=1 and collide!
        makeCashSale(devA, admin, "sale_a_collision", 1001L, qty = 2.0)
        val reportA = devA.engine.syncNow(token).getOrThrow()

        assertTrue("Collision recovery should have triggered", reportA.segmentCollisionRecovered)
        assertNull(devA.db.syncDao().getStateValue(SyncStateEntity.KEY_PENDING_UPLOAD_SEGMENT))

        // Original seg 1 and seg 2 must remain untouched
        val seg1Bytes = transport.rawBytesFor(DriveProtocolCodec.logSegmentFileName("dev_A", 1L))!!
        val seg2Bytes = transport.rawBytesFor(DriveProtocolCodec.logSegmentFileName("dev_A", 2L))!!
        assertEquals(foreignSha1, SyncCrypto.sha256Hex(SyncCrypto.decryptEnvelope(key, seg1Bytes, meta.keyVersion).plaintext))
        assertEquals(foreignSha2, SyncCrypto.sha256Hex(SyncCrypto.decryptEnvelope(key, seg2Bytes, meta.keyVersion).plaintext))

        // New segment must be seq 3 with previousSeq == 2 containing sale_a_collision
        val seg3Name = DriveProtocolCodec.logSegmentFileName("dev_A", 3L)
        val seg3Bytes = transport.rawBytesFor(seg3Name)
        assertNotNull("Expected reallocated segment $seg3Name on Drive", seg3Bytes)
        val dec3 = SyncCrypto.decryptEnvelope(key, seg3Bytes!!, meta.keyVersion)
        assertEquals("Reallocated segment must chain after max existing Drive seq (2)", 2L, dec3.header.previousSeq)
        assertTrue(String(dec3.plaintext, Charsets.UTF_8).contains("sale_a_collision"))

        // Alert must be recorded
        val collisionAlerts = devA.db.syncDao().getUnresolvedConflicts()
            .filter { it.type == SyncConflictEntity.TYPE_SEGMENT_SEQ_COLLISION }
        assertTrue("Expected SEGMENT_SEQ_COLLISION alert", collisionAlerts.isNotEmpty())

        // Device B pulls cleanly with NO gap warning and sees foreign customers + sale_a_collision
        val reportB = devB.engine.syncNow(token).getOrThrow()
        assertNull("Device B must see contiguous chain with no gap warning", reportB.missingSegmentWarningAr)
        assertNotNull(devB.db.customerDao().getCustomerById("c_foreign_1"))
        assertNotNull(devB.db.customerDao().getCustomerById("c_foreign_2"))
        assertNotNull(devB.db.saleDao().getSaleById("sale_a_collision"))
    }

    @Test
    fun item2_missingSegmentWithoutSnapshot_ownerAutoSnapshotsAndPeerRepairsWithStatus() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B", gapRetryThreshold = 3)
        val admin = seedStore(devA.db)
        devA.activeUserId = admin.id
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // A uploads seg 1 and seg 2 (no snapshot covers them)
        makeCashSale(devA, admin, "sale_a_1", 1001L, qty = 1.0)
        devA.engine.syncNow(token).getOrThrow()
        makeCashSale(devA, admin, "sale_a_2", 1002L, qty = 1.0)
        devA.engine.syncNow(token).getOrThrow()

        // Hide seg 1 so B sees a gap with NO covering snapshot
        transport.hiddenFileNames.add(DriveProtocolCodec.logSegmentFileName("dev_A", 1L))

        // B creates a local un-uploaded sale
        makeCashSale(devB, admin, "sale_b_local", 2001L, qty = 3.0)

        // B syncs -> detects gap, no covering snapshot -> sends snapshot request to dev_A
        val rB1 = devB.engine.syncNow(token).getOrThrow()
        assertNotNull(rB1.missingSegmentWarningAr)
        assertNull("seg 2 must NOT be applied before gap is repaired", devB.db.saleDao().getSaleById("sale_a_2"))

        val statusWaiting = devB.engine.getSyncRepairStatus(token)
        assertTrue(statusWaiting.hasMissingSegments)
        assertTrue(statusWaiting.waitingForOwnerSnapshot)
        assertFalse(statusWaiting.snapshotReadyToApply)

        // Verify device_dev_B.json publishes snapshotRequests["dev_A"]
        val key = devA.keyStore.loadKey()!!
        val metaBefore = devA.engine.fetchStoreMeta(token).getOrThrow()!!
        val bStateRaw = transport.rawBytesFor(DriveProtocolCodec.deviceStateFileName("dev_B"))!!
        val bState = DriveProtocolCodec.decodeRemoteDeviceState(
            SyncCrypto.decryptEnvelope(key, bStateRaw, metaBefore.keyVersion).plaintext
        )
        assertTrue("Expected snapshot request targeting dev_A", bState.snapshotRequests.containsKey("dev_A"))

        // A syncs -> sees the request and automatically creates a new snapshot!
        nowMs += 5_000L
        val rA1 = devA.engine.syncNow(token).getOrThrow()
        assertTrue("Owner device must auto-create snapshot when requested", rA1.snapshotCreated)
        assertTrue("snapshotRequestFulfilled must be true", rA1.snapshotRequestFulfilled)
        val metaAfter = devA.engine.fetchStoreMeta(token).getOrThrow()!!
        assertTrue((metaAfter.snapshotSeqByDevice["dev_A"] ?: 0L) >= 2L)

        // A syncs again -> must NOT create duplicate snapshot for the already-fulfilled request
        nowMs += 5_000L
        val rA2 = devA.engine.syncNow(token).getOrThrow()
        assertFalse("Owner must NOT re-snapshot after request is already covered", rA2.snapshotCreated)
        assertFalse(rA2.snapshotRequestFulfilled)

        // B checks repair status -> now READY to apply!
        val statusReady = devB.engine.getSyncRepairStatus(token)
        assertTrue(statusReady.hasMissingSegments)
        assertTrue(statusReady.snapshotReadyToApply)

        // B taps "إصلاح المزامنة" -> safety backup runs, resyncs immediately, preserves sale_b_local
        var backupRuns = 0
        val rBRepair = devB.engine.repairSync(
            accessToken = token,
            createSafetyBackup = {
                backupRuns++
                "/backups/repair_$backupRuns.json"
            }
        ).getOrThrow()
        assertEquals(1, backupRuns)
        assertNotNull(rBRepair.missingSegmentWarningAr)
        assertNotNull(devB.db.saleDao().getSaleById("sale_a_1"))
        assertNotNull(devB.db.saleDao().getSaleById("sale_a_2"))
        assertNotNull("Local sale on B MUST survive repair snapshot resync", devB.db.saleDao().getSaleById("sale_b_local"))
        assertTrue(devB.db.syncDao().getStatesByPrefix(SyncEngine.KEY_SNAPSHOT_REQ_PREFIX).isEmpty())
    }

    @Test
    fun item3_paritySummary_storedInSeparateFile_uploadedOnlyWhenChanged_andLegacyFallbackWorks() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = seedStore(devA.db)
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        val parityAName = DriveProtocolCodec.parityFileName("dev_A")
        val stateAName = DriveProtocolCodec.deviceStateFileName("dev_A")
        val uploadsAfterInit = transport.uploadCountByName[parityAName] ?: 0
        assertEquals("Parity summary must be uploaded once in its own file on store creation", 1, uploadsAfterInit)

        // device_dev_A.json must NOT embed paritySummary anymore
        val key = devA.keyStore.loadKey()!!
        val meta = devA.engine.fetchStoreMeta(token).getOrThrow()!!
        val stateABytes = transport.lastUploadedBytesByName[stateAName]!!
        val stateAJson = String(SyncCrypto.decryptEnvelope(key, stateABytes, meta.keyVersion).plaintext, Charsets.UTF_8)
        assertFalse("device_<id>.json should not contain paritySummary", stateAJson.contains("\"paritySummary\""))

        // Sync again with NO data change (even after time advances!) -> must NOT re-upload parity file
        nowMs += 3_600_000L
        val rNoChange = devA.engine.syncNow(token).getOrThrow()
        assertFalse("Unchanged parity summary must NOT be re-uploaded", rNoChange.paritySummaryUploaded)
        assertEquals(1, transport.uploadCountByName[parityAName])

        // Make a real sale -> parity changes -> MUST re-upload
        makeCashSale(devA, admin, "sale_parity_1", 1001L, qty = 1.0)
        val rChanged = devA.engine.syncNow(token).getOrThrow()
        assertTrue("Changed parity summary MUST be re-uploaded", rChanged.paritySummaryUploaded)
        assertEquals(2, transport.uploadCountByName[parityAName])

        // Verify legacy fallback: remove parity_dev_B.msync and put legacy embedded paritySummary in device_dev_B.json
        val bSummary = devB.engine.computeLocalParitySummary()
        val legacyBParityId = findFileIdByName(DriveProtocolCodec.parityFileName("dev_B"))
        if (legacyBParityId != null) rawTransport.deleteFile(token, legacyBParityId)
        val bStateId = findFileIdByName(DriveProtocolCodec.deviceStateFileName("dev_B"))!!
        val bStateBytes = transport.rawBytesFor(DriveProtocolCodec.deviceStateFileName("dev_B"))!!
        val legacyBJson = JSONObject(String(SyncCrypto.decryptEnvelope(key, bStateBytes, meta.keyVersion).plaintext, Charsets.UTF_8)).apply {
            put("paritySummary", JSONObject(String(DriveProtocolCodec.encodeParitySummaryBytes(bSummary), Charsets.UTF_8)))
        }
        rawTransport.uploadFile(
            accessToken = token,
            name = DriveProtocolCodec.deviceStateFileName("dev_B"),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = SyncCrypto.encryptEnvelope(key, legacyBJson.toString().toByteArray(Charsets.UTF_8), meta.keyVersion, "dev_B", 0L, "DEVICE_STATE"),
            existingFileId = bStateId
        )
        val comps = devA.engine.fetchDeviceParityComparisons(token).getOrThrow()
        assertEquals(1, comps.size)
        assertNotEquals("Legacy embedded paritySummary must remain readable", ParityStatus.UNAVAILABLE, comps.first().status)
    }

    @Test
    fun item4_managerAlerts_staleDevice24h_andLongPendingOutbox_andAutoResolve() = runBlocking {
        val devA = createNode("dev_A", "جهاز المدير")
        val devB = createNode("dev_B", "كاشير 2")
        val admin = seedStore(devA.db)
        devA.activeUserId = admin.id
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // Simulate dev_B last synced 25 hours ago AND had 3 pending operations starting 8 hours ago
        val key = devA.keyStore.loadKey()!!
        val meta = devA.engine.fetchStoreMeta(token).getOrThrow()!!
        val staleTime = nowMs
        val twentyFiveHoursLater = staleTime + (25L * 3_600_000L)
        val eightHoursAgo = twentyFiveHoursLater - (8L * 3_600_000L)

        val bStateId = findFileIdByName(DriveProtocolCodec.deviceStateFileName("dev_B"))!!
        val staleBState = RemoteDeviceState(
            deviceId = "dev_B",
            deviceName = "كاشير 2",
            deviceIndex = 1,
            lastSeenAt = staleTime,
            pendingOutboxCount = 3,
            oldestPendingOutboxAt = eightHoursAgo,
            keyVersion = meta.keyVersion
        )
        rawTransport.uploadFile(
            accessToken = token,
            name = DriveProtocolCodec.deviceStateFileName("dev_B"),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = SyncCrypto.encryptEnvelope(key, DriveProtocolCodec.encodeRemoteDeviceState(staleBState), meta.keyVersion, "dev_B", 0L, "DEVICE_STATE"),
            existingFileId = bStateId
        )

        nowMs = twentyFiveHoursLater
        val rA = devA.engine.syncNow(token).getOrThrow()
        val types = rA.deviceHealthAlerts.map { it.type }.toSet()
        assertTrue("Expected DEVICE_SYNC_STALE alert", SyncConflictEntity.TYPE_DEVICE_SYNC_STALE in types)
        assertTrue("Expected DEVICE_PENDING_OUTBOX_STALE alert", SyncConflictEntity.TYPE_DEVICE_PENDING_OUTBOX_STALE in types)

        val dbAlerts = devA.db.syncDao().getUnresolvedConflicts().map { it.type }.toSet()
        assertTrue(SyncConflictEntity.TYPE_DEVICE_SYNC_STALE in dbAlerts)
        assertTrue(SyncConflictEntity.TYPE_DEVICE_PENDING_OUTBOX_STALE in dbAlerts)

        // Now dev_B syncs cleanly -> alerts must auto-resolve on A's next sync!
        devB.engine.syncNow(token).getOrThrow()
        val rA2 = devA.engine.syncNow(token).getOrThrow()
        assertTrue("Alerts should clear after dev_B syncs", rA2.deviceHealthAlerts.isEmpty())
        val remainingDbAlerts = devA.db.syncDao().getUnresolvedConflicts()
            .filter {
                it.type == SyncConflictEntity.TYPE_DEVICE_SYNC_STALE ||
                    it.type == SyncConflictEntity.TYPE_DEVICE_PENDING_OUTBOX_STALE
            }
        assertTrue("DB alerts should auto-resolve", remainingDbAlerts.isEmpty())
    }
}
