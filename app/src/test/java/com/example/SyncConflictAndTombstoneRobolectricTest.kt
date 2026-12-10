package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.EntityJsonCodec
import com.example.util.InvoiceNumbering
import com.example.util.SecurityUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * اختبارات شاملة لتعارضات الفهارس الفريدة (sales / returns / order_shipments)،
 * وسلامة الترقيم المحلي بعد السحب، وحماية Tombstones ضد التحديثات القديمة والأحدث
 * عبر جميع الجداول الأساسية (users / customers / products).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SyncConflictAndTombstoneRobolectricTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_conflict_tombstone_test"
    private val syncPassword = "Matgari#Conflict!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_765_000_000_000L

    private data class DeviceNode(
        val id: String,
        val name: String,
        var index: Int,
        var registeredAt: Long,
        val db: AppDatabase,
        val repo: StoreRepository,
        val keyStore: SyncKeyStore,
        val engine: SyncEngine
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun createNode(id: String, name: String, initialIndex: Int = 0): DeviceNode {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)
        val ksPrefsName = "ks_conflict_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val ks = SyncKeyStore(app, ksPrefsName)
        var currentIndex = initialIndex
        var currentRegAt = 0L
        var nodeRef: DeviceNode? = null
        val repo = StoreRepository(db = db, deviceIndexProvider = { currentIndex })
        val engine = SyncEngine(
            db = db,
            transport = transport,
            keyStore = ks,
            deviceIdProvider = { id },
            deviceNameProvider = { name },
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
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
        runBlocking { db.syncDao().setDeviceId(id) }
        return DeviceNode(id, name, currentIndex, currentRegAt, db, repo, ks, engine).also {
            nodeRef = it
        }
    }

    private suspend fun createAdminUser(db: AppDatabase, id: String = "user_admin"): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val admin = UserEntity(
            id = id,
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
        return admin
    }

    private suspend fun setupTwoSyncedPeers(): Triple<DeviceNode, DeviceNode, UserEntity> {
        val devA = createNode("dev_A", "جهاز أ", 0)
        val devB = createNode("dev_B", "جهاز ب", 0)
        val admin = createAdminUser(devA.db)

        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الاختبار"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "إلكترونيات"))
        devA.db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة", type = "CASH", balance = 10_000.0, isDefault = true)
        )
        devA.db.customerDao().insertCustomer(
            CustomerEntity(id = "cust_1", name = "أحمد محمود", phone = "01011112222", balance = 0.0, creditLimit = 50_000.0)
        )
        devA.db.productDao().insertProduct(
            ProductEntity(
                id = "prod_1",
                name = "سماعة بلوتوث",
                categoryId = "cat_1",
                buyPrice = 100.0,
                sellPrice = 200.0,
                currentStock = 20.0
            )
        )

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, admin).getOrThrow()
        nowMs += 1_000L
        val join = devB.engine.connectToExistingStore(token, syncPassword).getOrThrow()
        assertTrue(join is ConnectToStoreResult.Connected)
        return Triple(devA, devB, admin)
    }

    // =========================================================================
    // 1. Sales Unique-Index Conflict (Same deviceIndex = 0 Offline -> Sync)
    // =========================================================================

    @Test
    fun sales_sameDeviceIndexOffline_noDataLoss_deterministicNumbers_accurateBalances_idempotentReplay() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()

        // Force both devices to have the SAME deviceIndex = 0 while offline
        devA.index = 0
        devB.index = 0
        val repoA0 = StoreRepository(devA.db, deviceIndexProvider = { 0 })
        val repoB0 = StoreRepository(devB.db, deviceIndexProvider = { 0 })

        // Device A creates Sale A at t = nowMs + 1000 (OLDER -> keeps 1001)
        nowMs += 1_000L
        val saleATime = nowMs
        val saleA = repoA0.createSale(
            sale = SaleEntity(
                id = "sale_offline_A",
                invoiceNumber = 0L,
                customerId = "cust_1",
                customerName = "أحمد محمود",
                totalAmount = 600.0,
                finalAmount = 600.0,
                paidAmount = 400.0,
                remainingAmount = 200.0,
                paidAtSale = 400.0,
                creditAtSale = 200.0,
                paymentMethod = "نقدي",
                accountId = "acc_cash",
                userId = admin.id,
                createdAt = saleATime
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_offline_A",
                    saleId = "sale_offline_A",
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    quantity = 3.0,
                    unitPrice = 200.0,
                    buyCost = 100.0,
                    subtotal = 600.0
                )
            ),
            currentUser = admin
        )
        assertEquals(1001L, saleA.invoiceNumber)

        // Device B creates Sale B at t = nowMs + 2000 (NEWER -> also gets 1001 offline!)
        nowMs += 2_000L
        val saleBTime = nowMs
        val saleB = repoB0.createSale(
            sale = SaleEntity(
                id = "sale_offline_B",
                invoiceNumber = 0L,
                customerId = "cust_1",
                customerName = "أحمد محمود",
                totalAmount = 400.0,
                finalAmount = 400.0,
                paidAmount = 300.0,
                remainingAmount = 100.0,
                paidAtSale = 300.0,
                creditAtSale = 100.0,
                paymentMethod = "نقدي",
                accountId = "acc_cash",
                userId = admin.id,
                createdAt = saleBTime
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_offline_B",
                    saleId = "sale_offline_B",
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    quantity = 2.0,
                    unitPrice = 200.0,
                    buyCost = 100.0,
                    subtotal = 400.0
                )
            ),
            currentUser = admin
        )
        assertEquals(1001L, saleB.invoiceNumber)

        // Device B also creates a partial return referencing Sale B (#1001) BEFORE syncing
        nowMs += 500L
        repoB0.createSaleReturn(
            saleId = saleB.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    id = "ri_for_B",
                    returnId = "",
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    quantity = 1.0,
                    unitPrice = 200.0,
                    subtotal = 200.0,
                    saleItemId = "si_offline_B"
                )
            ),
            reason = "تبديل",
            refundAccountId = "acc_cash",
            currentUser = admin,
            refundMode = "CASH"
        )
        val retForSaleB = devB.db.returnDao().getReturnsForInvoice(saleB.id).first()
        assertEquals(1001L, retForSaleB.originalInvoiceNumber)

        // Sync both devices (A pushes, B pulls & pushes, A pulls)
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        nowMs += 1_000L
        devB.engine.syncNow(token).getOrThrow()
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()

        // 1) ZERO lost sales or sale_items on BOTH devices
        val salesOnA = devA.db.saleDao().getAllSales().first().associateBy { it.id }
        val salesOnB = devB.db.saleDao().getAllSales().first().associateBy { it.id }
        assertEquals(2, salesOnA.size)
        assertEquals(2, salesOnB.size)
        assertEquals(2, devA.db.saleDao().getAllSaleItemsSync().size)
        assertEquals(2, devB.db.saleDao().getAllSaleItemsSync().size)

        // 2) Older sale keeps 1001; newer sale has IDENTICAL unique replacement number on BOTH devices
        assertEquals(1001L, salesOnA["sale_offline_A"]!!.invoiceNumber)
        assertEquals(1001L, salesOnB["sale_offline_A"]!!.invoiceNumber)
        val renumberedBOnA = salesOnA["sale_offline_B"]!!.invoiceNumber
        val renumberedBOnB = salesOnB["sale_offline_B"]!!.invoiceNumber
        assertNotEquals(1001L, renumberedBOnA)
        assertEquals(renumberedBOnA, renumberedBOnB)
        // dev_B's resolved index is 1 -> replacement number should be D1-1001 (10_001_001)
        assertEquals(InvoiceNumbering.compose(1, 1001L), renumberedBOnA)

        // 3) Return's originalInvoiceNumber was updated to match renumbered Sale B on BOTH devices
        val retOnA = devA.db.returnDao().getReturnById(retForSaleB.id)!!
        val retOnB = devB.db.returnDao().getReturnById(retForSaleB.id)!!
        assertEquals(renumberedBOnA, retOnA.originalInvoiceNumber)
        assertEquals(renumberedBOnB, retOnB.originalInvoiceNumber)

        // 4) Stock & balances are 100% accurate on BOTH devices after LedgerRecomputer:
        // Initial stock = 20.0 - 3.0 (Sale A) - 2.0 (Sale B) + 1.0 (Return B) = 16.0
        assertEquals(16.0, devA.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(16.0, devB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)

        // Cash account: 10,000 + 400 (Sale A paid) + 300 (Sale B paid) - 100 (cash refund after 100 debt offset) = 10,600
        assertEquals(10_600.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
        assertEquals(10_600.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)

        // Customer debt: +200 (Sale A credit) + 100 (Sale B credit) - 100 (Return B debt offset) = 200
        assertEquals(200.0, devA.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)
        assertEquals(200.0, devB.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)

        // 5) Conflict logged with BOTH old and new numbers
        val conflictsB = devB.db.syncDao().getAllConflicts()
            .filter { it.type == SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT }
        assertTrue("يجب تسجيل تعارض رقم الفاتورة", conflictsB.isNotEmpty())
        val conflictDetails = conflictsB.first().detailsAr
        assertTrue(conflictDetails.contains("1001"))
        assertTrue(conflictDetails.contains(InvoiceNumbering.format(renumberedBOnB)))

        // 6) Idempotency: re-applying the conflicting sale line twice changes NOTHING
        val applierB = SyncLocalApplier(devB.db)
        val replayLine = SyncLogLine(
            table = SyncTableRegistry.TABLE_SALES,
            id = "sale_offline_A",
            op = "UPSERT",
            hlc = HlcTimestamp(saleATime, 0, "dev_A").encode(),
            deviceId = "dev_A",
            updatedAt = saleATime,
            payload = FullSyncCodec.encodeSale(saleA),
            originHlc = HlcTimestamp(saleATime, 0, "dev_A").encode()
        )
        val r1 = applierB.applyLinesChunked(
            lines = listOf(replayLine),
            sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 1L),
            deviceIndexByDeviceId = mapOf("dev_A" to 0, "dev_B" to 1)
        )
        val r2 = applierB.applyLinesChunked(
            lines = listOf(replayLine),
            sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 1L),
            deviceIndexByDeviceId = mapOf("dev_A" to 0, "dev_B" to 1)
        )
        assertEquals(0, r1.appliedCount)
        assertEquals(0, r2.appliedCount)
        assertEquals(2, devB.db.saleDao().getAllSales().first().size)
        assertEquals(conflictsB.size, devB.db.syncDao().getAllConflicts().count { it.type == SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT })
    }

    @Test
    fun sales_simultaneousPushBothDirections_exactSameNumbersAndConflictOnBothDevices() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()

        // Simulate both devices generating sale #1001 offline AND applying each other's raw #1001 lines
        // directly (worst-case concurrent upload before either device saw the other's segment).
        nowMs += 1_000L
        val tA = nowMs
        val saleA = SaleEntity(
            id = "sale_conc_A",
            invoiceNumber = 1001L,
            totalAmount = 200.0,
            finalAmount = 200.0,
            paidAmount = 200.0,
            paidAtSale = 200.0,
            accountId = "acc_cash",
            userId = admin.id,
            createdAt = tA
        )
        val saleItemA = SaleItemEntity(
            id = "si_conc_A",
            saleId = saleA.id,
            productId = "prod_1",
            productName = "سماعة بلوتوث",
            quantity = 1.0,
            unitPrice = 200.0,
            buyCost = 100.0,
            subtotal = 200.0
        )

        nowMs += 2_000L
        val tB = nowMs
        val saleB = SaleEntity(
            id = "sale_conc_B",
            invoiceNumber = 1001L,
            totalAmount = 400.0,
            finalAmount = 400.0,
            paidAmount = 400.0,
            paidAtSale = 400.0,
            accountId = "acc_cash",
            userId = admin.id,
            createdAt = tB
        )
        val saleItemB = SaleItemEntity(
            id = "si_conc_B",
            saleId = saleB.id,
            productId = "prod_1",
            productName = "سماعة بلوتوث",
            quantity = 2.0,
            unitPrice = 200.0,
            buyCost = 100.0,
            subtotal = 400.0
        )

        devA.db.saleDao().insertSaleIgnore(saleA)
        devA.db.saleDao().insertSaleItems(listOf(saleItemA))
        devB.db.saleDao().insertSaleIgnore(saleB)
        devB.db.saleDao().insertSaleItems(listOf(saleItemB))

        val indexMap = mapOf("dev_A" to 0, "dev_B" to 1)
        val lineA = SyncLogLine(
            table = SyncTableRegistry.TABLE_SALES,
            id = saleA.id,
            op = "UPSERT",
            hlc = HlcTimestamp(tA, 0, "dev_A").encode(),
            deviceId = "dev_A",
            updatedAt = tA,
            payload = FullSyncCodec.encodeSale(saleA),
            originHlc = HlcTimestamp(tA, 0, "dev_A").encode()
        )
        val lineItemA = SyncLogLine(
            table = SyncTableRegistry.TABLE_SALE_ITEMS,
            id = saleItemA.id,
            op = "UPSERT",
            hlc = HlcTimestamp(tA, 1, "dev_A").encode(),
            deviceId = "dev_A",
            updatedAt = tA,
            payload = FullSyncCodec.encodeSaleItem(saleItemA)
        )
        val lineB = SyncLogLine(
            table = SyncTableRegistry.TABLE_SALES,
            id = saleB.id,
            op = "UPSERT",
            hlc = HlcTimestamp(tB, 0, "dev_B").encode(),
            deviceId = "dev_B",
            updatedAt = tB,
            payload = FullSyncCodec.encodeSale(saleB),
            originHlc = HlcTimestamp(tB, 0, "dev_B").encode()
        )
        val lineItemB = SyncLogLine(
            table = SyncTableRegistry.TABLE_SALE_ITEMS,
            id = saleItemB.id,
            op = "UPSERT",
            hlc = HlcTimestamp(tB, 1, "dev_B").encode(),
            deviceId = "dev_B",
            updatedAt = tB,
            payload = FullSyncCodec.encodeSaleItem(saleItemB)
        )

        // Device A applies B's segment; Device B applies A's segment
        val applierA = SyncLocalApplier(devA.db)
        val applierB = SyncLocalApplier(devB.db)
        applierA.applyLinesChunked(listOf(lineB, lineItemB), sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_B", 1L), deviceIndexByDeviceId = indexMap)
        applierB.applyLinesChunked(listOf(lineA, lineItemA), sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 1L), deviceIndexByDeviceId = indexMap)

        // BOTH devices converge to the EXACT same invoiceNumbers & conflict ID!
        assertEquals(1001L, devA.db.saleDao().getSaleById(saleA.id)!!.invoiceNumber)
        assertEquals(1001L, devB.db.saleDao().getSaleById(saleA.id)!!.invoiceNumber)
        assertEquals(10_001_001L, devA.db.saleDao().getSaleById(saleB.id)!!.invoiceNumber)
        assertEquals(10_001_001L, devB.db.saleDao().getSaleById(saleB.id)!!.invoiceNumber)

        val confA = devA.db.syncDao().getAllConflicts().filter { it.type == SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT }
        val confB = devB.db.syncDao().getAllConflicts().filter { it.type == SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT }
        assertEquals(1, confA.size)
        assertEquals(1, confB.size)
        assertEquals(confA.first().id, confB.first().id)

        // Replay twice on both devices -> zero change
        applierA.applyLinesChunked(listOf(lineB, lineItemB), sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_B", 1L), deviceIndexByDeviceId = indexMap)
        applierB.applyLinesChunked(listOf(lineA, lineItemA), sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 1L), deviceIndexByDeviceId = indexMap)
        assertEquals(2, devA.db.saleDao().getAllSales().first().size)
        assertEquals(2, devB.db.saleDao().getAllSales().first().size)
        assertEquals(1, devA.db.syncDao().getAllConflicts().count { it.type == SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT })
        assertEquals(1, devB.db.syncDao().getAllConflicts().count { it.type == SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT })
    }

    // =========================================================================
    // 2. Returns Unique-Index Conflict (Same deviceIndex = 0 Offline -> Sync)
    // =========================================================================

    @Test
    fun returns_sameDeviceIndexOffline_noDataLoss_deterministicNumbers_accurateBalances_idempotentReplay() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()

        // Create two base sales and sync them to both devices first
        nowMs += 1_000L
        val sale1 = devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_base_1",
                totalAmount = 400.0,
                finalAmount = 400.0,
                paidAmount = 400.0,
                paidAtSale = 400.0,
                accountId = "acc_cash",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_base_1",
                    saleId = "sale_base_1",
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    quantity = 2.0,
                    unitPrice = 200.0,
                    buyCost = 100.0,
                    subtotal = 400.0
                )
            ),
            currentUser = admin
        )
        nowMs += 1_000L
        val sale2 = devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_base_2",
                totalAmount = 400.0,
                finalAmount = 400.0,
                paidAmount = 400.0,
                paidAtSale = 400.0,
                accountId = "acc_cash",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_base_2",
                    saleId = "sale_base_2",
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    quantity = 2.0,
                    unitPrice = 200.0,
                    buyCost = 100.0,
                    subtotal = 400.0
                )
            ),
            currentUser = admin
        )
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // Stock after 2 sales (qty 2 + 2) = 16.0; cash = 10,800.0
        assertEquals(16.0, devB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)

        // Force both offline repos to use deviceIndex = 0 so both issue return #8001
        val repoA0 = StoreRepository(devA.db, deviceIndexProvider = { 0 })
        val repoB0 = StoreRepository(devB.db, deviceIndexProvider = { 0 })

        nowMs += 1_000L
        repoA0.createSaleReturn(
            saleId = sale1.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    id = "ri_A_8001",
                    returnId = "",
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    quantity = 1.0,
                    unitPrice = 200.0,
                    subtotal = 200.0,
                    saleItemId = "si_base_1"
                )
            ),
            reason = "مرتجع جهاز أ",
            refundAccountId = "acc_cash",
            currentUser = admin,
            refundMode = "CASH"
        )
        val retA = devA.db.returnDao().getReturnsForInvoice(sale1.id).first()
        assertEquals(8001L, retA.returnNumber)

        // Ensure retB has a strictly newer createdAt timestamp
        Thread.sleep(15)
        nowMs += 2_000L
        repoB0.createSaleReturn(
            saleId = sale2.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    id = "ri_B_8001",
                    returnId = "",
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    quantity = 1.0,
                    unitPrice = 200.0,
                    subtotal = 200.0,
                    saleItemId = "si_base_2"
                )
            ),
            reason = "مرتجع جهاز ب",
            refundAccountId = "acc_cash",
            currentUser = admin,
            refundMode = "CASH"
        )
        val retB = devB.db.returnDao().getReturnsForInvoice(sale2.id).first()
        assertEquals(8001L, retB.returnNumber)

        // Sync A -> B -> A
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        nowMs += 1_000L
        devB.engine.syncNow(token).getOrThrow()
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()

        // Both returns & both return_items preserved on BOTH devices
        val retsA = devA.db.returnDao().getAllReturns().first().associateBy { it.id }
        val retsB = devB.db.returnDao().getAllReturns().first().associateBy { it.id }
        assertEquals(2, retsA.size)
        assertEquals(2, retsB.size)
        assertEquals(2, devA.db.returnDao().getAllReturnItemsSync().size)
        assertEquals(2, devB.db.returnDao().getAllReturnItemsSync().size)

        // Identical unique returnNumbers on both devices
        assertEquals(8001L, retsA[retA.id]!!.returnNumber)
        assertEquals(8001L, retsB[retA.id]!!.returnNumber)
        val newRetBNum = retsA[retB.id]!!.returnNumber
        assertNotEquals(8001L, newRetBNum)
        assertEquals(newRetBNum, retsB[retB.id]!!.returnNumber)
        assertEquals(InvoiceNumbering.compose(1, 8001L), newRetBNum)

        // Stock = 16 + 1 + 1 = 18.0; Cash = 10,800 - 200 - 200 = 10,400
        assertEquals(18.0, devA.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(18.0, devB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(10_400.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
        assertEquals(10_400.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)

        // Conflict logged on devB
        val retConflicts = devB.db.syncDao().getAllConflicts()
            .filter { it.type == SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT && it.entityType == SyncTableRegistry.TABLE_RETURNS }
        assertEquals(1, retConflicts.size)
        assertTrue(retConflicts.first().detailsAr.contains("8001"))
        assertTrue(retConflicts.first().detailsAr.contains(InvoiceNumbering.format(newRetBNum)))

        // Replay twice -> idempotent
        val applierB = SyncLocalApplier(devB.db)
        val replayRetLine = SyncLogLine(
            table = SyncTableRegistry.TABLE_RETURNS,
            id = retA.id,
            op = "UPSERT",
            hlc = HlcTimestamp(retA.createdAt, 0, "dev_A").encode(),
            deviceId = "dev_A",
            updatedAt = retA.createdAt,
            payload = FullSyncCodec.encodeReturn(retA),
            originHlc = HlcTimestamp(retA.createdAt, 0, "dev_A").encode()
        )
        assertEquals(0, applierB.applyLinesChunked(listOf(replayRetLine), sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 2L)).appliedCount)
        assertEquals(0, applierB.applyLinesChunked(listOf(replayRetLine), sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 2L)).appliedCount)
        assertEquals(2, devB.db.returnDao().getAllReturns().first().size)
    }

    // =========================================================================
    // 3. Order Shipments Unique-Index Conflict (Same orderId Offline -> Sync)
    // =========================================================================

    @Test
    fun orderShipments_sameOrderIdOffline_newerWins_orderItemsIntact_conflictLogged_idempotentReplay() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()

        // Create an order with items and sync to both devices
        nowMs += 1_000L
        val order = devA.repo.createOrder(
            order = OrderEntity(
                id = "ord_ship_1",
                customerName = "عميل شحن",
                customerPhone = "01055556666",
                address = "القاهرة",
                itemsTotal = 400.0,
                finalAmount = 400.0,
                status = OrderStatus.NEW.name,
                createdAt = nowMs
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_ship_1",
                    orderId = "ord_ship_1",
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    quantity = 2.0,
                    unitPrice = 200.0,
                    subtotal = 400.0
                )
            ),
            currentUser = admin
        )
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // Offline: dev_A creates older shipment, dev_B creates newer shipment for the SAME orderId with DIFFERENT UUIDs
        val olderTs = nowMs + 1_000L
        val newerTs = nowMs + 5_000L
        val shipA = ShipmentEntity(
            id = "ship_devA_older",
            orderId = order.id,
            shippingCompany = "شركة شحن أ (أقدم)",
            trackingNumber = "TRK-OLD-1",
            createdAt = olderTs,
            updatedAt = olderTs
        )
        val shipB = ShipmentEntity(
            id = "ship_devB_newer",
            orderId = order.id,
            shippingCompany = "شركة شحن ب (أحدث)",
            trackingNumber = "TRK-NEW-2",
            createdAt = newerTs,
            updatedAt = newerTs
        )
        devA.db.shipmentDao().insertShipmentIgnore(shipA)
        devB.db.shipmentDao().insertShipmentIgnore(shipB)

        val lineShipA = SyncLogLine(
            table = SyncTableRegistry.TABLE_ORDER_SHIPMENTS,
            id = shipA.id,
            op = "UPSERT",
            hlc = HlcTimestamp(olderTs, 0, "dev_A").encode(),
            deviceId = "dev_A",
            updatedAt = olderTs,
            payload = FullSyncCodec.encodeShipment(shipA),
            originHlc = HlcTimestamp(olderTs, 0, "dev_A").encode()
        )
        val lineShipB = SyncLogLine(
            table = SyncTableRegistry.TABLE_ORDER_SHIPMENTS,
            id = shipB.id,
            op = "UPSERT",
            hlc = HlcTimestamp(newerTs, 0, "dev_B").encode(),
            deviceId = "dev_B",
            updatedAt = newerTs,
            payload = FullSyncCodec.encodeShipment(shipB),
            originHlc = HlcTimestamp(newerTs, 0, "dev_B").encode()
        )

        val applierA = SyncLocalApplier(devA.db)
        val applierB = SyncLocalApplier(devB.db)

        // Cross-apply segments in opposite orders
        applierA.applyLinesChunked(listOf(lineShipB), sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_B", 1L))
        applierB.applyLinesChunked(listOf(lineShipA), sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 1L))

        // BOTH devices converge to the NEWER shipment (shipB)
        val winnerA = devA.db.shipmentDao().getShipmentForOrder(order.id)
        val winnerB = devB.db.shipmentDao().getShipmentForOrder(order.id)
        assertNotNull(winnerA)
        assertNotNull(winnerB)
        assertEquals(shipB.id, winnerA!!.id)
        assertEquals(shipB.id, winnerB!!.id)
        assertEquals("TRK-NEW-2", winnerA.trackingNumber)
        assertEquals("TRK-NEW-2", winnerB.trackingNumber)

        // Order & order_items completely intact (ZERO deleted)
        assertNotNull(devA.db.orderDao().getOrderById(order.id))
        assertNotNull(devB.db.orderDao().getOrderById(order.id))
        assertEquals(1, devA.db.orderDao().getItemsForOrderSync(order.id).size)
        assertEquals(1, devB.db.orderDao().getItemsForOrderSync(order.id).size)

        // Conflict logged on BOTH devices with identical ID
        val shipConfA = devA.db.syncDao().getAllConflicts().filter { it.type == SyncConflictEntity.TYPE_SHIPMENT_CONFLICT }
        val shipConfB = devB.db.syncDao().getAllConflicts().filter { it.type == SyncConflictEntity.TYPE_SHIPMENT_CONFLICT }
        assertEquals(1, shipConfA.size)
        assertEquals(1, shipConfB.size)
        assertEquals(shipConfA.first().id, shipConfB.first().id)

        // Replay twice -> 100% idempotent
        assertEquals(0, applierA.applyLinesChunked(listOf(lineShipB), sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_B", 1L)).appliedCount)
        assertEquals(0, applierB.applyLinesChunked(listOf(lineShipA), sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 1L)).appliedCount)
        assertEquals(1, devA.db.shipmentDao().getAllShipmentsSync().size)
        assertEquals(1, devB.db.shipmentDao().getAllShipmentsSync().size)
    }

    // =========================================================================
    // 4. Local Numbering Safety After Pull & Conflict Subrange Isolation
    // =========================================================================

    @Test
    fun localNumbering_neverCollidesWithPulledRecords_andConflictSubrangeDoesNotJumpNormalSequence() = runBlocking {
        val (devA, _, admin) = setupTwoSyncedPeers()

        // Insert a normal sale #1001 and a conflict-subrange sale #9_001_001 inside deviceIndex=0
        devA.db.saleDao().insertSaleIgnore(
            SaleEntity(id = "s_norm_1", invoiceNumber = 1001L, totalAmount = 100.0, finalAmount = 100.0, paidAmount = 100.0, paidAtSale = 100.0, userId = admin.id)
        )
        devA.db.saleDao().insertSaleIgnore(
            SaleEntity(id = "s_conf_1", invoiceNumber = InvoiceNumbering.conflictRangeStart(0) + 1001L, totalAmount = 100.0, finalAmount = 100.0, paidAmount = 100.0, paidAtSale = 100.0, userId = admin.id)
        )

        // Next normal sale issued locally on deviceIndex=0 MUST be 1002 (NOT 9_001_002!)
        val nextSale = devA.repo.createSale(
            sale = SaleEntity(
                id = "s_norm_2",
                totalAmount = 200.0,
                finalAmount = 200.0,
                paidAmount = 200.0,
                paidAtSale = 200.0,
                accountId = "acc_cash",
                userId = admin.id
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_norm_2",
                    saleId = "s_norm_2",
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    quantity = 1.0,
                    unitPrice = 200.0,
                    buyCost = 100.0,
                    subtotal = 200.0
                )
            ),
            currentUser = admin
        )
        assertEquals(1002L, nextSale.invoiceNumber)
        assertEquals(3, devA.db.saleDao().getAllSales().first().size)
    }

    // =========================================================================
    // 5. Master Table Tombstone vs Stale Update (users, customers, products)
    // =========================================================================

    @Test
    fun masterTombstone_newerDelete_neverResurrectedByOlderOfflineUpdate_usersCustomersProducts() = runBlocking {
        val (devA, devB, _) = setupTwoSyncedPeers()

        val baseTs = nowMs + 1_000L
        val olderUpdateTs = baseTs + 1_000L
        val newerDeleteTs = baseTs + 5_000L

        val salt = SecurityUtils.generateSalt()
        val user = UserEntity(
            id = "usr_tomb_1",
            username = "cashier_tomb",
            fullName = "كاشير مؤقت",
            role = UserRole.SALES.name,
            pinHash = SecurityUtils.hashPin("4829", salt),
            pinSalt = salt,
            isActive = true,
            updatedAt = baseTs,
            deviceId = "dev_A"
        )
        val customer = CustomerEntity(
            id = "cust_tomb_1",
            name = "عميل للحذف",
            phone = "01077778888",
            updatedAt = baseTs,
            deviceId = "dev_A"
        )
        val product = ProductEntity(
            id = "prod_tomb_1",
            name = "صنف للحذف",
            categoryId = "cat_1",
            buyPrice = 50.0,
            sellPrice = 80.0,
            updatedAt = baseTs,
            deviceId = "dev_A"
        )

        // Seed all 3 on both devices
        for (node in listOf(devA, devB)) {
            node.db.syncDao().setApplyingRemote(true)
            node.db.userDao().insertUser(user)
            node.db.customerDao().insertCustomer(customer)
            node.db.productDao().insertProduct(product)
            node.db.syncDao().setApplyingRemote(false)
        }

        // Device B performs NEWER delete at newerDeleteTs (creates tombstones)
        val applierA = SyncLocalApplier(devA.db)
        val applierB = SyncLocalApplier(devB.db)

        val deleteLinesFromB = listOf(
            SyncLogLine(SyncTableRegistry.TABLE_USERS, user.id, "DELETE", HlcTimestamp(newerDeleteTs, 0, "dev_B").encode(), "dev_B", newerDeleteTs, null),
            SyncLogLine(SyncTableRegistry.TABLE_CUSTOMERS, customer.id, "DELETE", HlcTimestamp(newerDeleteTs, 1, "dev_B").encode(), "dev_B", newerDeleteTs, null),
            SyncLogLine(SyncTableRegistry.TABLE_PRODUCTS, product.id, "DELETE", HlcTimestamp(newerDeleteTs, 2, "dev_B").encode(), "dev_B", newerDeleteTs, null)
        )
        // Apply deletes on devB itself (representing local delete) AND on devA
        applierB.applyLinesChunked(deleteLinesFromB, sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_B", 1L))

        // Device A offline creates OLDER updates at olderUpdateTs
        val olderUser = user.copy(fullName = "كاشير معدّل قديم", updatedAt = olderUpdateTs, deviceId = "dev_A")
        val olderCust = customer.copy(name = "عميل معدّل قديم", updatedAt = olderUpdateTs, deviceId = "dev_A")
        val olderProd = product.copy(name = "صنف معدّل قديم", sellPrice = 99.0, updatedAt = olderUpdateTs, deviceId = "dev_A")

        val olderUpdateLinesFromA = listOf(
            SyncLogLine(
                SyncTableRegistry.TABLE_USERS, user.id, "UPSERT",
                HlcTimestamp(olderUpdateTs, 0, "dev_A").encode(), "dev_A", olderUpdateTs,
                FullSyncCodec.encodeUserForSync(olderUser)
            ),
            SyncLogLine(
                SyncTableRegistry.TABLE_CUSTOMERS, customer.id, "UPSERT",
                HlcTimestamp(olderUpdateTs, 1, "dev_A").encode(), "dev_A", olderUpdateTs,
                EntityJsonCodec.encodeCustomer(olderCust, SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_CUSTOMERS]!!.excludedColumns)
            ),
            SyncLogLine(
                SyncTableRegistry.TABLE_PRODUCTS, product.id, "UPSERT",
                HlcTimestamp(olderUpdateTs, 2, "dev_A").encode(), "dev_A", olderUpdateTs,
                EntityJsonCodec.encodeProduct(olderProd, SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_PRODUCTS]!!.excludedColumns)
            )
        )

        // Direction 1: devB (has newer tombstones) receives devA's OLDER updates -> MUST REJECT ALL 3!
        val resB = applierB.applyLinesChunked(
            olderUpdateLinesFromA,
            sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 1L)
        )
        assertEquals(0, resB.appliedCount)
        assertEquals(3, resB.skippedCount)
        assertNull("المستخدم المحذوف لا يجب إحياؤه بتحديث أقدم", devB.db.userDao().getUserById(user.id))
        assertNull("العميل المحذوف لا يجب إحياؤه بتحديث أقدم", devB.db.customerDao().getCustomerById(customer.id))
        assertNull("الصنف المحذوف لا يجب إحياؤه بتحديث أقدم", devB.db.productDao().getProductById(product.id))
        assertNotNull(devB.db.syncDao().getTombstone(SyncTableRegistry.TABLE_USERS, user.id))
        assertNotNull(devB.db.syncDao().getTombstone(SyncTableRegistry.TABLE_CUSTOMERS, customer.id))
        assertNotNull(devB.db.syncDao().getTombstone(SyncTableRegistry.TABLE_PRODUCTS, product.id))

        // Direction 2: devA applies its own older edits then receives devB's NEWER deletes -> all 3 deleted!
        applierA.applyLinesChunked(olderUpdateLinesFromA, sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 1L))
        val resA = applierA.applyLinesChunked(deleteLinesFromB, sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_B", 1L))
        assertEquals(3, resA.appliedCount)
        assertNull(devA.db.userDao().getUserById(user.id))
        assertNull(devA.db.customerDao().getCustomerById(customer.id))
        assertNull(devA.db.productDao().getProductById(product.id))
    }

    // =========================================================================
    // 6. Master Table Older Tombstone vs Newer Update (users, customers, products)
    // =========================================================================

    @Test
    fun masterTombstone_olderDelete_vsNewerUpdate_deterministicWinAndConflictLogged_usersCustomersProducts() = runBlocking {
        val (devA, devB, _) = setupTwoSyncedPeers()

        val baseTs = nowMs + 1_000L
        val olderDeleteTs = baseTs + 1_000L
        val newerUpdateTs = baseTs + 6_000L

        val salt = SecurityUtils.generateSalt()
        val user = UserEntity(
            id = "usr_resurrect_1",
            username = "cashier_res",
            fullName = "كاشير أصلي",
            role = UserRole.SALES.name,
            pinHash = SecurityUtils.hashPin("9182", salt),
            pinSalt = salt,
            isActive = true,
            updatedAt = baseTs,
            deviceId = "dev_A"
        )
        val customer = CustomerEntity(
            id = "cust_resurrect_1",
            name = "عميل أصلي",
            phone = "01033334444",
            updatedAt = baseTs,
            deviceId = "dev_A"
        )
        val product = ProductEntity(
            id = "prod_resurrect_1",
            name = "صنف أصلي",
            categoryId = "cat_1",
            buyPrice = 40.0,
            sellPrice = 70.0,
            updatedAt = baseTs,
            deviceId = "dev_A"
        )

        for (node in listOf(devA, devB)) {
            node.db.syncDao().setApplyingRemote(true)
            node.db.userDao().insertUser(user)
            node.db.customerDao().insertCustomer(customer)
            node.db.productDao().insertProduct(product)
            node.db.syncDao().setApplyingRemote(false)
        }

        val applierA = SyncLocalApplier(devA.db)
        val applierB = SyncLocalApplier(devB.db)

        // Device A deletes all 3 at olderDeleteTs
        val olderDeleteLinesFromA = listOf(
            SyncLogLine(SyncTableRegistry.TABLE_USERS, user.id, "DELETE", HlcTimestamp(olderDeleteTs, 0, "dev_A").encode(), "dev_A", olderDeleteTs, null),
            SyncLogLine(SyncTableRegistry.TABLE_CUSTOMERS, customer.id, "DELETE", HlcTimestamp(olderDeleteTs, 1, "dev_A").encode(), "dev_A", olderDeleteTs, null),
            SyncLogLine(SyncTableRegistry.TABLE_PRODUCTS, product.id, "DELETE", HlcTimestamp(olderDeleteTs, 2, "dev_A").encode(), "dev_A", olderDeleteTs, null)
        )
        applierA.applyLinesChunked(olderDeleteLinesFromA, sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 1L))

        // Device B edits all 3 at newerUpdateTs
        val newerUser = user.copy(fullName = "كاشير محدّث أحدث", updatedAt = newerUpdateTs, deviceId = "dev_B")
        val newerCust = customer.copy(name = "عميل محدّث أحدث", updatedAt = newerUpdateTs, deviceId = "dev_B")
        val newerProd = product.copy(name = "صنف محدّث أحدث", sellPrice = 125.0, updatedAt = newerUpdateTs, deviceId = "dev_B")

        val newerUpdateLinesFromB = listOf(
            SyncLogLine(
                SyncTableRegistry.TABLE_USERS, user.id, "UPSERT",
                HlcTimestamp(newerUpdateTs, 0, "dev_B").encode(), "dev_B", newerUpdateTs,
                FullSyncCodec.encodeUserForSync(newerUser)
            ),
            SyncLogLine(
                SyncTableRegistry.TABLE_CUSTOMERS, customer.id, "UPSERT",
                HlcTimestamp(newerUpdateTs, 1, "dev_B").encode(), "dev_B", newerUpdateTs,
                EntityJsonCodec.encodeCustomer(newerCust, SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_CUSTOMERS]!!.excludedColumns)
            ),
            SyncLogLine(
                SyncTableRegistry.TABLE_PRODUCTS, product.id, "UPSERT",
                HlcTimestamp(newerUpdateTs, 2, "dev_B").encode(), "dev_B", newerUpdateTs,
                EntityJsonCodec.encodeProduct(newerProd, SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_PRODUCTS]!!.excludedColumns)
            )
        )
        applierB.applyLinesChunked(newerUpdateLinesFromB, sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_B", 1L))

        // Cross-sync:
        // 1) devA (has older tombstones) receives devB's NEWER updates -> newer updates win, tombstones removed, conflicts logged!
        val resA = applierA.applyLinesChunked(newerUpdateLinesFromB, sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_B", 1L))
        assertEquals(3, resA.appliedCount)

        // 2) devB (has newer live edits) receives devA's OLDER deletes -> deletes rejected, live rows kept, same conflicts logged!
        val resB = applierB.applyLinesChunked(olderDeleteLinesFromA, sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_A", 1L))
        assertEquals(0, resB.appliedCount)
        assertEquals(3, resB.skippedCount)

        // BOTH devices converge identically: all 3 live with newer values, zero tombstones, 3 identical conflicts!
        for (node in listOf(devA, devB)) {
            assertEquals("كاشير محدّث أحدث", node.db.userDao().getUserById(user.id)?.fullName)
            assertEquals("عميل محدّث أحدث", node.db.customerDao().getCustomerById(customer.id)?.name)
            assertEquals("صنف محدّث أحدث", node.db.productDao().getProductById(product.id)?.name)
            assertEquals(125.0, node.db.productDao().getProductById(product.id)!!.sellPrice, 0.001)

            assertNull(node.db.syncDao().getTombstone(SyncTableRegistry.TABLE_USERS, user.id))
            assertNull(node.db.syncDao().getTombstone(SyncTableRegistry.TABLE_CUSTOMERS, customer.id))
            assertNull(node.db.syncDao().getTombstone(SyncTableRegistry.TABLE_PRODUCTS, product.id))

            val conflicts = node.db.syncDao().getAllConflicts()
                .filter { it.type == SyncConflictEntity.TYPE_DELETE_UPDATE_CONFLICT }
            assertEquals(3, conflicts.size)
            assertEquals(
                setOf(SyncTableRegistry.TABLE_USERS, SyncTableRegistry.TABLE_CUSTOMERS, SyncTableRegistry.TABLE_PRODUCTS),
                conflicts.map { it.entityType }.toSet()
            )
        }
    }
}
