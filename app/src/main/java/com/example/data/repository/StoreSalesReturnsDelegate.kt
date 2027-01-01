package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.InvoiceNumbering
import com.example.util.calcLineGross
import com.example.util.round2
import com.example.util.sumMoney
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

/**
 * Internal domain delegate for Sales, Purchases, Returns, and Void operations
 * extracted from StoreRepository. Preserves all transaction boundaries, permission checks,
 * stock/ledger math, and audit logs verbatim.
 */
internal class StoreSalesReturnsDelegate(
    private val db: AppDatabase,
    private val repo: StoreRepository
) {
    // Void Sale (إلغاء فاتورة البيع مع عكس المخزون والأموال)
    suspend fun voidSale(
        saleId: String,
        reason: String,
        currentUser: UserEntity?,
        depositAction: OrderDepositCancelAction = OrderDepositCancelAction.REFUND_CASH,
        depositRefundAccountId: String? = null
    ): String = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.SALES_VOID, "إلغاء فاتورة بيع")
        val sale = db.saleDao().getSaleById(saleId) ?: return@withTransaction ""
        if (sale.status == SaleStatus.VOIDED.name) return@withTransaction ""
        if (sale.status != SaleStatus.COMPLETED.name || sale.returnedAmount > 0.0) {
            throw IllegalStateException("لا يمكن إلغاء فاتورة تم عمل مرتجع لها جزئياً أو كلياً")
        }

        val linkedOrder = db.orderDao().getOrderBySaleId(sale.id)
        val appliedDepositAmount = if (
            linkedOrder != null &&
            linkedOrder.depositResolution == "APPLIED" &&
            !linkedOrder.depositTxId.isNullOrBlank() &&
            round2(linkedOrder.depositAmount.coerceAtLeast(0.0)) > 0.0
        ) {
            round2(linkedOrder.depositAmount.coerceAtLeast(0.0))
        } else {
            0.0
        }
        val hasAppliedOrderDeposit = linkedOrder != null && appliedDepositAmount > 0.0

        val depositRefundAccount = if (hasAppliedOrderDeposit && depositAction == OrderDepositCancelAction.REFUND_CASH) {
            val targetAccId = depositRefundAccountId?.trim()?.takeIf { it.isNotEmpty() }
                ?: linkedOrder!!.depositAccountId?.trim()?.takeIf { it.isNotEmpty() }
                ?: sale.accountId?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("يرجى اختيار الحساب الذي سيتم رد العربون منه")
            db.accountDao().getAccountById(targetAccId)
                ?: throw IllegalArgumentException("حساب رد العربون غير موجود")
        } else null

        val depositCreditCustomerId = if (hasAppliedOrderDeposit && depositAction == OrderDepositCancelAction.CUSTOMER_CREDIT) {
            val custId = linkedOrder!!.customerId?.trim()?.takeIf { it.isNotEmpty() }
                ?: sale.customerId?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalStateException("لا يمكن تحويل العربون كرصيد للعميل لأن الطلب غير مرتبط بعميل مسجل")
            db.customerDao().getCustomerById(custId)
                ?: throw IllegalStateException("العميل المرتبط بالطلب غير موجود لتحويل العربون لرصيده")
            custId
        } else null

        val saleLedgerEntry = if (!sale.customerId.isNullOrBlank()) {
            db.customerLedgerDao().getLedgerForCustomerSync(sale.customerId)
                .firstOrNull { it.type == CustomerLedgerType.SALE.name && it.refId == sale.id }
        } else null

        val hasSnapshot = sale.paidAtSale > 0.0 || sale.creditAtSale > 0.0
        val originalCreditAtSale = when {
            saleLedgerEntry != null -> round2(saleLedgerEntry.debit)
            hasSnapshot -> round2(sale.creditAtSale)
            else -> round2(sale.remainingAmount)
        }
        val originalPaidAtSale = when {
            hasSnapshot -> round2(sale.paidAtSale)
            saleLedgerEntry != null -> round2(maxOf(0.0, sale.finalAmount - originalCreditAtSale))
            else -> round2(sale.paidAmount)
        }

        val salePaymentTxs = db.accountDao().getTransactionsByReference(TransactionType.SALE_PAYMENT.name, sale.id)
        if (salePaymentTxs.isEmpty() && !hasAppliedOrderDeposit && originalPaidAtSale > 0.0 && sale.accountId.isNullOrBlank()) {
            throw IllegalArgumentException("لا يمكن إلغاء فاتورة مدفوعة بدون تحديد الخزينة أو الحساب المرتبط بها")
        }

        val items = db.saleDao().getItemsForSaleSync(saleId)
        // 1. Restore product stock
        for (item in items) {
            if (item.itemType == ItemType.PRODUCT.name || item.itemType == ItemType.MATERIAL.name) {
                val restoreQty = com.example.util.UnitPolicy.roundQty(item.quantity)
                db.productDao().adjustStock(item.productId, restoreQty)
                val updated = db.productDao().getProductById(item.productId)
                db.stockMovementDao().insertMovement(
                    StockMovementEntity(
                        id = "sm_void_sale_${sale.id}_${item.id}",
                        productId = item.productId,
                        productName = item.productName,
                        type = StockMovementType.ADJUSTMENT_INCREASE.name,
                        quantityChange = restoreQty,
                        remainingStockAfter = com.example.util.UnitPolicy.roundQty(updated?.currentStock ?: 0.0),
                        referenceId = sale.id,
                        referenceNumber = "VOID-INV-${sale.invoiceNumber}",
                        notes = "إلغاء فاتورة بيع #${sale.invoiceNumber} - $reason",
                        userId = currentUser?.id ?: ""
                    )
                )
            }
        }

        // 1b. Restore consumed materials for services and custom jobs
        val consumedMats = db.saleItemMaterialDao().getMaterialsForSale(saleId)
        for (mat in consumedMats) {
            val restoreMatQty = com.example.util.UnitPolicy.roundQty(mat.quantityConsumed)
            db.productDao().adjustStock(mat.materialId, restoreMatQty)
            val updatedMat = db.productDao().getProductById(mat.materialId)
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    id = "sm_void_sale_${sale.id}_mat_${mat.id}",
                    productId = mat.materialId,
                    productName = mat.materialName,
                    type = StockMovementType.ADJUSTMENT_INCREASE.name,
                    quantityChange = restoreMatQty,
                    remainingStockAfter = com.example.util.UnitPolicy.roundQty(updatedMat?.currentStock ?: 0.0),
                    referenceId = sale.id,
                    referenceNumber = "VOID-INV-${sale.invoiceNumber}",
                    notes = "إلغاء فاتورة بيع #${sale.invoiceNumber} - استرجاع خامات مستهلكة ($reason)",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // 2. Reverse account cash: reverse EVERY SALE_PAYMENT transaction (supports split payments across multiple accounts)
        if (salePaymentTxs.isNotEmpty()) {
            for (paymentTx in salePaymentTxs) {
                val txAmount = round2(paymentTx.amount)
                if (txAmount > 0.0 && paymentTx.accountId.isNotBlank()) {
                    db.accountDao().adjustAccountBalance(paymentTx.accountId, -txAmount)
                    val methodLabel = com.example.util.SplitPaymentCalculator.resolveTransactionPaymentMethod(
                        paymentMethodColumn = paymentTx.paymentMethod,
                        notes = paymentTx.notes,
                        fallbackMethod = sale.paymentMethod
                    )
                    db.accountDao().insertTransaction(
                        FinancialTransactionEntity(
                            id = "tx_void_sale_${sale.id}_${paymentTx.id}",
                            accountId = paymentTx.accountId,
                            type = TransactionType.ADJUSTMENT.name,
                            amount = -txAmount,
                            referenceId = sale.id,
                            referenceNumber = "VOID-INV-${sale.invoiceNumber}",
                            category = "إلغاء مبيعات",
                            paymentMethod = methodLabel,
                            notes = "عكس تحصيل ($methodLabel) لإلغاء فاتورة بيع #${sale.invoiceNumber}",
                            userId = currentUser?.id ?: ""
                        )
                    )
                }
            }
        } else if (!hasAppliedOrderDeposit && originalPaidAtSale > 0.0 && !sale.accountId.isNullOrBlank()) {
            db.accountDao().adjustAccountBalance(sale.accountId, -originalPaidAtSale)
            val fallbackMethod = com.example.util.SplitPaymentCalculator.cleanSingleMethodLabel(sale.paymentMethod, "نقدي")
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    id = "tx_void_sale_${sale.id}_fallback",
                    accountId = sale.accountId,
                    type = TransactionType.ADJUSTMENT.name,
                    amount = -originalPaidAtSale,
                    referenceId = sale.id,
                    referenceNumber = "VOID-INV-${sale.invoiceNumber}",
                    category = "إلغاء مبيعات",
                    paymentMethod = fallbackMethod,
                    notes = "عكس تحصيل إلغاء فاتورة بيع #${sale.invoiceNumber}",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // 2b. Reverse or convert APPLIED deposit on linked order (deterministic IDs match order cancellation)
        var orderDepositSummary = ""
        var updatedOrderDepositResolution = linkedOrder?.depositResolution.orEmpty()
        var updatedOrderPaymentStatus = linkedOrder?.paymentStatus.orEmpty()
        if (hasAppliedOrderDeposit && linkedOrder != null) {
            when (depositAction) {
                OrderDepositCancelAction.REFUND_CASH -> {
                    val refundAcc = depositRefundAccount!!
                    val refundTxId = "tx_ord_dep_ref_${linkedOrder.id}"
                    if (db.accountDao().getTransactionById(refundTxId) == null) {
                        db.accountDao().adjustAccountBalance(refundAcc.id, -appliedDepositAmount)
                        db.accountDao().insertTransaction(
                            FinancialTransactionEntity(
                                id = refundTxId,
                                accountId = refundAcc.id,
                                type = TransactionType.SALE_RETURN_REFUND.name,
                                amount = appliedDepositAmount,
                                referenceId = linkedOrder.id,
                                referenceNumber = "VOID-INV-${sale.invoiceNumber}",
                                category = "رد عربون لإلغاء فاتورة طلب",
                                paymentMethod = "رد عربون",
                                notes = "رد عربون طلب #${linkedOrder.orderNumber} لإلغاء فاتورة #${sale.invoiceNumber} - $reason",
                                userId = currentUser?.id ?: ""
                            )
                        )
                    }
                    updatedOrderDepositResolution = "REFUNDED"
                    updatedOrderPaymentStatus = "REFUNDED"
                    orderDepositSummary = "تم رد العربون ($appliedDepositAmount ج.م) من حساب «${refundAcc.name}»"
                }
                OrderDepositCancelAction.CUSTOMER_CREDIT -> {
                    val custId = depositCreditCustomerId!!
                    val creditEntryId = "cl_ord_dep_cr_${linkedOrder.id}"
                    val existingCredit = db.customerLedgerDao()
                        .getLedgerForCustomerSync(custId)
                        .any { it.id == creditEntryId }
                    if (!existingCredit) {
                        repo.postCustomerEntry(
                            customerId = custId,
                            type = CustomerLedgerType.RETURN_CREDIT.name,
                            debit = 0.0,
                            credit = appliedDepositAmount,
                            refId = linkedOrder.id,
                            refNumber = "VOID-INV-${sale.invoiceNumber}",
                            userId = currentUser?.id ?: "",
                            notes = "تحويل عربون طلب #${linkedOrder.orderNumber} إلى رصيد للعميل لإلغاء فاتورة #${sale.invoiceNumber} - $reason",
                            id = creditEntryId
                        )
                    }
                    updatedOrderDepositResolution = "CREDITED"
                    updatedOrderPaymentStatus = "CREDITED"
                    orderDepositSummary = "تم تحويل العربون ($appliedDepositAmount ج.م) إلى رصيد للعميل"
                }
            }
        }

        // 3. Reverse customer debt via ledger (original debt at sale; subsequent payments remain as credit)
        if (originalCreditAtSale > 0.0 && !sale.customerId.isNullOrBlank()) {
            repo.postCustomerEntry(
                customerId = sale.customerId,
                type = CustomerLedgerType.VOID.name,
                debit = 0.0,
                credit = originalCreditAtSale,
                refId = sale.id,
                refNumber = "VOID-INV-${sale.invoiceNumber}",
                userId = currentUser?.id ?: "",
                notes = "عكس مديونية إلغاء فاتورة #${sale.invoiceNumber}",
                id = "cl_void_sale_${sale.id}"
            )
        }

        // 4. Mark sale as VOIDED
        db.saleDao().updateSale(sale.copy(status = SaleStatus.VOIDED.name, notes = "${sale.notes} [ملغاة: $reason]"))

        // 4b. Update linked order status & deposit resolution
        if (linkedOrder != null) {
            db.orderDao().updateOrder(
                linkedOrder.copy(
                    status = OrderStatus.CANCELLED.name,
                    paymentStatus = updatedOrderPaymentStatus.ifBlank { linkedOrder.paymentStatus },
                    depositResolution = updatedOrderDepositResolution,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }

        val paidAfterSale = round2(maxOf(0.0, sale.paidAmount - originalPaidAtSale))
        val baseMessage = if (paidAfterSale > 0.0) {
            "تم الإلغاء، وما سدده العميل بعد البيع ($paidAfterSale) أصبح رصيداً دائناً له"
        } else {
            "تم إلغاء الفاتورة وعكس المخزون والحسابات بنجاح"
        }
        val resultMessage = if (orderDepositSummary.isNotBlank()) {
            "$baseMessage • $orderDepositSummary"
        } else {
            baseMessage
        }

        // 5. Audit log
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إلغاء فاتورة بيع",
                details = "إلغاء فاتورة #${sale.invoiceNumber} بقيمة ${sale.finalAmount} ج.م - السبب: $reason" +
                        if (paidAfterSale > 0.0 || orderDepositSummary.isNotBlank()) " - $resultMessage" else ""
            )
        )

        return@withTransaction resultMessage
    }

    // Void Purchase (إلغاء فاتورة الشراء مع عكس المخزون والأموال)
    suspend fun voidPurchase(purchaseId: String, reason: String, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.PURCHASES_MANAGE, "إلغاء فاتورة شراء")
        val purchase = db.purchaseDao().getPurchaseById(purchaseId) ?: return@withTransaction
        if (purchase.status == "VOIDED") return@withTransaction

        // Reject voiding a purchase that already has non-voided purchase returns
        val activeReturns = db.returnDao().getActivePurchaseReturnsForInvoice(purchaseId)
        if (activeReturns.isNotEmpty()) {
            throw IllegalStateException("لا يمكن إلغاء فاتورة شراء لها مرتجعات")
        }

        val items = db.purchaseDao().getItemsForPurchaseSync(purchaseId)

        // Check stock availability before deducting if negative stock is not allowed
        val storeSettings = db.storeSettingsDao().getSettings()
        val allowNegativeStock = storeSettings?.allowNegativeStock ?: false
        if (!allowNegativeStock) {
            val requiredByProductId = linkedMapOf<String, Double>()
            for (item in items) {
                requiredByProductId[item.productId] = (requiredByProductId[item.productId] ?: 0.0) + item.quantity
            }
            for ((prodId, totalQty) in requiredByProductId) {
                val prod = db.productDao().getProductById(prodId)
                if (prod != null && prod.currentStock + 1e-9 < totalQty) {
                    throw IllegalStateException("لا يمكن إلغاء فاتورة الشراء لأن الرصيد الحالي في المخزن (${prod.currentStock}) غير كافٍ لخصم الكمية (${round2(totalQty)}) للصنف ${prod.name}")
                }
            }
        }

        // 1. Deduct stock that was brought in and reverse weighted average cost using shared helper
        for (item in items) {
            val existingProd = db.productDao().getProductById(item.productId)
            val currentStock = existingProd?.currentStock ?: 0.0
            val currentCost = existingProd?.buyPrice ?: 0.0
            val newCost = com.example.util.PurchaseReturnCalculator.reverseAverageCost(
                currentStock = currentStock,
                currentCost = currentCost,
                qtyToRemove = item.quantity,
                unitBuyCost = item.unitBuyPrice
            )
            val deductQty = com.example.util.UnitPolicy.roundQty(item.quantity)
            db.productDao().adjustStock(item.productId, -deductQty)
            val updated = db.productDao().getProductById(item.productId)
            if (updated != null && updated.buyPrice != newCost) {
                db.productDao().updateProduct(updated.copy(buyPrice = newCost))
            }
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    id = "sm_void_po_${purchase.id}_${item.id}",
                    productId = item.productId,
                    productName = item.productName,
                    type = StockMovementType.ADJUSTMENT_DECREASE.name,
                    quantityChange = -deductQty,
                    remainingStockAfter = com.example.util.UnitPolicy.roundQty(updated?.currentStock ?: 0.0),
                    referenceId = purchase.id,
                    referenceNumber = "VOID-PO-${purchase.invoiceNumber}",
                    notes = "إلغاء فاتورة شراء #${purchase.invoiceNumber} - $reason",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // 2. Reverse account payment from PURCHASE_PAYMENT transaction (or paidAmount fallback)
        val hasSnapshot = purchase.paidAtPurchase > 0.0 || purchase.creditAtPurchase > 0.0
        val purchasePaymentTx = db.accountDao().getTransactionByReference(
            type = TransactionType.PURCHASE_PAYMENT.name,
            referenceId = purchase.id
        )
        val paidToReverse = round2(
            purchasePaymentTx?.amount ?: if (hasSnapshot) purchase.paidAtPurchase else purchase.paidAmount
        )
        val targetAccountId = purchasePaymentTx?.accountId?.takeIf { it.isNotBlank() } ?: purchase.accountId
        if (paidToReverse > 0.0 && targetAccountId.isNullOrBlank()) {
            throw IllegalStateException("لا يمكن إلغاء فاتورة الشراء لعدم وجود خزينة أو حساب مسجل لاسترداد الدفعة")
        }
        if (paidToReverse > 0.0 && !targetAccountId.isNullOrBlank()) {
            db.accountDao().adjustAccountBalance(targetAccountId, paidToReverse)
            val poMethod = purchasePaymentTx?.paymentMethod?.takeIf { it.isNotBlank() }
                ?: com.example.util.SplitPaymentCalculator.cleanSingleMethodLabel(purchase.paymentMethod, "نقدي")
            val voidPoTxId = if (purchasePaymentTx != null) {
                "tx_void_po_${purchase.id}_${purchasePaymentTx.id}"
            } else {
                "tx_void_po_${purchase.id}_fallback"
            }
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    id = voidPoTxId,
                    accountId = targetAccountId,
                    type = TransactionType.ADJUSTMENT.name,
                    amount = paidToReverse,
                    referenceId = purchase.id,
                    referenceNumber = "VOID-PO-${purchase.invoiceNumber}",
                    category = "إلغاء مشتريات",
                    paymentMethod = poMethod,
                    notes = "استرداد سداد إلغاء فاتورة شراء #${purchase.invoiceNumber}",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // 3. Reverse supplier debt via supplier ledger
        if (!purchase.supplierId.isNullOrBlank()) {
            val supplierLedger = db.supplierLedgerDao().getLedgerForSupplierSync(purchase.supplierId)
            val purchaseLedgerEntry = supplierLedger.firstOrNull {
                it.type == SupplierLedgerType.PURCHASE.name && it.refId == purchase.id
            }
            val debtToReverse = round2(
                purchaseLedgerEntry?.debit ?: if (hasSnapshot) purchase.creditAtPurchase else purchase.remainingAmount
            )
            if (debtToReverse > 0.0) {
                repo.postSupplierEntry(
                    supplierId = purchase.supplierId,
                    type = SupplierLedgerType.VOID.name,
                    debit = 0.0,
                    credit = debtToReverse,
                    refId = purchase.id,
                    refNumber = "VOID-PO-${purchase.invoiceNumber}",
                    userId = currentUser?.id ?: "",
                    notes = "عكس مديونية إلغاء فاتورة شراء #${purchase.invoiceNumber} - $reason",
                    id = "sl_void_po_${purchase.id}"
                )
            }
        }

        // 4. Mark purchase as VOIDED
        db.purchaseDao().updatePurchase(purchase.copy(status = "VOIDED", notes = "${purchase.notes} [ملغاة: $reason]"))

        // 4b. Redistribute any unallocated supplier advance credit freed by voiding this purchase
        // and reset the voided purchase's derived fields to match LedgerRecomputer identically.
        if (!purchase.supplierId.isNullOrBlank()) {
            repo.recomputeSupplierPurchasesFromLedger(purchase.supplierId)
        }

        // 5. Audit log
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إلغاء فاتورة شراء",
                details = "إلغاء فاتورة شراء #${purchase.invoiceNumber} بقيمة ${purchase.finalAmount} ج.م - السبب: $reason"
            )
        )
    }

    suspend fun deleteExpenseSafe(expense: ExpenseEntity, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "حذف مصروف")
        val stored = db.expenseDao().getExpenseById(expense.id) ?: return@withTransaction
        val roundedAmount = round2(stored.amount)
        db.expenseDao().deleteExpense(stored)
        val reversalTxId = "rev_exp_${stored.id}"
        // Reverse account deduction deterministically so sync/retries never duplicate the reversal
        if (db.accountDao().getTransactionById(reversalTxId) == null) {
            db.accountDao().adjustAccountBalance(stored.accountId, roundedAmount)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    id = reversalTxId,
                    accountId = stored.accountId,
                    type = TransactionType.ADJUSTMENT.name,
                    amount = roundedAmount,
                    referenceId = stored.id,
                    category = "حذف مصروف",
                    notes = "عكس مصروف محذوف: ${stored.category} - $roundedAmount ج.م",
                    userId = currentUser?.id ?: ""
                )
            )
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = currentUser?.id ?: "",
                    userName = currentUser?.fullName ?: "النظام",
                    action = "حذف مصروف",
                    details = "${stored.category}: $roundedAmount ج.م"
                )
            )
        }
    }

    suspend fun deleteIncomeSafe(income: IncomeEntity, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "حذف إيراد")
        val stored = db.incomeDao().getIncomeById(income.id) ?: return@withTransaction
        val roundedAmount = round2(stored.amount)
        db.incomeDao().deleteIncome(stored)
        val reversalTxId = "rev_inc_${stored.id}"
        // Reverse account addition deterministically so sync/retries never duplicate the reversal
        if (db.accountDao().getTransactionById(reversalTxId) == null) {
            db.accountDao().adjustAccountBalance(stored.accountId, -roundedAmount)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    id = reversalTxId,
                    accountId = stored.accountId,
                    type = TransactionType.ADJUSTMENT.name,
                    amount = -roundedAmount,
                    referenceId = stored.id,
                    category = "حذف إيراد",
                    notes = "عكس إيراد محذوف: ${stored.source} - $roundedAmount ج.م",
                    userId = currentUser?.id ?: ""
                )
            )
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = currentUser?.id ?: "",
                    userName = currentUser?.fullName ?: "النظام",
                    action = "حذف إيراد",
                    details = "${stored.source}: $roundedAmount ج.م"
                )
            )
        }
    }

    // Transactional Sales (POS Checkout)
    suspend fun createSale(
        sale: SaleEntity,
        items: List<SaleItemEntity>,
        materialsPerItem: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        currentUser: UserEntity?,
        paymentLines: List<com.example.util.SalePaymentLine> = emptyList()
    ): SaleEntity = db.withTransaction {
        val actor = repo.requireAuthorizedActor(currentUser, Permissions.POS_SELL, "إجراء عملية بيع")

        // Validation: Items & Financial math
        if (items.isEmpty()) {
            throw IllegalArgumentException("لا يمكن حفظ فاتورة بيع بدون أصناف")
        }
        for (item in items) {
            if (item.quantity <= 0.0) {
                throw IllegalArgumentException("كمية الصنف (${item.productName}) يجب أن تكون أكبر من الصفر")
            }
            if (item.unitPrice < 0.0) {
                throw IllegalArgumentException("سعر الوحدة للصنف (${item.productName}) لا يمكن أن يكون سالباً")
            }
        }
        val itemsGrossSum = sumMoney(items.map { calcLineGross(it.unitPrice, it.quantity) })
        val roundedDiscount = round2(sale.discountAmount)
        val roundedTax = round2(sale.taxAmount)
        val roundedFinal = round2(sale.finalAmount)
        val roundedTotalAmount = if (sale.totalAmount > 0.0) round2(sale.totalAmount) else itemsGrossSum

        val expectedPreTax = round2(itemsGrossSum - roundedDiscount)
        val actualPreTax = round2(roundedFinal - roundedTax)
        if (kotlin.math.abs(expectedPreTax - actualPreTax) > 0.01) {
            throw IllegalArgumentException("إجمالي الأصناف بعد الخصم ($expectedPreTax) لا يطابق الإجمالي قبل الضريبة ($actualPreTax)")
        }

        val normalizedSplit = if (paymentLines.isNotEmpty()) {
            com.example.util.SplitPaymentCalculator.validateAndNormalize(paymentLines, roundedFinal)
        } else {
            null
        }

        val roundedPaid = normalizedSplit?.totalPaid ?: round2(sale.paidAmount)
        val roundedRemaining = normalizedSplit?.remainingAmount ?: round2(sale.remainingAmount)
        val effectiveSaleAccountId = if (normalizedSplit != null) normalizedSplit.primaryAccountId else sale.accountId
        val effectiveSalePaymentMethod = normalizedSplit?.effectivePaymentMethod ?: sale.paymentMethod

        if (roundedPaid < 0.0 || roundedRemaining < 0.0) {
            throw IllegalArgumentException("المبالغ المدفوعة أو المتبقية لا يمكن أن تكون سالبة")
        }
        if (round2(roundedPaid + roundedRemaining) != roundedFinal) {
            throw IllegalArgumentException("مجموع المدفوع ($roundedPaid) والمتبقي ($roundedRemaining) لا يطابق الإجمالي ($roundedFinal)")
        }
        if (roundedPaid > roundedFinal) {
            throw IllegalArgumentException("المبلغ المدفوع ($roundedPaid) أكبر من إجمالي الفاتورة ($roundedFinal)")
        }
        if (normalizedSplit != null) {
            for (paidLine in normalizedSplit.paidLines) {
                val accId = paidLine.accountId
                    ?: throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب لسطر الدفع (${paidLine.method})")
                db.accountDao().getAccountById(accId)
                    ?: throw IllegalArgumentException("حساب الخزينة غير موجود أو غير صالح: $accId")
            }
        } else if (roundedPaid > 0 && effectiveSaleAccountId.isNullOrBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب عند استلام دفعة نقدية")
        }

        // Shared discount permission (POS_DISCOUNT) and minAllowedPrice (POS_BELOW_MIN_PRICE) check
        val sumItemDiscounts = sumMoney(items.map { item ->
            val gross = calcLineGross(item.unitPrice, item.quantity)
            round2(item.discount.coerceAtLeast(0.0)).coerceAtMost(gross)
        })
        val invoiceLevelDiscount = round2((roundedDiscount - sumItemDiscounts).coerceAtLeast(0.0))
        repo.enforceDiscountAndMinPricePermissions(
            actor = actor,
            lines = items.map {
                StoreRepository.DiscountValidationLine(
                    productId = it.productId,
                    productName = it.productName,
                    unitPrice = it.unitPrice,
                    quantity = it.quantity,
                    lineDiscount = it.discount
                )
            },
            orderOrInvoiceLevelDiscount = invoiceLevelDiscount,
            discountActionLabel = "تطبيق خصم على الفاتورة"
        )

        // Check Store Settings: Allow Negative Stock & Open-Order Reserved Stock
        repo.validateStockAvailabilityIfRequired(
            lines = items.map { StoreRepository.StockCheckLine(it.id, it.productId, it.itemType, it.quantity) },
            materialsPerItem = materialsPerItem,
            actor = actor,
            contextLabel = "فاتورة بيع"
        )

        // Check Credit Limit if deferred payment
        val effectiveCustomerId = if (!sale.customerId.isNullOrBlank()) {
            sale.customerId
        } else if (sale.customerName.isNotBlank() &&
            sale.customerName != "عميل نقدي" &&
            sale.customerName != "عميل نقدي (عام)" &&
            sale.customerName != "عميل نقدي (افتراضي)"
        ) {
            val matches = db.customerDao().getAllCustomersList().filter {
                it.name.trim().equals(sale.customerName.trim(), ignoreCase = true)
            }
            if (matches.size == 1) matches.first().id else null
        } else {
            null
        }

        var creditLimitOverrideDetails: String? = null
        var resolvedCustomerEntity: CustomerEntity? = null
        if (!effectiveCustomerId.isNullOrBlank()) {
            resolvedCustomerEntity = db.customerDao().getCustomerById(effectiveCustomerId)
        }
        repo.enforcePriceTierPermission(
            actor = actor,
            customerId = effectiveCustomerId,
            lines = items.map {
                StoreRepository.PriceTierValidationLine(
                    id = it.id,
                    productId = it.productId,
                    productName = it.productName,
                    itemType = it.itemType,
                    unitPrice = it.unitPrice,
                    priceTier = it.priceTier
                )
            },
            actionLabel = "تغيير فئة السعر يدوياً في فاتورة البيع"
        )
        if (roundedRemaining > 0) {
            if (effectiveCustomerId.isNullOrBlank()) {
                throw IllegalStateException("البيع بالآجل يتطلب تحديد عميل مسجل")
            }
            val customer = resolvedCustomerEntity
            val isUserAdmin = actor.role == UserRole.ADMIN.name
            if (customer != null && customer.creditLimit > 0.0 && round2(customer.balance + roundedRemaining) > round2(customer.creditLimit)) {
                if (!isUserAdmin) {
                    throw IllegalStateException("تجاوز الحد الائتماني للعميل (${customer.creditLimit} ج.م)")
                } else {
                    val projectedBalance = round2(customer.balance + roundedRemaining)
                    creditLimitOverrideDetails =
                        "تجاوز المدير (${actor.fullName}) الحد الائتماني للعميل «${customer.name}» - " +
                        "الحد الائتماني: ${round2(customer.creditLimit)} ج.م، " +
                        "الرصيد السابق: ${round2(customer.balance)} ج.م، " +
                        "مبلغ الآجل: $roundedRemaining ج.م (إجمالي الفاتورة: $roundedFinal ج.م)، " +
                        "الرصيد بعد الفاتورة: $projectedBalance ج.م"
                }
            }
        }

        val computedDueDate = sale.dueDate ?: com.example.util.CustomerAccountUtils.computeDueDate(
            createdAt = sale.createdAt,
            creditDays = resolvedCustomerEntity?.creditDays ?: 0,
            remainingAmount = roundedRemaining
        )
        val deviceIdx = repo.currentDeviceIndex()
        val nextInvoiceNumber = repo.allocateNextFreeSaleNumber(deviceIdx)
        val finalSale = sale.copy(
            invoiceNumber = nextInvoiceNumber,
            customerId = effectiveCustomerId,
            totalAmount = roundedTotalAmount,
            discountAmount = roundedDiscount,
            taxAmount = roundedTax,
            paidAmount = roundedPaid,
            remainingAmount = roundedRemaining,
            paidAtSale = roundedPaid,
            creditAtSale = roundedRemaining,
            finalAmount = roundedFinal,
            paymentMethod = effectiveSalePaymentMethod,
            accountId = effectiveSaleAccountId,
            dueDate = computedDueDate,
            userId = currentUser?.id ?: "",
            userName = currentUser?.fullName ?: "مسؤول المبيعات"
        )
        val insertedSaleRow = db.saleDao().insertSaleIgnore(finalSale)
        if (insertedSaleRow == -1L) {
            val existingSameId = db.saleDao().getSaleById(finalSale.id)
            if (existingSameId != null) {
                throw IllegalStateException("تم حفظ هذه الفاتورة مسبقاً برقم #${existingSameId.invoiceNumber}")
            }
            throw IllegalStateException("تعذر حفظ الفاتورة بسبب تضارب رقم الفاتورة، يرجى المحاولة مرة أخرى")
        }

        val updatedItems = mutableListOf<SaleItemEntity>()
        val materialsToInsert = mutableListOf<SaleItemMaterialEntity>()

        for (rawItem in items) {
            val roundedQty = com.example.util.UnitPolicy.roundQty(rawItem.quantity)
            val item = rawItem.copy(
                quantity = roundedQty,
                discount = round2(rawItem.discount),
                subtotal = round2(rawItem.subtotal),
                buyCost = round2(rawItem.buyCost)
            )
            when (item.itemType) {
                ItemType.PRODUCT.name -> {
                    db.productDao().adjustStock(item.productId, -item.quantity)
                    val updatedProd = db.productDao().getProductById(item.productId)
                    val remStock = com.example.util.UnitPolicy.roundQty(updatedProd?.currentStock ?: 0.0)
                    db.stockMovementDao().insertMovement(
                        StockMovementEntity(
                            productId = item.productId,
                            productName = item.productName,
                            type = StockMovementType.SALE.name,
                            quantityChange = -item.quantity,
                            remainingStockAfter = remStock,
                            referenceId = finalSale.id,
                            referenceNumber = "INV-$nextInvoiceNumber",
                            notes = "فاتورة بيع رقم $nextInvoiceNumber",
                            userId = currentUser?.id ?: ""
                        )
                    )
                    // Authoritative product buy cost from DB at sale time
                    val prodBuyCost = round2(updatedProd?.buyPrice ?: item.buyCost)
                    updatedItems.add(item.copy(buyCost = prodBuyCost))
                }
                ItemType.SERVICE.name -> {
                    val specified = materialsPerItem[item.id]
                    var totalMaterialCost = 0.0
                    if (!specified.isNullOrEmpty()) {
                        for (mat in specified) {
                            val consumed = com.example.util.UnitPolicy.roundQty(mat.quantity)
                            db.productDao().adjustStock(mat.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(mat.materialId)
                            val remStock = com.example.util.UnitPolicy.roundQty(updatedMat?.currentStock ?: 0.0)
                            db.stockMovementDao().insertMovement(
                                StockMovementEntity(
                                    productId = mat.materialId,
                                    productName = mat.materialName,
                                    type = StockMovementType.SALE.name,
                                    quantityChange = -consumed,
                                    remainingStockAfter = remStock,
                                    referenceId = finalSale.id,
                                    referenceNumber = "INV-$nextInvoiceNumber",
                                    notes = "استهلاك خامات لتنفيذ خدمة: ${item.productName} (فاتورة #$nextInvoiceNumber)",
                                    userId = currentUser?.id ?: ""
                                )
                            )
                            val unitCost = if (mat.unitCost > 0) mat.unitCost else (updatedMat?.buyPrice ?: 0.0)
                            val cost = calcLineGross(unitCost, consumed)
                            totalMaterialCost = round2(totalMaterialCost + cost)
                            materialsToInsert.add(
                                SaleItemMaterialEntity(
                                    saleId = finalSale.id,
                                    saleItemId = item.id,
                                    materialId = mat.materialId,
                                    materialName = mat.materialName,
                                    quantityConsumed = consumed,
                                    unitCost = unitCost,
                                    totalCost = cost,
                                    unit = mat.unit
                                )
                            )
                        }
                    } else {
                        val recipe = db.serviceRecipeItemDao().getRecipeForServiceSync(item.productId)
                        for (r in recipe) {
                            val consumed = com.example.util.UnitPolicy.roundQty(r.quantityPerUnit * item.quantity)
                            db.productDao().adjustStock(r.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(r.materialId)
                            val remStock = com.example.util.UnitPolicy.roundQty(updatedMat?.currentStock ?: 0.0)
                            db.stockMovementDao().insertMovement(
                                StockMovementEntity(
                                    productId = r.materialId,
                                    productName = r.materialName,
                                    type = StockMovementType.SALE.name,
                                    quantityChange = -consumed,
                                    remainingStockAfter = remStock,
                                    referenceId = finalSale.id,
                                    referenceNumber = "INV-$nextInvoiceNumber",
                                    notes = "استهلاك مواد تنفيذ: ${r.materialName} لخدمة ${item.productName} (فاتورة #$nextInvoiceNumber)",
                                    userId = currentUser?.id ?: ""
                                )
                            )
                            val unitCost = updatedMat?.buyPrice ?: 0.0
                            val cost = calcLineGross(unitCost, consumed)
                            totalMaterialCost = round2(totalMaterialCost + cost)
                            materialsToInsert.add(
                                SaleItemMaterialEntity(
                                    saleId = finalSale.id,
                                    saleItemId = item.id,
                                    materialId = r.materialId,
                                    materialName = r.materialName,
                                    quantityConsumed = consumed,
                                    unitCost = unitCost,
                                    totalCost = cost,
                                    unit = r.unit
                                )
                            )
                        }
                    }
                    val unitBuyCost = if (item.quantity > 0.0) {
                        BigDecimal(totalMaterialCost.toString())
                            .divide(BigDecimal(item.quantity.toString()), 2, RoundingMode.HALF_UP)
                            .toDouble()
                            .let { if (it == 0.0) 0.0 else it }
                    } else 0.0
                    updatedItems.add(item.copy(buyCost = unitBuyCost))
                }
                "CUSTOM_JOB" -> {
                    val specified = materialsPerItem[item.id] ?: emptyList()
                    var totalMaterialCost = 0.0
                    for (mat in specified) {
                        val consumed = com.example.util.UnitPolicy.roundQty(mat.quantity)
                        db.productDao().adjustStock(mat.materialId, -consumed)
                        val updatedMat = db.productDao().getProductById(mat.materialId)
                        val remStock = com.example.util.UnitPolicy.roundQty(updatedMat?.currentStock ?: 0.0)
                        db.stockMovementDao().insertMovement(
                            StockMovementEntity(
                                productId = mat.materialId,
                                productName = mat.materialName,
                                type = StockMovementType.SALE.name,
                                quantityChange = -consumed,
                                remainingStockAfter = remStock,
                                referenceId = finalSale.id,
                                referenceNumber = "INV-$nextInvoiceNumber",
                                notes = "استهلاك خامات لشغل مخصص: ${item.productName} (فاتورة #$nextInvoiceNumber)",
                                userId = currentUser?.id ?: ""
                            )
                        )
                        val unitCost = if (mat.unitCost > 0) mat.unitCost else (updatedMat?.buyPrice ?: 0.0)
                        val cost = calcLineGross(unitCost, consumed)
                        totalMaterialCost = round2(totalMaterialCost + cost)
                        materialsToInsert.add(
                            SaleItemMaterialEntity(
                                saleId = finalSale.id,
                                saleItemId = item.id,
                                materialId = mat.materialId,
                                materialName = mat.materialName,
                                quantityConsumed = consumed,
                                unitCost = unitCost,
                                totalCost = cost,
                                unit = mat.unit
                            )
                        )
                    }
                    val unitBuyCost = if (item.quantity > 0.0) {
                        BigDecimal(totalMaterialCost.toString())
                            .divide(BigDecimal(item.quantity.toString()), 2, RoundingMode.HALF_UP)
                            .toDouble()
                            .let { if (it == 0.0) 0.0 else it }
                    } else 0.0
                    updatedItems.add(item.copy(buyCost = unitBuyCost))
                }
                ItemType.MATERIAL.name -> {
                    db.productDao().adjustStock(item.productId, -item.quantity)
                    val updatedMat = db.productDao().getProductById(item.productId)
                    val remStock = com.example.util.UnitPolicy.roundQty(updatedMat?.currentStock ?: 0.0)
                    db.stockMovementDao().insertMovement(
                        StockMovementEntity(
                            productId = item.productId,
                            productName = item.productName,
                            type = StockMovementType.SALE.name,
                            quantityChange = -item.quantity,
                            remainingStockAfter = remStock,
                            referenceId = finalSale.id,
                            referenceNumber = "INV-$nextInvoiceNumber",
                            notes = "فاتورة بيع رقم $nextInvoiceNumber",
                            userId = currentUser?.id ?: ""
                        )
                    )
                    val matBuyCost = round2(updatedMat?.buyPrice ?: item.buyCost)
                    updatedItems.add(item.copy(buyCost = matBuyCost))
                }
                else -> {
                    throw IllegalStateException("نوع الصنف غير معروف ولا يمكن خصم مخزونه: ${item.itemType}")
                }
            }
        }

        db.saleDao().insertSaleItems(updatedItems)
        if (materialsToInsert.isNotEmpty()) {
            db.saleItemMaterialDao().insertMaterials(materialsToInsert)
        }

        // Handle Payment into Account(s)
        if (normalizedSplit != null) {
            for ((idx, paidLine) in normalizedSplit.paidLines.withIndex()) {
                val accId = paidLine.accountId!!
                val cleanLineMethod = paidLine.method.trim().ifBlank { "نقدي" }
                db.accountDao().adjustAccountBalance(accId, paidLine.amount)
                db.accountDao().insertTransaction(
                    FinancialTransactionEntity(
                        accountId = accId,
                        type = TransactionType.SALE_PAYMENT.name,
                        amount = paidLine.amount,
                        referenceId = finalSale.id,
                        referenceNumber = "INV-$nextInvoiceNumber",
                        category = "مبيعات",
                        paymentMethod = cleanLineMethod,
                        notes = com.example.util.SplitPaymentCalculator.formatSalePaymentNote(
                            invoiceNumber = nextInvoiceNumber,
                            method = cleanLineMethod,
                            customerName = finalSale.customerName
                        ),
                        userId = currentUser?.id ?: "",
                        date = finalSale.createdAt + idx
                    )
                )
            }
        } else if (finalSale.paidAmount > 0 && !finalSale.accountId.isNullOrBlank()) {
            db.accountDao().adjustAccountBalance(finalSale.accountId, finalSale.paidAmount)
            val cleanSingleMethod = com.example.util.SplitPaymentCalculator.cleanSingleMethodLabel(
                finalSale.paymentMethod,
                defaultIfBlank = "نقدي"
            )
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = finalSale.accountId,
                    type = TransactionType.SALE_PAYMENT.name,
                    amount = finalSale.paidAmount,
                    referenceId = finalSale.id,
                    referenceNumber = "INV-$nextInvoiceNumber",
                    category = "مبيعات",
                    paymentMethod = cleanSingleMethod,
                    notes = com.example.util.SplitPaymentCalculator.formatSalePaymentNote(
                        invoiceNumber = nextInvoiceNumber,
                        method = cleanSingleMethod,
                        customerName = finalSale.customerName
                    ),
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // If unpaid balance, post Customer Debt into Customer Ledger
        if (finalSale.remainingAmount > 0 && !effectiveCustomerId.isNullOrBlank()) {
            repo.postCustomerEntry(
                customerId = effectiveCustomerId,
                type = CustomerLedgerType.SALE.name,
                debit = finalSale.remainingAmount,
                credit = 0.0,
                refId = finalSale.id,
                refNumber = "INV-$nextInvoiceNumber",
                userId = currentUser?.id ?: "",
                notes = "فاتورة بيع آجل #$nextInvoiceNumber"
            )
        }

        // Audit Log
        val debtNote = if (finalSale.remainingAmount > 0) " (مدفوع: ${finalSale.paidAmount} ج.م - متبقي آجل: ${finalSale.remainingAmount} ج.م)" else " (مسددة بالكامل)"
        val merchantDiscountAuditNote = if (finalSale.notes.contains("خصم تاجر مقترح")) " • خصم تاجر مقترح" else ""
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = if (finalSale.remainingAmount > 0) "فاتورة بيع (آجل)" else "فاتورة بيع (نقدي)",
                details = "فاتورة رقم #$nextInvoiceNumber بمبلغ ${finalSale.finalAmount} ج.م للعميل ${finalSale.customerName}$debtNote$merchantDiscountAuditNote"
            )
        )

        creditLimitOverrideDetails?.let { overrideMsg ->
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "تجاوز الحد الائتماني",
                    details = "$overrideMsg - فاتورة رقم #$nextInvoiceNumber"
                )
            )
        }

        return@withTransaction finalSale
    }

    // Transactional Purchases
    suspend fun createPurchase(
        purchase: PurchaseEntity,
        items: List<PurchaseItemEntity>,
        currentUser: UserEntity?
    ): PurchaseEntity = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.PURCHASES_MANAGE, "إنشاء فاتورة شراء")
        if (items.isEmpty()) {
            throw IllegalArgumentException("لا يمكن حفظ فاتورة شراء بدون أصناف")
        }
        for (item in items) {
            if (item.quantity <= 0.0) {
                throw IllegalArgumentException("كمية الصنف (${item.productName}) في فاتورة الشراء يجب أن تكون أكبر من الصفر")
            }
            if (item.unitBuyPrice < 0.0 || item.subtotal < 0.0) {
                throw IllegalArgumentException("سعر الشراء للصنف (${item.productName}) لا يمكن أن يكون سالباً")
            }
            val dbProd = db.productDao().getProductById(item.productId)
                ?: throw IllegalArgumentException("الصنف (${item.productName}) غير موجود في قاعدة البيانات")
            if (!dbProd.isActive) {
                throw IllegalArgumentException("الصنف (${dbProd.name}) معطل ولا يمكن شراؤه")
            }
            if (dbProd.itemType == ItemType.SERVICE.name) {
                throw IllegalArgumentException("الخدمات (${dbProd.name}) ليس لها مخزون للشراء")
            }
            val expectedLineSubtotal = calcLineGross(item.unitBuyPrice, item.quantity)
            val roundedItemSubtotal = round2(item.subtotal)
            if (kotlin.math.abs(roundedItemSubtotal - expectedLineSubtotal) > 0.01) {
                throw IllegalArgumentException(
                    "إجمالي البند (${dbProd.name}) غير متطابق ($roundedItemSubtotal مقابل المتوقع $expectedLineSubtotal)"
                )
            }
        }

        val roundedDiscount = round2(purchase.discountAmount)
        val roundedTax = round2(purchase.taxAmount)
        val roundedShipping = round2(purchase.shippingCost)
        if (roundedDiscount < 0.0 || roundedTax < 0.0 || roundedShipping < 0.0) {
            throw IllegalArgumentException("الخصم أو الضريبة أو الشحن في فاتورة الشراء لا يمكن أن يكون سالباً")
        }

        val itemsSum = sumMoney(items.map { round2(it.subtotal) })
        val roundedPaid = round2(purchase.paidAmount)
        val roundedRemaining = round2(purchase.remainingAmount)
        val roundedFinal = round2(purchase.finalAmount)
        val expectedFinal = round2(itemsSum - roundedDiscount + roundedTax + roundedShipping)
        if (kotlin.math.abs(roundedFinal - expectedFinal) > 0.01) {
            throw IllegalArgumentException("إجمالي فاتورة الشراء ($roundedFinal) لا يطابق صافي البنود ($expectedFinal)")
        }
        if (roundedPaid < 0.0 || roundedRemaining < 0.0) {
            throw IllegalArgumentException("المبالغ المدفوعة أو المتبقية في فاتورة الشراء لا يمكن أن تكون سالبة")
        }
        if (kotlin.math.abs(round2(roundedPaid + roundedRemaining) - roundedFinal) > 0.01) {
            throw IllegalArgumentException("مجموع المدفوع ($roundedPaid) والمتبقي ($roundedRemaining) لا يطابق إجمالي فاتورة الشراء ($roundedFinal)")
        }
        if (roundedPaid > roundedFinal + 0.01) {
            throw IllegalArgumentException("المبلغ المدفوع ($roundedPaid) أكبر من إجمالي فاتورة الشراء ($roundedFinal)")
        }
        val payAccount: AccountEntity? = if (roundedPaid > 0.0) {
            if (purchase.accountId.isNullOrBlank()) {
                throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب عند سداد دفعة في فاتورة الشراء")
            }
            db.accountDao().getAccountById(purchase.accountId)
                ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
        } else {
            null
        }
        if (roundedRemaining > 0.0) {
            if (purchase.supplierId.isNullOrBlank()) {
                throw IllegalArgumentException("الشراء بالآجل يتطلب تحديد مورد مسجل")
            }
            db.supplierDao().getSupplierById(purchase.supplierId)
                ?: throw IllegalArgumentException("المورد المحدد غير موجود")
        }

        val deviceIdx = repo.currentDeviceIndex()
        val maxPurchInRange = db.purchaseDao().getMaxInvoiceNumberInRange(
            InvoiceNumbering.rangeStart(deviceIdx),
            InvoiceNumbering.normalRangeEnd(deviceIdx)
        )
        val nextNumber = InvoiceNumbering.nextNumber(deviceIdx, maxPurchInRange, 5000L)
        val normalizedItems = items.map { item ->
            item.copy(
                quantity = com.example.util.UnitPolicy.roundQty(item.quantity),
                subtotal = round2(item.subtotal)
            )
        }
        val finalPurchase = purchase.copy(
            invoiceNumber = nextNumber,
            totalAmount = round2(purchase.totalAmount),
            discountAmount = round2(purchase.discountAmount),
            taxAmount = round2(purchase.taxAmount),
            shippingCost = round2(purchase.shippingCost),
            paidAmount = roundedPaid,
            remainingAmount = roundedRemaining,
            paidAtPurchase = roundedPaid,
            creditAtPurchase = roundedRemaining,
            finalAmount = roundedFinal,
            userId = currentUser?.id ?: "",
            userName = currentUser?.fullName ?: "مسؤول المشتريات"
        )
        val insertedPurchaseRow = db.purchaseDao().insertPurchaseIgnore(finalPurchase)
        if (insertedPurchaseRow == -1L) {
            val existingSameId = db.purchaseDao().getPurchaseById(finalPurchase.id)
            if (existingSameId != null) {
                throw IllegalStateException("تم حفظ هذه الفاتورة مسبقاً برقم #${existingSameId.invoiceNumber}")
            }
            throw IllegalStateException("تم حفظ هذه الفاتورة مسبقاً")
        }
        db.purchaseDao().insertPurchaseItems(normalizedItems)

        // Increase inventory and record stock movements
        for (item in normalizedItems) {
            val existingProd = db.productDao().getProductById(item.productId)
            val oldStock = existingProd?.currentStock ?: 0.0
            val oldCost = existingProd?.buyPrice ?: 0.0
            db.productDao().adjustStock(item.productId, item.quantity)
            val updatedProd = db.productDao().getProductById(item.productId)
            if (updatedProd != null) {
                val newAvgCost = com.example.util.PurchaseReturnCalculator.applyWeightedAverageCost(
                    currentStock = oldStock,
                    currentCost = oldCost,
                    qtyToAdd = item.quantity,
                    unitBuyCost = item.unitBuyPrice
                )
                db.productDao().updateProduct(updatedProd.copy(buyPrice = newAvgCost))
            }
            val remStock = com.example.util.UnitPolicy.roundQty(updatedProd?.currentStock ?: 0.0)
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    productId = item.productId,
                    productName = item.productName,
                    type = StockMovementType.PURCHASE.name,
                    quantityChange = item.quantity,
                    remainingStockAfter = remStock,
                    referenceId = finalPurchase.id,
                    referenceNumber = "PO-$nextNumber",
                    notes = "فاتورة شراء رقم $nextNumber من ${finalPurchase.supplierName}",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // Deduct payment from Account (and warn in audit_logs if treasury drops negative)
        if (finalPurchase.paidAmount > 0 && !finalPurchase.accountId.isNullOrBlank()) {
            val accountBalanceBefore = round2(payAccount?.balance ?: 0.0)
            val accountBalanceAfter = round2(accountBalanceBefore - finalPurchase.paidAmount)
            db.accountDao().adjustAccountBalance(finalPurchase.accountId, -finalPurchase.paidAmount)
            val poPaymentMethod = com.example.util.SplitPaymentCalculator.cleanSingleMethodLabel(
                finalPurchase.paymentMethod,
                defaultIfBlank = "نقدي"
            )
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = finalPurchase.accountId,
                    type = TransactionType.PURCHASE_PAYMENT.name,
                    amount = finalPurchase.paidAmount,
                    referenceId = finalPurchase.id,
                    referenceNumber = "PO-$nextNumber",
                    category = "مشتريات",
                    paymentMethod = poPaymentMethod,
                    notes = "سداد فاتورة شراء رقم $nextNumber للمورد ${finalPurchase.supplierName}",
                    userId = currentUser?.id ?: ""
                )
            )
            if (accountBalanceAfter < -0.005) {
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = currentUser?.id ?: "",
                        userName = currentUser?.fullName ?: "النظام",
                        action = "تحذير: سحب مالي برصيد سالب",
                        details = "فاتورة شراء #${InvoiceNumbering.format(nextNumber)}: سحب ${finalPurchase.paidAmount} ج.م من «${payAccount?.name ?: finalPurchase.accountId}» (الرصيد السابق: $accountBalanceBefore ج.م -> الرصيد بعد السحب: $accountBalanceAfter ج.م)"
                    )
                )
            }
        }

        // If remaining balance, post into Supplier Ledger (we owe them)
        var persistedPurchase = finalPurchase
        if (finalPurchase.creditAtPurchase > 0 && !finalPurchase.supplierId.isNullOrBlank()) {
            repo.postSupplierEntry(
                supplierId = finalPurchase.supplierId,
                type = SupplierLedgerType.PURCHASE.name,
                debit = finalPurchase.creditAtPurchase,
                credit = 0.0,
                refId = finalPurchase.id,
                refNumber = "PO-$nextNumber",
                userId = currentUser?.id ?: "",
                notes = "فاتورة شراء آجل #$nextNumber"
            )
            // Distribute any existing unallocated supplier advance credit onto open purchases
            // (including this one) without creating treasury movements or extra ledger entries.
            repo.recomputeSupplierPurchasesFromLedger(finalPurchase.supplierId)
            persistedPurchase = db.purchaseDao().getPurchaseById(finalPurchase.id) ?: finalPurchase
        }

        // Audit Log
        val advanceApplied = round2(maxOf(0.0, persistedPurchase.paidAmount - persistedPurchase.paidAtPurchase))
        val advanceSuffix = if (advanceApplied > 0.005) {
            " (توزيع $advanceApplied ج.م من الرصيد المقدم للمورد)"
        } else ""
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إنشاء فاتورة شراء",
                details = "فاتورة شراء رقم #$nextNumber بقيمة ${persistedPurchase.finalAmount} ج.م من ${persistedPurchase.supplierName}$advanceSuffix"
            )
        )

        return@withTransaction persistedPurchase
    }

    // Sale Return
    suspend fun getReturnedItemsForSale(saleId: String): List<ReturnItemEntity> =
        db.returnDao().getReturnedItemsForInvoice(saleId)

    suspend fun getReturnsForSale(saleId: String): List<ReturnEntity> =
        db.returnDao().getReturnsForInvoice(saleId)

    suspend fun createSaleReturn(
        saleId: String,
        itemsToReturn: List<ReturnItemEntity>,
        reason: String,
        refundAccountId: String?,
        currentUser: UserEntity?,
        refundMode: String = "AUTO", // "AUTO", "CASH", "DEBT_OFFSET", "CUSTOMER_CREDIT"
        restoreConsumedMaterials: Boolean = false,
        shippingPolicy: com.example.util.ReturnShippingPolicy = com.example.util.SaleReturnCalculator.DEFAULT_SHIPPING_POLICY,
        autoDistributeRefund: Boolean = false,
        refundAllocations: List<com.example.util.SaleRefundAllocation>? = null
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.SALES_RETURN, "إجراء مرتجع مبيعات")
        if (itemsToReturn.isEmpty()) {
            throw IllegalArgumentException("يجب تحديد صنف واحد على الأقل لعمل المرتجع")
        }
        val trimmedReason = reason.trim()
        if (trimmedReason.isBlank()) {
            throw IllegalArgumentException("سبب المرتجع إجباري، يرجى تحديد سبب المرتجع")
        }
        val sale = db.saleDao().getSaleById(saleId) ?: throw IllegalArgumentException("الفاتورة غير موجودة")
        if (sale.status == SaleStatus.RETURNED.name) {
            throw IllegalStateException("الفاتورة تم إرجاعها بالكامل مسبقاً، ولا يمكن عمل مرتجع لها مرة أخرى")
        }
        if (sale.status == SaleStatus.VOIDED.name) {
            throw IllegalStateException("الفاتورة ملغاة ولا يمكن عمل مرتجع لها")
        }

        val allowedItemTypes = setOf(
            ItemType.PRODUCT.name,
            ItemType.MATERIAL.name,
            ItemType.SERVICE.name,
            ItemType.CUSTOM_JOB.name
        )

        val saleItems = db.saleDao().getItemsForSaleSync(saleId)
        val priorReturnedItems = db.returnDao().getReturnedItemsForInvoice(saleId)
        val linkedOrder = db.orderDao().getOrderBySaleId(saleId)

        // First resolve sale items, validate itemType & quantities, and aggregate per saleItem.id
        val resolvedPairs = mutableListOf<Pair<ReturnItemEntity, SaleItemEntity>>()
        val requestedQtyBySaleItemId = linkedMapOf<String, Double>()
        for (item in itemsToReturn) {
            val saleItem = saleItems.find { it.id == item.saleItemId || (item.saleItemId.isBlank() && it.productId == item.productId) }
                ?: throw IllegalArgumentException("الصنف ${item.productName} غير موجود بهذه الفاتورة")
            if (saleItem.itemType !in allowedItemTypes) {
                throw IllegalArgumentException("نوع الصنف غير معروف ولا يمكن إرجاعه: ${saleItem.itemType}")
            }
            if (item.quantity <= 0.0001) {
                throw IllegalStateException("الكمية المرتجعة يجب أن تكون أكبر من الصفر للصنف ${saleItem.productName}")
            }
            requestedQtyBySaleItemId[saleItem.id] = com.example.util.UnitPolicy.roundQty(
                (requestedQtyBySaleItemId[saleItem.id] ?: 0.0) + item.quantity
            )
            resolvedPairs.add(item to saleItem)
        }
        for ((sItemId, totalRequestedQty) in requestedQtyBySaleItemId) {
            val saleItem = saleItems.first { it.id == sItemId }
            val alreadyReturned = com.example.util.UnitPolicy.roundQty(
                db.returnDao().getTotalReturnedQtyForSaleItem(saleItem.id)
            )
            val returnableQty = com.example.util.UnitPolicy.roundQty(
                (saleItem.quantity - alreadyReturned).coerceAtLeast(0.0)
            )
            if (totalRequestedQty <= 0.0001) {
                throw IllegalStateException("الكمية المرتجعة يجب أن تكون أكبر من الصفر للصنف ${saleItem.productName}")
            }
            if (totalRequestedQty > returnableQty + 0.0001) {
                throw IllegalStateException(
                    "الكمية المرتجعة (${com.example.util.UnitPolicy.formatQty(totalRequestedQty)}) تتجاوز المتاح للإرجاع (${com.example.util.UnitPolicy.formatQty(returnableQty)}) للصنف ${saleItem.productName}"
                )
            }
        }

        // Calculate exact line refunds, tax portions, residual penny reconciliation, cap check & shipping policy
        val calculation = com.example.util.SaleReturnCalculator.calculate(
            sale = sale,
            saleItems = saleItems,
            priorReturnedItems = priorReturnedItems,
            requestedLines = resolvedPairs.map { (reqItem, saleItem) ->
                com.example.util.ReturnLineInput(
                    saleItemId = saleItem.id,
                    requestedQuantity = reqItem.quantity
                )
            },
            linkedOrder = linkedOrder,
            shippingPolicy = shippingPolicy
        )

        val processedItems = resolvedPairs.mapIndexed { idx, (item, saleItem) ->
            val calcLine = calculation.lines[idx]
            item.copy(
                saleItemId = saleItem.id,
                itemType = saleItem.itemType,
                unitCost = round2(saleItem.buyCost),
                unitPrice = saleItem.unitPrice,
                subtotal = calcLine.refundAmount,
                netUnitPrice = calcLine.netUnitPrice,
                taxPortion = calcLine.taxPortion
            )
        }

        val totalRefund = calculation.totalRefund
        val maxRemainingRefundable = round2((sale.finalAmount - sale.returnedAmount).coerceAtLeast(0.0))
        if (totalRefund > maxRemainingRefundable + 0.0001) {
            throw IllegalStateException("إجمالي مبلغ المرتجع ($totalRefund) يتجاوز الحد الأقصى المتبقي للاسترجاع ($maxRemainingRefundable)")
        }

        val customer = if (!sale.customerId.isNullOrBlank()) {
            db.customerDao().getCustomerById(sale.customerId)
        } else null

        // (a) First step: Deduct from remaining debt of THIS sale only
        val thisSaleRemaining = round2(maxOf(0.0, sale.remainingAmount - sale.debtOffsetAmount))
        val thisDebtDeducted = minOf(thisSaleRemaining, totalRefund)
        val remainingRefund = round2(totalRefund - thisDebtDeducted)

        var cashToCustomer = 0.0
        var creditAdded = 0.0
        var priorDebtDeducted = 0.0
        val priorDebtAllocations = mutableListOf<Pair<SaleEntity, Double>>()

        if (remainingRefund > 0) {
            when (refundMode) {
                "CUSTOMER_CREDIT" -> {
                    if (customer == null || sale.customerId.isNullOrBlank()) {
                        throw IllegalStateException("لا يمكن إصدار رصيد دائن لعميل نقدي غير مسجل")
                    }
                    creditAdded = remainingRefund
                }
                "DEBT_OFFSET" -> {
                    if (customer == null || sale.customerId.isNullOrBlank()) {
                        throw IllegalStateException("لا يمكن خصم مديونية لعميل نقدي")
                    }
                    // Distribute excess across open invoices oldest-first (createdAt ASC, id ASC)
                    val openInvoices = db.saleDao().getOpenInvoicesForCustomer(customer.id)
                        .filter { it.id != sale.id && it.effectiveRemaining > 0.0001 }
                        .sortedWith(compareBy<SaleEntity>({ it.createdAt }, { it.id }))
                    var leftover = remainingRefund
                    for (openSale in openInvoices) {
                        if (leftover <= 0.0001) break
                        val openRemaining = openSale.effectiveRemaining
                        if (openRemaining <= 0.0001) continue
                        val take = round2(minOf(openRemaining, leftover))
                        if (take > 0.0) {
                            priorDebtAllocations.add(openSale to take)
                            priorDebtDeducted = round2(priorDebtDeducted + take)
                            leftover = round2(maxOf(0.0, leftover - take))
                        }
                    }
                    if (leftover > 0.0001) {
                        creditAdded = round2(creditAdded + leftover)
                    }
                }
                else -> { // CASH or AUTO
                    cashToCustomer = remainingRefund
                }
            }
        }

        // Strict cash refund account(s) validation BEFORE any DB writes
        val resolvedRefundLines: List<com.example.util.SaleRefundAllocation> = if (cashToCustomer > 0.0) {
            if (!refundAllocations.isNullOrEmpty()) {
                val validated = mutableListOf<com.example.util.SaleRefundAllocation>()
                for (alloc in refundAllocations) {
                    val amt = round2(alloc.amount)
                    if (amt <= 0.0) {
                        throw IllegalStateException("مبلغ الرد النقدي لكل حساب يجب أن يكون أكبر من الصفر")
                    }
                    val acc = db.accountDao().getAccountById(alloc.accountId)
                        ?: throw IllegalStateException("حساب الخزينة المحدد للرد النقدي غير موجود أو غير صالح، ولم يتم تسجيل المرتجع")
                    validated.add(
                        alloc.copy(
                            accountId = acc.id,
                            accountName = alloc.accountName.ifBlank { acc.name },
                            amount = amt
                        )
                    )
                }
                val sumAlloc = sumMoney(validated.map { it.amount })
                if (kotlin.math.abs(sumAlloc - cashToCustomer) > 0.005) {
                    throw IllegalStateException("مجموع مبالغ الرد الموزعة ($sumAlloc) لا يساوي المبلغ النقدي المستحق للعميل ($cashToCustomer)")
                }
                validated
            } else {
                val deliverySalePayments = db.accountDao().getTransactionsByReference(TransactionType.SALE_PAYMENT.name, sale.id)
                val appliedDepositTx = linkedOrder?.takeIf { it.depositResolution == "APPLIED" && !it.depositTxId.isNullOrBlank() }
                    ?.depositTxId?.let { txId -> db.accountDao().getTransactionById(txId) }
                val originalSalePayments = buildList {
                    if (appliedDepositTx != null && deliverySalePayments.none { it.id == appliedDepositTx.id }) {
                        add(appliedDepositTx)
                    }
                    addAll(deliverySalePayments)
                }
                val distinctOriginalAccountIds = originalSalePayments.map { it.accountId }.filter { it.isNotBlank() }.distinct()
                val shouldAutoDistribute = autoDistributeRefund || (refundAccountId.isNullOrBlank() && distinctOriginalAccountIds.size > 1)
                if (shouldAutoDistribute && originalSalePayments.isNotEmpty()) {
                    val breakdown = mutableListOf<com.example.util.SalePaymentBreakdownItem>()
                    for (tx in originalSalePayments) {
                        val amt = round2(tx.amount)
                        if (amt <= 0.0) continue
                        val acc = db.accountDao().getAccountById(tx.accountId)
                            ?: throw IllegalStateException("أحد حسابات الدفع الأصلية غير موجود للرد النقدي التلقائي، يرجى اختيار حساب رد بديل")
                        breakdown.add(
                            com.example.util.SalePaymentBreakdownItem(
                                method = com.example.util.SplitPaymentCalculator.resolveTransactionPaymentMethod(
                                    paymentMethodColumn = tx.paymentMethod,
                                    notes = tx.notes,
                                    fallbackMethod = sale.paymentMethod
                                ),
                                accountId = acc.id,
                                accountName = acc.name,
                                amount = amt
                            )
                        )
                    }
                    if (breakdown.isEmpty()) {
                        throw IllegalStateException("لا توجد حسابات دفع أصلية صالحة للرد النقدي بقيمة $cashToCustomer ج.م")
                    }
                    com.example.util.SplitPaymentCalculator.allocateProportionalRefund(cashToCustomer, breakdown)
                } else if (!refundAccountId.isNullOrBlank()) {
                    val explicitAccount = db.accountDao().getAccountById(refundAccountId)
                        ?: throw IllegalStateException("حساب الخزينة المحدد للرد النقدي غير موجود أو غير صالح، ولم يتم تسجيل المرتجع")
                    listOf(
                        com.example.util.SaleRefundAllocation(
                            accountId = explicitAccount.id,
                            accountName = explicitAccount.name,
                            amount = cashToCustomer
                        )
                    )
                } else {
                    val saleAccount = sale.accountId?.takeIf { it.isNotBlank() }?.let { db.accountDao().getAccountById(it) }
                    val allAccounts = db.accountDao().getAllAccounts().first()
                    val fallbackAccount = saleAccount
                        ?: allAccounts.firstOrNull { it.isDefault }
                        ?: allAccounts.firstOrNull()
                        ?: throw IllegalStateException("لا يوجد حساب خزينة صالح للرد النقدي بقيمة $cashToCustomer ج.م، يرجى إنشاء أو تحديد خزينة أولاً")
                    listOf(
                        com.example.util.SaleRefundAllocation(
                            accountId = fallbackAccount.id,
                            accountName = fallbackAccount.name,
                            amount = cashToCustomer
                        )
                    )
                }
            }
        } else {
            emptyList()
        }
        val effectiveAccountId: String? = resolvedRefundLines.maxByOrNull { it.amount }?.accountId

        val deviceIdx = repo.currentDeviceIndex()
        val nextReturnNo = repo.allocateNextFreeReturnNumber(deviceIdx)
        val totalDebtDeducted = round2(thisDebtDeducted + priorDebtDeducted)
        val returnId = UUID.randomUUID().toString()

        // Post ledger entries with deterministic ret_offset_ IDs so LedgerRecomputer maps offsets per invoice
        if (thisDebtDeducted > 0 && customer != null) {
            repo.postCustomerEntry(
                id = "ret_offset_${returnId}_${sale.id}",
                customerId = customer.id,
                type = CustomerLedgerType.RETURN_DEBT_OFFSET.name,
                debit = 0.0,
                credit = thisDebtDeducted,
                refId = sale.id,
                refNumber = "RET-$nextReturnNo",
                userId = currentUser?.id ?: "",
                notes = "خصم متبقي فاتورة #${sale.invoiceNumber} بسبب مرتجع"
            )
        }

        if (priorDebtAllocations.isNotEmpty() && customer != null) {
            for ((targetSale, allocatedAmount) in priorDebtAllocations) {
                repo.postCustomerEntry(
                    id = "ret_offset_${returnId}_${targetSale.id}",
                    customerId = customer.id,
                    type = CustomerLedgerType.RETURN_DEBT_OFFSET.name,
                    debit = 0.0,
                    credit = allocatedAmount,
                    refId = targetSale.id,
                    refNumber = "RET-$nextReturnNo",
                    userId = currentUser?.id ?: "",
                    notes = "خصم من مديونية فاتورة #${targetSale.invoiceNumber} لمرتجع فاتورة #${sale.invoiceNumber}"
                )
                db.saleDao().updateSale(
                    targetSale.copy(
                        debtOffsetAmount = round2(targetSale.debtOffsetAmount + allocatedAmount)
                    )
                )
            }
        }

        if (creditAdded > 0 && customer != null) {
            repo.postCustomerEntry(
                customerId = customer.id,
                type = CustomerLedgerType.RETURN_CREDIT.name,
                debit = 0.0,
                credit = creditAdded,
                refId = sale.id,
                refNumber = "RET-$nextReturnNo",
                userId = currentUser?.id ?: "",
                notes = "رصيد دائن لمرتجع فاتورة #${sale.invoiceNumber}"
            )
        }

        if (cashToCustomer > 0 && resolvedRefundLines.isNotEmpty()) {
            for (refundLine in resolvedRefundLines) {
                db.accountDao().adjustAccountBalance(refundLine.accountId, -refundLine.amount)
                val splitSuffix = if (resolvedRefundLines.size > 1 && refundLine.accountName.isNotBlank()) {
                    " [${refundLine.accountName}]"
                } else ""
                val refundMethodLabel = refundLine.method.trim().ifBlank { refundLine.accountName.trim().ifBlank { "نقدي" } }
                db.accountDao().insertTransaction(
                    FinancialTransactionEntity(
                        accountId = refundLine.accountId,
                        type = TransactionType.SALE_RETURN_REFUND.name,
                        amount = refundLine.amount,
                        referenceId = sale.id,
                        referenceNumber = "RET-$nextReturnNo",
                        category = "مرتجعات مبيعات",
                        paymentMethod = refundMethodLabel,
                        notes = "رد نقدي لمرتجع فاتورة #${sale.invoiceNumber}$splitSuffix للعميل ${sale.customerName} - $trimmedReason",
                        userId = currentUser?.id ?: ""
                    )
                )
            }
        }

        val splitRefundDetail = if (resolvedRefundLines.size > 1) {
            " (" + resolvedRefundLines.joinToString(" + ") { "${it.accountName.ifBlank { it.accountId }}: ${it.amount}" } + ")"
        } else ""
        val refundMethodArabic = when {
            cashToCustomer > 0 && totalDebtDeducted > 0 -> "خصم من المديونية (${totalDebtDeducted} ج.م) + رد نقدي (${cashToCustomer} ج.م)$splitRefundDetail"
            totalDebtDeducted > 0 && creditAdded > 0 -> "خصم من المديونية (${totalDebtDeducted} ج.م) + رصيد دائن (${creditAdded} ج.م)"
            totalDebtDeducted > 0 && priorDebtDeducted > 0 && thisDebtDeducted <= 0.0001 -> "خصم من مديونية فواتير سابقة"
            totalDebtDeducted > 0 -> "خصم من مديونية الفاتورة"
            creditAdded > 0 -> "إضافة رصيد دائن للعميل"
            resolvedRefundLines.size > 1 -> "رد نقدي مقسّم للعميل$splitRefundDetail"
            else -> "رد نقدي للعميل من الخزينة"
        }

        val returnEntity = ReturnEntity(
            id = returnId,
            returnNumber = nextReturnNo,
            type = ReturnType.SALE_RETURN.name,
            originalInvoiceId = saleId,
            originalInvoiceNumber = sale.invoiceNumber,
            entityId = sale.customerId,
            entityName = sale.customerName,
            totalAmount = totalRefund,
            cashRefunded = cashToCustomer,
            debtOffset = totalDebtDeducted,
            creditIssued = creditAdded,
            refundMethod = refundMethodArabic,
            accountId = if (cashToCustomer > 0) effectiveAccountId else null,
            reason = trimmedReason,
            userId = currentUser?.id ?: "",
            userName = currentUser?.fullName ?: "النظام"
        )
        val insertedReturnRow = db.returnDao().insertReturnIgnore(returnEntity)
        if (insertedReturnRow == -1L) {
            throw IllegalStateException("تعذر حفظ المرتجع بسبب تضارب رقم المرتجع، يرجى المحاولة مرة أخرى")
        }

        val itemsWithReturnId = processedItems.map {
            it.copy(returnId = returnEntity.id, quantity = com.example.util.UnitPolicy.roundQty(it.quantity))
        }
        db.returnDao().insertReturnItems(itemsWithReturnId)

        // Restore stock to inventory: PRODUCT and MATERIAL items (mirroring createSale)
        for (item in itemsWithReturnId) {
            when (item.itemType) {
                ItemType.PRODUCT.name, ItemType.MATERIAL.name -> {
                    val restoreQty = com.example.util.UnitPolicy.roundQty(item.quantity)
                    db.productDao().adjustStock(item.productId, restoreQty)
                    val updated = db.productDao().getProductById(item.productId)
                    db.stockMovementDao().insertMovement(
                        StockMovementEntity(
                            productId = item.productId,
                            productName = item.productName,
                            type = StockMovementType.SALE_RETURN.name,
                            quantityChange = restoreQty,
                            remainingStockAfter = com.example.util.UnitPolicy.roundQty(updated?.currentStock ?: 0.0),
                            referenceId = returnEntity.id,
                            referenceNumber = "RET-$nextReturnNo",
                            notes = "مرتجع مبيعات فاتورة #${sale.invoiceNumber} - السبب: $trimmedReason",
                            userId = currentUser?.id ?: ""
                        )
                    )
                }
                ItemType.SERVICE.name, ItemType.CUSTOM_JOB.name -> {
                    // Handled below if restoreConsumedMaterials is enabled
                }
                else -> {
                    throw IllegalArgumentException("نوع الصنف غير معروف ولا يمكن إرجاعه: ${item.itemType}")
                }
            }
        }

        // Optional restore consumed materials
        if (restoreConsumedMaterials) {
            for (item in itemsWithReturnId) {
                if (item.itemType == ItemType.SERVICE.name || item.itemType == ItemType.CUSTOM_JOB.name) {
                    val originalSaleItem = saleItems.find { it.id == item.saleItemId }
                    if (originalSaleItem != null && originalSaleItem.quantity > 0) {
                        val ratio = item.quantity / originalSaleItem.quantity
                        val materials = db.saleItemMaterialDao().getMaterialsForSale(saleId)
                            .filter { it.saleItemId == originalSaleItem.id }
                        for (mat in materials) {
                            val restoreQty = com.example.util.UnitPolicy.roundQty(mat.quantityConsumed * ratio)
                            if (restoreQty > 0) {
                                db.productDao().adjustStock(mat.materialId, restoreQty)
                                val updatedMat = db.productDao().getProductById(mat.materialId)
                                db.stockMovementDao().insertMovement(
                                    StockMovementEntity(
                                        productId = mat.materialId,
                                        productName = mat.materialName,
                                        type = StockMovementType.SALE_RETURN.name,
                                        quantityChange = restoreQty,
                                        remainingStockAfter = com.example.util.UnitPolicy.roundQty(updatedMat?.currentStock ?: 0.0),
                                        referenceId = returnEntity.id,
                                        referenceNumber = "RET-$nextReturnNo",
                                        notes = "استرجاع خامات مستهلكة لمرتجع ${item.productName}",
                                        userId = currentUser?.id ?: ""
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        // Update sale tracking fields while preserving original finalAmount, paidAmount, remainingAmount
        val updatedReturnedAmount = round2(sale.returnedAmount + totalRefund)
        val updatedRefundedCash = round2(sale.refundedCash + cashToCustomer)
        val updatedDebtOffset = round2(sale.debtOffsetAmount + thisDebtDeducted)
        val updatedCreditIssued = round2(sale.creditIssued + creditAdded)

        // Check if fully returned across all items
        val allReturnedItems = db.returnDao().getReturnedItemsForInvoice(saleId)
        val isFullyReturned = saleItems.all { sItem ->
            val totalRet = com.example.util.UnitPolicy.roundQty(
                allReturnedItems.filter { it.saleItemId == sItem.id || (it.saleItemId.isBlank() && it.productId == sItem.productId) }.sumOf { it.quantity }
            )
            totalRet >= com.example.util.UnitPolicy.roundQty(sItem.quantity) - 0.0001
        }

        val newStatus = if (isFullyReturned) SaleStatus.RETURNED.name else SaleStatus.PARTIALLY_RETURNED.name
        db.saleDao().updateSale(
            sale.copy(
                returnedAmount = updatedReturnedAmount,
                refundedCash = updatedRefundedCash,
                debtOffsetAmount = updatedDebtOffset,
                creditIssued = updatedCreditIssued,
                status = newStatus
            )
        )

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = if (isFullyReturned) "مرتجع كلي لفاتورة" else "مرتجع جزئي لفاتورة",
                details = "مرتجع فاتورة #${sale.invoiceNumber} بقيمة $totalRefund ج.م - السبب: $trimmedReason - طريقة الرد: $refundMethodArabic - الحالة: ${if (isFullyReturned) "مرتجع كلي" else "مرتجع جزئي"}"
            )
        )
    }

    // Purchase Return (مرتجع المشتريات وإرجاع البضاعة للمورد)
    suspend fun getReturnedItemsForPurchase(purchaseId: String): List<ReturnItemEntity> =
        db.returnDao().getActivePurchaseReturnItemsForInvoice(purchaseId)

    suspend fun getReturnsForPurchase(purchaseId: String): List<ReturnEntity> =
        db.returnDao().getReturnsForInvoice(purchaseId)
            .filter { it.type == ReturnType.PURCHASE_RETURN.name }

    suspend fun getActivePurchaseReturnsForInvoice(purchaseId: String): List<ReturnEntity> =
        db.returnDao().getActivePurchaseReturnsForInvoice(purchaseId)

    suspend fun createPurchaseReturn(
        purchaseId: String,
        itemsToReturn: List<ReturnItemEntity>,
        reason: String,
        refundAccountId: String?,
        currentUser: UserEntity?,
        refundMode: String = com.example.util.PurchaseReturnCalculator.MODE_AUTO,
        shippingPolicy: com.example.util.ReturnShippingPolicy = com.example.util.PurchaseReturnCalculator.DEFAULT_SHIPPING_POLICY,
        returnId: String = java.util.UUID.randomUUID().toString()
    ): ReturnEntity = db.withTransaction {
        val actor = repo.requireAuthorizedActor(currentUser, Permissions.PURCHASES_MANAGE, "إجراء مرتجع مشتريات")
        if (itemsToReturn.isEmpty()) {
            throw IllegalArgumentException("يجب تحديد صنف واحد على الأقل لعمل مرتجع المشتريات")
        }
        val cleanMode = refundMode.trim().uppercase()
        if (cleanMode !in com.example.util.PurchaseReturnCalculator.VALID_REFUND_MODES) {
            throw IllegalArgumentException("طريقة تسوية المرتجع غير صالحة: $refundMode")
        }

        // Idempotency: if caller retries the same return attempt ID, return existing record cleanly
        val cleanReturnId = returnId.trim().ifBlank { java.util.UUID.randomUUID().toString() }
        db.returnDao().getReturnById(cleanReturnId)?.let { existing ->
            return@withTransaction existing
        }

        val purchase = db.purchaseDao().getPurchaseById(purchaseId)
            ?: throw IllegalArgumentException("فاتورة الشراء غير موجودة")
        if (purchase.status == "VOIDED") {
            throw IllegalStateException("فاتورة الشراء ملغاة ولا يمكن عمل مرتجع لها")
        }

        val purchaseItems = db.purchaseDao().getItemsForPurchaseSync(purchaseId)
        val activePriorReturns = db.returnDao().getActivePurchaseReturnsForInvoice(purchaseId)
        val activePriorItems = db.returnDao().getActivePurchaseReturnItemsForInvoice(purchaseId)
        val priorReturnedTotal = sumMoney(activePriorReturns.map { it.totalAmount })
        val priorCashRefunded = sumMoney(activePriorReturns.map { it.cashRefunded })

        // Resolve purchase items, reject foreign items & non-positive qty, aggregate duplicate lines
        val resolvedPairs = mutableListOf<Pair<ReturnItemEntity, PurchaseItemEntity>>()
        val requestedQtyByPurchaseItemId = linkedMapOf<String, Double>()
        for (item in itemsToReturn) {
            val purchaseItem = purchaseItems.find {
                it.id == item.saleItemId
            } ?: throw IllegalArgumentException("الصنف ${item.productName} غير موجود بفاتورة الشراء")
            if (item.quantity.isNaN() || item.quantity.isInfinite() || item.quantity <= 0.0001) {
                throw IllegalStateException("الكمية المرتجعة يجب أن تكون أكبر من الصفر للصنف ${purchaseItem.productName}")
            }
            val cleanQty = com.example.util.UnitPolicy.roundQty(item.quantity)
            if (cleanQty <= 0.0001) {
                throw IllegalStateException("الكمية المرتجعة يجب أن تكون أكبر من الصفر للصنف ${purchaseItem.productName}")
            }
            requestedQtyByPurchaseItemId[purchaseItem.id] =
                com.example.util.UnitPolicy.roundQty((requestedQtyByPurchaseItemId[purchaseItem.id] ?: 0.0) + cleanQty)
            resolvedPairs.add(item.copy(quantity = cleanQty) to purchaseItem)
        }

        // Validate aggregated quantities against (purchased - alreadyReturned)
        for ((pItemId, totalRequestedQty) in requestedQtyByPurchaseItemId) {
            val pItem = purchaseItems.first { it.id == pItemId }
            val alreadyReturned = db.returnDao().getTotalReturnedQtyForPurchaseItem(pItemId)
            val returnableQty = com.example.util.UnitPolicy.roundQty((pItem.quantity - alreadyReturned).coerceAtLeast(0.0))
            if (totalRequestedQty > returnableQty + 0.0001) {
                throw IllegalStateException(
                    "الكمية المرتجعة (${com.example.util.UnitPolicy.formatQty(totalRequestedQty)}) تتجاوز المتاح للإرجاع (${com.example.util.UnitPolicy.formatQty(returnableQty)}) للصنف ${pItem.productName}"
                )
            }
        }

        // Validate products exist / are not deleted and check physical stock + reserved warnings
        val requestedQtyByProductId = linkedMapOf<String, Double>()
        for ((reqItem, pItem) in resolvedPairs) {
            requestedQtyByProductId[pItem.productId] =
                com.example.util.UnitPolicy.roundQty((requestedQtyByProductId[pItem.productId] ?: 0.0) + reqItem.quantity)
        }

        val deletedProducts = mutableListOf<String>()
        val insufficientProducts = mutableListOf<String>()
        val reservedWarnings = mutableListOf<String>()
        val storeSettings = db.storeSettingsDao().getSettings()
        val allowNegativeStock = storeSettings?.allowNegativeStock ?: false
        val reservedByProductId = db.orderDao().getReservedStockByProductSync()
            .associate { it.productId to it.reservedQty }

        for ((prodId, totalDeductQty) in requestedQtyByProductId) {
            val fallbackName = purchaseItems.firstOrNull { it.productId == prodId }?.productName ?: prodId
            val prod = db.productDao().getProductById(prodId)
            if (prod == null || !prod.isActive) {
                deletedProducts.add(fallbackName)
                continue
            }
            if (!allowNegativeStock && prod.currentStock + 1e-9 < totalDeductQty) {
                insufficientProducts.add(
                    "«${prod.name}» (المتاح: ${com.example.util.UnitPolicy.formatQty(prod.currentStock)}، المطلوب: ${com.example.util.UnitPolicy.formatQty(totalDeductQty)})"
                )
            }
            val reserved = reservedByProductId[prodId] ?: 0.0
            val availableAfter = prod.currentStock - totalDeductQty - reserved
            if (reserved > 1e-9 && availableAfter < -1e-9) {
                reservedWarnings.add(
                    "«${prod.name}» (الفعلي بعد المرتجع: ${com.example.util.UnitPolicy.formatQty(prod.currentStock - totalDeductQty)}، المحجوز للأوردرات: ${com.example.util.UnitPolicy.formatQty(reserved)})"
                )
            }
        }
        if (deletedProducts.isNotEmpty()) {
            throw IllegalStateException("لا يمكن إرجاع أصناف محذوفة أو غير نشطة: ${deletedProducts.joinToString("، ")}")
        }
        if (insufficientProducts.isNotEmpty()) {
            throw IllegalStateException(
                "الرصيد الفعلي في المخزن غير كافٍ لإرجاع الأصناف التالية:\n${insufficientProducts.joinToString("\n")}"
            )
        }

        // Calculate exact refund value with BigDecimal HALF_UP, residual pennies, and invoice cap
        val calculation = com.example.util.PurchaseReturnCalculator.calculate(
            purchase = purchase,
            purchaseItems = purchaseItems,
            priorReturnedItems = activePriorItems,
            priorReturnedTotal = priorReturnedTotal,
            requestedLines = resolvedPairs.map { (reqItem, pItem) ->
                com.example.util.PurchaseReturnLineInput(
                    purchaseItemId = pItem.id,
                    requestedQuantity = reqItem.quantity
                )
            },
            shippingPolicy = shippingPolicy
        )

        val totalRefund = calculation.totalRefund
        val supplier = if (!purchase.supplierId.isNullOrBlank()) {
            db.supplierDao().getSupplierById(purchase.supplierId)
        } else null
        val hasSupplier = supplier != null && !purchase.supplierId.isNullOrBlank()

        val purchaseRemainingUnpaid = round2(purchase.remainingAmount.coerceAtLeast(0.0))
        val purchasePaidAvailable = round2((purchase.paidAmount - priorCashRefunded).coerceAtLeast(0.0))
        val settlement = com.example.util.PurchaseReturnCalculator.computeSettlement(
            totalRefund = totalRefund,
            purchaseRemainingUnpaid = purchaseRemainingUnpaid,
            purchasePaidTotal = purchasePaidAvailable,
            refundMode = cleanMode,
            hasRegisteredSupplier = hasSupplier
        )

        // Validate refund treasury account BEFORE any DB writes when cash is refunded
        val refundAccount = if (settlement.cashRefunded > 0.0) {
            val targetAccId = refundAccountId?.takeIf { it.isNotBlank() }
                ?: purchase.accountId?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("يجب تحديد خزينة أو حساب صالح لاستلام الرد النقدي بقيمة ${settlement.cashRefunded} ج.م")
            db.accountDao().getAccountById(targetAccId)
                ?: throw IllegalStateException("حساب الخزينة المحدد غير موجود أو غير صالح")
        } else null

        val deviceIdx = repo.currentDeviceIndex()
        val nextReturnNo = repo.allocateNextFreeReturnNumber(deviceIdx)
        val returnRef = "RET-$nextReturnNo"

        val refundMethodArabic = buildString {
            val parts = mutableListOf<String>()
            if (settlement.debtOffset > 0.0) parts.add("خصم من دين الفاتورة (${settlement.debtOffset} ج.م)")
            if (settlement.cashRefunded > 0.0) parts.add("تحصيل نقدي (${settlement.cashRefunded} ج.م)")
            if (settlement.creditIssued > 0.0) parts.add("رصيد دائن عند المورد (${settlement.creditIssued} ج.م)")
            append(if (parts.isEmpty()) "بدون تسوية مالية" else parts.joinToString(" + "))
        }

        val cleanReason = reason.trim().ifBlank { "مرتجع للمورد" }
        val returnEntity = ReturnEntity(
            id = cleanReturnId,
            returnNumber = nextReturnNo,
            type = ReturnType.PURCHASE_RETURN.name,
            originalInvoiceId = purchase.id,
            originalInvoiceNumber = purchase.invoiceNumber,
            entityId = purchase.supplierId,
            entityName = supplier?.name ?: purchase.supplierName,
            totalAmount = settlement.totalRefund,
            cashRefunded = settlement.cashRefunded,
            debtOffset = settlement.debtOffset,
            creditIssued = settlement.creditIssued,
            refundMethod = refundMethodArabic,
            accountId = refundAccount?.id,
            reason = cleanReason,
            userId = actor.id,
            userName = actor.fullName.ifBlank { actor.username }
        )

        val insertedRow = db.returnDao().insertReturnIgnore(returnEntity)
        if (insertedRow == -1L) {
            // Re-check if same id was committed concurrently; otherwise unique number collision
            db.returnDao().getReturnById(cleanReturnId)?.let { return@withTransaction it }
            throw IllegalStateException("تعذر حفظ مرتجع المشتريات بسبب تضارب رقم المرتجع، يرجى المحاولة مرة أخرى")
        }

        val itemsWithReturnId = resolvedPairs.mapIndexed { idx, (reqItem, pItem) ->
            val calcLine = calculation.lines[idx]
            val unitBuy = round2(pItem.unitBuyPrice)
            ReturnItemEntity(
                id = java.util.UUID.randomUUID().toString(),
                returnId = returnEntity.id,
                productId = pItem.productId,
                productName = pItem.productName,
                quantity = com.example.util.UnitPolicy.roundQty(reqItem.quantity),
                unitPrice = unitBuy,
                subtotal = calcLine.refundAmount,
                saleItemId = pItem.id, // Stores PurchaseItemEntity.id (no schema migration)
                itemType = ItemType.PRODUCT.name,
                unitCost = unitBuy,
                netUnitPrice = calcLine.netUnitPrice,
                taxPortion = calcLine.taxPortion
            )
        }
        db.returnDao().insertReturnItems(itemsWithReturnId)

        // Deduct stock and reverse weighted average cost using the exact same formula as voidPurchase
        for (item in itemsWithReturnId) {
            val existingProd = db.productDao().getProductById(item.productId)
            val currentStock = existingProd?.currentStock ?: 0.0
            val currentCost = existingProd?.buyPrice ?: 0.0
            val newCost = com.example.util.PurchaseReturnCalculator.reverseAverageCost(
                currentStock = currentStock,
                currentCost = currentCost,
                qtyToRemove = item.quantity,
                unitBuyCost = item.unitCost
            )
            val deductQty = com.example.util.UnitPolicy.roundQty(item.quantity)
            db.productDao().adjustStock(item.productId, -deductQty)
            val updated = db.productDao().getProductById(item.productId)
            if (updated != null && updated.buyPrice != newCost) {
                db.productDao().updateProduct(updated.copy(buyPrice = newCost))
            }
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    productId = item.productId,
                    productName = item.productName,
                    type = StockMovementType.PURCHASE_RETURN.name,
                    quantityChange = -deductQty,
                    remainingStockAfter = com.example.util.UnitPolicy.roundQty(updated?.currentStock ?: 0.0),
                    referenceId = returnEntity.id,
                    referenceNumber = returnRef,
                    notes = "مرتجع مشتريات فاتورة #${purchase.invoiceNumber} - $cleanReason",
                    userId = actor.id
                )
            )
        }

        // Post supplier ledger entries (refId = returnEntity.id, refNumber = RET-X)
        if (settlement.debtOffset > 0.0 && hasSupplier) {
            repo.postSupplierEntry(
                supplierId = supplier!!.id,
                type = SupplierLedgerType.RETURN_DEBT_OFFSET.name,
                debit = 0.0,
                credit = settlement.debtOffset,
                refId = returnEntity.id,
                refNumber = returnRef,
                userId = actor.id,
                notes = "خصم من مديونية فاتورة شراء #${purchase.invoiceNumber} بسبب مرتجع - $cleanReason"
            )
        }
        if (settlement.creditIssued > 0.0 && hasSupplier) {
            repo.postSupplierEntry(
                supplierId = supplier!!.id,
                type = SupplierLedgerType.RETURN_CREDIT.name,
                debit = 0.0,
                credit = settlement.creditIssued,
                refId = returnEntity.id,
                refNumber = returnRef,
                userId = actor.id,
                notes = "رصيد دائن لنا عند المورد من مرتجع فاتورة شراء #${purchase.invoiceNumber} - $cleanReason"
            )
        }

        // Record cash refund inflow into treasury account
        if (settlement.cashRefunded > 0.0 && refundAccount != null) {
            val poMethod = com.example.util.SplitPaymentCalculator.cleanSingleMethodLabel(
                purchase.paymentMethod,
                defaultIfBlank = "نقدي"
            )
            db.accountDao().adjustAccountBalance(refundAccount.id, settlement.cashRefunded)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = refundAccount.id,
                    type = TransactionType.PURCHASE_RETURN_COLLECT.name,
                    amount = settlement.cashRefunded,
                    referenceId = returnEntity.id,
                    referenceNumber = returnRef,
                    category = "مرتجعات مشتريات",
                    paymentMethod = poMethod,
                    notes = "تحصيل رد نقدي لمرتجع شراء فاتورة #${purchase.invoiceNumber} من ${returnEntity.entityName} - $cleanReason",
                    userId = actor.id
                )
            )
        }

        // Reduce purchase remainingAmount by debtOffset
        if (settlement.debtOffset > 0.0) {
            val newRemaining = round2(maxOf(0.0, purchase.remainingAmount - settlement.debtOffset))
            db.purchaseDao().updatePurchase(purchase.copy(remainingAmount = newRemaining))
        }

        // Log warning if return pushed available (physical - reserved) stock below zero
        if (reservedWarnings.isNotEmpty()) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName.ifBlank { actor.username },
                    action = "تحذير: مرتجع مشتريات أثّر على المخزون المحجوز",
                    details = "مرتجع #$nextReturnNo لفاتورة شراء #${purchase.invoiceNumber}: ${reservedWarnings.joinToString(" | ")}"
                )
            )
        }

        // Audit summary
        val itemsSummary = itemsWithReturnId.joinToString("، ") {
            "${it.productName} (${com.example.util.UnitPolicy.formatQty(it.quantity)})"
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName.ifBlank { actor.username },
                action = if (calculation.willCompleteFullReturn) "مرتجع مشتريات كلي" else "مرتجع مشتريات جزئي",
                details = "مرتجع #$nextReturnNo | فاتورة شراء #${purchase.invoiceNumber} | المورد: ${returnEntity.entityName} | القيمة: ${settlement.totalRefund} ج.م | التسوية: $refundMethodArabic | الوضع: $cleanMode | الأصناف: $itemsSummary"
            )
        )

        return@withTransaction returnEntity
    }

    suspend fun voidPurchaseReturn(
        returnId: String,
        reason: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        val actor = repo.requireAuthorizedActor(currentUser, Permissions.PURCHASES_MANAGE, "إلغاء مرتجع مشتريات")
        val cleanReason = reason.trim()
        require(cleanReason.isNotEmpty()) { "يجب كتابة سبب واضح لإلغاء مرتجع المشتريات" }

        val ret = db.returnDao().getReturnById(returnId)
            ?: throw IllegalArgumentException("مرتجع المشتريات غير موجود")
        if (ret.type != ReturnType.PURCHASE_RETURN.name) {
            throw IllegalArgumentException("السجل المحدد ليس مرتجع مشتريات")
        }

        // Idempotent: once only
        val existingVoidEvents = db.syncDao().getEventsForTarget(ret.id, SyncEventEntity.TYPE_PURCHASE_RETURN_VOID)
        if (existingVoidEvents.isNotEmpty()) return@withTransaction

        val voidRef = "VOID-RET-${ret.returnNumber}"

        // Check treasury balance before reversing cash collected
        val collectTxs = db.accountDao().getTransactionsByReference(
            type = TransactionType.PURCHASE_RETURN_COLLECT.name,
            referenceId = ret.id
        )
        for (tx in collectTxs) {
            val txAmt = round2(tx.amount)
            if (txAmt > 0.0 && tx.accountId.isNotBlank()) {
                val acc = db.accountDao().getAccountById(tx.accountId)
                if (acc != null && round2(acc.balance - txAmt) < -0.005) {
                    if (actor.role != UserRole.ADMIN.name) {
                        throw IllegalStateException(
                            "لا يمكن إلغاء المرتجع لأن رصيد الخزينة (${acc.name}: ${round2(acc.balance)} ج.م) سيصبح سالباً. يتطلب صلاحية المدير العام."
                        )
                    }
                }
            }
        }

        // Record immutable void event (synced across devices via trg_sync_events_ai)
        val payloadJson = org.json.JSONObject()
            .put("reason", cleanReason)
            .put("voidRef", voidRef)
            .put("returnNumber", ret.returnNumber)
            .toString()
        db.syncDao().insertEventIgnore(
            SyncEventEntity(
                id = "ev_prv_${ret.id}",
                eventType = SyncEventEntity.TYPE_PURCHASE_RETURN_VOID,
                targetId = ret.id,
                payloadJson = payloadJson,
                deviceId = db.syncDao().getStateValue(SyncStateEntity.KEY_DEVICE_ID),
                createdAt = System.currentTimeMillis()
            )
        )

        // 1. Restore stock and weighted average cost
        val returnItems = db.returnDao().getReturnItemsByReturnId(ret.id)
        for (item in returnItems) {
            val existingProd = db.productDao().getProductById(item.productId)
            val currentStock = existingProd?.currentStock ?: 0.0
            val currentCost = existingProd?.buyPrice ?: 0.0
            val restoreQty = com.example.util.UnitPolicy.roundQty(item.quantity)
            val newCost = com.example.util.PurchaseReturnCalculator.applyWeightedAverageCost(
                currentStock = currentStock,
                currentCost = currentCost,
                qtyToAdd = restoreQty,
                unitBuyCost = item.unitCost
            )
            db.productDao().adjustStock(item.productId, restoreQty)
            val updated = db.productDao().getProductById(item.productId)
            if (updated != null && updated.buyPrice != newCost) {
                db.productDao().updateProduct(updated.copy(buyPrice = newCost))
            }
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    productId = item.productId,
                    productName = item.productName,
                    type = StockMovementType.ADJUSTMENT_INCREASE.name,
                    quantityChange = restoreQty,
                    remainingStockAfter = com.example.util.UnitPolicy.roundQty(updated?.currentStock ?: 0.0),
                    referenceId = ret.id,
                    referenceNumber = voidRef,
                    notes = "إلغاء مرتجع مشتريات #${ret.returnNumber} - $cleanReason",
                    userId = actor.id
                )
            )
        }

        // 2. Reverse supplier ledger entries tied to this return
        if (!ret.entityId.isNullOrBlank()) {
            val originalEntries = db.supplierLedgerDao().getLedgerForSupplierSync(ret.entityId)
                .filter {
                    it.refId == ret.id &&
                        (it.type == SupplierLedgerType.RETURN_DEBT_OFFSET.name ||
                            it.type == SupplierLedgerType.RETURN_CREDIT.name)
                }
            for (entry in originalEntries) {
                val creditToReverse = round2(entry.credit)
                if (creditToReverse > 0.0) {
                    repo.postSupplierEntry(
                        supplierId = ret.entityId,
                        type = SupplierLedgerType.VOID.name,
                        debit = creditToReverse,
                        credit = 0.0,
                        refId = ret.id,
                        refNumber = voidRef,
                        userId = actor.id,
                        notes = "عكس قيد إلغاء مرتجع مشتريات #${ret.returnNumber} - $cleanReason"
                    )
                }
            }
        }

        // 3. Reverse treasury cash collection transactions
        for (tx in collectTxs) {
            val txAmt = round2(tx.amount)
            if (txAmt > 0.0 && tx.accountId.isNotBlank()) {
                db.accountDao().adjustAccountBalance(tx.accountId, -txAmt)
                db.accountDao().insertTransaction(
                    FinancialTransactionEntity(
                        accountId = tx.accountId,
                        type = TransactionType.ADJUSTMENT.name,
                        amount = -txAmt,
                        referenceId = ret.id,
                        referenceNumber = voidRef,
                        category = "إلغاء مرتجع مشتريات",
                        paymentMethod = tx.paymentMethod.ifBlank { "نقدي" },
                        notes = "عكس تحصيل إلغاء مرتجع مشتريات #${ret.returnNumber} - $cleanReason",
                        userId = actor.id
                    )
                )
            }
        }

        // 4. Restore purchase remainingAmount by debtOffset
        if (ret.debtOffset > 0.0 && !ret.originalInvoiceId.isNullOrBlank()) {
            val purchase = db.purchaseDao().getPurchaseById(ret.originalInvoiceId)
            if (purchase != null) {
                val maxPossibleRemaining = if (purchase.paidAtPurchase > 0.0 || purchase.creditAtPurchase > 0.0) {
                    purchase.creditAtPurchase
                } else {
                    purchase.finalAmount
                }
                val restoredRemaining = round2(minOf(maxPossibleRemaining, purchase.remainingAmount + ret.debtOffset))
                db.purchaseDao().updatePurchase(purchase.copy(remainingAmount = restoredRemaining))
            }
        }

        // 5. Audit log
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName.ifBlank { actor.username },
                action = "إلغاء مرتجع مشتريات",
                details = "تم إلغاء مرتجع مشتريات #${ret.returnNumber} (فاتورة شراء #${ret.originalInvoiceNumber}) بقيمة ${ret.totalAmount} ج.م - السبب: $cleanReason"
            )
        )
    }
}
