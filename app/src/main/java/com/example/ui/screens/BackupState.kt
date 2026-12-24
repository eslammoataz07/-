package com.example.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.Permissions
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.util.AutoBackupManager
import com.example.util.AutoBackupRunResult
import com.example.util.AutoBackupState
import com.example.util.BackupVerificationResult
import com.example.util.DriveBackupItem
import com.example.util.isCloudUri
import com.example.util.testTreeUriWritability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

@Stable
class BackupEncryptionState(
    initialEnabled: Boolean
) {
    var enabled by mutableStateOf(initialEnabled)
    var password by mutableStateOf("")
    var confirmPassword by mutableStateOf("")
    var statusMessage by mutableStateOf<String?>(null)
}

@Stable
class AutoBackupUiState(
    private val autoBackupManager: AutoBackupManager,
    initial: AutoBackupState
) {
    var enabled by mutableStateOf(initial.enabled)
    var selectedInterval by mutableStateOf(initial.interval.id)
    var retentionInput by mutableStateOf(initial.retentionCount.toString())
    var safFolderUri by mutableStateOf(initial.safTreeUri)
    var lastSuccessAt by mutableLongStateOf(initial.lastSuccessTime)
    var lastSuccessFile by mutableStateOf(initial.lastSuccessFileName)
    var lastSuccessLocation by mutableStateOf(initial.lastSuccessLocation)
    var lastSuccessSizeBytes by mutableLongStateOf(initial.lastSuccessSizeBytes)
    var lastSuccessSummaryText by mutableStateOf(initial.lastSuccessSummaryText)
    var lastErrorMsg by mutableStateOf(initial.lastFailureReason)
    var hasFolderError by mutableStateOf(initial.hasFolderError)
    var isRunningAutoNow by mutableStateOf(false)
    var latestRunNowResult by mutableStateOf<AutoBackupRunResult?>(null)
    var isVerifyingLatest by mutableStateOf(false)
    var latestVerificationResult by mutableStateOf<BackupVerificationResult?>(null)
    var isNotifPermGranted by mutableStateOf(autoBackupManager.isNotificationPermissionGranted())
    var showNotificationRationaleDialog by mutableStateOf(false)

    fun refresh(encryptionState: BackupEncryptionState) {
        lastSuccessAt = autoBackupManager.getLastSuccessTime()
        lastSuccessFile = autoBackupManager.getLastSuccessFile()
        lastSuccessLocation = autoBackupManager.getLastSuccessLocation()
        lastSuccessSizeBytes = autoBackupManager.getLastSuccessSizeBytes()
        lastSuccessSummaryText = autoBackupManager.getLastSuccessSummaryText()
        lastErrorMsg = autoBackupManager.getLastError()
        hasFolderError = autoBackupManager.hasFolderError()
        safFolderUri = autoBackupManager.getSafTreeUri()
        enabled = autoBackupManager.isAutoBackupEnabled()
        encryptionState.enabled = autoBackupManager.isEncryptionEnabled()
        isNotifPermGranted = autoBackupManager.isNotificationPermissionGranted()
    }
}

@Stable
class BackupRestoreDialogState {
    var showRestoreDialog by mutableStateOf(false)
    var restoreJsonText by mutableStateOf("")
    var restoreAdminPin by mutableStateOf("")
    var restoreBackupPassword by mutableStateOf("")
    var restorePinError by mutableStateOf<String?>(null)

    var pendingFileRestoreFile by mutableStateOf<File?>(null)
    var fileRestoreAdminPin by mutableStateOf("")
    var fileRestoreBackupPassword by mutableStateOf("")
    var fileRestorePinError by mutableStateOf<String?>(null)

    var showClearConfirm by mutableStateOf(false)
    var clearAdminPin by mutableStateOf("")
    var clearPinError by mutableStateOf<String?>(null)

    fun stageFile(target: File) {
        pendingFileRestoreFile?.let { prev ->
            if (prev != target) {
                try { prev.delete() } catch (_: Exception) {}
            }
        }
        pendingFileRestoreFile = target
        fileRestoreAdminPin = ""
        fileRestoreBackupPassword = ""
        fileRestorePinError = null
    }

    fun clearPendingFile() {
        val current = pendingFileRestoreFile
        if (current != null) {
            try { current.delete() } catch (_: Exception) {}
        }
        pendingFileRestoreFile = null
        fileRestoreAdminPin = ""
        fileRestoreBackupPassword = ""
        fileRestorePinError = null
    }
}

