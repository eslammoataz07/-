package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.MainViewModel
import com.example.util.AutoBackupInterval
import com.example.util.AutoBackupManager
import com.example.util.AutoBackupRunResult
import com.example.util.AutoBackupState
import com.example.util.BackupHelper
import com.example.util.BackupVerificationResult
import com.example.util.DriveBackupItem
import com.example.util.DriveState
import com.example.util.GoogleDriveManager
import com.example.util.IntegrityChecker
import com.example.util.IntegrityDiscrepancy
import com.example.util.IntegrityEntityType
import com.example.util.SecurityUtils
import com.example.util.ShareHelper
import com.example.util.formatRelativeTimeAr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupTopBar(onBack: () -> Unit) {
    TopAppBar(
        title = { Text("النسخ الاحتياطي والاسترجاع", fontWeight = FontWeight.Bold) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
            }
        }
    )
}

@Composable
internal fun BackupHeaderCard(
    autoBackupManager: AutoBackupManager,
    liveAutoBackupState: AutoBackupState
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.CloudSync,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "حماية وحفظ بيانات المتجر",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "يمكنك تصدير قاعدة البيانات بالكامل (منتجات، عملاء، فواتير، حسابات) بصيغة JSON آمنة أو مشفرة بـ AES-256-GCM، واستعادتها في أي وقت بدون تضمين الأرقام السرية أو إجابات الاسترداد.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
            )
        }
    }

    val staleBannerText = autoBackupManager.getStaleBackupBannerText(liveAutoBackupState)
    if (staleBannerText != null) {
        Spacer(modifier = Modifier.height(10.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = Color(0xFFFFF3E0),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("backup_stale_warning_banner")
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = Color(0xFFE65100),
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = staleBannerText,
                    color = Color(0xFFE65100),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
internal fun BackupEncryptionCard(
    viewModel: MainViewModel,
    encryptionState: BackupEncryptionState,
    autoBackupState: AutoBackupUiState
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("تشفير النسخة الاحتياطية بكلمة مرور", fontWeight = FontWeight.Bold)
                    Text(
                        "تشفير AES-256-GCM مع اشتقاق مفتاح PBKDF2 لحماية الملفات المصدرة والنسخ التلقائي",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = encryptionState.enabled,
                    onCheckedChange = { checked ->
                        if (!checked) {
                            viewModel.configureBackupEncryption(false, null) { _, msg ->
                                encryptionState.enabled = false
                                encryptionState.password = ""
                                encryptionState.confirmPassword = ""
                                encryptionState.statusMessage = msg
                            }
                        } else {
                            encryptionState.enabled = true
                        }
                    },
                    modifier = Modifier.testTag("backup_encryption_switch")
                )
            }

            if (encryptionState.enabled) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFFFFEBEE),
                    modifier = Modifier.fillMaxWidth().testTag("backup_encryption_warning")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFC62828))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "إذا نسيت كلمة مرور النسخ فلن تستطيع استعادتها أبدًا",
                            color = Color(0xFFC62828),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                OutlinedTextField(
                    value = encryptionState.password,
                    onValueChange = {
                        encryptionState.password = it
                        encryptionState.statusMessage = null
                    },
                    label = { Text("كلمة مرور تشفير النسخ (8 أحرف على الأقل)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("backup_encryption_password_input")
                )

                OutlinedTextField(
                    value = encryptionState.confirmPassword,
                    onValueChange = {
                        encryptionState.confirmPassword = it
                        encryptionState.statusMessage = null
                    },
                    label = { Text("تأكيد كلمة مرور التشفير") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("backup_encryption_confirm_input")
                )

                Button(
                    onClick = {
                        if (encryptionState.password.length < SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH) {
                            encryptionState.statusMessage = "كلمة مرور النسخة الاحتياطية يجب ألا تقل عن 8 أحرف"
                            return@Button
                        }
                        if (encryptionState.password != encryptionState.confirmPassword) {
                            encryptionState.statusMessage = "كلمتا المرور غير متطابقتين"
                            return@Button
                        }
                        viewModel.configureBackupEncryption(true, encryptionState.password) { ok, msg ->
                            encryptionState.statusMessage = msg
                            if (ok) {
                                autoBackupState.refresh(encryptionState)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("backup_save_encryption_btn")
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("حفظ وتفعيل تشفير النسخ الاحتياطي")
                }
            }

            if (encryptionState.statusMessage != null) {
                Text(
                    text = encryptionState.statusMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
internal fun AutoBackupSectionCard(
    context: Context,
    viewModel: MainViewModel,
    liveAutoBackupState: AutoBackupState,
    autoBackupState: AutoBackupUiState,
    encryptionState: BackupEncryptionState,
    onPickFolder: () -> Unit
) {
    val autoBackupManager = viewModel.autoBackupManager
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AutoBackupToggleRow(
                autoBackupManager = autoBackupManager,
                viewModel = viewModel,
                autoBackupState = autoBackupState,
                encryptionState = encryptionState
            )

            val showNotifDisabledWarning = !autoBackupState.isNotifPermGranted && (
                liveAutoBackupState.notificationPermissionDenied ||
                    liveAutoBackupState.notificationPermissionPrompted ||
                    autoBackupState.enabled
                )
            if (showNotifDisabledWarning) {
                AutoBackupNotificationWarning(context)
            }

            AutoBackupIntervalAndRetention(
                viewModel = viewModel,
                autoBackupState = autoBackupState,
                encryptionState = encryptionState
            )

            AutoBackupFolderSection(
                autoBackupManager = autoBackupManager,
                viewModel = viewModel,
                liveAutoBackupState = liveAutoBackupState,
                autoBackupState = autoBackupState,
                encryptionState = encryptionState,
                onPickFolder = onPickFolder
            )

            val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
            AutoBackupStatusLines(
                autoBackupManager = autoBackupManager,
                autoBackupState = autoBackupState,
                df = df,
                onPickFolder = onPickFolder
            )

            AutoBackupActionButtons(
                viewModel = viewModel,
                autoBackupState = autoBackupState,
                encryptionState = encryptionState
            )

            autoBackupState.latestRunNowResult?.let { runRes ->
                if (runRes.success) {
                    AutoBackupRunResultCard(runRes, df)
                }
            }

            autoBackupState.latestVerificationResult?.let { verRes ->
                AutoBackupVerificationResultCard(verRes)
            }
        }
    }
}

@Composable
private fun AutoBackupToggleRow(
    autoBackupManager: AutoBackupManager,
    viewModel: MainViewModel,
    autoBackupState: AutoBackupUiState,
    encryptionState: BackupEncryptionState
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("تفعيل النسخ الاحتياطي التلقائي", fontWeight = FontWeight.Bold)
            Text(
                "حفظ نسخ مضغوطة ومتحقق من سلامتها دوريًا في الخلفية",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = autoBackupState.enabled,
            onCheckedChange = { enabled ->
                val shouldPromptNotif = enabled &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !autoBackupManager.isNotificationPermissionGranted() &&
                    !autoBackupManager.hasPromptedNotificationPermission()
                val count = autoBackupState.retentionInput.toIntOrNull() ?: AutoBackupManager.DEFAULT_RETENTION_COUNT
                viewModel.configureAutoBackup(
                    enabled = enabled,
                    intervalCode = autoBackupState.selectedInterval,
                    retentionCount = count
                ) { ok, _ ->
                    if (ok) autoBackupState.refresh(encryptionState)
                }
                if (shouldPromptNotif) {
                    autoBackupState.showNotificationRationaleDialog = true
                }
            },
            modifier = Modifier.testTag("backup_auto_switch")
        )
    }
}

@Composable
private fun AutoBackupNotificationWarning(context: Context) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFFFFEBEE),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("backup_notification_disabled_warning")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.NotificationsOff,
                    contentDescription = null,
                    tint = Color(0xFFC62828),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = AutoBackupManager.NOTIFICATION_DISABLED_WARNING_AR,
                    color = Color(0xFFC62828),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold
                )
            }
            OutlinedButton(
                onClick = {
                    try {
                        context.startActivity(AutoBackupManager.createNotificationSettingsIntent(context))
                    } catch (_: Exception) {
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("backup_open_notification_settings_btn")
            ) {
                Icon(
                    Icons.Default.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("فتح إعدادات إشعارات التطبيق", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun AutoBackupIntervalAndRetention(
    viewModel: MainViewModel,
    autoBackupState: AutoBackupUiState,
    encryptionState: BackupEncryptionState
) {
    Text("الفترة الزمنية:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    val intervals = remember {
        listOf(
            AutoBackupManager.INTERVAL_8H to "كل 8 ساعات",
            AutoBackupManager.INTERVAL_12H to "كل 12 ساعة",
            AutoBackupManager.INTERVAL_1D to "يوميًا",
            AutoBackupManager.INTERVAL_1W to "أسبوعيًا",
            AutoBackupManager.INTERVAL_1M to "شهريًا"
        )
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(intervals, key = { it.first }) { (code, label) ->
            FilterChip(
                selected = autoBackupState.selectedInterval == code,
                onClick = {
                    autoBackupState.selectedInterval = code
                    if (autoBackupState.enabled) {
                        val count = autoBackupState.retentionInput.toIntOrNull() ?: AutoBackupManager.DEFAULT_RETENTION_COUNT
                        viewModel.configureAutoBackup(true, code, count) { _, _ ->
                            autoBackupState.refresh(encryptionState)
                        }
                    }
                },
                label = { Text(label, fontSize = 12.sp) },
                modifier = Modifier.testTag("backup_interval_$code")
            )
        }
    }

    OutlinedTextField(
        value = autoBackupState.retentionInput,
        onValueChange = { valClean ->
            if (valClean.all { it.isDigit() } && valClean.length <= 2) {
                autoBackupState.retentionInput = valClean
                val num = valClean.toIntOrNull()
                if (num != null && num in AutoBackupManager.MIN_RETENTION_COUNT..AutoBackupManager.MAX_RETENTION_COUNT && autoBackupState.enabled) {
                    viewModel.configureAutoBackup(true, autoBackupState.selectedInterval, num)
                }
            }
        },
        label = { Text("عدد النسخ المحفوظة (${AutoBackupManager.MIN_RETENTION_COUNT} إلى ${AutoBackupManager.MAX_RETENTION_COUNT})") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("backup_retention_input")
    )
}

@Composable
private fun AutoBackupFolderSection(
    autoBackupManager: AutoBackupManager,
    viewModel: MainViewModel,
    liveAutoBackupState: AutoBackupState,
    autoBackupState: AutoBackupUiState,
    encryptionState: BackupEncryptionState,
    onPickFolder: () -> Unit
) {
    Text("مجلد الحفظ:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedButton(
            onClick = onPickFolder,
            modifier = Modifier.weight(1f).testTag("backup_pick_saf_folder_btn")
        ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("اختيار مجلد خارجي", fontSize = 12.sp)
        }
        if (!autoBackupState.safFolderUri.isNullOrBlank()) {
            TextButton(
                onClick = {
                    viewModel.setAutoBackupSafFolder(null)
                    autoBackupState.safFolderUri = null
                    autoBackupState.refresh(encryptionState)
                }
            ) {
                Text("استخدام المجلد الداخلي", fontSize = 11.sp)
            }
        }
    }

    if (autoBackupState.safFolderUri.isNullOrBlank()) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = Color(0xFFFFF8E1),
            modifier = Modifier.fillMaxWidth().testTag("backup_internal_folder_warning")
        ) {
            Text(
                text = "هذه النسخ تُحذف إذا حذفت التطبيق، اختر مجلدًا خارجيًا",
                color = Color(0xFFE65100),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(10.dp)
            )
        }
    } else {
        val selectedFolderLabel = remember(autoBackupState.safFolderUri, liveAutoBackupState) {
            autoBackupManager.getSelectedDestinationDisplayName()
        }
        Text(
            text = "المجلد المحدد: $selectedFolderLabel (${autoBackupState.safFolderUri})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("backup_selected_folder_info")
        )
    }
}

@Composable
private fun AutoBackupStatusLines(
    autoBackupManager: AutoBackupManager,
    autoBackupState: AutoBackupUiState,
    df: SimpleDateFormat,
    onPickFolder: () -> Unit
) {
    if (autoBackupState.lastSuccessAt > 0L) {
        val locDisplay = autoBackupState.lastSuccessLocation.ifBlank {
            autoBackupManager.getSelectedDestinationDisplayName()
        }
        val sizeDisplay = if (autoBackupState.lastSuccessSizeBytes > 0L) {
            " (${AutoBackupManager.formatFileSizeAr(autoBackupState.lastSuccessSizeBytes)})"
        } else ""
        Text(
            text = "آخر نسخة ناجحة: الاسم: ${autoBackupState.lastSuccessFile}$sizeDisplay، المكان: $locDisplay، الوقت: ${df.format(Date(autoBackupState.lastSuccessAt))}",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF2E7D32),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag("backup_last_success_info")
        )
        if (autoBackupState.lastSuccessSummaryText.isNotBlank()) {
            Text(
                text = "ملخص السجلات: ${autoBackupState.lastSuccessSummaryText}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("backup_last_success_summary")
            )
        }
    } else {
        Text(
            text = "آخر نسخة ناجحة: لم يتم إنشاء نسخة احتياطية بعد",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("backup_last_success_info")
        )
    }

    if (autoBackupState.enabled) {
        val intervalMillis = AutoBackupInterval.fromId(autoBackupState.selectedInterval).millis
        val nextExpectedMillis = (if (autoBackupState.lastSuccessAt > 0L) autoBackupState.lastSuccessAt else System.currentTimeMillis()) + intervalMillis
        Text(
            text = "وقت النسخة التالية المتوقع: ${df.format(Date(nextExpectedMillis))} (التوقيت تقريبي)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag("backup_next_expected_time")
        )
    }

    Text(
        text = "ملاحظة: التوقيت تقريبي وقد يتأخر قليلًا حسب حالة البطارية ونظام التشغيل، ويتم التعويض تلقائيًا عند فتح التطبيق.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("backup_approximate_timing_note")
    )

    if (!autoBackupState.lastErrorMsg.isNullOrBlank()) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier.fillMaxWidth().testTag("backup_error_card")
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "آخر خطأ: ${autoBackupState.lastErrorMsg}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("backup_last_error_info")
                )
                OutlinedButton(
                    onClick = onPickFolder,
                    modifier = Modifier.fillMaxWidth().testTag("backup_choose_new_folder_btn")
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("اختيار مجلد جديد", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun AutoBackupActionButtons(
    viewModel: MainViewModel,
    autoBackupState: AutoBackupUiState,
    encryptionState: BackupEncryptionState
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            onClick = {
                autoBackupState.isRunningAutoNow = true
                viewModel.runAutoBackupNowWithDetails { result ->
                    autoBackupState.isRunningAutoNow = false
                    autoBackupState.latestRunNowResult = result
                    autoBackupState.refresh(encryptionState)
                }
            },
            enabled = !autoBackupState.isRunningAutoNow,
            modifier = Modifier.weight(1f).testTag("backup_auto_run_now_btn")
        ) {
            Icon(Icons.Default.Backup, contentDescription = null)
            Spacer(modifier = Modifier.width(6.dp))
            Text(if (autoBackupState.isRunningAutoNow) "جاري النسخ..." else "نسخ احتياطي الآن", fontWeight = FontWeight.Bold)
        }

        OutlinedButton(
            onClick = {
                autoBackupState.isVerifyingLatest = true
                val pwd = encryptionState.password.takeIf { it.isNotBlank() }
                viewModel.verifyLatestBackup(pwd) { verifyRes ->
                    autoBackupState.isVerifyingLatest = false
                    autoBackupState.latestVerificationResult = verifyRes
                }
            },
            enabled = !autoBackupState.isVerifyingLatest && !autoBackupState.isRunningAutoNow,
            modifier = Modifier.weight(1f).testTag("backup_verify_latest_btn")
        ) {
            Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                if (autoBackupState.isVerifyingLatest) "جاري الفحص..." else "التحقق من النسخة الأخيرة",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun AutoBackupRunResultCard(runRes: AutoBackupRunResult, df: SimpleDateFormat) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFFE8F5E9),
        modifier = Modifier.fillMaxWidth().testTag("backup_run_now_result_card")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "تم النسخ الاحتياطي والتحقق بنجاح",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF1B5E20)
            )
            Text(
                text = "المجلد المختار: ${runRes.locationDisplayName ?: "-"}",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF2E7D32)
            )
            Text(
                text = "اسم الملف: ${runRes.fileName ?: "-"} | الحجم: ${AutoBackupManager.formatFileSizeAr(runRes.sizeBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF2E7D32)
            )
            Text(
                text = "وقت النسخ: ${df.format(Date(runRes.backupTimeMillis))}",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF2E7D32)
            )
            runRes.recordSummary?.let { summary ->
                Text(
                    text = "السجلات المنسوخة: ${summary.toArabicSummaryText()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF1B5E20),
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun AutoBackupVerificationResultCard(verRes: BackupVerificationResult) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (verRes.valid) Color(0xFFE8F5E9) else Color(0xFFFFEBEE),
        modifier = Modifier.fillMaxWidth().testTag("backup_verify_result_card")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "نتيجة فحص النسخة الأخيرة: ${verRes.statusLabelAr}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = if (verRes.valid) Color(0xFF1B5E20) else Color(0xFFC62828),
                modifier = Modifier.testTag("backup_verify_status_label")
            )
            if (!verRes.fileName.isNullOrBlank()) {
                Text(
                    text = "الملف: ${verRes.fileName} (${AutoBackupManager.formatFileSizeAr(verRes.sizeBytes)})",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (verRes.valid) Color(0xFF2E7D32) else Color(0xFFC62828)
                )
            }
            if (verRes.recordSummary != null) {
                Text(
                    text = "عدد السجلات: ${verRes.recordSummary.toArabicSummaryText()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF1B5E20),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("backup_verify_record_counts")
                )
            } else {
                Text(
                    text = verRes.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (verRes.valid) Color(0xFF2E7D32) else Color(0xFFC62828)
                )
            }
        }
    }
}

