package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.MatgariApp
import com.example.cloud.*
import com.example.ui.MainViewModel
import com.example.ui.components.dialogMaxWidth
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val SyncCardDark = Color(0xFF161B26)
private val SyncCardBorder = Color(0xFF2B3548)
private val SyncCardInner = Color(0xFF1F2736)
private val SyncTextPrimary = Color(0xFFF3F6FC)
private val SyncTextSecondary = Color(0xFFA7B4CC)
private val SyncAccent = Color(0xFF60A5FA)
private val SyncSuccess = Color(0xFF34D399)
private val SyncWarningBg = Color(0xFF2B2112)
private val SyncWarningBorder = Color(0xFFD97706)
private val SyncWarningText = Color(0xFFFDE68A)
private val SyncErrorBg = Color(0xFF31161A)
private val SyncErrorText = Color(0xFFFCA5A5)

/** ثابت متروك للتوافق — معطّل بعد اكتمال الاختبارات. */
const val SHOW_EXPERIMENTAL_SYNC_BANNER = false

private const val PERIODIC_SYNC_NOTICE_AR =
    "المزامنة تتم تلقائياً عند توفر الإنترنت"

@Composable
fun CloudSyncSettingsPage(
    viewModel: MainViewModel,
    currentStoreName: String,
    onBack: () -> Unit,
    onNavigateToSecurity: () -> Unit = {},
    onNavigateToUsers: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cloudManager = viewModel.cloudSyncManager
    val uiState by cloudManager.state.collectAsStateWithLifecycle()
    val unresolvedConflicts by cloudManager.unresolvedConflictsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    val allUsers by viewModel.users.collectAsStateWithLifecycle()
    val activeUsers = remember(allUsers) { allUsers.filter { it.isActive } }
    val eligibility = remember(appLockEnabled, activeUsers, currentUser) {
        canEnableCloudSync(appLockEnabled, activeUsers, currentUser)
    }

    var syncPasswordInput by remember { mutableStateOf("") }
    var syncPasswordConfirmInput by remember { mutableStateOf("") }
    var joinSyncPasswordInput by remember { mutableStateOf("") }
    var showAdvancedSection by remember { mutableStateOf(false) }
    var showDiagnosticsDialog by remember { mutableStateOf(false) }
    var showSyncLogDialog by remember { mutableStateOf(false) }
    var showEditDeviceNameDialog by remember { mutableStateOf(false) }
    var deviceToToggleActive by remember { mutableStateOf<CloudDevice?>(null) }

    // 1. شاشة اختيار حساب Gmail + منح صلاحية Drive في خطوة واحدة
    val gmailSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { activityResult ->
        val provider = cloudManager.identityProvider as? GoogleIdentityProvider
        scope.launch {
            if (provider != null && activityResult.data != null) {
                val parsed = provider.handleGmailSignInIntentResult(activityResult.data)
                val res = cloudManager.handleGmailSignInIntentCompleted(
                    result = parsed,
                    storeName = currentStoreName,
                    actor = currentUser
                )
                if (res.isSuccess) {
                    (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                }
            } else if (activityResult.resultCode != Activity.RESULT_OK) {
                cloudManager.handleGmailSignInIntentCompleted(
                    result = Result.failure(IllegalStateException("CANCELLED")),
                    storeName = currentStoreName,
                    actor = currentUser
                )
            }
        }
    }

    // 2. شاشة تفويض Drive الإضافية (عند استخدام Credential Manager)
    val driveAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        val provider = cloudManager.driveAuthProvider as? GoogleDriveAuthProvider
        scope.launch {
            if (activityResult.resultCode == Activity.RESULT_OK && provider != null) {
                val parsed = provider.handleAuthorizationActivityResult(activityResult.data)
                cloudManager.onDriveAuthorizationCompleted(parsed, currentStoreName)
                if (cloudManager.isCloudLinkActive()) {
                    (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                }
            } else {
                cloudManager.onDriveAuthorizationCompleted(
                    DriveAuthResult.ReauthRequired("لم تكتمل الموافقة على صلاحية Google Drive."),
                    currentStoreName
                )
            }
        }
    }

    // إذن الإشعارات الاختياري على Android 13+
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
                    cloudManager.handleGmailSignInIntentCompleted(
                        result = Result.failure(err),
                        storeName = currentStoreName,
                        actor = currentUser
                    )
                }
            }
        } else {
            scope.launch {
                val res = cloudManager.signInWithGoogle(context)
                if (res.isSuccess) {
                    cloudManager.refreshCloudStatus()
                }
            }
        }
    }

    LaunchedEffect(uiState.pendingDriveAuthIntent) {
        val pending = uiState.pendingDriveAuthIntent
        if (pending != null) {
            runCatching {
                driveAuthLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
            }
        }
    }

    LaunchedEffect(Unit) {
        if (cloudManager.isCloudLinkActive()) {
            cloudManager.refreshCloudStatus()
            cloudManager.refreshLocalSyncStats()
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("cloud_sync_settings_page")
    ) {
        // شريط العنوان والرجوع
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_back_row")
                        .clickable { onBack() }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع للإعدادات")
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "المزامنة عبر Gmail",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.weight(1f)
                    )
                    if (uiState.isLinkedActive) {
                        IconButton(
                            onClick = { scope.launch { cloudManager.refreshCloudStatus() } },
                            enabled = !uiState.isLoading && !uiState.isSyncing,
                            modifier = Modifier.testTag("cloud_refresh_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "تحديث")
                        }
                    }
                }
                Text(
                    text = PERIODIC_SYNC_NOTICE_AR,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(start = 48.dp, bottom = 2.dp)
                        .testTag("cloud_periodic_sync_notice")
                )
            }
        }

        // مؤشر التقدم أثناء الربط أو المزامنة
        if (uiState.isLoading || uiState.isSyncing) {
            item {
                val progress = uiState.syncProgress
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (progress != null && progress.totalSteps > 0) {
                        val fraction = (progress.completedSteps.toFloat() / progress.totalSteps.toFloat()).coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_loading_indicator")
                        )
                        Text(
                            text = progress.phaseLabelAr.ifBlank { "جاري المزامنة..." },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("cloud_sync_progress_label")
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_loading_indicator")
                        )
                    }
                }
            }
        }

        // رسالة حالة تحميل واضحة أثناء انضمام الجهاز الثانوي وسحب المستخدمين والبيانات
        if (uiState.isJoiningStore) {
            item {
                SimpleDarkCard(modifier = Modifier.testTag("cloud_joining_banner")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "جاري تحميل بيانات المتجر والمستخدمين",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = SyncTextPrimary
                            )
                            uiState.syncProgress?.phaseLabelAr?.takeIf { it.isNotBlank() }?.let { phase ->
                                Text(
                                    text = phase,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SyncTextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }

        // رسالة خطأ مختصرة مع زر إعادة المحاولة عند فشل السحب الأولي للانضمام
        uiState.errorMessageAr?.let { err ->
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SyncErrorBg,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_error_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = "خطأ في المزامنة",
                                tint = SyncErrorText
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = SyncTextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (uiState.lastJoinFailed && !uiState.isLinkedActive) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        val res = cloudManager.completeSecondaryJoinIfApproved()
                                        if (res.isSuccess) {
                                            (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                                        }
                                    }
                                },
                                enabled = !uiState.isLoading && !uiState.isSyncing,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("cloud_retry_join_button")
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("إعادة المحاولة", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // رسالة نجاح مختصرة
        uiState.infoMessageAr?.let { info ->
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF102A24),
                    border = BorderStroke(1.dp, SyncSuccess.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_info_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircleOutline,
                            contentDescription = "نجاح",
                            tint = SyncSuccess
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = info,
                            style = MaterialTheme.typography.bodySmall,
                            color = SyncTextPrimary
                        )
                    }
                }
            }
        }

        // تنبيه تعطيل هذا الجهاز (إن تم إيقافه من جهاز آخر)
        if (uiState.isDeviceDisabled) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SyncErrorBg,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_device_disabled_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Block, contentDescription = "جهاز معطّل", tint = SyncErrorText)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "تم إيقاف المزامنة على هذا الجهاز.",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = SyncTextPrimary
                        )
                    }
                }
            }
        }

        // تنبيه تعليق المزامنة بعد استعادة نسخة احتياطية محلية (يظهر فقط عند الحاجة)
        if (uiState.requiresExplicitSyncConfirmation) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SyncWarningBg,
                    border = BorderStroke(1.5.dp, SyncWarningBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_post_restore_confirm_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = uiState.requiresExplicitSyncReasonAr
                                ?: "تمت استعادة نسخة احتياطية محلية. اضغط للمتابعة ومزامنة البيانات المستعادة.",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = SyncWarningText
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    if (uiState.isPrimaryDevice) {
                                        cloudManager.confirmReuploadAfterRestoreOrWipe(currentUser)
                                    } else {
                                        cloudManager.confirmSyncAfterRestoreOrWipe()
                                    }
                                }
                            },
                            enabled = !uiState.isSyncing && !uiState.isLoading,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("cloud_confirm_sync_after_restore_button")
                        ) {
                            Text("استئناف المزامنة الآن", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // تنبيهات الأمان الثابتة (الحساب المشترك + 2FA + كلمة مرور المزامنة + دخول الأجهزة الجديدة)
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SyncWarningBg,
                border = BorderStroke(1.dp, SyncWarningBorder.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloud_security_warnings_card")
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = "تنبيهات الأمان",
                            tint = SyncWarningText,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "إرشادات أمان المزامنة السحابية",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = SyncWarningText
                        )
                    }
                    Text(
                        text = "• يُنصح بتخصيص حساب Gmail مشترك للمتجر فقط وتفعيل التحقق بخطوتين (2FA) عليه.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SyncTextPrimary
                    )
                    Text(
                        text = "• جميع البيانات تُشفّر طرفياً (AES-256-GCM) بكلمة مرور المزامنة ولا يمكن استردادها إذا نُسيت.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SyncTextPrimary
                    )
                    Text(
                        text = "• الأجهزة الجديدة تدخل بمستخدمي المتجر وأرقامهم السرية.",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = SyncWarningText,
                        modifier = Modifier.testTag("cloud_new_devices_login_notice")
                    )
                }
            }
        }

        // قائمة متطلبات التفعيل (قفل التطبيق + أرقام PIN لكل مستخدم نشط)
        if (!uiState.isLinkedActive && !eligibility.isEligible) {
            item {
                SimpleDarkCard(modifier = Modifier.testTag("cloud_eligibility_card")) {
                    Text(
                        text = "متطلبات تفعيل المزامنة الآمنة",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = SyncWarningText
                    )
                    eligibility.requirements.filter { !it.satisfied }.forEach { req ->
                        Text(
                            text = "• ${req.titleAr}: ${req.descriptionAr}",
                            style = MaterialTheme.typography.bodySmall,
                            color = SyncTextPrimary
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (!appLockEnabled) {
                            OutlinedButton(
                                onClick = onNavigateToSecurity,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("cloud_open_security_button")
                            ) {
                                Text("إعدادات الأمان")
                            }
                        }
                        OutlinedButton(
                            onClick = onNavigateToUsers,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("cloud_open_users_button")
                        ) {
                            Text("إدارة المستخدمين")
                        }
                    }
                }
            }
        }

        // الحالة 1: غير مربوط بعد -> تسجيل دخول Google ثم إعداد الأساسي أو طلب الانضمام كجهاز ثانوي
        if (!uiState.isLinkedActive) {
            item {
                SimpleDarkCard(modifier = Modifier.testTag("cloud_account_card")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.CloudSync,
                            contentDescription = "المزامنة عبر Gmail",
                            tint = SyncAccent,
                            modifier = Modifier.size(34.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "ربط الأجهزة بحساب Gmail المشترك",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = SyncTextPrimary
                            )
                            Text(
                                text = uiState.currentIdentity?.email
                                    ?: "سجّل بحساب Gmail الخاص بالمتجر على Google Drive بتشفير طرف-لطرف.",
                                style = MaterialTheme.typography.bodySmall,
                                color = SyncTextSecondary
                            )
                        }
                    }

                    if (!uiState.isSignedIn) {
                        Button(
                            onClick = startGoogleSignIn,
                            enabled = !uiState.isLoading && !uiState.isSyncing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("cloud_sign_in_button")
                        ) {
                            Icon(Icons.Default.AccountCircle, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "تسجيل الدخول بحساب Google",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    } else if (uiState.needsDriveAuthorization) {
                        Button(
                            onClick = startGoogleSignIn,
                            enabled = !uiState.isLoading && !uiState.isSyncing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp)
                                .testTag("cloud_reauth_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("إكمال صلاحية Google Drive", fontWeight = FontWeight.Bold)
                        }
                    } else if (uiState.isPendingApproval) {
                        Text(
                            text = "تم إرسال طلب انضمام هذا الجهاز بانتظار موافقة مدير الجهاز الأساسي.",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = SyncWarningText,
                            modifier = Modifier.testTag("cloud_pending_approval_text")
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    val res = cloudManager.completeSecondaryJoinIfApproved()
                                    if (res.isSuccess) {
                                        (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                                    }
                                }
                            },
                            enabled = !uiState.isLoading && !uiState.isSyncing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp)
                                .testTag("cloud_complete_join_button")
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("التحقق من الموافقة واستكمال الانضمام", fontWeight = FontWeight.Bold)
                        }
                    } else if (uiState.storeMeta == null) {
                        // لا يوجد متجر بعد على هذا الحساب -> إنشاء المتجر كجهاز أساسي
                        Text(
                            text = "إعداد هذا الجهاز كجهاز أساسي للمتجر",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = SyncTextPrimary
                        )
                        OutlinedTextField(
                            value = syncPasswordInput,
                            onValueChange = { syncPasswordInput = it },
                            label = { Text("كلمة مرور المزامنة (8 أحرف على الأقل)") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_primary_sync_password_input")
                        )
                        OutlinedTextField(
                            value = syncPasswordConfirmInput,
                            onValueChange = { syncPasswordConfirmInput = it },
                            label = { Text("تأكيد كلمة مرور المزامنة") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_primary_sync_password_confirm_input")
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    val res = cloudManager.createStoreAsPrimary(
                                        storeName = currentStoreName,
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
                            enabled = eligibility.isEligible &&
                                SyncCrypto.validateSyncPassword(syncPasswordInput).isSuccess &&
                                syncPasswordInput.trim() == syncPasswordConfirmInput.trim() &&
                                !uiState.isLoading && !uiState.isSyncing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp)
                                .testTag("cloud_create_store_button")
                        ) {
                            Icon(Icons.Default.CloudUpload, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("إنشاء المتجر السحابي (جهاز أساسي)", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        // المتجر موجود بالفعل على حساب Gmail -> طلب الانضمام كجهاز ثانوي
                        Text(
                            text = "تم العثور على المتجر «${uiState.storeMeta?.name ?: currentStoreName}» — انضمام كجهاز ثانوي",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = SyncTextPrimary
                        )
                        OutlinedTextField(
                            value = joinSyncPasswordInput,
                            onValueChange = { joinSyncPasswordInput = it },
                            label = { Text("أدخل كلمة مرور المزامنة") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_join_sync_password_input")
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    val res = cloudManager.requestJoinAsSecondary(joinSyncPasswordInput)
                                    if (res.isSuccess) {
                                        joinSyncPasswordInput = ""
                                        if (cloudManager.isCloudLinkActive()) {
                                            (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                                        }
                                    }
                                }
                            },
                            enabled = SyncCrypto.validateSyncPassword(joinSyncPasswordInput).isSuccess &&
                                !uiState.isLoading && !uiState.isSyncing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp)
                                .testTag("cloud_request_join_button")
                        ) {
                            Icon(Icons.Default.PhonelinkSetup, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("إرسال طلب انضمام لهذا الجهاز", fontWeight = FontWeight.Bold)
                        }
                    }

                    if (uiState.isSignedIn) {
                        TextButton(
                            onClick = { scope.launch { cloudManager.signOutAndUnlink() } },
                            enabled = !uiState.isLoading && !uiState.isSyncing,
                            modifier = Modifier.testTag("cloud_sign_out_unlinked_button")
                        ) {
                            Text("تغيير حساب Google / تسجيل الخروج", color = SyncTextSecondary)
                        }
                    }
                }
            }
        }

        // الحالة 2: مربوط ونشط -> بطاقة الحالة + زر «مزامنة الآن» + قائمة الأجهزة
        if (uiState.isLinkedActive) {
            item {
                SimpleDarkCard(modifier = Modifier.testTag("cloud_status_card")) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudDone,
                            contentDescription = "متصل بحساب Gmail",
                            tint = SyncSuccess,
                            modifier = Modifier.size(30.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = uiState.currentIdentity?.email
                                    ?: cloudManager.prefs.linkedAccountEmail
                                    ?: "حساب Gmail مرتبط",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = SyncTextPrimary
                            )
                            Text(
                                text = "آخر مزامنة: ${uiState.lastSyncLabelAr}",
                                style = MaterialTheme.typography.labelSmall,
                                color = SyncTextSecondary
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = SyncSuccess.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, SyncSuccess.copy(alpha = 0.55f))
                        ) {
                            Text(
                                text = "متصل",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = SyncSuccess,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }

                    if (uiState.pendingChangesCount > 0) {
                        Text(
                            text = "تغييرات بانتظار الرفع: ${uiState.pendingChangesCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = SyncAccent,
                            modifier = Modifier.testTag("cloud_pending_count")
                        )
                    }

                    Button(
                        onClick = { scope.launch { cloudManager.syncNow(manual = true) } },
                        enabled = uiState.canSyncNow && !uiState.isSyncing && !uiState.isLoading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .testTag("cloud_sync_now_button")
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("مزامنة الآن", fontWeight = FontWeight.Bold)
                    }

                    HorizontalDivider(color = SyncCardBorder)

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "مزامنة تلقائية",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = SyncTextPrimary
                            )
                            Text(
                                text = "تزامن التغييرات الجديدة تلقائياً بالخلفية",
                                style = MaterialTheme.typography.labelSmall,
                                color = SyncTextSecondary
                            )
                        }
                        Switch(
                            checked = uiState.autoSyncEnabled,
                            onCheckedChange = { enabled ->
                                cloudManager.setAutoSyncEnabled(enabled)
                                if (enabled) {
                                    (context.applicationContext as? MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
                                }
                            },
                            modifier = Modifier.testTag("cloud_auto_sync_switch")
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "على الواي فاي فقط",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = SyncTextPrimary
                            )
                            Text(
                                text = "أوقفها للمزامنة على باقة الموبايل أيضاً",
                                style = MaterialTheme.typography.labelSmall,
                                color = SyncTextSecondary
                            )
                        }
                        Switch(
                            checked = uiState.wifiOnlySync,
                            onCheckedChange = { cloudManager.setWifiOnlySync(it) },
                            modifier = Modifier.testTag("cloud_wifi_only_switch")
                        )
                    }
                }
            }

            // الأجهزة المرتبطة بنفس حساب Gmail
            item {
                SimpleDarkCard(modifier = Modifier.testTag("cloud_device_card")) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Default.Devices,
                            contentDescription = "الأجهزة المرتبطة",
                            tint = SyncAccent,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "الأجهزة المرتبطة (${uiState.devices.size.coerceAtLeast(1)})",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = SyncTextPrimary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("cloud_devices_list")
                        )
                        IconButton(
                            onClick = { showEditDeviceNameDialog = true },
                            modifier = Modifier.testTag("cloud_edit_device_name_button")
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = "تعديل اسم هذا الجهاز", tint = SyncTextSecondary)
                        }
                    }

                    uiState.devices.forEach { dev ->
                        val isMe = dev.deviceId == uiState.currentDeviceId
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = SyncCardInner,
                            border = BorderStroke(
                                1.dp,
                                if (!dev.active) SyncErrorText.copy(alpha = 0.45f)
                                else if (isMe) SyncAccent.copy(alpha = 0.55f)
                                else SyncCardBorder
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_device_item_${dev.deviceId}")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Smartphone,
                                    contentDescription = null,
                                    tint = if (dev.active) SyncAccent else SyncErrorText
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (isMe) "${dev.name} (هذا الجهاز)" else dev.name,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                        color = SyncTextPrimary
                                    )
                                    Text(
                                        text = if (dev.active) "نشط ومرتبط" else "معطّل",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (dev.active) SyncSuccess else SyncErrorText
                                    )
                                }
                                if (uiState.isPrimaryDevice && !isMe) {
                                    TextButton(
                                        onClick = { deviceToToggleActive = dev },
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = if (dev.active) SyncErrorText else SyncSuccess
                                        ),
                                        modifier = Modifier.testTag("cloud_toggle_active_${dev.deviceId}")
                                    ) {
                                        Text(
                                            text = if (dev.active) "إيقاف" else "تفعيل",
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = { scope.launch { cloudManager.signOutAndUnlink() } },
                        enabled = !uiState.isLoading && !uiState.isSyncing,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = SyncErrorText),
                        border = BorderStroke(1.dp, SyncErrorText.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("cloud_sign_out_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("فصل حساب Gmail عن هذا الجهاز", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // طلبات انضمام الأجهزة الجديدة (على الجهاز الأساسي فقط)
            if (uiState.isPrimaryDevice && uiState.pendingJoinRequests.isNotEmpty()) {
                item {
                    SimpleDarkCard(modifier = Modifier.testTag("cloud_pending_requests_card")) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.PersonAddAlt1, contentDescription = "طلبات انضمام", tint = SyncWarningText)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "طلبات انضمام أجهزة جديدة (${uiState.pendingJoinRequests.size})",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = SyncWarningText
                            )
                        }
                        uiState.pendingJoinRequests.forEach { req ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = SyncCardInner,
                                border = BorderStroke(1.dp, SyncWarningBorder.copy(alpha = 0.5f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(12.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = req.deviceName,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                            color = SyncTextPrimary
                                        )
                                        Text(
                                            text = "الإصدار: ${req.appVersion}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SyncTextSecondary
                                        )
                                    }
                                    TextButton(
                                        onClick = { scope.launch { cloudManager.rejectJoinRequest(req.deviceId) } },
                                        modifier = Modifier.testTag("cloud_reject_request_${req.deviceId}")
                                    ) {
                                        Text("رفض", color = SyncErrorText)
                                    }
                                    Button(
                                        onClick = { scope.launch { cloudManager.approveJoinRequest(req) } },
                                        modifier = Modifier.testTag("cloud_approve_request_${req.deviceId}")
                                    ) {
                                        Text("موافقة")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // تنبيهات تعارض المزامنة (تظهر فقط إذا وُجد تعارض فعلي)
        if (unresolvedConflicts.isNotEmpty()) {
            item {
                SimpleDarkCard(modifier = Modifier.testTag("cloud_conflicts_card")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.WarningAmber, contentDescription = "تنبيهات مزامنة", tint = SyncWarningText)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "تنبيهات تحتاج مراجعة (${unresolvedConflicts.size})",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = SyncWarningText
                        )
                    }
                    unresolvedConflicts.forEach { conflict ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = SyncWarningBg,
                            border = BorderStroke(1.dp, SyncWarningBorder.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(10.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = conflict.titleAr,
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                        color = SyncWarningText
                                    )
                                    Text(
                                        text = conflict.detailsAr,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SyncTextPrimary
                                    )
                                }
                                TextButton(onClick = { scope.launch { cloudManager.resolveConflict(conflict.id) } }) {
                                    Text("تمت المراجعة", color = SyncSuccess)
                                }
                            }
                        }
                    }
                }
            }
        }

        // قسم خيارات متقدمة مطوي افتراضياً (لا يزحم الشاشة)
        item {
            SimpleDarkCard(modifier = Modifier.testTag("cloud_advanced_card")) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAdvancedSection = !showAdvancedSection }
                        .testTag("cloud_advanced_toggle")
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = SyncTextSecondary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "خيارات متقدمة وتشخيص",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = SyncTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = if (showAdvancedSection) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = SyncTextSecondary
                    )
                }

                if (showAdvancedSection) {
                    HorizontalDivider(color = SyncCardBorder)
                    if (uiState.isLinkedActive) {
                        OutlinedButton(
                            onClick = { scope.launch { cloudManager.recomputeAllBalancesAndStock() } },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("cloud_recompute_button")
                        ) {
                            Icon(Icons.Default.Calculate, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("فحص وإعادة حساب الأرصدة والمخزون")
                        }
                        OutlinedButton(
                            onClick = { showSyncLogDialog = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("cloud_sync_log_button")
                        ) {
                            Icon(Icons.Default.History, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("سجل عمليات المزامنة")
                        }
                    }
                    OutlinedButton(
                        onClick = { showDiagnosticsDialog = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("cloud_diagnostics_button")
                    ) {
                        Icon(Icons.Default.Info, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("معلومات الربط (Package & SHA-1)")
                    }
                }
            }
        }
    }

    // حوار تعديل اسم الجهاز
    if (showEditDeviceNameDialog) {
        var nameInput by remember { mutableStateOf(uiState.currentDeviceName) }
        AlertDialog(
            onDismissRequest = { showEditDeviceNameDialog = false },
            modifier = Modifier.dialogMaxWidth(),
            title = { Text("تسمية هذا الجهاز", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("اسم الجهاز (مثلاً: كاشير 1 أو موبايل المالك)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        cloudManager.updateDeviceName(nameInput)
                        showEditDeviceNameDialog = false
                    },
                    enabled = nameInput.isNotBlank()
                ) { Text("حفظ") }
            },
            dismissButton = {
                TextButton(onClick = { showEditDeviceNameDialog = false }) { Text("إلغاء") }
            }
        )
    }

    // حوار إيقاف/تفعيل جهاز
    deviceToToggleActive?.let { dev ->
        AlertDialog(
            onDismissRequest = { deviceToToggleActive = null },
            modifier = Modifier.dialogMaxWidth(),
            title = {
                Text(
                    if (dev.active) "إيقاف الجهاز «${dev.name}»" else "تفعيل الجهاز «${dev.name}»",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    if (dev.active) "سيتم إيقاف المزامنة على هذا الجهاز حتى تعيد تفعيله."
                    else "سيتم السماح لهذا الجهاز باستئناف المزامنة."
                )
            },
            confirmButton = {
                Button(onClick = {
                    val target = dev
                    deviceToToggleActive = null
                    scope.launch { cloudManager.setDeviceActive(target.deviceId, !target.active) }
                }) {
                    Text(if (dev.active) "إيقاف" else "تفعيل")
                }
            },
            dismissButton = {
                TextButton(onClick = { deviceToToggleActive = null }) { Text("إلغاء") }
            }
        )
    }

    // حوار سجل المزامنة
    if (showSyncLogDialog) {
        val entries = remember(showSyncLogDialog) { cloudManager.logStore.getEntries() }
        AlertDialog(
            onDismissRequest = { showSyncLogDialog = false },
            modifier = Modifier.dialogMaxWidth(),
            title = { Text("سجل عمليات المزامنة", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    if (entries.isEmpty()) {
                        Text("لا توجد عمليات مسجّلة بعد.")
                    } else {
                        entries.take(30).forEach { entry ->
                            Text(
                                text = "• ${formatSimpleTimestamp(entry.timestamp)} — ${entry.operation}: ${entry.result}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSyncLogDialog = false }) { Text("إغلاق") }
            }
        )
    }

    // حوار معلومات الربط (للدعم الفني فقط)
    if (showDiagnosticsDialog) {
        val info = remember(showDiagnosticsDialog) { cloudManager.getDiagnosticsInfo() }
        AlertDialog(
            onDismissRequest = { showDiagnosticsDialog = false },
            modifier = Modifier
                .dialogMaxWidth()
                .testTag("cloud_diagnostics_dialog"),
            title = { Text("معلومات الربط والتشخيص", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    DiagnosticRow("Package Name", info.packageName, context)
                    DiagnosticRow("SHA-1", info.sha1, context)
                    DiagnosticRow("Device ID", info.deviceId, context)
                    DiagnosticRow("Drive Scope", info.driveScope, context)
                    info.lastErrorArabic?.let {
                        Text("آخر خطأ: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDiagnosticsDialog = false }) { Text("إغلاق") }
            }
        )
    }
}

@Composable
private fun SimpleDarkCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SyncCardDark,
        border = BorderStroke(1.dp, SyncCardBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String, context: Context) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText(label, value))
                    Toast.makeText(context, "تم النسخ", Toast.LENGTH_SHORT).show()
                }
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = "نسخ $label", modifier = Modifier.size(18.dp))
            }
        }
    }
}

private fun formatSimpleTimestamp(ms: Long): String {
    if (ms <= 0L) return "-"
    return SimpleDateFormat("MM/dd HH:mm", Locale.US).format(Date(ms))
}
