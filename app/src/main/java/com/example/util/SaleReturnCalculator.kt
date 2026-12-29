package com.example.util

import com.example.data.model.OrderEntity
import com.example.data.model.ReturnItemEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Policy controlling how order shipping cost is treated on sale returns.
 *
 * - [FULL_RETURN_ONLY]: (Default) Shipping is NOT refunded on partial returns; it is refunded
 *   only when the return completes returning all items on the invoice.
 * - [PROPORTIONAL]: Legacy behavior that allocates the full invoice finalAmount (including shipping)
 *   proportionally across returned item lines.
 */
enum class ReturnShippingPolicy {
    FULL_RETURN_ONLY,
    PROPORTIONAL
}

data class ReturnLineInput(
    val saleItemId: String,
    val requestedQuantity: Double
)

data class ReturnLineCalculation(
    val saleItemId: String,
    val quantity: Double,
    val refundAmount: Double,
    val taxPortion: Double,
    val netUnitPrice: Double
)

data class SaleReturnCalculationResult(
    val lines: List<ReturnLineCalculation>,
    val totalRefund: Double,
    val totalTaxPortion: Double,
    val maxRemainingRefundable: Double,
    val shippingAmount: Double,
    val shippingRefundedInThisReturn: Double,
    val willCompleteFullReturn: Boolean,
    val shippingPolicy: ReturnShippingPolicy
)

/**
 * Pure, deterministic calculator shared between StoreSalesReturnsDelegate (authoritative persistence)
 * and CreateSaleReturnDialog (UI preview before confirmation).
 *
 * Guarantees:
 * 1) BigDecimal HALF_UP precision on every line.
 * 2) Residual rounding pennies are assigned to the last line so sum(line.refundAmount) == totalRefund
 *    and sum(line.taxPortion) == totalTaxPortion.
 * 3) On full return completion (single or multi-step), cumulative returnedAmount == sale.finalAmount
 *    and cumulative taxPortion == sale.taxAmount to the exact penny.
 * 4) Total refund strictly respects maxRemainingRefundable = sale.finalAmount - sale.returnedAmount.
 * 5) Order shipping follows [ReturnShippingPolicy] (default [ReturnShippingPolicy.FULL_RETURN_ONLY]).
 */
object SaleReturnReasons {
    const val DEFECTIVE = "عيب في المنتج"
    const val INVOICE_ERROR = "غلط في الفاتورة"
    const val CUSTOMER_CHANGED_MIND = "العميل غيّر رأيه"
    const val WRONG_PRODUCT = "منتج غلط"
    const val OTHER = "أخرى"

    val PRESET_OPTIONS: List<String> = listOf(
        DEFECTIVE,
        INVOICE_ERROR,
        CUSTOMER_CHANGED_MIND,
        WRONG_PRODUCT,
        OTHER
    )

    fun resolve(selectedOption: String?, customText: String): String? {
        val option = selectedOption?.trim().orEmpty()
        if (option.isBlank()) return null
        return if (option == OTHER) {
            customText.trim().takeIf { it.isNotBlank() }
        } else {
            option
        }
    }
}

object SaleReturnCalculator {

    val DEFAULT_SHIPPING_POLICY: ReturnShippingPolicy = ReturnShippingPolicy.FULL_RETURN_ONLY

    private const val QTY_EPSILON = 0.0001
    private const val CAP_TOLERANCE = 0.01

    /**
     * Resolves the shipping component embedded in [sale.finalAmount].
     * Uses [linkedOrder.shippingCost] when available; otherwise derives implied shipping
     * as `max(0, finalAmount - sum(saleItems.subtotal) - taxAmount)`.
     */
    fun resolveShippingAmount(
        sale: SaleEntity,
        saleItems: List<SaleItemEntity>,
        linkedOrder: OrderEntity? = null
    ): Double {
        val maxNonTax = round2((sale.finalAmount - sale.taxAmount).coerceAtLeast(0.0))
        if (linkedOrder != null) {
            return round2(linkedOrder.shippingCost.coerceAtLeast(0.0)).coerceAtMost(maxNonTax)
        }
        val itemsSubtotalSum = sumMoney(saleItems.map { it.subtotal })
        val implied = round2((sale.finalAmount - itemsSubtotalSum - sale.taxAmount).coerceAtLeast(0.0))
        return implied.coerceAtMost(maxNonTax)
    }

