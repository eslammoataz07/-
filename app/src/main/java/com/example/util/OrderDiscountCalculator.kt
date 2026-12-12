package com.example.util

import com.example.data.model.OrderItemEntity

enum class OrderDiscountMode {
    AMOUNT,
    PERCENT
}

data class OrderItemDiscountResult(
    val isValid: Boolean,
    val discountAmount: Double,
    val discountPercent: Double?,
    val subtotal: Double,
    val errorMessage: String? = null
)

data class OrderTotalsSummary(
    val itemsGrossTotal: Double,
    val itemsDiscountTotal: Double,
    val itemsNetTotal: Double,
    val orderDiscountAmount: Double,
    val orderDiscountPercent: Double?,
    val totalDiscount: Double,
    val shippingCost: Double,
    val finalAmount: Double,
    val isValid: Boolean,
    val errorMessage: String? = null
)

data class OrderItemQtyUpdateResult(
    val updatedItem: OrderItemEntity,
    val newItemsNetTotal: Double,
    val clippedOrderDiscount: Double?,
    val itemDiscountClipped: Boolean
)

/**
 * Pure calculator and validator for Online Order item-level and order-level discounts.
 * Mirrors POS rounding rules (HALF_UP to 2 decimals via FinancialUtils) and supports
 * Arabic/Persian digits, fixed amount and percentage modes, and shipping exclusion from % base.
 */
object OrderDiscountCalculator {

