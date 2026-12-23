package com.example.data.model

import com.example.util.round2

enum class CustomerType(val labelAr: String) {
    RETAIL("عميل"),
    MERCHANT("تاجر");

    companion object {
        fun fromString(raw: String?): CustomerType = when (raw?.trim()?.uppercase()) {
            MERCHANT.name -> MERCHANT
            else -> RETAIL
        }

        fun normalize(raw: String?): String = fromString(raw).name

        fun defaultPriceTierFor(customerType: String?): PriceTier =
            if (fromString(customerType) == MERCHANT) PriceTier.WHOLESALE else PriceTier.RETAIL
    }
}

enum class PriceTier(val labelAr: String) {
    RETAIL("تجزئة"),
    WHOLESALE("جملة"),
    SPECIAL("خاص");

    companion object {
        fun fromString(raw: String?): PriceTier = when (raw?.trim()?.uppercase()) {
            WHOLESALE.name -> WHOLESALE
            SPECIAL.name -> SPECIAL
            else -> RETAIL
        }

        fun normalize(raw: String?): String = fromString(raw).name
    }
}

data class ResolvedTierPrice(
    val requestedTier: PriceTier,
    val appliedTier: PriceTier,
    val unitPrice: Double,
    val fellBackToRetail: Boolean,
    val hint: String? = null
)

object CustomerPricing {
    const val MAX_DEFAULT_DISCOUNT_PERCENT = 100.0

    fun validateDefaultDiscountPercent(percent: Double): Double {
        if (!percent.isFinite() || percent < 0.0 || percent > MAX_DEFAULT_DISCOUNT_PERCENT) {
            throw IllegalArgumentException("نسبة الخصم الافتراضية يجب أن تكون بين 0% و 100%")
        }
        return round2(percent)
    }

    /**
     * Resolves a product's unit price for the requested [PriceTier].
     * If WHOLESALE or SPECIAL is requested and the product price is <= 0, falls back cleanly
     * to [ProductEntity.sellPrice] with a non-blocking Arabic hint.
     */
    fun resolvePrice(product: ProductEntity, requestedTier: PriceTier): ResolvedTierPrice {
        return when (requestedTier) {
            PriceTier.WHOLESALE -> {
                if (product.wholesalePrice > 0.0) {
                    ResolvedTierPrice(
                        requestedTier = requestedTier,
                        appliedTier = PriceTier.WHOLESALE,
                        unitPrice = round2(product.wholesalePrice),
                        fellBackToRetail = false
                    )
                } else {
                    ResolvedTierPrice(
                        requestedTier = requestedTier,
                        appliedTier = PriceTier.RETAIL,
                        unitPrice = round2(product.sellPrice),
                        fellBackToRetail = true,
                        hint = "لا يوجد سعر جملة لهذا الصنف"
                    )
                }
            }
            PriceTier.SPECIAL -> {
                if (product.specialPrice > 0.0) {
                    ResolvedTierPrice(
                        requestedTier = requestedTier,
                        appliedTier = PriceTier.SPECIAL,
                        unitPrice = round2(product.specialPrice),
                        fellBackToRetail = false
                    )
                } else {
                    ResolvedTierPrice(
                        requestedTier = requestedTier,
                        appliedTier = PriceTier.RETAIL,
                        unitPrice = round2(product.sellPrice),
                        fellBackToRetail = true,
                        hint = "لا يوجد سعر خاص لهذا الصنف"
                    )
                }
            }
            PriceTier.RETAIL -> ResolvedTierPrice(
                requestedTier = requestedTier,
                appliedTier = PriceTier.RETAIL,
                unitPrice = round2(product.sellPrice),
                fellBackToRetail = false
            )
        }
    }

    fun resolvePrice(product: ProductEntity, tierRaw: String?): ResolvedTierPrice =
        resolvePrice(product, PriceTier.fromString(tierRaw))

    fun effectiveTierForCustomer(customer: CustomerEntity?): PriceTier {
        if (customer == null) return PriceTier.RETAIL
        val raw = customer.defaultPriceTier.trim()
        return if (raw.isEmpty()) {
            CustomerType.defaultPriceTierFor(customer.customerType)
        } else {
            PriceTier.fromString(raw)
        }
    }

    fun isMerchant(customer: CustomerEntity?): Boolean =
        CustomerType.fromString(customer?.customerType) == CustomerType.MERCHANT
}
