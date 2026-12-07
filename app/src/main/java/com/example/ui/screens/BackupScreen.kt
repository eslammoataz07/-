package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.MainViewModel
import com.example.ui.components.dialogMaxWidth
import com.example.util.AutoBackupManager
import com.example.util.BackupHelper
import com.example.util.ENABLE_DRIVE_API_LINKING
import com.example.util.SecurityUtils
import com.example.util.ShareHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val isAdmin = currentUser?.role == com.example.data.model.UserRole.ADMIN.name
    val integrityState by viewModel.integrityCheckState.collectAsStateWithLifecycle()
    var showReconcileDialog by remember { mutableStateOf(false) }
    var reconcileAdminPin by remember { mutableStateOf("") }
    var reconcilePinError by remember { mutableStateOf<String?>(null) }
    val cloudSyncState by viewModel.cloudSyncManager.state.collectAsStateWithLifecycle()
    val isSecondaryDeviceRestricted = cloudSyncState.isSecondaryDevice || viewModel.cloudSyncManager.isSecondaryDeviceRestricted()
    val autoBackupManager = viewModel.autoBackupManager
    val liveAutoBackupState by autoBackupManager.state.collectAsStateWithLifecycle()

    // Encryption state
    var encryptionEnabled by remember(liveAutoBackupState.encryptionEnabled) { mutableStateOf(liveAutoBackupState.encryptionEnabled) }
    var encryptionPassword by remember { mutableStateOf("") }
    var encryptionConfirmPassword by remember { mutableStateOf("") }
    var encryptionStatusMessage by remember { mutableStateOf<String?>(null) }

    // Auto-backup state
    var autoBackupEnabled by remember(liveAutoBackupState.enabled) { mutableStateOf(liveAutoBackupState.enabled) }
    var selectedInterval by remember(liveAutoBackupState.interval) { mutableStateOf(liveAutoBackupState.interval.id) }
    var retentionInput by remember(liveAutoBackupState.retentionCount) { mutableStateOf(liveAutoBackupState.retentionCount.toString()) }
    var safFolderUri by remember(liveAutoBackupState.safTreeUri) { mutableStateOf(liveAutoBackupState.safTreeUri) }
    var lastSuccessAt by remember(liveAutoBackupState.lastSuccessTime) { mutableLongStateOf(liveAutoBackupState.lastSuccessTime) }
    var lastSuccessFile by remember(liveAutoBackupState.lastSuccessFileName) { mutableStateOf(liveAutoBackupState.lastSuccessFileName) }
    var lastSuccessLocation by remember(liveAutoBackupState.lastSuccessLocation) { mutableStateOf(liveAutoBackupState.lastSuccessLocation) }
    var lastSuccessSizeBytes by remember(liveAutoBackupState.lastSuccessSizeBytes) { mutableLongStateOf(liveAutoBackupState.lastSuccessSizeBytes) }
    var lastSuccessSummaryText by remember(liveAutoBackupState.lastSuccessSummaryText) { mutableStateOf(liveAutoBackupState.lastSuccessSummaryText) }
    var lastErrorMsg by remember(liveAutoBackupState.lastFailureReason) { mutableStateOf(liveAutoBackupState.lastFailureReason) }
    var hasFolderError by remember(liveAutoBackupState.hasFolderError) { mutableStateOf(liveAutoBackupState.hasFolderError) }
    var isRunningAutoNow by remember { mutableStateOf(false) }
    var latestRunNowResult by remember { mutableStateOf<com.example.util.AutoBackupRunResult?>(null) }
    var isVerifyingLatest by remember { mutableStateOf(false) }
    var latestVerificationResult by remember { mutableStateOf<com.example.util.BackupVerificationResult?>(null) }
    var isNotifPermGranted by remember(liveAutoBackupState) {
        mutableStateOf(autoBackupManager.isNotificationPermissionGranted())
    }
    var showNotificationRationaleDialog by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        autoBackupManager.markNotificationPermissionPrompted(granted)
        isNotifPermGranted = autoBackupManager.isNotificationPermissionGranted()
    }

    fun refreshAutoBackupStatus() {
        lastSuccessAt = autoBackupManager.getLastSuccessTime()
        lastSuccessFile = autoBackupManager.getLastSuccessFile()
        lastSuccessLocation = autoBackupManager.getLastSuccessLocation()
        lastSuccessSizeBytes = autoBackupManager.getLastSuccessSizeBytes()
        lastSuccessSummaryText = autoBackupManager.getLastSuccessSummaryText()
        lastErrorMsg = autoBackupManager.getLastError()
        hasFolderError = autoBackupManager.hasFolderError()
        safFolderUri = autoBackupManager.getSafTreeUri()
        autoBackupEnabled = autoBackupManager.isAutoBackupEnabled()
        encryptionEnabled = autoBackupManager.isEncryptionEnabled()
        isNotifPermGranted = autoBackupManager.isNotificationPermissionGranted()
    }

    var showRestoreDialog by remember { mutableStateOf(false) }
    var restoreJsonText by remember { mutableStateOf("") }
    var restoreAdminPin by remember { mutableStateOf("") }
    var restoreBackupPassword by remember { mutableStateOf("") }
    var restorePinError by remember { mutableStateOf<String?>(null) }

    var pendingFileRestoreBytes by remember { mutableStateOf<ByteArray?>(null) }
    var fileRestoreAdminPin by remember { mutableStateOf("") }
    var fileRestoreBackupPassword by remember { mutableStateOf("") }
    var fileRestorePinError by remember { mutableStateOf<String?>(null) }

    // Google Drive state
    val driveState by viewModel.driveState.collectAsStateWithLifecycle()
    var driveBackupsList by remember { mutableStateOf<List<com.example.util.DriveBackupItem>>(emptyList()) }
    var isLoadingDriveBackups by remember { mutableStateOf(false) }
    var driveBackupToRestore by remember { mutableStateOf<com.example.util.DriveBackupItem?>(null) }
    var driveRestorePassword by remember { mutableStateOf("") }
    var driveRestoreAdminPin by remember { mutableStateOf("") }
    var driveRestorePinError by remember { mutableStateOf<String?>(null) }
    var driveBackupToDelete by remember { mutableStateOf<com.example.util.DriveBackupItem?>(null) }
    var showDrivePrivacyNoticeDialog by remember { mutableStateOf(false) }
    var showDriveUploadPasswordDialog by remember { mutableStateOf(false) }
    var driveUploadPassword by remember { mutableStateOf("") }
    var driveUploadPasswordError by remember { mutableStateOf<String?>(null) }
    var pendingDriveUploadAfterPrivacy by remember { mutableStateOf(false) }

    val driveSignInLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.handleDriveSignInResult(result.data) { success, _ ->
            if (success) {
                isLoadingDriveBackups = true
                viewModel.listDriveBackups { list ->
                    isLoadingDriveBackups = false
                    driveBackupsList = list
                }
            }
        }
    }

    LaunchedEffect(driveState.isConnected) {
        if (driveState.isConnected) {
            isLoadingDriveBackups = true
            viewModel.listDriveBackups { list ->
                isLoadingDriveBackups = false
                driveBackupsList = list
            }
        } else {
            driveBackupsList = emptyList()
        }
    }

    var showClearConfirm by remember { mutableStateOf(false) }
    var clearAdminPin by remember { mutableStateOf("") }
    var clearPinError by remember { mutableStateOf<String?>(null) }

    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            try {
                val bytes = context.contentResolver.openInputStream(it)?.use { stream ->
                    stream.readBytes()
                }
                if (bytes != null && bytes.isNotEmpty()) {
                    pendingFileRestoreBytes = bytes
                    fileRestoreAdminPin = ""
                    fileRestoreBackupPassword = ""
                    fileRestorePinError = null
                } else {
                    viewModel.showMessage("الملف المختار فارغ!")
                }
            } catch (e: Exception) {
                viewModel.showMessage("تعذر قراءة ملف النسخة الاحتياطية")
            }
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri?.let {
            AutoBackupManager.takePersistableSafPermission(context, it)
            viewModel.setAutoBackupSafFolder(it.toString())
            safFolderUri = it.toString()
            refreshAutoBackupStatus()
        }
    }

    var isSavingToDriveSaf by remember { mutableStateOf(false) }
    var showDriveNotInstalledDialog by remember { mutableStateOf(false) }
    var showDriveUploadConfirmDialog by remember { mutableStateOf(false) }
    var pendingUploadedFile by remember { mutableStateOf<java.io.File?>(null) }

    val driveFolderPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch(Dispatchers.IO) {
            if (!com.example.util.isCloudUri(uri, context.packageName)) {
                viewModel.showMessage("هذا المجلد على الجهاز وليس على Google Drive، اختر مجلداً من قائمة Drive")
                return@launch
            }
            val isWritable = com.example.util.testTreeUriWritability(context, uri)
            if (!isWritable) {
                viewModel.showMessage("تطبيق Drive على جهازك لا يسمح باختيار مجلد للنسخ التلقائية، استخدم زرار الحفظ اليدوي")
                return@launch
            }
            AutoBackupManager.takePersistableSafPermission(context, uri)
            viewModel.setAutoBackupSafFolder(uri.toString())
            withContext(Dispatchers.Main) {
                safFolderUri = uri.toString()
                refreshAutoBackupStatus()
            }
            viewModel.showMessage("تم ربط مجلد Google Drive للنسخ التلقائية بنجاح")
        }
    }

    val driveRestoreFilePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch(Dispatchers.IO) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                    stream.readBytes()
                }
                if (bytes != null && bytes.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        pendingFileRestoreBytes = bytes
                        fileRestoreAdminPin = ""
                        fileRestoreBackupPassword = ""
                        fileRestorePinError = null
                    }
                } else {
                    viewModel.showMessage("الملف المختار فارغ!")
                }
            } catch (e: Exception) {
                viewModel.showMessage("تعذر قراءة ملف النسخة الاحتياطية من Google Drive")
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("النسخ الاحتياطي والاسترجاع", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("backup_screen")
        ) {
            // Backup Header Info
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CloudSync, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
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

                // Stale backup banner when last successful backup is older than 2x selected interval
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

            // Part 3: Optional Backup Encryption Card
            item {
                Text("تشفير النسخ الاحتياطية (اختياري):", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
            }

            item {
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
                                checked = encryptionEnabled,
                                onCheckedChange = { checked ->
                                    if (!checked) {
                                        viewModel.configureBackupEncryption(false, null) { _, msg ->
                                            encryptionEnabled = false
                                            encryptionPassword = ""
                                            encryptionConfirmPassword = ""
                                            encryptionStatusMessage = msg
                                        }
                                    } else {
                                        encryptionEnabled = true
                                    }
                                },
                                modifier = Modifier.testTag("backup_encryption_switch")
                            )
                        }

                        if (encryptionEnabled) {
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
                                value = encryptionPassword,
                                onValueChange = {
                                    encryptionPassword = it
                                    encryptionStatusMessage = null
                                },
                                label = { Text("كلمة مرور تشفير النسخ (8 أحرف على الأقل)") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("backup_encryption_password_input")
                            )

                            OutlinedTextField(
                                value = encryptionConfirmPassword,
                                onValueChange = {
                                    encryptionConfirmPassword = it
                                    encryptionStatusMessage = null
                                },
                                label = { Text("تأكيد كلمة مرور التشفير") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("backup_encryption_confirm_input")
                            )

                            Button(
                                onClick = {
                                    if (encryptionPassword.length < SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH) {
                                        encryptionStatusMessage = "كلمة مرور النسخة الاحتياطية يجب ألا تقل عن 8 أحرف"
                                        return@Button
                                    }
                                    if (encryptionPassword != encryptionConfirmPassword) {
                                        encryptionStatusMessage = "كلمتا المرور غير متطابقتين"
                                        return@Button
                                    }
                                    viewModel.configureBackupEncryption(true, encryptionPassword) { ok, msg ->
                                        encryptionStatusMessage = msg
                                        if (ok) {
                                            refreshAutoBackupStatus()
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

                        if (encryptionStatusMessage != null) {
                            Text(
                                text = encryptionStatusMessage!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            // Part 4: Auto-Backup Section
            item {
                Text("النسخ الاحتياطي التلقائي:", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
            }

            item {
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
                                Text("تفعيل النسخ الاحتياطي التلقائي", fontWeight = FontWeight.Bold)
                                Text(
                                    "حفظ نسخ مضغوطة ومتحقق من سلامتها دوريًا في الخلفية",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = autoBackupEnabled,
                                onCheckedChange = { enabled ->
                                    val shouldPromptNotif = enabled &&
                                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        !autoBackupManager.isNotificationPermissionGranted() &&
                                        !autoBackupManager.hasPromptedNotificationPermission()
                                    val count = retentionInput.toIntOrNull() ?: AutoBackupManager.DEFAULT_RETENTION_COUNT
                                    viewModel.configureAutoBackup(
                                        enabled = enabled,
                                        intervalCode = selectedInterval,
                                        retentionCount = count
                                    ) { ok, _ ->
                                        if (ok) refreshAutoBackupStatus()
                                    }
                                    if (shouldPromptNotif) {
                                        showNotificationRationaleDialog = true
                                    }
                                },
                                modifier = Modifier.testTag("backup_auto_switch")
                            )
                        }

                        // Persistent warning when notifications are denied or disabled
                        val showNotifDisabledWarning = !isNotifPermGranted && (
                            liveAutoBackupState.notificationPermissionDenied ||
                                liveAutoBackupState.notificationPermissionPrompted ||
                                autoBackupEnabled
                            )
                        if (showNotifDisabledWarning) {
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
                                                context.startActivity(
                                                    AutoBackupManager.createNotificationSettingsIntent(context)
                                                )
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

                        // Interval selection
                        Text("الفترة الزمنية:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        val intervals = listOf(
                            AutoBackupManager.INTERVAL_8H to "كل 8 ساعات",
                            AutoBackupManager.INTERVAL_12H to "كل 12 ساعة",
                            AutoBackupManager.INTERVAL_1D to "يوميًا",
                            AutoBackupManager.INTERVAL_1W to "أسبوعيًا",
                            AutoBackupManager.INTERVAL_1M to "شهريًا"
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(intervals, key = { it.first }) { (code, label) ->
                                FilterChip(
                                    selected = selectedInterval == code,
                                    onClick = {
                                        selectedInterval = code
                                        if (autoBackupEnabled) {
                                            val count = retentionInput.toIntOrNull() ?: AutoBackupManager.DEFAULT_RETENTION_COUNT
                                            viewModel.configureAutoBackup(true, code, count) { _, _ -> refreshAutoBackupStatus() }
                                        }
                                    },
                                    label = { Text(label, fontSize = 12.sp) },
                                    modifier = Modifier.testTag("backup_interval_$code")
                                )
                            }
                        }

                        // Retention count
                        OutlinedTextField(
                            value = retentionInput,
                            onValueChange = { valClean ->
                                if (valClean.all { it.isDigit() } && valClean.length <= 2) {
                                    retentionInput = valClean
                                    val num = valClean.toIntOrNull()
                                    if (num != null && num in AutoBackupManager.MIN_RETENTION_COUNT..AutoBackupManager.MAX_RETENTION_COUNT && autoBackupEnabled) {
                                        viewModel.configureAutoBackup(true, selectedInterval, num)
                                    }
                                }
                            },
                            label = { Text("عدد النسخ المحفوظة (${AutoBackupManager.MIN_RETENTION_COUNT} إلى ${AutoBackupManager.MAX_RETENTION_COUNT})") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("backup_retention_input")
                        )

                        // Folder choice
                        Text("مجلد الحفظ:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { folderPickerLauncher.launch(null) },
                                modifier = Modifier.weight(1f).testTag("backup_pick_saf_folder_btn")
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("اختيار مجلد خارجي", fontSize = 12.sp)
                            }
                            if (!safFolderUri.isNullOrBlank()) {
                                TextButton(
                                    onClick = {
                                        viewModel.setAutoBackupSafFolder(null)
                                        safFolderUri = null
                                        refreshAutoBackupStatus()
                                    }
                                ) {
                                    Text("استخدام المجلد الداخلي", fontSize = 11.sp)
                                }
                            }
                        }

                        if (safFolderUri.isNullOrBlank()) {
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
                            val selectedFolderLabel = remember(safFolderUri, liveAutoBackupState) {
                                autoBackupManager.getSelectedDestinationDisplayName()
                            }
                            Text(
                                text = "المجلد المحدد: $selectedFolderLabel ($safFolderUri)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("backup_selected_folder_info")
                            )
                        }

                        // Always display "آخر نسخة ناجحة: الاسم، المكان، الوقت"
                        val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
                        if (lastSuccessAt > 0L) {
                            val locDisplay = lastSuccessLocation.ifBlank {
                                autoBackupManager.getSelectedDestinationDisplayName()
                            }
                            val sizeDisplay = if (lastSuccessSizeBytes > 0L) {
                                " (${AutoBackupManager.formatFileSizeAr(lastSuccessSizeBytes)})"
                            } else ""
                            Text(
                                text = "آخر نسخة ناجحة: الاسم: $lastSuccessFile$sizeDisplay، المكان: $locDisplay، الوقت: ${df.format(Date(lastSuccessAt))}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF2E7D32),
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.testTag("backup_last_success_info")
                            )
                            if (lastSuccessSummaryText.isNotBlank()) {
                                Text(
                                    text = "ملخص السجلات: $lastSuccessSummaryText",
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

                        if (autoBackupEnabled) {
                            val intervalMillis = com.example.util.AutoBackupInterval.fromId(selectedInterval).millis
                            val nextExpectedMillis = (if (lastSuccessAt > 0L) lastSuccessAt else System.currentTimeMillis()) + intervalMillis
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

                        // Clear error display + "اختيار مجلد جديد" recovery action
                        if (!lastErrorMsg.isNullOrBlank()) {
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
                                        text = "آخر خطأ: $lastErrorMsg",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.testTag("backup_last_error_info")
                                    )
                                    OutlinedButton(
                                        onClick = { folderPickerLauncher.launch(null) },
                                        modifier = Modifier.fillMaxWidth().testTag("backup_choose_new_folder_btn")
                                    ) {
                                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("اختيار مجلد جديد", fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }

                        // Action Buttons: "نسخ احتياطي الآن" & "التحقق من النسخة الأخيرة"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    isRunningAutoNow = true
                                    viewModel.runAutoBackupNowWithDetails { result ->
                                        isRunningAutoNow = false
                                        latestRunNowResult = result
                                        refreshAutoBackupStatus()
                                    }
                                },
                                enabled = !isRunningAutoNow,
                                modifier = Modifier.weight(1f).testTag("backup_auto_run_now_btn")
                            ) {
                                Icon(Icons.Default.Backup, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isRunningAutoNow) "جاري النسخ..." else "نسخ احتياطي الآن", fontWeight = FontWeight.Bold)
                            }

                            OutlinedButton(
                                onClick = {
                                    isVerifyingLatest = true
                                    val pwd = encryptionPassword.takeIf { it.isNotBlank() }
                                    viewModel.verifyLatestBackup(pwd) { verifyRes ->
                                        isVerifyingLatest = false
                                        latestVerificationResult = verifyRes
                                    }
                                },
                                enabled = !isVerifyingLatest && !isRunningAutoNow,
                                modifier = Modifier.weight(1f).testTag("backup_verify_latest_btn")
                            ) {
                                Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isVerifyingLatest) "جاري الفحص..." else "التحقق من النسخة الأخيرة", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        // Detailed Result Card after "نسخ احتياطي الآن"
                        latestRunNowResult?.let { runRes ->
                            if (runRes.success) {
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
                        }

                        // Verification Result Card after "التحقق من النسخة الأخيرة"
                        latestVerificationResult?.let { verRes ->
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
                    }
                }
            }

            // Google Drive Cloud Backup Section (SAF - No API linking)
            val canBackupCloud = currentUser?.hasPermission(com.example.data.model.Permissions.BACKUP_RESTORE) == true
            if (canBackupCloud) {
                item {
                    Text(
                        text = "النسخ الاحتياطي على Google Drive (بدون ربط):",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }

                item {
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
                            // Status line
                            val lastOffDeviceTime = driveState.lastOffDeviceBackupAt
                            val lastOffDeviceText = if (lastOffDeviceTime > 0L) {
                                "آخر نسخة محفوظة على Drive: ${com.example.util.formatRelativeTimeAr(lastOffDeviceTime)}"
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

                            // Security warning if encryption is disabled
                            if (!encryptionEnabled) {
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

                            // Button A: Save to Google Drive Now (Directly inside Google Drive app)
                            Box(modifier = Modifier.fillMaxWidth().testTag("drive_saf_save_now_btn")) {
                                Button(
                                    onClick = {
                                        val pwdToUse = if (encryptionEnabled && encryptionPassword.isNotBlank()) encryptionPassword else null
                                        isSavingToDriveSaf = true
                                        viewModel.exportBackupFile(pwdToUse) { file ->
                                            coroutineScope.launch(Dispatchers.Main) {
                                                isSavingToDriveSaf = false
                                                val sent = com.example.util.ShareHelper.sendToPackage(
                                                    context = context,
                                                    file = file,
                                                    mimeType = "application/octet-stream",
                                                    packageName = "com.google.android.apps.docs",
                                                    title = "حفظ نسخة احتياطية في Google Drive"
                                                )
                                                if (sent) {
                                                    pendingUploadedFile = file
                                                    showDriveUploadConfirmDialog = true
                                                } else {
                                                    try { file.delete() } catch (_: Exception) {}
                                                    showDriveNotInstalledDialog = true
                                                }
                                            }
                                        }
                                    },
                                    enabled = !isSavingToDriveSaf,
                                    modifier = Modifier.fillMaxWidth().testTag("save_to_drive_button")
                                ) {
                                    if (isSavingToDriveSaf) {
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

                            // Button B: Pick Drive Folder for Auto Backups
                            OutlinedButton(
                                onClick = {
                                    driveFolderPickerLauncher.launch(null)
                                },
                                modifier = Modifier.fillMaxWidth().testTag("drive_saf_pick_folder_btn")
                            ) {
                                Icon(Icons.Default.FolderSpecial, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("اختيار مجلد Drive للنسخ التلقائية", fontWeight = FontWeight.SemiBold)
                            }

                            HorizontalDivider()

                            // Button C: Restore from Google Drive
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "اختر Drive من القائمة الجانبية ثم الملف",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("drive_saf_restore_note")
                                )
                                OutlinedButton(
                                    onClick = {
                                        driveRestoreFilePickerLauncher.launch(arrayOf("*/*"))
                                    },
                                    enabled = !isSecondaryDeviceRestricted,
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                                    modifier = Modifier.fillMaxWidth().testTag("drive_saf_restore_btn")
                                ) {
                                    Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        if (isSecondaryDeviceRestricted) "استعادة من Google Drive (متاح على الجهاز الأساسي فقط)"
                                        else "استعادة من Google Drive",
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Google Drive Cloud Backup Section (API - gated by ENABLE_DRIVE_API_LINKING)
            if (ENABLE_DRIVE_API_LINKING) {
                item {
                    Text("النسخ الاحتياطي السحابي (Google Drive):", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                }

                item {
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier.fillMaxWidth().testTag("google_drive_backup_card")
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            // Header & Status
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
                                                onClick = {
                                                    val intent = viewModel.getDriveSignInIntent()
                                                    driveSignInLauncher.launch(intent)
                                                },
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
                                        onClick = {
                                            val intent = viewModel.getDriveSignInIntent()
                                            driveSignInLauncher.launch(intent)
                                        },
                                        modifier = Modifier.testTag("drive_connect_button")
                                    ) {
                                        Icon(Icons.Default.Login, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("ربط الحساب", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }

                            // Security & encryption warning (encrypted-only policy)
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
                                        text = "الرفع إلى Google Drive يتم مشفّراً فقط (AES-256-GCM) داخل مجلد التطبيق المخفي (appDataFolder). تنبيه هام: ${com.example.util.GoogleDriveManager.ENCRYPTION_PASSWORD_WARNING_AR}.",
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
                                            text = com.example.util.GoogleDriveManager.REAUTH_REQUIRED_MESSAGE,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }

                            if (driveState.isConnected) {
                                // Auto Upload Switch
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("رفع تلقائي بعد كل نسخة محلية", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                                        Text("يتم رفع أحدث نسخة محلية مشفّرة تلقائياً إلى appDataFolder مع إعادة المحاولة عند انقطاع الشبكة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Switch(
                                        checked = driveState.isAutoUploadEnabled,
                                        onCheckedChange = { enabled ->
                                            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !autoBackupManager.isNotificationPermissionGranted()) {
                                                showNotificationRationaleDialog = true
                                            }
                                            viewModel.setDriveAutoUploadEnabled(enabled)
                                        },
                                        modifier = Modifier.testTag("drive_auto_upload_switch")
                                    )
                                }

                                // Wi-Fi Only Switch
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("الرفع عبر Wi-Fi فقط", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                                        Text("منع استهلاك باقة بيانات الهاتف أثناء الرفع السحابي التلقائي", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Switch(
                                        checked = driveState.wifiOnly,
                                        onCheckedChange = { viewModel.setDriveWifiOnly(it) },
                                        modifier = Modifier.testTag("drive_wifi_only_switch")
                                    )
                                }

                                HorizontalDivider()

                                // Retention settings
                                Text("عدد النسخ السحابية المحتفظ بها:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(5, 10, 30).forEach { count ->
                                        val isSelected = driveState.retentionCount == count
                                        FilterChip(
                                            selected = isSelected,
                                            onClick = { viewModel.setDriveRetentionCount(count) },
                                            label = { Text("$count نسخ") },
                                            modifier = Modifier.testTag("drive_retention_$count")
                                        )
                                    }
                                }

                                HorizontalDivider()

                                // Last upload info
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

                                // Upload Now Button (Encrypted-only + privacy notice on first upload)
                                Button(
                                    onClick = {
                                        if (!driveState.hasAcceptedPrivacyNotice) {
                                            pendingDriveUploadAfterPrivacy = true
                                            showDrivePrivacyNoticeDialog = true
                                        } else {
                                            val pwd = if (encryptionEnabled && encryptionPassword.length >= SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH) {
                                                encryptionPassword
                                            } else null
                                            if (pwd != null) {
                                                viewModel.uploadToDriveNow(pwd) { success, _ ->
                                                    if (success) {
                                                        viewModel.listDriveBackups { list ->
                                                            driveBackupsList = list
                                                        }
                                                    }
                                                }
                                            } else {
                                                driveUploadPassword = ""
                                                driveUploadPasswordError = null
                                                showDriveUploadPasswordDialog = true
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

                                // List of Cloud Backups
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "النسخ السحابية المتوفرة (${driveBackupsList.size}):",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    IconButton(
                                        onClick = {
                                            isLoadingDriveBackups = true
                                            viewModel.listDriveBackups { list ->
                                                isLoadingDriveBackups = false
                                                driveBackupsList = list
                                            }
                                        },
                                        modifier = Modifier.testTag("drive_refresh_backups_button")
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = "تحديث", modifier = Modifier.size(20.dp))
                                    }
                                }

                                if (isLoadingDriveBackups) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                    }
                                } else if (driveBackupsList.isEmpty()) {
                                    Text(
                                        text = "لا توجد نسخ احتياطية في مجلد Drive بعد.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        driveBackupsList.forEach { item ->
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
                                                            onClick = {
                                                                driveBackupToRestore = item
                                                                driveRestorePassword = ""
                                                                driveRestoreAdminPin = ""
                                                                driveRestorePinError = null
                                                            },
                                                            enabled = !isSecondaryDeviceRestricted,
                                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                            modifier = Modifier.testTag("drive_restore_btn_${item.id}")
                                                        ) {
                                                            Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                                            Spacer(modifier = Modifier.width(4.dp))
                                                            Text("استرجاع", fontSize = 11.sp)
                                                        }
                                                        IconButton(
                                                            onClick = { driveBackupToDelete = item },
                                                            modifier = Modifier.testTag("drive_delete_btn_${item.id}")
                                                        ) {
                                                            Icon(Icons.Default.Delete, contentDescription = "حذف", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Export Actions
            item {
                Text("النسخ الاحتياطي اليدوي:", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
            }

            item {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        // Create Backup Button
                        Button(
                            onClick = {
                                val pwdToUse = if (encryptionEnabled && encryptionPassword.length >= SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH) {
                                    encryptionPassword
                                } else null
                                viewModel.exportBackupFile(pwdToUse) { file ->
                                    ShareHelper.shareFile(context, file, "application/json", "نسخة احتياطية - متجري")
                                    viewModel.showMessage("تم إنشاء النسخة الاحتياطية بنجاح")
                                }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("export_json_backup_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("إنشاء نسخة احتياطية", fontWeight = FontWeight.Bold)
                        }

                        // Export Products CSV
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

                        // Export Sales CSV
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

            // Restore Section
            item {
                Text("استعادة البيانات:", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
            }

            item {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (isSecondaryDeviceRestricted) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("backup_secondary_primary_only_banner")
                            ) {
                                Text(
                                    text = "استعادة النسخ الاحتياطي ومسح بيانات المتجر: ${com.example.cloud.CloudSyncManager.PRIMARY_ONLY_MESSAGE}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        Button(
                            onClick = {
                                filePickerLauncher.launch("*/*")
                            },
                            enabled = !isSecondaryDeviceRestricted,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                            modifier = Modifier.fillMaxWidth().testTag("pick_backup_file_button")
                        ) {
                            Icon(Icons.Default.FileUpload, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("استيراد ملف نسخة احتياطية (.json)", fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = {
                                restoreAdminPin = ""
                                restoreBackupPassword = ""
                                restorePinError = null
                                showRestoreDialog = true
                            },
                            enabled = !isSecondaryDeviceRestricted,
                            modifier = Modifier.fillMaxWidth().testTag("restore_backup_button")
                        ) {
                            Icon(Icons.Default.ContentPaste, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("لصق نص النسخة الاحتياطية يدويًا")
                        }

                        Button(
                            onClick = {
                                clearAdminPin = ""
                                clearPinError = null
                                showClearConfirm = true
                            },
                            enabled = !isSecondaryDeviceRestricted,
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

            // Balance Integrity Checker Card (فحص سلامة الأرصدة - المرحلة ب)
            item(key = "integrity_check_card_item") {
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
                            } else {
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
                                            text = com.example.util.IntegrityChecker.OLD_DATA_EXPLANATION_AR,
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
                                        val isStock = d.type == com.example.util.IntegrityEntityType.PRODUCT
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
                                                    text = "المخزّن: ${com.example.util.IntegrityChecker.formatNum(d.storedValue, isStock)} | الحركات: ${com.example.util.IntegrityChecker.formatNum(d.movementsSum, isStock)} | الفرق: ${com.example.util.IntegrityChecker.formatNum(d.difference, isStock)}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val report = com.example.util.IntegrityChecker.formatReportAr(
                                            discrepancies = discrepancies,
                                            checkedAtMillis = integrityState.checkedAtMillis
                                        )
                                        val clipboard = context.applicationContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                        clipboard.setPrimaryClip(
                                            android.content.ClipData.newPlainText("تقرير فحص سلامة الأرصدة", report)
                                        )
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
                                        onClick = {
                                            reconcileAdminPin = ""
                                            reconcilePinError = null
                                            showReconcileDialog = true
                                        },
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
        }
    }

    // File Picker Restore Dialog
    if (pendingFileRestoreBytes != null) {
        val isEncryptedFile = remember(pendingFileRestoreBytes) {
            val bytes = pendingFileRestoreBytes
            if (bytes != null) BackupHelper.isBackupPayloadEncrypted(bytes) else false
        }
        AlertDialog(
            onDismissRequest = {
                pendingFileRestoreBytes = null
                fileRestoreAdminPin = ""
                fileRestoreBackupPassword = ""
                fileRestorePinError = null
            },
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
                            value = fileRestoreBackupPassword,
                            onValueChange = {
                                fileRestoreBackupPassword = it
                                fileRestorePinError = null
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
                        value = fileRestoreAdminPin,
                        onValueChange = {
                            if (appLockEnabled) {
                                if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                    fileRestoreAdminPin = it
                                    fileRestorePinError = null
                                }
                            } else {
                                fileRestoreAdminPin = it
                                fileRestorePinError = null
                            }
                        },
                        label = { Text(if (appLockEnabled) "رمز PIN للمدير" else "اكتب: استعادة") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("file_restore_admin_pin_input")
                    )
                    if (fileRestorePinError != null) {
                        Text(
                            text = fileRestorePinError!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("file_restore_pin_error")
                        )
                    }
                }
            },
            confirmButton = {
                val canConfirm = if (appLockEnabled) fileRestoreAdminPin.length >= 4 else fileRestoreAdminPin.trim() == "استعادة"
                Button(
                    onClick = {
                        val bytes = pendingFileRestoreBytes ?: return@Button
                        viewModel.restoreBackupBytes(
                            bytes = bytes,
                            adminPin = fileRestoreAdminPin,
                            backupPassword = fileRestoreBackupPassword.ifBlank { null }
                        ) { success ->
                            if (success) {
                                pendingFileRestoreBytes = null
                                fileRestoreAdminPin = ""
                                fileRestoreBackupPassword = ""
                                fileRestorePinError = null
                            } else {
                                fileRestorePinError = viewModel.snackbarMessage.value ?: "تعذر استعادة النسخة"
                            }
                        }
                    },
                    enabled = canConfirm && (!isEncryptedFile || fileRestoreBackupPassword.isNotBlank()),
                    modifier = Modifier.testTag("confirm_file_restore_button")
                ) {
                    Text("تأكيد واستعادة")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        pendingFileRestoreBytes = null
                        fileRestoreAdminPin = ""
                        fileRestoreBackupPassword = ""
                        fileRestorePinError = null
                    }
                ) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Restore Dialog (Manual JSON Paste)
    if (showRestoreDialog) {
        val isEncryptedPaste = SecurityUtils.isEncryptedBackupText(restoreJsonText)
        Dialog(onDismissRequest = { showRestoreDialog = false }) {
            Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.86f)) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text("استعادة نسخة احتياطية", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("الصق محتوى ملف النسخة الاحتياطية (JSON أو نص مشفر) هنا:", style = MaterialTheme.typography.bodySmall)

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = restoreJsonText,
                        onValueChange = { restoreJsonText = it },
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag("restore_json_input"),
                        placeholder = { Text("{\"version\": 1, \"products\": [...]}") }
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    if (isEncryptedPaste) {
                        OutlinedTextField(
                            value = restoreBackupPassword,
                            onValueChange = {
                                restoreBackupPassword = it
                                restorePinError = null
                            },
                            label = { Text("كلمة مرور فك تشفير النسخة الاحتياطية") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("restore_backup_password_input")
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    OutlinedTextField(
                        value = restoreAdminPin,
                        onValueChange = {
                            if (appLockEnabled) {
                                if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                    restoreAdminPin = it
                                    restorePinError = null
                                }
                            } else {
                                restoreAdminPin = it
                                restorePinError = null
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

                    if (restorePinError != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = restorePinError!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("restore_pin_error")
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    val canConfirm = if (appLockEnabled) restoreAdminPin.length >= 4 else restoreAdminPin.trim() == "استعادة"
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                showRestoreDialog = false
                                restoreAdminPin = ""
                                restoreBackupPassword = ""
                                restorePinError = null
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("إلغاء") }
                        Button(
                            onClick = {
                                if (restoreJsonText.isNotBlank()) {
                                    viewModel.restoreBackup(
                                        jsonString = restoreJsonText,
                                        adminPin = restoreAdminPin,
                                        backupPassword = restoreBackupPassword.ifBlank { null }
                                    ) { success ->
                                        if (success) {
                                            showRestoreDialog = false
                                            restoreJsonText = ""
                                            restoreAdminPin = ""
                                            restoreBackupPassword = ""
                                            restorePinError = null
                                        } else {
                                            restorePinError = viewModel.snackbarMessage.value ?: "رمز PIN للمدير غير صحيح"
                                        }
                                    }
                                }
                            },
                            enabled = restoreJsonText.isNotBlank() && canConfirm && (!isEncryptedPaste || restoreBackupPassword.isNotBlank()),
                            modifier = Modifier.weight(1.5f).testTag("confirm_restore_button")
                        ) {
                            Text("بدء الاستعادة")
                        }
                    }
                }
            }
        }
    }

    // Confirm Clear All (Requires typed Admin PIN when appLockEnabled=true, or "مسح" when appLockEnabled=false)
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = {
                showClearConfirm = false
                clearAdminPin = ""
                clearPinError = null
            },
            title = { Text("مسح كافة البيانات") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("تحذير: سيتم مسح كافة المنتجات، الفواتير، الحسابات والعملاء! هذا الإجراء لا يمكن التراجع عنه إلا بوجود نسخة احتياطية.")
                    Text(
                        text = if (appLockEnabled) {
                            "أدخل رمز PIN للمدير كتابةً للتأكيد (لا تُقبل البصمة):"
                        } else {
                            "اكتب كلمة «مسح» للتأكيد:"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold)
                    )
                    OutlinedTextField(
                        value = clearAdminPin,
                        onValueChange = {
                            if (appLockEnabled) {
                                if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                    clearAdminPin = it
                                    clearPinError = null
                                }
                            } else {
                                clearAdminPin = it
                                clearPinError = null
                            }
                        },
                        label = { Text(if (appLockEnabled) "رمز PIN للمدير" else "اكتب: مسح") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backup_clear_admin_pin_input")
                    )
                    if (clearPinError != null) {
                        Text(
                            text = clearPinError!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("backup_clear_pin_error")
                        )
                    }
                }
            },
            confirmButton = {
                val canConfirm = if (appLockEnabled) clearAdminPin.length >= 4 else clearAdminPin.trim() == "مسح"
                Button(
                    onClick = {
                        viewModel.clearAllStoreData(clearAdminPin) { success, err ->
                            if (success) {
                                showClearConfirm = false
                                clearAdminPin = ""
                                clearPinError = null
                            } else {
                                clearPinError = err ?: "رمز PIN للمدير غير صحيح"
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
                        showClearConfirm = false
                        clearAdminPin = ""
                        clearPinError = null
                    }
                ) { Text("إلغاء") }
            }
        )
    }

    // Short explanation dialog before requesting POST_NOTIFICATIONS runtime permission on Android 13+
    if (showNotificationRationaleDialog) {
        AlertDialog(
            onDismissRequest = {
                showNotificationRationaleDialog = false
                autoBackupManager.markNotificationPermissionPrompted(false)
                isNotifPermGranted = autoBackupManager.isNotificationPermissionGranted()
            },
            modifier = Modifier.testTag("backup_notification_rationale_dialog"),
            icon = {
                Icon(
                    Icons.Default.NotificationsActive,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = {
                Text("تفعيل إشعارات النسخ الاحتياطي", fontWeight = FontWeight.Bold)
            },
            text = {
                Text(AutoBackupManager.NOTIFICATION_RATIONALE_TEXT_AR)
            },
            confirmButton = {
                Button(
                    onClick = {
                        showNotificationRationaleDialog = false
                        autoBackupManager.markNotificationPermissionPrompted(false)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            try {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } catch (_: Exception) {
                                autoBackupManager.markNotificationPermissionPrompted(false)
                                isNotifPermGranted = autoBackupManager.isNotificationPermissionGranted()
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
                        showNotificationRationaleDialog = false
                        autoBackupManager.markNotificationPermissionPrompted(false)
                        isNotifPermGranted = autoBackupManager.isNotificationPermissionGranted()
                    },
                    modifier = Modifier.testTag("backup_notification_rationale_dismiss_btn")
                ) {
                    Text("رفض / لاحقًا")
                }
            }
        )
    }

    // Privacy notice dialog before first Google Drive upload
    if (showDrivePrivacyNoticeDialog) {
        AlertDialog(
            onDismissRequest = {
                showDrivePrivacyNoticeDialog = false
                pendingDriveUploadAfterPrivacy = false
            },
            modifier = Modifier.testTag("drive_privacy_notice_dialog"),
            icon = { Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("إشعار الخصوصية والرفع السحابي", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(com.example.util.GoogleDriveManager.PRIVACY_NOTICE_AR, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = com.example.util.GoogleDriveManager.ENCRYPTION_PASSWORD_WARNING_AR,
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
                        showDrivePrivacyNoticeDialog = false
                        if (pendingDriveUploadAfterPrivacy) {
                            pendingDriveUploadAfterPrivacy = false
                            val pwd = if (encryptionEnabled && encryptionPassword.length >= SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH) {
                                encryptionPassword
                            } else null
                            if (pwd != null) {
                                viewModel.uploadToDriveNow(pwd) { success, _ ->
                                    if (success) {
                                        viewModel.listDriveBackups { list -> driveBackupsList = list }
                                    }
                                }
                            } else {
                                driveUploadPassword = ""
                                driveUploadPasswordError = null
                                showDriveUploadPasswordDialog = true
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
                    showDrivePrivacyNoticeDialog = false
                    pendingDriveUploadAfterPrivacy = false
                }) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Encrypted-only password dialog for Google Drive upload
    if (showDriveUploadPasswordDialog) {
        AlertDialog(
            onDismissRequest = {
                showDriveUploadPasswordDialog = false
                driveUploadPassword = ""
                driveUploadPasswordError = null
            },
            modifier = Modifier.testTag("drive_upload_password_dialog"),
            title = { Text("كلمة مرور تشفير النسخة السحابية", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = com.example.util.GoogleDriveManager.ENCRYPTION_PASSWORD_WARNING_AR,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedTextField(
                        value = driveUploadPassword,
                        onValueChange = {
                            driveUploadPassword = it
                            driveUploadPasswordError = null
                        },
                        label = { Text("كلمة مرور التشفير (${SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH} أحرف على الأقل)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("drive_upload_password_input")
                    )
                    if (driveUploadPasswordError != null) {
                        Text(
                            text = driveUploadPasswordError!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (!SecurityUtils.isValidBackupPassword(driveUploadPassword)) {
                            driveUploadPasswordError = "كلمة المرور يجب ألا تقل عن ${SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH} أحرف"
                        } else {
                            val pwd = driveUploadPassword
                            showDriveUploadPasswordDialog = false
                            driveUploadPassword = ""
                            viewModel.uploadToDriveNow(pwd) { success, _ ->
                                if (success) {
                                    viewModel.listDriveBackups { list -> driveBackupsList = list }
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
                    showDriveUploadPasswordDialog = false
                    driveUploadPassword = ""
                }) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Restore from Google Drive Dialog (ALWAYS requires manual ADMIN PIN, no biometrics)
    driveBackupToRestore?.let { item ->
        AlertDialog(
            onDismissRequest = {
                driveBackupToRestore = null
                driveRestorePassword = ""
                driveRestoreAdminPin = ""
                driveRestorePinError = null
            },
            title = { Text("استرجاع من Google Drive") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "استرجاع النسخة «${item.name}» سيستبدل بيانات المتجر الحالية بالكامل بعد حفظ نسخة أمان تلقائية. يلزم إدخال رمز PIN للمدير يدوياً (البصمة غير مسموحة في الاسترجاع):"
                    )
                    OutlinedTextField(
                        value = driveRestorePassword,
                        onValueChange = {
                            driveRestorePassword = it
                            driveRestorePinError = null
                        },
                        label = { Text("كلمة مرور فك تشفير النسخة") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("drive_restore_password_input")
                    )
                    OutlinedTextField(
                        value = driveRestoreAdminPin,
                        onValueChange = {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                driveRestoreAdminPin = it
                                driveRestorePinError = null
                            }
                        },
                        label = { Text("رمز PIN للمدير (كتابة يدوية)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("drive_restore_admin_pin_input")
                    )
                    if (driveRestorePinError != null) {
                        Text(
                            text = driveRestorePinError!!,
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
                            driveRestoreAdminPin,
                            driveRestorePassword.takeIf { it.isNotBlank() }
                        ) { outcome ->
                            if (outcome.success) {
                                driveBackupToRestore = null
                                refreshAutoBackupStatus()
                            } else {
                                driveRestorePinError = outcome.message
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
                TextButton(onClick = { driveBackupToRestore = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Delete from Google Drive Dialog
    driveBackupToDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { driveBackupToDelete = null },
            title = { Text("حذف نسخة سحابية") },
            text = { Text("هل أنت متأكد من حذف النسخة «${item.name}» من Google Drive نهائياً؟") },
            confirmButton = {
                Button(
                    onClick = {
                        val fileId = item.id
                        viewModel.deleteDriveBackup(fileId) { success, _ ->
                            if (success) {
                                driveBackupsList = driveBackupsList.filter { it.id != fileId }
                            }
                            driveBackupToDelete = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_drive_delete_button")
                ) {
                    Text("حذف")
                }
            },
            dismissButton = {
                TextButton(onClick = { driveBackupToDelete = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    if (showDriveNotInstalledDialog) {
        AlertDialog(
            onDismissRequest = { showDriveNotInstalledDialog = false },
            modifier = Modifier.testTag("drive_not_installed_dialog"),
            icon = {
                Icon(Icons.Default.CloudOff, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            },
            title = {
                Text("تطبيق Google Drive غير مثبّت على هذا الجهاز", fontWeight = FontWeight.Bold)
            },
            text = {
                Text("يلزم تثبيت تطبيق Google Drive الرسمي على جهازك لحفظ النسخة الاحتياطية سحابياً مباشرة.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDriveNotInstalledDialog = false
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
                    onClick = { showDriveNotInstalledDialog = false },
                    modifier = Modifier.testTag("cancel_not_installed_btn")
                ) {
                    Text("إلغاء")
                }
            }
        )
    }

    if (showDriveUploadConfirmDialog) {
        AlertDialog(
            onDismissRequest = {
                showDriveUploadConfirmDialog = false
                try { pendingUploadedFile?.delete() } catch (_: Exception) {}
                pendingUploadedFile = null
            },
            modifier = Modifier.testTag("drive_upload_confirm_dialog"),
            icon = {
                Icon(Icons.Default.CloudDone, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            },
            title = {
                Text("تأكيد الحفظ على Google Drive", fontWeight = FontWeight.Bold)
            },
            text = {
                Text("هل تم حفظ النسخة في Google Drive بنجاح؟")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDriveUploadConfirmDialog = false
                        viewModel.googleDriveManager.recordOffDeviceBackup()
                        viewModel.showMessage("تم تسجيل حفظ النسخة على Google Drive بنجاح")
                        try { pendingUploadedFile?.delete() } catch (_: Exception) {}
                        pendingUploadedFile = null
                    },
                    modifier = Modifier.testTag("confirm_drive_upload_yes_btn")
                ) {
                    Text("نعم، تم")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        showDriveUploadConfirmDialog = false
                        try { pendingUploadedFile?.delete() } catch (_: Exception) {}
                        pendingUploadedFile = null
                    },
                    modifier = Modifier.testTag("confirm_drive_upload_no_btn")
                ) {
                    Text("لا")
                }
            }
        )
    }

    // Balance Integrity Reconciliation Preview & Admin PIN Dialog
    if (showReconcileDialog) {
        val discrepancies = integrityState.discrepancies
        AlertDialog(
            onDismissRequest = {
                if (!integrityState.isReconciling) {
                    showReconcileDialog = false
                    reconcileAdminPin = ""
                    reconcilePinError = null
                }
            },
            modifier = Modifier.testTag("integrity_reconcile_dialog"),
            icon = {
                Icon(Icons.Default.FactCheck, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            },
            title = {
                Text("معاينة تسوية الفروق", fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "عدد قيود التسوية التي ستُضاف: ${discrepancies.size}",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "سيتم حفظ نسخة احتياطية تلقائية قبل التسوية، ثم إضافة قيود تسوية (${com.example.util.IntegrityChecker.SYNC_ADJUSTMENT_NOTE}) لمطابقة سجل الحركات دون تعديل أي رصيد مخزّن.",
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
                                val isStock = d.type == com.example.util.IntegrityEntityType.PRODUCT
                                Text(
                                    text = "• [${d.type.labelAr}] ${d.entityName}: فرق ${com.example.util.IntegrityChecker.formatNum(d.difference, isStock)}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = reconcileAdminPin,
                        onValueChange = {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                reconcileAdminPin = it
                                reconcilePinError = null
                            }
                        },
                        label = { Text("رمز PIN للمدير") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("integrity_reconcile_pin_input")
                    )
                    if (reconcilePinError != null) {
                        Text(
                            text = reconcilePinError!!,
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
                        viewModel.reconcileIntegrityDiscrepancies(reconcileAdminPin) { success, err ->
                            if (success) {
                                showReconcileDialog = false
                                reconcileAdminPin = ""
                                reconcilePinError = null
                            } else {
                                reconcilePinError = err ?: "تعذر إتمام التسوية"
                            }
                        }
                    },
                    enabled = reconcileAdminPin.length >= 4 && !integrityState.isReconciling,
                    modifier = Modifier.testTag("integrity_reconcile_confirm_btn")
                ) {
                    Text(if (integrityState.isReconciling) "جارٍ التسوية..." else "تأكيد التسوية")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        showReconcileDialog = false
                        reconcileAdminPin = ""
                        reconcilePinError = null
                    },
                    enabled = !integrityState.isReconciling
                ) {
                    Text("إلغاء")
                }
            }
        )
    }
}

