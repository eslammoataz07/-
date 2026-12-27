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
 * اختبار تسليم نفس الأوردر من جهازين أثناء العمل offline ثم المزامنة بالاتجاهين:
 * - يتحقق من المعرّفات الثابتة المشتقة من order.id للفاتورة وحركات المخزون وقيد العميل وخامات البنود.
 * - يتحقق من اعتماد الأقدم بالـ HLC بشكل متطابق على الجهازين (رقم الفاتورة والحساب المستلم وتكلفة الشحن).
 * - يتحقق من عدم تكرار خصم المخزون أو تحصيل المبلغ أو قيد العميل.
 * - يتحقق من تسجيل تعارض ظاهر للمدير (ORDER_DUPLICATE_DELIVERY) على الجهازين.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OrderDuplicateDeliverySyncTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_order_dup_delivery"
    private val syncPassword = "Matgari#DupDelivery!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_760_200_000_000L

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
        val ksPrefsName = "ks_dup_del_${id}_${UUID.randomUUID()}"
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
        val devA = createNode("dev_dup_A", "جهاز A")
        val devB = createNode("dev_dup_B", "جهاز B")
        val admin = createAdminUser(devA.db)

        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الطلبات"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "إكسسوارات"))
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
            ProductEntity(
                id = "prod_1",
                name = "سماعة بلوتوث",
                categoryId = "cat_1",
                buyPrice = 100.0,
                sellPrice = 150.0,
                currentStock = 20.0
            )
        )
        devA.db.productDao().insertProduct(
            ProductEntity(
                id = "mat_1",
                name = "ورق تغليف خاص",
                categoryId = "cat_1",
                buyPrice = 10.0,
                sellPrice = 0.0,
                currentStock = 10.0,
                itemType = ItemType.MATERIAL.name
            )
        )

        devA.engine.createNewStore(token, storeId, "متجر الطلبات", syncPassword, admin).getOrThrow()
        nowMs += 1_000L
        val joinOutcome = devB.engine.connectToExistingStore(token, syncPassword).getOrThrow()
        assertTrue(joinOutcome is ConnectToStoreResult.Connected)
        assertNotEquals("Each device must have its own invoice index", devA.index, devB.index)
        return Triple(devA, devB, admin)
    }

    private suspend fun createAndSyncProductAndCustomJobOrder(
        devA: DeviceNode,
        devB: DeviceNode,
        admin: UserEntity,
        orderId: String
    ): OrderItemMaterialEntity {
        nowMs += 1_000L
        devA.repo.createOrder(
            order = OrderEntity(
                id = orderId,
                customerId = "cust_1",
                customerName = "أحمد عميل",
                customerPhone = "01012345678",
                address = "القاهرة",
                itemsTotal = 400.0, // 2*150 product + 1*100 custom job
                shippingCost = 50.0,
                discount = 0.0,
                finalAmount = 450.0,
                paymentMethod = "عند الاستلام",
                paymentStatus = "UNPAID",
                createdAt = nowMs,
                updatedAt = nowMs
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_prod_$orderId",
                    orderId = orderId,
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    unitPrice = 150.0,
                    buyCost = 100.0,
                    quantity = 2.0,
                    subtotal = 300.0,
                    itemType = ItemType.PRODUCT.name
                ),
                OrderItemEntity(
                    id = "oi_job_$orderId",
                    orderId = orderId,
                    productId = "",
                    productName = "تغليف هدية مخصص",
                    unitPrice = 100.0,
                    buyCost = 30.0,
                    quantity = 1.0,
                    subtotal = 100.0,
                    itemType = ItemType.CUSTOM_JOB.name
                )
            ),
            currentUser = admin,
            itemMaterials = mapOf(
                "oi_job_$orderId" to listOf(
                    CustomJobMaterialInput(
                        materialId = "mat_1",
                        materialName = "ورق تغليف خاص",
                        quantity = 3.0,
                        unitCost = 10.0,
                        unit = "متر"
                    )
                )
            )
        )

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        val syncedOrderB = devB.db.orderDao().getOrderById(orderId)
        assertNotNull(syncedOrderB)
        val matsOnB = devB.db.orderItemMaterialDao().getMaterialsForOrder(orderId)
        assertEquals(1, matsOnB.size)
        return matsOnB.first()
    }

    private suspend fun assertCashDeliveryConvergedToWinnerA(
        devA: DeviceNode,
        devB: DeviceNode,
        orderId: String,
        mat: OrderItemMaterialEntity,
        winnerInvoiceNumber: Long,
        loserInvoiceNumber: Long
    ) {
        val saleId = "sale_ord_$orderId"
        val delTxId = "tx_ord_del_$orderId"
        val shipExpId = "exp_ord_ship_$orderId"
        val shipTxId = "tx_ord_ship_$orderId"
        val prodMovId = "sm_ord_${orderId}_oi_prod_$orderId"
        val matMovId = "sm_ord_${orderId}_oi_job_${orderId}_${mat.id}"
        val simId = "sim_ord_${orderId}_oi_job_${orderId}_${mat.id}"
        val conflictId = "${SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY}:$orderId"

        assertNotEquals(winnerInvoiceNumber, loserInvoiceNumber)

        val saleA = devA.db.saleDao().getSaleById(saleId)!!
        val saleB = devB.db.saleDao().getSaleById(saleId)!!
        assertEquals(1, devA.db.saleDao().getAllSales().first().size)
        assertEquals(1, devB.db.saleDao().getAllSales().first().size)
        assertEquals(winnerInvoiceNumber, saleA.invoiceNumber)
        assertEquals(winnerInvoiceNumber, saleB.invoiceNumber)
        assertEquals("acc_cash", saleA.accountId)
        assertEquals("acc_cash", saleB.accountId)

        // Deterministic stock movements & sale_item_materials — zero duplicates, stock deducted ONCE
        for (node in listOf(devA, devB)) {
            val prodMovs = node.db.stockMovementDao().getMovementsForProduct("prod_1").first()
            val prodSaleMovs = prodMovs.filter { it.type == StockMovementType.SALE.name }
            assertEquals("Expected single SALE product stock movement on ${node.name}: $prodMovs", 1, prodSaleMovs.size)
            assertEquals(prodMovId, prodSaleMovs.first().id)

            val matMovs = node.db.stockMovementDao().getMovementsForProduct("mat_1").first()
            val matSaleMovs = matMovs.filter { it.type == StockMovementType.SALE.name }
            assertEquals("Expected single SALE material stock movement on ${node.name}: $matMovs", 1, matSaleMovs.size)
            assertEquals(matMovId, matSaleMovs.first().id)

            val simRows = node.db.saleItemMaterialDao().getMaterialsForSale(saleId)
            assertEquals("Expected single sale_item_materials row on ${node.name}", 1, simRows.size)
            assertEquals(simId, simRows.first().id)

            assertEquals(18.0, node.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
            assertEquals(7.0, node.db.productDao().getProductById("mat_1")!!.currentStock, 0.001)

            // Delivery tx & shipping expense converged to A (cash drawer, shipping 40.0)
            val delTx = node.db.accountDao().getTransactionById(delTxId)!!
            assertEquals("acc_cash", delTx.accountId)
            assertEquals(450.0, delTx.amount, 0.001)

            val expenses = node.db.expenseDao().getAllExpenses().first()
            assertEquals(1, expenses.size)
            assertEquals(shipExpId, expenses.first().id)
            assertEquals("acc_cash", expenses.first().accountId)
            assertEquals(40.0, expenses.first().amount, 0.001)
            assertEquals(orderId, expenses.first().orderId)

            val shipTx = node.db.accountDao().getTransactionById(shipTxId)!!
            assertEquals("acc_cash", shipTx.accountId)
            assertEquals(40.0, shipTx.amount, 0.001)

            // Exact balances: acc_cash = 10000 + 450 - 40 = 10410; acc_bank untouched = 5000
            assertEquals(10_410.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
            assertEquals(5_000.0, node.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)

            // Order status fields converged to A's older delivery
            val order = node.db.orderDao().getOrderById(orderId)!!
            assertEquals(OrderStatus.DELIVERED.name, order.status)
            assertEquals(saleId, order.saleId)
            assertEquals("acc_cash", order.deliveryAccountId)
            assertEquals(40.0, order.actualShippingCost!!, 0.001)
            assertEquals(shipExpId, order.shippingExpenseId)
            assertEquals(saleA.createdAt, order.deliveredAt)

            // Visible unresolved admin conflict on BOTH devices
            val conflict = node.db.syncDao().getConflictById(conflictId)
            assertNotNull("Expected duplicate delivery conflict on ${node.name}", conflict)
            assertEquals(SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY, conflict!!.type)
            assertFalse(conflict.resolved)
            val presentation = presentSyncConflict(conflict)
            assertTrue(presentation.isCritical)
            assertEquals(ConflictActionTarget.ORDERS, presentation.actionTarget)

            assertTrue(
                "Expected zero integrity errors on ${node.name}: ${IntegrityChecker(node.db).checkAll()}",
                IntegrityChecker(node.db).checkAll().isEmpty()
            )
        }
    }

    @Test
    fun duplicateOfflineCashDelivery_newerDeviceUploadsFirst_olderHlcWinsOnBothDevices() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val orderId = "ord_dup_b_first"
        val mat = createAndSyncProductAndCustomJobOrder(devA, devB, admin, orderId)

        // Device A delivers FIRST (older HLC) into acc_cash with shipping 40.0
        nowMs += 1_000L
        devA.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = "acc_cash",
            actualShippingCost = 40.0,
            shippingExpenseAccountId = "acc_cash"
        )
        val winnerInv = devA.db.saleDao().getSaleById("sale_ord_$orderId")!!.invoiceNumber

        Thread.sleep(40L)

        // Device B delivers SECOND (newer HLC) offline into acc_bank with shipping 60.0
        nowMs += 2_000L
        devB.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = "acc_bank",
            actualShippingCost = 60.0,
            shippingExpenseAccountId = "acc_bank"
        )
        val loserInv = devB.db.saleDao().getSaleById("sale_ord_$orderId")!!.invoiceNumber

        // Hardest sync order: B uploads FIRST -> A syncs -> B syncs -> A syncs
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        assertCashDeliveryConvergedToWinnerA(devA, devB, orderId, mat, winnerInv, loserInv)
    }

    @Test
    fun duplicateOfflineCashDelivery_olderDeviceUploadsFirst_identicalOutcomeOnBothDevices() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val orderId = "ord_dup_a_first"
        val mat = createAndSyncProductAndCustomJobOrder(devA, devB, admin, orderId)

        // Device A delivers FIRST (older HLC) into acc_cash with shipping 40.0
        nowMs += 1_000L
        devA.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = "acc_cash",
            actualShippingCost = 40.0,
            shippingExpenseAccountId = "acc_cash"
        )
        val winnerInv = devA.db.saleDao().getSaleById("sale_ord_$orderId")!!.invoiceNumber

        Thread.sleep(40L)

        // Device B delivers SECOND (newer HLC) offline into acc_bank with shipping 60.0
        nowMs += 2_000L
        devB.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = "acc_bank",
            actualShippingCost = 60.0,
            shippingExpenseAccountId = "acc_bank"
        )
        val loserInv = devB.db.saleDao().getSaleById("sale_ord_$orderId")!!.invoiceNumber

        // Sync order: A uploads FIRST -> B syncs -> A syncs -> B syncs
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        assertCashDeliveryConvergedToWinnerA(devA, devB, orderId, mat, winnerInv, loserInv)
    }

    @Test
    fun duplicateOfflineCreditDelivery_keepsSingleDeterministicCustomerLedgerAndAlignedRefNumber() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val orderId = "ord_dup_credit_1"
        val saleId = "sale_ord_$orderId"
        val clId = "cl_ord_del_$orderId"

        nowMs += 1_000L
        devA.repo.createOrder(
            order = OrderEntity(
                id = orderId,
                customerId = "cust_1",
                customerName = "أحمد عميل",
                customerPhone = "01012345678",
                address = "الإسكندرية",
                itemsTotal = 300.0,
                shippingCost = 0.0,
                discount = 0.0,
                finalAmount = 300.0,
                paymentMethod = "آجل",
                paymentStatus = "UNPAID",
                createdAt = nowMs,
                updatedAt = nowMs
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_cred_$orderId",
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
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // Device A delivers FIRST (older HLC)
        nowMs += 1_000L
        devA.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin
        )
        val winnerInv = devA.db.saleDao().getSaleById(saleId)!!.invoiceNumber

        Thread.sleep(40L)

        // Device B delivers SECOND (newer HLC) offline
        nowMs += 2_000L
        devB.repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin
        )
        val loserInv = devB.db.saleDao().getSaleById(saleId)!!.invoiceNumber
        assertNotEquals(winnerInv, loserInv)

        // B uploads FIRST -> A syncs -> B syncs -> A syncs
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val conflictId = "${SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY}:$orderId"
        for (node in listOf(devA, devB)) {
            val sale = node.db.saleDao().getSaleById(saleId)!!
            assertEquals(winnerInv, sale.invoiceNumber)

            val ledgerEntries = node.db.customerLedgerDao().getLedgerForCustomerSync("cust_1")
            assertEquals("Expected single customer ledger entry on ${node.name}", 1, ledgerEntries.size)
            assertEquals(clId, ledgerEntries.first().id)
            assertEquals("INV-$winnerInv", ledgerEntries.first().refNumber)
            assertEquals(300.0, ledgerEntries.first().debit, 0.001)

            // Debt posted ONCE (300.0, not 600.0)
            assertEquals(300.0, node.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
            assertEquals(18.0, node.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)

            val conflict = node.db.syncDao().getConflictById(conflictId)
            assertNotNull("Expected duplicate delivery conflict on ${node.name}", conflict)
            assertFalse(conflict!!.resolved)

            assertTrue(
                "Expected zero integrity errors on ${node.name}: ${IntegrityChecker(node.db).checkAll()}",
                IntegrityChecker(node.db).checkAll().isEmpty()
            )
        }
    }
}
