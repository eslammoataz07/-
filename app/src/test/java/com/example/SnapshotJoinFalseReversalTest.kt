package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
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
 * اختبار يثبت ويمنع خطأ تسجيل قيود عكسية خاطئة (_rev_) بعد الانضمام من snapshot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SnapshotJoinFalseReversalTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_snap_false_rev"
    private val syncPassword = "Matgari#SnapRev!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_761_000_000_000L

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

    private fun createNode(id: String, name: String): DeviceNode {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)
        val ksPrefsName = "ks_snap_rev_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val ks = SyncKeyStore(app, ksPrefsName)
        var currentIndex = 0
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
            fullName = "المدير",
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

    private suspend fun setupABWithDeliveredCashAndCreditOrders(): Triple<DeviceNode, DeviceNode, UserEntity> {
        val devA = createNode("dev_snap_A", "جهاز A")
        val devB = createNode("dev_snap_B", "جهاز B")
        val admin = createAdminUser(devA.db)

        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر اللقطات"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "عام"))
        devA.db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة الرئيسية", type = AccountType.CASH_DRAWER.name, balance = 10_000.0, isDefault = true)
        )
        devA.db.accountDao().insertAccount(
            AccountEntity(id = "acc_bank", name = "حساب البنك", type = AccountType.BANK.name, balance = 5_000.0, isDefault = false)
        )
        devA.db.customerDao().insertCustomer(
            CustomerEntity(id = "cust_1", name = "أحمد عميل", phone = "01012345678", balance = 0.0, creditLimit = 5_000.0)
        )
        devA.db.productDao().insertProduct(
            ProductEntity(id = "prod_1", name = "سماعة", categoryId = "cat_1", buyPrice = 100.0, sellPrice = 200.0, currentStock = 20.0)
        )

        devA.engine.createNewStore(token, storeId, "متجر اللقطات", syncPassword, admin).getOrThrow()
        nowMs += 1_000L
        assertTrue(devB.engine.connectToExistingStore(token, syncPassword).getOrThrow() is ConnectToStoreResult.Connected)

        // Order 1: Cash delivery with actual shipping expense
        val cashOrderId = "ord_snap_cash"
        nowMs += 1_000L
        devA.repo.createOrder(
            order = OrderEntity(
                id = cashOrderId,
                customerId = "cust_1",
                customerName = "أحمد عميل",
                customerPhone = "01012345678",
                address = "القاهرة",
                itemsTotal = 400.0,
                shippingCost = 50.0,
                finalAmount = 450.0,
                paymentMethod = "عند الاستلام",
                paymentStatus = "UNPAID",
                createdAt = nowMs,
                updatedAt = nowMs
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_$cashOrderId",
                    orderId = cashOrderId,
                    productId = "prod_1",
                    productName = "سماعة",
                    unitPrice = 200.0,
                    buyCost = 100.0,
                    quantity = 2.0,
                    subtotal = 400.0
                )
            ),
            currentUser = admin
        )
        nowMs += 1_000L
        devA.repo.updateOrderStatus(
            orderId = cashOrderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = "acc_cash",
            actualShippingCost = 40.0,
            shippingExpenseAccountId = "acc_bank"
        )

        // Order 2: Credit delivery
        val creditOrderId = "ord_snap_credit"
        nowMs += 1_000L
        devA.repo.createOrder(
            order = OrderEntity(
                id = creditOrderId,
                customerId = "cust_1",
                customerName = "أحمد عميل",
                customerPhone = "01012345678",
                address = "الجيزة",
                itemsTotal = 400.0,
                shippingCost = 50.0,
                finalAmount = 450.0,
                paymentMethod = "آجل",
                paymentStatus = "UNPAID",
                createdAt = nowMs,
                updatedAt = nowMs
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_$creditOrderId",
                    orderId = creditOrderId,
                    productId = "prod_1",
                    productName = "سماعة",
                    unitPrice = 200.0,
                    buyCost = 100.0,
                    quantity = 2.0,
                    subtotal = 400.0
                )
            ),
            currentUser = admin
        )
        nowMs += 1_000L
        devA.repo.updateOrderStatus(
            orderId = creditOrderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = null
        )

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        return Triple(devA, devB, admin)
    }

    @Test
    fun snapshotJoin_afterPeerBSnapshotsOrdersDeliveredByA_zeroFalseReversalsAndExactBalances() = runBlocking {
        val (devA, devB, admin) = setupABWithDeliveredCashAndCreditOrders()

        // Sanity: A and B match before snapshot
        assertEquals(10_450.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
        assertEquals(4_960.0, devA.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
        assertEquals(450.0, devA.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)
        assertEquals(10_450.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
        assertEquals(4_960.0, devB.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
        assertEquals(450.0, devB.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)

        // Device B creates a snapshot containing orders originally delivered by A
        nowMs += 2_000L
        devB.engine.reuploadFullSnapshotAfterRestore(token, admin).getOrThrow()

        // Device C joins from B's snapshot
        val devC = createNode("dev_snap_C", "جهاز C")
        nowMs += 2_000L
        val joinRes = devC.engine.connectToExistingStore(token, syncPassword).getOrThrow()
        assertTrue("Expected Connected, got $joinRes", joinRes is ConnectToStoreResult.Connected)

        // C must have NO _rev_ transactions, NO _rev_ ledger entries, NO _rev_ expenses, NO conflicts
        val revTxIds = devC.db.accountDao().getAllTransactions().first().filter { "_rev_" in it.id }.map { it.id }
        val revClIds = devC.db.customerLedgerDao().getAllEntriesSync().filter { "_rev_" in it.id }.map { it.id }
        val revExpIds = devC.db.expenseDao().getAllExpenses().first().filter { "_rev_" in it.id }.map { it.id }
        val conflicts = devC.db.syncDao().getAllConflicts()

        assertTrue("Unexpected _rev_ financial transactions on C: $revTxIds", revTxIds.isEmpty())
        assertTrue("Unexpected _rev_ customer ledger entries on C: $revClIds", revClIds.isEmpty())
        assertTrue("Unexpected _rev_ expenses on C: $revExpIds", revExpIds.isEmpty())
        assertTrue("Unexpected conflicts on C: ${conflicts.map { it.id }}", conflicts.isEmpty())

        // Exact parity across A, B, and C
        assertEquals(10_450.0, devC.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
        assertEquals(4_960.0, devC.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
        assertEquals(450.0, devC.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)
        assertEquals(16.0, devC.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(40.0, devC.db.expenseDao().getTotalExpensesSync() ?: 0.0, 0.01)

        // Running "فحص وإصلاح الأرصدة" (recomputeAll) on A, B, and C must never reverse healthy movements
        for (node in listOf(devA, devB, devC)) {
            LedgerRecomputer(node.db).recomputeAll()
            assertTrue("${node.name}: no _rev_ tx after recomputeAll", node.db.accountDao().getAllTransactions().first().none { "_rev_" in it.id })
            assertTrue("${node.name}: no _rev_ cl after recomputeAll", node.db.customerLedgerDao().getAllEntriesSync().none { "_rev_" in it.id })
            assertTrue("${node.name}: no _rev_ exp after recomputeAll", node.db.expenseDao().getAllExpenses().first().none { "_rev_" in it.id })
            assertEquals(10_450.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
            assertEquals(4_960.0, node.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
            assertEquals(450.0, node.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)
        }
    }

    @Test
    fun exportFullSnapshotLines_exportsTrueOriginHlcAndCreatorDeviceForDeliveryMovements() = runBlocking {
        val (devA, devB, _) = setupABWithDeliveredCashAndCreditOrders()
        val snapHlc = HlcTimestamp(physicalMs = nowMs + 5_000L, counter = 1, deviceId = devB.id).encode()
        val lines = SyncLocalApplier(devB.db).exportFullSnapshotLines(devB.id, snapHlc)

        val expectedIds = listOf(
            SyncTableRegistry.TABLE_SALES to "sale_ord_ord_snap_cash",
            SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS to "tx_ord_del_ord_snap_cash",
            SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS to "tx_ord_ship_ord_snap_cash",
            SyncTableRegistry.TABLE_EXPENSES to "exp_ord_ship_ord_snap_cash",
            SyncTableRegistry.TABLE_SALES to "sale_ord_ord_snap_credit",
            SyncTableRegistry.TABLE_CUSTOMER_LEDGER to "cl_ord_del_ord_snap_credit"
        )
        for ((table, id) in expectedIds) {
            val line = lines.firstOrNull { it.table == table && it.id == id }
            assertNotNull("Expected snapshot line for $table:$id", line)
            assertEquals("Expected true creator devA for $table:$id", devA.id, line!!.deviceId)
            assertNotNull("Expected non-null originHlc for $table:$id", line.originHlc)
            assertEquals("Expected originHlc deviceId == devA for $table:$id", devA.id, HlcTimestamp.parse(line.originHlc!!)?.deviceId)
        }
    }

    @Test
    fun legacySnapshotWithoutOriginHlc_andRecomputeAll_zeroFalseReversalsAndExactBalances() = runBlocking {
        val (devA, devB, _) = setupABWithDeliveredCashAndCreditOrders()
        val snapHlc = HlcTimestamp(physicalMs = nowMs + 5_000L, counter = 1, deviceId = devB.id).encode()

        // Simulate an OLD snapshot already on Drive: delivery movements lack originHlc and carry exporter devB's deviceId
        val rawLines = SyncLocalApplier(devB.db).exportFullSnapshotLines(devB.id, snapHlc)
        val legacyLines = rawLines.map { line ->
            val isDeliveryMovement = (line.table == SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS && SyncLocalApplier.isOrderDeliveryTxId(line.id)) ||
                (line.table == SyncTableRegistry.TABLE_CUSTOMER_LEDGER && SyncLocalApplier.isOrderDeliveryLedgerId(line.id)) ||
                (line.table == SyncTableRegistry.TABLE_EXPENSES && SyncLocalApplier.isOrderShipExpenseId(line.id))
            if (isDeliveryMovement) line.copy(deviceId = devB.id, originHlc = null) else line
        }

        val devC = createNode("dev_snap_C_legacy", "جهاز C قديم")
        val recomputerC = LedgerRecomputer(devC.db)
        SyncLocalApplier(devC.db).replaceAllDataAtomicallyFromCloud(
            snapshotLines = legacyLines,
            deltaSegments = emptyList(),
            recomputeInTx = { recomputerC.recomputeAllInCurrentTransaction() }
        )
        // Also run "فحص وإصلاح الأرصدة" explicitly
        recomputerC.recomputeAll()

        assertTrue(devC.db.accountDao().getAllTransactions().first().none { "_rev_" in it.id })
        assertTrue(devC.db.customerLedgerDao().getAllEntriesSync().none { "_rev_" in it.id })
        assertTrue(devC.db.expenseDao().getAllExpenses().first().none { "_rev_" in it.id })
        assertTrue(devC.db.syncDao().getAllConflicts().isEmpty())

        assertEquals(devA.db.accountDao().getAccountById("acc_cash")!!.balance, devC.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
        assertEquals(devA.db.accountDao().getAccountById("acc_bank")!!.balance, devC.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
        assertEquals(devA.db.customerDao().getCustomerById("cust_1")!!.balance, devC.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)
        assertEquals(40.0, devC.db.expenseDao().getTotalExpensesSync() ?: 0.0, 0.01)
    }

    @Test
    fun legacyDeviceWithFalseRevEntries_detectedAsConflict_andAdminCanCorrectWithoutDeleting() = runBlocking {
        val (devA, _, admin) = setupABWithDeliveredCashAndCreditOrders()
        val cashOrderId = "ord_snap_cash"
        val creditOrderId = "ord_snap_credit"

        // Simulate false _rev_ rows left behind by the old buggy version (no dup_ord_del_meta and only 1 DELIVERED event)
        devA.db.accountDao().adjustAccountBalance("acc_cash", -450.0)
        devA.db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "tx_ord_del_rev_$cashOrderId",
                accountId = "acc_cash",
                type = TransactionType.ADJUSTMENT.name,
                amount = -450.0,
                referenceId = "sale_ord_$cashOrderId",
                referenceNumber = "INV-1",
                category = "تصحيح تسليم مكرر",
                paymentMethod = "تصحيح",
                notes = "قيد عكسي خاطئ قديم",
                userId = admin.id,
                date = nowMs
            )
        )
        devA.db.accountDao().adjustAccountBalance("acc_bank", 40.0)
        devA.db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "tx_ord_ship_rev_$cashOrderId",
                accountId = "acc_bank",
                type = TransactionType.ADJUSTMENT.name,
                amount = 40.0,
                referenceId = cashOrderId,
                referenceNumber = "ORD-1",
                category = "تصحيح تسليم مكرر",
                paymentMethod = "تصحيح",
                notes = "قيد عكسي خاطئ قديم",
                userId = admin.id,
                date = nowMs
            )
        )
        devA.db.expenseDao().insertExpense(
            ExpenseEntity(
                id = "exp_ord_ship_rev_$cashOrderId",
                category = "شحن طلبات",
                amount = -40.0,
                accountId = "acc_bank",
                accountName = "حساب البنك",
                notes = "قيد عكسي خاطئ قديم",
                userId = admin.id,
                date = nowMs,
                orderId = cashOrderId
            )
        )
        devA.repo.postCustomerEntry(
            customerId = "cust_1",
            type = CustomerLedgerType.ADJUSTMENT.name,
            debit = 0.0,
            credit = 450.0,
            refId = "sale_ord_$creditOrderId",
            refNumber = "INV-2",
            userId = admin.id,
            notes = "قيد عكسي خاطئ قديم",
            date = nowMs,
            id = "cl_ord_del_rev_$creditOrderId"
        )
        // Old stale false conflict
        devA.db.syncDao().upsertConflict(
            SyncConflictEntity(
                id = "${SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY}:$cashOrderId",
                type = SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY,
                entityType = SyncTableRegistry.TABLE_ORDERS,
                entityId = cashOrderId,
                titleAr = "تعارض تسليم مكرر قديم خاطئ",
                detailsAr = "تعارض قديم",
                createdAt = nowMs,
                resolved = false
            )
        )

        LedgerRecomputer(devA.db).recomputeAll()

        val cashConflict = devA.db.syncDao().getConflictById("${SyncConflictEntity.TYPE_FALSE_DUP_DELIVERY_REVERSAL}:$cashOrderId")
        val creditConflict = devA.db.syncDao().getConflictById("${SyncConflictEntity.TYPE_FALSE_DUP_DELIVERY_REVERSAL}:$creditOrderId")
        assertNotNull("Expected false reversal conflict for cash order", cashConflict)
        assertFalse(cashConflict!!.resolved)
        assertNotNull("Expected false reversal conflict for credit order", creditConflict)
        assertFalse(creditConflict!!.resolved)

        // Admin runs deterministic correction (no deletions!)
        devA.repo.correctFalseDuplicateDeliveryReversals(cashOrderId, admin)
        devA.repo.correctFalseDuplicateDeliveryReversals(creditOrderId, admin)

        // Original AND false _rev_ rows are preserved; deterministic _rev_corr_ rows are added
        assertNotNull(devA.db.accountDao().getTransactionById("tx_ord_del_rev_$cashOrderId"))
        assertNotNull(devA.db.accountDao().getTransactionById("tx_ord_del_rev_corr_$cashOrderId"))
        assertNotNull(devA.db.accountDao().getTransactionById("tx_ord_ship_rev_$cashOrderId"))
        assertNotNull(devA.db.accountDao().getTransactionById("tx_ord_ship_rev_corr_$cashOrderId"))
        assertNotNull(devA.db.expenseDao().getExpenseById("exp_ord_ship_rev_$cashOrderId"))
        assertNotNull(devA.db.expenseDao().getExpenseById("exp_ord_ship_rev_corr_$cashOrderId"))
        val custLedgerIds = devA.db.customerLedgerDao().getAllEntriesSync().map { it.id }.toSet()
        assertTrue("cl_ord_del_rev_$creditOrderId" in custLedgerIds)
        assertTrue("cl_ord_del_rev_corr_$creditOrderId" in custLedgerIds)

        // Exact balances & expenses restored
        assertEquals(10_450.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
        assertEquals(4_960.0, devA.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
        assertEquals(450.0, devA.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)
        assertEquals(40.0, devA.db.expenseDao().getTotalExpensesSync() ?: 0.0, 0.01)

        // Conflicts marked resolved
        assertTrue(devA.db.syncDao().getConflictById("${SyncConflictEntity.TYPE_FALSE_DUP_DELIVERY_REVERSAL}:$cashOrderId")!!.resolved)
        assertTrue(devA.db.syncDao().getConflictById("${SyncConflictEntity.TYPE_FALSE_DUP_DELIVERY_REVERSAL}:$creditOrderId")!!.resolved)
        assertTrue(devA.db.syncDao().getConflictById("${SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY}:$cashOrderId")!!.resolved)

        // Re-running recomputeAll is completely idempotent
        LedgerRecomputer(devA.db).recomputeAll()
        assertEquals(10_450.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
        assertEquals(4_960.0, devA.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
        assertEquals(450.0, devA.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)
        assertEquals(40.0, devA.db.expenseDao().getTotalExpensesSync() ?: 0.0, 0.01)
        assertTrue(devA.db.auditLogDao().getAllAuditLogsList().first().any { it.action == "تصحيح قيود عكسية خاطئة لتسليم طلب" })
    }

    @Test
    fun realDuplicateDelivery_afterOldSnapshotWithoutOriginHlc_doesNotReverseHealthyMovementMisTaggedAsExporter() = runBlocking {
        val (devA, devB, admin) = setupABWithDeliveredCashAndCreditOrders()
        val cashOrderId = "ord_snap_cash"
        val snapHlc = HlcTimestamp(physicalMs = nowMs + 5_000L, counter = 1, deviceId = devB.id).encode()

        // Legacy snapshot where devB exported devA's cash delivery movement without originHlc
        val rawLines = SyncLocalApplier(devB.db).exportFullSnapshotLines(devB.id, snapHlc)
        val legacyLines = rawLines.map { line ->
            val isDeliveryMovement = (line.table == SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS && SyncLocalApplier.isOrderDeliveryTxId(line.id)) ||
                (line.table == SyncTableRegistry.TABLE_EXPENSES && SyncLocalApplier.isOrderShipExpenseId(line.id))
            if (isDeliveryMovement) line.copy(deviceId = devB.id, originHlc = null) else line
        }

        val devC = createNode("dev_snap_C_real_dup", "جهاز C")
        val recomputerC = LedgerRecomputer(devC.db)
        SyncLocalApplier(devC.db).replaceAllDataAtomicallyFromCloud(
            snapshotLines = legacyLines,
            deltaSegments = emptyList(),
            recomputeInTx = { recomputerC.recomputeAllInCurrentTransaction() }
        )

        // Now a REAL duplicate delivery occurs on a DIFFERENT device D (dup_ord_del_meta names loser = dev_D, NOT devB)
        val loserDevId = "dev_snap_D_loser"
        val dupMetaJson = org.json.JSONObject().apply {
            put("orderId", cashOrderId)
            put("orderNumLabel", "1")
            put("winnerDeviceId", devA.id)
            put("loserDeviceId", loserDevId)
            put("winnerSaleId", "sale_ord_$cashOrderId")
            put("winnerInvoiceNumber", 1L)
            put("loserInvoiceNumber", 99L)
            put("winnerAccountName", "الخزينة الرئيسية")
            put("loserAccountName", "آجل/غير محدد")
        }
        devC.db.syncDao().putState(SyncStateEntity("dup_ord_del_meta:$cashOrderId", dupMetaJson.toString()))
        // Loser D posted a credit customer ledger entry
        devC.repo.postCustomerEntry(
            customerId = "cust_1",
            type = CustomerLedgerType.SALE.name,
            debit = 450.0,
            credit = 0.0,
            refId = "sale_ord_$cashOrderId",
            refNumber = "INV-1",
            userId = admin.id,
            notes = "تسليم خاسر من D",
            date = nowMs + 10_000L,
            id = "cl_ord_del_$cashOrderId"
        )
        val loserHlc = HlcTimestamp(physicalMs = nowMs + 10_000L, counter = 1, deviceId = loserDevId).encode()
        devC.db.syncDao().putState(
            SyncStateEntity(
                key = "${SyncLocalApplier.ORIGIN_META_PREFIX}${SyncTableRegistry.TABLE_CUSTOMER_LEDGER}:cl_ord_del_$cashOrderId",
                value = "$loserHlc|$loserDevId"
            )
        )

        recomputerC.recomputeAll()

        // Loser D's customer debt IS reversed, while A's healthy cash & shipping (mis-tagged as devB by old snapshot) are NOT reversed!
        assertNull("A's cash tx must NOT be reversed", devC.db.accountDao().getTransactionById("tx_ord_del_rev_$cashOrderId"))
        assertNull("A's shipping tx must NOT be reversed", devC.db.accountDao().getTransactionById("tx_ord_ship_rev_$cashOrderId"))
        assertNull("A's shipping exp must NOT be reversed", devC.db.expenseDao().getExpenseById("exp_ord_ship_rev_$cashOrderId"))
        assertTrue("D's losing customer debt MUST be reversed", devC.db.customerLedgerDao().getAllEntriesSync().any { it.id == "cl_ord_del_rev_$cashOrderId" })
        assertEquals(10_450.0, devC.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
        assertEquals(4_960.0, devC.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
        assertEquals(450.0, devC.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)
    }
}
