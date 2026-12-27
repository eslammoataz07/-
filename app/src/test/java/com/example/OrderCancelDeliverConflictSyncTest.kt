package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.screens.ConflictActionTarget
import com.example.ui.screens.presentSyncConflict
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
 * اختبار تعارض إلغاء وتسليم نفس الأوردر من جهازين offline بالترتيبين:
 * 1) الإلغاء أولاً (مع رد العربون نقداً) ثم التسليم -> يُعتمد التسليم ويظهر التعارض وزر تصحيح المدير يعكس الرد مرة واحدة.
 * 2) التسليم أولاً ثم الإلغاء (مع تحويل العربون رصيداً للعميل) -> يُعتمد التسليم ويظهر التعارض وزر تصحيح المدير يعكس الرصيد مرة واحدة.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OrderCancelDeliverConflictSyncTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_order_cancel_deliver"
    private val syncPassword = "Matgari#CancelDeliver!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_760_500_000_000L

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
        val ksPrefsName = "ks_cd_${id}_${UUID.randomUUID()}"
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

    private suspend fun createUser(db: AppDatabase, id: String, role: UserRole): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val perms = if (role == UserRole.ADMIN) Permissions.getAllPermissions() else listOf(Permissions.ORDERS_MANAGE)
        val user = UserEntity(
            id = id,
            username = id,
            fullName = if (role == UserRole.ADMIN) "المدير" else "موظف الطلبات",
            role = role.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = perms.joinToString(",")
        )
        db.userDao().insertUser(user)
        return user
    }

    private suspend fun setupTwoSyncedPeers(): Triple<DeviceNode, DeviceNode, UserEntity> {
        val devA = createNode("dev_cd_A", "جهاز A")
        val devB = createNode("dev_cd_B", "جهاز B")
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

    private suspend fun createAndSyncDepositOrder(
        devA: DeviceNode,
        devB: DeviceNode,
        admin: UserEntity,
        orderId: String,
        depositAmount: Double
    ) {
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
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
    }

    @Test
    fun cancelFirstWithCashRefund_thenDeliver_deliverWinsAndAdminCorrectionReversesRefund() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val staff = createUser(devA.db, "user_staff", UserRole.SALES)
        val orderId = "ord_cd_cancel_first"
        createAndSyncDepositOrder(devA, devB, admin, orderId, depositAmount = 100.0)

        // Device B CANCELS FIRST (older HLC) offline with cash refund from acc_bank
        nowMs += 1_000L
        devB.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.CANCELLED,
            currentUser = admin,
            cancelDepositAction = OrderDepositCancelAction.REFUND_CASH,
            cancelRefundAccountId = "acc_bank"
        )

        Thread.sleep(30L)

        // Device A DELIVERS SECOND (newer HLC) offline into acc_cash (remaining 350 - 100 = 250)
        nowMs += 2_000L
        devA.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = "acc_cash"
        )

        // Cancel device (B) uploads FIRST -> A syncs -> B syncs -> A syncs
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val conflictId = "${SyncConflictEntity.TYPE_ORDER_CANCEL_DELIVER_CONFLICT}:$orderId"
        val saleId = "sale_ord_$orderId"
        val refundTxId = "tx_ord_dep_ref_$orderId"

        for (node in listOf(devA, devB)) {
            val order = node.db.orderDao().getOrderById(orderId)!!
            assertEquals("DELIVERED must win over CANCELLED on ${node.name}", OrderStatus.DELIVERED.name, order.status)
            assertEquals(saleId, order.saleId)
            assertNotNull("Original refund tx must remain preserved on ${node.name}", node.db.accountDao().getTransactionById(refundTxId))

            val conflict = node.db.syncDao().getConflictById(conflictId)
            assertNotNull("Expected ORDER_CANCEL_DELIVER_CONFLICT on ${node.name}", conflict)
            assertFalse(conflict!!.resolved)
            assertTrue("Expected 100.00 in details: ${conflict.detailsAr}", conflict.detailsAr.contains("100.00"))
            assertTrue("Expected refund description in details: ${conflict.detailsAr}", conflict.detailsAr.contains("رد عربون نقداً"))
            assertTrue("Expected no-deletion notice in details: ${conflict.detailsAr}", conflict.detailsAr.contains("لم يتم حذف"))
            val pres = presentSyncConflict(conflict)
            assertTrue(pres.isCritical)
            assertEquals(ConflictActionTarget.ORDERS, pres.actionTarget)
        }

        // Non-admin cannot post correction entry
        try {
            devA.repo.recordOrderCancelDeliverCorrection(orderId, staff)
            fail("Expected SecurityException for non-admin correction attempt")
        } catch (_: SecurityException) {
            // expected
        }

        // Admin records correction entry (and calling twice is idempotent!)
        devA.repo.recordOrderCancelDeliverCorrection(orderId, admin)
        devA.repo.recordOrderCancelDeliverCorrection(orderId, admin)

        // Sync correction to Device B
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        for (node in listOf(devA, devB)) {
            assertNotNull(node.db.accountDao().getTransactionById("tx_ord_dep_ref_corr_$orderId"))
            assertNotNull(node.db.accountDao().getTransactionById(refundTxId)) // original preserved
            // acc_bank: 5000 + 100 (deposit) - 100 (refund) + 100 (correction) = 5100
            // acc_cash: 10000 + 250 (delivery remaining) = 10250
            assertEquals(5_100.0, node.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
            assertEquals(10_250.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
            assertTrue(IntegrityChecker(node.db).checkAll().isEmpty())
        }
        assertTrue(devA.db.syncDao().getConflictById(conflictId)!!.resolved)
    }

    @Test
    fun deliverFirst_thenCancelWithCustomerCredit_deliverWinsAndAdminCorrectionReversesCredit() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val orderId = "ord_cd_deliver_first"
        createAndSyncDepositOrder(devA, devB, admin, orderId, depositAmount = 120.0)

        // Device A DELIVERS FIRST (older HLC) offline into acc_cash (remaining 350 - 120 = 230)
        nowMs += 1_000L
        devA.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = "acc_cash"
        )

        Thread.sleep(30L)

        // Device B CANCELS SECOND (newer HLC) offline converting deposit to customer credit
        nowMs += 2_000L
        devB.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.CANCELLED,
            currentUser = admin,
            cancelDepositAction = OrderDepositCancelAction.CUSTOMER_CREDIT
        )

        // Delivery device (A) uploads FIRST -> B syncs -> A syncs -> B syncs
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        val conflictId = "${SyncConflictEntity.TYPE_ORDER_CANCEL_DELIVER_CONFLICT}:$orderId"
        val saleId = "sale_ord_$orderId"
        val creditClId = "cl_ord_dep_cr_$orderId"

        for (node in listOf(devA, devB)) {
            val order = node.db.orderDao().getOrderById(orderId)!!
            assertEquals("DELIVERED must win over CANCELLED on ${node.name}", OrderStatus.DELIVERED.name, order.status)
            assertEquals(saleId, order.saleId)
            // Before correction, customer still holds the erroneous -120.0 credit from the losing cancel
            assertEquals(-120.0, node.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)

            val conflict = node.db.syncDao().getConflictById(conflictId)
            assertNotNull("Expected ORDER_CANCEL_DELIVER_CONFLICT on ${node.name}", conflict)
            assertFalse(conflict!!.resolved)
            assertTrue("Expected 120.00 in details: ${conflict.detailsAr}", conflict.detailsAr.contains("120.00"))
            assertTrue("Expected credit description in details: ${conflict.detailsAr}", conflict.detailsAr.contains("رصيد للعميل"))
            assertTrue("Expected no-deletion notice in details: ${conflict.detailsAr}", conflict.detailsAr.contains("لم يتم حذف"))
        }

        // Admin records correction entry (and calling twice is idempotent!)
        devA.repo.recordOrderCancelDeliverCorrection(orderId, admin)
        devA.repo.recordOrderCancelDeliverCorrection(orderId, admin)

        // Sync correction to Device B
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        for (node in listOf(devA, devB)) {
            val entries = node.db.customerLedgerDao().getLedgerForCustomerSync("cust_1")
            assertTrue("Original credit entry must remain preserved", entries.any { it.id == creditClId })
            assertTrue("Correction debit entry must exist", entries.any { it.id == "cl_ord_dep_cr_corr_$orderId" })
            assertEquals(0.0, node.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
            assertEquals(5_120.0, node.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
            assertEquals(10_230.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
            assertTrue(IntegrityChecker(node.db).checkAll().isEmpty())
        }
        assertTrue(devA.db.syncDao().getConflictById(conflictId)!!.resolved)
    }
}
