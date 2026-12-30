package com.example.cloud

import org.json.JSONArray
import org.json.JSONObject

/**
 * سطر واحد داخل ملف سجل `log_<deviceId>_<seq>.msync` أو لقطة `snapshot_<time>.msync` (JSON Lines).
 */
data class SyncLogLine(
    val table: String,
    val id: String,
    val op: String, // "UPSERT" | "DELETE" | "EVENT"
    val hlc: String,
    val deviceId: String,
    val updatedAt: Long,
    val payload: JSONObject? = null,
    val originHlc: String? = null,
    val actorUserId: String? = null
) {
    fun toJsonLine(): String = JSONObject().apply {
        put("t", table)
        put("id", id)
        put("op", op)
        put("hlc", hlc)
        put("dev", deviceId)
        put("ts", updatedAt)
        if (payload != null) put("p", payload)
        if (!originHlc.isNullOrBlank()) put("ohlc", originHlc)
        if (!actorUserId.isNullOrBlank()) put("uid", actorUserId)
    }.toString()

    companion object {
        fun fromJsonLine(line: String): SyncLogLine? {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return null
            val obj = JSONObject(trimmed)
            return SyncLogLine(
                table = obj.getString("t"),
                id = obj.getString("id"),
                op = obj.optString("op", "UPSERT"),
                hlc = obj.optString("hlc", ""),
                deviceId = obj.optString("dev", ""),
                updatedAt = obj.optLong("ts", 0L),
                payload = obj.optJSONObject("p"),
                originHlc = obj.optString("ohlc", "").takeIf { it.isNotBlank() && it != "null" },
                actorUserId = obj.optString("uid", "").takeIf { it.isNotBlank() && it != "null" }
            )
        }
    }
}

/**
 * أسماء ملفات بروتوكول المزامنة (الإصدار 3 — أجهزة متساوية) على Google Drive (`appDataFolder`) ومحوّلات JSON الخاصة بها.
 */
object DriveProtocolCodec {

    const val MIME_JSON = "application/json"
    const val MIME_MSYNC = "application/octet-stream"

    const val STORE_META_FILE_NAME = "store_meta.json"
    const val LEGACY_JOIN_REQUEST_PREFIX = "join_request_"
    const val DEVICE_STATE_PREFIX = "device_"
    const val PARITY_FILE_PREFIX = "parity_"
    const val MANIFEST_FILE_PREFIX = "manifest_"
    const val MERGE_REQUEST_FILE_NAME = "merge_request.msync"
    const val LOG_SEGMENT_PREFIX = "log_"
    const val SNAPSHOT_PREFIX = "snapshot_"
    const val MEDIA_FILE_PREFIX = "media_"
    const val THUMB_FILE_PREFIX = "thumb_"

    fun deviceStateFileName(deviceId: String): String = "$DEVICE_STATE_PREFIX$deviceId.json"

    fun parityFileName(deviceId: String): String = "$PARITY_FILE_PREFIX$deviceId.msync"

    fun manifestFileName(deviceId: String): String = "$MANIFEST_FILE_PREFIX$deviceId.msync"

    fun logSegmentFileName(deviceId: String, seq: Long): String =
        "${LOG_SEGMENT_PREFIX}${deviceId}_${seq.toString().padStart(8, '0')}.msync"

    fun snapshotFileName(timestampMs: Long): String = "${SNAPSHOT_PREFIX}${timestampMs}.msync"

    fun mediaFileName(contentHash: String): String = "$MEDIA_FILE_PREFIX$contentHash"

    fun thumbFileName(thumbHash: String): String = "$THUMB_FILE_PREFIX$thumbHash"

    fun isMediaBlobFile(fileName: String): Boolean =
        fileName.startsWith(MEDIA_FILE_PREFIX) || fileName.startsWith(THUMB_FILE_PREFIX)

