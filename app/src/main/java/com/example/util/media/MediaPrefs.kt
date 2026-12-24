package com.example.util.media

import android.content.Context
import android.content.SharedPreferences

/**
 * إعدادات الوسائط المحلية لكل جهاز فقط (SharedPreferences — لا تُزامَن ولا تدخل النسخ الاحتياطي).
 */
class MediaPrefs(
    context: Context,
    prefsName: String = PREFS_NAME
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    var showThumbsInLists: Boolean
        get() = prefs.getBoolean(KEY_SHOW_THUMBS_IN_LISTS, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_THUMBS_IN_LISTS, value).apply()

    var showThumbsInPos: Boolean
        get() = prefs.getBoolean(KEY_SHOW_THUMBS_IN_POS, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_THUMBS_IN_POS, value).apply()

    var syncMediaOnWifiOnly: Boolean
        get() = prefs.getBoolean(KEY_SYNC_MEDIA_WIFI_ONLY, true)
        set(value) = prefs.edit().putBoolean(KEY_SYNC_MEDIA_WIFI_ONLY, value).apply()

    var autoDownloadFullImages: Boolean
        get() = prefs.getBoolean(KEY_AUTO_DOWNLOAD_FULL, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_DOWNLOAD_FULL, value).apply()

    var maxFullCacheBytes: Long
        get() = prefs.getLong(KEY_MAX_FULL_CACHE_BYTES, DEFAULT_MAX_FULL_CACHE_BYTES)
            .coerceIn(MIN_FULL_CACHE_BYTES, MAX_FULL_CACHE_BYTES)
        set(value) = prefs.edit()
            .putLong(KEY_MAX_FULL_CACHE_BYTES, value.coerceIn(MIN_FULL_CACHE_BYTES, MAX_FULL_CACHE_BYTES))
            .apply()

    var maxPurchaseDocs: Int
        get() = prefs.getInt(KEY_MAX_PURCHASE_DOCS, DEFAULT_MAX_PURCHASE_DOCS)
            .coerceIn(1, 50)
        set(value) = prefs.edit()
            .putInt(KEY_MAX_PURCHASE_DOCS, value.coerceIn(1, 50))
            .apply()

    var driveMediaBytesEstimate: Long
        get() = prefs.getLong(KEY_DRIVE_MEDIA_BYTES_ESTIMATE, 0L).coerceAtLeast(0L)
        set(value) = prefs.edit().putLong(KEY_DRIVE_MEDIA_BYTES_ESTIMATE, value.coerceAtLeast(0L)).apply()

    var driveMediaLastSyncAt: Long
        get() = prefs.getLong(KEY_DRIVE_MEDIA_LAST_SYNC_AT, 0L).coerceAtLeast(0L)
        set(value) = prefs.edit().putLong(KEY_DRIVE_MEDIA_LAST_SYNC_AT, value.coerceAtLeast(0L)).apply()

    companion object {
        const val PREFS_NAME = "matgari_media_local_prefs"
        const val DEFAULT_MAX_PRODUCT_IMAGES = 3
        const val DEFAULT_MAX_PURCHASE_DOCS = 10
        const val DEFAULT_MAX_PDF_BYTES = 15L * 1024L * 1024L // 15 MB
        const val DEFAULT_MAX_SOURCE_IMAGE_BYTES = 25L * 1024L * 1024L // 25 MB
        const val DEFAULT_MAX_FULL_CACHE_BYTES = 1024L * 1024L * 1024L // 1 GB
        const val MIN_FULL_CACHE_BYTES = 50L * 1024L * 1024L // 50 MB
        const val MAX_FULL_CACHE_BYTES = 10L * 1024L * 1024L * 1024L // 10 GB
        const val DRIVE_MEDIA_WARNING_BYTES = 500L * 1024L * 1024L // 500 MB
        const val ORPHAN_TOMBSTONE_RETENTION_MS = 30L * 24L * 60L * 60L * 1000L // 30 days

        private const val KEY_SHOW_THUMBS_IN_LISTS = "show_thumbs_in_lists"
        private const val KEY_SHOW_THUMBS_IN_POS = "show_thumbs_in_pos"
        private const val KEY_SYNC_MEDIA_WIFI_ONLY = "sync_media_wifi_only"
        private const val KEY_AUTO_DOWNLOAD_FULL = "auto_download_full_images"
        private const val KEY_MAX_FULL_CACHE_BYTES = "max_full_cache_bytes"
        private const val KEY_MAX_PURCHASE_DOCS = "max_purchase_docs"
        private const val KEY_DRIVE_MEDIA_BYTES_ESTIMATE = "drive_media_bytes_estimate"
        private const val KEY_DRIVE_MEDIA_LAST_SYNC_AT = "drive_media_last_sync_at"
    }
}
