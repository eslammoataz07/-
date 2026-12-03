package com.example.util

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Feature flag controlling whether direct Google Drive API / OAuth integration is enabled.
 * When false, the app uses Android's Storage Access Framework (SAF) exclusively for Drive backups.
 */
const val ENABLE_DRIVE_API_LINKING = false

/**
 * Determines whether the given document [Uri] belongs to a remote cloud storage provider
 * (such as Google Drive, Dropbox, OneDrive, Box) rather than local on-device storage.
 *
 * Excludes:
 * - com.android.externalstorage.documents (local device storage / SD card)
 * - com.android.providers.downloads.documents (Downloads provider)
 * - com.android.providers.media.documents (Media provider)
 * - Application-specific FileProvider
 */
fun isCloudUri(uri: Uri?, appPackageName: String? = null): Boolean {
    if (uri == null) return false
    val authority = uri.authority?.trim() ?: return false
    if (authority.isEmpty()) return false

    // Explicit non-cloud authorities
    if (authority == "com.android.externalstorage.documents" ||
        authority == "com.android.providers.downloads.documents" ||
        authority == "com.android.providers.media.documents" ||
        authority.endsWith(".fileprovider", ignoreCase = true) ||
        (appPackageName != null && authority == "$appPackageName.fileprovider")
    ) {
        return false
    }

    return authority.startsWith("com.google.android.apps.docs.storage")
}

/**
 * Generates the standard Matgari backup file name with current timestamp and extension.
 */
fun generateBackupFileName(isEncrypted: Boolean, nowMs: Long = System.currentTimeMillis()): String {
    val timeStamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(nowMs))
    val ext = if (isEncrypted) "enc.json" else "json"
    return "matgari_backup_$timeStamp.$ext"
}

/**
 * Tests whether the given Document Tree URI allows creating, writing to, and deleting files.
 * Some cloud providers or restricted folders in SAF do not support tree-based file creation.
 */
fun testTreeUriWritability(context: Context, treeUri: Uri): Boolean {
    return try {
        val treeDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            return false
        }
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        val testDocUri = DocumentsContract.createDocument(
            context.contentResolver,
            parentDocUri,
            "application/octet-stream",
            ".matgari_drive_saf_test_${System.currentTimeMillis()}"
        ) ?: return false

        try {
            val written = context.contentResolver.openOutputStream(testDocUri, "wt")?.use { out ->
                out.write("test".toByteArray(Charsets.UTF_8))
                out.flush()
                true
            } ?: false
            if (!written) return false
        } finally {
            try {
                DocumentsContract.deleteDocument(context.contentResolver, testDocUri)
            } catch (_: Exception) {}
        }
        true
    } catch (_: Exception) {
        false
    }
}

/**
 * Formats a timestamp into an idiomatic Arabic relative time representation.
 */
fun formatRelativeTimeAr(timeMillis: Long, now: Long = System.currentTimeMillis()): String {
    if (timeMillis <= 0L) return "لم يتم حفظ نسخة بعد"
    val diff = maxOf(0L, now - timeMillis)
    val seconds = diff / 1000
    val minutes = seconds / 60
    val hours = minutes / 60
    val days = hours / 24

    return when {
        minutes < 1 -> "الآن"
        minutes == 1L -> "منذ دقيقة"
        minutes == 2L -> "منذ دقيقتين"
        minutes in 3L..10L -> "منذ $minutes دقائق"
        minutes < 60L -> "منذ $minutes دقيقة"
        hours == 1L -> "منذ ساعة"
        hours == 2L -> "منذ ساعتين"
        hours in 3L..10L -> "منذ $hours ساعات"
        hours < 24L -> "منذ $hours ساعة"
        days == 1L -> "منذ يوم"
        days == 2L -> "منذ يومين"
        days in 3L..10L -> "منذ $days أيام"
        days < 30L -> "منذ $days يوماً"
        else -> {
            val df = SimpleDateFormat("yyyy/MM/dd", Locale.getDefault())
            "بتاريخ ${df.format(Date(timeMillis))}"
        }
    }
}
