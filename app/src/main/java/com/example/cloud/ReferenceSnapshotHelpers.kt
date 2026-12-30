package com.example.cloud

import android.database.Cursor
import android.util.Base64
import com.example.data.local.AppDatabase
import com.example.util.UnitPolicy
import com.example.util.round2
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * مساعدات مقارنة لقطة المرجع مع قاعدة البيانات المحلية، وحصر وتصدير السجلات الموجودة على هذا الجهاز فقط.
 * لا تقوم بأي كتابة على قاعدة البيانات.
 */
object ReferenceSnapshotHelpers {

    data class LocalOnlyTableSpec(
        val table: String,
        val labelAr: String
    )

    private val MONITORED_TABLES = listOf(
        LocalOnlyTableSpec("orders", "طلب أونلاين"),
        LocalOnlyTableSpec("customer_ledger", "قيد كشف حساب عميل"),
        LocalOnlyTableSpec("sales", "فاتورة بيع"),
        LocalOnlyTableSpec("returns", "مرتجع"),
        LocalOnlyTableSpec("expenses", "مصروف"),
        LocalOnlyTableSpec("incomes", "إيراد"),
        LocalOnlyTableSpec("financial_transactions", "حركة خزينة")
    )

    fun buildPreview(
        db: AppDatabase,
        meta: CloudStoreMeta,
        snapshotLines: List<SyncLogLine>,
        localOrders: List<OrderParityEntry>,
        localLedger: List<CustomerLedgerParityEntry>,
        localProducts: List<NamedQtyEntry>,
        localCustomers: List<NamedAmountEntry>,
        localAccounts: List<NamedAmountEntry>
    ): ReferenceAdoptionPreview {
        val snapIdsByTable = HashMap<String, MutableSet<String>>()
        val snapOrderItems = HashMap<String, MutableList<OrderItemParityEntry>>()
        val snapOrdersRaw = ArrayList<JSONObject>()
        val snapLedger = ArrayList<CustomerLedgerParityEntry>()
        val snapProducts = ArrayList<NamedQtyEntry>()
        val snapCustomers = ArrayList<NamedAmountEntry>()
        val snapAccounts = ArrayList<NamedAmountEntry>()

        for (line in snapshotLines) {
            if (line.op == "DELETE") continue
            snapIdsByTable.getOrPut(line.table) { HashSet() }.add(line.id)
            val p = line.payload ?: continue
            when (line.table) {
                SyncTableRegistry.TABLE_ORDERS -> snapOrdersRaw.add(p)
                SyncTableRegistry.TABLE_ORDER_ITEMS -> {
                    val orderId = p.optString("orderId", "")
                    if (orderId.isNotBlank()) {
                        snapOrderItems.getOrPut(orderId) { ArrayList() }.add(
                            OrderItemParityEntry(
                                productId = p.optString("productId", ""),
                                quantity = UnitPolicy.roundQty(p.optDouble("quantity", 0.0)),
                                unitPrice = round2(p.optDouble("unitPrice", 0.0)),
                                discount = round2(p.optDouble("discount", 0.0)),
                                subtotal = round2(p.optDouble("subtotal", 0.0))
                            )
                        )
                    }
                }
                SyncTableRegistry.TABLE_CUSTOMER_LEDGER -> {
                    snapLedger.add(
                        CustomerLedgerParityEntry(
                            id = p.optString("id", line.id),
                            customerId = p.optString("customerId", ""),
                            type = p.optString("type", ""),
                            refId = p.optString("refId", "").takeIf { it.isNotBlank() && it != "null" },
                            refNumber = p.optString("refNumber", ""),
                            debit = round2(p.optDouble("debit", 0.0)),
                            credit = round2(p.optDouble("credit", 0.0)),
                            date = p.optLong("date", 0L)
                        )
                    )
                }
                SyncTableRegistry.TABLE_PRODUCTS -> {
                    snapProducts.add(
                        NamedQtyEntry(
                            id = p.optString("id", line.id),
                            name = p.optString("name", ""),
                            qty = UnitPolicy.roundQty(p.optDouble("currentStock", 0.0))
                        )
                    )
                }
                SyncTableRegistry.TABLE_CUSTOMERS -> {
                    snapCustomers.add(
                        NamedAmountEntry(
                            id = p.optString("id", line.id),
                            name = p.optString("name", ""),
                            amount = round2(p.optDouble("balance", 0.0))
                        )
                    )
                }
                SyncTableRegistry.TABLE_ACCOUNTS -> {
                    snapAccounts.add(
                        NamedAmountEntry(
                            id = p.optString("id", line.id),
                            name = p.optString("name", ""),
                            amount = round2(p.optDouble("balance", 0.0))
                        )
                    )
                }
            }
        }

        val snapOrders = snapOrdersRaw.map { o ->
            val id = o.optString("id", "")
            OrderParityEntry(
                id = id,
                orderNumber = o.optLong("orderNumber", 0L),
                customerId = o.optString("customerId", "").takeIf { it.isNotBlank() && it != "null" },
                customerName = o.optString("customerName", ""),
                status = o.optString("status", ""),
                paymentStatus = o.optString("paymentStatus", ""),
                paymentMethod = o.optString("paymentMethod", ""),
                finalAmount = round2(o.optDouble("finalAmount", 0.0)),
                depositAmount = round2(o.optDouble("depositAmount", 0.0)),
                items = snapOrderItems[id].orEmpty().sortedWith(
                    compareBy({ it.productId }, { it.quantity }, { it.unitPrice }, { it.subtotal })
                )
            )
        }

        val (localOnly, pendingCount) = collectLocalOnlyRecords(db, snapIdsByTable)

        return ReferenceAdoptionPreview(
            referenceEpoch = meta.referenceEpoch,
            referenceDeviceId = meta.referenceDeviceId.orEmpty(),
            referenceDeviceName = meta.referenceDeviceName.orEmpty().ifBlank { meta.referenceDeviceId.orEmpty() },
            referenceAt = meta.referenceAt,
            referenceSnapshotFileId = meta.referenceSnapshotFileId.orEmpty(),
            referenceSnapshotSeqByDevice = meta.referenceSnapshotSeqByDevice,
            referenceSnapshotTime = meta.latestSnapshotTime,
            orderDiffs = diffOrders(localOrders, snapOrders),
            ledgerDiffs = diffCustomerLedgerEntries(localLedger, snapLedger),
            productDiffs = diffQtyEntries("الأصناف", localProducts, snapProducts),
            customerDiffs = diffAmountEntries("العملاء", localCustomers, snapCustomers),
            accountDiffs = diffAmountEntries("الحسابات والخزينة", localAccounts, snapAccounts),
            localOnlyRecords = localOnly,
            pendingOutboxCount = pendingCount
        )
    }

