package com.example

import android.content.Context
import androidx.compose.ui.test.*
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.ui.screens.InvoiceDetailsDialog
import com.example.ui.screens.presentSyncConflict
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tasks2To5VerificationTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_tasks_2_to_5"
    private val syncPassword = "Matgari#Tasks2to5!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_760_900_000_000L

    private data class DeviceNode(
        val id: String,
        val name: String,
        var index: Int,
        var registeredAt: Long,
        val db: AppDatabase,
        val repo: StoreRepository,
        val keyStore: SyncKeyStore,
        val logStore: SyncLogStore,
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
        val ksPrefsName = "ks_t25_${id}_${UUID.randomUUID()}"
        val logPrefsName = "log_t25_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(logPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val ks = SyncKeyStore(app, ksPrefsName)
        val logStore = SyncLogStore(
            prefs = app.getSharedPreferences(logPrefsName, Context.MODE_PRIVATE),
            clock = { nowMs }
        )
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
            logStore = logStore,
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
        runBlocking { db.syncDao().setDeviceId(id) }
        return DeviceNode(id, name, currentIndex, currentRegAt, db, repo, ks, logStore, engine).also {
            nodeRef = it
        }
    }

    private suspend fun createUser(
        db: AppDatabase,
        id: String,
        role: UserRole,
        permissions: List<String> = if (role == UserRole.ADMIN) Permissions.getAllPermissions() else listOf(Permissions.POS_SELL, Permissions.ORDERS_MANAGE)
    ): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val user = UserEntity(
            id = id,
            username = id,
            fullName = if (role == UserRole.ADMIN) "المدير" else "موظف",
            role = role.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = permissions.joinToString(",")
        )
        db.userDao().insertUser(user)
        return user
    }

    private suspend fun setupTwoSyncedPeers(): Triple<DeviceNode, DeviceNode, UserEntity> {
        val devA = createNode("dev_t25_A", "جهاز A")
        val devB = createNode("dev_t25_B", "جهاز B")
        val admin = createUser(devA.db, "user_admin", UserRole.ADMIN)

        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الاختبار"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "عام"))
        devA.db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة الرئيسية", type = AccountType.CASH_DRAWER.name, balance = 10_000.0, isDefault = true)
        )
        devA.db.accountDao().insertAccount(
            AccountEntity(id = "acc_bank", name = "حساب البنك", type = AccountType.BANK.name, balance = 5_000.0, isDefault = false)
        )
        devA.db.customerDao().insertCustomer(
            CustomerEntity(id = "cust_1", name = "عميل اختبار", phone = "01012345678", balance = 0.0, creditLimit = 5_000.0)
        )
        devA.db.productDao().insertProduct(
            ProductEntity(id = "prod_1", name = "سماعة", categoryId = "cat_1", buyPrice = 100.0, sellPrice = 200.0, currentStock = 20.0)
        )

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, admin).getOrThrow()
        nowMs += 1_000L
        assertTrue(devB.engine.connectToExistingStore(token, syncPassword).getOrThrow() is ConnectToStoreResult.Connected)
        return Triple(devA, devB, admin)
    }

    private suspend fun createOrderAndSync(
        devA: DeviceNode,
        devB: DeviceNode,
        admin: UserEntity,
        orderId: String,
        paymentMethod: String,
        depositAmount: Double = 0.0
    ) {
        nowMs += 1_000L
        devA.repo.createOrder(
            order = OrderEntity(
                id = orderId,
                customerId = "cust_1",
                customerName = "عميل اختبار",
                customerPhone = "01012345678",
                address = "القاهرة",
                itemsTotal = 400.0,
                shippingCost = 50.0,
                finalAmount = 450.0,
                paymentMethod = paymentMethod,
                paymentStatus = "UNPAID",
                depositAmount = depositAmount,
                depositAccountId = if (depositAmount > 0.0) "acc_bank" else null,
                createdAt = nowMs,
                updatedAt = nowMs
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_$orderId",
                    orderId = orderId,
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
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
    }

    // =========================================================================
    // Task 2: Duplicate order delivery (Cash vs Credit + Shipping Expense)
    // =========================================================================

    @Test
    fun task2_duplicateDelivery_cashWinnerVsCreditLoserWithShipping_reconcilesIdenticallyBothOrders() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val orderId = "ord_dup_cash_win"
        createOrderAndSync(devA, devB, admin, orderId, paymentMethod = "عند الاستلام")

        // Dev A delivers FIRST (CASH -> older HLC wins!)
        nowMs += 1_000L
        devA.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = "acc_cash"
        )

        Thread.sleep(30L)

        // Dev B changes paymentMethod to آجل locally and delivers SECOND (CREDIT + actual shipping expense 50 from acc_bank)
        nowMs += 2_000L
        val ordB = devB.db.orderDao().getOrderById(orderId)!!
        devB.db.orderDao().updateOrder(ordB.copy(paymentMethod = "آجل"))
        devB.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = null,
            actualShippingCost = 50.0,
            shippingExpenseAccountId = "acc_bank"
        )

        // Sync A first, then B, then A pulls B's reverse-needed ops
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        for (node in listOf(devA, devB)) {
            val sale = node.db.saleDao().getSaleById("sale_ord_$orderId")!!
            assertEquals("عند الاستلام", sale.paymentMethod)
            assertEquals(450.0, sale.paidAmount, 0.01)
            assertEquals(0.0, sale.remainingAmount, 0.01)

            // Losing customer debt entry MUST be preserved AND reversed!
            val custEntries = node.db.customerLedgerDao().getLedgerForCustomerSync("cust_1")
            assertTrue("${node.name}: original debt kept", custEntries.any { it.id == "cl_ord_del_$orderId" })
            assertTrue("${node.name}: reverse debt posted", custEntries.any { it.id == "cl_ord_del_rev_$orderId" })
            assertEquals("${node.name}: customer balance nets to 0", 0.0, node.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)

            // Winning cash collection remains active (no reversal of tx_ord_del)
            assertNotNull(node.db.accountDao().getTransactionById("tx_ord_del_$orderId"))
            assertNull(node.db.accountDao().getTransactionById("tx_ord_del_rev_$orderId"))
            assertEquals("${node.name}: acc_cash has winner +450", 10_450.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)

            // Losing shipping expense MUST be preserved AND reversed!
            assertNotNull(node.db.accountDao().getTransactionById("tx_ord_ship_$orderId"))
            assertNotNull(node.db.accountDao().getTransactionById("tx_ord_ship_rev_$orderId"))
            assertNotNull(node.db.expenseDao().getExpenseById("exp_ord_ship_$orderId"))
            assertNotNull(node.db.expenseDao().getExpenseById("exp_ord_ship_rev_$orderId"))
            assertEquals("${node.name}: acc_bank restored to 5000", 5_000.0, node.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
            assertEquals("${node.name}: total expenses net to 0", 0.0, node.db.expenseDao().getTotalExpensesSync(), 0.01)

            // Conflict details mention the reversed entries
            val conflict = node.db.syncDao().getConflictById("${SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY}:$orderId")
            assertNotNull(conflict)
            assertTrue("${node.name}: conflict mentions debt reversal: ${conflict!!.detailsAr}", conflict.detailsAr.contains("مديونية"))
            assertTrue("${node.name}: conflict mentions shipping reversal: ${conflict.detailsAr}", conflict.detailsAr.contains("شحن"))
        }
    }

    @Test
    fun task2_duplicateDelivery_creditWinnerVsCashLoser_reversesCashCollectionIdentically() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val orderId = "ord_dup_credit_win"
        createOrderAndSync(devA, devB, admin, orderId, paymentMethod = "آجل")

        // Dev B delivers FIRST (CREDIT -> older HLC wins!)
        nowMs += 1_000L
        devB.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = null
        )

        Thread.sleep(30L)

        // Dev A changes paymentMethod to نقدي locally and delivers SECOND (CASH loser!)
        nowMs += 2_000L
        val ordA = devA.db.orderDao().getOrderById(orderId)!!
        devA.db.orderDao().updateOrder(ordA.copy(paymentMethod = "نقدي"))
        devA.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = "acc_cash"
        )

        // Sync B first, then A, then B
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        for (node in listOf(devA, devB)) {
            val sale = node.db.saleDao().getSaleById("sale_ord_$orderId")!!
            assertEquals("آجل", sale.paymentMethod)
            assertEquals(0.0, sale.paidAmount, 0.01)
            assertEquals(450.0, sale.remainingAmount, 0.01)

            // Losing cash collection reversed so acc_cash nets back to 10_000
            val delTx = node.db.accountDao().getTransactionById("tx_ord_del_$orderId")
            val delTxRev = node.db.accountDao().getTransactionById("tx_ord_del_rev_$orderId")
            val saleOrigin = node.db.syncDao().getStateValue("${SyncLocalApplier.ORIGIN_META_PREFIX}sales:sale_ord_$orderId")
            val txOrigin = node.db.syncDao().getStateValue("${SyncLocalApplier.ORIGIN_META_PREFIX}financial_transactions:tx_ord_del_$orderId")
            val dupMeta = node.db.syncDao().getStateValue("dup_ord_del_meta:$orderId")
            assertNotNull("${node.name}: tx_ord_del should exist", delTx)
            assertNotNull("${node.name}: tx_ord_del_rev missing! saleOrigin=$saleOrigin txOrigin=$txOrigin dupMeta=$dupMeta", delTxRev)
            assertEquals("${node.name}: acc_cash restored to 10000", 10_000.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)

            // Winning credit debt remains active (450 owed by customer)
            val custEntries = node.db.customerLedgerDao().getLedgerForCustomerSync("cust_1")
            assertTrue(custEntries.any { it.id == "cl_ord_del_$orderId" })
            assertFalse(custEntries.any { it.id == "cl_ord_del_rev_$orderId" })
            assertEquals("${node.name}: customer owes 450", 450.0, node.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)

            val conflict = node.db.syncDao().getConflictById("${SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY}:$orderId")
            assertNotNull(conflict)
            assertTrue("${node.name}: conflict mentions collection reversal: ${conflict!!.detailsAr}", conflict.detailsAr.contains("تحصيل"))
        }
    }

    // =========================================================================
    // Task 3: Double deposit refund (cash refund + customer credit simultaneously)
    // =========================================================================

    @Test
    fun task3_doubleDepositRefund_recordsConflict_andAdminCanKeepCashOrCredit() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val staff = createUser(devA.db, "user_staff", UserRole.SALES)
        val ordCashId = "ord_dbl_keep_cash"
        val ordCreditId = "ord_dbl_keep_credit"
        createOrderAndSync(devA, devB, admin, ordCashId, paymentMethod = "عند الاستلام", depositAmount = 100.0)
        createOrderAndSync(devA, devB, admin, ordCreditId, paymentMethod = "عند الاستلام", depositAmount = 100.0)

        // Order 1: A refunds cash, B converts to customer credit (offline!)
        nowMs += 1_000L
        devA.repo.updateOrderStatus(ordCashId, OrderStatus.CANCELLED, admin, cancelDepositAction = OrderDepositCancelAction.REFUND_CASH, cancelRefundAccountId = "acc_bank")
        devB.repo.updateOrderStatus(ordCashId, OrderStatus.CANCELLED, admin, cancelDepositAction = OrderDepositCancelAction.CUSTOMER_CREDIT)

        // Order 2: A refunds cash, B converts to customer credit (offline!)
        nowMs += 1_000L
        devA.repo.updateOrderStatus(ordCreditId, OrderStatus.CANCELLED, admin, cancelDepositAction = OrderDepositCancelAction.REFUND_CASH, cancelRefundAccountId = "acc_bank")
        devB.repo.updateOrderStatus(ordCreditId, OrderStatus.CANCELLED, admin, cancelDepositAction = OrderDepositCancelAction.CUSTOMER_CREDIT)

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        // Both conflicts must appear on both devices
        val c1 = devA.db.syncDao().getConflictById("${SyncConflictEntity.TYPE_ORDER_DOUBLE_DEPOSIT_REFUND}:$ordCashId")
        val c2 = devA.db.syncDao().getConflictById("${SyncConflictEntity.TYPE_ORDER_DOUBLE_DEPOSIT_REFUND}:$ordCreditId")
        assertNotNull(c1)
        assertNotNull(c2)
        assertFalse(c1!!.resolved)
        assertTrue(presentSyncConflict(c1).isCritical)

        // Non-admin must be rejected
        try {
            devA.repo.resolveDoubleDepositRefundConflict(ordCashId, keepRefundCash = true, currentUser = staff)
            fail("Non-admin must not resolve double deposit refund")
        } catch (_: SecurityException) {
            // expected
        }

        // Before resolution: acc_bank was refunded twice (5000 + 200 deposits - 200 refunds = 5000) and cust_1 has -200 credit!
        assertEquals(5_000.0, devA.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
        assertEquals(-200.0, devA.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)

        // Resolve Order 1: KEEP CASH REFUND -> reverse customer credit (cl_ord_dep_cr_corr_ord_dbl_keep_cash)
        devA.repo.resolveDoubleDepositRefundConflict(ordCashId, keepRefundCash = true, currentUser = admin)
        assertTrue(devA.db.syncDao().getConflictById(c1.id)!!.resolved)
        assertEquals(5_000.0, devA.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
        assertEquals(-100.0, devA.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)

        // Resolve Order 2: KEEP CUSTOMER CREDIT -> reverse cash refund (tx_ord_dep_ref_corr_ord_dbl_keep_credit)
        devA.repo.resolveDoubleDepositRefundConflict(ordCreditId, keepRefundCash = false, currentUser = admin)
        assertTrue(devA.db.syncDao().getConflictById(c2!!.id)!!.resolved)
        assertEquals(5_100.0, devA.db.accountDao().getAccountById("acc_bank")!!.balance, 0.01)
        assertEquals(-100.0, devA.db.customerDao().getCustomerById("cust_1")!!.balance, 0.01)

        // Original records remain untouched (no deletes)
        assertNotNull(devA.db.accountDao().getTransactionById("tx_ord_dep_ref_$ordCashId"))
        assertNotNull(devA.db.accountDao().getTransactionById("tx_ord_dep_ref_$ordCreditId"))
        assertNotNull(devA.db.accountDao().getTransactionById("tx_ord_dep_ref_corr_$ordCreditId"))
    }

    // =========================================================================
    // Task 4: Skip permanently corrupt sync segment (Admin only + cursor + logs)
    // =========================================================================

    @Test
    fun task4_skipCorruptSyncSegment_advancesCursor_logsAudit_andUnblocksNextSegment() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val staff = createUser(devA.db, "user_staff", UserRole.SALES)

        // Upload corrupt segment seq=1 for devB
        val keyBytes = devB.keyStore.loadKey()!!
        val meta = DriveProtocolCodec.decodeStoreMeta(
            transport.downloadFile(token, transport.listFiles(token, DriveProtocolCodec.STORE_META_FILE_NAME).files.first().id)
        )
        val corruptName = DriveProtocolCodec.logSegmentFileName(devB.id, 1L)
        val corruptEnc = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = "{not-valid-json-line\n".toByteArray(Charsets.UTF_8),
            keyVersion = meta.keyVersion,
            deviceId = devB.id,
            seq = 1L,
            payloadType = "LOG_SEGMENT"
        )
        transport.uploadFile(token, corruptName, DriveProtocolCodec.MIME_MSYNC, corruptEnc)
        devB.db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 1L)

        // Upload valid segment seq=2 on devB with a new category
        nowMs += 1_000L
        devB.db.categoryDao().insertCategory(CategoryEntity(id = "cat_after_corrupt", name = "قسم بعد الملف التالف"))
        devB.engine.syncNow(token).getOrThrow()

        // Device A syncs -> blocked by corrupt seq=1, cat_after_corrupt NOT pulled yet!
        val blockedReport = devA.engine.syncNow(token).getOrThrow()
        assertEquals(1, blockedReport.corruptFilesSkipped)
        assertNull(devA.db.categoryDao().getCategoryById("cat_after_corrupt"))
        val conflict = devA.db.syncDao().getConflictById("${SyncConflictEntity.TYPE_CORRUPT_SYNC_SEGMENT}:$corruptName")
        assertNotNull(conflict)
        assertFalse(conflict!!.resolved)

        // Non-admin rejected
        assertTrue(devA.engine.skipCorruptSegment(corruptName, staff).isFailure)

        // Admin skips corrupt file -> advances cursor to 1, logs to SyncLogStore + AuditLog, resolves conflict
        val newSeq = devA.engine.skipCorruptSegment(corruptName, admin).getOrThrow()
        assertEquals(1L, newSeq)
        assertTrue(devA.db.syncDao().getConflictById(conflict.id)!!.resolved)
        assertTrue(devA.logStore.getEntries().any { it.operation == "corrupt_segment_skipped_by_admin" && it.result.contains(corruptName) })
        assertTrue(devA.db.auditLogDao().getAllAuditLogsList().first().any { it.action == "تخطي ملف مزامنة تالف" && it.details.contains(corruptName) })

        // Corrupt file still exists on Drive (never deleted!)
        assertTrue(transport.listFiles(token, corruptName).files.any { it.name == corruptName })

        // Next sync pulls valid seq=2 cleanly!
        val unblockedReport = devA.engine.syncNow(token).getOrThrow()
        assertEquals(0, unblockedReport.corruptFilesSkipped)
        assertNotNull(devA.db.categoryDao().getCategoryById("cat_after_corrupt"))
    }

    // =========================================================================
    // Task 5: Void Sale UI button gated by SALES_VOID + deposit refund/credit dialog
    // =========================================================================

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun task5_invoiceDetailsDialog_voidButtonRespectsPermission_andShowsDepositChoices() = androidx.compose.ui.test.runComposeUiTest {
        val sale = SaleEntity(
            id = "sale_ord_ui_dep",
            invoiceNumber = 1001L,
            customerId = "cust_1",
            customerName = "عميل اختبار",
            totalAmount = 400.0,
            finalAmount = 400.0,
            paidAmount = 400.0,
            remainingAmount = 0.0,
            paymentMethod = "نقدي",
            accountId = "acc_cash",
            status = SaleStatus.COMPLETED.name
        )
        val order = OrderEntity(
            id = "ui_dep",
            orderNumber = 50L,
            customerId = "cust_1",
            customerName = "عميل اختبار",
            customerPhone = "01012345678",
            address = "القاهرة",
            itemsTotal = 400.0,
            finalAmount = 400.0,
            paymentMethod = "نقدي",
            status = OrderStatus.DELIVERED.name,
            saleId = sale.id,
            depositAmount = 100.0,
            depositAccountId = "acc_bank",
            depositTxId = "tx_dep_ui",
            depositResolution = "APPLIED"
        )
        val settings = StoreSettingsEntity(id = 1, storeName = "متجر الاختبار", currencySymbol = "ج.م")

        runBlocking {
            app.database.accountDao().insertAccount(
                AccountEntity(id = "acc_cash", name = "الخزينة", type = AccountType.CASH_DRAWER.name, balance = 1000.0, isDefault = true)
            )
            app.database.accountDao().insertAccount(
                AccountEntity(id = "acc_bank", name = "البنك", type = AccountType.BANK.name, balance = 2000.0, isDefault = false)
            )
            app.database.customerDao().insertCustomer(
                CustomerEntity(id = "cust_1", name = "عميل اختبار", phone = "01012345678", balance = 0.0)
            )
            app.database.saleDao().insertSale(sale)
            app.database.orderDao().insertOrder(order)
        }

        val vm = MainViewModel(app)
        // 1) User WITHOUT SALES_VOID should NOT see the button
        val cashierNoVoid = UserEntity(
            id = "u_no_void",
            username = "novoid",
            fullName = "كاشير",
            role = UserRole.SALES.name,
            pinCode = "",
            permissions = Permissions.POS_SELL
        )
        app.authManager.setCurrentUserForTesting(cashierNoVoid)

        setContent {
            InvoiceDetailsDialog(
                sale = sale,
                settings = settings,
                viewModel = vm,
                onDismiss = {}
            )
        }
        waitForIdle()
        onNodeWithTag("invoice_void_button").assertDoesNotExist()

        // 2) User WITH SALES_VOID sees button & clicking opens deposit options
        val adminWithVoid = UserEntity(
            id = "u_void",
            username = "admin",
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            pinCode = "",
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        app.authManager.setCurrentUserForTesting(adminWithVoid)
        waitForIdle()

        waitUntil(timeoutMillis = 5_000L) {
            onAllNodesWithTag("invoice_void_button").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("invoice_void_button").assertExists().performScrollTo().performClick()
        waitForIdle()

        onNodeWithTag("void_sale_dialog").assertIsDisplayed()
        waitUntil(timeoutMillis = 5_000L) {
            onAllNodesWithTag("void_sale_deposit_refund_cash").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("void_sale_deposit_refund_cash").performScrollTo().assertIsDisplayed()
        onNodeWithTag("void_sale_deposit_account_selector").performScrollTo().assertIsDisplayed()
        onNodeWithTag("void_sale_deposit_customer_credit").performScrollTo().assertIsDisplayed()
    }
}
