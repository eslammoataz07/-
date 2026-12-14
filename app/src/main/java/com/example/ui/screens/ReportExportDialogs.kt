package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.ui.components.dialogMaxWidth
import com.example.util.reports.ReportExportFormat
import com.example.util.reports.ReportExportProgress
import com.example.util.reports.ReportExportResult
import com.example.util.reports.ReportExportType
import java.util.Locale

@Composable
fun ReportExportPickerDialog(
    periodDisplayLabel: String,
    canViewProfitAndCost: Boolean,
    initialType: ReportExportType = ReportExportType.COMPREHENSIVE_PNL,
    onDismiss: () -> Unit,
    onConfirmExport: (ReportExportType, ReportExportFormat) -> Unit
) {
    var selectedType by remember { mutableStateOf(initialType) }
    var selectedFormat by remember { mutableStateOf(ReportExportFormat.PDF) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .fillMaxHeight(0.86f)
                .testTag("report_export_picker_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "تصدير التقارير (PDF / Excel)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "الفترة: $periodDisplayLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                // Format toggle: PDF vs Excel
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ReportExportFormat.entries.forEach { fmt ->
                        val isSelected = selectedFormat == fmt
                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedFormat = fmt },
                            label = {
                                Text(
                                    text = fmt.labelAr,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (fmt == ReportExportFormat.PDF) Icons.Default.PictureAsPdf else Icons.Default.TableChart,
                                    contentDescription = fmt.labelAr,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("export_format_${fmt.name.lowercase(Locale.US)}")
                        )
                    }
                }

                if (!canViewProfitAndCost) {
                    Surface(
                        color = Color(0xFFFFF8E1),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Lock, contentDescription = null, tint = Color(0xFFF57C00), modifier = Modifier.size(18.dp))
                            Text(
                                text = "سيتم إخفاء أعمدة التكلفة والربح تلقائياً حسب صلاحيات حسابك.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF5D4037)
                            )
                        }
                    }
                }

                Text(
                    text = "اختر نوع التقرير:",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(ReportExportType.entries, key = { it.name }) { reportType ->
                        val isSelected = selectedType == reportType
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 0.7.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedType = reportType }
                                .testTag("export_report_type_${reportType.name.lowercase(Locale.US)}")
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { selectedType = reportType }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = reportType.shortTitleAr,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = reportType.descriptionAr,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = { onConfirmExport(selectedType, selectedFormat) },
                        modifier = Modifier
                            .weight(1.4f)
                            .testTag("confirm_export_report_btn")
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("تصدير الآن", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun ReportExportProgressDialog(
    progress: ReportExportProgress,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("جاري تجهيز التقرير...", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LinearProgressIndicator(
                    progress = { (progress.percent.coerceIn(0, 100) / 100f) },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "${progress.message} (${progress.percent}%)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.testTag("cancel_export_report_btn")
            ) {
                Text("إلغاء التصدير", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
fun ReportExportCompletedDialog(
    result: ReportExportResult,
    onPreview: () -> Unit,
    onShare: () -> Unit,
    onSaveToDevice: () -> Unit,
    onPrintPdf: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val sizeKb = remember(result.file) {
        val bytes = result.file.length()
        if (bytes >= 1024 * 1024) String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        else String.format(Locale.US, "%.1f KB", maxOf(1L, bytes) / 1024.0)
    }
    val unitLabel = if (result.format == ReportExportFormat.PDF) "صفحة" else "ورقة"

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = "تم التصدير",
                tint = Color(0xFF2E7D32),
                modifier = Modifier.size(36.dp)
            )
        },
        title = {
            Text("تم تجهيز التقرير بنجاح", fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = result.type.titleAr,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "الصيغة: ${result.format.labelAr} • الحجم: $sizeKb • ${result.pageOrSheetCount} $unitLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "الفترة: ${result.periodLabel}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(
                            onClick = onPreview,
                            modifier = Modifier.weight(1f).testTag("export_action_preview")
                        ) {
                            Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("معاينة", fontSize = 12.sp)
                        }
                        FilledTonalButton(
                            onClick = onShare,
                            modifier = Modifier.weight(1f).testTag("export_action_share")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("مشاركة", fontSize = 12.sp)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = onSaveToDevice,
                            modifier = Modifier.weight(1f).testTag("export_action_save")
                        ) {
                            Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("حفظ بالجهاز", fontSize = 12.sp)
                        }
                        if (onPrintPdf != null) {
                            OutlinedButton(
                                onClick = onPrintPdf,
                                modifier = Modifier.weight(1f).testTag("export_action_print")
                            ) {
                                Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("طباعة", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("إغلاق")
            }
        }
    )
}
