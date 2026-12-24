package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.MainViewModel
import com.example.util.ENABLE_DRIVE_API_LINKING

@Composable
fun BackupScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val data = rememberBackupScreenData(viewModel)
    val driveState by viewModel.driveState.collectAsStateWithLifecycle()
    val integrityState by viewModel.integrityCheckState.collectAsStateWithLifecycle()
    val launchers = rememberBackupLaunchers(context = context, viewModel = viewModel, data = data)

    Scaffold(
        topBar = { BackupTopBar(onBack = onBack) }
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("backup_screen")
        ) {
            item {
                BackupHeaderCard(
                    autoBackupManager = viewModel.autoBackupManager,
                    liveAutoBackupState = data.liveAutoBackupState
                )
            }

            item {
                Text(
                    "تشفير النسخ الاحتياطية (اختياري):",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
            item {
                BackupEncryptionCard(
                    viewModel = viewModel,
                    encryptionState = data.encryptionState,
                    autoBackupState = data.autoBackupState
                )
            }

            item {
                Text(
                    "النسخ الاحتياطي التلقائي:",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
            item {
                AutoBackupSectionCard(
                    context = context,
                    viewModel = viewModel,
                    liveAutoBackupState = data.liveAutoBackupState,
                    autoBackupState = data.autoBackupState,
                    encryptionState = data.encryptionState,
                    onPickFolder = { launchers.folderPickerLauncher.launch(null) }
                )
            }

            if (data.canBackupCloud) {
                item {
                    Text(
                        text = "النسخ الاحتياطي على Google Drive (بدون ربط):",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                item {
                    DriveSafBackupCard(
                        context = context,
                        viewModel = viewModel,
                        driveState = driveState,
                        encryptionState = data.encryptionState,
                        safUiState = data.safUiState,
                        coroutineScope = data.coroutineScope,
                        onPickDriveFolder = { launchers.driveFolderPickerLauncher.launch(null) },
                        onRestoreFromDriveSaf = { launchers.driveRestoreFilePickerLauncher.launch(arrayOf("*/*")) }
                    )
                }
            }

            if (ENABLE_DRIVE_API_LINKING) {
                item {
                    Text(
                        "النسخ الاحتياطي السحابي (Google Drive):",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                item {
                    DriveApiBackupCard(
                        viewModel = viewModel,
                        driveState = driveState,
                        autoBackupManager = viewModel.autoBackupManager,
                        autoBackupState = data.autoBackupState,
                        encryptionState = data.encryptionState,
                        driveUiState = data.driveUiState,
                        onSignInClick = { launchers.driveSignInLauncher.launch(viewModel.getDriveSignInIntent()) }
                    )
                }
            }

            item {
                Text(
                    "النسخ الاحتياطي اليدوي:",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
            item {
                ManualExportCard(
                    context = context,
                    viewModel = viewModel,
                    encryptionState = data.encryptionState,
                    coroutineScope = data.coroutineScope
                )
            }

            item {
                Text(
                    "استعادة البيانات:",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
            item {
                ManualRestoreCard(
                    onPickFile = { launchers.filePickerLauncher.launch("*/*") },
                    onOpenPasteDialog = {
                        data.restoreState.restoreAdminPin = ""
                        data.restoreState.restoreBackupPassword = ""
                        data.restoreState.restorePinError = null
                        data.restoreState.showRestoreDialog = true
                    },
                    onOpenClearConfirm = {
                        data.restoreState.clearAdminPin = ""
                        data.restoreState.clearPinError = null
                        data.restoreState.showClearConfirm = true
                    }
                )
            }

            item(key = "integrity_check_card_item") {
                IntegrityCheckCard(
                    context = context,
                    viewModel = viewModel,
                    isAdmin = data.isAdmin,
                    integrityState = integrityState,
                    onOpenReconcile = {
                        data.integrityDialogState.reconcileAdminPin = ""
                        data.integrityDialogState.reconcilePinError = null
                        data.integrityDialogState.showReconcileDialog = true
                    }
                )
            }
        }
    }

    BackupDialogsHost(
        context = context,
        viewModel = viewModel,
        data = data,
        integrityState = integrityState,
        launchers = launchers
    )
}
