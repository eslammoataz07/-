package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.IntegrityChecker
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

/**
 * اختبارات إلغاء فاتورة بيع مرتبطة بأوردر عربونه APPLIED:
 * 1) عربون جزئي + رد العربون نقداً (ومزامنة بين جهازين بدون تعارض ORDER_CANCEL_DELIVER_CONFLICT)
 * 2) عربون جزئي + تحويل العربون رصيداً للعميل (ومزامنة بين جهازين)
 * 3) عربون بكامل المبلغ + رد العربون نقداً (بدون عكس مزدوج عبر fallback)
 * 4) عربون بكامل المبلغ + تحويل العربون رصيداً للعميل (بدون عكس مزدوج عبر fallback)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoidSaleOrderDepositTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_void_sale_order_deposit"
    private val syncPassword = "Matgari#VoidDeposit!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_760_600_000_000L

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
        val ksPrefsName = "ks_vsod_${id}_${UUID.randomUUID()}"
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

    private suspend fun createAdmin(db: AppDatabase, id: String = "user_admin"): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val user = UserEntity(
            id = id,
            username = id,
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        db.userDao().insertUser(user)
        return user
    }

    private suspend fun setupTwoSyncedPeers(): Triple<DeviceNode, DeviceNode, UserEntity> {
        val devA = createNode("dev_vsod_A", "جهاز A")
        val devB = createNode("dev_vsod_B", "جهاز B")
        val admin = createAdmin(devA.db)

        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الاختبار"))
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
            ProductEntity(id = "prod_1", name = "سماعة", categoryId = "cat_1", buyPrice = 100.0, sellPrice = 150.0, currentStock = 20.0)
        )

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, admin).getOrThrow()
        nowMs += 1_000L
        assertTrue(devB.engine.connectToExistingStore(token, syncPassword).getOrThrow() is ConnectToStoreResult.Connected)
        return Triple(devA, devB, admin)
    }

    private suspend fun createDeliverAndSyncOrder(
        devA: DeviceNode,
        devB: DeviceNode,
        admin: UserEntity,
        orderId: String,
        depositAmount: Double
    ): String {
        nowMs += 1_000L
        devA.repo.createOrder(
            order = OrderEntity(
                id = orderId,
                customerId = "cust_1",
                customerName = "أحمد عميل",
                customerPhone = "01012345678",
                address = "القاهرة",
                itemsTotal = 300.0,
                shippingCost = 50.0,
                finalAmount = 350.0,
                paymentMethod = "عند الاستلام",
                paymentStatus = "UNPAID",
                depositAmount = depositAmount,
                depositAccountId = "acc_bank",
                createdAt = nowMs,
                updatedAt = nowMs
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_$orderId",
                    orderId = orderId,
                    productId = "prod_1",
                    productName = "سماعة",
                    unitPrice = 150.0,
                    buyCost = 100.0,
                    quantity = 2.0,
                    subtotal = 300.0
                )
            ),
            currentUser = admin
        )

        nowMs += 1_000L
        devA.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = "acc_cash"
        )

        val deliveredOrder = devA.db.orderDao().getOrderById(orderId)!!
        assertEquals(OrderStatus.DELIVERED.name, deliveredOrder.status)
        assertEquals("APPLIED", deliveredOrder.depositResolution)
        assertEquals(18.0, devA.db.productDao().getProductById("prod_1")!!.currentStock, 0.0001)

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        return deliveredOrder.saleId!!
    }

    @Test
    fun partialDeposit_voidSale_refundCash_reversesDepositAndDeliveryPaymentAndCancelsOrder() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val orderId = "ord_partial_refund"
        val saleId = createDeliverAndSyncOrder(devA, devB, admin, orderId, depositAmount = 100.0)

        assertEquals(5_100.0, devA.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
        assertEquals(10_250.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)

        nowMs += 1_000L
        val msg = devA.repo.voidSale(
            saleId = saleId,
            reason = "إلغاء بعد التسليم",
            currentUser = admin,
            depositAction = OrderDepositCancelAction.REFUND_CASH
        )
        assertTrue("Expected deposit refund notice in message: $msg", msg.contains("100.0"))

        // Sync A -> B -> A so LedgerRecomputer runs with both DELIVERED, CANCELLED, and SALE_VOID
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val conflictId = "${SyncConflictEntity.TYPE_ORDER_CANCEL_DELIVER_CONFLICT}:$orderId"
        for (node in listOf(devA, devB)) {
            val sale = node.db.saleDao().getSaleById(saleId)!!
            val order = node.db.orderDao().getOrderById(orderId)!!
            assertEquals("Sale must be VOIDED on ${node.name}", SaleStatus.VOIDED.name, sale.status)
            assertEquals("Order must be CANCELLED on ${node.name}", OrderStatus.CANCELLED.name, order.status)
            assertEquals("REFUNDED", order.depositResolution)
            assertEquals("REFUNDED", order.paymentStatus)
            assertEquals(saleId, order.saleId)

            val refundTx = node.db.accountDao().getTransactionById("tx_ord_dep_ref_$orderId")
            assertNotNull("Expected deterministic deposit refund tx on ${node.name}", refundTx)
            assertEquals(100.0, refundTx!!.amount, 0.001)
            assertEquals("acc_bank", refundTx.accountId)
            assertEquals(TransactionType.SALE_RETURN_REFUND.name, refundTx.type)
            assertNull("Must not insert fallback void tx on ${node.name}", node.db.accountDao().getTransactionById("tx_void_sale_${saleId}_fallback"))

            assertEquals("acc_bank must return to 5000 on ${node.name}", 5_000.0, node.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
            assertEquals("acc_cash must return to 10000 on ${node.name}", 10_000.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
            assertEquals("Customer balance must stay 0 on ${node.name}", 0.0, node.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
            assertEquals("Stock must return to 20 on ${node.name}", 20.0, node.db.productDao().getProductById("prod_1")!!.currentStock, 0.0001)
            assertNull("No false ORDER_CANCEL_DELIVER_CONFLICT on ${node.name}", node.db.syncDao().getConflictById(conflictId))
            assertTrue("Integrity check must pass on ${node.name}", IntegrityChecker(node.db).checkAll().isEmpty())
        }
    }

    @Test
    fun partialDeposit_voidSale_customerCredit_reversesDeliveryCashAndCreditsDeposit() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val orderId = "ord_partial_credit"
        val saleId = createDeliverAndSyncOrder(devA, devB, admin, orderId, depositAmount = 100.0)

        nowMs += 1_000L
        val msg = devA.repo.voidSale(
            saleId = saleId,
            reason = "تحويل العربون رصيد",
            currentUser = admin,
            depositAction = OrderDepositCancelAction.CUSTOMER_CREDIT
        )
        assertTrue("Expected deposit credit notice in message: $msg", msg.contains("100.0"))

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val conflictId = "${SyncConflictEntity.TYPE_ORDER_CANCEL_DELIVER_CONFLICT}:$orderId"
        for (node in listOf(devA, devB)) {
            val sale = node.db.saleDao().getSaleById(saleId)!!
            val order = node.db.orderDao().getOrderById(orderId)!!
            assertEquals(SaleStatus.VOIDED.name, sale.status)
            assertEquals(OrderStatus.CANCELLED.name, order.status)
            assertEquals("CREDITED", order.depositResolution)
            assertEquals("CREDITED", order.paymentStatus)

            val creditEntry = node.db.customerLedgerDao().getLedgerForCustomerSync("cust_1")
                .firstOrNull { it.id == "cl_ord_dep_cr_$orderId" }
            assertNotNull("Expected deterministic deposit credit entry on ${node.name}", creditEntry)
            assertEquals(100.0, creditEntry!!.credit, 0.001)
            assertEquals(0.0, creditEntry.debit, 0.001)
            assertNull(node.db.accountDao().getTransactionById("tx_ord_dep_ref_$orderId"))
            assertNull(node.db.accountDao().getTransactionById("tx_void_sale_${saleId}_fallback"))

            // Deposit stays in acc_bank; remaining 250 delivery payment reversed from acc_cash
            assertEquals(5_100.0, node.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
            assertEquals(10_000.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
            assertEquals(-100.0, node.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
            assertEquals(20.0, node.db.productDao().getProductById("prod_1")!!.currentStock, 0.0001)
            assertNull("No false ORDER_CANCEL_DELIVER_CONFLICT on ${node.name}", node.db.syncDao().getConflictById(conflictId))
            assertTrue("Integrity check must pass on ${node.name}", IntegrityChecker(node.db).checkAll().isEmpty())
        }
    }

    @Test
    fun fullDeposit_voidSale_refundCash_reversesOnceWithoutFallback() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val orderId = "ord_full_refund"
        val saleId = createDeliverAndSyncOrder(devA, devB, admin, orderId, depositAmount = 350.0)

        assertEquals(5_350.0, devA.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
        assertEquals(10_000.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)

        nowMs += 1_000L
        devA.repo.voidSale(
            saleId = saleId,
            reason = "إلغاء طلب مدفوع بالكامل",
            currentUser = admin,
            depositAction = OrderDepositCancelAction.REFUND_CASH
        )

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val conflictId = "${SyncConflictEntity.TYPE_ORDER_CANCEL_DELIVER_CONFLICT}:$orderId"
        for (node in listOf(devA, devB)) {
            val sale = node.db.saleDao().getSaleById(saleId)!!
            val order = node.db.orderDao().getOrderById(orderId)!!
            assertEquals(SaleStatus.VOIDED.name, sale.status)
            assertEquals(OrderStatus.CANCELLED.name, order.status)
            assertEquals("REFUNDED", order.depositResolution)
            assertEquals("REFUNDED", order.paymentStatus)

            val refundTx = node.db.accountDao().getTransactionById("tx_ord_dep_ref_$orderId")
            assertNotNull("Expected deterministic full deposit refund tx on ${node.name}", refundTx)
            assertEquals(350.0, refundTx!!.amount, 0.001)
            assertEquals("acc_bank", refundTx.accountId)
            assertNull("Must not double-reverse via fallback tx on ${node.name}", node.db.accountDao().getTransactionById("tx_void_sale_${saleId}_fallback"))

            assertEquals(5_000.0, node.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
            assertEquals(10_000.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
            assertEquals(0.0, node.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
            assertEquals(20.0, node.db.productDao().getProductById("prod_1")!!.currentStock, 0.0001)
            assertNull("No false ORDER_CANCEL_DELIVER_CONFLICT on ${node.name}", node.db.syncDao().getConflictById(conflictId))
            assertTrue("Integrity check must pass on ${node.name}", IntegrityChecker(node.db).checkAll().isEmpty())
        }
    }

    @Test
    fun fullDeposit_voidSale_customerCredit_keepsCashAndCreditsCustomer() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val orderId = "ord_full_credit"
        val saleId = createDeliverAndSyncOrder(devA, devB, admin, orderId, depositAmount = 350.0)

        nowMs += 1_000L
        devA.repo.voidSale(
            saleId = saleId,
            reason = "تحويل كامل العربون رصيد",
            currentUser = admin,
            depositAction = OrderDepositCancelAction.CUSTOMER_CREDIT
        )

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val conflictId = "${SyncConflictEntity.TYPE_ORDER_CANCEL_DELIVER_CONFLICT}:$orderId"
        for (node in listOf(devA, devB)) {
            val sale = node.db.saleDao().getSaleById(saleId)!!
            val order = node.db.orderDao().getOrderById(orderId)!!
            assertEquals(SaleStatus.VOIDED.name, sale.status)
            assertEquals(OrderStatus.CANCELLED.name, order.status)
            assertEquals("CREDITED", order.depositResolution)
            assertEquals("CREDITED", order.paymentStatus)

            val creditEntry = node.db.customerLedgerDao().getLedgerForCustomerSync("cust_1")
                .firstOrNull { it.id == "cl_ord_dep_cr_$orderId" }
            assertNotNull("Expected deterministic full deposit credit entry on ${node.name}", creditEntry)
            assertEquals(350.0, creditEntry!!.credit, 0.001)
            assertEquals(0.0, creditEntry.debit, 0.001)
            assertNull(node.db.accountDao().getTransactionById("tx_ord_dep_ref_$orderId"))
            assertNull("Must not double-reverse via fallback tx on ${node.name}", node.db.accountDao().getTransactionById("tx_void_sale_${saleId}_fallback"))

            assertEquals(5_350.0, node.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
            assertEquals(10_000.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
            assertEquals(-350.0, node.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
            assertEquals(20.0, node.db.productDao().getProductById("prod_1")!!.currentStock, 0.0001)
            assertNull("No false ORDER_CANCEL_DELIVER_CONFLICT on ${node.name}", node.db.syncDao().getConflictById(conflictId))
            assertTrue("Integrity check must pass on ${node.name}", IntegrityChecker(node.db).checkAll().isEmpty())
        }
    }
}