@Stable
class DriveBackupUiState {
    var backupsList by mutableStateOf<List<DriveBackupItem>>(emptyList())
    var isLoadingBackups by mutableStateOf(false)
    var backupToRestore by mutableStateOf<DriveBackupItem?>(null)
    var restorePassword by mutableStateOf("")
    var restoreAdminPin by mutableStateOf("")
    var restorePinError by mutableStateOf<String?>(null)
    var backupToDelete by mutableStateOf<DriveBackupItem?>(null)
    var showPrivacyNoticeDialog by mutableStateOf(false)
    var showUploadPasswordDialog by mutableStateOf(false)
    var uploadPassword by mutableStateOf("")
    var uploadPasswordError by mutableStateOf<String?>(null)
    var pendingUploadAfterPrivacy by mutableStateOf(false)
}

@Stable
class BackupSafUiState {
    var isSavingToDriveSaf by mutableStateOf(false)
    var showDriveNotInstalledDialog by mutableStateOf(false)
    var showDriveUploadConfirmDialog by mutableStateOf(false)
    var pendingUploadedFile by mutableStateOf<File?>(null)
}

@Stable
class BackupIntegrityDialogState {
    var showReconcileDialog by mutableStateOf(false)
    var reconcileAdminPin by mutableStateOf("")
    var reconcilePinError by mutableStateOf<String?>(null)
}

data class BackupLaunchers(
    val notificationPermissionLauncher: ManagedActivityResultLauncher<String, Boolean>,
    val driveSignInLauncher: ManagedActivityResultLauncher<android.content.Intent, ActivityResult>,
    val filePickerLauncher: ManagedActivityResultLauncher<String, Uri?>,
    val folderPickerLauncher: ManagedActivityResultLauncher<Uri?, Uri?>,
    val driveFolderPickerLauncher: ManagedActivityResultLauncher<Uri?, Uri?>,
    val driveRestoreFilePickerLauncher: ManagedActivityResultLauncher<Array<String>, Uri?>
)

data class BackupScreenData(
    val isAdmin: Boolean,
    val canBackupCloud: Boolean,
    val appLockEnabled: Boolean,
    val liveAutoBackupState: AutoBackupState,
    val encryptionState: BackupEncryptionState,
    val autoBackupState: AutoBackupUiState,
    val restoreState: BackupRestoreDialogState,
    val driveUiState: DriveBackupUiState,
    val safUiState: BackupSafUiState,
    val integrityDialogState: BackupIntegrityDialogState,
    val coroutineScope: CoroutineScope
)

@Composable
fun rememberBackupScreenData(
    viewModel: MainViewModel
): BackupScreenData {
    val coroutineScope = rememberCoroutineScope()
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val isAdmin = currentUser?.role == UserRole.ADMIN.name
    val canBackupCloud = currentUser?.hasPermission(Permissions.BACKUP_RESTORE) == true
    val autoBackupManager = viewModel.autoBackupManager
    val liveAutoBackupState by autoBackupManager.state.collectAsStateWithLifecycle()
    val driveState by viewModel.driveState.collectAsStateWithLifecycle()

    val encryptionState = remember { BackupEncryptionState(liveAutoBackupState.encryptionEnabled) }
    LaunchedEffect(liveAutoBackupState.encryptionEnabled) {
        encryptionState.enabled = liveAutoBackupState.encryptionEnabled
    }

    val autoBackupState = remember { AutoBackupUiState(autoBackupManager, liveAutoBackupState) }
    LaunchedEffect(liveAutoBackupState) {
        autoBackupState.enabled = liveAutoBackupState.enabled
        autoBackupState.selectedInterval = liveAutoBackupState.interval.id
        autoBackupState.retentionInput = liveAutoBackupState.retentionCount.toString()
        autoBackupState.safFolderUri = liveAutoBackupState.safTreeUri
        autoBackupState.lastSuccessAt = liveAutoBackupState.lastSuccessTime
        autoBackupState.lastSuccessFile = liveAutoBackupState.lastSuccessFileName
        autoBackupState.lastSuccessLocation = liveAutoBackupState.lastSuccessLocation
        autoBackupState.lastSuccessSizeBytes = liveAutoBackupState.lastSuccessSizeBytes
        autoBackupState.lastSuccessSummaryText = liveAutoBackupState.lastSuccessSummaryText
        autoBackupState.lastErrorMsg = liveAutoBackupState.lastFailureReason
        autoBackupState.hasFolderError = liveAutoBackupState.hasFolderError
        autoBackupState.isNotifPermGranted = autoBackupManager.isNotificationPermissionGranted()
    }

    val restoreState = remember { BackupRestoreDialogState() }
    val driveUiState = remember { DriveBackupUiState() }
    val safUiState = remember { BackupSafUiState() }
    val integrityDialogState = remember { BackupIntegrityDialogState() }

    LaunchedEffect(driveState.isConnected) {
        if (driveState.isConnected) {
            driveUiState.isLoadingBackups = true
            viewModel.listDriveBackups { list ->
                driveUiState.isLoadingBackups = false
                driveUiState.backupsList = list
            }
        } else {
            driveUiState.backupsList = emptyList()
        }
    }

    return BackupScreenData(
        isAdmin = isAdmin,
        canBackupCloud = canBackupCloud,
        appLockEnabled = appLockEnabled,
        liveAutoBackupState = liveAutoBackupState,
        encryptionState = encryptionState,
        autoBackupState = autoBackupState,
        restoreState = restoreState,
        driveUiState = driveUiState,
        safUiState = safUiState,
        integrityDialogState = integrityDialogState,
        coroutineScope = coroutineScope
    )
}

