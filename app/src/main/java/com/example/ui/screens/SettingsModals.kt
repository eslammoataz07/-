package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.fragment.app.FragmentActivity
import com.example.core.security.BiometricAuthResult
import com.example.core.security.BiometricCapability
import com.example.core.security.BiometricSettingsManager
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.components.PatternLockUtils
import com.example.ui.components.PatternLockView
import com.example.ui.components.dialogMaxWidth
import com.example.util.SecurityUtils

@Composable
internal fun SettingsDialogsHost(
    viewModel: MainViewModel,
    settingsPage: SettingsPage,
    form: SettingsFormState,
    security: SettingsSecurityState,
    dialogs: SettingsDialogState
) {
    if (dialogs.showUnsavedStoreChangesDialog) {
        UnsavedStoreChangesDialog(
            isSaveButtonEnabled = form.isSaveButtonEnabledFor(settingsPage),
            onDiscard = {
                form.resetStoreFieldsToInitial()
                dialogs.showUnsavedStoreChangesDialog = false
                val action = dialogs.pendingBackAction
                dialogs.pendingBackAction = null
                action?.invoke()
            },
            onSave = {
                if (form.saveStoreSettings()) {
                    dialogs.showUnsavedStoreChangesDialog = false
                    val action = dialogs.pendingBackAction
                    dialogs.pendingBackAction = null
                    action?.invoke()
                }
            },
            onCancel = {
                dialogs.showUnsavedStoreChangesDialog = false
                dialogs.pendingBackAction = null
            }
        )
    }

    if (dialogs.showResetOperationalDialog) {
        ResetOperationalDataDialog(
            viewModel = viewModel,
            appLockEnabled = security.appLockEnabled,
            onDismiss = { dialogs.showResetOperationalDialog = false }
        )
    }

    if (dialogs.showEnableAppLockDialog) {
        EnableOrUpdateAppLockDialog(
            isEnableMode = true,
            initialQuestions = viewModel.getRecoveryQuestions(),
            onDismiss = { dialogs.showEnableAppLockDialog = false },
            onSubmit = { pin, confirmPin, q1, a1, q2, a2, onResult ->
                viewModel.enableAppLock(pin, confirmPin, q1, a1, q2, a2) { success, err ->
                    if (success) {
                        dialogs.recoveryRefreshTick++
                        dialogs.showEnableAppLockDialog = false
                    }
                    onResult(success, err)
                }
            }
        )
    }

    if (dialogs.showUpdateRecoveryDialog) {
        EnableOrUpdateAppLockDialog(
            isEnableMode = false,
            initialQuestions = viewModel.getRecoveryQuestions(),
            onDismiss = { dialogs.showUpdateRecoveryDialog = false },
            onSubmit = { currentPin, _, q1, a1, q2, a2, onResult ->
                viewModel.updateRecoveryQuestions(currentPin, q1, a1, q2, a2) { success, err ->
                    if (success) {
                        dialogs.recoveryRefreshTick++
                        dialogs.showUpdateRecoveryDialog = false
                    }
                    onResult(success, err)
                }
            }
        )
    }

    if (dialogs.showDisableAppLockDialog) {
        DisableAppLockDialog(
            viewModel = viewModel,
            onDisabled = {
                dialogs.recoveryRefreshTick++
                dialogs.showDisableAppLockDialog = false
            },
            onDismiss = { dialogs.showDisableAppLockDialog = false }
        )
    }

    if (dialogs.showChangeOwnPinDialog) {
        ChangeOwnPinDialog(
            viewModel = viewModel,
            onDismiss = { dialogs.showChangeOwnPinDialog = false }
        )
    }

    if (dialogs.showAllowWeakPrivilegedDialog) {
        AllowWeakPrivilegedDialog(
            viewModel = viewModel,
            onDismiss = { dialogs.showAllowWeakPrivilegedDialog = false }
        )
    }

    if (dialogs.showEnableSkipScreenReauthDialog) {
        SkipScreenReauthConfirmDialog(
            viewModel = viewModel,
            security = security,
            onDismiss = { dialogs.showEnableSkipScreenReauthDialog = false }
        )
    }

    dialogs.patternSetupTargetUser?.let { targetUser ->
        PatternSetupDialog(
            viewModel = viewModel,
            targetUser = targetUser,
            isChange = dialogs.patternSetupIsChange,
            allUsers = security.allUsers,
            showPatternPath = security.showPatternPath,
            onDismiss = { dialogs.patternSetupTargetUser = null }
        )
    }

    dialogs.patternRemoveTargetUser?.let { targetUser ->
        PatternRemoveDialog(
            viewModel = viewModel,
            targetUser = targetUser,
            onDismiss = { dialogs.patternRemoveTargetUser = null }
        )
    }
}

