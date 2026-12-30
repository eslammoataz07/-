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
class GapResyncSafetyTest {

    private val token = "tok-gap-safety"
    private val storeId = "store_gap_safety_1"
    private val syncPassword = "GapSafetyPassword!2026"

    private lateinit var appContext: Context
    private lateinit var rawTransport: InMemoryDriveSyncTransport
    private lateinit var transport: FaultyDriveTransport
    private val openedDbs = mutableListOf<AppDatabase>()
    private var nowMs = 1_760_000_000_000L

    private class FaultyDriveTransport(
        private val delegate: InMemoryDriveSyncTransport
    ) : DriveSyncTransport by delegate {
        val hiddenFileNames = mutableSetOf<String>()
        val extraFiles = mutableListOf<Pair<DriveSyncFile, ByteArray>>()
        val failDownloadFileIds = mutableSetOf<String>()

        override suspend fun listFiles(
            accessToken: String,
            namePrefix: String?,
            pageToken: String?
        ): DriveSyncFileListPage {
            val page = delegate.listFiles(accessToken, namePrefix, pageToken)
            val filtered = page.files.filterNot { it.name in hiddenFileNames }
            val extras = extraFiles
                .map { it.first }
                .filter { namePrefix == null || it.name.startsWith(namePrefix) }
            return page.copy(files = filtered + extras)
        }

        override suspend fun downloadFile(accessToken: String, fileId: String): ByteArray {
            if (fileId in failDownloadFileIds) {
                throw DriveApiException(500, "Simulated unreadable file $fileId", isRetryable = false)
            }
            extraFiles.firstOrNull { it.first.id == fileId }?.let { return it.second }
            return delegate.downloadFile(accessToken, fileId)
        }

        fun rawBytesFor(name: String): ByteArray? = delegate.inspectAllRawFiles()[name]

        suspend fun fileIdFor(accessToken: String, name: String): String? =
            delegate.listFiles(accessToken, name, null).files.firstOrNull { it.name == name }?.id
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
        var activeUserId: String? = null,
        var clockOffsetMs: Long = 0L
    )

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        rawTransport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        transport = FaultyDriveTransport(rawTransport)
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
        gapRetryThreshold: Int = 3,
        clockOffsetMs: Long = 0L
    ): DeviceNode {
        val db = Room.inMemoryDatabaseBuilder(appContext, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openedDbs.add(db)
        val ksPrefsName = "ks_gap_${deviceId}_${UUID.randomUUID()}"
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
            clock = { nowMs + (nodeRef?.clockOffsetMs ?: clockOffsetMs) },
            retryBaseDelayMs = 1L,
            snapshotIntervalSegments = 200,
            gapRetryThreshold = gapRetryThreshold
        )
        runBlocking { db.syncDao().setDeviceId(deviceId) }
        return DeviceNode(
            deviceId = deviceId,
            deviceName = deviceName,
            db = db,
            repo = repo,
            keyStore = keyStore,
            engine = engine,
            index = currentIndex,
            registeredAt = currentRegAt,
            clockOffsetMs = clockOffsetMs
        ).also { nodeRef = it }
    }

    private suspend fun seedStore(db: AppDatabase): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val admin = UserEntity(
            id = "u_admin_gap",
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

    @Test
    fun gapResync_missingPreviouslyAppliedPeerSegment_abortsWithZeroLocalChangesAndShowsReason() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val devC = createNode("dev_C", "جهاز C")
        val admin = seedStore(devA.db)
        devA.activeUserId = admin.id

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()
        devC.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // A uploads seg 1 and seg 2, then snapshots (coverage: dev_A = 2, dev_C = 0)
        makeCashSale(devA, admin, "sale_a_1", 1001L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        makeCashSale(devA, admin, "sale_a_2", 1002L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token, forceSnapshotAndGc = true).getOrThrow()

        // C uploads seg 1 (NOT covered by A's snapshot!)
        makeCashSale(devC, admin, "sale_c_1", 3001L, 2.0)
        devC.engine.syncNow(token).getOrThrow()

        // B pulls ONLY C's seg 1 by hiding A's seg 1 (so B hits a gap on A covered by snapshot)
        transport.hiddenFileNames.add(DriveProtocolCodec.logSegmentFileName("dev_A", 1L))
        devB.engine.syncNow(token).getOrThrow()
        assertNotNull("Precondition: B must have applied sale_c_1", devB.db.saleDao().getSaleById("sale_c_1"))
        assertEquals(1L, devB.db.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_C", 0L))

        // B also has a local un-uploaded sale
        makeCashSale(devB, admin, "sale_b_local", 2001L, 3.0)

        // Now hide C's seg 1 so it will NOT be restored from snapshot or post-snapshot segments!
        transport.hiddenFileNames.add(DriveProtocolCodec.logSegmentFileName("dev_C", 1L))

        // Trigger gap resync repair on B -> MUST abort with ZERO local changes!
        var backupRuns = 0
        val report = devB.engine.repairSync(
            accessToken = token,
            createSafetyBackup = {
                backupRuns++
                "/backups/should_not_run_$backupRuns.json"
            }
        ).getOrThrow()

        assertEquals("Repair must abort before creating backup / wiping data", 0, backupRuns)
        assertNotNull("Abort reason must be reported in missingSegmentWarningAr", report.missingSegmentWarningAr)
        assertTrue(
            "Abort reason should mention dev_C or تعذر/إلغاء",
            report.missingSegmentWarningAr!!.contains("dev_C") ||
                report.missingSegmentWarningAr!!.contains("إلغاء") ||
                report.missingSegmentWarningAr!!.contains("تعذر")
        )
        assertNotNull("Previously applied sale_c_1 MUST NOT be wiped", devB.db.saleDao().getSaleById("sale_c_1"))
        assertNotNull("Local un-uploaded sale_b_local MUST remain intact", devB.db.saleDao().getSaleById("sale_b_local"))
        assertEquals(
            "applied_seq_dev_C must stay untouched when repair aborts",
            1L,
            devB.db.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_C", 0L)
        )
    }

    @Test
    fun gapResync_missingOwnUploadedSegment_abortsWithZeroLocalChangesAndShowsReason() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = seedStore(devA.db)
        devA.activeUserId = admin.id

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // A uploads seg 1 and seg 2, snapshots (coverage: dev_A = 2, dev_B = 0)
        makeCashSale(devA, admin, "sale_a_1", 1001L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        makeCashSale(devA, admin, "sale_a_2", 1002L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token, forceSnapshotAndGc = true).getOrThrow()

        // B creates sale_b_1 and uploads it as log_dev_B_1.msync (marked uploaded = 1 in outbox)
        makeCashSale(devB, admin, "sale_b_1", 2001L, 2.0)
        transport.hiddenFileNames.add(DriveProtocolCodec.logSegmentFileName("dev_A", 1L))
        devB.engine.syncNow(token).getOrThrow()
        assertEquals(1L, devB.db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L))
        assertEquals(0, devB.db.syncDao().countPendingOutbox())

        // Now hide B's own uploaded segment log_dev_B_1.msync (NOT in A's snapshot!)
        transport.hiddenFileNames.add(DriveProtocolCodec.logSegmentFileName("dev_B", 1L))

        var backupRuns = 0
        val report = devB.engine.repairSync(
            accessToken = token,
            createSafetyBackup = {
                backupRuns++
                "/backups/should_not_run_$backupRuns.json"
            }
        ).getOrThrow()

        assertEquals("Repair must abort before wiping data when own uploaded segment is missing", 0, backupRuns)
        assertNotNull("Abort reason must be reported", report.missingSegmentWarningAr)
        assertTrue(
            "Abort reason should mention dev_B",
            report.missingSegmentWarningAr!!.contains("dev_B")
        )
        assertNotNull("Own uploaded sale_b_1 MUST remain intact on B", devB.db.saleDao().getSaleById("sale_b_1"))
    }

    @Test
    fun gapResync_duplicatePostSnapshotSegment_firstCorruptSecondValid_succeedsAndSetsExactAppliedSeq() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = seedStore(devA.db)
        devA.activeUserId = admin.id

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // A uploads seg 1 & seg 2, snapshots (coverage: dev_A = 2)
        makeCashSale(devA, admin, "sale_a_1", 1001L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        makeCashSale(devA, admin, "sale_a_2", 1002L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token, forceSnapshotAndGc = true).getOrThrow()

        // A uploads post-snapshot seg 3 (sale_a_3)
        makeCashSale(devA, admin, "sale_a_3", 1003L, 2.0)
        devA.engine.syncNow(token).getOrThrow()

        // Inject a corrupt duplicate with the exact same name whose file ID sorts BEFORE the real file ID!
        val seg3Name = DriveProtocolCodec.logSegmentFileName("dev_A", 3L)
        val corruptDupFile = DriveSyncFile(
            id = "0000_corrupt_first_dup",
            name = seg3Name,
            modifiedTime = nowMs,
            size = 12L
        )
        transport.extraFiles.add(corruptDupFile to "CORRUPT_DATA".toByteArray(Charsets.UTF_8))

        // Hide seg 1 so B sees gap on A covered by snapshot (cov=2)
        transport.hiddenFileNames.add(DriveProtocolCodec.logSegmentFileName("dev_A", 1L))

        val report = devB.engine.repairSync(
            accessToken = token,
            createSafetyBackup = { "/backups/ok.json" }
        ).getOrThrow()

        assertNotNull("Expected gap resync message", report.missingSegmentWarningAr)
        assertNotNull("sale_a_1 from snapshot must be restored", devB.db.saleDao().getSaleById("sale_a_1"))
        assertNotNull("sale_a_2 from snapshot must be restored", devB.db.saleDao().getSaleById("sale_a_2"))
        assertNotNull(
            "sale_a_3 from second VALID duplicate MUST be restored even though first duplicate was corrupt",
            devB.db.saleDao().getSaleById("sale_a_3")
        )
        assertEquals(
            "applied_seq_dev_A must equal actually applied seq (3)",
            3L,
            devB.db.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_A", 0L)
        )
    }

    @Test
    fun gapResync_appliedSeqInflatedAboveRestoredCoverage_abortsInsteadOfUsingMaxOfOldValue() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = seedStore(devA.db)
        devA.activeUserId = admin.id

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        makeCashSale(devA, admin, "sale_a_1", 1001L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        makeCashSale(devA, admin, "sale_a_2", 1002L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token, forceSnapshotAndGc = true).getOrThrow()

        // Suppose B previously recorded applied_seq_dev_Z = 5 for a peer whose files won't be restored
        devB.db.syncDao().putStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_Z", 5L)
        transport.hiddenFileNames.add(DriveProtocolCodec.logSegmentFileName("dev_A", 1L))

        var backupRuns = 0
        val report = devB.engine.repairSync(
            accessToken = token,
            createSafetyBackup = {
                backupRuns++
                "/backups/no.json"
            }
        ).getOrThrow()

        assertEquals("Repair must abort when previously applied dev_Z seq 5 is missing", 0, backupRuns)
        assertNotNull(report.missingSegmentWarningAr)
        assertTrue(report.missingSegmentWarningAr!!.contains("dev_Z"))
    }

    @Test
    fun connectToExistingStore_useCloud_abortsOnCorruptPostSnapshot_andRestoresOwnPostSnapshotAndClearsStaleAppliedSeq() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = seedStore(devA.db)
        devA.activeUserId = admin.id

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        makeCashSale(devA, admin, "sale_a_1", 1001L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token, forceSnapshotAndGc = true).getOrThrow()
        makeCashSale(devA, admin, "sale_a_2", 1002L, 1.0)
        devA.engine.syncNow(token).getOrThrow()

        // Case 1: corrupt post-snapshot segment on Drive -> USE_CLOUD MUST abort without wiping B's local sale
        val seg2Name = DriveProtocolCodec.logSegmentFileName("dev_A", 2L)
        val realSeg2Id = transport.fileIdFor(token, seg2Name)!!
        val badSeg2 = DriveSyncFile(
            id = "0000_only_corrupt_seg2",
            name = seg2Name,
            modifiedTime = nowMs,
            size = 10L
        )
        transport.hiddenFileNames.add(seg2Name)
        transport.extraFiles.add(badSeg2 to "BAD_BYTES".toByteArray(Charsets.UTF_8))

        makeCashSale(devB, admin, "sale_b_existing", 2001L, 1.0)
        devB.db.syncDao().putStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_stale", 99L)

        val failRes = devB.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = { "/backups/b.json" }
        )
        assertTrue("USE_CLOUD must abort when a post-snapshot segment is corrupt across all copies", failRes.isFailure)
        assertNotNull("Local sale on B MUST survive failed USE_CLOUD connect", devB.db.saleDao().getSaleById("sale_b_existing"))

        // Case 2: unhide valid seg 2 alongside corrupt first duplicate -> USE_CLOUD succeeds, sets exact appliedSeq, clears stale key
        transport.hiddenFileNames.remove(seg2Name)
        val okRes = devB.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = { "/backups/b2.json" }
        )
        assertTrue("USE_CLOUD must succeed by trying all duplicates: ${okRes.exceptionOrNull()}", okRes.isSuccess)
        assertNotNull(devB.db.saleDao().getSaleById("sale_a_1"))
        assertNotNull(devB.db.saleDao().getSaleById("sale_a_2"))
        assertEquals(2L, devB.db.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_A", 0L))
        assertEquals(
            "Stale applied_seq key from before USE_CLOUD must be cleared",
            0L,
            devB.db.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_stale", 0L)
        )

        // Case 3: devA reconnects with USE_CLOUD -> MUST restore its own post-snapshot seg 2 (sale_a_2)!
        assertTrue("realSeg2Id sanity", realSeg2Id.isNotBlank())
        devA.keyStore.clear()
        val aReconnect = devA.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = { "/backups/a.json" },
            actor = admin
        )
        assertTrue("devA reconnect should succeed: ${aReconnect.exceptionOrNull()}", aReconnect.isSuccess)
        assertNotNull("devA's own post-snapshot sale_a_2 MUST be restored on USE_CLOUD reconnect", devA.db.saleDao().getSaleById("sale_a_2"))
    }

    @Test
    fun snapshotRequest_skewedClocks_ignoresClockComparisonAndUsesCoverageNumbers() = runBlocking {
        val devA = createNode("dev_A", "جهاز A", clockOffsetMs = 0L)
        // Requester B's clock is +5 HOURS ahead of owner A's clock!
        val devB = createNode("dev_B", "جهاز B", clockOffsetMs = 5L * 60L * 60L * 1000L)
        val admin = seedStore(devA.db)
        devA.activeUserId = admin.id

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // A uploads seg 1 and seg 2 (no snapshot covers them)
        makeCashSale(devA, admin, "sale_a_1", 1001L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        makeCashSale(devA, admin, "sale_a_2", 1002L, 1.0)
        devA.engine.syncNow(token).getOrThrow()

        // Hide seg 1 -> B requests snapshot with requestedAt = nowMs + 5h
        transport.hiddenFileNames.add(DriveProtocolCodec.logSegmentFileName("dev_A", 1L))
        val rB = devB.engine.syncNow(token).getOrThrow()
        assertNotNull(rB.missingSegmentWarningAr)

        // A syncs -> fulfills request ONCE (coverage becomes >= 2)
        nowMs += 5_000L
        val rA1 = devA.engine.syncNow(token).getOrThrow()
        assertTrue("Owner must fulfill snapshot request once", rA1.snapshotCreated)
        assertTrue(rA1.snapshotRequestFulfilled)

        // A syncs again while B's requestedAt is STILL +5h in the future -> MUST NOT re-snapshot!
        nowMs += 5_000L
        val rA2 = devA.engine.syncNow(token).getOrThrow()
        assertFalse(
            "Owner MUST NOT re-snapshot repeatedly just because peer clock is ahead",
            rA2.snapshotCreated
        )
        assertFalse(rA2.snapshotRequestFulfilled)

        // Restore seg 1 so B repairs cleanly first, then test requester clock -5 HOURS behind owner with a new gap
        transport.hiddenFileNames.remove(DriveProtocolCodec.logSegmentFileName("dev_A", 1L))
        devB.engine.repairSync(token, createSafetyBackup = { "/backups/r.json" }).getOrThrow()

        devB.clockOffsetMs = -5L * 60L * 60L * 1000L
        makeCashSale(devA, admin, "sale_a_3", 1003L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        makeCashSale(devA, admin, "sale_a_4", 1004L, 1.0)
        devA.engine.syncNow(token).getOrThrow()
        transport.hiddenFileNames.add(DriveProtocolCodec.logSegmentFileName("dev_A", 3L))

        val rB2 = devB.engine.syncNow(token).getOrThrow()
        assertNotNull(rB2.missingSegmentWarningAr)

        // A syncs -> MUST create snapshot even though B's requestedAt is -5h older than A's latestSnapshotTime!
        nowMs += 5_000L
        val rA3 = devA.engine.syncNow(token).getOrThrow()
        assertTrue(
            "Owner MUST fulfill request when snapshot coverage is insufficient even if peer clock is behind",
            rA3.snapshotCreated
        )
        assertTrue(rA3.snapshotRequestFulfilled)

        nowMs += 5_000L
        val rA4 = devA.engine.syncNow(token).getOrThrow()
        assertFalse(rA4.snapshotCreated)
    }
}
