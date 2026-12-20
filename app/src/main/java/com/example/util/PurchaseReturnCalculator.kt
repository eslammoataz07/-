package com.example.util

import com.example.data.model.PurchaseEntity
import com.example.data.model.PurchaseItemEntity
import com.example.data.model.ReturnItemEntity
import java.math.BigDecimal
import java.math.RoundingMode

data class PurchaseReturnLineInput(
    val purchaseItemId: String,
    val requestedQuantity: Double
)

data class PurchaseReturnLineCalculation(
    val purchaseItemId: String,
    val quantity: Double,
    val refundAmount: Double,
    val taxPortion: Double,
    val netUnitPrice: Double
)

data class PurchaseReturnCalculationResult(
    val lines: List<PurchaseReturnLineCalculation>,
    val totalRefund: Double,
    val totalTaxPortion: Double,
    val maxRemainingRefundable: Double,
    val shippingAmount: Double,
    val shippingRefundedInThisReturn: Double,
    val willCompleteFullReturn: Boolean,
    val shippingPolicy: ReturnShippingPolicy
)

data class PurchaseReturnSettlement(
    val totalRefund: Double,
    val debtOffset: Double,
    val cashRefunded: Double,
    val creditIssued: Double
)

/**
 * Pure, deterministic calculator shared between StoreSalesReturnsDelegate (authoritative persistence),
 * voidPurchase, voidPurchaseReturn, and CreatePurchaseReturnDialog (live UI preview).
 */
object PurchaseReturnCalculator {

    const val MODE_AUTO = "AUTO"
    const val MODE_DEBT_OFFSET = "DEBT_OFFSET"
    const val MODE_CASH = "CASH"
    const val MODE_SUPPLIER_CREDIT = "SUPPLIER_CREDIT"

    val VALID_REFUND_MODES = setOf(MODE_AUTO, MODE_DEBT_OFFSET, MODE_CASH, MODE_SUPPLIER_CREDIT)
    val DEFAULT_SHIPPING_POLICY: ReturnShippingPolicy = ReturnShippingPolicy.FULL_RETURN_ONLY

    private const val QTY_EPSILON = 0.0001
    private const val CAP_TOLERANCE = 0.01

    /**
     * Exact extraction of weighted average cost reversal used identically by voidPurchase
     * and createPurchaseReturn.
     */
    fun reverseAverageCost(
        currentStock: Double,
        currentCost: Double,
        qtyToRemove: Double,
        unitBuyCost: Double
    ): Double {
        val remainingStock = currentStock - qtyToRemove
        return if (remainingStock > 0.0) {
            val curValue = BigDecimal(currentStock.toString()).multiply(BigDecimal(currentCost.toString()))
            val itemValue = BigDecimal(qtyToRemove.toString()).multiply(BigDecimal(unitBuyCost.toString()))
            val denom = BigDecimal(remainingStock.toString())
            val computed = curValue.subtract(itemValue).divide(denom, 2, RoundingMode.HALF_UP).toDouble()
            maxOf(0.0, computed)
        } else {
            round2(currentCost)
        }
    }

    /**
     * Exact weighted average cost addition used by createPurchase and voidPurchaseReturn.
     */
    fun applyWeightedAverageCost(
        currentStock: Double,
        currentCost: Double,
        qtyToAdd: Double,
        unitBuyCost: Double
    ): Double {
        return if (currentStock > 0.0 && (currentStock + qtyToAdd) > 0.0) {
            val numerator = BigDecimal(currentStock.toString()).multiply(BigDecimal(currentCost.toString()))
                .add(BigDecimal(qtyToAdd.toString()).multiply(BigDecimal(unitBuyCost.toString())))
            val denominator = BigDecimal(currentStock.toString()).add(BigDecimal(qtyToAdd.toString()))
            numerator.divide(denominator, 2, RoundingMode.HALF_UP).toDouble()
        } else {
            round2(unitBuyCost)
        }
    }

    fun resolveShippingAmount(purchase: PurchaseEntity): Double {
        val maxNonTax = round2((purchase.finalAmount - purchase.taxAmount).coerceAtLeast(0.0))
        return round2(purchase.shippingCost.coerceAtLeast(0.0)).coerceAtMost(maxNonTax)
    }

