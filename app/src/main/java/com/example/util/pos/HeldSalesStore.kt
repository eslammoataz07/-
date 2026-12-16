package com.example.util.pos

import android.content.Context
import android.content.SharedPreferences
import com.example.data.model.CustomJobMaterialInput
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.round

data class HeldCustomProductSnapshot(
    val name: String,
    val sellPrice: Double,
    val buyPrice: Double,
    val description: String = ""
)

data class HeldSaleLine(
    val productId: String,
    val productName: String = "",
    val itemType: String,
    val quantity: Double,
    val unitPrice: Double,
    val discount: Double = 0.0,
    val notes: String = "",
    val customJobTitle: String = "",
    val customJobDescription: String = "",
    val customMaterials: List<CustomJobMaterialInput> = emptyList(),
    val customProductSnapshot: HeldCustomProductSnapshot? = null
)

data class HeldSaleRecord(
    val id: String = UUID.randomUUID().toString(),
    val createdAt: Long = System.currentTimeMillis(),
    val createdByName: String = "",
    val label: String,
    val customerId: String? = null,
    val customerName: String = "",
    val posDiscount: Double = 0.0,
    val taxEnabled: Boolean = false,
    val lines: List<HeldSaleLine>
) {
    val itemCount: Int
        get() = lines.size

    val approximateTotal: Double
        get() {
            val linesNet = com.example.util.sumMoney(
                lines.map { com.example.util.calcLineSubtotal(it.unitPrice, it.quantity, it.discount) }
            )
            val net = (linesNet - com.example.util.round2(posDiscount)).coerceAtLeast(0.0)
            return com.example.util.round2(net)
        }

    fun toSummary(resolvedCustomerName: String? = null): HeldSaleSummary {
        return HeldSaleSummary(
            id = id,
            label = label,
            createdAt = createdAt,
            createdByName = createdByName,
            itemCount = itemCount,
            approximateTotal = approximateTotal,
            customerId = customerId,
            customerName = resolvedCustomerName?.takeIf { it.isNotBlank() } ?: customerName
        )
    }
}

data class HeldSaleSummary(
    val id: String,
    val label: String,
    val createdAt: Long,
    val createdByName: String,
    val itemCount: Int,
    val approximateTotal: Double,
    val customerId: String? = null,
    val customerName: String = ""
)

data class AddHeldSaleResult(
    val savedRecord: HeldSaleRecord,
    val droppedOldest: Boolean,
    val droppedOldestLabel: String? = null
)

