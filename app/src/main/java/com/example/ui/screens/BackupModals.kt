package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.ui.MainViewModel
import com.example.ui.components.dialogMaxWidth
import com.example.util.AutoBackupManager
import com.example.util.BackupHelper
import com.example.util.DriveBackupItem
import com.example.util.GoogleDriveManager
import com.example.util.IntegrityChecker
import com.example.util.IntegrityEntityType
import com.example.util.SecurityUtils
import java.io.File

@Composable
internal fun BackupDialogsHost(
    context: Context,
    viewModel: MainViewModel,
    data: BackupScreenData,
    integrityState: MainViewModel.IntegrityCheckUiState,
    launchers: BackupLaunchers
) {
    data.restoreState.pendingFileRestoreFile?.let { activeRestoreFile ->
        FileRestoreConfirmDialog(
            activeRestoreFile = activeRestoreFile,
            appLockEnabled = data.appLockEnabled,
            restoreState = data.restoreState,
            viewModel = viewModel
        )
    }

    if (data.restoreState.showRestoreDialog) {
        PasteRestoreDialog(
            appLockEnabled = data.appLockEnabled,
            restoreState = data.restoreState,
            viewModel = viewModel
        )
    }

    if (data.restoreState.showClearConfirm) {
        ClearAllDataConfirmDialog(
            appLockEnabled = data.appLockEnabled,
            restoreState = data.restoreState,
            viewModel = viewModel
        )
    }

    if (data.autoBackupState.showNotificationRationaleDialog) {
        NotificationRationaleDialog(
            autoBackupManager = viewModel.autoBackupManager,
            autoBackupState = data.autoBackupState,
            onRequestPermission = {
                launchers.notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        )
    }

    if (data.driveUiState.showPrivacyNoticeDialog) {
        DrivePrivacyNoticeDialog(
            viewModel = viewModel,
            encryptionState = data.encryptionState,
            driveUiState = data.driveUiState
        )
    }

    if (data.driveUiState.showUploadPasswordDialog) {
        DriveUploadPasswordDialog(
            viewModel = viewModel,
            driveUiState = data.driveUiState
        )
    }

    data.driveUiState.backupToRestore?.let { item ->
        DriveRestoreDialog(
            item = item,
            viewModel = viewModel,
            driveUiState = data.driveUiState,
            autoBackupState = data.autoBackupState,
            encryptionState = data.encryptionState
        )
    }

    data.driveUiState.backupToDelete?.let { item ->
        DriveDeleteDialog(
            item = item,
            viewModel = viewModel,
            driveUiState = data.driveUiState
        )
    }

    if (data.safUiState.showDriveNotInstalledDialog) {
        DriveNotInstalledDialog(
            context = context,
            viewModel = viewModel,
            safUiState = data.safUiState
        )
    }

    if (data.safUiState.showDriveUploadConfirmDialog) {
        DriveUploadConfirmDialog(
            viewModel = viewModel,
            safUiState = data.safUiState
        )
    }

    if (data.integrityDialogState.showReconcileDialog) {
        IntegrityReconcileDialog(
            viewModel = viewModel,
            integrityState = integrityState,
            dialogState = data.integrityDialogState
        )
    }
}

@Composable
private fun FileRestoreConfirmDialog(
    activeRestoreFile: File,
    appLockEnabled: Boolean,
    restoreState: BackupRestoreDialogState,
    viewModel: MainViewModel
) {
    val isEncryptedFile = remember(activeRestoreFile) {
        BackupHelper.isBackupPayloadEncrypted(activeRestoreFile)
    }
    AlertDialog(
        onDismissRequest = { restoreState.clearPendingFile() },
        title = { Text("تأكيد استعادة ملف النسخة الاحتياطية") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (appLockEnabled) {
                        "استعادة النسخة الاحتياطية ستقوم باستبدال البيانات الحالية. يرجى إدخال رمز PIN للمدير كتابةً للتأكيد (لا تُقبل البصمة):"
                    } else {
                        "استعادة النسخة الاحتياطية ستقوم باستبدال البيانات الحالية. اكتب كلمة «استعادة» للتأكيد:"
                    }
                )
                if (isEncryptedFile) {
                    OutlinedTextField(
                        value = restoreState.fileRestoreBackupPassword,
                        onValueChange = {
                            restoreState.fileRestoreBackupPassword = it
                            restoreState.fileRestorePinError = null
                        },
                        label = { Text("كلمة مرور فك تشفير النسخة الاحتياطية") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("file_restore_backup_password_input")
                    )
                }
                OutlinedTextField(
                    value = restoreState.fileRestoreAdminPin,
                    onValueChange = {
                        if (appLockEnabled) {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                restoreState.fileRestoreAdminPin = it
                                restoreState.fileRestorePinError = null
                            }
                        } else {
                            restoreState.fileRestoreAdminPin = it
                            restoreState.fileRestorePinError = null
                        }
                    },
                    label = { Text(if (appLockEnabled) "رمز PIN للمدير" else "اكتب: استعادة") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("file_restore_admin_pin_input")
                )
                if (restoreState.fileRestorePinError != null) {
                    Text(
                        text = restoreState.fileRestorePinError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("file_restore_pin_error")
                    )
                }
            }
        },
        confirmButton = {
            val canConfirm = if (appLockEnabled) restoreState.fileRestoreAdminPin.length >= 4 else restoreState.fileRestoreAdminPin.trim() == "استعادة"
            Button(
                onClick = {
                    val file = restoreState.pendingFileRestoreFile ?: return@Button
                    viewModel.restoreBackupFile(
                        file = file,
                        adminPin = restoreState.fileRestoreAdminPin,
                        backupPassword = restoreState.fileRestoreBackupPassword.ifBlank { null }
                    ) { success ->
                        if (success) {
                            restoreState.clearPendingFile()
                        } else {
                            restoreState.fileRestorePinError = viewModel.snackbarMessage.value ?: "تعذر استعادة النسخة"
                        }
                    }
                },
                enabled = canConfirm && (!isEncryptedFile || restoreState.fileRestoreBackupPassword.isNotBlank()),
                modifier = Modifier.testTag("confirm_file_restore_button")
            ) {
                Text("تأكيد واستعادة")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = { restoreState.clearPendingFile() }) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
private fun PasteRestoreDialog(
    appLockEnabled: Boolean,
    restoreState: BackupRestoreDialogState,
    viewModel: MainViewModel
) {
    val isEncryptedPaste = SecurityUtils.isEncryptedBackupText(restoreState.restoreJsonText)
    Dialog(onDismissRequest = { restoreState.showRestoreDialog = false }) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.86f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("استعادة نسخة احتياطية", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                Spacer(modifier = Modifier.height(8.dp))
                Text("الصق محتوى ملف النسخة الاحتياطية (JSON أو نص مشفر) هنا:", style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = restoreState.restoreJsonText,
                    onValueChange = { restoreState.restoreJsonText = it },
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("restore_json_input"),
                    placeholder = { Text("{\"version\": 1, \"products\": [...]}") }
                )
                Spacer(modifier = Modifier.height(10.dp))

                if (isEncryptedPaste) {
                    OutlinedTextField(
                        value = restoreState.restoreBackupPassword,
                        onValueChange = {
                            restoreState.restoreBackupPassword = it
                            restoreState.restorePinError = null
                        },
                        label = { Text("كلمة مرور فك تشفير النسخة الاحتياطية") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("restore_backup_password_input")
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                OutlinedTextField(
                    value = restoreState.restoreAdminPin,
                    onValueChange = {
                        if (appLockEnabled) {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                restoreState.restoreAdminPin = it
                                restoreState.restorePinError = null
                            }
                        } else {
                            restoreState.restoreAdminPin = it
                            restoreState.restorePinError = null
                        }
                    },
                    label = {
                        Text(
                            if (appLockEnabled) "رمز PIN للمدير (إلزامي كتابةً)"
                            else "اكتب كلمة «استعادة» للتأكيد"
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("restore_admin_pin_input")
                )

                if (restoreState.restorePinError != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = restoreState.restorePinError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("restore_pin_error")
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                val canConfirm = if (appLockEnabled) restoreState.restoreAdminPin.length >= 4 else restoreState.restoreAdminPin.trim() == "استعادة"
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            restoreState.showRestoreDialog = false
                            restoreState.restoreAdminPin = ""
                            restoreState.restoreBackupPassword = ""
                            restoreState.restorePinError = null
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("إلغاء") }
                    Button(
                        onClick = {
                            if (restoreState.restoreJsonText.isNotBlank()) {
                                viewModel.restoreBackup(
                                    jsonString = restoreState.restoreJsonText,
                                    adminPin = restoreState.restoreAdminPin,
                                    backupPassword = restoreState.restoreBackupPassword.ifBlank { null }
                                ) { success ->
                                    if (success) {
                                        restoreState.showRestoreDialog = false
                                        restoreState.restoreJsonText = ""
                                        restoreState.restoreAdminPin = ""
                                        restoreState.restoreBackupPassword = ""
                                        restoreState.restorePinError = null
                                    } else {
                                        restoreState.restorePinError = viewModel.snackbarMessage.value ?: "رمز PIN للمدير غير صحيح"
                                    }
                                }
                            }
                        },
                        enabled = restoreState.restoreJsonText.isNotBlank() && canConfirm && (!isEncryptedPaste || restoreState.restoreBackupPassword.isNotBlank()),
                        modifier = Modifier.weight(1.5f).testTag("confirm_restore_button")
                    ) {
                        Text("بدء الاستعادة")
                    }
                }
            }
        }
    }
}

@Composable
private fun ClearAllDataConfirmDialog(
    appLockEnabled: Boolean,
    restoreState: BackupRestoreDialogState,
    viewModel: MainViewModel
) {
    val context = LocalContext.current
    val app = context.applicationContext as? com.example.MatgariApp
    val isSyncLinked = remember(viewModel, app) {
        viewModel.cloudSyncManager.isCloudLinkActive() ||
            app?.lanSyncPrefs?.isPairedToHub == true ||
            app?.lanSyncPrefs?.hubModeEnabled == true
    }
    AlertDialog(
        onDismissRequest = {
            restoreState.showClearConfirm = false
            restoreState.clearAdminPin = ""
            restoreState.clearPinError = null
        },
        title = { Text("مسح كافة البيانات") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("تحذير: سيتم مسح كافة المنتجات، الفواتير، الحسابات والعملاء! هذا الإجراء لا يمكن التراجع عنه إلا بوجود نسخة احتياطية.")
                if (isSyncLinked) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth().testTag("backup_clear_local_only_sync_notice")
                    ) {
                        Text(
                            text = "ملاحظة المزامنة: هذا المسح يتم على هذا الجهاز فقط، والأجهزة الأخرى ستحتفظ ببياناتها.",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                Text(
                    text = if (appLockEnabled) {
                        "أدخل رمز PIN للمدير كتابةً للتأكيد (لا تُقبل البصمة):"
                    } else {
                        "اكتب كلمة «مسح» للتأكيد:"
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold)
                )
                OutlinedTextField(
                    value = restoreState.clearAdminPin,
                    onValueChange = {
                        if (appLockEnabled) {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                restoreState.clearAdminPin = it
                                restoreState.clearPinError = null
                            }
                        } else {
                            restoreState.clearAdminPin = it
                            restoreState.clearPinError = null
                        }
                    },
                    label = { Text(if (appLockEnabled) "رمز PIN للمدير" else "اكتب: مسح") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("backup_clear_admin_pin_input")
                )
                if (restoreState.clearPinError != null) {
                    Text(
                        text = restoreState.clearPinError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("backup_clear_pin_error")
                    )
                }
            }
        },
        confirmButton = {
            val canConfirm = if (appLockEnabled) restoreState.clearAdminPin.length >= 4 else restoreState.clearAdminPin.trim() == "مسح"
            Button(
                onClick = {
                    viewModel.clearAllStoreData(restoreState.clearAdminPin) { success, err ->
                        if (success) {
                            restoreState.showClearConfirm = false
                            restoreState.clearAdminPin = ""
                            restoreState.clearPinError = null
                        } else {
                            restoreState.clearPinError = err ?: "رمز PIN للمدير غير صحيح"
                        }
                    }
                },
                enabled = canConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("backup_confirm_clear_button")
            ) { Text("تأكيد المسح الشامل") }
        },
        dismissButton = {
            OutlinedButton(
                onClick = {
                    restoreState.showClearConfirm = false
                    restoreState.clearAdminPin = ""
                    restoreState.clearPinError = null
                }
            ) { Text("إلغاء") }
        }
    )
}

@Composable
private fun NotificationRationaleDialog(
    autoBackupManager: AutoBackupManager,
    autoBackupState: AutoBackupUiState,
    onRequestPermission: () -> Unit
) {
    AlertDialog(
        onDismissRequest = {
            autoBackupState.showNotificationRationaleDialog = false
            autoBackupManager.markNotificationPermissionPrompted(false)
            autoBackupState.isNotifPermGranted = autoBackupManager.isNotificationPermissionGranted()
        },
        modifier = Modifier.testTag("backup_notification_rationale_dialog"),
        icon = {
            Icon(
                Icons.Default.NotificationsActive,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = { Text("تفعيل إشعارات النسخ الاحتياطي", fontWeight = FontWeight.Bold) },
        text = { Text(AutoBackupManager.NOTIFICATION_RATIONALE_TEXT_AR) },
        confirmButton = {
            Button(
                onClick = {
                    autoBackupState.showNotificationRationaleDialog = false
                    autoBackupManager.markNotificationPermissionPrompted(false)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        try {
                            onRequestPermission()
                        } catch (_: Exception) {
                            autoBackupManager.markNotificationPermissionPrompted(false)
                            autoBackupState.isNotifPermGranted = autoBackupManager.isNotificationPermissionGranted()
                        }
                    }
                },
                modifier = Modifier.testTag("backup_notification_rationale_confirm_btn")
            ) {
                Text("متابعة وطلب الإذن")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = {
                    autoBackupState.showNotificationRationaleDialog = false
                    autoBackupManager.markNotificationPermissionPrompted(false)
                    autoBackupState.isNotifPermGranted = autoBackupManager.isNotificationPermissionGranted()
                },
                modifier = Modifier.testTag("backup_notification_rationale_dismiss_btn")
            ) {
                Text("رفض / لاحقًا")
            }
        }
    )
}

@Composable
private fun DrivePrivacyNoticeDialog(
    viewModel: MainViewModel,
    encryptionState: BackupEncryptionState,
    driveUiState: DriveBackupUiState
) {
    AlertDialog(
        onDismissRequest = {
            driveUiState.showPrivacyNoticeDialog = false
            driveUiState.pendingUploadAfterPrivacy = false
        },
        modifier = Modifier.testTag("drive_privacy_notice_dialog"),
        icon = { Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("إشعار الخصوصية والرفع السحابي", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(GoogleDriveManager.PRIVACY_NOTICE_AR, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = GoogleDriveManager.ENCRYPTION_PASSWORD_WARNING_AR,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    viewModel.acceptDrivePrivacyNotice()
                    driveUiState.showPrivacyNoticeDialog = false
                    if (driveUiState.pendingUploadAfterPrivacy) {
                        driveUiState.pendingUploadAfterPrivacy = false
                        val pwd = if (encryptionState.enabled && encryptionState.password.length >= SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH) {
                            encryptionState.password
                        } else null
                        if (pwd != null) {
                            viewModel.uploadToDriveNow(pwd) { success, _ ->
                                if (success) {
                                    viewModel.listDriveBackups { list -> driveUiState.backupsList = list }
                                }
                            }
                        } else {
                            driveUiState.uploadPassword = ""
                            driveUiState.uploadPasswordError = null
                            driveUiState.showUploadPasswordDialog = true
                        }
                    }
                },
                modifier = Modifier.testTag("drive_privacy_notice_accept_btn")
            ) {
                Text("موافق ومتابعة")
            }
        },
        dismissButton = {
            TextButton(onClick = {
                driveUiState.showPrivacyNoticeDialog = false
                driveUiState.pendingUploadAfterPrivacy = false
            }) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
private fun DriveUploadPasswordDialog(
    viewModel: MainViewModel,
    driveUiState: DriveBackupUiState
) {
    AlertDialog(
        onDismissRequest = {
            driveUiState.showUploadPasswordDialog = false
            driveUiState.uploadPassword = ""
            driveUiState.uploadPasswordError = null
        },
        modifier = Modifier.testTag("drive_upload_password_dialog"),
        title = { Text("كلمة مرور تشفير النسخة السحابية", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = GoogleDriveManager.ENCRYPTION_PASSWORD_WARNING_AR,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = driveUiState.uploadPassword,
                    onValueChange = {
                        driveUiState.uploadPassword = it
                        driveUiState.uploadPasswordError = null
                    },
                    label = { Text("كلمة مرور التشفير (${SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH} أحرف على الأقل)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("drive_upload_password_input")
                )
                if (driveUiState.uploadPasswordError != null) {
                    Text(
                        text = driveUiState.uploadPasswordError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (!SecurityUtils.isValidBackupPassword(driveUiState.uploadPassword)) {
                        driveUiState.uploadPasswordError = "كلمة المرور يجب ألا تقل عن ${SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH} أحرف"
                    } else {
                        val pwd = driveUiState.uploadPassword
                        driveUiState.showUploadPasswordDialog = false
                        driveUiState.uploadPassword = ""
                        viewModel.uploadToDriveNow(pwd) { success, _ ->
                            if (success) {
                                viewModel.listDriveBackups { list -> driveUiState.backupsList = list }
                            }
                        }
                    }
                },
                modifier = Modifier.testTag("drive_upload_password_confirm_btn")
            ) {
                Text("تشفير ورفع الآن")
            }
        },
        dismissButton = {
            TextButton(onClick = {
                driveUiState.showUploadPasswordDialog = false
                driveUiState.uploadPassword = ""
            }) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
private fun DriveRestoreDialog(
    item: DriveBackupItem,
    viewModel: MainViewModel,
    driveUiState: DriveBackupUiState,
    autoBackupState: AutoBackupUiState,
    encryptionState: BackupEncryptionState
) {
    AlertDialog(
        onDismissRequest = {
            driveUiState.backupToRestore = null
            driveUiState.restorePassword = ""
            driveUiState.restoreAdminPin = ""
            driveUiState.restorePinError = null
        },
        title = { Text("استرجاع من Google Drive") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "استرجاع النسخة «${item.name}» سيستبدل بيانات المتجر الحالية بالكامل بعد حفظ نسخة أمان تلقائية. يلزم إدخال رمز PIN للمدير يدوياً (البصمة غير مسموحة في الاسترجاع):"
                )
                OutlinedTextField(
                    value = driveUiState.restorePassword,
                    onValueChange = {
                        driveUiState.restorePassword = it
                        driveUiState.restorePinError = null
                    },
                    label = { Text("كلمة مرور فك تشفير النسخة") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("drive_restore_password_input")
                )
                OutlinedTextField(
                    value = driveUiState.restoreAdminPin,
                    onValueChange = {
                        if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                            driveUiState.restoreAdminPin = it
                            driveUiState.restorePinError = null
                        }
                    },
                    label = { Text("رمز PIN للمدير (كتابة يدوية)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("drive_restore_admin_pin_input")
                )
                if (driveUiState.restorePinError != null) {
                    Text(
                        text = driveUiState.restorePinError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    viewModel.restoreFromDrive(
                        item.id,
                        driveUiState.restoreAdminPin,
                        driveUiState.restorePassword.takeIf { it.isNotBlank() }
                    ) { outcome ->
                        if (outcome.success) {
                            driveUiState.backupToRestore = null
                            autoBackupState.refresh(encryptionState)
                        } else {
                            driveUiState.restorePinError = outcome.message
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("confirm_drive_restore_button")
            ) {
                Text("تأكيد الاسترجاع")
            }
        },
        dismissButton = {
            TextButton(onClick = { driveUiState.backupToRestore = null }) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
private fun DriveDeleteDialog(
    item: DriveBackupItem,
    viewModel: MainViewModel,
    driveUiState: DriveBackupUiState
) {
    AlertDialog(
        onDismissRequest = { driveUiState.backupToDelete = null },
        title = { Text("حذف نسخة سحابية") },
        text = { Text("هل أنت متأكد من حذف النسخة «${item.name}» من Google Drive نهائياً؟") },
        confirmButton = {
            Button(
                onClick = {
                    val fileId = item.id
                    viewModel.deleteDriveBackup(fileId) { success, _ ->
                        if (success) {
                            driveUiState.backupsList = driveUiState.backupsList.filter { it.id != fileId }
                        }
                        driveUiState.backupToDelete = null
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("confirm_drive_delete_button")
            ) {
                Text("حذف")
            }
        },
        dismissButton = {
            TextButton(onClick = { driveUiState.backupToDelete = null }) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
private fun DriveNotInstalledDialog(
    context: Context,
    viewModel: MainViewModel,
    safUiState: BackupSafUiState
) {
    AlertDialog(
        onDismissRequest = { safUiState.showDriveNotInstalledDialog = false },
        modifier = Modifier.testTag("drive_not_installed_dialog"),
        icon = { Icon(Icons.Default.CloudOff, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text("تطبيق Google Drive غير مثبّت على هذا الجهاز", fontWeight = FontWeight.Bold) },
        text = { Text("يلزم تثبيت تطبيق Google Drive الرسمي على جهازك لحفظ النسخة الاحتياطية سحابياً مباشرة.") },
        confirmButton = {
            Button(
                onClick = {
                    safUiState.showDriveNotInstalledDialog = false
                    try {
                        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.docs")).apply {
                            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(marketIntent)
                    } catch (_: Exception) {
                        try {
                            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.apps.docs")).apply {
                                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(webIntent)
                        } catch (_: Exception) {
                            viewModel.showMessage("تعذر فتح متجر التطبيقات")
                        }
                    }
                },
                modifier = Modifier.testTag("open_play_store_btn")
            ) {
                Text("فتح متجر Google Play لتثبيته")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = { safUiState.showDriveNotInstalledDialog = false },
                modifier = Modifier.testTag("cancel_not_installed_btn")
            ) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
private fun DriveUploadConfirmDialog(
    viewModel: MainViewModel,
    safUiState: BackupSafUiState
) {
    AlertDialog(
        onDismissRequest = {
            safUiState.showDriveUploadConfirmDialog = false
            try { safUiState.pendingUploadedFile?.delete() } catch (_: Exception) {}
            safUiState.pendingUploadedFile = null
        },
        modifier = Modifier.testTag("drive_upload_confirm_dialog"),
        icon = { Icon(Icons.Default.CloudDone, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("تأكيد الحفظ على Google Drive", fontWeight = FontWeight.Bold) },
        text = { Text("هل تم حفظ النسخة في Google Drive بنجاح؟") },
        confirmButton = {
            Button(
                onClick = {
                    safUiState.showDriveUploadConfirmDialog = false
                    viewModel.googleDriveManager.recordOffDeviceBackup()
                    viewModel.showMessage("تم تسجيل حفظ النسخة على Google Drive بنجاح")
                    try { safUiState.pendingUploadedFile?.delete() } catch (_: Exception) {}
                    safUiState.pendingUploadedFile = null
                },
                modifier = Modifier.testTag("confirm_drive_upload_yes_btn")
            ) {
                Text("نعم، تم")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = {
                    safUiState.showDriveUploadConfirmDialog = false
                    try { safUiState.pendingUploadedFile?.delete() } catch (_: Exception) {}
                    safUiState.pendingUploadedFile = null
                },
                modifier = Modifier.testTag("confirm_drive_upload_no_btn")
            ) {
                Text("لا")
            }
        }
    )
}

@Composable
private fun IntegrityReconcileDialog(
    viewModel: MainViewModel,
    integrityState: MainViewModel.IntegrityCheckUiState,
    dialogState: BackupIntegrityDialogState
) {
    val discrepancies = integrityState.discrepancies
    AlertDialog(
        onDismissRequest = {
            if (!integrityState.isReconciling) {
                dialogState.showReconcileDialog = false
                dialogState.reconcileAdminPin = ""
                dialogState.reconcilePinError = null
            }
        },
        modifier = Modifier.testTag("integrity_reconcile_dialog"),
        icon = { Icon(Icons.Default.FactCheck, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("معاينة تسوية الفروق", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "عدد قيود التسوية التي ستُضاف: ${discrepancies.size}",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "سيتم حفظ نسخة احتياطية تلقائية قبل التسوية، ثم إضافة قيود تسوية (${IntegrityChecker.SYNC_ADJUSTMENT_NOTE}) لمطابقة سجل الحركات دون تعديل أي رصيد مخزّن.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                ) {
                    LazyColumn(
                        contentPadding = PaddingValues(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(discrepancies, key = { "${it.type.name}_${it.entityId}" }) { d ->
                            val isStock = d.type == IntegrityEntityType.PRODUCT
                            Text(
                                text = "• [${d.type.labelAr}] ${d.entityName}: فرق ${IntegrityChecker.formatNum(d.difference, isStock)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = dialogState.reconcileAdminPin,
                    onValueChange = {
                        if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                            dialogState.reconcileAdminPin = it
                            dialogState.reconcilePinError = null
                        }
                    },
                    label = { Text("رمز PIN للمدير") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("integrity_reconcile_pin_input")
                )
                if (dialogState.reconcilePinError != null) {
                    Text(
                        text = dialogState.reconcilePinError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("integrity_reconcile_pin_error")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    viewModel.reconcileIntegrityDiscrepancies(dialogState.reconcileAdminPin) { success, err ->
                        if (success) {
                            dialogState.showReconcileDialog = false
                            dialogState.reconcileAdminPin = ""
                            dialogState.reconcilePinError = null
                        } else {
                            dialogState.reconcilePinError = err ?: "تعذر إتمام التسوية"
                        }
                    }
                },
                enabled = dialogState.reconcileAdminPin.length >= 4 && !integrityState.isReconciling,
                modifier = Modifier.testTag("integrity_reconcile_confirm_btn")
            ) {
                Text(if (integrityState.isReconciling) "جارٍ التسوية..." else "تأكيد التسوية")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = {
                    dialogState.showReconcileDialog = false
                    dialogState.reconcileAdminPin = ""
                    dialogState.reconcilePinError = null
                },
                enabled = !integrityState.isReconciling
            ) {
                Text("إلغاء")
            }
        }
    )
}
