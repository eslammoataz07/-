package com.example.cloud

import com.example.data.local.AppDatabase
import com.example.util.UnitPolicy
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * خيارات المدير عند وجود نفس السجل (نفس الـ ID) على أكثر من جهاز بقيم مختلفة.
 */
enum class MergeConflictChoice {
    /** عدم تعديل السجل تلقائياً (الافتراضي دائماً). */
    SKIP,
    /** اعتماد النسخة المحلية وإرسالها للأجهزة الأخرى. */
    KEEP_LOCAL,
    /** اعتماد نسخة الجهاز الآخر من Drive وتطبيقها محلياً. */
    USE_REMOTE
}

/**
 * مدخل واحد داخل قائمة بصمات السجلات المتزامنة (`manifest_<deviceId>.msync`).
 */
data class ManifestRecordEntry(
    val hash: String,
    val updatedAt: Long,
    val summaryAr: String,
    val status: String? = null,
    val hasSaleId: Boolean = false
)

/**
 * طلب دمج يرفعه المدير على Drive (`merge_request.msync`) كي يرفع كل جهاز قائمته مرة واحدة عند مزامنته القادمة.
 */
data class MergeManifestRequest(
    val requestId: String,
    val requestedByDeviceId: String,
    val requestedByDeviceName: String,
    val requestedAt: Long
)

/**
 * حالة حداثة قائمة جهاز آخر مقارنةً بطلب الدمج الحالي والحد الزمني المسموح به.
 */
data class PeerManifestStatus(
    val deviceId: String,
    val deviceName: String,
    val generatedAt: Long,
    val requestId: String? = null,
    val hasManifest: Boolean,
    val isFresh: Boolean,
    val staleReasonAr: String? = null
)

/**
 * قائمة IDs وبصمات المحتوى لجميع السجلات المتزامنة على جهاز معيّن، بالإضافة إلى `sync_tombstones`.
 * تُحفظ مشفّرة على Google Drive في ملف مستقل `manifest_<deviceId>.msync` وتُرفع فقط استجابةً لطلب دمج أو معاينة.
 */
data class RecordManifest(
    val deviceId: String,
    val deviceName: String,
    val generatedAt: Long,
    val recordsByTable: Map<String, Map<String, ManifestRecordEntry>>,
    val tombstones: Set<String>,
    val requestId: String? = null
)

data class TableMergeCounts(
    val tableName: String,
    val labelAr: String,
    val missingOnPeersCount: Int,
    val missingOnLocalCount: Int,
    val skippedTombstonedCount: Int,
    val conflictCount: Int
)

data class RecordMergeConflict(
    val tableName: String,
    val entityId: String,
    val labelAr: String,
    val localSummaryAr: String,
    val remoteSummaryAr: String,
    val remoteDeviceId: String,
    val remoteDeviceName: String,
    val localUpdatedAt: Long,
    val remoteUpdatedAt: Long,
    val supportsKeepLocal: Boolean = true
) {
    val key: String get() = "$tableName:$entityId"
}

data class MissingRecordMergePreview(
    val myDeviceId: String,
    val peerCount: Int,
    val tableCounts: List<TableMergeCounts>,
    val missingOnPeersByTable: Map<String, Set<String>>,
    val missingOnLocalByTable: Map<String, Set<String>>,
    val skippedTombstonedKeys: Set<String>,
    val conflicts: List<RecordMergeConflict>,
    val generatedAt: Long,
    val activeMergeRequest: MergeManifestRequest? = null,
    val peerManifestStatuses: List<PeerManifestStatus> = emptyList(),
    val maxManifestAgeMs: Long = MissingRecordMergeHelper.DEFAULT_MAX_MANIFEST_AGE_MS
) {
    val totalMissingOnPeers: Int get() = missingOnPeersByTable.values.sumOf { it.size }
    val totalMissingOnLocal: Int get() = missingOnLocalByTable.values.sumOf { it.size }
    val totalSkippedTombstoned: Int get() = skippedTombstonedKeys.size
    val totalConflicts: Int get() = conflicts.size
    val hasStaleOrMissingPeerManifests: Boolean
        get() = peerManifestStatuses.any { !it.isFresh }
    val canExecuteMerge: Boolean
        get() = peerCount > 0 && !hasStaleOrMissingPeerManifests
}