class HeldSalesStore(
    private val context: Context,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    init {
        init(context)
    }

    private fun prefs(): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getAllRecords(): List<HeldSaleRecord> {
        val sp = prefs()
        val raw = sp.getString(KEY_HELD_SALES_JSON, null)
        val now = clock()
        val valid = decodeHeldSales(raw, nowMs = now, filterExpired = true)
            .sortedByDescending { it.createdAt }
        return valid
    }

    fun getRecordById(id: String): HeldSaleRecord? {
        return getAllRecords().firstOrNull { it.id == id }
    }

    fun nextCounter(): Int {
        val sp = prefs()
        val next = sp.getInt(KEY_COUNTER, 0) + 1
        sp.edit().putInt(KEY_COUNTER, next).apply()
        return next
    }

    fun addHeldSale(record: HeldSaleRecord, protectedId: String? = null): AddHeldSaleResult {
        val sp = prefs()
        val now = clock()
        val current = decodeHeldSales(sp.getString(KEY_HELD_SALES_JSON, null), nowMs = now, filterExpired = true)
            .filterNot { it.id == record.id }
            .sortedBy { it.createdAt }
            .toMutableList()

        var droppedOldest = false
        var droppedLabel: String? = null
        while (current.size >= MAX_HELD_SALES) {
            val removeIdx = if (protectedId != null) {
                current.indexOfFirst { it.id != protectedId }.takeIf { it >= 0 } ?: 0
            } else {
                0
            }
            val removed = current.removeAt(removeIdx)
            droppedOldest = true
            if (droppedLabel == null) {
                droppedLabel = removed.label
            }
        }

        current.add(record)
        val sortedDesc = current.sortedByDescending { it.createdAt }
        sp.edit().putString(KEY_HELD_SALES_JSON, encodeHeldSales(sortedDesc)).apply()
        return AddHeldSaleResult(
            savedRecord = record,
            droppedOldest = droppedOldest,
            droppedOldestLabel = droppedLabel
        )
    }

    fun removeHeldSale(id: String): Boolean {
        val sp = prefs()
        val now = clock()
        val current = decodeHeldSales(sp.getString(KEY_HELD_SALES_JSON, null), nowMs = now, filterExpired = true)
        val filtered = current.filterNot { it.id == id }
        val changed = filtered.size != current.size
        sp.edit().putString(KEY_HELD_SALES_JSON, encodeHeldSales(filtered)).apply()
        return changed
    }

    fun clear() {
        clear(context)
    }

    companion object {
        const val PREFS_NAME = "matgari_held_sales_prefs"
        private const val KEY_HELD_SALES_JSON = "held_sales_json"
        private const val KEY_COUNTER = "held_sales_counter"

        const val MAX_HELD_SALES = 20
        const val EXPIRY_DAYS = 7L
        const val EXPIRY_DURATION_MS = EXPIRY_DAYS * 24L * 60L * 60L * 1000L

        @Volatile
        private var cachedSp: SharedPreferences? = null

        fun init(context: Context) {
            if (cachedSp == null) {
                val appCtx = context.applicationContext ?: context
                cachedSp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }
        }

        fun clear(context: Context) {
            init(context)
            (context.applicationContext ?: context)
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }

        fun clearIfInitialized() {
            cachedSp?.edit()?.clear()?.apply()
        }

        /**
         * Pure JSON encoder for held sales records using `org.json`.
         */
        fun encodeHeldSales(records: List<HeldSaleRecord>): String {
            val arr = JSONArray()
            for (record in records) {
                val obj = JSONObject()
                obj.put("id", record.id)
                obj.put("createdAt", record.createdAt)
                obj.put("createdByName", record.createdByName)
                obj.put("label", record.label)
                if (record.customerId != null) {
                    obj.put("customerId", record.customerId)
                } else {
                    obj.put("customerId", JSONObject.NULL)
                }
                obj.put("customerName", record.customerName)
                obj.put("posDiscount", record.posDiscount)
                obj.put("taxEnabled", record.taxEnabled)

                val linesArr = JSONArray()
                for (line in record.lines) {
                    val lineObj = JSONObject()
                    lineObj.put("productId", line.productId)
                    lineObj.put("productName", line.productName)
                    lineObj.put("itemType", line.itemType)
                    lineObj.put("quantity", line.quantity)
                    lineObj.put("unitPrice", line.unitPrice)
                    lineObj.put("discount", line.discount)
                    lineObj.put("notes", line.notes)
                    lineObj.put("customJobTitle", line.customJobTitle)
                    lineObj.put("customJobDescription", line.customJobDescription)

                    val matsArr = JSONArray()
                    for (mat in line.customMaterials) {
                        val matObj = JSONObject()
                        matObj.put("materialId", mat.materialId)
                        matObj.put("materialName", mat.materialName)
                        matObj.put("quantity", mat.quantity)
                        matObj.put("unitCost", mat.unitCost)
                        matObj.put("unit", mat.unit)
                        matsArr.put(matObj)
                    }
                    lineObj.put("customMaterials", matsArr)

                    val snap = line.customProductSnapshot
                    if (snap != null) {
                        val snapObj = JSONObject()
                        snapObj.put("name", snap.name)
                        snapObj.put("sellPrice", snap.sellPrice)
                        snapObj.put("buyPrice", snap.buyPrice)
                        snapObj.put("description", snap.description)
                        lineObj.put("customProductSnapshot", snapObj)
                    }
                    linesArr.put(lineObj)
                }
                obj.put("lines", linesArr)
                arr.put(obj)
            }
            return arr.toString()
        }

        /**
         * Pure JSON decoder for held sales records using `org.json`.
         * Gracefully skips any corrupted record or line without crashing, and drops records older than 7 days.
         */
        fun decodeHeldSales(
            json: String?,
            nowMs: Long = System.currentTimeMillis(),
            filterExpired: Boolean = false
        ): List<HeldSaleRecord> {
            if (json.isNullOrBlank()) return emptyList()
            val arr = try {
                JSONArray(json)
            } catch (_: Throwable) {
                return emptyList()
            }

            val result = mutableListOf<HeldSaleRecord>()
            for (i in 0 until arr.length()) {
                try {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val label = obj.optString("label", "").trim()
                    if (id.isEmpty() || label.isEmpty() || !obj.has("createdAt")) continue
                    val createdAt = obj.getLong("createdAt")
                    if (filterExpired && (nowMs - createdAt) > EXPIRY_DURATION_MS) {
                        continue
                    }

                    val linesArr = obj.optJSONArray("lines") ?: continue
                    val lines = mutableListOf<HeldSaleLine>()
                    for (j in 0 until linesArr.length()) {
                        try {
                            val lineObj = linesArr.optJSONObject(j) ?: continue
                            val productId = lineObj.optString("productId", "").trim()
                            val itemType = lineObj.optString("itemType", "").trim()
                            if (productId.isEmpty() || itemType.isEmpty() || !lineObj.has("quantity") || !lineObj.has("unitPrice")) {
                                continue
                            }
                            val qty = lineObj.getDouble("quantity")
                            val unitPrice = lineObj.getDouble("unitPrice")
                            if (qty.isNaN() || qty <= 0.0 || unitPrice.isNaN() || unitPrice < 0.0) {
                                continue
                            }

                            val mats = mutableListOf<CustomJobMaterialInput>()
                            val matsArr = lineObj.optJSONArray("customMaterials")
                            if (matsArr != null) {
                                for (k in 0 until matsArr.length()) {
                                    try {
                                        val matObj = matsArr.optJSONObject(k) ?: continue
                                        val matId = matObj.optString("materialId", "").trim()
                                        val matName = matObj.optString("materialName", "").trim()
                                        if (matId.isEmpty()) continue
                                        mats.add(
                                            CustomJobMaterialInput(
                                                materialId = matId,
                                                materialName = matName,
                                                quantity = matObj.optDouble("quantity", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                                                unitCost = matObj.optDouble("unitCost", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                                                unit = matObj.optString("unit", "قطعة")
                                            )
                                        )
                                    } catch (_: Throwable) {
                                    }
                                }
                            }

                            val snapObj = lineObj.optJSONObject("customProductSnapshot")
                            val snapshot = if (snapObj != null) {
                                val sName = snapObj.optString("name", "").trim()
                                if (sName.isNotEmpty()) {
                                    HeldCustomProductSnapshot(
                                        name = sName,
                                        sellPrice = snapObj.optDouble("sellPrice", unitPrice).takeIf { !it.isNaN() } ?: unitPrice,
                                        buyPrice = snapObj.optDouble("buyPrice", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                                        description = snapObj.optString("description", "")
                                    )
                                } else null
                            } else null

                            lines.add(
                                HeldSaleLine(
                                    productId = productId,
                                    productName = lineObj.optString("productName", ""),
                                    itemType = itemType,
                                    quantity = qty,
                                    unitPrice = unitPrice,
                                    discount = lineObj.optDouble("discount", 0.0).takeIf { !it.isNaN() && it >= 0.0 } ?: 0.0,
                                    notes = lineObj.optString("notes", ""),
                                    customJobTitle = lineObj.optString("customJobTitle", ""),
                                    customJobDescription = lineObj.optString("customJobDescription", ""),
                                    customMaterials = mats,
                                    customProductSnapshot = snapshot
                                )
                            )
                        } catch (_: Throwable) {
                        }
                    }

                    if (lines.isEmpty()) continue

                    val rawCustomerId = if (obj.isNull("customerId")) null else obj.optString("customerId", "").takeIf { it.isNotBlank() }
                    result.add(
                        HeldSaleRecord(
                            id = id,
                            createdAt = createdAt,
                            createdByName = obj.optString("createdByName", ""),
                            label = label,
                            customerId = rawCustomerId,
                            customerName = obj.optString("customerName", ""),
                            posDiscount = obj.optDouble("posDiscount", 0.0).takeIf { !it.isNaN() && it >= 0.0 } ?: 0.0,
                            taxEnabled = obj.optBoolean("taxEnabled", false),
                            lines = lines
                        )
                    )
                } catch (_: Throwable) {
                }
            }
            return result
        }
    }
}