    fun calculate(
        purchase: PurchaseEntity,
        purchaseItems: List<PurchaseItemEntity>,
        priorReturnedItems: List<ReturnItemEntity>,
        priorReturnedTotal: Double,
        requestedLines: List<PurchaseReturnLineInput>,
        shippingPolicy: ReturnShippingPolicy = DEFAULT_SHIPPING_POLICY
    ): PurchaseReturnCalculationResult {
        val shippingAmount = resolveShippingAmount(purchase)
        val cleanPriorTotal = round2(priorReturnedTotal.coerceAtLeast(0.0))
        val maxRemainingRefundable = round2((purchase.finalAmount - cleanPriorTotal).coerceAtLeast(0.0))

        if (requestedLines.isEmpty()) {
            return PurchaseReturnCalculationResult(
                lines = emptyList(),
                totalRefund = 0.0,
                totalTaxPortion = 0.0,
                maxRemainingRefundable = maxRemainingRefundable,
                shippingAmount = shippingAmount,
                shippingRefundedInThisReturn = 0.0,
                willCompleteFullReturn = false,
                shippingPolicy = shippingPolicy
            )
        }

        if (purchase.finalAmount > 0.0 && maxRemainingRefundable <= 0.0) {
            throw IllegalStateException(
                "لا يوجد مبلغ متبقٍ قابل للاسترجاع لهذه الفاتورة (تم استنفاد الحد الأقصى للاسترجاع ${round2(purchase.finalAmount)})"
            )
        }

        val purchaseItemById = purchaseItems.associateBy { it.id }
        val requestedQtyById = linkedMapOf<String, Double>()
        for (req in requestedLines) {
            requestedQtyById[req.purchaseItemId] =
                (requestedQtyById[req.purchaseItemId] ?: 0.0) + req.requestedQuantity
        }

        val alreadyReturnedQtyById = mutableMapOf<String, Double>()
        for (pItem in purchaseItems) {
            alreadyReturnedQtyById[pItem.id] = priorReturnedItems
                .filter { it.saleItemId == pItem.id }
                .sumOf { it.quantity }
        }

        val willCompleteFullReturn = purchaseItems.all { pItem ->
            val priorQty = alreadyReturnedQtyById[pItem.id] ?: 0.0
            val nowQty = requestedQtyById[pItem.id] ?: 0.0
            (priorQty + nowQty) >= pItem.quantity - QTY_EPSILON
        }

        val priorReturnedTax = sumMoney(priorReturnedItems.map { it.taxPortion })
        val maxRemainingTax = round2((purchase.taxAmount - priorReturnedTax).coerceAtLeast(0.0))

        val sumItemsSubtotalBd = purchaseItems.fold(BigDecimal.ZERO) { acc, pItem ->
            acc.add(BigDecimal(round2(pItem.subtotal).toString()))
        }
        val purchaseFinalBd = BigDecimal(round2(purchase.finalAmount).toString())
        val purchaseTaxBd = BigDecimal(round2(purchase.taxAmount).toString())
        val goodsPoolDouble = if (shippingPolicy == ReturnShippingPolicy.FULL_RETURN_ONLY) {
            round2((purchase.finalAmount - shippingAmount).coerceAtLeast(0.0))
        } else {
            round2(purchase.finalAmount)
        }
        val refundPoolBd = BigDecimal(goodsPoolDouble.toString())

        val exactRefunds = mutableListOf<BigDecimal>()
        val exactTaxes = mutableListOf<BigDecimal>()
        val roundedRefunds = mutableListOf<Double>()
        val roundedTaxes = mutableListOf<Double>()

        for (req in requestedLines) {
            val purchaseItem = purchaseItemById[req.purchaseItemId]
                ?: throw IllegalArgumentException("الصنف غير موجود بفاتورة الشراء (${req.purchaseItemId})")

            val itemSubBd = BigDecimal(round2(purchaseItem.subtotal).toString())
            val reqQtyBd = BigDecimal(req.requestedQuantity.toString())
            val origQtyBd = BigDecimal(purchaseItem.quantity.toString())

            val exactLineRefundBd = if (purchaseItem.quantity > 0.0) {
                val portion = itemSubBd.multiply(reqQtyBd)
                    .divide(origQtyBd, 12, RoundingMode.HALF_UP)
                if (sumItemsSubtotalBd.compareTo(BigDecimal.ZERO) > 0) {
                    portion.multiply(refundPoolBd).divide(sumItemsSubtotalBd, 12, RoundingMode.HALF_UP)
                } else {
                    portion
                }
            } else {
                BigDecimal.ZERO
            }

            val exactLineTaxBd = if (refundPoolBd.compareTo(BigDecimal.ZERO) > 0 && purchaseTaxBd.compareTo(BigDecimal.ZERO) > 0) {
                exactLineRefundBd.multiply(purchaseTaxBd).divide(refundPoolBd, 12, RoundingMode.HALF_UP)
            } else {
                BigDecimal.ZERO
            }

            exactRefunds.add(exactLineRefundBd)
            exactTaxes.add(exactLineTaxBd)
            roundedRefunds.add(round2(exactLineRefundBd.setScale(2, RoundingMode.HALF_UP).toDouble()))
            roundedTaxes.add(round2(exactLineTaxBd.setScale(2, RoundingMode.HALF_UP).toDouble()))
        }

        val exactTargetRefund = round2(
            exactRefunds.fold(BigDecimal.ZERO) { acc, v -> acc.add(v) }
                .setScale(2, RoundingMode.HALF_UP)
                .toDouble()
        )
        val exactTargetTax = round2(
            exactTaxes.fold(BigDecimal.ZERO) { acc, v -> acc.add(v) }
                .setScale(2, RoundingMode.HALF_UP)
                .toDouble()
        )

        if (!willCompleteFullReturn && exactTargetRefund > maxRemainingRefundable + CAP_TOLERANCE) {
            throw IllegalStateException(
                "إجمالي مبلغ المرتجع ($exactTargetRefund) يتجاوز الحد الأقصى المتبقي للاسترجاع ($maxRemainingRefundable)"
            )
        }

        val partialGoodsCap = if (shippingPolicy == ReturnShippingPolicy.FULL_RETURN_ONLY && shippingAmount > 0.0) {
            round2((goodsPoolDouble - cleanPriorTotal).coerceAtLeast(0.0))
        } else {
            maxRemainingRefundable
        }

        val targetTotalRefund = when {
            willCompleteFullReturn -> maxRemainingRefundable
            exactTargetRefund > partialGoodsCap -> partialGoodsCap
            else -> exactTargetRefund
        }.coerceAtMost(maxRemainingRefundable)

        val targetTotalTax = when {
            willCompleteFullReturn -> maxRemainingTax
            exactTargetTax > maxRemainingTax -> maxRemainingTax
            else -> exactTargetTax
        }.coerceIn(0.0, targetTotalRefund)

        // Assign residual refund pennies to the last line (spilling backwards only if needed)
        var refundDrift = round2(targetTotalRefund - sumMoney(roundedRefunds))
        if (refundDrift != 0.0) {
            for (idx in roundedRefunds.lastIndex downTo 0) {
                if (refundDrift == 0.0) break
                val candidate = round2(roundedRefunds[idx] + refundDrift)
                if (candidate >= 0.0) {
                    roundedRefunds[idx] = candidate
                    refundDrift = 0.0
                } else {
                    refundDrift = round2(refundDrift + roundedRefunds[idx])
                    roundedRefunds[idx] = 0.0
                }
            }
        }

        for (idx in roundedTaxes.indices) {
            if (roundedTaxes[idx] > roundedRefunds[idx]) {
                roundedTaxes[idx] = roundedRefunds[idx]
            }
        }
        var taxDrift = round2(targetTotalTax - sumMoney(roundedTaxes))
        if (taxDrift != 0.0) {
            for (idx in roundedTaxes.lastIndex downTo 0) {
                if (taxDrift == 0.0) break
                val cur = roundedTaxes[idx]
                val maxForLine = roundedRefunds[idx]
                val candidate = round2(cur + taxDrift)
                when {
                    candidate in 0.0..maxForLine -> {
                        roundedTaxes[idx] = candidate
                        taxDrift = 0.0
                    }
                    candidate > maxForLine -> {
                        val added = round2(maxForLine - cur)
                        roundedTaxes[idx] = maxForLine
                        taxDrift = round2(taxDrift - added)
                    }
                    else -> {
                        taxDrift = round2(taxDrift + cur)
                        roundedTaxes[idx] = 0.0
                    }
                }
            }
        }

        val finalLines = requestedLines.mapIndexed { idx, req ->
            val refund = round2(roundedRefunds[idx])
            val tax = round2(roundedTaxes[idx])
            val netUnit = if (req.requestedQuantity > 0.0) {
                BigDecimal(refund.toString())
                    .subtract(BigDecimal(tax.toString()))
                    .divide(BigDecimal(req.requestedQuantity.toString()), 2, RoundingMode.HALF_UP)
                    .toDouble()
            } else {
                0.0
            }
            PurchaseReturnLineCalculation(
                purchaseItemId = req.purchaseItemId,
                quantity = req.requestedQuantity,
                refundAmount = refund,
                taxPortion = tax,
                netUnitPrice = round2(netUnit)
            )
        }

        val finalTotalRefund = sumMoney(finalLines.map { it.refundAmount })
        val finalTotalTax = sumMoney(finalLines.map { it.taxPortion })

        if (finalTotalRefund > maxRemainingRefundable + 0.0001) {
            throw IllegalStateException(
                "إجمالي مبلغ المرتجع ($finalTotalRefund) يتجاوز الحد الأقصى المتبقي للاسترجاع ($maxRemainingRefundable)"
            )
        }

        val shippingRefundedInThisReturn = when {
            shippingAmount <= 0.0 -> 0.0
            shippingPolicy == ReturnShippingPolicy.FULL_RETURN_ONLY -> {
                if (willCompleteFullReturn) shippingAmount else 0.0
            }
            else -> {
                if (purchaseFinalBd.compareTo(BigDecimal.ZERO) > 0) {
                    round2(
                        BigDecimal(finalTotalRefund.toString())
                            .multiply(BigDecimal(shippingAmount.toString()))
                            .divide(purchaseFinalBd, 2, RoundingMode.HALF_UP)
                            .toDouble()
                    )
                } else 0.0
            }
        }

        return PurchaseReturnCalculationResult(
            lines = finalLines,
            totalRefund = finalTotalRefund,
            totalTaxPortion = finalTotalTax,
            maxRemainingRefundable = maxRemainingRefundable,
            shippingAmount = shippingAmount,
            shippingRefundedInThisReturn = shippingRefundedInThisReturn,
            willCompleteFullReturn = willCompleteFullReturn,
            shippingPolicy = shippingPolicy
        )
    }

