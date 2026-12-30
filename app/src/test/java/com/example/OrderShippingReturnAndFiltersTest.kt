package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.InitialSyncChoice
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.CustomerEntity
import com.example.data.model.OrderDepositCancelAction
import com.example.data.model.OrderEntity
import com.example.data.model.OrderItemEntity
import com.example.data.model.OrderStatus
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.ShipmentEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SyncStateEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.util.SecurityUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
class OrderShippingReturnAndFiltersTest {

    private lateinit var context: Context
    private val openedDbs = mutableListOf<AppDatabase>()
    private var nowMs = 1_760_800_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        nowMs = 1_760_800_000_000L
    }

    @After
    fun tearDown() {
        openedDbs.forEach { runCatching { it.close() } }
        openedDbs.clear()
    }

    private fun createDb(): AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .allowMainThreadQueries()
        .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
        .build()
        .also { openedDbs.add(it) }

    private suspend fun seedBase(db: AppDatabase, deviceId: String = "dev_a"): Triple<UserEntity, AccountEntity, AccountEntity> {
        db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_DEVICE_ID, deviceId))
        val salt = SecurityUtils.generateSalt()
        val admin = UserEntity(
            id = "u_admin",
            username = "admin",
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            pinHash = SecurityUtils.hashPin("9514", salt),
            pinSalt = salt,
            isActive = true
        )
        val cashAcc = AccountEntity(
            id = "acc_cash",
            name = "الخزينة",
            type = AccountType.CASH_DRAWER.name,
            balance = 1000.0,
            isDefault = true
        )
        val shipAcc = AccountEntity(
            id = "acc_ship",
            name = "حساب شركة الشحن",
            type = AccountType.SHIPPING_COMPANY.name,
            balance = 500.0,
            isDefault = false
        )
        db.userDao().insertUser(admin)
        db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, storeName = "متجري"))
        db.accountDao().insertAccount(cashAcc)
        db.accountDao().insertAccount(shipAcc)
        db.productDao().insertProduct(
            ProductEntity(id = "p_1", name = "تيشيرت", sellPrice = 200.0, buyPrice = 100.0, currentStock = 10.0)
        )
        db.customerDao().insertCustomer(
            CustomerEntity(id = "c_1", name = "أحمد علي", phone = "01012345678", phoneNormalized = "201012345678")
        )
        return Triple(admin, cashAcc, shipAcc)
    }

    private suspend fun createShippedOrder(
        repo: StoreRepository,
        db: AppDatabase,
        admin: UserEntity,
        id: String,
        qty: Double = 2.0,
        depositAmount: Double = 0.0,
        depositAccountId: String? = null,
        customerId: String? = "c_1",
        phone: String = "01012345678",
        createdAt: Long = nowMs
    ): OrderEntity {
        val order = OrderEntity(
            id = id,
            customerId = customerId,
            customerName = "أحمد علي",
            customerPhone = phone,
            status = OrderStatus.NEW.name,
            itemsTotal = 200.0 * qty,
            shippingCost = 50.0,
            finalAmount = 200.0 * qty + 50.0,
            depositAmount = depositAmount,
            depositAccountId = depositAccountId,
            createdAt = createdAt,
            updatedAt = createdAt
        )
        val item = OrderItemEntity(
            id = "oi_$id",
            orderId = id,
            productId = "p_1",
            productName = "تيشيرت",
            unitPrice = 200.0,
            quantity = qty,
            subtotal = 200.0 * qty
        )
        val created = repo.createOrder(order, listOf(item), admin)
        repo.updateOrderStatus(created.id, OrderStatus.PREPARING, admin)
        repo.updateOrderStatus(created.id, OrderStatus.SHIPPED, admin)
        return db.orderDao().getOrderById(created.id)!!
    }

    @Test
    fun shippingReturnWithoutDeposit_recordsSingleExpenseReleasesReservationNoFakeStockMovement() = runBlocking {
        val db = createDb()
        val (admin, cashAcc, shipAcc) = seedBase(db)
        val repo = StoreRepository(db)

        val shipped = createShippedOrder(repo, db, admin, id = "ord_ret_nodep", qty = 3.0)
        assertEquals(3.0, db.orderDao().getReservedStockForProductSync("p_1"), 0.001)
        val movementsBefore = db.stockMovementDao().getAllMovements().first().size

        // Optional return shipping cost = 60.0 paid from shipAcc
        repo.updateOrderStatus(
            orderId = shipped.id,
            newStatus = OrderStatus.RETURNED,
            currentUser = admin,
            actualShippingCost = 60.0,
            shippingExpenseAccountId = shipAcc.id
        )

        val after = db.orderDao().getOrderById(shipped.id)!!
        assertEquals(OrderStatus.RETURNED.name, after.status)
        assertNull(after.saleId)
        assertEquals(60.0, after.actualShippingCost ?: 0.0, 0.001)
        assertEquals("exp_ord_ret_ship_${shipped.id}", after.shippingExpenseId)

        // Reserved stock released with ZERO fake stock movements & unchanged physical stock
        assertEquals(0.0, db.orderDao().getReservedStockForProductSync("p_1"), 0.001)
        assertEquals(10.0, db.productDao().getProductById("p_1")!!.currentStock, 0.001)
        assertEquals(movementsBefore, db.stockMovementDao().getAllMovements().first().size)

        // Expense & account balance updated once
        val exp = db.expenseDao().getExpenseById("exp_ord_ret_ship_${shipped.id}")
        assertNotNull(exp)
        assertEquals(60.0, exp!!.amount, 0.001)
        assertEquals(shipAcc.id, exp.accountId)
        assertEquals(440.0, db.accountDao().getAccountById(shipAcc.id)!!.balance, 0.001)
        assertEquals(cashAcc.balance, db.accountDao().getAccountById(cashAcc.id)!!.balance, 0.001)

        // Calling updateOrderStatus(RETURNED) again MUST NOT duplicate expense or deduct balance again
        repo.updateOrderStatus(
            orderId = shipped.id,
            newStatus = OrderStatus.RETURNED,
            currentUser = admin,
            actualShippingCost = 60.0,
            shippingExpenseAccountId = shipAcc.id
        )
        val allExpenses = db.expenseDao().getAllExpenses().first().filter { it.orderId == shipped.id }
        assertEquals(1, allExpenses.size)
        assertEquals(440.0, db.accountDao().getAccountById(shipAcc.id)!!.balance, 0.001)

        // Return without optional shipping cost also works cleanly with zero expenses
        val shippedNoCost = createShippedOrder(repo, db, admin, id = "ord_ret_nocost", qty = 1.0)
        repo.updateOrderStatus(shippedNoCost.id, OrderStatus.RETURNED, admin)
        assertEquals(OrderStatus.RETURNED.name, db.orderDao().getOrderById(shippedNoCost.id)!!.status)
        assertNull(db.expenseDao().getExpenseById("exp_ord_ret_ship_${shippedNoCost.id}"))
    }

    @Test
    fun shippingReturnWithDeposit_refundCashAndCustomerCreditWorkAndGuardStatus() = runBlocking {
        val db = createDb()
        val (admin, cashAcc, shipAcc) = seedBase(db)
        val repo = StoreRepository(db)

        // 1) Refund cash deposit + return shipping expense
        val shippedRefund = createShippedOrder(
            repo, db, admin,
            id = "ord_ret_dep_ref",
            qty = 2.0,
            depositAmount = 100.0,
            depositAccountId = cashAcc.id
        )
        assertEquals(1100.0, db.accountDao().getAccountById(cashAcc.id)!!.balance, 0.001)

        repo.updateOrderStatus(
            orderId = shippedRefund.id,
            newStatus = OrderStatus.RETURNED,
            currentUser = admin,
            actualShippingCost = 45.0,
            shippingExpenseAccountId = shipAcc.id,
            cancelDepositAction = OrderDepositCancelAction.REFUND_CASH,
            cancelRefundAccountId = cashAcc.id
        )
        val refundedOrder = db.orderDao().getOrderById(shippedRefund.id)!!
        assertEquals(OrderStatus.RETURNED.name, refundedOrder.status)
        assertEquals("REFUNDED", refundedOrder.depositResolution)
        assertEquals("REFUNDED", refundedOrder.paymentStatus)
        assertEquals(1000.0, db.accountDao().getAccountById(cashAcc.id)!!.balance, 0.001)
        assertEquals(455.0, db.accountDao().getAccountById(shipAcc.id)!!.balance, 0.001)
        assertEquals(0.0, db.orderDao().getReservedStockForProductSync("p_1"), 0.001)

        // 2) Convert deposit to customer credit
        val shippedCredit = createShippedOrder(
            repo, db, admin,
            id = "ord_ret_dep_cr",
            qty = 1.0,
            depositAmount = 150.0,
            depositAccountId = cashAcc.id
        )
        assertEquals(1150.0, db.accountDao().getAccountById(cashAcc.id)!!.balance, 0.001)

        repo.updateOrderStatus(
            orderId = shippedCredit.id,
            newStatus = OrderStatus.RETURNED,
            currentUser = admin,
            cancelDepositAction = OrderDepositCancelAction.CUSTOMER_CREDIT
        )
        val creditedOrder = db.orderDao().getOrderById(shippedCredit.id)!!
        assertEquals(OrderStatus.RETURNED.name, creditedOrder.status)
        assertEquals("CREDITED", creditedOrder.depositResolution)
        assertEquals("CREDITED", creditedOrder.paymentStatus)
        // Cash stays in drawer; customer has 150 credit (-150 balance)
        assertEquals(1150.0, db.accountDao().getAccountById(cashAcc.id)!!.balance, 0.001)
        assertEquals(-150.0, db.customerDao().getCustomerById("c_1")!!.balance, 0.001)

        // 3) Guard: NEW order cannot be marked RETURNED
        val newOrder = repo.createOrder(
            OrderEntity(id = "ord_new_guard", customerId = "c_1", customerName = "أحمد علي", finalAmount = 200.0),
            listOf(OrderItemEntity(id = "oi_g", orderId = "ord_new_guard", productId = "p_1", productName = "تيشيرت", unitPrice = 200.0, quantity = 1.0, subtotal = 200.0)),
            admin
        )
        val newRetRes = runCatching { repo.updateOrderStatus(newOrder.id, OrderStatus.RETURNED, admin) }
        assertTrue("NEW order must reject RETURNED status", newRetRes.isFailure)

        // 4) Guard: DELIVERED order with saleId cannot be marked RETURNED
        val toDeliver = createShippedOrder(repo, db, admin, id = "ord_del_guard", qty = 1.0)
        repo.updateOrderStatus(toDeliver.id, OrderStatus.DELIVERED, admin, deliveryAccountId = cashAcc.id)
        val delRetRes = runCatching { repo.updateOrderStatus(toDeliver.id, OrderStatus.RETURNED, admin) }
        assertTrue("Delivered order with saleId must reject RETURNED status", delRetRes.isFailure)
    }

    @Test
    fun shippingReturnAndSingleExpenseSyncAcrossTwoDevices() = runBlocking {
        val token = "tok-order-ret-sync"
        val storeId = "store_ret_sync"
        val password = "ReturnSyncPassword!2026"
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })

        fun makeNode(devId: String, devName: String): Triple<AppDatabase, StoreRepository, SyncEngine> {
            val db = createDb()
            val ksPrefs = "ks_ret_${devId}_${UUID.randomUUID()}"
            context.getSharedPreferences(ksPrefs, Context.MODE_PRIVATE).edit().clear().commit()
            val ks = SyncKeyStore(context, ksPrefs)
            var idx = 0
            var regAt = 0L
            val repo = StoreRepository(db = db, deviceIndexProvider = { idx })
            val engine = SyncEngine(
                db = db,
                transport = transport,
                keyStore = ks,
                deviceIdProvider = { devId },
                deviceNameProvider = { devName },
                deviceIndexProvider = { idx },
                onDeviceIndexAssigned = { idx = it },
                registeredAtProvider = { regAt },
                onRegisteredAtAssigned = { regAt = it },
                currentUserIdProvider = { "u_admin" },
                clock = { nowMs }
            )
            return Triple(db, repo, engine)
        }

        val (dbA, repoA, engA) = makeNode("dev_a", "جهاز أ")
        val (dbB, _, engB) = makeNode("dev_b", "جهاز ب")
        val (adminA, cashA, shipA) = seedBase(dbA, "dev_a")

        engA.createNewStore(token, storeId, "متجري", password).getOrThrow()
        engB.connectToExistingStore(
            accessToken = token,
            syncPassword = password,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = { "/tmp/join_ret_b.zip" }
        ).getOrThrow()

        nowMs += 1_000L
        val shipped = createShippedOrder(
            repoA, dbA, adminA,
            id = "ord_sync_ret",
            qty = 2.0,
            depositAmount = 80.0,
            depositAccountId = cashA.id
        )
        engA.syncNow(token).getOrThrow()
        engB.syncNow(token).getOrThrow()
        assertEquals(OrderStatus.SHIPPED.name, dbB.orderDao().getOrderById(shipped.id)?.status)
        assertEquals(2.0, dbB.orderDao().getReservedStockForProductSync("p_1"), 0.001)

        // Device A marks shipped order as RETURNED with refund deposit + 55.0 return shipping expense
        nowMs += 2_000L
        repoA.updateOrderStatus(
            orderId = shipped.id,
            newStatus = OrderStatus.RETURNED,
            currentUser = adminA,
            actualShippingCost = 55.0,
            shippingExpenseAccountId = shipA.id,
            cancelDepositAction = OrderDepositCancelAction.REFUND_CASH,
            cancelRefundAccountId = cashA.id
        )

        engA.syncNow(token).getOrThrow()
        engB.syncNow(token).getOrThrow()

        val bOrder = dbB.orderDao().getOrderById(shipped.id)!!
        assertEquals(OrderStatus.RETURNED.name, bOrder.status)
        assertEquals("REFUNDED", bOrder.depositResolution)
        assertEquals("REFUNDED", bOrder.paymentStatus)
        assertEquals(55.0, bOrder.actualShippingCost ?: 0.0, 0.001)
        assertEquals("exp_ord_ret_ship_${shipped.id}", bOrder.shippingExpenseId)
        assertEquals(0.0, dbB.orderDao().getReservedStockForProductSync("p_1"), 0.001)

        val bExpenses = dbB.expenseDao().getAllExpenses().first().filter { it.orderId == shipped.id }
        assertEquals(1, bExpenses.size)
        assertEquals(55.0, bExpenses.first().amount, 0.001)
        assertEquals(445.0, dbB.accountDao().getAccountById(shipA.id)!!.balance, 0.001)
        assertEquals(1000.0, dbB.accountDao().getAccountById(cashA.id)!!.balance, 0.001)
    }

    @Test
    fun arabicDigitSearchAndRoomPagingFiltersByDateGovernorateCompanyAndReturnRate() = runBlocking {
        val db = createDb()
        seedBase(db)
        val repo = StoreRepository(db)

        val tDay1 = 1_760_000_000_000L
        val tDay2 = tDay1 + 2L * 24L * 60L * 60L * 1000L
        val tDay3 = tDay1 + 5L * 24L * 60L * 60L * 1000L

        db.orderDao().insertOrder(OrderEntity(id = "o1", orderNumber = 101L, customerName = "أحمد", customerPhone = "01012345678", status = OrderStatus.DELIVERED.name, createdAt = tDay1))
        db.orderDao().insertOrder(OrderEntity(id = "o2", orderNumber = 102L, customerName = "محمود", customerPhone = "01199887766", status = OrderStatus.RETURNED.name, createdAt = tDay2))
        db.orderDao().insertOrder(OrderEntity(id = "o3", orderNumber = 103L, customerName = "سارة", customerPhone = "01255443322", status = OrderStatus.DELIVERED.name, createdAt = tDay3))
        db.orderDao().insertOrder(OrderEntity(id = "o4", orderNumber = 104L, customerName = "خالد", customerPhone = "01099001122", status = OrderStatus.NEW.name, createdAt = tDay3))

        db.shipmentDao().insertShipment(ShipmentEntity(id = "s1", orderId = "o1", governorate = "القاهرة", shippingCompany = "بوسطة"))
        db.shipmentDao().insertShipment(ShipmentEntity(id = "s2", orderId = "o2", governorate = "القاهرة", shippingCompany = "بوسطة"))
        db.shipmentDao().insertShipment(ShipmentEntity(id = "s3", orderId = "o3", governorate = "الإسكندرية", shippingCompany = "أرامكس"))

        // 1) Arabic digits phone search matches ASCII stored phone
        val byArabicPhone = repo.getOrdersPaged("ALL", "٠١٠١٢٣٤٥٦٧٨", 20).first()
        assertEquals(listOf("o1"), byArabicPhone.map { it.id })

        // Arabic digits order number search
        val byArabicOrderNum = repo.getOrdersPaged("ALL", "١٠٣", 20).first()
        assertEquals(listOf("o3"), byArabicOrderNum.map { it.id })

        // 2) RETURNED filter + overall return rate (1 / (2 + 1) = 33.33%)
        val returnedOnly = repo.getOrdersPaged(OrderStatus.RETURNED.name, "", 20).first()
        assertEquals(listOf("o2"), returnedOnly.map { it.id })
        val allCounts = repo.getOrderStatusCounts().first()
        assertEquals(4, allCounts.totalCount)
        assertEquals(1, allCounts.returnedCount)
        assertEquals(2, allCounts.deliveredCount)
        assertEquals(33.333, allCounts.returnRatePercent, 0.01)

        // 3) Room SQL filter by governorate + shipping company + paging limit
        val cairoBostaPage1 = repo.getOrdersPaged(
            statusFilter = "ALL",
            query = "",
            limit = 1,
            governorate = "القاهرة",
            shippingCompany = "بوسطة"
        ).first()
        assertEquals(listOf("o2"), cairoBostaPage1.map { it.id }) // newest first
        assertEquals(2, repo.getOrdersMatchingCount("ALL", "", governorate = "القاهرة", shippingCompany = "بوسطة").first())
        val cairoBostaCounts = repo.getOrderStatusCounts(governorate = "القاهرة", shippingCompany = "بوسطة").first()
        assertEquals(50.0, cairoBostaCounts.returnRatePercent, 0.01) // 1 returned / 2 total (1 del + 1 ret)

        // 4) Room SQL filter by date range
        val day2Only = repo.getOrdersPaged(
            statusFilter = "ALL",
            query = "",
            limit = 10,
            startTimeMs = tDay2 - 1_000L,
            endTimeMs = tDay2 + 1_000L
        ).first()
        assertEquals(listOf("o2"), day2Only.map { it.id })

        // 5) Distinct dropdown values from shipments
        assertEquals(listOf("الإسكندرية", "القاهرة"), repo.getDistinctShipmentGovernorates().first())
        assertEquals(listOf("أرامكس", "بوسطة"), repo.getDistinctShippingCompanies().first())
    }
}
