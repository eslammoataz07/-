package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.CloudSyncUiState
import com.example.cloud.LedgerRecomputer
import com.example.cloud.lan.LanRuntimeStatus
import com.example.cloud.lan.LanSyncCoordinator
import com.example.cloud.lan.LanSyncPrefs
import com.example.data.local.AppDatabase
import com.example.data.model.LanSyncLogEntity
import com.example.data.model.ProductEntity
import com.example.data.model.SaleEntity
import com.example.data.model.StockMovementEntity
import com.example.data.model.SyncConflictEntity
import com.example.data.model.SyncOutboxEntity
import com.example.ui.screens.ConflictActionTarget
import com.example.ui.screens.PosSyncMode
import com.example.ui.screens.computePosSyncDisplayState
import com.example.ui.screens.presentSyncConflict
import com.example.util.InvoiceNumbering
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SyncStatusAndConflictsTest {

    private lateinit var app: MatgariApp
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun linkedDriveState(
        isOnline: Boolean = true,
        isSyncing: Boolean = false,
        pendingChangesCount: Int = 0,
        lastSyncTimestampMillis: Long = 1000L,
        errorMessageAr: String? = null
    ) = CloudSyncUiState(
        isCurrentDeviceRegistered = true,
        isCloudDataDeleted = false,
        isOnline = isOnline,
        isSyncing = isSyncing,
        pendingChangesCount = pendingChangesCount,
        lastSyncTimestampMillis = lastSyncTimestampMillis,
        errorMessageAr = errorMessageAr
    )

    @Test
    fun posIndicator_notLinked_whenNoLanAndNoDrive() {
        val display = computePosSyncDisplayState(
            cloudState = CloudSyncUiState(),
            pendingOutboxCount = 0,
            lanStatus = LanRuntimeStatus(),
            isHubRunning = false,
            pendingLanCount = 0
        )
        assertEquals(PosSyncMode.NOT_LINKED, display.mode)
        assertEquals("بدون مزامنة", display.sourceLabelAr)
        assertFalse(display.canSyncNow)
    }

    @Test
    fun posIndicator_lanOnly_syncedPendingOfflineAndSyncing() {
        val synced = computePosSyncDisplayState(
            cloudState = CloudSyncUiState(),
            pendingOutboxCount = 0,
            lanStatus = LanRuntimeStatus(isPaired = true, hubReachable = true, lastSyncAtMs = 5000L),
            isHubRunning = false,
            pendingLanCount = 0
        )
        assertEquals(PosSyncMode.SYNCED, synced.mode)
        assertEquals("محلي", synced.sourceLabelAr)
        assertTrue(synced.canSyncNow)

        val pending = computePosSyncDisplayState(
            cloudState = CloudSyncUiState(),
            pendingOutboxCount = 0,
            lanStatus = LanRuntimeStatus(isPaired = true, hubReachable = true),
            isHubRunning = false,
            pendingLanCount = 3
        )
        assertEquals(PosSyncMode.PENDING, pending.mode)
        assertEquals(3, pending.pendingCount)
        assertTrue(pending.statusLabelAr.contains("3"))
        assertEquals("محلي", pending.sourceLabelAr)

        val offline = computePosSyncDisplayState(
            cloudState = CloudSyncUiState(),
            pendingOutboxCount = 0,
            lanStatus = LanRuntimeStatus(isPaired = true, hubReachable = false, lastErrorAr = "الرئيسي مقفول"),
            isHubRunning = false,
            pendingLanCount = 2
        )
        assertEquals(PosSyncMode.OFFLINE, offline.mode)
        assertEquals("أوفلاين", offline.statusLabelAr)
        assertEquals("الرئيسي مقفول", offline.lastErrorAr)

        val syncing = computePosSyncDisplayState(
            cloudState = CloudSyncUiState(),
            pendingOutboxCount = 0,
            lanStatus = LanRuntimeStatus(isPaired = true, isSyncing = true),
            isHubRunning = false,
            pendingLanCount = 1
        )
        assertEquals(PosSyncMode.SYNCING, syncing.mode)
        assertFalse(syncing.canSyncNow)

        val hubOnly = computePosSyncDisplayState(
            cloudState = CloudSyncUiState(),
            pendingOutboxCount = 0,
            lanStatus = LanRuntimeStatus(),
            isHubRunning = true,
            pendingLanCount = 0
        )
        assertEquals(PosSyncMode.SYNCED, hubOnly.mode)
        assertEquals("محلي", hubOnly.sourceLabelAr)
    }

    @Test
    fun posIndicator_driveOnly_andCombinedSources() {
        val driveSynced = computePosSyncDisplayState(
            cloudState = linkedDriveState(pendingChangesCount = 0),
            pendingOutboxCount = 0,
            lanStatus = LanRuntimeStatus(),
            isHubRunning = false,
            pendingLanCount = 0
        )
        assertEquals(PosSyncMode.SYNCED, driveSynced.mode)
        assertEquals("Drive", driveSynced.sourceLabelAr)

        val drivePending = computePosSyncDisplayState(
            cloudState = linkedDriveState(pendingChangesCount = 1),
            pendingOutboxCount = 4,
            lanStatus = LanRuntimeStatus(),
            isHubRunning = false,
            pendingLanCount = 0
        )
        assertEquals(PosSyncMode.PENDING, drivePending.mode)
        assertEquals(4, drivePending.pendingCount)
        assertEquals("Drive", drivePending.sourceLabelAr)

        val driveOffline = computePosSyncDisplayState(
            cloudState = linkedDriveState(isOnline = false),
            pendingOutboxCount = 2,
            lanStatus = LanRuntimeStatus(),
            isHubRunning = false,
            pendingLanCount = 0
        )
        assertEquals(PosSyncMode.OFFLINE, driveOffline.mode)
        assertEquals("Drive", driveOffline.sourceLabelAr)

        val bothOneUp = computePosSyncDisplayState(
            cloudState = linkedDriveState(isOnline = true, pendingChangesCount = 0),
            pendingOutboxCount = 2,
            lanStatus = LanRuntimeStatus(isPaired = true, hubReachable = false),
            isHubRunning = false,
            pendingLanCount = 5
        )
        assertEquals(PosSyncMode.PENDING, bothOneUp.mode)
        assertEquals("محلي + Drive", bothOneUp.sourceLabelAr)
        assertEquals(5, bothOneUp.pendingCount)

        val bothOffline = computePosSyncDisplayState(
            cloudState = linkedDriveState(isOnline = false),
            pendingOutboxCount = 2,
            lanStatus = LanRuntimeStatus(isPaired = true, hubReachable = false),
            isHubRunning = false,
            pendingLanCount = 5
        )
        assertEquals(PosSyncMode.OFFLINE, bothOffline.mode)
        assertEquals("محلي + Drive", bothOffline.sourceLabelAr)
    }

    @Test
    fun presentSyncConflict_producesPlainArabicAndCorrectActionTargets() {
        val negConflict = SyncConflictEntity(
            id = "neg:1",
            type = SyncConflictEntity.TYPE_NEGATIVE_STOCK,
            entityType = "products",
            entityId = "p1",
            titleAr = "مخزون سالب بعد دمج المزامنة: سكر أبيض",
            detailsAr = "أصبح رصيد الصنف «سكر أبيض» يساوي -1 بعد دمج عمليات الأجهزة. الفواتير المتسببة: فاتورة #01-0001. لم تُحذف أي فاتورة.",
            createdAt = 1000L
        )
        val negPres = presentSyncConflict(negConflict)
        assertTrue(negPres.isCritical)
        assertTrue(negPres.titleAr.contains("سكر أبيض"))
        assertTrue(negPres.whatHappenedAr.contains("#01-0001"))
        assertTrue(negPres.suggestionAr.contains("لا تُحذف"))
        assertEquals(ConflictActionTarget.INVENTORY, negPres.actionTarget)
        assertNotNull(negPres.actionLabelAr)

        val cases = listOf(
            SyncConflictEntity.TYPE_CREDIT_LIMIT_EXCEEDED to ConflictActionTarget.CUSTOMERS,
            SyncConflictEntity.TYPE_SALE_VOID_RETURN_CONFLICT to ConflictActionTarget.SALES,
            SyncConflictEntity.TYPE_PURCHASE_OVER_RETURN_CONFLICT to ConflictActionTarget.PURCHASES,
            SyncConflictEntity.TYPE_ORDER_CONCURRENT_EDIT to ConflictActionTarget.ORDERS,
            SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT to ConflictActionTarget.SALES,
            SyncConflictEntity.TYPE_DUPLICATE_USERNAME_CONFLICT to ConflictActionTarget.USERS,
            SyncConflictEntity.TYPE_MEDIA_LIMIT_CONFLICT to ConflictActionTarget.MEDIA,
            SyncConflictEntity.TYPE_CLOCK_SKEW to ConflictActionTarget.NONE,
            SyncConflictEntity.TYPE_DELETED_PRODUCT_SOLD to ConflictActionTarget.PRODUCTS
        )

        for ((type, expectedTarget) in cases) {
            val pres = presentSyncConflict(
                SyncConflictEntity(
                    id = "c_$type",
                    type = type,
                    entityType = "test",
                    entityId = "e1",
                    titleAr = "",
                    detailsAr = "",
                    createdAt = 1000L
                )
            )
            assertEquals("Unexpected target for $type", expectedTarget, pres.actionTarget)
            assertTrue("Empty explanation for $type", pres.whatHappenedAr.isNotBlank())
            assertTrue("Empty suggestion for $type", pres.suggestionAr.isNotBlank())
            assertFalse("Raw enum leaked in $type", pres.whatHappenedAr.contains("TYPE_"))
            assertFalse("Raw enum leaked in $type", pres.suggestionAr.contains("TYPE_"))
        }

        val clockPres = presentSyncConflict(
            SyncConflictEntity(
                id = "clock",
                type = SyncConflictEntity.TYPE_CLOCK_SKEW,
                entityType = "sync",
                entityId = "clock",
                titleAr = "",
                detailsAr = "",
                createdAt = 1000L
            )
        )
        assertNull(clockPres.actionLabelAr)

        val delUpdateProd = presentSyncConflict(
            SyncConflictEntity(
                id = "du_p",
                type = SyncConflictEntity.TYPE_DELETE_UPDATE_CONFLICT,
                entityType = "products",
                entityId = "p1",
                titleAr = "",
                detailsAr = "",
                createdAt = 1000L
            )
        )
        assertEquals(ConflictActionTarget.PRODUCTS, delUpdateProd.actionTarget)
    }

    @Test
    fun ledgerRecomputer_negativeStockConflictIncludesProductNameAndCausingInvoices_withoutDeletingSales() = runBlocking {
        val prod = ProductEntity(
            id = "prod_sugar",
            name = "سكر أبيض 1 كجم",
            currentStock = 1.0,
            sellPrice = 50.0,
            buyPrice = 30.0
        )
        db.productDao().insertProduct(prod)

        val invA = InvoiceNumbering.compose(deviceIndex = 0, seq = 1L)
        val invB = InvoiceNumbering.compose(deviceIndex = 1, seq = 1L)
        val saleA = SaleEntity(
            id = "sale_a",
            invoiceNumber = invA,
            totalAmount = 50.0,
            finalAmount = 50.0,
            paidAmount = 50.0,
            createdAt = 2000L
        )
        val saleB = SaleEntity(
            id = "sale_b",
            invoiceNumber = invB,
            totalAmount = 50.0,
            finalAmount = 50.0,
            paidAmount = 50.0,
            createdAt = 2100L
        )
        db.saleDao().insertSale(saleA)
        db.saleDao().insertSale(saleB)

        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "mv_open",
                productId = prod.id,
                productName = prod.name,
                type = "OPENING",
                quantityChange = 1.0,
                remainingStockAfter = 1.0,
                date = 1000L
            )
        )
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "mv_sale_a",
                productId = prod.id,
                productName = prod.name,
                type = "SALE",
                quantityChange = -1.0,
                remainingStockAfter = 0.0,
                referenceId = saleA.id,
                referenceNumber = InvoiceNumbering.format(invA),
                date = 2000L
            )
        )
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "mv_sale_b",
                productId = prod.id,
                productName = prod.name,
                type = "SALE",
                quantityChange = -1.0,
                remainingStockAfter = -1.0,
                referenceId = saleB.id,
                referenceNumber = InvoiceNumbering.format(invB),
                date = 2100L
            )
        )

        LedgerRecomputer(db).recomputeAll()

        // No sales deleted automatically
        val allSales = db.saleDao().getAllSales().first()
        assertEquals(2, allSales.size)

        // Derived stock is -1.0
        assertEquals(-1.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)

        // Negative stock conflict includes product name and formatted causing invoice number
        val conflicts = db.syncDao().getUnresolvedConflicts()
        val neg = conflicts.firstOrNull {
            it.type == SyncConflictEntity.TYPE_NEGATIVE_STOCK && it.entityId == prod.id
        }
        assertNotNull("يجب إنشاء تنبيه مخزون سالب", neg)
        assertTrue(neg!!.titleAr.contains(prod.name))
        assertTrue(neg.detailsAr.contains(prod.name))
        assertTrue(
            "يجب ذكر رقم الفاتورة المتسببة في تفاصيل التنبيه: ${neg.detailsAr}",
            neg.detailsAr.contains("فاتورة #${InvoiceNumbering.format(invB)}")
        )
        assertTrue(neg.detailsAr.contains("لم تُحذف أي فاتورة"))
    }

    @Test
    fun lightCountFlows_andAllConflictsOrdering_andLanRuntimeStatusRefresh() = runBlocking {
        // Sync outbox pending count Flow
        assertEquals(0, db.syncDao().observePendingOutboxCount().first())
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO sync_outbox (tableName, entityId, opType, createdAt, uploaded) VALUES ('products','p1','UPSERT',100,0)"
        )
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO sync_outbox (tableName, entityId, opType, createdAt, uploaded) VALUES ('products','p2','UPSERT',101,1)"
        )
        assertEquals(1, db.syncDao().observePendingOutboxCount().first())

        // All conflicts ordering: unresolved before resolved
        db.syncDao().upsertConflict(
            SyncConflictEntity(
                id = "c_resolved",
                type = SyncConflictEntity.TYPE_CLOCK_SKEW,
                entityType = "sync",
                entityId = "c1",
                titleAr = "قديم محلول",
                detailsAr = "",
                createdAt = 5000L,
                resolved = true
            )
        )
        db.syncDao().upsertConflict(
            SyncConflictEntity(
                id = "c_open",
                type = SyncConflictEntity.TYPE_NEGATIVE_STOCK,
                entityType = "products",
                entityId = "p1",
                titleAr = "مفتوح",
                detailsAr = "",
                createdAt = 1000L,
                resolved = false
            )
        )
        val ordered = db.syncDao().observeAllConflicts().first()
        assertEquals(2, ordered.size)
        assertEquals("c_open", ordered[0].id)
        assertEquals("c_resolved", ordered[1].id)

        // LAN pending count + runtimeStatus refresh
        val prefs = LanSyncPrefs(app, "test_lan_prefs_${UUID.randomUUID()}")
        val coordinator = LanSyncCoordinator(
            db = db,
            prefs = prefs,
            deviceIdProvider = { "peer_1" },
            deviceNameProvider = { "كاشير" },
            deviceIndexProvider = { 1 },
            onDeviceIndexAssigned = {}
        )
        assertFalse(coordinator.runtimeStatus.value.isPaired)
        prefs.pairedHubId = "hub_1"
        prefs.pairedPeerToken = "tok_1"
        prefs.pairedHubFingerprint = "fp_1"
        prefs.lastLocalPeerUploadedSeq = 1L
        coordinator.refreshRuntimeStatus()
        assertTrue(coordinator.runtimeStatus.value.isPaired)

        db.lanSyncDao().insertLogIgnore(
            LanSyncLogEntity(
                eventKey = "e1",
                originDeviceId = "peer_1",
                originSeq = 1L,
                lineJson = "{}",
                createdAt = 100L
            )
        )
        db.lanSyncDao().insertLogIgnore(
            LanSyncLogEntity(
                eventKey = "e2",
                originDeviceId = "peer_1",
                originSeq = 2L,
                lineJson = "{}",
                createdAt = 101L
            )
        )
        db.lanSyncDao().insertLogIgnore(
            LanSyncLogEntity(
                eventKey = "e3",
                originDeviceId = "hub_1",
                originSeq = 1L,
                lineJson = "{}",
                createdAt = 102L
            )
        )
        // seq 1 already uploaded, seq 2 pending from peer_1, seq 3 from hub_1 ignored
        assertEquals(1, coordinator.observeLocalPendingPushCount().first())

        prefs.clearPairing()
        coordinator.refreshRuntimeStatus()
        assertFalse(coordinator.runtimeStatus.value.isPaired)
    }
}
