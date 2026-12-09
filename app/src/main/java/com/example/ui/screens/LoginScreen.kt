package com.example.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.components.dialogMaxWidth
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(
    viewModel: MainViewModel,
    onLoginSuccess: () -> Unit,
    onHelpClick: () -> Unit = {},
    renderMustChangeDialog: Boolean = true
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val users by viewModel.users.collectAsStateWithLifecycle()
    val activeUsers = remember(users) { users.filter { it.isActive } }
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    val mustChangePinUser by viewModel.mustChangePinUser.collectAsStateWithLifecycle()
    val selectedLoginUserId by viewModel.selectedLoginUserId.collectAsStateWithLifecycle()
    val globalBiometricEnabled by viewModel.biometricSettings.globalBiometricEnabled.collectAsStateWithLifecycle()
    val autoPromptBiometric by viewModel.biometricSettings.autoPromptOnLaunch.collectAsStateWithLifecycle()
    val enabledBiometricUserIds by viewModel.biometricSettings.enabledUserIds.collectAsStateWithLifecycle()
    val allowWeakForPrivileged by viewModel.biometricSettings.allowWeakAuthForPrivilegedFlow.collectAsStateWithLifecycle()
    val patternEnabledUserIds by viewModel.biometricSettings.patternEnabledUserIds.collectAsStateWithLifecycle()
    val showPatternPath by viewModel.biometricSettings.showPatternPath.collectAsStateWithLifecycle()
    val invalidationNotice by viewModel.biometricSettings.invalidationNotice.collectAsStateWithLifecycle()

    var selectedUser by remember(activeUsers, selectedLoginUserId, currentUser?.id) {
        mutableStateOf(
            activeUsers.firstOrNull { it.id == selectedLoginUserId }
                ?: currentUser
                ?: activeUsers.firstOrNull { it.role == UserRole.ADMIN.name }
                ?: activeUsers.firstOrNull()
        )
    }

    var pinInput by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var lockoutSeconds by remember { mutableLongStateOf(0L) }
    var isSubmitting by remember { mutableStateOf(false) }
    var showForgotPinDialog by remember { mutableStateOf(false) }
    var forcePinMode by remember(selectedUser?.id) { mutableStateOf(false) }

    val biometricCapability = remember(context, globalBiometricEnabled, enabledBiometricUserIds) {
        viewModel.biometricAuthenticator.checkCapability(context)
    }

    val canUseBiometricForSelectedUser = remember(
        selectedUser,
        globalBiometricEnabled,
        enabledBiometricUserIds,
        biometricCapability,
        allowWeakForPrivileged
    ) {
        val u = selectedUser
        u != null &&
                globalBiometricEnabled &&
                enabledBiometricUserIds.contains(u.id) &&
                viewModel.biometricSettings.canUserAuthenticateWithBiometric(u, biometricCapability)
    }

    val canUsePatternForSelectedUser = remember(selectedUser, patternEnabledUserIds) {
        val u = selectedUser
        u != null && u.isActive && !u.mustChangePin &&
                patternEnabledUserIds.contains(u.id) &&
                viewModel.biometricSettings.hasPatternForUser(u.id)
    }
    val isPatternModeActive = canUsePatternForSelectedUser && !forcePinMode

    fun triggerBiometricLogin(targetUser: UserEntity) {
        errorMessage = null
        val allowWeak = viewModel.biometricSettings.isUserEligibleForWeakBiometric(targetUser) &&
                biometricCapability == com.example.core.security.BiometricCapability.WEAK_ONLY
        val cipherResult = viewModel.biometricSettings.getCipherForPrompt(allowWeakFallback = allowWeak)
        if (cipherResult.isFailure) {
            errorMessage = cipherResult.exceptionOrNull()?.message
            return
        }
        val activity = context as? androidx.fragment.app.FragmentActivity
        viewModel.biometricAuthenticator.authenticate(
            activity = activity,
            title = "الدخول بالبصمة - ${targetUser.fullName}",
            subtitle = "استخدم البصمة المسجلة للدخول إلى حسابك",
            allowWeakBiometric = allowWeak,
            cipher = cipherResult.getOrNull()
        ) { authResult ->
            when (authResult) {
                is com.example.core.security.BiometricAuthResult.Success -> {
                    viewModel.loginWithBiometric(targetUser.id) { success, err ->
                        if (success) {
                            pinInput = ""
                            onLoginSuccess()
                        } else {
                            errorMessage = err
                        }
                    }
                }
                is com.example.core.security.BiometricAuthResult.Cancelled -> {
                    // Biometric cancellation never increments PIN lockout counter
                }
                is com.example.core.security.BiometricAuthResult.Failed -> {
                    // Biometric failure never increments PIN lockout counter
                    errorMessage = "لم يتم التعرف على البصمة. يمكنك المحاولة مجدداً أو إدخال رمز PIN"
                }
                is com.example.core.security.BiometricAuthResult.Error -> {
                    errorMessage = authResult.message
                }
                is com.example.core.security.BiometricAuthResult.KeyInvalidated -> {
                    errorMessage = authResult.message
                }
            }
        }
    }

    // Auto-prompt biometric on launch if enabled
    var hasAutoPromptedForUser by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(selectedUser?.id, autoPromptBiometric, canUseBiometricForSelectedUser) {
        val u = selectedUser
        if (u != null && autoPromptBiometric && canUseBiometricForSelectedUser && hasAutoPromptedForUser != u.id) {
            hasAutoPromptedForUser = u.id
            triggerBiometricLogin(u)
        }
    }

    // Lockout countdown timer
    LaunchedEffect(Unit) {
        while (true) {
            val remaining = viewModel.authManager.getRemainingLockoutSeconds()
            lockoutSeconds = remaining
            delay(1000)
        }
    }

    val selectedUserMissingPin = selectedUser != null &&
        (selectedUser!!.pinHash.isBlank() || selectedUser!!.pinSalt.isBlank())

    fun submitPin() {
        val user = selectedUser ?: return
        if (user.pinHash.isBlank() || user.pinSalt.isBlank()) {
            errorMessage = "اطلب من المدير تعيين رقمك"
            return
        }
        if (pinInput.isBlank()) {
            errorMessage = "الرجاء إدخال رمز PIN"
            return
        }
        if (lockoutSeconds > 0) {
            errorMessage = "النظام مقفل مؤقتاً. انتظر $lockoutSeconds ثانية"
            return
        }

        isSubmitting = true
        errorMessage = null
        viewModel.login(user.id, pinInput) { success, err ->
            isSubmitting = false
            pinInput = ""
            if (success) {
                onLoginSuccess()
            } else if (viewModel.pendingPinChangeUser.value == null) {
                errorMessage = err ?: "رمز PIN غير صحيح"
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .testTag("login_screen"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Header: Store Brand & Lock Icon
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(top = 16.dp)
            ) {
                androidx.compose.foundation.Image(
                    painter = androidx.compose.ui.res.painterResource(id = com.example.R.drawable.app_logo),
                    contentDescription = "شعار متجري",
                    modifier = Modifier
                        .size(80.dp)
                        .testTag("login_app_logo")
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "متجري POS",
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "نظام إدارة المبيعات والمخزون الآمن",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Middle: User Selection & PIN Display
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "اختر المستخدم:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(activeUsers, key = { it.id }, contentType = { "user_chip" }) { user ->
                        val isSelected = user.id == selectedUser?.id
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .clickable {
                                    selectedUser = user
                                    pinInput = ""
                                    errorMessage = null
                                }
                                .testTag("user_chip_${user.id}")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    imageVector = if (user.role == UserRole.ADMIN.name) Icons.Default.AdminPanelSettings else Icons.Default.Person,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Column {
                                    Text(
                                        text = user.fullName,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = UserRole.getArabicNameFor(user.role),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                if (!isPatternModeActive) {
                    // PIN Masked Dots
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val maxDisplay = 6
                        for (i in 0 until maxDisplay) {
                            val isFilled = i < pinInput.length
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isFilled) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceVariant
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                                        shape = CircleShape
                                    )
                            )
                        }
                    }
                } else {
                    Text(
                        text = "ارسم النقش لتسجيل الدخول",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                // Error / Lockout Messages
                AnimatedVisibility(visible = lockoutSeconds > 0) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                    ) {
                        Text(
                            text = "تم قفل الدخول لتكرار الأخطاء. حاول مجدداً بعد: $lockoutSeconds ثانية",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp)
                        )
                    }
                }

                AnimatedVisibility(visible = invalidationNotice != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .testTag("biometric_invalidation_notice")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = invalidationNotice ?: "",
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { viewModel.biometricSettings.clearInvalidationNotice() },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = errorMessage != null && lockoutSeconds <= 0) {
                    Text(
                        text = errorMessage ?: "",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 10.dp).testTag("login_error_text")
                    )
                }
            }

            // Bottom: Pattern Board OR Large Arabic Numeric Keypad
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (isPatternModeActive) {
                    com.example.ui.components.PatternLockView(
                        showPath = showPatternPath,
                        enabled = lockoutSeconds <= 0 && !isSubmitting,
                        onComplete = { drawnPattern ->
                            val user = selectedUser ?: return@PatternLockView
                            if (lockoutSeconds > 0) {
                                errorMessage = "النظام مقفل مؤقتاً. انتظر $lockoutSeconds ثانية"
                                return@PatternLockView
                            }
                            if (drawnPattern.size < com.example.ui.components.PatternLockUtils.MIN_PATTERN_DOTS) {
                                errorMessage = com.example.ui.components.PatternLockUtils.MSG_PATTERN_TOO_SHORT
                                return@PatternLockView
                            }
                            isSubmitting = true
                            errorMessage = null
                            viewModel.loginWithPattern(user.id, drawnPattern) { success, err ->
                                isSubmitting = false
                                if (success) {
                                    onLoginSuccess()
                                } else {
                                    errorMessage = err ?: com.example.ui.components.PatternLockUtils.MSG_PATTERN_INVALID
                                }
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedButton(
                        onClick = {
                            forcePinMode = true
                            errorMessage = null
                        },
                        modifier = Modifier
                            .fillMaxWidth(0.85f)
                            .height(46.dp)
                            .testTag("use_pin_mode_btn"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Pin, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("استخدام رمز PIN", fontWeight = FontWeight.Bold)
                    }
                } else {
                    val keys = listOf(
                        listOf("1", "2", "3"),
                        listOf("4", "5", "6"),
                        listOf("7", "8", "9"),
                        listOf("C", "0", "DEL")
                    )

                    keys.forEach { row ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            row.forEach { key ->
                                KeypadButton(
                                    text = key,
                                    enabled = lockoutSeconds <= 0 && !isSubmitting,
                                    onClick = {
                                        errorMessage = null
                                        when (key) {
                                            "C" -> pinInput = ""
                                            "DEL" -> if (pinInput.isNotEmpty()) pinInput = pinInput.dropLast(1)
                                            else -> {
                                                if (pinInput.length < 8) {
                                                    pinInput += key
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }

                    if (selectedUserMissingPin) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth(0.85f)
                                .padding(bottom = 8.dp)
                                .testTag("login_no_pin_contact_admin_msg")
                        ) {
                            Text(
                                text = "اطلب من المدير تعيين رقمك",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Button(
                        onClick = { submitPin() },
                        enabled = !selectedUserMissingPin && pinInput.length >= 4 && lockoutSeconds <= 0 && !isSubmitting,
                        modifier = Modifier
                            .fillMaxWidth(0.85f)
                            .height(50.dp)
                            .testTag("login_submit_btn"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(
                                text = "تسجيل الدخول",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }

                    if (canUsePatternForSelectedUser) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                forcePinMode = false
                                pinInput = ""
                                errorMessage = null
                            },
                            modifier = Modifier
                                .fillMaxWidth(0.85f)
                                .height(46.dp)
                                .testTag("use_pattern_mode_btn"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.GridOn, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("الدخول بالنقش", fontWeight = FontWeight.Bold)
                        }
                    }
                }

                if (canUseBiometricForSelectedUser && selectedUser != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { selectedUser?.let { triggerBiometricLogin(it) } },
                        modifier = Modifier
                            .fillMaxWidth(0.85f)
                            .height(46.dp)
                            .testTag("login_biometric_btn"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Fingerprint,
                            contentDescription = "الدخول بالبصمة",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (biometricCapability == com.example.core.security.BiometricCapability.WEAK_ONLY) {
                                "الدخول بالوجه (${selectedUser?.fullName ?: ""})"
                            } else {
                                "الدخول بالبصمة (${selectedUser?.fullName ?: ""})"
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (appLockEnabled) {
                        TextButton(
                            onClick = { showForgotPinDialog = true },
                            modifier = Modifier.testTag("login_forgot_pin_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.LockReset,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "نسيت كلمة المرور",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }

                    TextButton(
                        onClick = onHelpClick,
                        modifier = Modifier.testTag("login_help_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "للمساعدة",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
    }

    if (showForgotPinDialog && selectedUser != null) {
        ForgotPinDialog(
            user = selectedUser!!,
            viewModel = viewModel,
            onDismiss = { showForgotPinDialog = false },
            onRecoverySuccess = {
                showForgotPinDialog = false
                pinInput = ""
                onLoginSuccess()
            }
        )
    }

    // Note: Users whose PIN has not been set by the store manager (blank pinHash/pinSalt)
    // see the 'اطلب من المدير تعيين رقمك' notice instead of setting an unauthenticated local PIN.

    // Mandatory Change PIN Dialog (mustChangePin / first login with 1234)
    if (renderMustChangeDialog && mustChangePinUser != null) {
        MustChangePinDialog(
            user = mustChangePinUser!!,
            viewModel = viewModel,
            onSuccess = {
                onLoginSuccess()
            }
        )
    }
}

@Composable
private fun FirstTimeLocalPinSetupDialog(
    user: UserEntity,
    authManager: com.example.core.security.AuthManager,
    onDismiss: () -> Unit,
    onSuccess: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.LockReset, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = {
            Text(
                text = "تعيين رمز PIN محلي لأول مرة",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "مرحباً ${user.fullName}. هذا الحساب قادم من المزامنة السحابية ولا يُنقل رمز PIN عبر السحابة لأسباب أمنية. اختر رمز PIN محلياً لهذا الجهاز (4 إلى 8 أرقام، ولا يُقبل 1234).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = newPin,
                    onValueChange = { if (it.length <= 8 && it.all { ch -> ch.isDigit() }) { newPin = it; errorMsg = null } },
                    label = { Text("رمز PIN الجديد") },
                    singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("first_time_pin_input")
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { if (it.length <= 8 && it.all { ch -> ch.isDigit() }) { confirmPin = it; errorMsg = null } },
                    label = { Text("تأكيد رمز PIN") },
                    singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("first_time_pin_confirm_input")
                )
                if (errorMsg != null) {
                    Text(
                        text = errorMsg!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isSaving && newPin.length >= 4 && confirmPin.length >= 4,
                onClick = {
                    isSaving = true
                    errorMsg = null
                    scope.launch {
                        val res = authManager.setupFirstTimeLocalPin(user.id, newPin, confirmPin)
                        isSaving = false
                        if (res.isSuccess) {
                            onSuccess()
                        } else {
                            errorMsg = res.exceptionOrNull()?.message ?: "تعذر حفظ رمز PIN"
                        }
                    }
                },
                modifier = Modifier.testTag("first_time_pin_save_btn")
            ) {
                Text("حفظ والدخول")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("تبديل المستخدم")
            }
        }
    )
}

@Composable
fun ForgotPinDialog(
    user: UserEntity,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onRecoverySuccess: () -> Unit
) {
    val isAdmin = user.role == UserRole.ADMIN.name
    val questions = remember(user.id) {
        if (isAdmin) viewModel.getRecoveryQuestions(user.id) else null
    }
    var answer1 by remember { mutableStateOf("") }
    var answer2 by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag("forgot_pin_dialog")
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.LockReset,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "استرداد كلمة المرور (${user.fullName})",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }

                if (!isAdmin) {
                    Text(
                        text = "اطلب من المدير إعادة تعيين رقمك",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("forgot_pin_employee_msg")
                    )
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("forgot_pin_close_btn")
                    ) {
                        Text("حسناً")
                    }
                } else if (questions == null) {
                    Text(
                        text = "لم يتم ضبط أسئلة استرداد؛ اطلب مساعدة مدير آخر أو استعد نسخة احتياطية",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("forgot_pin_no_questions_msg")
                    )
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("forgot_pin_close_btn")
                    ) {
                        Text("إغلاق")
                    }
                } else {
                    Text(
                        text = "أجب عن سؤالي الاسترداد معًا لتعيين كلمة مرور جديدة:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Text(
                        text = "السؤال الأول: ${questions.first}",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    OutlinedTextField(
                        value = answer1,
                        onValueChange = {
                            answer1 = it
                            errorMsg = null
                        },
                        label = { Text("إجابة السؤال الأول") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("recovery_answer1_input")
                    )

                    Text(
                        text = "السؤال الثاني: ${questions.second}",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    OutlinedTextField(
                        value = answer2,
                        onValueChange = {
                            answer2 = it
                            errorMsg = null
                        },
                        label = { Text("إجابة السؤال الثاني") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("recovery_answer2_input")
                    )

                    HorizontalDivider()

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
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("recovery_new_pin_input")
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("recovery_confirm_pin_input")
                    )

                    if (errorMsg != null) {
                        Text(
                            text = errorMsg ?: "",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.testTag("recovery_error_text")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("forgot_pin_close_btn")
                        ) {
                            Text("إلغاء")
                        }
                        Button(
                            onClick = {
                                isSaving = true
                                viewModel.resetAdminPinWithRecovery(
                                    userId = user.id,
                                    answer1 = answer1,
                                    answer2 = answer2,
                                    newPin = newPin,
                                    confirmPin = confirmPin
                                ) { success, err ->
                                    isSaving = false
                                    if (success) {
                                        onRecoverySuccess()
                                    } else {
                                        errorMsg = err ?: "الإجابات غير صحيحة"
                                    }
                                }
                            },
                            enabled = !isSaving && answer1.isNotBlank() && answer2.isNotBlank() && newPin.length >= 4 && confirmPin.length >= 4,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("recovery_submit_btn")
                        ) {
                            Text("استرداد وتعيين")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeypadButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (text == "C" || text == "DEL") MaterialTheme.colorScheme.surfaceVariant
        else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (text == "C" || text == "DEL") MaterialTheme.colorScheme.onSurfaceVariant
        else MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier
            .size(68.dp)
            .testTag("keypad_$text")
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (text == "DEL") {
                Icon(
                    Icons.AutoMirrored.Filled.Backspace,
                    contentDescription = "مسح",
                    modifier = Modifier.size(24.dp)
                )
            } else {
                Text(
                    text = text,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = if (text == "C") 20.sp else 24.sp
                    )
                )
            }
        }
    }
}

@Composable
fun MustChangePinDialog(
    user: UserEntity,
    viewModel: MainViewModel,
    onSuccess: () -> Unit
) {
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var dialogError by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    androidx.activity.compose.BackHandler(enabled = true) {
        // Cannot bypass or close mandatory PIN change dialog via Back button
    }

    Dialog(
        onDismissRequest = { /* Cannot dismiss without changing PIN */ },
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false
        )
    ) {
        androidx.activity.compose.BackHandler(enabled = true) {
            // Cannot bypass or close mandatory PIN change dialog via Back button
        }
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag("must_change_pin_dialog")
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.size(56.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "تغيير رمز PIN إجباري",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )

                Text(
                    text = "مرحباً ${user.fullName}، لأسباب أمنية يجب تعيين رمز PIN جديد مكون من 4 إلى 8 أرقام (يمنع استخدام 1234 أو أرقام مكررة).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 8.dp)
                )

                OutlinedTextField(
                    value = newPin,
                    onValueChange = { if (it.length <= 8 && it.all { char -> char.isDigit() }) newPin = it },
                    label = { Text("رمز PIN الجديد (4-8 أرقام)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("new_pin_input")
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { if (it.length <= 8 && it.all { char -> char.isDigit() }) confirmPin = it },
                    label = { Text("تأكيد رمز PIN الجديد") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("confirm_pin_input")
                )

                if (dialogError != null) {
                    Text(
                        text = dialogError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .testTag("must_change_pin_error")
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Button(
                    onClick = {
                        if (newPin != confirmPin) {
                            dialogError = "رمزي PIN غير متطابقين"
                            return@Button
                        }
                        isSaving = true
                        dialogError = null
                        viewModel.changeUserPin(
                            userId = user.id,
                            newPin = newPin,
                            onSuccess = {
                                isSaving = false
                                onSuccess()
                            },
                            onError = { err ->
                                isSaving = false
                                dialogError = err
                            }
                        )
                    },
                    enabled = newPin.length >= 4 && confirmPin.length >= 4 && !isSaving,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_new_pin_btn"),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("حفظ ومتابعة", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