data class MissingRecordMergeResult(
    val enqueuedBundleRows: Int,
    val missingRecordsSent: Int,
    val skippedTombstonedCount: Int,
    val conflictsKeptLocal: Int,
    val conflictsAdoptedRemote: Int,
    val conflictsSkipped: Int,
    val pulledAfterSync: Int,
    val safetyBackupPath: String?,
    val recomputationOk: Boolean
)

/**
 * مساعد نقي لبناء وتحليل ومقارنة قوائم السجلات المتزامنة (`manifest_<deviceId>.msync`)،
 * وجمع حزمة العملية الكاملة (العملية + أصنافها + قيودها + أحداثها) لإعادة إرسالها عبر `sync_outbox`.
 */
object MissingRecordMergeHelper {

    /** الجداول المشمولة في المقارنة ودمج السجلات الناقصة (بترتيب منطقي للعرض والإرسال). */
    val MANIFEST_TABLES: List<Pair<String, String>> = listOf(
        SyncTableRegistry.TABLE_CUSTOMERS to "العملاء",
        SyncTableRegistry.TABLE_PRODUCTS to "المنتجات والأصناف",
        SyncTableRegistry.TABLE_ORDERS to "الطلبات الأونلاين",
        SyncTableRegistry.TABLE_SALES to "فواتير المبيعات",
        SyncTableRegistry.TABLE_RETURNS to "المرتجعات",
        SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS to "القيود المالية",
        SyncTableRegistry.TABLE_CUSTOMER_LEDGER to "كشف حساب العملاء",
        SyncTableRegistry.TABLE_SUPPLIER_LEDGER to "كشف حساب الموردين",
        SyncTableRegistry.TABLE_STOCK_MOVEMENTS to "حركات المخزون",
        SyncTableRegistry.TABLE_EXPENSES to "المصروفات",
        SyncTableRegistry.TABLE_INCOMES to "الإيرادات"
    )

    const val DEFAULT_MAX_MANIFEST_AGE_MS: Long = 60L * 60L * 1000L

    /** الجداول التي يقبل فيها الجهاز الآخر استبدال السجل الحالي بنسخة أحدث عبر المزامنة الطبيعية. */
    val KEEP_LOCAL_ALWAYS_SUPPORTED_TABLES: Set<String> = setOf(
        SyncTableRegistry.TABLE_CUSTOMERS,
        SyncTableRegistry.TABLE_PRODUCTS
    )

    val MANIFEST_TABLE_NAMES: Set<String> = MANIFEST_TABLES.map { it.first }.toSet()

    /**
     * يحدد بدقة إن كان خيار «احتفظ بالمحلي» سيُطبَّق فعلاً على الجهاز الآخر عند المزامنة أم لا.
     * - جداول البيانات الأساسية (`customers`, `products`): مدعومة دائماً عبر LWW (`updatedAt`).
     * - `orders`: مدعومة فقط إذا لم تكن النسخة المحلية ستُخفض الحالة من غير `NEW` إلى `NEW` أو تمسح `saleId`.
     * - باقي الجداول التشغيلية (Append-Only): غير مدعومة فلا يُعرض الخيار.
     */
    fun supportsKeepLocalForConflict(
        tableName: String,
        localEntry: ManifestRecordEntry?,
        remoteEntry: ManifestRecordEntry?
    ): Boolean {
        if (tableName in KEEP_LOCAL_ALWAYS_SUPPORTED_TABLES) return true
        if (tableName == SyncTableRegistry.TABLE_ORDERS) {
            val localStatus = localEntry?.status
            val remoteStatus = remoteEntry?.status
            if (localStatus == null || remoteStatus == null) return false
            val wouldDowngradeStatus = remoteStatus != "NEW" && localStatus == "NEW"
            val wouldClearSale = remoteEntry.hasSaleId && !localEntry.hasSaleId
            return !wouldDowngradeStatus && !wouldClearSale
        }
        return false
    }

