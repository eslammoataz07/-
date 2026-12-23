package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.ConnectToStoreResult
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.IntegrityChecker
import com.example.util.ProfitCalculator
import com.example.util.ProjectCashCalculator
import com.example.util.SalePaymentLine
import com.example.util.SplitPaymentCalculator
import com.example.util.round2
import com.example.util.sumMoney
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ModelBasedInvariantTest {

    private data class ExpectedFinancialModel(
        var grossSales: Double = 0.0,
        var returnsTotal: Double = 0.0,
        var expensesTotal: Double = 0.0,
        var incomesTotal: Double = 0.0,
        var totalCostSold: Double = 0.0,
        var totalCostReturned: Double = 0.0,
        var damagedWriteOffLoss: Double = 0.0
    )

    private class SyncNode(
        val id: String,
        var index: Int,
        var registeredAt: Long,
        val db: AppDatabase,
        val repo: StoreRepository,
        val engine: SyncEngine
    )

    private suspend fun verifyAllInvariants(
        seed: Long,
        step: Int,
        db: AppDatabase,
        repo: StoreRepository,
        model: ExpectedFinancialModel,
        allowNegativeStock: Boolean = false
    ) {
        val ctx = "seed=$seed step=$step"

        // 1. Account balances == sum of financial transactions per account & ProjectCashCalculator
        val accounts = db.accountDao().getAllAccountsList()
        val allTxs = db.accountDao().getAllTransactions().first()
        val txsByAcc = allTxs.groupBy { it.accountId }
        for (acc in accounts) {
            val expectedAcc = round2(txsByAcc[acc.id].orEmpty().sumOf { tx ->
                when (tx.type) {
                    TransactionType.SALE_PAYMENT.name,
                    TransactionType.CUSTOMER_PAYMENT.name,
                    TransactionType.INCOME.name,
                    TransactionType.TRANSFER_IN.name,
                    TransactionType.INITIAL_BALANCE.name,
                    TransactionType.PERSONAL_DEPOSIT.name,
                    TransactionType.ADJUSTMENT.name,
                    TransactionType.PURCHASE_RETURN_COLLECT.name -> tx.amount
                    else -> -tx.amount
                }
            })
            assertEquals("$ctx: Account '${acc.name}' balance mismatch", expectedAcc, acc.balance, 0.01)
        }
        val cumMap = db.accountDao().getCumulativeTotalsByTypeUntilSync(Long.MAX_VALUE)
            .associate { it.type to it.total }
        val cashCalc = ProjectCashCalculator.calculateCumulative(cumMap)
        val actualAccountsSum = sumMoney(accounts.map { it.balance })
        assertEquals("$ctx: ProjectCashCalculator sum mismatch", actualAccountsSum, cashCalc.expectedProjectCash, 0.01)

        // 2. Customer balances == customer_ledger (debit - credit) sum
        val customers = db.customerDao().getAllCustomersList()
        for (cust in customers) {
            val ledger = db.customerLedgerDao().getLedgerForCustomerSync(cust.id)
            val expectedBal = round2(ledger.sumOf { entry -> entry.debit - entry.credit })
            assertEquals("$ctx: Customer '${cust.name}' balance mismatch", expectedBal, cust.balance, 0.01)
        }

        // 3. Supplier balances == supplier_ledger (debit - credit) sum
        val suppliers = db.supplierDao().getAllSuppliersList()
        for (supp in suppliers) {
            val ledger = db.supplierLedgerDao().getLedgerForSupplierSync(supp.id)
            val expectedBal = round2(ledger.sumOf { entry -> entry.debit - entry.credit })
            assertEquals("$ctx: Supplier '${supp.name}' balance mismatch", expectedBal, supp.balance, 0.01)
        }

        // 4. Stock products == stock_movements sum AND non-negative when !allowNegativeStock
        val products = db.productDao().getAllProductsList()
        val movementsByProduct = db.stockMovementDao().getAllMovements().first().groupBy { it.productId }
        for (prod in products) {
            if (prod.itemType == ItemType.SERVICE.name) continue
            val expectedStock = round2(movementsByProduct[prod.id].orEmpty().sumOf { it.quantityChange })
            assertEquals("$ctx: Product '${prod.name}' stock mismatch", expectedStock, prod.currentStock, 0.01)
            if (!allowNegativeStock) {
                assertTrue("$ctx: Negative stock on '${prod.name}': ${prod.currentStock}", prod.currentStock >= -0.0001)
            }
        }

        // 4b. Damaged stock balances are never negative
        val damagedBalances = db.damagedStockDao().getDamagedBalancesSync()
        for (dbal in damagedBalances) {
            assertTrue("$ctx: Negative damaged stock balance on '${dbal.productId}': ${dbal.rawBalance}", dbal.rawBalance >= -0.0001)
        }

        // 5. Invoice math invariant on all non-voided sales (accounting for shipping when converted from online order)
        val allSales = db.saleDao().getAllSales().first()
        for (sale in allSales) {
            if (sale.status != SaleStatus.VOIDED.name) {
                val linkedOrder = repo.getOrderBySaleId(sale.id)
                val shipping = linkedOrder?.shippingCost ?: 0.0
                val expectedFinal = round2(sale.totalAmount - sale.discountAmount + sale.taxAmount + shipping)
                assertEquals("$ctx: Sale ${sale.id} finalAmount equation mismatch", expectedFinal, sale.finalAmount, 0.01)
            }
        }

        // 6. IntegrityChecker reports ZERO discrepancies
        val discrepancies = IntegrityChecker(db).checkAll()
        assertTrue(
            "$ctx: IntegrityChecker discrepancies:\n${IntegrityChecker.formatReportAr(discrepancies)}",
            discrepancies.isEmpty()
        )

        // 7. Report SQL Totals match ground-truth model AND active sales rows
        val writeOffAgg = db.damagedStockDao().getWriteOffSummaryBetweenSync(0L, Long.MAX_VALUE)
        val report = ProfitCalculator.fromSqlAggregates(
            salesAgg = db.saleDao().getSalesPeriodAggregateSync(0L, Long.MAX_VALUE),
            cogsAgg = db.saleDao().getSaleItemsCogsAggregateSync(0L, Long.MAX_VALUE),
            returnsSummary = db.returnDao().getReturnsPeriodSummarySync(0L, Long.MAX_VALUE),
            returnItemsAgg = db.returnDao().getReturnItemsPeriodAggregateSync(0L, Long.MAX_VALUE),
            expensesSummary = db.expenseDao().getExpensesPeriodSummarySync(0L, Long.MAX_VALUE),
            incomesSummary = db.incomeDao().getIncomesPeriodSummarySync(0L, Long.MAX_VALUE),
            damagedWriteOffLoss = writeOffAgg.totalLoss,
            damagedWriteOffCount = writeOffAgg.entryCount
        )
        val expectedNetSales = round2(model.grossSales - model.returnsTotal)
        val expectedGrossProfit = round2(expectedNetSales - round2(model.totalCostSold - model.totalCostReturned))
        val expectedNetProfit = round2(expectedGrossProfit + model.incomesTotal - model.expensesTotal - model.damagedWriteOffLoss)
        assertEquals("$ctx: Report SQL grossSales mismatch", round2(model.grossSales), report.grossSales, 0.02)
        assertEquals("$ctx: Report SQL returnsTotal mismatch", round2(model.returnsTotal), report.returnsTotal, 0.02)
        assertEquals("$ctx: Report SQL netSales mismatch", expectedNetSales, report.netSales, 0.02)
        assertEquals("$ctx: Report SQL expensesTotal mismatch", round2(model.expensesTotal), report.expensesTotal, 0.02)
        assertEquals("$ctx: Report SQL otherIncomeTotal mismatch", round2(model.incomesTotal), report.otherIncomeTotal, 0.02)
        assertEquals("$ctx: Report SQL damagedWriteOffLoss mismatch", round2(model.damagedWriteOffLoss), report.damagedWriteOffLoss, 0.02)
        assertEquals("$ctx: Report SQL netProfit mismatch", expectedNetProfit, report.netProfit, 0.03)

        // Payment breakdown SQL sum equals total active sales paid+credit
        val breakdownSum = sumMoney(repo.getSalesPaymentMethodBreakdown(0L, Long.MAX_VALUE).map { it.totalAmount })
        val activeSalesSum = sumMoney(allSales.filter { it.status != SaleStatus.VOIDED.name }.map { it.finalAmount })
        assertEquals("$ctx: Payment method breakdown sum mismatch", activeSalesSum, breakdownSum, 0.02)
    }

    @Test
    fun randomizedModelBasedSequences_1600StepsAcrossSeeds_preserveEveryFinancialStockAndReportInvariant() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val seeds = listOf(101L, 2026L, 77777L, 987654L)

        for (seed in seeds) {
            val rng = Random(seed)
            val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
                .build()
            try {
                val repo = StoreRepository(db)
                val admin = UserEntity(
                    id = "admin_mb",
                    username = "admin",
                    fullName = "مدير الاختبار",
                    role = UserRole.ADMIN.name,
                    permissions = Permissions.getAllPermissions().joinToString(","),
                    isActive = true
                )
                db.userDao().insertUser(admin)
                db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, allowNegativeStock = false, showTax = true, defaultTaxPercent = 14.0))

                val accCash = AccountEntity(id = "acc_cash", name = "الخزينة", balance = 0.0, isDefault = true)
                val accBank = AccountEntity(id = "acc_bank", name = "البنك", balance = 0.0)
                repo.insertAccount(accCash.copy(balance = 50000.0), admin)
                repo.insertAccount(accBank.copy(balance = 30000.0), admin)

                val p1 = ProductEntity(id = "p_1", name = "منتج أ", itemType = ItemType.PRODUCT.name, buyPrice = 40.0, sellPrice = 70.0, currentStock = 0.0)
                val p2 = ProductEntity(id = "p_2", name = "منتج ب", itemType = ItemType.PRODUCT.name, buyPrice = 100.0, sellPrice = 160.0, currentStock = 0.0)
                val mat = ProductEntity(id = "m_1", name = "خامة ج", itemType = ItemType.MATERIAL.name, buyPrice = 20.0, sellPrice = 0.0, currentStock = 0.0)
                db.productDao().insertProducts(listOf(p1, p2, mat))
                repo.adjustProductStock(p1.id, 150.0, "افتتاحي", StockMovementType.ADJUSTMENT_INCREASE, admin)
                repo.adjustProductStock(p2.id, 100.0, "افتتاحي", StockMovementType.ADJUSTMENT_INCREASE, admin)
                repo.adjustProductStock(mat.id, 120.0, "افتتاحي", StockMovementType.ADJUSTMENT_INCREASE, admin)

                val custIds = listOf("c_1", "c_2")
                db.customerDao().insertCustomer(CustomerEntity(id = "c_1", name = "عميل أول", phone = "01011111111"))
                db.customerDao().insertCustomer(CustomerEntity(id = "c_2", name = "عميل ثانٍ", phone = "01022222222"))

                val suppIds = listOf("s_1", "s_2")
                db.supplierDao().insertSupplier(SupplierEntity(id = "s_1", name = "مورد أول", phone = "01111111111"))
                db.supplierDao().insertSupplier(SupplierEntity(id = "s_2", name = "مورد ثانٍ", phone = "01122222222"))

                val accIds = listOf(accCash.id, accBank.id)
                val stockIds = listOf(p1.id, p2.id)
                val activeSales = mutableListOf<String>()
                val voidableReceipts = mutableListOf<String>()
                val activePurchases = mutableListOf<String>()
                val activePurchaseReturns = mutableListOf<String>()
                val openOrders = mutableListOf<String>()
                val activeExpenses = mutableListOf<ExpenseEntity>()
                val activeIncomes = mutableListOf<IncomeEntity>()
                val model = ExpectedFinancialModel()

                val totalSteps = 400
                for (step in 1..totalSteps) {
                    when (rng.nextInt(19)) {
                        0, 1 -> {
                            // Cash, Discounted, or Credit Sale
                            val prod = db.productDao().getProductById(stockIds[rng.nextInt(stockIds.size)])!!
                            if (prod.currentStock >= 3.0) {
                                val qty = rng.nextInt(1, 3).toDouble()
                                val itemDisc = if (rng.nextBoolean()) round2(rng.nextDouble(0.0, 5.0)) else 0.0
                                val grossItem = round2(prod.sellPrice * qty)
                                val sub = round2((grossItem - itemDisc).coerceAtLeast(0.0))
                                val invDisc = if (rng.nextBoolean() && sub > 10.0) 5.0 else 0.0
                                val finalAmt = round2(sub - invDisc)
                                val isCredit = rng.nextInt(3) == 0
                                val cust = db.customerDao().getCustomerById(custIds[rng.nextInt(custIds.size)])!!
                                val paid = when {
                                    isCredit -> round2(rng.nextDouble(0.0, finalAmt * 0.5))
                                    else -> finalAmt
                                }
                                val saleId = UUID.randomUUID().toString()
                                val accId = accIds[rng.nextInt(accIds.size)]
                                val sale = repo.createSale(
                                    sale = SaleEntity(
                                        id = saleId,
                                        customerId = cust.id,
                                        customerName = cust.name,
                                        totalAmount = grossItem,
                                        discountAmount = round2(itemDisc + invDisc),
                                        taxAmount = 0.0,
                                        finalAmount = finalAmt,
                                        paidAmount = paid,
                                        remainingAmount = round2(finalAmt - paid),
                                        paymentMethod = if (paid < finalAmt) "آجل (مديونية)" else "نقدي",
                                        accountId = accId
                                    ),
                                    items = listOf(
                                        SaleItemEntity(
                                            id = "si_${UUID.randomUUID()}",
                                            saleId = saleId,
                                            productId = prod.id,
                                            productName = prod.name,
                                            itemType = ItemType.PRODUCT.name,
                                            quantity = qty,
                                            unitPrice = prod.sellPrice,
                                            discount = itemDisc,
                                            buyCost = prod.buyPrice,
                                            subtotal = sub
                                        )
                                    ),
                                    currentUser = admin
                                )
                                activeSales.add(sale.id)
                                model.grossSales = round2(model.grossSales + sale.finalAmount)
                                model.totalCostSold = round2(model.totalCostSold + round2(prod.buyPrice * qty))
                            }
                        }
                        2 -> {
                            // Split-Payment Sale across Cash + Bank (+ optional Credit)
                            val prod = db.productDao().getProductById(stockIds[rng.nextInt(stockIds.size)])!!
                            if (prod.currentStock >= 3.0) {
                                val qty = 2.0
                                val sub = round2(prod.sellPrice * qty)
                                val cPart = round2(sub * 0.4)
                                val bPart = round2(sub * 0.4)
                                val crPart = round2(sub - cPart - bPart)
                                val cust = db.customerDao().getCustomerById(custIds[rng.nextInt(custIds.size)])!!
                                val saleId = UUID.randomUUID().toString()
                                val sale = repo.createSale(
                                    sale = SaleEntity(
                                        id = saleId,
                                        customerId = cust.id,
                                        customerName = cust.name,
                                        totalAmount = sub,
                                        finalAmount = sub,
                                        paidAmount = round2(cPart + bPart),
                                        remainingAmount = crPart,
                                        paymentMethod = "مختلط",
                                        accountId = accCash.id
                                    ),
                                    items = listOf(
                                        SaleItemEntity(
                                            id = "si_${UUID.randomUUID()}",
                                            saleId = saleId,
                                            productId = prod.id,
                                            productName = prod.name,
                                            itemType = ItemType.PRODUCT.name,
                                            quantity = qty,
                                            unitPrice = prod.sellPrice,
                                            buyCost = prod.buyPrice,
                                            subtotal = sub
                                        )
                                    ),
                                    currentUser = admin,
                                    paymentLines = listOf(
                                        SalePaymentLine("نقدي", accCash.id, cPart),
                                        SalePaymentLine("فيزا / بطاقة", accBank.id, bPart),
                                        SalePaymentLine(SplitPaymentCalculator.CREDIT_METHOD_LABEL, null, crPart)
                                    )
                                )
                                activeSales.add(sale.id)
                                model.grossSales = round2(model.grossSales + sale.finalAmount)
                                model.totalCostSold = round2(model.totalCostSold + round2(prod.buyPrice * qty))
                            }
                        }
                        3 -> {
                            // Partial Sale Return on an active sale with no prior returns
                            if (activeSales.isNotEmpty()) {
                                val targetId = activeSales.first()
                                val existingReturns = repo.getReturnsForSale(targetId)
                                val saleObj = db.saleDao().getSaleById(targetId)
                                val saleItems = db.saleDao().getItemsForSaleSync(targetId)
                                val firstItem = saleItems.firstOrNull()
                                if (existingReturns.isEmpty() && saleObj != null && saleObj.status != SaleStatus.VOIDED.name && firstItem != null && firstItem.quantity >= 1.0) {
                                    val retQty = 1.0
                                    val grossReturned = round2((firstItem.subtotal / firstItem.quantity) * retQty)
                                    val invDiscRatio = if (saleObj.totalAmount > 0.0) grossReturned / saleObj.totalAmount else 0.0
                                    val retTotal = round2(grossReturned - round2(saleObj.discountAmount * invDiscRatio))
                                    if (retTotal > 0.0) {
                                        repo.createSaleReturn(
                                            saleId = targetId,
                                            itemsToReturn = listOf(
                                                ReturnItemEntity(
                                                    returnId = "",
                                                    productId = firstItem.productId,
                                                    productName = firstItem.productName,
                                                    quantity = retQty,
                                                    unitPrice = round2(retTotal / retQty),
                                                    unitCost = firstItem.buyCost,
                                                    subtotal = retTotal,
                                                    saleItemId = firstItem.id
                                                )
                                            ),
                                            reason = "مرتجع عشوائي",
                                            refundAccountId = accCash.id,
                                            currentUser = admin,
                                            refundMode = "AUTO",
                                            autoDistributeRefund = true
                                        )
                                        val retRow = repo.getReturnsForSale(targetId).first()
                                        model.returnsTotal = round2(model.returnsTotal + retRow.totalAmount)
                                        model.totalCostReturned = round2(model.totalCostReturned + round2(firstItem.buyCost * retQty))
                                    }
                                }
                            }
                        }
                        4 -> {
                            // Void an active sale with no prior returns
                            if (activeSales.isNotEmpty()) {
                                val idx = rng.nextInt(activeSales.size)
                                val saleId = activeSales[idx]
                                if (repo.getReturnsForSale(saleId).isEmpty()) {
                                    val saleObj = db.saleDao().getSaleById(saleId)
                                    val items = db.saleDao().getItemsForSaleSync(saleId)
                                    if (saleObj != null && saleObj.status != SaleStatus.VOIDED.name) {
                                        repo.voidSale(saleId, "إلغاء فاتورة $step", admin)
                                        activeSales.removeAt(idx)
                                        model.grossSales = round2(model.grossSales - saleObj.finalAmount)
                                        model.totalCostSold = round2(model.totalCostSold - sumMoney(items.map { round2(it.buyCost * it.quantity) }))
                                    }
                                }
                            }
                        }
                        5 -> {
                            // Collect Customer Payment Receipt -> and occasionally void an earlier receipt
                            if (voidableReceipts.isNotEmpty() && rng.nextInt(4) == 0) {
                                val rcptNo = voidableReceipts.removeAt(0)
                                repo.voidCustomerPayment(rcptNo, "إلغاء تحصيل", admin)
                            } else {
                                val cId = custIds[rng.nextInt(custIds.size)]
                                val rcpt = repo.recordCustomerPaymentWithReceipt(
                                    customerId = cId,
                                    amount = round2(rng.nextDouble(10.0, 120.0)),
                                    accountId = accIds[rng.nextInt(accIds.size)],
                                    notes = "تحصيل $step",
                                    currentUser = admin,
                                    paymentMethod = "نقدي"
                                )
                                voidableReceipts.add(rcpt.receiptNumber)
                            }
                        }
                        6 -> {
                            // Create Purchase
                            val sId = suppIds[rng.nextInt(suppIds.size)]
                            val sName = db.supplierDao().getSupplierById(sId)!!.name
                            val prod = db.productDao().getProductById(stockIds[rng.nextInt(stockIds.size)])!!
                            val qty = rng.nextInt(2, 6).toDouble()
                            val buyPrice = round2(prod.buyPrice + rng.nextDouble(-2.0, 5.0)).coerceAtLeast(10.0)
                            val total = round2(buyPrice * qty)
                            val paid = round2(total * listOf(0.0, 0.5, 1.0)[rng.nextInt(3)])
                            val savedP = repo.createPurchase(
                                purchase = PurchaseEntity(
                                    supplierId = sId,
                                    supplierName = sName,
                                    totalAmount = total,
                                    finalAmount = total,
                                    paidAmount = paid,
                                    remainingAmount = round2(total - paid),
                                    paymentMethod = if (paid < total) "آجل" else "نقدي",
                                    accountId = accIds[rng.nextInt(accIds.size)]
                                ),
                                items = listOf(PurchaseItemEntity(purchaseId = "", productId = prod.id, productName = prod.name, unitBuyPrice = buyPrice, quantity = qty, subtotal = total)),
                                currentUser = admin
                            )
                            activePurchases.add(savedP.id)
                        }
                        7 -> {
                            // Void Purchase if stock allows
                            if (activePurchases.isNotEmpty()) {
                                val pId = activePurchases.first()
                                val items: List<PurchaseItemEntity> = db.purchaseDao().getItemsForPurchaseSync(pId)
                                val canVoid = repo.getActivePurchaseReturnsForInvoice(pId).isEmpty() && items.all { item ->
                                    val dbProd = db.productDao().getProductById(item.productId)
                                    dbProd != null && dbProd.currentStock >= item.quantity
                                }
                                if (canVoid) {
                                    activePurchases.removeAt(0)
                                    repo.voidPurchase(pId, "إلغاء شراء", admin)
                                }
                            }
                        }
                        8 -> {
                            // Supplier Payment
                            val sId = suppIds[rng.nextInt(suppIds.size)]
                            val accId = accIds[rng.nextInt(accIds.size)]
                            repo.recordSupplierPayment(sId, round2(rng.nextDouble(10.0, 90.0)), accId, "سداد مورد $step", admin)
                        }
                        9 -> {
                            // Transfer between accounts
                            val from = accIds[0]
                            val to = accIds[1]
                            if (rng.nextBoolean()) {
                                repo.transferBetweenAccounts(from, to, round2(rng.nextDouble(20.0, 150.0)), "تحويل", admin)
                            } else {
                                repo.transferBetweenAccounts(to, from, round2(rng.nextDouble(20.0, 150.0)), "تحويل", admin)
                            }
                        }
                        10 -> {
                            // Expense Add or Safe Delete
                            if (activeExpenses.isNotEmpty() && rng.nextInt(3) == 0) {
                                val exp = activeExpenses.removeAt(0)
                                repo.deleteExpenseSafe(exp, admin)
                                model.expensesTotal = round2(model.expensesTotal - exp.amount)
                            } else {
                                val exp = ExpenseEntity(
                                    category = "تشغيل",
                                    amount = round2(rng.nextDouble(10.0, 75.0)),
                                    accountId = accIds[rng.nextInt(accIds.size)],
                                    notes = "مصروف $step"
                                )
                                repo.addExpense(exp, admin)
                                activeExpenses.add(exp)
                                model.expensesTotal = round2(model.expensesTotal + exp.amount)
                            }
                        }
                        11 -> {
                            // Income Add or Safe Delete
                            if (activeIncomes.isNotEmpty() && rng.nextInt(3) == 0) {
                                val inc = activeIncomes.removeAt(0)
                                repo.deleteIncomeSafe(inc, admin)
                                model.incomesTotal = round2(model.incomesTotal - inc.amount)
                            } else {
                                val inc = IncomeEntity(
                                    source = "إيراد",
                                    amount = round2(rng.nextDouble(15.0, 80.0)),
                                    accountId = accIds[rng.nextInt(accIds.size)],
                                    notes = "إيراد $step"
                                )
                                repo.addIncome(inc, admin)
                                activeIncomes.add(inc)
                                model.incomesTotal = round2(model.incomesTotal + inc.amount)
                            }
                        }
                        12 -> {
                            // Personal Deposit / Withdrawal
                            val accId = accIds[rng.nextInt(accIds.size)]
                            val amt = round2(rng.nextDouble(10.0, 60.0))
                            if (rng.nextBoolean()) repo.recordPersonalDeposit(amt, accId, "إيداع", currentUser = admin)
                            else repo.recordPersonalWithdrawal(amt, accId, "سحب", currentUser = admin)
                        }
                        15 -> {
                            // Partial Purchase Return across all modes
                            if (activePurchases.isNotEmpty()) {
                                val pId = activePurchases[rng.nextInt(activePurchases.size)]
                                val pObj = db.purchaseDao().getPurchaseById(pId)
                                val pItems = db.purchaseDao().getItemsForPurchaseSync(pId)
                                val firstItem = pItems.firstOrNull()
                                if (pObj != null && pObj.status != "VOIDED" && firstItem != null) {
                                    val alreadyRet = db.returnDao().getTotalReturnedQtyForPurchaseItem(firstItem.id)
                                    val prod = db.productDao().getProductById(firstItem.productId)
                                    val availReturn = minOf(firstItem.quantity - alreadyRet, prod?.currentStock ?: 0.0)
                                    if (availReturn >= 1.0 && prod != null && prod.isActive) {
                                        val modes = listOf("AUTO", "DEBT_OFFSET", "CASH", "SUPPLIER_CREDIT")
                                        val mode = modes[rng.nextInt(modes.size)]
                                        val ret = repo.createPurchaseReturn(
                                            purchaseId = pId,
                                            itemsToReturn = listOf(
                                                ReturnItemEntity(
                                                    productId = firstItem.productId,
                                                    productName = firstItem.productName,
                                                    quantity = 1.0,
                                                    unitPrice = firstItem.unitBuyPrice,
                                                    saleItemId = firstItem.id
                                                )
                                            ),
                                            reason = "مرتجع مشتريات عشوائي $step",
                                            refundAccountId = accIds[rng.nextInt(accIds.size)],
                                            currentUser = admin,
                                            refundMode = mode
                                        )
                                        activePurchaseReturns.add(ret.id)
                                    }
                                }
                            }
                        }
                        16 -> {
                            // Void a Purchase Return
                            if (activePurchaseReturns.isNotEmpty()) {
                                val retId = activePurchaseReturns.removeAt(0)
                                repo.voidPurchaseReturn(retId, "إلغاء مرتجع مشتريات $step", admin)
                            }
                        }
                        17 -> {
                            // Damaged Stock: mark damaged if available stock allows
                            val prod = db.productDao().getProductById(stockIds[rng.nextInt(stockIds.size)])!!
                            val avail = prod.currentStock - db.orderDao().getReservedStockForProductSync(prod.id)
                            if (avail >= 2.0) {
                                val qty = rng.nextInt(1, 3).toDouble()
                                repo.markStockDamaged(
                                    productId = prod.id,
                                    quantity = qty,
                                    reason = DamagedStockReason.BROKEN.name,
                                    notes = "تالف عشوائي $step",
                                    currentUser = admin
                                )
                            }
                        }
                        18 -> {
                            // Damaged Stock: restore or write-off if damaged balance exists
                            val open = repo.getDamagedBalancesSync().filter { it.rawBalance >= 1.0 }
                            if (open.isNotEmpty()) {
                                val target = open[rng.nextInt(open.size)]
                                if (rng.nextBoolean()) {
                                    repo.restoreDamagedStock(
                                        productId = target.productId,
                                        quantity = 1.0,
                                        notes = "استعادة عشوائية $step",
                                        currentUser = admin
                                    )
                                } else {
                                    val wo = repo.writeOffDamagedStock(
                                        productId = target.productId,
                                        quantity = 1.0,
                                        reason = DamagedStockReason.EXPIRED.name,
                                        notes = "إعدام عشوائي $step",
                                        currentUser = admin
                                    )
                                    model.damagedWriteOffLoss = round2(model.damagedWriteOffLoss + round2(wo.quantity * wo.unitCost))
                                }
                            }
                        }
                        13 -> {
                            // Stock adjustment or Inventory Count
                            val prod = db.productDao().getProductById(p2.id)!!
                            val newQty = round2((prod.currentStock + rng.nextDouble(0.0, 4.0)).coerceAtLeast(10.0))
                            if (rng.nextBoolean()) {
                                val type = if (newQty >= prod.currentStock) StockMovementType.ADJUSTMENT_INCREASE else StockMovementType.ADJUSTMENT_DECREASE
                                repo.adjustProductStock(prod.id, newQty, "تعديل مخزون", type, admin)
                            } else {
                                repo.approveInventoryCount(mapOf(prod.id to newQty), "جرد $step", "", admin)
                            }
                        }
                        else -> {
                            // Online Order lifecycle: Create -> Edit -> Deliver or Cancel
                            if (openOrders.isEmpty() || rng.nextBoolean()) {
                                val prod = db.productDao().getProductById(p1.id)!!
                                val avail = prod.currentStock - db.orderDao().getReservedStockForProductSync(p1.id)
                                if (avail >= 3.0) {
                                    val cust = db.customerDao().getCustomerById(custIds[rng.nextInt(custIds.size)])!!
                                    val ordId = UUID.randomUUID().toString()
                                    val price = prod.sellPrice
                                    val order = repo.createOrder(
                                        order = OrderEntity(
                                            id = ordId,
                                            customerId = cust.id,
                                            customerName = cust.name,
                                            customerPhone = cust.phone,
                                            itemsTotal = price,
                                            discount = 5.0,
                                            finalAmount = round2(price - 5.0),
                                            paymentMethod = listOf("عند الاستلام", "مدفوع مسبقاً", "آجل")[rng.nextInt(3)]
                                        ),
                                        items = listOf(
                                            OrderItemEntity(
                                                orderId = ordId,
                                                productId = prod.id,
                                                productName = prod.name,
                                                unitPrice = price,
                                                buyCost = prod.buyPrice,
                                                quantity = 1.0,
                                                subtotal = price
                                            )
                                        ),
                                        currentUser = admin
                                    )
                                    openOrders.add(order.id)
                                }
                            } else {
                                val oId = openOrders.removeAt(0)
                                val ord = db.orderDao().getOrderById(oId)
                                val items = db.orderDao().getItemsForOrderSync(oId)
                                if (ord != null && items.isNotEmpty()) {
                                    if (rng.nextBoolean()) {
                                        // Edit discount/shipping then deliver
                                        val edited = ord.copy(shippingCost = 10.0, finalAmount = round2(ord.itemsTotal - ord.discount + 10.0))
                                        repo.updateOrder(oId, edited, items, admin)
                                        repo.updateOrderStatus(oId, OrderStatus.DELIVERED, admin)
                                        val updatedOrder = db.orderDao().getOrderById(oId)
                                        val convertedSale = updatedOrder?.saleId?.let { sId ->
                                            db.saleDao().getSaleById(sId)
                                        }
                                        if (convertedSale != null) {
                                            activeSales.add(convertedSale.id)
                                            model.grossSales = round2(model.grossSales + convertedSale.finalAmount)
                                            val saleItems = db.saleDao().getItemsForSaleSync(convertedSale.id)
                                            model.totalCostSold = round2(model.totalCostSold + sumMoney(saleItems.map { round2(it.buyCost * it.quantity) }))
                                        }
                                    } else {
                                        repo.updateOrderStatus(oId, OrderStatus.CANCELLED, admin)
                                    }
                                }
                            }
                        }
                    }

                    if (step % 40 == 0) {
                        verifyAllInvariants(seed, step, db, repo, model)
                    }
                }
                verifyAllInvariants(seed, totalSteps, db, repo, model)
            } finally {
                db.close()
            }
        }
    }

    @Test
    fun twoDeviceOfflineOperationsThenMergeViaFakeCloud_convergeToIdenticalBalancesStockAndReportTotals() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val openDbs = mutableListOf<AppDatabase>()
        try {
            var nowMs = 1_700_000_000_000L
            val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
            fun makeNode(id: String, name: String): SyncNode {
                val nodeDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                    .allowMainThreadQueries()
                    .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
                    .build()
                openDbs.add(nodeDb)
                val prefsName = "ks_mb_${id}_${UUID.randomUUID()}"
                context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
                val ks = SyncKeyStore(context, prefsName)
                var idx = 0
                var regAt = 0L
                lateinit var node: SyncNode
                val repo = StoreRepository(nodeDb, deviceIndexProvider = { idx })
                val engine = SyncEngine(
                    db = nodeDb,
                    transport = transport,
                    keyStore = ks,
                    deviceIdProvider = { id },
                    deviceNameProvider = { name },
                    deviceIndexProvider = { idx },
                    onDeviceIndexAssigned = { assigned -> idx = assigned; node.index = assigned },
                    registeredAtProvider = { regAt },
                    onRegisteredAtAssigned = { reg -> regAt = reg; node.registeredAt = reg },
                    clock = { nowMs },
                    retryBaseDelayMs = 1L
                )
                runBlocking { nodeDb.syncDao().setDeviceId(id) }
                node = SyncNode(id, idx, regAt, nodeDb, repo, engine)
                return node
            }

            val devA = makeNode("dev_mb_A", "جهاز أ")
            val devB = makeNode("dev_mb_B", "جهاز ب")
            val token = "tok_mb_2dev"
            val pass = "MatgariInvariant#2026!"

            val admin = UserEntity(
                id = "admin_2dev",
                username = "admin",
                fullName = "مدير",
                role = UserRole.ADMIN.name,
                permissions = Permissions.getAllPermissions().joinToString(","),
                isActive = true
            )
            val accCash = AccountEntity(id = "acc_cash", name = "الخزينة", balance = 2000.0, isDefault = true)
            val accBank = AccountEntity(id = "acc_bank", name = "البنك", balance = 1000.0)
            val prod = ProductEntity(id = "p_shared", name = "صنف مشترك", itemType = ItemType.PRODUCT.name, buyPrice = 50.0, sellPrice = 100.0, currentStock = 40.0)
            val cust = CustomerEntity(id = "c_shared", name = "عميل مشترك", phone = "01055555555")
            val supp = SupplierEntity(id = "s_shared", name = "مورد مشترك", phone = "01155555555")

            devA.db.userDao().insertUser(admin)
            devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجري"))
            devA.db.accountDao().insertAccounts(listOf(accCash, accBank))
            devA.db.accountDao().insertTransactions(
                listOf(
                    FinancialTransactionEntity(id = "init_c", accountId = accCash.id, type = TransactionType.INITIAL_BALANCE.name, amount = 2000.0, notes = "افتتاحي"),
                    FinancialTransactionEntity(id = "init_b", accountId = accBank.id, type = TransactionType.INITIAL_BALANCE.name, amount = 1000.0, notes = "افتتاحي")
                )
            )
            devA.db.productDao().insertProduct(prod)
            devA.db.stockMovementDao().insertMovement(
                StockMovementEntity(id = "init_s", productId = prod.id, productName = prod.name, type = StockMovementType.ADJUSTMENT_INCREASE.name, quantityChange = 40.0, remainingStockAfter = 40.0, notes = "افتتاحي")
            )
            devA.db.customerDao().insertCustomer(cust)
            devA.db.supplierDao().insertSupplier(supp)

            devA.engine.createNewStore(token, "store_mb_2dev", "متجري", pass, admin).getOrThrow()
            nowMs += 1_000L
            assertTrue(devB.engine.connectToExistingStore(token, pass).getOrThrow() is ConnectToStoreResult.Connected)

            // Both devices go offline and execute independent operations simultaneously
            nowMs += 2_000L
            val saleA = SaleEntity(
                id = "sale_off_A",
                customerId = cust.id,
                customerName = cust.name,
                totalAmount = 300.0,
                finalAmount = 300.0,
                paidAmount = 200.0,
                remainingAmount = 100.0,
                paymentMethod = "نقدي",
                accountId = accCash.id
            )
            devA.repo.createSale(
                sale = saleA,
                items = listOf(SaleItemEntity(id = "si_off_A", saleId = saleA.id, productId = prod.id, productName = prod.name, itemType = ItemType.PRODUCT.name, quantity = 3.0, unitPrice = 100.0, buyCost = 50.0, subtotal = 300.0)),
                currentUser = admin
            )
            devA.repo.addExpense(ExpenseEntity(id = "exp_off_A", category = "شحن", amount = 50.0, accountId = accCash.id, notes = "أوفلاين A"), admin)

            nowMs += 1_500L
            val saleB = SaleEntity(
                id = "sale_off_B",
                customerId = cust.id,
                customerName = cust.name,
                totalAmount = 200.0,
                finalAmount = 200.0,
                paidAmount = 200.0,
                remainingAmount = 0.0,
                paymentMethod = "مختلط",
                accountId = accBank.id
            )
            devB.repo.createSale(
                sale = saleB,
                items = listOf(SaleItemEntity(id = "si_off_B", saleId = saleB.id, productId = prod.id, productName = prod.name, itemType = ItemType.PRODUCT.name, quantity = 2.0, unitPrice = 100.0, buyCost = 50.0, subtotal = 200.0)),
                currentUser = admin,
                paymentLines = listOf(
                    SalePaymentLine("نقدي", accCash.id, 80.0),
                    SalePaymentLine("فيزا / بطاقة", accBank.id, 120.0)
                )
            )
            devB.repo.addIncome(IncomeEntity(id = "inc_off_B", source = "خدمات", amount = 90.0, accountId = accBank.id, notes = "أوفلاين B"), admin)
            devB.repo.recordSupplierPayment(supp.id, 40.0, accCash.id, "دفعة مورد أوفلاين", admin)

            // Reconnect and sync multiple rounds until both converge
            nowMs += 2_000L
            devA.engine.syncNow(token).getOrThrow()
            nowMs += 1_000L
            devB.engine.syncNow(token).getOrThrow()
            nowMs += 1_000L
            devA.engine.syncNow(token).getOrThrow()

            // Verify zero discrepancies & identical derived values on BOTH devices
            assertTrue(IntegrityChecker(devA.db).checkAll().isEmpty())
            assertTrue(IntegrityChecker(devB.db).checkAll().isEmpty())

            // Expected cash = 2000 + 200 - 50 + 80 - 40 = 2190; bank = 1000 + 120 + 90 = 1210; stock = 40 - 3 - 2 = 35; cust = 100; supp = -40
            assertEquals(2190.0, devA.db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
            assertEquals(2190.0, devB.db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
            assertEquals(1210.0, devA.db.accountDao().getAccountById(accBank.id)!!.balance, 0.001)
            assertEquals(1210.0, devB.db.accountDao().getAccountById(accBank.id)!!.balance, 0.001)
            assertEquals(35.0, devA.db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
            assertEquals(35.0, devB.db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
            assertEquals(100.0, devA.db.customerDao().getCustomerById(cust.id)!!.balance, 0.001)
            assertEquals(100.0, devB.db.customerDao().getCustomerById(cust.id)!!.balance, 0.001)
            assertEquals(-40.0, devA.db.supplierDao().getSupplierById(supp.id)!!.balance, 0.001)
            assertEquals(-40.0, devB.db.supplierDao().getSupplierById(supp.id)!!.balance, 0.001)

            // Verify SQL Reports match identically on both devices
            val repA = ProfitCalculator.fromSqlAggregates(
                salesAgg = devA.db.saleDao().getSalesPeriodAggregateSync(0L, Long.MAX_VALUE),
                cogsAgg = devA.db.saleDao().getSaleItemsCogsAggregateSync(0L, Long.MAX_VALUE),
                returnsSummary = devA.db.returnDao().getReturnsPeriodSummarySync(0L, Long.MAX_VALUE),
                returnItemsAgg = devA.db.returnDao().getReturnItemsPeriodAggregateSync(0L, Long.MAX_VALUE),
                expensesSummary = devA.db.expenseDao().getExpensesPeriodSummarySync(0L, Long.MAX_VALUE),
                incomesSummary = devA.db.incomeDao().getIncomesPeriodSummarySync(0L, Long.MAX_VALUE)
            )
            val repB = ProfitCalculator.fromSqlAggregates(
                salesAgg = devB.db.saleDao().getSalesPeriodAggregateSync(0L, Long.MAX_VALUE),
                cogsAgg = devB.db.saleDao().getSaleItemsCogsAggregateSync(0L, Long.MAX_VALUE),
                returnsSummary = devB.db.returnDao().getReturnsPeriodSummarySync(0L, Long.MAX_VALUE),
                returnItemsAgg = devB.db.returnDao().getReturnItemsPeriodAggregateSync(0L, Long.MAX_VALUE),
                expensesSummary = devB.db.expenseDao().getExpensesPeriodSummarySync(0L, Long.MAX_VALUE),
                incomesSummary = devB.db.incomeDao().getIncomesPeriodSummarySync(0L, Long.MAX_VALUE)
            )
            assertEquals(500.0, repA.netSales, 0.01)
            assertEquals(repA.netSales, repB.netSales, 0.001)
            assertEquals(repA.netProfit, repB.netProfit, 0.001)
            assertEquals(290.0, repA.netProfit, 0.01) // 500 - 250(COGS) + 90(inc) - 50(exp) = 290
        } finally {
            openDbs.forEach { runCatching { it.close() } }
        }
    }
}