    private fun collectLocalOnlyRecords(
        db: AppDatabase,
        snapIdsByTable: Map<String, Set<String>>
    ): Pair<List<LocalOnlyRecordEntry>, Int> {
        val sqlDb = db.openHelper.readableDatabase
        val pendingKeys = HashSet<Pair<String, String>>()
        var pendingOutboxCount = 0
        sqlDb.query("SELECT tableName, entityId FROM sync_outbox WHERE uploaded = 0").use { c ->
            while (c.moveToNext()) {
                pendingOutboxCount++
                val tbl = c.getString(0) ?: continue
                val eid = c.getString(1) ?: continue
                pendingKeys.add(tbl to eid)
            }
        }

        val entries = ArrayList<LocalOnlyRecordEntry>()
        for (spec in MONITORED_TABLES) {
            val snapIds = snapIdsByTable[spec.table].orEmpty()
            sqlDb.query("SELECT * FROM `${spec.table}`").use { c ->
                val idIdx = c.getColumnIndex("id")
                if (idIdx < 0) return@use
                while (c.moveToNext()) {
                    val id = c.getString(idIdx) ?: continue
                    if (id in snapIds) continue
                    val rowJson = cursorRowToJson(c)
                    entries.add(
                        LocalOnlyRecordEntry(
                            table = spec.table,
                            id = id,
                            labelAr = spec.labelAr,
                            summaryAr = summarizeRow(spec.table, rowJson),
                            isPendingOutbox = (spec.table to id) in pendingKeys,
                            rawJson = rowJson.toString()
                        )
                    )
                }
            }
        }
        return entries to pendingOutboxCount
    }