    fun encodeMergeManifestRequestBytes(request: MergeManifestRequest): ByteArray =
        JSONObject().apply {
            put("v", 1)
            put("requestId", request.requestId)
            put("requestedByDeviceId", request.requestedByDeviceId)
            put("requestedByDeviceName", request.requestedByDeviceName)
            put("requestedAt", request.requestedAt)
        }.toString().toByteArray(Charsets.UTF_8)

    fun decodeMergeManifestRequestBytes(bytes: ByteArray): MergeManifestRequest {
        val obj = JSONObject(String(bytes, Charsets.UTF_8))
        return MergeManifestRequest(
            requestId = obj.getString("requestId"),
            requestedByDeviceId = obj.optString("requestedByDeviceId", ""),
            requestedByDeviceName = obj.optString("requestedByDeviceName", ""),
            requestedAt = obj.optLong("requestedAt", 0L)
        )
    }

    private val VOLATILE_HASH_FIELDS: Set<String> = setOf(
        "updatedAt",
        "deviceId",
        "hlc",
        "currentStock",
        "balance",
        "phoneNormalized",
        "imageUri",
        "remainingStockAfter",
        "runningBalance",
        "printedCount",
        "lastPrintedAt",
        "receiptUri"
    )

    fun tombstoneKey(tableName: String, entityId: String): String = "$tableName:$entityId"

    fun tableLabelAr(tableName: String): String =
        MANIFEST_TABLES.firstOrNull { it.first == tableName }?.second
            ?: SyncTableRegistry.BY_TABLE_NAME[tableName]?.labelAr
            ?: tableName

    /**
     * يحسب بصمة SHA-256 مختصرة (16 حرفاً) لصف JSON بعد إزالة الحقول المشتقة/المتغيرة وترتيب المفاتيح.
     */
    fun computeCanonicalRowHash(tableName: String, payload: JSONObject): String {
        val excluded = (SyncTableRegistry.BY_TABLE_NAME[tableName]?.excludedColumns ?: emptySet()) + VOLATILE_HASH_FIELDS
        val normalized = normalizeJsonForHash(payload, excluded)
        return SyncCrypto.sha256Hex(normalized.toByteArray(Charsets.UTF_8)).take(16)
    }

    private fun normalizeJsonForHash(obj: JSONObject, excludedTopLevel: Set<String>): String {
        val sb = StringBuilder()
        sb.append('{')
        val keys = obj.keys().asSequence().filter { it !in excludedTopLevel }.sorted().toList()
        keys.forEachIndexed { idx, key ->
            if (idx > 0) sb.append(',')
            sb.append(JSONObject.quote(key)).append(':')
            appendNormalizedValue(sb, obj.opt(key))
        }
        sb.append('}')
        return sb.toString()
    }

    private fun appendNormalizedValue(sb: StringBuilder, value: Any?) {
        when (value) {
            null, JSONObject.NULL -> sb.append("null")
            is Boolean -> sb.append(value)
            is Number -> {
                val d = value.toDouble()
                val rounded = if (abs(d - d.toLong()) < 1e-9) {
                    d.toLong().toString()
                } else {
                    String.format(java.util.Locale.US, "%.3f", d).trimEnd('0').trimEnd('.')
                }
                sb.append(rounded)
            }
            is String -> sb.append(JSONObject.quote(value))
            is JSONObject -> sb.append(normalizeJsonForHash(value, emptySet()))
            is JSONArray -> {
                sb.append('[')
                for (i in 0 until value.length()) {
                    if (i > 0) sb.append(',')
                    appendNormalizedValue(sb, value.opt(i))
                }
                sb.append(']')
            }
            else -> sb.append(JSONObject.quote(value.toString()))
        }
    }