@Composable
internal fun DriveSafBackupCard(
    context: Context,
    viewModel: MainViewModel,
    driveState: DriveState,
    encryptionState: BackupEncryptionState,
    safUiState: BackupSafUiState,
    coroutineScope: CoroutineScope,
    onPickDriveFolder: () -> Unit,
    onRestoreFromDriveSaf: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth().testTag("drive_saf_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val lastOffDeviceTime = driveState.lastOffDeviceBackupAt
            val lastOffDeviceText = if (lastOffDeviceTime > 0L) {
                "آخر نسخة محفوظة على Drive: ${formatRelativeTimeAr(lastOffDeviceTime)}"
            } else {
                "آخر نسخة محفوظة على Drive: لم يتم حفظ نسخة بعد"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.CloudDone,
                    contentDescription = null,
                    tint = if (lastOffDeviceTime > 0L) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = lastOffDeviceText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (lastOffDeviceTime > 0L) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("drive_saf_last_backup_status")
                )
            }

            if (!encryptionState.enabled) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFFFFF3E0),
                    modifier = Modifier.fillMaxWidth().testTag("drive_saf_security_warning")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "تحذير أمني: نوصي بشدة بتفعيل تشفير النسخ بكلمة مرور قبل الرفع السحابي لحماية بياناتك المالية من الاطلاع في حال اختراق حسابك.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFE65100),
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            HorizontalDivider()

            Box(modifier = Modifier.fillMaxWidth().testTag("drive_saf_save_now_btn")) {
                Button(
                    onClick = {
                        val pwdToUse = if (encryptionState.enabled && encryptionState.password.isNotBlank()) encryptionState.password else null
                        safUiState.isSavingToDriveSaf = true
                        viewModel.exportBackupFile(pwdToUse) { file ->
                            coroutineScope.launch(Dispatchers.Main) {
                                safUiState.isSavingToDriveSaf = false
                                val sent = ShareHelper.sendToPackage(
                                    context = context,
                                    file = file,
                                    mimeType = "application/octet-stream",
                                    packageName = "com.google.android.apps.docs",
                                    title = "حفظ نسخة احتياطية في Google Drive"
                                )
                                if (sent) {
                                    safUiState.pendingUploadedFile = file
                                    safUiState.showDriveUploadConfirmDialog = true
                                } else {
                                    try { file.delete() } catch (_: Exception) {}
                                    safUiState.showDriveNotInstalledDialog = true
                                }
                            }
                        }
                    },
                    enabled = !safUiState.isSavingToDriveSaf,
                    modifier = Modifier.fillMaxWidth().testTag("save_to_drive_button")
                ) {
                    if (safUiState.isSavingToDriveSaf) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("جاري حفظ النسخة...")
                    } else {
                        Icon(Icons.Default.CloudUpload, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("حفظ نسخة في Google Drive الآن", fontWeight = FontWeight.Bold)
                    }
                }
            }

            HorizontalDivider()

            OutlinedButton(
                onClick = onPickDriveFolder,
                modifier = Modifier.fillMaxWidth().testTag("drive_saf_pick_folder_btn")
            ) {
                Icon(Icons.Default.FolderSpecial, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("اختيار مجلد Drive للنسخ التلقائية", fontWeight = FontWeight.SemiBold)
            }

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "اختر Drive من القائمة الجانبية ثم الملف",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("drive_saf_restore_note")
                )
                OutlinedButton(
                    onClick = onRestoreFromDriveSaf,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth().testTag("drive_saf_restore_btn")
                ) {
                    Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("استعادة من Google Drive", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
internal fun DriveApiBackupCard(
    viewModel: MainViewModel,
    driveState: DriveState,
    autoBackupManager: AutoBackupManager,
    autoBackupState: AutoBackupUiState,
    encryptionState: BackupEncryptionState,
    driveUiState: DriveBackupUiState,
    onSignInClick: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth().testTag("google_drive_backup_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DriveApiHeaderRow(viewModel, driveState, onSignInClick)

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFFFFF3E0),
                modifier = Modifier.fillMaxWidth().testTag("drive_security_warning")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Security, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "الرفع إلى Google Drive يتم مشفّراً فقط (AES-256-GCM) داخل مجلد التطبيق المخفي (appDataFolder). تنبيه هام: ${GoogleDriveManager.ENCRYPTION_PASSWORD_WARNING_AR}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFE65100),
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            if (driveState.needsReauth) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth().testTag("drive_reauth_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                        Text(
                            text = GoogleDriveManager.REAUTH_REQUIRED_MESSAGE,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (driveState.isConnected) {
                DriveApiConnectedContent(
                    viewModel = viewModel,
                    driveState = driveState,
                    autoBackupManager = autoBackupManager,
                    autoBackupState = autoBackupState,
                    encryptionState = encryptionState,
                    driveUiState = driveUiState
                )
            }
        }
    }
}

@Composable
private fun DriveApiHeaderRow(
    viewModel: MainViewModel,
    driveState: DriveState,
    onSignInClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CloudUpload, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Column {
                Text(
                    text = when {
                        driveState.isConnected && driveState.needsReauth -> "يحتاج إعادة ربط"
                        driveState.isConnected -> "متصل بـ Google Drive"
                        else -> "Google Drive غير متصل"
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = when {
                        driveState.isConnected && driveState.needsReauth -> MaterialTheme.colorScheme.error
                        driveState.isConnected -> Color(0xFF2E7D32)
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.testTag("drive_connection_status")
                )
                if (driveState.isConnected && !driveState.connectedAccount.isNullOrBlank()) {
                    Text(
                        text = driveState.connectedAccount!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("drive_account_name")
                    )
                }
            }
        }
        if (driveState.isConnected) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (driveState.needsReauth) {
                    Button(
                        onClick = onSignInClick,
                        modifier = Modifier.testTag("drive_reconnect_button")
                    ) {
                        Text("إعادة الربط", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                OutlinedButton(
                    onClick = { viewModel.disconnectDrive() },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("drive_disconnect_button")
                ) {
                    Text("فصل الحساب", fontSize = 12.sp)
                }
            }
        } else {
            Button(
                onClick = onSignInClick,
                modifier = Modifier.testTag("drive_connect_button")
            ) {
                Icon(Icons.Default.Login, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("ربط الحساب", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun DriveApiConnectedContent(
    viewModel: MainViewModel,
    driveState: DriveState,
    autoBackupManager: AutoBackupManager,
    autoBackupState: AutoBackupUiState,
    encryptionState: BackupEncryptionState,
    driveUiState: DriveBackupUiState
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("رفع تلقائي بعد كل نسخة محلية", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
            Text(
                "يتم رفع أحدث نسخة محلية مشفّرة تلقائياً إلى appDataFolder مع إعادة المحاولة عند انقطاع الشبكة",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = driveState.isAutoUploadEnabled,
            onCheckedChange = { enabled ->
                if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !autoBackupManager.isNotificationPermissionGranted()) {
                    autoBackupState.showNotificationRationaleDialog = true
                }
                viewModel.setDriveAutoUploadEnabled(enabled)
            },
            modifier = Modifier.testTag("drive_auto_upload_switch")
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("الرفع عبر Wi-Fi فقط", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
            Text(
                "منع استهلاك باقة بيانات الهاتف أثناء الرفع السحابي التلقائي",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = driveState.wifiOnly,
            onCheckedChange = { viewModel.setDriveWifiOnly(it) },
            modifier = Modifier.testTag("drive_wifi_only_switch")
        )
    }

    HorizontalDivider()

    Text("عدد النسخ السحابية المحتفظ بها:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        listOf(5, 10, 30).forEach { count ->
            FilterChip(
                selected = driveState.retentionCount == count,
                onClick = { viewModel.setDriveRetentionCount(count) },
                label = { Text("$count نسخ") },
                modifier = Modifier.testTag("drive_retention_$count")
            )
        }
    }

    HorizontalDivider()

    if (driveState.lastUploadTime > 0L) {
        val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
        val sizeStr = if (driveState.lastUploadSizeBytes > 0L) " (${AutoBackupManager.formatFileSizeAr(driveState.lastUploadSizeBytes)})" else ""
        Text(
            text = "آخر رفع سحابي: ${driveState.lastUploadFileName ?: "-"}$sizeStr بتاريخ ${df.format(Date(driveState.lastUploadTime))}",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF2E7D32),
            fontWeight = FontWeight.Medium,
            modifier = Modifier.testTag("drive_last_upload_info")
        )
    }

    if (!driveState.lastError.isNullOrBlank()) {
        Text(
            text = "آخر خطأ رفع: ${driveState.lastError}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("drive_last_error_info")
        )
    }

    Button(
        onClick = {
            if (!driveState.hasAcceptedPrivacyNotice) {
                driveUiState.pendingUploadAfterPrivacy = true
                driveUiState.showPrivacyNoticeDialog = true
            } else {
                val pwd = if (encryptionState.enabled && encryptionState.password.length >= SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH) {
                    encryptionState.password
                } else null
                if (pwd != null) {
                    viewModel.uploadToDriveNow(pwd) { success, _ ->
                        if (success) {
                            viewModel.listDriveBackups { list ->
                                driveUiState.backupsList = list
                            }
                        }
                    }
                } else {
                    driveUiState.uploadPassword = ""
                    driveUiState.uploadPasswordError = null
                    driveUiState.showUploadPasswordDialog = true
                }
            }
        },
        enabled = !driveState.isUploading,
        modifier = Modifier.fillMaxWidth().testTag("drive_upload_now_button")
    ) {
        if (driveState.isUploading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 2.dp
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("جاري الرفع إلى Google Drive...")
        } else {
            Icon(Icons.Default.CloudUpload, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("رفع نسخة سحابية الآن", fontWeight = FontWeight.Bold)
        }
    }

    HorizontalDivider()

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "النسخ السحابية المتوفرة (${driveUiState.backupsList.size}):",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold
        )
        IconButton(
            onClick = {
                driveUiState.isLoadingBackups = true
                viewModel.listDriveBackups { list ->
                    driveUiState.isLoadingBackups = false
                    driveUiState.backupsList = list
                }
            },
            modifier = Modifier.testTag("drive_refresh_backups_button")
        ) {
            Icon(Icons.Default.Refresh, contentDescription = "تحديث", modifier = Modifier.size(20.dp))
        }
    }

    if (driveUiState.isLoadingBackups) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            horizontalArrangement = Arrangement.Center
        ) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp))
        }
    } else if (driveUiState.backupsList.isEmpty()) {
        Text(
            text = "لا توجد نسخ احتياطية في مجلد Drive بعد.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            driveUiState.backupsList.forEach { item ->
                DriveBackupItemCard(
                    item = item,
                    df = df,
                    onRestore = {
                        driveUiState.backupToRestore = item
                        driveUiState.restorePassword = ""
                        driveUiState.restoreAdminPin = ""
                        driveUiState.restorePinError = null
                    },
                    onDelete = { driveUiState.backupToDelete = item }
                )
            }
        }
    }
}

