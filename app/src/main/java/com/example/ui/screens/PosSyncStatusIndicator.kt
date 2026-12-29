package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.MatgariApp
import com.example.cloud.CloudSyncUiState
import com.example.cloud.lan.LanConnectionState
import com.example.cloud.lan.LanHubForegroundService
import com.example.cloud.lan.LanRuntimeStatus
import com.example.cloud.lan.LanTlsClient
import com.example.ui.MainViewModel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class PosSyncMode {
    SYNCING,
    SYNCED,
    PENDING,
    OFFLINE,
    NOT_LINKED
}

data class PosSyncDisplayState(
    val mode: PosSyncMode,
    val sourceLabelAr: String,
    val statusLabelAr: String,
    val pendingCount: Int,
    val isLanConfigured: Boolean,
    val isDriveConfigured: Boolean,
    val lanPendingCount: Int,
    val drivePendingCount: Int,
    val lastSyncAtMs: Long,
    val lastErrorAr: String?,
    val canSyncNow: Boolean
)

/**
 * دالة نقية لحساب حالة مؤشر المزامنة في شاشة البيع بدون أي استعلامات أو عمليات ثقيلة.
 */
fun computePosSyncDisplayState(
    cloudState: CloudSyncUiState,
    pendingOutboxCount: Int,
    lanStatus: LanRuntimeStatus,
    isHubRunning: Boolean,
    pendingLanCount: Int
): PosSyncDisplayState {
    val isLanActive = lanStatus.isPaired || isHubRunning
    val isDriveActive = cloudState.isLinkedActive
    val sourceLabel = when {
        isLanActive && isDriveActive -> "محلي + Drive"
        isLanActive -> "محلي"
        isDriveActive -> "Drive"
        else -> "بدون مزامنة"
    }

    val effectiveDrivePending = if (isDriveActive) maxOf(pendingOutboxCount, cloudState.pendingChangesCount) else 0
    val effectiveLanPending = if (lanStatus.isPaired) pendingLanCount else 0
    val totalPending = when {
        isLanActive && isDriveActive -> maxOf(effectiveDrivePending, effectiveLanPending)
        isLanActive -> effectiveLanPending
        isDriveActive -> effectiveDrivePending
        else -> 0
    }

    val isSyncing = (isDriveActive && cloudState.isSyncing) || (isLanActive && lanStatus.isSyncing)
    val driveOffline = isDriveActive && !cloudState.isOnline
    val lanOffline = lanStatus.isPaired && lanStatus.hubReachable == false
    val allConfiguredOffline = when {
        isLanActive && isDriveActive -> {
            val lanDown = lanStatus.isPaired && lanStatus.hubReachable == false
            val driveDown = !cloudState.isOnline
            if (isHubRunning) driveDown else (lanDown && driveDown)
        }
        lanStatus.isPaired -> lanOffline
        isDriveActive -> driveOffline
        else -> false
    }

    val mode = when {
        !isLanActive && !isDriveActive -> PosSyncMode.NOT_LINKED
        isSyncing -> PosSyncMode.SYNCING
        allConfiguredOffline -> PosSyncMode.OFFLINE
        totalPending > 0 -> PosSyncMode.PENDING
        else -> PosSyncMode.SYNCED
    }

    val isLanRetrying = lanStatus.isPaired && lanStatus.connectionState == LanConnectionState.RETRYING
    val statusLabel = when (mode) {
        PosSyncMode.SYNCING -> "جارٍ…"
        PosSyncMode.SYNCED -> "متزامن"
        PosSyncMode.PENDING -> "معلّق ($totalPending)"
        PosSyncMode.OFFLINE -> if (isLanRetrying) "بيعيد المحاولة" else "أوفلاين"
        PosSyncMode.NOT_LINKED -> "غير مربوط"
    }

    val lastSyncTs = maxOf(
        if (isDriveActive) cloudState.lastSyncTimestampMillis else 0L,
        if (isLanActive) lanStatus.lastSyncAtMs else 0L
    )
    val err = when {
        mode == PosSyncMode.OFFLINE && lanStatus.isPaired && !lanStatus.lastErrorAr.isNullOrBlank() -> lanStatus.lastErrorAr
        isDriveActive && !cloudState.errorMessageAr.isNullOrBlank() -> cloudState.errorMessageAr
        lanStatus.isPaired && !lanStatus.lastErrorAr.isNullOrBlank() -> lanStatus.lastErrorAr
        else -> null
    }

    val canSync = (lanStatus.isPaired || (isDriveActive && cloudState.canSyncNow)) && !isSyncing

    return PosSyncDisplayState(
        mode = mode,
        sourceLabelAr = sourceLabel,
        statusLabelAr = statusLabel,
        pendingCount = totalPending,
        isLanConfigured = isLanActive,
        isDriveConfigured = isDriveActive,
        lanPendingCount = effectiveLanPending,
        drivePendingCount = effectiveDrivePending,
        lastSyncAtMs = lastSyncTs,
        lastErrorAr = err,
        canSyncNow = canSync
    )
}

