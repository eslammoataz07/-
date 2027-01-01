package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.round2
import com.example.util.sumMoney
import kotlinx.coroutines.flow.first
import java.util.UUID

data class CustomerPaymentAllocation(
    val saleId: String,
    val invoiceNumber: Long,
    val amountApplied: Double,
    val invoiceRemainingAfter: Double
)

data class CustomerPaymentReceipt(
    val receiptNumber: String,
    val date: Long,
    val customerId: String,
    val customerName: String,
    val customerPhone: String,
    val accountId: String,
    val accountName: String,
    val paymentMethod: String,
    val totalAmount: Double,
    val excessCreditAmount: Double,
    val balanceBefore: Double,
    val balanceAfter: Double,
    val allocations: List<CustomerPaymentAllocation>,
    val notes: String,
    val userName: String,
    val isVoided: Boolean = false
)

data class SupplierPaymentAllocation(
    val purchaseId: String,
    val invoiceNumber: Long,
    val amountApplied: Double,
    val purchaseRemainingAfter: Double
)

data class SupplierPaymentReceipt(
    val voucherNumber: String,
    val date: Long,
    val supplierId: String,
    val supplierName: String,
    val supplierPhone: String,
    val accountId: String,
    val accountName: String,
    val paymentMethod: String,
    val totalAmount: Double,
    val excessCreditAmount: Double,
    val balanceBefore: Double,
    val balanceAfter: Double,
    val allocations: List<SupplierPaymentAllocation>,
    val notes: String,
    val userName: String,
    val isVoided: Boolean = false
)

/**
 * Internal domain delegate for Treasury Accounts, Customer/Supplier Payments,
 * Personal Withdrawals/Deposits, Transfers, Expenses/Incomes, and Reconciliation.
 */
