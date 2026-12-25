package com.example.cloud.lan

import com.example.cloud.StoreDataSummary
import com.example.cloud.SyncLogLine
import com.example.cloud.SyncTableRegistry
import org.json.JSONArray

data class LanSnapshotResult(
    val ok: Boolean,
    val needsConfirmation: Boolean = false,
    val localSummary: StoreDataSummary? = null,
    val appliedCount: Int = 0,
    val backupPath: String? = null,
    val errorCode: String? = null,
    val messageAr: String
)

data class LanRejectedActionResult(
    val ok: Boolean,
    val appliedCount: Int = 0,
    val messageAr: String
)

/**
 * يجمّع سطور المزامنة القادمة في وحدات عمليات متماسكة (Atomic Units):
 * الفاتورة + أصنافها + خاماتها + حركات المخزون + الحركات المالية + قيود دفتر العميل = وحدة واحدة.
 * وبالمثل للمرتجعات، المشتريات، الطلبات، وجلسات الجرد.
 * تُقبل الوحدة بالكامل أو تُرفض بالكامل وتُحفظ بكامل سطورها لإعادة المحاولة أو القبول من المدير.
 */
object LanAtomicOperationHelper {

    fun encodeItemsJson(items: List<LanLogItem>): String {
        val arr = JSONArray()
        for (item in items) {
            arr.put(item.toJsonObject())
        }
        return arr.toString()
    }

