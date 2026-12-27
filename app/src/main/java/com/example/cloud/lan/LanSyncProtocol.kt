package com.example.cloud.lan

import com.example.cloud.CloudStoreMeta
import com.example.cloud.SyncLogLine
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * جسر خفيف يربط SyncEngine (Google Drive) مع LanSyncCoordinator بدون إدخال أي منطق LAN داخل Drive.
 */
interface LanDriveSyncBridge {
    /**
     * يُستدعى مباشرةً قبل `pruneUploadedOutboxUpTo(maxSeq)` في SyncEngine حتى لا تضيع
     * التغييرات المحلية على الأجهزة الفرعية المتصلة عبر LAN.
     */
    suspend fun onLocalOutboxPushedToDrive(
        itemsWithLines: List<Pair<Long, SyncLogLine>>,
        maxOutboxSeq: Long
    )

    /**
     * يُستدعى بعد تطبيق مقطع قادم من Google Drive كي يُوزّعه الجهاز الرئيسي (Hub) على أجهزة LAN
     * بعلامة `driveRelayed = true` (لا يُعاد رفعه إلى Drive).
     */
    suspend fun onRemoteLinesPulledFromDrive(
        remoteDeviceId: String,
        segmentSeq: Long,
        lines: List<SyncLogLine>
    )

    /**
     * يجلب تغييرات الأجهزة الفرعية القادمة من LAN والتي لم تُرحَّل بعد إلى Google Drive.
     * يعمل على الجهاز الرئيسي (Hub) فقط.
     */
    suspend fun getPendingLanRelayLines(limit: Int = 500): LanRelayBatch

    /**
     * يعلّم تغييرات LAN المُرحَّلة إلى Google Drive بأنها رُفعت بنجاح.
     */
    suspend fun markLanRelayLinesUploaded(maxLanSeq: Long)
}

data class LanRelayBatch(
    val maxLanSeq: Long = 0L,
    val lines: List<SyncLogLine> = emptyList()
)

/**
 * واجهة نقل الطلبات من الجهاز الفرعي إلى الرئيسي (TLS فعلياً، ويمكن حقن نسخة اختبار لمحاكاة الانقطاع).
 */
interface LanClientTransport {
    @Throws(IOException::class)
    suspend fun send(request: LanRequest): LanResponse
}

enum class LanCommand(val wireName: String) {
    PAIR("PAIR"),
    SNAPSHOT("SNAPSHOT"),
    PUSH("PUSH"),
    PULL("PULL"),
    ACK("ACK"),
    STATUS("STATUS");

    companion object {
        fun fromWire(value: String): LanCommand? = entries.firstOrNull { it.wireName == value }
    }
}

data class LanRejectedSummary(
    val eventKey: String,
    val groupKey: String = "",
    val tableName: String,
    val entityId: String,
    val opType: String,
    val requiredPermission: String,
    val reasonAr: String,
    val userId: String? = null,
    val deviceRole: String = "",
    val itemCount: Int = 1,
    val itemsJson: String = "[]",
    val createdAt: Long = 0L
) {
    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("ek", eventKey)
        if (groupKey.isNotBlank()) put("gk", groupKey)
        put("t", tableName)
        put("id", entityId)
        put("op", opType)
        put("perm", requiredPermission)
        put("reason", reasonAr)
        if (!userId.isNullOrBlank()) put("uid", userId)
        if (deviceRole.isNotBlank()) put("role", deviceRole)
        put("cnt", itemCount)
        if (itemsJson.isNotBlank()) put("items", itemsJson)
        if (createdAt > 0L) put("ts", createdAt)
    }

    companion object {
        fun fromJsonObject(obj: JSONObject): LanRejectedSummary? {
            val ek = obj.optString("ek", "").trim()
            val t = obj.optString("t", "").trim()
            val id = obj.optString("id", "").trim()
            if (ek.isBlank() || t.isBlank() || id.isBlank()) return null
            return LanRejectedSummary(
                eventKey = ek,
                groupKey = obj.optString("gk", ""),
                tableName = t,
                entityId = id,
                opType = obj.optString("op", "UPSERT"),
                requiredPermission = obj.optString("perm", ""),
                reasonAr = obj.optString("reason", ""),
                userId = obj.optString("uid", "").takeIf { it.isNotBlank() && it != "null" },
                deviceRole = obj.optString("role", ""),
                itemCount = obj.optInt("cnt", 1).coerceAtLeast(1),
                itemsJson = obj.optString("items", "[]"),
                createdAt = obj.optLong("ts", 0L)
            )
        }
    }
}

