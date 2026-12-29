package com.example.util.invoice

import com.example.data.model.ProductEntity
import com.example.data.model.PurchaseEntity
import com.example.data.model.PurchaseItemEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.StoreSettingsEntity
import com.example.util.round2

enum class InvoiceType {
    SALE,
    PURCHASE
}

enum class PaperSpec(
    val id: String,
    val labelAr: String,
    val width: Int,
    val pageHeight: Int,
    val isThermal: Boolean
) {
    A4("A4", "A4", 595, 842, false),
    A5("A5", "A5", 420, 595, false),
    A6("A6", "A6", 298, 420, false),
    LABEL_100x150("LABEL_100x150", "ملصق 10×15 سم", 283, 425, false),
    THERMAL_80("THERMAL_80", "حراري 80 مم", 576, 0, true),
    THERMAL_58("THERMAL_58", "حراري 58 مم", 384, 0, true);

    val code: String get() = id
    val arabicLabel: String get() = labelAr
    val widthPt: Int get() = width
    val heightPt: Int get() = pageHeight

    companion object {
        val invoiceEntries: List<PaperSpec>
            get() = listOf(A4, A5, A6, THERMAL_80, THERMAL_58)

        val waybillEntries: List<PaperSpec>
            get() = listOf(A6, LABEL_100x150, A5, A4, THERMAL_80, THERMAL_58)

        fun fromCode(code: String?): PaperSpec {
            if (code.isNullOrBlank()) return A4
            return entries.firstOrNull { it.id.equals(code.trim(), ignoreCase = true) } ?: A4
        }

        fun fromWaybillCode(code: String?): PaperSpec {
            if (code.isNullOrBlank()) return A6
            return entries.firstOrNull { it.id.equals(code.trim(), ignoreCase = true) } ?: A6
        }
    }
}

data class InvoiceLineItem(
    val name: String,
    val quantity: Double,
    val unitPrice: Double,
    val subtotal: Double,
    val code: String = ""
)

data class InvoicePaymentLine(
    val method: String,
    val accountName: String = "",
    val amount: Double
)

data class InvoiceReturnSummary(
    val returnNumber: Long,
    val amount: Double,
    val reason: String
)