@Composable
fun rememberBackupLaunchers(
    context: Context,
    viewModel: MainViewModel,
    data: BackupScreenData
): BackupLaunchers {
    val autoBackupManager = viewModel.autoBackupManager
    val scope = data.coroutineScope

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        autoBackupManager.markNotificationPermissionPrompted(granted)
        data.autoBackupState.isNotifPermGranted = autoBackupManager.isNotificationPermissionGranted()
    }

    val driveSignInLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.handleDriveSignInResult(result.data) { success, _ ->
            if (success) {
                data.driveUiState.isLoadingBackups = true
                viewModel.listDriveBackups { list ->
                    data.driveUiState.isLoadingBackups = false
                    data.driveUiState.backupsList = list
                }
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            stageRestoreUriToTempFile(
                context = context,
                scope = scope,
                uri = it,
                onErrorMessage = "تعذر قراءة ملف النسخة الاحتياطية",
                viewModel = viewModel,
                onStaged = data.restoreState::stageFile
            )
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri?.let {
            AutoBackupManager.takePersistableSafPermission(context, it)
            viewModel.setAutoBackupSafFolder(it.toString())
            data.autoBackupState.safFolderUri = it.toString()
            data.autoBackupState.refresh(data.encryptionState)
        }
    }

    val driveFolderPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            if (!isCloudUri(uri, context.packageName)) {
                viewModel.showMessage("هذا المجلد على الجهاز وليس على Google Drive، اختر مجلداً من قائمة Drive")
                return@launch
            }
            val isWritable = testTreeUriWritability(context, uri)
            if (!isWritable) {
                viewModel.showMessage("تطبيق Drive على جهازك لا يسمح باختيار مجلد للنسخ التلقائية، استخدم زرار الحفظ اليدوي")
                return@launch
            }
            AutoBackupManager.takePersistableSafPermission(context, uri)
            viewModel.setAutoBackupSafFolder(uri.toString())
            withContext(Dispatchers.Main) {
                data.autoBackupState.safFolderUri = uri.toString()
                data.autoBackupState.refresh(data.encryptionState)
            }
            viewModel.showMessage("تم ربط مجلد Google Drive للنسخ التلقائية بنجاح")
        }
    }

    val driveRestoreFilePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        stageRestoreUriToTempFile(
            context = context,
            scope = scope,
            uri = uri,
            onErrorMessage = "تعذر قراءة ملف النسخة الاحتياطية من Google Drive",
            viewModel = viewModel,
            onStaged = data.restoreState::stageFile
        )
    }

    return BackupLaunchers(
        notificationPermissionLauncher = notificationPermissionLauncher,
        driveSignInLauncher = driveSignInLauncher,
        filePickerLauncher = filePickerLauncher,
        folderPickerLauncher = folderPickerLauncher,
        driveFolderPickerLauncher = driveFolderPickerLauncher,
        driveRestoreFilePickerLauncher = driveRestoreFilePickerLauncher
    )
}

internal fun stageRestoreUriToTempFile(
    context: Context,
    scope: CoroutineScope,
    uri: Uri,
    onErrorMessage: String,
    viewModel: MainViewModel,
    onStaged: (File) -> Unit
) {
    scope.launch(Dispatchers.IO) {
        var stagedFile: File? = null
        try {
            val stagingDir = File(context.cacheDir, "restore_staging").apply { mkdirs() }
            val target = File(stagingDir, "restore_${System.currentTimeMillis()}.tmp")
            stagedFile = target
            val input = context.contentResolver.openInputStream(uri)
            if (input == null) {
                target.delete()
                viewModel.showMessage(onErrorMessage)
                return@launch
            }
            var totalBytes = 0L
            input.use { stream ->
                FileOutputStream(target).use { fos ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = stream.read(buf)
                        if (read <= 0) break
                        fos.write(buf, 0, read)
                        totalBytes += read
                    }
                    fos.flush()
                }
            }
            if (totalBytes <= 0L) {
                target.delete()
                viewModel.showMessage("الملف المختار فارغ!")
                return@launch
            }
            withContext(Dispatchers.Main) {
                onStaged(target)
            }
        } catch (_: Exception) {
            stagedFile?.let { try { it.delete() } catch (_: Exception) {} }
            viewModel.showMessage(onErrorMessage)
        }
    }
}
