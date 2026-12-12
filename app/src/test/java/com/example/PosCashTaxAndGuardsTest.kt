package com.example

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.util.*
import com.example.util.invoice.InvoiceDocument
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PosCashTaxAndGuardsTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var accMain: AccountEntity
    private lateinit var accBank: AccountEntity

    @Before
    fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = StoreRepository(db)

        admin = UserEntity(
            id = "u_admin_guards",
            username = "admin_guards",
            fullName = "مدير النظام",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)

        accMain = AccountEntity(
            id = "acc_main_guards",
            name = "الخزينة الرئيسية",
            type = "CASH",
            balance = 1000.0,
            isDefault = true
        )
        accBank = AccountEntity(
            id = "acc_bank_guards",
            name = "الحساب البنكي",
            type = "BANK",
            balance = 500.0,
            isDefault = false
        )
        repo.insertAccount(accMain, admin)
        repo.insertAccount(accBank, admin)
    }

    @After
    fun tearDown() {
        db.close()
    }

    // =========================================================================
    // ITEM 1: Duplicate Sale Prevention (Concurrency Guard + Stable saleId)
    // =========================================================================

    @Test
    fun `item1 - two concurrent checkoutSale calls produce one invoice and one stock deduction`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val adminUser = UserEntity(
            id = "u_vm_dup_${UUID.randomUUID()}",
            username = "vm_dup_${UUID.randomUUID()}",
            fullName = "مدير الكاشير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        app.database.userDao().insertUser(adminUser)
        val account = AccountEntity(
            id = "acc_vm_dup_${UUID.randomUUID()}",
            name = "خزينة اختبار التكرار",
            type = "CASH",
            balance = 1000.0,
            isDefault = false
        )
        app.repository.insertAccount(account, adminUser)

        val product = ProductEntity(
            id = "prod_vm_dup_${UUID.randomUUID()}",
            name = "منتج اختبار التكرار",
            sellPrice = 50.0,
            buyPrice = 30.0,
            currentStock = 10.0,
            itemType = ItemType.PRODUCT.name
        )
        app.repository.insertProduct(product, adminUser)

        val salesBefore = app.database.saleDao().getAllSales().first().size
        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(adminUser)
        vm.addToCart(product, quantity = 2.0)

        var successCallbacks = 0
        val savedIds = mutableListOf<String>()

        // Fire two overlapping checkout calls back-to-back on the exact same cart
        vm.checkoutSale(
            paidAmount = 100.0,
            paymentMethod = "نقدي",
            accountId = account.id,
            notes = "محاولة 1",
            onSuccess = {
                successCallbacks++
                savedIds.add(it.id)
            }
        )
        assertTrue("isCheckoutInProgress must be true immediately after first checkout call", vm.isCheckoutInProgress.value)

        vm.checkoutSale(
            paidAmount = 100.0,
            paymentMethod = "نقدي",
            accountId = account.id,
            notes = "محاولة 2 متزامنة",
            onSuccess = {
                successCallbacks++
                savedIds.add(it.id)
            }
        )

        val deadline = System.currentTimeMillis() + 5000L
        while ((vm.isCheckoutInProgress.value || successCallbacks == 0) && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse("isCheckoutInProgress must reset to false after checkout completes", vm.isCheckoutInProgress.value)
        assertEquals("Only one checkout callback must succeed", 1, successCallbacks)
        val salesAfter = app.database.saleDao().getAllSales().first().size
        assertEquals("Exactly one new sale must be persisted", salesBefore + 1, salesAfter)

        val updatedProd = app.database.productDao().getProductById(product.id)!!
        assertEquals("Stock must be deducted only once (10 - 2 = 8)", 8.0, updatedProd.currentStock, 0.0001)

        val updatedAcc = app.database.accountDao().getAccountById(account.id)!!
        assertEquals("Account balance must increase only once (1000 + 100 = 1100)", 1100.0, updatedAcc.balance, 0.0001)
    }

    @Test
    fun `item1 - stable saleId per attempt is reused on retry, invalidated on cart edit, and rejected by insertSaleIgnore`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val vm = MainViewModel(app)
        val p1 = ProductEntity(id = "p_attempt_1", name = "صنف 1", sellPrice = 40.0, buyPrice = 20.0, currentStock = 20.0)
        vm.addToCart(p1, 1.0)

        val id1 = vm.getOrCreateSaleAttemptId()
        val id2 = vm.getOrCreateSaleAttemptId()
        assertEquals("Same cart attempt must keep identical saleId", id1, id2)

        // Setting same discount must not invalidate attempt ID
        vm.setPosDiscount(0.0)
        assertEquals(id1, vm.getOrCreateSaleAttemptId())

        // Changing discount or quantity MUST generate a new attempt ID
        vm.setPosDiscount(5.0)
        val idAfterDisc = vm.getOrCreateSaleAttemptId()
        assertNotEquals("Discount change must invalidate attempt saleId", id1, idAfterDisc)

        vm.updateCartItemQuantity(p1.id, 3.0)
        val idAfterQty = vm.getOrCreateSaleAttemptId()
        assertNotEquals("Quantity change must invalidate attempt saleId", idAfterDisc, idAfterQty)

        // Direct repository duplicate saleId check (even if ViewModel guard were bypassed)
        val prod = ProductEntity(id = "p_idem_repo", name = "صنف تكرار", sellPrice = 100.0, buyPrice = 50.0, currentStock = 10.0)
        repo.insertProduct(prod, admin)

        val fixedSaleId = "sale_fixed_idempotent_${UUID.randomUUID()}"
        val sale = SaleEntity(
            id = fixedSaleId,
            customerName = "عميل نقدي",
            totalAmount = 100.0,
            finalAmount = 100.0,
            paidAmount = 100.0,
            remainingAmount = 0.0,
            paidAtSale = 100.0,
            creditAtSale = 0.0,
            accountId = accMain.id
        )
        val item1 = SaleItemEntity(
            id = UUID.randomUUID().toString(),
            saleId = fixedSaleId,
            productId = prod.id,
            productName = prod.name,
            unitPrice = 100.0,
            buyCost = 50.0,
            quantity = 1.0,
            subtotal = 100.0,
            itemType = ItemType.PRODUCT.name
        )
        repo.createSale(sale, listOf(item1), emptyMap(), admin)

        val item2 = item1.copy(id = UUID.randomUUID().toString())
        var duplicateRejected = false
        try {
            repo.createSale(sale, listOf(item2), emptyMap(), admin)
        } catch (e: IllegalStateException) {
            duplicateRejected = true
        }
        assertTrue("Second insert with same saleId must be rejected by insertSaleIgnore", duplicateRejected)
        assertEquals(1, db.saleDao().getAllSales().first().size)
        assertEquals(9.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)
    }

    // =========================================================================
    // ITEM 2: Expected Project Cash ("المفروض يكون معايا") & Cancellations
    // =========================================================================

    @Test
    fun `item2 - expectedProjectCash equals actual accounts balance across cash sale void, purchase void, credit payout, transfer, adjustment, and purchase return collect`() = runBlocking {
        suspend fun assertReconciled(stepName: String, expectedBalance: Double) {
            val totalsMap = db.accountDao().getCumulativeTotalsByTypeUntilSync(Long.MAX_VALUE)
                .associate { it.type to it.total }
            val summary = ProjectCashCalculator.calculateCumulative(totalsMap)
            val actualAccountsSum = sumMoney(db.accountDao().getAllAccounts().first().map { it.balance })
            val recon = ProjectCashCalculator.reconcile(
                actualAccountsBalance = actualAccountsSum,
                periodExpectedCash = summary.expectedProjectCash,
                allTimeExpectedCash = summary.expectedProjectCash,
                transferIn = summary.transferIn,
                transferOut = summary.transferOut
            )
            assertEquals("[$stepName] actual accounts sum mismatch", expectedBalance, actualAccountsSum, 0.0)
            assertEquals("[$stepName] expectedProjectCash must equal actual accounts sum", actualAccountsSum, summary.expectedProjectCash, 0.0)
            assertEquals("[$stepName] transfer imbalance must be 0", 0.0, summary.transferImbalance, 0.0)
            assertTrue("[$stepName] reconciliation must be matched", recon.isMatched)
            assertEquals("[$stepName] reconciliation diff must be 0", 0.0, recon.difference, 0.0)
        }

        // Step 0: Initial balances (1000 + 500 = 1500)
        assertReconciled("Initial balances", 1500.0)

        val prod = ProductEntity(id = "p_cash_1", name = "بضاعة", sellPrice = 250.0, buyPrice = 100.0, currentStock = 20.0)
        repo.insertProduct(prod, admin)

        // Step 1: Cash sale (+250 into accMain -> 1750)
        val saleId = "sale_cash_void_test"
        repo.createSale(
            SaleEntity(
                id = saleId,
                customerName = "عميل نقدي",
                totalAmount = 250.0,
                finalAmount = 250.0,
                paidAmount = 250.0,
                remainingAmount = 0.0,
                paidAtSale = 250.0,
                accountId = accMain.id
            ),
            listOf(
                SaleItemEntity(
                    id = "si_cash_1",
                    saleId = saleId,
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = 250.0,
                    buyCost = 100.0,
                    quantity = 1.0,
                    subtotal = 250.0,
                    itemType = ItemType.PRODUCT.name
                )
            ),
            emptyMap(),
            admin
        )
        assertReconciled("After cash sale", 1750.0)

        // Step 2: Void cash sale (creates signed ADJUSTMENT -250 -> back to 1500)
        repo.voidSale(saleId, "إلغاء فاتورة نقدية", admin)
        assertReconciled("After void cash sale", 1500.0)

        // Step 3: Cash purchase (-400 from accMain -> 1100)
        val supplier = SupplierEntity(id = "sup_cash_1", name = "مورد 1")
        repo.insertSupplier(supplier, admin)
        val purchaseId = "pur_cash_void_test"
        repo.createPurchase(
            PurchaseEntity(
                id = purchaseId,
                supplierId = supplier.id,
                supplierName = supplier.name,
                totalAmount = 400.0,
                finalAmount = 400.0,
                paidAmount = 400.0,
                remainingAmount = 0.0,
                accountId = accMain.id
            ),
            listOf(
                PurchaseItemEntity(
                    id = "pi_cash_1",
                    purchaseId = purchaseId,
                    productId = prod.id,
                    productName = prod.name,
                    quantity = 4.0,
                    unitBuyPrice = 100.0,
                    subtotal = 400.0
                )
            ),
            admin
        )
        assertReconciled("After cash purchase", 1100.0)

        // Step 4: Void cash purchase (creates signed ADJUSTMENT +400 -> back to 1500)
        repo.voidPurchase(purchaseId, "إلغاء فاتورة شراء", admin)
        assertReconciled("After void cash purchase", 1500.0)

        // Step 5: Customer credit payout (CUSTOMER_CREDIT_PAYOUT outflow)
        val customer = CustomerEntity(id = "cust_credit_payout", name = "عميل دائن", balance = -300.0)
        repo.insertCustomer(customer, admin)
        repo.payoutCustomerCredit(
            customerId = customer.id,
            amount = 120.0,
            accountId = accMain.id,
            notes = "صرف جزء من الرصيد الدائن",
            currentUser = admin
        )
        assertReconciled("After customer credit payout", 1380.0)

        // Step 6: Transfer between two accounts (TRANSFER_IN/OUT must cancel out to 0)
        repo.transferBetweenAccounts(
            fromAccountId = accMain.id,
            toAccountId = accBank.id,
            amount = 200.0,
            notes = "تحويل للبنك",
            currentUser = admin
        )
        assertReconciled("After account transfer", 1380.0)

        // Step 7: Manual balance adjustments (+75.50 and -25.25 as signed ADJUSTMENT)
        db.accountDao().adjustAccountBalance(accBank.id, 75.50)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accBank.id,
                type = TransactionType.ADJUSTMENT.name,
                amount = 75.50,
                notes = "تسوية يدوية موجبة",
                userId = admin.id
            )
        )
        assertReconciled("After positive manual adjustment", 1455.50)

        db.accountDao().adjustAccountBalance(accBank.id, -25.25)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accBank.id,
                type = TransactionType.ADJUSTMENT.name,
                amount = -25.25,
                notes = "تسوية يدوية سالبة",
                userId = admin.id
            )
        )
        assertReconciled("After negative manual adjustment", 1430.25)

        // Step 8: Purchase return cash collect (PURCHASE_RETURN_COLLECT inflow)
        db.accountDao().adjustAccountBalance(accMain.id, 90.0)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accMain.id,
                type = TransactionType.PURCHASE_RETURN_COLLECT.name,
                amount = 90.0,
                notes = "تحصيل مرتجع شراء نقدي",
                userId = admin.id
            )
        )
        assertReconciled("After purchase return collect", 1520.25)

        // Verify period calculator consistency & discrepancy reason reporting
        val totalsMap = db.accountDao().getCumulativeTotalsByTypeUntilSync(Long.MAX_VALUE)
            .associate { it.type to it.total }
        val periodSummary = ProjectCashCalculator.calculatePeriod(totalsMap)
        assertEquals(1520.25, periodSummary.netCashFlow, 0.0)
        assertEquals(periodSummary.netCashFlow, round2(periodSummary.moneyIn - periodSummary.moneyOut), 0.0)

        // Discrepancy reason check: historical endTime mismatch vs all-time match
        val historicalRecon = ProjectCashCalculator.reconcile(
            actualAccountsBalance = 1520.25,
            periodExpectedCash = 1400.0,
            allTimeExpectedCash = 1520.25,
            transferIn = 200.0,
            transferOut = 200.0
        )
        assertFalse(historicalRecon.isMatched)
        assertEquals(120.25, historicalRecon.difference, 0.0)
        assertTrue(historicalRecon.reasons.any { it.contains("تاريخ نهاية الفترة") })
    }

    // =========================================================================
    // ITEM 3: Unified Tax Rate Calculator (0%, 5%, 14%, 15%)
    // =========================================================================

    @Test
    fun `item3 - SaleTotalsCalculator matches MainViewModel checkoutSale and persisted SaleEntity for 0, 5, 14, 15 percent tax`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val adminUser = UserEntity(
            id = "u_vm_tax_${UUID.randomUUID()}",
            username = "vm_tax_${UUID.randomUUID()}",
            fullName = "مدير الضرائب",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        app.database.userDao().insertUser(adminUser)
        val account = AccountEntity(
            id = "acc_vm_tax_${UUID.randomUUID()}",
            name = "خزينة الضرائب",
            type = "CASH",
            balance = 0.0,
            isDefault = false
        )
        app.repository.insertAccount(account, adminUser)

        val p1 = ProductEntity(id = "p_tax_1_${UUID.randomUUID()}", name = "صنف كسري 1", sellPrice = 33.33, buyPrice = 15.0, currentStock = 100.0)
        val p2 = ProductEntity(id = "p_tax_2_${UUID.randomUUID()}", name = "صنف كسري 2", sellPrice = 19.99, buyPrice = 10.0, currentStock = 100.0)
        val p3 = ProductEntity(id = "p_tax_3_${UUID.randomUUID()}", name = "صنف كسري 3", sellPrice = 7.45, buyPrice = 3.0, currentStock = 100.0)
        app.repository.insertProduct(p1, adminUser)
        app.repository.insertProduct(p2, adminUser)
        app.repository.insertProduct(p3, adminUser)

        val taxRates = listOf(0.0, 5.0, 14.0, 15.0)
        val originalSettings = app.repository.getSettings()
        try {
            for (rate in taxRates) {
                val updatedSettings = originalSettings.copy(
                    defaultTaxPercent = rate,
                    showTax = rate > 0.0
                )
                app.repository.updateSettings(updatedSettings, adminUser)

                val vm = MainViewModel(app)
                vm.authManager.setCurrentUserForTesting(adminUser)
                vm.addToCart(p1, quantity = 1.5)
                vm.updateCartItemDiscount(p1.id, 1.25)
                vm.addToCart(p2, quantity = 3.0)
                vm.updateCartItemDiscount(p2.id, 0.77)
                vm.addToCart(p3, quantity = 0.333)
                vm.setPosDiscount(4.33)
                vm.togglePosTax(true)

                val cartSnapshot = vm.cart.value
                val uiTotals = SaleTotalsCalculator.calculate(
                    lines = cartSnapshot.map { SaleLineInput(it.unitPrice, it.quantity, it.discount) },
                    invoiceDiscount = vm.posDiscount.value,
                    posTaxEnabled = vm.posTaxEnabled.value,
                    settings = updatedSettings
                )
                // Default paid must equal grandTotal to the exact penny
                assertEquals("rate=$rate default paid must equal finalAmount", uiTotals.finalAmount, uiTotals.paidAmount, 0.0)
                assertEquals("rate=$rate remaining must be 0", 0.0, uiTotals.remainingAmount, 0.0)

                var persistedSale: SaleEntity? = null
                vm.checkoutSale(
                    paidAmount = uiTotals.paidAmount,
                    paymentMethod = "نقدي",
                    accountId = account.id,
                    notes = "اختبار ضريبة $rate%",
                    onSuccess = { persistedSale = it }
                )

                val deadline = System.currentTimeMillis() + 5000L
                while ((vm.isCheckoutInProgress.value || persistedSale == null) && System.currentTimeMillis() < deadline) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    delay(20)
                }
                Shadows.shadowOf(Looper.getMainLooper()).idle()

                assertNotNull("Checkout must succeed without rounding rejection for rate=$rate%", persistedSale)
                val saved = app.database.saleDao().getSaleById(persistedSale!!.id)!!
                assertEquals("rate=$rate gross", uiTotals.grossAmount, saved.totalAmount, 0.0)
                assertEquals("rate=$rate discount", uiTotals.totalDiscount, saved.discountAmount, 0.0)
                assertEquals("rate=$rate tax", uiTotals.taxAmount, saved.taxAmount, 0.0)
                assertEquals("rate=$rate finalAmount", uiTotals.finalAmount, saved.finalAmount, 0.0)
                assertEquals("rate=$rate paidAmount", uiTotals.finalAmount, saved.paidAmount, 0.0)
                assertEquals("rate=$rate remainingAmount", 0.0, saved.remainingAmount, 0.0)

                // Verify InvoiceDocument preview uses the same tax calculator
                val previewDoc = InvoiceDocument.sampleForPreview(updatedSettings)
                val expectedPreview = SaleTotalsCalculator.calculate(
                    lines = previewDoc.items.map { SaleLineInput(it.unitPrice, it.quantity) },
                    invoiceDiscount = 20.0,
                    posTaxEnabled = false,
                    settings = updatedSettings
                )
                assertEquals(expectedPreview.taxAmount, previewDoc.taxAmount, 0.0)
                assertEquals(expectedPreview.finalAmount, previewDoc.finalAmount, 0.0)
            }
        } finally {
            app.repository.updateSettings(originalSettings, adminUser)
        }
    }

    // =========================================================================
    // ITEM 4: Minimum Allowed Price After Discount Distribution
    // =========================================================================

    @Test
    fun `item4 - minAllowedPrice enforced after line discount and proportional invoice discount share`() = runBlocking {
        val cashierNoMinPerm = UserEntity(
            id = "u_cashier_min",
            username = "cashier_min",
            fullName = "كاشير عادي",
            role = UserRole.SALES.name,
            permissions = "${Permissions.POS_SELL},${Permissions.POS_DISCOUNT}",
            isActive = true
        )
        val cashierWithMinPerm = UserEntity(
            id = "u_cashier_min_ok",
            username = "cashier_min_ok",
            fullName = "مشرف مبيعات",
            role = UserRole.SALES.name,
            permissions = "${Permissions.POS_SELL},${Permissions.POS_DISCOUNT},${Permissions.POS_BELOW_MIN_PRICE}",
            isActive = true
        )
        db.userDao().insertUser(cashierNoMinPerm)
        db.userDao().insertUser(cashierWithMinPerm)

        val prodA = ProductEntity(id = "p_min_a", name = "منتج أ", sellPrice = 100.0, buyPrice = 60.0, minAllowedPrice = 85.0, currentStock = 50.0)
        val prodB = ProductEntity(id = "p_min_b", name = "منتج ب", sellPrice = 100.0, buyPrice = 40.0, minAllowedPrice = 50.0, currentStock = 50.0)
        repo.insertProduct(prodA, admin)
        repo.insertProduct(prodB, admin)

        // Case A: Line discount pushes effective price below minAllowedPrice (100 - 20 = 80 < 85)
        var blockedByLineDiscount = false
        try {
            repo.createSale(
                SaleEntity(
                    id = "sale_min_line_blocked",
                    customerName = "عميل نقدي",
                    totalAmount = 100.0,
                    discountAmount = 20.0,
                    finalAmount = 80.0,
                    paidAmount = 80.0,
                    remainingAmount = 0.0,
                    accountId = accMain.id
                ),
                listOf(
                    SaleItemEntity(
                        id = "si_min_1",
                        saleId = "sale_min_line_blocked",
                        productId = prodA.id,
                        productName = prodA.name,
                        unitPrice = 100.0,
                        buyCost = 60.0,
                        quantity = 1.0,
                        discount = 20.0,
                        subtotal = 80.0,
                        itemType = ItemType.PRODUCT.name
                    )
                ),
                emptyMap(),
                cashierNoMinPerm
            )
        } catch (e: SecurityException) {
            blockedByLineDiscount = e.message?.contains("الحد الأدنى للسعر") == true
        }
        assertTrue("Line discount below minAllowedPrice must be blocked without POS_BELOW_MIN_PRICE", blockedByLineDiscount)

        // Case B: Invoice-level discount share pushes effective unit price of prodA below minAllowedPrice
        // Total = 200 (100 A + 100 B), invoice discount = 40 -> 20 share on A -> effective unit price A = 80 < 85
        var blockedByInvoiceDiscount = false
        try {
            repo.createSale(
                SaleEntity(
                    id = "sale_min_inv_blocked",
                    customerName = "عميل نقدي",
                    totalAmount = 200.0,
                    discountAmount = 40.0,
                    finalAmount = 160.0,
                    paidAmount = 160.0,
                    remainingAmount = 0.0,
                    accountId = accMain.id
                ),
                listOf(
                    SaleItemEntity(
                        id = "si_min_2a",
                        saleId = "sale_min_inv_blocked",
                        productId = prodA.id,
                        productName = prodA.name,
                        unitPrice = 100.0,
                        buyCost = 60.0,
                        quantity = 1.0,
                        discount = 0.0,
                        subtotal = 100.0,
                        itemType = ItemType.PRODUCT.name
                    ),
                    SaleItemEntity(
                        id = "si_min_2b",
                        saleId = "sale_min_inv_blocked",
                        productId = prodB.id,
                        productName = prodB.name,
                        unitPrice = 100.0,
                        buyCost = 40.0,
                        quantity = 1.0,
                        discount = 0.0,
                        subtotal = 100.0,
                        itemType = ItemType.PRODUCT.name
                    )
                ),
                emptyMap(),
                cashierNoMinPerm
            )
        } catch (e: SecurityException) {
            blockedByInvoiceDiscount = e.message?.contains("الحد الأدنى للسعر") == true
        }
        assertTrue("Invoice discount share below minAllowedPrice must be blocked without POS_BELOW_MIN_PRICE", blockedByInvoiceDiscount)

        // Same invoice-level discount MUST succeed for user WITH POS_BELOW_MIN_PRICE
        val allowedWithPerm = repo.createSale(
            SaleEntity(
                id = "sale_min_inv_allowed",
                customerName = "عميل نقدي",
                totalAmount = 200.0,
                discountAmount = 40.0,
                finalAmount = 160.0,
                paidAmount = 160.0,
                remainingAmount = 0.0,
                accountId = accMain.id
            ),
            listOf(
                SaleItemEntity(
                    id = "si_min_3a",
                    saleId = "sale_min_inv_allowed",
                    productId = prodA.id,
                    productName = prodA.name,
                    unitPrice = 100.0,
                    buyCost = 60.0,
                    quantity = 1.0,
                    discount = 0.0,
                    subtotal = 100.0,
                    itemType = ItemType.PRODUCT.name
                ),
                SaleItemEntity(
                    id = "si_min_3b",
                    saleId = "sale_min_inv_allowed",
                    productId = prodB.id,
                    productName = prodB.name,
                    unitPrice = 100.0,
                    buyCost = 40.0,
                    quantity = 1.0,
                    discount = 0.0,
                    subtotal = 100.0,
                    itemType = ItemType.PRODUCT.name
                )
            ),
            emptyMap(),
            cashierWithMinPerm
        )
        assertNotNull(allowedWithPerm)

        // Case C: Exact boundary (100 - 15 = 85 == minAllowedPrice) must be allowed for normal cashier
        val boundarySale = repo.createSale(
            SaleEntity(
                id = "sale_min_exact_boundary",
                customerName = "عميل نقدي",
                totalAmount = 100.0,
                discountAmount = 15.0,
                finalAmount = 85.0,
                paidAmount = 85.0,
                remainingAmount = 0.0,
                accountId = accMain.id
            ),
            listOf(
                SaleItemEntity(
                    id = "si_min_4",
                    saleId = "sale_min_exact_boundary",
                    productId = prodA.id,
                    productName = prodA.name,
                    unitPrice = 100.0,
                    buyCost = 60.0,
                    quantity = 1.0,
                    discount = 15.0,
                    subtotal = 85.0,
                    itemType = ItemType.PRODUCT.name
                )
            ),
            emptyMap(),
            cashierNoMinPerm
        )
        assertNotNull(boundarySale)
    }

    // =========================================================================
    // ITEM 5: Authoritative Product Buy Cost from DB & Service/CustomJob Cost
    // =========================================================================

    @Test
    fun `item5 - createSale reads authoritative DB buyPrice for PRODUCT and rounds SERVICE and CUSTOM_JOB unitCost HALF_UP`() = runBlocking {
        val prod = ProductEntity(
            id = "p_auth_cost",
            name = "منتج تكلفة محدثة",
            sellPrice = 150.0,
            buyPrice = 67.85, // Authoritative DB cost
            currentStock = 20.0,
            itemType = ItemType.PRODUCT.name
        )
        val rawMat = ProductEntity(
            id = "mat_auth_cost",
            name = "خامة طباعة",
            sellPrice = 20.0,
            buyPrice = 10.0,
            currentStock = 100.0,
            itemType = ItemType.MATERIAL.name
        )
        val service = ProductEntity(
            id = "srv_auth_cost",
            name = "خدمة طباعة",
            sellPrice = 50.0,
            buyPrice = 0.0,
            itemType = ItemType.SERVICE.name
        )
        repo.insertProduct(prod, admin)
        repo.insertProduct(rawMat, admin)
        repo.insertProduct(service, admin)

        // Sale passes stale UI buyCost = 40.0 for PRODUCT (must be overwritten by DB buyPrice = 67.85)
        // SERVICE has qty = 3.0 consuming 1.005 * 10 = 10.05 material cost -> 10.05 / 3 = 3.35
        // CUSTOM_JOB has qty = 2.0 consuming 0.501 * 10 = 5.01 material cost -> 5.01 / 2 = 2.505 -> HALF_UP = 2.51
        val saleId = "sale_auth_cost_1"
        val prodItemId = "si_auth_prod"
        val srvItemId = "si_auth_srv"
        val customItemId = "si_auth_custom"

        repo.createSale(
            sale = SaleEntity(
                id = saleId,
                customerName = "عميل نقدي",
                totalAmount = 400.0, // 150*1 + 50*3 + 50*2
                finalAmount = 400.0,
                paidAmount = 400.0,
                remainingAmount = 0.0,
                accountId = accMain.id
            ),
            items = listOf(
                SaleItemEntity(
                    id = prodItemId,
                    saleId = saleId,
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = 150.0,
                    buyCost = 40.0, // Stale/tampered UI buyCost
                    quantity = 1.0,
                    subtotal = 150.0,
                    itemType = ItemType.PRODUCT.name
                ),
                SaleItemEntity(
                    id = srvItemId,
                    saleId = saleId,
                    productId = service.id,
                    productName = service.name,
                    unitPrice = 50.0,
                    buyCost = 0.0,
                    quantity = 3.0,
                    subtotal = 150.0,
                    itemType = ItemType.SERVICE.name
                ),
                SaleItemEntity(
                    id = customItemId,
                    saleId = saleId,
                    productId = "custom_job_1",
                    productName = "شغل خاص",
                    unitPrice = 50.0,
                    buyCost = 0.0,
                    quantity = 2.0,
                    subtotal = 100.0,
                    itemType = "CUSTOM_JOB"
                )
            ),
            materialsPerItem = mapOf(
                srvItemId to listOf(
                    CustomJobMaterialInput(
                        materialId = rawMat.id,
                        materialName = rawMat.name,
                        quantity = 1.005,
                        unitCost = 10.0,
                        unit = "متر"
                    )
                ),
                customItemId to listOf(
                    CustomJobMaterialInput(
                        materialId = rawMat.id,
                        materialName = rawMat.name,
                        quantity = 0.501,
                        unitCost = 10.0,
                        unit = "متر"
                    )
                )
            ),
            currentUser = admin
        )

        val persistedItems = db.saleDao().getItemsForSaleSync(saleId).associateBy { it.id }
        assertEquals("PRODUCT buyCost must come from DB ProductEntity.buyPrice", 67.85, persistedItems[prodItemId]!!.buyCost, 0.0)
        assertEquals("SERVICE unitBuyCost must be calculated and rounded HALF_UP", 3.35, persistedItems[srvItemId]!!.buyCost, 0.0)
        assertEquals("CUSTOM_JOB unitBuyCost must be rounded HALF_UP (5.01 / 2 = 2.505 -> 2.51)", 2.51, persistedItems[customItemId]!!.buyCost, 0.0)
    }

    // =========================================================================
    // ITEM 6: Credit Limit Override Audit Log
    // =========================================================================

    @Test
    fun `item6 - admin overriding customer creditLimit logs audit entry while non-admin is blocked`() = runBlocking {
        val cashier = UserEntity(
            id = "u_cashier_credit",
            username = "cashier_credit",
            fullName = "كاشير",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            isActive = true
        )
        db.userDao().insertUser(cashier)

        val prod = ProductEntity(id = "p_credit_1", name = "جهاز", sellPrice = 250.0, buyPrice = 150.0, currentStock = 10.0)
        repo.insertProduct(prod, admin)

        val customer = CustomerEntity(
            id = "cust_credit_limit",
            name = "أحمد للتجارة",
            balance = 400.0,
            creditLimit = 500.0
        )
        repo.insertCustomer(customer, admin)

        // 1. Non-admin attempting credit sale exceeding creditLimit (400 + 250 = 650 > 500) must be blocked
        var nonAdminBlocked = false
        try {
            repo.createSale(
                SaleEntity(
                    id = "sale_credit_blocked",
                    customerId = customer.id,
                    customerName = customer.name,
                    totalAmount = 250.0,
                    finalAmount = 250.0,
                    paidAmount = 0.0,
                    remainingAmount = 250.0,
                    accountId = null
                ),
                listOf(
                    SaleItemEntity(
                        id = "si_credit_blocked",
                        saleId = "sale_credit_blocked",
                        productId = prod.id,
                        productName = prod.name,
                        unitPrice = 250.0,
                        buyCost = 150.0,
                        quantity = 1.0,
                        subtotal = 250.0,
                        itemType = ItemType.PRODUCT.name
                    )
                ),
                emptyMap(),
                cashier
            )
        } catch (e: IllegalStateException) {
            nonAdminBlocked = true
        }
        assertTrue("Non-admin must be blocked from exceeding customer creditLimit", nonAdminBlocked)
        val logsAfterBlocked = db.auditLogDao().getAllLogs().first()
        assertTrue("No override audit log should exist after blocked non-admin attempt", logsAfterBlocked.none { it.action == "تجاوز الحد الائتماني" })

        // 2. Admin overriding creditLimit succeeds and writes detailed audit log
        val overrideSale = repo.createSale(
            SaleEntity(
                id = "sale_credit_override",
                customerId = customer.id,
                customerName = customer.name,
                totalAmount = 250.0,
                finalAmount = 250.0,
                paidAmount = 0.0,
                remainingAmount = 250.0,
                accountId = null
            ),
            listOf(
                SaleItemEntity(
                    id = "si_credit_override",
                    saleId = "sale_credit_override",
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = 250.0,
                    buyCost = 150.0,
                    quantity = 1.0,
                    subtotal = 250.0,
                    itemType = ItemType.PRODUCT.name
                )
            ),
            emptyMap(),
            admin
        )
        assertNotNull(overrideSale)

        val overrideLogs = db.auditLogDao().getAllLogs().first().filter { it.action == "تجاوز الحد الائتماني" }
        assertEquals("Exactly one credit limit override audit log must be recorded", 1, overrideLogs.size)
        val log = overrideLogs.first()
        assertEquals(admin.id, log.userId)
        assertEquals(admin.fullName, log.userName)
        assertTrue("Audit log must include customer name", log.details.contains("أحمد للتجارة"))
        assertTrue("Audit log must include credit limit", log.details.contains("500.0"))
        assertTrue("Audit log must include previous balance", log.details.contains("400.0"))
        assertTrue("Audit log must include credit amount", log.details.contains("250.0"))
        assertTrue("Audit log must include invoice number", log.details.contains("#${overrideSale.invoiceNumber}"))
    }
}
