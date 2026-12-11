package com.example.ui.screens

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.ProductEntity
import com.example.ui.MainViewModel
import com.example.ui.components.dialogMaxWidth
import com.example.util.ShareHelper
import com.example.util.excel.DuplicateBarcodePolicy
import com.example.util.excel.IssueSeverity
import com.example.util.excel.ProductImportMode

/**
 * حوار استيراد المنتجات المتدفق من Excel (.xlsx) و CSV مع:
 * - اختيار الملف عبر SAF (بدون صلاحيات تخزين).
 * - اختيار وضع الاستيراد والخيارات الأمنية.
 * - معاينة كاملة قبل الكتابة (Dry-Run) + تنزيل ملف الأخطاء (.xlsx).
 * - شريط تقدم وزر إلغاء + عرض مسار نسخة الأمان المحلية بعد الاكتمال.
 */
@Composable
fun ProductExcelImportDialog(
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val excelState by viewModel.productExcelState.collectAsStateWithLifecycle()

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            var fileName: String? = null
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) fileName = c.getString(0)
                }
            }
            viewModel.loadExcelFileFromUriForPreview(uri, fileName)
        }
    }

    Dialog(onDismissRequest = {
        if (!excelState.isImporting && !excelState.isPreviewing) {
            viewModel.resetProductExcelDialogState()
            onDismiss()
        }
    }) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth(580.dp)
                .heightIn(max = 680.dp)
                .testTag("product_excel_import_dialog"),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // العنوان
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.FileUpload, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            text = "استيراد المنتجات من Excel / CSV",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (!excelState.isImporting && !excelState.isPreviewing) {
                        IconButton(onClick = {
                            viewModel.resetProductExcelDialogState()
                            onDismiss()
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق")
                        }
                    }
                }

                // 1. اختيار الملف أو تنزيل النموذج
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            filePickerLauncher.launch(
                                arrayOf(
                                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                    "text/csv",
                                    "text/comma-separated-values",
                                    "application/csv",
                                    "*/*"
                                )
                            )
                        },
                        enabled = !excelState.isImporting && !excelState.isPreviewing,
                        modifier = Modifier.weight(1f).testTag("excel_pick_file_button")
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (excelState.selectedFileName == null) "اختيار ملف Excel / CSV" else "تغيير الملف")
                    }

                    OutlinedButton(
                        onClick = {
                            viewModel.generateAndShareProductExcelTemplate { file ->
                                ShareHelper.shareXlsxFile(context, file, "نموذج استيراد المنتجات - متجري")
                            }
                        },
                        enabled = !excelState.isImporting,
                        modifier = Modifier.testTag("excel_dialog_download_template_button")
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("النموذج")
                    }
                }

                excelState.selectedFileName?.let { fname ->
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Description, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(
                                text = fname,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // 2. وضع الاستيراد والخيارات
                if (!excelState.isImporting && excelState.importResult == null) {
                    Text("وضع الاستيراد", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ProductImportMode.entries.forEach { mode ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = excelState.options.mode == mode,
                                    onClick = {
                                        viewModel.updateProductExcelOptions(excelState.options.copy(mode = mode))
                                    },
                                    enabled = !excelState.isPreviewing
                                )
                                Text(mode.labelAr, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("إيقاف عند أول خطأ", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = excelState.options.stopOnFirstError,
                            onCheckedChange = {
                                viewModel.updateProductExcelOptions(excelState.options.copy(stopOnFirstError = it))
                            },
                            enabled = !excelState.isPreviewing
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("إنشاء الموردين الجدد تلقائياً", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = excelState.options.autoCreateSuppliers,
                            onCheckedChange = {
                                viewModel.updateProductExcelOptions(excelState.options.copy(autoCreateSuppliers = it))
                            },
                            enabled = !excelState.isPreviewing
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("السماح بالباركود المكرر مع تحذير", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = excelState.options.duplicateBarcodePolicy == DuplicateBarcodePolicy.ALLOW_WITH_WARNING,
                            onCheckedChange = { allow ->
                                viewModel.updateProductExcelOptions(
                                    excelState.options.copy(
                                        duplicateBarcodePolicy = if (allow) DuplicateBarcodePolicy.ALLOW_WITH_WARNING else DuplicateBarcodePolicy.REJECT_ROW
                                    )
                                )
                            },
                            enabled = !excelState.isPreviewing
                        )
                    }
                }

                // 3. رسالة خطأ عامة
                excelState.lastError?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                // 4. جاري المعاينة
                if (excelState.isPreviewing) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                        Text("جاري فحص ومعاينة الملف بدون تعديل قاعدة البيانات...", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                // 5. نتائج المعاينة (Dry-Run)
                excelState.preview?.takeIf { excelState.importResult == null && !excelState.isImporting }?.let { prev ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().testTag("excel_preview_summary_card")
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("ملخص المعاينة قبل الاستيراد", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                            Text("إجمالي الصفوف: ${prev.totalDataRows}", style = MaterialTheme.typography.bodyMedium)
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("جديد: ${prev.newCount}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Text("تحديث: ${prev.updateCount}", color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Bold)
                                Text("متخطى: ${prev.skippedCount}", style = MaterialTheme.typography.bodyMedium)
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("أخطاء: ${prev.errorCount}", color = if (prev.errorCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                                Text("تحذيرات: ${prev.warningCount}", color = if (prev.warningCount > 0) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface)
                            }
                            if (prev.stockIgnoredNoPermission) {
                                Text(
                                    text = "تنبيه صلاحيات: عمود الكمية/الرصيد سيُتجاهل لأن حسابك لا يملك صلاحية تعديل المخزون.",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (prev.costIgnoredNoPermission) {
                                Text(
                                    text = "تنبيه صلاحيات: عمود سعر الشراء سيُتجاهل لأن حسابك لا يملك صلاحية رؤية التكلفة.",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (prev.sampleIssues.isNotEmpty()) {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                Text("عينة من الملاحظات (أول ${minOf(prev.sampleIssues.size, 6)}):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                prev.sampleIssues.take(6).forEach { issue ->
                                    val prefix = if (issue.severity == IssueSeverity.ERROR) "خطأ" else "تحذير"
                                    Text(
                                        text = "• [$prefix] صف ${issue.rowNumber} (${issue.fieldName}): ${issue.messageAr}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (issue.severity == IssueSeverity.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            prev.errorReportFile?.let { errFile ->
                                OutlinedButton(
                                    onClick = { ShareHelper.shareXlsxFile(context, errFile, "ملف أخطاء الاستيراد") },
                                    modifier = Modifier.fillMaxWidth().testTag("excel_download_error_report_button")
                                ) {
                                    Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("تنزيل / مشاركة ملف الأخطاء (.xlsx)")
                                }
                            }
                        }
                    }

                    Text(
                        text = "سيُنشئ التطبيق نسخة أمان محلية متحقق منها تلقائياً قبل البدء، ولن يتم حذف أي منتج موجود غير مذكور في الملف.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    val canCommit = !prev.missingRequiredNameColumn && (prev.newCount > 0 || prev.updateCount > 0)
                    Button(
                        onClick = { viewModel.startProductExcelImport() },
                        enabled = canCommit,
                        modifier = Modifier.fillMaxWidth().testTag("excel_confirm_import_button")
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("بدء الاستيراد (${prev.newCount + prev.updateCount} منتج)")
                    }
                }

                // 6. التقدم أثناء الاستيراد + زر إلغاء
                if (excelState.isImporting) {
                    val prog = excelState.importProgress
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("جاري الاستيراد على دفعات آمنة...", fontWeight = FontWeight.Bold)
                        if (prog != null && prog.totalRowsEstimate > 0) {
                            LinearProgressIndicator(
                                progress = { (prog.processedRows.toFloat() / prog.totalRowsEstimate.toFloat()).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "تمت معالجة ${prog.processedRows} / ${prog.totalRowsEstimate} — مضاف: ${prog.addedCount} | محدث: ${prog.updatedCount} | أخطاء: ${prog.errorCount}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        OutlinedButton(
                            onClick = { viewModel.cancelActiveProductExcelOperation() },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.fillMaxWidth().testTag("excel_cancel_import_button")
                        ) {
                            Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("إلغاء الاستيراد (مع الحفاظ على الدفعات المكتملة)")
                        }
                    }
                }

                // 7. النتيجة النهائية
                excelState.importResult?.let { res ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().testTag("excel_import_result_card")
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = if (res.cancelled) "تم إيقاف الاستيراد" else "اكتمل استيراد المنتجات بنجاح",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text("منتجات مضافة: ${res.addedCount} | محدثة: ${res.updatedCount} | متخطاة: ${res.skippedCount}")
                            Text("أخطاء: ${res.errorCount} | تحذيرات: ${res.warningCount} | دفعات محفوظة: ${res.committedBatches}")
                            res.safetyBackupPath?.let { path ->
                                Text(
                                    text = "مسار نسخة الأمان المحلية: $path",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            res.errorReportFile?.let { errFile ->
                                OutlinedButton(
                                    onClick = { ShareHelper.shareXlsxFile(context, errFile, "ملف أخطاء الاستيراد") },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("مشاركة ملف الأخطاء والتحذيرات (.xlsx)")
                                }
                            }
                            Button(
                                onClick = {
                                    viewModel.resetProductExcelDialogState()
                                    onDismiss()
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("إغلاق")
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * أداة فحص وإصلاح الباركودات المكررة في المنتجات (مفيدة خصوصاً بعد مزامنة عدة أجهزة).
 */
@Composable
fun DuplicateBarcodesInspectorDialog(
    viewModel: MainViewModel,
    canEditProducts: Boolean,
    onDismiss: () -> Unit
) {
    val groups by viewModel.duplicateBarcodeGroups.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanningDuplicates.collectAsStateWithLifecycle()
    var editingProduct by remember { mutableStateOf<ProductEntity?>(null) }
    var editedBarcode by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        viewModel.scanDuplicateBarcodes()
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth(560.dp)
                .heightIn(max = 640.dp)
                .testTag("duplicate_barcodes_dialog"),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("فحص الباركودات المكررة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                if (isScanning) {
                    Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (groups.isEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Default.Verified, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("ممتاز! لا توجد أي باركودات مكررة بين منتجات متجرك.", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                } else {
                    Text(
                        text = "تم العثور على ${groups.size} باركود مكرر. عدّل أو أزل التكرار لتجنب قراءة صنف خاطئ في الكاشير:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false).heightIn(max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(groups, key = { it.barcode }) { group ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "الباركود: ${group.barcode} (${group.products.size} منتجات)",
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.error,
                                        fontSize = 14.sp
                                    )
                                    group.products.forEach { prod ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(prod.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                if (prod.sku.isNotBlank()) {
                                                    Text("SKU: ${prod.sku}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                            }
                                            if (canEditProducts) {
                                                TextButton(onClick = {
                                                    editingProduct = prod
                                                    editedBarcode = prod.barcode
                                                }) {
                                                    Text("تعديل")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { viewModel.scanDuplicateBarcodes() }) {
                        Text("إعادة الفحص")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onDismiss) {
                        Text("إغلاق")
                    }
                }
            }
        }
    }

    editingProduct?.let { prod ->
        AlertDialog(
            onDismissRequest = { editingProduct = null },
            title = { Text("تعديل باركود: ${prod.name}", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editedBarcode,
                        onValueChange = { editedBarcode = it },
                        label = { Text("الباركود الجديد (أو اتركه فارغاً للإزالة)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.resolveDuplicateBarcode(prod.id, editedBarcode) {
                        editingProduct = null
                    }
                }) {
                    Text("حفظ")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { editingProduct = null }) {
                    Text("إلغاء")
                }
            }
        )
    }
}
