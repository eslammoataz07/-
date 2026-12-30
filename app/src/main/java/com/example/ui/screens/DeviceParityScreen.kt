package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.cloud.CustomerLedgerParityDiff
import com.example.cloud.DeviceParityComparison
import com.example.cloud.EntityBalanceDiff
import com.example.cloud.MergeConflictChoice
import com.example.cloud.MissingRecordMergePreview
import com.example.cloud.OrderParityDiff
import com.example.cloud.ParityStatus
import com.example.cloud.RecordMergeConflict
import com.example.cloud.ReferenceAdoptionPreview
import com.example.cloud.SummaryMetricDiff
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.util.UnitPolicy
import kotlinx.coroutines.launch

/**
 * شاشة «تطابق الأجهزة» — مقارنة الطلبات الأونلاين وقيود `customer_ledger` والأرصدة،
 * مع تصدير التقرير وزر المدير «اعتماد هذا الجهاز كمرجع».
 */
@Composable
fun DeviceParityScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit = {}
) {
    val cloudManager = viewModel.cloudSyncManager
    val uiState by cloudManager.state.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val isManager = currentUser?.role == UserRole.ADMIN.name
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var isLoading by remember { mutableStateOf(false) }
    var isWorkingReference by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var infoBanner by remember { mutableStateOf<String?>(null) }
    var comparisons by remember { mutableStateOf<List<DeviceParityComparison>>(emptyList()) }
    var hasLoadedOnce by remember { mutableStateOf(false) }
    var showPublishRefDialog by remember { mutableStateOf(false) }
    var showAdoptRefDialog by remember { mutableStateOf(false) }
    var isLoadingMergePreview by remember { mutableStateOf(false) }
    var isExecutingMerge by remember { mutableStateOf(false) }
    var mergePreview by remember { mutableStateOf<MissingRecordMergePreview?>(null) }
    var pendingExportText by remember { mutableStateOf<String?>(null) }

    val exportReportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val text = pendingExportText
        pendingExportText = null
        if (uri == null || text == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
            } ?: error("تعذر فتح ملف التصدير")
        }.onSuccess {
            infoBanner = "تم تصدير تقرير تطابق الأجهزة بنجاح."
            errorMessage = null
        }.onFailure { err ->
            errorMessage = "تعذر تصدير التقرير: ${err.message ?: "خطأ غير معروف"}"
        }
    }

    fun loadParity() {
        if (isLoading) return
        scope.launch {
            isLoading = true
            errorMessage = null
            cloudManager.refreshRepairStatus()
            cloudManager.checkPendingReferenceSnapshot()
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

    val pendingRef = uiState.pendingReferencePreview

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
                        text = "تقارن هذه الشاشة المبيعات والمرتجعات والتحصيلات والطلبات الأونلاين وقيود customer_ledger بالمعرّف والمخزون والأرصدة. لا يتم أي تعديل تلقائي دون تأكيد صريح.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { loadParity() },
                        enabled = !isLoading && !isWorkingReference,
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
                    OutlinedButton(
                        onClick = {
                            val report = cloudManager.exportParityReportText(comparisons)
                            pendingExportText = report
                            exportReportLauncher.launch("matgari_parity_report_${System.currentTimeMillis()}.txt")
                        },
                        enabled = comparisons.isNotEmpty() && !isLoading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("device_parity_export_btn")
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("تصدير تقرير الفروقات")
                    }
                    OutlinedButton(
                        onClick = {
                            if (isLoadingMergePreview || isExecutingMerge) return@OutlinedButton
                            scope.launch {
                                isLoadingMergePreview = true
                                errorMessage = null
                                val res = cloudManager.previewMissingRecordMerge()
                                if (res.isSuccess) {
                                    mergePreview = res.getOrThrow()
                                } else {
                                    val err = res.exceptionOrNull()?.message.orEmpty()
                                    errorMessage = if (err.contains("REAUTH_REQUIRED")) {
                                        "يلزم إعادة ربط حساب Google Drive أولاً لمعاينة السجلات الناقصة."
                                    } else {
                                        "تعذر تجهيز معاينة دمج السجلات الناقصة: ${err.ifBlank { "تحقق من الاتصال بالإنترنت." }}"
                                    }
                                }
                                isLoadingMergePreview = false
                            }
                        },
                        enabled = !isLoading && !isWorkingReference && !isLoadingMergePreview && !isExecutingMerge,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("merge_missing_records_btn")
                    ) {
                        if (isLoadingMergePreview || isExecutingMerge) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(if (isExecutingMerge) "جاري الدمج..." else "جاري فحص السجلات الناقصة...")
                        } else {
                            Icon(Icons.Default.MergeType, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("دمج السجلات الناقصة")
                        }
                    }
                    if (isManager) {
                        FilledTonalButton(
                            onClick = { showPublishRefDialog = true },
                            enabled = !isLoading && !isWorkingReference && !isExecutingMerge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("publish_reference_snapshot_btn")
                        ) {
                            if (isWorkingReference) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("جاري نشر المرجع...")
                            } else {
                                Icon(Icons.Default.Verified, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("اعتماد هذا الجهاز كمرجع")
                            }
                        }
                    }
                }
            }
        }

        if (pendingRef != null) {
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pending_reference_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.VerifiedUser,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Text(
                                text = "توجد نسخة مرجع جديدة (#${pendingRef.referenceEpoch}) من «${pendingRef.referenceDeviceName}»",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        Text(
                            text = "الفروق المكتشفة: ${pendingRef.orderDiffs.size} طلب • ${pendingRef.ledgerDiffs.size} قيد عميل • ${pendingRef.customerDiffs.size} عميل • ${pendingRef.productDiffs.size} صنف • ${pendingRef.accountDiffs.size} حساب. " +
                                "عمليات على هذا الجهاز فقط: ${pendingRef.localOnlyRecords.size} (منها ${pendingRef.pendingOutboxCount} عملية محلية غير مرفوعة).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Button(
                            onClick = { showAdoptRefDialog = true },
                            enabled = !isWorkingReference,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("review_adopt_reference_btn")
                        ) {
                            Icon(Icons.Default.FactCheck, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("مراجعة الفروق واعتماد المرجع")
                        }
                    }
                }
            }
        }

        if (!infoBanner.isNullOrBlank()) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("device_parity_info_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = infoBanner.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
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

    val activeMergePreview = mergePreview
    if (activeMergePreview != null) {
        MergeMissingRecordsDialog(
            preview = activeMergePreview,
            isManager = isManager,
            isRefreshing = isLoadingMergePreview,
            isWorking = isExecutingMerge,
            onDismiss = { if (!isExecutingMerge) mergePreview = null },
            onRefresh = { forceNewRequest ->
                if (isLoadingMergePreview || isExecutingMerge) return@MergeMissingRecordsDialog
                scope.launch {
                    isLoadingMergePreview = true
                    errorMessage = null
                    val res = cloudManager.previewMissingRecordMerge(forceNewRequest = forceNewRequest)
                    if (res.isSuccess) {
                        mergePreview = res.getOrThrow()
                    } else {
                        errorMessage = res.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                            ?: "تعذر تحديث معاينة دمج السجلات الناقصة."
                    }
                    isLoadingMergePreview = false
                }
            },
            onConfirm = { choices ->
                scope.launch {
                    isExecutingMerge = true
                    errorMessage = null
                    val res = cloudManager.executeMissingRecordMerge(choices)
                    isExecutingMerge = false
                    if (res.isSuccess) {
                        val out = res.getOrThrow()
                        mergePreview = null
                        infoBanner = buildString {
                            append("تم تنفيذ دمج السجلات الناقصة بنجاح: ")
                            append("أُرسل ${out.missingRecordsSent} عملية (${out.enqueuedBundleRows} سجل)، ")
                            append("استُلم ${out.pulledAfterSync} سجل، ")
                            append("تُجاهِل ${out.skippedTombstonedCount} محذوف عمداً.")
                            if (out.conflictsKeptLocal + out.conflictsAdoptedRemote + out.conflictsSkipped > 0) {
                                append(" التعارضات (محلي: ${out.conflictsKeptLocal} • آخر: ${out.conflictsAdoptedRemote} • بدون تعديل: ${out.conflictsSkipped}).")
                            }
                            if (!out.safetyBackupPath.isNullOrBlank()) {
                                append("\nنسخة الأمان: ${out.safetyBackupPath}")
                            }
                        }
                        loadParity()
                    } else {
                        errorMessage = res.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                            ?: "تعذر تنفيذ دمج السجلات الناقصة. لم يتم تعديل البيانات."
                    }
                }
            }
        )
    }

    if (showPublishRefDialog) {
        AlertDialog(
            onDismissRequest = { showPublishRefDialog = false },
            title = { Text("اعتماد هذا الجهاز كمرجع") },
            text = {
                Text(
                    "سيتم تنفيذ مزامنة كاملة أولاً ثم رفع لقطة كاملة جديدة من هذا الجهاز برقم مرجع جديد على Google Drive. " +
                        "كل جهاز آخر سيستعرض الفروق والعمليات الخاصة به ويطلب تأكيداً صريحاً مع نسخة احتياطية وتصدير قبل الاستبدال."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showPublishRefDialog = false
                        scope.launch {
                            isWorkingReference = true
                            errorMessage = null
                            infoBanner = null
                            val res = cloudManager.publishReferenceSnapshot(currentUser)
                            isWorkingReference = false
                            if (res.isSuccess) {
                                val meta = res.getOrThrow()
                                infoBanner = "تم نشر المرجع #${meta.referenceEpoch} بنجاح."
                                loadParity()
                            } else {
                                errorMessage = res.exceptionOrNull()?.message ?: "تعذر نشر المرجع."
                            }
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_publish_reference_btn")
                ) {
                    Text("مزامنة ونشر المرجع")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showPublishRefDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("إلغاء")
                }
            }
        )
    }

    if (showAdoptRefDialog && pendingRef != null) {
        AdoptReferenceDialog(
            preview = pendingRef,
            isWorking = isWorkingReference,
            onDismiss = { showAdoptRefDialog = false },
            onConfirm = {
                scope.launch {
                    isWorkingReference = true
                    errorMessage = null
                    infoBanner = null
                    val res = cloudManager.adoptReferenceSnapshot(pendingRef.referenceEpoch)
                    isWorkingReference = false
                    showAdoptRefDialog = false
                    if (res.isSuccess) {
                        val outcome = res.getOrThrow()
                        val exportNote = outcome.exportedReportPath?.let { "\nتقرير السجلات المحلية: $it" }.orEmpty()
                        infoBanner = "تم اعتماد المرجع #${outcome.referenceEpoch} وحفظ نسخة أمان محلية.$exportNote"
                        loadParity()
                    } else {
                        errorMessage = res.exceptionOrNull()?.message ?: "تعذر اعتماد المرجع. لم تتغير أي بيانات محلية."
                    }
                }
            }
        )
    }
}

@Composable
private fun AdoptReferenceDialog(
    preview: ReferenceAdoptionPreview,
    isWorking: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isWorking) onDismiss() },
        title = {
            Text("تأكيد اعتماد المرجع #${preview.referenceEpoch}")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "المصدر: ${preview.referenceDeviceName}",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "الفروق: ${preview.orderDiffs.size} طلب • ${preview.ledgerDiffs.size} قيد customer_ledger • " +
                        "${preview.customerDiffs.size} عميل • ${preview.productDiffs.size} صنف • ${preview.accountDiffs.size} حساب.",
                    style = MaterialTheme.typography.bodySmall
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "• سيتم أخذ نسخة احتياطية محلية مؤكدة قبل أي تغيير.\n" +
                            "• سيتم الاحتفاظ بالعمليات المحلية غير المرفوعة (${preview.pendingOutboxCount}) وإعادة تطبيقها بعد المرجع.\n" +
                            "• لو فشل التحميل أو النسخة الاحتياطية فلن تتغير أي بيانات.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
                if (preview.localOnlyRecords.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "سجلات موجودة على هذا الجهاز فقط (${preview.localOnlyRecords.size}) — ستُصدَّر لملف قبل الاستبدال:",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "مرفوعة سابقاً لكنها ليست بالمرجع: ${preview.uploadedLocalOnlyCount} • غير مرفوعة (ستُعاد): ${preview.pendingLocalOnlyCount}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            preview.localOnlyRecords.take(15).forEach { rec ->
                                val badge = if (rec.isPendingOutbox) "[محلية ستُعاد]" else "[ستُصدَّر]"
                                Text(
                                    text = "• $badge ${rec.labelAr} (${rec.id}): ${rec.summaryAr}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            if (preview.localOnlyRecords.size > 15) {
                                Text(
                                    text = "...و ${preview.localOnlyRecords.size - 15} سجل إضافي داخل ملف التصدير.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isWorking,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("confirm_adopt_reference_btn")
            ) {
                if (isWorking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text("نسخة احتياطية واعتماد")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isWorking,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("لاحقاً")
            }
        }
    )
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

            if (comparison.orderDiffs.isNotEmpty()) {
                OrderParityDiffSection(diffs = comparison.orderDiffs)
            }
            if (comparison.ledgerDiffs.isNotEmpty()) {
                CustomerLedgerDiffSection(diffs = comparison.ledgerDiffs)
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
private fun OrderParityDiffSection(diffs: List<OrderParityDiff>) {
    HorizontalDivider()
    Text(
        text = "فروقات الطلبات الأونلاين (${diffs.size})",
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.error
    )
    diffs.forEach { diff ->
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.22f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "طلب #${diff.orderNumber} • ${diff.customerName.ifBlank { diff.id }} (${diff.changedFieldsAr.joinToString("، ")})",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.error
                )
                Text(
                    text = diff.id,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text("محلي: ${diff.localSummaryAr}", style = MaterialTheme.typography.labelSmall)
                Text("آخر: ${diff.remoteSummaryAr}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun CustomerLedgerDiffSection(diffs: List<CustomerLedgerParityDiff>) {
    HorizontalDivider()
    Text(
        text = "فروقات قيود كشف حساب العملاء customer_ledger (${diffs.size})",
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.error
    )
    diffs.forEach { diff ->
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.22f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "قيد ${diff.id} (${diff.changedFieldsAr.joinToString("، ")})",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.error
                )
                Text("محلي: ${diff.localSummaryAr}", style = MaterialTheme.typography.labelSmall)
                Text("آخر: ${diff.remoteSummaryAr}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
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

private fun formatManifestTimestamp(tsMs: Long): String {
    if (tsMs <= 0L) return "غير متوفر"
    return runCatching {
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(tsMs))
    }.getOrDefault(tsMs.toString())
}

@Composable
private fun MergeMissingRecordsDialog(
    preview: MissingRecordMergePreview,
    isManager: Boolean,
    isRefreshing: Boolean,
    isWorking: Boolean,
    onDismiss: () -> Unit,
    onRefresh: (forceNewRequest: Boolean) -> Unit,
    onConfirm: (Map<String, MergeConflictChoice>) -> Unit
) {
    val choices = remember(preview) {
        mutableStateMapOf<String, MergeConflictChoice>().apply {
            preview.conflicts.forEach { c -> this[c.key] = MergeConflictChoice.SKIP }
        }
    }
    val hasSelectedConflictResolution = choices.values.any { it != MergeConflictChoice.SKIP }
    val canExecute = preview.canExecuteMerge && (preview.totalMissingOnPeers > 0 || hasSelectedConflictResolution)
    val nonZeroTables = remember(preview) {
        preview.tableCounts.filter {
            it.missingOnPeersCount > 0 ||
                it.missingOnLocalCount > 0 ||
                it.skippedTombstonedCount > 0 ||
                it.conflictCount > 0
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "معاينة دمج السجلات الناقصة",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "الأجهزة المقارَنة: ${preview.peerCount} جهاز",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        preview.activeMergeRequest?.let { req ->
                            Text(
                                text = "طلب الدمج الحالي: ${formatManifestTimestamp(req.requestedAt)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Text(
                            text = "• ناقص عند الآخرين (سيُعاد إرساله عبر sync_outbox بنفس الـ ID): ${preview.totalMissingOnPeers}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "• ناقص على هذا الجهاز (يُرسل من الجهاز الآخر عند الدمج): ${preview.totalMissingOnLocal}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "• متجاهَل لأنه محذوف عمداً (sync_tombstones): ${preview.totalSkippedTombstoned}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "• تعارض قيم لنفس الـ ID (لن يُعدَّل تلقائياً): ${preview.totalConflicts}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (preview.totalConflicts > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                if (preview.peerManifestStatuses.isNotEmpty()) {
                    Text(
                        text = "حالة قوائم الأجهزة:",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    preview.peerManifestStatuses.forEach { st ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (st.isFresh) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                            } else {
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "${st.deviceName} • ${if (st.isFresh) "محدّثة" else "قديمة / غير متاحة"}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (st.isFresh) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = if (st.hasManifest) {
                                        "وقت القائمة: ${formatManifestTimestamp(st.generatedAt)}"
                                    } else {
                                        "لم يرفع الجهاز قائمته بعد"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                st.staleReasonAr?.let { reason ->
                                    Text(
                                        text = reason,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }

                if (preview.hasStaleOrMissingPeerManifests) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "تم إيقاف الدمج مؤقتاً لأن قائمة أحد الأجهزة قديمة أو لم تُرفع بعد. نفّذ مزامنة على باقي الأجهزة ثم اضغط «تحديث الحالة».",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(8.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onRefresh(false) },
                        enabled = !isRefreshing && !isWorking,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("refresh_merge_preview_btn")
                    ) {
                        Text(if (isRefreshing) "جاري..." else "تحديث الحالة", style = MaterialTheme.typography.labelSmall)
                    }
                    if (isManager) {
                        OutlinedButton(
                            onClick = { onRefresh(true) },
                            enabled = !isRefreshing && !isWorking,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("new_merge_request_btn")
                        ) {
                            Text("طلب قوائم جديدة", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                if (preview.peerCount == 0) {
                    Text(
                        text = "لا توجد قوائم سجلات من أجهزة أخرى بعد. تم نشر طلب الدمج على Drive — نفّذ مزامنة على الجهاز الآخر ثم اضغط «تحديث الحالة».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (nonZeroTables.isEmpty()) {
                    Text(
                        text = "كل السجلات المتزامنة متطابقة بين هذا الجهاز والأجهزة الأخرى (لا يوجد أي سجل ناقص أو مختلف).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    Text(
                        text = "تفاصيل الأعداد حسب النوع:",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    nonZeroTables.forEach { tc ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = tc.labelAr,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    text = "سيُرسل: ${tc.missingOnPeersCount} • ناقص عندي: ${tc.missingOnLocalCount} • محذوف: ${tc.skippedTombstonedCount} • مختلف: ${tc.conflictCount}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                if (preview.conflicts.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = if (isManager) {
                            "سجلات موجودة على الطرفين بقيم مختلفة — اختر الإجراء (الافتراضي: تخطي دون تعديل):"
                        } else {
                            "سجلات موجودة على الطرفين بقيم مختلفة (تعديلها متاح للمدير فقط):"
                        },
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.error
                    )
                    preview.conflicts.forEach { conflict ->
                        ConflictChoiceCard(
                            conflict = conflict,
                            selected = choices[conflict.key] ?: MergeConflictChoice.SKIP,
                            enabled = isManager && !isWorking,
                            onSelect = { choices[conflict.key] = it }
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "سيتم حفظ نسخة احتياطية مؤكدة قبل أي تعديل، وبعد الدمج تُعاد حسابات الأرصدة والمخزون من القيود دون تكرار أي حركة.",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(8.dp),
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(choices.toMap()) },
                enabled = canExecute && !isWorking && !isRefreshing,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("confirm_merge_missing_records_btn")
            ) {
                if (isWorking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("جاري الدمج...")
                } else {
                    Text("نسخة احتياطية ودمج الآن")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isWorking,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("إغلاق")
            }
        }
    )
}

@Composable
private fun ConflictChoiceCard(
    conflict: RecordMergeConflict,
    selected: MergeConflictChoice,
    enabled: Boolean,
    onSelect: (MergeConflictChoice) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.2f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "${conflict.labelAr} • ${conflict.entityId}",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.error
            )
            Text("محلي: ${conflict.localSummaryAr}", style = MaterialTheme.typography.labelSmall)
            Text(
                "الجهاز (${conflict.remoteDeviceName}): ${conflict.remoteSummaryAr}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
            if (!conflict.supportsKeepLocal) {
                Text(
                    text = "ملاحظة: هذا النوع لا يدعم فرض «المحلي» على الجهاز الآخر تلقائياً.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = selected == MergeConflictChoice.SKIP,
                    onClick = { onSelect(MergeConflictChoice.SKIP) },
                    enabled = enabled,
                    label = { Text("تخطي", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                if (conflict.supportsKeepLocal) {
                    FilterChip(
                        selected = selected == MergeConflictChoice.KEEP_LOCAL,
                        onClick = { onSelect(MergeConflictChoice.KEEP_LOCAL) },
                        enabled = enabled,
                        label = { Text("المحلي", style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("conflict_keep_local_${conflict.tableName}_${conflict.entityId}")
                    )
                }
                FilterChip(
                    selected = selected == MergeConflictChoice.USE_REMOTE,
                    onClick = { onSelect(MergeConflictChoice.USE_REMOTE) },
                    enabled = enabled,
                    label = { Text("الآخر", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}