    /**
     * ينشئ وصفاً عربياً مختصراً للسجل لعرضه في نافذة تعارض القيم أمام المدير.
     */
    fun buildSummaryAr(tableName: String, payload: JSONObject): String {
        return when (tableName) {
            SyncTableRegistry.TABLE_ORDERS -> {
                val num = payload.optLong("orderNumber", 0L)
                val status = payload.optString("status", "")
                val payStatus = payload.optString("paymentStatus", "")
                val total = round2Str(payload.optDouble("finalAmount", 0.0))
                val deposit = round2Str(payload.optDouble("depositAmount", 0.0))
                "طلب #$num | الحالة: $status | الدفع: $payStatus | الإجمالي: $total | العربون: $deposit"
            }
            SyncTableRegistry.TABLE_SALES -> {
                val num = payload.optLong("invoiceNumber", 0L)
                val total = round2Str(payload.optDouble("finalAmount", 0.0))
                val method = payload.optString("paymentMethod", "")
                "فاتورة #$num | الإجمالي: $total | الطريقة: $method"
            }
            SyncTableRegistry.TABLE_RETURNS -> {
                val total = round2Str(payload.optDouble("totalAmount", 0.0))
                val reason = payload.optString("reason", "")
                "مرتجع | الإجمالي: $total" + if (reason.isNotBlank()) " | $reason" else ""
            }
            SyncTableRegistry.TABLE_CUSTOMERS -> {
                val name = payload.optString("name", "")
                val phone = payload.optString("phone", "")
                "عميل: $name" + if (phone.isNotBlank()) " ($phone)" else ""
            }
            SyncTableRegistry.TABLE_PRODUCTS -> {
                val name = payload.optString("name", "")
                val price = round2Str(payload.optDouble("sellPrice", 0.0))
                val cost = round2Str(payload.optDouble("buyPrice", 0.0))
                "صنف: $name | بيع: $price | تكلفة: $cost"
            }
            SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS -> {
                val type = payload.optString("type", "")
                val amount = round2Str(payload.optDouble("amount", 0.0))
                "قيد مالي: $type | المبلغ: $amount"
            }
            SyncTableRegistry.TABLE_CUSTOMER_LEDGER -> {
                val type = payload.optString("type", "")
                val debit = round2Str(payload.optDouble("debit", 0.0))
                val credit = round2Str(payload.optDouble("credit", 0.0))
                "كشف عميل: $type | مدين: $debit | دائن: $credit"
            }
            SyncTableRegistry.TABLE_SUPPLIER_LEDGER -> {
                val type = payload.optString("type", "")
                val debit = round2Str(payload.optDouble("debit", 0.0))
                val credit = round2Str(payload.optDouble("credit", 0.0))
                "كشف مورد: $type | مدين: $debit | دائن: $credit"
            }
            SyncTableRegistry.TABLE_STOCK_MOVEMENTS -> {
                val type = payload.optString("type", "")
                val qty = UnitPolicy.roundQty(payload.optDouble("quantityChange", 0.0))
                "حركة مخزون: $type | الكمية: $qty"
            }
            SyncTableRegistry.TABLE_EXPENSES -> {
                val title = payload.optString("title", "")
                val amount = round2Str(payload.optDouble("amount", 0.0))
                "مصروف: $title | $amount"
            }
            SyncTableRegistry.TABLE_INCOMES -> {
                val title = payload.optString("title", "")
                val amount = round2Str(payload.optDouble("amount", 0.0))
                "إيراد: $title | $amount"
            }
            else -> payload.optString("name", payload.optString("id", ""))
        }
    }

    private fun round2Str(v: Double): String {
        val r = kotlin.math.round(v * 100.0) / 100.0
        return if (abs(r - r.toLong()) < 1e-6) r.toLong().toString() else String.format(java.util.Locale.US, "%.2f", r)
    }

    /**
     * بصمة محتوى القائمة بدون `generatedAt` لتفادي إعادة رفع الملف دون أي تغيير فعلي.
     */
    fun computeManifestSignature(manifest: RecordManifest): String {
        val canonical = manifest.copy(generatedAt = 0L)
        return SyncCrypto.sha256Hex(encodeRecordManifestBytes(canonical))
    }