@Composable
private fun UnsavedStoreChangesDialog(
    isSaveButtonEnabled: Boolean,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("لديك تعديلات غير محفوظة", fontWeight = FontWeight.Bold) },
        text = { Text("هل تريد حفظ التعديلات التي أجريتها على بيانات المتجر قبل المغادرة؟") },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onDiscard,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("unsaved_changes_discard_btn")
                ) { Text("تجاهل") }
                Button(
                    onClick = onSave,
                    enabled = isSaveButtonEnabled,
                    modifier = Modifier.testTag("unsaved_changes_save_btn")
                ) { Text("حفظ") }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.testTag("unsaved_changes_cancel_btn")
            ) { Text("إلغاء") }
        },
        modifier = Modifier.testTag("unsaved_store_changes_dialog")
    )
}

@Composable
private fun ResetOperationalDataDialog(
    viewModel: MainViewModel,
    appLockEnabled: Boolean,
    onDismiss: () -> Unit
) {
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
        onDismissRequest = onDismiss,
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

                val wipeContext = LocalContext.current
                val wipeApp = wipeContext.applicationContext as? com.example.MatgariApp
                val isSyncLinked = remember(viewModel, wipeApp) {
                    viewModel.cloudSyncManager.isCloudLinkActive() ||
                        wipeApp?.lanSyncPrefs?.isPairedToHub == true ||
                        wipeApp?.lanSyncPrefs?.hubModeEnabled == true
                }
                if (isSyncLinked) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth().testTag("reset_local_only_sync_notice")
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
                            modifier = Modifier.fillMaxWidth().testTag("confirm_delete_keyword_input")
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
                            modifier = Modifier.fillMaxWidth().testTag("confirm_delete_pin_input")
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
                            modifier = Modifier.fillMaxWidth().testTag("confirm_delete_pin_input")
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
                        if (success) onDismiss() else pinError = err ?: "تعذر تنفيذ العملية"
                    }
                },
                enabled = canConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("confirm_reset_action_button")
            ) { Text("تأكيد التصفير النهائي", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("cancel_reset_button")
            ) { Text("إلغاء") }
        }
    )
}

