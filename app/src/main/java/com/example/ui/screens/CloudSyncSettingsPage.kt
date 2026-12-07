package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.cloud.*
import com.example.ui.MainViewModel
import com.example.ui.components.dialogMaxWidth
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// لوحة ألوان بطاقات داكنة مستديرة على نمط شاشة «الحساب والمزامنة» في يومي
private val YawmiCardDark = Color(0xFF161B26)
private val YawmiCardBorder = Color(0xFF2B3548)
private val YawmiCardInner = Color(0xFF1F2736)
private val YawmiTextPrimary = Color(0xFFF3F6FC)
private val YawmiTextSecondary = Color(0xFFA7B4CC)
private val YawmiAccent = Color(0xFF60A5FA)
private val YawmiSuccess = Color(0xFF34D399)
private val YawmiWarningBg = Color(0xFF2B2112)
private val YawmiWarningBorder = Color(0xFFD97706)
private val YawmiWarningText = Color(0xFFFDE68A)
private val YawmiErrorBg = Color(0xFF31161A)
private val YawmiErrorText = Color(0xFFFCA5A5)

private const val ACCOUNT_SHARED_WARNING_AR =
    "هذا الحساب مشترك بين كل أجهزة المتجر: كل من يعرف كلمة مروره يستطيع الدخول إلى بيانات المتجر من أي جهاز وتجاوز صلاحيات المستخدمين داخل التطبيق. استخدم Gmail مخصصاً للمتجر فقط، وفعّل التحقق بخطوتين ليوافق المالك على كل جهاز جديد، ولا تشاركه إلا مع من تثق فيه."

private const val ACCOUNT_2FA_SYNC_WARNING_AR =
    "فعّل التحقق بخطوتين على حساب جوجل المستخدم في المزامنة، فكل أجهزة المتجر تشترك في حسابه"

private const val SETUP_2FA_STEP_AR =
    "فعّل التحقق بخطوتين على حساب Gmail الخاص بالمتجر"

private const val DEVICE_DISABLE_GUIDANCE_AR =
    "التعطيل يوقف الربط داخل التطبيق فقط ولا يقطع صلاحية الحساب. لإيقاف موظف سابق: غيّر كلمة مرور Gmail وأزل جهازه من 'أجهزتك' في إعدادات حساب جوجل ثم عطّله هنا"

private const val EXPERIMENTAL_SYNC_BANNER_AR =
    "المزامنة تجريبية: الأصناف والعملاء والإعدادات فقط، والمخزون والأرصدة والفواتير لم تُفعَّل بعد، لا تستخدمها على بيانات حقيقية"