data class InvoiceDocument(
    val type: InvoiceType,
    val invoiceNumber: Long,
    val formattedNumber: String = com.example.util.InvoiceNumbering.format(invoiceNumber),
    val dateMillis: Long = System.currentTimeMillis(),
    val partyName: String,
    val partyPhone: String = "",
    val userName: String = "",
    val items: List<InvoiceLineItem>,
    val subtotal: Double,
    val discount: Double = 0.0,
    val taxPercent: Double = 0.0,
    val taxAmount: Double = 0.0,
    val shippingCost: Double = 0.0,
    val finalAmount: Double,
    val paidAmount: Double,
    val remainingAmount: Double,
    val paymentMethod: String = "نقدي",
    val paymentLines: List<InvoicePaymentLine> = emptyList(),
    val notes: String = "",
    val isReprint: Boolean = false,
    val returns: List<InvoiceReturnSummary> = emptyList()
) {
    val partyRoleLabelAr: String
        get() = if (type == InvoiceType.PURCHASE) "المورد" else "العميل"

    companion object {
        fun fromSale(
            sale: SaleEntity,
            items: List<SaleItemEntity>,
            settings: StoreSettingsEntity? = null,
            customerPhone: String = "",
            productsById: Map<String, ProductEntity> = emptyMap(),
            isReprint: Boolean = false,
            paymentLines: List<InvoicePaymentLine> = emptyList(),
            returns: List<InvoiceReturnSummary> = emptyList()
        ): InvoiceDocument {
            val codes = productsById.mapValues { (_, p) ->
                p.sku.ifBlank { p.barcode }
            }
            return fromSaleWithCodes(
                sale = sale,
                items = items,
                customerPhone = customerPhone,
                settings = settings,
                productCodesById = codes,
                isReprint = isReprint,
                paymentLines = paymentLines,
                returns = returns
            )
        }

        fun fromSaleWithCodes(
            sale: SaleEntity,
            items: List<SaleItemEntity>,
            customerPhone: String = "",
            settings: StoreSettingsEntity? = null,
            productCodesById: Map<String, String> = emptyMap(),
            isReprint: Boolean = false,
            paymentLines: List<InvoicePaymentLine> = emptyList(),
            returns: List<InvoiceReturnSummary> = emptyList()
        ): InvoiceDocument {
            val prefix = (settings?.invoicePrefix ?: "INV-").trim()
            val formattedNum = com.example.util.InvoiceNumbering.format(sale.invoiceNumber)
            val formattedNo = if (prefix.isNotEmpty()) "$prefix$formattedNum" else formattedNum
            val netBeforeTax = round2((sale.totalAmount - sale.discountAmount).coerceAtLeast(0.0))
            val computedTaxPct = when {
                sale.taxAmount > 0.0 && netBeforeTax > 0.0 -> round2((sale.taxAmount / netBeforeTax) * 100.0)
                sale.taxAmount > 0.0 -> com.example.util.SaleTotalsCalculator.resolveTaxPercent(settings)
                settings?.showTax == true -> com.example.util.SaleTotalsCalculator.resolveTaxPercent(settings)
                else -> 0.0
            }
            val derivedShipping = round2((sale.finalAmount - netBeforeTax - sale.taxAmount).coerceAtLeast(0.0))
            return InvoiceDocument(
                type = InvoiceType.SALE,
                invoiceNumber = sale.invoiceNumber,
                formattedNumber = formattedNo,
                dateMillis = sale.createdAt,
                partyName = sale.customerName.ifBlank { "عميل نقدي" },
                partyPhone = customerPhone.trim(),
                userName = sale.userName.ifBlank { "الكاشير" },
                items = items.map { item ->
                    val code = item.sku.ifBlank { productCodesById[item.productId].orEmpty() }
                    InvoiceLineItem(
                        name = item.productName,
                        quantity = item.quantity,
                        unitPrice = item.unitPrice,
                        subtotal = item.subtotal,
                        code = code
                    )
                },
                subtotal = sale.totalAmount,
                discount = sale.discountAmount,
                taxPercent = computedTaxPct,
                taxAmount = sale.taxAmount,
                shippingCost = derivedShipping,
                finalAmount = sale.finalAmount,
                paidAmount = sale.paidAmount,
                remainingAmount = sale.remainingAmount,
                paymentMethod = sale.paymentMethod.ifBlank { "نقدي" },
                paymentLines = paymentLines,
                notes = sale.notes,
                isReprint = isReprint,
                returns = returns
            )
        }

        fun fromPurchase(
            purchase: PurchaseEntity,
            items: List<PurchaseItemEntity>,
            settings: StoreSettingsEntity? = null,
            supplierPhone: String = "",
            userName: String = "",
            productsById: Map<String, ProductEntity> = emptyMap(),
            isReprint: Boolean = false
        ): InvoiceDocument {
            val codes = productsById.mapValues { (_, p) ->
                p.sku.ifBlank { p.barcode }
            }
            val doc = fromPurchaseWithCodes(
                purchase = purchase,
                items = items,
                supplierPhone = supplierPhone,
                settings = settings,
                productCodesById = codes,
                isReprint = isReprint
            )
            return if (userName.isNotBlank()) doc.copy(userName = userName.trim()) else doc
        }

        fun fromPurchaseWithCodes(
            purchase: PurchaseEntity,
            items: List<PurchaseItemEntity>,
            supplierPhone: String = "",
            settings: StoreSettingsEntity? = null,
            productCodesById: Map<String, String> = emptyMap(),
            isReprint: Boolean = false
        ): InvoiceDocument {
            val formattedNo = "PUR-${com.example.util.InvoiceNumbering.format(purchase.invoiceNumber)}"
            val netBeforeTax = (purchase.totalAmount - purchase.discountAmount).coerceAtLeast(0.0)
            val computedTaxPct = when {
                purchase.taxAmount > 0.0 && netBeforeTax > 0.0 -> round2((purchase.taxAmount / netBeforeTax) * 100.0)
                purchase.taxAmount > 0.0 -> com.example.util.SaleTotalsCalculator.resolveTaxPercent(settings)
                else -> 0.0
            }
            return InvoiceDocument(
                type = InvoiceType.PURCHASE,
                invoiceNumber = purchase.invoiceNumber,
                formattedNumber = formattedNo,
                dateMillis = purchase.createdAt,
                partyName = purchase.supplierName.ifBlank { "مورد عام" },
                partyPhone = supplierPhone.trim(),
                userName = purchase.userName.ifBlank { "مسؤول المشتريات" },
                items = items.map { item ->
                    val code = productCodesById[item.productId].orEmpty()
                    InvoiceLineItem(
                        name = item.productName,
                        quantity = item.quantity,
                        unitPrice = item.unitBuyPrice,
                        subtotal = item.subtotal,
                        code = code
                    )
                },
                subtotal = purchase.totalAmount,
                discount = purchase.discountAmount,
                taxPercent = computedTaxPct,
                taxAmount = purchase.taxAmount,
                shippingCost = purchase.shippingCost,
                finalAmount = purchase.finalAmount,
                paidAmount = purchase.paidAmount,
                remainingAmount = purchase.remainingAmount,
                paymentMethod = purchase.paymentMethod.ifBlank { "نقدي" },
                notes = purchase.notes,
                isReprint = isReprint
            )
        }

        fun sampleForPreview(settings: StoreSettingsEntity): InvoiceDocument {
            val prefix = settings.invoicePrefix.trim()
            val formattedNo = if (prefix.isNotEmpty()) "${prefix}1024" else "1024"
            val sampleItems = listOf(
                InvoiceLineItem("صنف تجريبي 1 - عبوة ممتازة", 2.0, 75.0, 150.0, "SKU-101"),
                InvoiceLineItem("صنف تجريبي 2 - حجم عائلي", 1.0, 120.0, 120.0, "SKU-202"),
                InvoiceLineItem("خدمة تجهيز وتغليف", 1.0, 30.0, 30.0, "SRV-01")
            )
            val discount = 20.0
            val totals = com.example.util.SaleTotalsCalculator.calculate(
                lines = sampleItems.map { com.example.util.SaleLineInput(it.unitPrice, it.quantity) },
                invoiceDiscount = discount,
                posTaxEnabled = false,
                settings = settings
            )
            return InvoiceDocument(
                type = InvoiceType.SALE,
                invoiceNumber = 1024L,
                formattedNumber = formattedNo,
                dateMillis = System.currentTimeMillis(),
                partyName = "أحمد محمد علي",
                partyPhone = "01012345678",
                userName = "مدير المتجر",
                items = sampleItems,
                subtotal = totals.grossAmount,
                discount = totals.totalDiscount,
                taxPercent = if (totals.taxEnabled) totals.taxPercent else 0.0,
                taxAmount = totals.taxAmount,
                finalAmount = totals.finalAmount,
                paidAmount = totals.paidAmount,
                remainingAmount = totals.remainingAmount,
                paymentMethod = "نقدي",
                notes = "معاينة تجريبية لشكل الفاتورة",
                isReprint = true
            )
        }
    }
}
