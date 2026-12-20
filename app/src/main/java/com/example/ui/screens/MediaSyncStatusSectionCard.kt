package com.example.ui.screens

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
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.MatgariApp
import com.example.cloud.MediaSyncStatusSnapshot
import com.example.cloud.MediaSyncWorker
import com.example.ui.MainViewModel
import com.example.util.media.MediaPrefs
import kotlinx.coroutines.launch

/**
 * بطاقة حالة مزامنة الوسائط داخل صفحة «المزامنة عبر Google Drive»:
 * تعرض المعلّق للرفع/التنزيل، الأخطاء مع زر إعادة المحاولة، تقدير المساحة على Drive وتحذير 500 ميجابايت.
 */
@Composable
internal fun MediaSyncStatusSectionCard(viewModel: MainViewModel) {
    val context = LocalContext.current
    val app = context.applicationContext as MatgariApp
    val scope = rememberCoroutineScope()

    var snapshot by remember { mutableStateOf<MediaSyncStatusSnapshot?>(null) }
    var isRefreshing by remember { mutableStateOf(false) }

    suspend fun reload() {
        snapshot = app.mediaSyncCoordinator.getStatusSnapshot()
    }

    LaunchedEffect(Unit) {
        reload()
    }

    val state = snapshot ?: return

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cloud_media_sync_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PermMedia,
                    contentDescription = "مزامنة الوسائط",
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "الوسائط والصور على Drive",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = if (state.mediaEnabled) {
                            if (app.mediaPrefs.syncMediaOnWifiOnly) "مزامنة منفصلة • Wi-Fi فقط" else "مزامنة منفصلة • أي اتصال"
                        } else {
                            "الميزة متوقفة (فعّلها من الإعدادات ← الوسائط)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (state.mediaEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MediaMetricChip(
                        label = "بانتظار الرفع",
                        value = state.pendingUploadCount.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    MediaMetricChip(
                        label = "مصغّرات ناقصة",
                        value = state.pendingDownloadThumbCount.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    MediaMetricChip(
                        label = "كاملة ناقصة",
                        value = state.pendingDownloadFullCount.toString(),
                        modifier = Modifier.weight(1f)
                    )
                }

                val sizeMb = state.driveBytesEstimate / (1024.0 * 1024.0)
                val sizeLabel = if (sizeMb < 1.0) {
                    "${state.driveBytesEstimate / 1024L} كيلوبايت"
                } else {
                    String.format(java.util.Locale.US, "%.1f ميجابايت", sizeMb)
                }
                Text(
                    text = "تقدير مساحة الوسائط على Drive: $sizeLabel (مشفّرة بالكامل)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (state.showSizeWarning) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_media_size_warning")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "تحذير حجم الوسائط",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "تجاوزت الوسائط على Drive حد ${MediaPrefs.DRIVE_MEDIA_WARNING_BYTES / (1024 * 1024)} ميجابايت — فكّر بتنظيف الصور القديمة أو أخذ نسخة احتياطية منفصلة.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }

                if (state.erroredCount > 0 && !state.lastErrorAr.isNullOrBlank()) {
                    Text(
                        text = "أخطاء (${state.erroredCount}): ${state.lastErrorAr}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                OutlinedButton(
                    onClick = {
                        if (isRefreshing) return@OutlinedButton
                        isRefreshing = true
                        scope.launch {
                            try {
                                viewModel.db.mediaDao().clearAllErrors()
                                MediaSyncWorker.enqueueNow(context, app.mediaPrefs.syncMediaOnWifiOnly)
                                val authRes = viewModel.cloudSyncManager.driveAuthProvider.authorizeDriveAppData(allowInteractiveResolution = false)
                                val token = (authRes as? com.example.cloud.DriveAuthResult.Authorized)?.accessToken
                                if (!token.isNullOrBlank()) {
                                    app.mediaSyncCoordinator.syncMedia(token)
                                }
                                reload()
                            } finally {
                                isRefreshing = false
                            }
                        }
                    },
                    enabled = !isRefreshing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("cloud_media_retry_btn")
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (state.erroredCount > 0) "إعادة محاولة مزامنة الوسائط" else "مزامنة الوسائط الآن")
                }
            }
        }
    }
}

@Composable
private fun MediaMetricChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
