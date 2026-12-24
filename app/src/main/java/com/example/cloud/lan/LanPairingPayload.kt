package com.example.cloud.lan

import org.json.JSONObject

/**
 * حمولة رمز QR الخاصة بربط جهاز فرعي بالجهاز الرئيسي (LAN Hub).
 * تتضمن بصمة SHA-256 لشهادة TLS الخاصة بالرئيسي، ورمز ربط مؤقت يُستخدم مرة واحدة وينتهي خلال دقيقتين.
 */
data class LanPairingPayload(
    val version: String = PROTOCOL_TAG,
    val hubDeviceId: String,
    val hubDeviceName: String,
    val storeId: String?,
    val host: String,
    val port: Int,
    val certFingerprintSha256: String,
    val pairingToken: String,
    val expiresAtMs: Long
) {
    fun toQrJson(): String = JSONObject().apply {
        put("v", version)
        put("hubId", hubDeviceId)
        put("hubName", hubDeviceName)
        if (!storeId.isNullOrBlank()) put("storeId", storeId)
        put("host", host)
        put("port", port)
        put("fp", LanTlsIdentity.normalizeFingerprint(certFingerprintSha256))
        put("tok", pairingToken)
        put("exp", expiresAtMs)
    }.toString()

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs > expiresAtMs

    companion object {
        const val PROTOCOL_TAG = "matgari_lan_v1"
        const val DEFAULT_PAIRING_TTL_MS = 2L * 60L * 1000L // 2 minutes

        fun parseQrJson(raw: String): LanPairingPayload? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) return null
            return runCatching {
                val obj = JSONObject(trimmed)
                val v = obj.optString("v", "")
                if (v != PROTOCOL_TAG) return null
                val hubId = obj.optString("hubId", "").trim()
                val host = obj.optString("host", "").trim()
                val port = obj.optInt("port", -1)
                val fp = LanTlsIdentity.normalizeFingerprint(obj.optString("fp", ""))
                val tok = obj.optString("tok", "").trim()
                val exp = obj.optLong("exp", 0L)
                if (hubId.isBlank() || host.isBlank() || port !in 1..65535 || fp.length != 64 || tok.length < 16 || exp <= 0L) {
                    return null
                }
                LanPairingPayload(
                    version = v,
                    hubDeviceId = hubId,
                    hubDeviceName = obj.optString("hubName", "الجهاز الرئيسي").ifBlank { "الجهاز الرئيسي" },
                    storeId = obj.optString("storeId", "").takeIf { it.isNotBlank() && it != "null" },
                    host = host,
                    port = port,
                    certFingerprintSha256 = fp,
                    pairingToken = tok,
                    expiresAtMs = exp
                )
            }.getOrNull()
        }
    }
}

enum class PairingTokenResult {
    ACCEPTED,
    NO_ACTIVE_SESSION,
    EXPIRED,
    INVALID_TOKEN,
    LOCKED_OUT
}

data class ActivePairingSession(
    val payload: LanPairingPayload,
    val expiresAtMs: Long,
    val used: Boolean = false,
    val targetDeviceRole: com.example.data.model.LanDeviceRole = com.example.data.model.LanDeviceRole.CASHIER
)

data class ConsumePairingOutcome(
    val result: PairingTokenResult,
    val assignedRole: com.example.data.model.LanDeviceRole = com.example.data.model.LanDeviceRole.CASHIER
)

/**
 * مدير رموز الربط المؤقتة على الجهاز الرئيسي:
 * - رمز واحد فعّال في كل لحظة (تجديد الرمز يُبطل السابق فوراً).
 * - يُحفظ التجزئة SHA-256 فقط في الذاكرة ويُستهلك ذرياً لمرة واحدة.
 * - ينتهي بعد دقيقتين، ويُقفل بعد 5 محاولات خاطئة متتالية لمنع التخمين.
 */