    fun calculate(
        sale: SaleEntity,
        saleItems: List<SaleItemEntity>,
        priorReturnedItems: List<ReturnItemEntity>,
        requestedLines: List<ReturnLineInput>,
        linkedOrder: OrderEntity? = null,
        shippingPolicy: ReturnShippingPolicy = DEFAULT_SHIPPING_POLICY
    ): SaleReturnCalculationResult {
        val shippingAmount = resolveShippingAmount(sale, saleItems, linkedOrder)
        val maxRemainingRefundable = round2((sale.finalAmount - sale.returnedAmount).coerceAtLeast(0.0))

        if (requestedLines.isEmpty()) {
            return SaleReturnCalculationResult(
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

        if (sale.finalAmount > 0.0 && maxRemainingRefundable <= 0.0) {
            throw IllegalStateException(
                "لا يوجد مبلغ متبقٍ قابل للاسترجاع لهذه الفاتورة (تم استنفاد الحد الأقصى للاسترجاع ${round2(sale.finalAmount)})"
            )
        }

        val saleItemById = saleItems.associateBy { it.id }
        val requestedQtyBySaleItemId = linkedMapOf<String, Double>()
        for (req in requestedLines) {
            requestedQtyBySaleItemId[req.saleItemId] =
                (requestedQtyBySaleItemId[req.saleItemId] ?: 0.0) + req.requestedQuantity
        }

        val alreadyReturnedQtyBySaleItemId = mutableMapOf<String, Double>()
        for (sItem in saleItems) {
            alreadyReturnedQtyBySaleItemId[sItem.id] = priorReturnedItems
                .filter { it.saleItemId == sItem.id || (it.saleItemId.isBlank() && it.productId == sItem.productId) }
                .sumOf { it.quantity }
        }

        val willCompleteFullReturn = saleItems.all { sItem ->
            val priorQty = alreadyReturnedQtyBySaleItemId[sItem.id] ?: 0.0
            val nowQty = requestedQtyBySaleItemId[sItem.id] ?: 0.0
            (priorQty + nowQty) >= sItem.quantity - QTY_EPSILON
        }

        val priorReturnedTax = sumMoney(priorReturnedItems.map { it.taxPortion })
        val maxRemainingTax = round2((sale.taxAmount - priorReturnedTax).coerceAtLeast(0.0))

        val sumItemsSubtotalBd = saleItems.fold(BigDecimal.ZERO) { acc, sItem ->
            acc.add(BigDecimal(round2(sItem.subtotal).toString()))
        }
        val saleFinalBd = BigDecimal(round2(sale.finalAmount).toString())
        val saleTaxBd = BigDecimal(round2(sale.taxAmount).toString())
        val goodsPoolDouble = if (shippingPolicy == ReturnShippingPolicy.FULL_RETURN_ONLY) {
            round2((sale.finalAmount - shippingAmount).coerceAtLeast(0.0))
        } else {
            round2(sale.finalAmount)
        }
        val refundPoolBd = BigDecimal(goodsPoolDouble.toString())

        val exactRefunds = mutableListOf<BigDecimal>()
        val exactTaxes = mutableListOf<BigDecimal>()
        val roundedRefunds = mutableListOf<Double>()
        val roundedTaxes = mutableListOf<Double>()

        for (req in requestedLines) {
            val saleItem = saleItemById[req.saleItemId]
                ?: throw IllegalArgumentException("الصنف غير موجود بهذه الفاتورة (${req.saleItemId})")

            val itemSubBd = BigDecimal(round2(saleItem.subtotal).toString())
            val reqQtyBd = BigDecimal(req.requestedQuantity.toString())
            val origQtyBd = BigDecimal(saleItem.quantity.toString())

            val exactLineRefundBd = if (saleItem.quantity > 0.0) {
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

            val exactLineTaxBd = if (refundPoolBd.compareTo(BigDecimal.ZERO) > 0 && saleTaxBd.compareTo(BigDecimal.ZERO) > 0) {
                exactLineRefundBd.multiply(saleTaxBd).divide(refundPoolBd, 12, RoundingMode.HALF_UP)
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

        // Cap enforcement: reject any calculation that exceeds maxRemainingRefundable beyond a 1-piastre rounding drift
        if (!willCompleteFullReturn && exactTargetRefund > maxRemainingRefundable + CAP_TOLERANCE) {
            throw IllegalStateException(
                "إجمالي مبلغ المرتجع ($exactTargetRefund) يتجاوز الحد الأقصى المتبقي للاسترجاع ($maxRemainingRefundable)"
            )
        }

        val partialGoodsCap = if (shippingPolicy == ReturnShippingPolicy.FULL_RETURN_ONLY && shippingAmount > 0.0) {
            round2((goodsPoolDouble - sale.returnedAmount).coerceAtLeast(0.0))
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

        // Distribute refund residual pennies (preferring last line, spilling backwards only if negative drift exceeds last line)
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

        // Distribute tax residual pennies (preferring last line, respecting 0 <= tax <= lineRefund)
        // First clamp each line tax to its adjusted line refund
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
            ReturnLineCalculation(
                saleItemId = req.saleItemId,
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
                if (saleFinalBd.compareTo(BigDecimal.ZERO) > 0) {
                    round2(
                        BigDecimal(finalTotalRefund.toString())
                            .multiply(BigDecimal(shippingAmount.toString()))
                            .divide(saleFinalBd, 2, RoundingMode.HALF_UP)
                            .toDouble()
                    )
                } else 0.0
            }
        }

        return SaleReturnCalculationResult(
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
}
