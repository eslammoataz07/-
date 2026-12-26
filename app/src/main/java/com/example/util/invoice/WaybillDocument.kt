package com.example.util.invoice

import com.example.data.model.OrderEntity
import com.example.data.model.OrderItemEntity
import com.example.data.model.ShipmentEntity
import com.example.data.model.StoreSettingsEntity
import com.example.util.ShareHelper
import com.example.util.formatCurrencyAmount
import com.example.util.round2
import org.json.JSONArray
import org.json.JSONObject

data class ShippingCompanyConfig(
    val name: String,
    val trackingUrlTemplate: String = ""
)

data class WaybillItem(
    val name: String,
    val quantity: Double
)

val EGYPT_GOVERNORATES: List<String> = listOf(
    "القاهرة",
    "الجيزة",
    "الإسكندرية",
    "القليوبية",
    "الشرقية",
    "الدقهلية",
    "البحيرة",
    "المنوفية",
    "الغربية",
    "كفر الشيخ",
    "دمياط",
    "بورسعيد",
    "الإسماعيلية",
    "السويس",
    "شمال سيناء",
    "جنوب سيناء",
    "الفيوم",
    "بني سويف",
    "المنيا",
    "أسيوط",
    "سوهاج",
    "قنا",
    "الأقصر",
    "أسوان",
    "البحر الأحمر",
    "الوادي الجديد",
    "مطروح"
)

fun defaultCodAmount(order: OrderEntity): Double {
    if (order.paymentStatus.equals("PAID", ignoreCase = true)) {
        return 0.0
    }
    val paidDeposit = if (!order.depositTxId.isNullOrBlank() && order.depositAmount > 0.0) {
        round2(order.depositAmount.coerceAtLeast(0.0))
    } else {
        0.0
    }
    return round2((order.finalAmount - paidDeposit).coerceAtLeast(0.0))
}

fun parseShippingCompaniesJson(json: String?): List<ShippingCompanyConfig> {
    val raw = json?.trim().orEmpty()
    if (raw.isEmpty()) {
        return parseShippingCompaniesJson(StoreSettingsEntity.DEFAULT_SHIPPING_COMPANIES_JSON)
    }
    return try {
        val arr = JSONArray(raw)
        val result = mutableListOf<ShippingCompanyConfig>()
        for (i in 0 until arr.length()) {
            val item = arr.opt(i)
            when (item) {
                is JSONObject -> {
                    val name = item.optString("name", "").trim()
                    val tpl = item.optString("trackingUrlTemplate", "").trim()
                    if (name.isNotEmpty()) {
                        result.add(ShippingCompanyConfig(name = name, trackingUrlTemplate = tpl))
                    }
                }
                is String -> {
                    val name = item.trim()
                    if (name.isNotEmpty()) {
                        result.add(ShippingCompanyConfig(name = name, trackingUrlTemplate = ""))
                    }
                }
            }
        }
        if (result.isEmpty()) {
            listOf(
                ShippingCompanyConfig("بوسطة"),
                ShippingCompanyConfig("أرامكس"),
                ShippingCompanyConfig("ماي لرز"),
                ShippingCompanyConfig("J&T"),
                ShippingCompanyConfig("مندوب المحل"),
                ShippingCompanyConfig("استلام من الفرع")
            )
        } else {
            result
        }
    } catch (_: Exception) {
        listOf(
            ShippingCompanyConfig("بوسطة"),
            ShippingCompanyConfig("أرامكس"),
            ShippingCompanyConfig("ماي لرز"),
            ShippingCompanyConfig("J&T"),
            ShippingCompanyConfig("مندوب المحل"),
            ShippingCompanyConfig("استلام من الفرع")
        )
    }
}

