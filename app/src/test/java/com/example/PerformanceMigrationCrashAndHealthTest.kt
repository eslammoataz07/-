package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.util.LocalCrashLogger
import com.example.util.ProfitCalculator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.TimeZone

/**
 * Comprehensive verification suite for:
 * 1. Performance & exact parity on 50,000 invoices (SQL aggregates & paging vs old in-memory loads)
 * 2. Database indices & Room MIGRATION_18_19 upgrade + EXPLAIN QUERY PLAN verification
 * 3. LocalCrashLogger (UncaughtExceptionHandler, ring buffer of 50, PII/financial redaction, export file)
 * 4. Sync Health Dashboard state & persistence (per-device sync, pending count, conflicts, consistency check)
 * 5. GitHub Actions CI workflow (push/PR triggers, test + build commands, zero secrets)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PerformanceMigrationCrashAndHealthTest {

    private lateinit var app: MatgariApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LocalCrashLogger.clearCrashes(app)
        app.getSharedPreferences(CloudSyncPrefs.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        LocalCrashLogger.uninstallForTesting()
        LocalCrashLogger.clearCrashes(app)
    }

    // =========================================================================
    // 1. Performance & Parity Benchmark on 50,000 Invoices
    // =========================================================================

    @Test
    fun benchmark50kInvoices_sqlAggregatesAndPagingMatchInMemoryExactly_andMeasureTimeAndMemory() = runBlocking {
        // Verify MainViewModel holds ZERO full-table growing transactional StateFlows in RAM
        val vmFields = MainViewModel::class.java.declaredFields.map { it.name }.toSet()
        val forbiddenTransactionalFlows = listOf(
            "allSaleItems",
            "allTransactions",
            "sales",
            "purchases",
            "returns",
            "allReturnItems",
            "expenses",
            "incomes",
            "stockMovements",
            "auditLogs",
            "orders",
            "shipments",
            "consumedMaterials"
        )
        forbiddenTransactionalFlows.forEach { forbidden ->
            assertFalse("MainViewModel must not hold full-table transactional flow '$forbidden' in RAM", forbidden in vmFields)
        }

        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = StoreRepository(db)

        try {
            val sqlDb = db.openHelper.writableDatabase
            val totalInvoices = 50_000
            val dayMs = 86_400_000L
            val baseTime = 1_704_067_200_000L // 2024-01-01 00:00:00 UTC
            val tzOffset = com.example.domain.model.DateRangeHelper.CAIRO_TZ.getOffset(baseTime).toLong()

            val seedStartMs = System.currentTimeMillis()
            sqlDb.beginTransaction()
            try {
                // 5 categories
                val catStmt = sqlDb.compileStatement(
                    "INSERT INTO categories (id, name, description, parentId, iconName, createdAt, updatedAt, deviceId) VALUES (?, ?, '', NULL, 'category', ?, ?, NULL)"
                )
                for (c in 0 until 5) {
                    catStmt.clearBindings()
                    catStmt.bindString(1, "cat_$c")
                    catStmt.bindString(2, "تصنيف $c")
                    catStmt.bindLong(3, baseTime)
                    catStmt.bindLong(4, baseTime)
                    catStmt.executeInsert()
                }
                catStmt.close()

                // 50 products (prod_0 has buyPrice = 0.0 to exercise hasMissingCost parity)
                val prodStmt = sqlDb.compileStatement(
                    "INSERT INTO products (id, name, sku, barcode, description, categoryId, brand, buyPrice, sellPrice, wholesalePrice, specialPrice, minAllowedPrice, minStock, maxStock, currentStock, unit, supplierId, isActive, hasExpiry, expiryDate, batchNumber, imageUri, itemType, recipeNotes, createdAt, updatedAt, deviceId) " +
                        "VALUES (?, ?, ?, ?, '', ?, '', ?, ?, 0.0, 0.0, 0.0, 5.0, 0.0, 1000.0, 'قطعة', NULL, 1, 0, NULL, '', NULL, 'PRODUCT', '', ?, ?, NULL)"
                )
                for (p in 0 until 50) {
                    prodStmt.clearBindings()
                    prodStmt.bindString(1, "prod_$p")
                    prodStmt.bindString(2, "صنف $p")
                    prodStmt.bindString(3, "SKU-$p")
                    prodStmt.bindString(4, "BAR-$p")
                    prodStmt.bindString(5, "cat_${p % 5}")
                    prodStmt.bindDouble(6, if (p == 0) 0.0 else 10.0 + (p % 15) * 2.5)
                    prodStmt.bindDouble(7, 25.0 + (p % 20) * 3.0)
                    prodStmt.bindLong(8, baseTime)
                    prodStmt.bindLong(9, baseTime)
                    prodStmt.executeInsert()
                }
                prodStmt.close()

                // 4 accounts
                val accStmt = sqlDb.compileStatement(
                    "INSERT INTO accounts (id, name, type, balance, accountNumber, notes, isDefault, createdAt, updatedAt, deviceId) VALUES (?, ?, ?, 10000.0, '', '', ?, ?, ?, NULL)"
                )
                for (a in 0 until 4) {
                    accStmt.clearBindings()
                    accStmt.bindString(1, "acc_$a")
                    accStmt.bindString(2, "حساب $a")
                    accStmt.bindString(3, if (a == 0) "CASH" else "BANK")
                    accStmt.bindLong(4, if (a == 0) 1L else 0L)
                    accStmt.bindLong(5, baseTime)
                    accStmt.bindLong(6, baseTime)
                    accStmt.executeInsert()
                }
                accStmt.close()

                // 50,000 sales + 200,000 sale_items (4 per sale) + 100,000 financial_transactions (2 per sale) across 60 days
                val saleStmt = sqlDb.compileStatement(
                    "INSERT INTO sales (id, invoiceNumber, customerId, customerName, totalAmount, discountAmount, taxAmount, finalAmount, paidAmount, remainingAmount, paidAtSale, creditAtSale, returnedAmount, refundedCash, debtOffsetAmount, creditIssued, paymentMethod, accountId, status, notes, userId, userName, createdAt) " +
                        "VALUES (?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0.0, 0.0, 0.0, 0.0, ?, ?, ?, '', 'u1', 'مدير', ?)"
                )
                val itemStmt = sqlDb.compileStatement(
                    "INSERT INTO sale_items (id, saleId, productId, productName, sku, unitPrice, buyCost, quantity, discount, subtotal, itemType, notes) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0.0, ?, 'PRODUCT', '')"
                )
                val txStmt = sqlDb.compileStatement(
                    "INSERT INTO financial_transactions (id, accountId, targetAccountId, type, amount, referenceId, referenceNumber, category, notes, userId, date, paymentMethod) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, '', '', 'u1', ?, '')"
                )

                val txTypes = arrayOf("SALE", "EXPENSE", "INCOME", "PERSONAL_WITHDRAWAL", "PERSONAL_DEPOSIT", "TRANSFER")
                val itemSuffixes = arrayOf("a", "b", "c", "d")
                for (i in 0 until totalInvoices) {
                    val dayIndex = i % 60
                    val ts = baseTime + dayIndex * dayMs + (i % 86_000) * 1000L
                    val isVoided = (i % 50 == 0) // 1,000 voided, 49,000 completed
                    val isCredit = (i % 5 == 0)
                    val pIndices = intArrayOf(i % 50, (i + 7) % 50, (i + 13) % 50, (i + 29) % 50)
                    val qtys = doubleArrayOf(1.0 + (i % 3), 1.0 + (i % 2), 1.0, 1.0 + ((i + 1) % 2))
                    var totalAmount = 0.0
                    for (k in 0 until 4) {
                        val pk = pIndices[k]
                        val priceK = 25.0 + (pk % 20) * 3.0
                        totalAmount += qtys[k] * priceK
                    }
                    val discount = if (i % 4 == 0) 5.0 else 0.0
                    val tax = if (i % 3 == 0) 3.5 else 0.0
                    val finalAmount = totalAmount - discount + tax
                    val paidAmount = if (isCredit) finalAmount * 0.4 else finalAmount
                    val remaining = finalAmount - paidAmount
                    val accIdx = i % 4
                    val saleId = "sale_$i"

                    saleStmt.clearBindings()
                    saleStmt.bindString(1, saleId)
                    saleStmt.bindLong(2, (100000 + i).toLong())
                    saleStmt.bindString(3, if (isCredit) "عميل ${i % 100}" else "عميل نقدي")
                    saleStmt.bindDouble(4, totalAmount)
                    saleStmt.bindDouble(5, discount)
                    saleStmt.bindDouble(6, tax)
                    saleStmt.bindDouble(7, finalAmount)
                    saleStmt.bindDouble(8, paidAmount)
                    saleStmt.bindDouble(9, remaining)
                    saleStmt.bindDouble(10, paidAmount)
                    saleStmt.bindDouble(11, remaining)
                    saleStmt.bindString(12, if (isCredit) "آجل" else "نقدي")
                    saleStmt.bindString(13, "acc_$accIdx")
                    saleStmt.bindString(14, if (isVoided) "VOIDED" else "COMPLETED")
                    saleStmt.bindLong(15, ts)
                    saleStmt.executeInsert()

                    for (k in 0 until 4) {
                        val pk = pIndices[k]
                        val priceK = 25.0 + (pk % 20) * 3.0
                        val costK = if (pk == 0) 0.0 else 10.0 + (pk % 15) * 2.5
                        val lineK = qtys[k] * priceK
                        itemStmt.clearBindings()
                        itemStmt.bindString(1, "si_${i}_${itemSuffixes[k]}")
                        itemStmt.bindString(2, saleId)
                        itemStmt.bindString(3, "prod_$pk")
                        itemStmt.bindString(4, "صنف $pk")
                        itemStmt.bindString(5, "SKU-$pk")
                        itemStmt.bindDouble(6, priceK)
                        itemStmt.bindDouble(7, costK)
                        itemStmt.bindDouble(8, qtys[k])
                        itemStmt.bindDouble(9, lineK)
                        itemStmt.executeInsert()
                    }

                    // 2 financial transactions per invoice => 100,000 total rows
                    for (tSlot in 0 until 2) {
                        val tType = txTypes[(i * 2 + tSlot) % txTypes.size]
                        val tAccIdx = (accIdx + tSlot) % 4
                        val targetAcc = if (tType == "TRANSFER") "acc_${(tAccIdx + 1) % 4}" else null
                        txStmt.clearBindings()
                        txStmt.bindString(1, "tx_${i}_$tSlot")
                        txStmt.bindString(2, "acc_$tAccIdx")
                        if (targetAcc != null) txStmt.bindString(3, targetAcc) else txStmt.bindNull(3)
                        txStmt.bindString(4, tType)
                        txStmt.bindDouble(5, 20.0 + ((i + tSlot) % 75) * 1.5)
                        txStmt.bindString(6, saleId)
                        txStmt.bindString(7, "INV-${100000 + i}")
                        txStmt.bindLong(8, ts + tSlot * 500L)
                        txStmt.executeInsert()
                    }
                }
                saleStmt.close()
                itemStmt.close()
                txStmt.close()

                // 2,000 sales returns + return_items
                val retStmt = sqlDb.compileStatement(
                    "INSERT INTO returns (id, returnNumber, type, originalInvoiceId, originalInvoiceNumber, entityId, entityName, totalAmount, cashRefunded, debtOffset, creditIssued, refundMethod, accountId, reason, userId, userName, createdAt) " +
                        "VALUES (?, ?, 'SALE_RETURN', ?, ?, NULL, 'عميل', ?, ?, 0.0, 0.0, 'CASH', 'acc_0', 'مرتجع', 'u1', 'مدير', ?)"
                )
                val retItemStmt = sqlDb.compileStatement(
                    "INSERT INTO return_items (id, returnId, productId, productName, quantity, unitPrice, subtotal, saleItemId, itemType, unitCost, netUnitPrice, taxPortion) " +
                        "VALUES (?, ?, ?, ?, 1.0, ?, ?, ?, 'PRODUCT', ?, ?, ?)"
                )
                for (r in 0 until 2_000) {
                    val sIdx = r * 20 + 1
                    val pIdx = sIdx % 50
                    val ts = baseTime + (r % 60) * dayMs + 5000L
                    val unitPrice = 25.0 + (pIdx % 20) * 3.0
                    val costPrice = if (pIdx == 0) 0.0 else 10.0 + (pIdx % 15) * 2.5
                    val taxAmt = if (r % 2 == 0) 1.5 else 0.0
                    val netUnitPrice = unitPrice - taxAmt

                    retStmt.clearBindings()
                    retStmt.bindString(1, "ret_$r")
                    retStmt.bindLong(2, (10000 + r).toLong())
                    retStmt.bindString(3, "sale_$sIdx")
                    retStmt.bindLong(4, (100000 + sIdx).toLong())
                    retStmt.bindDouble(5, unitPrice)
                    retStmt.bindDouble(6, unitPrice)
                    retStmt.bindLong(7, ts)
                    retStmt.executeInsert()

                    retItemStmt.clearBindings()
                    retItemStmt.bindString(1, "ri_$r")
                    retItemStmt.bindString(2, "ret_$r")
                    retItemStmt.bindString(3, "prod_$pIdx")
                    retItemStmt.bindString(4, "صنف $pIdx")
                    retItemStmt.bindDouble(5, unitPrice)
                    retItemStmt.bindDouble(6, unitPrice)
                    retItemStmt.bindString(7, "si_${sIdx}_a")
                    retItemStmt.bindDouble(8, costPrice)
                    retItemStmt.bindDouble(9, netUnitPrice)
                    retItemStmt.bindDouble(10, taxAmt)
                    retItemStmt.executeInsert()
                }
                retStmt.close()
                retItemStmt.close()

                // 1,000 expenses across 5 categories
                val expStmt = sqlDb.compileStatement(
                    "INSERT INTO expenses (id, category, amount, accountId, accountName, notes, receiptUri, userId, date) VALUES (?, ?, ?, 'acc_0', 'حساب 0', ?, NULL, 'u1', ?)"
                )
                val expCats = arrayOf("إيجار", "كهرباء", "رواتب", "صيانة", "نقل")
                for (e in 0 until 1_000) {
                    val ts = baseTime + (e % 60) * dayMs + 2000L
                    expStmt.clearBindings()
                    expStmt.bindString(1, "exp_$e")
                    expStmt.bindString(2, expCats[e % expCats.size])
                    expStmt.bindDouble(3, 50.0 + (e % 20) * 10.0)
                    expStmt.bindString(4, "مصروف $e")
                    expStmt.bindLong(5, ts)
                    expStmt.executeInsert()
                }
                expStmt.close()

                // 500 other incomes
                val incStmt = sqlDb.compileStatement(
                    "INSERT INTO incomes (id, source, amount, accountId, accountName, notes, userId, date) VALUES (?, 'إيراد متنوع', ?, 'acc_0', 'حساب 0', '', 'u1', ?)"
                )
                for (inc in 0 until 500) {
                    val ts = baseTime + (inc % 60) * dayMs + 3000L
                    incStmt.clearBindings()
                    incStmt.bindString(1, "inc_$inc")
                    incStmt.bindDouble(2, 30.0 + (inc % 15) * 5.0)
                    incStmt.bindLong(3, ts)
                    incStmt.executeInsert()
                }
                incStmt.close()

                // 300 orders + 200 stock_movements + 200 audit_logs to verify newly paged queries
                val ordStmt = sqlDb.compileStatement(
                    "INSERT INTO orders (id, orderNumber, customerId, customerName, customerPhone, address, source, status, itemsTotal, shippingCost, discount, finalAmount, paymentMethod, paymentStatus, notes, saleId, createdAt, deliveredAt, updatedAt) " +
                        "VALUES (?, ?, NULL, ?, ?, 'القاهرة', 'WhatsApp', ?, 250.0, 20.0, 0.0, 270.0, 'نقدي', 'UNPAID', '', NULL, ?, NULL, ?)"
                )
                val ordStatuses = arrayOf("NEW", "PREPARING", "SHIPPED", "DELIVERED", "CANCELLED")
                for (o in 0 until 300) {
                    val ts = baseTime + (o % 60) * dayMs + o * 100L
                    ordStmt.clearBindings()
                    ordStmt.bindString(1, "ord_$o")
                    ordStmt.bindLong(2, (5000 + o).toLong())
                    ordStmt.bindString(3, "عميل طلب $o")
                    ordStmt.bindString(4, "0100000${o.toString().padStart(4, '0')}")
                    ordStmt.bindString(5, ordStatuses[o % ordStatuses.size])
                    ordStmt.bindLong(6, ts)
                    ordStmt.bindLong(7, ts)
                    ordStmt.executeInsert()
                }
                ordStmt.close()

                val movStmt = sqlDb.compileStatement(
                    "INSERT INTO stock_movements (id, productId, productName, type, quantityChange, remainingStockAfter, referenceId, referenceNumber, notes, userId, date) " +
                        "VALUES (?, 'prod_1', 'صنف 1', 'SALE', -1.0, 900.0, NULL, '', 'حركة', 'u1', ?)"
                )
                for (m in 0 until 200) {
                    movStmt.clearBindings()
                    movStmt.bindString(1, "mov_$m")
                    movStmt.bindLong(2, baseTime + m * 1000L)
                    movStmt.executeInsert()
                }
                movStmt.close()

                val audStmt = sqlDb.compileStatement(
                    "INSERT INTO audit_logs (id, userId, userName, action, details, timestamp) VALUES (?, 'u1', 'مدير', 'SALE', 'تفاصيل', ?)"
                )
                for (a in 0 until 200) {
                    audStmt.clearBindings()
                    audStmt.bindString(1, "aud_$a")
                    audStmt.bindLong(2, baseTime + a * 1000L)
                    audStmt.executeInsert()
                }
                audStmt.close()

                sqlDb.setTransactionSuccessful()
            } finally {
                sqlDb.endTransaction()
            }
            val seedElapsedMs = System.currentTimeMillis() - seedStartMs

            // Test full 60-day window (50k sales / 200k sale_items / 100k tx), 30-day sub-window, AND single-day Dashboard window
            val fullStart = baseTime
            val fullEnd = baseTime + 60 * dayMs
            val windowStart = baseTime + 15 * dayMs
            val windowEnd = baseTime + 45 * dayMs - 1L
            val todayStart = baseTime + 59 * dayMs
            val todayEnd = baseTime + 60 * dayMs - 1L

            // ---- OLD IN-MEMORY APPROACH (loading all rows into JVM heap) ----
            System.gc()
            Thread.sleep(60)
            val rt = Runtime.getRuntime()
            val oldHeapBefore = rt.totalMemory() - rt.freeMemory()
            val oldStartNs = System.nanoTime()

            val oldSales: List<SaleEntity> = db.saleDao().getAllSales().first()
            val oldSaleItems: List<SaleItemEntity> = db.saleDao().getAllSaleItemsSync()
            val oldReturns: List<ReturnEntity> = db.returnDao().getAllReturns().first()
            val oldReturnItems: List<ReturnItemEntity> = db.returnDao().getAllReturnItemsSync()
            val oldExpenses: List<ExpenseEntity> = db.expenseDao().getAllExpenses().first()
            val oldIncomes: List<IncomeEntity> = db.incomeDao().getAllIncomes().first()
            val oldProducts: List<ProductEntity> = db.productDao().getAllProducts().first()
            val oldTransactions: List<FinancialTransactionEntity> = db.accountDao().getAllTransactions().first()
            val oldCategories: List<CategoryEntity> = db.categoryDao().getAllCategories().first()

            val oldFullReport = ProfitCalculator.calculateUnifiedReport(
                sales = oldSales,
                saleItems = oldSaleItems,
                returns = oldReturns,
                returnItems = oldReturnItems,
                expenses = oldExpenses,
                incomes = oldIncomes,
                products = oldProducts,
                startTime = fullStart,
                endTime = fullEnd
            )
            val oldWindowReport = ProfitCalculator.calculateUnifiedReport(
                sales = oldSales,
                saleItems = oldSaleItems,
                returns = oldReturns,
                returnItems = oldReturnItems,
                expenses = oldExpenses,
                incomes = oldIncomes,
                products = oldProducts,
                startTime = windowStart,
                endTime = windowEnd
            )

            val oldTodayReport = ProfitCalculator.calculateUnifiedReport(
                sales = oldSales,
                saleItems = oldSaleItems,
                returns = oldReturns,
                returnItems = oldReturnItems,
                expenses = oldExpenses,
                incomes = oldIncomes,
                products = oldProducts,
                startTime = todayStart,
                endTime = todayEnd
            )

            // Old Kotlin groupings on 30-day window
            val activeWindowSales = oldSales.filter { it.createdAt in windowStart..windowEnd && it.status != "VOIDED" }
            val activeWindowSaleIds = activeWindowSales.map { it.id }.toSet()
            val activeWindowSaleItems = oldSaleItems.filter { it.saleId in activeWindowSaleIds }

            val oldDailySales: Map<Long, Pair<Double, Int>> = activeWindowSales
                .groupBy { (it.createdAt + tzOffset) / dayMs }
                .mapValues { (_, list) -> Pair(list.sumOf { s -> s.finalAmount }, list.size) }

            val prodCatMap = oldProducts.associate { it.id to it.categoryId }
            val catNameMap = oldCategories.associate { it.id to it.name }
            val oldCategorySales: Map<String, Double> = activeWindowSaleItems
                .groupBy { si ->
                    val cid = prodCatMap[si.productId]
                    catNameMap[cid] ?: "بدون تصنيف"
                }
                .mapValues { (_, list) -> list.sumOf { si -> si.subtotal } }

            data class OldTopRow(val productId: String, val productName: String, val quantity: Double, val revenue: Double)
            val oldTop5: List<OldTopRow> = activeWindowSaleItems
                .groupBy { it.productId to it.productName }
                .map { (k, list) ->
                    OldTopRow(
                        productId = k.first,
                        productName = k.second,
                        quantity = list.sumOf { si -> si.quantity },
                        revenue = list.sumOf { si -> si.subtotal }
                    )
                }
                .sortedWith(compareByDescending<OldTopRow> { it.quantity }.thenBy { it.productName })
                .take(5)

            val windowTx = oldTransactions.filter { it.date in windowStart..windowEnd }
            val oldTxByType: Map<String, Double> = windowTx.groupBy { it.type }
                .mapValues { (_, list) -> list.sumOf { t -> t.amount } }
            val oldTxByAccount: Map<String, Double> = windowTx.groupBy { it.accountId }
                .mapValues { (_, list) -> list.sumOf { t -> t.amount } }
            val oldTxByDayType: Map<Pair<Long, String>, Double> = windowTx
                .groupBy { ((it.date + tzOffset) / dayMs) to it.type }
                .mapValues { (_, list) -> list.sumOf { t -> t.amount } }

            val oldExpByCategory: Map<String, Double> = oldExpenses.filter { it.date in windowStart..windowEnd }
                .groupBy { it.category }
                .mapValues { (_, list) -> list.sumOf { e -> e.amount } }

            val oldSalesPage = activeWindowSales
                .sortedWith(compareByDescending<SaleEntity> { it.createdAt }.thenByDescending { it.id })
                .drop(100).take(50).map { it.id }
            val oldAcc0TxPage = oldTransactions.filter { it.accountId == "acc_0" || it.targetAccountId == "acc_0" }
                .sortedWith(compareByDescending<FinancialTransactionEntity> { it.date }.thenByDescending { it.id })
                .drop(100).take(50).map { it.id }

            val oldElapsedMs = (System.nanoTime() - oldStartNs) / 1_000_000.0
            val oldHeapAfter = rt.totalMemory() - rt.freeMemory()
            val oldHeapDeltaMb = (oldHeapAfter - oldHeapBefore) / (1024.0 * 1024.0)

            // Keep references alive until after measurement so GC doesn't hide old path peak footprint
            assertEquals(totalInvoices, oldSales.size)
            assertEquals(totalInvoices * 4, oldSaleItems.size)
            assertEquals(totalInvoices * 2, oldTransactions.size)

            // ---- NEW SQL AGGREGATE + PAGED APPROACH ----
            System.gc()
            Thread.sleep(60)
            val newHeapBefore = rt.totalMemory() - rt.freeMemory()
            val newStartNs = System.nanoTime()

            val newFullReport = ProfitCalculator.fromSqlAggregates(
                salesAgg = repo.getSalesPeriodAggregateSync(fullStart, fullEnd),
                cogsAgg = repo.getSaleItemsCogsAggregateSync(fullStart, fullEnd),
                returnsSummary = repo.getReturnsPeriodSummarySync(fullStart, fullEnd),
                returnItemsAgg = repo.getReturnItemsPeriodAggregateSync(fullStart, fullEnd),
                expensesSummary = repo.getExpensesPeriodSummarySync(fullStart, fullEnd),
                incomesSummary = repo.getIncomesPeriodSummarySync(fullStart, fullEnd)
            )
            val newWindowReport = ProfitCalculator.fromSqlAggregates(
                salesAgg = repo.getSalesPeriodAggregateSync(windowStart, windowEnd),
                cogsAgg = repo.getSaleItemsCogsAggregateSync(windowStart, windowEnd),
                returnsSummary = repo.getReturnsPeriodSummarySync(windowStart, windowEnd),
                returnItemsAgg = repo.getReturnItemsPeriodAggregateSync(windowStart, windowEnd),
                expensesSummary = repo.getExpensesPeriodSummarySync(windowStart, windowEnd),
                incomesSummary = repo.getIncomesPeriodSummarySync(windowStart, windowEnd)
            )
            val newTodayReport = ProfitCalculator.fromSqlAggregates(
                salesAgg = repo.getSalesPeriodAggregateSync(todayStart, todayEnd),
                cogsAgg = repo.getSaleItemsCogsAggregateSync(todayStart, todayEnd),
                returnsSummary = repo.getReturnsPeriodSummarySync(todayStart, todayEnd),
                returnItemsAgg = repo.getReturnItemsPeriodAggregateSync(todayStart, todayEnd),
                expensesSummary = repo.getExpensesPeriodSummarySync(todayStart, todayEnd),
                incomesSummary = repo.getIncomesPeriodSummarySync(todayStart, todayEnd)
            )

            val newDailySales = repo.getDailySalesAggregatesSync(windowStart, windowEnd, tzOffset)
                .associate { it.dayBucket to Pair(it.finalSales, it.invoiceCount) }
            val newCategorySales = repo.getCategorySalesAggregatesSync(windowStart, windowEnd)
                .associate { it.categoryName to it.totalRevenue }
            val newTop5 = repo.getTopSellingItemsBetweenSync(windowStart, windowEnd, limit = 5)
            val newTxByType = repo.getPeriodTotalsByTypeSync(windowStart, windowEnd)
                .associate { it.type to it.total }
            val newTxByAccount = repo.getPeriodTotalsByAccountSync(windowStart, windowEnd)
                .associate { it.accountId to it.totalAmount }
            val newTxByDayType = repo.getPeriodTotalsByDaySync(windowStart, windowEnd, tzOffset)
                .associate { (it.dayBucket to it.type) to it.total }
            val newExpByCategory = repo.getExpensesByCategoryBetweenSync(windowStart, windowEnd)
                .associate { it.category to it.total }
            val newSalesPage = repo.getActiveSalesBetweenPagedSync(windowStart, windowEnd, limit = 50, offset = 100)
                .map { it.id }
            val newAcc0TxPage = repo.getTransactionsForAccountPagedSync("acc_0", limit = 50, offset = 100)
                .map { it.id }

            val newElapsedMs = (System.nanoTime() - newStartNs) / 1_000_000.0
            val newHeapAfter = rt.totalMemory() - rt.freeMemory()
            val newHeapDeltaMb = (newHeapAfter - newHeapBefore) / (1024.0 * 1024.0)

            println(
                "BENCHMARK_50K_200K_100K_RESULT | seedMs=$seedElapsedMs | " +
                    "oldTimeMs=${"%.1f".format(oldElapsedMs)} | newTimeMs=${"%.1f".format(newElapsedMs)} | " +
                    "speedup=${"%.2fx".format(oldElapsedMs / newElapsedMs.coerceAtLeast(0.1))} | " +
                    "oldHeapDeltaMB=${"%.2f".format(oldHeapDeltaMb)} | newHeapDeltaMB=${"%.2f".format(newHeapDeltaMb)}"
            )

            // ---- PERFORMANCE & EXACT PARITY ASSERTIONS ----
            assertTrue(
                "SQL aggregate+paged path (${"%.1f".format(newElapsedMs)} ms) must be faster than full-table load (${"%.1f".format(oldElapsedMs)} ms)",
                newElapsedMs < oldElapsedMs
            )
            assertEquals("Full 50k report must match identically", oldFullReport, newFullReport)
            assertEquals("30-day window report must match identically", oldWindowReport, newWindowReport)
            assertEquals("Today single-day dashboard report must match identically", oldTodayReport, newTodayReport)
            assertTrue("hasMissingCost must be detected identically", newFullReport.hasMissingCost)
            assertEquals(49_000, newFullReport.invoiceCount)
            assertEquals(2_000, newFullReport.returnCount)

            assertEquals(oldDailySales.keys, newDailySales.keys)
            oldDailySales.forEach { (day, oldPair) ->
                val newPair = newDailySales[day]!!
                assertEquals("Daily count mismatch day=$day", oldPair.second, newPair.second)
                assertEquals("Daily total mismatch day=$day", oldPair.first, newPair.first, 0.01)
            }

            assertEquals(oldCategorySales.keys, newCategorySales.keys)
            oldCategorySales.forEach { (cat, oldVal) ->
                assertEquals("Category total mismatch cat=$cat", oldVal, newCategorySales[cat]!!, 0.01)
            }

            assertEquals(5, newTop5.size)
            for (i in 0 until 5) {
                assertEquals(oldTop5[i].productId, newTop5[i].productId)
                assertEquals(oldTop5[i].productName, newTop5[i].productName)
                assertEquals(oldTop5[i].quantity, newTop5[i].quantity, 0.01)
                assertEquals(oldTop5[i].revenue, newTop5[i].totalRevenue, 0.01)
            }

            assertEquals(oldTxByType.keys, newTxByType.keys)
            oldTxByType.forEach { (type, oldVal) ->
                assertEquals("Tx by type mismatch type=$type", oldVal, newTxByType[type]!!, 0.01)
            }

            assertEquals(oldTxByAccount.keys, newTxByAccount.keys)
            oldTxByAccount.forEach { (accId, oldVal) ->
                assertEquals("Tx by account mismatch acc=$accId", oldVal, newTxByAccount[accId]!!, 0.01)
            }

            assertEquals(oldTxByDayType.keys, newTxByDayType.keys)
            oldTxByDayType.forEach { (key, oldVal) ->
                assertEquals("Tx by day+type mismatch key=$key", oldVal, newTxByDayType[key]!!, 0.01)
            }

            assertEquals(oldExpByCategory.keys, newExpByCategory.keys)
            oldExpByCategory.forEach { (cat, oldVal) ->
                assertEquals("Expense by cat mismatch cat=$cat", oldVal, newExpByCategory[cat]!!, 0.01)
            }

            assertEquals("Paged active sales slice size", 50, newSalesPage.size)
            assertEquals("Paged active sales must match old sorted slice", oldSalesPage, newSalesPage)
            assertEquals("Paged account transactions slice size", 50, newAcc0TxPage.size)
            assertEquals("Paged account transactions must match old sorted slice", oldAcc0TxPage, newAcc0TxPage)

            // Verify newly paged queries for orders, stock movements, audit logs & empty shipments guard
            assertEquals(300, repo.totalOrdersCount.first())
            assertEquals(50, repo.getOrdersPaged("ALL", "", 50).first().size)
            assertEquals(60, repo.getOrdersMatchingCount("NEW", "").first())
            assertEquals(1, repo.getOrdersPaged("ALL", "5010", 5).first().size)
            assertEquals(200, repo.getMovementsCountForProduct("prod_1").first())
            assertEquals(50, repo.getMovementsForProductPaged("prod_1", 50).first().size)
            assertEquals(200, repo.totalAuditLogsCount.first())
            assertEquals(50, repo.getAuditLogsPaged(50).first().size)
            assertTrue(repo.getShipmentsForOrderIds(emptyList()).first().isEmpty())
        } finally {
            db.close()
            System.gc()
        }
    }

    // =========================================================================
    // 2. Database Indices + MIGRATION_18_19 Upgrade & Query Plan Verification
    // =========================================================================

    @Test
    fun migration18To19_preservesData_createsAll29Indices_andQueryPlansUseNewIndices() = runBlocking {
        val dbName = "test_mig_18_19_${System.currentTimeMillis()}.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val schema18File = listOf(
            File("schemas/com.example.data.local.AppDatabase/18.json"),
            File("app/schemas/com.example.data.local.AppDatabase/18.json")
        ).firstOrNull { it.exists() }

        val baseSchemaFile = schema18File ?: listOf(
            File("schemas/com.example.data.local.AppDatabase/14.json"),
            File("app/schemas/com.example.data.local.AppDatabase/14.json")
        ).firstOrNull { it.exists() }
        assertNotNull("Expected Room schema export 18.json or 14.json to exist", baseSchemaFile)

        val baseSchema = JSONObject(baseSchemaFile!!.readText()).getJSONObject("database")
        val entities = baseSchema.getJSONArray("entities")
        val setupQueries = baseSchema.optJSONArray("setupQueries")
        val builtFromV14 = schema18File == null

        val config = SupportSQLiteOpenHelper.Configuration.builder(app)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(18) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    for (i in 0 until entities.length()) {
                        val ent = entities.getJSONObject(i)
                        val tableName = ent.getString("tableName")
                        val createSql = ent.getString("createSql").replace("\${TABLE_NAME}", tableName)
                        db.execSQL(createSql)
                        val indices = ent.optJSONArray("indices")
                        if (indices != null) {
                            for (j in 0 until indices.length()) {
                                val idxSql = indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", tableName)
                                db.execSQL(idxSql)
                            }
                        }
                    }
                    if (setupQueries != null) {
                        for (i in 0 until setupQueries.length()) {
                            db.execSQL(setupQueries.getString(i))
                        }
                    }
                    if (builtFromV14) {
                        AppDatabase.MIGRATION_14_15.migrate(db)
                        AppDatabase.MIGRATION_15_16.migrate(db)
                        AppDatabase.MIGRATION_16_17.migrate(db)
                        AppDatabase.MIGRATION_17_18.migrate(db)
                    }
                    // Seed representative rows before upgrade
                    db.execSQL("INSERT INTO categories (id, name, description, parentId, iconName, createdAt, updatedAt, deviceId) VALUES ('c18', 'تصنيف 18', '', NULL, 'cat', 1000, 1000, NULL)")
                    db.execSQL("INSERT INTO products (id, name, sku, barcode, description, categoryId, brand, buyPrice, sellPrice, wholesalePrice, specialPrice, minAllowedPrice, minStock, maxStock, currentStock, unit, supplierId, isActive, hasExpiry, expiryDate, batchNumber, imageUri, itemType, recipeNotes, createdAt, updatedAt, deviceId) VALUES ('p18', 'صنف 18', 'SKU18', 'BAR18', '', 'c18', '', 10.0, 20.0, 0.0, 0.0, 0.0, 5.0, 0.0, 50.0, 'قطعة', NULL, 1, 0, NULL, '', NULL, 'PRODUCT', '', 1000, 1000, NULL)")
                    db.execSQL("INSERT INTO accounts (id, name, type, balance, accountNumber, notes, isDefault, createdAt, updatedAt, deviceId) VALUES ('a18', 'خزينة 18', 'CASH', 500.0, '', '', 1, 1000, 1000, NULL)")
                    db.execSQL("INSERT INTO sales (id, invoiceNumber, customerId, customerName, totalAmount, discountAmount, taxAmount, finalAmount, paidAmount, remainingAmount, paidAtSale, creditAtSale, returnedAmount, refundedCash, debtOffsetAmount, creditIssued, paymentMethod, accountId, status, notes, userId, userName, createdAt) VALUES ('s18', 18, NULL, 'نقدي', 100.0, 0.0, 0.0, 100.0, 100.0, 0.0, 100.0, 0.0, 0.0, 0.0, 0.0, 0.0, 'نقدي', 'a18', 'COMPLETED', '', 'u1', 'مدير', 5000)")
                    db.execSQL("INSERT INTO financial_transactions (id, accountId, targetAccountId, type, amount, referenceId, referenceNumber, category, notes, userId, date) VALUES ('t18', 'a18', NULL, 'SALE', 100.0, 's18', 'INV-18', '', '', 'u1', 5000)")
                    db.execSQL("INSERT INTO expenses (id, category, amount, accountId, accountName, notes, receiptUri, userId, date) VALUES ('e18', 'إيجار', 200.0, 'a18', 'خزينة 18', '', NULL, 'u1', 5000)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        val rawHelper = FrameworkSQLiteOpenHelperFactory().create(config)
        rawHelper.writableDatabase.close()
        rawHelper.close()

        // Open with current Room schema using MIGRATION_18_19..MIGRATION_21_22 — validates full upgrade & all 29 v19 indices!
        val upgradedDb = Room.databaseBuilder(app, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .addMigrations(
                AppDatabase.MIGRATION_18_19,
                AppDatabase.MIGRATION_19_20,
                AppDatabase.MIGRATION_20_21,
                AppDatabase.MIGRATION_21_22,
                AppDatabase.MIGRATION_22_23,
                AppDatabase.MIGRATION_23_24,
                AppDatabase.MIGRATION_24_25
            )
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        try {
            // 1. Verify data preservation
            assertEquals("صنف 18", upgradedDb.productDao().getProductById("p18")?.name)
            assertEquals(18L, upgradedDb.saleDao().getSaleById("s18")?.invoiceNumber)
            assertEquals(500.0, upgradedDb.accountDao().getAccountById("a18")!!.balance, 0.001)
            assertEquals(200.0, upgradedDb.expenseDao().getExpensesPeriodSummarySync(0L, 10_000L).total, 0.001)

            // 2. Verify all 29 new indices exist in sqlite_master
            val expectedIndices = listOf(
                "index_products_sku",
                "index_products_itemType_isActive",
                "index_service_recipe_items_materialId",
                "index_sale_item_materials_materialId",
                "index_sales_status_createdAt",
                "index_sales_customerId_createdAt",
                "index_sales_userId",
                "index_purchases_supplierId_createdAt",
                "index_purchases_invoiceNumber",
                "index_purchase_items_productId",
                "index_returns_originalInvoiceId",
                "index_returns_entityId",
                "index_returns_type_createdAt",
                "index_return_items_saleItemId",
                "index_return_items_productId",
                "index_financial_transactions_accountId_date",
                "index_financial_transactions_targetAccountId_date",
                "index_financial_transactions_type_referenceId",
                "index_expenses_category_date",
                "index_stock_movements_productId_date",
                "index_stock_movements_date",
                "index_audit_logs_timestamp",
                "index_audit_logs_userId",
                "index_orders_status_createdAt",
                "index_orders_createdAt",
                "index_orders_orderNumber",
                "index_order_items_productId",
                "index_customer_ledger_customerId_date",
                "index_supplier_ledger_supplierId_date"
            )
            val actualIndices = mutableSetOf<String>()
            upgradedDb.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type='index'").use { c ->
                while (c.moveToNext()) actualIndices.add(c.getString(0))
            }
            expectedIndices.forEach { idxName ->
                assertTrue("Missing index after MIGRATION_18_19: $idxName", idxName in actualIndices)
            }

            // 3. Verify EXPLAIN QUERY PLAN utilizes the new indices on hot queries
            fun queryPlan(sql: String): String {
                val sb = StringBuilder()
                upgradedDb.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $sql").use { c ->
                    while (c.moveToNext()) {
                        sb.append(c.getString(c.columnCount - 1)).append('\n')
                    }
                }
                return sb.toString()
            }

            assertTrue(
                "Sales by status+createdAt should use index_sales_status_createdAt",
                queryPlan("SELECT * FROM sales WHERE status = 'COMPLETED' AND createdAt BETWEEN 1000 AND 9000 ORDER BY createdAt DESC")
                    .contains("index_sales_status_createdAt")
            )
            assertTrue(
                "Transactions by accountId+date should use index_financial_transactions_accountId_date",
                queryPlan("SELECT * FROM financial_transactions WHERE accountId = 'a18' ORDER BY date DESC LIMIT 50")
                    .contains("index_financial_transactions_accountId_date")
            )
            assertTrue(
                "Returns by originalInvoiceId should use index_returns_originalInvoiceId",
                queryPlan("SELECT * FROM returns WHERE originalInvoiceId = 's18'")
                    .contains("index_returns_originalInvoiceId")
            )
            assertTrue(
                "Orders by status+createdAt should use index_orders_status_createdAt",
                queryPlan("SELECT * FROM orders WHERE status = 'NEW' ORDER BY createdAt DESC")
                    .contains("index_orders_status_createdAt")
            )
            assertTrue(
                "Expenses by category+date should use index_expenses_category_date",
                queryPlan("SELECT * FROM expenses WHERE category = 'إيجار' AND date BETWEEN 1000 AND 9000 ORDER BY date DESC")
                    .contains("index_expenses_category_date")
            )
            assertTrue(
                "Paged stock movements by productId+date should use index_stock_movements_productId_date",
                queryPlan("SELECT * FROM stock_movements WHERE productId = 'p18' ORDER BY date DESC LIMIT 50")
                    .contains("index_stock_movements_productId_date")
            )
            assertTrue(
                "Paged audit logs by timestamp should use index_audit_logs_timestamp",
                queryPlan("SELECT * FROM audit_logs ORDER BY timestamp DESC LIMIT 50")
                    .contains("index_audit_logs_timestamp")
            )
            assertTrue(
                "Paged all orders by createdAt should use index_orders_createdAt",
                queryPlan("SELECT * FROM orders ORDER BY createdAt DESC LIMIT 50")
                    .contains("index_orders_createdAt")
            )
        } finally {
            upgradedDb.close()
            dbFile.delete()
        }
    }

    // =========================================================================
    // 3. LocalCrashLogger: Ring Buffer (50), PII/Financial Redaction, UncaughtHandler, Export
    // =========================================================================

    @Test
    fun localCrashLogger_keepsLast50_redactsFinancialAndPersonalData_chainsUncaughtHandler_andExportsShareFile() {
        // 1. Ring buffer of 50 crashes
        for (i in 1..60) {
            LocalCrashLogger.recordCrash(
                context = app,
                throwable = IllegalStateException("Synthetic crash #$i"),
                timestampMillis = 1_700_000_000_000L + i * 1000L,
                appVersionName = "2.5.0",
                appVersionCode = 25
            )
        }
        val stored = LocalCrashLogger.getCrashes(app)
        assertEquals(LocalCrashLogger.MAX_ENTRIES, stored.size)
        assertEquals(50, LocalCrashLogger.getCrashCount(app))
        assertTrue("Newest crash (#60) should be first", stored.first().message.contains("#60"))
        assertTrue("Oldest retained crash should be #11", stored.last().message.contains("#11"))
        assertFalse("Crash #10 should have been evicted", stored.any { it.message.endsWith("#10") })

        // 2. Privacy redaction: NO financial, invoice refs, or personal data stored or exported
        LocalCrashLogger.clearCrashes(app)
        val sensitiveThrowable = RuntimeException(
            "Failed for owner@store.com phone +201012345678 Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig " +
                "pin=9876 كلمة المرور=Secret#99 amount=15250.75 الإجمالي=8800.50 total=999.50 paid 3400 ج.م " +
                "INV-10425 RET-901 ORD-7711 INSERT INTO customers VALUES ('عميل سري', 8500)"
        )
        val entry = LocalCrashLogger.recordCrash(app, sensitiveThrowable, appVersionName = "2.5.0", appVersionCode = 25)
        val report = LocalCrashLogger.formatExportReport(app)
        val exportedFile = LocalCrashLogger.exportReportToShareFile(app)
        assertTrue("Exported crash log file must exist", exportedFile.exists())
        val exportedText = exportedFile.readText(Charsets.UTF_8)

        val forbiddenFragments = listOf(
            "owner@store.com",
            "201012345678",
            "eyJhbGciOiJIUzI1NiJ9",
            "9876",
            "Secret#99",
            "15250.75",
            "8800.50",
            "999.50",
            "3400 ج.م",
            "INV-10425",
            "RET-901",
            "ORD-7711",
            "عميل سري"
        )
        for (secret in forbiddenFragments) {
            assertFalse("Stored message leaked: $secret", entry.message.contains(secret))
            assertFalse("Stored stackTrace leaked: $secret", entry.stackTrace.contains(secret))
            assertFalse("Export report leaked: $secret", report.contains(secret))
            assertFalse("Export file leaked: $secret", exportedText.contains(secret))
        }
        assertTrue(exportedText.contains("java.lang.RuntimeException"))
        assertTrue(exportedText.contains("2.5.0"))

        // 3. Worker error recording (sync & backup workers)
        LocalCrashLogger.clearCrashes(app)
        val workerEntry = LocalCrashLogger.recordWorkerError(
            context = app,
            workerName = "CloudMasterSyncWorker",
            throwable = IllegalStateException("Sync failed for owner@store.com amount=4500"),
            appVersionName = "2.5.0",
            appVersionCode = 25
        )
        assertEquals(com.example.util.CrashLogEntry.SOURCE_WORKER, workerEntry.source)
        assertEquals("Worker:CloudMasterSyncWorker", workerEntry.screenName)
        assertFalse(workerEntry.message.contains("owner@store.com"))
        assertFalse(workerEntry.message.contains("4500"))

        // 4. Access control (ADMIN / SETTINGS_EDIT allowed, Sales/Cashier denied) & PBKDF2 PIN re-auth
        val adminSalt = com.example.util.SecurityUtils.generateSalt()
        val adminHash = com.example.util.SecurityUtils.hashPin("4321", adminSalt)
        val adminUser = UserEntity(
            id = "u_admin", username = "admin", fullName = "المدير", role = UserRole.ADMIN.name,
            pinHash = adminHash, pinSalt = adminSalt, permissions = "ALL"
        )
        val settingsEditor = UserEntity(
            id = "u_mgr", username = "manager", fullName = "مشرف", role = UserRole.CUSTOM.name,
            pinHash = adminHash, pinSalt = adminSalt, permissions = Permissions.SETTINGS_EDIT
        )
        val cashier = UserEntity(
            id = "u_cashier", username = "sales1", fullName = "كاشير", role = UserRole.SALES.name,
            pinHash = adminHash, pinSalt = adminSalt, permissions = Permissions.POS_SELL
        )
        assertTrue(LocalCrashLogger.canAccessCrashLogs(null))
        assertTrue(LocalCrashLogger.canAccessCrashLogs(adminUser))
        assertTrue(LocalCrashLogger.canAccessCrashLogs(settingsEditor))
        assertFalse("Cashier without SETTINGS_EDIT must be blocked", LocalCrashLogger.canAccessCrashLogs(cashier))

        assertTrue(LocalCrashLogger.verifyCrashLogReauthPin("4321", adminUser, listOf(adminUser, cashier)))
        assertFalse(LocalCrashLogger.verifyCrashLogReauthPin("0000", adminUser, listOf(adminUser, cashier)))
        assertFalse(LocalCrashLogger.verifyCrashLogReauthPin("4321", cashier, listOf(adminUser, cashier)))

        // 5. UncaughtExceptionHandler installation + screen tracking + chaining to previous handler
        LocalCrashLogger.clearCrashes(app)
        var chainedThread: Thread? = null
        var chainedThrowable: Throwable? = null
        val spyPrev = Thread.UncaughtExceptionHandler { t, e ->
            chainedThread = t
            chainedThrowable = e
        }
        val originalHandler = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler(spyPrev)
            LocalCrashLogger.install(app, appVersionName = "2.5.0", appVersionCode = 25)
            LocalCrashLogger.setCurrentScreen("نقطة البيع")
            val activeHandler = Thread.getDefaultUncaughtExceptionHandler()
            assertNotNull(activeHandler)
            assertNotSame(spyPrev, activeHandler)

            val boom = ArithmeticException("Uncaught division failure")
            activeHandler!!.uncaughtException(Thread.currentThread(), boom)

            assertSame("Previous handler must be chained", boom, chainedThrowable)
            assertSame(Thread.currentThread(), chainedThread)
            val afterCrash = LocalCrashLogger.getCrashes(app)
            assertEquals(1, afterCrash.size)
            assertEquals("java.lang.ArithmeticException", afterCrash.first().exceptionType)
            assertEquals("2.5.0", afterCrash.first().appVersionName)
            assertEquals("نقطة البيع", afterCrash.first().screenName)
            assertEquals(com.example.util.CrashLogEntry.SOURCE_UNCAUGHT, afterCrash.first().source)
            assertTrue(afterCrash.first().stackTrace.contains("ArithmeticException"))
        } finally {
            LocalCrashLogger.uninstallForTesting()
            Thread.setDefaultUncaughtExceptionHandler(originalHandler)
            exportedFile.delete()
        }
    }

    // =========================================================================
    // 4. Sync Health Dashboard: Per-Device Sync, Pending, Conflicts & Consistency Check
    // =========================================================================

    @Test
    fun syncHealthDashboard_tracksPerDeviceSync_pendingOutbox_conflicts_andConsistencyCheckPersistence() = runBlocking {
        val dbA = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        val dbB = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        val transport = InMemoryDriveSyncTransport()
        app.getSharedPreferences("ks_health_a", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("ks_health_b", Context.MODE_PRIVATE).edit().clear().commit()
        val ksA = SyncKeyStore(app, "ks_health_a")
        val ksB = SyncKeyStore(app, "ks_health_b")

        val fakeIdentity = FakeIdentityProvider().apply {
            setIdentityForTest(
                CloudIdentity(
                    uid = CloudIdentity.deriveStoreIdFromSub("google_sub_health_owner"),
                    email = "owner@matgari.app",
                    googleSub = "google_sub_health_owner"
                )
            )
        }
        val fakeDriveAuth = FakeDriveAuthProvider("fake_health_token")
        val prefsA = CloudSyncPrefs(app)
        val devIdentityA = DeviceIdentity(app).apply {
            deviceName = "هاتف المحل"
        }

        val engineA = SyncEngine(dbA, transport, ksA, { devIdentityA.deviceId }, { devIdentityA.deviceName })
        val engineB = SyncEngine(dbB, transport, ksB, { "dev_tablet_B" }, { "تابلت المخزن" })

        var nowMs = 1_750_000_000_000L
        val managerA = CloudSyncManager(
            appContext = app,
            identityProvider = fakeIdentity,
            driveAuthProvider = fakeDriveAuth,
            deviceIdentity = devIdentityA,
            prefs = prefsA,
            keyStore = ksA,
            syncEngine = engineA,
            logStore = SyncLogStore(prefs = null),
            clock = { nowMs }
        )

        try {
            // Seed a clean customer + ledger balance = 0
            dbA.customerDao().insertCustomer(
                CustomerEntity(id = "cust_1", name = "عميل متسق", balance = 0.0)
            )

            // Create store on Device A and link Device B so 2 devices exist
            val createRes = managerA.createStoreWithPassword("متجر الصحة", "HealthSync#2026")
            assertTrue("createStoreWithPassword must succeed", createRes.isSuccess)
            val joinRes = engineB.connectToExistingStore("fake_health_token", "HealthSync#2026")
            assertTrue("Device B must join store", joinRes.isSuccess)

            // Sync Device A so it sees Device B in storeMeta.devices
            nowMs += 60_000L
            val syncRes = managerA.syncNow(manual = true)
            assertTrue("syncNow must succeed", syncRes.isSuccess)

            val stateAfterSync = managerA.state.value
            assertTrue("Should show both devices in sync health dashboard", stateAfterSync.devices.size >= 2)
            assertTrue(stateAfterSync.devices.all { it.lastSeenAt > 0L })
            assertEquals(0, stateAfterSync.pendingChangesCount)
            assertEquals(0, stateAfterSync.unresolvedConflictsCount)

            // Insert local pending change + an unresolved conflict
            dbA.categoryDao().insertCategory(CategoryEntity(id = "cat_pending", name = "تصنيف معلق"))
            dbA.syncDao().upsertConflict(
                SyncConflictEntity(
                    id = "conf_health_1",
                    type = SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT,
                    entityType = "sales",
                    entityId = "sale_x",
                    titleAr = "تعارض رقم فاتورة",
                    detailsAr = "تفاصيل التعارض"
                )
            )
            managerA.refreshLocalSyncStats()
            assertTrue("Pending count should reflect local outbox rows", managerA.state.value.pendingChangesCount >= 1)
            assertEquals("Unresolved conflicts count must be 1", 1, managerA.state.value.unresolvedConflictsCount)

            // 1. Run consistency check on clean balances -> 0 discrepancies, persisted in prefs
            nowMs += 10_000L
            val cleanIssues = managerA.runConsistencyCheck()
            assertEquals(0, cleanIssues.size)
            assertEquals(0, managerA.state.value.lastConsistencyCheckIssueCount)
            assertEquals(nowMs, managerA.state.value.lastConsistencyCheckMillis)
            assertFalse(managerA.state.value.isCheckingConsistency)
            assertEquals(0, prefsA.lastConsistencyCheckIssueCount)
            assertEquals(nowMs, prefsA.lastConsistencyCheckMillis)

            // Verify persistence across manager recreation
            val recreatedManager = CloudSyncManager(
                appContext = app,
                identityProvider = fakeIdentity,
                driveAuthProvider = fakeDriveAuth,
                deviceIdentity = devIdentityA,
                prefs = prefsA,
                keyStore = ksA,
                syncEngine = engineA,
                logStore = SyncLogStore(prefs = null),
                clock = { nowMs }
            )
            assertEquals(nowMs, recreatedManager.state.value.lastConsistencyCheckMillis)
            assertEquals(0, recreatedManager.state.value.lastConsistencyCheckIssueCount)

            // 2. Inject balance discrepancy (customer balance = 5000 while ledger is empty) -> detected!
            dbA.customerDao().updateCustomer(
                dbA.customerDao().getCustomerById("cust_1")!!.copy(balance = 5000.0)
            )
            nowMs += 10_000L
            val foundIssues = managerA.runConsistencyCheck()
            assertTrue("Consistency check must detect corrupted customer balance", foundIssues.isNotEmpty())
            assertEquals(foundIssues.size, managerA.state.value.lastConsistencyCheckIssueCount)
            assertEquals(nowMs, managerA.state.value.lastConsistencyCheckMillis)
            assertEquals(foundIssues.size, managerA.state.value.consistencyDiscrepancies.size)

            // 3. Recompute fixes discrepancy -> back to 0 issues
            nowMs += 10_000L
            val remainingIssues = managerA.recomputeAllBalancesAndStock()
            assertEquals(0, remainingIssues.size)
            assertEquals(0, managerA.state.value.lastConsistencyCheckIssueCount)
            assertEquals(0.0, dbA.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
        } finally {
            dbA.close()
            dbB.close()
        }
    }

    // =========================================================================
    // 5. GitHub Actions CI Workflow Validation (No Secrets)
    // =========================================================================

    @Test
    fun ciWorkflow_exists_triggersOnPushAndPr_runsTestsAndBuild_andUsesNoSecrets() {
        val workflowFile = listOf(
            File(".github/workflows/ci.yml"),
            File("../.github/workflows/ci.yml")
        ).firstOrNull { it.exists() }
        assertNotNull("Expected .github/workflows/ci.yml to exist", workflowFile)

        val content = workflowFile!!.readText(Charsets.UTF_8)
        assertTrue("Workflow must trigger on push", content.contains("push:"))
        assertTrue("Workflow must trigger on pull_request", content.contains("pull_request:"))
        assertTrue("Workflow must target main branch", content.contains("main"))
        assertTrue("Workflow must set up JDK", content.contains("setup-java"))
        assertTrue("Workflow must set up Android SDK", content.contains("setup-android"))
        assertTrue("Workflow must configure Gradle caching", content.contains("setup-gradle"))
        assertTrue("Workflow must run assembleDebug", content.contains("assembleDebug"))
        assertTrue("Workflow must run testDebugUnitTest", content.contains("testDebugUnitTest"))
        assertTrue("Workflow must upload test report artifact", content.contains("upload-artifact"))
        assertFalse("Workflow must NOT reference any GitHub secrets", content.contains("secrets."))

        // Verify Gradle wrapper files and README exist
        val gradlew = listOf(File("gradlew"), File("../gradlew")).firstOrNull { it.exists() }
        val wrapperJar = listOf(File("gradle/wrapper/gradle-wrapper.jar"), File("../gradle/wrapper/gradle-wrapper.jar")).firstOrNull { it.exists() }
        val readme = listOf(File("README.md"), File("../README.md")).firstOrNull { it.exists() }
        assertNotNull("gradlew must exist", gradlew)
        assertTrue("gradlew must be executable", gradlew!!.canExecute())
        assertNotNull("gradle-wrapper.jar must exist", wrapperJar)
        assertNotNull("README.md must exist", readme)
        assertTrue("README must document version bump", readme!!.readText().contains("MATGARI_VERSION_CODE"))
    }
}