    fun decodeItemsJson(raw: String): List<LanLogItem> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val result = ArrayList<LanLogItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                LanLogItem.fromJsonObject(obj)?.let { result.add(it) }
            }
            result
        }.getOrDefault(emptyList())
    }

    fun groupAtomicOperations(
        candidates: List<Pair<LanLogItem, SyncLogLine>>
    ): LinkedHashMap<String, MutableList<Pair<LanLogItem, SyncLogLine>>> {
        val salesInBatch = HashSet<String>()
        val returnsInBatch = HashSet<String>()
        val purchasesInBatch = HashSet<String>()
        val ordersInBatch = HashSet<String>()
        val countsInBatch = HashSet<String>()

        for ((_, line) in candidates) {
            when (line.table) {
                SyncTableRegistry.TABLE_SALES -> salesInBatch.add(line.id)
                SyncTableRegistry.TABLE_RETURNS -> returnsInBatch.add(line.id)
                SyncTableRegistry.TABLE_PURCHASES -> purchasesInBatch.add(line.id)
                SyncTableRegistry.TABLE_ORDERS -> ordersInBatch.add(line.id)
                SyncTableRegistry.TABLE_INVENTORY_COUNTS -> countsInBatch.add(line.id)
            }
        }

        val groups = LinkedHashMap<String, MutableList<Pair<LanLogItem, SyncLogLine>>>()
        for (pair in candidates) {
            val key = groupKeyForLine(
                line = pair.second,
                salesInBatch = salesInBatch,
                returnsInBatch = returnsInBatch,
                purchasesInBatch = purchasesInBatch,
                ordersInBatch = ordersInBatch,
                countsInBatch = countsInBatch
            )
            groups.getOrPut(key) { mutableListOf() }.add(pair)
        }
        return groups
    }

    fun groupKeyForLine(
        line: SyncLogLine,
        salesInBatch: Set<String> = emptySet(),
        returnsInBatch: Set<String> = emptySet(),
        purchasesInBatch: Set<String> = emptySet(),
        ordersInBatch: Set<String> = emptySet(),
        countsInBatch: Set<String> = emptySet()
    ): String {
        val p = line.payload
        fun str(k: String): String? = p?.optString(k, "")?.takeIf { it.isNotBlank() && it != "null" }

        return when (line.table) {
            SyncTableRegistry.TABLE_SALES -> "sale:${line.id}"
            SyncTableRegistry.TABLE_SALE_ITEMS,
            SyncTableRegistry.TABLE_SALE_ITEM_MATERIALS -> str("saleId")?.let { "sale:$it" } ?: "${line.table}:${line.id}"

            SyncTableRegistry.TABLE_RETURNS -> "return:${line.id}"
            SyncTableRegistry.TABLE_RETURN_ITEMS -> str("returnId")?.let { "return:$it" } ?: "${line.table}:${line.id}"

            SyncTableRegistry.TABLE_PURCHASES -> "purchase:${line.id}"
            SyncTableRegistry.TABLE_PURCHASE_ITEMS -> str("purchaseId")?.let { "purchase:$it" } ?: "${line.table}:${line.id}"

            SyncTableRegistry.TABLE_ORDERS -> "order:${line.id}"
            SyncTableRegistry.TABLE_ORDER_ITEMS,
            SyncTableRegistry.TABLE_ORDER_ITEM_MATERIALS,
            SyncTableRegistry.TABLE_ORDER_SHIPMENTS -> str("orderId")?.let { "order:$it" } ?: "${line.table}:${line.id}"

            SyncTableRegistry.TABLE_INVENTORY_COUNTS -> "count:${line.id}"
            SyncTableRegistry.TABLE_INVENTORY_COUNT_ITEMS -> str("countId")?.let { "count:$it" } ?: "${line.table}:${line.id}"

            SyncTableRegistry.TABLE_STOCK_MOVEMENTS,
            SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS,
            SyncTableRegistry.TABLE_CUSTOMER_LEDGER,
            SyncTableRegistry.TABLE_SUPPLIER_LEDGER -> {
                val refId = str("referenceId") ?: str("refId")
                val refType = str("referenceType")?.uppercase().orEmpty()
                val moveType = str("type")?.uppercase().orEmpty()
                when {
                    refId != null && refId in salesInBatch -> "sale:$refId"
                    refId != null && refId in returnsInBatch -> "return:$refId"
                    refId != null && refId in purchasesInBatch -> "purchase:$refId"
                    refId != null && refId in ordersInBatch -> "order:$refId"
                    refId != null && refId in countsInBatch -> "count:$refId"
                    refId != null && (refType.contains("SALE") || (refType.isBlank() && moveType.startsWith("SALE"))) -> "sale:$refId"
                    refId != null && (refType.contains("RETURN") || (refType.isBlank() && moveType.contains("RETURN"))) -> "return:$refId"
                    refId != null && (refType.contains("PURCHASE") || (refType.isBlank() && moveType.startsWith("PURCHASE"))) -> "purchase:$refId"
                    refId != null && (refType.contains("ORDER") || (refType.isBlank() && moveType.startsWith("ORDER"))) -> "order:$refId"
                    else -> "${line.table}:${line.id}"
                }
            }

            SyncTableRegistry.TABLE_SYNC_EVENTS -> {
                val evType = str("eventType")?.uppercase().orEmpty()
                val targetId = str("targetId")
                when {
                    targetId != null && evType == "VOID_SALE" -> "sale:$targetId"
                    targetId != null && evType == "SALE_VOID" -> "sale:$targetId"
                    targetId != null && evType == "VOID_PURCHASE" -> "purchase:$targetId"
                    targetId != null && evType == "PURCHASE_VOID" -> "purchase:$targetId"
                    targetId != null && evType == "ORDER_STATUS" -> "order:$targetId"
                    else -> "${line.table}:${line.id}"
                }
            }

            else -> "${line.table}:${line.id}"
        }
    }

    fun primaryPairForGroup(
        groupKey: String,
        items: List<Pair<LanLogItem, SyncLogLine>>
    ): Pair<LanLogItem, SyncLogLine> {
        val preferredTable = when {
            groupKey.startsWith("sale:") -> SyncTableRegistry.TABLE_SALES
            groupKey.startsWith("return:") -> SyncTableRegistry.TABLE_RETURNS
            groupKey.startsWith("purchase:") -> SyncTableRegistry.TABLE_PURCHASES
            groupKey.startsWith("order:") -> SyncTableRegistry.TABLE_ORDERS
            groupKey.startsWith("count:") -> SyncTableRegistry.TABLE_INVENTORY_COUNTS
            else -> null
        }
        return if (preferredTable != null) {
            items.firstOrNull { it.second.table == preferredTable } ?: items.first()
        } else {
            items.first()
        }
    }
}
