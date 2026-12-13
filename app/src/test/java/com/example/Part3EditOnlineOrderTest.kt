package com.example

import android.content.Context
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.screens.CreateOrderDialog
import com.example.ui.screens.OrderRowCard
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Part3EditOnlineOrderTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: MatgariApp
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var ordersNoDiscountUser: UserEntity
    private lateinit var viewerOnlyUser: UserEntity
    private lateinit var prod1: ProductEntity
    private lateinit var prod2: ProductEntity
    private lateinit var prod3: ProductEntity

    private val openDbs = mutableListOf<AppDatabase>()
    private var nowMs = System.currentTimeMillis()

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
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)
        db.syncDao().setDeviceId("dev_local")
        repo = StoreRepository(db = db, deviceIndexProvider = { 0 })

        admin = UserEntity(
            id = "u_admin_p3",
            username = "admin",
            fullName = "المدير العام",
            role = UserRole.ADMIN.name,
            isActive = true,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        ordersNoDiscountUser = UserEntity(
            id = "u_orders_nodisc",
            username = "orders1",
            fullName = "موظف أوردرات",
            role = UserRole.SALES.name,
            isActive = true,
            permissions = Permissions.ORDERS_MANAGE
        )
        viewerOnlyUser = UserEntity(
            id = "u_viewer_p3",
            username = "viewer1",
            fullName = "مشاهد فقط",
            role = UserRole.SALES.name,
            isActive = true,
            permissions = Permissions.CUSTOMERS_VIEW
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(ordersNoDiscountUser)
        db.userDao().insertUser(viewerOnlyUser)

        db.storeSettingsDao().updateSettings(
            StoreSettingsEntity(id = 1, storeName = "متجر النور", currencySymbol = "ج.م", defaultCountryCode = "+20")
        )
        db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة الرئيسية", type = AccountType.CASH_DRAWER.name, balance = 2000.0, isDefault = true)
        )
        db.categoryDao().insertCategory(CategoryEntity(id = "cat_p3", name = "ملابس"))

        prod1 = ProductEntity(
            id = "p3_prod_1", name = "قميص أبيض", categoryId = "cat_p3",
            buyPrice = 100.0, sellPrice = 200.0, currentStock = 30.0, itemType = ItemType.PRODUCT.name
        )
        prod2 = ProductEntity(
            id = "p3_prod_2", name = "بنطلون جينز", categoryId = "cat_p3",
            buyPrice = 150.0, sellPrice = 300.0, currentStock = 20.0, itemType = ItemType.PRODUCT.name
        )
        prod3 = ProductEntity(
            id = "p3_prod_3", name = "حزام جلد", categoryId = "cat_p3",
            buyPrice = 40.0, sellPrice = 100.0, currentStock = 15.0, itemType = ItemType.PRODUCT.name
        )
        db.productDao().insertProduct(prod1)
        db.productDao().insertProduct(prod2)
        db.productDao().insertProduct(prod3)
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun createSyncNode(
        transport: InMemoryDriveSyncTransport,
        id: String,
        name: String,
        initialIndex: Int
    ): DeviceNode {
        val nodeDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(nodeDb)
        val ksPrefsName = "ks_p3_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val ks = SyncKeyStore(app, ksPrefsName)
        var currentIndex = initialIndex
        var currentRegAt = 0L
        var nodeRef: DeviceNode? = null
        val nodeRepo = StoreRepository(db = nodeDb, deviceIndexProvider = { currentIndex })
        val engine = SyncEngine(
            db = nodeDb,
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
        runBlocking { nodeDb.syncDao().setDeviceId(id) }
        return DeviceNode(id, name, currentIndex, currentRegAt, nodeDb, nodeRepo, ks, engine).also {
            nodeRef = it
        }
    }

    // -------------------------------------------------------------------------
    // 1. UI Long-Press Menu Visibility & Action Tests
    // -------------------------------------------------------------------------

    @Test
    fun orderRowCard_longPressShowsEditOnlyWhenNewNoSaleNoShipmentAndAuthorized() {
        var editClicked = false
        val newOrder = OrderEntity(
            id = "ord_ui_new",
            orderNumber = 2001L,
            customerName = "محمد حسن",
            customerPhone = "01012345678",
            status = OrderStatus.NEW.name,
            itemsTotal = 200.0,
            shippingCost = 20.0,
            finalAmount = 220.0
        )

        composeRule.setContent {
            MaterialTheme {
                OrderRowCard(
                    order = newOrder,
                    currency = "ج.م",
                    hasShipment = false,
                    canManageOrders = true,
                    onClick = {},
                    onStatusChange = {},
                    onWhatsApp = {},
                    onEditOrder = { editClicked = true }
                )
            }
        }

        composeRule.onNodeWithTag("order_card_${newOrder.id}")
            .performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("order_menu_details_${newOrder.id}").assertIsDisplayed()
        composeRule.onNodeWithTag("order_menu_edit_${newOrder.id}").assertIsDisplayed()
        composeRule.onNodeWithTag("order_menu_whatsapp_${newOrder.id}").assertIsDisplayed()

        composeRule.onNodeWithTag("order_menu_edit_${newOrder.id}").performClick()
        composeRule.waitForIdle()
        assertTrue(editClicked)
    }

    @Test
    fun orderRowCard_longPressHidesEditForNonNewOrShipmentOrSaleOrUnauthorized() {
        val preparingOrder = OrderEntity(id = "ord_prep", orderNumber = 2002L, customerName = "أ", status = OrderStatus.PREPARING.name, finalAmount = 100.0)
        val shippedOrder = OrderEntity(id = "ord_ship", orderNumber = 2003L, customerName = "ب", status = OrderStatus.SHIPPED.name, finalAmount = 100.0)
        val deliveredOrder = OrderEntity(id = "ord_del", orderNumber = 2004L, customerName = "ج", status = OrderStatus.DELIVERED.name, saleId = "sale_1", finalAmount = 100.0)
        val cancelledOrder = OrderEntity(id = "ord_can", orderNumber = 2005L, customerName = "د", status = OrderStatus.CANCELLED.name, finalAmount = 100.0)
        val newWithShipment = OrderEntity(id = "ord_has_ship", orderNumber = 2006L, customerName = "هـ", status = OrderStatus.NEW.name, finalAmount = 100.0)
        val newNoPerm = OrderEntity(id = "ord_no_perm", orderNumber = 2007L, customerName = "و", status = OrderStatus.NEW.name, finalAmount = 100.0)

        composeRule.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column(
                    modifier = androidx.compose.ui.Modifier.verticalScroll(
                        androidx.compose.foundation.rememberScrollState()
                    )
                ) {
                    OrderRowCard(order = preparingOrder, currency = "ج.م", canManageOrders = true, onClick = {}, onStatusChange = {}, onWhatsApp = {}, onEditOrder = {})
                    OrderRowCard(order = shippedOrder, currency = "ج.م", canManageOrders = true, onClick = {}, onStatusChange = {}, onWhatsApp = {}, onEditOrder = {})
                    OrderRowCard(order = deliveredOrder, currency = "ج.م", canManageOrders = true, onClick = {}, onStatusChange = {}, onWhatsApp = {}, onEditOrder = {})
                    OrderRowCard(order = cancelledOrder, currency = "ج.م", canManageOrders = true, onClick = {}, onStatusChange = {}, onWhatsApp = {}, onEditOrder = {})
                    OrderRowCard(order = newWithShipment, currency = "ج.م", hasShipment = true, canManageOrders = true, onClick = {}, onStatusChange = {}, onWhatsApp = {}, onEditOrder = {})
                    OrderRowCard(order = newNoPerm, currency = "ج.م", hasShipment = false, canManageOrders = false, onClick = {}, onStatusChange = {}, onWhatsApp = {}, onEditOrder = {})
                }
            }
        }

        val blockedIds = listOf(
            preparingOrder.id,
            shippedOrder.id,
            deliveredOrder.id,
            cancelledOrder.id,
            newWithShipment.id,
            newNoPerm.id
        )
        for (id in blockedIds) {
            composeRule.onNodeWithTag("order_card_$id").performScrollTo()
            composeRule.onNodeWithTag("order_card_$id").performTouchInput { longClick() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("order_menu_details_$id").assertIsDisplayed()
            composeRule.onNodeWithTag("order_menu_edit_$id").assertDoesNotExist()
            // Close menu before testing next card
            composeRule.onNodeWithTag("order_menu_details_$id").performClick()
            composeRule.waitForIdle()
        }
    }

    @Test
    fun createOrderDialog_editModePrepopulatesFieldsAndPreservesOrderIdentity() {
        val existingOrder = OrderEntity(
            id = "ord_edit_dialog_1",
            orderNumber = 2015L,
            customerName = "سارة خالد",
            customerPhone = "01055556666",
            address = "المعادي، القاهرة",
            source = "Instagram",
            status = OrderStatus.NEW.name,
            itemsTotal = 400.0,
            shippingCost = 50.0,
            discount = 25.0,
            finalAmount = 425.0,
            paymentMethod = "عند الاستلام",
            paymentStatus = "UNPAID",
            notes = "الاتصال قبل التوصيل"
        )
        val existingItem = OrderItemEntity(
            id = "oi_edit_1",
            orderId = existingOrder.id,
            productId = prod1.id,
            productName = prod1.name,
            itemType = ItemType.PRODUCT.name,
            quantity = 2.0,
            unitPrice = 200.0,
            discount = 0.0,
            subtotal = 400.0
        )

        var savedOrder: OrderEntity? = null
        var savedItems: List<OrderItemEntity>? = null

        composeRule.setContent {
            MaterialTheme {
                CreateOrderDialog(
                    products = listOf(prod1, prod2),
                    customers = emptyList(),
                    currency = "ج.م",
                    editingOrder = existingOrder,
                    initialItems = listOf(existingItem),
                    canApplyDiscount = true,
                    onDismiss = {},
                    onAddNewCustomer = {},
                    onConfirm = { o, items ->
                        savedOrder = o
                        savedItems = items
                    }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("order_dialog_title").assertTextContains("تعديل الطلب #2015")
        composeRule.onNodeWithTag("order_customer_name").assertTextContains("سارة خالد")
        composeRule.onNodeWithTag("save_order_button").assertTextContains("حفظ التعديلات")

        composeRule.onNodeWithTag("save_order_button").performClick()
        composeRule.waitForIdle()

        assertNotNull(savedOrder)
        assertEquals(existingOrder.id, savedOrder!!.id)
        assertEquals(existingOrder.orderNumber, savedOrder!!.orderNumber)
        assertEquals(425.0, savedOrder!!.finalAmount, 0.001)
        assertEquals(1, savedItems!!.size)
        assertEquals(existingItem.id, savedItems!!.first().id)
    }

    // -------------------------------------------------------------------------
    // 2. Repository Guards: Permissions, Status, SaleId, Shipment
    // -------------------------------------------------------------------------

    @Test
    fun updateOrder_rejectsUnauthorizedNonNewLinkedSaleAndLinkedShipment() = runBlocking {
        val baseItem = OrderItemEntity(
            id = "oi_guard_1", orderId = "ord_guard", productId = prod1.id, productName = prod1.name,
            itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 200.0, subtotal = 200.0
        )
        val created = repo.createOrder(
            order = OrderEntity(
                id = "ord_guard", customerName = "عمر", customerPhone = "01011112222",
                itemsTotal = 200.0, shippingCost = 20.0, finalAmount = 220.0, paymentMethod = "عند الاستلام"
            ),
            items = listOf(baseItem),
            currentUser = admin
        )
        val modified = created.copy(shippingCost = 35.0, finalAmount = 235.0)

        // 1) User without ORDERS_MANAGE -> SecurityException
        assertThrows(SecurityException::class.java) {
            runBlocking { repo.updateOrder(created.id, modified, listOf(baseItem), viewerOnlyUser) }
        }

        // 2) User without POS_DISCOUNT trying to apply discount -> SecurityException
        val discounted = created.copy(discount = 20.0, finalAmount = 200.0)
        assertThrows(SecurityException::class.java) {
            runBlocking { repo.updateOrder(created.id, discounted, listOf(baseItem), ordersNoDiscountUser) }
        }

        // 3) Order with shipment -> IllegalStateException
        repo.saveShipment(
            ShipmentEntity(
                id = "ship_guard", orderId = created.id, shippingCompany = "أرامكس",
                trackingNumber = "TRK-100", receiverPhone2 = "", governorate = "القاهرة", city = "نصر",
                parcelCount = 1, weightKg = 1.0, codAmount = 220.0
            ),
            currentUser = admin
        )
        val shipEx = assertThrows(IllegalStateException::class.java) {
            runBlocking { repo.updateOrder(created.id, modified, listOf(baseItem), admin) }
        }
        assertTrue(shipEx.message!!.contains("بوليصة"))
        repo.deleteShipment(created.id, admin)

        // 4) Non-NEW status (PREPARING) -> IllegalStateException
        repo.updateOrderStatus(created.id, OrderStatus.PREPARING, admin)
        val statusEx = assertThrows(IllegalStateException::class.java) {
            runBlocking { repo.updateOrder(created.id, modified, listOf(baseItem), admin) }
        }
        assertTrue(statusEx.message!!.contains("حالة الطلب"))
    }

    // -------------------------------------------------------------------------
    // 3. Full Edit Lifecycle, Totals, Audit Log, Stock Delivery & Auto-Customer
    // -------------------------------------------------------------------------

    @Test
    fun updateOrder_editsItemsTotalsAuditAndDeliversCleanlyToSale() = runBlocking {
        val item1 = OrderItemEntity(
            id = "oi_edit_a", orderId = "ord_full", productId = prod1.id, productName = prod1.name,
            itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 200.0, subtotal = 200.0
        )
        val item2 = OrderItemEntity(
            id = "oi_edit_b", orderId = "ord_full", productId = prod2.id, productName = prod2.name,
            itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 300.0, subtotal = 300.0
        )
        val created = repo.createOrder(
            order = OrderEntity(
                id = "ord_full", customerName = "أحمد منصور", customerPhone = "01022223333",
                address = "الجيزة", itemsTotal = 500.0, shippingCost = 30.0, discount = 0.0,
                finalAmount = 530.0, paymentMethod = "عند الاستلام"
            ),
            items = listOf(item1, item2),
            currentUser = admin
        )
        val originalOrderNumber = created.orderNumber
        val originalCreatedAt = created.createdAt
        val originalCustId = created.customerId!!

        // Edit: remove item1, change item2 qty to 2 with 50 discount (sub=550), add item3 (qty 1 = 100),
        // order discount = 50, shipping = 40 -> itemsTotal=650, finalAmount=640.
        // Also switch to a brand-new phone so Part 1 auto-registers the new customer without altering أحمد منصور!
        val updatedItem2 = item2.copy(quantity = 2.0, discount = 50.0, subtotal = 550.0)
        val newItem3 = OrderItemEntity(
            id = "oi_edit_c", orderId = created.id, productId = prod3.id, productName = prod3.name,
            itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 100.0, discount = 0.0, subtotal = 100.0
        )
        val editOutcome = repo.updateOrderWithOutcome(
            orderId = created.id,
            updatedOrder = created.copy(
                customerId = null,
                customerName = "كريم طارق",
                customerPhone = "01099998888",
                address = "التجمع الخامس",
                itemsTotal = 650.0,
                discount = 50.0,
                shippingCost = 40.0,
                finalAmount = 640.0,
                notes = "تسليم مساءً"
            ),
            items = listOf(updatedItem2, newItem3),
            currentUser = admin
        )

        val updated = editOutcome.order
        assertEquals(originalOrderNumber, updated.orderNumber)
        assertEquals(originalCreatedAt, updated.createdAt)
        assertTrue(updated.updatedAt > created.updatedAt)
        assertEquals(650.0, updated.itemsTotal, 0.001)
        assertEquals(50.0, updated.discount, 0.001)
        assertEquals(40.0, updated.shippingCost, 0.001)
        assertEquals(640.0, updated.finalAmount, 0.001)
        assertNotNull(editOutcome.autoCreatedCustomer)
        assertEquals(editOutcome.autoCreatedCustomer!!.id, updated.customerId)

        // Original customer untouched
        val origCustomer = db.customerDao().getCustomerById(originalCustId)!!
        assertEquals("أحمد منصور", origCustomer.name)
        assertEquals("01022223333", origCustomer.phone)

        // Persisted items match edited list (item1 gone)
        val persistedItems = db.orderDao().getItemsForOrderSync(created.id)
        assertEquals(setOf(updatedItem2.id, newItem3.id), persistedItems.map { it.id }.toSet())

        // Audit log recorded with before -> after totals
        val logs = db.auditLogDao().getAllLogs().first()
        val editLog = logs.firstOrNull { it.action == "تعديل طلب أونلاين" }
        assertNotNull(editLog)
        assertTrue(editLog!!.details.contains("530.0") && editLog.details.contains("640.0"))

        // SyncEvent emitted
        val editEvents = db.syncDao().getEventsForTarget(created.id, SyncEventEntity.TYPE_ORDER_EDIT)
        assertEquals(1, editEvents.size)

        // Deliver the edited order -> converts to Sale with updated items & exact stock deduction
        repo.updateOrderStatus(created.id, OrderStatus.DELIVERED, admin)
        val delivered = db.orderDao().getOrderById(created.id)!!
        assertNotNull(delivered.saleId)
        val sale = db.saleDao().getSaleById(delivered.saleId!!)!!
        assertEquals(640.0, sale.finalAmount, 0.001)
        assertEquals(30.0, db.productDao().getProductById(prod1.id)!!.currentStock, 0.001) // removed item untouched
        assertEquals(18.0, db.productDao().getProductById(prod2.id)!!.currentStock, 0.001) // 20 - 2
        assertEquals(14.0, db.productDao().getProductById(prod3.id)!!.currentStock, 0.001) // 15 - 1
    }

    // -------------------------------------------------------------------------
    // 4. No-Op Edit Does Not Emit Event, Bump updatedAt, or Write Audit Log
    // -------------------------------------------------------------------------

    @Test
    fun updateOrder_noOpSkipsSyncEventAuditLogAndUpdatedAtBump() = runBlocking {
        val item = OrderItemEntity(
            id = "oi_noop", orderId = "ord_noop", productId = prod1.id, productName = prod1.name,
            itemType = ItemType.PRODUCT.name, quantity = 2.0, unitPrice = 200.0, subtotal = 400.0
        )
        val created = repo.createOrder(
            order = OrderEntity(
                id = "ord_noop", customerName = "منى عادل", customerPhone = "01077776666",
                address = "الدقي", itemsTotal = 400.0, shippingCost = 25.0, discount = 0.0,
                finalAmount = 425.0, paymentMethod = "عند الاستلام", paymentStatus = "UNPAID"
            ),
            items = listOf(item),
            currentUser = admin
        )
        val logsBefore = db.auditLogDao().getAllLogs().first().size

        val outcome = repo.updateOrderWithOutcome(
            orderId = created.id,
            updatedOrder = created.copy(),
            items = listOf(item.copy()),
            currentUser = admin
        )

        assertEquals(created.updatedAt, outcome.order.updatedAt)
        assertTrue(db.syncDao().getEventsForTarget(created.id, SyncEventEntity.TYPE_ORDER_EDIT).isEmpty())
        assertEquals(logsBefore, db.auditLogDao().getAllLogs().first().size)
    }

    // -------------------------------------------------------------------------
    // 5. 2-Device P2P Sync: Normal Edit Convergence (Items Added/Removed/Totals)
    // -------------------------------------------------------------------------

    @Test
    fun twoDeviceSync_normalOrderEdit_convergesIdenticallyWithRemovedItemDeleted() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val devA = createSyncNode(transport, "dev_p3_A", "جهاز A", 0)
        val devB = createSyncNode(transport, "dev_p3_B", "جهاز B", 0)
        val token = "tok_p3_normal"
        val pass = "MatgariP3#2026!"

        seedBasicStore(devA)
        devA.engine.createNewStore(token, "store_p3_1", "متجر النور", pass, admin).getOrThrow()
        nowMs += 1_000L
        assertTrue(devB.engine.connectToExistingStore(token, pass).getOrThrow() is ConnectToStoreResult.Connected)

        val item1 = OrderItemEntity(id = "oi_s1", orderId = "ord_s1", productId = prod1.id, productName = prod1.name, itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 200.0, subtotal = 200.0)
        val item2 = OrderItemEntity(id = "oi_s2", orderId = "ord_s1", productId = prod2.id, productName = prod2.name, itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 300.0, subtotal = 300.0)
        val created = devA.repo.createOrder(
            OrderEntity(id = "ord_s1", customerName = "حسام", customerPhone = "01033334444", itemsTotal = 500.0, shippingCost = 20.0, finalAmount = 520.0, paymentMethod = "عند الاستلام"),
            listOf(item1, item2),
            admin
        )
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        assertEquals(2, devB.db.orderDao().getItemsForOrderSync(created.id).size)

        // Device A edits: removes item1, adds item3, changes discount=30 & shipping=50 -> itemsTotal=400, final=420
        nowMs += 1_000L
        val item3 = OrderItemEntity(id = "oi_s3", orderId = created.id, productId = prod3.id, productName = prod3.name, itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 100.0, subtotal = 100.0)
        devA.repo.updateOrder(
            created.id,
            created.copy(itemsTotal = 400.0, discount = 30.0, shippingCost = 50.0, finalAmount = 420.0, notes = "مُعدَّل"),
            listOf(item2, item3),
            admin
        )

        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        val ordA = devA.db.orderDao().getOrderById(created.id)!!
        val ordB = devB.db.orderDao().getOrderById(created.id)!!
        assertEquals(420.0, ordB.finalAmount, 0.001)
        assertEquals(30.0, ordB.discount, 0.001)
        assertEquals(50.0, ordB.shippingCost, 0.001)
        assertEquals("مُعدَّل", ordB.notes)
        assertEquals(ordA.updatedAt, ordB.updatedAt)

        val itemsB = devB.db.orderDao().getItemsForOrderSync(created.id)
        assertEquals(setOf(item2.id, item3.id), itemsB.map { it.id }.toSet())
        assertTrue(devB.db.syncDao().getAllConflicts().isEmpty())
    }

    // -------------------------------------------------------------------------
    // 6. 2-Device P2P Sync: Status Change Wins Over Concurrent Offline Edit
    // -------------------------------------------------------------------------

    @Test
    fun twoDeviceSync_statusChangeWinsOverConcurrentEdit_andLogsConflict() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val devA = createSyncNode(transport, "dev_p3_stat_A", "جهاز A", 0)
        val devB = createSyncNode(transport, "dev_p3_stat_B", "جهاز B", 0)
        val token = "tok_p3_status"
        val pass = "MatgariP3#2026!"

        seedBasicStore(devA)
        devA.engine.createNewStore(token, "store_p3_2", "متجر النور", pass, admin).getOrThrow()
        nowMs += 1_000L
        assertTrue(devB.engine.connectToExistingStore(token, pass).getOrThrow() is ConnectToStoreResult.Connected)

        val origItem = OrderItemEntity(id = "oi_orig", orderId = "ord_conf_stat", productId = prod1.id, productName = prod1.name, itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 200.0, subtotal = 200.0)
        val created = devA.repo.createOrder(
            OrderEntity(id = "ord_conf_stat", customerName = "يوسف", customerPhone = "01044445555", itemsTotal = 200.0, shippingCost = 20.0, finalAmount = 220.0, paymentMethod = "عند الاستلام"),
            listOf(origItem),
            admin
        )
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // OFFLINE: Device B moves status to PREPARING; Device A edits the NEW order to 600 with a different item
        nowMs += 1_000L
        devB.repo.updateOrderStatus(created.id, OrderStatus.PREPARING, admin)

        nowMs += 2_000L // Even with LATER timestamp on A, status MUST win!
        val editItem = OrderItemEntity(id = "oi_rejected", orderId = created.id, productId = prod2.id, productName = prod2.name, itemType = ItemType.PRODUCT.name, quantity = 2.0, unitPrice = 300.0, subtotal = 600.0)
        devA.repo.updateOrder(
            created.id,
            created.copy(itemsTotal = 600.0, shippingCost = 0.0, finalAmount = 600.0, paymentMethod = "مدفوع مسبقاً", paymentStatus = "PAID"),
            listOf(editItem),
            admin
        )

        // Sync both ways
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val ordA = devA.db.orderDao().getOrderById(created.id)!!
        val ordB = devB.db.orderDao().getOrderById(created.id)!!
        assertEquals(OrderStatus.PREPARING.name, ordA.status)
        assertEquals(OrderStatus.PREPARING.name, ordB.status)
        assertEquals(220.0, ordA.finalAmount, 0.001)
        assertEquals(220.0, ordB.finalAmount, 0.001)

        // Both devices reverted/kept ONLY original item (zero leaked items!)
        assertEquals(listOf(origItem.id), devA.db.orderDao().getItemsForOrderSync(created.id).map { it.id })
        assertEquals(listOf(origItem.id), devB.db.orderDao().getItemsForOrderSync(created.id).map { it.id })

        // Conflict recorded on both devices
        assertTrue(devA.db.syncDao().getAllConflicts().any { it.type == SyncConflictEntity.TYPE_ORDER_EDIT_STATUS_CONFLICT && it.entityId == created.id })
        assertTrue(devB.db.syncDao().getAllConflicts().any { it.type == SyncConflictEntity.TYPE_ORDER_EDIT_STATUS_CONFLICT && it.entityId == created.id })
    }

    // -------------------------------------------------------------------------
    // 7. 2-Device P2P Sync: Concurrent Edits on NEW Order (Atomic Whole-Order LWW)
    // -------------------------------------------------------------------------

    @Test
    fun twoDeviceSync_concurrentEditsOnNewOrder_latestHlcWinsAtomicallyWithoutMixingItems() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val devA = createSyncNode(transport, "dev_p3_conc_A", "جهاز A", 0)
        val devB = createSyncNode(transport, "dev_p3_conc_B", "جهاز B", 0)
        val token = "tok_p3_conc"
        val pass = "MatgariP3#2026!"

        seedBasicStore(devA)
        devA.engine.createNewStore(token, "store_p3_3", "متجر النور", pass, admin).getOrThrow()
        nowMs += 1_000L
        assertTrue(devB.engine.connectToExistingStore(token, pass).getOrThrow() is ConnectToStoreResult.Connected)

        val initItem = OrderItemEntity(id = "oi_init", orderId = "ord_conc", productId = prod1.id, productName = prod1.name, itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 200.0, subtotal = 200.0)
        val created = devA.repo.createOrder(
            OrderEntity(id = "ord_conc", customerName = "ندى", customerPhone = "01066667777", itemsTotal = 200.0, shippingCost = 20.0, finalAmount = 220.0, paymentMethod = "عند الاستلام"),
            listOf(initItem),
            admin
        )
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // OFFLINE: Device A edits first (items A1 + A2, final = 310)
        val itemA1 = OrderItemEntity(id = "oi_A1", orderId = created.id, productId = prod1.id, productName = prod1.name, itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 200.0, subtotal = 200.0)
        val itemA2 = OrderItemEntity(id = "oi_A2", orderId = created.id, productId = prod3.id, productName = prod3.name, itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 100.0, subtotal = 100.0)
        devA.repo.updateOrder(
            created.id,
            created.copy(itemsTotal = 300.0, shippingCost = 10.0, finalAmount = 310.0, notes = "تعديل A"),
            listOf(itemA1, itemA2),
            admin
        )

        // Ensure Device B's HLC is strictly greater than Device A's edit HLC
        Thread.sleep(15)
        val itemB1 = OrderItemEntity(id = "oi_B1", orderId = created.id, productId = prod2.id, productName = prod2.name, itemType = ItemType.PRODUCT.name, quantity = 2.0, unitPrice = 300.0, subtotal = 600.0)
        devB.repo.updateOrder(
            created.id,
            created.copy(itemsTotal = 600.0, shippingCost = 40.0, finalAmount = 640.0, notes = "تعديل B"),
            listOf(itemB1),
            admin
        )

        // Sync both ways
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val ordA = devA.db.orderDao().getOrderById(created.id)!!
        val ordB = devB.db.orderDao().getOrderById(created.id)!!
        assertEquals(640.0, ordA.finalAmount, 0.001)
        assertEquals(640.0, ordB.finalAmount, 0.001)
        assertEquals("تعديل B", ordA.notes)
        assertEquals("تعديل B", ordB.notes)

        // Atomic whole-order convergence: ONLY [itemB1] on both devices (no mixing of A1/A2!)
        assertEquals(listOf(itemB1.id), devA.db.orderDao().getItemsForOrderSync(created.id).map { it.id })
        assertEquals(listOf(itemB1.id), devB.db.orderDao().getItemsForOrderSync(created.id).map { it.id })

        // Concurrent edit conflict logged
        assertTrue(devA.db.syncDao().getAllConflicts().any { it.type == SyncConflictEntity.TYPE_ORDER_CONCURRENT_EDIT && it.entityId == created.id })
        assertTrue(devB.db.syncDao().getAllConflicts().any { it.type == SyncConflictEntity.TYPE_ORDER_CONCURRENT_EDIT && it.entityId == created.id })
    }

    private suspend fun seedBasicStore(node: DeviceNode) {
        node.db.userDao().insertUser(admin)
        node.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر النور"))
        node.db.categoryDao().insertCategory(CategoryEntity(id = "cat_p3", name = "ملابس"))
        node.db.accountDao().insertAccount(AccountEntity(id = "acc_cash", name = "الخزينة", type = "CASH", balance = 2000.0, isDefault = true))
        node.db.productDao().insertProduct(prod1)
        node.db.productDao().insertProduct(prod2)
        node.db.productDao().insertProduct(prod3)
    }
}
