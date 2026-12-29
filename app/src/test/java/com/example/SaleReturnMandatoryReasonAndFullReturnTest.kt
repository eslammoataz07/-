package com.example

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.CustomerEntity
import com.example.data.model.ItemType
import com.example.data.model.OrderEntity
import com.example.data.model.OrderItemEntity
import com.example.data.model.OrderStatus
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.ReturnItemEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.SaleStatus
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.ui.screens.CreateSaleReturnDialog
import com.example.ui.screens.InvoiceDetailsDialog
import com.example.util.SaleReturnReasons
import com.example.util.ShareHelper
import com.example.util.invoice.InvoiceDocument
import com.example.util.invoice.InvoiceReturnSummary
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SaleReturnMandatoryReasonAndFullReturnTest {

    private lateinit var app: MatgariApp
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = app.database
        runBlocking {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                db.clearAllTables()
            }
            repo = app.repository
            admin = UserEntity(
                id = "u_admin_ret",
                username = "admin",
                fullName = "المدير",
                role = UserRole.ADMIN.name,
                pinCode = "",
                permissions = Permissions.getAllPermissions().joinToString(",")
            )
            db.userDao().insertUser(admin)
            app.authManager.setCurrentUserForTesting(admin)
            db.storeSettingsDao().upsertSettings(
                StoreSettingsEntity(id = 1, storeName = "متجر الاختبار", currencySymbol = "ج.م")
            )
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                db.clearAllTables()
            }
        }
    }

    @Test
    fun repository_rejectsBlankAndWhitespaceReason() = runBlocking {
        val acc = AccountEntity(id = "acc_cash", name = "الخزينة", type = AccountType.CASH_DRAWER.name, balance = 1000.0, isDefault = true)
        val prod = ProductEntity(id = "p_blank", name = "منتج", sellPrice = 100.0, buyPrice = 60.0, currentStock = 10.0)
        db.accountDao().insertAccount(acc)
        db.productDao().insertProduct(prod)

        val sale = SaleEntity(
            id = "s_blank",
            invoiceNumber = 101L,
            customerName = "عميل نقدي",
            totalAmount = 200.0,
            finalAmount = 200.0,
            paidAmount = 200.0,
            remainingAmount = 0.0,
            paymentMethod = "نقدي",
            accountId = acc.id,
            status = SaleStatus.COMPLETED.name
        )
        val item = SaleItemEntity(
            id = "si_blank",
            saleId = sale.id,
            productId = prod.id,
            productName = prod.name,
            itemType = ItemType.PRODUCT.name,
            quantity = 2.0,
            unitPrice = 100.0,
            buyCost = 60.0,
            subtotal = 200.0
        )
        db.saleDao().insertSale(sale)
        db.saleDao().insertSaleItems(listOf(item))

        for (badReason in listOf("", "   ", "\t\n")) {
            try {
                repo.createSaleReturn(
                    saleId = sale.id,
                    itemsToReturn = listOf(
                        ReturnItemEntity(
                            returnId = "",
                            saleItemId = item.id,
                            productId = prod.id,
                            productName = prod.name,
                            quantity = 1.0,
                            unitPrice = 100.0,
                            subtotal = 100.0
                        )
                    ),
                    reason = badReason,
                    refundAccountId = acc.id,
                    currentUser = admin
                )
                fail("Expected IllegalArgumentException for blank reason '$badReason'")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message.orEmpty().contains("سبب المرتجع"))
            }
        }
        assertEquals(0, repo.getReturnsForSale(sale.id).size)
        assertEquals(10.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
    }

    @Test
    fun repository_rejectsReturningMoreThanSoldAndMoreThanRemaining() = runBlocking {
        val acc = AccountEntity(id = "acc_cash", name = "الخزينة", type = AccountType.CASH_DRAWER.name, balance = 1000.0, isDefault = true)
        val prod = ProductEntity(id = "p_cap", name = "منتج حد كمية", sellPrice = 50.0, buyPrice = 30.0, currentStock = 10.0)
        db.accountDao().insertAccount(acc)
        db.productDao().insertProduct(prod)

        val sale = repo.createSale(
            sale = SaleEntity(
                id = "s_cap_test",
                customerName = "عميل نقدي",
                totalAmount = 150.0,
                discountAmount = 0.0,
                taxAmount = 0.0,
                finalAmount = 150.0,
                paidAmount = 150.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = acc.id,
                notes = ""
            ),
            items = listOf(
                SaleItemEntity(
                    saleId = "s_cap_test",
                    productId = prod.id,
                    productName = prod.name,
                    itemType = ItemType.PRODUCT.name,
                    quantity = 3.0,
                    unitPrice = 50.0,
                    buyCost = 30.0,
                    subtotal = 150.0
                )
            ),
            currentUser = admin
        )
        val sItem = db.saleDao().getItemsForSaleSync(sale.id).single()

        // Try returning 4 > 3 sold
        try {
            repo.createSaleReturn(
                saleId = sale.id,
                itemsToReturn = listOf(
                    ReturnItemEntity(
                        returnId = "",
                        saleItemId = sItem.id,
                        productId = prod.id,
                        productName = prod.name,
                        quantity = 4.0,
                        unitPrice = 50.0,
                        subtotal = 200.0
                    )
                ),
                reason = SaleReturnReasons.INVOICE_ERROR,
                refundAccountId = acc.id,
                currentUser = admin
            )
            fail("Expected over-return to throw")
        } catch (_: IllegalStateException) {
            // Expected
        }

        // Return 2 validly
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = sItem.id,
                    productId = prod.id,
                    productName = prod.name,
                    quantity = 2.0,
                    unitPrice = 50.0,
                    subtotal = 100.0
                )
            ),
            reason = SaleReturnReasons.WRONG_PRODUCT,
            refundAccountId = acc.id,
            currentUser = admin
        )

        // Try returning 2 more when only 1 remains
        try {
            repo.createSaleReturn(
                saleId = sale.id,
                itemsToReturn = listOf(
                    ReturnItemEntity(
                        returnId = "",
                        saleItemId = sItem.id,
                        productId = prod.id,
                        productName = prod.name,
                        quantity = 2.0,
                        unitPrice = 50.0,
                        subtotal = 100.0
                    )
                ),
                reason = SaleReturnReasons.DEFECTIVE,
                refundAccountId = acc.id,
                currentUser = admin
            )
            fail("Expected second over-return (> remaining) to throw")
        } catch (_: IllegalStateException) {
            // Expected
        }

        assertEquals(9.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
    }

    @Test
    fun fullReturn_withDiscountTaxAndDebt_restoresStockCashDebtAndExactTax() = runBlocking {
        val acc = AccountEntity(id = "acc_cash", name = "الخزينة", type = AccountType.CASH_DRAWER.name, balance = 1000.0, isDefault = true)
        val customer = CustomerEntity(id = "c_disc", name = "أحمد", phone = "01000000001", balance = 0.0)
        val prodA = ProductEntity(id = "p_a", name = "صنف أ", sellPrice = 100.0, buyPrice = 60.0, currentStock = 20.0)
        val prodB = ProductEntity(id = "p_b", name = "صنف ب", sellPrice = 200.0, buyPrice = 120.0, currentStock = 10.0)
        db.accountDao().insertAccount(acc)
        db.customerDao().insertCustomer(customer)
        db.productDao().insertProduct(prodA)
        db.productDao().insertProduct(prodB)

        // Subtotal = 2*100 + 1*200 = 400, Discount = 40 -> Net before tax = 360, Tax = 50.40 -> Final = 410.40
        // Paid cash = 200.00, Remaining debt = 210.40
        val sale = repo.createSale(
            sale = SaleEntity(
                id = "s_disc_tax_debt",
                customerId = customer.id,
                customerName = customer.name,
                totalAmount = 400.0,
                discountAmount = 40.0,
                taxAmount = 50.40,
                finalAmount = 410.40,
                paidAmount = 200.0,
                remainingAmount = 210.40,
                paymentMethod = "نقدي",
                accountId = acc.id,
                notes = ""
            ),
            items = listOf(
                SaleItemEntity(saleId = "s_disc_tax_debt", productId = prodA.id, productName = prodA.name, itemType = ItemType.PRODUCT.name, quantity = 2.0, unitPrice = 100.0, buyCost = 60.0, subtotal = 200.0),
                SaleItemEntity(saleId = "s_disc_tax_debt", productId = prodB.id, productName = prodB.name, itemType = ItemType.PRODUCT.name, quantity = 1.0, unitPrice = 200.0, buyCost = 120.0, subtotal = 200.0)
            ),
            currentUser = admin
        )

        assertEquals(18.0, db.productDao().getProductById(prodA.id)!!.currentStock, 0.001)
        assertEquals(9.0, db.productDao().getProductById(prodB.id)!!.currentStock, 0.001)
        assertEquals(1200.0, db.accountDao().getAccountById(acc.id)!!.balance, 0.001)
        assertEquals(210.40, db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)

        val saleItems = db.saleDao().getItemsForSaleSync(sale.id)
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = saleItems.map { si ->
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = si.id,
                    productId = si.productId,
                    productName = si.productName,
                    quantity = si.quantity,
                    unitPrice = si.unitPrice,
                    subtotal = si.subtotal
                )
            },
            reason = SaleReturnReasons.DEFECTIVE,
            refundAccountId = acc.id,
            currentUser = admin
        )

        // Stock, cash, customer debt all restored to exact pre-sale state
        assertEquals(20.0, db.productDao().getProductById(prodA.id)!!.currentStock, 0.001)
        assertEquals(10.0, db.productDao().getProductById(prodB.id)!!.currentStock, 0.001)
        assertEquals(1000.0, db.accountDao().getAccountById(acc.id)!!.balance, 0.001)
        assertEquals(0.0, db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)

        val updatedSale = db.saleDao().getSaleById(sale.id)!!
        assertEquals(SaleStatus.RETURNED.name, updatedSale.status)
        assertEquals(410.40, updatedSale.returnedAmount, 0.001)
        assertEquals(200.0, updatedSale.refundedCash, 0.001)
        assertEquals(210.40, updatedSale.debtOffsetAmount, 0.001)

        val ret = repo.getReturnsForSale(sale.id).single()
        assertEquals(SaleReturnReasons.DEFECTIVE, ret.reason)
        val retItems = db.returnDao().getReturnItemsByReturnId(ret.id)
        assertEquals(50.40, retItems.sumOf { it.taxPortion }, 0.001)

        // Report aggregation by reason
        val byReason = repo.getSaleReturnsByReasonSync(0L, Long.MAX_VALUE)
        assertEquals(1, byReason.size)
        assertEquals(SaleReturnReasons.DEFECTIVE, byReason[0].reason)
        assertEquals(1, byReason[0].returnCount)
        assertEquals(410.40, byReason[0].totalAmount, 0.001)

        // Receipt (WhatsApp + InvoiceDocument) includes return reason
        val settings = StoreSettingsEntity(id = 1, storeName = "متجر", currencySymbol = "ج.م")
        val waMsg = ShareHelper.buildInvoiceWhatsAppMessage(updatedSale, saleItems, settings, returnLines = listOf(ret))
        assertTrue(waMsg.contains(SaleReturnReasons.DEFECTIVE))
        val doc = InvoiceDocument.fromSale(
            sale = updatedSale,
            items = saleItems,
            settings = settings,
            returns = listOf(InvoiceReturnSummary(ret.returnNumber, ret.totalAmount, ret.reason))
        )
        assertEquals(SaleReturnReasons.DEFECTIVE, doc.returns.single().reason)
    }

    @Test
    fun fullReturn_orderWithDepositAcrossTwoAccounts_restoresStockBothAccountsAndDebt() = runBlocking {
        val accCash = AccountEntity(id = "acc_cash", name = "الخزينة", type = AccountType.CASH_DRAWER.name, balance = 1000.0, isDefault = true)
        val accBank = AccountEntity(id = "acc_bank", name = "البنك", type = AccountType.BANK.name, balance = 500.0, isDefault = false)
        val customer = CustomerEntity(id = "c_ord", name = "منى", phone = "01011112222", balance = 0.0)
        val prod = ProductEntity(id = "p_ord", name = "منتج أوردر", sellPrice = 250.0, buyPrice = 150.0, currentStock = 10.0)
        db.accountDao().insertAccount(accCash)
        db.accountDao().insertAccount(accBank)
        db.customerDao().insertCustomer(customer)
        db.productDao().insertProduct(prod)

        // Order: 2 * 250 = 500, discount = 50, shipping = 30 -> final = 480
        // Deposit = 100 into accBank
        val order = OrderEntity(
            id = "ord_ret_dep",
            orderNumber = 77L,
            customerId = customer.id,
            customerName = customer.name,
            customerPhone = customer.phone,
            address = "القاهرة",
            itemsTotal = 500.0,
            discount = 50.0,
            shippingCost = 30.0,
            finalAmount = 480.0,
            paymentMethod = "عند الاستلام",
            status = OrderStatus.NEW.name,
            depositAmount = 100.0,
            depositAccountId = accBank.id
        )
        val orderItem = OrderItemEntity(
            id = "oi_ret_dep",
            orderId = order.id,
            productId = prod.id,
            productName = prod.name,
            itemType = ItemType.PRODUCT.name,
            quantity = 2.0,
            unitPrice = 250.0,
            subtotal = 500.0
        )
        repo.createOrder(order, listOf(orderItem), admin)
        assertEquals(600.0, db.accountDao().getAccountById(accBank.id)!!.balance, 0.001)

        // Deliver order: remaining 380 collected into accCash (100 deposit in accBank + 380 in accCash = 480)
        repo.updateOrderStatus(
            orderId = order.id,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = accCash.id
        )
        val deliveredOrder = db.orderDao().getOrderById(order.id)!!
        val saleId = deliveredOrder.saleId
        assertNotNull(saleId)
        assertEquals(8.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(600.0, db.accountDao().getAccountById(accBank.id)!!.balance, 0.001)
        assertEquals(1380.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(0.0, db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)

        // Full return auto-distributed across deposit account (100) and delivery cash account (380)
        val saleItems = db.saleDao().getItemsForSaleSync(saleId!!)
        repo.createSaleReturn(
            saleId = saleId,
            itemsToReturn = saleItems.map { si ->
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = si.id,
                    productId = si.productId,
                    productName = si.productName,
                    quantity = si.quantity,
                    unitPrice = si.unitPrice,
                    subtotal = si.subtotal
                )
            },
            reason = "رفض العميل الاستلام بعد الفحص",
            refundAccountId = null,
            currentUser = admin,
            autoDistributeRefund = true
        )

        // Full restoration: stock 10, bank 500, cash 1000, customer debt 0, sale RETURNED with 480
        assertEquals(10.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(500.0, db.accountDao().getAccountById(accBank.id)!!.balance, 0.001)
        assertEquals(1000.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(0.0, db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)
        val updatedSale = db.saleDao().getSaleById(saleId)!!
        assertEquals(SaleStatus.RETURNED.name, updatedSale.status)
        assertEquals(480.0, updatedSale.returnedAmount, 0.001)
        assertEquals(480.0, updatedSale.refundedCash, 0.001)
        assertEquals(0.0, updatedSale.debtOffsetAmount, 0.001)
        val ret = repo.getReturnsForSale(saleId).single()
        assertEquals("رفض العميل الاستلام بعد الفحص", ret.reason)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun invoiceDetailsDialog_showsReturnReasonAndHidesVoidButton() = runComposeUiTest {
        val sale = SaleEntity(
            id = "s_ui_hist",
            invoiceNumber = 505L,
            customerName = "عميل نقدي",
            totalAmount = 200.0,
            finalAmount = 200.0,
            paidAmount = 200.0,
            remainingAmount = 0.0,
            returnedAmount = 100.0,
            refundedCash = 100.0,
            paymentMethod = "نقدي",
            status = SaleStatus.PARTIALLY_RETURNED.name
        )
        val sItem = SaleItemEntity(
            id = "si_ui_hist",
            saleId = sale.id,
            productId = "p_ui",
            productName = "قميص",
            itemType = ItemType.PRODUCT.name,
            quantity = 2.0,
            unitPrice = 100.0,
            buyCost = 50.0,
            subtotal = 200.0
        )
        val ret = com.example.data.model.ReturnEntity(
            id = "ret_ui_hist",
            returnNumber = 12L,
            type = com.example.data.model.ReturnType.SALE_RETURN.name,
            originalInvoiceId = sale.id,
            originalInvoiceNumber = sale.invoiceNumber,
            entityName = sale.customerName,
            totalAmount = 100.0,
            cashRefunded = 100.0,
            reason = SaleReturnReasons.CUSTOMER_CHANGED_MIND
        )
        runBlocking {
            db.saleDao().insertSale(sale)
            db.saleDao().insertSaleItems(listOf(sItem))
            db.returnDao().insertReturn(ret)
        }
        val vm = MainViewModel(app)
        val settings = StoreSettingsEntity(id = 1, storeName = "متجر الاختبار", currencySymbol = "ج.م")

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
        waitUntil(timeoutMillis = 5_000L) {
            onAllNodesWithTag("invoice_returns_reasons_section").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("invoice_returns_reasons_section").assertIsDisplayed()
        onNodeWithText(SaleReturnReasons.CUSTOMER_CHANGED_MIND, substring = true).assertExists()
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun createSaleReturnDialog_fullModeAndMandatoryReasonValidation() = runComposeUiTest {
        val acc = AccountEntity(id = "acc_cash", name = "الخزينة", type = AccountType.CASH_DRAWER.name, balance = 1000.0, isDefault = true)
        val prod = ProductEntity(id = "p_dlg", name = "سماعة", sellPrice = 150.0, buyPrice = 80.0, currentStock = 10.0)
        val sale = SaleEntity(
            id = "s_dlg",
            invoiceNumber = 606L,
            customerName = "عميل نقدي",
            totalAmount = 300.0,
            finalAmount = 300.0,
            paidAmount = 300.0,
            remainingAmount = 0.0,
            paymentMethod = "نقدي",
            accountId = acc.id,
            status = SaleStatus.COMPLETED.name
        )
        val sItem = SaleItemEntity(
            id = "si_dlg",
            saleId = sale.id,
            productId = prod.id,
            productName = prod.name,
            itemType = ItemType.PRODUCT.name,
            quantity = 2.0,
            unitPrice = 150.0,
            buyCost = 80.0,
            subtotal = 300.0
        )
        runBlocking {
            db.accountDao().insertAccount(acc)
            db.productDao().insertProduct(prod)
            db.saleDao().insertSale(sale)
            db.saleDao().insertSaleItems(listOf(sItem))
        }
        val vm = MainViewModel(app)

        setContent {
            CreateSaleReturnDialog(
                sale = sale,
                items = listOf(sItem),
                viewModel = vm,
                currency = "ج.م",
                onDismiss = {},
                onSuccess = {}
            )
        }
        waitForIdle()

        // 1) Select full return mode -> quantities auto-filled, total = 300.00, button still disabled without reason
        onNodeWithTag("sale_return_mode_full").performClick()
        waitForIdle()
        onNodeWithTag("confirm_sale_return_button").assertIsNotEnabled()
        onNodeWithTag("sale_return_reason_error").assertExists()

        val verticalListMatcher = hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

        // 2) Select "أخرى" -> still disabled until custom text typed
        onNode(verticalListMatcher).performScrollToNode(hasTestTag("sale_return_reason_OTHER"))
        onNodeWithTag("sale_return_reason_OTHER").performClick()
        waitForIdle()
        onNodeWithTag("confirm_sale_return_button").assertIsNotEnabled()
        onNode(verticalListMatcher).performScrollToNode(hasTestTag("sale_return_other_reason_input"))
        onNodeWithTag("sale_return_other_reason_input").performTextInput("سبب مخصص للتجربة")
        waitForIdle()
        onNodeWithTag("confirm_sale_return_button").assertIsEnabled()

        // 3) Switch to preset reason "عيب في المنتج" -> enabled
        onNode(verticalListMatcher).performScrollToNode(hasTestTag("sale_return_reason_DEFECTIVE"))
        onNodeWithTag("sale_return_reason_DEFECTIVE").performClick()
        waitForIdle()
        onNodeWithTag("confirm_sale_return_button").assertIsEnabled()
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun createSaleReturnDialog_switchingFullToPartial_resetsQuantitiesToZero() = runComposeUiTest {
        val acc = AccountEntity(id = "acc_cash", name = "الخزينة", type = AccountType.CASH_DRAWER.name, balance = 1000.0, isDefault = true)
        val prod = ProductEntity(id = "p_rst", name = "شاحن سريع", sellPrice = 200.0, buyPrice = 100.0, currentStock = 10.0)
        val sale = SaleEntity(
            id = "s_rst",
            invoiceNumber = 707L,
            customerName = "عميل نقدي",
            totalAmount = 400.0,
            finalAmount = 400.0,
            paidAmount = 400.0,
            remainingAmount = 0.0,
            paymentMethod = "نقدي",
            accountId = acc.id,
            status = SaleStatus.COMPLETED.name
        )
        val sItem = SaleItemEntity(
            id = "si_rst",
            saleId = sale.id,
            productId = prod.id,
            productName = prod.name,
            itemType = ItemType.PRODUCT.name,
            quantity = 2.0,
            unitPrice = 200.0,
            buyCost = 100.0,
            subtotal = 400.0
        )
        runBlocking {
            db.accountDao().insertAccount(acc)
            db.productDao().insertProduct(prod)
            db.saleDao().insertSale(sale)
            db.saleDao().insertSaleItems(listOf(sItem))
        }
        val vm = MainViewModel(app)

        setContent {
            CreateSaleReturnDialog(
                sale = sale,
                items = listOf(sItem),
                viewModel = vm,
                currency = "ج.م",
                onDismiss = {},
                onSuccess = {}
            )
        }
        waitForIdle()

        val verticalListMatcher = hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        onNode(verticalListMatcher).performScrollToNode(hasTestTag("sale_return_reason_DEFECTIVE"))
        onNodeWithTag("sale_return_reason_DEFECTIVE").performClick()
        waitForIdle()

        // Full return populates 2 units = 400.00 and enables confirm button
        onNodeWithTag("sale_return_mode_full").performClick()
        waitForIdle()
        onNodeWithText("400.00 ج.م", substring = true).assertExists()
        onNodeWithTag("confirm_sale_return_button").assertIsEnabled()

        // Switching from full -> partial resets quantities to 0 and disables confirm button
        onNodeWithTag("sale_return_mode_partial").performClick()
        waitForIdle()
        onNodeWithText("0.00 ج.م", substring = true).assertExists()
        onNodeWithTag("confirm_sale_return_button").assertIsNotEnabled()
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun createSaleReturnDialog_showsSummaryWithIrreversibleWarning_beforeExecutingReturn() = runComposeUiTest {
        val acc = AccountEntity(id = "acc_cash", name = "الخزينة الرئيسية", type = AccountType.CASH_DRAWER.name, balance = 1000.0, isDefault = true)
        val prod = ProductEntity(id = "p_sum", name = "لوحة مفاتيح", sellPrice = 250.0, buyPrice = 150.0, currentStock = 8.0)
        val sale = runBlocking {
            db.accountDao().insertAccount(acc)
            db.productDao().insertProduct(prod)
            repo.createSale(
                sale = SaleEntity(
                    id = "s_sum",
                    customerName = "عميل نقدي",
                    totalAmount = 500.0,
                    finalAmount = 500.0,
                    paidAmount = 500.0,
                    remainingAmount = 0.0,
                    paymentMethod = "نقدي",
                    accountId = acc.id
                ),
                items = listOf(
                    SaleItemEntity(
                        id = "si_sum",
                        saleId = "s_sum",
                        productId = prod.id,
                        productName = prod.name,
                        itemType = ItemType.PRODUCT.name,
                        quantity = 2.0,
                        unitPrice = 250.0,
                        buyCost = 150.0,
                        subtotal = 500.0
                    )
                ),
                currentUser = admin
            )
        }
        val sItem = runBlocking { db.saleDao().getItemsForSaleSync(sale.id).single() }
        val vm = MainViewModel(app)
        var succeeded = false

        setContent {
            CreateSaleReturnDialog(
                sale = sale,
                items = listOf(sItem),
                viewModel = vm,
                currency = "ج.م",
                onDismiss = {},
                onSuccess = { succeeded = true }
            )
        }
        waitForIdle()

        val verticalListMatcher = hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        onNodeWithTag("sale_return_mode_full").performClick()
        waitForIdle()
        onNode(verticalListMatcher).performScrollToNode(hasTestTag("sale_return_reason_DEFECTIVE"))
        onNodeWithTag("sale_return_reason_DEFECTIVE").performClick()
        waitForIdle()

        // First click opens summary dialog without executing return
        onNodeWithTag("confirm_sale_return_button").performClick()
        waitForIdle()
        onNodeWithTag("sale_return_confirm_summary_dialog").assertIsDisplayed()
        onNodeWithTag("sale_return_irreversible_warning").assertIsDisplayed()
        onNodeWithText("لا يمكن التراجع", substring = true).assertExists()
        onNodeWithText("لوحة مفاتيح × 2", substring = true).assertExists()
        waitUntil(timeoutMillis = 5_000L) {
            try {
                onNodeWithText("الخزينة الرئيسية", substring = true).assertExists()
                true
            } catch (_: AssertionError) {
                false
            }
        }
        onNodeWithText("الخزينة الرئيسية", substring = true).assertExists()
        onNode(
            hasText(SaleReturnReasons.DEFECTIVE, substring = true) and
                hasAnyAncestor(hasTestTag("sale_return_confirm_summary_dialog"))
        ).assertExists()
        assertEquals(0, runBlocking { repo.getReturnsForSale(sale.id).size })

        // Back/review dismisses summary without saving
        onNodeWithTag("sale_return_summary_back_button").performClick()
        waitForIdle()
        onNodeWithTag("sale_return_confirm_summary_dialog").assertDoesNotExist()
        assertEquals(0, runBlocking { repo.getReturnsForSale(sale.id).size })

        // Re-open summary and confirm final execution
        vm.clearMessage()
        onNodeWithTag("confirm_sale_return_button").performClick()
        waitForIdle()
        onNodeWithTag("sale_return_final_confirm_button").performClick()

        waitUntil(timeoutMillis = 5_000L) {
            mainClock.advanceTimeBy(50L)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            succeeded || vm.snackbarMessage.value != null
        }
        assertTrue(
            "Expected returnSale to succeed, but snackbarMessage='${vm.snackbarMessage.value}', isReturnInProgress=${vm.isReturnInProgress.value}",
            succeeded
        )
        val savedReturn = runBlocking { repo.getReturnsForSale(sale.id).single() }
        assertEquals(SaleReturnReasons.DEFECTIVE, savedReturn.reason)
        assertEquals(500.0, savedReturn.totalAmount, 0.001)
        assertEquals(8.0, runBlocking { db.productDao().getProductById(prod.id)!!.currentStock }, 0.001)
    }
}
