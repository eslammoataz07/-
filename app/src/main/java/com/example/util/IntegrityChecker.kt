package com.example.util

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.AuditLogEntity
import com.example.data.model.CustomerLedgerEntryEntity
import com.example.data.model.CustomerLedgerType
import com.example.data.model.FinancialTransactionEntity
import com.example.data.model.StockMovementEntity
import com.example.data.model.StockMovementType
import com.example.data.model.SupplierLedgerEntryEntity
import com.example.data.model.SupplierLedgerType
import com.example.data.model.SyncConflictEntity
import com.example.data.model.TransactionType
import com.example.data.model.UserEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

enum class IntegrityEntityType(val labelAr: String) {
    CUSTOMER("عميل"),
    SUPPLIER("مورد"),
    ACCOUNT("حساب خزينة"),
    PRODUCT("صنف مخزون"),
    DAMAGED_PRODUCT("رصيد تالف")
}

data class IntegrityDiscrepancy(
    val type: IntegrityEntityType,
    val entityId: String,
    val entityName: String,
    val storedValue: Double,
    val movementsSum: Double,
    val difference: Double
)

data class DuplicateVoidRecord(
    val tableName: String,
    val referenceId: String,
    val referenceNumber: String,
    val productId: String? = null,
    val productName: String? = null,
    val actualCount: Int,
    val expectedCount: Int,
    val isPurchase: Boolean
)

/**
 * فاحص سلامة الأرصدة والمخزون (المرحلة ب):
 * يقارن الأرصدة المخزّنة في جداول العملاء والموردين والخزائن والأصناف بمجموع الحركات الفعلي
 * عبر استعلامات SQL مجمّعة، مع إمكانية تسوية الفروق بإضافة قيود ADJUSTMENT دون تغيير الرصيد المخزّن.
 */
class IntegrityChecker(private val db: AppDatabase) {

    suspend fun checkAll(): List<IntegrityDiscrepancy> = withContext(Dispatchers.IO) {
        val sqliteDb = db.openHelper.readableDatabase
        val discrepancies = mutableListOf<IntegrityDiscrepancy>()

        // 1. Customers: customers.balance vs SUM(debit - credit) in customer_ledger
        sqliteDb.query(
            """
            SELECT id, name, balance, movementsSum FROM (
                SELECT c.id AS id,
                       c.name AS name,
                       c.balance AS balance,
                       COALESCE(SUM(l.debit - l.credit), 0.0) AS movementsSum
                FROM customers c
                LEFT JOIN customer_ledger l ON l.customerId = c.id
                GROUP BY c.id
            )
            WHERE ABS(balance - movementsSum) > $MONEY_TOLERANCE
            ORDER BY name ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                val stored = c.getDouble(2)
                val sum = c.getDouble(3)
                discrepancies.add(
                    IntegrityDiscrepancy(
                        type = IntegrityEntityType.CUSTOMER,
                        entityId = c.getString(0),
                        entityName = c.getString(1),
                        storedValue = round2(stored),
                        movementsSum = round2(sum),
                        difference = round2(stored - sum)
                    )
                )
            }
        }

        // 2. Suppliers: suppliers.balance vs SUM(debit - credit) in supplier_ledger
        sqliteDb.query(
            """
            SELECT id, name, balance, movementsSum FROM (
                SELECT s.id AS id,
                       s.name AS name,
                       s.balance AS balance,
                       COALESCE(SUM(l.debit - l.credit), 0.0) AS movementsSum
                FROM suppliers s
                LEFT JOIN supplier_ledger l ON l.supplierId = s.id
                GROUP BY s.id
            )
            WHERE ABS(balance - movementsSum) > $MONEY_TOLERANCE
            ORDER BY name ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                val stored = c.getDouble(2)
                val sum = c.getDouble(3)
                discrepancies.add(
                    IntegrityDiscrepancy(
                        type = IntegrityEntityType.SUPPLIER,
                        entityId = c.getString(0),
                        entityName = c.getString(1),
                        storedValue = round2(stored),
                        movementsSum = round2(sum),
                        difference = round2(stored - sum)
                    )
                )
            }
        }