@Composable
private fun DisableAppLockDialog(
    viewModel: MainViewModel,
    onDisabled: () -> Unit,
    onDismiss: () -> Unit
) {
    var currentPin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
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
                        if (success) onDisabled() else errorMsg = err
                    }
                },
                enabled = currentPin.length >= 4,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("disable_app_lock_confirm_btn")
            ) { Text("إيقاف الحماية") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@Composable
private fun ChangeOwnPinDialog(
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    var oldPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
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
                        if (success) onDismiss() else errorMsg = err
                    }
                },
                enabled = oldPin.length >= 4 && newPin.length >= 4 && confirmPin.length >= 4,
                modifier = Modifier.testTag("change_pin_submit_btn")
            ) { Text("حفظ كلمة المرور") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@Composable
private fun AllowWeakPrivilegedDialog(
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    var adminPinInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("allow_weak_privileged_dialog"),
        title = { Text("تفعيل الوجه للمدير والصلاحيات الحساسة", fontWeight = FontWeight.Bold) },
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
                        if (success) onDismiss() else errorMsg = err ?: "رمز PIN للمدير غير صحيح"
                    }
                },
                enabled = adminPinInput.length >= 4,
                modifier = Modifier.testTag("allow_weak_privileged_confirm_btn")
            ) { Text("تأكيد وتفعيل") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@Composable
private fun SkipScreenReauthConfirmDialog(
    viewModel: MainViewModel,
    security: SettingsSecurityState,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val currentUser = viewModel.currentUser.value
    var pinInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isSubmitting by remember { mutableStateOf(false) }

    val capability = security.biometricCapability
    val canUseBiometric = currentUser != null &&
        currentUser.role == UserRole.ADMIN.name &&
        !currentUser.mustChangePin &&
        security.globalBiometricEnabled &&
        security.enabledBiometricUserIds.contains(currentUser.id) &&
        (capability == BiometricCapability.STRONG_AVAILABLE ||
            (capability == BiometricCapability.WEAK_ONLY &&
                viewModel.biometricSettings.isUserEligibleForWeakBiometric(currentUser)))

    fun triggerBiometric() {
        val admin = currentUser ?: return
        errorMsg = null
        val allowWeak = viewModel.biometricSettings.isUserEligibleForWeakBiometric(admin) &&
            capability == BiometricCapability.WEAK_ONLY
        val cipherResult = viewModel.biometricSettings.getCipherForPrompt(allowWeakFallback = allowWeak)
        if (cipherResult.isFailure) {
            errorMsg = cipherResult.exceptionOrNull()?.message ?: "تعذر بدء المصادقة الحيوية"
            return
        }
        val activity = context as? FragmentActivity
        isSubmitting = true
        viewModel.biometricAuthenticator.authenticate(
            activity = activity,
            title = "تأكيد الهوية",
            subtitle = "أكّد هويتك بالبصمة لتفعيل الدخول المباشر للشاشات الحساسة",
            allowWeakBiometric = allowWeak,
            cipher = cipherResult.getOrNull()
        ) { authResult ->
            when (authResult) {
                is BiometricAuthResult.Success -> {
                    viewModel.enableSkipScreenReauthWithBiometric(authResult, capability) { success, err ->
                        isSubmitting = false
                        if (success) onDismiss() else errorMsg = err ?: "فشل التحقق بالبصمة"
                    }
                }
                is BiometricAuthResult.Cancelled -> {
                    isSubmitting = false
                }
                is BiometricAuthResult.Failed -> {
                    isSubmitting = false
                    errorMsg = "لم يتم التعرف على البصمة. يمكنك المحاولة مجدداً أو إدخال رمز PIN"
                }
                is BiometricAuthResult.Error -> {
                    isSubmitting = false
                    errorMsg = authResult.message
                }
                is BiometricAuthResult.KeyInvalidated -> {
                    isSubmitting = false
                    errorMsg = authResult.message
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        modifier = Modifier.testTag("skip_screen_reauth_confirm_dialog"),
        title = { Text("تأكيد تفعيل الدخول المباشر", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "يكفي التحقق عند فتح التطبيق، ثم تدخل الشاشات الحساسة مباشرة. العمليات الخطرة (مسح البيانات، استعادة نسخة احتياطية، تغيير كلمة المرور، وإيقاف قفل التطبيق) ستستمر في طلب التحقق.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = {
                        if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                            pinInput = it
                            errorMsg = null
                        }
                    },
                    label = { Text("أدخل رمز PIN للمدير") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth().testTag("skip_screen_reauth_pin_input")
                )
                if (canUseBiometric) {
                    OutlinedButton(
                        onClick = { triggerBiometric() },
                        enabled = !isSubmitting,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("skip_screen_reauth_biometric_btn")
                    ) {
                        Text("التأكيد بالبصمة")
                    }
                }
                if (errorMsg != null) {
                    Text(
                        text = errorMsg!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("skip_screen_reauth_error_text")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    isSubmitting = true
                    viewModel.enableSkipScreenReauthWithPin(pinInput) { success, err ->
                        isSubmitting = false
                        if (success) onDismiss() else errorMsg = err ?: "رمز PIN غير صحيح"
                    }
                },
                enabled = pinInput.length >= 4 && !isSubmitting,
                modifier = Modifier.testTag("skip_screen_reauth_confirm_btn")
            ) { Text("تأكيد وتفعيل") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss, enabled = !isSubmitting) { Text("إلغاء") }
        }
    )
}

@Composable
private fun PatternSetupDialog(
    viewModel: MainViewModel,
    targetUser: UserEntity,
    isChange: Boolean,
    allUsers: List<UserEntity>,
    showPatternPath: Boolean,
    onDismiss: () -> Unit
) {
    var currentPin by remember { mutableStateOf("") }
    var pinVerified by remember { mutableStateOf(false) }
    var firstPattern by remember { mutableStateOf<List<Int>?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag("pattern_setup_dialog")
        ) {
            Column(
                modifier = Modifier.padding(18.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (isChange) "تغيير النقش (${targetUser.fullName})" else "تفعيل النقش (${targetUser.fullName})",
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
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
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
                        ) { Text("متابعة") }
                    }
                } else {
                    Text(
                        text = if (firstPattern == null) "ارسم النقش الجديد (5 نقاط على الأقل):" else "أعد رسم نفس النقش مرة ثانية للتأكيد:",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )

                    PatternLockView(
                        showPath = showPatternPath,
                        onComplete = { drawn ->
                            errorMsg = null
                            if (firstPattern == null) {
                                val valid = PatternLockUtils.validatePattern(drawn)
                                if (valid.isFailure) {
                                    errorMsg = valid.exceptionOrNull()?.message
                                } else {
                                    firstPattern = drawn
                                }
                            } else if (drawn != firstPattern) {
                                errorMsg = "النقشان غير متطابقين، يرجى إعادة رسم التأكيد"
                            } else {
                                viewModel.setPatternForUser(
                                    targetUserId = targetUser.id,
                                    currentPin = currentPin,
                                    pattern = firstPattern!!,
                                    confirmPattern = drawn
                                ) { success, err ->
                                    if (success) onDismiss() else errorMsg = err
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

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (firstPattern != null) {
                            OutlinedButton(
                                onClick = {
                                    firstPattern = null
                                    errorMsg = null
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("إعادة الرسم من البداية") }
                        }
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    }
                }
            }
        }
    }
}

@Composable
private fun PatternRemoveDialog(
    viewModel: MainViewModel,
    targetUser: UserEntity,
    onDismiss: () -> Unit
) {
    var currentPin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("pattern_remove_dialog"),
        title = { Text("إلغاء النقش (${targetUser.fullName})", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("أدخل رمز PIN الحالي لتأكيد إلغاء الدخول بالنقش:", style = MaterialTheme.typography.bodySmall)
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
                        if (success) onDismiss() else errorMsg = err
                    }
                },
                enabled = currentPin.length >= 4,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("pattern_remove_confirm_btn")
            ) { Text("إلغاء النقش") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("تراجع") }
        }
    )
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
                modifier = Modifier.padding(18.dp).verticalScroll(rememberScrollState()),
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
                        modifier = Modifier.padding(10.dp).testTag("recovery_custom_question_hint")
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
                    label = { Text(if (isEnableMode) "الرقم السري الجديد (4 - 8 أرقام)" else "الرقم السري الحالي") },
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

                RecoveryQuestionPickerField(
                    title = "السؤال الأول (اختر أو اكتب سؤالًا بنفسك):",
                    questionLabel = "نص السؤال الأول",
                    answerLabel = "إجابة السؤال الأول (3 أحرف على الأقل)",
                    question = q1,
                    answer = a1,
                    expanded = expandQ1,
                    predefined = predefined,
                    questionTag = "app_lock_q1_input",
                    answerTag = "app_lock_a1_input",
                    onExpandChange = { expandQ1 = it },
                    onQuestionChange = { q1 = it; errorMsg = null },
                    onAnswerChange = { a1 = it; errorMsg = null }
                )

                RecoveryQuestionPickerField(
                    title = "السؤال الثاني (اختر أو اكتب سؤالًا بنفسك):",
                    questionLabel = "نص السؤال الثاني",
                    answerLabel = "إجابة السؤال الثاني (3 أحرف على الأقل)",
                    question = q2,
                    answer = a2,
                    expanded = expandQ2,
                    predefined = predefined,
                    questionTag = "app_lock_q2_input",
                    answerTag = "app_lock_a2_input",
                    onExpandChange = { expandQ2 = it },
                    onQuestionChange = { q2 = it; errorMsg = null },
                    onAnswerChange = { a2 = it; errorMsg = null }
                )

                if (errorMsg != null) {
                    Text(
                        text = errorMsg ?: "",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.testTag("app_lock_error_text")
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f).testTag("app_lock_cancel_btn")
                    ) { Text("إلغاء") }
                    Button(
                        onClick = {
                            onSubmit(pin, confirmPin, q1, a1, q2, a2) { success, err ->
                                if (!success) errorMsg = err
                            }
                        },
                        enabled = pin.length >= 4 && (!isEnableMode || confirmPin.length >= 4) &&
                            q1.isNotBlank() && a1.isNotBlank() && q2.isNotBlank() && a2.isNotBlank(),
                        modifier = Modifier.weight(1f).testTag("app_lock_submit_btn")
                    ) { Text(if (isEnableMode) "تفعيل الحماية" else "حفظ الأسئلة") }
                }
            }
        }
    }
}

@Composable
private fun RecoveryQuestionPickerField(
    title: String,
    questionLabel: String,
    answerLabel: String,
    question: String,
    answer: String,
    expanded: Boolean,
    predefined: List<String>,
    questionTag: String,
    answerTag: String,
    onExpandChange: (Boolean) -> Unit,
    onQuestionChange: (String) -> Unit,
    onAnswerChange: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.labelMedium)
        Box {
            TextButton(onClick = { onExpandChange(true) }) { Text("اختيار جاهز") }
            DropdownMenu(expanded = expanded, onDismissRequest = { onExpandChange(false) }) {
                predefined.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(item) },
                        onClick = {
                            onQuestionChange(item)
                            onExpandChange(false)
                        }
                    )
                }
            }
        }
    }
    OutlinedTextField(
        value = question,
        onValueChange = onQuestionChange,
        label = { Text(questionLabel) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag(questionTag)
    )
    OutlinedTextField(
        value = answer,
        onValueChange = onAnswerChange,
        label = { Text(answerLabel) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag(answerTag)
    )
}