data class LanRequest(
    val command: LanCommand,
    val deviceId: String,
    val deviceName: String = "",
    val authToken: String = "",
    val pairingToken: String = "",
    val actingUserId: String = "",
    val batchSeq: Long = 0L,
    val sinceHubSeq: Long = 0L,
    val ackedHubSeq: Long = 0L,
    val snapshotOffset: Int = 0,
    val maxItems: Int = DEFAULT_PULL_LIMIT,
    val items: List<LanLogItem> = emptyList(),
    val protocolVersion: Int = CloudStoreMeta.CURRENT_PROTOCOL_VERSION
) {
    fun toJson(): String = JSONObject().apply {
        put("cmd", command.wireName)
        put("devId", deviceId)
        put("protoVer", protocolVersion)
        if (deviceName.isNotBlank()) put("devName", deviceName)
        if (authToken.isNotBlank()) put("auth", authToken)
        if (pairingToken.isNotBlank()) put("pairTok", pairingToken)
        if (actingUserId.isNotBlank()) put("userId", actingUserId)
        if (batchSeq > 0L) put("batchSeq", batchSeq)
        if (sinceHubSeq > 0L) put("since", sinceHubSeq)
        if (ackedHubSeq > 0L) put("acked", ackedHubSeq)
        if (snapshotOffset > 0) put("snapOff", snapshotOffset)
        put("limit", maxItems)
        if (items.isNotEmpty()) {
            val arr = JSONArray()
            for (item in items) arr.put(item.toJsonObject())
            put("items", arr)
        }
    }.toString()

    companion object {
        const val DEFAULT_PULL_LIMIT = 500

        fun fromJson(raw: String): LanRequest? = runCatching {
            val obj = JSONObject(raw)
            val cmd = LanCommand.fromWire(obj.optString("cmd", "")) ?: return null
            val devId = obj.optString("devId", "").trim()
            if (devId.isBlank()) return null
            val itemsArr = obj.optJSONArray("items")
            val items = ArrayList<LanLogItem>(itemsArr?.length() ?: 0)
            if (itemsArr != null) {
                for (i in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.optJSONObject(i) ?: continue
                    LanLogItem.fromJsonObject(itemObj)?.let { items.add(it) }
                }
            }
            LanRequest(
                command = cmd,
                deviceId = devId,
                deviceName = obj.optString("devName", ""),
                authToken = obj.optString("auth", ""),
                pairingToken = obj.optString("pairTok", ""),
                actingUserId = obj.optString("userId", ""),
                batchSeq = obj.optLong("batchSeq", 0L),
                sinceHubSeq = obj.optLong("since", 0L),
                ackedHubSeq = obj.optLong("acked", 0L),
                snapshotOffset = obj.optInt("snapOff", 0).coerceAtLeast(0),
                maxItems = obj.optInt("limit", DEFAULT_PULL_LIMIT).coerceIn(1, 2000),
                items = items,
                protocolVersion = obj.optInt("protoVer", 0).coerceAtLeast(0)
            )
        }.getOrNull()
    }
}

data class LanLogItem(
    val eventKey: String,
    val originDeviceId: String,
    val originSeq: Long,
    val lineJson: String,
    val hubSeq: Long = 0L
) {
    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("ek", eventKey)
        put("od", originDeviceId)
        put("os", originSeq)
        put("l", lineJson)
        if (hubSeq > 0L) put("hs", hubSeq)
    }

    companion object {
        fun fromJsonObject(obj: JSONObject): LanLogItem? {
            val ek = obj.optString("ek", "").trim()
            val od = obj.optString("od", "").trim()
            val line = obj.optString("l", "")
            if (ek.isBlank() || od.isBlank() || line.isBlank()) return null
            return LanLogItem(
                eventKey = ek,
                originDeviceId = od,
                originSeq = obj.optLong("os", 0L),
                lineJson = line,
                hubSeq = obj.optLong("hs", 0L)
            )
        }
    }
}

