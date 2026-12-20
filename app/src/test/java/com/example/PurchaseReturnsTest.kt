package com.example

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.ConnectToStoreResult
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.LedgerRecomputer
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.util.BackupHelper
import com.example.util.IntegrityChecker
import com.example.util.ProfitCalculator
import com.example.util.ProjectCashCalculator
import com.example.util.PurchaseReturnCalculator
import com.example.util.ReturnShippingPolicy
import com.example.util.SupplierReceiptGenerator
import com.example.util.round2
import com.example.util.sumMoney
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
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PurchaseReturnsTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var noPurchasePermUser: UserEntity
    private lateinit var managerNonAdmin: UserEntity
    private lateinit var accCash: AccountEntity
    private lateinit var accBank: AccountEntity
    private lateinit var supplier: SupplierEntity
    private lateinit var prodA: ProductEntity
    private lateinit var prodB: ProductEntity
    private val extraDbs = mutableListOf<AppDatabase>()

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        repo = StoreRepository(db)

        admin = UserEntity(
            id = "admin_pr",
            username = "admin_pr",
            fullName = "مدير النظام",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        managerNonAdmin = UserEntity(
            id = "mgr_pr",
            username = "mgr_pr",
            fullName = "مدير مشتريات غير عام",
            role = UserRole.WAREHOUSE.name,
            permissions = Permissions.PURCHASES_MANAGE,
            isActive = true
        )
        noPurchasePermUser = UserEntity(
            id = "sales_pr",
            username = "sales_pr",
            fullName = "بائع",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(managerNonAdmin)
        db.userDao().insertUser(noPurchasePermUser)

        db.storeSettingsDao().upsertSettings(
            StoreSettingsEntity(id = 1, storeName = "متجري", currencySymbol = "ج.م", allowNegativeStock = false)
        )

        accCash = AccountEntity(id = "acc_cash_pr", name = "الخزينة الرئيسية", type = AccountType.CASH_DRAWER.name, balance = 0.0, isDefault = true)
        accBank = AccountEntity(id = "acc_bank_pr", name = "البنك", type = AccountType.BANK.name, balance = 0.0)
        db.accountDao().insertAccount(accCash)
        db.accountDao().insertAccount(accBank)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(accountId = accCash.id, type = TransactionType.INITIAL_BALANCE.name, amount = 5000.0, userId = admin.id)
        )
        db.accountDao().adjustAccountBalance(accCash.id, 5000.0)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(accountId = accBank.id, type = TransactionType.INITIAL_BALANCE.name, amount = 3000.0, userId = admin.id)
        )
        db.accountDao().adjustAccountBalance(accBank.id, 3000.0)

        supplier = SupplierEntity(id = "supp_pr_1", name = "مورد النور", phone = "01001234567", balance = 0.0)
        db.supplierDao().insertSupplier(supplier)

        prodA = ProductEntity(id = "prod_a", name = "سكر", itemType = ItemType.PRODUCT.name, buyPrice = 10.0, sellPrice = 15.0, currentStock = 0.0, unit = "كيلو", allowDecimalQty = true)
        prodB = ProductEntity(id = "prod_b", name = "أرز", itemType = ItemType.PRODUCT.name, buyPrice = 20.0, sellPrice = 30.0, currentStock = 0.0, unit = "كيلو", allowDecimalQty = true)
        db.productDao().insertProducts(listOf(prodA, prodB))
    }

    @After
    fun tearDown() {
        db.close()
        extraDbs.forEach { it.close() }
        extraDbs.clear()
    }

    private suspend fun createSamplePurchase(
        paid: Double,
        totalOverride: Double? = null,
        discount: Double = 0.0,
        tax: Double = 0.0,
        shipping: Double = 0.0,
        qtyA: Double = 10.0,
        priceA: Double = 10.0,
        qtyB: Double = 0.0,
        priceB: Double = 20.0
    ): Pair<PurchaseEntity, List<PurchaseItemEntity>> {
        val purchaseId = UUID.randomUUID().toString()
        val items = mutableListOf<PurchaseItemEntity>()
        items.add(
            PurchaseItemEntity(
                id = UUID.randomUUID().toString(),
                purchaseId = purchaseId,
                productId = prodA.id,
                productName = prodA.name,
                unitBuyPrice = priceA,
                quantity = qtyA,
                subtotal = round2(qtyA * priceA)
            )
        )
        if (qtyB > 0.0) {
            items.add(
                PurchaseItemEntity(
                    id = UUID.randomUUID().toString(),
                    purchaseId = purchaseId,
                    productId = prodB.id,
                    productName = prodB.name,
                    unitBuyPrice = priceB,
                    quantity = qtyB,
                    subtotal = round2(qtyB * priceB)
                )
            )
        }
        val itemsSum = sumMoney(items.map { it.subtotal })
        val finalAmt = totalOverride ?: round2(itemsSum - discount + tax + shipping)
        val rem = round2((finalAmt - paid).coerceAtLeast(0.0))
        val p = repo.createPurchase(
            purchase = PurchaseEntity(
                id = purchaseId,
                supplierId = supplier.id,
                supplierName = supplier.name,
                totalAmount = itemsSum,
                discountAmount = discount,
                taxAmount = tax,
                shippingCost = shipping,
                finalAmount = finalAmt,
                paidAmount = paid,
                remainingAmount = rem,
                paymentMethod = if (rem > 0.0) "آجل" else "نقدي",
                accountId = if (paid > 0.0) accCash.id else null
            ),
            items = items,
            currentUser = admin
        )
        return p to db.purchaseDao().getItemsForPurchaseSync(p.id)
    }

    private suspend fun assertIntegrityClean() {
        val report = IntegrityChecker(db).checkAll()
        assertTrue("Expected zero integrity discrepancies, found: $report", report.isEmpty())
    }

    @Test
    fun `partial and full returns across all 4 refund modes on cash credit and partial purchases`() = runBlocking {
        // 1. AUTO on partially paid purchase (100 total, 60 paid, 40 remaining) -> return 80 => debtOffset=40, cash=40, credit=0
        val (pAuto, itemsAuto) = createSamplePurchase(paid = 60.0, qtyA = 10.0, priceA = 10.0)
        val rAuto = repo.createPurchaseReturn(
            purchaseId = pAuto.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 8.0, unitPrice = 10.0, saleItemId = itemsAuto.first().id)),
            reason = "تالف",
            refundAccountId = accCash.id,
            currentUser = admin,
            refundMode = PurchaseReturnCalculator.MODE_AUTO
        )
        assertEquals(80.0, rAuto.totalAmount, 0.001)
        assertEquals(40.0, rAuto.debtOffset, 0.001)
        assertEquals(40.0, rAuto.cashRefunded, 0.001)
        assertEquals(0.0, rAuto.creditIssued, 0.001)
        assertEquals(0.0, db.purchaseDao().getPurchaseById(pAuto.id)!!.remainingAmount, 0.001)
        assertEquals(2.0, db.productDao().getProductById(prodA.id)!!.currentStock, 0.001)
        assertEquals(4980.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001) // 5000 - 60 + 40

        // Complete remaining 2 units AUTO -> cash=20
        val rAuto2 = repo.createPurchaseReturn(
            purchaseId = pAuto.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 2.0, unitPrice = 10.0, saleItemId = itemsAuto.first().id)),
            reason = "تالف",
            refundAccountId = accCash.id,
            currentUser = admin,
            refundMode = PurchaseReturnCalculator.MODE_AUTO
        )
        assertEquals(20.0, rAuto2.cashRefunded, 0.001)
        assertEquals(5000.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)

        // 2. DEBT_OFFSET on partially paid (100 total, 60 paid, 40 rem) -> return 80 => debtOffset=40, cash=0, credit=40
        val (pDebt, itemsDebt) = createSamplePurchase(paid = 60.0, qtyA = 10.0, priceA = 10.0)
        val rDebt = repo.createPurchaseReturn(
            purchaseId = pDebt.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 8.0, unitPrice = 10.0, saleItemId = itemsDebt.first().id)),
            reason = "خصم مديونية",
            refundAccountId = null,
            currentUser = admin,
            refundMode = PurchaseReturnCalculator.MODE_DEBT_OFFSET
        )
        assertEquals(40.0, rDebt.debtOffset, 0.001)
        assertEquals(0.0, rDebt.cashRefunded, 0.001)
        assertEquals(40.0, rDebt.creditIssued, 0.001)
        val creditEntry = db.supplierLedgerDao().getLedgerForSupplierSync(supplier.id)
            .first { it.refId == rDebt.id && it.type == SupplierLedgerType.RETURN_CREDIT.name }
        assertEquals(40.0, creditEntry.credit, 0.001)

        // 3. CASH on full cash purchase (100 paid, 0 rem) -> return 50 => cash=50
        val (pCash, itemsCash) = createSamplePurchase(paid = 100.0, qtyA = 10.0, priceA = 10.0)
        val rCash = repo.createPurchaseReturn(
            purchaseId = pCash.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 5.0, unitPrice = 10.0, saleItemId = itemsCash.first().id)),
            reason = "رد نقدي",
            refundAccountId = accBank.id,
            currentUser = admin,
            refundMode = PurchaseReturnCalculator.MODE_CASH
        )
        assertEquals(0.0, rCash.debtOffset, 0.001)
        assertEquals(50.0, rCash.cashRefunded, 0.001)
        assertEquals(0.0, rCash.creditIssued, 0.001)
        assertEquals(3050.0, db.accountDao().getAccountById(accBank.id)!!.balance, 0.001)

        // 4. SUPPLIER_CREDIT on credit purchase (0 paid, 100 rem) -> return 50 => credit=50, purchase.remaining unchanged
        val (pCred, itemsCred) = createSamplePurchase(paid = 0.0, qtyA = 10.0, priceA = 10.0)
        val rCred = repo.createPurchaseReturn(
            purchaseId = pCred.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 5.0, unitPrice = 10.0, saleItemId = itemsCred.first().id)),
            reason = "رصيد دائن",
            refundAccountId = null,
            currentUser = admin,
            refundMode = PurchaseReturnCalculator.MODE_SUPPLIER_CREDIT
        )
        assertEquals(0.0, rCred.debtOffset, 0.001)
        assertEquals(0.0, rCred.cashRefunded, 0.001)
        assertEquals(50.0, rCred.creditIssued, 0.001)
        assertEquals(100.0, db.purchaseDao().getPurchaseById(pCred.id)!!.remainingAmount, 0.001)

        assertIntegrityClean()
    }

    @Test
    fun `rejects over return aggregates duplicates and rejects voidPurchase with returns`() = runBlocking {
        val (p, items) = createSamplePurchase(paid = 0.0, qtyA = 5.0, priceA = 20.0)
        val itemA = items.first()

        // Duplicate lines summing to 6 > 5 must be rejected
        try {
            repo.createPurchaseReturn(
                purchaseId = p.id,
                itemsToReturn = listOf(
                    ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 3.0, unitPrice = 20.0, saleItemId = itemA.id),
                    ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 3.0, unitPrice = 20.0, saleItemId = itemA.id)
                ),
                reason = "مكرر",
                refundAccountId = null,
                currentUser = admin
            )
            fail("Expected IllegalStateException for aggregated over-return")
        } catch (_: IllegalStateException) {}

        // Foreign item rejected
        try {
            repo.createPurchaseReturn(
                purchaseId = p.id,
                itemsToReturn = listOf(
                    ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 1.0, unitPrice = 20.0, saleItemId = "foreign_id")
                ),
                reason = "غريب",
                refundAccountId = null,
                currentUser = admin
            )
            fail("Expected IllegalArgumentException for foreign item")
        } catch (_: IllegalArgumentException) {}

        // Valid partial return
        repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 2.0, unitPrice = 20.0, saleItemId = itemA.id)),
            reason = "جزء",
            refundAccountId = null,
            currentUser = admin
        )

        // voidPurchase MUST be rejected with exact Arabic message
        try {
            repo.voidPurchase(p.id, "محاولة إلغاء", admin)
            fail("Expected IllegalStateException when voiding purchase with active returns")
        } catch (e: IllegalStateException) {
            assertEquals("لا يمكن إلغاء فاتورة شراء لها مرتجعات", e.message)
        }
    }

    @Test
    fun `consecutive partial returns with discount tax and shipping reconcile exactly to finalAmount`() = runBlocking {
        // Items: 3*33.33 = 99.99, discount=10, tax=12.60, shipping=20 => final=122.59
        val (p, items) = createSamplePurchase(paid = 122.59, qtyA = 3.0, priceA = 33.33, discount = 10.0, tax = 12.60, shipping = 20.0)
        val itemA = items.first()

        val r1 = repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 1.0, unitPrice = 33.33, saleItemId = itemA.id)),
            reason = "دفعة 1",
            refundAccountId = accCash.id,
            currentUser = admin,
            shippingPolicy = ReturnShippingPolicy.FULL_RETURN_ONLY
        )
        val r2 = repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 1.0, unitPrice = 33.33, saleItemId = itemA.id)),
            reason = "دفعة 2",
            refundAccountId = accCash.id,
            currentUser = admin,
            shippingPolicy = ReturnShippingPolicy.FULL_RETURN_ONLY
        )
        val r3 = repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 1.0, unitPrice = 33.33, saleItemId = itemA.id)),
            reason = "دفعة 3",
            refundAccountId = accCash.id,
            currentUser = admin,
            shippingPolicy = ReturnShippingPolicy.FULL_RETURN_ONLY
        )
        assertEquals(p.finalAmount, sumMoney(listOf(r1.totalAmount, r2.totalAmount, r3.totalAmount)), 0.001)
        assertTrue("Final return should include full shipping refund", r3.totalAmount > r1.totalAmount)
        assertIntegrityClean()
    }

    @Test
    fun `insufficient stock rejected unless allowed and reserved stock logs warning`() = runBlocking {
        val (p, items) = createSamplePurchase(paid = 100.0, qtyA = 10.0, priceA = 10.0)
        val itemA = items.first()

        // Reserve 8 units via an open order
        val order = OrderEntity(id = "ord_res_1", orderNumber = 1, customerName = "عميل", status = OrderStatus.NEW.name, itemsTotal = 120.0, finalAmount = 120.0)
        db.orderDao().insertOrder(order)
        db.orderDao().insertOrderItems(
            listOf(OrderItemEntity(id = "oi_1", orderId = order.id, productId = prodA.id, productName = prodA.name, quantity = 8.0, unitPrice = 15.0, subtotal = 120.0))
        )

        // Returning 5 leaves physical=5 < reserved=8 -> ALLOWED with warning in audit_logs
        repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 5.0, unitPrice = 10.0, saleItemId = itemA.id)),
            reason = "تجاوز المحجوز",
            refundAccountId = accCash.id,
            currentUser = admin
        )
        val logs = db.auditLogDao().getAllLogs().first()
        assertTrue(logs.any { it.action.contains("المحجوز") })

        // Reduce remaining physical stock to 0
        repo.adjustProductStock(prodA.id, 0.0, "تخفيض", StockMovementType.ADJUSTMENT_DECREASE, admin)
        // Return 2 more with allowNegativeStock = false -> REJECTED
        try {
            repo.createPurchaseReturn(
                purchaseId = p.id,
                itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 2.0, unitPrice = 10.0, saleItemId = itemA.id)),
                reason = "مخزون غير كاف",
                refundAccountId = accCash.id,
                currentUser = admin
            )
            fail("Expected rejection for insufficient stock")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains(prodA.name))
        }

        // Enable allowNegativeStock -> ALLOWED
        db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, allowNegativeStock = true))
        repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 2.0, unitPrice = 10.0, saleItemId = itemA.id)),
            reason = "مسموح بالسالب",
            refundAccountId = accCash.id,
            currentUser = admin
        )
        assertEquals(-2.0, db.productDao().getProductById(prodA.id)!!.currentStock, 0.001)
    }

    @Test
    fun `average cost matches voidPurchase via shared reverseAverageCost`() = runBlocking {
        // Seed initial stock: 10 units @ 10.00
        repo.adjustProductStock(prodA.id, 10.0, "رصيد", StockMovementType.ADJUSTMENT_INCREASE, admin)
        val (p, items) = createSamplePurchase(paid = 100.0, qtyA = 10.0, priceA = 20.0)
        // Weighted average should be (10*10 + 10*20)/20 = 15.0
        assertEquals(15.0, db.productDao().getProductById(prodA.id)!!.buyPrice, 0.001)

        val expectedCost = PurchaseReturnCalculator.reverseAverageCost(20.0, 15.0, 10.0, 20.0)
        assertEquals(10.0, expectedCost, 0.001)

        repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 10.0, unitPrice = 20.0, saleItemId = items.first().id)),
            reason = "إرجاع كامل",
            refundAccountId = accCash.id,
            currentUser = admin
        )
        assertEquals(expectedCost, db.productDao().getProductById(prodA.id)!!.buyPrice, 0.001)
    }

    @Test
    fun `voidPurchaseReturn reverses stock ledger cash and purchase remaining and is idempotent`() = runBlocking {
        val (p, items) = createSamplePurchase(paid = 60.0, qtyA = 10.0, priceA = 10.0)
        val stockBefore = db.productDao().getProductById(prodA.id)!!.currentStock
        val cashBefore = db.accountDao().getAccountById(accCash.id)!!.balance
        val suppBefore = db.supplierDao().getSupplierById(supplier.id)!!.balance

        val ret = repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 8.0, unitPrice = 10.0, saleItemId = items.first().id)),
            reason = "تالف",
            refundAccountId = accCash.id,
            currentUser = admin,
            refundMode = PurchaseReturnCalculator.MODE_AUTO
        )

        // Drain treasury so non-admin void must be rejected
        val cashAfterReturn = db.accountDao().getAccountById(accCash.id)!!.balance
        db.accountDao().adjustAccountBalance(accCash.id, -cashAfterReturn)
        try {
            repo.voidPurchaseReturn(ret.id, "إلغاء", managerNonAdmin)
            fail("Expected rejection when non-admin void causes negative treasury")
        } catch (_: IllegalStateException) {}
        // Restore treasury balance
        db.accountDao().adjustAccountBalance(accCash.id, cashAfterReturn)

        // Blank reason rejected
        try {
            repo.voidPurchaseReturn(ret.id, "   ", admin)
            fail("Expected IllegalArgumentException for blank reason")
        } catch (_: IllegalArgumentException) {}

        repo.voidPurchaseReturn(ret.id, "خطأ إدخال", admin)
        // Second void must be a no-op (idempotent)
        repo.voidPurchaseReturn(ret.id, "تكرار", admin)

        assertEquals(stockBefore, db.productDao().getProductById(prodA.id)!!.currentStock, 0.001)
        assertEquals(cashBefore, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(suppBefore, db.supplierDao().getSupplierById(supplier.id)!!.balance, 0.001)
        assertEquals(40.0, db.purchaseDao().getPurchaseById(p.id)!!.remainingAmount, 0.001)

        // After voiding the purchase return, returnable qty is restored AND voidPurchase succeeds!
        assertEquals(0.0, db.returnDao().getTotalReturnedQtyForPurchaseItem(items.first().id), 0.001)
        repo.voidPurchase(p.id, "إلغاء بعد إلغاء المرتجع", admin)
        assertEquals("VOIDED", db.purchaseDao().getPurchaseById(p.id)!!.status)
        assertIntegrityClean()
    }

    @Test
    fun `permission check and idempotent returnId prevent unauthorized and duplicate returns`() = runBlocking {
        val (p, items) = createSamplePurchase(paid = 100.0, qtyA = 5.0, priceA = 20.0)
        try {
            repo.createPurchaseReturn(
                purchaseId = p.id,
                itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 1.0, unitPrice = 20.0, saleItemId = items.first().id)),
                reason = "غير مصرح",
                refundAccountId = accCash.id,
                currentUser = noPurchasePermUser
            )
            fail("Expected SecurityException for unauthorized user")
        } catch (_: SecurityException) {}

        val fixedId = UUID.randomUUID().toString()
        val first = repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 2.0, unitPrice = 20.0, saleItemId = items.first().id)),
            reason = "أول",
            refundAccountId = accCash.id,
            currentUser = admin,
            returnId = fixedId
        )
        val duplicate = repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 2.0, unitPrice = 20.0, saleItemId = items.first().id)),
            reason = "تكرار",
            refundAccountId = accCash.id,
            currentUser = admin,
            returnId = fixedId
        )
        assertEquals(first.id, duplicate.id)
        assertEquals(3.0, db.productDao().getProductById(prodA.id)!!.currentStock, 0.001)
        assertIntegrityClean()
    }

    @Test
    fun `ProfitCalculator and SQL return aggregates exclude PURCHASE_RETURN`() = runBlocking {
        val (p, items) = createSamplePurchase(paid = 100.0, qtyA = 10.0, priceA = 10.0)
        val sale = repo.createSale(
            sale = SaleEntity(id = "sale_profit_1", customerName = "عميل", totalAmount = 50.0, finalAmount = 50.0, paidAmount = 50.0, accountId = accCash.id),
            items = listOf(SaleItemEntity(id = "si_profit_1", saleId = "sale_profit_1", productId = prodA.id, productName = prodA.name, itemType = ItemType.PRODUCT.name, quantity = 2.0, unitPrice = 25.0, buyCost = 10.0, subtotal = 50.0)),
            currentUser = admin
        )
        val beforeCalc = ProfitCalculator.calculate(
            periodSales = listOf(sale),
            periodSaleItems = db.saleDao().getItemsForSaleSync(sale.id),
            periodReturns = db.returnDao().getReturnsBetweenSync(0L, Long.MAX_VALUE),
            periodReturnItems = db.returnDao().getReturnItemsForReturnsBetweenSync(0L, Long.MAX_VALUE),
            periodExpenses = emptyList(),
            periodIncomes = emptyList()
        )
        val beforeSql = db.returnDao().getReturnsPeriodSummarySync(0L, Long.MAX_VALUE)

        // Add a purchase return -> must NOT change sales revenue, profit, COGS, or return summary
        repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 5.0, unitPrice = 10.0, saleItemId = items.first().id)),
            reason = "اختبار أرباح",
            refundAccountId = accCash.id,
            currentUser = admin
        )

        val afterCalc = ProfitCalculator.calculate(
            periodSales = listOf(sale),
            periodSaleItems = db.saleDao().getItemsForSaleSync(sale.id),
            periodReturns = db.returnDao().getReturnsBetweenSync(0L, Long.MAX_VALUE),
            periodReturnItems = db.returnDao().getReturnItemsForReturnsBetweenSync(0L, Long.MAX_VALUE),
            periodExpenses = emptyList(),
            periodIncomes = emptyList()
        )
        val afterSql = db.returnDao().getReturnsPeriodSummarySync(0L, Long.MAX_VALUE)
        val afterAgg = db.returnDao().getReturnItemsPeriodAggregateSync(0L, Long.MAX_VALUE)

        assertEquals(beforeCalc.netRevenue, afterCalc.netRevenue, 0.001)
        assertEquals(beforeCalc.netProfit, afterCalc.netProfit, 0.001)
        assertEquals(beforeCalc.returnedCogs, afterCalc.returnedCogs, 0.001)
        assertEquals(0, afterCalc.returnCount)
        assertEquals(beforeSql.returnCount, afterSql.returnCount)
        assertEquals(0.0, afterAgg.returnsNetSum, 0.001)
        assertEquals(0.0, afterAgg.returnedCogs, 0.001)
    }

    @Test
    fun `two device sync handles purchase return plus supplier payment and logs over return conflict without deleting`() = runBlocking {
        val transport = InMemoryDriveSyncTransport()
        val keyA = SyncKeyStore(context, prefsName = "pr_sync_a_${UUID.randomUUID()}")
        val keyB = SyncKeyStore(context, prefsName = "pr_sync_b_${UUID.randomUUID()}")
        val dbA = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build().also { extraDbs.add(it) }
        val dbB = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build().also { extraDbs.add(it) }

        var devBIndex = 1
        var nowMs = 1_750_000_000_000L
        val token = "fake-token"
        val storeId = "store_pr_sync_1"
        val pwd = "pass-sync-123"
        val repoA = StoreRepository(dbA, deviceIndexProvider = { 0 })
        val repoB = StoreRepository(dbB, deviceIndexProvider = { devBIndex })
        val engineA = SyncEngine(
            db = dbA,
            transport = transport,
            keyStore = keyA,
            deviceIdProvider = { "dev_pr_A" },
            deviceNameProvider = { "جهاز A" },
            deviceIndexProvider = { 0 },
            currentUserIdProvider = { "admin_sync_pr" },
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
        val engineB = SyncEngine(
            db = dbB,
            transport = transport,
            keyStore = keyB,
            deviceIdProvider = { "dev_pr_B" },
            deviceNameProvider = { "جهاز B" },
            deviceIndexProvider = { devBIndex },
            onDeviceIndexAssigned = { devBIndex = it },
            currentUserIdProvider = { "admin_sync_pr" },
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )

        val adminA = admin.copy(id = "admin_sync_pr")
        dbA.userDao().insertUser(adminA)
        dbA.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, allowNegativeStock = false))
        val cashA = AccountEntity(id = "cash_sync", name = "خزينة", balance = 0.0, isDefault = true)
        dbA.accountDao().insertAccount(cashA)
        dbA.accountDao().insertTransaction(FinancialTransactionEntity(accountId = cashA.id, type = TransactionType.INITIAL_BALANCE.name, amount = 2000.0, userId = adminA.id, date = nowMs))
        dbA.accountDao().adjustAccountBalance(cashA.id, 2000.0)
        val supA = SupplierEntity(id = "sup_sync", name = "مورد متزامن", balance = 0.0)
        dbA.supplierDao().insertSupplier(supA)
        val prdA = ProductEntity(id = "prd_sync", name = "بضاعة", buyPrice = 10.0, sellPrice = 20.0, currentStock = 0.0)
        dbA.productDao().insertProduct(prdA)

        // Purchase 10 @ 10 = 100 credit
        val pSyncId = "p_sync_1"
        val p = repoA.createPurchase(
            purchase = PurchaseEntity(id = pSyncId, supplierId = supA.id, supplierName = supA.name, totalAmount = 100.0, finalAmount = 100.0, paidAmount = 0.0, remainingAmount = 100.0, paymentMethod = "آجل", createdAt = nowMs),
            items = listOf(PurchaseItemEntity(id = "pi_sync_1", purchaseId = pSyncId, productId = prdA.id, productName = prdA.name, unitBuyPrice = 10.0, quantity = 10.0, subtotal = 100.0)),
            currentUser = adminA
        )

        engineA.createNewStore(token, storeId, "متجر مرتجع المشتريات", pwd, adminA).getOrThrow()
        assertTrue(engineB.connectToExistingStore(token, pwd).getOrThrow() is ConnectToStoreResult.Connected)
        nowMs += 2_000L
        engineA.syncNow(token).getOrThrow()
        engineB.syncNow(token).getOrThrow()

        // Device A: return 6 (debtOffset=60)
        nowMs += 2_000L
        repoA.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prdA.id, productName = prdA.name, quantity = 6.0, unitPrice = 10.0, saleItemId = "pi_sync_1")),
            reason = "مرتجع أ",
            refundAccountId = null,
            currentUser = adminA
        )
        // Device B (offline!): return 6 on SAME purchase item (combined 12 > 10!) AND pay 20 to supplier
        nowMs += 2_000L
        repoB.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prdA.id, productName = prdA.name, quantity = 6.0, unitPrice = 10.0, saleItemId = "pi_sync_1")),
            reason = "مرتجع ب",
            refundAccountId = null,
            currentUser = adminA
        )
        repoB.recordSupplierPayment(supA.id, 20.0, cashA.id, "دفعة ب", adminA)

        // Sync both ways
        nowMs += 2_000L
        engineA.syncNow(token).getOrThrow()
        engineB.syncNow(token).getOrThrow()
        engineA.syncNow(token).getOrThrow()

        // BOTH returns MUST remain preserved (zero silent deletion!) AND conflict logged
        val returnsA = dbA.returnDao().getReturnsForInvoice(p.id)
        val returnsB = dbB.returnDao().getReturnsForInvoice(p.id)
        assertEquals(2, returnsA.size)
        assertEquals(2, returnsB.size)

        val conflictsA = dbA.syncDao().getAllConflicts()
        assertTrue(
            "Expected PURCHASE_OVER_RETURN_CONFLICT on device A, got: $conflictsA",
            conflictsA.any { it.type == SyncConflictEntity.TYPE_PURCHASE_OVER_RETURN_CONFLICT }
        )
        // Unique return numbers resolved cleanly (no duplicate returnNumber)
        assertEquals(returnsA.map { it.returnNumber }.toSet().size, returnsA.size)
    }

    @Test
    fun `receipt pdf thermal and whatsapp text generate cleanly and backup round trips purchase returns`() = runBlocking {
        val (p, items) = createSamplePurchase(paid = 100.0, qtyA = 4.0, priceA = 25.0)
        val ret = repo.createPurchaseReturn(
            purchaseId = p.id,
            itemsToReturn = listOf(ReturnItemEntity(productId = prodA.id, productName = prodA.name, quantity = 2.0, unitPrice = 25.0, saleItemId = items.first().id)),
            reason = "اختبار إيصال",
            refundAccountId = accCash.id,
            currentUser = admin
        )
        val retItems = db.returnDao().getReturnItemsByReturnId(ret.id)
        val settings = StoreSettingsEntity(id = 1, storeName = "متجر الاختبار", phone = "01000000000", currencySymbol = "ج.م")

        val waText = SupplierReceiptGenerator.formatPurchaseReturnWhatsAppText(ret, retItems, settings)
        assertTrue(waText.contains("RET-${ret.returnNumber}"))
        assertTrue(waText.contains(supplier.name))

        val pdfA4 = SupplierReceiptGenerator.generatePurchaseReturnPdf(context, ret, retItems, settings, thermal80mm = false)
        val pdfThermal = SupplierReceiptGenerator.generatePurchaseReturnPdf(context, ret, retItems, settings, thermal80mm = true)
        assertNotNull(pdfA4)
        assertNotNull(pdfThermal)
        assertTrue(pdfA4!!.length() > 0L)
        assertTrue(pdfThermal!!.length() > 0L)

        // Backup & restore round trip preserves PURCHASE_RETURN and ReturnItem.saleItemId
        val backupFile = File(context.cacheDir, "pr_backup_${UUID.randomUUID()}.json.gz")
        BackupHelper.writeFullBackupToFile(db, backupFile, gzipOutput = true)
        val restoreDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build().also { extraDbs.add(it) }
        val res = BackupHelper.restoreBackupFromFileWithDetails(restoreDb, backupFile, null, null)
        assertTrue(res.success)
        val restoredRet = restoreDb.returnDao().getReturnById(ret.id)
        assertNotNull(restoredRet)
        assertEquals(ReturnType.PURCHASE_RETURN.name, restoredRet!!.type)
        assertEquals(items.first().id, restoreDb.returnDao().getReturnItemsByReturnId(ret.id).first().sourceItemId)
        backupFile.delete()
        Unit
    }
}
