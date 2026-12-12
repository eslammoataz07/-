package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.*
import com.example.util.invoice.InvoiceDocument
import com.example.util.invoice.WaybillDocument
import com.example.util.invoice.defaultCodAmount
import com.example.util.invoice.formatWhatsAppShippingMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OrderDiscountTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var ordersOnlyUser: UserEntity
    private lateinit var ordersWithDiscountUser: UserEntity
    private lateinit var ordersWithBelowMinUser: UserEntity
    private lateinit var accMain: AccountEntity

    @Before
    fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = StoreRepository(db)

        admin = UserEntity(
            id = "u_admin_od",
            username = "admin_od",
            fullName = "مدير النظام",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        ordersOnlyUser = UserEntity(
            id = "u_orders_only",
            username = "orders_only",
            fullName = "موظف طلبات بدون خصم",
            role = UserRole.SALES.name,
            permissions = listOf(Permissions.ORDERS_MANAGE, Permissions.POS_SELL).joinToString(","),
            isActive = true
        )
        ordersWithDiscountUser = UserEntity(
            id = "u_orders_disc",
            username = "orders_disc",
            fullName = "موظف طلبات بخصم",
            role = UserRole.SALES.name,
            permissions = listOf(Permissions.ORDERS_MANAGE, Permissions.POS_SELL, Permissions.POS_DISCOUNT).joinToString(","),
            isActive = true
        )
        ordersWithBelowMinUser = UserEntity(
            id = "u_orders_below_min",
            username = "orders_below_min",
            fullName = "مشرف طلبات",
            role = UserRole.CUSTOM.name,
            permissions = listOf(
                Permissions.ORDERS_MANAGE,
                Permissions.POS_SELL,
                Permissions.POS_DISCOUNT,
                Permissions.POS_BELOW_MIN_PRICE
            ).joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(ordersOnlyUser)
        db.userDao().insertUser(ordersWithDiscountUser)
        db.userDao().insertUser(ordersWithBelowMinUser)

        accMain = AccountEntity(
            id = "acc_main_od",
            name = "الخزينة الرئيسية",
            type = "CASH",
            balance = 1000.0,
            isDefault = true
        )
        repo.insertAccount(accMain, admin)
    }

    @After
    fun tearDown() {
        db.close()
    }

    // =========================================================================
    // 1. Pure Calculator: Amount, Percentage, Rounding, Arabic Digits, Bounds
    // =========================================================================

    @Test
    fun calculator_percentRounding_15PercentOf99_99_equals15_00_andExcludesShipping() {
        val item = OrderItemEntity(
            id = "oi_round_1",
            orderId = "",
            productId = "p1",
            productName = "قميص",
            unitPrice = 99.99,
            quantity = 1.0,
            discount = 0.0,
            subtotal = 99.99,
            itemType = ItemType.PRODUCT.name
        )
        val summary = OrderDiscountCalculator.calculateOrderTotals(
            items = listOf(item),
            rawOrderDiscountInput = "١٥", // Arabic digits 15%
            orderDiscountMode = OrderDiscountMode.PERCENT,
            rawShippingInput = "٥٠" // Arabic digits 50 shipping (excluded from % base!)
        )
        assertTrue(summary.isValid)
        assertEquals(99.99, summary.itemsGrossTotal, 0.0001)
        assertEquals(0.0, summary.itemsDiscountTotal, 0.0001)
        assertEquals(99.99, summary.itemsNetTotal, 0.0001)
        assertEquals(15.00, summary.orderDiscountAmount, 0.0001)
        assertEquals(15.0, summary.orderDiscountPercent!!, 0.0001)
        assertEquals(50.00, summary.shippingCost, 0.0001)
        // finalAmount = 99.99 - 15.00 + 50.00 = 134.99 (shipping NOT discounted)
        assertEquals(134.99, summary.finalAmount, 0.0001)
    }

    @Test
    fun calculator_orderPercentBase_isNetAfterItemDiscounts_beforeShipping() {
        val item1 = OrderItemEntity(
            id = "oi_net_1",
            orderId = "",
            productId = "p1",
            productName = "منتج",
            unitPrice = 100.0,
            quantity = 2.0,
            discount = 40.0,
            subtotal = calcLineSubtotal(100.0, 2.0, 40.0), // 160.0
            itemType = ItemType.PRODUCT.name
        )
        val item2 = OrderItemEntity(
            id = "oi_net_2",
            orderId = "",
            productId = "s1",
            productName = "خدمة",
            unitPrice = 50.0,
            quantity = 1.0,
            discount = 10.0,
            subtotal = calcLineSubtotal(50.0, 1.0, 10.0), // 40.0
            itemType = ItemType.SERVICE.name
        )
        // Net items = 160 + 40 = 200. 10% of 200 = 20.0. Final = 200 - 20 + 30 = 210.0
        val summary = OrderDiscountCalculator.calculateOrderTotals(
            items = listOf(item1, item2),
            rawOrderDiscountInput = "10",
            orderDiscountMode = OrderDiscountMode.PERCENT,
            rawShippingInput = "30"
        )
        assertTrue(summary.isValid)
        assertEquals(250.0, summary.itemsGrossTotal, 0.0001)
        assertEquals(50.0, summary.itemsDiscountTotal, 0.0001)
        assertEquals(200.0, summary.itemsNetTotal, 0.0001)
        assertEquals(20.0, summary.orderDiscountAmount, 0.0001)
        assertEquals(70.0, summary.totalDiscount, 0.0001)
        assertEquals(210.0, summary.finalAmount, 0.0001)
    }

    @Test
    fun calculator_100PercentDiscount_zeroesItemsAndKeepsShipping() {
        val item = OrderItemEntity(
            id = "oi_100",
            orderId = "",
            productId = "p1",
            productName = "هدية",
            unitPrice = 75.50,
            quantity = 2.0,
            discount = 0.0,
            subtotal = 151.00
        )
        val summary = OrderDiscountCalculator.calculateOrderTotals(
            items = listOf(item),
            rawOrderDiscountInput = "100",
            orderDiscountMode = OrderDiscountMode.PERCENT,
            rawShippingInput = "25.50"
        )
        assertTrue(summary.isValid)
        assertEquals(151.00, summary.orderDiscountAmount, 0.0001)
        assertEquals(25.50, summary.finalAmount, 0.0001)
    }

    @Test
    fun calculator_rejectsInvalidBounds_overLimit_negative_andNegativeShipping() {
        val item = OrderItemEntity(
            id = "oi_b",
            orderId = "",
            productId = "p1",
            productName = "صنف",
            unitPrice = 100.0,
            quantity = 1.0,
            discount = 0.0,
            subtotal = 100.0
        )

        val overAmount = OrderDiscountCalculator.calculateOrderTotals(
            items = listOf(item),
            rawOrderDiscountInput = "120",
            orderDiscountMode = OrderDiscountMode.AMOUNT,
            rawShippingInput = "20"
        )
        assertFalse(overAmount.isValid)
        assertNotNull(overAmount.errorMessage)

        val overPercent = OrderDiscountCalculator.calculateOrderTotals(
            items = listOf(item),
            rawOrderDiscountInput = "101",
            orderDiscountMode = OrderDiscountMode.PERCENT,
            rawShippingInput = "20"
        )
        assertFalse(overPercent.isValid)
        assertNotNull(overPercent.errorMessage)

        val negativeDisc = OrderDiscountCalculator.calculateOrderTotals(
            items = listOf(item),
            rawOrderDiscountInput = "-5",
            orderDiscountMode = OrderDiscountMode.AMOUNT,
            rawShippingInput = "20"
        )
        assertFalse(negativeDisc.isValid)
        assertNotNull(negativeDisc.errorMessage)

        val negativeShipping = OrderDiscountCalculator.calculateOrderTotals(
            items = listOf(item),
            rawOrderDiscountInput = "10",
            orderDiscountMode = OrderDiscountMode.AMOUNT,
            rawShippingInput = "-10"
        )
        assertFalse(negativeShipping.isValid)
        assertNotNull(negativeShipping.errorMessage)

        val itemOverGross = OrderDiscountCalculator.evaluateItemDiscount(
            unitPrice = 50.0,
            quantity = 2.0,
            rawDiscountInput = "105",
            mode = OrderDiscountMode.AMOUNT
        )
        assertFalse(itemOverGross.isValid)
        assertNotNull(itemOverGross.errorMessage)

        val itemOverPct = OrderDiscountCalculator.evaluateItemDiscount(
            unitPrice = 50.0,
            quantity = 2.0,
            rawDiscountInput = "120",
            mode = OrderDiscountMode.PERCENT
        )
        assertFalse(itemOverPct.isValid)
        assertNotNull(itemOverPct.errorMessage)
    }

    @Test
    fun calculator_quantityChange_recalculatesItemAndClipsFixedOrderDiscount() {
        val item = OrderItemEntity(
            id = "oi_qty_1",
            orderId = "",
            productId = "p1",
            productName = "منتج",
            unitPrice = 50.0,
            quantity = 3.0,
            discount = 15.0, // 10% of 150
            subtotal = 135.0
        )

        // Percentage item discount scales cleanly when qty changes 3 -> 1 (gross=50, 10%=5, sub=45)
        // Fixed order discount was 80.0 > new itemsNetTotal (45.0) -> clipped to 45.0!
        val resPercent = OrderDiscountCalculator.recalculateItemOnQuantityChange(
            item = item,
            newQuantity = 1.0,
            itemDiscountMode = OrderDiscountMode.PERCENT,
            itemDiscountPercent = 10.0,
            otherItemsNetTotal = 0.0,
            currentFixedOrderDiscount = 80.0,
            orderDiscountMode = OrderDiscountMode.AMOUNT
        )
        assertEquals(5.0, resPercent.updatedItem.discount, 0.0001)
        assertEquals(45.0, resPercent.updatedItem.subtotal, 0.0001)
        assertEquals(45.0, resPercent.clippedOrderDiscount!!, 0.0001)
        assertFalse(resPercent.itemDiscountClipped)

        // Fixed item discount of 60 on qty=2 (gross=100) clipped to 50 when qty drops to 1 (gross=50)
        val fixedDiscItem = item.copy(quantity = 2.0, discount = 60.0, subtotal = 40.0)
        val resFixed = OrderDiscountCalculator.recalculateItemOnQuantityChange(
            item = fixedDiscItem,
            newQuantity = 1.0,
            itemDiscountMode = OrderDiscountMode.AMOUNT,
            itemDiscountPercent = null,
            otherItemsNetTotal = 0.0,
            currentFixedOrderDiscount = 0.0,
            orderDiscountMode = OrderDiscountMode.AMOUNT
        )
        assertEquals(50.0, resFixed.updatedItem.discount, 0.0001)
        assertEquals(0.0, resFixed.updatedItem.subtotal, 0.0001)
        assertTrue(resFixed.itemDiscountClipped)
    }

    // =========================================================================
    // 2. Repository: Bounds & Shared Permission Enforcement (POS_DISCOUNT & POS_BELOW_MIN_PRICE)
    // =========================================================================

    @Test
    fun createOrder_rejectsOverLimitItemOrOrderDiscount_andNegativeDiscount() = runBlocking {
        val prod = ProductEntity(id = "p_b1", name = "صنف 1", sellPrice = 100.0, buyPrice = 50.0, currentStock = 20.0)
        db.productDao().insertProduct(prod)

        // Over-limit order discount (120 > 100)
        var orderOverRejected = false
        try {
            repo.createOrder(
                order = OrderEntity(
                    id = "ord_over_1",
                    customerName = "عميل",
                    itemsTotal = 100.0,
                    discount = 120.0,
                    shippingCost = 50.0,
                    finalAmount = 50.0,
                    paymentMethod = "عند الاستلام"
                ),
                items = listOf(
                    OrderItemEntity(orderId = "ord_over_1", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, discount = 0.0, subtotal = 100.0)
                ),
                currentUser = admin
            )
        } catch (_: IllegalArgumentException) {
            orderOverRejected = true
        }
        assertTrue("Order discount > itemsTotal must be rejected", orderOverRejected)

        // Over-limit item discount (110 > 100)
        var itemOverRejected = false
        try {
            repo.createOrder(
                order = OrderEntity(
                    id = "ord_over_2",
                    customerName = "عميل",
                    itemsTotal = 0.0,
                    discount = 0.0,
                    shippingCost = 20.0,
                    finalAmount = 20.0,
                    paymentMethod = "عند الاستلام"
                ),
                items = listOf(
                    OrderItemEntity(orderId = "ord_over_2", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, discount = 110.0, subtotal = 0.0)
                ),
                currentUser = admin
            )
        } catch (_: IllegalArgumentException) {
            itemOverRejected = true
        }
        assertTrue("Item discount > line gross must be rejected", itemOverRejected)

        // Negative order discount
        var negRejected = false
        try {
            repo.createOrder(
                order = OrderEntity(
                    id = "ord_neg_1",
                    customerName = "عميل",
                    itemsTotal = 100.0,
                    discount = -10.0,
                    shippingCost = 0.0,
                    finalAmount = 110.0,
                    paymentMethod = "عند الاستلام"
                ),
                items = listOf(
                    OrderItemEntity(orderId = "ord_neg_1", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, discount = 0.0, subtotal = 100.0)
                ),
                currentUser = admin
            )
        } catch (_: IllegalArgumentException) {
            negRejected = true
        }
        assertTrue("Negative order discount must be rejected", negRejected)
    }

    @Test
    fun createOrder_requiresPosDiscountPermission_forItemOrOrderDiscount() = runBlocking {
        val prod = ProductEntity(id = "p_perm_1", name = "منتج صلاحية", sellPrice = 100.0, buyPrice = 50.0, currentStock = 20.0)
        db.productDao().insertProduct(prod)

        // 1. Without POS_DISCOUNT, order-level discount MUST throw SecurityException
        var blockedOrderDisc = false
        try {
            repo.createOrder(
                order = OrderEntity(
                    id = "ord_no_perm_1",
                    customerName = "عميل",
                    itemsTotal = 100.0,
                    discount = 10.0,
                    shippingCost = 20.0,
                    finalAmount = 110.0,
                    paymentMethod = "عند الاستلام"
                ),
                items = listOf(
                    OrderItemEntity(orderId = "ord_no_perm_1", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, discount = 0.0, subtotal = 100.0)
                ),
                currentUser = ordersOnlyUser
            )
        } catch (_: SecurityException) {
            blockedOrderDisc = true
        }
        assertTrue("Order-level discount must be blocked without POS_DISCOUNT", blockedOrderDisc)

        // 2. Without POS_DISCOUNT, item-level discount MUST throw SecurityException
        var blockedItemDisc = false
        try {
            repo.createOrder(
                order = OrderEntity(
                    id = "ord_no_perm_2",
                    customerName = "عميل",
                    itemsTotal = 90.0,
                    discount = 0.0,
                    shippingCost = 20.0,
                    finalAmount = 110.0,
                    paymentMethod = "عند الاستلام"
                ),
                items = listOf(
                    OrderItemEntity(orderId = "ord_no_perm_2", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, discount = 10.0, subtotal = 90.0)
                ),
                currentUser = ordersOnlyUser
            )
        } catch (_: SecurityException) {
            blockedItemDisc = true
        }
        assertTrue("Item-level discount must be blocked without POS_DISCOUNT", blockedItemDisc)

        // 3. Without POS_DISCOUNT, 0-discount order MUST succeed
        val zeroDiscOrder = repo.createOrder(
            order = OrderEntity(
                id = "ord_no_perm_ok",
                customerName = "عميل",
                itemsTotal = 100.0,
                discount = 0.0,
                shippingCost = 20.0,
                finalAmount = 120.0,
                paymentMethod = "عند الاستلام"
            ),
            items = listOf(
                OrderItemEntity(orderId = "ord_no_perm_ok", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, discount = 0.0, subtotal = 100.0)
            ),
            currentUser = ordersOnlyUser
        )
        assertEquals(120.0, zeroDiscOrder.finalAmount, 0.0001)

        // 4. With POS_DISCOUNT, discounted order MUST succeed
        val discOrder = repo.createOrder(
            order = OrderEntity(
                id = "ord_with_perm_ok",
                customerName = "عميل",
                itemsTotal = 90.0,
                discount = 10.0,
                shippingCost = 20.0,
                finalAmount = 100.0,
                paymentMethod = "عند الاستلام"
            ),
            items = listOf(
                OrderItemEntity(orderId = "ord_with_perm_ok", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, discount = 10.0, subtotal = 90.0)
            ),
            currentUser = ordersWithDiscountUser
        )
        assertEquals(10.0, discOrder.discount, 0.0001)
        assertEquals(100.0, discOrder.finalAmount, 0.0001)
    }

    @Test
    fun createOrder_andCreateSale_enforceIdenticalMinAllowedPriceRule_includingProportionalOrderDiscount() = runBlocking {
        val prodA = ProductEntity(
            id = "p_min_ord_a",
            name = "منتج أ",
            sellPrice = 100.0,
            buyPrice = 60.0,
            minAllowedPrice = 85.0,
            currentStock = 50.0
        )
        val prodB = ProductEntity(
            id = "p_min_ord_b",
            name = "منتج ب",
            sellPrice = 100.0,
            buyPrice = 40.0,
            minAllowedPrice = 50.0,
            currentStock = 50.0
        )
        db.productDao().insertProduct(prodA)
        db.productDao().insertProduct(prodB)

        // Case A: Line discount pushes prodA effective unit price to 80 < 85 -> blocked without POS_BELOW_MIN_PRICE
        var blockedByLine = false
        try {
            repo.createOrder(
                order = OrderEntity(
                    id = "ord_min_line",
                    customerName = "عميل",
                    itemsTotal = 80.0,
                    discount = 0.0,
                    shippingCost = 0.0,
                    finalAmount = 80.0,
                    paymentMethod = "عند الاستلام"
                ),
                items = listOf(
                    OrderItemEntity(orderId = "ord_min_line", productId = prodA.id, productName = prodA.name, unitPrice = 100.0, quantity = 1.0, discount = 20.0, subtotal = 80.0)
                ),
                currentUser = ordersWithDiscountUser
            )
        } catch (_: SecurityException) {
            blockedByLine = true
        }
        assertTrue("Line discount below minAllowedPrice must be blocked in orders", blockedByLine)

        // Case B: Proportional order discount (40 on 200 net => 20 each => prodA effective = 80 < 85)
        var blockedByOrderShare = false
        try {
            repo.createOrder(
                order = OrderEntity(
                    id = "ord_min_prop",
                    customerName = "عميل",
                    itemsTotal = 200.0,
                    discount = 40.0,
                    shippingCost = 25.0,
                    finalAmount = 185.0,
                    paymentMethod = "عند الاستلام"
                ),
                items = listOf(
                    OrderItemEntity(orderId = "ord_min_prop", productId = prodA.id, productName = prodA.name, unitPrice = 100.0, quantity = 1.0, discount = 0.0, subtotal = 100.0),
                    OrderItemEntity(orderId = "ord_min_prop", productId = prodB.id, productName = prodB.name, unitPrice = 100.0, quantity = 1.0, discount = 0.0, subtotal = 100.0)
                ),
                currentUser = ordersWithDiscountUser
            )
        } catch (_: SecurityException) {
            blockedByOrderShare = true
        }
        assertTrue("Proportional order discount below minAllowedPrice must be blocked without POS_BELOW_MIN_PRICE", blockedByOrderShare)

        // Parity check: same discount in POS createSale is also blocked for ordersWithDiscountUser
        var blockedInPos = false
        try {
            repo.createSale(
                sale = SaleEntity(
                    id = "sale_min_prop_parity",
                    customerName = "عميل نقدي",
                    totalAmount = 200.0,
                    discountAmount = 40.0,
                    finalAmount = 160.0,
                    paidAmount = 160.0,
                    remainingAmount = 0.0,
                    accountId = accMain.id
                ),
                items = listOf(
                    SaleItemEntity(saleId = "sale_min_prop_parity", productId = prodA.id, productName = prodA.name, unitPrice = 100.0, buyCost = 60.0, quantity = 1.0, discount = 0.0, subtotal = 100.0),
                    SaleItemEntity(saleId = "sale_min_prop_parity", productId = prodB.id, productName = prodB.name, unitPrice = 100.0, buyCost = 40.0, quantity = 1.0, discount = 0.0, subtotal = 100.0)
                ),
                currentUser = ordersWithDiscountUser
            )
        } catch (_: SecurityException) {
            blockedInPos = true
        }
        assertTrue("POS createSale must enforce the exact same shared rule", blockedInPos)

        // Same order MUST succeed WITH POS_BELOW_MIN_PRICE
        val allowedOrder = repo.createOrder(
            order = OrderEntity(
                id = "ord_min_prop_ok",
                customerName = "عميل",
                itemsTotal = 200.0,
                discount = 40.0,
                shippingCost = 25.0,
                finalAmount = 185.0,
                paymentMethod = "عند الاستلام"
            ),
            items = listOf(
                OrderItemEntity(orderId = "ord_min_prop_ok", productId = prodA.id, productName = prodA.name, unitPrice = 100.0, quantity = 1.0, discount = 0.0, subtotal = 100.0),
                OrderItemEntity(orderId = "ord_min_prop_ok", productId = prodB.id, productName = prodB.name, unitPrice = 100.0, quantity = 1.0, discount = 0.0, subtotal = 100.0)
            ),
            currentUser = ordersWithBelowMinUser
        )
        assertEquals(185.0, allowedOrder.finalAmount, 0.0001)

        // Exact boundary (100 - 15 = 85 == minAllowedPrice) MUST succeed without POS_BELOW_MIN_PRICE
        val boundaryOrder = repo.createOrder(
            order = OrderEntity(
                id = "ord_min_boundary",
                customerName = "عميل",
                itemsTotal = 85.0,
                discount = 0.0,
                shippingCost = 0.0,
                finalAmount = 85.0,
                paymentMethod = "عند الاستلام"
            ),
            items = listOf(
                OrderItemEntity(orderId = "ord_min_boundary", productId = prodA.id, productName = prodA.name, unitPrice = 100.0, quantity = 1.0, discount = 15.0, subtotal = 85.0)
            ),
            currentUser = ordersWithDiscountUser
        )
        assertEquals(85.0, boundaryOrder.finalAmount, 0.0001)
    }

    // =========================================================================
    // 3. Delivery -> SaleEntity, Stock, Account/Customer Balance, Return, Waybill & Reports
    // =========================================================================

    @Test
    fun deliverDiscountedOrder_cod_createsMatchingSale_updatesStockAccountInvoiceAndReturn() = runBlocking {
        val prod1 = ProductEntity(id = "p_del_1", name = "شنطة", sellPrice = 200.0, buyPrice = 120.0, currentStock = 10.0)
        val prod2 = ProductEntity(id = "p_del_2", name = "محفظة", sellPrice = 100.0, buyPrice = 50.0, currentStock = 10.0)
        db.productDao().insertProduct(prod1)
        db.productDao().insertProduct(prod2)

        // Item1: 200 * 1 - 20 = 180. Item2: 100 * 1 - 10 = 90. itemsNet = 270.
        // Order discount = 30. Shipping = 40. Final = 270 - 30 + 40 = 280.
        val order = repo.createOrder(
            order = OrderEntity(
                id = "ord_del_cod",
                customerName = "أحمد عميل",
                customerPhone = "01012345678",
                address = "القاهرة",
                itemsTotal = 270.0,
                discount = 30.0,
                shippingCost = 40.0,
                finalAmount = 280.0,
                paymentMethod = "عند الاستلام",
                paymentStatus = "UNPAID"
            ),
            items = listOf(
                OrderItemEntity(id = "oi_dc_1", orderId = "ord_del_cod", productId = prod1.id, productName = prod1.name, unitPrice = 200.0, buyCost = 120.0, quantity = 1.0, discount = 20.0, subtotal = 180.0),
                OrderItemEntity(id = "oi_dc_2", orderId = "ord_del_cod", productId = prod2.id, productName = prod2.name, unitPrice = 100.0, buyCost = 50.0, quantity = 1.0, discount = 10.0, subtotal = 90.0)
            ),
            currentUser = admin
        )

        // Verify Waybill & WhatsApp before delivery
        val orderItemsBefore = repo.getOrderItems(order.id)
        val waybill = WaybillDocument.from(order, orderItemsBefore, null, StoreSettingsEntity())
        assertEquals(280.0, defaultCodAmount(order), 0.0001)
        assertEquals(280.0, waybill.codAmount, 0.0001)
        assertEquals(60.0, waybill.totalDiscount, 0.0001) // 20 + 10 + 30
        val waMsg = formatWhatsAppShippingMessage(
            template = StoreSettingsEntity.DEFAULT_WHATSAPP_SHIPPING_TEMPLATE,
            customerName = order.customerName,
            orderNumber = order.orderNumber,
            shippingCompany = "بوسطة",
            trackingNumber = "TRK-99",
            codAmount = waybill.codAmount,
            currencySymbol = "ج.م",
            discountAmount = waybill.totalDiscount
        )
        assertTrue(waMsg.contains("280"))
        assertTrue(waMsg.contains("60"))

        // Deliver order
        repo.updateOrderStatus(order.id, OrderStatus.DELIVERED, admin)

        val delivered = db.orderDao().getOrderById(order.id)!!
        assertEquals(OrderStatus.DELIVERED.name, delivered.status)
        assertNotNull(delivered.saleId)

        val sale = db.saleDao().getSaleById(delivered.saleId!!)!!
        val saleItems = db.saleDao().getItemsForSaleSync(sale.id)
        assertEquals(300.0, sale.totalAmount, 0.0001) // gross before discounts
        assertEquals(60.0, sale.discountAmount, 0.0001) // 20 + 10 + 30
        assertEquals(280.0, sale.finalAmount, 0.0001) // 300 - 60 + 40 shipping
        assertEquals(280.0, sale.paidAmount, 0.0001)
        assertEquals(0.0, sale.remainingAmount, 0.0001)

        // Stock deducted
        assertEquals(9.0, db.productDao().getProductById(prod1.id)!!.currentStock, 0.0001)
        assertEquals(9.0, db.productDao().getProductById(prod2.id)!!.currentStock, 0.0001)

        // Account balance = 1000 + 280 = 1280
        assertEquals(1280.0, db.accountDao().getAccountById(accMain.id)!!.balance, 0.0001)

        // InvoiceDocument derives shipping = 40 and shows total discount = 60
        val invDoc = InvoiceDocument.fromSale(sale, saleItems, StoreSettingsEntity())
        assertEquals(40.0, invDoc.shippingCost, 0.0001)
        assertEquals(60.0, invDoc.discount, 0.0001)
        assertEquals(280.0, invDoc.finalAmount, 0.0001)

        // ProfitCalculator consistency: net sales revenue = 280, COGS = 120 + 50 = 170, gross profit = 110
        val profit = ProfitCalculator.calculate(
            periodSales = listOf(sale),
            periodSaleItems = saleItems,
            periodReturns = emptyList(),
            periodReturnItems = emptyList(),
            periodExpenses = emptyList(),
            periodIncomes = emptyList()
        )
        assertEquals(280.0, profit.netRevenue, 0.0001)
        assertEquals(170.0, profit.netCogs, 0.0001)
        assertEquals(110.0, profit.grossProfit, 0.0001)

        // Partial return of prod2 (1/3 of 270 net -> net without shipping = 240 -> share = 80.0; shipping excluded on partial return)
        val saleItem2 = saleItems.first { it.productId == prod2.id }
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = saleItem2.id,
                    productId = saleItem2.productId,
                    productName = saleItem2.productName,
                    quantity = 1.0,
                    unitPrice = saleItem2.unitPrice,
                    unitCost = saleItem2.buyCost,
                    subtotal = 80.0,
                    itemType = saleItem2.itemType
                )
            ),
            reason = "مرتجع جزئي",
            refundAccountId = accMain.id,
            currentUser = admin,
            shippingPolicy = ReturnShippingPolicy.FULL_RETURN_ONLY
        )
        val returnsAfterFirst = repo.getReturnsForSale(sale.id)
        assertEquals(1, returnsAfterFirst.size)
        assertEquals(80.0, returnsAfterFirst.first().totalAmount, 0.0001)

        // Final return of prod1 completes entire invoice -> remaining 200.0 (160 item + 40 shipping)
        val saleItem1 = saleItems.first { it.productId == prod1.id }
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = saleItem1.id,
                    productId = saleItem1.productId,
                    productName = saleItem1.productName,
                    quantity = 1.0,
                    unitPrice = saleItem1.unitPrice,
                    unitCost = saleItem1.buyCost,
                    subtotal = 200.0,
                    itemType = saleItem1.itemType
                )
            ),
            reason = "مرتجع متبقي",
            refundAccountId = accMain.id,
            currentUser = admin,
            shippingPolicy = ReturnShippingPolicy.FULL_RETURN_ONLY
        )
        val allReturns = repo.getReturnsForSale(sale.id)
        assertEquals(2, allReturns.size)
        assertEquals(280.0, sumMoney(allReturns.map { it.totalAmount }), 0.0001)
        assertEquals(1000.0, db.accountDao().getAccountById(accMain.id)!!.balance, 0.0001)
    }

    @Test
    fun deliverDiscountedOrder_credit_updatesCustomerBalanceWithDiscountedFinalAmountOnly() = runBlocking {
        val prod = ProductEntity(id = "p_cr_1", name = "ساعة", sellPrice = 300.0, buyPrice = 150.0, currentStock = 5.0)
        db.productDao().insertProduct(prod)
        val cust = CustomerEntity(id = "c_cr_1", name = "سارة عميلة آجل", phone = "01199998888", balance = 100.0)
        db.customerDao().insertCustomer(cust)

        // Gross 300, item discount 30 -> net 270, order discount 20 -> 250, shipping 30 -> final 280
        val order = repo.createOrder(
            order = OrderEntity(
                id = "ord_del_credit",
                customerId = cust.id,
                customerName = cust.name,
                customerPhone = cust.phone,
                itemsTotal = 270.0,
                discount = 20.0,
                shippingCost = 30.0,
                finalAmount = 280.0,
                paymentMethod = "آجل",
                paymentStatus = "UNPAID"
            ),
            items = listOf(
                OrderItemEntity(id = "oi_cr_1", orderId = "ord_del_credit", productId = prod.id, productName = prod.name, unitPrice = 300.0, buyCost = 150.0, quantity = 1.0, discount = 30.0, subtotal = 270.0)
            ),
            currentUser = admin
        )

        repo.updateOrderStatus(order.id, OrderStatus.DELIVERED, admin)

        val delivered = db.orderDao().getOrderById(order.id)!!
        val sale = db.saleDao().getSaleById(delivered.saleId!!)!!
        assertEquals(300.0, sale.totalAmount, 0.0001)
        assertEquals(50.0, sale.discountAmount, 0.0001)
        assertEquals(280.0, sale.finalAmount, 0.0001)
        assertEquals(0.0, sale.paidAmount, 0.0001)
        assertEquals(280.0, sale.remainingAmount, 0.0001)

        // Customer balance = 100 + 280 = 380; Account balance unchanged = 1000
        assertEquals(380.0, db.customerDao().getCustomerById(cust.id)!!.balance, 0.0001)
        assertEquals(1000.0, db.accountDao().getAccountById(accMain.id)!!.balance, 0.0001)
        assertEquals(4.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)
    }

    @Test
    fun persistedOrderAndItems_preserveDiscountColumnsWithoutSchemaChange() = runBlocking {
        val prod = ProductEntity(id = "p_sync_1", name = "منتج مزامنة", sellPrice = 80.0, buyPrice = 40.0, currentStock = 10.0)
        db.productDao().insertProduct(prod)

        val created = repo.createOrder(
            order = OrderEntity(
                id = "ord_sync_disc",
                customerName = "عميل مزامنة",
                itemsTotal = 140.0,
                discount = 15.50,
                shippingCost = 25.0,
                finalAmount = 149.50,
                paymentMethod = "عند الاستلام"
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_sync_1",
                    orderId = "ord_sync_disc",
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = 80.0,
                    quantity = 2.0,
                    discount = 20.0,
                    subtotal = 140.0
                )
            ),
            currentUser = admin
        )

        val reloadedOrder = db.orderDao().getOrderById(created.id)!!
        val reloadedItems = db.orderDao().getItemsForOrderSync(created.id)
        assertEquals(15.50, reloadedOrder.discount, 0.0001)
        assertEquals(140.0, reloadedOrder.itemsTotal, 0.0001)
        assertEquals(149.50, reloadedOrder.finalAmount, 0.0001)
        assertEquals(1, reloadedItems.size)
        assertEquals(20.0, reloadedItems.first().discount, 0.0001)
        assertEquals(140.0, reloadedItems.first().subtotal, 0.0001)
    }
}