private const val EXPERIMENTAL_CONSENT_LABEL_AR =
    "أفهم أن المخزون والأرصدة لا تتزامن بعد"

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
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    val allUsers by viewModel.users.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()

    val eligibility = remember(appLockEnabled, allUsers, currentUser) {
        canEnableCloudSync(
            appLockEnabled = appLockEnabled,
            users = allUsers,
            currentUser = currentUser
        )
    }

    var showDiagnosticsDialog by remember { mutableStateOf(false) }
    var showSyncLogDialog by remember { mutableStateOf(false) }
    var showJoinWarningDialog by remember { mutableStateOf(false) }
    var transferTargetDevice by remember { mutableStateOf<CloudDevice?>(null) }
    var showEmergencyPromoteDialog by remember { mutableStateOf(false) }
    var deviceToToggleActive by remember { mutableStateOf<CloudDevice?>(null) }

    LaunchedEffect(Unit) {
        cloudManager.refresh()
        cloudManager.refreshLocalSyncStats()
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("cloud_sync_settings_page")
    ) {
        // شريط الرجوع الداخلي
        item {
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
                    text = "الحساب والمزامنة",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
                Spacer(modifier = Modifier.weight(1f))
                if (uiState.isConfigured && uiState.currentIdentity != null) {
                    IconButton(
                        onClick = { scope.launch { cloudManager.refresh() } },
                        enabled = !uiState.isLoading && !uiState.isSyncing,
                        modifier = Modifier.testTag("cloud_refresh_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "تحديث")
                    }
                }
            }
        }

        if (uiState.isLoading || uiState.isSyncing) {
            item {
                val progress = uiState.syncProgress
                if (progress != null && progress.totalTables > 0) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(
                            progress = { progress.fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_loading_indicator")
                        )
                        Text(
                            text = buildString {
                                append(progress.phaseLabelAr)
                                if (progress.currentTableLabelAr.isNotBlank()) {
                                    append(" • ")
                                    append(progress.currentTableLabelAr)
                                }
                                append(" (${progress.completedTables}/${progress.totalTables})")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("cloud_sync_progress_label")
                        )
                    }
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_loading_indicator")
                    )
                }
            }
        }

        // رسائل الخطأ / المعلومات
        uiState.errorMessageAr?.let { err ->
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = YawmiErrorBg,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_error_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = YawmiErrorText
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            uiState.errorCode?.let { code ->
                                Text(
                                    text = "رمز الخطأ: $code",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = YawmiErrorText
                                )
                            }
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = YawmiTextPrimary
                            )
                        }
                    }
                }
            }
        }

        uiState.infoMessageAr?.let { info ->
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF102A24),
                    border = BorderStroke(1.dp, YawmiSuccess.copy(alpha = 0.5f)),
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
                            contentDescription = null,
                            tint = YawmiSuccess
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = info,
                            style = MaterialTheme.typography.bodySmall,
                            color = YawmiTextPrimary
                        )
                    }
                }
            }
        }

        // تنبيه تعطيل هذا الجهاز
        if (uiState.isDeviceDisabled) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = YawmiErrorBg,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_device_disabled_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Block,
                            contentDescription = null,
                            tint = YawmiErrorText
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "تم تعطيل هذا الجهاز من قِبل الجهاز الأساسي. تم إيقاف الربط السحابي على هذا الجهاز.",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = YawmiTextPrimary
                        )
                    }
                }
            }
        }

        // تنبيه تعليق المزامنة بعد استعادة نسخة احتياطية أو مسح البيانات (يتطلب تأكيداً صريحاً قبل أي رفع تلقائي)
        if (uiState.requiresExplicitSyncConfirmation) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = YawmiWarningBg,
                    border = BorderStroke(1.5.dp, YawmiWarningBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_post_restore_confirm_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(
                                imageVector = Icons.Default.PauseCircle,
                                contentDescription = "المزامنة معلّقة للتأكيد",
                                tint = YawmiWarningText,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = uiState.requiresExplicitSyncReasonAr
                                    ?: "تمت استعادة نسخة احتياطية أو مسح بيانات محلية. أُوقفت المزامنة التلقائية مؤقتاً حتى تؤكد المتابعة.",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                color = YawmiWarningText
                            )
                        }
                        Button(
                            onClick = { cloudManager.confirmSyncAfterRestoreOrWipe() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("cloud_confirm_sync_after_restore_button")
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("أؤكد استئناف المزامنة السحابية", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // عند غياب Firebase: خطوات الإعداد الكاملة
        if (!uiState.isConfigured) {
            item {
                DarkCloudCard(modifier = Modifier.testTag("cloud_firebase_not_configured_card")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.CloudOff,
                            contentDescription = null,
                            tint = YawmiErrorText
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "لم يتم إعداد Firebase بعد",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = YawmiTextPrimary
                        )
                    }
                    Text(
                        text = "يعمل التطبيق محلياً بشكل كامل دون أي تأثر. لتفعيل الربط السحابي (متجر واحد = حساب Google واحد)، اتبع الخطوات التالية:",
                        style = MaterialTheme.typography.bodySmall,
                        color = YawmiTextSecondary
                    )
                    val setupSteps = listOf(
                        "1. أنشئ مشروع Firebase جديداً أو استخدم مشروعاً موجوداً في Firebase Console.",
                        "2. أضف تطبيق Android بنفس اسم الحزمة وبصمتي SHA-1 و SHA-256 (انسخها من «معلومات الربط» أدناه).",
                        "3. فعّل موفّر Google من قسم Authentication -> Sign-in method.",
                        "4. $SETUP_2FA_STEP_AR.",
                        "5. أنشئ قاعدة بيانات Cloud Firestore — وإذا كان المشروع مشتركاً مع تطبيق آخر (مثل «يومي») فأنشئ قاعدة باسم منفصل مثل matgari حتى لا تُستبدل قواعد التطبيق الآخر.",
                        "6. انسخ محتوى ملف firestore.rules من المشروع والصقه في تبويب Rules لتلك القاعدة ثم انشره.",
                        "7. نزّل ملف google-services.json وضعه داخل مجلد app/ في المشروع.",
                        "8. اضبط المورد matgari_firestore_database_id في strings.xml (الافتراضي \"(default)\" أو matgari للقاعدة المنفصلة) ثم أعد بناء التطبيق."
                    )
                    setupSteps.forEach { step ->
                        Text(
                            text = step,
                            style = MaterialTheme.typography.bodySmall,
                            color = YawmiTextPrimary
                        )
                    }
                }
            }
        }

        // شريط التحذير التجريبي الثابت + مربع الإقرار الإلزامي (المرحلة ج)
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = YawmiWarningBg,
                border = BorderStroke(1.5.dp, YawmiWarningBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloud_experimental_banner")
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(
                            imageVector = Icons.Default.Science,
                            contentDescription = "تحذير مزامنة تجريبية",
                            tint = YawmiWarningText,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = EXPERIMENTAL_SYNC_BANNER_AR,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = YawmiWarningText
                        )
                    }

                    HorizontalDivider(color = YawmiWarningBorder.copy(alpha = 0.35f))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable {
                                cloudManager.setExperimentalConsentAccepted(!uiState.experimentalConsentAccepted)
                            }
                    ) {
                        Checkbox(
                            checked = uiState.experimentalConsentAccepted,
                            onCheckedChange = { cloudManager.setExperimentalConsentAccepted(it) },
                            colors = CheckboxDefaults.colors(
                                checkedColor = YawmiWarningBorder,
                                uncheckedColor = YawmiWarningText
                            ),
                            modifier = Modifier.testTag("cloud_experimental_consent_checkbox")
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = EXPERIMENTAL_CONSENT_LABEL_AR,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = YawmiTextPrimary
                        )
                    }
                }
            }
        }

        // شروط تفعيل الربط المحلية (تُعرض قبل الربط إن كان أي شرط ناقصاً)
        if (!uiState.isLinkedActive && !eligibility.isEligible) {
            item {
                DarkCloudCard(modifier = Modifier.testTag("cloud_requirements_list")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = YawmiWarningBorder
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "شروط مطلوبة قبل تفعيل الربط السحابي",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = YawmiTextPrimary
                        )
                    }
                    Text(
                        text = "لحماية بيانات المتجر، يجب استيفاء جميع الشروط التالية قبل تسجيل الدخول أو ربط أي جهاز:",
                        style = MaterialTheme.typography.bodySmall,
                        color = YawmiTextSecondary
                    )
                    eligibility.requirements.forEach { req ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = YawmiCardInner,
                            border = BorderStroke(
                                1.dp,
                                if (req.satisfied) YawmiSuccess.copy(alpha = 0.35f) else YawmiWarningBorder.copy(alpha = 0.5f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_req_${req.type.name.lowercase(Locale.ROOT)}")
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = if (req.satisfied) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                        contentDescription = null,
                                        tint = if (req.satisfied) YawmiSuccess else YawmiWarningBorder,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = req.titleAr,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = YawmiTextPrimary
                                    )
                                }
                                Text(
                                    text = req.descriptionAr,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = YawmiTextSecondary
                                )
                                if (!req.satisfied && req.actionLabelAr != null) {
                                    FilledTonalButton(
                                        onClick = {
                                            when (req.type) {
                                                CloudRequirementType.APP_LOCK_ENABLED -> onNavigateToSecurity()
                                                CloudRequirementType.NO_DEFAULT_OR_PENDING_PIN -> onNavigateToUsers()
                                                CloudRequirementType.CAN_EDIT_SETTINGS -> Unit
                                            }
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("cloud_req_action_${req.type.name.lowercase(Locale.ROOT)}")
                                    ) {
                                        Text(req.actionLabelAr, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // البطاقة 1: حساب Google (cloud_account_card)
        item {
            DarkCloudCard(modifier = Modifier.testTag("cloud_account_card")) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Default.AccountCircle,
                        contentDescription = null,
                        tint = YawmiAccent,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "حساب Google",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = YawmiTextPrimary
                        )
                        val identity = uiState.currentIdentity
                        val statusLine = if (identity != null) {
                            "متصل: ${identity.email?.takeIf { it.isNotBlank() } ?: identity.uid}"
                        } else {
                            "محلي فقط"
                        }
                        Text(
                            text = statusLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (identity != null) YawmiSuccess else YawmiTextSecondary
                        )
                    }
                }

                // التحذير الثابت المطلوب
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = YawmiWarningBg,
                    border = BorderStroke(1.dp, YawmiWarningBorder.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_dedicated_gmail_warning")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Default.Security,
                            contentDescription = null,
                            tint = YawmiWarningText,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = ACCOUNT_2FA_SYNC_WARNING_AR,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                color = YawmiWarningText,
                                modifier = Modifier.testTag("cloud_2fa_warning_text")
                            )
                            Text(
                                text = ACCOUNT_SHARED_WARNING_AR,
                                style = MaterialTheme.typography.bodySmall,
                                color = YawmiWarningText
                            )
                        }
                    }
                }

                if (uiState.currentIdentity == null) {
                    Button(
                        onClick = { scope.launch { cloudManager.signIn(context) } },
                        enabled = uiState.isConfigured && eligibility.isEligible && !uiState.isLoading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("cloud_sign_in_button")
                    ) {
                        Icon(Icons.Default.Login, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("تسجيل الدخول بحساب Google", fontWeight = FontWeight.Bold)
                    }
                } else {
                    if (uiState.storeMeta == null) {
                        Button(
                            onClick = {
                                scope.launch {
                                    cloudManager.createStoreAsPrimary(currentStoreName.ifBlank { "متجري" })
                                }
                            },
                            enabled = eligibility.isEligible && !uiState.isLoading,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("cloud_create_store_button")
                        ) {
                            Icon(Icons.Default.AddBusiness, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                "إنشاء المتجر السحابي («${currentStoreName.ifBlank { "متجري" }}»)",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    } else if (!uiState.isCurrentDeviceRegistered) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = YawmiCardInner,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "تم العثور على متجر سحابي: ${uiState.storeMeta!!.name}",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = YawmiTextPrimary
                                )
                                Text(
                                    text = "الجهاز الأساسي الحالي: ${uiState.storeMeta!!.primaryDeviceName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = YawmiTextSecondary
                                )
                                if (!uiState.isBootstrapCompleted) {
                                    Text(
                                        text = "يجب إكمال «رفع بيانات المتجر الأساسية» من الجهاز الأساسي أولاً قبل الانضمام.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = YawmiWarningText,
                                        modifier = Modifier.testTag("cloud_join_requires_bootstrap_notice")
                                    )
                                } else if (!uiState.experimentalConsentAccepted) {
                                    Text(
                                        text = "يرجى تأكيد إقرار «$EXPERIMENTAL_CONSENT_LABEL_AR» أعلاه قبل الانضمام.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = YawmiWarningText
                                    )
                                }
                                Button(
                                    onClick = { showJoinWarningDialog = true },
                                    enabled = eligibility.isEligible &&
                                        uiState.isBootstrapCompleted &&
                                        uiState.experimentalConsentAccepted &&
                                        !uiState.isLoading &&
                                        !uiState.isSyncing,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("cloud_join_store_button")
                                ) {
                                    Icon(Icons.Default.Devices, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("الانضمام للمتجر وتنزيل البيانات الأساسية", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = { scope.launch { cloudManager.signOut() } },
                        enabled = !uiState.isLoading && !uiState.isSyncing,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = YawmiErrorText),
                        border = BorderStroke(1.dp, YawmiErrorText.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("cloud_sign_out_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("تسجيل الخروج", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // البطاقة 2: هذا الجهاز وقائمة الأجهزة (cloud_device_card + cloud_devices_list)
        item {
            DarkCloudCard(modifier = Modifier.testTag("cloud_device_card")) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Default.Smartphone,
                        contentDescription = null,
                        tint = YawmiAccent,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "هذا الجهاز",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = YawmiTextPrimary
                        )
                        Text(
                            text = uiState.currentDeviceName.ifBlank { "جهاز Android" },
                            style = MaterialTheme.typography.bodySmall,
                            color = YawmiTextSecondary
                        )
                    }
                    val roleBadgeText = when {
                        uiState.isDeviceDisabled -> "معطّل"
                        uiState.currentDeviceRole != null -> uiState.currentDeviceRole!!.labelAr
                        else -> "غير مسجّل"
                    }
                    val roleBadgeColor = when {
                        uiState.isDeviceDisabled -> YawmiErrorText
                        uiState.currentDeviceRole == CloudDeviceRole.PRIMARY -> YawmiSuccess
                        uiState.currentDeviceRole == CloudDeviceRole.SECONDARY -> YawmiAccent
                        else -> YawmiTextSecondary
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = roleBadgeColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, roleBadgeColor.copy(alpha = 0.55f)),
                        modifier = Modifier.testTag("cloud_my_role_badge")
                    ) {
                        Text(
                            text = roleBadgeText,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = roleBadgeColor,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }

                uiState.storeMeta?.let { meta ->
                    Text(
                        text = "المتجر المرتبط: ${meta.name}",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = YawmiTextPrimary
                    )
                }

                // الرفع الأولي للجهاز الأساسي (Bootstrap)
                if (uiState.isPrimaryDevice) {
                    if (!uiState.isBootstrapCompleted) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = YawmiCardInner,
                            border = BorderStroke(1.dp, YawmiAccent.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "الخطوة الأولى: الرفع الأولي للبيانات الأساسية",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                    color = YawmiTextPrimary
                                )
                                Text(
                                    text = "يرفع الأصناف والتصنيفات والعملاء والموردين والخزائن والمستخدمين والإعدادات والملاحظات لمرة واحدة (دون المخزون أو الأرصدة أو الفواتير) ليتمكن أي جهاز ثانوي من الانضمام.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = YawmiTextSecondary
                                )
                                if (!uiState.experimentalConsentAccepted) {
                                    Text(
                                        text = "فعّل مربع الإقرار التجريبي أعلاه لتنشيط زر الرفع.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = YawmiWarningText
                                    )
                                }
                                Button(
                                    onClick = { scope.launch { cloudManager.bootstrapPrimaryStore() } },
                                    enabled = uiState.experimentalConsentAccepted && !uiState.isSyncing && !uiState.isLoading,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("cloud_bootstrap_button")
                                ) {
                                    Icon(Icons.Default.CloudUpload, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        if (uiState.isSyncing) "جارٍ رفع بيانات المتجر الأساسية..." else "رفع بيانات المتجر الأساسية",
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF102A24),
                            border = BorderStroke(1.dp, YawmiSuccess.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_bootstrap_done_badge")
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CloudDone,
                                    contentDescription = null,
                                    tint = YawmiSuccess,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = uiState.lastBootstrapSummaryAr ?: "اكتمل الرفع الأولي لبيانات المتجر الأساسية — الأجهزة الثانوية يمكنها الانضمام الآن.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = YawmiTextPrimary
                                )
                            }
                        }
                    }
                }

                // استئناف تنزيل بيانات المتجر إذا انقطع الانضمام في منتصفه
                if (uiState.hasPendingResumableJoin) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = YawmiWarningBg,
                        border = BorderStroke(1.dp, YawmiWarningBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "تنزيل بيانات المتجر لم يكتمل بعد بسبب انقطاع الاتصال.",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                color = YawmiWarningText
                            )
                            Button(
                                onClick = { scope.launch { cloudManager.joinStoreAsSecondaryWithMasterSync() } },
                                enabled = uiState.experimentalConsentAccepted && !uiState.isSyncing && !uiState.isLoading,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("cloud_resume_join_button")
                            ) {
                                Icon(Icons.Default.CloudDownload, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("استئناف تنزيل بيانات المتجر", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                if (uiState.isSecondaryDevice) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = YawmiCardInner,
                        border = BorderStroke(1.dp, YawmiAccent.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_secondary_phase1_notice")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "يزامن هذا الجهاز البيانات الأساسية فقط (الأصناف، العملاء، الموردون، الإعدادات...). المخزون والأرصدة تبقى 0 حتى تفعيل المرحلة القادمة.",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = YawmiTextPrimary
                            )
                            Text(
                                text = "العمليات الحساسة (استعادة النسخ الاحتياطي، مسح بيانات المتجر، وإدارة المستخدمين) مقفلة على الجهاز الثانوي ومتاحة على الجهاز الأساسي فقط.",
                                style = MaterialTheme.typography.bodySmall,
                                color = YawmiTextSecondary
                            )
                            OutlinedButton(
                                onClick = { showEmergencyPromoteDialog = true },
                                enabled = !uiState.isLoading && !uiState.isSyncing,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = YawmiWarningText),
                                border = BorderStroke(1.dp, YawmiWarningBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("cloud_emergency_promote_button")
                            ) {
                                Icon(Icons.Default.AdminPanelSettings, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("تعيين هذا الجهاز كأساسي", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // قائمة أجهزة المتجر (cloud_devices_list)
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_devices_list")
                ) {
                    Text(
                        text = "أجهزة المتجر (${uiState.devices.size})",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = YawmiTextPrimary
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = YawmiWarningBg,
                        border = BorderStroke(1.dp, YawmiWarningBorder.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = DEVICE_DISABLE_GUIDANCE_AR,
                            style = MaterialTheme.typography.bodySmall,
                            color = YawmiWarningText,
                            modifier = Modifier
                                .padding(10.dp)
                                .testTag("cloud_devices_disable_guidance")
                        )
                    }
                    if (uiState.devices.isEmpty()) {
                        Text(
                            text = "لا توجد أجهزة مسجلة بعد.",
                            style = MaterialTheme.typography.bodySmall,
                            color = YawmiTextSecondary
                        )
                    } else {
                        uiState.devices.forEach { device ->
                            val isThisDevice = device.deviceId == uiState.currentDeviceId
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = YawmiCardInner,
                                border = BorderStroke(
                                    1.dp,
                                    if (isThisDevice) YawmiAccent.copy(alpha = 0.7f) else YawmiCardBorder
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("cloud_device_item_${device.deviceId}")
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(
                                            imageVector = if (device.active) Icons.Default.PhoneAndroid else Icons.Default.PhonelinkErase,
                                            contentDescription = null,
                                            tint = if (device.active) YawmiAccent else YawmiErrorText,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = if (isThisDevice) "${device.name} (هذا الجهاز)" else device.name,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = YawmiTextPrimary
                                            )
                                            val stateLabel = if (device.active) "نشط" else "معطّل"
                                            Text(
                                                text = "${device.role.labelAr} • $stateLabel • آخر ظهور: ${formatCloudTimestamp(device.lastSeenAt)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (device.active) YawmiTextSecondary else YawmiErrorText
                                            )
                                        }
                                    }

                                    if (uiState.isPrimaryDevice && !isThisDevice) {
                                        Column(
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            if (device.active && device.role == CloudDeviceRole.SECONDARY) {
                                                FilledTonalButton(
                                                    onClick = { transferTargetDevice = device },
                                                    enabled = !uiState.isLoading && !uiState.isSyncing,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .heightIn(min = 48.dp)
                                                        .testTag("cloud_transfer_primary_${device.deviceId}")
                                                ) {
                                                    Text("نقل دور الأساسي", fontWeight = FontWeight.Bold)
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = { deviceToToggleActive = device },
                                                enabled = !uiState.isLoading && !uiState.isSyncing,
                                                colors = ButtonDefaults.outlinedButtonColors(
                                                    contentColor = if (device.active) YawmiErrorText else YawmiSuccess
                                                ),
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (device.active) YawmiErrorText.copy(alpha = 0.6f) else YawmiSuccess.copy(alpha = 0.6f)
                                                ),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(min = 48.dp)
                                                    .testTag("cloud_toggle_active_${device.deviceId}")
                                            ) {
                                                Text(
                                                    if (device.active) "تعطيل داخل التطبيق" else "تفعيل",
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                            if (device.active) {
                                                Text(
                                                    text = DEVICE_DISABLE_GUIDANCE_AR,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = YawmiWarningText,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("cloud_disable_note_${device.deviceId}")
                                                )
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

        // البطاقة 3: إعدادات المزامنة التلقائية والواي فاي (فعّالة في المرحلة ج)
        item {
            DarkCloudCard(modifier = Modifier.testTag("cloud_sync_settings_card")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Sync,
                        contentDescription = null,
                        tint = YawmiAccent,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "المزامنة",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = YawmiTextPrimary
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "المزامنة التلقائية",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = YawmiTextPrimary
                        )
                        Text(
                            text = if (uiState.canSyncMasterData) {
                                "مزامنة تلقائية بعد 5 ثوانٍ من التعديل وكل 15 دقيقة"
                            } else {
                                "أكمل الربط والإقرار التجريبي والرفع الأولي لتفعيلها"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = YawmiTextSecondary
                        )
                    }
                    Switch(
                        checked = uiState.autoSyncEnabled,
                        onCheckedChange = { cloudManager.setAutoSyncEnabled(it) },
                        enabled = uiState.canSyncMasterData && !uiState.isSyncing,
                        modifier = Modifier.testTag("cloud_auto_sync_switch")
                    )
                }

                HorizontalDivider(color = YawmiCardBorder)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "عبر الواي فاي فقط",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = YawmiTextPrimary
                        )
                        Text(
                            text = "عدم استهلاك بيانات الهاتف أثناء المزامنة التلقائية",
                            style = MaterialTheme.typography.labelSmall,
                            color = YawmiTextSecondary
                        )
                    }
                    Switch(
                        checked = uiState.wifiOnlySync,
                        onCheckedChange = { cloudManager.setWifiOnlySync(it) },
                        enabled = uiState.canSyncMasterData && !uiState.isSyncing,
                        modifier = Modifier.testTag("cloud_wifi_only_switch")
                    )
                }
            }
        }

        // البطاقة 4: حالة المزامنة (cloud_status_card)
        item {
            DarkCloudCard(modifier = Modifier.testTag("cloud_status_card")) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudDone,
                        contentDescription = null,
                        tint = YawmiAccent,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "حالة المزامنة",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = YawmiTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    val connLabel = when {
                        !uiState.isOnline -> "غير متصل"
                        uiState.isWifiConnected -> "متصل (واي فاي)"
                        else -> "متصل (بيانات الهاتف)"
                    }
                    val connColor = if (uiState.isOnline) YawmiSuccess else YawmiErrorText
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = connColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, connColor.copy(alpha = 0.5f)),
                        modifier = Modifier.testTag("cloud_connectivity_badge")
                    ) {
                        Text(
                            text = connLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = connColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                Text(
                    text = "تعديلات بانتظار المزامنة: ${uiState.pendingChangesCount}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = YawmiTextPrimary,
                    modifier = Modifier.testTag("cloud_pending_count_text")
                )
                Text(
                    text = "آخر مزامنة: ${uiState.lastSyncLabelAr}",
                    style = MaterialTheme.typography.bodySmall,
                    color = YawmiTextSecondary
                )

                uiState.clockSkewWarningAr?.let { skewWarn ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = YawmiWarningBg,
                        border = BorderStroke(1.dp, YawmiWarningBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_clock_skew_warning")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                imageVector = Icons.Default.Schedule,
                                contentDescription = null,
                                tint = YawmiWarningText,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = skewWarn,
                                style = MaterialTheme.typography.bodySmall,
                                color = YawmiWarningText
                            )
                        }
                    }
                }

                Button(
                    onClick = { scope.launch { cloudManager.syncMasterDataNow(manual = true) } },
                    enabled = uiState.canSyncMasterData && !uiState.isSyncing && !uiState.isLoading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("cloud_sync_now_button")
                ) {
                    Icon(Icons.Default.Sync, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when {
                            uiState.isSyncing -> "جارٍ المزامنة..."
                            uiState.canSyncMasterData -> "مزامنة الآن"
                            else -> "مزامنة الآن (أكمل الإعداد والإقرار أولاً)"
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // البطاقة 5: البيانات المشمولة بالمزامنة (9 جداول أساسية فقط)
        item {
            DarkCloudCard(modifier = Modifier.testTag("cloud_included_tables_card")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.TableChart,
                        contentDescription = null,
                        tint = YawmiAccent,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "البيانات المشمولة بالمزامنة (${SyncTableRegistry.TABLES.size} جداول أساسية)",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = YawmiTextPrimary
                    )
                }
                Text(
                    text = "تُزامَن البيانات الأساسية فقط. لا تشمل الفواتير أو المشتريات أو المرتجعات أو الحركات أو الأرصدة أو كميات المخزون أو الصور.",
                    style = MaterialTheme.typography.bodySmall,
                    color = YawmiTextSecondary
                )

                val statsByTable = remember(uiState.tableStats) {
                    uiState.tableStats.associateBy { it.tableName }
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SyncTableRegistry.TABLES.forEach { spec ->
                        val stat = statsByTable[spec.tableName]
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = YawmiCardInner,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_table_stat_${spec.tableName}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = spec.labelAr,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = YawmiTextPrimary
                                    )
                                    if (spec.primaryWriteOnly) {
                                        Text(
                                            text = "التعديل والرفع من الجهاز الأساسي فقط",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = YawmiWarningText
                                        )
                                    }
                                }
                                val localCount = stat?.localCount ?: 0
                                val pendingCount = stat?.pendingUploadCount ?: 0
                                Text(
                                    text = if (pendingCount > 0) "المحلي: $localCount • معلّق: $pendingCount" else "المحلي: $localCount",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (pendingCount > 0) YawmiWarningText else YawmiTextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }

        // زر «سجل المزامنة» وزر «معلومات الربط والتشخيص»
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { showSyncLogDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("cloud_sync_log_button")
                ) {
                    Icon(Icons.Default.History, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("سجل المزامنة (آخر 100 حدث)", fontWeight = FontWeight.SemiBold)
                }

                OutlinedButton(
                    onClick = { showDiagnosticsDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("cloud_diagnostics_button")
                ) {
                    Icon(Icons.Default.BugReport, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("معلومات الربط والتشخيص", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    // حوار تحذير الانضمام كجهاز ثانوي (يتطلب PIN المدير في المرحلة ج)
    if (showJoinWarningDialog) {
        AdminPinConfirmDialog(
            title = "الانضمام إلى المتجر كجهاز ثانوي",
            message = "تحذير مهم:\n• ستُؤخذ نسخة احتياطية تلقائية لبيانات هذا الجهاز ثم تُمسح بياناته التجارية المحلية وتُستبدل ببيانات المتجر الأساسية.\n• المخزون وأرصدة العملاء والموردين والخزائن ستكون 0 حتى تفعيل المرحلة القادمة.\n• بعد اكتمال التنزيل سيُطلب تسجيل الدخول بمستخدمي المتجر.\n\nأدخل رمز PIN للمدير للتأكيد.",
            confirmLabel = "تأكيد الانضمام وتنزيل البيانات",
            dialogTag = "cloud_join_warning_dialog",
            pinInputTag = "cloud_join_pin_input",
            confirmButtonTag = "cloud_confirm_join_button",
            onDismiss = { showJoinWarningDialog = false },
            onConfirmPin = { pin, onPinError ->
                scope.launch {
                    val verifyRes = viewModel.verifyAdminPinForCloudAction(pin, "الانضمام للمتجر كجهاز ثانوي")
                    if (verifyRes.isFailure) {
                        onPinError(verifyRes.exceptionOrNull()?.message ?: "رمز PIN للمدير غير صحيح")
                    } else {
                        showJoinWarningDialog = false
                        cloudManager.joinStoreAsSecondaryWithMasterSync()
                    }
                }
            }
        )
    }

    // حوار نقل دور الجهاز الأساسي (يتطلب PIN المدير)
    transferTargetDevice?.let { target ->
        AdminPinConfirmDialog(
            title = "نقل دور الجهاز الأساسي",
            message = "سيصبح الجهاز «${target.name}» هو الجهاز الأساسي الجديد، وسيتحول هذا الجهاز إلى جهاز ثانوي. أدخل رمز PIN للمدير للتأكيد.",
            confirmLabel = "تأكيد نقل الدور",
            dialogTag = "cloud_transfer_primary_dialog",
            pinInputTag = "cloud_transfer_pin_input",
            confirmButtonTag = "cloud_transfer_confirm_button",
            onDismiss = { transferTargetDevice = null },
            onConfirmPin = { pin, onPinError ->
                scope.launch {
                    val verifyRes = viewModel.verifyAdminPinForCloudAction(pin, "نقل دور الجهاز الأساسي إلى ${target.name}")
                    if (verifyRes.isFailure) {
                        onPinError(verifyRes.exceptionOrNull()?.message ?: "رمز PIN للمدير غير صحيح")
                    } else {
                        transferTargetDevice = null
                        cloudManager.transferPrimaryRoleTo(target)
                    }
                }
            }
        )
    }

    // حوار طوارئ على الجهاز الثانوي: تعيين هذا الجهاز كأساسي (يتطلب PIN المدير)
    if (showEmergencyPromoteDialog) {
        AdminPinConfirmDialog(
            title = "تعيين هذا الجهاز كأساسي (طوارئ)",
            message = "تحذير: سيصبح هذا الجهاز هو الجهاز الأساسي، وسيتحول الجهاز الأساسي السابق تلقائياً إلى جهاز ثانوي. أدخل رمز PIN للمدير للتأكيد.",
            confirmLabel = "تعيين كأساسي",
            dialogTag = "cloud_emergency_promote_dialog",
            pinInputTag = "cloud_emergency_pin_input",
            confirmButtonTag = "cloud_emergency_confirm_button",
            onDismiss = { showEmergencyPromoteDialog = false },
            onConfirmPin = { pin, onPinError ->
                scope.launch {
                    val verifyRes = viewModel.verifyAdminPinForCloudAction(pin, "تعيين هذا الجهاز كأساسي (طوارئ)")
                    if (verifyRes.isFailure) {
                        onPinError(verifyRes.exceptionOrNull()?.message ?: "رمز PIN للمدير غير صحيح")
                    } else {
                        showEmergencyPromoteDialog = false
                        cloudManager.emergencyPromoteSelfToPrimary()
                    }
                }
            }
        )
    }

    // حوار تأكيد تعطيل / تفعيل جهاز
    deviceToToggleActive?.let { target ->
        val willDisable = target.active
        AlertDialog(
            onDismissRequest = { deviceToToggleActive = null },
            title = {
                Text(
                    if (willDisable) "تعطيل جهاز داخل التطبيق" else "إعادة تفعيل جهاز",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    if (willDisable) {
                        "هل تريد تعطيل الجهاز «${target.name}» داخل التطبيق؟\n\n$DEVICE_DISABLE_GUIDANCE_AR"
                    } else {
                        "هل تريد إعادة تفعيل الجهاز «${target.name}» للسماح له بالربط مجدداً؟"
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = target.deviceId
                        val nextActive = !target.active
                        deviceToToggleActive = null
                        scope.launch { cloudManager.setDeviceActive(id, nextActive) }
                    },
                    colors = if (willDisable) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    modifier = Modifier.testTag("cloud_confirm_toggle_device_button")
                ) {
                    Text(if (willDisable) "تعطيل داخل التطبيق" else "تفعيل")
                }
            },
            dismissButton = {
                TextButton(onClick = { deviceToToggleActive = null }) { Text("إلغاء") }
            }
        )
    }

    // حوار «سجل المزامنة»
    if (showSyncLogDialog) {
        val entries = remember(showSyncLogDialog, uiState.lastSyncTimestampMillis) {
            cloudManager.logStore.getEntries()
        }
        SyncLogDialog(
            entries = entries,
            onCopy = {
                copyToClipboard(context, "سجل المزامنة", cloudManager.logStore.formatForShare())
            },
            onShare = {
                shareText(context, "سجل المزامنة - متجري", cloudManager.logStore.formatForShare())
            },
            onDismiss = { showSyncLogDialog = false }
        )
    }

    // حوار «معلومات الربط»
    if (showDiagnosticsDialog) {
        val diag = remember(uiState.errorCode, uiState.isConfigured) {
            cloudManager.getDiagnosticsInfo()
        }
        CloudDiagnosticsDialog(
            info = diag,
            onCopy = { label, text -> copyToClipboard(context, label, text) },
            onDismiss = { showDiagnosticsDialog = false }
        )
    }
}

@Composable
private fun DarkCloudCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = YawmiCardDark,
            contentColor = YawmiTextPrimary
        ),
        border = BorderStroke(1.dp, YawmiCardBorder),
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
private fun SyncLogDialog(
    entries: List<SyncLogEntry>,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .dialogMaxWidth()
            .testTag("cloud_sync_log_dialog"),
        title = { Text("سجل المزامنة (${entries.size})", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (entries.isEmpty()) {
                    Text(
                        text = "لا توجد أحداث مزامنة مسجّلة بعد.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    entries.forEach { entry ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "${formatCloudTimestamp(entry.timestamp)} • ${entry.table} • ${entry.operation}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = entry.result,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    onClick = onCopy,
                    modifier = Modifier.testTag("cloud_sync_log_copy_button")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("نسخ")
                }
                TextButton(
                    onClick = onShare,
                    modifier = Modifier.testTag("cloud_sync_log_share_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("مشاركة")
                }
                TextButton(onClick = onDismiss) { Text("إغلاق") }
            }
        }
    )
}

@Composable
private fun AdminPinConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    dialogTag: String,
    pinInputTag: String,
    confirmButtonTag: String,
    onDismiss: () -> Unit,
    onConfirmPin: (pin: String, onPinError: (String) -> Unit) -> Unit
) {
    var pin by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .dialogMaxWidth()
            .testTag(dialogTag),
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(message, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        pin = it
                        pinError = null
                    },
                    label = { Text("رمز PIN للمدير") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    isError = pinError != null,
                    supportingText = pinError?.let { err -> { Text(err) } },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(pinInputTag)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (pin.isBlank()) {
                        pinError = "يرجى إدخال رمز PIN للمدير"
                    } else {
                        onConfirmPin(pin) { err -> pinError = err }
                    }
                },
                modifier = Modifier.testTag(confirmButtonTag)
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@Composable
private fun CloudDiagnosticsDialog(
    info: CloudDiagnosticsInfo,
    onCopy: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .dialogMaxWidth()
            .testTag("cloud_diagnostics_dialog"),
        title = { Text("معلومات الربط والتشخيص", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DiagnosticsCopyRow(
                    label = "اسم الحزمة (Package Name)",
                    value = info.packageName,
                    copyTag = "copy_package_name_button",
                    onCopy = onCopy
                )
                DiagnosticsCopyRow(
                    label = "بصمة التوقيع SHA-1",
                    value = info.sha1,
                    copyTag = "copy_sha1_button",
                    onCopy = onCopy
                )
                DiagnosticsCopyRow(
                    label = "بصمة التوقيع SHA-256",
                    value = info.sha256,
                    copyTag = "copy_sha256_button",
                    onCopy = onCopy
                )
                HorizontalDivider()
                Text(
                    text = "حالة FirebaseApp: ${if (info.firebaseConfigured) "مهيّأ" else "غير مهيّأ (google-services.json غير موجود)"}",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = "معرّف عميل الويب (default_web_client_id): ${if (info.webClientIdPresent) "متوفر" else "غير متوفر"}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "قاعدة بيانات Firestore (matgari_firestore_database_id): ${info.firestoreDatabaseId}",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.testTag("cloud_diagnostics_db_id")
                )
                Text(
                    text = "الجهاز الحالي: ${info.deviceName}",
                    style = MaterialTheme.typography.bodySmall
                )
                DiagnosticsCopyRow(
                    label = "معرّف الجهاز (deviceId)",
                    value = info.deviceId,
                    copyTag = "copy_device_id_button",
                    onCopy = onCopy
                )
                HorizontalDivider()
                Text(
                    text = "توصية أمان مهمة:",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "• $SETUP_2FA_STEP_AR",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("cloud_diagnostics_2fa_step")
                )
                if (!info.lastErrorCode.isNullOrBlank() || !info.lastErrorArabic.isNullOrBlank()) {
                    HorizontalDivider()
                    Text(
                        text = "آخر خطأ مسجّل: ${info.lastErrorCode.orEmpty()}",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.error
                    )
                    info.lastErrorArabic?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("إغلاق") }
        }
    )
}

@Composable
private fun DiagnosticsCopyRow(
    label: String,
    value: String,
    copyTag: String,
    onCopy: (String, String) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
            }
            IconButton(
                onClick = { onCopy(label, value) },
                modifier = Modifier.testTag(copyTag)
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = "نسخ $label")
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, value: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
    Toast.makeText(context, "تم نسخ $label", Toast.LENGTH_SHORT).show()
}

private fun shareText(context: Context, subject: String, content: String) {
    runCatching {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, content)
        }
        val chooser = Intent.createChooser(sendIntent, subject).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }.onFailure {
        copyToClipboard(context, subject, content)
    }
}

private fun formatCloudTimestamp(millis: Long): String {
    if (millis <= 0L) return "غير متوفر"
    return SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()).format(Date(millis))
}
