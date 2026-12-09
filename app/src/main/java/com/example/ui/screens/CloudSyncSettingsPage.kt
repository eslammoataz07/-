package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.MatgariApp
import com.example.cloud.*
import com.example.ui.MainViewModel
import kotlinx.coroutines.launch

/** ثابت متروك للتوافق — معطّل. */
const val SHOW_EXPERIMENTAL_SYNC_BANNER = false

private const val PERIODIC_SYNC_NOTICE_AR = "المزامنة دورية وليست لحظية"
private const val TWO_FACTOR_NOTICE_AR = "فعّل التحقق بخطوتين على حساب جوجل لحماية بيانات متجرك."
private const val SYNC_PASSWORD_WARNING_AR =
    "كلمة مرور المزامنة تُشفّر بياناتك على Google Drive ولا يمكن استعادتها عند نسيانها — احفظها في مكان آمن."

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudSyncSettingsPage(
    viewModel: MainViewModel,
    currentStoreName: String,
    onBack: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onNavigateToSecurity: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onNavigateToUsers: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cloudManager = viewModel.cloudSyncManager
    val uiState by cloudManager.state.collectAsStateWithLifecycle()
    val unresolvedConflictsFlow = remember(cloudManager, cloudManager.syncEngine) {
        cloudManager.unresolvedConflictsFlow
    }
    val unresolvedConflicts by unresolvedConflictsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()

    var storeNameInput by remember(currentStoreName) {
        mutableStateOf(currentStoreName.ifBlank { "متجري" })
    }
    var syncPasswordInput by remember { mutableStateOf("") }
    var syncPasswordConfirmInput by remember { mutableStateOf("") }
    var joinPasswordInput by remember { mutableStateOf("") }
    var rotatedPasswordInput by remember { mutableStateOf("") }
    var showPasswordVisible by remember { mutableStateOf(false) }

    var showChangePasswordDialog by remember { mutableStateOf(false) }
    var showDeleteCloudDialog by remember { mutableStateOf(false) }

    val gmailSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { activityResult ->
        val provider = cloudManager.identityProvider as? GoogleIdentityProvider
        scope.launch {
            if (provider != null && activityResult.data != null) {
                val parsed = provider.handleGmailSignInIntentResult(activityResult.data)
                cloudManager.handleGoogleSignInIntentResult(parsed)
                if (cloudManager.isCloudLinkActive()) {
                    (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                }
            } else if (activityResult.resultCode != Activity.RESULT_OK) {
                cloudManager.handleGoogleSignInIntentResult(
                    Result.failure(IllegalStateException("CANCELLED"))
                )
            }
        }
    }

    val driveAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        val provider = cloudManager.driveAuthProvider as? GoogleDriveAuthProvider
        scope.launch {
            if (activityResult.resultCode == Activity.RESULT_OK && provider != null) {
                val parsed = provider.handleAuthorizationActivityResult(activityResult.data)
                cloudManager.onDriveAuthorizationCompleted(parsed)
                if (cloudManager.isCloudLinkActive()) {
                    (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                }
            } else {
                cloudManager.onDriveAuthorizationCompleted(
                    DriveAuthResult.ReauthRequired("لم تكتمل الموافقة على صلاحية Google Drive.")
                )
            }
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    val requestNotificationPermissionIfNeeded: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val startGoogleSignIn: () -> Unit = {
        requestNotificationPermissionIfNeeded()
        val idProvider = cloudManager.identityProvider
        if (idProvider is GoogleIdentityProvider && !idProvider.isConfigured()) {
            runCatching {
                gmailSignInLauncher.launch(idProvider.createGmailSignInIntent())
            }.onFailure { err ->
                scope.launch {
                    cloudManager.handleGoogleSignInIntentResult(Result.failure(err))
                }
            }
        } else {
            scope.launch {
                cloudManager.signInWithGoogle(context)
            }
        }
    }

    LaunchedEffect(Unit) {
        if (uiState.isSignedIn || uiState.isLinkedActive) {
            cloudManager.refreshCloudStatus()
        } else {
            cloudManager.refreshLocalSyncStats()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("المزامنة عبر Google Drive", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("cloud_sync_back_btn")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "رجوع"
                        )
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("cloud_sync_page"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Fixed single-line periodic sync note
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_periodic_notice")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = PERIODIC_SYNC_NOTICE_AR,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            // Inline error or info banner
            if (!uiState.errorMessageAr.isNullOrBlank()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_error_banner")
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
                                text = uiState.errorMessageAr!!,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }

            if (!uiState.infoMessageAr.isNullOrBlank()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_info_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = uiState.infoMessageAr!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }

            // Safety backup path notice if a backup was recently created
            if (!uiState.lastSafetyBackupPath.isNullOrBlank()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_safety_backup_notice")
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Backup,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "تم حفظ نسخة احتياطية محلية آمنة قبل الاستبدال",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                                Text(
                                    text = uiState.lastSafetyBackupPath!!,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                        }
                    }
                }
            }

            // State 1: Cloud sync data was deleted from Google Drive
            if (uiState.isCloudDataDeleted) {
                item {
                    CloudDataDeletedCard(
                        storeName = storeNameInput,
                        onStoreNameChange = { storeNameInput = it },
                        password = syncPasswordInput,
                        onPasswordChange = { syncPasswordInput = it },
                        confirmPassword = syncPasswordConfirmInput,
                        onConfirmPasswordChange = { syncPasswordConfirmInput = it },
                        showPassword = showPasswordVisible,
                        onToggleShowPassword = { showPasswordVisible = !showPasswordVisible },
                        isBusy = uiState.isSyncing || uiState.isLoading,
                        onReupload = {
                            scope.launch {
                                val res = cloudManager.reuploadAfterCloudDeleted(
                                    storeName = storeNameInput.ifBlank { currentStoreName },
                                    syncPassword = syncPasswordInput,
                                    actor = currentUser
                                )
                                if (res.isSuccess) {
                                    syncPasswordInput = ""
                                    syncPasswordConfirmInput = ""
                                    (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                                }
                            }
                        },
                        onUnlink = {
                            scope.launch { cloudManager.unlinkThisDevice() }
                        }
                    )
                }
            } else if (!uiState.isSignedIn && !uiState.isLinkedActive) {
                // State 2: Not signed in yet
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_sign_in_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Default.CloudSync,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                }
                                Column {
                                    Text(
                                        text = "مزامنة أجهزتك عبر حساب Gmail واحد",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = "كل أجهزتك متساوية — بياناتك تُحفظ مشفّرة في مساحة التطبيق الخاصة على Google Drive.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            Button(
                                onClick = startGoogleSignIn,
                                enabled = !uiState.isLoading && !uiState.isSyncing,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("cloud_sign_in_btn")
                            ) {
                                if (uiState.isLoading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(Modifier.width(8.dp))
                                } else {
                                    Icon(Icons.Default.AccountCircle, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text("تسجيل الدخول بحساب Gmail", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            } else if (uiState.needsDriveAuthorization) {
                // State 3: Needs Google Drive appDataFolder authorization
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_drive_auth_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "مطلوب منح صلاحية Google Drive",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "سيصل التطبيق فقط إلى مجلد بيانات التطبيق المخفي (appDataFolder) ولن يقرأ ملفاتك الأخرى.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = {
                                    val pi = uiState.pendingDriveAuthIntent
                                    if (pi != null) {
                                        driveAuthLauncher.launch(IntentSenderRequest.Builder(pi).build())
                                    } else {
                                        startGoogleSignIn()
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("cloud_grant_drive_btn")
                            ) {
                                Icon(Icons.Default.CloudDone, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("منح صلاحية Google Drive", fontWeight = FontWeight.Bold)
                            }
                            TextButton(
                                onClick = { scope.launch { cloudManager.unlinkThisDevice() } },
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text("إلغاء وتسجيل الخروج")
                            }
                        }
                    }
                }
            } else if (!uiState.isLinkedActive) {
                // State 4: Signed in, Drive authorized, inspecting / linking store
                val pendingChoice = uiState.pendingInitialChoice
                if (pendingChoice != null) {
                    item {
                        InitialSyncChoiceCard(
                            conflict = pendingChoice,
                            isBusy = uiState.isSyncing,
                            onUseCloud = {
                                scope.launch {
                                    val res = cloudManager.resolveInitialSyncChoice(InitialSyncChoice.USE_CLOUD, currentUser)
                                    if (res.isSuccess && cloudManager.isCloudLinkActive()) {
                                        joinPasswordInput = ""
                                        (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                                    }
                                }
                            },
                            onUploadLocal = {
                                scope.launch {
                                    val res = cloudManager.resolveInitialSyncChoice(InitialSyncChoice.UPLOAD_LOCAL, currentUser)
                                    if (res.isSuccess && cloudManager.isCloudLinkActive()) {
                                        joinPasswordInput = ""
                                        (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                                    }
                                }
                            },
                            onCancel = {
                                scope.launch {
                                    cloudManager.resolveInitialSyncChoice(InitialSyncChoice.CANCEL, currentUser)
                                }
                            }
                        )
                    }
                } else if (uiState.isLegacyStoreDetected) {
                    item {
                        LegacyStoreResetCard(
                            storeName = storeNameInput,
                            onStoreNameChange = { storeNameInput = it },
                            password = syncPasswordInput,
                            onPasswordChange = { syncPasswordInput = it },
                            confirmPassword = syncPasswordConfirmInput,
                            onConfirmPasswordChange = { syncPasswordConfirmInput = it },
                            showPassword = showPasswordVisible,
                            onToggleShowPassword = { showPasswordVisible = !showPasswordVisible },
                            isBusy = uiState.isSyncing || uiState.isLoading,
                            onResetAndStartFresh = {
                                scope.launch {
                                    val res = cloudManager.resetLegacyStoreAndStartFresh(
                                        storeName = storeNameInput.ifBlank { currentStoreName },
                                        syncPassword = syncPasswordInput,
                                        actor = currentUser
                                    )
                                    if (res.isSuccess) {
                                        syncPasswordInput = ""
                                        syncPasswordConfirmInput = ""
                                        (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                                    }
                                }
                            },
                            onSignOut = {
                                scope.launch { cloudManager.unlinkThisDevice() }
                            }
                        )
                    }
                } else if (uiState.remoteInspection is RemoteStoreInspection.ActiveStore) {
                    val activeMeta = (uiState.remoteInspection as RemoteStoreInspection.ActiveStore).meta
                    item {
                        JoinExistingStoreCard(
                            accountEmail = uiState.currentIdentity?.email.orEmpty(),
                            storeName = activeMeta.name,
                            password = joinPasswordInput,
                            onPasswordChange = { joinPasswordInput = it },
                            showPassword = showPasswordVisible,
                            onToggleShowPassword = { showPasswordVisible = !showPasswordVisible },
                            isBusy = uiState.isSyncing || uiState.isLoading,
                            syncProgress = uiState.syncProgress,
                            onJoin = {
                                scope.launch {
                                    val res = cloudManager.joinStoreWithPassword(joinPasswordInput, currentUser)
                                    if (res.isSuccess && res.getOrNull() is ConnectToStoreResult.Connected) {
                                        joinPasswordInput = ""
                                        (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                                    }
                                }
                            },
                            onSignOut = {
                                scope.launch { cloudManager.unlinkThisDevice() }
                            }
                        )
                    }
                } else {
                    // No store on Drive yet -> create new encrypted store
                    item {
                        CreateNewStoreCard(
                            accountEmail = uiState.currentIdentity?.email.orEmpty(),
                            storeName = storeNameInput,
                            onStoreNameChange = { storeNameInput = it },
                            password = syncPasswordInput,
                            onPasswordChange = { syncPasswordInput = it },
                            confirmPassword = syncPasswordConfirmInput,
                            onConfirmPasswordChange = { syncPasswordConfirmInput = it },
                            showPassword = showPasswordVisible,
                            onToggleShowPassword = { showPasswordVisible = !showPasswordVisible },
                            isBusy = uiState.isSyncing || uiState.isLoading,
                            syncProgress = uiState.syncProgress,
                            onCreate = {
                                scope.launch {
                                    val res = cloudManager.createStoreWithPassword(
                                        storeName = storeNameInput.ifBlank { currentStoreName },
                                        syncPassword = syncPasswordInput,
                                        actor = currentUser
                                    )
                                    if (res.isSuccess) {
                                        syncPasswordInput = ""
                                        syncPasswordConfirmInput = ""
                                        (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                                    }
                                }
                            },
                            onSignOut = {
                                scope.launch { cloudManager.unlinkThisDevice() }
                            }
                        )
                    }
                }
            } else {
                // State 5: Linked active peer device
                item {
                    LinkedStatusCard(
                        accountEmail = uiState.currentIdentity?.email
                            ?: cloudManager.prefs.linkedAccountEmail
                            ?: "حساب Google مرتبط",
                        storeName = uiState.storeMeta?.name ?: cloudManager.prefs.linkedStoreName ?: currentStoreName,
                        lastSyncLabel = uiState.lastSyncLabelAr,
                        pendingCount = uiState.pendingChangesCount,
                        isSyncing = uiState.isSyncing,
                        syncProgress = uiState.syncProgress,
                        canSyncNow = uiState.canSyncNow,
                        onSyncNow = {
                            scope.launch { cloudManager.syncNow(manual = true) }
                        }
                    )
                }

                // Rotated sync password prompt if another device changed it
                if (uiState.needsSyncPasswordRotation) {
                    item {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_rotated_password_card")
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "تم تغيير كلمة مرور المزامنة من جهاز آخر",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                )
                                OutlinedTextField(
                                    value = rotatedPasswordInput,
                                    onValueChange = { rotatedPasswordInput = it },
                                    label = { Text("أدخل كلمة مرور المزامنة الجديدة") },
                                    singleLine = true,
                                    visualTransformation = if (showPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("cloud_rotated_password_input")
                                )
                                Button(
                                    onClick = {
                                        scope.launch {
                                            val res = cloudManager.enterRotatedSyncPassword(rotatedPasswordInput)
                                            if (res.isSuccess) {
                                                rotatedPasswordInput = ""
                                                cloudManager.syncNow(manual = true)
                                            }
                                        }
                                    },
                                    enabled = rotatedPasswordInput.length >= SyncCrypto.MIN_SYNC_PASSWORD_LENGTH && !uiState.isSyncing,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("cloud_rotated_password_submit_btn")
                                ) {
                                    Text("تحديث واستئناف المزامنة", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                // Explicit confirmation card after local backup restore
                if (uiState.requiresExplicitSyncConfirmation) {
                    item {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_restore_confirm_card")
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "المزامنة متوقفة مؤقتاً بعد الاستعادة",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                )
                                uiState.requiresExplicitSyncReasonAr?.let { reason ->
                                    Text(text = reason, style = MaterialTheme.typography.bodySmall)
                                }
                                Button(
                                    onClick = {
                                        scope.launch {
                                            cloudManager.confirmReuploadAfterRestoreOrWipe(currentUser)
                                        }
                                    },
                                    enabled = !uiState.isSyncing,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("cloud_confirm_reupload_btn")
                                ) {
                                    Text("اعتماد البيانات الحالية ورفعها للسحابة", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                // Sync Preferences Card
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "خيارات المزامنة",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("المزامنة التلقائية", style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "مزامنة التغييرات تلقائياً في الخلفية",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = uiState.autoSyncEnabled,
                                    onCheckedChange = { cloudManager.setAutoSyncEnabled(it) },
                                    modifier = Modifier.testTag("cloud_auto_sync_switch")
                                )
                            }
                            HorizontalDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("عبر Wi-Fi فقط", style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "إيقاف المزامنة التلقائية على بيانات الهاتف",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = uiState.wifiOnlySync,
                                    onCheckedChange = { cloudManager.setWifiOnlySync(it) },
                                    modifier = Modifier.testTag("cloud_wifi_only_switch")
                                )
                            }
                            HorizontalDivider()
                            OutlinedButton(
                                onClick = {
                                    scope.launch { cloudManager.recomputeAllBalancesAndStock() }
                                },
                                enabled = !uiState.isSyncing,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("cloud_recompute_btn")
                            ) {
                                Icon(Icons.Default.Calculate, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("إعادة الحساب (المخزون والأرصدة)")
                            }
                        }
                    }
                }

                // Compact Unresolved Conflicts Section
                if (unresolvedConflicts.isNotEmpty()) {
                    item {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_conflicts_card")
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
                                        imageVector = Icons.Default.WarningAmber,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = "تنبيهات وتعارضات المزامنة (${unresolvedConflicts.size})",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                                unresolvedConflicts.take(10).forEach { conflict ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = conflict.titleAr.ifBlank { conflict.entityType },
                                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                                                )
                                                if (conflict.detailsAr.isNotBlank()) {
                                                    Text(
                                                        text = conflict.detailsAr,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            FilledTonalButton(
                                                onClick = {
                                                    scope.launch { cloudManager.resolveConflict(conflict.id) }
                                                },
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("cloud_resolve_conflict_${conflict.id}")
                                            ) {
                                                Text("تم")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Account & Management Actions Card
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { showChangePasswordDialog = true },
                                enabled = !uiState.isSyncing,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("cloud_change_password_btn")
                            ) {
                                Icon(Icons.Default.Key, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("تغيير كلمة مرور المزامنة")
                            }

                            OutlinedButton(
                                onClick = {
                                    scope.launch { cloudManager.unlinkThisDevice() }
                                },
                                enabled = !uiState.isSyncing,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("cloud_unlink_btn")
                            ) {
                                Icon(Icons.Default.LinkOff, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("فك الربط من هذا الجهاز")
                            }

                            Button(
                                onClick = { showDeleteCloudDialog = true },
                                enabled = !uiState.isSyncing,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("cloud_delete_drive_data_btn")
                            ) {
                                Icon(Icons.Default.DeleteForever, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("حذف بيانات المزامنة من Google Drive", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // Security & 2FA notice (always visible at bottom)
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_security_notice")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = TWO_FACTOR_NOTICE_AR,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                        }
                        Text(
                            text = SYNC_PASSWORD_WARNING_AR,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showChangePasswordDialog) {
        ChangeSyncPasswordDialog(
            onDismiss = { showChangePasswordDialog = false },
            onConfirm = { newPwd ->
                showChangePasswordDialog = false
                scope.launch { cloudManager.changeSyncPassword(newPwd) }
            }
        )
    }

    if (showDeleteCloudDialog) {
        DeleteCloudDataDialog(
            onDismiss = { showDeleteCloudDialog = false },
            onConfirmDelete = {
                showDeleteCloudDialog = false
                scope.launch { cloudManager.deleteCloudSyncDataAndUnlink() }
            }
        )
    }
}

@Composable
private fun LinkedStatusCard(
    accountEmail: String,
    storeName: String,
    lastSyncLabel: String,
    pendingCount: Int,
    isSyncing: Boolean,
    syncProgress: SyncProgress?,
    canSyncNow: Boolean,
    onSyncNow: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cloud_linked_status_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CloudDone,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = storeName.ifBlank { "متجري" },
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = accountEmail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("cloud_linked_email_text")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "آخر مزامنة",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = lastSyncLabel,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.testTag("cloud_last_sync_text")
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "عمليات معلّقة",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = pendingCount.toString(),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.testTag("cloud_pending_count_text")
                    )
                }
            }

            if (isSyncing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                syncProgress?.phaseLabelAr?.takeIf { it.isNotBlank() }?.let { phase ->
                    Text(
                        text = phase,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Button(
                onClick = onSyncNow,
                enabled = canSyncNow && !isSyncing,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("cloud_sync_now_btn")
            ) {
                Icon(Icons.Default.Sync, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (isSyncing) "جاري المزامنة..." else "مزامنة الآن", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun CreateNewStoreCard(
    accountEmail: String,
    storeName: String,
    onStoreNameChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    confirmPassword: String,
    onConfirmPasswordChange: (String) -> Unit,
    showPassword: Boolean,
    onToggleShowPassword: () -> Unit,
    isBusy: Boolean,
    syncProgress: SyncProgress?,
    onCreate: () -> Unit,
    onSignOut: () -> Unit
) {
    val passwordsMatch = password == confirmPassword && password.length >= SyncCrypto.MIN_SYNC_PASSWORD_LENGTH
    Card(
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cloud_create_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "إنشاء مزامنة المتجر",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
            if (accountEmail.isNotBlank()) {
                Text(
                    text = "الحساب المرتبط: $accountEmail",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedTextField(
                value = storeName,
                onValueChange = onStoreNameChange,
                label = { Text("اسم المتجر") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloud_create_store_name_input")
            )
            OutlinedTextField(
                value = password,
                onValueChange = onPasswordChange,
                label = { Text("كلمة مرور المزامنة (${SyncCrypto.MIN_SYNC_PASSWORD_LENGTH} أحرف فأكثر)") },
                singleLine = true,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = onToggleShowPassword) {
                        Icon(
                            imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "إظهار أو إخفاء كلمة المرور"
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloud_create_password_input")
            )
            OutlinedTextField(
                value = confirmPassword,
                onValueChange = onConfirmPasswordChange,
                label = { Text("تأكيد كلمة مرور المزامنة") },
                singleLine = true,
                isError = confirmPassword.isNotEmpty() && password != confirmPassword,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloud_create_password_confirm_input")
            )
            if (isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                syncProgress?.phaseLabelAr?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall)
                }
            }
            Button(
                onClick = onCreate,
                enabled = passwordsMatch && !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("cloud_create_submit_btn")
            ) {
                Icon(Icons.Default.CloudUpload, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("إنشاء وتفعيل المزامنة", fontWeight = FontWeight.Bold)
            }
            TextButton(
                onClick = onSignOut,
                enabled = !isBusy,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text("تغيير الحساب")
            }
        }
    }
}

@Composable
private fun JoinExistingStoreCard(
    accountEmail: String,
    storeName: String,
    password: String,
    onPasswordChange: (String) -> Unit,
    showPassword: Boolean,
    onToggleShowPassword: () -> Unit,
    isBusy: Boolean,
    syncProgress: SyncProgress?,
    onJoin: () -> Unit,
    onSignOut: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cloud_join_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "تم العثور على بيانات المتجر على Google Drive",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
            Text(
                text = "المتجر: ${storeName.ifBlank { "متجري" }} • $accountEmail",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = password,
                onValueChange = onPasswordChange,
                label = { Text("كلمة مرور المزامنة") },
                singleLine = true,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = onToggleShowPassword) {
                        Icon(
                            imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "إظهار أو إخفاء كلمة المرور"
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloud_join_password_input")
            )
            if (isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                syncProgress?.phaseLabelAr?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall)
                }
            }
            Button(
                onClick = onJoin,
                enabled = password.length >= SyncCrypto.MIN_SYNC_PASSWORD_LENGTH && !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("cloud_join_submit_btn")
            ) {
                Icon(Icons.Default.CloudDownload, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("ربط ومزامنة", fontWeight = FontWeight.Bold)
            }
            TextButton(
                onClick = onSignOut,
                enabled = !isBusy,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text("تغيير الحساب")
            }
        }
    }
}

@Composable
private fun InitialSyncChoiceCard(
    conflict: InitialSyncConflict,
    isBusy: Boolean,
    onUseCloud: () -> Unit,
    onUploadLocal: () -> Unit,
    onCancel: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cloud_initial_choice_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "توجد بيانات على هذا الجهاز وعلى السحابة",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
            Text(
                text = "بيانات هذا الجهاز: ${conflict.localSummary.productsCount} منتج، ${conflict.localSummary.salesCount} فاتورة، ${conflict.localSummary.customersCount} عميل.\n" +
                    "بيانات السحابة (${conflict.storeName}): ${conflict.cloudSummary.productsCount} منتج، ${conflict.cloudSummary.salesCount} فاتورة، ${conflict.cloudSummary.customersCount} عميل.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "سيتم حفظ نسخة احتياطية محلية تلقائياً على هذا الجهاز قبل أي استبدال.",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary
            )
            if (isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Button(
                onClick = onUseCloud,
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("cloud_choice_use_cloud_btn")
            ) {
                Text("استخدم بيانات السحابة (تُستبدل بيانات هذا الجهاز)", fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = onUploadLocal,
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("cloud_choice_upload_local_btn")
            ) {
                Text("ارفع بيانات هذا الجهاز (تُستبدل بيانات السحابة)")
            }
            TextButton(
                onClick = onCancel,
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("cloud_choice_cancel_btn")
            ) {
                Text("إلغاء")
            }
        }
    }
}

@Composable
private fun LegacyStoreResetCard(
    storeName: String,
    onStoreNameChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    confirmPassword: String,
    onConfirmPasswordChange: (String) -> Unit,
    showPassword: Boolean,
    onToggleShowPassword: () -> Unit,
    isBusy: Boolean,
    onResetAndStartFresh: () -> Unit,
    onSignOut: () -> Unit
) {
    val passwordsMatch = password == confirmPassword && password.length >= SyncCrypto.MIN_SYNC_PASSWORD_LENGTH
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cloud_legacy_store_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "توجد بيانات مزامنة قديمة على Google Drive",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
            Text(
                text = "سيتم إنشاء نسخة احتياطية محلية تلقائياً أولاً ثم حذف بيانات المزامنة القديمة ورفع بيانات هذا الجهاز بنظام المزامنة الجديد.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = storeName,
                onValueChange = onStoreNameChange,
                label = { Text("اسم المتجر") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = password,
                onValueChange = onPasswordChange,
                label = { Text("كلمة مرور المزامنة الجديدة") },
                singleLine = true,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = onToggleShowPassword) {
                        Icon(
                            imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "إظهار أو إخفاء كلمة المرور"
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloud_legacy_password_input")
            )
            OutlinedTextField(
                value = confirmPassword,
                onValueChange = onConfirmPasswordChange,
                label = { Text("تأكيد كلمة مرور المزامنة") },
                singleLine = true,
                isError = confirmPassword.isNotEmpty() && password != confirmPassword,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloud_legacy_password_confirm_input")
            )
            Button(
                onClick = onResetAndStartFresh,
                enabled = passwordsMatch && !isBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("cloud_reset_legacy_btn")
            ) {
                Text("حذف بيانات المزامنة القديمة والبدء من جديد", fontWeight = FontWeight.Bold)
            }
            TextButton(
                onClick = onSignOut,
                enabled = !isBusy,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text("إلغاء")
            }
        }
    }
}

@Composable
private fun CloudDataDeletedCard(
    storeName: String,
    onStoreNameChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    confirmPassword: String,
    onConfirmPasswordChange: (String) -> Unit,
    showPassword: Boolean,
    onToggleShowPassword: () -> Unit,
    isBusy: Boolean,
    onReupload: () -> Unit,
    onUnlink: () -> Unit
) {
    val passwordsMatch = password == confirmPassword && password.length >= SyncCrypto.MIN_SYNC_PASSWORD_LENGTH
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cloud_data_deleted_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "تم حذف بيانات المزامنة من Google Drive",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.error
            )
            Text(
                text = "توقفت المزامنة التلقائية بأمان وبياناتك المحلية محفوظة على هذا الجهاز. يمكنك إعادة رفع بيانات هذا الجهاز أو فك الربط.",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedTextField(
                value = storeName,
                onValueChange = onStoreNameChange,
                label = { Text("اسم المتجر") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = password,
                onValueChange = onPasswordChange,
                label = { Text("كلمة مرور المزامنة (${SyncCrypto.MIN_SYNC_PASSWORD_LENGTH} أحرف فأكثر)") },
                singleLine = true,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = onToggleShowPassword) {
                        Icon(
                            imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "إظهار أو إخفاء كلمة المرور"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = confirmPassword,
                onValueChange = onConfirmPasswordChange,
                label = { Text("تأكيد كلمة مرور المزامنة") },
                singleLine = true,
                isError = confirmPassword.isNotEmpty() && password != confirmPassword,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = onReupload,
                enabled = passwordsMatch && !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("cloud_reupload_btn")
            ) {
                Icon(Icons.Default.CloudUpload, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("إعادة الرفع", fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = onUnlink,
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("cloud_unlink_after_delete_btn")
            ) {
                Text("فك الربط")
            }
        }
    }
}

@Composable
private fun ChangeSyncPasswordDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var newPwd by remember { mutableStateOf("") }
    var confirmPwd by remember { mutableStateOf("") }
    val valid = newPwd.length >= SyncCrypto.MIN_SYNC_PASSWORD_LENGTH && newPwd == confirmPwd
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            tonalElevation = 6.dp,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = 460.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "تغيير كلمة مرور المزامنة",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "ستُعاد تشفير البيانات السحابية بالكلمة الجديدة. احفظها جيداً لأنها غير قابلة للاستعادة عند نسيانها.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = newPwd,
                    onValueChange = { newPwd = it },
                    label = { Text("كلمة المرور الجديدة") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPwd,
                    onValueChange = { confirmPwd = it },
                    label = { Text("تأكيد كلمة المرور") },
                    singleLine = true,
                    isError = confirmPwd.isNotEmpty() && newPwd != confirmPwd,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) { Text("إلغاء") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm(newPwd) },
                        enabled = valid
                    ) {
                        Text("تغيير")
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteCloudDataDialog(
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit
) {
    var confirmWord by remember { mutableStateOf("") }
    val isMatch = confirmWord.trim() == "حذف"
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            tonalElevation = 6.dp,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = 460.dp)
                .testTag("cloud_delete_confirm_dialog")
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteForever,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = "حذف بيانات المزامنة من Google Drive",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                Text(
                    text = "سيتم حذف ملفات المزامنة من Google Drive فقط وتوقف باقي أجهزتك المرتبطة عن المزامنة. ستبقى بياناتك المحلية محفوظة على هذا الجهاز.\n\nللتأكيد اكتب كلمة «حذف»:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = confirmWord,
                    onValueChange = { confirmWord = it },
                    label = { Text("اكتب: حذف") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_delete_confirm_input")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) { Text("إلغاء") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onConfirmDelete,
                        enabled = isMatch,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier.testTag("cloud_delete_confirm_btn")
                    ) {
                        Text("حذف نهائياً", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