    fun parseMediaHash(fileName: String): String? {
        if (!fileName.startsWith(MEDIA_FILE_PREFIX)) return null
        val h = fileName.removePrefix(MEDIA_FILE_PREFIX)
        return h.takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' } }?.lowercase()
    }

    fun parseThumbHash(fileName: String): String? {
        if (!fileName.startsWith(THUMB_FILE_PREFIX)) return null
        val h = fileName.removePrefix(THUMB_FILE_PREFIX)
        return h.takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' } }?.lowercase()
    }

    data class ParsedSegmentName(
        val deviceId: String,
        val seq: Long
    )

    /**
     * يحلل اسم ملف سجل `log_<deviceId>_<seq>.msync` بأمان (حتى لو احتوى deviceId على شرطة سفلية).
     */
    fun parseLogSegmentName(fileName: String): ParsedSegmentName? {
        if (!fileName.startsWith(LOG_SEGMENT_PREFIX) || !fileName.endsWith(".msync")) return null
        val body = fileName.removePrefix(LOG_SEGMENT_PREFIX).removeSuffix(".msync")
        val lastUnderscore = body.lastIndexOf('_')
        if (lastUnderscore <= 0 || lastUnderscore >= body.length - 1) return null
        val deviceId = body.substring(0, lastUnderscore)
        val seq = body.substring(lastUnderscore + 1).toLongOrNull() ?: return null
        return ParsedSegmentName(deviceId = deviceId, seq = seq)
    }

    fun parseSnapshotTimestamp(fileName: String): Long? {
        if (!fileName.startsWith(SNAPSHOT_PREFIX) || !fileName.endsWith(".msync")) return null
        return fileName.removePrefix(SNAPSHOT_PREFIX).removeSuffix(".msync").toLongOrNull()
    }

    // --- store_meta.json ---
    fun encodeStoreMeta(meta: CloudStoreMeta): ByteArray {
        val arr = JSONArray()
        for (dev in meta.devices) {
            arr.put(
                JSONObject().apply {
                    put("deviceId", dev.deviceId)
                    put("name", dev.name)
                    put("deviceIndex", dev.deviceIndex)
                    put("appVersion", dev.appVersion)
                    put("appVersionCode", dev.appVersionCode)
                    put("dbVersion", dev.dbVersion)
                    put("protocolVersion", dev.protocolVersion)
                    put("registeredAt", dev.registeredAt)
                    put("lastSeenAt", dev.lastSeenAt)
                }
            )
        }
        val root = JSONObject().apply {
            put("storeId", meta.storeId)
            put("name", meta.name)
            put("createdAt", meta.createdAt)
            put("protocolVersion", meta.protocolVersion)
            put("schemaVersion", meta.schemaVersion)
            put("bootstrapCompleted", meta.bootstrapCompleted)
            put("devices", arr)
            put("encryptionSaltB64", meta.encryptionSaltB64)
            put("encryptionVerifierB64", meta.encryptionVerifierB64)
            put("keyVersion", meta.keyVersion)
            put("latestSnapshotFileId", meta.latestSnapshotFileId ?: JSONObject.NULL)
            put("latestSnapshotTime", meta.latestSnapshotTime)
            put("latestSnapshotHlc", meta.latestSnapshotHlc ?: JSONObject.NULL)
            if (meta.snapshotSeqByDevice.isNotEmpty()) {
                val snapSeqObj = JSONObject()
                meta.snapshotSeqByDevice.forEach { (devId, seq) ->
                    snapSeqObj.put(devId, seq)
                }
                put("snapshotSeqByDevice", snapSeqObj)
            }
            val removedObj = JSONObject()
            meta.removedDevices.forEach { (devId, removedAt) ->
                removedObj.put(devId, removedAt)
            }
            put("removedDevices", removedObj)
            if (meta.referenceEpoch > 0L) {
                put("referenceEpoch", meta.referenceEpoch)
                put("referenceDeviceId", meta.referenceDeviceId ?: JSONObject.NULL)
                put("referenceDeviceName", meta.referenceDeviceName ?: JSONObject.NULL)
                put("referenceAt", meta.referenceAt)
                put("referenceSnapshotFileId", meta.referenceSnapshotFileId ?: JSONObject.NULL)
                if (meta.referenceSnapshotSeqByDevice.isNotEmpty()) {
                    val refSeqObj = JSONObject()
                    meta.referenceSnapshotSeqByDevice.forEach { (devId, seq) ->
                        refSeqObj.put(devId, seq)
                    }
                    put("referenceSnapshotSeqByDevice", refSeqObj)
                }
            }
        }
        return root.toString().toByteArray(Charsets.UTF_8)
    }