fun encodeShippingCompaniesJson(companies: List<ShippingCompanyConfig>): String {
    val arr = JSONArray()
    companies
        .map { ShippingCompanyConfig(it.name.trim(), it.trackingUrlTemplate.trim()) }
        .filter { it.name.isNotEmpty() }
        .forEach { c ->
            val obj = JSONObject().apply {
                put("name", c.name)
                put("trackingUrlTemplate", c.trackingUrlTemplate)
            }
            arr.put(obj)
        }
    return arr.toString()
}

fun resolveTrackingUrl(
    trackingNumber: String,
    explicitTrackingUrl: String = "",
    companyTemplate: String? = null
): String {
    val explicit = explicitTrackingUrl.trim()
    if (explicit.isNotEmpty()) return explicit
    val trk = trackingNumber.trim()
    val tpl = companyTemplate?.trim().orEmpty()
    if (trk.isEmpty() || tpl.isEmpty()) return ""
    return if (tpl.contains("{tracking}")) {
        tpl.replace("{tracking}", trk)
    } else {
        "$tpl$trk"
    }
}

fun formatWhatsAppShippingMessage(
    template: String,
    customerName: String,
    orderNumber: Long,
    shippingCompany: String,
    trackingNumber: String,
    codAmount: Double,
    currencySymbol: String = "ج.م",
    trackingUrl: String = "",
    discountAmount: Double = 0.0
): String {
    val baseTemplate = template.ifBlank { StoreSettingsEntity.DEFAULT_WHATSAPP_SHIPPING_TEMPLATE }
    val cleanUrl = trackingUrl.trim()
    val lines = baseTemplate.lines()
    val filteredLines = if (cleanUrl.isEmpty()) {
        lines.filterNot { it.contains("{رابط_التتبع}") }
    } else {
        lines
    }
    val amountText = if (codAmount <= 0.001) {
        "مدفوع مسبقاً (0 $currencySymbol)"
    } else {
        "${formatCurrencyAmount(codAmount)} $currencySymbol"
    }
    val rendered = filteredLines.joinToString("\n")
        .replace("{الاسم}", customerName.trim().ifBlank { "عميلنا العزيز" })
        .replace("{رقم_الطلب}", com.example.util.InvoiceNumbering.format(orderNumber))
        .replace("{الشركة}", shippingCompany.trim().ifBlank { "شركة الشحن" })
        .replace("{التتبع}", trackingNumber.trim().ifBlank { "—" })
        .replace("{المبلغ}", amountText)
        .replace("{رابط_التتبع}", cleanUrl)
        .trim()
    val roundedDisc = round2(discountAmount.coerceAtLeast(0.0))
    return if (roundedDisc > 0.0) {
        "$rendered\nالخصم المطبق: ${formatCurrencyAmount(roundedDisc)} $currencySymbol"
    } else {
        rendered
    }
}