    fun encodeRecordManifestBytes(manifest: RecordManifest): ByteArray {
        val root = JSONObject().apply {
            put("v", 1)
            put("deviceId", manifest.deviceId)
            put("deviceName", manifest.deviceName)
            put("generatedAt", manifest.generatedAt)
            if (!manifest.requestId.isNullOrBlank()) put("requestId", manifest.requestId)
            val tablesObj = JSONObject()
            for (tableName in manifest.recordsByTable.keys.sorted()) {
                val entries = manifest.recordsByTable[tableName].orEmpty()
                val tblObj = JSONObject()
                for (id in entries.keys.sorted()) {
                    val e = entries[id] ?: continue
                    tblObj.put(
                        id,
                        JSONObject().apply {
                            put("h", e.hash)
                            put("u", e.updatedAt)
                            put("s", e.summaryAr)
                            if (!e.status.isNullOrBlank()) put("st", e.status)
                            if (e.hasSaleId) put("hs", true)
                        }
                    )
                }
                tablesObj.put(tableName, tblObj)
            }
            put("tables", tablesObj)
            val tombsArr = JSONArray()
            for (t in manifest.tombstones.sorted()) {
                tombsArr.put(t)
            }
            put("tombstones", tombsArr)
        }
        return root.toString().toByteArray(Charsets.UTF_8)
    }

    fun decodeRecordManifestBytes(bytes: ByteArray): RecordManifest {
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        val recordsByTable = LinkedHashMap<String, Map<String, ManifestRecordEntry>>()
        val tablesObj = root.optJSONObject("tables")
        if (tablesObj != null) {
            val tableKeys = tablesObj.keys()
            while (tableKeys.hasNext()) {
                val tableName = tableKeys.next()
                val tblObj = tablesObj.optJSONObject(tableName) ?: continue
                val map = LinkedHashMap<String, ManifestRecordEntry>()
                val idKeys = tblObj.keys()
                while (idKeys.hasNext()) {
                    val id = idKeys.next()
                    val entryObj = tblObj.optJSONObject(id) ?: continue
                    map[id] = ManifestRecordEntry(
                        hash = entryObj.optString("h", ""),
                        updatedAt = entryObj.optLong("u", 0L),
                        summaryAr = entryObj.optString("s", ""),
                        status = entryObj.optString("st", "").takeIf { it.isNotBlank() },
                        hasSaleId = entryObj.optBoolean("hs", false)
                    )
                }
                recordsByTable[tableName] = map
            }
        }
        val tombstones = LinkedHashSet<String>()
        val tombsArr = root.optJSONArray("tombstones")
        if (tombsArr != null) {
            for (i in 0 until tombsArr.length()) {
                val key = tombsArr.optString(i, "")
                if (key.isNotBlank()) tombstones.add(key)
            }
        }
        return RecordManifest(
            deviceId = root.optString("deviceId", ""),
            deviceName = root.optString("deviceName", ""),
            generatedAt = root.optLong("generatedAt", 0L),
            recordsByTable = recordsByTable,
            tombstones = tombstones,
            requestId = root.optString("requestId", "").takeIf { it.isNotBlank() }
        )
    }

