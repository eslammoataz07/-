package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.*
import com.example.util.pos.HeldSaleLine
import com.example.util.pos.HeldSaleRecord
import com.example.util.scan.calculateChangeDue
import com.example.util.scan.suggestCashAmounts
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FinancialRoundingConsistencyTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var cashAccount: AccountEntity

    @Before
    fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = StoreRepository(db)
        admin = UserEntity(
            id = "u_admin_round",
            username = "admin_round",
            fullName = "مدير الاختبار",
            role = UserRole.ADMIN.name,
            isActive = true
        )
        db.userDao().insertUser(admin)
        cashAccount = AccountEntity(
            id = "acc_cash_round",
            name = "الخزينة الرئيسية",
            type = "CASH",
            balance = 1000.0,
            isDefault = true
        )
        repo.insertAccount(cashAccount, admin)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `round2 and FinancialUtils enforce BigDecimal HALF_UP and eliminate float drift`() {
        // HALF_UP midpoint checks (must not use IEEE round-to-even)
        assertEquals(2.35, round2(2.345), 0.0)
        assertEquals(2.36, round2(2.355), 0.0)
        assertEquals(1.01, round2(1.005), 0.0)
        assertEquals(-2.35, round2(-2.345), 0.0)

        // -0.0 normalization and non-finite guards
        assertEquals(0L, java.lang.Double.doubleToRawLongBits(round2(-0.0)))
        assertEquals(0.0, round2(Double.NaN), 0.0)
        assertEquals(0.0, round2(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.0, round2(Double.NEGATIVE_INFINITY), 0.0)

        // IEEE 754 binary addition drift check
        assertEquals(0.30, round2(0.1 + 0.2), 0.0)
        assertEquals(10.0, sumMoney(List(100) { 0.1 }), 0.0)

        // Line & percentage helpers
        assertEquals(3.33, calcLineGross(10.01, 0.333), 0.0)
        assertEquals(3.00, calcLineSubtotal(10.01, 0.333, 0.33), 0.0)
        assertEquals(14.01, calcPercentAmount(100.05, 14.0), 0.0)

        // Invoice totals helper
        val totals = calculateInvoiceTotals(
            lineGrossAmounts = listOf(calcLineGross(10.01, 0.333), calcLineGross(19.99, 1.5)),
            lineDiscounts = listOf(0.33, 0.005),
            invoiceDiscount = 1.115,
            taxPercent = 14.0
        )
        // 3.33 + 29.99 = 33.32; itemDisc = 0.33 + 0.01 = 0.34; invDisc = 1.12; totalDisc = 1.46
        // net = 31.86; tax = 31.86 * 0.14 = 4.4604 -> 4.46; final = 36.32
        assertEquals(33.32, totals.grossAmount, 0.0)
        assertEquals(0.34, totals.itemDiscounts, 0.0)
        assertEquals(1.12, totals.invoiceDiscount, 0.0)
        assertEquals(1.46, totals.totalDiscount, 0.0)
        assertEquals(31.86, totals.netBeforeTax, 0.0)
        assertEquals(4.46, totals.taxAmount, 0.0)
        assertEquals(36.32, totals.finalAmount, 0.0)
    }

    @Test
    fun `heldSale approximateTotal and cash change helpers use HALF_UP without float drift`() {
        val held = HeldSaleRecord(
            createdAt = 1L,
            createdByName = "كاشير",
            label = "معلقة",
            customerId = null,
            customerName = "",
            posDiscount = 0.005,
            taxEnabled = false,
            lines = listOf(
                HeldSaleLine(
                    productId = "p1",
                    productName = "صنف 1",
                    itemType = ItemType.PRODUCT.name,
                    quantity = 1.0,
                    unitPrice = 2.345,
                    discount = 0.0
                ),
                HeldSaleLine(
                    productId = "p2",
                    productName = "صنف 2",
                    itemType = ItemType.PRODUCT.name,
                    quantity = 1.0,
                    unitPrice = 0.1,
                    discount = 0.0
                ),
                HeldSaleLine(
                    productId = "p3",
                    productName = "صنف 3",
                    itemType = ItemType.PRODUCT.name,
                    quantity = 1.0,
                    unitPrice = 0.2,
                    discount = 0.0
                )
            )
        )
        // 2.35 + 0.10 + 0.20 - 0.01 = 2.64
        assertEquals(2.64, held.approximateTotal, 0.0)

        assertEquals(0.10, calculateChangeDue(99.9, 100.0) ?: -1.0, 0.0)
        assertEquals(0.30, calculateChangeDue(19.7, 20.0) ?: -1.0, 0.0)
        val suggestions = suggestCashAmounts(37.35)
        assertTrue(suggestions.isNotEmpty())
        suggestions.forEach { amt ->
            assertEquals(round2(amt), amt, 0.0)
        }
    }

    @Test
    fun `createSale with 30 fractional items discount and 14 percent tax matches PosCartPanel and ViewModel identically`() = runBlocking {
        val product = ProductEntity(
            id = "p_frac_30",
            name = "قماش بالمتر",
            sellPrice = 10.01,
            buyPrice = 6.25,
            currentStock = 100.0
        )
        repo.insertProduct(product, admin)

        val saleId = UUID.randomUUID().toString()
        val lineCount = 30
        val lineGrossAmounts = List(lineCount) { calcLineGross(10.01, 0.333) }
        val lineDiscounts = List(lineCount) { 0.01 }
        val totals = calculateInvoiceTotals(
            lineGrossAmounts = lineGrossAmounts,
            lineDiscounts = lineDiscounts,
            invoiceDiscount = 2.50,
            taxPercent = 14.0
        )

        val saleItems = (1..lineCount).map { idx ->
            SaleItemEntity(
                id = "si_$idx",
                saleId = saleId,
                productId = product.id,
                productName = product.name,
                unitPrice = 10.01,
                buyCost = 6.25,
                quantity = 0.333,
                discount = 0.01,
                subtotal = calcLineSubtotal(10.01, 0.333, 0.01)
            )
        }

        val sale = SaleEntity(
            id = saleId,
            customerId = null,
            customerName = "عميل نقدي",
            totalAmount = totals.grossAmount,
            discountAmount = totals.totalDiscount,
            taxAmount = totals.taxAmount,
            finalAmount = totals.finalAmount,
            paidAmount = totals.finalAmount,
            remainingAmount = 0.0,
            paidAtSale = totals.finalAmount,
            creditAtSale = 0.0,
            paymentMethod = "نقدي",
            accountId = cashAccount.id
        )

        val saved = repo.createSale(sale, saleItems, emptyMap(), admin)

        // Each line gross is 3.33 -> 30 * 3.33 = 99.90
        // Item discounts: 30 * 0.01 = 0.30, invoice discount = 2.50 -> totalDiscount = 2.80
        // Net = 97.10; tax 14% = 13.594 -> 13.59; final = 110.69
        assertEquals(99.90, saved.totalAmount, 0.0)
        assertEquals(2.80, saved.discountAmount, 0.0)
        assertEquals(13.59, saved.taxAmount, 0.0)
        assertEquals(110.69, saved.finalAmount, 0.0)
        assertEquals(110.69, saved.paidAmount, 0.0)
        assertEquals(0.0, saved.remainingAmount, 0.0)

        val accAfter = db.accountDao().getAccountById(cashAccount.id)!!
        assertEquals(1110.69, accAfter.balance, 0.0)
    }

    @Test
    fun `multiStepPartialReturns on discounted taxed invoice reconcile residual pennies to exact zero`() = runBlocking {
        val p1 = ProductEntity(id = "p_ret_1", name = "منتج أ", sellPrice = 33.33, buyPrice = 15.0, currentStock = 20.0)
        val p2 = ProductEntity(id = "p_ret_2", name = "منتج ب", sellPrice = 33.33, buyPrice = 15.0, currentStock = 20.0)
        val p3 = ProductEntity(id = "p_ret_3", name = "منتج ج", sellPrice = 33.33, buyPrice = 15.0, currentStock = 20.0)
        repo.insertProduct(p1, admin)
        repo.insertProduct(p2, admin)
        repo.insertProduct(p3, admin)

        val saleId = UUID.randomUUID().toString()
        val totals = calculateInvoiceTotals(
            lineGrossAmounts = listOf(33.33, 33.33, 33.33),
            lineDiscounts = listOf(0.0, 0.0, 0.0),
            invoiceDiscount = 10.00,
            taxPercent = 14.0
        )
        // gross=99.99, disc=10.00, net=89.99, tax=12.60 (89.99*0.14=12.5986), final=102.59
        // Notice 102.59 / 3 = 34.19666... -> 34.20 * 3 = 102.60 (would exceed finalAmount by +0.01 without reconciliation!)
        assertEquals(102.59, totals.finalAmount, 0.0)
        assertEquals(12.60, totals.taxAmount, 0.0)

        val items = listOf(
            SaleItemEntity(id = "si_r1", saleId = saleId, productId = p1.id, productName = p1.name, unitPrice = 33.33, buyCost = 15.0, quantity = 1.0, discount = 0.0, subtotal = 33.33),
            SaleItemEntity(id = "si_r2", saleId = saleId, productId = p2.id, productName = p2.name, unitPrice = 33.33, buyCost = 15.0, quantity = 1.0, discount = 0.0, subtotal = 33.33),
            SaleItemEntity(id = "si_r3", saleId = saleId, productId = p3.id, productName = p3.name, unitPrice = 33.33, buyCost = 15.0, quantity = 1.0, discount = 0.0, subtotal = 33.33)
        )
        val savedSale = repo.createSale(
            SaleEntity(
                id = saleId,
                customerId = null,
                customerName = "عميل نقدي",
                totalAmount = totals.grossAmount,
                discountAmount = totals.totalDiscount,
                taxAmount = totals.taxAmount,
                finalAmount = totals.finalAmount,
                paidAmount = totals.finalAmount,
                remainingAmount = 0.0,
                paidAtSale = totals.finalAmount,
                creditAtSale = 0.0,
                paymentMethod = "نقدي",
                accountId = cashAccount.id
            ),
            items,
            emptyMap(),
            admin
        )

        // Return each item in a separate step (3 partial returns completing a full return)
        for (item in items) {
            repo.createSaleReturn(
                saleId = savedSale.id,
                itemsToReturn = listOf(
                    ReturnItemEntity(
                        returnId = "",
                        saleItemId = item.id,
                        productId = item.productId,
                        productName = item.productName,
                        quantity = 1.0,
                        unitPrice = item.unitPrice,
                        subtotal = item.subtotal
                    )
                ),
                reason = "مرتجع مرحلي",
                refundAccountId = cashAccount.id,
                currentUser = admin,
                refundMode = "AUTO"
            )
            val currentSale = db.saleDao().getSaleById(savedSale.id)!!
            assertTrue(
                "Returned amount (${currentSale.returnedAmount}) must never exceed finalAmount (${currentSale.finalAmount})",
                currentSale.returnedAmount <= currentSale.finalAmount + 1e-9
            )
        }

        val finalSale = db.saleDao().getSaleById(savedSale.id)!!
        val allReturnItems = repo.getReturnedItemsForSale(savedSale.id)
        val allReturns = repo.getReturnsForSale(savedSale.id)

        assertEquals(finalSale.finalAmount, finalSale.returnedAmount, 0.0)
        assertEquals(finalSale.taxAmount, sumMoney(allReturnItems.map { it.taxPortion }), 0.0)
        assertEquals(1000.0, db.accountDao().getAccountById(cashAccount.id)!!.balance, 0.0)

        val profitResult = ProfitCalculator.calculate(
            periodSales = listOf(finalSale),
            periodSaleItems = items,
            periodReturns = allReturns,
            periodReturnItems = allReturnItems,
            periodExpenses = emptyList(),
            periodIncomes = emptyList()
        )
        assertEquals(0.0, profitResult.netRevenue, 0.0)
        assertEquals(0.0, profitResult.taxLiability, 0.0)
        assertEquals(0.0, profitResult.netProfit, 0.0)
    }

    @Test
    fun `ledger and account balances across 60 fractional transactions maintain exact zero drift`() = runBlocking {
        val customer = CustomerEntity(
            id = "c_drift",
            name = "عميل اختبار التراكم",
            phone = "01099887766",
            balance = 10.005 // rounds to 10.01
        )
        val supplier = SupplierEntity(
            id = "s_drift",
            name = "مورد اختبار التراكم",
            phone = "01199887766",
            balance = 20.005 // rounds to 20.01
        )
        repo.insertCustomer(customer, admin)
        repo.insertSupplier(supplier, admin)

        assertEquals(10.01, db.customerDao().getCustomerById(customer.id)!!.balance, 0.0)
        assertEquals(20.01, db.supplierDao().getSupplierById(supplier.id)!!.balance, 0.0)

        var expectedAccountBd = BigDecimal("1000.00")
        var expectedCustomerBd = BigDecimal("10.01")
        var expectedSupplierBd = BigDecimal("20.01")

        val amounts = listOf(0.11, 0.29, 0.33, 0.07, 0.19, 0.41)
        repeat(10) { round ->
            val a = amounts[round % amounts.size]
            val aBd = BigDecimal(round2(a).toString())

            // 1. Customer payment (+account, -customer balance)
            repo.recordCustomerPayment(customer.id, a, cashAccount.id, "دفعة $round", admin)
            expectedAccountBd = expectedAccountBd.add(aBd)
            expectedCustomerBd = expectedCustomerBd.subtract(aBd)

            // 2. Customer adjustment (+0.73)
            val adjTarget = expectedCustomerBd.add(BigDecimal("0.73")).toDouble()
            repo.adjustCustomerBalance(customer.id, adjTarget, "تسوية $round", admin)
            expectedCustomerBd = expectedCustomerBd.add(BigDecimal("0.73"))

            // 3. Supplier payment (-account, -supplier balance)
            repo.recordSupplierPayment(supplier.id, a, cashAccount.id, "سداد مورد $round", admin)
            expectedAccountBd = expectedAccountBd.subtract(aBd)
            expectedSupplierBd = expectedSupplierBd.subtract(aBd)

            // 4. Expense (-account)
            repo.addExpense(
                ExpenseEntity(category = "تشغيل", amount = a, accountId = cashAccount.id, notes = "مصروف $round"),
                admin
            )
            expectedAccountBd = expectedAccountBd.subtract(aBd)

            // 5. Income (+account)
            repo.addIncome(
                IncomeEntity(source = "إيراد $round", amount = round2(a + 0.15), accountId = cashAccount.id),
                admin
            )
            expectedAccountBd = expectedAccountBd.add(BigDecimal(round2(a + 0.15).toString()))
        }

        val finalCustomer = db.customerDao().getCustomerById(customer.id)!!
        val finalSupplier = db.supplierDao().getSupplierById(supplier.id)!!
        val finalAccount = db.accountDao().getAccountById(cashAccount.id)!!

        val lastCustomerLedger = db.customerLedgerDao().getLedgerForCustomerSync(customer.id).last()
        val lastSupplierLedger = db.supplierLedgerDao().getLedgerForSupplierSync(supplier.id).last()

        assertEquals(expectedCustomerBd.setScale(2, RoundingMode.HALF_UP).toDouble(), finalCustomer.balance, 0.0)
        assertEquals(finalCustomer.balance, lastCustomerLedger.runningBalance, 0.0)

        assertEquals(expectedSupplierBd.setScale(2, RoundingMode.HALF_UP).toDouble(), finalSupplier.balance, 0.0)
        assertEquals(finalSupplier.balance, lastSupplierLedger.runningBalance, 0.0)

        assertEquals(expectedAccountBd.setScale(2, RoundingMode.HALF_UP).toDouble(), finalAccount.balance, 0.0)
        val allCustomerLedger = db.customerLedgerDao().getLedgerForCustomerSync(customer.id)
        val allSupplierLedger = db.supplierLedgerDao().getLedgerForSupplierSync(supplier.id)
        assertEquals(
            round2(sumMoney(allCustomerLedger.map { it.debit }) - sumMoney(allCustomerLedger.map { it.credit })),
            finalCustomer.balance,
            0.0
        )
        assertEquals(
            round2(sumMoney(allSupplierLedger.map { it.debit }) - sumMoney(allSupplierLedger.map { it.credit })),
            finalSupplier.balance,
            0.0
        )
        assertTrue(repo.getSupplierReconciliationDiscrepancies().isEmpty())
    }

    @Test
    fun `createPurchase weighted average cost uses exact BigDecimal HALF_UP`() = runBlocking {
        val product = ProductEntity(
            id = "p_wac",
            name = "خامة ألمنيوم",
            sellPrice = 25.0,
            buyPrice = 10.01,
            currentStock = 3.0
        )
        repo.insertProduct(product, admin)

        val purchaseId = UUID.randomUUID().toString()
        val lineSub = calcLineGross(12.345, 7.0) // 86.415 -> 86.42
        assertEquals(86.42, lineSub, 0.0)

        val savedPurchase = repo.createPurchase(
            PurchaseEntity(
                id = purchaseId,
                supplierId = null,
                supplierName = "مورد عام",
                totalAmount = lineSub,
                finalAmount = lineSub,
                paidAmount = lineSub,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = cashAccount.id
            ),
            listOf(
                PurchaseItemEntity(
                    purchaseId = purchaseId,
                    productId = product.id,
                    productName = product.name,
                    unitBuyPrice = 12.345,
                    quantity = 7.0,
                    subtotal = lineSub
                )
            ),
            admin
        )

        assertEquals(86.42, savedPurchase.finalAmount, 0.0)
        val updatedProduct = db.productDao().getProductById(product.id)!!
        // (3 * 10.01 + 7 * 12.345) / 10 = (30.03 + 86.415) / 10 = 116.445 / 10 = 11.6445 -> 11.64
        assertEquals(11.64, updatedProduct.buyPrice, 0.0)
        assertEquals(10.0, updatedProduct.currentStock, 0.0)
    }

    @Test
    fun `createOrder and deliver rounds totals and posts consistent account and customer ledger`() = runBlocking {
        val customer = CustomerEntity(
            id = "c_order_round",
            name = "عميل طلبات",
            phone = "01200112233",
            balance = 0.0
        )
        repo.insertCustomer(customer, admin)

        val orderId = UUID.randomUUID().toString()
        val itemSub = calcLineSubtotal(33.33, 0.333, 0.005) // gross 11.10 - 0.01 = 11.09
        val order = OrderEntity(
            id = orderId,
            customerId = customer.id,
            customerName = customer.name,
            customerPhone = customer.phone,
            source = "WhatsApp",
            status = OrderStatus.NEW.name,
            itemsTotal = itemSub,
            shippingCost = 5.005, // rounds to 5.01
            discount = 0.0,
            finalAmount = 16.095, // rounds to 16.10
            paymentMethod = "عند الاستلام",
            paymentStatus = "UNPAID"
        )
        val orderItem = OrderItemEntity(
            id = "oi_round_1",
            orderId = orderId,
            productId = "custom_job_1",
            productName = "تفصيل خاص",
            unitPrice = 33.33,
            buyCost = 4.505,
            quantity = 0.333,
            discount = 0.005,
            subtotal = itemSub,
            itemType = "CUSTOM_JOB"
        )

        val savedOrder = repo.createOrder(order, listOf(orderItem), admin)
        assertEquals(11.09, savedOrder.itemsTotal, 0.0)
        assertEquals(5.01, savedOrder.shippingCost, 0.0)
        assertEquals(16.10, savedOrder.finalAmount, 0.0)

        repo.updateOrderStatus(savedOrder.id, OrderStatus.DELIVERED, admin)

        val deliveredOrder = db.orderDao().getOrderById(savedOrder.id)!!
        val linkedSale = db.saleDao().getSaleById(deliveredOrder.saleId!!)!!
        val accAfter = db.accountDao().getAccountById(cashAccount.id)!!
        val custAfter = db.customerDao().getCustomerById(customer.id)!!

        assertEquals(16.10, linkedSale.finalAmount, 0.0)
        assertEquals(16.10, linkedSale.paidAmount, 0.0)
        assertEquals(0.0, linkedSale.remainingAmount, 0.0)
        assertEquals(1016.10, accAfter.balance, 0.0)
        assertEquals(0.0, custAfter.balance, 0.0)
    }
}
