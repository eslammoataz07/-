package com.example.cloud

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.example.BuildConfig
import java.util.UUID

/**
 * هوية الجهاز المحلية: تولّد deviceId (UUID) مرة واحدة وتحتفظ به في SharedPreferences
 * خاصة بالجهاز لا تدخل النسخ الاحتياطي ولا تُمسح عند استعادة نسخة احتياطية أو مسح المتجر.
 */
class DeviceIdentity(context: Context) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    val deviceId: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_ID, null)
            if (!existing.isNullOrBlank()) return existing
            val generated = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
            return generated
        }

    /**
     * فهرس الجهاز (0 إلى 35، الافتراضي 0).
     * يُستخدم لعزل نطاقات ترقيم الفواتير والطلبات والمرتجعات بين الأجهزة دون تصادم.
     * محلي للجهاز ولا يدخل النسخ الاحتياطي.
     */
    var deviceIndex: Int
        get() = prefs.getInt(KEY_DEVICE_INDEX, DEFAULT_DEVICE_INDEX)
            .coerceIn(MIN_DEVICE_INDEX, MAX_DEVICE_INDEX)
        set(value) {
            prefs.edit()
                .putInt(KEY_DEVICE_INDEX, value.coerceIn(MIN_DEVICE_INDEX, MAX_DEVICE_INDEX))
                .apply()
        }

    var deviceName: String
        get() = prefs.getString(KEY_CUSTOM_DEVICE_NAME, null)?.takeIf { it.isNotBlank() }
            ?: formatDeviceName(Build.MANUFACTURER, Build.MODEL)
        set(value) {
            val trimmed = value.trim()
            if (trimmed.isBlank()) {
                prefs.edit().remove(KEY_CUSTOM_DEVICE_NAME).apply()
            } else {
                prefs.edit().putString(KEY_CUSTOM_DEVICE_NAME, trimmed).apply()
            }
        }

    val appVersion: String
        get() = BuildConfig.VERSION_NAME

    companion object {
        const val PREFS_NAME = "matgari_device_identity_prefs"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_INDEX = "device_index"
        private const val KEY_CUSTOM_DEVICE_NAME = "custom_device_name"
        const val DEFAULT_DEVICE_INDEX = 0
        const val MIN_DEVICE_INDEX = 0
        const val MAX_DEVICE_INDEX = 35

        fun formatDeviceName(manufacturer: String?, model: String?): String {
            val m = manufacturer?.trim().orEmpty()
            val mod = model?.trim().orEmpty()
            return when {
                m.isEmpty() && mod.isEmpty() -> "جهاز Android"
                m.isEmpty() -> mod
                mod.isEmpty() -> m.replaceFirstChar { it.uppercaseChar() }
                mod.startsWith(m, ignoreCase = true) -> mod
                else -> "${m.replaceFirstChar { it.uppercaseChar() }} $mod"
            }
        }
    }
}

/**
 * حالة الربط السحابي المحلية الخاصة بالجهاز (storeId، البريد، آخر مزامنة، تفضيلات المزامنة).
 * لا تدخل النسخ الاحتياطي ولا تتأثر باستعادة نسخة احتياطية.
 */
