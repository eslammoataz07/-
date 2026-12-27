package com.example

import android.content.Context
import android.util.JsonWriter
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.BackupStreamingCodec
import com.example.util.IntegrityChecker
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * اختبار مزامنة حقيقية بين جهازين (E2EE via InMemoryDriveSyncTransport) للتحقق من وصول
 * جميع حقول الأوردر الجديدة ومصروف الشحن المرتبط به (orderId) كما هي تماماً بدون فقدان أو تكرار.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OrderSettlementMultiDeviceSyncTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_order_settlement_sync"
    private val syncPassword = "Matgari#OrderSync!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_760_100_000_000L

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
        val ksPrefsName = "ks_ord_sync_${id}_${UUID.randomUUID()}"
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
        val devA = createNode("dev_ord_A", "جهاز A", 0)
        val devB = createNode("dev_ord_B", "جهاز B", 0)
        val admin = createAdminUser(devA.db)

        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الطلبات"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "إكسسوارات"))
        devA.db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة الرئيسية", type = AccountType.CASH_DRAWER.name, balance = 10_000.0, isDefault = true)
        )
        devA.db.accountDao().insertAccount(
            AccountEntity(id = "acc_bank", name = "حساب البنك", type = AccountType.BANK.name, balance = 5_000.0, isDefault = false)
        )
        devA.db.accountDao().insertAccount(
            AccountEntity(id = "acc_wallet", name = "محفظة إلكترونية", type = AccountType.WALLET.name, balance = 1_000.0, isDefault = false)
        )
        devA.db.customerDao().insertCustomer(
            CustomerEntity(id = "cust_1", name = "أحمد عميل", phone = "01012345678", balance = 0.0, creditLimit = 5_000.0)
        )
        devA.db.productDao().insertProduct(
            ProductEntity(
                id = "prod_1",
                name = "سماعة بلوتوث",
                categoryId = "cat_1",
                buyPrice = 100.0,
                sellPrice = 150.0,
                currentStock = 20.0
            )
        )

        devA.engine.createNewStore(token, storeId, "متجر الطلبات", syncPassword, admin).getOrThrow()
        nowMs += 1_000L
        val joinOutcome = devB.engine.connectToExistingStore(token, syncPassword).getOrThrow()
        assertTrue(joinOutcome is ConnectToStoreResult.Connected)
        return Triple(devA, devB, admin)
    }

    @Test
    fun deliveredOrderWithDepositAndShippingExpense_syncsAllFieldsAndExpenseOrderId() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()

        nowMs += 1_000L
        val orderId = "ord_sync_deliver_1"
        devA.repo.createOrder(
            order = OrderEntity(
                id = orderId,
                customerId = "cust_1",
                customerName = "أحمد عميل",
                customerPhone = "01012345678",
                address = "القاهرة",
                itemsTotal = 300.0,
                shippingCost = 50.0,
                discount = 0.0,
                finalAmount = 350.0,
                paymentMethod = "عند الاستلام",
                paymentStatus = "UNPAID",
                depositAmount = 100.0,
                depositAccountId = "acc_bank",
                createdAt = nowMs,
                updatedAt = nowMs
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_sync_1",
                    orderId = orderId,
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    unitPrice = 150.0,
                    buyCost = 100.0,
                    quantity = 2.0,
                    subtotal = 300.0
                )
            ),
            currentUser = admin
        )

        // Deliver order into cash drawer and record actual shipping expense from cash drawer
        nowMs += 1_000L
        devA.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = "acc_cash",
            actualShippingCost = 45.0,
            shippingExpenseAccountId = "acc_cash"
        )

        val orderA = devA.db.orderDao().getOrderById(orderId)!!
        assertNotNull(orderA.shippingExpenseId)
        assertNotNull(orderA.depositTxId)
        val expenseId = orderA.shippingExpenseId!!

        // Direct check: readRowForUpload must include orderId (verifies SyncLocalApplier.queryExpenseById fix)
        val uploadedExpenseJson = SyncLocalApplier(devA.db).readRowForUpload(SyncTableRegistry.TABLE_EXPENSES, expenseId)
        assertNotNull(uploadedExpenseJson)
        assertEquals(orderId, uploadedExpenseJson!!.optString("orderId"))

        // Full two-device sync A -> B -> A (+ idempotent second pass)
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // Verify EVERY new order field matches on Device B
        val orderB = devB.db.orderDao().getOrderById(orderId)
        assertNotNull(orderB)
        assertEquals(orderA.status, orderB!!.status)
        assertEquals(orderA.paymentStatus, orderB.paymentStatus)
        assertEquals(orderA.saleId, orderB.saleId)
        assertEquals(orderA.deliveredAt, orderB.deliveredAt)
        assertEquals(100.0, orderB.depositAmount, 0.001)
        assertEquals("acc_bank", orderB.depositAccountId)
        assertEquals(orderA.depositTxId, orderB.depositTxId)
        assertEquals("APPLIED", orderB.depositResolution)
        assertEquals(45.0, orderB.actualShippingCost!!, 0.001)
        assertEquals(expenseId, orderB.shippingExpenseId)
        assertEquals("acc_cash", orderB.deliveryAccountId)

        // Verify the shipping expense arrived with exact orderId link and no duplicates
        val expensesB = devB.db.expenseDao().getAllExpenses().first()
        assertEquals(1, expensesB.size)
        val expenseB = expensesB.first()
        assertEquals(expenseId, expenseB.id)
        assertEquals(orderId, expenseB.orderId)
        assertEquals(45.0, expenseB.amount, 0.001)
        assertEquals("acc_cash", expenseB.accountId)

        // Verify exact treasury convergence & zero integrity errors on both devices
        // acc_bank: 5000 + 100 deposit = 5100
        // acc_cash: 10000 + (350 - 100 remaining at delivery) - 45 actual shipping = 10205
        assertEquals(5_100.0, devA.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
        assertEquals(5_100.0, devB.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
        assertEquals(10_205.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(10_205.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(18.0, devB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)

        assertTrue(IntegrityChecker(devA.db).checkAll().isEmpty())
        assertTrue(IntegrityChecker(devB.db).checkAll().isEmpty())
    }

    @Test
    fun cancelledOrderWithDepositCreditResolution_syncsIdenticallyBetweenTwoDevices() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()

        nowMs += 1_000L
        val orderId = "ord_sync_cancel_credit"
        devA.repo.createOrder(
            order = OrderEntity(
                id = orderId,
                customerId = "cust_1",
                customerName = "أحمد عميل",
                customerPhone = "01012345678",
                itemsTotal = 300.0,
                shippingCost = 0.0,
                finalAmount = 300.0,
                paymentMethod = "عند الاستلام",
                paymentStatus = "UNPAID",
                depositAmount = 120.0,
                depositAccountId = "acc_wallet",
                createdAt = nowMs,
                updatedAt = nowMs
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_sync_c1",
                    orderId = orderId,
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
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
            newStatus = OrderStatus.CANCELLED,
            currentUser = admin,
            cancelDepositAction = OrderDepositCancelAction.CUSTOMER_CREDIT
        )

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val orderA = devA.db.orderDao().getOrderById(orderId)!!
        val orderB = devB.db.orderDao().getOrderById(orderId)!!

        assertEquals(OrderStatus.CANCELLED.name, orderB.status)
        assertEquals(orderA.paymentStatus, orderB.paymentStatus)
        assertEquals(120.0, orderB.depositAmount, 0.001)
        assertEquals("acc_wallet", orderB.depositAccountId)
        assertEquals(orderA.depositTxId, orderB.depositTxId)
        assertEquals("CREDITED", orderB.depositResolution)
        assertNull(orderB.actualShippingCost)
        assertNull(orderB.shippingExpenseId)
        assertNull(orderB.deliveryAccountId)

        assertEquals(1_120.0, devA.db.accountDao().getAccountById("acc_wallet")!!.balance, 0.001)
        assertEquals(1_120.0, devB.db.accountDao().getAccountById("acc_wallet")!!.balance, 0.001)
        assertEquals(-120.0, devA.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
        assertEquals(-120.0, devB.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
        assertTrue(IntegrityChecker(devA.db).checkAll().isEmpty())
        assertTrue(IntegrityChecker(devB.db).checkAll().isEmpty())
    }

    @Test
    fun backupStreamingCodec_roundTripsAllNewOrderFieldsAndExpenseOrderId() = runBlocking {
        val srcDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dstDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        openDbs.add(srcDb)
        openDbs.add(dstDb)

        srcDb.orderDao().insertOrder(
            OrderEntity(
                id = "ord_bak_1",
                orderNumber = 2050L,
                customerName = "عميل نسخة احتياطية",
                customerPhone = "01022223333",
                status = OrderStatus.DELIVERED.name,
                itemsTotal = 400.0,
                shippingCost = 60.0,
                finalAmount = 460.0,
                paymentStatus = "PAID",
                depositAmount = 150.0,
                depositAccountId = "acc_bank",
                depositTxId = "tx_dep_bak_1",
                depositResolution = "APPLIED",
                actualShippingCost = 55.0,
                shippingExpenseId = "exp_ship_bak_1",
                deliveryAccountId = "acc_cash",
                deliveredAt = 1_760_100_005_000L
            )
        )
        srcDb.expenseDao().insertExpense(
            ExpenseEntity(
                id = "exp_ship_bak_1",
                category = "شحن طلبات",
                amount = 55.0,
                accountId = "acc_cash",
                accountName = "الخزينة",
                notes = "تكلفة شحن فعلية للطلب",
                orderId = "ord_bak_1",
                date = 1_760_100_005_000L
            )
        )

        val out = ByteArrayOutputStream()
        JsonWriter(OutputStreamWriter(out, StandardCharsets.UTF_8)).use { writer ->
            BackupStreamingCodec.writeFullBackupJson(srcDb, writer)
        }
        val warnings = mutableListOf<String>()
        BackupStreamingCodec.restoreFromJsonStream(
            dstDb,
            ByteArrayInputStream(out.toByteArray()),
            warnings
        )
        assertTrue("Expected no restore warnings, got: $warnings", warnings.isEmpty())

        val restoredOrder = dstDb.orderDao().getOrderById("ord_bak_1")!!
        assertEquals(150.0, restoredOrder.depositAmount, 0.001)
        assertEquals("acc_bank", restoredOrder.depositAccountId)
        assertEquals("tx_dep_bak_1", restoredOrder.depositTxId)
        assertEquals("APPLIED", restoredOrder.depositResolution)
        assertEquals(55.0, restoredOrder.actualShippingCost!!, 0.001)
        assertEquals("exp_ship_bak_1", restoredOrder.shippingExpenseId)
        assertEquals("acc_cash", restoredOrder.deliveryAccountId)

        val restoredExpenses = dstDb.expenseDao().getAllExpenses().first()
        assertEquals(1, restoredExpenses.size)
        assertEquals("ord_bak_1", restoredExpenses.first().orderId)
        assertEquals(55.0, restoredExpenses.first().amount, 0.001)
    }
}
