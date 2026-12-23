package com.example.ui

import com.example.data.model.CustomJobMaterialInput
import com.example.data.model.CustomerEntity
import com.example.data.model.ItemType
import com.example.data.model.ProductEntity
import org.json.JSONArray
import org.json.JSONObject

/**
 * ترميز خفيف لحالة سلة البيع والعميل والخصم والضريبة لحفظها عبر SavedStateHandle عند تدوير الشاشة أو قتل العملية.
 */
object PosSavedStateCodec {

    fun encodeCart(items: List<CartItem>): String {
        val arr = JSONArray()
        for (item in items) {
            val matsArr = JSONArray()
            for (mat in item.customMaterials) {
                matsArr.put(
                    JSONObject().apply {
                        put("materialId", mat.materialId)
                        put("materialName", mat.materialName)
                        put("quantity", mat.quantity)
                        put("unitCost", mat.unitCost)
                        put("unit", mat.unit)
                    }
                )
            }
            val prodObj = JSONObject().apply {
                put("id", item.product.id)
                put("name", item.product.name)
                put("sku", item.product.sku)
                put("barcode", item.product.barcode)
                put("description", item.product.description)
                put("categoryId", item.product.categoryId ?: JSONObject.NULL)
                put("brand", item.product.brand)
                put("buyPrice", item.product.buyPrice)
                put("sellPrice", item.product.sellPrice)
                put("wholesalePrice", item.product.wholesalePrice)
                put("specialPrice", item.product.specialPrice)
                put("minAllowedPrice", item.product.minAllowedPrice)
                put("minStock", item.product.minStock)
                put("maxStock", item.product.maxStock)
                put("currentStock", item.product.currentStock)
                put("unit", item.product.unit)
                put("allowDecimalQty", item.product.allowDecimalQty)
                put("supplierId", item.product.supplierId ?: JSONObject.NULL)
                put("isActive", item.product.isActive)
                put("hasExpiry", item.product.hasExpiry)
                put("expiryDate", item.product.expiryDate ?: JSONObject.NULL)
                put("batchNumber", item.product.batchNumber)
                put("imageUri", item.product.imageUri ?: JSONObject.NULL)
                put("itemType", item.product.itemType)
                put("recipeNotes", item.product.recipeNotes)
            }
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("product", prodObj)
                    put("quantity", item.quantity)
                    put("unitPrice", item.unitPrice)
                    put("discount", item.discount)
                    put("itemType", item.itemType)
                    put("customJobTitle", item.customJobTitle)
                    put("customJobDescription", item.customJobDescription)
                    put("customMaterials", matsArr)
                    put("notes", item.notes)
                    put("priceTier", item.priceTier)
                    put("priceTierHint", item.priceTierHint ?: JSONObject.NULL)
                }
            )
        }
        return arr.toString()
    }

    fun decodeCart(raw: String?): List<CartItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val p = obj.optJSONObject("product") ?: continue
                    val resolvedUnit = p.optString("unit", "قطعة")
                    val prod = ProductEntity(
                        id = p.optString("id", ""),
                        name = p.optString("name", ""),
                        sku = p.optString("sku", ""),
                        barcode = p.optString("barcode", ""),
                        description = p.optString("description", ""),
                        categoryId = if (p.isNull("categoryId")) null else p.optString("categoryId", ""),
                        brand = p.optString("brand", ""),
                        buyPrice = p.optDouble("buyPrice", 0.0),
                        sellPrice = p.optDouble("sellPrice", 0.0),
                        wholesalePrice = p.optDouble("wholesalePrice", 0.0),
                        specialPrice = p.optDouble("specialPrice", 0.0),
                        minAllowedPrice = p.optDouble("minAllowedPrice", 0.0),
                        minStock = p.optDouble("minStock", 5.0),
                        maxStock = p.optDouble("maxStock", 1000.0),
                        currentStock = p.optDouble("currentStock", 0.0),
                        unit = resolvedUnit,
                        allowDecimalQty = if (p.has("allowDecimalQty") && !p.isNull("allowDecimalQty")) {
                            p.optBoolean("allowDecimalQty", com.example.util.UnitPolicy.allowsDecimal(resolvedUnit))
                        } else {
                            com.example.util.UnitPolicy.allowsDecimal(resolvedUnit)
                        },
                        supplierId = if (p.isNull("supplierId")) null else p.optString("supplierId", ""),
                        isActive = p.optBoolean("isActive", true),
                        hasExpiry = p.optBoolean("hasExpiry", false),
                        expiryDate = if (p.isNull("expiryDate")) null else p.optLong("expiryDate"),
                        batchNumber = p.optString("batchNumber", ""),
                        imageUri = if (p.isNull("imageUri")) null else p.optString("imageUri", ""),
                        itemType = p.optString("itemType", ItemType.PRODUCT.name),
                        recipeNotes = p.optString("recipeNotes", "")
                    )
                    val matsArr = obj.optJSONArray("customMaterials") ?: JSONArray()
                    val mats = buildList(matsArr.length()) {
                        for (mIdx in 0 until matsArr.length()) {
                            val m = matsArr.optJSONObject(mIdx) ?: continue
                            add(
                                CustomJobMaterialInput(
                                    materialId = m.optString("materialId", ""),
                                    materialName = m.optString("materialName", ""),
                                    quantity = m.optDouble("quantity", 0.0),
                                    unitCost = m.optDouble("unitCost", 0.0),
                                    unit = m.optString("unit", "")
                                )
                            )
                        }
                    }
                    add(
                        CartItem(
                            id = obj.optString("id", ""),
                            product = prod,
                            quantity = obj.optDouble("quantity", 1.0),
                            unitPrice = obj.optDouble("unitPrice", prod.sellPrice),
                            discount = obj.optDouble("discount", 0.0),
                            itemType = obj.optString("itemType", prod.itemType),
                            customJobTitle = obj.optString("customJobTitle", ""),
                            customJobDescription = obj.optString("customJobDescription", ""),
                            customMaterials = mats,
                            notes = obj.optString("notes", ""),
                            priceTier = com.example.data.model.PriceTier.normalize(
                                obj.optString("priceTier", com.example.data.model.PriceTier.RETAIL.name)
                            ),
                            priceTierHint = if (obj.has("priceTierHint") && !obj.isNull("priceTierHint")) {
                                obj.optString("priceTierHint", "").ifBlank { null }
                            } else null
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun encodeCustomer(customer: CustomerEntity?): String? {
        if (customer == null) return null
        return JSONObject().apply {
            put("id", customer.id)
            put("name", customer.name)
            put("phone", customer.phone)
            put("phoneNormalized", customer.phoneNormalized)
            put("whatsapp", customer.whatsapp)
            put("email", customer.email)
            put("address", customer.address)
            put("notes", customer.notes)
            put("balance", customer.balance)
            put("creditLimit", customer.creditLimit)
            put("creditDays", customer.creditDays)
            put("isUnreliable", customer.isUnreliable)
            put("unreliableReason", customer.unreliableReason)
            put("customerType", customer.customerType)
            put("defaultPriceTier", customer.defaultPriceTier)
            put("defaultDiscountPercent", customer.defaultDiscountPercent)
            put("isActive", customer.isActive)
        }.toString()
    }

    fun decodeCustomer(raw: String?): CustomerEntity? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            CustomerEntity(
                id = obj.optString("id", ""),
                name = obj.optString("name", ""),
                phone = obj.optString("phone", ""),
                phoneNormalized = obj.optString("phoneNormalized", ""),
                whatsapp = obj.optString("whatsapp", ""),
                email = obj.optString("email", ""),
                address = obj.optString("address", ""),
                notes = obj.optString("notes", ""),
                balance = obj.optDouble("balance", 0.0),
                creditLimit = obj.optDouble("creditLimit", 0.0),
                creditDays = obj.optInt("creditDays", 0),
                isUnreliable = obj.optBoolean("isUnreliable", false),
                unreliableReason = obj.optString("unreliableReason", ""),
                customerType = com.example.data.model.CustomerType.normalize(obj.optString("customerType", "RETAIL")),
                defaultPriceTier = com.example.data.model.PriceTier.normalize(obj.optString("defaultPriceTier", "RETAIL")),
                defaultDiscountPercent = obj.optDouble("defaultDiscountPercent", 0.0).coerceIn(0.0, 100.0),
                isActive = obj.optBoolean("isActive", true)
            )
        }.getOrNull()
    }
}
