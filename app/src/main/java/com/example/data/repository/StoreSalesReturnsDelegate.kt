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
    suspend fun voidSale(saleId: String, reason: String, currentUser: UserEntity?): String = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.SALES_VOID, "إلغاء فاتورة بيع")
        val sale = db.saleDao().getSaleById(saleId) ?: return@withTransaction ""
        if (sale.status == SaleStatus.VOIDED.name) return@withTransaction ""
        if (sale.status != SaleStatus.COMPLETED.name || sale.returnedAmount > 0.0) {
            throw IllegalStateException("لا يمكن إلغاء فاتورة تم عمل مرتجع لها جزئياً أو كلياً")
        }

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

        if (originalPaidAtSale > 0.0 && sale.accountId.isNullOrBlank()) {
            throw IllegalArgumentException("لا يمكن إلغاء فاتورة مدفوعة بدون تحديد الخزينة أو الحساب المرتبط بها")
        }

        val items = db.saleDao().getItemsForSaleSync(saleId)
        // 1. Restore product stock
        for (item in items) {
            if (item.itemType == ItemType.PRODUCT.name) {
                db.productDao().adjustStock(item.productId, item.quantity)
                val updated = db.productDao().getProductById(item.productId)
                db.stockMovementDao().insertMovement(
                    StockMovementEntity(
                        productId = item.productId,
                        productName = item.productName,
                        type = StockMovementType.ADJUSTMENT_INCREASE.name,
                        quantityChange = item.quantity,
                        remainingStockAfter = updated?.currentStock ?: 0.0,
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
            db.productDao().adjustStock(mat.materialId, mat.quantityConsumed)
            val updatedMat = db.productDao().getProductById(mat.materialId)
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    productId = mat.materialId,
                    productName = mat.materialName,
                    type = StockMovementType.ADJUSTMENT_INCREASE.name,
                    quantityChange = mat.quantityConsumed,
                    remainingStockAfter = updatedMat?.currentStock ?: 0.0,
                    referenceId = sale.id,
                    referenceNumber = "VOID-INV-${sale.invoiceNumber}",
                    notes = "إلغاء فاتورة بيع #${sale.invoiceNumber} - استرجاع خامات مستهلكة ($reason)",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // 2. Reverse account cash (only what was paid at the time of sale)
        if (originalPaidAtSale > 0.0 && !sale.accountId.isNullOrBlank()) {
            db.accountDao().adjustAccountBalance(sale.accountId, -originalPaidAtSale)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = sale.accountId,
                    type = TransactionType.ADJUSTMENT.name,
                    amount = -originalPaidAtSale,
                    referenceId = sale.id,
                    referenceNumber = "VOID-INV-${sale.invoiceNumber}",
                    category = "إلغاء مبيعات",
                    notes = "عكس تحصيل إلغاء فاتورة بيع #${sale.invoiceNumber}",
                    userId = currentUser?.id ?: ""
                )
            )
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
                notes = "عكس مديونية إلغاء فاتورة #${sale.invoiceNumber}"
            )
        }

        // 4. Mark sale as VOIDED
        db.saleDao().updateSale(sale.copy(status = SaleStatus.VOIDED.name, notes = "${sale.notes} [ملغاة: $reason]"))

        val paidAfterSale = round2(maxOf(0.0, sale.paidAmount - originalPaidAtSale))
        val resultMessage = if (paidAfterSale > 0.0) {
            "تم الإلغاء، وما سدده العميل بعد البيع ($paidAfterSale) أصبح رصيداً دائناً له"
        } else {
            "تم إلغاء الفاتورة وعكس المخزون والحسابات بنجاح"
        }

        // 5. Audit log
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إلغاء فاتورة بيع",
                details = "إلغاء فاتورة #${sale.invoiceNumber} بقيمة ${sale.finalAmount} ج.م - السبب: $reason" +
                        if (paidAfterSale > 0.0) " - $resultMessage" else ""
            )
        )

        return@withTransaction resultMessage
    }

    // Void Purchase (إلغاء فاتورة الشراء مع عكس المخزون والأموال)
    suspend fun voidPurchase(purchaseId: String, reason: String, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.PURCHASES_MANAGE, "إلغاء فاتورة شراء")
        val purchase = db.purchaseDao().getPurchaseById(purchaseId) ?: return@withTransaction
        if (purchase.status == "VOIDED") return@withTransaction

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

        // 1. Deduct stock that was brought in and reverse weighted average cost
        for (item in items) {
            val existingProd = db.productDao().getProductById(item.productId)
            val currentStock = existingProd?.currentStock ?: 0.0
            val currentCost = existingProd?.buyPrice ?: 0.0
            val remainingStock = currentStock - item.quantity
            val newCost = if (remainingStock > 0.0) {
                maxOf(0.0, round2((currentStock * currentCost - item.quantity * item.unitBuyPrice) / remainingStock))
            } else {
                currentCost
            }
            db.productDao().adjustStock(item.productId, -item.quantity)
            val updated = db.productDao().getProductById(item.productId)
            if (updated != null && updated.buyPrice != newCost) {
                db.productDao().updateProduct(updated.copy(buyPrice = newCost))
            }
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    productId = item.productId,
                    productName = item.productName,
                    type = StockMovementType.ADJUSTMENT_DECREASE.name,
                    quantityChange = -item.quantity,
                    remainingStockAfter = updated?.currentStock ?: 0.0,
                    referenceId = purchase.id,
                    referenceNumber = "VOID-PO-${purchase.invoiceNumber}",
                    notes = "إلغاء فاتورة شراء #${purchase.invoiceNumber} - $reason",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // 2. Reverse account payment from PURCHASE_PAYMENT transaction (or paidAmount fallback)
        val purchasePaymentTx = db.accountDao().getTransactionByReference(
            type = TransactionType.PURCHASE_PAYMENT.name,
            referenceId = purchase.id
        )
        val paidToReverse = round2(purchasePaymentTx?.amount ?: purchase.paidAmount)
        val targetAccountId = purchasePaymentTx?.accountId?.takeIf { it.isNotBlank() } ?: purchase.accountId
        if (paidToReverse > 0.0 && !targetAccountId.isNullOrBlank()) {
            db.accountDao().adjustAccountBalance(targetAccountId, paidToReverse)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = targetAccountId,
                    type = TransactionType.ADJUSTMENT.name,
                    amount = paidToReverse,
                    referenceId = purchase.id,
                    referenceNumber = "VOID-PO-${purchase.invoiceNumber}",
                    category = "إلغاء مشتريات",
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
            val debtToReverse = round2(purchaseLedgerEntry?.debit ?: purchase.remainingAmount)
            if (debtToReverse > 0.0) {
                repo.postSupplierEntry(
                    supplierId = purchase.supplierId,
                    type = SupplierLedgerType.VOID.name,
                    debit = 0.0,
                    credit = debtToReverse,
                    refId = purchase.id,
                    refNumber = "VOID-PO-${purchase.invoiceNumber}",
                    userId = currentUser?.id ?: "",
                    notes = "عكس مديونية إلغاء فاتورة شراء #${purchase.invoiceNumber} - $reason"
                )
            }
        }

        // 4. Mark purchase as VOIDED
        db.purchaseDao().updatePurchase(purchase.copy(status = "VOIDED", notes = "${purchase.notes} [ملغاة: $reason]"))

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
        val roundedAmount = round2(expense.amount)
        db.expenseDao().deleteExpense(expense)
        // Reverse account deduction
        db.accountDao().adjustAccountBalance(expense.accountId, roundedAmount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = expense.accountId,
                type = TransactionType.ADJUSTMENT.name,
                amount = roundedAmount,
                category = "حذف مصروف",
                notes = "عكس مصروف محذوف: ${expense.category} - $roundedAmount ج.م",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "حذف مصروف",
                details = "${expense.category}: $roundedAmount ج.م"
            )
        )
    }

    suspend fun deleteIncomeSafe(income: IncomeEntity, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "حذف إيراد")
        val roundedAmount = round2(income.amount)
        db.incomeDao().deleteIncome(income)
        // Reverse account addition
        db.accountDao().adjustAccountBalance(income.accountId, -roundedAmount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = income.accountId,
                type = TransactionType.ADJUSTMENT.name,
                amount = -roundedAmount,
                category = "حذف إيراد",
                notes = "عكس إيراد محذوف: ${income.source} - $roundedAmount ج.م",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "حذف إيراد",
                details = "${income.source}: $roundedAmount ج.م"
            )
        )
    }

    // Transactional Sales (POS Checkout)
    suspend fun createSale(
        sale: SaleEntity,
        items: List<SaleItemEntity>,
        materialsPerItem: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        currentUser: UserEntity?
    ): SaleEntity = db.withTransaction {
        val actor = repo.requireAuthorizedActor(currentUser, Permissions.POS_SELL, "إجراء عملية بيع")
        if (sale.discountAmount > 0.0 || items.any { it.discount > 0.0 }) {
            repo.requirePermission(actor, Permissions.POS_DISCOUNT, "تطبيق خصم على الفاتورة")
        }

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
        val roundedPaid = round2(sale.paidAmount)
        val roundedRemaining = round2(sale.remainingAmount)
        val roundedFinal = round2(sale.finalAmount)
        val roundedTotalAmount = if (sale.totalAmount > 0.0) round2(sale.totalAmount) else itemsGrossSum

        val expectedPreTax = round2(itemsGrossSum - roundedDiscount)
        val actualPreTax = round2(roundedFinal - roundedTax)
        if (kotlin.math.abs(expectedPreTax - actualPreTax) > 0.01) {
            throw IllegalArgumentException("إجمالي الأصناف بعد الخصم ($expectedPreTax) لا يطابق الإجمالي قبل الضريبة ($actualPreTax)")
        }

        if (roundedPaid < 0.0 || roundedRemaining < 0.0) {
            throw IllegalArgumentException("المبالغ المدفوعة أو المتبقية لا يمكن أن تكون سالبة")
        }
        if (round2(roundedPaid + roundedRemaining) != roundedFinal) {
            throw IllegalArgumentException("مجموع المدفوع ($roundedPaid) والمتبقي ($roundedRemaining) لا يطابق الإجمالي ($roundedFinal)")
        }
        if (roundedPaid > roundedFinal) {
            throw IllegalArgumentException("المبلغ المدفوع ($roundedPaid) أكبر من إجمالي الفاتورة ($roundedFinal)")
        }
        if (roundedPaid > 0 && sale.accountId.isNullOrBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب عند استلام دفعة نقدية")
        }

        // Check Store Settings: Allow Negative Stock (aggregating per item & raw material across the cart)
        repo.validateStockAvailabilityIfRequired(
            lines = items.map { StoreRepository.StockCheckLine(it.id, it.productId, it.itemType, it.quantity) },
            materialsPerItem = materialsPerItem
        )

        // Check minAllowedPrice against effective unit price AFTER line discount + proportional invoice discount share
        val lineNetsAfterItemDisc = items.map { item ->
            val gross = calcLineGross(item.unitPrice, item.quantity)
            val lineDisc = round2(item.discount.coerceAtLeast(0.0)).coerceAtMost(gross)
            round2((gross - lineDisc).coerceAtLeast(0.0))
        }
        val sumItemDiscounts = sumMoney(items.map { item ->
            val gross = calcLineGross(item.unitPrice, item.quantity)
            round2(item.discount.coerceAtLeast(0.0)).coerceAtMost(gross)
        })
        val invoiceLevelDiscount = round2((roundedDiscount - sumItemDiscounts).coerceAtLeast(0.0))
        val totalNetAfterItemDisc = sumMoney(lineNetsAfterItemDisc)

        for ((index, item) in items.withIndex()) {
            val prod = db.productDao().getProductById(item.productId)
            if (prod != null && prod.minAllowedPrice > 0.0) {
                val lineNetAfterItemDisc = lineNetsAfterItemDisc[index]
                val invoiceDiscountShareBd = if (invoiceLevelDiscount > 0.0 && totalNetAfterItemDisc > 0.0 && lineNetAfterItemDisc > 0.0) {
                    BigDecimal(invoiceLevelDiscount.toString())
                        .multiply(BigDecimal(lineNetAfterItemDisc.toString()))
                        .divide(BigDecimal(totalNetAfterItemDisc.toString()), 6, RoundingMode.HALF_UP)
                } else {
                    BigDecimal.ZERO
                }
                val effectiveLineTotalBd = BigDecimal(lineNetAfterItemDisc.toString())
                    .subtract(invoiceDiscountShareBd)
                    .max(BigDecimal.ZERO)
                val effectiveUnitPriceBd = effectiveLineTotalBd
                    .divide(BigDecimal(item.quantity.toString()), 4, RoundingMode.HALF_UP)
                val minAllowedBd = BigDecimal(prod.minAllowedPrice.toString())
                if (effectiveUnitPriceBd.add(BigDecimal("0.001")) < minAllowedBd) {
                    val formattedEff = effectiveUnitPriceBd.setScale(2, RoundingMode.HALF_UP).toPlainString()
                    repo.requirePermission(
                        actor,
                        Permissions.POS_BELOW_MIN_PRICE,
                        "البيع بأقل من الحد الأدنى للسعر (${prod.minAllowedPrice}) للمنتج ${prod.name} (السعر الفعلي بعد الخصم: $formattedEff)"
                    )
                }
            }
        }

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
        if (roundedRemaining > 0) {
            if (effectiveCustomerId.isNullOrBlank()) {
                throw IllegalStateException("البيع بالآجل يتطلب تحديد عميل مسجل")
            }
            val customer = db.customerDao().getCustomerById(effectiveCustomerId)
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
            val item = rawItem.copy(
                discount = round2(rawItem.discount),
                subtotal = round2(rawItem.subtotal),
                buyCost = round2(rawItem.buyCost)
            )
            when (item.itemType) {
                ItemType.PRODUCT.name -> {
                    db.productDao().adjustStock(item.productId, -item.quantity)
                    val updatedProd = db.productDao().getProductById(item.productId)
                    val remStock = updatedProd?.currentStock ?: 0.0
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
                            val consumed = mat.quantity
                            db.productDao().adjustStock(mat.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(mat.materialId)
                            val remStock = updatedMat?.currentStock ?: 0.0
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
                            val consumed = r.quantityPerUnit * item.quantity
                            db.productDao().adjustStock(r.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(r.materialId)
                            val remStock = updatedMat?.currentStock ?: 0.0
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
                        val consumed = mat.quantity
                        db.productDao().adjustStock(mat.materialId, -consumed)
                        val updatedMat = db.productDao().getProductById(mat.materialId)
                        val remStock = updatedMat?.currentStock ?: 0.0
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
                    val remStock = updatedMat?.currentStock ?: 0.0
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

        // Handle Payment into Account
        if (finalSale.paidAmount > 0 && !finalSale.accountId.isNullOrBlank()) {
            db.accountDao().adjustAccountBalance(finalSale.accountId, finalSale.paidAmount)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = finalSale.accountId,
                    type = TransactionType.SALE_PAYMENT.name,
                    amount = finalSale.paidAmount,
                    referenceId = finalSale.id,
                    referenceNumber = "INV-$nextInvoiceNumber",
                    category = "مبيعات",
                    notes = "تحصيل فاتورة بيع رقم $nextInvoiceNumber للعميل ${finalSale.customerName}",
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
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = if (finalSale.remainingAmount > 0) "فاتورة بيع (آجل)" else "فاتورة بيع (نقدي)",
                details = "فاتورة رقم #$nextInvoiceNumber بمبلغ ${finalSale.finalAmount} ج.م للعميل ${finalSale.customerName}$debtNote"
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
            if (item.unitBuyPrice < 0.0) {
                throw IllegalArgumentException("سعر الشراء للصنف (${item.productName}) لا يمكن أن يكون سالباً")
            }
        }

        val roundedPaid = round2(purchase.paidAmount)
        val roundedRemaining = round2(purchase.remainingAmount)
        val roundedFinal = round2(purchase.finalAmount)
        if (roundedPaid < 0.0 || roundedRemaining < 0.0) {
            throw IllegalArgumentException("المبالغ المدفوعة أو المتبقية في فاتورة الشراء لا يمكن أن تكون سالبة")
        }
        if (round2(roundedPaid + roundedRemaining) != roundedFinal) {
            throw IllegalArgumentException("مجموع المدفوع ($roundedPaid) والمتبقي ($roundedRemaining) لا يطابق إجمالي فاتورة الشراء ($roundedFinal)")
        }
        if (roundedPaid > roundedFinal) {
            throw IllegalArgumentException("المبلغ المدفوع ($roundedPaid) أكبر من إجمالي فاتورة الشراء ($roundedFinal)")
        }
        if (roundedPaid > 0.0) {
            if (purchase.accountId.isNullOrBlank()) {
                throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب عند سداد دفعة في فاتورة الشراء")
            }
            db.accountDao().getAccountById(purchase.accountId)
                ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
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
            item.copy(subtotal = round2(item.subtotal))
        }
        val finalPurchase = purchase.copy(
            invoiceNumber = nextNumber,
            totalAmount = round2(purchase.totalAmount),
            discountAmount = round2(purchase.discountAmount),
            taxAmount = round2(purchase.taxAmount),
            shippingCost = round2(purchase.shippingCost),
            paidAmount = roundedPaid,
            remainingAmount = roundedRemaining,
            finalAmount = roundedFinal,
            userId = currentUser?.id ?: "",
            userName = currentUser?.fullName ?: "مسؤول المشتريات"
        )
        db.purchaseDao().insertPurchase(finalPurchase)
        db.purchaseDao().insertPurchaseItems(normalizedItems)

        // Increase inventory and record stock movements
        for (item in normalizedItems) {
            val existingProd = db.productDao().getProductById(item.productId)
            val oldStock = existingProd?.currentStock ?: 0.0
            val oldCost = existingProd?.buyPrice ?: 0.0
            db.productDao().adjustStock(item.productId, item.quantity)
            val updatedProd = db.productDao().getProductById(item.productId)
            if (updatedProd != null) {
                val newAvgCost = if (oldStock > 0.0 && (oldStock + item.quantity) > 0.0) {
                    val numerator = BigDecimal(oldStock.toString()).multiply(BigDecimal(oldCost.toString()))
                        .add(BigDecimal(item.quantity.toString()).multiply(BigDecimal(item.unitBuyPrice.toString())))
                    val denominator = BigDecimal(oldStock.toString()).add(BigDecimal(item.quantity.toString()))
                    numerator.divide(denominator, 2, RoundingMode.HALF_UP).toDouble()
                } else {
                    round2(item.unitBuyPrice)
                }
                db.productDao().updateProduct(updatedProd.copy(buyPrice = newAvgCost))
            }
            val remStock = (updatedProd?.currentStock ?: 0.0)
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

        // Deduct payment from Account
        if (finalPurchase.paidAmount > 0 && !finalPurchase.accountId.isNullOrBlank()) {
            db.accountDao().adjustAccountBalance(finalPurchase.accountId, -finalPurchase.paidAmount)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = finalPurchase.accountId,
                    type = TransactionType.PURCHASE_PAYMENT.name,
                    amount = finalPurchase.paidAmount,
                    referenceId = finalPurchase.id,
                    referenceNumber = "PO-$nextNumber",
                    category = "مشتريات",
                    notes = "سداد فاتورة شراء رقم $nextNumber للمورد ${finalPurchase.supplierName}",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // If remaining balance, post into Supplier Ledger (we owe them)
        if (finalPurchase.remainingAmount > 0 && !finalPurchase.supplierId.isNullOrBlank()) {
            repo.postSupplierEntry(
                supplierId = finalPurchase.supplierId,
                type = SupplierLedgerType.PURCHASE.name,
                debit = finalPurchase.remainingAmount,
                credit = 0.0,
                refId = finalPurchase.id,
                refNumber = "PO-$nextNumber",
                userId = currentUser?.id ?: "",
                notes = "فاتورة شراء آجل #$nextNumber"
            )
        }

        // Audit Log
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إنشاء فاتورة شراء",
                details = "فاتورة شراء رقم #$nextNumber بقيمة ${finalPurchase.finalAmount} ج.م من ${finalPurchase.supplierName}"
            )
        )

        return@withTransaction finalPurchase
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
        restoreConsumedMaterials: Boolean = false
    ) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.SALES_RETURN, "إجراء مرتجع مبيعات")
        val sale = db.saleDao().getSaleById(saleId) ?: throw IllegalArgumentException("الفاتورة غير موجودة")
        if (sale.status == SaleStatus.RETURNED.name) {
            throw IllegalStateException("الفاتورة تم إرجاعها بالكامل مسبقاً، ولا يمكن عمل مرتجع لها مرة أخرى")
        }
        if (sale.status == SaleStatus.VOIDED.name) {
            throw IllegalStateException("الفاتورة ملغاة ولا يمكن عمل مرتجع لها")
        }

        val saleItems = db.saleDao().getItemsForSaleSync(saleId)
        val priorReturnedItems = db.returnDao().getReturnedItemsForInvoice(saleId)
        val sumItemsSubtotalBd = saleItems.fold(BigDecimal.ZERO) { acc, sItem ->
            acc.add(BigDecimal(round2(sItem.subtotal).toString()))
        }
        val saleFinalBd = BigDecimal(round2(sale.finalAmount).toString())
        val saleTaxBd = BigDecimal(round2(sale.taxAmount).toString())

        // First aggregate requested quantities per saleItem.id to prevent duplicate lines exceeding returnable qty
        val requestedQtyBySaleItemId = linkedMapOf<String, Double>()
        for (item in itemsToReturn) {
            val saleItem = saleItems.find { it.id == item.saleItemId || (item.saleItemId.isBlank() && it.productId == item.productId) }
                ?: throw IllegalArgumentException("الصنف ${item.productName} غير موجود بهذه الفاتورة")
            if (item.quantity <= 0.0001) {
                throw IllegalStateException("الكمية المرتجعة يجب أن تكون أكبر من الصفر للصنف ${saleItem.productName}")
            }
            requestedQtyBySaleItemId[saleItem.id] = (requestedQtyBySaleItemId[saleItem.id] ?: 0.0) + item.quantity
        }
        val alreadyReturnedQtyBySaleItemId = mutableMapOf<String, Double>()
        for (sItem in saleItems) {
            alreadyReturnedQtyBySaleItemId[sItem.id] = priorReturnedItems
                .filter { it.saleItemId == sItem.id || (it.saleItemId.isBlank() && it.productId == sItem.productId) }
                .sumOf { it.quantity }
        }
        for ((sItemId, totalRequestedQty) in requestedQtyBySaleItemId) {
            val saleItem = saleItems.first { it.id == sItemId }
            val alreadyReturned = db.returnDao().getTotalReturnedQtyForSaleItem(saleItem.id)
            val returnableQty = round2(saleItem.quantity - alreadyReturned)
            if (totalRequestedQty <= 0.0001) {
                throw IllegalStateException("الكمية المرتجعة يجب أن تكون أكبر من الصفر للصنف ${saleItem.productName}")
            }
            if (totalRequestedQty > returnableQty + 0.0001) {
                throw IllegalStateException("الكمية المرتجعة (${round2(totalRequestedQty)}) تتجاوز المتاح للإرجاع ($returnableQty) للصنف ${saleItem.productName}")
            }
        }

        // Determine if this return completes returning ALL remaining items of the invoice
        val willCompleteFullReturn = saleItems.all { sItem ->
            val priorQty = alreadyReturnedQtyBySaleItemId[sItem.id] ?: 0.0
            val nowQty = requestedQtyBySaleItemId[sItem.id] ?: 0.0
            (priorQty + nowQty) >= sItem.quantity - 0.0001
        }

        // Process each return item and calculate exact proportional refund with BigDecimal HALF_UP
        val deviceIdx = repo.currentDeviceIndex()
        val nextReturnNo = repo.allocateNextFreeReturnNumber(deviceIdx)
        val processedItems = mutableListOf<ReturnItemEntity>()

        for (item in itemsToReturn) {
            val saleItem = saleItems.find { it.id == item.saleItemId || (item.saleItemId.isBlank() && it.productId == item.productId) }
                ?: throw IllegalArgumentException("الصنف ${item.productName} غير موجود بهذه الفاتورة")

            val itemSubBd = BigDecimal(round2(saleItem.subtotal).toString())
            val reqQtyBd = BigDecimal(item.quantity.toString())
            val origQtyBd = BigDecimal(saleItem.quantity.toString())

            val refundBd = if (saleItem.quantity > 0.0) {
                val portion = itemSubBd.multiply(reqQtyBd)
                    .divide(origQtyBd, 10, RoundingMode.HALF_UP)
                if (sumItemsSubtotalBd.compareTo(BigDecimal.ZERO) > 0) {
                    portion.multiply(saleFinalBd).divide(sumItemsSubtotalBd, 2, RoundingMode.HALF_UP)
                } else {
                    portion.setScale(2, RoundingMode.HALF_UP)
                }
            } else {
                BigDecimal.ZERO
            }
            val taxPortionBd = if (saleFinalBd.compareTo(BigDecimal.ZERO) > 0) {
                refundBd.multiply(saleTaxBd).divide(saleFinalBd, 2, RoundingMode.HALF_UP)
            } else {
                BigDecimal.ZERO
            }
            val refund = round2(refundBd.toDouble())
            val taxPortion = round2(taxPortionBd.toDouble())
            val netUnitPrice = if (item.quantity > 0.0) {
                refundBd.subtract(taxPortionBd).divide(reqQtyBd, 2, RoundingMode.HALF_UP).toDouble()
            } else 0.0

            processedItems.add(
                item.copy(
                    saleItemId = saleItem.id,
                    itemType = saleItem.itemType,
                    unitCost = round2(saleItem.buyCost),
                    unitPrice = saleItem.unitPrice,
                    subtotal = refund,
                    netUnitPrice = round2(netUnitPrice),
                    taxPortion = taxPortion
                )
            )
        }

        // Reconcile residual rounding pennies so:
        // 1) Cumulative returned amount NEVER exceeds sale.finalAmount.
        // 2) Returning all remaining items (single or multi-step) reconciles total refund and tax to exact 0.00 diff.
        if (processedItems.isNotEmpty()) {
            val maxRemainingRefundable = round2((sale.finalAmount - sale.returnedAmount).coerceAtLeast(0.0))
            val priorReturnedTax = sumMoney(priorReturnedItems.map { it.taxPortion })
            val maxRemainingTax = round2((sale.taxAmount - priorReturnedTax).coerceAtLeast(0.0))

            val rawTotalRefund = sumMoney(processedItems.map { it.subtotal })
            val rawTotalTax = sumMoney(processedItems.map { it.taxPortion })

            val targetTotalRefund = when {
                willCompleteFullReturn -> maxRemainingRefundable
                rawTotalRefund > maxRemainingRefundable -> maxRemainingRefundable
                else -> rawTotalRefund
            }
            val targetTotalTax = when {
                willCompleteFullReturn -> maxRemainingTax
                rawTotalTax > maxRemainingTax -> maxRemainingTax
                else -> rawTotalTax
            }

            val refundDrift = round2(targetTotalRefund - rawTotalRefund)
            val taxDrift = round2(targetTotalTax - rawTotalTax)
            if (refundDrift != 0.0 || taxDrift != 0.0) {
                val lastIdx = processedItems.lastIndex
                val last = processedItems[lastIdx]
                val adjustedRefund = round2((last.subtotal + refundDrift).coerceAtLeast(0.0))
                val adjustedTax = round2((last.taxPortion + taxDrift).coerceIn(0.0, adjustedRefund))
                val adjustedNetUnitPrice = if (last.quantity > 0.0) {
                    BigDecimal(adjustedRefund.toString())
                        .subtract(BigDecimal(adjustedTax.toString()))
                        .divide(BigDecimal(last.quantity.toString()), 2, RoundingMode.HALF_UP)
                        .toDouble()
                } else 0.0
                processedItems[lastIdx] = last.copy(
                    subtotal = adjustedRefund,
                    taxPortion = adjustedTax,
                    netUnitPrice = round2(adjustedNetUnitPrice)
                )
            }
        }

        val totalRefund = sumMoney(processedItems.map { it.subtotal })

        val defaultAcc = db.accountDao().getAllAccounts().first().firstOrNull { it.isDefault }
            ?: db.accountDao().getAllAccounts().first().firstOrNull()
        val effectiveAccountId = refundAccountId ?: sale.accountId ?: defaultAcc?.id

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
                    priorDebtDeducted = remainingRefund
                }
                else -> { // CASH or AUTO
                    cashToCustomer = remainingRefund
                }
            }
        }

        val totalDebtDeducted = round2(thisDebtDeducted + priorDebtDeducted)

        // Post ledger entries
        if (thisDebtDeducted > 0 && customer != null) {
            repo.postCustomerEntry(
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

        if (priorDebtDeducted > 0 && customer != null) {
            repo.postCustomerEntry(
                customerId = customer.id,
                type = CustomerLedgerType.RETURN_DEBT_OFFSET.name,
                debit = 0.0,
                credit = priorDebtDeducted,
                refId = sale.id,
                refNumber = "RET-$nextReturnNo",
                userId = currentUser?.id ?: "",
                notes = "خصم من مديونية سابقة لمرتجع فاتورة #${sale.invoiceNumber}"
            )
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

        if (cashToCustomer > 0 && effectiveAccountId != null) {
            db.accountDao().adjustAccountBalance(effectiveAccountId, -cashToCustomer)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = effectiveAccountId,
                    type = TransactionType.SALE_RETURN_REFUND.name,
                    amount = cashToCustomer,
                    referenceId = sale.id,
                    referenceNumber = "RET-$nextReturnNo",
                    category = "مرتجعات مبيعات",
                    notes = "رد نقدي لمرتجع فاتورة #${sale.invoiceNumber} للعميل ${sale.customerName} - $reason",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        val refundMethodArabic = when {
            cashToCustomer > 0 && totalDebtDeducted > 0 -> "خصم من المديونية (${totalDebtDeducted} ج.م) + رد نقدي (${cashToCustomer} ج.م)"
            totalDebtDeducted > 0 -> "خصم من مديونية الفاتورة"
            creditAdded > 0 -> "إضافة رصيد دائن للعميل"
            else -> "رد نقدي للعميل من الخزينة"
        }

        val returnEntity = ReturnEntity(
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
            reason = reason,
            userId = currentUser?.id ?: "",
            userName = currentUser?.fullName ?: "النظام"
        )
        val insertedReturnRow = db.returnDao().insertReturnIgnore(returnEntity)
        if (insertedReturnRow == -1L) {
            throw IllegalStateException("تعذر حفظ المرتجع بسبب تضارب رقم المرتجع، يرجى المحاولة مرة أخرى")
        }

        val itemsWithReturnId = processedItems.map { it.copy(returnId = returnEntity.id) }
        db.returnDao().insertReturnItems(itemsWithReturnId)

        // Restore stock to inventory: PRODUCT items only
        for (item in itemsWithReturnId) {
            if (item.itemType == ItemType.PRODUCT.name) {
                db.productDao().adjustStock(item.productId, item.quantity)
                val updated = db.productDao().getProductById(item.productId)
                db.stockMovementDao().insertMovement(
                    StockMovementEntity(
                        productId = item.productId,
                        productName = item.productName,
                        type = StockMovementType.SALE_RETURN.name,
                        quantityChange = item.quantity,
                        remainingStockAfter = updated?.currentStock ?: 0.0,
                        referenceId = returnEntity.id,
                        referenceNumber = "RET-$nextReturnNo",
                        notes = "مرتجع مبيعات فاتورة #${sale.invoiceNumber} - السبب: $reason",
                        userId = currentUser?.id ?: ""
                    )
                )
            }
        }

        // Optional restore consumed materials
        if (restoreConsumedMaterials) {
            for (item in itemsWithReturnId) {
                if (item.itemType == ItemType.SERVICE.name || item.itemType == "CUSTOM_JOB") {
                    val originalSaleItem = saleItems.find { it.id == item.saleItemId }
                    if (originalSaleItem != null && originalSaleItem.quantity > 0) {
                        val ratio = item.quantity / originalSaleItem.quantity
                        val materials = db.saleItemMaterialDao().getMaterialsForSale(saleId)
                            .filter { it.saleItemId == originalSaleItem.id }
                        for (mat in materials) {
                            val restoreQty = round2(mat.quantityConsumed * ratio)
                            if (restoreQty > 0) {
                                db.productDao().adjustStock(mat.materialId, restoreQty)
                                val updatedMat = db.productDao().getProductById(mat.materialId)
                                db.stockMovementDao().insertMovement(
                                    StockMovementEntity(
                                        productId = mat.materialId,
                                        productName = mat.materialName,
                                        type = StockMovementType.SALE_RETURN.name,
                                        quantityChange = restoreQty,
                                        remainingStockAfter = updatedMat?.currentStock ?: 0.0,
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
        val updatedDebtOffset = round2(sale.debtOffsetAmount + totalDebtDeducted)
        val updatedCreditIssued = round2(sale.creditIssued + creditAdded)

        // Check if fully returned across all items
        val allReturnedItems = db.returnDao().getReturnedItemsForInvoice(saleId)
        val isFullyReturned = saleItems.all { sItem ->
            val totalRet = allReturnedItems.filter { it.saleItemId == sItem.id || (it.saleItemId.isBlank() && it.productId == sItem.productId) }.sumOf { it.quantity }
            totalRet >= sItem.quantity - 0.0001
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
                details = "مرتجع فاتورة #${sale.invoiceNumber} بقيمة $totalRefund ج.م - طريقة الرد: $refundMethodArabic - الحالة: ${if (isFullyReturned) "مرتجع كلي" else "مرتجع جزئي"}"
            )
        )
    }
}
