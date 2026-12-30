package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.cloud.DeviceParityComparison
import com.example.cloud.EntityBalanceDiff
import com.example.cloud.ParityStatus
import com.example.cloud.SummaryMetricDiff
import com.example.ui.MainViewModel
import com.example.util.UnitPolicy
import kotlinx.coroutines.launch

/**
 * شاشة «تطابق الأجهزة» — للمقارنة والمراجعة فقط دون أي تصحيح تلقائي.
 * لا تحكم بالمطابقة أو الاختلاف إلا بعد استلام كل جهاز لجميع ملفات الآخر
 * وخلو كلا الجهازين من عمليات محلية غير مرفوعة؛ وإلا تعرض «لسه بيتزامن».
 */
@Composable
fun DeviceParityScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit = {}
) {
    val cloudManager = viewModel.cloudSyncManager
    val uiState by cloudManager.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var comparisons by remember { mutableStateOf<List<DeviceParityComparison>>(emptyList()) }
    var hasLoadedOnce by remember { mutableStateOf(false) }

    fun loadParity() {
        if (isLoading) return
        scope.launch {
            isLoading = true
            errorMessage = null
            cloudManager.refreshRepairStatus()
            val res = cloudManager.fetchDeviceParityComparisons()
            if (res.isSuccess) {
                comparisons = res.getOrThrow()
            } else {
                val err = res.exceptionOrNull()?.message.orEmpty()
                errorMessage = if (err.contains("REAUTH_REQUIRED")) {
                    "يلزم إعادة ربط حساب Google Drive أولاً لقراءة ملخصات الأجهزة."
                } else {
                    "تعذر قراءة ملخصات الأجهزة من Google Drive. تأكد من الاتصال بالإنترنت وحاول مرة أخرى."
                }
            }
            hasLoadedOnce = true
            isLoading = false
        }
    }

    LaunchedEffect(Unit) {
        loadParity()
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("device_parity_screen")
    ) {
        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                ),
                modifier = Modifier.fillMaxWidth()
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
                            imageVector = Icons.Default.CompareArrows,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "مراجعة تطابق الأجهزة",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        text = "هذه الشاشة للمقارنة والمراجعة فقط ولا تقوم بأي تصحيح تلقائي. تظهر الفروقات فقط بعد اكتمال استلام الملفات وخلو كلا الجهازين من عمليات معلّقة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { loadParity() },
                        enabled = !isLoading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("device_parity_refresh_btn")
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("جاري الفحص...")
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("تحديث المقارنة")
                        }
                    }
                }
            }
        }

        if (!errorMessage.isNullOrBlank()) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("device_parity_error_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = errorMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        val repairStatus = uiState.repairStatus
        if (repairStatus.hasMissingSegments) {
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("parity_repair_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = repairStatus.statusTitleAr,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = repairStatus.statusDetailAr,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    isLoading = true
                                    cloudManager.repairSync(allowInteractiveAuth = true)
                                    isLoading = false
                                    loadParity()
                                }
                            },
                            enabled = !isLoading,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("parity_repair_sync_btn")
                        ) {
                            Icon(Icons.Default.Build, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("إصلاح المزامنة")
                        }
                    }
                }
            }
        }

        if (hasLoadedOnce && !isLoading && errorMessage == null && comparisons.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("device_parity_empty_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Devices,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = "لا توجد أجهزة أخرى مرتبطة حالياً",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "عند ربط جهاز آخر بنفس المتجر ستظهر هنا مقارنة تفصيلية بينه وبين هذا الجهاز.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        items(comparisons, key = { it.remoteState.deviceId }) { comp ->
            DeviceParityCard(comparison = comp)
        }
    }
}

@Composable
private fun DeviceParityCard(comparison: DeviceParityComparison) {
    val (containerTint, badgeColor, icon) = when (comparison.status) {
        ParityStatus.MATCHED -> Triple(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
            MaterialTheme.colorScheme.primary,
            Icons.Default.CheckCircle
        )
        ParityStatus.SYNCING -> Triple(
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
            MaterialTheme.colorScheme.secondary,
            Icons.Default.Sync
        )
        ParityStatus.MISMATCH -> Triple(
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
            MaterialTheme.colorScheme.error,
            Icons.Default.WarningAmber
        )
        ParityStatus.UNAVAILABLE -> Triple(
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            MaterialTheme.colorScheme.onSurfaceVariant,
            Icons.Default.HelpOutline
        )
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("parity_card_${comparison.remoteState.deviceId}")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = badgeColor)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = comparison.remoteState.deviceName.ifBlank { comparison.remoteState.deviceId },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "معرّف الجهاز: #${comparison.remoteState.deviceIndex}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = containerTint
                ) {
                    Text(
                        text = comparison.statusLabelAr,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = badgeColor,
                        modifier = Modifier
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("parity_status_${comparison.remoteState.deviceId}")
                    )
                }
            }

            Text(
                text = comparison.reasonAr,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (comparison.summaryDiffs.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = "ملخص الحركات (المحلي مقابل الجهاز الآخر)",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                )
                comparison.summaryDiffs.forEach { metric ->
                    SummaryMetricRow(metric)
                }
            }

            if (comparison.productDiffs.isNotEmpty()) {
                EntityDiffSection(titleAr = "فروقات مخزون الأصناف", diffs = comparison.productDiffs, isQty = true)
            }
            if (comparison.customerDiffs.isNotEmpty()) {
                EntityDiffSection(titleAr = "فروقات أرصدة العملاء", diffs = comparison.customerDiffs, isQty = false)
            }
            if (comparison.accountDiffs.isNotEmpty()) {
                EntityDiffSection(titleAr = "فروقات أرصدة الحسابات والخزينة", diffs = comparison.accountDiffs, isQty = false)
            }
        }
    }
}

@Composable
private fun SummaryMetricRow(metric: SummaryMetricDiff) {
    val highlightColor = if (metric.hasDiff) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (metric.hasDiff) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = metric.labelAr,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = highlightColor
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "هذا الجهاز: ${metric.localCount} (${formatAmount(metric.localTotal)})",
                    style = MaterialTheme.typography.bodySmall,
                    color = highlightColor
                )
                Text(
                    text = "الآخر: ${metric.remoteCount} (${formatAmount(metric.remoteTotal)})",
                    style = MaterialTheme.typography.bodySmall,
                    color = highlightColor
                )
            }
        }
    }
}

@Composable
private fun EntityDiffSection(
    titleAr: String,
    diffs: List<EntityBalanceDiff>,
    isQty: Boolean
) {
    HorizontalDivider()
    Text(
        text = "$titleAr (${diffs.size})",
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.error
    )
    diffs.forEach { diff ->
        val localLabel = if (diff.missingOnLocal) "غير موجود" else if (isQty) UnitPolicy.roundQty(diff.localValue).toString() else formatAmount(diff.localValue)
        val remoteLabel = if (diff.missingOnRemote) "غير موجود" else if (isQty) UnitPolicy.roundQty(diff.remoteValue).toString() else formatAmount(diff.remoteValue)
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.22f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = diff.name.ifBlank { diff.id },
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = diff.id,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text("محلي: $localLabel", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
                    Text("آخر: $remoteLabel", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