class LanPairingManager(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ttlMs: Long = LanPairingPayload.DEFAULT_PAIRING_TTL_MS,
    private val maxFailedAttempts: Int = 5
) {
    private val lock = Any()
    private var activeTokenHash: String? = null
    private var activeExpiresAtMs: Long = 0L
    private var activeUsed: Boolean = false
    private var failedAttempts: Int = 0
    private var currentPayload: LanPairingPayload? = null
    private var activeTargetRole: com.example.data.model.LanDeviceRole = com.example.data.model.LanDeviceRole.CASHIER

    fun createSession(
        hubDeviceId: String,
        hubDeviceName: String,
        storeId: String?,
        host: String,
        port: Int,
        certFingerprintSha256: String,
        targetDeviceRole: com.example.data.model.LanDeviceRole = com.example.data.model.LanDeviceRole.CASHIER
    ): LanPairingPayload = synchronized(lock) {
        val rawToken = LanTlsIdentity.generatePairingCode()
        val exp = clock() + ttlMs
        val payload = LanPairingPayload(
            hubDeviceId = hubDeviceId,
            hubDeviceName = hubDeviceName,
            storeId = storeId,
            host = host,
            port = port,
            certFingerprintSha256 = LanTlsIdentity.normalizeFingerprint(certFingerprintSha256),
            pairingToken = rawToken,
            expiresAtMs = exp
        )
        activeTokenHash = LanTlsIdentity.sha256Hex(rawToken)
        activeExpiresAtMs = exp
        activeUsed = false
        failedAttempts = 0
        currentPayload = payload
        activeTargetRole = targetDeviceRole
        payload
    }

    fun getActiveSession(): ActivePairingSession? = synchronized(lock) {
        val p = currentPayload ?: return null
        if (activeUsed || clock() > activeExpiresAtMs) return null
        ActivePairingSession(
            payload = p,
            expiresAtMs = activeExpiresAtMs,
            used = activeUsed,
            targetDeviceRole = activeTargetRole
        )
    }

    fun clearSession() = synchronized(lock) {
        activeTokenHash = null
        activeExpiresAtMs = 0L
        activeUsed = false
        failedAttempts = 0
        currentPayload = null
        activeTargetRole = com.example.data.model.LanDeviceRole.CASHIER
    }

    /**
     * التحقق الذري واستهلاك رمز الربط مرة واحدة فقط وإرجاع نوع الجهاز الذي حدده المدير.
     */
    fun consumeTokenWithRole(presentedToken: String): ConsumePairingOutcome = synchronized(lock) {
        val expectedHash = activeTokenHash ?: return ConsumePairingOutcome(PairingTokenResult.NO_ACTIVE_SESSION)
        if (activeUsed) return ConsumePairingOutcome(PairingTokenResult.NO_ACTIVE_SESSION)
        if (failedAttempts >= maxFailedAttempts) return ConsumePairingOutcome(PairingTokenResult.LOCKED_OUT)
        if (clock() > activeExpiresAtMs) {
            clearSession()
            return ConsumePairingOutcome(PairingTokenResult.EXPIRED)
        }
        val clean = presentedToken.trim()
        if (clean.isEmpty()) {
            failedAttempts++
            return if (failedAttempts >= maxFailedAttempts) {
                ConsumePairingOutcome(PairingTokenResult.LOCKED_OUT)
            } else {
                ConsumePairingOutcome(PairingTokenResult.INVALID_TOKEN)
            }
        }
        val presentedHash = LanTlsIdentity.sha256Hex(clean)
        if (!LanTlsIdentity.constantTimeEquals(presentedHash, expectedHash)) {
            failedAttempts++
            return if (failedAttempts >= maxFailedAttempts) {
                clearSession()
                ConsumePairingOutcome(PairingTokenResult.LOCKED_OUT)
            } else {
                ConsumePairingOutcome(PairingTokenResult.INVALID_TOKEN)
            }
        }
        val role = activeTargetRole
        activeUsed = true
        activeTokenHash = null
        currentPayload = null
        ConsumePairingOutcome(PairingTokenResult.ACCEPTED, role)
    }

    /**
     * التحقق الذري واستهلاك رمز الربط مرة واحدة فقط.
     */
    fun consumeToken(presentedToken: String): PairingTokenResult =
        consumeTokenWithRole(presentedToken).result
}
