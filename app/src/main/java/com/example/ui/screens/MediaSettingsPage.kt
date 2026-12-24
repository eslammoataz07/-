package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.cloud.MediaSyncWorker
import com.example.data.model.Permissions
import com.example.data.model.StoreSettingsEntity
import com.example.ui.MainViewModel
import com.example.util.media.MediaBackupEstimate
import com.example.util.media.MediaBackupManager
import com.example.util.media.MediaCacheStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * صفحة إعدادات «الوسائط والصور» الموحدة (المرحلة E):
 * تجمع تفعيل الميزة، خيارات المزامنة والقوائم، حد الكاش وتنظيفه، والإحصاءات،
 * والنسخة الاحتياطية المنفصلة للوسائط (تصدير/استعادة بالبث مع تشفير اختياري).
 */
@Composable
fun MediaSettingsPage(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val showThumbs by viewModel.showThumbsInLists.collectAsStateWithLifecycle()
    val showThumbsInPos by viewModel.showThumbsInPos.collectAsStateWithLifecycle()
    val effectiveSettings = settings ?: StoreSettingsEntity()
    val canBackup = currentUser?.hasPermission(Permissions.BACKUP_RESTORE) == true
    val canEditSettings = currentUser?.hasPermission(Permissions.SETTINGS_EDIT) == true

    var wifiOnly by remember { mutableStateOf(viewModel.mediaPrefs.syncMediaOnWifiOnly) }
    var autoDownloadFull by remember { mutableStateOf(viewModel.mediaPrefs.autoDownloadFullImages) }
    var maxCacheMb by remember { mutableLongStateOf(viewModel.mediaPrefs.maxFullCacheBytes / (1024L * 1024L)) }
    var stats by remember { mutableStateOf<MediaCacheStats?>(null) }
    var estimate by remember { mutableStateOf<MediaBackupEstimate?>(null) }
    var archivePassword by remember { mutableStateOf("") }
    var isWorking by remember { mutableStateOf(false) }
    var progressDone by remember { mutableIntStateOf(0) }
    var progressTotal by remember { mutableIntStateOf(0) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    val cancelFlag = remember { AtomicBoolean(false) }

    suspend fun refreshStats() {
        stats = viewModel.mediaRepository.getCacheStats()
        estimate = MediaBackupManager.estimateBackupSize(viewModel.db, viewModel.mediaStorage)
    }

    LaunchedEffect(Unit) {
        refreshStats()
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        cancelFlag.set(false)
        isWorking = true
        statusMsg = "جاري تصدير نسخة الوسائط..."
        scope.launch {
            val tmpFile = File(context.cacheDir, "media_backup_export_${System.currentTimeMillis()}.mtgmedia")
            try {
                val res = MediaBackupManager.exportMediaArchive(
                    db = viewModel.db,
                    storage = viewModel.mediaStorage,
                    outputFile = tmpFile,
                    password = archivePassword.takeIf { it.isNotBlank() },
                    currentUser = currentUser,
                    onProgress = { d, t ->
                        progressDone = d
                        progressTotal = t
                    },
                    isCancelled = { cancelFlag.get() }
                )
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        tmpFile.inputStream().use { inp -> inp.copyTo(out) }
                    }
                }
                statusMsg = "تم تصدير ${res.fullCount} ملف كامل و${res.thumbCount} مصغّرة (${formatBytes(res.totalBytes)})"
                refreshStats()
            } catch (e: Exception) {
                statusMsg = e.message ?: "تعذر تصدير نسخة الوسائط"
            } finally {
                tmpFile.delete()
                isWorking = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        cancelFlag.set(false)
        isWorking = true
        statusMsg = "جاري استعادة نسخة الوسائط..."
        scope.launch {
            val tmpFile = File(context.cacheDir, "media_backup_import_${System.currentTimeMillis()}.mtgmedia")
            try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { inp ->
                        tmpFile.outputStream().use { out -> inp.copyTo(out) }
                    }
                }
                val res = MediaBackupManager.importMediaArchive(
                    db = viewModel.db,
                    storage = viewModel.mediaStorage,
                    inputFile = tmpFile,
                    password = archivePassword.takeIf { it.isNotBlank() },
                    currentUser = currentUser,
                    onProgress = { d -> progressDone = d },
                    isCancelled = { cancelFlag.get() }
                )
                statusMsg = "تمت استعادة ${res.restoredFullCount} ملف كامل و${res.restoredThumbCount} مصغّرة • متجاهل: ${res.ignoredOrphanCount} • تالف: ${res.rejectedCorruptCount}"
                refreshStats()
            } catch (e: Exception) {
                statusMsg = e.message ?: "تعذر استعادة نسخة الوسائط"
            } finally {
                tmpFile.delete()
                isWorking = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().testTag("media_settings_page")) {
        // Feature toggles
        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("الإعدادات العامة للوسائط", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))

                MediaSwitchRow(
                    title = "تفعيل ميزة الوسائط والصور",
                    subtitle = "صور المنتجات، مستندات المشتريات، ومزامنتها (إيقافها يمنع الرفع الجديد دون حذف الموجود)",
                    checked = effectiveSettings.mediaEnabled,
                    enabled = canEditSettings,
                    tag = "media_enabled_switch"
                ) { enabled ->
                    scope.launch {
                        (context.applicationContext as com.example.MatgariApp).repository.updateSettings(
                            effectiveSettings.copy(mediaEnabled = enabled),
                            currentUser
                        )
                        MediaSyncWorker.scheduleOrCancel(context, enabled && viewModel.cloudSyncManager.isCloudLinkActive(), wifiOnly)
                        refreshStats()
                    }
                }

                MediaSwitchRow(
                    title = "إظهار المصغّرات في القوائم",
                    subtitle = "إعداد محلي لهذا الجهاز لتحسين السرعة أو توفير العرض",
                    checked = showThumbs,
                    enabled = true,
                    tag = "media_show_thumbs_switch"
                ) { viewModel.setShowThumbsInLists(it) }

                MediaSwitchRow(
                    title = "إظهار الصور في الكاشير",
                    subtitle = "إعداد محلي لعرض صور المنتجات داخل بطاقات الكاشير والسلة",
                    checked = showThumbsInPos,
                    enabled = true,
                    tag = "media_show_thumbs_pos_switch"
                ) { viewModel.setShowThumbsInPos(it) }

                MediaSwitchRow(
                    title = "مزامنة الوسائط عبر Wi-Fi فقط",
                    subtitle = "يوفّر باقة بيانات الهاتف",
                    checked = wifiOnly,
                    enabled = true,
                    tag = "media_wifi_only_switch"
                ) {
                    wifiOnly = it
                    viewModel.mediaPrefs.syncMediaOnWifiOnly = it
                    MediaSyncWorker.scheduleOrCancel(context, effectiveSettings.mediaEnabled && viewModel.cloudSyncManager.isCloudLinkActive(), it)
                }

                MediaSwitchRow(
                    title = "تنزيل الصور الكاملة تلقائياً",
                    subtitle = "عند إيقافه تُنزّل المصغّرات فقط وتُحمّل الصورة الكاملة عند فتحها",
                    checked = autoDownloadFull,
                    enabled = true,
                    tag = "media_auto_download_switch"
                ) {
                    autoDownloadFull = it
                    viewModel.mediaPrefs.autoDownloadFullImages = it
                }
            }
        }

        // Cache & stats
        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("الإحصاءات والكاش المحلي", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                stats?.let { s ->
                    Text("صور المنتجات: ${s.productImageCount} • صور التالف: ${s.damageImageCount} • مستندات الشراء: ${s.purchaseDocCount} (صور: ${s.purchaseImageCount}، PDF: ${s.purchasePdfCount})", style = MaterialTheme.typography.bodySmall)
                    Text("مساحة الكامل: ${formatBytes(s.fullDiskBytes)} • المصغّرات: ${formatBytes(s.thumbDiskBytes)}", style = MaterialTheme.typography.bodySmall)
                    Text("بانتظار الرفع: ${s.pendingUploadCount} • أخطاء: ${s.erroredCount}", style = MaterialTheme.typography.bodySmall)
                }
                Text("الحد الأقصى لكاش الصور الكاملة:", style = MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(256L, 512L, 1024L, 2048L).forEach { mb ->
                        FilterChip(
                            selected = maxCacheMb == mb,
                            onClick = {
                                maxCacheMb = mb
                                viewModel.mediaPrefs.maxFullCacheBytes = mb * 1024L * 1024L
                            },
                            label = { Text(if (mb >= 1024L) "${mb / 1024L}GB" else "${mb}MB") }
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val freed = viewModel.mediaRepository.clearFullCache()
                            statusMsg = "تم تنظيف ${formatBytes(freed)} من الكاش (مع الحفاظ على المصغّرات والملفات غير المرفوعة)"
                            refreshStats()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("media_clear_cache_btn")
                ) {
                    Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("تنظيف الكاش المحلي")
                }
            }
        }

        // Separate manual media backup
        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("النسخة الاحتياطية المنفصلة للصور والمستندات", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                Text(
                    "النسخة العادية لقاعدة البيانات تحفظ بيانات الوسائط فقط بدون الصور؛ استخدم هذا القسم لتصدير أو استعادة ملفات الصور والمستندات بشكل منفصل.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                estimate?.let { est ->
                    Text(
                        "الحجم التقديري: ${formatBytes(est.totalBytes)} (${est.fullCount} ملف كامل + ${est.thumbCount} مصغّرة)",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                OutlinedTextField(
                    value = archivePassword,
                    onValueChange = { archivePassword = it },
                    label = { Text("كلمة مرور التشفير (اختياري)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (isWorking) {
                    LinearProgressIndicator(
                        progress = { if (progressTotal > 0) progressDone.toFloat() / progressTotal.toFloat() else 0f },
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = { cancelFlag.set(true) }) { Text("إلغاء العملية") }
                }

                if (!statusMsg.isNullOrBlank()) {
                    Text(statusMsg!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }

                if (!canBackup) {
                    Text("تتطلب هذه العملية صلاحية النسخ الاحتياطي والاستعادة.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { exportLauncher.launch("matgari_media_${System.currentTimeMillis()}.mtgmedia") },
                            enabled = !isWorking,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("media_backup_export_btn")
                        ) {
                            Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("تصدير الصور")
                        }
                        OutlinedButton(
                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                            enabled = !isWorking,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("media_backup_import_btn")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("استعادة الصور")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    tag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}

private fun formatBytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb < 1.0) "${bytes / 1024L} ك.ب" else String.format(Locale.US, "%.1f م.ب", mb)
}
