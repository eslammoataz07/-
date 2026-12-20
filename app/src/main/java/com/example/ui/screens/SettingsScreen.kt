package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.window.Dialog
import com.example.core.security.AuthManager
import com.example.core.security.BiometricCapability
import com.example.core.security.BiometricSettingsManager
import com.example.data.model.Permissions
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.components.dialogMaxWidth
import com.example.util.SecurityUtils
import kotlinx.coroutines.launch

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.saveable.rememberSaveable
import com.example.ui.components.WidthClass
import com.example.ui.components.rememberWidthClass
import com.example.util.DisplayRefreshRateHelper
import com.example.util.applyPreferredRefreshRate
import com.example.util.getDisplayModes
import kotlin.math.roundToInt

enum class SettingsPage {
    HUB,
    STORE,
    PRINT,
    SECURITY,
    DATA,
    CLOUD,
    MEDIA
}

data class SettingsHubItem(
    val title: String,
    val description: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val tint: Color,
    val testTag: String,
    val secondaryTag: String? = null,
    val onClick: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onNavigateToUsers: () -> Unit = {},
    onNavigateToBackup: () -> Unit = {},
    initialPage: SettingsPage = SettingsPage.HUB,
    onInitialPageConsumed: () -> Unit = {}
) {
    var settingsPage by rememberSaveable { mutableStateOf(initialPage) }
    LaunchedEffect(initialPage) {
        if (initialPage != SettingsPage.HUB) {
            settingsPage = initialPage
            onInitialPageConsumed()
        }
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val allUsers by viewModel.users.collectAsStateWithLifecycle()
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    val cloudSyncState by viewModel.cloudSyncManager.state.collectAsStateWithLifecycle()
    val settingsState by viewModel.storeSettings.collectAsStateWithLifecycle()
    val initial = settingsState ?: StoreSettingsEntity()
    val globalBiometricEnabled by viewModel.biometricSettings.globalBiometricEnabled.collectAsStateWithLifecycle()
    val autoPromptBiometric by viewModel.biometricSettings.autoPromptOnLaunch.collectAsStateWithLifecycle()
    val allowWeakForPrivileged by viewModel.biometricSettings.allowWeakAuthForPrivilegedFlow.collectAsStateWithLifecycle()
    val enabledBiometricUserIds by viewModel.biometricSettings.enabledUserIds.collectAsStateWithLifecycle()
    val patternEnabledUserIds by viewModel.biometricSettings.patternEnabledUserIds.collectAsStateWithLifecycle()
    val showPatternPath by viewModel.biometricSettings.showPatternPath.collectAsStateWithLifecycle()
    val biometricCapability = remember(context, globalBiometricEnabled) {
        viewModel.biometricAuthenticator.checkCapability(context)
    }

    var highRefreshRate by remember {
        mutableStateOf(DisplayRefreshRateHelper.isHighRefreshRateEnabled(context))
    }
    val activity = context as? android.app.Activity
    val displayModesPair = remember(context) {
        if (activity != null) getDisplayModes(activity) else null
    }
    val currentDisplayMode = displayModesPair?.first
    val supportedDisplayModes = displayModesPair?.second ?: emptyList()
    val supportedRates = remember(supportedDisplayModes) {
        supportedDisplayModes.map { it.refreshRate.roundToInt() }.distinct().sorted()
    }
    val maxSupportedRate = supportedRates.maxOrNull() ?: 60
    val isOnly60Hz = supportedRates.isEmpty() || maxSupportedRate <= 60

    var showResetOperationalDialog by remember { mutableStateOf(false) }
    var showEnableAppLockDialog by remember { mutableStateOf(false) }
    var showDisableAppLockDialog by remember { mutableStateOf(false) }
    var showChangeOwnPinDialog by remember { mutableStateOf(false) }
    var showUpdateRecoveryDialog by remember { mutableStateOf(false) }
    var showAllowWeakPrivilegedDialog by remember { mutableStateOf(false) }
    var patternSetupTargetUser by remember { mutableStateOf<com.example.data.model.UserEntity?>(null) }
    var patternSetupIsChange by remember { mutableStateOf(false) }
    var patternRemoveTargetUser by remember { mutableStateOf<com.example.data.model.UserEntity?>(null) }
    var recoveryRefreshTick by remember { mutableIntStateOf(0) }
    val hasRecoveryQuestions = remember(currentUser?.id, appLockEnabled, recoveryRefreshTick) {
        viewModel.hasRecoveryQuestions(currentUser?.id ?: "admin_user")
    }

    var savedBaseline by remember { mutableStateOf(initial) }
    var initializedFromStore by remember { mutableStateOf(false) }
    var isSavingLocally by remember { mutableStateOf(false) }
    var concurrentChangedFields by remember { mutableStateOf<List<String>>(emptyList()) }
    var settingsSaveError by remember { mutableStateOf<String?>(null) }

    var storeName by remember { mutableStateOf(initial.storeName) }
    var phone by remember { mutableStateOf(initial.phone) }
    var whatsapp by remember { mutableStateOf(initial.whatsapp) }
    var address by remember { mutableStateOf(initial.address) }
    var taxNumber by remember { mutableStateOf(initial.taxNumber) }
    var currencySymbol by remember { mutableStateOf(initial.currencySymbol) }
    var defaultCountryCode by remember { mutableStateOf(initial.defaultCountryCode) }
    var paymentReminderTemplate by remember { mutableStateOf(initial.whatsappPaymentReminderTemplate) }
    var showTax by remember { mutableStateOf(initial.showTax) }
    var defaultTaxPercent by remember { mutableStateOf(initial.defaultTaxPercent.toString()) }
    var allowSellingReservedStock by remember { mutableStateOf(initial.allowSellingReservedStock) }
    var printDraft by remember { mutableStateOf(PrintSettingsDraft.fromSettings(initial)) }

    val hasUnsavedStoreChanges = storeName != savedBaseline.storeName ||
        phone != savedBaseline.phone ||
        whatsapp != savedBaseline.whatsapp ||
        address != savedBaseline.address ||
        taxNumber != savedBaseline.taxNumber ||
        currencySymbol != savedBaseline.currencySymbol ||
        defaultCountryCode != savedBaseline.defaultCountryCode ||
        paymentReminderTemplate != savedBaseline.whatsappPaymentReminderTemplate ||
        showTax != savedBaseline.showTax ||
        defaultTaxPercent != savedBaseline.defaultTaxPercent.toString() ||
        allowSellingReservedStock != savedBaseline.allowSellingReservedStock

    val hasUnsavedPrintChanges = printDraft != PrintSettingsDraft.fromSettings(savedBaseline)

    LaunchedEffect(initial) {
        if (!initializedFromStore) {
            savedBaseline = initial
            storeName = initial.storeName
            phone = initial.phone
            whatsapp = initial.whatsapp
            address = initial.address
            taxNumber = initial.taxNumber
            currencySymbol = initial.currencySymbol
            defaultCountryCode = initial.defaultCountryCode
            paymentReminderTemplate = initial.whatsappPaymentReminderTemplate
            showTax = initial.showTax
            defaultTaxPercent = initial.defaultTaxPercent.toString()
            allowSellingReservedStock = initial.allowSellingReservedStock
            printDraft = PrintSettingsDraft.fromSettings(initial)
            initializedFromStore = true
            return@LaunchedEffect
        }

        if (initial == savedBaseline) return@LaunchedEffect

        val oldBaseline = savedBaseline
        val hadUnsaved = hasUnsavedStoreChanges || hasUnsavedPrintChanges
        if (!hadUnsaved || isSavingLocally) {
            savedBaseline = initial
            storeName = initial.storeName
            phone = initial.phone
            whatsapp = initial.whatsapp
            address = initial.address
            taxNumber = initial.taxNumber
            currencySymbol = initial.currencySymbol
            defaultCountryCode = initial.defaultCountryCode
            paymentReminderTemplate = initial.whatsappPaymentReminderTemplate
            showTax = initial.showTax
            defaultTaxPercent = initial.defaultTaxPercent.toString()
            allowSellingReservedStock = initial.allowSellingReservedStock
            printDraft = PrintSettingsDraft.fromSettings(initial)
            return@LaunchedEffect
        }

        // Preserve unsaved user edits while merging non-conflicting incoming updates
        val incomingDiffs = com.example.util.StoreSettingsValidator.computeDiffs(oldBaseline, initial)
        if (incomingDiffs.isNotEmpty()) {
            concurrentChangedFields = (concurrentChangedFields + incomingDiffs.map { it.labelAr }).distinct()
        }
        if (storeName == oldBaseline.storeName) storeName = initial.storeName
        if (phone == oldBaseline.phone) phone = initial.phone
        if (whatsapp == oldBaseline.whatsapp) whatsapp = initial.whatsapp
        if (address == oldBaseline.address) address = initial.address
        if (taxNumber == oldBaseline.taxNumber) taxNumber = initial.taxNumber
        if (currencySymbol == oldBaseline.currencySymbol) currencySymbol = initial.currencySymbol
        if (defaultCountryCode == oldBaseline.defaultCountryCode) defaultCountryCode = initial.defaultCountryCode
        if (paymentReminderTemplate == oldBaseline.whatsappPaymentReminderTemplate) {
            paymentReminderTemplate = initial.whatsappPaymentReminderTemplate
        }
        if (showTax == oldBaseline.showTax) showTax = initial.showTax
        if (defaultTaxPercent == oldBaseline.defaultTaxPercent.toString()) {
            defaultTaxPercent = initial.defaultTaxPercent.toString()
        }
        if (allowSellingReservedStock == oldBaseline.allowSellingReservedStock) {
            allowSellingReservedStock = initial.allowSellingReservedStock
        }
        val oldPrintBase = PrintSettingsDraft.fromSettings(oldBaseline)
        val newPrintBase = PrintSettingsDraft.fromSettings(initial)
        if (printDraft == oldPrintBase) {
            printDraft = newPrintBase
        }
        savedBaseline = initial
    }

    var showUnsavedStoreChangesDialog by remember { mutableStateOf(false) }
    var pendingBackAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val storeNameValidation = remember(storeName) {
        com.example.util.StoreSettingsValidator.validateStoreName(storeName)
    }
    val currencyValidation = remember(currencySymbol) {
        com.example.util.StoreSettingsValidator.validateCurrencySymbol(currencySymbol)
    }
    val taxPercentValidation = remember(defaultTaxPercent) {
        com.example.util.StoreSettingsValidator.validateTaxPercentInput(defaultTaxPercent)
    }
    val countryCodeValidation = remember(defaultCountryCode) {
        com.example.util.StoreSettingsValidator.validateCountryCode(defaultCountryCode)
    }
    val invoiceTitleValidation = remember(printDraft.invoiceTitle) {
        com.example.util.StoreSettingsValidator.validateInvoiceTitle(printDraft.invoiceTitle)
    }
    val invoicePrefixValidation = remember(printDraft.invoicePrefix) {
        com.example.util.StoreSettingsValidator.validateInvoicePrefix(printDraft.invoicePrefix)
    }
    val invoiceAccentValidation = remember(printDraft.invoicePaperSize, printDraft.invoiceAccentColor) {
        if (com.example.util.invoice.PaperSpec.fromCode(printDraft.invoicePaperSize).isThermal) {
            com.example.util.StoreSettingsValidator.FieldValidationResult(
                isValid = true,
                value = printDraft.invoiceAccentColor
            )
        } else {
            com.example.util.StoreSettingsValidator.validateAccentColor(printDraft.invoiceAccentColor)
        }
    }

    val isStoreFormValid = storeNameValidation.isValid &&
        currencyValidation.isValid &&
        taxPercentValidation.isValid &&
        countryCodeValidation.isValid

    val isPrintFormValid = invoiceTitleValidation.isValid &&
        invoicePrefixValidation.isValid &&
        invoiceAccentValidation.isValid

    val isSaveButtonEnabled = when (settingsPage) {
        SettingsPage.STORE -> isStoreFormValid
        SettingsPage.PRINT -> isPrintFormValid
        else -> isStoreFormValid && isPrintFormValid
    }

    fun saveStoreSettings(): Boolean {
        val firstError = listOfNotNull(
            storeNameValidation.errorMessage,
            currencyValidation.errorMessage,
            taxPercentValidation.errorMessage,
            countryCodeValidation.errorMessage,
            invoiceTitleValidation.errorMessage,
            invoicePrefixValidation.errorMessage,
            invoiceAccentValidation.errorMessage
        ).firstOrNull()
        if (firstError != null) {
            settingsSaveError = firstError
            viewModel.showMessage(firstError)
            return false
        }

        val cleanTemplate = paymentReminderTemplate.trim().ifBlank {
            com.example.data.model.StoreSettingsEntity.DEFAULT_WHATSAPP_PAYMENT_REMINDER_TEMPLATE
        }
        val baselineSnapshot = savedBaseline
        val withStore = baselineSnapshot.copy(
            storeName = storeNameValidation.value!!,
            phone = com.example.util.StoreSettingsValidator.stripDirectionalAndControlChars(phone).trim(),
            whatsapp = com.example.util.StoreSettingsValidator.stripDirectionalAndControlChars(whatsapp).trim(),
            defaultCountryCode = countryCodeValidation.normalizedWithPlus,
            whatsappPaymentReminderTemplate = cleanTemplate,
            address = com.example.util.StoreSettingsValidator.stripDirectionalAndControlChars(address).trim(),
            taxNumber = com.example.util.StoreSettingsValidator.stripDirectionalAndControlChars(taxNumber).trim(),
            currencySymbol = currencyValidation.value!!,
            showTax = showTax,
            defaultTaxPercent = taxPercentValidation.value!!,
            allowSellingReservedStock = allowSellingReservedStock
        )
        val updated = printDraft.applyDraftValuesTo(withStore)
        val fullValidation = com.example.util.StoreSettingsValidator.validateForSave(updated)
        if (fullValidation.isFailure) {
            val msg = fullValidation.exceptionOrNull()?.message ?: "يرجى مراجعة الحقول المدخلة"
            settingsSaveError = msg
            viewModel.showMessage(msg)
            return false
        }
        val cleanUpdated = fullValidation.getOrThrow()
        settingsSaveError = null
        isSavingLocally = true
        concurrentChangedFields = emptyList()
        storeName = cleanUpdated.storeName
        phone = cleanUpdated.phone
        whatsapp = cleanUpdated.whatsapp
        defaultCountryCode = cleanUpdated.defaultCountryCode
        paymentReminderTemplate = cleanUpdated.whatsappPaymentReminderTemplate
        address = cleanUpdated.address
        taxNumber = cleanUpdated.taxNumber
        currencySymbol = cleanUpdated.currencySymbol
        showTax = cleanUpdated.showTax
        defaultTaxPercent = cleanUpdated.defaultTaxPercent.toString()
        allowSellingReservedStock = cleanUpdated.allowSellingReservedStock
        printDraft = PrintSettingsDraft.fromSettings(cleanUpdated)
        savedBaseline = cleanUpdated
        viewModel.updateStoreSettings(
            settings = cleanUpdated,
            baseline = baselineSnapshot,
            onError = { err ->
                isSavingLocally = false
                settingsSaveError = err
            },
            onSuccess = {
                isSavingLocally = false
            }
        )
        return true
    }

    fun resetStoreFieldsToInitial() {
        storeName = savedBaseline.storeName
        phone = savedBaseline.phone
        whatsapp = savedBaseline.whatsapp
        address = savedBaseline.address
        taxNumber = savedBaseline.taxNumber
        currencySymbol = savedBaseline.currencySymbol
        defaultCountryCode = savedBaseline.defaultCountryCode
        paymentReminderTemplate = savedBaseline.whatsappPaymentReminderTemplate
        showTax = savedBaseline.showTax
        defaultTaxPercent = savedBaseline.defaultTaxPercent.toString()
        allowSellingReservedStock = savedBaseline.allowSellingReservedStock
        printDraft = PrintSettingsDraft.fromSettings(savedBaseline)
        settingsSaveError = null
        concurrentChangedFields = emptyList()
    }

    fun handleBackNavigation() {
        if ((settingsPage == SettingsPage.STORE && hasUnsavedStoreChanges) ||
            (settingsPage == SettingsPage.PRINT && hasUnsavedPrintChanges)
        ) {
            pendingBackAction = { settingsPage = SettingsPage.HUB }
            showUnsavedStoreChangesDialog = true
        } else if (settingsPage != SettingsPage.HUB) {
            settingsPage = SettingsPage.HUB
        } else if (hasUnsavedStoreChanges || hasUnsavedPrintChanges) {
            pendingBackAction = { onBack() }
            showUnsavedStoreChangesDialog = true
        } else {
            onBack()
        }
    }

    BackHandler {
        handleBackNavigation()
    }

    val canEditSettings = currentUser == null || currentUser?.hasPermission(Permissions.SETTINGS_EDIT) == true
    val canManageUsers = currentUser == null || currentUser?.hasPermission(Permissions.USERS_MANAGE) == true
    val canBackup = currentUser == null || currentUser?.hasPermission(Permissions.BACKUP_RESTORE) == true
    val canWipe = currentUser == null || currentUser?.hasPermission(Permissions.DATA_WIPE) == true

    if (!canEditSettings && (settingsPage == SettingsPage.STORE || settingsPage == SettingsPage.PRINT || settingsPage == SettingsPage.CLOUD)) {
        settingsPage = SettingsPage.HUB
    }

    val widthClass = rememberWidthClass()
    val isWide = widthClass != WidthClass.COMPACT

    val hubCards = remember(canEditSettings, canManageUsers, canBackup, canWipe) {
        buildList {
            if (canEditSettings) {
                add(
                    SettingsHubItem(
                        title = "بيانات المتجر الأساسية",
                        description = "بيانات المتجر والعملة والضرائب والمظهر",
                        icon = Icons.Default.Storefront,
                        tint = Color(0xFF1D4ED8),
                        testTag = "settings_card_store",
                        onClick = { settingsPage = SettingsPage.STORE }
                    )
                )
                add(
                    SettingsHubItem(
                        title = "إعدادات الطباعة والفواتير",
                        description = "مقاس الفاتورة والشعار والـ QR والشروط",
                        icon = Icons.Default.Print,
                        tint = Color(0xFF0E7490),
                        testTag = "settings_card_print",
                        onClick = { settingsPage = SettingsPage.PRINT }
                    )
                )
            }
            add(
                SettingsHubItem(
                    title = "الأمان والخصوصية",
                    description = "كلمة المرور والبصمة والنقش",
                    icon = Icons.Default.Security,
                    tint = Color(0xFF047857),
                    testTag = "settings_card_security",
                    onClick = { settingsPage = SettingsPage.SECURITY }
                )
            )
            if (canManageUsers) {
                add(
                    SettingsHubItem(
                        title = "المستخدمون والموظفون",
                        description = "إدارة الموظفين والصلاحيات",
                        icon = Icons.Default.ManageAccounts,
                        tint = Color(0xFF6D28D9),
                        testTag = "settings_card_users",
                        secondaryTag = "settings_manage_users_card",
                        onClick = { onNavigateToUsers() }
                    )
                )
            }
            if (canBackup || canWipe) {
                add(
                    SettingsHubItem(
                        title = "إدارة البيانات والنسخ الاحتياطي",
                        description = "النسخ الاحتياطي وتصفير البرنامج",
                        icon = Icons.Default.Storage,
                        tint = Color(0xFFC2410C),
                        testTag = "settings_card_data",
                        onClick = { settingsPage = SettingsPage.DATA }
                    )
                )
            }
            if (canEditSettings) {
                add(
                    SettingsHubItem(
                        title = "الحساب والمزامنة",
                        description = "ربط حساب Google والمتجر السحابي والأجهزة",
                        icon = Icons.Default.CloudSync,
                        tint = Color(0xFF0284C7),
                        testTag = "settings_card_cloud",
                        onClick = { settingsPage = SettingsPage.CLOUD }
                    )
                )
            }
            add(
                SettingsHubItem(
                    title = "الوسائط والصور",
                    description = "صور المنتجات ومستندات المشتريات والنسخ المنفصل",
                    icon = Icons.Default.PhotoLibrary,
                    tint = Color(0xFF0F766E),
                    testTag = "settings_card_media",
                    onClick = { settingsPage = SettingsPage.MEDIA }
                )
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val titleText = when (settingsPage) {
                        SettingsPage.HUB -> "إعدادات المتجر والفواتير"
                        SettingsPage.STORE -> "بيانات المتجر الأساسية"
                        SettingsPage.PRINT -> "إعدادات الطباعة والفواتير"
                        SettingsPage.SECURITY -> "الأمان والخصوصية"
                        SettingsPage.DATA -> "إدارة البيانات والنسخ الاحتياطي"
                        SettingsPage.CLOUD -> "الحساب والمزامنة"
                        SettingsPage.MEDIA -> "الوسائط والصور"
                    }
                    Text(titleText, fontWeight = FontWeight.Bold)
                },
                navigationIcon = {
                    IconButton(
                        onClick = { handleBackNavigation() }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        },
        bottomBar = {
            if (canEditSettings && (settingsPage == SettingsPage.STORE || settingsPage == SettingsPage.PRINT)) {
                Surface(tonalElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
                    Box(modifier = Modifier.padding(16.dp)) {
                        Button(
                            onClick = { saveStoreSettings() },
                            enabled = isSaveButtonEnabled,
                            modifier = Modifier.fillMaxWidth().testTag("save_settings_button")
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("حفظ التغييرات")
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = if (settingsPage == SettingsPage.PRINT && isWide) 1100.dp else 720.dp)
                    .fillMaxWidth()
            ) {
                when (settingsPage) {
                    SettingsPage.HUB -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("settings_hub")
                        ) {
                            LazyColumn(
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("settings_screen")
                            ) {
                                if (isWide) {
                                    items(hubCards.chunked(2)) { pair ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                                        ) {
                                            Box(modifier = Modifier.weight(1f)) {
                                                SettingsHubCardView(pair[0])
                                            }
                                            if (pair.size > 1) {
                                                Box(modifier = Modifier.weight(1f)) {
                                                    SettingsHubCardView(pair[1])
                                                }
                                            } else {
                                                Spacer(modifier = Modifier.weight(1f))
                                            }
                                        }
                                    }
                                } else {
                                    items(hubCards) { cardItem ->
                                        SettingsHubCardView(cardItem)
                                    }
                                }
                            }
                        }
                    }

                    SettingsPage.STORE -> {
                        LazyColumn(
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("settings_screen")
                        ) {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("settings_back_row")
                                        .clickable { handleBackNavigation() }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(onClick = { handleBackNavigation() }) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع للإعدادات")
                                    }
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "بيانات المتجر الأساسية",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                            }

                            if (phone.isBlank() || whatsapp.isBlank()) {
                                item {
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth().testTag("missing_contact_info_banner")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                Icons.Default.Info,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Text(
                                                text = "يرجى إدخال رقم الهاتف ورقم الواتساب الخاص بالمتجر ليظهرا للعملاء على الفواتير المطبوعة والمشاركة.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                }
                            }

                            if (concurrentChangedFields.isNotEmpty()) {
                                item {
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF7ED)),
                                        border = BorderStroke(1.dp, Color(0xFFF59E0B)),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("concurrent_settings_changed_banner")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Sync,
                                                contentDescription = null,
                                                tint = Color(0xFFD97706)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "تم تحديث بعض الإعدادات من مصدر آخر أثناء التعديل",
                                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                                    color = Color(0xFF92400E)
                                                )
                                                Text(
                                                    text = "تم الاحتفاظ بتعديلاتك غير المحفوظة. الحقول المحدّثة: ${concurrentChangedFields.joinToString("، ")}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = Color(0xFF78350F)
                                                )
                                            }
                                            IconButton(onClick = { concurrentChangedFields = emptyList() }) {
                                                Icon(
                                                    Icons.Default.Close,
                                                    contentDescription = "إخفاء التنبيه",
                                                    tint = Color(0xFF92400E)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (settingsSaveError != null) {
                                item {
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth().testTag("settings_save_error_banner")
                                    ) {
                                        Text(
                                            text = settingsSaveError!!,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.padding(12.dp)
                                        )
                                    }
                                }
                            }

                            item {
                                Text(
                                    "بيانات المتجر الأساسية",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                            }

                            item {
                                OutlinedTextField(
                                    value = storeName,
                                    onValueChange = {
                                        storeName = it
                                        settingsSaveError = null
                                    },
                                    label = { Text("اسم المتجر أو المؤسسة *") },
                                    isError = !storeNameValidation.isValid,
                                    supportingText = {
                                        if (!storeNameValidation.isValid) {
                                            Text(
                                                text = storeNameValidation.errorMessage ?: "اسم المتجر غير صالح",
                                                color = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.testTag("store_name_error")
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("store_name_input"),
                                    singleLine = true
                                )
                            }

                            item {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = phone,
                                        onValueChange = { phone = it },
                                        label = { Text("رقم الهاتف *") },
                                        placeholder = { Text("أدخل رقم هاتف المتجر") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                        modifier = Modifier.weight(1f).testTag("store_phone_input"),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = whatsapp,
                                        onValueChange = { whatsapp = it },
                                        label = { Text("رقم الواتساب *") },
                                        placeholder = { Text("أدخل رقم واتساب المتجر") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                        modifier = Modifier.weight(1f).testTag("store_whatsapp_input"),
                                        singleLine = true
                                    )
                                }
                            }

                            item {
                                OutlinedTextField(
                                    value = defaultCountryCode,
                                    onValueChange = { defaultCountryCode = it },
                                    label = { Text("كود الدولة الافتراضي لرقم الهاتف (واتساب) *") },
                                    placeholder = { Text("مثال: +20 لمصر، +966 للسعودية") },
                                    isError = !countryCodeValidation.isValid,
                                    supportingText = {
                                        if (!countryCodeValidation.isValid) {
                                            Text(
                                                text = countryCodeValidation.errorMessage ?: "كود الدولة غير صالح (مثال: +20)",
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        } else {
                                            Text("يُستخدم تلقائياً عند فتح واتساب للعملاء والموردين والطلبات والفواتير (مثال: +20)")
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Default.Public, contentDescription = null) },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                    modifier = Modifier.fillMaxWidth().testTag("default_country_code_input"),
                                    singleLine = true
                                )
                                val phoneRecomputeProgress by viewModel.customerPhoneRecomputeProgress.collectAsState()
                                phoneRecomputeProgress?.let { (processed, total) ->
                                    Spacer(Modifier.height(8.dp))
                                    Card(
                                        colors = CardDefaults.cardColors(
                                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                                        ),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth().testTag("phone_recompute_progress_card")
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = if (total > 0) {
                                                    "جاري تحديث فهرس أرقام هواتف العملاء ($processed / $total)..."
                                                } else {
                                                    "جاري تحديث فهرس أرقام هواتف العملاء..."
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer
                                            )
                                            if (total > 0) {
                                                LinearProgressIndicator(
                                                    progress = { (processed.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            } else {
                                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                            }
                                        }
                                    }
                                }
                            }

                            item {
                                var preferredWhatsApp by remember {
                                    mutableStateOf(com.example.util.WhatsAppLauncher.getPreference(context))
                                }
                                val installedWhatsApp = remember(context) {
                                    com.example.util.WhatsAppLauncher.getInstalledApps(context)
                                }
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth().testTag("whatsapp_preference_card")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Chat,
                                                contentDescription = null,
                                                tint = Color(0xFF1B5E20)
                                            )
                                            Column {
                                                Text(
                                                    text = "تطبيق واتساب المفضّل",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                Text(
                                                    text = "إعداد خاص بهذا الجهاز فقط (لا يُزامن مع الأجهزة الأخرى)",
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (installedWhatsApp.hasWhatsApp) Color(0xFFE8F5E9) else Color(0xFFF5F5F5)
                                            ) {
                                                Text(
                                                    text = if (installedWhatsApp.hasWhatsApp) "واتساب: مثبّت" else "واتساب: غير مثبّت",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = if (installedWhatsApp.hasWhatsApp) Color(0xFF1B5E20) else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (installedWhatsApp.hasBusiness) Color(0xFFE8F5E9) else Color(0xFFF5F5F5)
                                            ) {
                                                Text(
                                                    text = if (installedWhatsApp.hasBusiness) "واتساب للأعمال: مثبّت" else "واتساب للأعمال: غير مثبّت",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = if (installedWhatsApp.hasBusiness) Color(0xFF1B5E20) else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                        }

                                        com.example.util.WhatsAppLauncher.WhatsAppPreference.entries.forEach { option ->
                                            val tag = when (option) {
                                                com.example.util.WhatsAppLauncher.WhatsAppPreference.ASK_EVERY_TIME -> "whatsapp_pref_ask"
                                                com.example.util.WhatsAppLauncher.WhatsAppPreference.WHATSAPP -> "whatsapp_pref_whatsapp"
                                                com.example.util.WhatsAppLauncher.WhatsAppPreference.WHATSAPP_BUSINESS -> "whatsapp_pref_business"
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        preferredWhatsApp = option
                                                        com.example.util.WhatsAppLauncher.setPreference(context, option)
                                                    }
                                                    .padding(vertical = 2.dp)
                                                    .testTag(tag),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                RadioButton(
                                                    selected = preferredWhatsApp == option,
                                                    onClick = {
                                                        preferredWhatsApp = option
                                                        com.example.util.WhatsAppLauncher.setPreference(context, option)
                                                    }
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    text = option.labelAr,
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                            }
                                        }

                                        Text(
                                            text = com.example.util.WhatsAppLauncher.DUAL_APPS_NOTE_AR,
                                            fontSize = 11.sp,
                                            lineHeight = 16.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            item {
                                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    OutlinedTextField(
                                        value = paymentReminderTemplate,
                                        onValueChange = { paymentReminderTemplate = it },
                                        label = { Text("قالب رسالة تذكير الدفع (واتساب)") },
                                        supportingText = {
                                            Text("المتغيرات المتاحة: {الاسم}، {المبلغ}، {العملة}، {المتجر}، {أقدم_فاتورة}")
                                        },
                                        minLines = 3,
                                        maxLines = 5,
                                        modifier = Modifier.fillMaxWidth().testTag("whatsapp_payment_reminder_template_input")
                                    )
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        TextButton(
                                            onClick = {
                                                paymentReminderTemplate = com.example.data.model.StoreSettingsEntity.DEFAULT_WHATSAPP_PAYMENT_REMINDER_TEMPLATE
                                            },
                                            modifier = Modifier.testTag("reset_payment_reminder_template_btn")
                                        ) {
                                            Text("استعادة الافتراضي")
                                        }
                                    }
                                }
                            }

                            item {
                                OutlinedTextField(
                                    value = address,
                                    onValueChange = { address = it },
                                    label = { Text("عنوان المتجر والفرع") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                            }

                            item {
                                OutlinedTextField(
                                    value = taxNumber,
                                    onValueChange = { taxNumber = it },
                                    label = { Text("الرقم الضريبي أو السجل التجاري") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                            }

                            item {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                Text("العملة والضرائب", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                            }

                            item {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = currencySymbol,
                                        onValueChange = {
                                            currencySymbol = it
                                            settingsSaveError = null
                                        },
                                        label = { Text("رمز العملة الافتراضية *") },
                                        isError = !currencyValidation.isValid,
                                        supportingText = {
                                            if (!currencyValidation.isValid) {
                                                Text(
                                                    text = currencyValidation.errorMessage ?: "رمز العملة غير صالح",
                                                    color = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.testTag("currency_symbol_error")
                                                )
                                            }
                                        },
                                        modifier = Modifier.weight(1f).testTag("currency_symbol_input"),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = defaultTaxPercent,
                                        onValueChange = {
                                            defaultTaxPercent = it
                                            settingsSaveError = null
                                        },
                                        label = { Text("نسبة الضريبة % (0-100)") },
                                        isError = !taxPercentValidation.isValid,
                                        supportingText = {
                                            if (!taxPercentValidation.isValid) {
                                                Text(
                                                    text = taxPercentValidation.errorMessage ?: "نسبة الضريبة غير صالحة",
                                                    color = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.testTag("tax_percent_error")
                                                )
                                            }
                                        },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        modifier = Modifier.weight(1f).testTag("tax_percent_input"),
                                        singleLine = true
                                    )
                                }
                            }

                            item {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("تطبيق ضريبة القيمة المضافة تلقائياً على المبيعات:")
                                    Switch(
                                        checked = showTax,
                                        onCheckedChange = { showTax = it }
                                    )
                                }
                            }

                            if (currentUser == null || currentUser?.role == UserRole.ADMIN.name) {
                                item {
                                    Card(
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                                Text(
                                                    text = "السماح ببيع المخزون المحجوز للأوردرات",
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Text(
                                                    text = "عند الإيقاف يُمنع بيع الكميات المحجوزة للأوردرات المفتوحة (جديد/قيد التجهيز/تم الشحن). عند التفعيل يُسمح بالبيع ويُسجّل في سجل التدقيق.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Switch(
                                                checked = allowSellingReservedStock,
                                                onCheckedChange = { allowSellingReservedStock = it },
                                                modifier = Modifier.testTag("setting_allow_selling_reserved_stock")
                                            )
                                        }
                                    }
                                }
                            }

                            // قسم المظهر والأداء
                            item {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                Text(
                                    text = "المظهر والأداء",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    modifier = Modifier.testTag("settings_appearance_section_header")
                                )
                            }

                            item {
                                Card(
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                    modifier = Modifier.fillMaxWidth().testTag("high_refresh_rate_card")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                            Text(
                                                text = "أعلى معدل تحديث للشاشة (أسلس، يستهلك بطارية أكثر)",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                            val currentRateText = (currentDisplayMode?.refreshRate?.roundToInt() ?: 60).toString()
                                            val subtitleText = if (isOnly60Hz) {
                                                "الشاشة تدعم 60 هرتز فقط"
                                            } else {
                                                val ratesStr = supportedRates.joinToString("، ") { "$it هرتز" }
                                                "معدل الشاشة الحالي: $currentRateText هرتز — المدعوم: $ratesStr"
                                            }
                                            Text(
                                                text = subtitleText,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = if (isOnly60Hz) false else highRefreshRate,
                                            enabled = !isOnly60Hz,
                                            onCheckedChange = { isChecked ->
                                                highRefreshRate = isChecked
                                                DisplayRefreshRateHelper.setHighRefreshRateEnabled(context, isChecked)
                                                activity?.let { applyPreferredRefreshRate(it, isChecked) }
                                            },
                                            modifier = Modifier.testTag("high_refresh_rate_switch")
                                        )
                                    }
                                }
                            }

                            // بطاقة تشخيص الأداء (JankStats)
                            item {
                                val perfEnabled by com.example.util.PerfDiagnostics.enabledState.collectAsStateWithLifecycle()
                                val perfStatsMap by com.example.util.PerfDiagnostics.statsFlow.collectAsStateWithLifecycle()
                                var showPerfReportDialog by remember { mutableStateOf(false) }

                                Card(
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                    modifier = Modifier.fillMaxWidth().testTag("perf_diagnostics_card")
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                                Text(
                                                    text = "تشخيص الأداء",
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(
                                                    text = "قياس سلاسة الإطارات والجنك لكل شاشة محلياً (لا يجمع أي بيانات عملاء أو أسعار)",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Switch(
                                                checked = perfEnabled,
                                                onCheckedChange = { isChecked ->
                                                    com.example.util.PerfDiagnostics.setEnabled(context, isChecked)
                                                    activity?.let { com.example.util.PerfDiagnostics.attachToActivity(it) }
                                                },
                                                modifier = Modifier.testTag("perf_diagnostics_switch")
                                            )
                                        }

                                        OutlinedButton(
                                            onClick = { showPerfReportDialog = true },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("perf_diagnostics_report_button")
                                        ) {
                                            Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("عرض تقرير الأداء")
                                        }
                                    }
                                }

                                if (showPerfReportDialog) {
                                    val statsList = remember(perfStatsMap) {
                                        perfStatsMap.values.sortedByDescending { it.totalFrames }
                                    }
                                    AlertDialog(
                                        onDismissRequest = { showPerfReportDialog = false },
                                        modifier = Modifier.testTag("perf_diagnostics_report_dialog"),
                                        title = {
                                            Text("تقرير تشخيص الأداء", fontWeight = FontWeight.Bold)
                                        },
                                        text = {
                                            Column(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(
                                                    text = "الإطارات البطيئة هي التي تستغرق أكثر من 1.5× من زمن الإطار المتوقع للشاشة.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                if (statsList.isEmpty()) {
                                                    Surface(
                                                        shape = RoundedCornerShape(8.dp),
                                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                                        modifier = Modifier.fillMaxWidth()
                                                    ) {
                                                        Text(
                                                            text = "لا توجد قراءات مسجلة حتى الآن. فعّل تشخيص الأداء وتنقل بين الشاشات.",
                                                            style = MaterialTheme.typography.bodySmall,
                                                            modifier = Modifier.padding(12.dp)
                                                        )
                                                    }
                                                } else {
                                                    // Table Header
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .background(
                                                                MaterialTheme.colorScheme.surfaceVariant,
                                                                RoundedCornerShape(6.dp)
                                                            )
                                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Text("الشاشة", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(1.4f))
                                                        Text("الإطارات", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(0.9f))
                                                        Text("البطيئة", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(1f))
                                                        Text("المتوسط", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(0.9f))
                                                        Text("الأسوأ", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(0.9f))
                                                    }
                                                    statsList.forEach { row ->
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                                            horizontalArrangement = Arrangement.SpaceBetween,
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Text(row.screenName, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1.4f))
                                                            Text("${row.totalFrames}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.9f))
                                                            Text(
                                                                text = String.format(java.util.Locale.US, "%d (%.0f%%)", row.slowFrames, row.slowPercent),
                                                                style = MaterialTheme.typography.bodySmall,
                                                                color = if (row.slowFrames > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                                                modifier = Modifier.weight(1f)
                                                            )
                                                            Text(String.format(java.util.Locale.US, "%.1f ms", row.avgFrameMs), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.9f))
                                                            Text(String.format(java.util.Locale.US, "%.1f ms", row.worstFrameMs), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.9f))
                                                        }
                                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                                                    }
                                                }

                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    OutlinedButton(
                                                        onClick = {
                                                            val reportText = com.example.util.PerfDiagnostics.formatReportText()
                                                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                                            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("تقرير الأداء", reportText))
                                                            viewModel.showMessage("تم نسخ تقرير الأداء")
                                                        },
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .testTag("perf_report_copy_button")
                                                    ) {
                                                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text("نسخ التقرير")
                                                    }
                                                    Button(
                                                        onClick = {
                                                            val reportText = com.example.util.PerfDiagnostics.formatReportText()
                                                            val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                                                type = "text/plain"
                                                                putExtra(android.content.Intent.EXTRA_SUBJECT, "تقرير تشخيص الأداء — متجري")
                                                                putExtra(android.content.Intent.EXTRA_TEXT, reportText)
                                                                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                                            }
                                                            try {
                                                                context.startActivity(
                                                                    android.content.Intent.createChooser(sendIntent, "مشاركة تقرير الأداء")
                                                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                                                )
                                                            } catch (_: Throwable) {
                                                            }
                                                        },
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .testTag("perf_report_share_button")
                                                    ) {
                                                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text("مشاركة")
                                                    }
                                                }
                                            }
                                        },
                                        confirmButton = {
                                            TextButton(
                                                onClick = { showPerfReportDialog = false },
                                                modifier = Modifier.testTag("perf_report_close_button")
                                            ) {
                                                Text("إغلاق")
                                            }
                                        },
                                        dismissButton = {
                                            if (statsList.isNotEmpty()) {
                                                TextButton(
                                                    onClick = { com.example.util.PerfDiagnostics.resetStats() },
                                                    modifier = Modifier.testTag("perf_report_reset_button")
                                                ) {
                                                    Text("تصفير")
                                                }
                                            }
                                        }
                                    )
                                }
                            }

                            // بطاقة سجل أخطاء التطبيق المحلي (للمدير أو من لديه صلاحية الإعدادات فقط)
                            if (com.example.util.LocalCrashLogger.canAccessCrashLogs(currentUser)) {
                                item {
                                    var crashEntries by remember {
                                        mutableStateOf(com.example.util.LocalCrashLogger.getCrashes(context))
                                    }
                                    var showCrashLogDialog by remember { mutableStateOf(false) }
                                    var crashLogPinVerified by remember(currentUser?.id, appLockEnabled) {
                                        mutableStateOf(!appLockEnabled)
                                    }
                                    var pendingCrashAction by remember { mutableStateOf<(() -> Unit)?>(null) }
                                    var reauthPinInput by remember { mutableStateOf("") }
                                    var reauthPinError by remember { mutableStateOf<String?>(null) }

                                    fun runWithCrashLogAuth(action: () -> Unit) {
                                        if (!appLockEnabled || crashLogPinVerified) {
                                            action()
                                        } else {
                                            reauthPinInput = ""
                                            reauthPinError = null
                                            pendingCrashAction = action
                                        }
                                    }

                                    fun shareCrashLog() {
                                        try {
                                            val file = com.example.util.LocalCrashLogger.exportReportToShareFile(context)
                                            val uri = androidx.core.content.FileProvider.getUriForFile(
                                                context,
                                                "${context.packageName}.fileprovider",
                                                file
                                            )
                                            val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(android.content.Intent.EXTRA_SUBJECT, "سجل أخطاء تطبيق متجري")
                                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                                putExtra(
                                                    android.content.Intent.EXTRA_TEXT,
                                                    com.example.util.LocalCrashLogger.formatExportReport(context, crashEntries)
                                                )
                                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            context.startActivity(
                                                android.content.Intent.createChooser(sendIntent, "تصدير ومشاركة سجل الأخطاء")
                                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        } catch (_: Throwable) {
                                            val reportText = com.example.util.LocalCrashLogger.formatExportReport(context, crashEntries)
                                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("سجل أخطاء متجري", reportText))
                                            viewModel.showMessage("تم نسخ سجل الأخطاء إلى الحافظة")
                                        }
                                    }

                                    Card(
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("local_crash_log_card")
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                                    Text(
                                                        text = "سجل أخطاء التطبيق المحلي",
                                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                                        color = MaterialTheme.colorScheme.onSurface
                                                    )
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(
                                                        text = "يحفظ آخر 50 خطأ غير معالج أو أخطاء المزامنة والنسخ محلياً فقط بدون أي بيانات مالية أو شخصية",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                Surface(
                                                    shape = RoundedCornerShape(10.dp),
                                                    color = if (crashEntries.isEmpty())
                                                        MaterialTheme.colorScheme.secondaryContainer
                                                    else
                                                        MaterialTheme.colorScheme.errorContainer
                                                ) {
                                                    Text(
                                                        text = "${crashEntries.size} / ${com.example.util.LocalCrashLogger.MAX_ENTRIES}",
                                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                        color = if (crashEntries.isEmpty())
                                                            MaterialTheme.colorScheme.onSecondaryContainer
                                                        else
                                                            MaterialTheme.colorScheme.onErrorContainer,
                                                        modifier = Modifier
                                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                                            .testTag("local_crash_log_count_badge")
                                                    )
                                                }
                                            }

                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                OutlinedButton(
                                                    onClick = {
                                                        runWithCrashLogAuth {
                                                            crashEntries = com.example.util.LocalCrashLogger.getCrashes(context)
                                                            showCrashLogDialog = true
                                                        }
                                                    },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .heightIn(min = 48.dp)
                                                        .testTag("view_crash_log_button")
                                                ) {
                                                    Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("عرض السجل")
                                                }
                                                Button(
                                                    onClick = {
                                                        runWithCrashLogAuth {
                                                            crashEntries = com.example.util.LocalCrashLogger.getCrashes(context)
                                                            shareCrashLog()
                                                        }
                                                    },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .heightIn(min = 48.dp)
                                                        .testTag("export_crash_log_button")
                                                ) {
                                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("تصدير/مشاركة السجل")
                                                }
                                            }
                                        }
                                    }

                                    if (pendingCrashAction != null) {
                                        AlertDialog(
                                            onDismissRequest = {
                                                pendingCrashAction = null
                                                reauthPinInput = ""
                                                reauthPinError = null
                                            },
                                            modifier = Modifier.testTag("crash_log_pin_reverify_dialog"),
                                            title = { Text("تأكيد الهوية", fontWeight = FontWeight.Bold) },
                                            text = {
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Text(
                                                        text = "أدخل الرقم السري (PIN) للمتابعة والوصول إلى سجل الأخطاء المحلي.",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                    OutlinedTextField(
                                                        value = reauthPinInput,
                                                        onValueChange = {
                                                            reauthPinInput = it.filter { ch -> ch.isDigit() }.take(12)
                                                            reauthPinError = null
                                                        },
                                                        label = { Text("الرقم السري (PIN)") },
                                                        visualTransformation = PasswordVisualTransformation(),
                                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                                        singleLine = true,
                                                        isError = reauthPinError != null,
                                                        supportingText = reauthPinError?.let { err -> { Text(err) } },
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .testTag("crash_log_pin_input")
                                                    )
                                                }
                                            },
                                            confirmButton = {
                                                Button(
                                                    onClick = {
                                                        val ok = com.example.util.LocalCrashLogger.verifyCrashLogReauthPin(
                                                            enteredPin = reauthPinInput,
                                                            currentUser = currentUser,
                                                            allUsers = allUsers
                                                        )
                                                        if (ok) {
                                                            crashLogPinVerified = true
                                                            val action = pendingCrashAction
                                                            pendingCrashAction = null
                                                            reauthPinInput = ""
                                                            reauthPinError = null
                                                            action?.invoke()
                                                        } else {
                                                            reauthPinError = "الرقم السري غير صحيح"
                                                        }
                                                    },
                                                    modifier = Modifier.testTag("crash_log_pin_confirm_button")
                                                ) {
                                                    Text("تأكيد")
                                                }
                                            },
                                            dismissButton = {
                                                TextButton(
                                                    onClick = {
                                                        pendingCrashAction = null
                                                        reauthPinInput = ""
                                                        reauthPinError = null
                                                    }
                                                ) {
                                                    Text("إلغاء")
                                                }
                                            }
                                        )
                                    }

                                    if (showCrashLogDialog) {
                                        val crashDateFormat = remember {
                                            java.text.SimpleDateFormat("yyyy/MM/dd hh:mm:ss a", java.util.Locale.US)
                                        }
                                        var expandedCrashId by remember { mutableStateOf<String?>(null) }

                                        AlertDialog(
                                            onDismissRequest = { showCrashLogDialog = false },
                                            modifier = Modifier.testTag("local_crash_log_dialog"),
                                            title = {
                                                Text(
                                                    text = "سجل الأخطاء المحلي (${crashEntries.size})",
                                                    fontWeight = FontWeight.Bold
                                                )
                                            },
                                            text = {
                                                Column(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Text(
                                                        text = "يعرض الوقت ونوع الخطأ والشاشة وإصدار التطبيق وتتبع المكدس بعد تنقيته من أي بيانات حساسة.",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                    if (crashEntries.isEmpty()) {
                                                        Surface(
                                                            shape = RoundedCornerShape(8.dp),
                                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                                            modifier = Modifier.fillMaxWidth()
                                                        ) {
                                                            Text(
                                                                text = "لا توجد أخطاء مسجلة حتى الآن.",
                                                                style = MaterialTheme.typography.bodySmall,
                                                                modifier = Modifier.padding(12.dp)
                                                            )
                                                        }
                                                    } else {
                                                        LazyColumn(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .heightIn(max = 320.dp),
                                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                                        ) {
                                                            items(crashEntries, key = { it.id }) { entry ->
                                                                val isExpanded = expandedCrashId == entry.id
                                                                val sourceLabel = if (entry.source == com.example.util.CrashLogEntry.SOURCE_WORKER) "مهمة خلفية" else "خطأ غير معالج"
                                                                val screenLabel = entry.screenName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                                                                val androidLabel = buildString {
                                                                    append("Android ")
                                                                    if (entry.androidRelease.isNotBlank()) append("${entry.androidRelease} ")
                                                                    append("(SDK ${entry.androidSdk})")
                                                                }
                                                                Surface(
                                                                    shape = RoundedCornerShape(10.dp),
                                                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                                                    modifier = Modifier
                                                                        .fillMaxWidth()
                                                                        .clickable {
                                                                            expandedCrashId = if (isExpanded) null else entry.id
                                                                        }
                                                                ) {
                                                                    Column(
                                                                        modifier = Modifier.padding(10.dp),
                                                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                                                    ) {
                                                                        Text(
                                                                            text = "${entry.exceptionType.substringAfterLast('.')} • $sourceLabel",
                                                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                                                            color = MaterialTheme.colorScheme.error
                                                                        )
                                                                        Text(
                                                                            text = "${crashDateFormat.format(java.util.Date(entry.timestampMillis))} • v${entry.appVersionName} (${entry.appVersionCode})$screenLabel • $androidLabel",
                                                                            style = MaterialTheme.typography.labelSmall,
                                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                                        )
                                                                        if (entry.message.isNotBlank()) {
                                                                            Text(
                                                                                text = entry.message,
                                                                                style = MaterialTheme.typography.bodySmall,
                                                                                maxLines = if (isExpanded) 10 else 2
                                                                            )
                                                                        }
                                                                        if (isExpanded) {
                                                                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                                                            Text(
                                                                                text = entry.stackTrace,
                                                                                style = MaterialTheme.typography.labelSmall,
                                                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                                                            )
                                                                        } else {
                                                                            Text(
                                                                                text = "اضغط لعرض تتبع الخطأ (Stack Trace)",
                                                                                style = MaterialTheme.typography.labelSmall,
                                                                                color = MaterialTheme.colorScheme.primary
                                                                            )
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            },
                                            confirmButton = {
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    TextButton(
                                                        onClick = { shareCrashLog() },
                                                        modifier = Modifier.testTag("crash_log_dialog_export_button")
                                                    ) {
                                                        Text("تصدير/مشاركة السجل", fontWeight = FontWeight.Bold)
                                                    }
                                                    TextButton(
                                                        onClick = { showCrashLogDialog = false },
                                                        modifier = Modifier.testTag("crash_log_dialog_close_button")
                                                    ) {
                                                        Text("إغلاق")
                                                    }
                                                }
                                            },
                                            dismissButton = {
                                                if (crashEntries.isNotEmpty()) {
                                                    TextButton(
                                                        onClick = {
                                                            com.example.util.LocalCrashLogger.clearCrashes(context)
                                                            crashEntries = emptyList()
                                                            viewModel.showMessage("تم مسح سجل الأخطاء المحلي")
                                                        },
                                                        modifier = Modifier.testTag("crash_log_dialog_clear_button")
                                                    ) {
                                                        Text("مسح السجل", color = MaterialTheme.colorScheme.error)
                                                    }
                                                }
                                            }
                                        )
                                    }
                                }
                            }

                            // قسم الكاشير والباركود
                            item {
                                val posPrefs by com.example.util.scan.PosPrefs.state.collectAsStateWithLifecycle()
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                Text(
                                    text = "الكاشير",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    modifier = Modifier.testTag("settings_pos_cashier_section_header")
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Card(
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                    modifier = Modifier.fillMaxWidth().testTag("settings_pos_cashier_card")
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                                Text(
                                                    text = "تفعيل ماسح الباركود الخارجي (USB / بلوتوث)",
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                            Switch(
                                                checked = posPrefs.externalScannerEnabled,
                                                onCheckedChange = { isChecked ->
                                                    com.example.util.scan.PosPrefs.setExternalScannerEnabled(context, isChecked)
                                                },
                                                modifier = Modifier.testTag("pos_external_scanner_switch")
                                            )
                                        }

                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                                Text(
                                                    text = "صوت التنبيه عند مسح الباركود",
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                            Switch(
                                                checked = posPrefs.scannerSoundEnabled,
                                                onCheckedChange = { isChecked ->
                                                    com.example.util.scan.PosPrefs.setScannerSoundEnabled(context, isChecked)
                                                },
                                                modifier = Modifier.testTag("pos_scanner_sound_switch")
                                            )
                                        }

                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                                Text(
                                                    text = "اهتزاز الجهاز عند مسح الباركود",
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                            Switch(
                                                checked = posPrefs.scannerVibrationEnabled,
                                                onCheckedChange = { isChecked ->
                                                    com.example.util.scan.PosPrefs.setScannerVibrationEnabled(context, isChecked)
                                                },
                                                modifier = Modifier.testTag("pos_scanner_vibration_switch")
                                            )
                                        }

                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                                Text(
                                                    text = "وضع الكاشير المبسّط (أزرار وأرقام كبيرة)",
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                            Switch(
                                                checked = posPrefs.cashierModeEnabled,
                                                onCheckedChange = { isChecked ->
                                                    com.example.util.scan.PosPrefs.setCashierModeEnabled(context, isChecked)
                                                },
                                                modifier = Modifier.testTag("pos_cashier_mode_switch")
                                            )
                                        }

                                        Text(
                                            text = "الماسح الخارجي يجب أن يعمل بوضع لوحة المفاتيح (HID) مع Enter في نهاية الكود",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.testTag("pos_external_scanner_hint")
                                        )
                                    }
                                }
                            }
                        }
                    }

                    SettingsPage.PRINT -> {
                        val effectiveStoreBase = savedBaseline.copy(
                            storeName = storeNameValidation.value ?: savedBaseline.storeName,
                            phone = com.example.util.StoreSettingsValidator.stripDirectionalAndControlChars(phone).trim(),
                            whatsapp = com.example.util.StoreSettingsValidator.stripDirectionalAndControlChars(whatsapp).trim(),
                            defaultCountryCode = if (countryCodeValidation.isValid) {
                                countryCodeValidation.normalizedWithPlus
                            } else {
                                savedBaseline.defaultCountryCode
                            },
                            whatsappPaymentReminderTemplate = paymentReminderTemplate.trim().ifBlank {
                                com.example.data.model.StoreSettingsEntity.DEFAULT_WHATSAPP_PAYMENT_REMINDER_TEMPLATE
                            },
                            address = com.example.util.StoreSettingsValidator.stripDirectionalAndControlChars(address).trim(),
                            taxNumber = com.example.util.StoreSettingsValidator.stripDirectionalAndControlChars(taxNumber).trim(),
                            currencySymbol = currencyValidation.value ?: savedBaseline.currencySymbol,
                            showTax = showTax,
                            defaultTaxPercent = taxPercentValidation.value ?: savedBaseline.defaultTaxPercent
                        )
                        PrintSettingsPageContent(
                            baseSettings = effectiveStoreBase,
                            draft = printDraft,
                            onDraftChange = {
                                printDraft = it
                                settingsSaveError = null
                            },
                            isWide = isWide,
                            onBack = { handleBackNavigation() },
                            onShowMessage = { viewModel.showMessage(it) }
                        )
                    }

                    SettingsPage.SECURITY -> {
                        LazyColumn(
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("settings_screen")
                        ) {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("settings_back_row")
                                        .clickable { settingsPage = SettingsPage.HUB }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(onClick = { settingsPage = SettingsPage.HUB }) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع للإعدادات")
                                    }
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "الأمان والخصوصية",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                            }

                            item {
                                Text(
                                    text = "إعدادات الأمان",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    modifier = Modifier.testTag("settings_security_section_header")
                                )
                            }

                            if (appLockEnabled && currentUser?.role == UserRole.ADMIN.name && !hasRecoveryQuestions) {
                                item {
                                    Card(
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFBEB)),
                                        border = BorderStroke(1.dp, Color(0xFFD97706)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { showUpdateRecoveryDialog = true }
                                            .testTag("settings_missing_recovery_banner")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                                Icon(Icons.Default.WarningAmber, contentDescription = null, tint = Color(0xFFD97706))
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Column {
                                                    Text(
                                                        text = "تنبيه: لم يتم ضبط أسئلة استرداد لحساب المدير",
                                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                                        color = Color(0xFF92400E)
                                                    )
                                                    Text(
                                                        text = "اضغط هنا لضبط أسئلة الاسترداد حتى تتمكن من استعادة حسابك إذا نسيت كلمة المرور.",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = Color(0xFFB45309)
                                                    )
                                                }
                                            }
                                            Icon(Icons.Default.ChevronLeft, contentDescription = null, tint = Color(0xFFD97706))
                                        }
                                    }
                                }
                            }

                            item {
                                Card(
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth().testTag("settings_security_card")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        if (canEditSettings) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                                    Icon(
                                                        imageVector = if (appLockEnabled) Icons.Default.Lock else Icons.Default.LockOpen,
                                                        contentDescription = null,
                                                        tint = if (appLockEnabled) MaterialTheme.colorScheme.primary else Color(0xFFD97706)
                                                    )
                                                    Spacer(modifier = Modifier.width(8.dp))
                                                    Column {
                                                        Text("حماية التطبيق بكلمة مرور", fontWeight = FontWeight.Bold)
                                                        Text(
                                                            text = if (appLockEnabled) "مفعّلة — يُطلب الرقم السري عند فتح التطبيق أو قفله"
                                                            else "غير مفعّلة — يفتح التطبيق مباشرة بدون كلمة مرور",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }
                                                if (!appLockEnabled) {
                                                    Button(
                                                        onClick = { showEnableAppLockDialog = true },
                                                        modifier = Modifier.testTag("settings_enable_app_lock_btn")
                                                    ) {
                                                        Text("تفعيل كلمة المرور")
                                                    }
                                                } else {
                                                    OutlinedButton(
                                                        onClick = { showDisableAppLockDialog = true },
                                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                                        modifier = Modifier.testTag("settings_disable_app_lock_btn")
                                                    ) {
                                                        Text("إيقاف كلمة المرور")
                                                    }
                                                }
                                            }
                                        }

                                        if (appLockEnabled || !canEditSettings) {
                                            if (canEditSettings && appLockEnabled) {
                                                HorizontalDivider()
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                OutlinedButton(
                                                    onClick = { showChangeOwnPinDialog = true },
                                                    enabled = appLockEnabled,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .testTag("settings_change_pin_btn")
                                                ) {
                                                    Icon(Icons.Default.Password, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("تغيير كلمة المرور")
                                                }
                                                if (canEditSettings && currentUser?.role == UserRole.ADMIN.name) {
                                                    OutlinedButton(
                                                        onClick = { showUpdateRecoveryDialog = true },
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .testTag("settings_recovery_questions_btn")
                                                    ) {
                                                        Icon(Icons.Default.HelpOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                                        Spacer(modifier = Modifier.width(6.dp))
                                                        Text("أسئلة الاسترداد")
                                                    }
                                                }
                                            }

                                            if (canEditSettings && appLockEnabled) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                                        Spacer(modifier = Modifier.width(6.dp))
                                                        Text("إعادة التحقق للشاشات الحساسة:", style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold))
                                                    }
                                                    Text(
                                                        text = "مفعّل (مهلة ${AuthManager.REAUTH_WINDOW_MINUTES} دقائق)",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.testTag("settings_reauth_info_text")
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            item {
                                val statusText = when (biometricCapability) {
                                    BiometricCapability.STRONG_AVAILABLE -> "بصمة"
                                    BiometricCapability.WEAK_ONLY -> "وجه"
                                    BiometricCapability.NONE_ENROLLED -> "غير متاح (لا توجد بصمة مسجلة)"
                                    BiometricCapability.UNAVAILABLE -> "غير متاح"
                                }
                                Card(
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth().testTag("settings_biometric_card")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Default.Fingerprint, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text("حالة المصادقة الحيوية على الجهاز:", fontWeight = FontWeight.Bold)
                                            }
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = MaterialTheme.colorScheme.primaryContainer
                                            ) {
                                                Text(
                                                    text = statusText,
                                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp).testTag("settings_biometric_status")
                                                )
                                            }
                                        }

                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = BiometricSettingsManager.SHARED_BIOMETRIC_WARNING,
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.onErrorContainer,
                                                modifier = Modifier.padding(10.dp).testTag("settings_biometric_shared_warning")
                                            )
                                        }

                                        if (biometricCapability == BiometricCapability.WEAK_ONLY) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Text(
                                                    text = BiometricSettingsManager.WEAK_BIOMETRIC_WARNING,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                    modifier = Modifier.padding(10.dp).testTag("settings_biometric_weak_warning")
                                                )
                                            }
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("تفعيل الدخول بالبصمة", fontWeight = FontWeight.Bold)
                                                Text(
                                                    if (appLockEnabled) "إيقافه يعطّل الدخول بالبصمة لجميع المستخدمين ويحذف مفتاح البصمة"
                                                    else "يتطلب تفعيل كلمة المرور أولاً قبل تفعيل الدخول بالبصمة",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Switch(
                                                checked = globalBiometricEnabled && appLockEnabled,
                                                enabled = appLockEnabled,
                                                onCheckedChange = { enabled ->
                                                    if (appLockEnabled) {
                                                        viewModel.biometricSettings.setGlobalBiometricEnabled(enabled)
                                                    }
                                                },
                                                modifier = Modifier.testTag("settings_global_biometric_switch")
                                            )
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("عرض البصمة تلقائيًا عند فتح التطبيق", fontWeight = FontWeight.Bold)
                                                Text(
                                                    "طلب البصمة تلقائياً عند فتح شاشة القفل للمستخدم المفعّلة له البصمة",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Switch(
                                                checked = autoPromptBiometric && appLockEnabled,
                                                enabled = globalBiometricEnabled && appLockEnabled,
                                                onCheckedChange = { auto ->
                                                    viewModel.biometricSettings.setAutoPromptOnLaunch(auto)
                                                },
                                                modifier = Modifier.testTag("settings_auto_prompt_biometric_switch")
                                            )
                                        }

                                        if (canEditSettings) {
                                            HorizontalDivider()

                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text("السماح بالوجه للمدير والصلاحيات الحساسة", fontWeight = FontWeight.Bold)
                                                    Text(
                                                        BiometricSettingsManager.WEAK_PRIVILEGED_WARNING,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.error
                                                    )
                                                }
                                                Switch(
                                                    checked = allowWeakForPrivileged && appLockEnabled,
                                                    enabled = appLockEnabled && currentUser?.role == UserRole.ADMIN.name,
                                                    onCheckedChange = { wantEnabled ->
                                                        if (wantEnabled) {
                                                            showAllowWeakPrivilegedDialog = true
                                                        } else {
                                                            viewModel.setAllowWeakAuthForPrivileged(false)
                                                        }
                                                    },
                                                    modifier = Modifier.testTag("settings_allow_weak_privileged_switch")
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            item {
                                val activeUsersList = remember(allUsers, currentUser, canEditSettings) {
                                    if (!canEditSettings) {
                                        listOfNotNull(currentUser)
                                    } else {
                                        val list = allUsers.filter { it.isActive }
                                        if (list.isNotEmpty()) list else listOfNotNull(currentUser)
                                    }
                                }
                                val deviceBioMethodLabel = when (biometricCapability) {
                                    BiometricCapability.STRONG_AVAILABLE -> "بصمة قوية"
                                    BiometricCapability.WEAK_ONLY -> "الجهاز لا يحتوي بصمة، سيُستخدم الوجه"
                                    BiometricCapability.NONE_ENROLLED -> "غير مسجل على الجهاز"
                                    BiometricCapability.UNAVAILABLE -> "غير مدعوم على الجهاز"
                                }

                                Card(
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth().testTag("settings_quick_login_methods_card")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Default.GridOn, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Column {
                                                    Text("طرق الدخول السريع والنقش (بديل عن الـ PIN)", fontWeight = FontWeight.Bold)
                                                    Text(
                                                        text = deviceBioMethodLabel,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.testTag("settings_device_biometric_method_label")
                                                    )
                                                }
                                            }
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("إظهار مسار الرسم", fontWeight = FontWeight.Bold)
                                                Text(
                                                    "إظهار الخط المتصل والنقاط المختارة أثناء رسم النقش",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Switch(
                                                checked = showPatternPath,
                                                onCheckedChange = { viewModel.biometricSettings.setShowPatternPath(it) },
                                                modifier = Modifier.testTag("settings_show_pattern_path_switch")
                                            )
                                        }

                                        HorizontalDivider()

                                        Text(
                                            text = "النقش (بديل عن الـ PIN) وطرق الدخول لكل مستخدم:",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                        )

                                        activeUsersList.forEach { u ->
                                            val hasPattern = patternEnabledUserIds.contains(u.id) &&
                                                    viewModel.biometricSettings.hasPatternForUser(u.id)
                                            val hasBio = enabledBiometricUserIds.contains(u.id) &&
                                                    viewModel.biometricSettings.canUserAuthenticateWithBiometric(u, biometricCapability)
                                            val bioStatusForUser = when {
                                                !appLockEnabled || !globalBiometricEnabled -> "معطّل"
                                                biometricCapability == BiometricCapability.WEAK_ONLY &&
                                                        !viewModel.biometricSettings.isUserEligibleForWeakBiometric(u) ->
                                                    "محجوب أمنياً (الوجه)"
                                                hasBio && biometricCapability == BiometricCapability.WEAK_ONLY ->
                                                    "مفعّل (الوجه - الجهاز لا يحتوي بصمة، سيُستخدم الوجه)"
                                                hasBio -> "مفعّل (بصمة)"
                                                else -> "غير مفعّل"
                                            }

                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = MaterialTheme.colorScheme.surface,
                                                tonalElevation = 1.dp,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .testTag("quick_login_user_row_${u.id}")
                                            ) {
                                                Column(
                                                    modifier = Modifier.padding(12.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(
                                                            text = "${u.fullName} (${UserRole.getArabicNameFor(u.role)})",
                                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                                        )
                                                        Text(
                                                            text = if (hasPattern) "النقش: مفعّل" else "النقش: غير مفعّل",
                                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                            color = if (hasPattern) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }

                                                    Text(
                                                        text = "• رمز PIN: متاح دائماً  |  • البصمة/الوجه: $bioStatusForUser",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )

                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                    ) {
                                                        if (!hasPattern) {
                                                            OutlinedButton(
                                                                onClick = {
                                                                    patternSetupTargetUser = u
                                                                    patternSetupIsChange = false
                                                                },
                                                                enabled = appLockEnabled && !u.mustChangePin,
                                                                modifier = Modifier.testTag("pattern_enable_btn_${u.id}")
                                                            ) {
                                                                Icon(Icons.Default.GridOn, contentDescription = null, modifier = Modifier.size(16.dp))
                                                                Spacer(modifier = Modifier.width(6.dp))
                                                                Text("تفعيل النقش")
                                                            }
                                                        } else {
                                                            OutlinedButton(
                                                                onClick = {
                                                                    patternSetupTargetUser = u
                                                                    patternSetupIsChange = true
                                                                },
                                                                enabled = appLockEnabled && !u.mustChangePin,
                                                                modifier = Modifier.testTag("pattern_change_btn_${u.id}")
                                                            ) {
                                                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                                                Spacer(modifier = Modifier.width(6.dp))
                                                                Text("تغيير النقش")
                                                            }
                                                            OutlinedButton(
                                                                onClick = {
                                                                    patternRemoveTargetUser = u
                                                                },
                                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                                                modifier = Modifier.testTag("pattern_disable_btn_${u.id}")
                                                            ) {
                                                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                                                Spacer(modifier = Modifier.width(6.dp))
                                                                Text("إلغاء النقش")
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

                    SettingsPage.DATA -> {
                        LazyColumn(
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("settings_screen")
                        ) {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("settings_back_row")
                                        .clickable { settingsPage = SettingsPage.HUB }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(onClick = { settingsPage = SettingsPage.HUB }) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع للإعدادات")
                                    }
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "إدارة البيانات والنسخ الاحتياطي",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                            }

                            item {
                                Text(
                                    text = "إدارة البيانات والنسخ الاحتياطي",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            if (canBackup) {
                                item {
                                    Card(
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)),
                                        modifier = Modifier.fillMaxWidth().testTag("settings_backup_section_card")
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    imageVector = Icons.Default.Backup,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(24.dp)
                                                )
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(
                                                    text = "النسخ الاحتياطي واستعادة البيانات",
                                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }

                                            Text(
                                                text = "احفظ بياناتك في ملف أو استعد نسخة سابقة عند تغيير هاتفك لضمان عدم ضياع أي مبيعات أو فواتير أو أرصدة.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )

                                            Button(
                                                onClick = onNavigateToBackup,
                                                modifier = Modifier.fillMaxWidth().testTag("go_to_backup_button")
                                            ) {
                                                Icon(Icons.Default.Download, contentDescription = null)
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text("فتح شاشة النسخ الاحتياطي", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }

                            if (canWipe) {
                                item {
                                    Card(
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    imageVector = Icons.Default.Warning,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.size(24.dp)
                                                )
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(
                                                    text = "تصفير بيانات البرنامج",
                                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                                    color = MaterialTheme.colorScheme.error
                                                )
                                            }

                                            Text(
                                                text = "حذف كافة المنتجات، العملاء، الموردين، الفواتير، وحركات المخزون والبيانات التشغيلية للبدء بحساب نظيف تماماً، مع الحفاظ الكامل على حساب المدير وإعدادات التطبيق.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )

                                            Button(
                                                onClick = { showResetOperationalDialog = true },
                                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                                modifier = Modifier.fillMaxWidth().testTag("reset_operational_data_button")
                                            ) {
                                                Icon(Icons.Default.DeleteSweep, contentDescription = null)
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text("تصفير بيانات البرنامج", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }

                                item {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "تحذير: تصفير البيانات يحذف العمليات وحركات المخزون نهائياً ولا يمكن التراجع عنه.",
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SettingsPage.CLOUD -> {
                        CloudSyncSettingsPage(
                            viewModel = viewModel,
                            currentStoreName = initial.storeName,
                            onBack = { settingsPage = SettingsPage.HUB },
                            onNavigateToSecurity = { settingsPage = SettingsPage.SECURITY },
                            onNavigateToUsers = onNavigateToUsers,
                            onNavigateToBackup = onNavigateToBackup
                        )
                    }

                    SettingsPage.MEDIA -> {
                        MediaSettingsPage(
                            viewModel = viewModel,
                            onBack = { settingsPage = SettingsPage.HUB }
                        )
                    }
                }
            }
        }
    }

    if (showUnsavedStoreChangesDialog) {
        AlertDialog(
            onDismissRequest = {
                showUnsavedStoreChangesDialog = false
                pendingBackAction = null
            },
            title = {
                Text("لديك تعديلات غير محفوظة", fontWeight = FontWeight.Bold)
            },
            text = {
                Text("هل تريد حفظ التعديلات التي أجريتها على بيانات المتجر قبل المغادرة؟")
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            resetStoreFieldsToInitial()
                            showUnsavedStoreChangesDialog = false
                            val action = pendingBackAction
                            pendingBackAction = null
                            action?.invoke()
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("unsaved_changes_discard_btn")
                    ) {
                        Text("تجاهل")
                    }
                    Button(
                        onClick = {
                            if (saveStoreSettings()) {
                                showUnsavedStoreChangesDialog = false
                                val action = pendingBackAction
                                pendingBackAction = null
                                action?.invoke()
                            }
                        },
                        enabled = isSaveButtonEnabled,
                        modifier = Modifier.testTag("unsaved_changes_save_btn")
                    ) {
                        Text("حفظ")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showUnsavedStoreChangesDialog = false
                        pendingBackAction = null
                    },
                    modifier = Modifier.testTag("unsaved_changes_cancel_btn")
                ) {
                    Text("إلغاء")
                }
            },
            modifier = Modifier.testTag("unsaved_store_changes_dialog")
        )
    }

    // حوار تأكيد تصفير البيانات (رمز PIN للمدير عند تفعيل الحماية، أو كلمة «مسح» عند إيقاف الحماية)
    if (showResetOperationalDialog) {
        var confirmKeyword by remember { mutableStateOf("") }
        var adminPinInput by remember { mutableStateOf("") }
        var pinError by remember { mutableStateOf<String?>(null) }
        var isAcknowledged by remember { mutableStateOf(false) }

        val effectiveSecretOrWord = if (appLockEnabled) {
            adminPinInput.trim()
        } else {
            adminPinInput.trim().ifBlank { confirmKeyword.trim() }
        }

        val canConfirm = if (appLockEnabled) {
            isAcknowledged && adminPinInput.length >= 4 && (
                confirmKeyword.trim().equals("DELETE", ignoreCase = true) ||
                confirmKeyword.trim() == "حذف" ||
                confirmKeyword.trim() == MainViewModel.CONFIRMATION_WORD_WIPE
            )
        } else {
            effectiveSecretOrWord == MainViewModel.CONFIRMATION_WORD_WIPE
        }

        AlertDialog(
            onDismissRequest = { showResetOperationalDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(36.dp)
                )
            },
            title = {
                Text(
                    text = "تصفير بيانات البرنامج",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "تحذير: سيتم حذف جميع المنتجات والعملاء والفواتير وحركات المخزون والبيانات التشغيلية. لا يمكن التراجع عن هذه العملية.",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }

                    Text(
                        text = "• سيتم حذف: المنتجات، العملاء، الموردين، الفواتير، المبيعات، المشتريات، المصروفات، وحركات المخزون.\n• لن يتم حذف: حساب الأدمن وبيانات تسجيل الدخول أو إعدادات النظام.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { isAcknowledged = !isAcknowledged }
                            .padding(vertical = 4.dp)
                    ) {
                        Checkbox(
                            checked = isAcknowledged,
                            onCheckedChange = { isAcknowledged = it },
                            modifier = Modifier.testTag("confirm_delete_checkbox")
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "أؤكد حذف جميع البيانات التشغيلية",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    if (appLockEnabled) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "لتأكيد العملية، يرجى كتابة كلمة DELETE في الحقل أدناه:",
                                style = MaterialTheme.typography.labelMedium
                            )
                            OutlinedTextField(
                                value = confirmKeyword,
                                onValueChange = { confirmKeyword = it },
                                placeholder = { Text("اكتب DELETE") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("confirm_delete_keyword_input")
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "رمز PIN للمدير (إلزامي للعمليات الحساسة):",
                                style = MaterialTheme.typography.labelMedium
                            )
                            OutlinedTextField(
                                value = adminPinInput,
                                onValueChange = { if (it.length <= 8 && it.all { c -> c.isDigit() }) adminPinInput = it },
                                placeholder = { Text("أدخل رمز PIN للمدير") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("confirm_delete_pin_input")
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "لتأكيد العملية، يرجى كتابة كلمة «${MainViewModel.CONFIRMATION_WORD_WIPE}» في الحقل أدناه:",
                                style = MaterialTheme.typography.labelMedium
                            )
                            OutlinedTextField(
                                value = adminPinInput,
                                onValueChange = { adminPinInput = it },
                                placeholder = { Text("اكتب ${MainViewModel.CONFIRMATION_WORD_WIPE}") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("confirm_delete_pin_input")
                            )
                        }
                    }

                    if (pinError != null) {
                        Text(pinError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.resetOperationalData(effectiveSecretOrWord) { success, err ->
                            if (success) {
                                showResetOperationalDialog = false
                            } else {
                                pinError = err ?: "تعذر تنفيذ العملية"
                            }
                        }
                    },
                    enabled = canConfirm,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_reset_action_button")
                ) {
                    Text("تأكيد التصفير النهائي", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showResetOperationalDialog = false },
                    modifier = Modifier.testTag("cancel_reset_button")
                ) {
                    Text("إلغاء")
                }
            }
        )
    }

    if (showEnableAppLockDialog) {
        EnableOrUpdateAppLockDialog(
            isEnableMode = true,
            initialQuestions = viewModel.getRecoveryQuestions(),
            onDismiss = { showEnableAppLockDialog = false },
            onSubmit = { pin, confirmPin, q1, a1, q2, a2, onResult ->
                viewModel.enableAppLock(pin, confirmPin, q1, a1, q2, a2) { success, err ->
                    if (success) {
                        recoveryRefreshTick++
                        showEnableAppLockDialog = false
                    }
                    onResult(success, err)
                }
            }
        )
    }

    if (showUpdateRecoveryDialog) {
        EnableOrUpdateAppLockDialog(
            isEnableMode = false,
            initialQuestions = viewModel.getRecoveryQuestions(),
            onDismiss = { showUpdateRecoveryDialog = false },
            onSubmit = { currentPin, _, q1, a1, q2, a2, onResult ->
                viewModel.updateRecoveryQuestions(currentPin, q1, a1, q2, a2) { success, err ->
                    if (success) {
                        recoveryRefreshTick++
                        showUpdateRecoveryDialog = false
                    }
                    onResult(success, err)
                }
            }
        )
    }

    if (showDisableAppLockDialog) {
        var currentPin by remember { mutableStateOf("") }
        var errorMsg by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showDisableAppLockDialog = false },
            modifier = Modifier.testTag("disable_app_lock_dialog"),
            title = { Text("إيقاف كلمة المرور", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "أدخل الرقم السري الحالي لإيقاف حماية التطبيق. سيتم حذف الرقم السري وأسئلة الاسترداد وإيقاف البصمة.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = currentPin,
                        onValueChange = {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                currentPin = it
                                errorMsg = null
                            }
                        },
                        label = { Text("الرقم السري الحالي") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth().testTag("disable_app_lock_pin_input")
                    )
                    if (errorMsg != null) {
                        Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.disableAppLock(currentPin) { success, err ->
                            if (success) {
                                recoveryRefreshTick++
                                showDisableAppLockDialog = false
                            } else {
                                errorMsg = err
                            }
                        }
                    },
                    enabled = currentPin.length >= 4,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("disable_app_lock_confirm_btn")
                ) {
                    Text("إيقاف الحماية")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showDisableAppLockDialog = false }) {
                    Text("إلغاء")
                }
            }
        )
    }

    if (showChangeOwnPinDialog) {
        var oldPin by remember { mutableStateOf("") }
        var newPin by remember { mutableStateOf("") }
        var confirmPin by remember { mutableStateOf("") }
        var errorMsg by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showChangeOwnPinDialog = false },
            modifier = Modifier.testTag("change_own_pin_dialog"),
            title = { Text("تغيير كلمة المرور", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = oldPin,
                        onValueChange = {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                oldPin = it
                                errorMsg = null
                            }
                        },
                        label = { Text("الرقم السري الحالي") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth().testTag("change_pin_old_input")
                    )
                    OutlinedTextField(
                        value = newPin,
                        onValueChange = {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                newPin = it
                                errorMsg = null
                            }
                        },
                        label = { Text("الرقم السري الجديد (4 - 8 أرقام)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth().testTag("change_pin_new_input")
                    )
                    OutlinedTextField(
                        value = confirmPin,
                        onValueChange = {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                confirmPin = it
                                errorMsg = null
                            }
                        },
                        label = { Text("تأكيد الرقم السري الجديد") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth().testTag("change_pin_confirm_input")
                    )
                    if (errorMsg != null) {
                        Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.changeOwnPinWithOldPin(oldPin, newPin, confirmPin) { success, err ->
                            if (success) {
                                showChangeOwnPinDialog = false
                            } else {
                                errorMsg = err
                            }
                        }
                    },
                    enabled = oldPin.length >= 4 && newPin.length >= 4 && confirmPin.length >= 4,
                    modifier = Modifier.testTag("change_pin_submit_btn")
                ) {
                    Text("حفظ كلمة المرور")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showChangeOwnPinDialog = false }) {
                    Text("إلغاء")
                }
            }
        )
    }

    if (showAllowWeakPrivilegedDialog) {
        var adminPinInput by remember { mutableStateOf("") }
        var errorMsg by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showAllowWeakPrivilegedDialog = false },
            modifier = Modifier.testTag("allow_weak_privileged_dialog"),
            title = {
                Text("تفعيل الوجه للمدير والصلاحيات الحساسة", fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = BiometricSettingsManager.WEAK_PRIVILEGED_WARNING,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp).testTag("allow_weak_privileged_warning_text")
                        )
                    }
                    OutlinedTextField(
                        value = adminPinInput,
                        onValueChange = {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                adminPinInput = it
                                errorMsg = null
                            }
                        },
                        label = { Text("أدخل رمز PIN للمدير الحالي للتأكيد") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth().testTag("allow_weak_privileged_pin_input")
                    )
                    if (errorMsg != null) {
                        Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.setAllowWeakAuthForPrivileged(true, adminPinInput) { success, err ->
                            if (success) {
                                showAllowWeakPrivilegedDialog = false
                            } else {
                                errorMsg = err ?: "رمز PIN للمدير غير صحيح"
                            }
                        }
                    },
                    enabled = adminPinInput.length >= 4,
                    modifier = Modifier.testTag("allow_weak_privileged_confirm_btn")
                ) {
                    Text("تأكيد وتفعيل")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showAllowWeakPrivilegedDialog = false }) {
                    Text("إلغاء")
                }
            }
        )
    }

    if (patternSetupTargetUser != null) {
        val targetUser = patternSetupTargetUser!!
        var currentPin by remember { mutableStateOf("") }
        var pinVerified by remember { mutableStateOf(false) }
        var firstPattern by remember { mutableStateOf<List<Int>?>(null) }
        var errorMsg by remember { mutableStateOf<String?>(null) }

        Dialog(onDismissRequest = { patternSetupTargetUser = null }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .dialogMaxWidth()
                    .testTag("pattern_setup_dialog")
            ) {
                Column(
                    modifier = Modifier
                        .padding(18.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = if (patternSetupIsChange) "تغيير النقش (${targetUser.fullName})" else "تفعيل النقش (${targetUser.fullName})",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )

                    if (!pinVerified) {
                        Text(
                            text = "أدخل رمز PIN الحالي أولاً للمتابعة:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = currentPin,
                            onValueChange = {
                                if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                    currentPin = it
                                    errorMsg = null
                                }
                            },
                            label = { Text("رمز PIN الحالي") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            modifier = Modifier.fillMaxWidth().testTag("pattern_setup_pin_input")
                        )
                        if (errorMsg != null) {
                            Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { patternSetupTargetUser = null },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("إلغاء")
                            }
                            Button(
                                onClick = {
                                    val cleanPin = currentPin.trim()
                                    val isOwnValid = SecurityUtils.verifyPin(cleanPin, targetUser.pinSalt, targetUser.pinHash)
                                    val isAdminValid = allUsers.any {
                                        it.isActive && it.role == UserRole.ADMIN.name && SecurityUtils.verifyPin(cleanPin, it.pinSalt, it.pinHash)
                                    }
                                    if (isOwnValid || isAdminValid) {
                                        pinVerified = true
                                        errorMsg = null
                                    } else {
                                        errorMsg = "رمز PIN الحالي غير صحيح"
                                    }
                                },
                                enabled = currentPin.length >= 4,
                                modifier = Modifier.weight(1f).testTag("pattern_setup_verify_pin_btn")
                            ) {
                                Text("متابعة")
                            }
                        }
                    } else {
                        Text(
                            text = if (firstPattern == null) {
                                "ارسم النقش الجديد (5 نقاط على الأقل):"
                            } else {
                                "أعد رسم نفس النقش مرة ثانية للتأكيد:"
                            },
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary
                        )

                        com.example.ui.components.PatternLockView(
                            showPath = showPatternPath,
                            onComplete = { drawn ->
                                errorMsg = null
                                if (firstPattern == null) {
                                    val valid = com.example.ui.components.PatternLockUtils.validatePattern(drawn)
                                    if (valid.isFailure) {
                                        errorMsg = valid.exceptionOrNull()?.message
                                    } else {
                                        firstPattern = drawn
                                    }
                                } else {
                                    if (drawn != firstPattern) {
                                        errorMsg = "النقشان غير متطابقين، يرجى إعادة رسم التأكيد"
                                    } else {
                                        viewModel.setPatternForUser(
                                            targetUserId = targetUser.id,
                                            currentPin = currentPin,
                                            pattern = firstPattern!!,
                                            confirmPattern = drawn
                                        ) { success, err ->
                                            if (success) {
                                                patternSetupTargetUser = null
                                            } else {
                                                errorMsg = err
                                            }
                                        }
                                    }
                                }
                            }
                        )

                        if (errorMsg != null) {
                            Text(
                                text = errorMsg!!,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier.testTag("pattern_setup_error_text")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (firstPattern != null) {
                                OutlinedButton(
                                    onClick = {
                                        firstPattern = null
                                        errorMsg = null
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("إعادة الرسم من البداية")
                                }
                            }
                            OutlinedButton(
                                onClick = { patternSetupTargetUser = null },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("إلغاء")
                            }
                        }
                    }
                }
            }
        }
    }

    if (patternRemoveTargetUser != null) {
        val targetUser = patternRemoveTargetUser!!
        var currentPin by remember { mutableStateOf("") }
        var errorMsg by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { patternRemoveTargetUser = null },
            modifier = Modifier.testTag("pattern_remove_dialog"),
            title = { Text("إلغاء النقش (${targetUser.fullName})", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "أدخل رمز PIN الحالي لتأكيد إلغاء الدخول بالنقش:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = currentPin,
                        onValueChange = {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                currentPin = it
                                errorMsg = null
                            }
                        },
                        label = { Text("رمز PIN الحالي") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth().testTag("pattern_remove_pin_input")
                    )
                    if (errorMsg != null) {
                        Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.removePatternForUser(targetUser.id, currentPin) { success, err ->
                            if (success) {
                                patternRemoveTargetUser = null
                            } else {
                                errorMsg = err
                            }
                        }
                    },
                    enabled = currentPin.length >= 4,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("pattern_remove_confirm_btn")
                ) {
                    Text("إلغاء النقش")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { patternRemoveTargetUser = null }) {
                    Text("تراجع")
                }
            }
        )
    }
}

@Composable
private fun SettingsHubCardView(item: SettingsHubItem) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (item.secondaryTag != null) Modifier.testTag(item.secondaryTag) else Modifier)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(item.testTag)
                .clickable { item.onClick() },
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Row(
                modifier = Modifier
                    .padding(horizontal = 10.dp, vertical = 7.dp)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = item.tint.copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(item.icon, contentDescription = null, tint = item.tint, modifier = Modifier.size(18.dp))
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            item.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1
                        )
                        Text(
                            item.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    modifier = Modifier.rotate(180f),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnableOrUpdateAppLockDialog(
    isEnableMode: Boolean,
    initialQuestions: Pair<String, String>?,
    onDismiss: () -> Unit,
    onSubmit: (
        pin: String,
        confirmPin: String,
        q1: String,
        a1: String,
        q2: String,
        a2: String,
        onResult: (Boolean, String?) -> Unit
    ) -> Unit
) {
    val predefined = SecurityUtils.PREDEFINED_RECOVERY_QUESTIONS
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var q1 by remember { mutableStateOf(initialQuestions?.first ?: predefined.first()) }
    var a1 by remember { mutableStateOf("") }
    var q2 by remember { mutableStateOf(initialQuestions?.second ?: predefined.getOrElse(1) { predefined.first() }) }
    var a2 by remember { mutableStateOf("") }
    var expandQ1 by remember { mutableStateOf(false) }
    var expandQ2 by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag(if (isEnableMode) "enable_app_lock_dialog" else "update_recovery_dialog")
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = if (isEnableMode) "تفعيل حماية التطبيق بكلمة مرور" else "تحديث أسئلة الاسترداد",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = SecurityUtils.RECOVERY_CUSTOM_QUESTION_HINT,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier
                            .padding(10.dp)
                            .testTag("recovery_custom_question_hint")
                    )
                }

                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                            pin = it
                            errorMsg = null
                        }
                    },
                    label = {
                        Text(if (isEnableMode) "الرقم السري الجديد (4 - 8 أرقام)" else "الرقم السري الحالي")
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth().testTag("app_lock_pin_input")
                )

                if (isEnableMode) {
                    OutlinedTextField(
                        value = confirmPin,
                        onValueChange = {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                confirmPin = it
                                errorMsg = null
                            }
                        },
                        label = { Text("تأكيد الرقم السري الجديد") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth().testTag("app_lock_confirm_pin_input")
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("السؤال الأول (اختر أو اكتب سؤالًا بنفسك):", style = MaterialTheme.typography.labelMedium)
                    Box {
                        TextButton(onClick = { expandQ1 = true }) {
                            Text("اختيار جاهز")
                        }
                        DropdownMenu(expanded = expandQ1, onDismissRequest = { expandQ1 = false }) {
                            predefined.forEach { item ->
                                DropdownMenuItem(
                                    text = { Text(item) },
                                    onClick = {
                                        q1 = item
                                        expandQ1 = false
                                    }
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = q1,
                    onValueChange = {
                        q1 = it
                        errorMsg = null
                    },
                    label = { Text("نص السؤال الأول") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("app_lock_q1_input")
                )
                OutlinedTextField(
                    value = a1,
                    onValueChange = {
                        a1 = it
                        errorMsg = null
                    },
                    label = { Text("إجابة السؤال الأول (3 أحرف على الأقل)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("app_lock_a1_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("السؤال الثاني (اختر أو اكتب سؤالًا بنفسك):", style = MaterialTheme.typography.labelMedium)
                    Box {
                        TextButton(onClick = { expandQ2 = true }) {
                            Text("اختيار جاهز")
                        }
                        DropdownMenu(expanded = expandQ2, onDismissRequest = { expandQ2 = false }) {
                            predefined.forEach { item ->
                                DropdownMenuItem(
                                    text = { Text(item) },
                                    onClick = {
                                        q2 = item
                                        expandQ2 = false
                                    }
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = q2,
                    onValueChange = {
                        q2 = it
                        errorMsg = null
                    },
                    label = { Text("نص السؤال الثاني") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("app_lock_q2_input")
                )
                OutlinedTextField(
                    value = a2,
                    onValueChange = {
                        a2 = it
                        errorMsg = null
                    },
                    label = { Text("إجابة السؤال الثاني (3 أحرف على الأقل)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("app_lock_a2_input")
                )

                if (errorMsg != null) {
                    Text(
                        text = errorMsg ?: "",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.testTag("app_lock_error_text")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f).testTag("app_lock_cancel_btn")
                    ) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = {
                            onSubmit(pin, confirmPin, q1, a1, q2, a2) { success, err ->
                                if (!success) {
                                    errorMsg = err
                                }
                            }
                        },
                        enabled = pin.length >= 4 && (!isEnableMode || confirmPin.length >= 4) &&
                            q1.isNotBlank() && a1.isNotBlank() && q2.isNotBlank() && a2.isNotBlank(),
                        modifier = Modifier.weight(1f).testTag("app_lock_submit_btn")
                    ) {
                        Text(if (isEnableMode) "تفعيل الحماية" else "حفظ الأسئلة")
                    }
                }
            }
        }
    }
}
