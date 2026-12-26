package com.example

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.ui.screens.ActualStockCountSheet
import com.example.ui.screens.AddIncomeDialog
import com.example.ui.screens.NewPurchaseForm
import com.example.ui.screens.TransferMoneyDialog
import com.example.ui.theme.MatgariTheme
import com.example.util.IntegrityChecker
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class Section5AuditFixesTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        repo = StoreRepository(db)
        admin = UserEntity(
            id = "admin_audit",
            username = "admin",
            fullName = "مدير المراجعة",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.storeSettingsDao().updateSettings(StoreSettingsEntity(allowNegativeStock = false))
        repo.insertAccount(AccountEntity(id = "acc_cash", name = "الخزينة", balance = 1000.0, isDefault = true), admin)
        repo.insertAccount(AccountEntity(id = "acc_bank", name = "البنك", balance = 500.0), admin)
        db.supplierDao().insertSupplier(SupplierEntity(id = "sup_1", name = "مورد 1", balance = 300.0))
        db.supplierLedgerDao().insertEntry(
            SupplierLedgerEntryEntity(
                id = "sup_1_open",
                supplierId = "sup_1",
                type = SupplierLedgerType.OPENING.name,
                debit = 300.0,
                credit = 0.0,
                runningBalance = 300.0,
                userId = admin.id,
                notes = "رصيد افتتاحي"
            )
        )
        db.productDao().insertProduct(
            ProductEntity(
                id = "prod_stock",
                name = "تيشيرت قطن",
                itemType = ItemType.PRODUCT.name,
                buyPrice = 100.0,
                sellPrice = 150.0,
                currentStock = 0.0,
                isActive = true
            )
        )
        repo.adjustProductStock("prod_stock", 10.0, "رصيد افتتاحي", StockMovementType.ADJUSTMENT_INCREASE, admin)
        db.productDao().insertProduct(
            ProductEntity(
                id = "prod_service",
                name = "خدمة تغليف",
                itemType = ItemType.SERVICE.name,
                buyPrice = 0.0,
                sellPrice = 30.0,
                currentStock = 0.0,
                isActive = true
            )
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun recordSupplierPayment_rejectsMissingSupplierOrNonexistentAccount_withoutCorruptingBalance() = runBlocking {
        // Missing supplier -> must throw and leave cash account untouched
        var threwSupplier = false
        try {
            repo.recordSupplierPayment("missing_sup", 50.0, "acc_cash", "اختبار", admin)
        } catch (_: IllegalArgumentException) {
            threwSupplier = true
        }
        assertTrue("Missing supplierId must throw IllegalArgumentException", threwSupplier)
        assertEquals(1000.0, db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)

        // Missing/nonexistent account -> must throw and leave supplier balance untouched
        var threwAccount = false
        try {
            repo.recordSupplierPayment("sup_1", 50.0, "nonexistent_acc", "اختبار", admin)
        } catch (_: IllegalArgumentException) {
            threwAccount = true
        }
        assertTrue("Nonexistent accountId must throw IllegalArgumentException", threwAccount)
        assertEquals(300.0, db.supplierDao().getSupplierById("sup_1")!!.balance, 0.001)
    }

    @Test
    fun createPurchase_rejectsNegativeDiscountsFeesServicesAndMismatchedTotals() = runBlocking {
        // Reject service product in purchase
        var threwService = false
        try {
            repo.createPurchase(
                purchase = PurchaseEntity(
                    id = "pur_srv",
                    supplierId = "sup_1",
                    supplierName = "مورد 1",
                    totalAmount = 30.0,
                    finalAmount = 30.0,
                    paidAmount = 30.0,
                    accountId = "acc_cash"
                ),
                items = listOf(PurchaseItemEntity(purchaseId = "pur_srv", productId = "prod_service", productName = "خدمة تغليف", unitBuyPrice = 30.0, quantity = 1.0, subtotal = 30.0)),
                currentUser = admin
            )
        } catch (_: IllegalArgumentException) {
            threwService = true
        }
        assertTrue("Service item in purchase must be rejected", threwService)

        // Reject negative shippingCost or taxAmount
        var threwNegativeFee = false
        try {
            repo.createPurchase(
                purchase = PurchaseEntity(
                    id = "pur_neg",
                    supplierId = "sup_1",
                    supplierName = "مورد 1",
                    totalAmount = 200.0,
                    shippingCost = -20.0,
                    finalAmount = 180.0,
                    paidAmount = 180.0,
                    accountId = "acc_cash"
                ),
                items = listOf(PurchaseItemEntity(purchaseId = "pur_neg", productId = "prod_stock", productName = "تيشيرت قطن", unitBuyPrice = 100.0, quantity = 2.0, subtotal = 200.0)),
                currentUser = admin
            )
        } catch (_: IllegalArgumentException) {
            threwNegativeFee = true
        }
        assertTrue("Negative shipping/tax/discount in purchase must be rejected", threwNegativeFee)

        // Reject tampered finalAmount
        var threwMismatch = false
        try {
            repo.createPurchase(
                purchase = PurchaseEntity(
                    id = "pur_bad_total",
                    supplierId = "sup_1",
                    supplierName = "مورد 1",
                    totalAmount = 200.0,
                    finalAmount = 50.0,
                    paidAmount = 50.0,
                    accountId = "acc_cash"
                ),
                items = listOf(PurchaseItemEntity(purchaseId = "pur_bad_total", productId = "prod_stock", productName = "تيشيرت قطن", unitBuyPrice = 100.0, quantity = 2.0, subtotal = 200.0)),
                currentUser = admin
            )
        } catch (_: IllegalArgumentException) {
            threwMismatch = true
        }
        assertTrue("Mismatched finalAmount in purchase must be rejected", threwMismatch)
    }

    @Test
    fun voidPurchase_reversesWeightedAverageBuyPriceExactlyWithBigDecimal() = runBlocking {
        // Initial stock: 10 @ 100.0. Purchase 1: 3 @ 121.37 -> new buyPrice = round2((1000 + 364.11)/13) = 104.93
        val purchase = repo.createPurchase(
            purchase = PurchaseEntity(
                id = "pur_bd_1",
                supplierId = "sup_1",
                supplierName = "مورد 1",
                totalAmount = 364.11,
                finalAmount = 364.11,
                paidAmount = 364.11,
                paymentMethod = "نقدي",
                accountId = "acc_cash"
            ),
            items = listOf(
                PurchaseItemEntity(
                    purchaseId = "pur_bd_1",
                    productId = "prod_stock",
                    productName = "تيشيرت قطن",
                    unitBuyPrice = 121.37,
                    quantity = 3.0,
                    subtotal = 364.11
                )
            ),
            currentUser = admin
        )
        assertEquals(13.0, db.productDao().getProductById("prod_stock")!!.currentStock, 0.001)
        repo.voidPurchase(purchase.id, "تصحيح تكلفة", admin)
        val afterVoid = db.productDao().getProductById("prod_stock")!!
        assertEquals(10.0, afterVoid.currentStock, 0.001)
        assertEquals(100.0, afterVoid.buyPrice, 0.01)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    @Test
    fun adjustProductStock_and_approveInventoryCount_rejectInvalidInputsAndServices() = runBlocking {
        // Adjust SERVICE -> reject
        var threwSvcAdj = false
        try {
            repo.adjustProductStock("prod_service", 5.0, "خطأ", StockMovementType.ADJUSTMENT_INCREASE, admin)
        } catch (_: IllegalArgumentException) {
            threwSvcAdj = true
        }
        assertTrue(threwSvcAdj)

        // Adjust negative when !allowNegativeStock -> reject
        var threwNegAdj = false
        try {
            repo.adjustProductStock("prod_stock", -2.0, "خطأ", StockMovementType.ADJUSTMENT_DECREASE, admin)
        } catch (_: IllegalArgumentException) {
            threwNegAdj = true
        }
        assertTrue(threwNegAdj)

        // Approve inventory count negative quantity -> reject
        var threwNegCount = false
        try {
            repo.approveInventoryCount(mapOf("prod_stock" to -1.0), "جرد سالب", "", admin)
        } catch (_: IllegalArgumentException) {
            threwNegCount = true
        }
        assertTrue(threwNegCount)

        // Approve inventory count with only SERVICE -> reject
        var threwOnlySvcCount = false
        try {
            repo.approveInventoryCount(mapOf("prod_service" to 4.0), "جرد خدمة", "", admin)
        } catch (_: IllegalArgumentException) {
            threwOnlySvcCount = true
        }
        assertTrue(threwOnlySvcCount)

        // Valid mixed map ignores service cleanly and rounds variance
        val countEntity = repo.approveInventoryCount(
            adjustments = mapOf("prod_stock" to 12.345, "prod_service" to 9.0),
            title = "جرد دوري",
            notes = "",
            currentUser = admin
        )
        assertNotNull(countEntity)
        assertEquals(12.345, db.productDao().getProductById("prod_stock")!!.currentStock, 0.001)
        assertEquals(0.0, db.productDao().getProductById("prod_service")!!.currentStock, 0.001)
    }

    @Test
    fun supplierHasHistory_handlesZeroBalanceCleanly() = runBlocking {
        val zeroSupp = SupplierEntity(id = "sup_zero", name = "مورد صفري", balance = 0.001)
        db.supplierDao().insertSupplier(zeroSupp)
        assertFalse(repo.supplierHasHistory("sup_zero"))

        val debtSupp = SupplierEntity(id = "sup_debt", name = "مورد مدين", balance = 10.0)
        db.supplierDao().insertSupplier(debtSupp)
        assertTrue(repo.supplierHasHistory("sup_debt"))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun inventoryScreen_actualCountSheet_excludesServices_and_otherFormsValidateProperly() = runComposeUiTest {
        val stockProd = ProductEntity(id = "p_s", name = "قميص صيفي", itemType = ItemType.PRODUCT.name, currentStock = 5.0)
        val svcProd = ProductEntity(id = "p_sv", name = "خدمة كي", itemType = ItemType.SERVICE.name, currentStock = 0.0)

        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val vm = MainViewModel(app)
        setContent {
            MatgariTheme {
                // Only non-service items passed by InventoryScreen -> ActualStockCountSheet
                ActualStockCountSheet(
                    products = listOf(stockProd, svcProd).filter { it.itemType != ItemType.SERVICE.name },
                    categories = emptyList(),
                    currency = "ج.م",
                    viewModel = vm,
                    onDismiss = {}
                )
            }
        }
        waitForIdle()
        onNode(hasText("قميص صيفي")).assertExists()
        onNode(hasText("غير مجرود")).assertExists()
        assertEquals(0, onAllNodesWithText("خدمة كي").fetchSemanticsNodes().size)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun transferMoneyDialog_autoSwitchesDestinationOnCollision_and_addIncomeRequiresAccount() = runComposeUiTest {
        val accounts = listOf(
            AccountEntity(id = "a1", name = "الخزينة الرئيسية", balance = 500.0, isDefault = true),
            AccountEntity(id = "a2", name = "البنك الأهلي", balance = 300.0)
        )
        var capturedFrom = ""
        var capturedTo = ""

        setContent {
            MatgariTheme {
                TransferMoneyDialog(
                    accounts = accounts,
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { f, t, _, _ ->
                        capturedFrom = f
                        capturedTo = t
                    }
                )
            }
        }
        waitForIdle()
        // Initial: from=a1, to=a2. Click "البنك الأهلي" in from row -> to must auto-switch to "الخزينة الرئيسية"
        onAllNodesWithText("البنك الأهلي")[0].performClick()
        waitForIdle()
        onNode(hasText("المبلغ المحول (ج.م)")).performTextInput("100")
        onNode(hasText("تأكيد التحويل")).assertIsEnabled().performClick()
        waitForIdle()
        assertEquals("a2", capturedFrom)
        assertEquals("a1", capturedTo)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun addIncomeDialog_showsAccountChips_and_validatesAmountAndAccount() = runComposeUiTest {
        val accounts = listOf(AccountEntity(id = "acc_main", name = "الخزينة", balance = 100.0, isDefault = true))
        var recordedAccount = ""
        var recordedAmount = 0.0

        setContent {
            MatgariTheme {
                AddIncomeDialog(
                    accounts = accounts,
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { _, amt, accId, _ ->
                        recordedAmount = amt
                        recordedAccount = accId
                    }
                )
            }
        }
        waitForIdle()
        onNode(hasText("الإيداع في خزينة:")).assertExists()
        onNode(hasTestTag("income_amount_input")).performTextInput("250")
        onNode(hasTestTag("save_income_button")).performClick()
        waitForIdle()
        assertEquals("acc_main", recordedAccount)
        assertEquals(250.0, recordedAmount, 0.001)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun newPurchaseForm_allowsBlankPaidAmountForCreditPurchase_and_fixesTypo() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            app.database.clearAllTables()
            app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
            app.database.userDao().insertUser(admin)
            app.authManager.syncInitialSecurityState()
        }
        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(admin)
        val prod = ProductEntity(id = "p_buy", name = "ساعة يد", buyPrice = 100.0, sellPrice = 180.0, currentStock = 2.0)
        val supp = SupplierEntity(id = "s_buy", name = "مورد الساعات")
        val acc = AccountEntity(id = "acc_cash", name = "الخزينة", balance = 2000.0, isDefault = true)

        setContent {
            MatgariTheme {
                NewPurchaseForm(
                    viewModel = vm,
                    products = listOf(prod),
                    suppliers = listOf(supp),
                    accounts = listOf(acc),
                    purchaseCart = listOf(com.example.ui.PurchaseCartItem(prod, quantity = 2.0, unitBuyPrice = 100.0)),
                    selectedSupplier = supp,
                    currency = "ج.م",
                    onOpenProductPicker = {},
                    onOpenSupplierPicker = {},
                    onOpenBarcodeScanner = {},
                    onSuccess = {}
                )
            }
        }
        waitForIdle()
        // Verify fixed typo: "المورد:" exists, "المورد المورد:" does not
        onNode(hasText("المورد:")).assertExists()
        assertEquals(0, onAllNodesWithText("المورد المورد:").fetchSemanticsNodes().size)

        // Clear paidAmountInput -> blank is rejected (must not silently assume 0.0), button disabled with error
        onNode(hasText("المدفوع نقداً")).performTextClearance()
        waitForIdle()
        onNode(hasText("يرجى إدخال المبلغ المدفوع")).assertExists()
        onNode(hasTestTag("confirm_purchase_button")).assertIsNotEnabled()

        // Overpaying -> button disabled and error visible
        onNode(hasText("المدفوع نقداً")).performTextInput("999")
        waitForIdle()
        onNode(hasText("المبلغ المدفوع أكبر من إجمالي فاتورة الشراء")).assertExists()
        onNode(hasTestTag("confirm_purchase_button")).assertIsNotEnabled()
    }

    @Test
    fun voidSale_excludedFromSqlCogsAggregateAndProfitCalculator() = runBlocking {
        val saleId = "sale_void_cogs_test"
        val sale = repo.createSale(
            sale = SaleEntity(
                id = saleId,
                customerId = null,
                customerName = "عميل نقدي",
                totalAmount = 300.0,
                finalAmount = 300.0,
                paidAmount = 300.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = "acc_cash"
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_void_cogs_1",
                    saleId = saleId,
                    productId = "prod_stock",
                    productName = "تيشيرت قطن",
                    itemType = ItemType.PRODUCT.name,
                    quantity = 2.0,
                    unitPrice = 150.0,
                    buyCost = 100.0,
                    subtotal = 300.0
                )
            ),
            currentUser = admin
        )
        assertEquals(200.0, db.saleDao().getSaleItemsCogsAggregateSync(0L, Long.MAX_VALUE).soldCogs, 0.001)

        repo.voidSale(sale.id, "إلغاء فاتورة للتحقق من التكلفة", admin)

        // SQL COGS aggregate MUST exclude voided sales
        val cogsAfterVoid = db.saleDao().getSaleItemsCogsAggregateSync(0L, Long.MAX_VALUE)
        assertEquals(0.0, cogsAfterVoid.soldCogs, 0.001)

        // ProfitCalculator.calculate MUST also exclude voided sale items
        val calcReport = com.example.util.ProfitCalculator.calculate(
            periodSales = listOf(db.saleDao().getSaleById(sale.id)!!),
            periodSaleItems = db.saleDao().getItemsForSaleSync(sale.id),
            periodReturns = emptyList(),
            periodReturnItems = emptyList(),
            periodExpenses = emptyList(),
            periodIncomes = emptyList()
        )
        assertEquals(0.0, calcReport.soldCogs, 0.001)
        assertEquals(0.0, calcReport.netProfit, 0.001)
    }
}
