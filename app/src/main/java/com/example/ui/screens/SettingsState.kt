package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.view.Display
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.cloud.CloudSyncUiState
import com.example.core.security.BiometricCapability
import com.example.data.model.Permissions
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.util.DisplayRefreshRateHelper
import com.example.util.ModeInfo
import com.example.util.PhoneNumberFormatter
import com.example.util.StoreSettingsValidator
import com.example.util.getDisplayModes
import com.example.util.invoice.PaperSpec
import kotlin.math.roundToInt

data class SettingsPermissions(
    val currentUser: UserEntity? = null,
    val canEditSettings: Boolean = true,
    val canManageUsers: Boolean = true,
    val canBackup: Boolean = true,
    val canWipe: Boolean = true
)

data class SettingsDisplayState(
    val activity: Activity?,
    val highRefreshRate: Boolean,
    val onHighRefreshRateChange: (Boolean) -> Unit,
    val currentDisplayMode: ModeInfo?,
    val supportedRates: List<Int>,
    val isOnly60Hz: Boolean
)

data class SettingsSecurityState(
    val allUsers: List<UserEntity>,
    val appLockEnabled: Boolean,
    val cloudSyncState: CloudSyncUiState,
    val globalBiometricEnabled: Boolean,
    val autoPromptBiometric: Boolean,
    val allowWeakForPrivileged: Boolean,
    val enabledBiometricUserIds: Set<String>,
    val patternEnabledUserIds: Set<String>,
    val showPatternPath: Boolean,
    val biometricCapability: BiometricCapability,
    val hasRecoveryQuestions: Boolean,
    val skipScreenReauthAfterUnlock: Boolean = false
)

@Stable
class SettingsDialogState {
    var showResetOperationalDialog by mutableStateOf(false)
    var showEnableAppLockDialog by mutableStateOf(false)
    var showDisableAppLockDialog by mutableStateOf(false)
    var showChangeOwnPinDialog by mutableStateOf(false)
    var showUpdateRecoveryDialog by mutableStateOf(false)
    var showAllowWeakPrivilegedDialog by mutableStateOf(false)
    var showEnableSkipScreenReauthDialog by mutableStateOf(false)
    var patternSetupTargetUser by mutableStateOf<UserEntity?>(null)
    var patternSetupIsChange by mutableStateOf(false)
    var patternRemoveTargetUser by mutableStateOf<UserEntity?>(null)
    var showUnsavedStoreChangesDialog by mutableStateOf(false)
    var pendingBackAction by mutableStateOf<(() -> Unit)?>(null)
    var recoveryRefreshTick by mutableIntStateOf(0)
}

