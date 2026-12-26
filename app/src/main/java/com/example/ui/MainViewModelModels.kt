package com.example.ui

import com.example.data.model.CustomJobMaterialInput
import com.example.data.model.ItemType
import com.example.data.model.ProductEntity
import java.util.UUID

enum class ResumeMode {
    REPLACE,
    HOLD_CURRENT_FIRST
}

data class HeldPriceChange(
    val productName: String,
    val heldPrice: Double,
    val currentPrice: Double
)

data class ResumeResult(
    val restoredCount: Int,
    val droppedItemNames: List<String>,
    val priceChanges: List<HeldPriceChange>,
    val customerMissing: Boolean,
    val heldLabel: String = ""
)

data class CartItem(
    val id: String = UUID.randomUUID().toString(),
    val product: ProductEntity,
    val quantity: Double = 1.0,
    val unitPrice: Double = product.sellPrice,
    val discount: Double = 0.0,
    val itemType: String = product.itemType, // PRODUCT, SERVICE, CUSTOM_JOB
    val customJobTitle: String = "",
    val customJobDescription: String = "",
    val customMaterials: List<CustomJobMaterialInput> = emptyList(),
    val notes: String = "",
    val priceTier: String = com.example.data.model.PriceTier.RETAIL.name,
    val priceTierHint: String? = null
) {
    val subtotal: Double get() = com.example.util.calcLineSubtotal(unitPrice, quantity, discount)
    val displayName: String get() = if (itemType == "CUSTOM_JOB" && customJobTitle.isNotBlank()) customJobTitle else product.name
    val totalCost: Double get() {
        return when (itemType) {
            ItemType.PRODUCT.name -> com.example.util.calcLineGross(product.buyPrice, quantity)
            "CUSTOM_JOB" -> com.example.util.sumMoney(customMaterials.map { it.totalCost })
            ItemType.SERVICE.name -> {
                if (customMaterials.isNotEmpty()) com.example.util.sumMoney(customMaterials.map { it.totalCost })
                else com.example.util.calcLineGross(product.buyPrice, quantity)
            }
            else -> 0.0
        }
    }
    val hasKnownCost: Boolean get() {
        return when (itemType) {
            ItemType.PRODUCT.name -> product.buyPrice > 0.0
            ItemType.SERVICE.name -> customMaterials.isNotEmpty() && com.example.util.sumMoney(customMaterials.map { it.totalCost }) > 0.0
            "CUSTOM_JOB" -> customMaterials.isNotEmpty() && com.example.util.sumMoney(customMaterials.map { it.totalCost }) > 0.0
            else -> false
        }
    }
    val profit: Double get() = com.example.util.round2(subtotal - totalCost)
}

data class PurchaseCartItem(
    val product: ProductEntity,
    val quantity: Double = 1.0,
    val unitBuyPrice: Double = product.buyPrice
) {
    val subtotal: Double get() = com.example.util.calcLineGross(unitBuyPrice, quantity)

    companion object {
        /**
         * Derives unit buy price from a desired line total and quantity using the shortest
         * decimal scale (2..10) where calcLineGross(unitPrice, qty) matches round2(lineTotal)
         * with zero piastre drift, guaranteeing createPurchase validation passes.
         */
        fun deriveUnitBuyPriceFromTotal(lineTotal: Double, quantity: Double): Double? {
            if (lineTotal.isNaN() || lineTotal.isInfinite() || lineTotal < 0.0) return null
            if (quantity.isNaN() || quantity.isInfinite() || quantity <= 0.0) return null
            val targetTotal = com.example.util.round2(lineTotal)
            val roundedQty = com.example.util.UnitPolicy.roundQty(quantity)
            val totalBd = java.math.BigDecimal(targetTotal.toString())
            val qtyBd = java.math.BigDecimal(roundedQty.toString())
            if (qtyBd.compareTo(java.math.BigDecimal.ZERO) <= 0) return null
            for (scale in intArrayOf(2, 4, 6, 8, 10)) {
                val candidate = totalBd.divide(qtyBd, scale, java.math.RoundingMode.HALF_UP).toDouble()
                val normalized = if (candidate == 0.0) 0.0 else candidate
                if (com.example.util.calcLineGross(normalized, roundedQty) == targetTotal) {
                    return normalized
                }
            }
            val fallback = totalBd.divide(qtyBd, 6, java.math.RoundingMode.HALF_UP).toDouble()
            return if (fallback == 0.0) 0.0 else fallback
        }

        fun formatUnitPrice(value: Double): String {
            if (value.isNaN() || value.isInfinite()) return "0.00"
            val normalized = if (value == 0.0) 0.0 else value
            val stripped = java.math.BigDecimal(normalized.toString()).stripTrailingZeros()
            return if (stripped.scale() <= 2) {
                String.format(java.util.Locale.US, "%.2f", normalized)
            } else {
                stripped.toPlainString()
            }
        }
    }
}

data class CapitalSnapshot(
    val cash: Double,
    val inventoryCost: Double,
    val receivables: Double,
    val supplierAdvances: Double,
    val payables: Double,
    val customerCredits: Double,
    val capital: Double = com.example.util.round2(cash + inventoryCost + receivables + supplierAdvances - payables - customerCredits),
    val inventoryRetail: Double = 0.0,
    val expectedInventoryProfit: Double = com.example.util.round2(inventoryRetail - inventoryCost),
    val expectedMarginPercent: Double = if (inventoryRetail > 0.0) com.example.util.round2((expectedInventoryProfit / inventoryRetail) * 100.0) else 0.0,
    val itemsCount: Int = 0,
    val totalUnits: Double = 0.0,
    val missingCostCount: Int = 0,
    val negativeStockCount: Int = 0
) {
    companion object {
        fun fromAggregates(
            cash: Double,
            inventoryTotals: com.example.data.local.dao.InventoryTotals,
            receivables: Double,
            supplierAdvances: Double,
            payables: Double,
            customerCredits: Double
        ): CapitalSnapshot {
            val cashRounded = com.example.util.round2(cash)
            val invCostRounded = com.example.util.round2(inventoryTotals.costTotal)
            val recRounded = com.example.util.round2(receivables)
            val suppAdvRounded = com.example.util.round2(supplierAdvances)
            val payRounded = com.example.util.round2(payables)
            val custCredRounded = com.example.util.round2(customerCredits)
            val capitalVal = com.example.util.round2(
                cashRounded + invCostRounded + recRounded + suppAdvRounded - payRounded - custCredRounded
            )
            val invRetailRounded = com.example.util.round2(inventoryTotals.retailTotal)
            val prodCostRounded = com.example.util.round2(inventoryTotals.productCostTotal)
            val expProfit = com.example.util.round2(invRetailRounded - prodCostRounded)
            val expMargin = if (invRetailRounded > 0.0) {
                com.example.util.round2((expProfit / invRetailRounded) * 100.0)
            } else {
                0.0
            }
            return CapitalSnapshot(
                cash = cashRounded,
                inventoryCost = invCostRounded,
                receivables = recRounded,
                supplierAdvances = suppAdvRounded,
                payables = payRounded,
                customerCredits = custCredRounded,
                capital = capitalVal,
                inventoryRetail = invRetailRounded,
                expectedInventoryProfit = expProfit,
                expectedMarginPercent = expMargin,
                itemsCount = inventoryTotals.itemsCount,
                totalUnits = com.example.util.round2(inventoryTotals.totalUnits),
                missingCostCount = inventoryTotals.missingCostCount,
                negativeStockCount = inventoryTotals.negativeStockCount
            )
        }
    }
}