data class LanResponse(
    val ok: Boolean,
    val errorCode: String? = null,
    val errorMessageAr: String? = null,
    val hubDeviceId: String = "",
    val hubDeviceName: String = "",
    val storeId: String? = null,
    val assignedDeviceIndex: Int = -1,
    val deviceRole: String = "",
    val peerToken: String? = null,
    val receivedPeerSeq: Long = 0L,
    val ackedHubSeq: Long = 0L,
    val hubMaxSeq: Long = 0L,
    val rejectedCount: Int = 0,
    val rejectedSummaryAr: String? = null,
    val rejectedOps: List<LanRejectedSummary> = emptyList(),
    val snapshotTotal: Int = 0,
    val snapshotId: String = "",
    val hasMore: Boolean = false,
    val items: List<LanLogItem> = emptyList(),
    val deviceIndexMap: Map<String, Int> = emptyMap(),
    val protocolVersion: Int = CloudStoreMeta.CURRENT_PROTOCOL_VERSION
) {
    fun toJson(): String = JSONObject().apply {
        put("ok", ok)
        put("protoVer", protocolVersion)
        if (!errorCode.isNullOrBlank()) put("err", errorCode)
        if (!errorMessageAr.isNullOrBlank()) put("msg", errorMessageAr)
        if (hubDeviceId.isNotBlank()) put("hubId", hubDeviceId)
        if (hubDeviceName.isNotBlank()) put("hubName", hubDeviceName)
        if (!storeId.isNullOrBlank()) put("storeId", storeId)
        if (assignedDeviceIndex >= 0) put("devIdx", assignedDeviceIndex)
        if (deviceRole.isNotBlank()) put("devRole", deviceRole)
        if (!peerToken.isNullOrBlank()) put("peerTok", peerToken)
        if (receivedPeerSeq > 0L) put("recvSeq", receivedPeerSeq)
        if (ackedHubSeq > 0L) put("ackedSeq", ackedHubSeq)
        if (hubMaxSeq > 0L) put("hubMax", hubMaxSeq)
        if (rejectedCount > 0) put("rejCount", rejectedCount)
        if (!rejectedSummaryAr.isNullOrBlank()) put("rejMsg", rejectedSummaryAr)
        if (rejectedOps.isNotEmpty()) {
            val rArr = JSONArray()
            for (r in rejectedOps) rArr.put(r.toJsonObject())
            put("rejOps", rArr)
        }
        if (snapshotTotal > 0) put("snapTotal", snapshotTotal)
        if (snapshotId.isNotBlank()) put("snapId", snapshotId)
        put("more", hasMore)
        if (items.isNotEmpty()) {
            val arr = JSONArray()
            for (item in items) arr.put(item.toJsonObject())
            put("items", arr)
        }
        if (deviceIndexMap.isNotEmpty()) {
            val mapObj = JSONObject()
            for ((k, v) in deviceIndexMap) mapObj.put(k, v)
            put("devIdxMap", mapObj)
        }
    }.toString()

    companion object {
        const val ERR_BAD_REQUEST = "BAD_REQUEST"
        const val ERR_UNAUTHORIZED = "UNAUTHORIZED"
        const val ERR_REVOKED = "REVOKED"
        const val ERR_PAIRING_EXPIRED = "PAIRING_EXPIRED"
        const val ERR_PAIRING_INVALID = "PAIRING_INVALID"
        const val ERR_PAIRING_LOCKED = "PAIRING_LOCKED"
        const val ERR_NO_FREE_INDEX = "NO_FREE_DEVICE_INDEX"
        const val ERR_INTERNAL = "INTERNAL_ERROR"
        const val ERR_SNAPSHOT_REQUIRED = "SNAPSHOT_REQUIRED"
        const val ERR_SNAPSHOT_CHANGED = "SNAPSHOT_CHANGED"
        const val ERR_UNSUPPORTED_PROTOCOL_VERSION = "UNSUPPORTED_PROTOCOL_VERSION"

        fun error(
            code: String,
            messageAr: String,
            protocolVersion: Int = CloudStoreMeta.CURRENT_PROTOCOL_VERSION
        ): LanResponse =
            LanResponse(
                ok = false,
                errorCode = code,
                errorMessageAr = messageAr,
                protocolVersion = protocolVersion
            )

        fun fromJson(raw: String): LanResponse? = runCatching {
            val obj = JSONObject(raw)
            val itemsArr = obj.optJSONArray("items")
            val items = ArrayList<LanLogItem>(itemsArr?.length() ?: 0)
            if (itemsArr != null) {
                for (i in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.optJSONObject(i) ?: continue
                    LanLogItem.fromJsonObject(itemObj)?.let { items.add(it) }
                }
            }
            val rejArr = obj.optJSONArray("rejOps")
            val rejOps = ArrayList<LanRejectedSummary>(rejArr?.length() ?: 0)
            if (rejArr != null) {
                for (i in 0 until rejArr.length()) {
                    val rObj = rejArr.optJSONObject(i) ?: continue
                    LanRejectedSummary.fromJsonObject(rObj)?.let { rejOps.add(it) }
                }
            }
            val mapObj = obj.optJSONObject("devIdxMap")
            val idxMap = LinkedHashMap<String, Int>()
            if (mapObj != null) {
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    idxMap[k] = mapObj.optInt(k, 0)
                }
            }
            LanResponse(
                ok = obj.optBoolean("ok", false),
                errorCode = obj.optString("err", "").takeIf { it.isNotBlank() && it != "null" },
                errorMessageAr = obj.optString("msg", "").takeIf { it.isNotBlank() && it != "null" },
                hubDeviceId = obj.optString("hubId", ""),
                hubDeviceName = obj.optString("hubName", ""),
                storeId = obj.optString("storeId", "").takeIf { it.isNotBlank() && it != "null" },
                assignedDeviceIndex = obj.optInt("devIdx", -1),
                deviceRole = obj.optString("devRole", ""),
                peerToken = obj.optString("peerTok", "").takeIf { it.isNotBlank() && it != "null" },
                receivedPeerSeq = obj.optLong("recvSeq", 0L),
                ackedHubSeq = obj.optLong("ackedSeq", 0L),
                hubMaxSeq = obj.optLong("hubMax", 0L),
                rejectedCount = obj.optInt("rejCount", 0),
                rejectedSummaryAr = obj.optString("rejMsg", "").takeIf { it.isNotBlank() && it != "null" },
                rejectedOps = rejOps,
                snapshotTotal = obj.optInt("snapTotal", 0),
                snapshotId = obj.optString("snapId", ""),
                hasMore = obj.optBoolean("more", false),
                items = items,
                deviceIndexMap = idxMap,
                protocolVersion = obj.optInt("protoVer", 0).coerceAtLeast(0)
            )
        }.getOrNull()
    }
}

/**
 * تأطير الرسائل بطول 4 بايت (Big-Endian) + UTF-8 JSON مع حد أقصى 8 ميجابايت لمنع استنزاف الذاكرة.
 */
object LanWireFraming {
    const val MAX_FRAME_BYTES = 8 * 1024 * 1024

    @Throws(IOException::class)
    fun writeFrame(out: DataOutputStream, jsonPayload: String) {
        val bytes = jsonPayload.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FRAME_BYTES) {
            throw IOException("LAN frame exceeds max allowed size (${bytes.size} bytes)")
        }
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    @Throws(IOException::class)
    fun readFrame(input: DataInputStream): String {
        val length = input.readInt()
        if (length <= 0 || length > MAX_FRAME_BYTES) {
            throw IOException("Invalid LAN frame length: $length")
        }
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }
}