/**
 * مؤشر مزامنة صغير وغير معطّل في شاشة البيع:
 * - يقرأ من StateFlows خفيفة في الذاكرة + استعلامي COUNT مفهرسين على IO.
 * - لا ينفّذ أي عمليات ثقيلة ولا يوقف البيع أبداً.
 * - الضغط عليه يفتح لوحة التفاصيل وزر «زامن الآن».
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PosSyncStatusIndicator(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val app = context.applicationContext as? MatgariApp
    val scope = rememberCoroutineScope()

    val cloudState by viewModel.cloudSyncManager.state.collectAsStateWithLifecycle()
    val pendingOutboxCount by remember(viewModel.cloudSyncManager, viewModel.cloudSyncManager.syncEngine) {
        viewModel.cloudSyncManager.pendingOutboxCountFlow
    }.collectAsStateWithLifecycle(initialValue = 0)

    val hubServiceState by LanHubForegroundService.state.collectAsStateWithLifecycle()
    val lanStatus by remember(app) {
        app?.lanSyncCoordinator?.runtimeStatus ?: kotlinx.coroutines.flow.MutableStateFlow(LanRuntimeStatus())
    }.collectAsStateWithLifecycle()

    val pendingLanFlow = remember(app, lanStatus.isPaired, lanStatus.lastSyncAtMs) {
        if (app != null && lanStatus.isPaired) {
            app.lanSyncCoordinator.observeLocalPendingPushCount()
        } else {
            flowOf(0)
        }
    }
    val pendingLanCount by pendingLanFlow.collectAsStateWithLifecycle(initialValue = 0)

    val display = remember(cloudState, pendingOutboxCount, lanStatus, hubServiceState.isRunning, pendingLanCount) {
        computePosSyncDisplayState(
            cloudState = cloudState,
            pendingOutboxCount = pendingOutboxCount,
            lanStatus = lanStatus,
            isHubRunning = hubServiceState.isRunning,
            pendingLanCount = pendingLanCount
        )
    }

    var showSheet by remember { mutableStateOf(false) }
    var syncFeedbackAr by remember { mutableStateOf<String?>(null) }

    val (containerColor, contentColor, icon) = when (display.mode) {
        PosSyncMode.SYNCED -> Triple(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
            MaterialTheme.colorScheme.onPrimaryContainer,
            Icons.Default.CloudDone
        )
        PosSyncMode.SYNCING -> Triple(
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f),
            MaterialTheme.colorScheme.onSecondaryContainer,
            Icons.Default.Sync
        )
        PosSyncMode.PENDING -> Triple(
            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f),
            MaterialTheme.colorScheme.onTertiaryContainer,
            Icons.Default.CloudUpload
        )
        PosSyncMode.OFFLINE -> Triple(
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
            MaterialTheme.colorScheme.onErrorContainer,
            Icons.Default.CloudOff
        )
        PosSyncMode.NOT_LINKED -> Triple(
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
            Icons.Default.Smartphone
        )
    }

    val effectiveIcon = if (display.isLanConfigured && !display.isDriveConfigured) {
        when (display.mode) {
            PosSyncMode.OFFLINE -> Icons.Default.WifiOff
            else -> Icons.Default.Wifi
        }
    } else {
        icon
    }

    Surface(
        onClick = {
            syncFeedbackAr = null
            showSheet = true
        },
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.22f)),
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag("pos_sync_indicator_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (display.mode == PosSyncMode.SYNCING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = contentColor
                )
            } else {
                Icon(
                    imageVector = effectiveIcon,
                    contentDescription = "حالة المزامنة: ${display.statusLabelAr}",
                    tint = contentColor,
                    modifier = Modifier.size(15.dp)
                )
            }
            Text(
                text = if (display.mode == PosSyncMode.NOT_LINKED) {
                    "محلي فقط"
                } else {
                    "${display.statusLabelAr} • ${display.sourceLabelAr}"
                },
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                ),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    if (showSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSheet = false },
            modifier = Modifier.testTag("pos_sync_status_sheet")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = containerColor,
                        modifier = Modifier.size(44.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = effectiveIcon,
                                contentDescription = display.statusLabelAr,
                                tint = contentColor
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when (display.mode) {
                                PosSyncMode.SYNCED -> "البيانات متزامنة"
                                PosSyncMode.SYNCING -> "جارٍ المزامنة في الخلفية…"
                                PosSyncMode.PENDING -> "توجد ${display.pendingCount} عمليات بانتظار المزامنة"
                                PosSyncMode.OFFLINE -> "أنت تعمل أوفلاين حالياً"
                                PosSyncMode.NOT_LINKED -> "الجهاز يعمل محلياً فقط"
                            },
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "مصدر الاتصال: ${display.sourceLabelAr}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Detail rows
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SyncDetailRow(
                            label = "العمليات المعلّقة",
                            value = if (display.pendingCount == 0) "لا يوجد (0)" else "${display.pendingCount} عملية"
                        )
                        if (display.isLanConfigured) {
                            SyncDetailRow(
                                label = "الشبكة المحلية (واي فاي)",
                                value = when {
                                    hubServiceState.isRunning -> "هذا الجهاز هو الرئيسي (Hub)"
                                    lanStatus.connectionState == LanConnectionState.CONNECTED -> "متصل بالرئيسي"
                                    lanStatus.connectionState == LanConnectionState.RETRYING -> "بيعيد المحاولة (محاولة ${lanStatus.retryAttempt})"
                                    lanStatus.hubReachable == true -> "متصل بالرئيسي"
                                    lanStatus.hubReachable == false -> "غير متصل بالرئيسي"
                                    else -> "مربوط بجهاز رئيسي"
                                }
                            )
                        }
                        if (display.isDriveConfigured) {
                            SyncDetailRow(
                                label = "Google Drive",
                                value = if (cloudState.isOnline) "متاح (معلّق: ${display.drivePendingCount})" else "لا يوجد إنترنت"
                            )
                        }
                        SyncDetailRow(
                            label = "آخر مزامنة",
                            value = if (display.lastSyncAtMs > 0L) {
                                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(display.lastSyncAtMs))
                            } else {
                                "لم تتم بعد"
                            }
                        )
                    }
                }

                if (!display.lastErrorAr.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = display.lastErrorAr,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                if (!syncFeedbackAr.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = syncFeedbackAr.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                if (display.isLanConfigured || display.isDriveConfigured) {
                    Button(
                        onClick = {
                            syncFeedbackAr = "بدأت المزامنة في الخلفية — يمكنك متابعة البيع طبيعياً."
                            scope.launch {
                                if (app != null && app.lanSyncPrefs.isPairedToHub) {
                                    if (app.lanSyncPrefs.needsInitialSnapshot) {
                                        syncFeedbackAr = "يلزم استكمال تنزيل نسخة المتجر الكاملة من إعدادات المزامنة أولاً."
                                    } else {
                                        val lanRes = app.lanPeerAutoSyncController.triggerSyncOnce(rediscoverOnFailure = true)
                                        if (lanRes != null) {
                                            syncFeedbackAr = lanRes.messageAr
                                        }
                                    }
                                }
                                if (cloudState.isLinkedActive && cloudState.canSyncNow) {
                                    val driveRes = viewModel.cloudSyncManager.syncNow(manual = true)
                                    if (driveRes.isFailure) {
                                        val msg = driveRes.exceptionOrNull()?.message ?: "تعذّرت مزامنة Drive"
                                        syncFeedbackAr = if (syncFeedbackAr.isNullOrBlank()) msg else "$syncFeedbackAr\nDrive: $msg"
                                    } else if (app?.lanSyncPrefs?.isPairedToHub != true) {
                                        syncFeedbackAr = "اكتملت المزامنة عبر Google Drive بنجاح."
                                    }
                                }
                            }
                        },
                        enabled = display.canSyncNow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("pos_sync_now_btn")
                    ) {
                        if (display.mode == PosSyncMode.SYNCING) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(Icons.Default.Sync, contentDescription = "زامن الآن")
                        }
                        Spacer(Modifier.width(8.dp))
                        Text("زامن الآن", fontWeight = FontWeight.Bold)
                    }
                }

                Text(
                    text = "ملاحظة: مؤشر المزامنة لا يعطّل البيع أبداً. إذا انقطع الاتصال يمكنك إصدار الفواتير بشكل طبيعي وستُرسل تلقائياً عند العودة.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SyncDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
