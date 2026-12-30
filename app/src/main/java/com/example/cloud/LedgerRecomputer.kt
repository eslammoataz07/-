package com.example.cloud

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.IntegrityChecker
import com.example.util.IntegrityDiscrepancy
import com.example.util.IntegrityEntityType
import com.example.util.round2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.abs

data class AffectedEntities(
    val productIds: MutableSet<String> = linkedSetOf(),
    val customerIds: MutableSet<String> = linkedSetOf(),
    val supplierIds: MutableSet<String> = linkedSetOf(),
    val accountIds: MutableSet<String> = linkedSetOf(),
    val saleIds: MutableSet<String> = linkedSetOf(),
    val purchaseIds: MutableSet<String> = linkedSetOf(),
    val orderIds: MutableSet<String> = linkedSetOf()
) {
    fun isEmpty(): Boolean =
        productIds.isEmpty() && customerIds.isEmpty() && supplierIds.isEmpty() &&
            accountIds.isEmpty() && saleIds.isEmpty() && purchaseIds.isEmpty() && orderIds.isEmpty()
}

data class RecomputationReport(
    val productsUpdated: Int = 0,
    val customersUpdated: Int = 0,
    val suppliersUpdated: Int = 0,
    val accountsUpdated: Int = 0,
    val salesUpdated: Int = 0,
    val purchasesUpdated: Int = 0,
    val ordersUpdated: Int = 0,
    val conflictsDetected: Int = 0
)

/**
 * محرك إعادة حساب الأرصدة والمخزون والحقول المشتقة للفواتير من الحركات والأحداث فقط.
 *
 * القواعد الإلزامية:
 * 1. الأرصدة المشتقة = الرصيد الافتتاحي (OPENING / INITIAL_STOCK / INITIAL_BALANCE) + مجموع الحركات.
 * 2. لا يثق بـ `remainingStockAfter` أو `runningBalance` القادمة من جهاز آخر — يعيد حسابها زمنياً محلياً.
 * 3. الحقول المتغيرة على `sales` (`status`, `returnedAmount`, `refundedCash`, `debtOffsetAmount`,
 *    `creditIssued`, `paidAmount`, `remainingAmount`) تُشتق من `returns` و `customer_ledger` وأحداث `SALE_VOID`.
 * 4. قاعدة حتمية عند تعارض `(VOID على جهاز أ + مرتجع على جهاز ب لنفس الفاتورة)`:
 *    - لا يُفقد أي حدث (تبقى سجلات المرتجع وحركاته محفوظة).
 *    - `status = VOIDED` (الإلغاء يحسم حالة الفاتورة حتمياً على كل الأجهزة).
 *    - يُسجّل تنبيه تعارض مرئي من نوع `SALE_VOID_RETURN_CONFLICT` ليراجعه المدير ويضغط «تم».
 * 5. المخزون السالب وتجاوز حد الائتمان وبيع صنف محذوف تُسجّل في `sync_conflicts` دون حذف أي سجل بصمت.
 */
class LedgerRecomputer(private val db: AppDatabase) {

