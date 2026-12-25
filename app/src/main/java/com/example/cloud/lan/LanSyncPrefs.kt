package com.example.cloud.lan

import android.content.Context
import android.content.SharedPreferences

/**
 * تفضيلات المزامنة المحلية (LAN) الخاصة بالجهاز فقط.
 * لا تدخل ضمن النسخ الاحتياطي ولا مزامنة Google Drive.
 */
class LanSyncPrefs(
    context: Context,
    prefsName: String = PREFS_NAME
) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        prefsName,
        Context.MODE_PRIVATE
    )

    var hubModeEnabled: Boolean
        get() = prefs.getBoolean(KEY_HUB_MODE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_HUB_MODE_ENABLED, value).apply()

    var hubPort: Int
        get() = prefs.getInt(KEY_HUB_PORT, DEFAULT_PORT).coerceIn(1024, 65535)
        set(value) = prefs.edit().putInt(KEY_HUB_PORT, value.coerceIn(1024, 65535)).apply()

    // --- Paired Hub metadata (used by Peer devices) ---

    var pairedHubId: String?
        get() = prefs.getString(KEY_PAIRED_HUB_ID, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_PAIRED_HUB_ID, value).apply()

    var pairedHubName: String?
        get() = prefs.getString(KEY_PAIRED_HUB_NAME, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_PAIRED_HUB_NAME, value).apply()

    var pairedHubHost: String?
        get() = prefs.getString(KEY_PAIRED_HUB_HOST, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_PAIRED_HUB_HOST, value).apply()

    var pairedHubPort: Int
        get() = prefs.getInt(KEY_PAIRED_HUB_PORT, DEFAULT_PORT)
        set(value) = prefs.edit().putInt(KEY_PAIRED_HUB_PORT, value).apply()

    var pairedHubFingerprint: String?
        get() = prefs.getString(KEY_PAIRED_HUB_FINGERPRINT, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_PAIRED_HUB_FINGERPRINT, value).apply()

    var pairedPeerToken: String?
        get() = prefs.getString(KEY_PAIRED_PEER_TOKEN, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_PAIRED_PEER_TOKEN, value).apply()

    var pairedStoreId: String?
        get() = prefs.getString(KEY_PAIRED_STORE_ID, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_PAIRED_STORE_ID, value).apply()

    var pairedDeviceRole: String
        get() = prefs.getString(KEY_PAIRED_DEVICE_ROLE, "CASHIER") ?: "CASHIER"
        set(value) = prefs.edit().putString(KEY_PAIRED_DEVICE_ROLE, value).apply()

    var needsInitialSnapshot: Boolean
        get() = prefs.getBoolean(KEY_NEEDS_INITIAL_SNAPSHOT, false)
        set(value) = prefs.edit().putBoolean(KEY_NEEDS_INITIAL_SNAPSHOT, value).apply()

    val isPairedToHub: Boolean
        get() = !pairedHubId.isNullOrBlank() &&
            !pairedHubFingerprint.isNullOrBlank() &&
            !pairedPeerToken.isNullOrBlank()

    // --- Independent cursors (never tied to sync_outbox.uploaded) ---

    var lastOutboxHarvestSeq: Long
        get() = prefs.getLong(KEY_LAST_OUTBOX_HARVEST_SEQ, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_OUTBOX_HARVEST_SEQ, value).apply()

    var lastLocalPeerUploadedSeq: Long
        get() = prefs.getLong(KEY_LAST_LOCAL_PEER_UPLOADED_SEQ, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_LOCAL_PEER_UPLOADED_SEQ, value).apply()

    var lastLocalHubAckedSeq: Long
        get() = prefs.getLong(KEY_LAST_LOCAL_HUB_ACKED_SEQ, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_LOCAL_HUB_ACKED_SEQ, value).apply()

    var lastSyncAtMs: Long
        get() = prefs.getLong(KEY_LAST_SYNC_AT_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_SYNC_AT_MS, value).apply()

    var lastSyncStatusAr: String?
        get() = prefs.getString(KEY_LAST_SYNC_STATUS_AR, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_LAST_SYNC_STATUS_AR, value).apply()

    var lastErrorAr: String?
        get() = prefs.getString(KEY_LAST_ERROR_AR, null)?.takeIf { it.isNotBlank() }
        set(value) {
            if (value.isNullOrBlank()) {
                prefs.edit().remove(KEY_LAST_ERROR_AR).apply()
            } else {
                prefs.edit().putString(KEY_LAST_ERROR_AR, value).apply()
            }
        }

    fun savePairing(
        hubId: String,
        hubName: String,
        host: String,
        port: Int,
        fingerprintSha256: String,
        peerToken: String,
        storeId: String?
    ) {
        val resetCursors = pairedHubId != hubId
        prefs.edit().apply {
            putString(KEY_PAIRED_HUB_ID, hubId)
            putString(KEY_PAIRED_HUB_NAME, hubName)
            putString(KEY_PAIRED_HUB_HOST, host)
            putInt(KEY_PAIRED_HUB_PORT, port)
            putString(KEY_PAIRED_HUB_FINGERPRINT, LanTlsIdentity.normalizeFingerprint(fingerprintSha256))
            putString(KEY_PAIRED_PEER_TOKEN, peerToken)
            putString(KEY_PAIRED_STORE_ID, storeId)
            if (resetCursors) {
                putLong(KEY_LAST_LOCAL_PEER_UPLOADED_SEQ, 0L)
                putLong(KEY_LAST_LOCAL_HUB_ACKED_SEQ, 0L)
            }
            apply()
        }
    }

    fun clearPairing() {
        prefs.edit().apply {
            remove(KEY_PAIRED_HUB_ID)
            remove(KEY_PAIRED_HUB_NAME)
            remove(KEY_PAIRED_HUB_HOST)
            remove(KEY_PAIRED_HUB_PORT)
            remove(KEY_PAIRED_HUB_FINGERPRINT)
            remove(KEY_PAIRED_PEER_TOKEN)
            remove(KEY_PAIRED_STORE_ID)
            putLong(KEY_LAST_LOCAL_PEER_UPLOADED_SEQ, 0L)
            putLong(KEY_LAST_LOCAL_HUB_ACKED_SEQ, 0L)
            putBoolean(KEY_NEEDS_INITIAL_SNAPSHOT, false)
            apply()
        }
    }

    companion object {
        const val PREFS_NAME = "matgari_lan_sync_prefs"
        const val DEFAULT_PORT = 8443
        const val NSD_SERVICE_TYPE = "_matgari._tcp."
        const val NSD_SERVICE_NAME_PREFIX = "Matgari-"

        private const val KEY_HUB_MODE_ENABLED = "hub_mode_enabled"
        private const val KEY_HUB_PORT = "hub_port"
        private const val KEY_PAIRED_HUB_ID = "paired_hub_id"
        private const val KEY_PAIRED_HUB_NAME = "paired_hub_name"
        private const val KEY_PAIRED_HUB_HOST = "paired_hub_host"
        private const val KEY_PAIRED_HUB_PORT = "paired_hub_port"
        private const val KEY_PAIRED_HUB_FINGERPRINT = "paired_hub_fingerprint"
        private const val KEY_PAIRED_PEER_TOKEN = "paired_peer_token"
        private const val KEY_PAIRED_STORE_ID = "paired_store_id"
        private const val KEY_PAIRED_DEVICE_ROLE = "paired_device_role"
        private const val KEY_LAST_OUTBOX_HARVEST_SEQ = "last_outbox_harvest_seq"
        private const val KEY_LAST_LOCAL_PEER_UPLOADED_SEQ = "last_local_peer_uploaded_seq"
        private const val KEY_LAST_LOCAL_HUB_ACKED_SEQ = "last_local_hub_acked_seq"
        private const val KEY_LAST_SYNC_AT_MS = "last_sync_at_ms"
        private const val KEY_LAST_SYNC_STATUS_AR = "last_sync_status_ar"
        private const val KEY_LAST_ERROR_AR = "last_error_ar"
        private const val KEY_NEEDS_INITIAL_SNAPSHOT = "needs_initial_snapshot"
    }
}