    fun decodeStoreMeta(bytes: ByteArray): CloudStoreMeta {
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        val schemaVersion = root.optInt("schemaVersion", 2)
        // Any legacy v1/v2 store_meta.json without explicit protocolVersion >= 3 will decode as legacy (< 3)
        val protocolVersion = if (root.has("protocolVersion")) {
            root.optInt("protocolVersion", 2)
        } else {
            minOf(schemaVersion, 2)
        }
        val arr = root.optJSONArray("devices") ?: root.optJSONArray("approvedDevices") ?: JSONArray()
        val devices = ArrayList<CloudDevice>(arr.length())
        for (i in 0 until arr.length()) {
            val d = arr.getJSONObject(i)
            val regAt = if (d.has("registeredAt")) d.optLong("registeredAt", 0L) else d.optLong("createdAt", 0L)
            devices.add(
                CloudDevice(
                    deviceId = d.getString("deviceId"),
                    name = d.optString("name", ""),
                    deviceIndex = d.optInt("deviceIndex", i),
                    appVersion = d.optString("appVersion", "1.0"),
                    appVersionCode = d.optInt("appVersionCode", 0),
                    dbVersion = d.optInt("dbVersion", 0),
                    protocolVersion = d.optInt("protocolVersion", protocolVersion),
                    registeredAt = regAt,
                    lastSeenAt = d.optLong("lastSeenAt", regAt)
                )
            )
        }
        return CloudStoreMeta(
            storeId = root.optString("storeId", ""),
            name = root.optString("name", "متجري"),
            createdAt = root.optLong("createdAt", 0L),
            protocolVersion = protocolVersion,
            schemaVersion = schemaVersion,
            bootstrapCompleted = root.optBoolean("bootstrapCompleted", true),
            devices = devices,
            encryptionSaltB64 = root.optString("encryptionSaltB64", ""),
            encryptionVerifierB64 = root.optString("encryptionVerifierB64", ""),
            keyVersion = root.optInt("keyVersion", 1),
            latestSnapshotFileId = root.optString("latestSnapshotFileId", "").takeIf { it.isNotBlank() && it != "null" },
            latestSnapshotTime = root.optLong("latestSnapshotTime", 0L),
            latestSnapshotHlc = root.optString("latestSnapshotHlc", "").takeIf { it.isNotBlank() && it != "null" },
            snapshotSeqByDevice = root.optJSONObject("snapshotSeqByDevice")?.let { obj ->
                val map = LinkedHashMap<String, Long>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k.isNotBlank()) map[k] = obj.optLong(k, 0L)
                }
                map
            } ?: emptyMap(),
            removedDevices = root.optJSONObject("removedDevices")?.let { obj ->
                val map = LinkedHashMap<String, Long>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k.isNotBlank()) map[k] = obj.optLong(k, 0L)
                }
                map
            } ?: emptyMap(),
            referenceEpoch = root.optLong("referenceEpoch", 0L),
            referenceDeviceId = root.optString("referenceDeviceId", "").takeIf { it.isNotBlank() && it != "null" },
            referenceDeviceName = root.optString("referenceDeviceName", "").takeIf { it.isNotBlank() && it != "null" },
            referenceAt = root.optLong("referenceAt", 0L),
            referenceSnapshotFileId = root.optString("referenceSnapshotFileId", "").takeIf { it.isNotBlank() && it != "null" },
            referenceSnapshotSeqByDevice = root.optJSONObject("referenceSnapshotSeqByDevice")?.let { obj ->
                val map = LinkedHashMap<String, Long>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k.isNotBlank()) map[k] = obj.optLong(k, 0L)
                }
                map
            } ?: emptyMap()
        )
    }

    // --- device_<deviceId>.json (يُشفَّر عبر SyncCrypto قبل الرفع!) ---
    fun encodeRemoteDeviceState(state: RemoteDeviceState): ByteArray {
        val appliedObj = JSONObject()
        state.lastAppliedSeqByDevice.forEach { (dev, seq) -> appliedObj.put(dev, seq) }
        return JSONObject().apply {
            put("deviceId", state.deviceId)
            put("deviceName", state.deviceName)
            put("deviceIndex", state.deviceIndex)
            put("appVersion", state.appVersion)
            put("appVersionCode", state.appVersionCode)
            put("dbVersion", state.dbVersion)
            put("protocolVersion", state.protocolVersion)
            put("registeredAt", state.registeredAt)
            put("lastAppliedSeqByDevice", appliedObj)
            put("lastUploadedSeq", state.lastUploadedSeq)
            put("lastSeenAt", state.lastSeenAt)
            put("keyVersion", state.keyVersion)
            put("pendingOutboxCount", state.pendingOutboxCount)
            if (state.oldestPendingOutboxAt > 0L) put("oldestPendingOutboxAt", state.oldestPendingOutboxAt)
            if (state.reconnectBaseSeq > 0L) put("reconnectBaseSeq", state.reconnectBaseSeq)
            if (state.adoptedReferenceEpoch > 0L) put("adoptedReferenceEpoch", state.adoptedReferenceEpoch)
            if (state.snapshotRequests.isNotEmpty()) {
                val reqObj = JSONObject()
                state.snapshotRequests.forEach { (devId, req) ->
                    reqObj.put(
                        devId,
                        JSONObject().apply {
                            put("targetDeviceId", req.targetDeviceId)
                            put("missingAfterSeq", req.missingAfterSeq)
                            put("observedSeq", req.observedSeq)
                            put("requestedAt", req.requestedAt)
                            if (req.requestSeq > 0L) put("requestSeq", req.requestSeq)
                            if (!req.baseSnapshotFileId.isNullOrBlank()) {
                                put("baseSnapshotFileId", req.baseSnapshotFileId)
                            }
                        }
                    )
                }
                put("snapshotRequests", reqObj)
            }
        }.toString().toByteArray(Charsets.UTF_8)
    }

    fun decodeRemoteDeviceState(bytes: ByteArray): RemoteDeviceState {
        val obj = JSONObject(String(bytes, Charsets.UTF_8))
        val appliedObj = obj.optJSONObject("lastAppliedSeqByDevice")
        val map = mutableMapOf<String, Long>()
        if (appliedObj != null) {
            val keys = appliedObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = appliedObj.optLong(k, 0L)
            }
        }
        val reqMap = LinkedHashMap<String, SnapshotRequestInfo>()
        obj.optJSONObject("snapshotRequests")?.let { reqObj ->
            val keys = reqObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val item = reqObj.optJSONObject(k) ?: continue
                val targetId = item.optString("targetDeviceId", k).ifBlank { k }
                reqMap[targetId] = SnapshotRequestInfo(
                    targetDeviceId = targetId,
                    missingAfterSeq = item.optLong("missingAfterSeq", 0L),
                    observedSeq = item.optLong("observedSeq", 0L),
                    requestedAt = item.optLong("requestedAt", 0L),
                    requestSeq = item.optLong("requestSeq", 0L),
                    baseSnapshotFileId = item.optString("baseSnapshotFileId", "").takeIf { it.isNotBlank() }
                )
            }
        }
        return RemoteDeviceState(
            deviceId = obj.getString("deviceId"),
            deviceName = obj.optString("deviceName", ""),
            deviceIndex = obj.optInt("deviceIndex", 0),
            appVersion = obj.optString("appVersion", "1.0"),
            appVersionCode = obj.optInt("appVersionCode", 0),
            dbVersion = obj.optInt("dbVersion", 0),
            protocolVersion = obj.optInt("protocolVersion", CloudStoreMeta.CURRENT_PROTOCOL_VERSION),
            registeredAt = obj.optLong("registeredAt", 0L),
            lastAppliedSeqByDevice = map,
            lastUploadedSeq = obj.optLong("lastUploadedSeq", 0L),
            lastSeenAt = obj.optLong("lastSeenAt", 0L),
            keyVersion = obj.optInt("keyVersion", 1),
            pendingOutboxCount = obj.optInt("pendingOutboxCount", 0),
            reconnectBaseSeq = obj.optLong("reconnectBaseSeq", 0L),
            paritySummary = obj.optJSONObject("paritySummary")?.let { decodeParitySummary(it) },
            oldestPendingOutboxAt = obj.optLong("oldestPendingOutboxAt", 0L),
            snapshotRequests = reqMap,
            adoptedReferenceEpoch = obj.optLong("adoptedReferenceEpoch", 0L)
        )
    }

    fun encodeParitySummaryBytes(summary: DeviceParitySummary): ByteArray =
        encodeParitySummary(summary).toString().toByteArray(Charsets.UTF_8)

    fun decodeParitySummaryBytes(bytes: ByteArray): DeviceParitySummary =
        decodeParitySummary(JSONObject(String(bytes, Charsets.UTF_8)))

    private fun encodeParitySummary(summary: DeviceParitySummary): JSONObject = JSONObject().apply {
        put("salesCount", summary.salesCount)
        put("salesTotal", summary.salesTotal)
        put("returnsCount", summary.returnsCount)
        put("returnsTotal", summary.returnsTotal)
        put("collectionsCount", summary.collectionsCount)
        put("collectionsTotal", summary.collectionsTotal)
        put("generatedAt", summary.generatedAt)
        put("productStocks", JSONArray().apply {
            summary.productStocks.forEach { e ->
                put(JSONObject().apply {
                    put("id", e.id)
                    put("name", e.name)
                    put("qty", e.qty)
                })
            }
        })
        put("customerBalances", JSONArray().apply {
            summary.customerBalances.forEach { e ->
                put(JSONObject().apply {
                    put("id", e.id)
                    put("name", e.name)
                    put("amount", e.amount)
                })
            }
        })
        put("accountBalances", JSONArray().apply {
            summary.accountBalances.forEach { e ->
                put(JSONObject().apply {
                    put("id", e.id)
                    put("name", e.name)
                    put("amount", e.amount)
                })
            }
        })
        if (summary.orders.isNotEmpty()) {
            put("orders", JSONArray().apply {
                summary.orders.forEach { o ->
                    put(JSONObject().apply {
                        put("id", o.id)
                        put("orderNumber", o.orderNumber)
                        put("customerId", o.customerId ?: JSONObject.NULL)
                        put("customerName", o.customerName)
                        put("status", o.status)
                        put("paymentStatus", o.paymentStatus)
                        put("paymentMethod", o.paymentMethod)
                        put("finalAmount", o.finalAmount)
                        put("depositAmount", o.depositAmount)
                        put("items", JSONArray().apply {
                            o.items.forEach { it ->
                                put(JSONObject().apply {
                                    put("productId", it.productId)
                                    put("quantity", it.quantity)
                                    put("unitPrice", it.unitPrice)
                                    put("discount", it.discount)
                                    put("subtotal", it.subtotal)
                                })
                            }
                        })
                    })
                }
            })
        }
        if (summary.customerLedgerEntries.isNotEmpty()) {
            put("customerLedgerEntries", JSONArray().apply {
                summary.customerLedgerEntries.forEach { l ->
                    put(JSONObject().apply {
                        put("id", l.id)
                        put("customerId", l.customerId)
                        put("type", l.type)
                        put("refId", l.refId ?: JSONObject.NULL)
                        put("refNumber", l.refNumber)
                        put("debit", l.debit)
                        put("credit", l.credit)
                        put("date", l.date)
                    })
                }
            })
        }
    }

    private fun decodeParitySummary(obj: JSONObject): DeviceParitySummary {
        val products = ArrayList<NamedQtyEntry>()
        obj.optJSONArray("productStocks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                products.add(
                    NamedQtyEntry(
                        id = e.optString("id", ""),
                        name = e.optString("name", ""),
                        qty = e.optDouble("qty", 0.0)
                    )
                )
            }
        }
        fun parseAmounts(key: String): List<NamedAmountEntry> {
            val out = ArrayList<NamedAmountEntry>()
            obj.optJSONArray(key)?.let { arr ->
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    out.add(
                        NamedAmountEntry(
                            id = e.optString("id", ""),
                            name = e.optString("name", ""),
                            amount = e.optDouble("amount", 0.0)
                        )
                    )
                }
            }
            return out
        }
        val orders = ArrayList<OrderParityEntry>()
        obj.optJSONArray("orders")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val items = ArrayList<OrderItemParityEntry>()
                o.optJSONArray("items")?.let { itemsArr ->
                    for (j in 0 until itemsArr.length()) {
                        val itObj = itemsArr.optJSONObject(j) ?: continue
                        items.add(
                            OrderItemParityEntry(
                                productId = itObj.optString("productId", ""),
                                quantity = itObj.optDouble("quantity", 0.0),
                                unitPrice = itObj.optDouble("unitPrice", 0.0),
                                discount = itObj.optDouble("discount", 0.0),
                                subtotal = itObj.optDouble("subtotal", 0.0)
                            )
                        )
                    }
                }
                orders.add(
                    OrderParityEntry(
                        id = o.optString("id", ""),
                        orderNumber = o.optLong("orderNumber", 0L),
                        customerId = o.optString("customerId", "").takeIf { it.isNotBlank() && it != "null" },
                        customerName = o.optString("customerName", ""),
                        status = o.optString("status", ""),
                        paymentStatus = o.optString("paymentStatus", ""),
                        paymentMethod = o.optString("paymentMethod", ""),
                        finalAmount = o.optDouble("finalAmount", 0.0),
                        depositAmount = o.optDouble("depositAmount", 0.0),
                        items = items
                    )
                )
            }
        }
        val ledgerEntries = ArrayList<CustomerLedgerParityEntry>()
        obj.optJSONArray("customerLedgerEntries")?.let { arr ->
            for (i in 0 until arr.length()) {
                val l = arr.optJSONObject(i) ?: continue
                ledgerEntries.add(
                    CustomerLedgerParityEntry(
                        id = l.optString("id", ""),
                        customerId = l.optString("customerId", ""),
                        type = l.optString("type", ""),
                        refId = l.optString("refId", "").takeIf { it.isNotBlank() && it != "null" },
                        refNumber = l.optString("refNumber", ""),
                        debit = l.optDouble("debit", 0.0),
                        credit = l.optDouble("credit", 0.0),
                        date = l.optLong("date", 0L)
                    )
                )
            }
        }
        return DeviceParitySummary(
            salesCount = obj.optInt("salesCount", 0),
            salesTotal = obj.optDouble("salesTotal", 0.0),
            returnsCount = obj.optInt("returnsCount", 0),
            returnsTotal = obj.optDouble("returnsTotal", 0.0),
            collectionsCount = obj.optInt("collectionsCount", 0),
            collectionsTotal = obj.optDouble("collectionsTotal", 0.0),
            productStocks = products,
            customerBalances = parseAmounts("customerBalances"),
            accountBalances = parseAmounts("accountBalances"),
            orders = orders,
            customerLedgerEntries = ledgerEntries,
            generatedAt = obj.optLong("generatedAt", 0L)
        )
    }
}