data class WaybillDocument(
    val orderId: String,
    val orderNumber: Long,
    val dateMillis: Long,
    val storeName: String,
    val storePhone: String,
    val storeAddress: String,
    val showLogo: Boolean,
    val logoBase64: String,
    val logoThreshold: Int,
    val shippingCompany: String,
    val trackingNumber: String,
    val trackingUrl: String,
    val barcodeValue: String,
    val receiverName: String,
    val receiverPhone1: String,
    val receiverPhone2: String,
    val governorate: String,
    val city: String,
    val address: String,
    val codAmount: Double,
    val isPrepaid: Boolean,
    val currencySymbol: String,
    val parcelCount: Int,
    val weightKg: Double?,
    val allowOpenPackage: Boolean,
    val isFragile: Boolean,
    val deliveryNotes: String,
    val showItemsOnLabel: Boolean,
    val items: List<WaybillItem>,
    val qrPayload: String,
    val qrCaption: String,
    val footerNote: String,
    val totalDiscount: Double = 0.0
) {
    companion object {
        fun from(
            order: OrderEntity,
            items: List<OrderItemEntity>,
            shipment: ShipmentEntity?,
            storeSettings: StoreSettingsEntity
        ): WaybillDocument {
            val companies = parseShippingCompaniesJson(storeSettings.shippingCompaniesJson)
            val companyName = shipment?.shippingCompany?.trim().orEmpty()
            val trackingNum = shipment?.trackingNumber?.trim().orEmpty()
            val matchingCompany = companies.firstOrNull { it.name.equals(companyName, ignoreCase = true) }
            val resolvedTracking = resolveTrackingUrl(
                trackingNumber = trackingNum,
                explicitTrackingUrl = shipment?.trackingUrl.orEmpty(),
                companyTemplate = matchingCompany?.trackingUrlTemplate
            )
            val cod = shipment?.codAmount ?: defaultCodAmount(order)
            val isPrepaid = cod <= 0.001
            val barcodeVal = trackingNum.ifBlank { com.example.util.InvoiceNumbering.format(order.orderNumber) }
            val itemsDiscount = com.example.util.sumMoney(items.map { round2(it.discount.coerceAtLeast(0.0)) })
            val totalDiscount = round2(itemsDiscount + round2(order.discount.coerceAtLeast(0.0)))

            val storeWhatsappRaw = storeSettings.whatsapp.ifBlank { storeSettings.phone }.trim()
            val formattedStoreWa = if (storeWhatsappRaw.isNotBlank()) {
                ShareHelper.formatPhoneNumberForWhatsApp(storeWhatsappRaw, storeSettings.defaultCountryCode)
            } else {
                ""
            }
            val qrPayload = when {
                resolvedTracking.isNotBlank() -> resolvedTracking
                formattedStoreWa.isNotBlank() -> "https://wa.me/$formattedStoreWa"
                else -> ""
            }
            val qrCaption = when {
                resolvedTracking.isNotBlank() -> "تتبع الشحنة"
                formattedStoreWa.isNotBlank() -> "تواصل مع المتجر"
                else -> ""
            }

            return WaybillDocument(
                orderId = order.id,
                orderNumber = order.orderNumber,
                dateMillis = shipment?.createdAt ?: order.createdAt,
                storeName = storeSettings.storeName.ifBlank { "متجري" },
                storePhone = storeSettings.phone.ifBlank { storeSettings.whatsapp },
                storeAddress = storeSettings.address,
                showLogo = storeSettings.waybillShowLogo && storeSettings.invoiceLogoBase64.isNotBlank(),
                logoBase64 = storeSettings.invoiceLogoBase64,
                logoThreshold = storeSettings.logoThreshold,
                shippingCompany = companyName,
                trackingNumber = trackingNum,
                trackingUrl = resolvedTracking,
                barcodeValue = barcodeVal,
                receiverName = order.customerName.ifBlank { "عميل" },
                receiverPhone1 = order.customerPhone,
                receiverPhone2 = shipment?.receiverPhone2?.trim().orEmpty(),
                governorate = shipment?.governorate?.trim().orEmpty(),
                city = shipment?.city?.trim().orEmpty(),
                address = order.address.trim(),
                codAmount = round2(cod.coerceAtLeast(0.0)),
                isPrepaid = isPrepaid,
                currencySymbol = storeSettings.currencySymbol.ifBlank { "ج.م" },
                parcelCount = (shipment?.parcelCount ?: 1).coerceAtLeast(1),
                weightKg = shipment?.weightKg,
                allowOpenPackage = shipment?.allowOpenPackage ?: false,
                isFragile = shipment?.isFragile ?: false,
                deliveryNotes = shipment?.deliveryNotes?.trim().orEmpty().ifBlank { order.notes.trim() },
                showItemsOnLabel = shipment?.showItemsOnLabel ?: true,
                items = items.map { WaybillItem(name = it.productName, quantity = it.quantity) },
                qrPayload = qrPayload,
                qrCaption = qrCaption,
                footerNote = storeSettings.waybillFooterNote.trim(),
                totalDiscount = totalDiscount
            )
        }
    }
}