    /**
     * يقيّم حداثة قوائم الأجهزة النشطة الأخرى مقارنةً بطلب الدمج الحالي والحد الزمني المسموح به.
     */
    fun evaluatePeerManifestStatuses(
        activePeers: List<Pair<String, String>>,
        peerManifests: List<RecordManifest>,
        activeMergeRequest: MergeManifestRequest?,
        nowMs: Long,
        maxManifestAgeMs: Long = DEFAULT_MAX_MANIFEST_AGE_MS
    ): List<PeerManifestStatus> {
        val manifestById = peerManifests.associateBy { it.deviceId }
        val allPeers = LinkedHashMap<String, String>()
        for ((devId, devName) in activePeers) {
            if (devId.isNotBlank()) allPeers[devId] = devName.ifBlank { devId }
        }
        for (m in peerManifests) {
            if (m.deviceId.isNotBlank() && !allPeers.containsKey(m.deviceId)) {
                allPeers[m.deviceId] = m.deviceName.ifBlank { m.deviceId }
            }
        }
        return allPeers.entries.map { (devId, devName) ->
            val m = manifestById[devId]
            if (m == null) {
                PeerManifestStatus(
                    deviceId = devId,
                    deviceName = devName,
                    generatedAt = 0L,
                    requestId = null,
                    hasManifest = false,
                    isFresh = false,
                    staleReasonAr = "لم يرفع الجهاز قائمته بعد — نفّذ مزامنة عليه أولاً"
                )
            } else {
                val requestMismatch = activeMergeRequest != null && m.requestId != activeMergeRequest.requestId
                val ageExpired = m.generatedAt <= 0L || (nowMs - m.generatedAt) > maxManifestAgeMs
                val reason = when {
                    requestMismatch -> "قائمة قديمة (قبل طلب الدمج الحالي)"
                    ageExpired -> "قائمة قديمة (تجاوزت المدة المسموح بها)"
                    else -> null
                }
                PeerManifestStatus(
                    deviceId = devId,
                    deviceName = m.deviceName.ifBlank { devName },
                    generatedAt = m.generatedAt,
                    requestId = m.requestId,
                    hasManifest = true,
                    isFresh = reason == null,
                    staleReasonAr = reason
                )
            }
        }
    }