@Stable
class SettingsFormState(
    private val viewModel: MainViewModel,
    initial: StoreSettingsEntity
) {
    var savedBaseline by mutableStateOf(initial)
    var initializedFromStore by mutableStateOf(false)
    var isSavingLocally by mutableStateOf(false)
    var concurrentChangedFields by mutableStateOf<List<String>>(emptyList())
    var settingsSaveError by mutableStateOf<String?>(null)

    var storeName by mutableStateOf(initial.storeName)
    var phone by mutableStateOf(initial.phone)
    var whatsapp by mutableStateOf(initial.whatsapp)
    var address by mutableStateOf(initial.address)
    var taxNumber by mutableStateOf(initial.taxNumber)
    var currencySymbol by mutableStateOf(initial.currencySymbol)
    var defaultCountryCode by mutableStateOf(initial.defaultCountryCode)
    var paymentReminderTemplate by mutableStateOf(initial.whatsappPaymentReminderTemplate)
    var showTax by mutableStateOf(initial.showTax)
    var defaultTaxPercent by mutableStateOf(initial.defaultTaxPercent.toString())
    var allowSellingReservedStock by mutableStateOf(initial.allowSellingReservedStock)
    var printDraft by mutableStateOf(PrintSettingsDraft.fromSettings(initial))

    val hasUnsavedStoreChanges: Boolean
        get() = storeName != savedBaseline.storeName ||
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

    val hasUnsavedPrintChanges: Boolean
        get() = printDraft != PrintSettingsDraft.fromSettings(savedBaseline)

    val storeNameValidation: StoreSettingsValidator.FieldValidationResult<String>
        get() = StoreSettingsValidator.validateStoreName(storeName)

    val currencyValidation: StoreSettingsValidator.FieldValidationResult<String>
        get() = StoreSettingsValidator.validateCurrencySymbol(currencySymbol)

    val taxPercentValidation: StoreSettingsValidator.FieldValidationResult<Double>
        get() = StoreSettingsValidator.validateTaxPercentInput(defaultTaxPercent)

    val countryCodeValidation: PhoneNumberFormatter.CountryCodeValidation
        get() = StoreSettingsValidator.validateCountryCode(defaultCountryCode)

    val invoiceTitleValidation: StoreSettingsValidator.FieldValidationResult<String>
        get() = StoreSettingsValidator.validateInvoiceTitle(printDraft.invoiceTitle)

    val invoicePrefixValidation: StoreSettingsValidator.FieldValidationResult<String>
        get() = StoreSettingsValidator.validateInvoicePrefix(printDraft.invoicePrefix)

    val invoiceAccentValidation: StoreSettingsValidator.FieldValidationResult<String>
        get() = if (PaperSpec.fromCode(printDraft.invoicePaperSize).isThermal) {
            StoreSettingsValidator.FieldValidationResult(
                isValid = true,
                value = printDraft.invoiceAccentColor
            )
        } else {
            StoreSettingsValidator.validateAccentColor(printDraft.invoiceAccentColor)
        }

    val isStoreFormValid: Boolean
        get() = storeNameValidation.isValid &&
            currencyValidation.isValid &&
            taxPercentValidation.isValid &&
            countryCodeValidation.isValid

    val isPrintFormValid: Boolean
        get() = invoiceTitleValidation.isValid &&
            invoicePrefixValidation.isValid &&
            invoiceAccentValidation.isValid

    fun isSaveButtonEnabledFor(page: SettingsPage): Boolean = when (page) {
        SettingsPage.STORE -> isStoreFormValid
        SettingsPage.PRINT -> isPrintFormValid
        else -> isStoreFormValid && isPrintFormValid
    }

    fun applyIncomingSettings(initial: StoreSettingsEntity) {
        if (!initializedFromStore) {
            overwriteAllFields(initial)
            initializedFromStore = true
            return
        }
        if (initial == savedBaseline) return

        val oldBaseline = savedBaseline
        val hadUnsaved = hasUnsavedStoreChanges || hasUnsavedPrintChanges
        if (!hadUnsaved || isSavingLocally) {
            overwriteAllFields(initial)
            return
        }

        // Preserve unsaved user edits while merging non-conflicting incoming updates
        val incomingDiffs = StoreSettingsValidator.computeDiffs(oldBaseline, initial)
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

    private fun overwriteAllFields(source: StoreSettingsEntity) {
        savedBaseline = source
        storeName = source.storeName
        phone = source.phone
        whatsapp = source.whatsapp
        address = source.address
        taxNumber = source.taxNumber
        currencySymbol = source.currencySymbol
        defaultCountryCode = source.defaultCountryCode
        paymentReminderTemplate = source.whatsappPaymentReminderTemplate
        showTax = source.showTax
        defaultTaxPercent = source.defaultTaxPercent.toString()
        allowSellingReservedStock = source.allowSellingReservedStock
        printDraft = PrintSettingsDraft.fromSettings(source)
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

    fun buildEffectiveStoreBase(): StoreSettingsEntity = savedBaseline.copy(
        storeName = storeNameValidation.value ?: savedBaseline.storeName,
        phone = StoreSettingsValidator.stripDirectionalAndControlChars(phone).trim(),
        whatsapp = StoreSettingsValidator.stripDirectionalAndControlChars(whatsapp).trim(),
        defaultCountryCode = if (countryCodeValidation.isValid) {
            countryCodeValidation.normalizedWithPlus
        } else {
            savedBaseline.defaultCountryCode
        },
        whatsappPaymentReminderTemplate = paymentReminderTemplate.trim().ifBlank {
            StoreSettingsEntity.DEFAULT_WHATSAPP_PAYMENT_REMINDER_TEMPLATE
        },
        address = StoreSettingsValidator.stripDirectionalAndControlChars(address).trim(),
        taxNumber = StoreSettingsValidator.stripDirectionalAndControlChars(taxNumber).trim(),
        currencySymbol = currencyValidation.value ?: savedBaseline.currencySymbol,
        showTax = showTax,
        defaultTaxPercent = taxPercentValidation.value ?: savedBaseline.defaultTaxPercent
    )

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
            StoreSettingsEntity.DEFAULT_WHATSAPP_PAYMENT_REMINDER_TEMPLATE
        }
        val baselineSnapshot = savedBaseline
        val withStore = baselineSnapshot.copy(
            storeName = storeNameValidation.value!!,
            phone = StoreSettingsValidator.stripDirectionalAndControlChars(phone).trim(),
            whatsapp = StoreSettingsValidator.stripDirectionalAndControlChars(whatsapp).trim(),
            defaultCountryCode = countryCodeValidation.normalizedWithPlus,
            whatsappPaymentReminderTemplate = cleanTemplate,
            address = StoreSettingsValidator.stripDirectionalAndControlChars(address).trim(),
            taxNumber = StoreSettingsValidator.stripDirectionalAndControlChars(taxNumber).trim(),
            currencySymbol = currencyValidation.value!!,
            showTax = showTax,
            defaultTaxPercent = taxPercentValidation.value!!,
            allowSellingReservedStock = allowSellingReservedStock
        )
        val updated = printDraft.applyDraftValuesTo(withStore)
        val fullValidation = StoreSettingsValidator.validateForSave(updated)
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
        overwriteAllFields(cleanUpdated)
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
}

@Composable
fun rememberSettingsPermissions(viewModel: MainViewModel): SettingsPermissions {
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    return remember(currentUser) {
        SettingsPermissions(
            currentUser = currentUser,
            canEditSettings = currentUser == null || currentUser?.hasPermission(Permissions.SETTINGS_EDIT) == true,
            canManageUsers = currentUser == null || currentUser?.hasPermission(Permissions.USERS_MANAGE) == true,
            canBackup = currentUser == null || currentUser?.hasPermission(Permissions.BACKUP_RESTORE) == true,
            canWipe = currentUser == null || currentUser?.hasPermission(Permissions.DATA_WIPE) == true
        )
    }
}

@Composable
fun rememberSettingsDialogState(): SettingsDialogState = remember { SettingsDialogState() }

@Composable
fun rememberSettingsDisplayState(context: Context): SettingsDisplayState {
    var highRefreshRate by remember {
        mutableStateOf(DisplayRefreshRateHelper.isHighRefreshRateEnabled(context))
    }
    val activity = context as? Activity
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
    return SettingsDisplayState(
        activity = activity,
        highRefreshRate = highRefreshRate,
        onHighRefreshRateChange = { highRefreshRate = it },
        currentDisplayMode = currentDisplayMode,
        supportedRates = supportedRates,
        isOnly60Hz = isOnly60Hz
    )
}

@Composable
fun rememberSettingsSecurityState(
    viewModel: MainViewModel,
    context: Context,
    currentUser: UserEntity?,
    recoveryRefreshTick: Int
): SettingsSecurityState {
    val allUsers by viewModel.users.collectAsStateWithLifecycle()
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    val skipScreenReauthAfterUnlock by viewModel.skipScreenReauthAfterUnlock.collectAsStateWithLifecycle()
    val cloudSyncState by viewModel.cloudSyncManager.state.collectAsStateWithLifecycle()
    val globalBiometricEnabled by viewModel.biometricSettings.globalBiometricEnabled.collectAsStateWithLifecycle()
    val autoPromptBiometric by viewModel.biometricSettings.autoPromptOnLaunch.collectAsStateWithLifecycle()
    val allowWeakForPrivileged by viewModel.biometricSettings.allowWeakAuthForPrivilegedFlow.collectAsStateWithLifecycle()
    val enabledBiometricUserIds by viewModel.biometricSettings.enabledUserIds.collectAsStateWithLifecycle()
    val patternEnabledUserIds by viewModel.biometricSettings.patternEnabledUserIds.collectAsStateWithLifecycle()
    val showPatternPath by viewModel.biometricSettings.showPatternPath.collectAsStateWithLifecycle()
    val biometricCapability = remember(context, globalBiometricEnabled) {
        viewModel.biometricAuthenticator.checkCapability(context)
    }
    val hasRecoveryQuestions = remember(currentUser?.id, appLockEnabled, recoveryRefreshTick) {
        viewModel.hasRecoveryQuestions(currentUser?.id ?: "admin_user")
    }
    return SettingsSecurityState(
        allUsers = allUsers,
        appLockEnabled = appLockEnabled,
        cloudSyncState = cloudSyncState,
        globalBiometricEnabled = globalBiometricEnabled,
        autoPromptBiometric = autoPromptBiometric,
        allowWeakForPrivileged = allowWeakForPrivileged,
        enabledBiometricUserIds = enabledBiometricUserIds,
        patternEnabledUserIds = patternEnabledUserIds,
        showPatternPath = showPatternPath,
        biometricCapability = biometricCapability,
        hasRecoveryQuestions = hasRecoveryQuestions,
        skipScreenReauthAfterUnlock = skipScreenReauthAfterUnlock
    )
}

@Composable
fun rememberSettingsFormState(
    viewModel: MainViewModel,
    initial: StoreSettingsEntity
): SettingsFormState {
    val formState = remember(viewModel) { SettingsFormState(viewModel, initial) }
    LaunchedEffect(initial) {
        formState.applyIncomingSettings(initial)
    }
    return formState
}

@Composable
fun rememberSettingsHubCards(
    permissions: SettingsPermissions,
    onSelectPage: (SettingsPage) -> Unit,
    onNavigateToUsers: () -> Unit
): List<SettingsHubItem> = remember(
    permissions.canEditSettings,
    permissions.canManageUsers,
    permissions.canBackup,
    permissions.canWipe,
    permissions.currentUser?.role
) {
    buildList {
        if (permissions.canEditSettings) {
            add(
                SettingsHubItem(
                    title = "بيانات المتجر الأساسية",
                    description = "بيانات المتجر والعملة والضرائب والمظهر",
                    icon = Icons.Default.Storefront,
                    tint = Color(0xFF1D4ED8),
                    testTag = "settings_card_store",
                    onClick = { onSelectPage(SettingsPage.STORE) }
                )
            )
            add(
                SettingsHubItem(
                    title = "إعدادات الطباعة والفواتير",
                    description = "مقاس الفاتورة والشعار والـ QR والشروط",
                    icon = Icons.Default.Print,
                    tint = Color(0xFF0E7490),
                    testTag = "settings_card_print",
                    onClick = { onSelectPage(SettingsPage.PRINT) }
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
                onClick = { onSelectPage(SettingsPage.SECURITY) }
            )
        )
        if (permissions.canManageUsers) {
            add(
                SettingsHubItem(
                    title = "المستخدمون والموظفون",
                    description = "إدارة الموظفين والصلاحيات",
                    icon = Icons.Default.ManageAccounts,
                    tint = Color(0xFF6D28D9),
                    testTag = "settings_card_users",
                    secondaryTag = "settings_manage_users_card",
                    onClick = onNavigateToUsers
                )
            )
        }
        if (permissions.canBackup || permissions.canWipe) {
            add(
                SettingsHubItem(
                    title = "إدارة البيانات والنسخ الاحتياطي",
                    description = "النسخ الاحتياطي وتصفير البرنامج",
                    icon = Icons.Default.Storage,
                    tint = Color(0xFFC2410C),
                    testTag = "settings_card_data",
                    onClick = { onSelectPage(SettingsPage.DATA) }
                )
            )
        }
        if (permissions.canEditSettings) {
            add(
                SettingsHubItem(
                    title = "الحساب والمزامنة",
                    description = "ربط حساب Google والمتجر السحابي والأجهزة",
                    icon = Icons.Default.CloudSync,
                    tint = Color(0xFF0284C7),
                    testTag = "settings_card_cloud",
                    onClick = { onSelectPage(SettingsPage.CLOUD) }
                )
            )
        }
        if (permissions.currentUser?.role == UserRole.ADMIN.name) {
            add(
                SettingsHubItem(
                    title = "الأجهزة المربوطة",
                    description = "أجهزة الكاشير والمخزن والعمليات المرفوضة",
                    icon = Icons.Default.Devices,
                    tint = Color(0xFF4338CA),
                    testTag = "settings_card_paired_devices",
                    onClick = { onSelectPage(SettingsPage.PAIRED_DEVICES) }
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
                onClick = { onSelectPage(SettingsPage.MEDIA) }
            )
        )
    }
}