    private fun summarizeRow(table: String, o: JSONObject): String = when (table) {
        "orders" -> "طلب #${o.optLong("orderNumber", 0L)} • ${o.optString("customerName", "")} • حالة=${o.optString("status", "")} • إجمالي=${round2(o.optDouble("finalAmount", 0.0))}"
        "customer_ledger" -> "عميل=${o.optString("customerId", "")} • ${o.optString("type", "")} • مدين=${round2(o.optDouble("debit", 0.0))} • دائن=${round2(o.optDouble("credit", 0.0))}"
        "sales" -> "فاتورة #${o.optLong("invoiceNumber", 0L)} • ${o.optString("customerName", "")} • صافي=${round2(o.optDouble("finalAmount", 0.0))}"
        "returns" -> "مرتجع #${o.optLong("returnNumber", 0L)} • إجمالي=${round2(o.optDouble("totalAmount", 0.0))}"
        "expenses" -> "مصروف (${o.optString("category", "")}) • مبلغ=${round2(o.optDouble("amount", 0.0))}"
        "incomes" -> "إيراد (${o.optString("category", "")}) • مبلغ=${round2(o.optDouble("amount", 0.0))}"
        "financial_transactions" -> "${o.optString("type", "")} • مبلغ=${round2(o.optDouble("amount", 0.0))} • مرجع=${o.optString("referenceNumber", "")}"
        else -> o.optString("id", "")
    }

    private fun cursorRowToJson(cursor: Cursor): JSONObject {
        val obj = JSONObject()
        val cols = cursor.columnCount
        for (i in 0 until cols) {
            val name = cursor.getColumnName(i)
            when (cursor.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> obj.put(name, JSONObject.NULL)
                Cursor.FIELD_TYPE_INTEGER -> obj.put(name, cursor.getLong(i))
                Cursor.FIELD_TYPE_FLOAT -> obj.put(name, cursor.getDouble(i))
                Cursor.FIELD_TYPE_STRING -> obj.put(name, cursor.getString(i))
                Cursor.FIELD_TYPE_BLOB -> obj.put(name, Base64.encodeToString(cursor.getBlob(i), Base64.NO_WRAP))
            }
        }
        return obj
    }

    fun writeLocalOnlyRecordsReportFile(
        preview: ReferenceAdoptionPreview,
        targetDir: File,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        val file = File(targetDir, "local_only_before_ref_epoch_${preview.referenceEpoch}_$nowMs.json")
        val root = JSONObject().apply {
            put("referenceEpoch", preview.referenceEpoch)
            put("referenceDeviceId", preview.referenceDeviceId)
            put("referenceDeviceName", preview.referenceDeviceName)
            put("exportedAt", nowMs)
            put("pendingOutboxCount", preview.pendingOutboxCount)
            put("localOnlyCount", preview.localOnlyRecords.size)
            put("uploadedLocalOnlyCount", preview.uploadedLocalOnlyCount)
            put("records", JSONArray().apply {
                for (r in preview.localOnlyRecords) {
                    put(JSONObject().apply {
                        put("table", r.table)
                        put("id", r.id)
                        put("labelAr", r.labelAr)
                        put("summaryAr", r.summaryAr)
                        put("isPendingOutbox", r.isPendingOutbox)
                        put("data", runCatching { JSONObject(r.rawJson) }.getOrElse { r.rawJson })
                    })
                }
            })
        }
        file.writeText(root.toString(2), Charsets.UTF_8)
        check(file.exists() && file.length() > 0L) { "FAILED_TO_EXPORT_LOCAL_ONLY_REPORT" }
        return file
    }
}