    /**
     * مقارنة قائمة الجهاز المحلي بقوائم الأجهزة الأخرى:
     * - أي سجل موجود في `sync_tombstones` على أي جهاز يُستثنى تماماً ولا يُعاد إحياؤه.
     * - أي سجل موجود محلياً وناقص على أي جهاز آخر → يُضاف للإرسال عبر `sync_outbox`.
     * - أي سجل موجود على جهاز آخر وناقص محلياً → يُحسب في المعاينة (ناقص عندي).
     * - أي سجل موجود على الطرفين ببصمتين مختلفتين → يُضاف لقائمة التعارضات ليقرر المدير.
     */
    fun computeMergePreview(
        localManifest: RecordManifest,
        peerManifests: List<RecordManifest>,
        localTombstones: Set<String> = localManifest.tombstones,
        activeMergeRequest: MergeManifestRequest? = null,
        peerManifestStatuses: List<PeerManifestStatus> = emptyList(),
        maxManifestAgeMs: Long = DEFAULT_MAX_MANIFEST_AGE_MS
    ): MissingRecordMergePreview {
        val allTombstones = LinkedHashSet<String>()
        allTombstones.addAll(localTombstones)
        allTombstones.addAll(localManifest.tombstones)
        for (peer in peerManifests) {
            allTombstones.addAll(peer.tombstones)
        }

        val missingOnPeersByTable = LinkedHashMap<String, MutableSet<String>>()
        val missingOnLocalByTable = LinkedHashMap<String, MutableSet<String>>()
        val skippedTombstonedKeys = LinkedHashSet<String>()
        val conflictsByKey = LinkedHashMap<String, RecordMergeConflict>()
        val tableCounts = ArrayList<TableMergeCounts>(MANIFEST_TABLES.size)

        for ((tableName, labelAr) in MANIFEST_TABLES) {
            val localRows = localManifest.recordsByTable[tableName].orEmpty()
            val sendSet = LinkedHashSet<String>()
            val receiveSet = LinkedHashSet<String>()
            val tableSkippedTombs = LinkedHashSet<String>()
            var tableConflicts = 0

            // 1) Local records missing on at least one peer (skip tombstoned!)
            for ((id, _) in localRows) {
                val tKey = tombstoneKey(tableName, id)
                if (tKey in allTombstones) {
                    tableSkippedTombs.add(tKey)
                    skippedTombstonedKeys.add(tKey)
                    continue
                }
                val missingOnAnyPeer = peerManifests.any { peer ->
                    !peer.recordsByTable[tableName].orEmpty().containsKey(id)
                }
                if (missingOnAnyPeer) {
                    sendSet.add(id)
                }
            }

            // 2) Peer records missing locally OR conflicting in canonical value hash
            for (peer in peerManifests) {
                val peerRows = peer.recordsByTable[tableName].orEmpty()
                for ((id, remoteEntry) in peerRows) {
                    val tKey = tombstoneKey(tableName, id)
                    if (tKey in allTombstones) {
                        tableSkippedTombs.add(tKey)
                        skippedTombstonedKeys.add(tKey)
                        continue
                    }
                    val localEntry = localRows[id]
                    if (localEntry == null) {
                        receiveSet.add(id)
                    } else if (localEntry.hash.isNotBlank() &&
                        remoteEntry.hash.isNotBlank() &&
                        localEntry.hash != remoteEntry.hash
                    ) {
                        if (!conflictsByKey.containsKey(tKey)) {
                            conflictsByKey[tKey] = RecordMergeConflict(
                                tableName = tableName,
                                entityId = id,
                                labelAr = labelAr,
                                localSummaryAr = localEntry.summaryAr.ifBlank { id },
                                remoteSummaryAr = remoteEntry.summaryAr.ifBlank { id },
                                remoteDeviceId = peer.deviceId,
                                remoteDeviceName = peer.deviceName.ifBlank { peer.deviceId },
                                localUpdatedAt = localEntry.updatedAt,
                                remoteUpdatedAt = remoteEntry.updatedAt,
                                supportsKeepLocal = supportsKeepLocalForConflict(tableName, localEntry, remoteEntry)
                            )
                            tableConflicts++
                        }
                    }
                }
            }

            if (sendSet.isNotEmpty()) missingOnPeersByTable[tableName] = sendSet
            if (receiveSet.isNotEmpty()) missingOnLocalByTable[tableName] = receiveSet
            tableCounts.add(
                TableMergeCounts(
                    tableName = tableName,
                    labelAr = labelAr,
                    missingOnPeersCount = sendSet.size,
                    missingOnLocalCount = receiveSet.size,
                    skippedTombstonedCount = tableSkippedTombs.size,
                    conflictCount = tableConflicts
                )
            )
        }

        return MissingRecordMergePreview(
            myDeviceId = localManifest.deviceId,
            peerCount = peerManifests.size,
            tableCounts = tableCounts,
            missingOnPeersByTable = missingOnPeersByTable,
            missingOnLocalByTable = missingOnLocalByTable,
            skippedTombstonedKeys = skippedTombstonedKeys,
            conflicts = conflictsByKey.values.toList(),
            generatedAt = localManifest.generatedAt,
            activeMergeRequest = activeMergeRequest,
            peerManifestStatuses = peerManifestStatuses,
            maxManifestAgeMs = maxManifestAgeMs
        )
    }

