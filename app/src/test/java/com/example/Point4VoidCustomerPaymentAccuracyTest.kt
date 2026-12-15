package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.LedgerRecomputer
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.IntegrityChecker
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
class Point4VoidCustomerPaymentAccuracyTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var cashAccount: AccountEntity
    private lateinit var product: ProductEntity

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        repo = StoreRepository(db)

        admin = UserEntity(
            id = "admin_p4",
            username = "admin_p4",
            fullName = "مدير اختبار 4",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)

        cashAccount = AccountEntity(
            id = "acc_cash_p4",
            name = "الخزينة الرئيسية",
            type = AccountType.CASH_DRAWER.name,
            balance = 0.0,
            isDefault = true
        )
        db.accountDao().insertAccount(cashAccount)
        db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1))

        product = ProductEntity(
            id = "prod_p4",
            name = "منتج اختبار",
            buyPrice = 60.0,
            sellPrice = 100.0,
            currentStock = 100.0,
            itemType = ItemType.PRODUCT.name,
            isActive = true
        )
        db.productDao().insertProduct(product)
        // Ensure opening stock movement exists so IntegrityChecker checks products cleanly too
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                productId = product.id,
                productName = product.name,
                type = StockMovementType.INITIAL_STOCK.name,
                quantityChange = 100.0,
                remainingStockAfter = 100.0,
                referenceNumber = "OPENING",
                notes = "رصيد افتتاحي للاختبار",
                userId = admin.id,
                date = 1L
            )
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun createCustomer(id: String): CustomerEntity {
        val c = CustomerEntity(
            id = id,
            name = "عميل $id",
            phone = "010${id.hashCode().and(0xFFFFFF).toString().padStart(8, '0').take(8)}",
            isActive = true
        )
        repo.insertCustomer(c, admin)
        return db.customerDao().getCustomerById(id)!!
    }

    private suspend fun createSaleForCustomer(
        customer: CustomerEntity,
        qty: Double,
        paidAtSale: Double
    ): Pair<SaleEntity, SaleItemEntity> {
        val total = qty * 100.0
        val remaining = total - paidAtSale
        val sale = SaleEntity(
            customerId = customer.id,
            customerName = customer.name,
            totalAmount = total,
            discountAmount = 0.0,
            taxAmount = 0.0,
            finalAmount = total,
            paidAmount = paidAtSale,
            remainingAmount = remaining,
            paymentMethod = if (paidAtSale > 0.0) "نقدي" else "آجل",
            accountId = if (paidAtSale > 0.0) cashAccount.id else null,
            userId = admin.id,
            userName = admin.fullName
        )
        val item = SaleItemEntity(
            saleId = sale.id,
            productId = product.id,
            productName = product.name,
            itemType = ItemType.PRODUCT.name,
            quantity = qty,
            unitPrice = 100.0,
            buyCost = 60.0,
            subtotal = total
        )
        val created = repo.createSale(
            sale = sale,
            items = listOf(item),
            currentUser = admin
        )
        return created to item
    }

    private fun makeReturnItem(saleItem: SaleItemEntity, qty: Double): ReturnItemEntity {
        return ReturnItemEntity(
            returnId = "",
            saleItemId = saleItem.id,
            productId = saleItem.productId,
            productName = saleItem.productName,
            quantity = qty,
            unitPrice = saleItem.unitPrice,
            subtotal = qty * saleItem.unitPrice
        )
    }

    private suspend fun assertMatchesLedgerRecomputerAndZeroDiscrepancies(
        saleId: String,
        customerId: String,
        accountId: String
    ) {
        val saleBefore = db.saleDao().getSaleById(saleId)!!
        val custBefore = db.customerDao().getCustomerById(customerId)!!
        val accBefore = db.accountDao().getAccountById(accountId)!!

        val custDiscrepancies = repo.getCustomerReconciliationDiscrepancies()
        assertTrue(
            "Expected 0 customer reconciliation discrepancies, found: $custDiscrepancies",
            custDiscrepancies.isEmpty()
        )

        val integrityDiscrepancies = IntegrityChecker(db).checkAll()
        assertTrue(
            "Expected 0 IntegrityChecker discrepancies, found: $integrityDiscrepancies",
            integrityDiscrepancies.isEmpty()
        )

        // Now run full from-scratch LedgerRecomputer and verify every single number matches penny-for-penny
        LedgerRecomputer(db).recomputeAll()

        val saleAfter = db.saleDao().getSaleById(saleId)!!
        val custAfter = db.customerDao().getCustomerById(customerId)!!
        val accAfter = db.accountDao().getAccountById(accountId)!!

        assertEquals("sale.paidAmount must match LedgerRecomputer", saleAfter.paidAmount, saleBefore.paidAmount, 0.001)
        assertEquals("sale.remainingAmount must match LedgerRecomputer", saleAfter.remainingAmount, saleBefore.remainingAmount, 0.001)
        assertEquals("sale.debtOffsetAmount must match LedgerRecomputer", saleAfter.debtOffsetAmount, saleBefore.debtOffsetAmount, 0.001)
        assertEquals("sale.effectiveRemaining must match LedgerRecomputer", saleAfter.effectiveRemaining, saleBefore.effectiveRemaining, 0.001)
        assertEquals("customer.balance must match LedgerRecomputer", custAfter.balance, custBefore.balance, 0.001)
        assertEquals("account.balance must match LedgerRecomputer", accAfter.balance, accBefore.balance, 0.001)
    }

    @Test
    fun creditInvoice_twoPayments_partialReturnWithDebtOffset_voidFirstPayment_matchesLedgerRecomputer() = runBlocking {
        val customer = createCustomer("c_p4_case1")
        // 10 * 100 = 1000 EGP full credit invoice
        val (sale, saleItem) = createSaleForCustomer(customer, qty = 10.0, paidAtSale = 0.0)

        // Two customer payments: 400 + 200 = 600
        val rcp1 = repo.recordCustomerPaymentWithReceipt(
            customerId = customer.id, amount = 400.0, accountId = cashAccount.id, notes = "دفعة 1", currentUser = admin
        )
        repo.recordCustomerPaymentWithReceipt(
            customerId = customer.id, amount = 200.0, accountId = cashAccount.id, notes = "دفعة 2", currentUser = admin
        )

        // Partial return of 3 units = 300 EGP (deducted from remaining 400 via debtOffset)
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(makeReturnItem(saleItem, 3.0)),
            reason = "تالف جزئي",
            refundAccountId = cashAccount.id,
            currentUser = admin,
            refundMode = "AUTO"
        )

        val saleBeforeVoid = db.saleDao().getSaleById(sale.id)!!
        assertEquals(600.0, saleBeforeVoid.paidAmount, 0.001)
        assertEquals(400.0, saleBeforeVoid.remainingAmount, 0.001)
        assertEquals(300.0, saleBeforeVoid.debtOffsetAmount, 0.001)
        assertEquals(100.0, saleBeforeVoid.effectiveRemaining, 0.001)

        // Void the first payment (400 EGP)
        repo.voidCustomerPayment(
            receiptNumber = rcp1.receiptNumber,
            reason = "شيك مرتد",
            currentUser = admin
        )

        val saleAfterVoid = db.saleDao().getSaleById(sale.id)!!
        val custAfterVoid = db.customerDao().getCustomerById(customer.id)!!
        val cashAfterVoid = db.accountDao().getAccountById(cashAccount.id)!!

        assertEquals(200.0, saleAfterVoid.paidAmount, 0.001)
        assertEquals(800.0, saleAfterVoid.remainingAmount, 0.001)
        assertEquals(300.0, saleAfterVoid.debtOffsetAmount, 0.001)
        assertEquals(500.0, saleAfterVoid.effectiveRemaining, 0.001)
        assertEquals(500.0, custAfterVoid.balance, 0.001)
        assertEquals(200.0, cashAfterVoid.balance, 0.001)

        assertMatchesLedgerRecomputerAndZeroDiscrepancies(sale.id, customer.id, cashAccount.id)
    }

    @Test
    fun partialPaidAtSale_payment_partialReturnWithCashAndDebtOffset_voidPayment_respectsPaidAtSaleAndCreditAtSale() = runBlocking {
        val customer = createCustomer("c_p4_case2")
        // 10 * 100 = 1000 EGP: paidAtSale = 400, creditAtSale = 600
        val (sale, saleItem) = createSaleForCustomer(customer, qty = 10.0, paidAtSale = 400.0)

        // Payment 1 = 300 (paidAmount = 700, remainingAmount = 300, cash = 700)
        val rcp1 = repo.recordCustomerPaymentWithReceipt(
            customerId = customer.id, amount = 300.0, accountId = cashAccount.id, notes = "دفعة 1", currentUser = admin
        )

        // Partial return of 4 units = 400 EGP (CASH -> 300 debtOffset + 100 cash refund)
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(makeReturnItem(saleItem, 4.0)),
            reason = "مرتجع جزئي مع رد نقدي",
            refundAccountId = cashAccount.id,
            currentUser = admin,
            refundMode = "CASH"
        )

        // Void Payment 1 (300 EGP)
        repo.voidCustomerPayment(
            receiptNumber = rcp1.receiptNumber,
            reason = "خطأ تحصيل",
            currentUser = admin
        )

        val saleAfterVoid = db.saleDao().getSaleById(sale.id)!!
        val custAfterVoid = db.customerDao().getCustomerById(customer.id)!!
        val cashAfterVoid = db.accountDao().getAccountById(cashAccount.id)!!

        // Must preserve paidAtSale = 400 and creditAtSale = 600, with debtOffset = 300 -> effectiveRemaining = 300
        assertEquals(400.0, saleAfterVoid.paidAmount, 0.001)
        assertEquals(600.0, saleAfterVoid.remainingAmount, 0.001)
        assertEquals(300.0, saleAfterVoid.debtOffsetAmount, 0.001)
        assertEquals(300.0, saleAfterVoid.effectiveRemaining, 0.001)
        assertEquals(300.0, custAfterVoid.balance, 0.001)
        // Cash: +400 (at sale) +300 (rcp1) -100 (cash refund) -300 (void rcp1) = 300
        assertEquals(300.0, cashAfterVoid.balance, 0.001)

        assertMatchesLedgerRecomputerAndZeroDiscrepancies(sale.id, customer.id, cashAccount.id)
    }

    @Test
    fun excessCreditPayment_withPartialReturn_voidFirstPayment_reabsorbsExcessCreditAndMatchesLedgerRecomputer() = runBlocking {
        val customer = createCustomer("c_p4_case3")
        // 10 * 100 = 1000 EGP: paidAtSale = 200, creditAtSale = 800
        val (sale, saleItem) = createSaleForCustomer(customer, qty = 10.0, paidAtSale = 200.0)

        // Payment 1 = 500 -> paid = 700, rem = 300
        val rcp1 = repo.recordCustomerPaymentWithReceipt(
            customerId = customer.id, amount = 500.0, accountId = cashAccount.id, notes = "دفعة 1", currentUser = admin
        )

        // Partial return of 2 units = 200 EGP -> debtOffset = 200, effectiveRemaining = 100
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(makeReturnItem(saleItem, 2.0)),
            reason = "مرتجع 2 وحدة",
            refundAccountId = cashAccount.id,
            currentUser = admin,
            refundMode = "AUTO"
        )

        // Payment 2 = 300 -> 100 applied to sale + 200 excess credit (refId = null), customer.balance = -200
        repo.recordCustomerPaymentWithReceipt(
            customerId = customer.id, amount = 300.0, accountId = cashAccount.id, notes = "دفعة مع رصيد دائن", currentUser = admin
        )
        assertEquals(-200.0, db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)

        // Void Payment 1 (500 EGP) -> customer.balance becomes +300, and the 200 excess credit MUST be absorbed
        // into the open invoice so sale.effectiveRemaining == 300 (matching LedgerRecomputer and 0 discrepancies!)
        repo.voidCustomerPayment(
            receiptNumber = rcp1.receiptNumber,
            reason = "إلغاء دفعة مع وجود رصيد دائن",
            currentUser = admin
        )

        val saleAfterVoid = db.saleDao().getSaleById(sale.id)!!
        val custAfterVoid = db.customerDao().getCustomerById(customer.id)!!
        val cashAfterVoid = db.accountDao().getAccountById(cashAccount.id)!!

        assertEquals(500.0, saleAfterVoid.paidAmount, 0.001)       // 200 at sale + 100 direct + 200 reabsorbed excess
        assertEquals(500.0, saleAfterVoid.remainingAmount, 0.001)  // 800 creditAtSale - 300
        assertEquals(200.0, saleAfterVoid.debtOffsetAmount, 0.001)
        assertEquals(300.0, saleAfterVoid.effectiveRemaining, 0.001)
        assertEquals(300.0, custAfterVoid.balance, 0.001)
        // Cash: +200 (at sale) +500 (rcp1) +300 (rcp2) -500 (void rcp1) = 500
        assertEquals(500.0, cashAfterVoid.balance, 0.001)

        assertMatchesLedgerRecomputerAndZeroDiscrepancies(sale.id, customer.id, cashAccount.id)
    }

    @Test
    fun voidingBothPaymentsSequentially_afterPartialReturn_leavesExactNetDebtAndZeroCash() = runBlocking {
        val customer = createCustomer("c_p4_case4")
        val (sale, saleItem) = createSaleForCustomer(customer, qty = 10.0, paidAtSale = 0.0)

        val rcp1 = repo.recordCustomerPaymentWithReceipt(
            customerId = customer.id, amount = 350.0, accountId = cashAccount.id, notes = "دفعة 1", currentUser = admin
        )
        val rcp2 = repo.recordCustomerPaymentWithReceipt(
            customerId = customer.id, amount = 250.0, accountId = cashAccount.id, notes = "دفعة 2", currentUser = admin
        )

        // Partial return of 2 units = 200 EGP (debtOffset = 200)
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(makeReturnItem(saleItem, 2.0)),
            reason = "مرتجع جزئي",
            refundAccountId = cashAccount.id,
            currentUser = admin,
            refundMode = "AUTO"
        )

        repo.voidCustomerPayment(rcp2.receiptNumber, "إلغاء الثانية", admin)
        assertMatchesLedgerRecomputerAndZeroDiscrepancies(sale.id, customer.id, cashAccount.id)

        repo.voidCustomerPayment(rcp1.receiptNumber, "إلغاء الأولى", admin)
        val finalSale = db.saleDao().getSaleById(sale.id)!!
        val finalCust = db.customerDao().getCustomerById(customer.id)!!
        val finalCash = db.accountDao().getAccountById(cashAccount.id)!!

        assertEquals(0.0, finalSale.paidAmount, 0.001)
        assertEquals(1000.0, finalSale.remainingAmount, 0.001)
        assertEquals(200.0, finalSale.debtOffsetAmount, 0.001)
        assertEquals(800.0, finalSale.effectiveRemaining, 0.001)
        assertEquals(800.0, finalCust.balance, 0.001)
        assertEquals(0.0, finalCash.balance, 0.001)

        assertMatchesLedgerRecomputerAndZeroDiscrepancies(sale.id, customer.id, cashAccount.id)
    }
}