@Composable
private fun DriveBackupItemCard(
    item: DriveBackupItem,
    df: SimpleDateFormat,
    onRestore: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().testTag("drive_item_${item.id}")
    ) {
        Row(
            modifier = Modifier.padding(10.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (item.isEncrypted) Color(0xFFE8F5E9) else Color(0xFFFFF3E0)
                    ) {
                        Text(
                            text = if (item.isEncrypted) "مشفرة" else "غير مشفرة",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (item.isEncrypted) Color(0xFF1B5E20) else Color(0xFFE65100),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = "${AutoBackupManager.formatFileSizeAr(item.sizeBytes)} • ${if (item.createdTime > 0) df.format(Date(item.createdTime)) else "-"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilledTonalButton(
                    onClick = onRestore,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("drive_restore_btn_${item.id}")
                ) {
                    Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("استرجاع", fontSize = 11.sp)
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("drive_delete_btn_${item.id}")
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "حذف", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
internal fun ManualExportCard(
    context: Context,
    viewModel: MainViewModel,
    encryptionState: BackupEncryptionState,
    coroutineScope: CoroutineScope
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    val pwdToUse = if (encryptionState.enabled && encryptionState.password.length >= SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH) {
                        encryptionState.password
                    } else null
                    viewModel.exportBackupFile(pwdToUse) { file ->
                        val mime = if (file.name.endsWith(".mtgbkp")) "application/octet-stream" else "application/gzip"
                        ShareHelper.shareFile(context, file, mime, "نسخة احتياطية - متجري")
                        viewModel.showMessage("تم إنشاء النسخة الاحتياطية بنجاح")
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("export_json_backup_button")
            ) {
                Icon(Icons.Default.Download, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("إنشاء نسخة احتياطية", fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = {
                    coroutineScope.launch {
                        val file = BackupHelper.exportProductsCsv(context, viewModel.db)
                        ShareHelper.sharePdfFile(context, file, "قائمة المنتجات CSV")
                        viewModel.showMessage("تم تصدير ملف المنتجات CSV بنجاح")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.TableChart, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("تصدير المنتجات إلى Excel / CSV")
            }

            OutlinedButton(
                onClick = {
                    coroutineScope.launch {
                        val file = BackupHelper.exportSalesCsv(context, viewModel.db)
                        ShareHelper.sharePdfFile(context, file, "سجل المبيعات CSV")
                        viewModel.showMessage("تم تصدير سجل المبيعات CSV بنجاح")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Receipt, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("تصدير سجل المبيعات إلى CSV")
            }
        }
    }
}

@Composable
internal fun ManualRestoreCard(
    onPickFile: () -> Unit,
    onOpenPasteDialog: () -> Unit,
    onOpenClearConfirm: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onPickFile,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                modifier = Modifier.fillMaxWidth().testTag("pick_backup_file_button")
            ) {
                Icon(Icons.Default.FileUpload, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("استيراد ملف نسخة احتياطية (.json)", fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = onOpenPasteDialog,
                modifier = Modifier.fillMaxWidth().testTag("restore_backup_button")
            ) {
                Icon(Icons.Default.ContentPaste, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("لصق نص النسخة الاحتياطية يدويًا")
            }

            Button(
                onClick = onOpenClearConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().testTag("clear_all_data_button")
            ) {
                Icon(Icons.Default.DeleteForever, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("مسح كافة البيانات وتفريغ المتجر")
            }
        }
    }
}

@Composable
internal fun IntegrityCheckCard(
    context: Context,
    viewModel: MainViewModel,
    isAdmin: Boolean,
    integrityState: MainViewModel.IntegrityCheckUiState,
    onOpenReconcile: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("integrity_check_card"),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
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
                    imageVector = Icons.Default.FactCheck,
                    contentDescription = "فحص سلامة الأرصدة",
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "فحص سلامة الأرصدة",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }

            Text(
                text = "يتحقق من تطابق أرصدة العملاء والموردين والخزائن وكميات المخزون مع مجموع سجل الحركات الفعلي.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = { viewModel.runIntegrityCheck() },
                enabled = !integrityState.isChecking && !integrityState.isReconciling,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("integrity_check_now_btn")
            ) {
                if (integrityState.isChecking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("جارٍ الفحص...")
                } else {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("فحص الآن", fontWeight = FontWeight.Bold)
                }
            }

            if (integrityState.hasChecked) {
                val discrepancies = integrityState.discrepancies
                if (discrepancies.isEmpty()) {
                    IntegrityOkBadge()
                } else {
                    IntegrityDiscrepanciesSummary(discrepancies)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val report = IntegrityChecker.formatReportAr(
                                discrepancies = discrepancies,
                                checkedAtMillis = integrityState.checkedAtMillis
                            )
                            val clipboard = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("تقرير فحص سلامة الأرصدة", report))
                            viewModel.showMessage("تم نسخ تقرير فحص سلامة الأرصدة")
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("integrity_copy_report_btn")
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("نسخ التقرير")
                    }

                    if (isAdmin && discrepancies.isNotEmpty()) {
                        Button(
                            onClick = onOpenReconcile,
                            enabled = !integrityState.isReconciling,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("integrity_reconcile_btn")
                        ) {
                            Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("تسوية الفروق", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IntegrityOkBadge() {
    Surface(
        color = Color(0xFF1B5E20).copy(alpha = 0.12f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("integrity_check_ok_badge")
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Verified,
                contentDescription = "سليم",
                tint = Color(0xFF1B5E20)
            )
            Column {
                Text(
                    text = "سليم ✓",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = Color(0xFF1B5E20)
                )
                Text(
                    text = "جميع الأرصدة وكميات المخزون متطابقة مع سجل الحركات.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun IntegrityDiscrepanciesSummary(discrepancies: List<IntegrityDiscrepancy>) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "تم العثور على ${discrepancies.size} فرق بين الأرصدة وسجل الحركات",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                text = IntegrityChecker.OLD_DATA_EXPLANATION_AR,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.testTag("integrity_old_data_note")
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp)
            .verticalScroll(rememberScrollState())
            .testTag("integrity_discrepancies_list"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        discrepancies.forEach { d ->
            IntegrityDiscrepancyRow(d)
        }
    }
}

@Composable
private fun IntegrityDiscrepancyRow(d: IntegrityDiscrepancy) {
    val isStock = d.type == IntegrityEntityType.PRODUCT
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = d.entityName,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                )
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = d.type.labelAr,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = "المخزّن: ${IntegrityChecker.formatNum(d.storedValue, isStock)} | الحركات: ${IntegrityChecker.formatNum(d.movementsSum, isStock)} | الفرق: ${IntegrityChecker.formatNum(d.difference, isStock)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