    /**
     * Exact penny settlement breakdown guaranteeing:
     * totalRefund == debtOffset + cashRefunded + creditIssued.
     */
    fun computeSettlement(
        totalRefund: Double,
        purchaseRemainingUnpaid: Double,
        purchasePaidTotal: Double,
        refundMode: String,
        hasRegisteredSupplier: Boolean
    ): PurchaseReturnSettlement {
        val r = round2(totalRefund.coerceAtLeast(0.0))
        val unpaid = round2(purchaseRemainingUnpaid.coerceAtLeast(0.0))
        val paid = round2(purchasePaidTotal.coerceAtLeast(0.0))

        if (r <= 0.0) {
            return PurchaseReturnSettlement(0.0, 0.0, 0.0, 0.0)
        }

        return when (refundMode) {
            MODE_SUPPLIER_CREDIT -> {
                if (!hasRegisteredSupplier) {
                    throw IllegalStateException("لا يمكن تسجيل رصيد دائن بدون مورد مسجل مرتبط بفاتورة الشراء")
                }
                PurchaseReturnSettlement(
                    totalRefund = r,
                    debtOffset = 0.0,
                    cashRefunded = 0.0,
                    creditIssued = r
                )
            }
            MODE_DEBT_OFFSET -> {
                if (!hasRegisteredSupplier) {
                    throw IllegalStateException("لا يمكن خصم مديونية بدون مورد مسجل مرتبط بفاتورة الشراء")
                }
                val debtOffset = round2(minOf(r, unpaid))
                val creditIssued = round2(r - debtOffset)
                PurchaseReturnSettlement(
                    totalRefund = r,
                    debtOffset = debtOffset,
                    cashRefunded = 0.0,
                    creditIssued = creditIssued
                )
            }
            MODE_CASH -> {
                val debtOffset = round2(minOf(r, unpaid))
                val remainder = round2(r - debtOffset)
                val cashRefunded = round2(minOf(remainder, paid))
                val excess = round2(remainder - cashRefunded)
                val (finalCash, finalCredit) = if (excess > 0.0 && !hasRegisteredSupplier) {
                    round2(cashRefunded + excess) to 0.0
                } else {
                    cashRefunded to excess
                }
                PurchaseReturnSettlement(
                    totalRefund = r,
                    debtOffset = debtOffset,
                    cashRefunded = finalCash,
                    creditIssued = finalCredit
                )
            }
            else -> { // MODE_AUTO
                val debtOffset = round2(minOf(r, unpaid))
                val remainder = round2(r - debtOffset)
                val cashRefunded = round2(minOf(remainder, paid))
                val excess = round2(remainder - cashRefunded)
                val (finalCash, finalCredit) = if (excess > 0.0 && !hasRegisteredSupplier) {
                    round2(cashRefunded + excess) to 0.0
                } else {
                    cashRefunded to excess
                }
                PurchaseReturnSettlement(
                    totalRefund = r,
                    debtOffset = debtOffset,
                    cashRefunded = finalCash,
                    creditIssued = finalCredit
                )
            }
        }
    }
}