    /**
     * يجمع حزمة العملية الكاملة بترتيب المفاتيح الأجنبية (الرأس + الأصناف + الخامات + الشحنة + القيود المالية والمخزنية + الأحداث)
     * لإعادة إرسالها عبر `sync_outbox` بنفس الـ IDs الأصلية دون أي تكرار.
     */
    fun collectCompleteOperationBundle(
        db: AppDatabase,
        tableName: String,
        entityId: String
    ): List<Pair<String, String>> {
        val sqlDb = db.openHelper.readableDatabase
        val out = LinkedHashSet<Pair<String, String>>()

        fun queryIds(sql: String, args: Array<String>, targetTable: String) {
            sqlDb.query(sql, args).use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    if (!id.isNullOrBlank()) {
                        out.add(targetTable to id)
                    }
                }
            }
        }

        when (tableName) {
            SyncTableRegistry.TABLE_ORDERS -> {
                out.add(SyncTableRegistry.TABLE_ORDERS to entityId)
                queryIds("SELECT id FROM order_items WHERE orderId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_ORDER_ITEMS)
                queryIds("SELECT id FROM order_item_materials WHERE orderId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_ORDER_ITEM_MATERIALS)
                queryIds("SELECT id FROM order_shipments WHERE orderId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_ORDER_SHIPMENTS)
                queryIds(
                    "SELECT id FROM financial_transactions WHERE referenceId = ? OR id IN (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf(
                        entityId,
                        "tx_ord_dep_$entityId",
                        "tx_ord_dep_ref_$entityId",
                        "tx_ord_del_$entityId",
                        "tx_ord_del_rev_$entityId",
                        "tx_ord_del_rev_corr_$entityId",
                        "tx_ord_ship_$entityId",
                        "tx_ord_ship_rev_$entityId",
                        "tx_ord_ship_rev_corr_$entityId",
                        "tx_ord_ret_ship_$entityId",
                        "tx_ord_ret_ship_rev_$entityId",
                        "tx_ord_ret_ship_rev_corr_$entityId",
                        "tx_ord_dep_cr_$entityId"
                    ),
                    SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS
                )
                queryIds(
                    "SELECT id FROM customer_ledger WHERE refId = ? OR id IN (?, ?, ?, ?)",
                    arrayOf(
                        entityId,
                        "cl_ord_dep_cr_$entityId",
                        "cl_ord_del_$entityId",
                        "cl_ord_del_rev_$entityId",
                        "cl_ord_del_rev_corr_$entityId"
                    ),
                    SyncTableRegistry.TABLE_CUSTOMER_LEDGER
                )
                queryIds(
                    "SELECT id FROM expenses WHERE orderId = ? OR id IN (?, ?, ?, ?)",
                    arrayOf(
                        entityId,
                        "exp_ord_ship_$entityId",
                        "exp_ord_ship_rev_$entityId",
                        "exp_ord_ship_rev_corr_$entityId",
                        "exp_ord_ret_ship_$entityId"
                    ),
                    SyncTableRegistry.TABLE_EXPENSES
                )
                queryIds("SELECT id FROM sync_events WHERE targetId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_SYNC_EVENTS)
            }

            SyncTableRegistry.TABLE_SALES -> {
                out.add(SyncTableRegistry.TABLE_SALES to entityId)
                queryIds("SELECT id FROM sale_items WHERE saleId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_SALE_ITEMS)
                queryIds("SELECT id FROM sale_item_materials WHERE saleId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_SALE_ITEM_MATERIALS)
                queryIds("SELECT id FROM stock_movements WHERE referenceId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_STOCK_MOVEMENTS)
                queryIds("SELECT id FROM financial_transactions WHERE referenceId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS)
                queryIds("SELECT id FROM customer_ledger WHERE refId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_CUSTOMER_LEDGER)
                queryIds("SELECT id FROM sync_events WHERE targetId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_SYNC_EVENTS)
            }

            SyncTableRegistry.TABLE_RETURNS -> {
                out.add(SyncTableRegistry.TABLE_RETURNS to entityId)
                queryIds("SELECT id FROM return_items WHERE returnId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_RETURN_ITEMS)
                queryIds("SELECT id FROM stock_movements WHERE referenceId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_STOCK_MOVEMENTS)
                queryIds("SELECT id FROM financial_transactions WHERE referenceId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS)
                queryIds("SELECT id FROM customer_ledger WHERE refId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_CUSTOMER_LEDGER)
                queryIds("SELECT id FROM supplier_ledger WHERE refId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_SUPPLIER_LEDGER)
                queryIds("SELECT id FROM sync_events WHERE targetId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_SYNC_EVENTS)
            }

            SyncTableRegistry.TABLE_PRODUCTS -> {
                out.add(SyncTableRegistry.TABLE_PRODUCTS to entityId)
                queryIds("SELECT id FROM service_recipe_items WHERE serviceId = ?", arrayOf(entityId), SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS)
            }

            else -> {
                out.add(tableName to entityId)
            }
        }

        return out.toList()
    }
}