    /**
     * عند تفعيل المزامنة لأول مرة على الجهاز الأساسي:
     * يضمن وجود قيود رصيد افتتاحي (`INITIAL_STOCK` / `INITIAL_BALANCE` / `OPENING`) لكل صنف وخزينة وعميل ومورد
     * له رصيد مخزّن غير مغطّى بحركات حالية، بحيث يعطي مجموع الحركات نفس الرصيد بالضبط على كل الأجهزة الجديدة.
     */
    suspend fun ensureOpeningMovementsForPrimary(
        actor: UserEntity? = null
    ): Int = withContext(Dispatchers.IO) {
        val discrepancies = IntegrityChecker(db).checkAll()
        if (discrepancies.isEmpty()) return@withContext 0

        val now = System.currentTimeMillis()
        val actorId = actor?.id ?: ""
        var created = 0

        db.withTransaction {
            for (d in discrepancies) {
                val diff = d.difference
                when (d.type) {
                    IntegrityEntityType.PRODUCT -> {
                        if (abs(diff) <= IntegrityChecker.STOCK_TOLERANCE) continue
                        db.stockMovementDao().insertMovement(
                            StockMovementEntity(
                                id = "opening_stock_${d.entityId}",
                                productId = d.entityId,
                                productName = d.entityName,
                                type = StockMovementType.INITIAL_STOCK.name,
                                quantityChange = diff,
                                remainingStockAfter = d.storedValue,
                                referenceNumber = "OPENING",
                                notes = "رصيد مخزون افتتاحي قبل تفعيل المزامنة",
                                userId = actorId,
                                date = 1L // أقدم طابع زمني ليسبق كل الحركات
                            )
                        )
                        created++
                    }

                    IntegrityEntityType.ACCOUNT -> {
                        if (abs(diff) <= IntegrityChecker.MONEY_TOLERANCE) continue
                        db.accountDao().insertTransaction(
                            FinancialTransactionEntity(
                                id = "opening_acc_${d.entityId}",
                                accountId = d.entityId,
                                type = TransactionType.INITIAL_BALANCE.name,
                                amount = round2(diff),
                                referenceNumber = "OPENING",
                                category = "رصيد افتتاحي",
                                notes = "رصيد خزينة افتتاحي قبل تفعيل المزامنة",
                                userId = actorId,
                                date = 1L
                            )
                        )
                        created++
                    }

                    IntegrityEntityType.CUSTOMER -> {
                        if (abs(diff) <= IntegrityChecker.MONEY_TOLERANCE) continue
                        db.customerLedgerDao().insertEntry(
                            CustomerLedgerEntryEntity(
                                id = "opening_cust_${d.entityId}",
                                customerId = d.entityId,
                                date = 1L,
                                type = CustomerLedgerType.OPENING.name,
                                refNumber = "OPENING",
                                debit = if (diff > 0) round2(diff) else 0.0,
                                credit = if (diff < 0) round2(-diff) else 0.0,
                                runningBalance = d.storedValue,
                                userId = actorId,
                                notes = "رصيد عميل افتتاحي قبل تفعيل المزامنة"
                            )
                        )
                        created++
                    }

                    IntegrityEntityType.SUPPLIER -> {
                        if (abs(diff) <= IntegrityChecker.MONEY_TOLERANCE) continue
                        db.supplierLedgerDao().insertEntry(
                            SupplierLedgerEntryEntity(
                                id = "opening_supp_${d.entityId}",
                                supplierId = d.entityId,
                                date = 1L,
                                type = SupplierLedgerType.OPENING.name,
                                refNumber = "OPENING",
                                debit = if (diff > 0) round2(diff) else 0.0,
                                credit = if (diff < 0) round2(-diff) else 0.0,
                                runningBalance = d.storedValue,
                                userId = actorId,
                                notes = "رصيد مورد افتتاحي قبل تفعيل المزامنة"
                            )
                        )
                        created++
                    }

                    IntegrityEntityType.DAMAGED_PRODUCT -> {
                        // Opening movements only apply to sellable stock/balances
                    }
                }
            }
            if (created > 0) {
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = actorId,
                        userName = actor?.fullName ?: "النظام",
                        action = "إنشاء قيود افتتاحية للمزامنة",
                        details = "تم إنشاء $created قيد رصيد افتتاحي لضمان تطابق الأرصدة والمخزون عبر الأجهزة",
                        timestamp = now
                    )
                )
            }
        }
        created
    }

    /**
     * إعادة حساب الكيانات المتأثرة فقط داخل Transaction واحدة في Room (مع تفعيل `applyingRemote = 1`).
     */
    suspend fun recomputeAffected(
        affected: AffectedEntities,
        setApplyingRemoteFlag: Boolean = true
    ): RecomputationReport = withContext(Dispatchers.IO) {
        if (affected.isEmpty()) return@withContext RecomputationReport()
        db.withTransaction {
            if (setApplyingRemoteFlag) db.syncDao().setApplyingRemote(true)
            try {
                recomputeInternal(affected)
            } finally {
                if (setApplyingRemoteFlag) db.syncDao().setApplyingRemote(false)
            }
        }
    }

    /**
     * يُستدعى داخل معاملة Room قائمة بالفعل لضمان ذرية تطبيق المقطع + إعادة الحساب + تقديم المؤشر.
     */
    internal suspend fun recomputeAffectedInCurrentTransaction(
        affected: AffectedEntities
    ): RecomputationReport {
        if (affected.isEmpty()) return RecomputationReport()
        return recomputeInternal(affected)
    }

    /**
     * إعادة حساب شاملة لكل الكيانات في قاعدة البيانات (لزر «إعادة الحساب» وفحص التطابق).
     */
    suspend fun recomputeAll(
        setApplyingRemoteFlag: Boolean = true
    ): RecomputationReport = withContext(Dispatchers.IO) {
        db.withTransaction {
            if (setApplyingRemoteFlag) db.syncDao().setApplyingRemote(true)
            try {
                recomputeAllInCurrentTransaction()
            } finally {
                if (setApplyingRemoteFlag) db.syncDao().setApplyingRemote(false)
            }
        }
    }

    /**
     * يُستدعى داخل معاملة Room قائمة بالفعل (مثل الانضمام الذري للجهاز الثانوي) دون فتح معاملة أو خيط جديد.
     */
    internal suspend fun recomputeAllInCurrentTransaction(): RecomputationReport {
        val sqliteDb = db.openHelper.writableDatabase
        val all = AffectedEntities()
        sqliteDb.query("SELECT id FROM products").use { c -> while (c.moveToNext()) all.productIds.add(c.getString(0)) }
        sqliteDb.query("SELECT id FROM customers").use { c -> while (c.moveToNext()) all.customerIds.add(c.getString(0)) }
        sqliteDb.query("SELECT id FROM suppliers").use { c -> while (c.moveToNext()) all.supplierIds.add(c.getString(0)) }
        sqliteDb.query("SELECT id FROM accounts").use { c -> while (c.moveToNext()) all.accountIds.add(c.getString(0)) }
        sqliteDb.query("SELECT id FROM sales").use { c -> while (c.moveToNext()) all.saleIds.add(c.getString(0)) }
        sqliteDb.query("SELECT id FROM purchases").use { c -> while (c.moveToNext()) all.purchaseIds.add(c.getString(0)) }
        sqliteDb.query("SELECT id FROM orders").use { c -> while (c.moveToNext()) all.orderIds.add(c.getString(0)) }
        return recomputeInternal(all)
    }

    suspend fun verifyConsistency(): List<IntegrityDiscrepancy> = IntegrityChecker(db).checkAll()

    private suspend fun recomputeInternal(affected: AffectedEntities): RecomputationReport {
        val sqliteDb = db.openHelper.writableDatabase
        val now = System.currentTimeMillis()
        var productsUpdated = 0
        var customersUpdated = 0
        var suppliersUpdated = 0
        var accountsUpdated = 0
        var salesUpdated = 0
        var purchasesUpdated = 0
        var ordersUpdated = 0
        var conflictsDetected = 0

        // 0. Apply deterministic CUSTOMER_MERGE events so offline entries on merged customers remap cleanly
        val mergeEvents = db.syncDao().getEventsByType(SyncEventEntity.TYPE_CUSTOMER_MERGE)
        if (mergeEvents.isNotEmpty()) {
            val directMap = linkedMapOf<String, Pair<String, String>>() // sourceId -> (targetId, targetName)
            for (ev in mergeEvents.sortedWith(compareBy<SyncEventEntity> { it.hlc }.thenBy { it.createdAt }.thenBy { it.id })) {
                runCatching {
                    val p = JSONObject(ev.payloadJson)
                    val src = ev.targetId.trim()
                    val dst = p.optString("targetCustomerId", "").trim()
                    val dstName = p.optString("targetCustomerName", "").trim()
                    if (src.isNotBlank() && dst.isNotBlank() && src != dst) {
                        directMap[src] = dst to dstName
                    }
                }
            }
            fun resolveRoot(id: String): Pair<String, String>? {
                var cur = id
                var lastName = ""
                val visited = mutableSetOf(cur)
                while (true) {
                    val next = directMap[cur] ?: break
                    if (!visited.add(next.first)) break
                    cur = next.first
                    if (next.second.isNotBlank()) lastName = next.second
                }
                return if (cur == id) null else cur to lastName
            }
            for ((srcId, _) in directMap) {
                val resolved = resolveRoot(srcId) ?: continue
                val (targetId, fallbackName) = resolved
                val targetCustomer = db.customerDao().getCustomerById(targetId)
                val targetName = targetCustomer?.name?.takeIf { it.isNotBlank() } ?: fallbackName
                sqliteDb.execSQL(
                    "UPDATE sales SET customerId = ?, customerName = CASE WHEN ? != '' THEN ? ELSE customerName END WHERE customerId = ?",
                    arrayOf<Any>(targetId, targetName, targetName, srcId)
                )
                sqliteDb.execSQL(
                    "UPDATE returns SET entityId = ?, entityName = CASE WHEN ? != '' THEN ? ELSE entityName END WHERE entityId = ? AND type = 'SALE_RETURN'",
                    arrayOf<Any>(targetId, targetName, targetName, srcId)
                )
                sqliteDb.execSQL(
                    "UPDATE orders SET customerId = ? WHERE customerId = ?",
                    arrayOf<Any>(targetId, srcId)
                )
                sqliteDb.execSQL(
                    "UPDATE customer_ledger SET customerId = ? WHERE customerId = ?",
                    arrayOf<Any>(targetId, srcId)
                )
                sqliteDb.execSQL(
                    "UPDATE financial_transactions SET referenceId = ? WHERE referenceId = ? AND type IN ('CUSTOMER_PAYMENT', 'CUSTOMER_CREDIT_PAYOUT', 'ADJUSTMENT')",
                    arrayOf<Any>(targetId, srcId)
                )
                sqliteDb.execSQL(
                    "UPDATE customers SET isActive = 0, balance = 0.0 WHERE id = ?",
                    arrayOf<Any>(srcId)
                )
                affected.customerIds.add(srcId)
                affected.customerIds.add(targetId)
                sqliteDb.query("SELECT id FROM sales WHERE customerId = ?", arrayOf(targetId)).use { c ->
                    while (c.moveToNext()) affected.saleIds.add(c.getString(0))
                }
            }
        }

        // 0.5. Reconcile duplicate order delivery movements & detect double deposit refunds BEFORE customer/account recomputation
        conflictsDetected += reconcileOrdersPrePass(sqliteDb, affected, now)

        // 1. Products currentStock & stock_movements.remainingStockAfter
        for (productId in affected.productIds) {
            val product = db.productDao().getProductById(productId) ?: continue
            if (product.itemType == ItemType.SERVICE.name) continue

            val movements = mutableListOf<StockMoveRef>()
            sqliteDb.query(
                "SELECT id, quantityChange, type, referenceId, referenceNumber FROM stock_movements WHERE productId = ? ORDER BY date ASC, id ASC",
                arrayOf(productId)
            ).use { c ->
                while (c.moveToNext()) {
                    movements.add(
                        StockMoveRef(
                            id = c.getString(0),
                            qtyChange = c.getDouble(1),
                            type = c.getString(2).orEmpty(),
                            referenceId = c.getString(3),
                            referenceNumber = c.getString(4).orEmpty()
                        )
                    )
                }
            }
            var running = 0.0
            val negativeCausingMoves = mutableListOf<StockMoveRef>()
            for (move in movements) {
                running = com.example.util.UnitPolicy.roundQty(running + move.qtyChange)
                sqliteDb.execSQL(
                    "UPDATE stock_movements SET remainingStockAfter = ? WHERE id = ?",
                    arrayOf<Any>(running, move.id)
                )
                if (running < -0.0001 && move.qtyChange < -0.0001) {
                    negativeCausingMoves.add(move)
                }
            }
            sqliteDb.execSQL(
                "UPDATE products SET currentStock = ? WHERE id = ?",
                arrayOf<Any>(running, productId)
            )
            productsUpdated++

            // Detect negative stock conflict (never delete any sale!)
            val negConflictId = "${SyncConflictEntity.TYPE_NEGATIVE_STOCK}:$productId"
            if (running < -0.0001) {
                val causingRefs = LinkedHashSet<String>()
                for (move in negativeCausingMoves) {
                    val isSaleMove = move.type.startsWith("SALE", ignoreCase = true)
                    val formattedInv = if (isSaleMove && !move.referenceId.isNullOrBlank()) {
                        sqliteDb.query(
                            "SELECT invoiceNumber FROM sales WHERE id = ? LIMIT 1",
                            arrayOf(move.referenceId)
                        ).use { sc ->
                            if (sc.moveToFirst()) {
                                val invNum = sc.getLong(0)
                                if (invNum > 0L) com.example.util.InvoiceNumbering.format(invNum) else null
                            } else {
                                null
                            }
                        }
                    } else {
                        null
                    }
                    val label = when {
                        !formattedInv.isNullOrBlank() -> "فاتورة #$formattedInv"
                        isSaleMove && move.referenceNumber.isNotBlank() -> "فاتورة #${move.referenceNumber}"
                        move.referenceNumber.isNotBlank() -> "مرجع #${move.referenceNumber}"
                        !move.referenceId.isNullOrBlank() && isSaleMove -> "فاتورة (${move.referenceId.take(6)})"
                        else -> null
                    }
                    if (!label.isNullOrBlank()) {
                        causingRefs.add(label)
                    }
                }
                val invoicesPart = if (causingRefs.isNotEmpty()) {
                    val shown = causingRefs.take(8).joinToString("، ")
                    val extra = if (causingRefs.size > 8) " وغيرها (${causingRefs.size - 8})" else ""
                    " الفواتير المتسببة: $shown$extra."
                } else {
                    ""
                }
                db.syncDao().upsertConflict(
                    SyncConflictEntity(
                        id = negConflictId,
                        type = SyncConflictEntity.TYPE_NEGATIVE_STOCK,
                        entityType = SyncTableRegistry.TABLE_PRODUCTS,
                        entityId = productId,
                        titleAr = "مخزون سالب بعد دمج المزامنة: ${product.name}",
                        detailsAr = "أصبح رصيد الصنف «${product.name}» يساوي ${IntegrityChecker.formatNum(running, true)} بعد دمج عمليات الأجهزة.$invoicesPart لم تُحذف أي فاتورة — يرجى مراجعة الجرد الفعلي وتسوية الفرق.",
                        createdAt = now,
                        resolved = false
                    )
                )
                conflictsDetected++
            }

            // Detect damaged stock ledger overdraw conflict across devices (never delete any event!)
            var damagedRunning = 0.0
            var minDamagedRunning = 0.0
            sqliteDb.query(
                "SELECT kind, quantity FROM damaged_stock_entries WHERE productId = ? ORDER BY createdAt ASC, id ASC",
                arrayOf(productId)
            ).use { dc ->
                while (dc.moveToNext()) {
                    val dKind = dc.getString(0)
                    val dQty = dc.getDouble(1)
                    val delta = when (dKind) {
                        DamagedStockKind.DAMAGE.name -> dQty
                        DamagedStockKind.RESTORE.name, DamagedStockKind.WRITE_OFF.name -> -dQty
                        else -> 0.0
                    }
                    damagedRunning = com.example.util.UnitPolicy.roundQty(damagedRunning + delta)
                    if (damagedRunning < minDamagedRunning) minDamagedRunning = damagedRunning
                }
            }
            if (minDamagedRunning < -0.0001 || damagedRunning < -0.0001) {
                val damagedConflictId = "${SyncConflictEntity.TYPE_DAMAGED_STOCK_OVERDRAW}:$productId"
                db.syncDao().upsertConflict(
                    SyncConflictEntity(
                        id = damagedConflictId,
                        type = SyncConflictEntity.TYPE_DAMAGED_STOCK_OVERDRAW,
                        entityType = SyncTableRegistry.TABLE_DAMAGED_STOCK_ENTRIES,
                        entityId = productId,
                        titleAr = "تجاوز رصيد التالف بعد المزامنة: ${product.name}",
                        detailsAr = "تجاوزت عمليات الإعادة أو الإعدام رصيد التالف المتاح للصنف «${product.name}» (أدنى رصيد محسوب: ${IntegrityChecker.formatNum(minDamagedRunning, true)}). لم يُحذف أي سجل — يرجى المراجعة وتسوية الرصيد التالف.",
                        createdAt = now,
                        resolved = false
                    )
                )
                conflictsDetected++
            }
        }

        // 2. Customers balance & customer_ledger.runningBalance
        for (customerId in affected.customerIds) {
            val customer = db.customerDao().getCustomerById(customerId) ?: continue
            val entries = mutableListOf<Triple<String, Double, Double>>()
            sqliteDb.query(
                "SELECT id, debit, credit FROM customer_ledger WHERE customerId = ? ORDER BY date ASC, id ASC",
                arrayOf(customerId)
            ).use { c ->
                while (c.moveToNext()) {
                    entries.add(Triple(c.getString(0), c.getDouble(1), c.getDouble(2)))
                }
            }
            var running = 0.0
            for ((entryId, debit, credit) in entries) {
                running = round2(running + debit - credit)
                sqliteDb.execSQL(
                    "UPDATE customer_ledger SET runningBalance = ? WHERE id = ?",
                    arrayOf<Any>(running, entryId)
                )
            }
            sqliteDb.execSQL(
                "UPDATE customers SET balance = ? WHERE id = ?",
                arrayOf<Any>(running, customerId)
            )
            customersUpdated++

            // Detect credit limit exceeded conflict
            if (customer.creditLimit > 0.0 && running > customer.creditLimit + 0.01) {
                db.syncDao().upsertConflict(
                    SyncConflictEntity(
                        id = "${SyncConflictEntity.TYPE_CREDIT_LIMIT_EXCEEDED}:$customerId",
                        type = SyncConflictEntity.TYPE_CREDIT_LIMIT_EXCEEDED,
                        entityType = SyncTableRegistry.TABLE_CUSTOMERS,
                        entityId = customerId,
                        titleAr = "تجاوز حد الائتمان بعد المزامنة: ${customer.name}",
                        detailsAr = "بلغ رصيد العميل «${customer.name}» مبلغ $running ج.م متجاوزاً حد الائتمان (${customer.creditLimit} ج.م) بعد دمج فواتير الأجهزة.",
                        createdAt = now,
                        resolved = false
                    )
                )
                conflictsDetected++
            }
        }

        // 3. Suppliers balance & supplier_ledger.runningBalance
        for (supplierId in affected.supplierIds) {
            val supplier = db.supplierDao().getSupplierById(supplierId) ?: continue
            val entries = mutableListOf<Triple<String, Double, Double>>()
            sqliteDb.query(
                "SELECT id, debit, credit FROM supplier_ledger WHERE supplierId = ? ORDER BY date ASC, id ASC",
                arrayOf(supplierId)
            ).use { c ->
                while (c.moveToNext()) {
                    entries.add(Triple(c.getString(0), c.getDouble(1), c.getDouble(2)))
                }
            }
            var running = 0.0
            for ((entryId, debit, credit) in entries) {
                running = round2(running + debit - credit)
                sqliteDb.execSQL(
                    "UPDATE supplier_ledger SET runningBalance = ? WHERE id = ?",
                    arrayOf<Any>(running, entryId)
                )
            }
            sqliteDb.execSQL(
                "UPDATE suppliers SET balance = ? WHERE id = ?",
                arrayOf<Any>(running, supplierId)
            )
            suppliersUpdated++
        }

        // 4. Accounts balance from signed financial_transactions
        for (accountId in affected.accountIds) {
            if (db.accountDao().getAccountById(accountId) == null) continue
            var derivedBalance = 0.0
            sqliteDb.query(
                """
                SELECT COALESCE(SUM(
                    CASE type
                        WHEN 'INCOME' THEN amount
                        WHEN 'SALE_PAYMENT' THEN amount
                        WHEN 'CUSTOMER_PAYMENT' THEN amount
                        WHEN 'PURCHASE_RETURN_COLLECT' THEN amount
                        WHEN 'TRANSFER_IN' THEN amount
                        WHEN 'PERSONAL_DEPOSIT' THEN amount
                        WHEN 'INITIAL_BALANCE' THEN amount
                        WHEN 'ADJUSTMENT' THEN amount
                        WHEN 'EXPENSE' THEN -amount
                        WHEN 'PURCHASE_PAYMENT' THEN -amount
                        WHEN 'SUPPLIER_PAYMENT' THEN -amount
                        WHEN 'SALE_RETURN_REFUND' THEN -amount
                        WHEN 'TRANSFER_OUT' THEN -amount
                        WHEN 'PERSONAL_WITHDRAWAL' THEN -amount
                        WHEN 'CUSTOMER_CREDIT_PAYOUT' THEN -amount
                        ELSE 0.0
                    END
                ), 0.0)
                FROM financial_transactions
                WHERE accountId = ?
                """.trimIndent(),
                arrayOf(accountId)
            ).use { c ->
                if (c.moveToFirst()) derivedBalance = round2(c.getDouble(0))
            }
            sqliteDb.execSQL(
                "UPDATE accounts SET balance = ? WHERE id = ?",
                arrayOf<Any>(derivedBalance, accountId)
            )
            accountsUpdated++
        }

        // 5. Sales derived mutable fields (returns + SALE_VOID events + FIFO customer payments)
        // Collect all sales for affected customers as well so FIFO payment distribution is exact!
        val allSalesToRecompute = LinkedHashSet<String>(affected.saleIds)
        for (customerId in affected.customerIds) {
            sqliteDb.query("SELECT id FROM sales WHERE customerId = ?", arrayOf(customerId)).use { c ->
                while (c.moveToNext()) allSalesToRecompute.add(c.getString(0))
            }
        }
        val voidedSaleIds = db.syncDao().getEventsByType(SyncEventEntity.TYPE_SALE_VOID)
            .map { it.targetId }
            .toSet()

        // Group customer payments by customerId for deterministic FIFO distribution
        val salesByCustomer = linkedMapOf<String, MutableList<SaleEntity>>()
        val standaloneSales = mutableListOf<SaleEntity>()
        val deletedProductTombstones = db.syncDao()
            .getTombstonesForTable(SyncTableRegistry.TABLE_PRODUCTS)
            .map { it.entityId }
            .toSet()

        for (saleId in allSalesToRecompute) {
            val sale = db.saleDao().getSaleById(saleId) ?: continue
            if (!sale.customerId.isNullOrBlank()) {
                salesByCustomer.getOrPut(sale.customerId) { mutableListOf() }.add(sale)
            } else {
                standaloneSales.add(sale)
            }
        }

        suspend fun recomputeSingleSale(sale: SaleEntity, fifoPaidExtra: Double, derivedDebtOffset: Double? = null) {
            val saleReturns = db.returnDao().getReturnsForInvoice(sale.id)
            val isVoided = sale.id in voidedSaleIds

            val totalReturned = round2(saleReturns.sumOf { it.totalAmount })
            val totalRefundedCash = round2(saleReturns.sumOf { it.cashRefunded })
            val totalDebtOffset = round2(derivedDebtOffset ?: saleReturns.sumOf { it.debtOffset })
            val totalCreditIssued = round2(saleReturns.sumOf { it.creditIssued })

            // Detect deterministic conflict: VOID on Device A + Return on Device B for the same sale!
            if (isVoided && saleReturns.isNotEmpty()) {
                db.syncDao().upsertConflict(
                    SyncConflictEntity(
                        id = "${SyncConflictEntity.TYPE_SALE_VOID_RETURN_CONFLICT}:${sale.id}",
                        type = SyncConflictEntity.TYPE_SALE_VOID_RETURN_CONFLICT,
                        entityType = SyncTableRegistry.TABLE_SALES,
                        entityId = sale.id,
                        titleAr = "تعارض إلغاء ومرتجع على فاتورة #${sale.invoiceNumber}",
                        detailsAr = "تم إلغاء الفاتورة #${sale.invoiceNumber} على جهاز وعمل ${saleReturns.size} مرتجع بقيمة $totalReturned ج.م على جهاز آخر دون اتصال. تم اعتماد حالة الفاتورة (ملغاة) مع حفظ كل سجلات المرتجع دون حذف — يرجى مراجعة المخزون والخزينة.",
                        createdAt = now,
                        resolved = false
                    )
                )
                conflictsDetected++
            }

            // Detect deleted product sold on another device
            val saleItems = db.saleDao().getItemsForSaleSync(sale.id)
            for (item in saleItems) {
                if (item.itemType == ItemType.PRODUCT.name) {
                    val prod = db.productDao().getProductById(item.productId)
                    if (prod == null || item.productId in deletedProductTombstones) {
                        db.syncDao().upsertConflict(
                            SyncConflictEntity(
                                id = "${SyncConflictEntity.TYPE_DELETED_PRODUCT_SOLD}:${sale.id}:${item.productId}",
                                type = SyncConflictEntity.TYPE_DELETED_PRODUCT_SOLD,
                                entityType = SyncTableRegistry.TABLE_SALES,
                                entityId = sale.id,
                                titleAr = "بيع صنف محذوف في فاتورة #${sale.invoiceNumber}",
                                detailsAr = "تتضمن الفاتورة #${sale.invoiceNumber} الصنف «${item.productName}» الذي تم حذفه على جهاز آخر. تم حفظ الفاتورة بالكامل — يرجى مراجعة الصنف.",
                                createdAt = now,
                                resolved = false
                            )
                        )
                        conflictsDetected++
                    }
                }
            }

            val derivedStatus = when {
                isVoided -> SaleStatus.VOIDED.name
                saleReturns.isEmpty() -> SaleStatus.COMPLETED.name
                else -> {
                    val allReturnedItems = db.returnDao().getReturnedItemsForInvoice(sale.id)
                    val returnById = saleReturns.associateBy { it.id }
                    for (sItem in saleItems) {
                        val matchingReturns = allReturnedItems.filter {
                            it.saleItemId == sItem.id || (it.saleItemId.isBlank() && it.productId == sItem.productId)
                        }
                        val totalRetQty = com.example.util.UnitPolicy.roundQty(matchingReturns.sumOf { it.quantity })
                        if (totalRetQty > sItem.quantity + 0.0001) {
                            val excessQty = com.example.util.UnitPolicy.roundQty(totalRetQty - sItem.quantity)
                            val totalRetAmount = com.example.util.sumMoney(
                                matchingReturns.map { ri ->
                                    if (ri.subtotal > 0.0) ri.subtotal else com.example.util.calcLineGross(ri.unitPrice, ri.quantity)
                                }
                            )
                            val soldAmount = if (sItem.subtotal > 0.0) {
                                round2(sItem.subtotal)
                            } else {
                                com.example.util.calcLineGross(sItem.unitPrice, sItem.quantity)
                            }
                            val excessAmount = round2(totalRetAmount - soldAmount).let {
                                if (it > 0.0) it else com.example.util.calcLineGross(sItem.unitPrice, excessQty)
                            }
                            val involvedReturnLabels = matchingReturns
                                .mapNotNull { returnById[it.returnId]?.returnNumber }
                                .distinct()
                                .sorted()
                                .joinToString("، ") { "#$it" }
                                .ifBlank { "${saleReturns.size} مرتجع" }
                            val excessAmountText = IntegrityChecker.formatNum(excessAmount, false)
                            val retQtyText = IntegrityChecker.formatNum(totalRetQty, true)
                            val soldQtyText = IntegrityChecker.formatNum(sItem.quantity, true)
                            val excessQtyText = IntegrityChecker.formatNum(excessQty, true)
                            db.syncDao().insertConflictIgnore(
                                SyncConflictEntity(
                                    id = "${SyncConflictEntity.TYPE_SALE_OVER_RETURN_CONFLICT}:${sItem.id}",
                                    type = SyncConflictEntity.TYPE_SALE_OVER_RETURN_CONFLICT,
                                    entityType = SyncTableRegistry.TABLE_SALES,
                                    entityId = sale.id,
                                    titleAr = "تعارض مرتجع زائد بفاتورة بيع #${sale.invoiceNumber}",
                                    detailsAr = "مجموع الكميات المرتجعة للصنف «${sItem.productName}» ($retQtyText) تجاوز الكمية المباعة ($soldQtyText) بزيادة $excessQtyText (مبلغ زائد: $excessAmountText ج.م) في الفاتورة #${sale.invoiceNumber} والمرتجعات ($involvedReturnLabels) بسبب مرتجعات متزامنة دون اتصال. تم الاحتفاظ بجميع المرتجعات دون حذف.",
                                    createdAt = now,
                                    resolved = false
                                )
                            )
                            conflictsDetected++
                        }
                    }
                    val isFullyReturned = saleItems.isNotEmpty() && saleItems.all { sItem ->
                        val retQty = allReturnedItems.filter {
                            it.saleItemId == sItem.id || (it.saleItemId.isBlank() && it.productId == sItem.productId)
                        }.sumOf { it.quantity }
                        retQty >= sItem.quantity - 0.0001
                    }
                    if (isFullyReturned) SaleStatus.RETURNED.name else SaleStatus.PARTIALLY_RETURNED.name
                }
            }

            val basePaid = if (sale.paidAtSale > 0.0 || sale.creditAtSale > 0.0) sale.paidAtSale else sale.paidAmount
            val baseCredit = if (sale.paidAtSale > 0.0 || sale.creditAtSale > 0.0) sale.creditAtSale else sale.remainingAmount
            val newPaid = round2(basePaid + fifoPaidExtra)
            val newRemaining = round2(maxOf(0.0, baseCredit - fifoPaidExtra))

            sqliteDb.execSQL(
                """
                UPDATE sales
                SET status = ?,
                    returnedAmount = ?,
                    refundedCash = ?,
                    debtOffsetAmount = ?,
                    creditIssued = ?,
                    paidAmount = ?,
                    remainingAmount = ?
                WHERE id = ?
                """.trimIndent(),
                arrayOf<Any>(
                    derivedStatus,
                    totalReturned,
                    totalRefundedCash,
                    totalDebtOffset,
                    totalCreditIssued,
                    newPaid,
                    newRemaining,
                    sale.id
                )
            )
            salesUpdated++
        }

        for (sale in standaloneSales) {
            recomputeSingleSale(sale, 0.0)
        }

        for ((customerId, custSales) in salesByCustomer) {
            // Recompute per-invoice direct payments (minus voided payment entries) + unallocated FIFO pool
            val directPaidBySaleId = mutableMapOf<String, Double>()
            var unallocatedPool = 0.0
            sqliteDb.query(
                """
                SELECT type, refId, refNumber, debit, credit
                FROM customer_ledger
                WHERE customerId = ?
                  AND (type = ? OR (type = ? AND refNumber LIKE 'VOID-RCP-%'))
                ORDER BY date ASC, id ASC
                """.trimIndent(),
                arrayOf(customerId, CustomerLedgerType.PAYMENT.name, CustomerLedgerType.VOID.name)
            ).use { c ->
                while (c.moveToNext()) {
                    val entryType = c.getString(0)
                    val refId = if (c.isNull(1)) null else c.getString(1)?.takeIf { it.isNotBlank() }
                    val debit = round2(c.getDouble(3))
                    val credit = round2(c.getDouble(4))
                    val delta = if (entryType == CustomerLedgerType.PAYMENT.name) credit else -debit
                    if (refId != null) {
                        directPaidBySaleId[refId] = round2((directPaidBySaleId[refId] ?: 0.0) + delta)
                    } else {
                        unallocatedPool = round2(unallocatedPool + delta)
                    }
                }
            }
            if (unallocatedPool < 0.0) unallocatedPool = 0.0

            // Recompute deterministically across ALL sales of this customer sorted by createdAt ASC, id ASC
            val allCustomerSales = mutableListOf<SaleEntity>()
            sqliteDb.query(
                "SELECT id FROM sales WHERE customerId = ? ORDER BY createdAt ASC, id ASC",
                arrayOf(customerId)
            ).use { c ->
                while (c.moveToNext()) {
                    db.saleDao().getSaleById(c.getString(0))?.let { allCustomerSales.add(it) }
                }
            }

            // Collect per-invoice debt offsets from RETURN_DEBT_OFFSET ledger entries (supports cross-invoice distribution)
            val returnsBySaleId = linkedMapOf<String, List<ReturnEntity>>()
            val allCustomerReturnIds = mutableListOf<String>()
            for (s in allCustomerSales) {
                val rets = db.returnDao().getReturnsForInvoice(s.id)
                returnsBySaleId[s.id] = rets
                for (r in rets) allCustomerReturnIds.add(r.id)
            }
            val ledgerDebtOffsetBySaleId = mutableMapOf<String, Double>()
            val allocatedReturnIds = mutableSetOf<String>()
            val legacyOffsetKeys = mutableSetOf<Pair<String, String>>()
            sqliteDb.query(
                """
                SELECT id, refId, refNumber, credit
                FROM customer_ledger
                WHERE customerId = ? AND type = ?
                ORDER BY date ASC, id ASC
                """.trimIndent(),
                arrayOf(customerId, CustomerLedgerType.RETURN_DEBT_OFFSET.name)
            ).use { c ->
                while (c.moveToNext()) {
                    val entryId = c.getString(0) ?: ""
                    val refId = if (c.isNull(1)) null else c.getString(1)?.takeIf { it.isNotBlank() }
                    val refNum = if (c.isNull(2)) "" else c.getString(2).orEmpty()
                    val credit = round2(c.getDouble(3))
                    if (refId != null) {
                        ledgerDebtOffsetBySaleId[refId] = round2((ledgerDebtOffsetBySaleId[refId] ?: 0.0) + credit)
                    }
                    if (entryId.startsWith("ret_offset_")) {
                        val matchedReturnId = allCustomerReturnIds.firstOrNull { retId ->
                            entryId.startsWith("ret_offset_${retId}_")
                        }
                        if (matchedReturnId != null) {
                            allocatedReturnIds.add(matchedReturnId)
                        }
                    } else if (refId != null && refNum.isNotBlank()) {
                        legacyOffsetKeys.add(refId to refNum)
                    }
                }
            }
            // Fallback for legacy/orphan ReturnEntity rows that have no matching RETURN_DEBT_OFFSET ledger entry
            val derivedDebtOffsetBySaleId = mutableMapOf<String, Double>()
            for ((k, v) in ledgerDebtOffsetBySaleId) {
                derivedDebtOffsetBySaleId[k] = v
            }
            for (sale in allCustomerSales) {
                val saleReturns = returnsBySaleId[sale.id].orEmpty()
                for (ret in saleReturns) {
                    if (ret.debtOffset > 0.0001 &&
                        ret.id !in allocatedReturnIds &&
                        (ret.originalInvoiceId to "RET-${ret.returnNumber}") !in legacyOffsetKeys
                    ) {
                        derivedDebtOffsetBySaleId[sale.id] = round2((derivedDebtOffsetBySaleId[sale.id] ?: 0.0) + ret.debtOffset)
                    }
                }
            }

            var remainingPool = unallocatedPool
            for (sale in allCustomerSales) {
                val isVoided = sale.id in voidedSaleIds
                val debtOffset = round2(derivedDebtOffsetBySaleId[sale.id] ?: 0.0)
                val baseCredit = if (sale.paidAtSale > 0.0 || sale.creditAtSale > 0.0) sale.creditAtSale else sale.remainingAmount
                val allocatable = if (!isVoided) round2(maxOf(0.0, baseCredit - debtOffset)) else 0.0
                val directForThis = if (!isVoided) round2((directPaidBySaleId[sale.id] ?: 0.0).coerceIn(0.0, allocatable)) else 0.0
                val remainingAllocatable = round2(maxOf(0.0, allocatable - directForThis))
                val fifoForThis = if (remainingPool > 0.0001 && remainingAllocatable > 0.0001) {
                    minOf(remainingAllocatable, remainingPool).also { remainingPool = round2(remainingPool - it) }
                } else {
                    0.0
                }
                recomputeSingleSale(sale, round2(directForThis + fifoForThis), debtOffset)
            }
        }

        // 6. Purchases derived mutable fields (PURCHASE_VOID events + purchase returns + FIFO supplier payments)
        val allPurchasesToRecompute = LinkedHashSet<String>(affected.purchaseIds)
        for (supplierId in affected.supplierIds) {
            sqliteDb.query("SELECT id FROM purchases WHERE supplierId = ?", arrayOf(supplierId)).use { c ->
                while (c.moveToNext()) allPurchasesToRecompute.add(c.getString(0))
            }
        }
        val voidedPurchaseIds = db.syncDao().getEventsByType(SyncEventEntity.TYPE_PURCHASE_VOID)
            .map { it.targetId }
            .toSet()

        val purchasesBySupplier = linkedMapOf<String, MutableList<PurchaseEntity>>()
        val standalonePurchases = mutableListOf<PurchaseEntity>()
        for (purchaseId in allPurchasesToRecompute) {
            val purchase = db.purchaseDao().getPurchaseById(purchaseId) ?: continue
            if (!purchase.supplierId.isNullOrBlank()) {
                purchasesBySupplier.getOrPut(purchase.supplierId) { mutableListOf() }.add(purchase)
            } else {
                standalonePurchases.add(purchase)
            }
        }

        suspend fun recomputeSinglePurchase(
            purchase: PurchaseEntity,
            fifoPaidExtra: Double,
            returnDebtOffset: Double
        ) {
            val isVoided = purchase.id in voidedPurchaseIds
            val activeReturns = db.returnDao().getActivePurchaseReturnsForInvoice(purchase.id)
            if (isVoided && activeReturns.isNotEmpty()) {
                db.syncDao().insertConflictIgnore(
                    SyncConflictEntity(
                        id = "${SyncConflictEntity.TYPE_PURCHASE_VOID_RETURN_CONFLICT}:${purchase.id}",
                        type = SyncConflictEntity.TYPE_PURCHASE_VOID_RETURN_CONFLICT,
                        entityType = SyncTableRegistry.TABLE_PURCHASES,
                        entityId = purchase.id,
                        titleAr = "تعارض: إلغاء فاتورة شراء #${purchase.invoiceNumber} مع وجود مرتجع",
                        detailsAr = "تم إلغاء فاتورة الشراء #${purchase.invoiceNumber} على جهاز ومرتجع عليها (${activeReturns.size}) على جهاز آخر. تم حفظ جميع المرتجعات دون حذف — يرجى المراجعة.",
                        createdAt = now,
                        resolved = false
                    )
                )
                conflictsDetected++
            }
            if (activeReturns.isNotEmpty()) {
                val purchaseItems = db.purchaseDao().getItemsForPurchaseSync(purchase.id)
                val activeReturnItems = db.returnDao().getActivePurchaseReturnItemsForInvoice(purchase.id)
                for (pItem in purchaseItems) {
                    val totalRetQty = activeReturnItems.filter { it.saleItemId == pItem.id }.sumOf { it.quantity }
                    if (totalRetQty > pItem.quantity + 0.0001) {
                        db.syncDao().insertConflictIgnore(
                            SyncConflictEntity(
                                id = "${SyncConflictEntity.TYPE_PURCHASE_OVER_RETURN_CONFLICT}:${pItem.id}",
                                type = SyncConflictEntity.TYPE_PURCHASE_OVER_RETURN_CONFLICT,
                                entityType = SyncTableRegistry.TABLE_PURCHASES,
                                entityId = purchase.id,
                                titleAr = "تعارض مرتجع زائد بفاتورة شراء #${purchase.invoiceNumber}",
                                detailsAr = "مجموع الكميات المرتجعة للصنف «${pItem.productName}» ($totalRetQty) تجاوز الكمية المشتراة (${pItem.quantity}) بسبب مرتجعات متزامنة دون اتصال. تم الاحتفاظ بجميع المرتجعات دون حذف.",
                                createdAt = now,
                                resolved = false
                            )
                        )
                        conflictsDetected++
                    }
                }
            }
            val derivedStatus = if (isVoided) "VOIDED" else "COMPLETED"
            val hasSnapshot = purchase.paidAtPurchase > 0.0 || purchase.creditAtPurchase > 0.0
            val basePaid = if (hasSnapshot) purchase.paidAtPurchase else purchase.paidAmount
            val baseCredit = if (hasSnapshot) purchase.creditAtPurchase else purchase.remainingAmount
            val newPaid = round2(basePaid + fifoPaidExtra)
            val newRemaining = round2(maxOf(0.0, baseCredit - returnDebtOffset - fifoPaidExtra))
            sqliteDb.execSQL(
                "UPDATE purchases SET status = ?, paidAmount = ?, remainingAmount = ? WHERE id = ?",
                arrayOf<Any>(derivedStatus, newPaid, newRemaining, purchase.id)
            )
            purchasesUpdated++
        }

        for (purchase in standalonePurchases) {
            val activeRetDebt = round2(
                db.returnDao().getActivePurchaseReturnsForInvoice(purchase.id).sumOf { it.debtOffset }
            )
            recomputeSinglePurchase(purchase, 0.0, activeRetDebt)
        }

        for ((supplierId, _) in purchasesBySupplier) {
            val directPaidByPurchaseId = mutableMapOf<String, Double>()
            var unallocatedPool = 0.0
            sqliteDb.query(
                """
                SELECT type, refId, refNumber, debit, credit
                FROM supplier_ledger
                WHERE supplierId = ?
                  AND (type = ? OR (type = ? AND (refNumber LIKE 'VOID-PAY-SUPP-%' OR refNumber = 'VOID-PAY-SUPP')))
                ORDER BY date ASC, id ASC
                """.trimIndent(),
                arrayOf(supplierId, SupplierLedgerType.PAYMENT.name, SupplierLedgerType.VOID.name)
            ).use { c ->
                while (c.moveToNext()) {
                    val entryType = c.getString(0)
                    val refId = if (c.isNull(1)) null else c.getString(1)?.takeIf { it.isNotBlank() }
                    val debit = round2(c.getDouble(3))
                    val credit = round2(c.getDouble(4))
                    val delta = if (entryType == SupplierLedgerType.PAYMENT.name) credit else -debit
                    if (refId != null) {
                        directPaidByPurchaseId[refId] = round2((directPaidByPurchaseId[refId] ?: 0.0) + delta)
                    } else {
                        unallocatedPool = round2(unallocatedPool + delta)
                    }
                }
            }
            if (unallocatedPool < 0.0) unallocatedPool = 0.0

            val allSupplierPurchases = mutableListOf<PurchaseEntity>()
            sqliteDb.query(
                "SELECT id FROM purchases WHERE supplierId = ? ORDER BY createdAt ASC, id ASC",
                arrayOf(supplierId)
            ).use { c ->
                while (c.moveToNext()) {
                    db.purchaseDao().getPurchaseById(c.getString(0))?.let { allSupplierPurchases.add(it) }
                }
            }

            var remainingPool = unallocatedPool
            for (purchase in allSupplierPurchases) {
                val isVoided = purchase.id in voidedPurchaseIds
                val activeRetDebt = round2(
                    db.returnDao().getActivePurchaseReturnsForInvoice(purchase.id).sumOf { it.debtOffset }
                )
                val hasSnapshot = purchase.paidAtPurchase > 0.0 || purchase.creditAtPurchase > 0.0
                val baseCredit = if (hasSnapshot) purchase.creditAtPurchase else purchase.remainingAmount
                val allocatable = if (!isVoided) round2(maxOf(0.0, baseCredit - activeRetDebt)) else 0.0
                val directForThis = if (!isVoided) round2((directPaidByPurchaseId[purchase.id] ?: 0.0).coerceIn(0.0, allocatable)) else 0.0
                val remainingAllocatable = round2(maxOf(0.0, allocatable - directForThis))
                val fifoForThis = if (remainingPool > 0.0001 && remainingAllocatable > 0.0001) {
                    round2(minOf(remainingAllocatable, remainingPool)).also {
                        remainingPool = round2(remainingPool - it)
                    }
                } else {
                    0.0
                }
                recomputeSinglePurchase(purchase, round2(directForThis + fifoForThis), activeRetDebt)
            }
        }

        // 7. Orders: ORDER_STATUS + ORDER_EDIT resolution with conflict detection
        // Rule:
        // - If any ORDER_STATUS moved the order out of NEW (or saleId != null / shipment exists),
        //   status ALWAYS wins over ORDER_EDIT (restoring pre-edit baseline if needed so both devices
        //   converge identically, and logging TYPE_ORDER_EDIT_STATUS_CONFLICT).
        // - If order remains NEW and ORDER_EDIT events exist, latest HLC wins atomically (whole-order header+items+materials),
        //   and if >1 device emitted ORDER_EDIT events, logs TYPE_ORDER_CONCURRENT_EDIT in sync_conflicts.
        for (orderId in affected.orderIds) {
            val order = db.orderDao().getOrderById(orderId) ?: continue
            val statusEvents = db.syncDao().getEventsForTarget(orderId, SyncEventEntity.TYPE_ORDER_STATUS)
            val editEvents = db.syncDao().getEventsForTarget(orderId, SyncEventEntity.TYPE_ORDER_EDIT)
            if (statusEvents.isEmpty() && editEvents.isEmpty()) continue

            val eventComparator = Comparator<SyncEventEntity> { a, b ->
                val hlcCmp = HlcTimestamp.compareEncoded(a.hlc, b.hlc)
                if (hlcCmp != 0) hlcCmp else {
                    val tCmp = a.createdAt.compareTo(b.createdAt)
                    if (tCmp != 0) tCmp else a.id.compareTo(b.id)
                }
            }
            fun latestByHlc(list: List<SyncEventEntity>): SyncEventEntity? = list.maxWithOrNull(eventComparator)
            fun earliestByHlc(list: List<SyncEventEntity>): SyncEventEntity? = list.minWithOrNull(eventComparator)

            var effectiveStatus = order.status
            var effectivePaymentStatus = order.paymentStatus
            var effectiveDeliveredAt = order.deliveredAt
            var effectiveSaleId = order.saleId
            var effectiveCustomerId = order.customerId
            var effectiveDepositAmount = order.depositAmount
            var effectiveDepositAccountId = order.depositAccountId
            var effectiveDepositTxId = order.depositTxId
            var effectiveDepositResolution = order.depositResolution
            var effectiveActualShippingCost = order.actualShippingCost
            var effectiveShippingExpenseId = order.shippingExpenseId
            var effectiveDeliveryAccountId = order.deliveryAccountId

            val nonNewStatusEvents = statusEvents.filter { ev ->
                runCatching { JSONObject(ev.payloadJson).optString("status") }.getOrNull() != OrderStatus.NEW.name
            }
            val deliveredStatusEvents = statusEvents.filter { ev ->
                runCatching { JSONObject(ev.payloadJson).optString("status") }.getOrNull() == OrderStatus.DELIVERED.name
            }
            val cancelledStatusEvents = statusEvents.filter { ev ->
                val st = runCatching { JSONObject(ev.payloadJson).optString("status") }.getOrNull()
                st == OrderStatus.CANCELLED.name || st == OrderStatus.RETURNED.name
            }
            val hasCompetingDeliveries = deliveredStatusEvents.size > 1
            val deliveredComparator = Comparator<SyncEventEntity> { a, b ->
                val delA = runCatching {
                    JSONObject(a.payloadJson).takeIf { it.has("deliveredAt") && !it.isNull("deliveredAt") }?.optLong("deliveredAt")
                }.getOrNull() ?: Long.MAX_VALUE
                val delB = runCatching {
                    JSONObject(b.payloadJson).takeIf { it.has("deliveredAt") && !it.isNull("deliveredAt") }?.optLong("deliveredAt")
                }.getOrNull() ?: Long.MAX_VALUE
                val dCmp = delA.compareTo(delB)
                if (dCmp != 0) dCmp else {
                    val devCmp = a.deviceId.orEmpty().compareTo(b.deviceId.orEmpty())
                    if (devCmp != 0) devCmp else a.id.compareTo(b.id)
                }
            }
            val linkedSaleVoided = (order.saleId ?: statusEvents.firstNotNullOfOrNull { ev ->
                runCatching { JSONObject(ev.payloadJson).optString("saleId").takeIf(String::isNotBlank) }.getOrNull()
            })?.let { it in voidedSaleIds } == true
            val latestStatus = if (deliveredStatusEvents.isNotEmpty() && !linkedSaleVoided) {
                deliveredStatusEvents.minWithOrNull(deliveredComparator)
            } else {
                latestByHlc(nonNewStatusEvents) ?: latestByHlc(statusEvents)
            }
            if (latestStatus != null) {
                runCatching {
                    val payload = JSONObject(latestStatus.payloadJson)
                    effectiveStatus = payload.optString("status", effectiveStatus)
                    effectivePaymentStatus = payload.optString("paymentStatus", effectivePaymentStatus)
                    effectiveDeliveredAt = if (payload.has("deliveredAt") && !payload.isNull("deliveredAt")) {
                        payload.optLong("deliveredAt")
                    } else effectiveDeliveredAt
                    effectiveSaleId = if (payload.has("saleId") && !payload.isNull("saleId")) {
                        payload.optString("saleId").takeIf { it.isNotBlank() }
                    } else effectiveSaleId
                    if (payload.has("customerId") && !payload.isNull("customerId")) {
                        payload.optString("customerId").takeIf { it.isNotBlank() }?.let {
                            effectiveCustomerId = it
                        }
                    }
                    if (payload.has("depositAmount") && !payload.isNull("depositAmount")) {
                        effectiveDepositAmount = payload.optDouble("depositAmount", effectiveDepositAmount)
                            .takeIf { !it.isNaN() && !it.isInfinite() } ?: effectiveDepositAmount
                    }
                    if (payload.has("depositAccountId")) {
                        effectiveDepositAccountId = if (payload.isNull("depositAccountId")) null
                            else payload.optString("depositAccountId").takeIf { it.isNotBlank() }
                    }
                    if (payload.has("depositTxId")) {
                        effectiveDepositTxId = if (payload.isNull("depositTxId")) null
                            else payload.optString("depositTxId").takeIf { it.isNotBlank() }
                    }
                    if (payload.has("depositResolution") && !payload.isNull("depositResolution")) {
                        val res = payload.optString("depositResolution", effectiveDepositResolution)
                        if (res.isNotBlank()) effectiveDepositResolution = res
                    }
                    if (payload.has("actualShippingCost")) {
                        effectiveActualShippingCost = if (payload.isNull("actualShippingCost")) {
                            if (hasCompetingDeliveries) null else effectiveActualShippingCost
                        } else payload.optDouble("actualShippingCost").takeIf { !it.isNaN() && !it.isInfinite() }
                    }
                    if (payload.has("shippingExpenseId")) {
                        effectiveShippingExpenseId = if (payload.isNull("shippingExpenseId")) {
                            if (hasCompetingDeliveries) null else effectiveShippingExpenseId
                        } else payload.optString("shippingExpenseId").takeIf { it.isNotBlank() }
                    }
                    if (payload.has("deliveryAccountId")) {
                        effectiveDeliveryAccountId = if (payload.isNull("deliveryAccountId")) {
                            if (hasCompetingDeliveries) null else effectiveDeliveryAccountId
                        } else payload.optString("deliveryAccountId").takeIf { it.isNotBlank() }
                    }
                }
            }

            // Conflict: both DELIVERED (with active actual invoice) and CANCELLED occurred on different devices.
            // DELIVERED wins deterministically above; log conflict with refunded/credited deposit details for admin correction.
            if (deliveredStatusEvents.isNotEmpty() && cancelledStatusEvents.isNotEmpty() && !linkedSaleVoided) {
                val conflictId = "${SyncConflictEntity.TYPE_ORDER_CANCEL_DELIVER_CONFLICT}:$orderId"
                val existingConflict = db.syncDao().getConflictById(conflictId)
                if (existingConflict == null || !existingConflict.resolved) {
                    val refundTx = db.accountDao().getTransactionById("tx_ord_dep_ref_$orderId")
                    val creditEntry = db.customerLedgerDao()
                        .getEntriesByRefNumber("ORD-${order.orderNumber}")
                        .firstOrNull { it.id == "cl_ord_dep_cr_$orderId" }
                        ?: order.customerId?.takeIf { it.isNotBlank() }?.let { cid ->
                            db.customerLedgerDao().getLedgerForCustomerSync(cid)
                                .firstOrNull { it.id == "cl_ord_dep_cr_$orderId" }
                        }
                    val orderNumLabel = com.example.util.InvoiceNumbering.format(order.orderNumber)
                    val winSaleNum = effectiveSaleId
                        ?.let { db.saleDao().getSaleById(it)?.invoiceNumber }
                        ?.let { " (فاتورة #${com.example.util.InvoiceNumbering.format(it)})" }
                        .orEmpty()
                    val cancelPayload = latestByHlc(cancelledStatusEvents)?.let {
                        runCatching { JSONObject(it.payloadJson) }.getOrNull()
                    }
                    val cancelDepRes = cancelPayload?.optString("depositResolution").orEmpty()
                    val cancelDepAmt = round2(
                        (cancelPayload?.optDouble("depositAmount", 0.0) ?: 0.0)
                            .takeIf { !it.isNaN() && !it.isInfinite() && it > 0.0 }
                            ?: effectiveDepositAmount.coerceAtLeast(0.0)
                    )
                    val depositDetail = when {
                        refundTx != null -> {
                            val accName = db.accountDao().getAccountById(refundTx.accountId)?.name ?: refundTx.accountId
                            val amtText = IntegrityChecker.formatNum(round2(refundTx.amount), false)
                            "تم رد عربون نقداً بقيمة $amtText ج.م من حساب «$accName» أثناء الإلغاء على الجهاز الآخر."
                        }
                        creditEntry != null -> {
                            val amtText = IntegrityChecker.formatNum(round2(creditEntry.credit), false)
                            "تم تحويل عربون بقيمة $amtText ج.م كرصيد للعميل أثناء الإلغاء على الجهاز الآخر."
                        }
                        cancelDepRes == "REFUNDED" && cancelDepAmt > 0.0 -> {
                            val amtText = IntegrityChecker.formatNum(cancelDepAmt, false)
                            "بحسب حدث الإلغاء تم رد عربون نقداً بقيمة $amtText ج.م على الجهاز الآخر."
                        }
                        cancelDepRes == "CREDITED" && cancelDepAmt > 0.0 -> {
                            val amtText = IntegrityChecker.formatNum(cancelDepAmt, false)
                            "بحسب حدث الإلغاء تم تحويل عربون بقيمة $amtText ج.م كرصيد للعميل على الجهاز الآخر."
                        }
                        else -> "لم يُرصد رد عربون أو تحويل رصيد مسجل على هذا الطلب."
                    }
                    db.syncDao().upsertConflict(
                        SyncConflictEntity(
                            id = conflictId,
                            type = SyncConflictEntity.TYPE_ORDER_CANCEL_DELIVER_CONFLICT,
                            entityType = SyncTableRegistry.TABLE_ORDERS,
                            entityId = orderId,
                            titleAr = "تعارض إلغاء وتسليم للطلب #$orderNumLabel",
                            detailsAr = "حدث إلغاء وتسليم لنفس الطلب #$orderNumLabel من جهازين مختلفين. تم اعتماد التسليم$winSaleNum لوجود فاتورة فعلية. $depositDetail لم يتم حذف أي حركة تلقائياً — يمكن للمدير الضغط على «تسجيل قيد تصحيح».",
                            createdAt = now,
                            resolved = false
                        )
                    )
                    conflictsDetected++
                }
            }

            val hasShipment = db.shipmentDao().getShipmentForOrder(orderId) != null
            val isStillEditable = effectiveStatus == OrderStatus.NEW.name && effectiveSaleId == null && !hasShipment

            suspend fun applyOrderSnapshotFromJson(
                orderObj: JSONObject,
                itemsArr: org.json.JSONArray,
                matsArr: org.json.JSONArray?,
                preservePaymentStatusFromSnapshot: Boolean
            ) {
                val decodedOrder = FullSyncCodec.decodeOrder(orderObj).copy(
                    id = orderId,
                    orderNumber = order.orderNumber,
                    createdAt = order.createdAt,
                    status = effectiveStatus,
                    saleId = effectiveSaleId,
                    deliveredAt = effectiveDeliveredAt
                )
                val appliedPaymentStatus = if (preservePaymentStatusFromSnapshot) {
                    decodedOrder.paymentStatus
                } else {
                    effectivePaymentStatus
                }
                sqliteDb.execSQL(
                    """
                    UPDATE orders
                    SET customerId = ?, customerName = ?, customerPhone = ?, address = ?,
                        source = ?, itemsTotal = ?, shippingCost = ?, discount = ?, finalAmount = ?,
                        paymentMethod = ?, paymentStatus = ?, notes = ?, updatedAt = ?
                    WHERE id = ?
                    """.trimIndent(),
                    arrayOf<Any?>(
                        decodedOrder.customerId,
                        decodedOrder.customerName,
                        decodedOrder.customerPhone,
                        decodedOrder.address,
                        decodedOrder.source,
                        decodedOrder.itemsTotal,
                        decodedOrder.shippingCost,
                        decodedOrder.discount,
                        decodedOrder.finalAmount,
                        decodedOrder.paymentMethod,
                        appliedPaymentStatus,
                        decodedOrder.notes,
                        decodedOrder.updatedAt,
                        orderId
                    )
                )
                if (preservePaymentStatusFromSnapshot) {
                    effectivePaymentStatus = decodedOrder.paymentStatus
                }
                sqliteDb.execSQL("DELETE FROM order_item_materials WHERE orderId = ?", arrayOf<Any>(orderId))
                sqliteDb.execSQL("DELETE FROM order_items WHERE orderId = ?", arrayOf<Any>(orderId))
                val newItems = mutableListOf<OrderItemEntity>()
                for (i in 0 until itemsArr.length()) {
                    newItems.add(FullSyncCodec.decodeOrderItem(itemsArr.getJSONObject(i)).copy(orderId = orderId))
                }
                if (newItems.isNotEmpty()) {
                    db.orderDao().insertOrderItems(newItems)
                }
                if (matsArr != null && matsArr.length() > 0) {
                    val newMats = mutableListOf<OrderItemMaterialEntity>()
                    for (i in 0 until matsArr.length()) {
                        newMats.add(FullSyncCodec.decodeOrderItemMaterial(matsArr.getJSONObject(i)).copy(orderId = orderId))
                    }
                    if (newMats.isNotEmpty()) {
                        db.orderItemMaterialDao().insertMaterials(newMats)
                    }
                }
                ordersUpdated++
            }

            if (editEvents.isNotEmpty()) {
                if (!isStillEditable) {
                    // Status/shipment/invoice wins over concurrent edit — restore pre-edit baseline so all devices converge identically
                    val earliestEdit = earliestByHlc(editEvents)
                    if (earliestEdit != null) {
                        runCatching {
                            val payload = JSONObject(earliestEdit.payloadJson)
                            val baseOrderObj = payload.optJSONObject("baseOrder")
                            val baseItemsArr = payload.optJSONArray("baseItems")
                            val baseMatsArr = payload.optJSONArray("baseMaterials")
                            if (baseOrderObj != null && baseItemsArr != null) {
                                applyOrderSnapshotFromJson(
                                    orderObj = baseOrderObj,
                                    itemsArr = baseItemsArr,
                                    matsArr = baseMatsArr,
                                    preservePaymentStatusFromSnapshot = (latestStatus == null)
                                )
                            }
                        }
                    }
                    val conflictId = "${SyncConflictEntity.TYPE_ORDER_EDIT_STATUS_CONFLICT}:$orderId"
                    val reasonLabel = when {
                        effectiveSaleId != null -> "تم إصدار فاتورة للطلب"
                        hasShipment -> "تم إنشاء بوليصة شحن للطلب"
                        else -> "تغيّرت حالة الطلب إلى «$effectiveStatus»"
                    }
                    db.syncDao().upsertConflict(
                        SyncConflictEntity(
                            id = conflictId,
                            type = SyncConflictEntity.TYPE_ORDER_EDIT_STATUS_CONFLICT,
                            entityType = SyncTableRegistry.TABLE_ORDERS,
                            entityId = orderId,
                            titleAr = "تعارض تعديل طلب #${com.example.util.InvoiceNumbering.format(order.orderNumber)}",
                            detailsAr = "$reasonLabel على جهاز آخر أثناء وجود تعديل متزامن؛ تم اعتماد الحالة وتجاهل التعديل.",
                            createdAt = now,
                            resolved = false
                        )
                    )
                    conflictsDetected++
                } else {
                    val winningEdit = latestByHlc(editEvents)
                    if (winningEdit != null) {
                        runCatching {
                            val payload = JSONObject(winningEdit.payloadJson)
                            val orderObj = payload.optJSONObject("order")
                            val itemsArr = payload.optJSONArray("items")
                            val matsArr = payload.optJSONArray("materials")
                            if (orderObj != null && itemsArr != null) {
                                applyOrderSnapshotFromJson(
                                    orderObj = orderObj,
                                    itemsArr = itemsArr,
                                    matsArr = matsArr,
                                    preservePaymentStatusFromSnapshot = true
                                )
                            }
                        }
                    }

                    val distinctEditDevices = editEvents.mapNotNull { it.deviceId?.takeIf(String::isNotBlank) }.toSet()
                    if (distinctEditDevices.size > 1) {
                        val conflictId = "${SyncConflictEntity.TYPE_ORDER_CONCURRENT_EDIT}:$orderId"
                        db.syncDao().upsertConflict(
                            SyncConflictEntity(
                                id = conflictId,
                                type = SyncConflictEntity.TYPE_ORDER_CONCURRENT_EDIT,
                                entityType = SyncTableRegistry.TABLE_ORDERS,
                                entityId = orderId,
                                titleAr = "تعديل متزامن على طلب #${com.example.util.InvoiceNumbering.format(order.orderNumber)}",
                                detailsAr = "تم تعديل الطلب من أكثر من جهاز في نفس الوقت؛ تم اعتماد أحدث نسخة كاملة (البنود والإجماليات معاً) للحفاظ على الاتساق.",
                                createdAt = now,
                                resolved = false
                            )
                        )
                        conflictsDetected++
                    }
                }
            }

            if (latestStatus != null) {
                sqliteDb.execSQL(
                    """
                    UPDATE orders
                    SET status = ?, paymentStatus = ?, deliveredAt = ?, saleId = ?, customerId = ?,
                        depositAmount = ?, depositAccountId = ?, depositTxId = ?, depositResolution = ?,
                        actualShippingCost = ?, shippingExpenseId = ?, deliveryAccountId = ?
                    WHERE id = ?
                    """.trimIndent(),
                    arrayOf<Any?>(
                        effectiveStatus,
                        effectivePaymentStatus,
                        effectiveDeliveredAt,
                        effectiveSaleId,
                        effectiveCustomerId,
                        effectiveDepositAmount,
                        effectiveDepositAccountId,
                        effectiveDepositTxId,
                        effectiveDepositResolution,
                        effectiveActualShippingCost,
                        effectiveShippingExpenseId,
                        effectiveDeliveryAccountId,
                        orderId
                    )
                )
                ordersUpdated++
            }
        }

        // 8. Detect open-order reserved stock overbooking conflicts across affected products & orders (never delete any order!)
        val reservationCheckProductIds = linkedSetOf<String>()
        reservationCheckProductIds.addAll(affected.productIds)
        for (orderId in affected.orderIds) {
            val orderItems = db.orderDao().getItemsForOrderSync(orderId)
            val orderMats = db.orderItemMaterialDao().getMaterialsForOrder(orderId)
            val matByItemId = orderMats.groupBy { it.orderItemId }
            for (m in orderMats) {
                if (m.materialId.isNotBlank()) reservationCheckProductIds.add(m.materialId)
            }
            for (oi in orderItems) {
                when (oi.itemType) {
                    ItemType.PRODUCT.name, ItemType.MATERIAL.name -> {
                        if (oi.productId.isNotBlank()) reservationCheckProductIds.add(oi.productId)
                    }
                    ItemType.SERVICE.name -> {
                        if (matByItemId[oi.id].isNullOrEmpty() && oi.productId.isNotBlank()) {
                            db.serviceRecipeItemDao().getRecipeForServiceSync(oi.productId).forEach { r ->
                                if (r.materialId.isNotBlank()) reservationCheckProductIds.add(r.materialId)
                            }
                        }
                    }
                }
            }
        }
        if (reservationCheckProductIds.isNotEmpty()) {
            val reservedMap = linkedMapOf<String, Double>()
            reservationCheckProductIds.chunked(500).forEach { chunk ->
                db.orderDao().getReservedStockForProductsSync(chunk).forEach { row ->
                    reservedMap[row.productId] = row.reservedQty
                }
            }
            for (productId in reservationCheckProductIds) {
                val product = db.productDao().getProductById(productId) ?: continue
                if (product.itemType == ItemType.SERVICE.name) continue
                val reserved = reservedMap[productId] ?: 0.0
                val available = product.currentStock - reserved
                if (reserved > 0.0001 && available < -0.0001) {
                    db.syncDao().upsertConflict(
                        SyncConflictEntity(
                            id = "${SyncConflictEntity.TYPE_RESERVED_STOCK_CONFLICT}:$productId",
                            type = SyncConflictEntity.TYPE_RESERVED_STOCK_CONFLICT,
                            entityType = SyncTableRegistry.TABLE_PRODUCTS,
                            entityId = productId,
                            titleAr = "تعارض حجز مخزون بعد المزامنة: ${product.name}",
                            detailsAr = "الرصيد الفعلي للصنف «${product.name}» هو ${IntegrityChecker.formatNum(product.currentStock, true)} بينما المحجوز للأوردرات المفتوحة هو ${IntegrityChecker.formatNum(reserved, true)} (المتاح: ${IntegrityChecker.formatNum(available, true)}). لم يُحذف أي طلب — يرجى مراجعة الأوردرات المفتوحة.",
                            createdAt = now,
                            resolved = false
                        )
                    )
                    conflictsDetected++
                }
            }
        }

        val dupVoidCount = IntegrityChecker(db).recordDuplicateVoidConflicts(now)
        conflictsDetected += dupVoidCount

        return RecomputationReport(
            productsUpdated = productsUpdated,
            customersUpdated = customersUpdated,
            suppliersUpdated = suppliersUpdated,
            accountsUpdated = accountsUpdated,
            salesUpdated = salesUpdated,
            purchasesUpdated = purchasesUpdated,
            ordersUpdated = ordersUpdated,
            conflictsDetected = conflictsDetected
        )
    }

    private suspend fun reconcileOrdersPrePass(
        sqliteDb: androidx.sqlite.db.SupportSQLiteDatabase,
        affected: AffectedEntities,
        now: Long
    ): Int {
        var conflictsDetected = 0

        suspend fun originDeviceIdOf(table: String, entityId: String): String? {
            val stored = db.syncDao().getStateValue("${SyncLocalApplier.ORIGIN_META_PREFIX}$table:$entityId")
            if (!stored.isNullOrBlank()) {
                val sep = stored.indexOf('|')
                if (sep > 0) {
                    val hlcPart = stored.substring(0, sep)
                    val devPart = stored.substring(sep + 1)
                    val hlcDevice = HlcTimestamp.parse(hlcPart)?.deviceId?.takeIf { it.isNotBlank() }
                    return hlcDevice ?: devPart.takeIf { it.isNotBlank() }
                }
            }
            return null
        }

        fun queryCustomerLedgerRowById(entryId: String): CustomerLedgerEntryEntity? {
            return sqliteDb.query(
                "SELECT id, customerId, type, debit, credit, runningBalance, refId, refNumber, notes, userId, date FROM customer_ledger WHERE id = ? LIMIT 1",
                arrayOf(entryId)
            ).use { c ->
                if (!c.moveToFirst()) null else CustomerLedgerEntryEntity(
                    id = c.getString(0),
                    customerId = c.getString(1),
                    type = c.getString(2),
                    debit = c.getDouble(3),
                    credit = c.getDouble(4),
                    runningBalance = c.getDouble(5),
                    refId = if (c.isNull(6)) null else c.getString(6),
                    refNumber = c.getString(7),
                    notes = c.getString(8),
                    userId = c.getString(9),
                    date = c.getLong(10)
                )
            }
        }

        for (orderId in affected.orderIds) {
            val orderEntity = db.orderDao().getOrderById(orderId)

            // --- Task 3: Detect double deposit refund (both cash refund AND customer credit active for same order) ---
            val depRefundTx = db.accountDao().getTransactionById("tx_ord_dep_ref_$orderId")
            val depCreditEntry = queryCustomerLedgerRowById("cl_ord_dep_cr_$orderId")
            if (depRefundTx != null && depCreditEntry != null) {
                val txCorrExists = db.accountDao().getTransactionById("tx_ord_dep_ref_corr_$orderId") != null
                val clCorrExists = queryCustomerLedgerRowById("cl_ord_dep_cr_corr_$orderId") != null
                if (!txCorrExists && !clCorrExists) {
                    val dblConflictId = "${SyncConflictEntity.TYPE_ORDER_DOUBLE_DEPOSIT_REFUND}:$orderId"
                    val existingDbl = db.syncDao().getConflictById(dblConflictId)
                    val orderNumLabel = orderEntity?.orderNumber?.let { com.example.util.InvoiceNumbering.format(it) } ?: orderId
                    val accName = db.accountDao().getAccountById(depRefundTx.accountId)?.name ?: depRefundTx.accountId
                    val refAmtText = IntegrityChecker.formatNum(round2(depRefundTx.amount), false)
                    val crAmtText = IntegrityChecker.formatNum(round2(depCreditEntry.credit), false)
                    db.syncDao().upsertConflict(
                        SyncConflictEntity(
                            id = dblConflictId,
                            type = SyncConflictEntity.TYPE_ORDER_DOUBLE_DEPOSIT_REFUND,
                            entityType = SyncTableRegistry.TABLE_ORDERS,
                            entityId = orderId,
                            titleAr = "تعارض رد عربون مزدوج للطلب #$orderNumLabel",
                            detailsAr = "تم رد عربون الطلب #$orderNumLabel نقداً بمبلغ $refAmtText ج.م من حساب «$accName» وتحويل عربون بمبلغ $crAmtText ج.م كرصيد للعميل في نفس الوقت من جهازين مختلفين. اختر أيهما يبقى وسيتم تسجيل قيد عكسي حتمي للثاني دون حذف أي حركة.",
                            createdAt = existingDbl?.createdAt ?: now,
                            resolved = existingDbl?.resolved ?: false
                        )
                    )
                    if (existingDbl == null) conflictsDetected++
                }
            }

            // --- Task 2: Reconcile duplicate order delivery movements ---
            val dupMetaRaw = db.syncDao().getStateValue("dup_ord_del_meta:$orderId")
            val dupConflictId = "${SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY}:$orderId"
            val existingDupConflict = db.syncDao().getConflictById(dupConflictId)
            val winnerSaleId = "sale_ord_$orderId"
            val winnerSale = db.saleDao().getSaleById(winnerSaleId)
            val dupMeta = dupMetaRaw?.let { runCatching { JSONObject(it) }.getOrNull() }

            val delTxRevId = "tx_ord_del_rev_$orderId"
            val delClRevId = "cl_ord_del_rev_$orderId"
            val shipTxRevId = "tx_ord_ship_rev_$orderId"
            val shipExpRevId = "exp_ord_ship_rev_$orderId"
            val delTxRevCorrId = "tx_ord_del_rev_corr_$orderId"
            val delClRevCorrId = "cl_ord_del_rev_corr_$orderId"
            val shipTxRevCorrId = "tx_ord_ship_rev_corr_$orderId"
            val shipExpRevCorrId = "exp_ord_ship_rev_corr_$orderId"

            val deliveredEvents = db.syncDao()
                .getEventsForTarget(orderId, SyncEventEntity.TYPE_ORDER_STATUS)
                .filter { ev ->
                    runCatching { JSONObject(ev.payloadJson).optString("status") }.getOrNull() == OrderStatus.DELIVERED.name
                }
            val deliveredDevices = deliveredEvents
                .mapNotNull { it.deviceId?.takeIf { d -> d.isNotBlank() } }
                .toSet()
            val hasCompetingDeliveredEvents = deliveredDevices.size > 1
            val hasRealDuplicateEvidence = !dupMetaRaw.isNullOrBlank() || hasCompetingDeliveredEvents

            if (!hasRealDuplicateEvidence) {
                // NEVER post _rev_ entries solely because inferred originDeviceId differs (e.g. legacy snapshots without originHlc).
                // Instead, detect any pre-existing false _rev_ rows created by older app versions and surface them for admin correction.
                val falseRevNotes = mutableListOf<String>()
                val orderNumLabel = orderEntity?.orderNumber?.let { com.example.util.InvoiceNumbering.format(it) } ?: orderId

                val existingDelTxRev = db.accountDao().getTransactionById(delTxRevId)
                if (existingDelTxRev != null && db.accountDao().getTransactionById(delTxRevCorrId) == null) {
                    val accName = db.accountDao().getAccountById(existingDelTxRev.accountId)?.name ?: existingDelTxRev.accountId
                    val amt = IntegrityChecker.formatNum(round2(abs(existingDelTxRev.amount)), false)
                    falseRevNotes.add("عكس تحصيل خاطئ ($amt ج.م في حساب «$accName»)")
                    affected.accountIds.add(existingDelTxRev.accountId)
                } else if (existingDelTxRev != null) {
                    affected.accountIds.add(existingDelTxRev.accountId)
                }

                val existingDelClRev = queryCustomerLedgerRowById(delClRevId)
                if (existingDelClRev != null && queryCustomerLedgerRowById(delClRevCorrId) == null) {
                    val amt = IntegrityChecker.formatNum(round2(existingDelClRev.credit), false)
                    falseRevNotes.add("عكس مديونية عميل خاطئ ($amt ج.م)")
                    affected.customerIds.add(existingDelClRev.customerId)
                } else if (existingDelClRev != null) {
                    affected.customerIds.add(existingDelClRev.customerId)
                }

                val existingShipTxRev = db.accountDao().getTransactionById(shipTxRevId)
                if (existingShipTxRev != null && db.accountDao().getTransactionById(shipTxRevCorrId) == null) {
                    val accName = db.accountDao().getAccountById(existingShipTxRev.accountId)?.name ?: existingShipTxRev.accountId
                    val amt = IntegrityChecker.formatNum(round2(abs(existingShipTxRev.amount)), false)
                    falseRevNotes.add("عكس مصروف شحن خاطئ ($amt ج.م في حساب «$accName»)")
                    affected.accountIds.add(existingShipTxRev.accountId)
                } else if (existingShipTxRev != null) {
                    affected.accountIds.add(existingShipTxRev.accountId)
                }

                val existingShipExpRev = db.expenseDao().getExpenseById(shipExpRevId)
                if (existingShipExpRev != null && db.expenseDao().getExpenseById(shipExpRevCorrId) == null && existingShipTxRev == null) {
                    val amt = IntegrityChecker.formatNum(round2(abs(existingShipExpRev.amount)), false)
                    falseRevNotes.add("سجل مصروف شحن عكسي خاطئ ($amt ج.م)")
                }

                if (falseRevNotes.isNotEmpty()) {
                    val falseConflictId = "${SyncConflictEntity.TYPE_FALSE_DUP_DELIVERY_REVERSAL}:$orderId"
                    val existingFalse = db.syncDao().getConflictById(falseConflictId)
                    db.syncDao().upsertConflict(
                        SyncConflictEntity(
                            id = falseConflictId,
                            type = SyncConflictEntity.TYPE_FALSE_DUP_DELIVERY_REVERSAL,
                            entityType = SyncTableRegistry.TABLE_ORDERS,
                            entityId = orderId,
                            titleAr = "قيود عكسية خاطئة لتسليم الطلب #$orderNumLabel",
                            detailsAr = "وُجدت قيود عكسية (_rev_) للطلب #$orderNumLabel رغم عدم وجود دليل فعلي على تسليم مكرر (غالباً بسبب الانضمام من لقطة قديمة بدون originHlc): ${falseRevNotes.joinToString(" • ")}. لم يُحذف أي سجل — اضغط «تصحيح القيود العكسية الخاطئة» لتسجيل قيود تصحيح حتمية.",
                            createdAt = existingFalse?.createdAt ?: now,
                            resolved = existingFalse?.resolved ?: false
                        )
                    )
                    if (existingFalse == null) conflictsDetected++
                }
                continue
            }

            val winnerDeviceId = originDeviceIdOf(SyncTableRegistry.TABLE_SALES, winnerSaleId)
                ?: dupMeta?.optString("winnerDeviceId")?.takeIf { it.isNotBlank() }
                ?: continue

            val losingDeviceIds = buildSet {
                dupMeta?.optString("loserDeviceId")?.takeIf { it.isNotBlank() }?.let { add(it) }
                addAll(deliveredDevices)
                remove(winnerDeviceId)
            }

            val delTxId = "tx_ord_del_$orderId"
            val delTx = db.accountDao().getTransactionById(delTxId)
            val delTxDev = originDeviceIdOf(SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS, delTxId)
            val delClId = "cl_ord_del_$orderId"
            val delCl = queryCustomerLedgerRowById(delClId)
            val delClDev = originDeviceIdOf(SyncTableRegistry.TABLE_CUSTOMER_LEDGER, delClId)
            val shipTxId = "tx_ord_ship_$orderId"
            val shipTx = db.accountDao().getTransactionById(shipTxId)
            val shipTxDev = originDeviceIdOf(SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS, shipTxId)
            val shipExpId = "exp_ord_ship_$orderId"
            val shipExp = db.expenseDao().getExpenseById(shipExpId)
            val shipExpDev = originDeviceIdOf(SyncTableRegistry.TABLE_EXPENSES, shipExpId)

            val orderNumLabel = dupMeta?.optString("orderNumLabel")?.takeIf { it.isNotBlank() }
                ?: orderEntity?.orderNumber?.let { com.example.util.InvoiceNumbering.format(it) }
                ?: orderId
            val winnerInvNum = winnerSale?.invoiceNumber ?: dupMeta?.optLong("winnerInvoiceNumber", 0L) ?: 0L
            val winnerInvLabel = if (winnerInvNum > 0L) com.example.util.InvoiceNumbering.format(winnerInvNum) else winnerSaleId
            val loserInvNum = dupMeta?.optLong("loserInvoiceNumber", 0L) ?: 0L
            val loserInvLabel = if (loserInvNum > 0L) com.example.util.InvoiceNumbering.format(loserInvNum) else "—"
            val winnerAccName = winnerSale?.accountId?.let { db.accountDao().getAccountById(it)?.name ?: it }
                ?: dupMeta?.optString("winnerAccountName")?.takeIf { it.isNotBlank() }
                ?: "آجل/غير محدد"
            val loserAccName = dupMeta?.optString("loserAccountName")?.takeIf { it.isNotBlank() }
                ?: "آجل/غير محدد"

            val reversedNotes = mutableListOf<String>()

            // 1) Losing delivery cash collection (tx_ord_del_$orderId)
            if (delTx != null && delTxDev != null && delTxDev in losingDeviceIds && round2(delTx.amount) > 0.0) {
                val amt = round2(delTx.amount)
                if (db.accountDao().getTransactionById(delTxRevId) == null) {
                    db.accountDao().insertTransaction(
                        FinancialTransactionEntity(
                            id = delTxRevId,
                            accountId = delTx.accountId,
                            type = TransactionType.ADJUSTMENT.name,
                            amount = -amt,
                            referenceId = winnerSaleId,
                            referenceNumber = "INV-$winnerInvNum",
                            category = "تصحيح تسليم مكرر",
                            paymentMethod = delTx.paymentMethod.ifBlank { "تصحيح" },
                            notes = "قيد عكسي لإلغاء تحصيل تسليم مكرر (خاسر) للطلب #$orderNumLabel",
                            userId = delTx.userId,
                            date = delTx.date
                        )
                    )
                }
                affected.accountIds.add(delTx.accountId)
                val accName = db.accountDao().getAccountById(delTx.accountId)?.name ?: delTx.accountId
                reversedNotes.add("عكس تحصيل التسليم الخاسر (${IntegrityChecker.formatNum(amt, false)} ج.م من حساب «$accName»)")
            } else {
                val revTx = db.accountDao().getTransactionById(delTxRevId)
                if (revTx != null) {
                    val accName = db.accountDao().getAccountById(revTx.accountId)?.name ?: revTx.accountId
                    reversedNotes.add("عكس تحصيل التسليم الخاسر (${IntegrityChecker.formatNum(round2(abs(revTx.amount)), false)} ج.م من حساب «$accName»)")
                    affected.accountIds.add(revTx.accountId)
                }
            }

            // 2) Losing delivery customer debt (cl_ord_del_$orderId)
            if (delCl != null && delClDev != null && delClDev in losingDeviceIds && round2(delCl.debit) > 0.0) {
                val amt = round2(delCl.debit)
                if (queryCustomerLedgerRowById(delClRevId) == null) {
                    db.customerLedgerDao().insertEntry(
                        CustomerLedgerEntryEntity(
                            id = delClRevId,
                            customerId = delCl.customerId,
                            type = CustomerLedgerType.ADJUSTMENT.name,
                            debit = 0.0,
                            credit = amt,
                            runningBalance = 0.0,
                            refId = winnerSaleId,
                            refNumber = "INV-$winnerInvNum",
                            notes = "قيد عكسي لإلغاء مديونية تسليم مكرر (خاسر) للطلب #$orderNumLabel",
                            userId = delCl.userId,
                            date = delCl.date
                        )
                    )
                }
                affected.customerIds.add(delCl.customerId)
                reversedNotes.add("عكس مديونية العميل من التسليم الخاسر (${IntegrityChecker.formatNum(amt, false)} ج.م)")
            } else {
                val revCl = queryCustomerLedgerRowById(delClRevId)
                if (revCl != null) {
                    reversedNotes.add("عكس مديونية العميل من التسليم الخاسر (${IntegrityChecker.formatNum(round2(revCl.credit), false)} ج.م)")
                    affected.customerIds.add(revCl.customerId)
                }
            }

            // 3) Losing delivery shipping expense transaction (tx_ord_ship_$orderId)
            if (shipTx != null && shipTxDev != null && shipTxDev in losingDeviceIds && round2(shipTx.amount) > 0.0) {
                val amt = round2(shipTx.amount)
                if (db.accountDao().getTransactionById(shipTxRevId) == null) {
                    db.accountDao().insertTransaction(
                        FinancialTransactionEntity(
                            id = shipTxRevId,
                            accountId = shipTx.accountId,
                            type = TransactionType.ADJUSTMENT.name,
                            amount = amt,
                            referenceId = orderId,
                            referenceNumber = "ORD-${orderEntity?.orderNumber ?: 0L}",
                            category = "تصحيح تسليم مكرر",
                            paymentMethod = shipTx.paymentMethod.ifBlank { "تصحيح" },
                            notes = "قيد عكسي لإلغاء مصروف شحن تسليم مكرر (خاسر) للطلب #$orderNumLabel",
                            userId = shipTx.userId,
                            date = shipTx.date
                        )
                    )
                }
                affected.accountIds.add(shipTx.accountId)
                val accName = db.accountDao().getAccountById(shipTx.accountId)?.name ?: shipTx.accountId
                reversedNotes.add("عكس خصم مصروف شحن التسليم الخاسر (${IntegrityChecker.formatNum(amt, false)} ج.م إلى حساب «$accName»)")
            } else {
                val revShipTx = db.accountDao().getTransactionById(shipTxRevId)
                if (revShipTx != null) {
                    val accName = db.accountDao().getAccountById(revShipTx.accountId)?.name ?: revShipTx.accountId
                    reversedNotes.add("عكس خصم مصروف شحن التسليم الخاسر (${IntegrityChecker.formatNum(round2(revShipTx.amount), false)} ج.م إلى حساب «$accName»)")
                    affected.accountIds.add(revShipTx.accountId)
                }
            }

            // 4) Losing delivery shipping expense record (exp_ord_ship_$orderId)
            if (shipExp != null && shipExpDev != null && shipExpDev in losingDeviceIds && round2(shipExp.amount) > 0.0) {
                val amt = round2(shipExp.amount)
                if (db.expenseDao().getExpenseById(shipExpRevId) == null) {
                    db.expenseDao().insertExpense(
                        ExpenseEntity(
                            id = shipExpRevId,
                            category = shipExp.category,
                            amount = -amt,
                            accountId = shipExp.accountId,
                            accountName = shipExp.accountName,
                            notes = "قيد عكسي لمصروف شحن تسليم مكرر (خاسر) للطلب #$orderNumLabel",
                            userId = shipExp.userId,
                            date = shipExp.date,
                            orderId = orderId
                        )
                    )
                }
                if (shipTx == null) {
                    reversedNotes.add("عكس مصروف شحن التسليم الخاسر (${IntegrityChecker.formatNum(amt, false)} ج.م)")
                }
            } else if (db.expenseDao().getExpenseById(shipExpRevId) != null && shipTx == null) {
                val revExp = db.expenseDao().getExpenseById(shipExpRevId)!!
                reversedNotes.add("عكس مصروف شحن التسليم الخاسر (${IntegrityChecker.formatNum(round2(abs(revExp.amount)), false)} ج.م)")
            }

            val reversedSummary = if (reversedNotes.isNotEmpty()) {
                " القيود العكسية المسجّلة: ${reversedNotes.joinToString(" • ")}."
            } else {
                " دون تكرار خصم المخزون أو التحصيل."
            }
            val baseDetails = "تم تسليم نفس الطلب من جهازين أثناء العمل دون اتصال. تم اعتماد التسليم الأقدم بالترتيب الزمني (فاتورة #$winnerInvLabel — الحساب المستلم: $winnerAccName) وتجاهل التسليم الآخر (فاتورة #$loserInvLabel — الحساب: $loserAccName).$reversedSummary"
            db.syncDao().upsertConflict(
                SyncConflictEntity(
                    id = dupConflictId,
                    type = SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY,
                    entityType = SyncTableRegistry.TABLE_ORDERS,
                    entityId = orderId,
                    titleAr = "تعارض تسليم مكرر للطلب #$orderNumLabel",
                    detailsAr = baseDetails,
                    createdAt = existingDupConflict?.createdAt ?: now,
                    resolved = existingDupConflict?.resolved ?: false
                )
            )
            if (existingDupConflict == null) conflictsDetected++
        }

        return conflictsDetected
    }

    private data class StockMoveRef(
        val id: String,
        val qtyChange: Double,
        val type: String,
        val referenceId: String?,
        val referenceNumber: String
    )
}