    fun normalizeNumberInput(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            sb.append(
                when (ch) {
                    '٠', '۰' -> '0'
                    '١', '۱' -> '1'
                    '٢', '۲' -> '2'
                    '٣', '۳' -> '3'
                    '٤', '۴' -> '4'
                    '٥', '۵' -> '5'
                    '٦', '۶' -> '6'
                    '٧', '۷' -> '7'
                    '٨', '۸' -> '8'
                    '٩', '۹' -> '9'
                    '٫', '،', ',' -> '.'
                    else -> ch
                }
            )
        }
        return sb.toString().trim()
    }

    fun parseNumberOrNull(raw: String): Double? {
        val normalized = normalizeNumberInput(raw)
        if (normalized.isEmpty()) return null
        return normalized.toDoubleOrNull()
    }

    fun evaluateItemDiscount(
        unitPrice: Double,
        quantity: Double,
        rawDiscountInput: String,
        mode: OrderDiscountMode
    ): OrderItemDiscountResult {
        val lineGross = calcLineGross(unitPrice.coerceAtLeast(0.0), quantity.coerceAtLeast(0.0))
        val normalized = normalizeNumberInput(rawDiscountInput)
        if (normalized.isEmpty()) {
            return OrderItemDiscountResult(
                isValid = true,
                discountAmount = 0.0,
                discountPercent = null,
                subtotal = lineGross
            )
        }
        val parsed = normalized.toDoubleOrNull()
            ?: return OrderItemDiscountResult(
                isValid = false,
                discountAmount = 0.0,
                discountPercent = null,
                subtotal = lineGross,
                errorMessage = "أدخل قيمة خصم صالحة للبند"
            )
        if (parsed < 0.0) {
            return OrderItemDiscountResult(
                isValid = false,
                discountAmount = 0.0,
                discountPercent = null,
                subtotal = lineGross,
                errorMessage = "خصم البند لا يمكن أن يكون سالباً"
            )
        }
        return when (mode) {
            OrderDiscountMode.PERCENT -> {
                if (parsed > 100.0) {
                    OrderItemDiscountResult(
                        isValid = false,
                        discountAmount = 0.0,
                        discountPercent = null,
                        subtotal = lineGross,
                        errorMessage = "نسبة خصم البند يجب أن تكون بين 0% و 100%"
                    )
                } else {
                    val discAmt = calcPercentAmount(lineGross, parsed).coerceAtMost(lineGross)
                    OrderItemDiscountResult(
                        isValid = true,
                        discountAmount = discAmt,
                        discountPercent = if (parsed > 0.0) round2(parsed) else null,
                        subtotal = calcLineSubtotal(unitPrice, quantity, discAmt)
                    )
                }
            }
            OrderDiscountMode.AMOUNT -> {
                val roundedDisc = round2(parsed)
                if (roundedDisc > lineGross + 0.0001) {
                    OrderItemDiscountResult(
                        isValid = false,
                        discountAmount = roundedDisc,
                        discountPercent = null,
                        subtotal = calcLineSubtotal(unitPrice, quantity, lineGross),
                        errorMessage = "خصم البند (${formatCurrencyAmount(roundedDisc)}) لا يمكن أن يتجاوز إجمالي البند (${formatCurrencyAmount(lineGross)})"
                    )
                } else {
                    val clampedDisc = roundedDisc.coerceAtMost(lineGross)
                    OrderItemDiscountResult(
                        isValid = true,
                        discountAmount = clampedDisc,
                        discountPercent = null,
                        subtotal = calcLineSubtotal(unitPrice, quantity, clampedDisc)
                    )
                }
            }
        }
    }

    fun calculateOrderTotals(
        items: List<OrderItemEntity>,
        rawOrderDiscountInput: String,
        orderDiscountMode: OrderDiscountMode,
        rawShippingInput: String
    ): OrderTotalsSummary {
        val itemsGrossTotal = sumMoney(items.map { calcLineGross(it.unitPrice, it.quantity) })
        val itemsDiscountTotal = sumMoney(items.map { round2(it.discount.coerceAtLeast(0.0)) })
        val itemsNetTotal = sumMoney(items.map { round2(it.subtotal) })

        var firstError: String? = null

        for (item in items) {
            val lineGross = calcLineGross(item.unitPrice, item.quantity)
            val roundedItemDisc = round2(item.discount)
            if (roundedItemDisc < 0.0) {
                firstError = "خصم الصنف (${item.productName}) لا يمكن أن يكون سالباً"
                break
            }
            if (roundedItemDisc > lineGross + 0.01) {
                firstError = "خصم الصنف (${item.productName}) يتجاوز إجمالي البند"
                break
            }
        }

        val normalizedShipping = normalizeNumberInput(rawShippingInput)
        val shippingCost = if (normalizedShipping.isEmpty()) {
            0.0
        } else {
            val parsedShipping = normalizedShipping.toDoubleOrNull()
            when {
                parsedShipping == null -> {
                    if (firstError == null) firstError = "أدخل تكلفة شحن صالحة"
                    0.0
                }
                parsedShipping < 0.0 -> {
                    if (firstError == null) firstError = "تكلفة الشحن لا يمكن أن تكون سالبة"
                    0.0
                }
                else -> round2(parsedShipping)
            }
        }

        val normalizedDiscount = normalizeNumberInput(rawOrderDiscountInput)
        var orderDiscountAmount = 0.0
        var orderDiscountPercent: Double? = null

        if (normalizedDiscount.isNotEmpty()) {
            val parsedDiscount = normalizedDiscount.toDoubleOrNull()
            when {
                parsedDiscount == null -> {
                    if (firstError == null) firstError = "أدخل قيمة خصم صالحة على الطلب"
                }
                parsedDiscount < 0.0 -> {
                    if (firstError == null) firstError = "خصم الطلب لا يمكن أن يكون سالباً"
                }
                orderDiscountMode == OrderDiscountMode.PERCENT -> {
                    if (parsedDiscount > 100.0) {
                        if (firstError == null) firstError = "نسبة خصم الطلب يجب أن تكون بين 0% و 100%"
                    } else {
                        orderDiscountAmount = calcPercentAmount(itemsNetTotal, parsedDiscount).coerceAtMost(itemsNetTotal)
                        orderDiscountPercent = if (parsedDiscount > 0.0) round2(parsedDiscount) else null
                    }
                }
                orderDiscountMode == OrderDiscountMode.AMOUNT -> {
                    val roundedDisc = round2(parsedDiscount)
                    if (roundedDisc > itemsNetTotal + 0.0001) {
                        if (firstError == null) {
                            firstError = "خصم الطلب (${formatCurrencyAmount(roundedDisc)}) لا يمكن أن يتجاوز صافي مجموع البنود (${formatCurrencyAmount(itemsNetTotal)})"
                        }
                        orderDiscountAmount = roundedDisc
                    } else {
                        orderDiscountAmount = roundedDisc.coerceAtMost(itemsNetTotal)
                    }
                }
            }
        }

        val netAfterOrderDiscount = round2(itemsNetTotal - orderDiscountAmount)
        if (netAfterOrderDiscount < -0.005 && firstError == null) {
            firstError = "الإجمالي بعد الخصم لا يمكن أن يكون سالباً"
        }

        val totalDiscount = round2(itemsDiscountTotal + orderDiscountAmount.coerceIn(0.0, itemsNetTotal))
        val finalAmount = round2((itemsNetTotal - orderDiscountAmount.coerceIn(0.0, itemsNetTotal) + shippingCost).coerceAtLeast(0.0))

        return OrderTotalsSummary(
            itemsGrossTotal = itemsGrossTotal,
            itemsDiscountTotal = itemsDiscountTotal,
            itemsNetTotal = itemsNetTotal,
            orderDiscountAmount = orderDiscountAmount.coerceIn(0.0, itemsNetTotal),
            orderDiscountPercent = orderDiscountPercent,
            totalDiscount = totalDiscount,
            shippingCost = shippingCost,
            finalAmount = finalAmount,
            isValid = firstError == null,
            errorMessage = firstError
        )
    }

    fun recalculateItemOnQuantityChange(
        item: OrderItemEntity,
        newQuantity: Double,
        itemDiscountMode: OrderDiscountMode = OrderDiscountMode.AMOUNT,
        itemDiscountPercent: Double? = null,
        otherItemsNetTotal: Double,
        currentFixedOrderDiscount: Double,
        orderDiscountMode: OrderDiscountMode
    ): OrderItemQtyUpdateResult {
        val newGross = calcLineGross(item.unitPrice, newQuantity)
        val itemDiscountClipped: Boolean
        val newItemDiscount = if (itemDiscountMode == OrderDiscountMode.PERCENT && itemDiscountPercent != null) {
            itemDiscountClipped = false
            calcPercentAmount(newGross, itemDiscountPercent.coerceIn(0.0, 100.0)).coerceIn(0.0, newGross)
        } else {
            val prevDisc = round2(item.discount.coerceAtLeast(0.0))
            itemDiscountClipped = prevDisc > newGross + 0.005
            prevDisc.coerceAtMost(newGross)
        }
        val newSubtotal = calcLineSubtotal(item.unitPrice, newQuantity, newItemDiscount)
        val updatedItem = item.copy(
            quantity = newQuantity,
            discount = newItemDiscount,
            subtotal = newSubtotal
        )
        val newItemsNetTotal = round2(otherItemsNetTotal + newSubtotal)
        val clippedOrderDiscount = if (
            orderDiscountMode == OrderDiscountMode.AMOUNT &&
            currentFixedOrderDiscount > newItemsNetTotal + 0.005
        ) {
            newItemsNetTotal
        } else {
            null
        }
        return OrderItemQtyUpdateResult(
            updatedItem = updatedItem,
            newItemsNetTotal = newItemsNetTotal,
            clippedOrderDiscount = clippedOrderDiscount,
            itemDiscountClipped = itemDiscountClipped
        )
    }
}