internal class StoreFinanceLedgerDelegate(
    private val db: AppDatabase,
    private val repo: StoreRepository
) {
    internal suspend fun allocateNextReceiptNumber(deviceIdx: Int): String {
        val idx = deviceIdx.coerceIn(
            com.example.util.InvoiceNumbering.MIN_DEVICE_INDEX,
            com.example.util.InvoiceNumbering.MAX_DEVICE_INDEX
        )
        val rangeStart = com.example.util.InvoiceNumbering.rangeStart(idx)
        val normalRangeEnd = com.example.util.InvoiceNumbering.normalRangeEnd(idx)
        val rangeLimit = com.example.util.InvoiceNumbering.rangeEnd(idx)
        val maxNormalSeq = com.example.util.InvoiceNumbering.CONFLICT_SUBRANGE_OFFSET - 1L

        val dao = db.customerLedgerDao()
        val maxInRange: Long? = if (idx == 0) {
            dao.getMaxReceiptSeqInRange(
                lowerBound = "RCP-0",
                upperBound = "RCP-:",
                substrStart = 5, // after "RCP-"
                minVal = rangeStart,
                maxVal = normalRangeEnd
            )
        } else {
            val upperPrefix = "RCP-D$idx-"
            val lowerPrefix = "RCP-d$idx-"
            val maxUpperSeq = dao.getMaxReceiptSeqInRange(
                lowerBound = "${upperPrefix}0",
                upperBound = "${upperPrefix}:",
                substrStart = upperPrefix.length + 1,
                minVal = 0L,
                maxVal = maxNormalSeq
            )?.let { com.example.util.InvoiceNumbering.compose(idx, it) }

            val maxLowerSeq = dao.getMaxReceiptSeqInRange(
                lowerBound = "${lowerPrefix}0",
                upperBound = "${lowerPrefix}:",
                substrStart = lowerPrefix.length + 1,
                minVal = 0L,
                maxVal = maxNormalSeq
            )?.let { com.example.util.InvoiceNumbering.compose(idx, it) }

            val maxRawNumeric = dao.getMaxReceiptSeqInRange(
                lowerBound = "RCP-$rangeStart",
                upperBound = "RCP-${normalRangeEnd + 1L}",
                substrStart = 5,
                minVal = rangeStart,
                maxVal = normalRangeEnd
            )

            listOfNotNull(maxUpperSeq, maxLowerSeq, maxRawNumeric).maxOrNull()
        }

        var candidate = com.example.util.InvoiceNumbering.nextNumber(idx, maxInRange, 3000L)
        while (dao.receiptRefExists("RCP-${com.example.util.InvoiceNumbering.format(candidate)}")) {
            candidate++
            if (candidate > rangeLimit) {
                throw IllegalStateException("نفدت أرقام إيصالات التحصيل المتاحة لنطاق الجهاز #$idx")
            }
        }
        return "RCP-${com.example.util.InvoiceNumbering.format(candidate)}"
    }

    suspend fun payoutCustomerCredit(
        customerId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_COLLECT, "صرف رصيد للعميل")
        val roundedAmount = round2(amount)
        require(roundedAmount > 0) { "مبلغ الصرف يجب أن يكون أكبر من الصفر" }
        require(accountId.isNotBlank()) { "يجب تحديد الخزينة أو الحساب" }
        val account = db.accountDao().getAccountById(accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل غير موجود")
        val availableCredit = if (customer.balance < 0) round2(-customer.balance) else 0.0
        require(roundedAmount <= availableCredit + 0.001) { "المبلغ يتجاوز الرصيد الدائن المتاح ($availableCredit ج.م)" }

        repo.postCustomerEntry(
            customerId = customerId,
            type = CustomerLedgerType.CREDIT_PAYOUT.name,
            debit = roundedAmount,
            credit = 0.0,
            userId = currentUser?.id ?: "",
            notes = "صرف رصيد دائن نقداً: $notes"
        )

        db.accountDao().adjustAccountBalance(accountId, -roundedAmount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.CUSTOMER_CREDIT_PAYOUT.name,
                amount = roundedAmount,
                referenceId = customerId,
                referenceNumber = "PAYOUT-CREDIT",
                category = "صرف رصيد دائن",
                paymentMethod = account.name,
                notes = "صرف رصيد دائن للعميل ${customer.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "صرف رصيد دائن لعميل",
                details = "صرف $roundedAmount ج.م نقداً للعميل ${customer.name}"
            )
        )
    }

    suspend fun adjustCustomerBalance(
        customerId: String,
        newBalance: Double,
        reason: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_ADJUST_BALANCE, "تعديل رصيد العميل")
        require(reason.isNotBlank()) { "سبب التسوية إجباري" }
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل غير موجود")
        val oldBalance = round2(customer.balance)
        val roundedNewBalance = round2(newBalance)
        val diff = round2(roundedNewBalance - oldBalance)
        if (diff != 0.0) {
            val debit = if (diff > 0) diff else 0.0
            val credit = if (diff < 0) -diff else 0.0
            repo.postCustomerEntry(
                customerId = customerId,
                type = CustomerLedgerType.ADJUSTMENT.name,
                debit = debit,
                credit = credit,
                userId = currentUser?.id ?: "",
                notes = "تسوية رصيد: $reason"
            )
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تسوية رصيد عميل",
                details = "تعديل رصيد العميل ${customer.name} من $oldBalance إلى $roundedNewBalance ج.م - السبب: $reason"
            )
        )
    }

    // Customer Debt Payment (backward-compatible wrapper delegating to full receipt flow)
    suspend fun recordCustomerPayment(
        customerId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) {
        recordCustomerPaymentWithReceipt(
            customerId = customerId,
            amount = amount,
            accountId = accountId,
            notes = notes,
            currentUser = currentUser
        )
    }

    /**
     * Collects a customer payment inside a single Room transaction:
     * - Validates permission, account existence, positive amount, and non-future paymentDate.
     * - Allocates a cross-device unique receipt number `RCP-...` using InvoiceNumbering.
     * - Pays targetSaleId first (if provided), then open invoices FIFO, posting one PAYMENT ledger
     *   entry per invoice (`refId = sale.id`, `refNumber = receiptNo`) plus one for excess credit (`refId = null`).
     * - Records one `CUSTOMER_PAYMENT` financial transaction with `referenceNumber = receiptNo`.
     */
    suspend fun recordCustomerPaymentWithReceipt(
        customerId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?,
        paymentDate: Long = System.currentTimeMillis(),
        paymentMethod: String = "",
        targetSaleId: String? = null
    ): CustomerPaymentReceipt = db.withTransaction {
        val actor = repo.requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_COLLECT, "تحصيل دفعة من العميل")
        val roundedAmount = round2(amount)
        require(roundedAmount > 0.0) { "مبلغ التحصيل يجب أن يكون أكبر من الصفر" }
        require(accountId.isNotBlank()) { "يجب تحديد الخزينة أو الحساب للتحصيل" }
        val account = db.accountDao().getAccountById(accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
        val now = System.currentTimeMillis()
        if (paymentDate > now + 60_000L) {
            throw IllegalArgumentException("لا يمكن تسجيل دفعة تحصيل بتاريخ مستقبلي")
        }
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل غير موجود")

        val balanceBefore = round2(customer.balance)
        val receiptNumber = allocateNextReceiptNumber(repo.currentDeviceIndex())
        val effectiveMethod = paymentMethod.trim().ifBlank { account.name }
        val cleanNotes = notes.trim()

        // Build ordered open invoices list (targetSaleId first if specified, then FIFO)
        val openInvoices = db.saleDao().getOpenInvoicesForCustomer(customerId)
        val orderedInvoices: List<SaleEntity> = if (!targetSaleId.isNullOrBlank()) {
            val targetSale = openInvoices.firstOrNull { it.id == targetSaleId }
                ?: throw IllegalArgumentException("الفاتورة المحددة غير مفتوحة أو لا تخص هذا العميل")
            listOf(targetSale) + openInvoices.filter { it.id != targetSaleId }
        } else {
            openInvoices
        }

        var remainingToDistribute = roundedAmount
        val allocations = mutableListOf<CustomerPaymentAllocation>()
        val methodSuffix = if (effectiveMethod.isNotBlank()) " ($effectiveMethod)" else ""
        val noteSuffix = if (cleanNotes.isNotBlank()) " - $cleanNotes" else ""

        for (sale in orderedInvoices) {
            if (remainingToDistribute <= 0.0001) break
            val unpaidInvoiceRemaining = round2(maxOf(0.0, sale.remainingAmount - sale.debtOffsetAmount))
            if (unpaidInvoiceRemaining > 0.0001) {
                val payForThis = round2(minOf(unpaidInvoiceRemaining, remainingToDistribute))
                val newPaid = round2(sale.paidAmount + payForThis)
                val newRemaining = round2(maxOf(0.0, sale.remainingAmount - payForThis))
                val remainingAfter = round2(maxOf(0.0, newRemaining - sale.debtOffsetAmount))
                db.saleDao().updateSale(sale.copy(paidAmount = newPaid, remainingAmount = newRemaining))

                val invNumFormatted = com.example.util.InvoiceNumbering.format(sale.invoiceNumber)
                repo.postCustomerEntry(
                    customerId = customerId,
                    type = CustomerLedgerType.PAYMENT.name,
                    debit = 0.0,
                    credit = payForThis,
                    refId = sale.id,
                    refNumber = receiptNumber,
                    userId = actor.id,
                    notes = "سداد فاتورة #$invNumFormatted$methodSuffix$noteSuffix",
                    date = paymentDate
                )
                allocations.add(
                    CustomerPaymentAllocation(
                        saleId = sale.id,
                        invoiceNumber = sale.invoiceNumber,
                        amountApplied = payForThis,
                        invoiceRemainingAfter = remainingAfter
                    )
                )
                remainingToDistribute = round2(remainingToDistribute - payForThis)
            }
        }

        val excessCredit = if (remainingToDistribute > 0.005) round2(remainingToDistribute) else 0.0
        if (excessCredit > 0.0) {
            repo.postCustomerEntry(
                customerId = customerId,
                type = CustomerLedgerType.PAYMENT.name,
                debit = 0.0,
                credit = excessCredit,
                refId = null,
                refNumber = receiptNumber,
                userId = actor.id,
                notes = if (allocations.isEmpty()) {
                    "سداد دفعة من العميل$methodSuffix$noteSuffix"
                } else {
                    "رصيد دائن زائد من إيصال $receiptNumber$methodSuffix$noteSuffix"
                },
                date = paymentDate
            )
        }

        val balanceAfter = round2(db.customerDao().getCustomerById(customerId)?.balance ?: (balanceBefore - roundedAmount))

        // Receive cash into treasury account (single transaction linked by receiptNumber)
        db.accountDao().adjustAccountBalance(accountId, roundedAmount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.CUSTOMER_PAYMENT.name,
                amount = roundedAmount,
                referenceId = customerId,
                referenceNumber = receiptNumber,
                category = "تحصيل مديونية",
                paymentMethod = effectiveMethod,
                notes = "تحصيل إيصال $receiptNumber من العميل ${customer.name}$methodSuffix$noteSuffix",
                date = paymentDate,
                userId = actor.id
            )
        )

        val allocSummary = if (allocations.isNotEmpty()) {
            " | فواتير: " + allocations.joinToString("، ") { "#${com.example.util.InvoiceNumbering.format(it.invoiceNumber)} (${it.amountApplied})" }
        } else ""
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "تحصيل من عميل",
                details = "إيصال $receiptNumber: تحصيل $roundedAmount ج.م من ${customer.name} إلى ${account.name}$allocSummary"
            )
        )

        CustomerPaymentReceipt(
            receiptNumber = receiptNumber,
            date = paymentDate,
            customerId = customer.id,
            customerName = customer.name,
            customerPhone = customer.phone,
            accountId = account.id,
            accountName = account.name,
            paymentMethod = effectiveMethod,
            totalAmount = roundedAmount,
            excessCreditAmount = excessCredit,
            balanceBefore = balanceBefore,
            balanceAfter = balanceAfter,
            allocations = allocations,
            notes = cleanNotes,
            userName = actor.fullName,
            isVoided = false
        )
    }

    /**
     * Reconstructs a [CustomerPaymentReceipt] by receiptNumber from persisted ledger & treasury records.
     */
    suspend fun getReceiptByNumber(receiptNumber: String): CustomerPaymentReceipt? {
        val cleanRef = receiptNumber.trim()
        if (cleanRef.isEmpty()) return null
        val entries = db.customerLedgerDao().getEntriesByRefNumber(cleanRef)
            .filter { it.type == CustomerLedgerType.PAYMENT.name }
        if (entries.isEmpty()) return null

        val customerId = entries.first().customerId
        val customer = db.customerDao().getCustomerById(customerId)
        val totalAmount = sumMoney(entries.map { it.credit })
        val excessCredit = sumMoney(entries.filter { it.refId.isNullOrBlank() }.map { it.credit })
        val firstEntry = entries.first()
        val lastEntry = entries.last()
        val balanceAfter = round2(lastEntry.runningBalance)
        val balanceBefore = round2(balanceAfter + totalAmount)

        val tx = db.accountDao().getTransactionByTypeAndRef(TransactionType.CUSTOMER_PAYMENT.name, cleanRef)
        val account = tx?.accountId?.let { db.accountDao().getAccountById(it) }
        val user = firstEntry.userId.takeIf { it.isNotBlank() }?.let { db.userDao().getUserById(it) }
        val isVoided = db.customerLedgerDao().getEntriesByRefNumber("VOID-$cleanRef")
            .any { it.type == CustomerLedgerType.VOID.name }

        val allocations = entries.filter { !it.refId.isNullOrBlank() }.mapNotNull { entry ->
            val sale = entry.refId?.let { db.saleDao().getSaleById(it) }
            if (sale != null) {
                CustomerPaymentAllocation(
                    saleId = sale.id,
                    invoiceNumber = sale.invoiceNumber,
                    amountApplied = round2(entry.credit),
                    invoiceRemainingAfter = round2(maxOf(0.0, sale.remainingAmount - sale.debtOffsetAmount))
                )
            } else null
        }

        return CustomerPaymentReceipt(
            receiptNumber = cleanRef,
            date = firstEntry.date,
            customerId = customerId,
            customerName = customer?.name ?: "عميل",
            customerPhone = customer?.phone ?: "",
            accountId = account?.id ?: tx?.accountId.orEmpty(),
            accountName = account?.name ?: "الخزينة",
            paymentMethod = tx?.paymentMethod?.takeIf { it.isNotBlank() } ?: account?.name ?: "",
            totalAmount = totalAmount,
            excessCreditAmount = excessCredit,
            balanceBefore = balanceBefore,
            balanceAfter = balanceAfter,
            allocations = allocations,
            notes = firstEntry.notes,
            userName = user?.fullName ?: "النظام",
            isVoided = isVoided
        )
    }

    /**
     * Atomically voids a customer payment receipt:
     * - Requires `CUSTOMERS_ADJUST_BALANCE` permission and a non-blank reason.
     * - Idempotent: rejects if already voided.
     * - Prevents treasury account from going negative unless actor is ADMIN.
     * - Restores `paidAmount`/`remainingAmount` on all invoices paid by this receipt.
     * - Posts reversing `VOID` ledger entries mirroring each original entry (`refNumber = "VOID-$receiptNumber"`).
     * - Reverses treasury via `adjustAccountBalance(accountId, -total)` + signed `ADJUSTMENT(-total)` transaction.
     */
    suspend fun voidCustomerPayment(
        receiptNumber: String,
        reason: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        val actor = repo.requireAuthorizedActor(
            currentUser,
            Permissions.CUSTOMERS_ADJUST_BALANCE,
            "إلغاء دفعة تحصيل عميل"
        )
        val cleanReceipt = receiptNumber.trim()
        require(cleanReceipt.isNotEmpty()) { "رقم إيصال التحصيل مطلوب" }
        val cleanReason = reason.trim()
        require(cleanReason.isNotEmpty()) { "سبب إلغاء دفعة التحصيل إجباري" }

        val originalEntries = db.customerLedgerDao().getEntriesByRefNumber(cleanReceipt)
            .filter { it.type == CustomerLedgerType.PAYMENT.name }
        if (originalEntries.isEmpty()) {
            throw IllegalArgumentException("لم يتم العثور على إيصال التحصيل ($cleanReceipt)")
        }

        val voidRef = "VOID-$cleanReceipt"
        val existingVoids = db.customerLedgerDao().getEntriesByRefNumber(voidRef)
            .filter { it.type == CustomerLedgerType.VOID.name }
        if (existingVoids.isNotEmpty()) {
            throw IllegalStateException("تم إلغاء إيصال التحصيل ($cleanReceipt) مسبقاً")
        }

        val customerId = originalEntries.first().customerId
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل المرتبط بالإيصال غير موجود")
        val totalAmount = sumMoney(originalEntries.map { it.credit })
        require(totalAmount > 0.0) { "قيمة الإيصال غير صالحة للإلغاء" }

        val originalTx = db.accountDao().getTransactionByTypeAndRef(
            TransactionType.CUSTOMER_PAYMENT.name,
            cleanReceipt
        )
        if (originalTx != null && originalTx.accountId.isNotBlank()) {
            val account = db.accountDao().getAccountById(originalTx.accountId)
            if (account != null && round2(account.balance - totalAmount) < -0.005) {
                if (actor.role != UserRole.ADMIN.name) {
                    throw IllegalStateException(
                        "لا يمكن إلغاء الدفعة لأن رصيد الخزينة (${account.name}: ${round2(account.balance)} ج.م) سيصبح سالباً. يتطلب صلاحية المدير العام."
                    )
                }
            }
        }

        // 1. Post reversing VOID ledger entries mirroring each original entry
        val now = System.currentTimeMillis()
        for (entry in originalEntries) {
            repo.postCustomerEntry(
                customerId = customerId,
                type = CustomerLedgerType.VOID.name,
                debit = round2(entry.credit),
                credit = 0.0,
                refId = entry.refId,
                refNumber = voidRef,
                userId = actor.id,
                notes = "إلغاء إيصال تحصيل $cleanReceipt: $cleanReason",
                date = now
            )
        }

        // 2. Deterministically recompute paidAmount & remainingAmount across the customer's sales
        //    (exact mirror of LedgerRecomputer, accurately respecting paidAtSale, creditAtSale,
        //     partial returns / debtOffsetAmount, other active receipts, and excess credit pool)
        val allCustomerLedger = db.customerLedgerDao().getLedgerForCustomerSync(customerId)
        val directPaidBySaleId = mutableMapOf<String, Double>()
        var unallocatedPool = 0.0
        for (lEntry in allCustomerLedger) {
            val isPayment = lEntry.type == CustomerLedgerType.PAYMENT.name
            val isReceiptVoid = lEntry.type == CustomerLedgerType.VOID.name && lEntry.refNumber.startsWith("VOID-RCP-")
            if (!isPayment && !isReceiptVoid) continue
            val delta = if (isPayment) round2(lEntry.credit) else -round2(lEntry.debit)
            val refSaleId = lEntry.refId?.takeIf { it.isNotBlank() }
            if (refSaleId != null) {
                directPaidBySaleId[refSaleId] = round2((directPaidBySaleId[refSaleId] ?: 0.0) + delta)
            } else {
                unallocatedPool = round2(unallocatedPool + delta)
            }
        }
        if (unallocatedPool < 0.0) unallocatedPool = 0.0

        val voidedDirectBySaleId = mutableMapOf<String, Double>()
        for (entry in originalEntries) {
            val saleId = entry.refId?.takeIf { it.isNotBlank() } ?: continue
            voidedDirectBySaleId[saleId] = round2((voidedDirectBySaleId[saleId] ?: 0.0) + round2(entry.credit))
        }

        val customerSales = db.saleDao().getSalesByCustomerAscSync(customerId)
        val returnsBySaleId = linkedMapOf<String, List<ReturnEntity>>()
        val allCustomerReturnIds = mutableListOf<String>()
        for (s in customerSales) {
            val rets = db.returnDao().getReturnsForInvoice(s.id)
            returnsBySaleId[s.id] = rets
            for (r in rets) allCustomerReturnIds.add(r.id)
        }
        val derivedDebtOffsetBySaleId = mutableMapOf<String, Double>()
        val allocatedReturnIds = mutableSetOf<String>()
        val legacyOffsetKeys = mutableSetOf<Pair<String, String>>()
        for (lEntry in allCustomerLedger) {
            if (lEntry.type != CustomerLedgerType.RETURN_DEBT_OFFSET.name) continue
            val refSaleId = lEntry.refId?.takeIf { it.isNotBlank() }
            if (refSaleId != null) {
                derivedDebtOffsetBySaleId[refSaleId] = round2((derivedDebtOffsetBySaleId[refSaleId] ?: 0.0) + round2(lEntry.credit))
            }
            if (lEntry.id.startsWith("ret_offset_")) {
                val matchedReturnId = allCustomerReturnIds.firstOrNull { retId ->
                    lEntry.id.startsWith("ret_offset_${retId}_")
                }
                if (matchedReturnId != null) allocatedReturnIds.add(matchedReturnId)
            } else if (refSaleId != null && lEntry.refNumber.isNotBlank()) {
                legacyOffsetKeys.add(refSaleId to lEntry.refNumber)
            }
        }
        for (s in customerSales) {
            for (ret in returnsBySaleId[s.id].orEmpty()) {
                if (ret.debtOffset > 0.0001 &&
                    ret.id !in allocatedReturnIds &&
                    (ret.originalInvoiceId to "RET-${ret.returnNumber}") !in legacyOffsetKeys
                ) {
                    derivedDebtOffsetBySaleId[s.id] = round2((derivedDebtOffsetBySaleId[s.id] ?: 0.0) + ret.debtOffset)
                }
            }
        }

        var remainingPool = unallocatedPool
        for (sale in customerSales) {
            if (sale.status == SaleStatus.VOIDED.name) continue
            val debtOffset = if (derivedDebtOffsetBySaleId.containsKey(sale.id) || returnsBySaleId[sale.id].orEmpty().isNotEmpty()) {
                round2(derivedDebtOffsetBySaleId[sale.id] ?: 0.0)
            } else {
                round2(sale.debtOffsetAmount)
            }

            val newPaid: Double
            val newRemaining: Double
            if (sale.paidAtSale > 0.0 || sale.creditAtSale > 0.0) {
                val basePaid = round2(sale.paidAtSale)
                val baseCredit = round2(sale.creditAtSale)
                val allocatable = round2(maxOf(0.0, baseCredit - debtOffset))
                val directForThis = round2((directPaidBySaleId[sale.id] ?: 0.0).coerceIn(0.0, allocatable))
                val remainingAllocatable = round2(maxOf(0.0, allocatable - directForThis))
                val fifoForThis = if (remainingPool > 0.0001 && remainingAllocatable > 0.0001) {
                    round2(minOf(remainingAllocatable, remainingPool)).also {
                        remainingPool = round2(remainingPool - it)
                    }
                } else {
                    0.0
                }
                val totalAppliedAfterSale = round2(directForThis + fifoForThis)
                newPaid = round2(basePaid + totalAppliedAfterSale)
                newRemaining = round2(maxOf(0.0, baseCredit - totalAppliedAfterSale))
            } else {
                // Legacy pre-v14 sale without paidAtSale/creditAtSale snapshot
                val amountToRestore = voidedDirectBySaleId[sale.id] ?: 0.0
                if (amountToRestore > 0.0) {
                    newPaid = round2(maxOf(0.0, sale.paidAmount - amountToRestore))
                    newRemaining = round2(minOf(sale.finalAmount, sale.remainingAmount + amountToRestore))
                } else {
                    newPaid = sale.paidAmount
                    newRemaining = sale.remainingAmount
                }
            }

            if (Math.abs(sale.paidAmount - newPaid) > 0.001 ||
                Math.abs(sale.remainingAmount - newRemaining) > 0.001 ||
                Math.abs(sale.debtOffsetAmount - debtOffset) > 0.001
            ) {
                db.saleDao().updateSale(
                    sale.copy(
                        paidAmount = newPaid,
                        remainingAmount = newRemaining,
                        debtOffsetAmount = debtOffset
                    )
                )
            }
        }

        // 3. Reverse treasury with signed negative ADJUSTMENT (keeps ProjectCashCalculator & LedgerRecomputer exact)
        if (originalTx != null && originalTx.accountId.isNotBlank()) {
            db.accountDao().adjustAccountBalance(originalTx.accountId, -totalAmount)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = originalTx.accountId,
                    type = TransactionType.ADJUSTMENT.name,
                    amount = -totalAmount,
                    referenceId = customerId,
                    referenceNumber = voidRef,
                    category = "إلغاء تحصيل عميل",
                    paymentMethod = originalTx.paymentMethod,
                    notes = "عكس إلغاء إيصال تحصيل $cleanReceipt للعميل ${customer.name} - السبب: $cleanReason",
                    date = now,
                    userId = actor.id
                )
            )
        }

        // 4. Audit log
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "إلغاء دفعة تحصيل عميل",
                details = "إلغاء إيصال $cleanReceipt بمبلغ $totalAmount ج.م للعميل ${customer.name} - السبب: $cleanReason"
            )
        )
    }

    internal suspend fun allocateNextSupplierPaymentNumber(deviceIdx: Int): String {
        val idx = deviceIdx.coerceIn(
            com.example.util.InvoiceNumbering.MIN_DEVICE_INDEX,
            com.example.util.InvoiceNumbering.MAX_DEVICE_INDEX
        )
        val rangeStart = com.example.util.InvoiceNumbering.rangeStart(idx)
        val normalRangeEnd = com.example.util.InvoiceNumbering.normalRangeEnd(idx)
        val rangeLimit = com.example.util.InvoiceNumbering.rangeEnd(idx)
        val maxNormalSeq = com.example.util.InvoiceNumbering.CONFLICT_SUBRANGE_OFFSET - 1L

        val dao = db.supplierLedgerDao()
        val maxInRange: Long? = if (idx == 0) {
            dao.getMaxPaymentSeqInRange(
                lowerBound = "PAY-SUPP-0",
                upperBound = "PAY-SUPP-:",
                substrStart = 10, // after "PAY-SUPP-"
                minVal = rangeStart,
                maxVal = normalRangeEnd
            )
        } else {
            val upperPrefix = "PAY-SUPP-D$idx-"
            val lowerPrefix = "PAY-SUPP-d$idx-"
            val maxUpperSeq = dao.getMaxPaymentSeqInRange(
                lowerBound = "${upperPrefix}0",
                upperBound = "${upperPrefix}:",
                substrStart = upperPrefix.length + 1,
                minVal = 0L,
                maxVal = maxNormalSeq
            )?.let { com.example.util.InvoiceNumbering.compose(idx, it) }

            val maxLowerSeq = dao.getMaxPaymentSeqInRange(
                lowerBound = "${lowerPrefix}0",
                upperBound = "${lowerPrefix}:",
                substrStart = lowerPrefix.length + 1,
                minVal = 0L,
                maxVal = maxNormalSeq
            )?.let { com.example.util.InvoiceNumbering.compose(idx, it) }

            val maxRawNumeric = dao.getMaxPaymentSeqInRange(
                lowerBound = "PAY-SUPP-$rangeStart",
                upperBound = "PAY-SUPP-${normalRangeEnd + 1L}",
                substrStart = 10,
                minVal = rangeStart,
                maxVal = normalRangeEnd
            )

            listOfNotNull(maxUpperSeq, maxLowerSeq, maxRawNumeric).maxOrNull()
        }

        var candidate = com.example.util.InvoiceNumbering.nextNumber(idx, maxInRange, 4000L)
        while (dao.paymentRefExists("PAY-SUPP-${com.example.util.InvoiceNumbering.format(candidate)}")) {
            candidate++
            if (candidate > rangeLimit) {
                throw IllegalStateException("نفدت أرقام سندات سداد الموردين المتاحة لنطاق الجهاز #$idx")
            }
        }
        return "PAY-SUPP-${com.example.util.InvoiceNumbering.format(candidate)}"
    }

    // Supplier Debt Payment (backward-compatible wrapper delegating to full voucher flow)
    suspend fun recordSupplierPayment(
        supplierId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) {
        recordSupplierPaymentWithReceipt(
            supplierId = supplierId,
            amount = amount,
            accountId = accountId,
            notes = notes,
            currentUser = currentUser
        )
    }

    /**
     * Records a supplier payment inside a single Room transaction:
     * - Validates permission (`SUPPLIERS_MANAGE`), supplier existence, account existence, positive amount,
     *   and non-future `paymentDate`.
     * - Allocates a cross-device unique voucher number `PAY-SUPP-...` using InvoiceNumbering.
     * - Pays `targetPurchaseId` first (if provided), then open purchases FIFO (`createdAt ASC, id ASC`),
     *   posting one PAYMENT ledger entry per allocated purchase (`refId = purchase.id`, `refNumber = voucherNo`)
     *   and updating `PurchaseEntity.paidAmount` / `remainingAmount`.
     * - Posts excess advance credit (`refId = null`, `refNumber = voucherNo`) when amount exceeds open payables.
     * - Inserts one `SUPPLIER_PAYMENT` financial transaction with `referenceNumber = voucherNo` and
     *   stores the actual `paymentMethod` in `financial_transactions.paymentMethod` (not account name).
     * - Logs a warning in `audit_logs` if the account balance becomes negative (< -0.005).
     */
    suspend fun recordSupplierPaymentWithReceipt(
        supplierId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?,
        paymentDate: Long = System.currentTimeMillis(),
        paymentMethod: String = "",
        targetPurchaseId: String? = null
    ): SupplierPaymentReceipt = db.withTransaction {
        val actor = repo.requireAuthorizedActor(currentUser, Permissions.SUPPLIERS_MANAGE, "سداد دفعة لمورد")
        val roundedAmount = round2(amount)
        require(roundedAmount > 0.0) { "مبلغ السداد يجب أن يكون أكبر من الصفر" }
        require(supplierId.isNotBlank()) { "يجب تحديد المورد لسداد الدفعة" }
        val supplier = db.supplierDao().getSupplierById(supplierId)
            ?: throw IllegalArgumentException("المورد المحدد غير موجود")
        require(accountId.isNotBlank()) { "يجب تحديد الخزينة أو الحساب لسداد الدفعة" }
        val payAccount = db.accountDao().getAccountById(accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
        val now = System.currentTimeMillis()
        if (paymentDate > now + 60_000L) {
            throw IllegalArgumentException("لا يمكن تسجيل دفعة سداد بتاريخ مستقبلي")
        }

        val balanceBefore = round2(supplier.balance)
        val voucherNumber = allocateNextSupplierPaymentNumber(repo.currentDeviceIndex())
        val effectiveMethod = com.example.util.SplitPaymentCalculator.cleanSingleMethodLabel(
            paymentMethod,
            defaultIfBlank = "نقدي"
        )
        val cleanNotes = notes.trim()

        val openPurchases = db.purchaseDao().getOpenPurchasesForSupplier(supplierId)
        val orderedPurchases: List<PurchaseEntity> = if (!targetPurchaseId.isNullOrBlank()) {
            val targetPurchase = openPurchases.firstOrNull { it.id == targetPurchaseId }
                ?: throw IllegalArgumentException("فاتورة الشراء المحددة غير مفتوحة أو لا تخص هذا المورد")
            listOf(targetPurchase) + openPurchases.filter { it.id != targetPurchaseId }
        } else {
            openPurchases
        }

        var remainingToDistribute = roundedAmount
        val allocations = mutableListOf<SupplierPaymentAllocation>()
        val methodSuffix = if (effectiveMethod.isNotBlank()) " ($effectiveMethod)" else ""
        val noteSuffix = if (cleanNotes.isNotBlank()) " - $cleanNotes" else ""

        for (purchase in orderedPurchases) {
            if (remainingToDistribute <= 0.0001) break
            val unpaidPurchaseRemaining = round2(maxOf(0.0, purchase.remainingAmount))
            if (unpaidPurchaseRemaining > 0.0001) {
                val payForThis = round2(minOf(unpaidPurchaseRemaining, remainingToDistribute))
                val newPaid = round2(purchase.paidAmount + payForThis)
                val newRemaining = round2(maxOf(0.0, purchase.remainingAmount - payForThis))
                db.purchaseDao().updatePurchase(purchase.copy(paidAmount = newPaid, remainingAmount = newRemaining))

                val poNumFormatted = com.example.util.InvoiceNumbering.format(purchase.invoiceNumber)
                repo.postSupplierEntry(
                    supplierId = supplierId,
                    type = SupplierLedgerType.PAYMENT.name,
                    debit = 0.0,
                    credit = payForThis,
                    refId = purchase.id,
                    refNumber = voucherNumber,
                    userId = actor.id,
                    notes = "سداد فاتورة شراء #$poNumFormatted$methodSuffix$noteSuffix",
                    date = paymentDate
                )
                allocations.add(
                    SupplierPaymentAllocation(
                        purchaseId = purchase.id,
                        invoiceNumber = purchase.invoiceNumber,
                        amountApplied = payForThis,
                        purchaseRemainingAfter = newRemaining
                    )
                )
                remainingToDistribute = round2(remainingToDistribute - payForThis)
            }
        }

        val excessCredit = if (remainingToDistribute > 0.005) round2(remainingToDistribute) else 0.0
        if (excessCredit > 0.0) {
            repo.postSupplierEntry(
                supplierId = supplierId,
                type = SupplierLedgerType.PAYMENT.name,
                debit = 0.0,
                credit = excessCredit,
                refId = null,
                refNumber = voucherNumber,
                userId = actor.id,
                notes = if (allocations.isEmpty()) {
                    "سداد دفعة مقدمة / على الحساب للمورد$methodSuffix$noteSuffix"
                } else {
                    "دفعة زائدة (رصيد مقدم لدى المورد) من سند $voucherNumber$methodSuffix$noteSuffix"
                },
                date = paymentDate
            )
        }

        val balanceAfter = round2(db.supplierDao().getSupplierById(supplierId)?.balance ?: (balanceBefore - roundedAmount))

        val accountBalanceBefore = round2(payAccount.balance)
        val accountBalanceAfter = round2(accountBalanceBefore - roundedAmount)
        db.accountDao().adjustAccountBalance(accountId, -roundedAmount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.SUPPLIER_PAYMENT.name,
                amount = roundedAmount,
                referenceId = supplierId,
                referenceNumber = voucherNumber,
                category = "سداد مورد",
                paymentMethod = effectiveMethod,
                notes = "سند دفع $voucherNumber للمورد ${supplier.name}$methodSuffix$noteSuffix",
                date = paymentDate,
                userId = actor.id
            )
        )

        if (accountBalanceAfter < -0.005) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "تحذير: سحب مالي برصيد سالب",
                    details = "سند سداد مورد $voucherNumber: سحب $roundedAmount ج.م من «${payAccount.name}» للمورد ${supplier.name} (الرصيد السابق: $accountBalanceBefore ج.م -> الرصيد بعد السحب: $accountBalanceAfter ج.م)"
                )
            )
        }

        val allocSummary = if (allocations.isNotEmpty()) {
            " | فواتير: " + allocations.joinToString("، ") { "#${com.example.util.InvoiceNumbering.format(it.invoiceNumber)} (${it.amountApplied})" }
        } else ""
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "سداد دفعة لمورد",
                details = "سند $voucherNumber: سداد $roundedAmount ج.م للمورد ${supplier.name} من ${payAccount.name} ($effectiveMethod)$allocSummary"
            )
        )

        SupplierPaymentReceipt(
            voucherNumber = voucherNumber,
            date = paymentDate,
            supplierId = supplier.id,
            supplierName = supplier.name,
            supplierPhone = supplier.phone,
            accountId = payAccount.id,
            accountName = payAccount.name,
            paymentMethod = effectiveMethod,
            totalAmount = roundedAmount,
            excessCreditAmount = excessCredit,
            balanceBefore = balanceBefore,
            balanceAfter = balanceAfter,
            allocations = allocations,
            notes = cleanNotes,
            userName = actor.fullName,
            isVoided = false
        )
    }

    /**
     * Reconstructs a [SupplierPaymentReceipt] by voucherNumber from persisted ledger & treasury records.
     */
    suspend fun getSupplierPaymentByNumber(voucherNumber: String): SupplierPaymentReceipt? {
        val cleanRef = voucherNumber.trim()
        if (cleanRef.isEmpty()) return null
        val entries = db.supplierLedgerDao().getEntriesByRefNumber(cleanRef)
            .filter { it.type == SupplierLedgerType.PAYMENT.name }
        if (entries.isEmpty()) return null

        val supplierId = entries.first().supplierId
        val supplier = db.supplierDao().getSupplierById(supplierId)
        val totalAmount = sumMoney(entries.map { it.credit })
        val excessCredit = sumMoney(entries.filter { it.refId.isNullOrBlank() }.map { it.credit })
        val firstEntry = entries.first()
        val lastEntry = entries.last()
        val balanceAfter = round2(lastEntry.runningBalance)
        val balanceBefore = round2(balanceAfter + totalAmount)

        val tx = db.accountDao().getTransactionByTypeAndRef(TransactionType.SUPPLIER_PAYMENT.name, cleanRef)
        val account = tx?.accountId?.let { db.accountDao().getAccountById(it) }
        val user = firstEntry.userId.takeIf { it.isNotBlank() }?.let { db.userDao().getUserById(it) }
        val isVoided = db.supplierLedgerDao().getEntriesByRefNumber("VOID-$cleanRef")
            .any { it.type == SupplierLedgerType.VOID.name }

        val allocations = entries.filter { !it.refId.isNullOrBlank() }.mapNotNull { entry ->
            val purchase = entry.refId?.let { db.purchaseDao().getPurchaseById(it) }
            if (purchase != null) {
                SupplierPaymentAllocation(
                    purchaseId = purchase.id,
                    invoiceNumber = purchase.invoiceNumber,
                    amountApplied = round2(entry.credit),
                    purchaseRemainingAfter = round2(maxOf(0.0, purchase.remainingAmount))
                )
            } else null
        }

        return SupplierPaymentReceipt(
            voucherNumber = cleanRef,
            date = firstEntry.date,
            supplierId = supplierId,
            supplierName = supplier?.name ?: "مورد",
            supplierPhone = supplier?.phone ?: "",
            accountId = account?.id ?: tx?.accountId.orEmpty(),
            accountName = account?.name ?: "الخزينة",
            paymentMethod = tx?.paymentMethod?.takeIf { it.isNotBlank() } ?: "نقدي",
            totalAmount = totalAmount,
            excessCreditAmount = excessCredit,
            balanceBefore = balanceBefore,
            balanceAfter = balanceAfter,
            allocations = allocations,
            notes = firstEntry.notes,
            userName = user?.fullName ?: "النظام",
            isVoided = isVoided
        )
    }

    /**
     * Atomically voids a supplier payment voucher:
     * - Requires `SUPPLIERS_MANAGE` permission and a non-blank reason.
     * - Idempotent: rejects if already voided.
     * - Posts reversing `VOID` ledger entries (`debit = entry.credit`, `refNumber = "VOID-$voucherNumber"`).
     * - Deterministically recomputes `paidAmount` & `remainingAmount` across the supplier's open/non-voided purchases.
     * - Reverses treasury via `adjustAccountBalance(accountId, +totalAmount)` + signed positive `ADJUSTMENT` transaction.
     */
    suspend fun voidSupplierPayment(
        voucherNumber: String,
        reason: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        val actor = repo.requireAuthorizedActor(
            currentUser,
            Permissions.SUPPLIERS_MANAGE,
            "إلغاء دفعة سداد مورد"
        )
        val cleanVoucher = voucherNumber.trim()
        require(cleanVoucher.isNotEmpty()) { "رقم سند سداد المورد مطلوب" }
        val cleanReason = reason.trim()
        require(cleanReason.isNotEmpty()) { "سبب إلغاء سند السداد إجباري" }

        val originalEntries = db.supplierLedgerDao().getEntriesByRefNumber(cleanVoucher)
            .filter { it.type == SupplierLedgerType.PAYMENT.name }
        if (originalEntries.isEmpty()) {
            throw IllegalArgumentException("لم يتم العثور على سند سداد المورد ($cleanVoucher)")
        }

        val voidRef = "VOID-$cleanVoucher"
        val existingVoids = db.supplierLedgerDao().getEntriesByRefNumber(voidRef)
            .filter { it.type == SupplierLedgerType.VOID.name }
        if (existingVoids.isNotEmpty()) {
            throw IllegalStateException("تم إلغاء سند سداد المورد ($cleanVoucher) مسبقاً")
        }

        val supplierId = originalEntries.first().supplierId
        val supplier = db.supplierDao().getSupplierById(supplierId)
            ?: throw IllegalArgumentException("المورد المرتبط بالسند غير موجود")
        val totalAmount = sumMoney(originalEntries.map { it.credit })
        require(totalAmount > 0.0) { "قيمة السند غير صالحة للإلغاء" }

        val originalTx = db.accountDao().getTransactionByTypeAndRef(
            TransactionType.SUPPLIER_PAYMENT.name,
            cleanVoucher
        )

        // 1. Post reversing VOID ledger entries mirroring each original PAYMENT entry
        val now = System.currentTimeMillis()
        for (entry in originalEntries) {
            repo.postSupplierEntry(
                supplierId = supplierId,
                type = SupplierLedgerType.VOID.name,
                debit = round2(entry.credit),
                credit = 0.0,
                refId = entry.refId,
                refNumber = voidRef,
                userId = actor.id,
                notes = "إلغاء سند سداد مورد $cleanVoucher: $cleanReason",
                date = now
            )
        }

        // 2. Deterministically recompute paidAmount & remainingAmount across the supplier's purchases
        val voidedDirectByPurchaseId = mutableMapOf<String, Double>()
        for (entry in originalEntries) {
            val poId = entry.refId?.takeIf { it.isNotBlank() } ?: continue
            voidedDirectByPurchaseId[poId] = round2((voidedDirectByPurchaseId[poId] ?: 0.0) + round2(entry.credit))
        }
        recomputeSupplierPurchasesFromLedger(
            supplierId = supplierId,
            legacyVoidedDirectByPurchaseId = voidedDirectByPurchaseId
        )

        // 3. Reverse treasury with positive ADJUSTMENT (+totalAmount restores withdrawn cash)
        if (originalTx != null && originalTx.accountId.isNotBlank()) {
            db.accountDao().adjustAccountBalance(originalTx.accountId, totalAmount)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = originalTx.accountId,
                    type = TransactionType.ADJUSTMENT.name,
                    amount = totalAmount,
                    referenceId = supplierId,
                    referenceNumber = voidRef,
                    category = "إلغاء سداد مورد",
                    paymentMethod = originalTx.paymentMethod,
                    notes = "عكس إلغاء سند سداد $cleanVoucher للمورد ${supplier.name} - السبب: $cleanReason",
                    date = now,
                    userId = actor.id
                )
            )
        }

        // 4. Audit log
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "إلغاء دفعة سداد مورد",
                details = "إلغاء سند $cleanVoucher بمبلغ $totalAmount ج.م للمورد ${supplier.name} - السبب: $cleanReason"
            )
        )
    }

    /**
     * Deterministically recomputes paidAmount & remainingAmount across all purchases
     * of a supplier from supplier_ledger PAYMENT / VOID-PAY-SUPP entries, matching
     * LedgerRecomputer identically on all devices.
     *
     * Never modifies paidAtPurchase, creditAtPurchase, suppliers.balance,
     * supplier_ledger, or financial_transactions.
     */
    internal suspend fun recomputeSupplierPurchasesFromLedger(
        supplierId: String,
        legacyVoidedDirectByPurchaseId: Map<String, Double> = emptyMap()
    ) {
        if (supplierId.isBlank()) return
        val allSupplierLedger = db.supplierLedgerDao().getLedgerForSupplierSync(supplierId)
        val directPaidByPurchaseId = mutableMapOf<String, Double>()
        var unallocatedPool = 0.0
        for (lEntry in allSupplierLedger) {
            val isPayment = lEntry.type == SupplierLedgerType.PAYMENT.name
            val isVoucherVoid = lEntry.type == SupplierLedgerType.VOID.name &&
                (lEntry.refNumber.startsWith("VOID-PAY-SUPP-") || lEntry.refNumber == "VOID-PAY-SUPP")
            if (!isPayment && !isVoucherVoid) continue
            val delta = if (isPayment) round2(lEntry.credit) else -round2(lEntry.debit)
            val refPurchaseId = lEntry.refId?.takeIf { it.isNotBlank() }
            if (refPurchaseId != null) {
                directPaidByPurchaseId[refPurchaseId] = round2((directPaidByPurchaseId[refPurchaseId] ?: 0.0) + delta)
            } else {
                unallocatedPool = round2(unallocatedPool + delta)
            }
        }
        if (unallocatedPool < 0.0) unallocatedPool = 0.0

        val supplierPurchases = db.purchaseDao().getPurchasesBySupplierAscSync(supplierId)
        var remainingPool = unallocatedPool
        for (purchase in supplierPurchases) {
            val isVoided = purchase.status == "VOIDED"
            val hasSnapshot = purchase.paidAtPurchase > 0.0 || purchase.creditAtPurchase > 0.0
            val activeRetDebt = round2(
                sumMoney(db.returnDao().getActivePurchaseReturnsForInvoice(purchase.id).map { it.debtOffset })
            )

            val newPaid: Double
            val newRemaining: Double
            if (hasSnapshot) {
                val basePaid = round2(purchase.paidAtPurchase)
                val baseCredit = round2(purchase.creditAtPurchase)
                val allocatable = if (!isVoided) round2(maxOf(0.0, baseCredit - activeRetDebt)) else 0.0
                val directForThis = if (!isVoided) {
                    round2((directPaidByPurchaseId[purchase.id] ?: 0.0).coerceIn(0.0, allocatable))
                } else {
                    0.0
                }
                val remainingAllocatable = round2(maxOf(0.0, allocatable - directForThis))
                val fifoForThis = if (remainingPool > 0.0001 && remainingAllocatable > 0.0001) {
                    round2(minOf(remainingAllocatable, remainingPool)).also {
                        remainingPool = round2(remainingPool - it)
                    }
                } else {
                    0.0
                }
                val totalAppliedAfterPurchase = round2(directForThis + fifoForThis)
                newPaid = round2(basePaid + totalAppliedAfterPurchase)
                newRemaining = round2(maxOf(0.0, baseCredit - activeRetDebt - totalAppliedAfterPurchase))
            } else if (!isVoided) {
                val amountToRestore = legacyVoidedDirectByPurchaseId[purchase.id] ?: 0.0
                if (amountToRestore > 0.0) {
                    newPaid = round2(maxOf(0.0, purchase.paidAmount - amountToRestore))
                    newRemaining = round2(minOf(purchase.finalAmount, purchase.remainingAmount + amountToRestore))
                } else {
                    newPaid = purchase.paidAmount
                    newRemaining = purchase.remainingAmount
                }
            } else {
                newPaid = purchase.paidAmount
                newRemaining = purchase.remainingAmount
            }

            if (Math.abs(purchase.paidAmount - newPaid) > 0.001 ||
                Math.abs(purchase.remainingAmount - newRemaining) > 0.001
            ) {
                db.purchaseDao().updatePurchase(
                    purchase.copy(
                        paidAmount = newPaid,
                        remainingAmount = newRemaining
                    )
                )
            }
        }
    }

    // Personal Transactions (السحب والإيداع الشخصي لصاحب المشروع)
    suspend fun recordPersonalWithdrawal(
        amount: Double,
        accountId: String,
        notes: String,
        date: Long = System.currentTimeMillis(),
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل سحب شخصي")
        val roundedAmount = round2(amount)
        if (roundedAmount <= 0.0) {
            throw IllegalArgumentException("مبلغ السحب الشخصي يجب أن يكون أكبر من الصفر")
        }
        if (accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب")
        }
        db.accountDao().getAccountById(accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
        db.accountDao().adjustAccountBalance(accountId, -roundedAmount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.PERSONAL_WITHDRAWAL.name,
                amount = roundedAmount,
                category = "سحب شخصي",
                notes = notes.ifBlank { "سحب شخصي لصاحب المشروع" },
                date = date,
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "سحب شخصي",
                details = "سحب شخصي بمبلغ $roundedAmount ج.م"
            )
        )
    }

    suspend fun recordPersonalDeposit(
        amount: Double,
        accountId: String,
        notes: String,
        date: Long = System.currentTimeMillis(),
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل إيداع شخصي")
        val roundedAmount = round2(amount)
        if (roundedAmount <= 0.0) {
            throw IllegalArgumentException("مبلغ الإيداع الشخصي يجب أن يكون أكبر من الصفر")
        }
        if (accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب")
        }
        db.accountDao().getAccountById(accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
        db.accountDao().adjustAccountBalance(accountId, roundedAmount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.PERSONAL_DEPOSIT.name,
                amount = roundedAmount,
                category = "إيداع شخصي",
                notes = notes.ifBlank { "إيداع شخصي من صاحب المشروع" },
                date = date,
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إيداع شخصي",
                details = "إيداع شخصي بمبلغ $roundedAmount ج.م"
            )
        )
    }

    // Transfer between accounts
    suspend fun transferBetweenAccounts(
        fromAccountId: String,
        toAccountId: String,
        amount: Double,
        notes: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.ACCOUNTS_TRANSFER, "التحويل بين الحسابات والخزائن")
        val roundedAmount = round2(amount)
        if (roundedAmount <= 0.0) {
            throw IllegalArgumentException("مبلغ التحويل يجب أن يكون أكبر من الصفر")
        }
        if (fromAccountId.isBlank() || toAccountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد حساب المصدر وحساب الوجهة")
        }
        if (fromAccountId == toAccountId) {
            throw IllegalArgumentException("لا يمكن التحويل من الحساب إلى نفس الحساب")
        }
        val fromAccount = db.accountDao().getAccountById(fromAccountId)
            ?: throw IllegalArgumentException("حساب المصدر غير موجود")
        val toAccount = db.accountDao().getAccountById(toAccountId)
            ?: throw IllegalArgumentException("حساب الوجهة غير موجود")

        val fromBalanceBefore = round2(fromAccount.balance)
        val fromBalanceAfter = round2(fromBalanceBefore - roundedAmount)
        db.accountDao().adjustAccountBalance(fromAccountId, -roundedAmount)
        db.accountDao().adjustAccountBalance(toAccountId, roundedAmount)

        val txId = UUID.randomUUID().toString()
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = txId,
                accountId = fromAccountId,
                targetAccountId = toAccountId,
                type = TransactionType.TRANSFER_OUT.name,
                amount = roundedAmount,
                category = "تحويل داخلي",
                notes = "تحويل إلى ${toAccount.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = toAccountId,
                targetAccountId = fromAccountId,
                type = TransactionType.TRANSFER_IN.name,
                amount = roundedAmount,
                category = "تحويل داخلي",
                notes = "تحويل وارد من ${fromAccount.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )
        if (fromBalanceAfter < -0.005) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = currentUser?.id ?: "",
                    userName = currentUser?.fullName ?: "النظام",
                    action = "تحذير: سحب مالي برصيد سالب",
                    details = "تحويل داخلي: سحب $roundedAmount ج.م من «${fromAccount.name}» إلى «${toAccount.name}» (الرصيد السابق: $fromBalanceBefore ج.م -> الرصيد بعد السحب: $fromBalanceAfter ج.م)"
                )
            )
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تحويل بين الحسابات",
                details = "تحويل $roundedAmount ج.م من ${fromAccount.name} إلى ${toAccount.name}"
            )
        )
    }

    // Expenses & Incomes
    suspend fun addExpense(expense: ExpenseEntity, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل مصروف")
        val roundedAmount = round2(expense.amount)
        if (roundedAmount <= 0.0) {
            throw IllegalArgumentException("مبلغ المصروف يجب أن يكون أكبر من الصفر")
        }
        if (expense.accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب للمصروف")
        }
        db.accountDao().getAccountById(expense.accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد للمصروف غير موجود")
        val normalizedExpense = expense.copy(amount = roundedAmount)
        db.expenseDao().insertExpense(normalizedExpense)
        db.accountDao().adjustAccountBalance(normalizedExpense.accountId, -roundedAmount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = normalizedExpense.accountId,
                type = TransactionType.EXPENSE.name,
                amount = roundedAmount,
                category = normalizedExpense.category,
                notes = "مصروف: ${normalizedExpense.category} - ${normalizedExpense.notes}",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تسجيل مصروف",
                details = "${normalizedExpense.category}: $roundedAmount ج.م"
            )
        )
    }

    suspend fun addIncome(income: IncomeEntity, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل إيراد إضافي")
        val roundedAmount = round2(income.amount)
        if (roundedAmount <= 0.0) {
            throw IllegalArgumentException("مبلغ الإيراد يجب أن يكون أكبر من الصفر")
        }
        if (income.accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب للإيراد")
        }
        db.accountDao().getAccountById(income.accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد للإيراد غير موجود")
        val normalizedIncome = income.copy(amount = roundedAmount)
        db.incomeDao().insertIncome(normalizedIncome)
        db.accountDao().adjustAccountBalance(normalizedIncome.accountId, roundedAmount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = normalizedIncome.accountId,
                type = TransactionType.INCOME.name,
                amount = roundedAmount,
                category = normalizedIncome.source,
                notes = "إيراد: ${normalizedIncome.source} - ${normalizedIncome.notes}",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تسجيل إيراد إضافي",
                details = "${normalizedIncome.source}: $roundedAmount ج.م"
            )
        )
    }

    // Reconciliation Checks (فحص التطابق)
    suspend fun getCustomerReconciliationDiscrepancies(): List<CustomerDiscrepancy> {
        val customers = db.customerDao().getAllCustomersList()
        val discrepancies = mutableListOf<CustomerDiscrepancy>()
        for (c in customers) {
            val openSales = db.saleDao().getOpenInvoicesForCustomer(c.id)
            val openInvoicesSum = sumMoney(openSales.map { round2(maxOf(0.0, it.remainingAmount - it.debtOffsetAmount)) })
            val ledgerEntries = db.customerLedgerDao().getLedgerForCustomerSync(c.id)
            // Ledger balance reflects ALL entries including OPENING balances and manual ADJUSTMENTs.
            val ledgerBal = round2(ledgerEntries.sumOf { round2(it.debit) - round2(it.credit) })
            val diff = round2(c.balance - ledgerBal)
            if (Math.abs(diff) > 0.01) {
                discrepancies.add(
                    CustomerDiscrepancy(
                        customer = c,
                        cachedBalance = c.balance,
                        ledgerBalance = ledgerBal,
                        openInvoicesSum = openInvoicesSum,
                        difference = diff
                    )
                )
            }
        }
        return discrepancies
    }

    suspend fun reconcileCustomer(customerId: String, reason: String, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_ADJUST_BALANCE, "تسوية رصيد العميل")
        val customer = db.customerDao().getCustomerById(customerId) ?: return@withTransaction
        val ledgerEntries = db.customerLedgerDao().getLedgerForCustomerSync(customerId)
        val ledgerBal = round2(ledgerEntries.sumOf { round2(it.debit) - round2(it.credit) })
        val oldBalance = round2(customer.balance)
        if (Math.abs(round2(oldBalance - ledgerBal)) <= 0.01) {
            return@withTransaction
        }
        // Reconcile ONLY the cached balance to match the authoritative ledger balance.
        // Never wipe OPENING/ADJUSTMENT debt with no open invoice and never post a duplicate ADJUSTMENT entry.
        db.customerDao().updateCustomer(customer.copy(balance = ledgerBal))
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تسوية فحص التطابق",
                details = "مطابقة رصيد العميل ${customer.name} من $oldBalance إلى رصيد دفتر الأستاذ $ledgerBal ج.م - السبب: $reason"
            )
        )
    }

    suspend fun getSupplierReconciliationDiscrepancies(): List<SupplierDiscrepancy> {
        val suppliers = db.supplierDao().getAllSuppliers().first()
        val discrepancies = mutableListOf<SupplierDiscrepancy>()
        for (s in suppliers) {
            val ledgerEntries = db.supplierLedgerDao().getLedgerForSupplierSync(s.id)
            val ledgerBal = ledgerEntries.lastOrNull()?.runningBalance ?: 0.0
            val diff = round2(s.balance - ledgerBal)
            if (Math.abs(diff) > 0.01) {
                discrepancies.add(
                    SupplierDiscrepancy(
                        supplier = s,
                        cachedBalance = s.balance,
                        ledgerBalance = ledgerBal,
                        difference = diff
                    )
                )
            }
        }
        return discrepancies
    }
}
