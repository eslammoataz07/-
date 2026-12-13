package com.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.screens.CreateOrderDialog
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Part1AutoCustomerOrderTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var adminUser: UserEntity
    private lateinit var ordersOnlyUser: UserEntity
    private lateinit var product: ProductEntity

    @Before
    fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = StoreRepository(db)

        adminUser = UserEntity(
            id = "admin-p1",
            username = "admin",
            fullName = "المدير العام",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        ordersOnlyUser = UserEntity(
            id = "orders-only-p1",
            username = "orders_clerk",
            fullName = "موظف أوردرات",
            role = UserRole.SALES.name,
            permissions = Permissions.ORDERS_MANAGE
        )
        db.userDao().insertUser(adminUser)
        db.userDao().insertUser(ordersOnlyUser)
        db.storeSettingsDao().updateSettings(
            StoreSettingsEntity(id = 1, storeName = "متجري", defaultCountryCode = "+20")
        )
        db.accountDao().insertAccount(
            AccountEntity(id = "cash-1", name = "الخزينة الرئيسية", type = AccountType.CASH_DRAWER.name, balance = 1000.0, isDefault = true)
        )
        product = ProductEntity(
            id = "prod-p1",
            name = "تيشيرت قطن",
            sellPrice = 200.0,
            buyPrice = 100.0,
            currentStock = 50.0,
            itemType = ItemType.PRODUCT.name
        )
        db.productDao().insertProduct(product)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun makeOrderAndItem(
        orderId: String = java.util.UUID.randomUUID().toString(),
        customerId: String? = null,
        customerName: String = "أحمد علي",
        customerPhone: String = "01012345678",
        address: String = "القاهرة - مدينة نصر",
        paymentMethod: String = "عند الاستلام",
        price: Double = 200.0
    ): Pair<OrderEntity, List<OrderItemEntity>> {
        val item = OrderItemEntity(
            orderId = orderId,
            productId = product.id,
            productName = product.name,
            unitPrice = price,
            quantity = 1.0,
            discount = 0.0,
            subtotal = price,
            itemType = ItemType.PRODUCT.name
        )
        val order = OrderEntity(
            id = orderId,
            customerId = customerId,
            customerName = customerName,
            customerPhone = customerPhone,
            address = address,
            source = "WhatsApp",
            status = OrderStatus.NEW.name,
            itemsTotal = price,
            shippingCost = 30.0,
            discount = 0.0,
            finalAmount = price + 30.0,
            paymentMethod = paymentMethod,
            paymentStatus = "UNPAID"
        )
        return order to listOf(item)
    }

    @Test
    fun newCustomerWithValidPhone_isAutoRegisteredOnceAndAuditLogged() = runBlocking {
        val (order, items) = makeOrderAndItem(
            customerName = "محمود حسن",
            customerPhone = "01098765432",
            address = "الإسكندرية"
        )

        val outcome = repo.createOrderWithOutcome(order, items, adminUser)

        assertNotNull("Expected auto-created customer", outcome.autoCreatedCustomer)
        assertEquals(outcome.autoCreatedCustomer!!.id, outcome.order.customerId)
        val allCustomers = db.customerDao().getAllCustomersList()
        assertEquals(1, allCustomers.size)
        val saved = allCustomers.first()
        assertEquals("محمود حسن", saved.name)
        assertEquals("01098765432", saved.phone)
        assertEquals("01098765432", saved.whatsapp)
        assertEquals("الإسكندرية", saved.address)
        assertTrue(saved.notes.contains("أُنشئ تلقائيًا من طلب أونلاين"))
        assertTrue(saved.notes.contains(outcome.order.orderNumber.toString()))

        val logs = db.auditLogDao().getAllLogs().first()
        assertTrue(
            "Expected audit log for auto-registered customer",
            logs.any { it.action.contains("عميل تلقائي") && it.details.contains("محمود حسن") }
        )
    }

    @Test
    fun phoneFormatVariations_matchExistingCustomerWithoutDuplicatingOrOverwriting() = runBlocking {
        val existing = CustomerEntity(
            id = "cust-existing",
            name = "الاسم الأصلي المسجل",
            phone = "01012345678",
            whatsapp = "01012345678",
            address = "العنوان الأصلي",
            notes = "ملاحظة قديمة"
        )
        db.customerDao().insertCustomer(existing)

        val variations = listOf(
            "+20 10-1234-5678",
            "00201012345678",
            "٠١٠١٢٣٤٥٦٧٨",
            "+20 010 1234 5678"
        )

        for ((idx, rawPhone) in variations.withIndex()) {
            val (order, items) = makeOrderAndItem(
                customerName = "اسم مختلف $idx",
                customerPhone = rawPhone,
                address = "عنوان مختلف $idx"
            )
            val outcome = repo.createOrderWithOutcome(order, items, adminUser)
            assertNull("Should not auto-create duplicate for $rawPhone", outcome.autoCreatedCustomer)
            assertEquals(existing.id, outcome.order.customerId)
            assertEquals(existing.id, outcome.linkedExistingCustomer?.id)
        }

        val allCustomers = db.customerDao().getAllCustomersList()
        assertEquals(1, allCustomers.size)
        val untouched = allCustomers.first()
        assertEquals("الاسم الأصلي المسجل", untouched.name)
        assertEquals("العنوان الأصلي", untouched.address)
        assertEquals("ملاحظة قديمة", untouched.notes)
    }

    @Test
    fun multipleExistingMatchesByPhone_picksMostRecentlyActiveWithNotice() = runBlocking {
        val older = CustomerEntity(
            id = "cust-old",
            name = "عميل قديم",
            phone = "01055556666",
            updatedAt = 1_000L,
            isActive = true
        )
        val newer = CustomerEntity(
            id = "cust-new",
            name = "عميل أحدث",
            phone = "+20 10 5555 6666",
            updatedAt = 5_000L,
            isActive = true
        )
        db.customerDao().insertCustomer(older)
        db.customerDao().insertCustomer(newer)

        val (order, items) = makeOrderAndItem(customerName = "أي اسم", customerPhone = "01055556666")
        val outcome = repo.createOrderWithOutcome(order, items, adminUser)

        assertEquals("cust-new", outcome.order.customerId)
        assertNull(outcome.autoCreatedCustomer)
        assertNotNull(outcome.customerNotice)
        assertTrue(outcome.customerNotice!!.contains("عميل أحدث"))
        assertEquals(2, db.customerDao().getAllCustomersList().size)
    }

    @Test
    fun emptyOrInvalidPhone_savesOrderWithoutCreatingCustomerAndReturnsNotice() = runBlocking {
        val (orderEmpty, itemsEmpty) = makeOrderAndItem(customerName = "عميل بلا رقم", customerPhone = "")
        val out1 = repo.createOrderWithOutcome(orderEmpty, itemsEmpty, adminUser)
        assertNull(out1.order.customerId)
        assertNull(out1.autoCreatedCustomer)
        assertNotNull(out1.customerNotice)
        assertTrue(out1.customerNotice!!.contains("لم يُسجَّل العميل"))

        val (orderInvalid, itemsInvalid) = makeOrderAndItem(customerName = "عميل رقم قصير", customerPhone = "123")
        val out2 = repo.createOrderWithOutcome(orderInvalid, itemsInvalid, adminUser)
        assertNull(out2.order.customerId)
        assertNull(out2.autoCreatedCustomer)
        assertNotNull(out2.customerNotice)

        assertEquals(0, db.customerDao().getAllCustomersList().size)
    }

    @Test
    fun sameNameWithTwoDifferentPhones_createsTwoSeparateCustomers() = runBlocking {
        val (order1, items1) = makeOrderAndItem(customerName = "محمد أحمد", customerPhone = "01011112222")
        val (order2, items2) = makeOrderAndItem(customerName = "محمد أحمد", customerPhone = "01133334444")

        val out1 = repo.createOrderWithOutcome(order1, items1, adminUser)
        val out2 = repo.createOrderWithOutcome(order2, items2, adminUser)

        assertNotNull(out1.autoCreatedCustomer)
        assertNotNull(out2.autoCreatedCustomer)
        assertNotEquals(out1.order.customerId, out2.order.customerId)
        assertEquals(2, db.customerDao().getAllCustomersList().size)
    }

    @Test
    fun duplicateRetryWithSameOrderId_doesNotCreateDuplicateCustomerOrOrder() = runBlocking {
        val fixedOrderId = "fixed-order-attempt-1"
        val (order, items) = makeOrderAndItem(
            orderId = fixedOrderId,
            customerName = "سارة خالد",
            customerPhone = "01288889999"
        )

        val first = repo.createOrderWithOutcome(order, items, adminUser)
        assertNotNull(first.autoCreatedCustomer)

        try {
            repo.createOrderWithOutcome(order, items, adminUser)
            fail("Expected duplicate order id rejection")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("تم حفظ هذا الطلب مسبقاً"))
        }

        assertEquals(1, db.customerDao().getAllCustomersList().size)
        assertEquals(1, db.orderDao().getAllOrders().first().size)
    }

    @Test
    fun orderFailure_rollsBackTransactionWithNoOrphanCustomer() = runBlocking {
        val (badOrder, items) = makeOrderAndItem(
            customerName = "عميل فاشل",
            customerPhone = "01544443333"
        )
        // Tamper finalAmount so validation rejects
        val broken = badOrder.copy(finalAmount = 9999.0)

        try {
            repo.createOrderWithOutcome(broken, items, adminUser)
            fail("Expected validation failure")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        assertEquals(0, db.customerDao().getAllCustomersList().size)
        assertEquals(0, db.orderDao().getAllOrders().first().size)
    }

    @Test
    fun subsequentCreditDelivery_usesAutoRegisteredCustomer() = runBlocking {
        val (order, items) = makeOrderAndItem(
            customerName = "يوسف طارق",
            customerPhone = "01077778888",
            paymentMethod = "آجل"
        )
        val outcome = repo.createOrderWithOutcome(order, items, adminUser)
        val createdCustomerId = outcome.order.customerId!!

        repo.updateOrderStatus(outcome.order.id, OrderStatus.DELIVERED, adminUser)

        val updatedOrder = db.orderDao().getOrderById(outcome.order.id)!!
        assertNotNull(updatedOrder.saleId)
        val sale = db.saleDao().getSaleById(updatedOrder.saleId!!)!!
        assertEquals(createdCustomerId, sale.customerId)
        assertEquals(230.0, sale.remainingAmount, 0.005)

        val cust = db.customerDao().getCustomerById(createdCustomerId)!!
        assertEquals(230.0, cust.balance, 0.005)
    }

    @Test
    fun userWithOrdersManageOnly_canAutoRegisterCustomerOnOrder_whileDirectCustomerInsertStillDenied() = runBlocking {
        val (order, items) = makeOrderAndItem(
            customerName = "عميل من موظف أوردرات",
            customerPhone = "01022223333"
        )

        val outcome = repo.createOrderWithOutcome(order, items, ordersOnlyUser)
        assertNotNull(outcome.autoCreatedCustomer)
        assertEquals(1, db.customerDao().getAllCustomersList().size)

        // Direct insertCustomer must still require CUSTOMERS_VIEW / CUSTOMERS_MANAGE
        try {
            repo.insertCustomer(
                CustomerEntity(name = "محاولة مباشرة", phone = "01099998888"),
                ordersOnlyUser
            )
            fail("Direct customer insert must remain forbidden without customer permissions")
        } catch (_: SecurityException) {
            // expected
        }
    }

    @Test
    fun createOrderDialog_showsAutoRegisterOrLinkHintBasedOnTypedPhone() {
        val existing = CustomerEntity(
            id = "c-ui-1",
            name = "خالد محمود",
            phone = "01012345678"
        )
        composeRule.setContent {
            MaterialTheme {
                CreateOrderDialog(
                    products = listOf(product),
                    customers = listOf(existing),
                    currency = "ج.م",
                    onDismiss = {},
                    onAddNewCustomer = {},
                    onConfirm = { _, _ -> },
                    defaultCountryCode = "+20"
                )
            }
        }

        composeRule.onNodeWithTag("create_order_form_list")
            .performScrollToNode(hasTestTag("order_customer_auto_register_hint"))
        composeRule.onNodeWithTag("order_customer_auto_register_hint")
            .assertIsDisplayed()
            .assertTextContains("لن يُسجَّل عميل تلقائيًا", substring = true)

        composeRule.onNodeWithTag("create_order_form_list")
            .performScrollToNode(hasTestTag("order_customer_phone"))
        composeRule.onNodeWithTag("order_customer_phone").performTextInput("+20 10 1234 5678")
        composeRule.onNodeWithTag("create_order_form_list")
            .performScrollToNode(hasTestTag("order_customer_auto_register_hint"))
        composeRule.onNodeWithTag("order_customer_auto_register_hint")
            .assertIsDisplayed()
            .assertTextContains("سيُربط بالعميل: خالد محمود", substring = true)
    }

    @Test
    fun createOrderDialog_showsWillAutoRegisterHintForNewValidPhone() {
        composeRule.setContent {
            MaterialTheme {
                CreateOrderDialog(
                    products = listOf(product),
                    customers = emptyList(),
                    currency = "ج.م",
                    onDismiss = {},
                    onAddNewCustomer = {},
                    onConfirm = { _, _ -> },
                    defaultCountryCode = "+20"
                )
            }
        }

        composeRule.onNodeWithTag("create_order_form_list")
            .performScrollToNode(hasTestTag("order_customer_phone"))
        composeRule.onNodeWithTag("order_customer_phone").performTextInput("01155554444")
        composeRule.onNodeWithTag("create_order_form_list")
            .performScrollToNode(hasTestTag("order_customer_auto_register_hint"))
        composeRule.onNodeWithTag("order_customer_auto_register_hint")
            .assertIsDisplayed()
            .assertTextContains("سيُسجَّل العميل تلقائيًا في قائمة العملاء عند الحفظ", substring = true)
    }
}