class CloudSyncPrefs(context: Context) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    var linkedStoreId: String?
        get() = prefs.getString(KEY_STORE_ID, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_STORE_ID, value).apply()
        }

    var linkedStoreName: String?
        get() = prefs.getString(KEY_STORE_NAME, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_STORE_NAME, value).apply()
        }

    var lastSyncStatus: String?
        get() = prefs.getString(KEY_LAST_SYNC_STATUS, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_LAST_SYNC_STATUS, value).apply()
        }

    var signedInUid: String?
        get() = prefs.getString(KEY_SIGNED_IN_UID, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_SIGNED_IN_UID, value).apply()
        }

    var signedInEmail: String?
        get() = prefs.getString(KEY_SIGNED_IN_EMAIL, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_SIGNED_IN_EMAIL, value).apply()
        }

    var lastSeenUpdatedAt: Long
        get() = prefs.getLong(KEY_LAST_SEEN_UPDATED_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_SEEN_UPDATED_AT, value).apply()
        }

    var autoSyncEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SYNC_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_SYNC_ENABLED, value).apply()
        }

    var wifiOnlySync: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY_SYNC, false)
        set(value) {
            prefs.edit().putBoolean(KEY_WIFI_ONLY_SYNC, value).apply()
        }

    var lastErrorCode: String?
        get() = prefs.getString(KEY_LAST_ERROR_CODE, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_LAST_ERROR_CODE, value).apply()
        }

    var lastErrorArabic: String?
        get() = prefs.getString(KEY_LAST_ERROR_ARABIC, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_LAST_ERROR_ARABIC, value).apply()
        }

    var lastSyncTimestampMillis: Long
        get() = prefs.getLong(KEY_LAST_SYNC_TS, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_SYNC_TS, value).apply()
        }

    var lastClockSkewWarning: String?
        get() = prefs.getString(KEY_CLOCK_SKEW_WARNING, null)?.takeIf { it.isNotBlank() }
        set(value) {
            if (value.isNullOrBlank()) {
                prefs.edit().remove(KEY_CLOCK_SKEW_WARNING).apply()
            } else {
                prefs.edit().putString(KEY_CLOCK_SKEW_WARNING, value).apply()
            }
        }

    var requiresExplicitSyncConfirmation: Boolean
        get() = prefs.getBoolean(KEY_REQUIRES_EXPLICIT_SYNC_CONFIRM, false)
        set(value) {
            prefs.edit().putBoolean(KEY_REQUIRES_EXPLICIT_SYNC_CONFIRM, value).apply()
        }

    var requiresExplicitSyncReason: String?
        get() = prefs.getString(KEY_REQUIRES_EXPLICIT_SYNC_REASON, null)?.takeIf { it.isNotBlank() }
        set(value) {
            if (value.isNullOrBlank()) {
                prefs.edit().remove(KEY_REQUIRES_EXPLICIT_SYNC_REASON).apply()
            } else {
                prefs.edit().putString(KEY_REQUIRES_EXPLICIT_SYNC_REASON, value).apply()
            }
        }

    var cloudDataDeletedOnDrive: Boolean
        get() = prefs.getBoolean(KEY_CLOUD_DATA_DELETED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_CLOUD_DATA_DELETED, value).apply()
        }

    var registeredAtMillis: Long
        get() = prefs.getLong(KEY_REGISTERED_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_REGISTERED_AT, value).apply()
        }

    var lastConsistencyCheckMillis: Long
        get() = prefs.getLong(KEY_LAST_CONSISTENCY_CHECK_TS, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_CONSISTENCY_CHECK_TS, value).apply()
        }

    var lastConsistencyCheckIssueCount: Int
        get() = prefs.getInt(KEY_LAST_CONSISTENCY_CHECK_ISSUES, -1)
        set(value) {
            prefs.edit().putInt(KEY_LAST_CONSISTENCY_CHECK_ISSUES, value).apply()
        }

    var syncBackupAdviceDismissed: Boolean
        get() = prefs.getBoolean(KEY_SYNC_BACKUP_ADVICE_DISMISSED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SYNC_BACKUP_ADVICE_DISMISSED, value).apply()
        }

    var staleBackupBannerDismissedAtMillis: Long
        get() = prefs.getLong(KEY_STALE_BACKUP_BANNER_DISMISSED_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_STALE_BACKUP_BANNER_DISMISSED_AT, value).apply()
        }

    var consecutiveAuthFailures: Int
        get() = prefs.getInt(KEY_CONSECUTIVE_AUTH_FAILURES, 0).coerceAtLeast(0)
        set(value) {
            prefs.edit().putInt(KEY_CONSECUTIVE_AUTH_FAILURES, value.coerceAtLeast(0)).apply()
        }

    var lastReauthNotificationMillis: Long
        get() = prefs.getLong(KEY_LAST_REAUTH_NOTIFICATION_MS, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_REAUTH_NOTIFICATION_MS, value).apply()
        }

    var needsGoogleReauth: Boolean
        get() = prefs.getBoolean(KEY_NEEDS_GOOGLE_REAUTH, false)
        set(value) {
            prefs.edit().putBoolean(KEY_NEEDS_GOOGLE_REAUTH, value).apply()
        }

    var lastAuthFailureCode: String?
        get() = prefs.getString(KEY_LAST_AUTH_FAILURE_CODE, null)?.takeIf { it.isNotBlank() }
        set(value) {
            if (value.isNullOrBlank()) {
                prefs.edit().remove(KEY_LAST_AUTH_FAILURE_CODE).apply()
            } else {
                prefs.edit().putString(KEY_LAST_AUTH_FAILURE_CODE, value).apply()
            }
        }

    var lastAuthFailureReason: String?
        get() = prefs.getString(KEY_LAST_AUTH_FAILURE_REASON, null)?.takeIf { it.isNotBlank() }
        set(value) {
            if (value.isNullOrBlank()) {
                prefs.edit().remove(KEY_LAST_AUTH_FAILURE_REASON).apply()
            } else {
                prefs.edit().putString(KEY_LAST_AUTH_FAILURE_REASON, value).apply()
            }
        }

    var lastAuthFailureAtMillis: Long
        get() = prefs.getLong(KEY_LAST_AUTH_FAILURE_AT_MS, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_AUTH_FAILURE_AT_MS, value).apply()
        }

    var linkedAccountEmail: String?
        get() = signedInEmail
        set(value) {
            signedInEmail = value
        }

    fun clear() {
        prefs.edit().clear().apply()
    }

    fun clearAll() = clear()

    companion object {
        const val PREFS_NAME = "matgari_cloud_link_prefs"
        private const val KEY_STORE_ID = "linked_store_id"
        private const val KEY_STORE_NAME = "linked_store_name"
        private const val KEY_LAST_SYNC_STATUS = "last_sync_status"
        private const val KEY_SIGNED_IN_UID = "signed_in_uid"
        private const val KEY_SIGNED_IN_EMAIL = "signed_in_email"
        private const val KEY_LAST_SEEN_UPDATED_AT = "last_seen_updated_at"
        private const val KEY_AUTO_SYNC_ENABLED = "auto_sync_enabled"
        private const val KEY_WIFI_ONLY_SYNC = "wifi_only_sync"
        private const val KEY_LAST_ERROR_CODE = "last_error_code"
        private const val KEY_LAST_ERROR_ARABIC = "last_error_arabic"
        private const val KEY_LAST_SYNC_TS = "last_sync_timestamp_ms"
        private const val KEY_CLOCK_SKEW_WARNING = "last_clock_skew_warning"
        private const val KEY_REQUIRES_EXPLICIT_SYNC_CONFIRM = "requires_explicit_sync_confirmation"
        private const val KEY_REQUIRES_EXPLICIT_SYNC_REASON = "requires_explicit_sync_reason"
        private const val KEY_CLOUD_DATA_DELETED = "cloud_data_deleted_on_drive"
        private const val KEY_REGISTERED_AT = "peer_registered_at_ms"
        private const val KEY_LAST_CONSISTENCY_CHECK_TS = "last_consistency_check_ts_ms"
        private const val KEY_LAST_CONSISTENCY_CHECK_ISSUES = "last_consistency_check_issue_count"
        private const val KEY_SYNC_BACKUP_ADVICE_DISMISSED = "sync_backup_advice_dismissed"
        private const val KEY_STALE_BACKUP_BANNER_DISMISSED_AT = "stale_backup_banner_dismissed_at_ms"
        private const val KEY_CONSECUTIVE_AUTH_FAILURES = "consecutive_auth_failures"
        private const val KEY_LAST_REAUTH_NOTIFICATION_MS = "last_reauth_notification_ms"
        private const val KEY_NEEDS_GOOGLE_REAUTH = "needs_google_reauth"
        private const val KEY_LAST_AUTH_FAILURE_CODE = "last_auth_failure_code"
        private const val KEY_LAST_AUTH_FAILURE_REASON = "last_auth_failure_reason"
        private const val KEY_LAST_AUTH_FAILURE_AT_MS = "last_auth_failure_at_ms"
    }
}