        // 3. Accounts: accounts.balance vs signed sum of financial_transactions
        sqliteDb.query(
            """
            SELECT id, name, balance, movementsSum FROM (
                SELECT a.id AS id,
                       a.name AS name,
                       a.balance AS balance,
                       COALESCE(SUM(
                           CASE t.type
                               WHEN 'INCOME' THEN t.amount
                               WHEN 'SALE_PAYMENT' THEN t.amount
                               WHEN 'CUSTOMER_PAYMENT' THEN t.amount
                               WHEN 'PURCHASE_RETURN_COLLECT' THEN t.amount
                               WHEN 'TRANSFER_IN' THEN t.amount
                               WHEN 'PERSONAL_DEPOSIT' THEN t.amount
                               WHEN 'INITIAL_BALANCE' THEN t.amount
                               WHEN 'ADJUSTMENT' THEN t.amount
                               WHEN 'EXPENSE' THEN -t.amount
                               WHEN 'PURCHASE_PAYMENT' THEN -t.amount
                               WHEN 'SUPPLIER_PAYMENT' THEN -t.amount
                               WHEN 'SALE_RETURN_REFUND' THEN -t.amount
                               WHEN 'TRANSFER_OUT' THEN -t.amount
                               WHEN 'PERSONAL_WITHDRAWAL' THEN -t.amount
                               WHEN 'CUSTOMER_CREDIT_PAYOUT' THEN -t.amount
                               ELSE 0.0
                           END
                       ), 0.0) AS movementsSum
                FROM accounts a
                LEFT JOIN financial_transactions t ON t.accountId = a.id
                GROUP BY a.id
            )
            WHERE ABS(balance - movementsSum) > $MONEY_TOLERANCE
            ORDER BY name ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                val stored = c.getDouble(2)
                val sum = c.getDouble(3)
                discrepancies.add(
                    IntegrityDiscrepancy(
                        type = IntegrityEntityType.ACCOUNT,
                        entityId = c.getString(0),
                        entityName = c.getString(1),
                        storedValue = round2(stored),
                        movementsSum = round2(sum),
                        difference = round2(stored - sum)
                    )
                )
            }
        }

        // 4. Products (non-SERVICE): products.currentStock vs SUM(quantityChange) in stock_movements
        sqliteDb.query(
            """
            SELECT id, name, currentStock, movementsSum FROM (
                SELECT p.id AS id,
                       p.name AS name,
                       p.currentStock AS currentStock,
                       COALESCE(SUM(m.quantityChange), 0.0) AS movementsSum
                FROM products p
                LEFT JOIN stock_movements m ON m.productId = p.id
                WHERE p.itemType != 'SERVICE'
                GROUP BY p.id
            )
            WHERE ABS(currentStock - movementsSum) > $STOCK_TOLERANCE
            ORDER BY name ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                val stored = c.getDouble(2)
                val sum = c.getDouble(3)
                discrepancies.add(
                    IntegrityDiscrepancy(
                        type = IntegrityEntityType.PRODUCT,
                        entityId = c.getString(0),
                        entityName = c.getString(1),
                        storedValue = stored,
                        movementsSum = sum,
                        difference = stored - sum
                    )
                )
            }
        }

        // 5. Damaged stock ledger: raw balance must not be negative (SUM(DAMAGE) - SUM(RESTORE) - SUM(WRITE_OFF) >= 0)
        sqliteDb.query(
            """
            SELECT p.id, p.name, COALESCE(SUM(
                CASE d.kind
                    WHEN 'DAMAGE' THEN d.quantity
                    WHEN 'RESTORE' THEN -d.quantity
                    WHEN 'WRITE_OFF' THEN -d.quantity
                    ELSE 0.0
                END
            ), 0.0) AS rawDamaged
            FROM damaged_stock_entries d
            LEFT JOIN products p ON p.id = d.productId
            GROUP BY d.productId
            HAVING rawDamaged < -$STOCK_TOLERANCE
            ORDER BY p.name ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                val raw = c.getDouble(2)
                discrepancies.add(
                    IntegrityDiscrepancy(
                        type = IntegrityEntityType.DAMAGED_PRODUCT,
                        entityId = c.getString(0) ?: "",
                        entityName = c.getString(1) ?: "صنف غير معروف",
                        storedValue = 0.0,
                        movementsSum = raw,
                        difference = -raw
                    )
                )
            }
        }

        discrepancies
    }

    /**
     * يضيف قيود تسوية (ADJUSTMENT) لتتطابق مجاميع الحركات مع الأرصدة المخزّنة
     * دون تغيير أي رصيد مخزّن في جداول العملاء أو الموردين أو الخزائن أو الأصناف،
     * ويسجّل العملية في سجل التدقيق (AuditLog).
     */
    suspend fun reconcileDiscrepancies(
        discrepancies: List<IntegrityDiscrepancy>,
        actor: UserEntity
    ): Int = withContext(Dispatchers.IO) {
        if (discrepancies.isEmpty()) return@withContext 0
        var appliedCount = 0
        val now = System.currentTimeMillis()

        db.withTransaction {
            for (d in discrepancies) {
                val diff = d.difference
                when (d.type) {
                    IntegrityEntityType.CUSTOMER -> {
                        if (abs(diff) <= MONEY_TOLERANCE) continue
                        val debit = if (diff > 0) round2(diff) else 0.0
                        val credit = if (diff < 0) round2(-diff) else 0.0
                        db.customerLedgerDao().insertEntry(
                            CustomerLedgerEntryEntity(
                                customerId = d.entityId,
                                date = now,
                                type = CustomerLedgerType.ADJUSTMENT.name,
                                refNumber = SYNC_ADJUSTMENT_REF,
                                debit = debit,
                                credit = credit,
                                runningBalance = d.storedValue,
                                userId = actor.id,
                                notes = SYNC_ADJUSTMENT_NOTE
                            )
                        )
                        appliedCount++
                    }

                    IntegrityEntityType.SUPPLIER -> {
                        if (abs(diff) <= MONEY_TOLERANCE) continue
                        val debit = if (diff > 0) round2(diff) else 0.0
                        val credit = if (diff < 0) round2(-diff) else 0.0
                        db.supplierLedgerDao().insertEntry(
                            SupplierLedgerEntryEntity(
                                supplierId = d.entityId,
                                date = now,
                                type = SupplierLedgerType.ADJUSTMENT.name,
                                refNumber = SYNC_ADJUSTMENT_REF,
                                debit = debit,
                                credit = credit,
                                runningBalance = d.storedValue,
                                userId = actor.id,
                                notes = SYNC_ADJUSTMENT_NOTE
                            )
                        )
                        appliedCount++
                    }

                    IntegrityEntityType.ACCOUNT -> {
                        if (abs(diff) <= MONEY_TOLERANCE) continue
                        db.accountDao().insertTransaction(
                            FinancialTransactionEntity(
                                accountId = d.entityId,
                                type = TransactionType.ADJUSTMENT.name,
                                amount = round2(diff),
                                referenceNumber = SYNC_ADJUSTMENT_REF,
                                category = "تسوية مزامنة",
                                notes = SYNC_ADJUSTMENT_NOTE,
                                userId = actor.id,
                                date = now
                            )
                        )
                        appliedCount++
                    }

                    IntegrityEntityType.PRODUCT -> {
                        if (abs(diff) <= STOCK_TOLERANCE) continue
                        val movType = if (diff > 0) {
                            StockMovementType.ADJUSTMENT_INCREASE.name
                        } else {
                            StockMovementType.ADJUSTMENT_DECREASE.name
                        }
                        db.stockMovementDao().insertMovement(
                            StockMovementEntity(
                                productId = d.entityId,
                                productName = d.entityName,
                                type = movType,
                                quantityChange = diff,
                                remainingStockAfter = d.storedValue,
                                referenceNumber = SYNC_ADJUSTMENT_REF,
                                notes = SYNC_ADJUSTMENT_NOTE,
                                userId = actor.id,
                                date = now
                            )
                        )
                        appliedCount++
                    }

                    IntegrityEntityType.DAMAGED_PRODUCT -> {
                        // Damaged stock overdraw requires manual manager review; never auto-fabricate entries.
                    }
                }
            }

            if (appliedCount > 0) {
                val summary = discrepancies.joinToString("؛ ") { d ->
                    "${d.type.labelAr} (${d.entityName}): فرق ${formatNum(d.difference, d.type == IntegrityEntityType.PRODUCT || d.type == IntegrityEntityType.DAMAGED_PRODUCT)}"
                }
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = actor.id,
                        userName = actor.fullName,
                        action = "تسوية فروق سلامة الأرصدة",
                        details = "تمت إضافة $appliedCount قيد تسوية ($SYNC_ADJUSTMENT_NOTE) دون تعديل الأرصدة المخزّنة: $summary",
                        timestamp = now
                    )
                )
            }
        }
        appliedCount
    }

    /**
     * فحص قراءة فقط (Read-only) لرصد حركات الإلغاء القديمة المكررة قبل المعرّفات الثابتة.
     * لا يحذف أو يعدّل أي سجل مالي أو مخزني تلقائياً.
     */
    suspend fun detectDuplicateVoidRecords(): List<DuplicateVoidRecord> = withContext(Dispatchers.IO) {
        queryDuplicateVoidRecords()
    }

    private fun queryDuplicateVoidRecords(): List<DuplicateVoidRecord> {
        val sqliteDb = db.openHelper.readableDatabase
        val results = mutableListOf<DuplicateVoidRecord>()

        // 1. stock_movements for VOID-INV-* (compare against sale_items + sale_item_materials count)
        sqliteDb.query(
            """
            SELECT m.referenceId,
                   m.productId,
                   MAX(m.productName),
                   m.referenceNumber,
                   COUNT(*) AS actualCount,
                   (
                       SELECT COUNT(*) FROM sale_items si
                       WHERE si.saleId = m.referenceId
                         AND si.productId = m.productId
                         AND si.itemType IN ('PRODUCT', 'MATERIAL')
                   ) + (
                       SELECT COUNT(*) FROM sale_item_materials sim
                       WHERE sim.saleId = m.referenceId
                         AND sim.materialId = m.productId
                   ) AS expectedCount
            FROM stock_movements m
            WHERE m.referenceId IS NOT NULL
              AND m.referenceId != ''
              AND m.type = 'ADJUSTMENT_INCREASE'
              AND m.referenceNumber LIKE 'VOID-INV-%'
            GROUP BY m.referenceId, m.productId, m.referenceNumber
            HAVING COUNT(*) > CASE WHEN expectedCount > 0 THEN expectedCount ELSE 1 END
            ORDER BY m.referenceNumber ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                val expected = c.getInt(5).let { if (it > 0) it else 1 }
                results.add(
                    DuplicateVoidRecord(
                        tableName = "stock_movements",
                        referenceId = c.getString(0),
                        productId = c.getString(1),
                        productName = c.getString(2),
                        referenceNumber = c.getString(3),
                        actualCount = c.getInt(4),
                        expectedCount = expected,
                        isPurchase = false
                    )
                )
            }
        }

        // 2. stock_movements for VOID-PO-* (compare against purchase_items count)
        sqliteDb.query(
            """
            SELECT m.referenceId,
                   m.productId,
                   MAX(m.productName),
                   m.referenceNumber,
                   COUNT(*) AS actualCount,
                   (
                       SELECT COUNT(*) FROM purchase_items pi
                       WHERE pi.purchaseId = m.referenceId
                         AND pi.productId = m.productId
                   ) AS expectedCount
            FROM stock_movements m
            WHERE m.referenceId IS NOT NULL
              AND m.referenceId != ''
              AND m.type = 'ADJUSTMENT_DECREASE'
              AND m.referenceNumber LIKE 'VOID-PO-%'
            GROUP BY m.referenceId, m.productId, m.referenceNumber
            HAVING COUNT(*) > CASE WHEN expectedCount > 0 THEN expectedCount ELSE 1 END
            ORDER BY m.referenceNumber ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                val expected = c.getInt(5).let { if (it > 0) it else 1 }
                results.add(
                    DuplicateVoidRecord(
                        tableName = "stock_movements",
                        referenceId = c.getString(0),
                        productId = c.getString(1),
                        productName = c.getString(2),
                        referenceNumber = c.getString(3),
                        actualCount = c.getInt(4),
                        expectedCount = expected,
                        isPurchase = true
                    )
                )
            }
        }

        // 3. financial_transactions for VOID-INV-* (supports split SALE_PAYMENT)
        sqliteDb.query(
            """
            SELECT t.referenceId,
                   t.referenceNumber,
                   COUNT(*) AS actualCount,
                   (
                       SELECT COUNT(*) FROM financial_transactions pt
                       WHERE pt.referenceId = t.referenceId
                         AND pt.type = 'SALE_PAYMENT'
                   ) AS payCount
            FROM financial_transactions t
            WHERE t.referenceId IS NOT NULL
              AND t.referenceId != ''
              AND t.type = 'ADJUSTMENT'
              AND t.category = 'إلغاء مبيعات'
              AND t.referenceNumber LIKE 'VOID-INV-%'
            GROUP BY t.referenceId, t.referenceNumber
            HAVING COUNT(*) > CASE WHEN payCount > 0 THEN payCount ELSE 1 END
            ORDER BY t.referenceNumber ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                val expected = c.getInt(3).let { if (it > 0) it else 1 }
                results.add(
                    DuplicateVoidRecord(
                        tableName = "financial_transactions",
                        referenceId = c.getString(0),
                        referenceNumber = c.getString(1),
                        actualCount = c.getInt(2),
                        expectedCount = expected,
                        isPurchase = false
                    )
                )
            }
        }

        // 4. financial_transactions for VOID-PO-*
        sqliteDb.query(
            """
            SELECT t.referenceId,
                   t.referenceNumber,
                   COUNT(*) AS actualCount
            FROM financial_transactions t
            WHERE t.referenceId IS NOT NULL
              AND t.referenceId != ''
              AND t.type = 'ADJUSTMENT'
              AND t.category = 'إلغاء مشتريات'
              AND t.referenceNumber LIKE 'VOID-PO-%'
            GROUP BY t.referenceId, t.referenceNumber
            HAVING COUNT(*) > 1
            ORDER BY t.referenceNumber ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                results.add(
                    DuplicateVoidRecord(
                        tableName = "financial_transactions",
                        referenceId = c.getString(0),
                        referenceNumber = c.getString(1),
                        actualCount = c.getInt(2),
                        expectedCount = 1,
                        isPurchase = true
                    )
                )
            }
        }

        // 5. customer_ledger VOID entries for VOID-INV-*
        sqliteDb.query(
            """
            SELECT l.refId,
                   l.refNumber,
                   COUNT(*) AS actualCount
            FROM customer_ledger l
            WHERE l.refId IS NOT NULL
              AND l.refId != ''
              AND l.type = 'VOID'
              AND l.refNumber LIKE 'VOID-INV-%'
            GROUP BY l.refId, l.refNumber
            HAVING COUNT(*) > 1
            ORDER BY l.refNumber ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                results.add(
                    DuplicateVoidRecord(
                        tableName = "customer_ledger",
                        referenceId = c.getString(0),
                        referenceNumber = c.getString(1),
                        actualCount = c.getInt(2),
                        expectedCount = 1,
                        isPurchase = false
                    )
                )
            }
        }

        // 6. supplier_ledger VOID entries for VOID-PO-*
        sqliteDb.query(
            """
            SELECT l.refId,
                   l.refNumber,
                   COUNT(*) AS actualCount
            FROM supplier_ledger l
            WHERE l.refId IS NOT NULL
              AND l.refId != ''
              AND l.type = 'VOID'
              AND l.refNumber LIKE 'VOID-PO-%'
            GROUP BY l.refId, l.refNumber
            HAVING COUNT(*) > 1
            ORDER BY l.refNumber ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                results.add(
                    DuplicateVoidRecord(
                        tableName = "supplier_ledger",
                        referenceId = c.getString(0),
                        referenceNumber = c.getString(1),
                        actualCount = c.getInt(2),
                        expectedCount = 1,
                        isPurchase = true
                    )
                )
            }
        }

        return results
    }

    /**
     * يسجّل أي حركات إلغاء قديمة مكررة كتنبيه ظاهر للمدير في sync_conflicts
     * دون حذف أو تعديل أي بيانات تلقائياً. لا يعيد فتح تعارض تم حله يدوياً.
     */
    suspend fun recordDuplicateVoidConflicts(now: Long = System.currentTimeMillis()): Int {
        val duplicates = queryDuplicateVoidRecords()
        if (duplicates.isEmpty()) return 0
        for (d in duplicates) {
            val tableLabel = when (d.tableName) {
                "stock_movements" -> "حركات المخزون"
                "financial_transactions" -> "حركات الخزينة"
                "customer_ledger" -> "كشف حساب العميل"
                "supplier_ledger" -> "كشف حساب المورد"
                else -> d.tableName
            }
            val docLabel = if (d.isPurchase) "فاتورة شراء" else "فاتورة بيع"
            val itemPart = if (!d.productName.isNullOrBlank()) " للصنف «${d.productName}»" else ""
            val suffix = if (d.productId != null) ":${d.productId}" else ""
            val conflictId = "${SyncConflictEntity.TYPE_DUPLICATE_VOID_RECORDS}:${d.tableName}:${d.referenceId}$suffix"
            db.syncDao().insertConflictIgnore(
                SyncConflictEntity(
                    id = conflictId,
                    type = SyncConflictEntity.TYPE_DUPLICATE_VOID_RECORDS,
                    entityType = if (d.isPurchase) "purchases" else "sales",
                    entityId = d.referenceId,
                    titleAr = "حركات إلغاء مكررة في $tableLabel (${d.referenceNumber})",
                    detailsAr = "وُجدت ${d.actualCount} حركات إلغاء في $tableLabel$itemPart لـ $docLabel (${d.referenceNumber}) بدلاً من ${d.expectedCount} (غالباً من بيانات قديمة قبل التحديث). لم يتم حذف أو تعديل أي سجل تلقائياً — يرجى مراجعة الرصيد يدوياً.",
                    createdAt = now,
                    resolved = false
                )
            )
        }
        return duplicates.size
    }

    companion object {
        const val MONEY_TOLERANCE: Double = 0.01
        const val STOCK_TOLERANCE: Double = 0.0001
        const val SYNC_ADJUSTMENT_REF: String = "SYNC-ADJ"
        const val SYNC_ADJUSTMENT_NOTE: String = "تسوية لمزامنة الأجهزة"
        const val OLD_DATA_EXPLANATION_AR: String = "قد تنتج عن بيانات قديمة قبل تسجيل الحركات"

        fun formatReportAr(discrepancies: List<IntegrityDiscrepancy>, checkedAtMillis: Long = System.currentTimeMillis()): String {
            val df = SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.US)
            val sb = StringBuilder()
            sb.appendLine("تقرير فحص سلامة الأرصدة - متجري")
            sb.appendLine("التاريخ: ${df.format(Date(checkedAtMillis))}")
            if (discrepancies.isEmpty()) {
                sb.appendLine("النتيجة: سليم ✓ (لا توجد فروق)")
            } else {
                sb.appendLine("عدد الفروق: ${discrepancies.size}")
                sb.appendLine("ملاحظة: $OLD_DATA_EXPLANATION_AR")
                sb.appendLine("---")
                discrepancies.forEachIndexed { idx, d ->
                    val isStock = d.type == IntegrityEntityType.PRODUCT || d.type == IntegrityEntityType.DAMAGED_PRODUCT
                    sb.appendLine(
                        "${idx + 1}. [${d.type.labelAr}] ${d.entityName} | المخزّن: ${formatNum(d.storedValue, isStock)} | مجموع الحركات: ${formatNum(d.movementsSum, isStock)} | الفرق: ${formatNum(d.difference, isStock)}"
                    )
                }
            }
            return sb.toString().trim()
        }

        fun formatNum(value: Double, isStock: Boolean): String {
            return if (isStock) {
                if (abs(value - value.toLong().toDouble()) < 0.0001) {
                    value.toLong().toString()
                } else {
                    String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
                }
            } else {
                String.format(Locale.US, "%.2f", value)
            }
        }
    }
}
