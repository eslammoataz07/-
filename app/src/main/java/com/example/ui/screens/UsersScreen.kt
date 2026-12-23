package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.AuditLogEntity
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.components.EmptyState
import com.example.ui.components.FabSafeAnimatedVisibility
import com.example.ui.components.StatusBadge
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.fabSafeContentPadding
import com.example.ui.components.rememberFabVisibility
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsersScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    var selectedTab by remember { mutableIntStateOf(0) }
    var auditLogsLimit by remember { mutableIntStateOf(50) }
    val users by viewModel.users.collectAsStateWithLifecycle()
    val totalAuditLogsCount by viewModel.totalAuditLogsCount.collectAsStateWithLifecycle()
    val auditLogsFlow = remember(auditLogsLimit, selectedTab) {
        if (selectedTab == 1) viewModel.getAuditLogsPaged(auditLogsLimit)
        else kotlinx.coroutines.flow.flowOf(emptyList())
    }
    val auditLogs by auditLogsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    val cloudSyncState by viewModel.cloudSyncManager.state.collectAsStateWithLifecycle()
    val pendingUserIds = cloudSyncState.pendingRowIdsByTable[com.example.cloud.SyncTableRegistry.TABLE_USERS].orEmpty()

    var showUserDialog by remember { mutableStateOf(false) }
    var userToEdit by remember { mutableStateOf<UserEntity?>(null) }
    var isNewUser by remember { mutableStateOf(false) }
    var showUnprotectedUsersWarning by remember { mutableStateOf(false) }

    var userToDelete by remember { mutableStateOf<UserEntity?>(null) }
    var showResetPinDialog by remember { mutableStateOf<UserEntity?>(null) }
    var userFormServerError by remember { mutableStateOf<String?>(null) }
    val enabledBiometricUserIds by viewModel.biometricSettings.enabledUserIds.collectAsStateWithLifecycle()
    val globalBiometricEnabled by viewModel.biometricSettings.globalBiometricEnabled.collectAsStateWithLifecycle()
    val usersListState = rememberLazyListState()
    val fabVisible = rememberFabVisibility(usersListState)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("المستخدمون وسجل العمليات", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        },
        floatingActionButton = {
            if (selectedTab == 0 && (currentUser?.role == UserRole.ADMIN.name || currentUser?.hasPermission(Permissions.USERS_MANAGE) == true)) {
                FabSafeAnimatedVisibility(visible = fabVisible) {
                    FloatingActionButton(
                        onClick = {
                            userToEdit = UserEntity(
                                username = "",
                                fullName = "",
                                role = UserRole.SALES.name,
                                permissions = Permissions.getDefaultPermissionsForRole(UserRole.SALES).joinToString(",")
                            )
                            isNewUser = true
                            showUserDialog = true
                        },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.testTag("add_user_fab")
                    ) {
                        Icon(Icons.Default.PersonAdd, contentDescription = "إضافة موظف")
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("users_screen")
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("الموظفون (${users.size})") },
                    icon = { Icon(Icons.Default.People, contentDescription = null) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("سجل العمليات ($totalAuditLogsCount)") },
                    icon = { Icon(Icons.Default.HistoryEdu, contentDescription = null) }
                )
            }

            if (selectedTab == 0) {
                LazyColumn(
                    state = usersListState,
                    contentPadding = fabSafeContentPadding(horizontal = 16.dp, top = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(users, key = { it.id }, contentType = { "user" }) { user ->
                        val isCurrent = currentUser?.id == user.id
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                else MaterialTheme.colorScheme.surface
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .padding(14.dp)
                                    .fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            user.fullName,
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                        )
                                        if (isCurrent) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            StatusBadge(text = "الحالي", color = MaterialTheme.colorScheme.primary)
                                        }
                                        if (!user.isActive) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            StatusBadge(text = "معطل", color = MaterialTheme.colorScheme.error)
                                        }
                                        if (globalBiometricEnabled && enabledBiometricUserIds.contains(user.id) && user.isActive && !user.mustChangePin) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            StatusBadge(text = "بصمة مفعلة", color = Color(0xFF00897B))
                                        }
                                        if (user.id in pendingUserIds) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Box(modifier = Modifier.testTag("pending_sync_badge_${user.id}")) {
                                                StatusBadge(text = "مزامنة معلّقة", color = Color(0xFFD97706))
                                            }
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        "اسم الدخول: ${user.username} • الدور: ${UserRole.getArabicNameFor(user.role)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (user.mustChangePin) {
                                        Text(
                                            "مطلوب تغيير رمز PIN عند الدخول القادم",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    // Reset PIN button for admin
                                    if (currentUser?.role == UserRole.ADMIN.name) {
                                        IconButton(
                                            onClick = { showResetPinDialog = user },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("reset_pin_btn_${user.username}")
                                        ) {
                                            Icon(
                                                Icons.Default.Password,
                                                contentDescription = "إعادة تعيين PIN",
                                                tint = MaterialTheme.colorScheme.secondary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }

                                    // Edit button (non-admin cannot edit ADMIN accounts)
                                    val canEditTarget = currentUser?.role == UserRole.ADMIN.name ||
                                            (currentUser?.hasPermission(Permissions.USERS_MANAGE) == true && user.role != UserRole.ADMIN.name)
                                    if (canEditTarget) {
                                        IconButton(
                                            onClick = {
                                                userToEdit = user
                                                isNewUser = false
                                                userFormServerError = null
                                                showUserDialog = true
                                            },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("edit_user_btn_${user.username}")
                                        ) {
                                            Icon(
                                                Icons.Default.Edit,
                                                contentDescription = "تعديل",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }

                                    // Delete/Deactivate button
                                    if (currentUser?.role == UserRole.ADMIN.name && user.id != currentUser?.id) {
                                        IconButton(
                                            onClick = { userToDelete = user },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("delete_user_btn_${user.username}")
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "حذف أو تعطيل",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Audit Logs
                val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
                if (auditLogs.isEmpty()) {
                    EmptyState(
                        icon = Icons.Default.HistoryEdu,
                        title = "سجل العمليات فارغ",
                        message = "يتم تسجيل كل إضافة وتعديل وفاتورة بيع تلقائياً لضمان النزاهة والمراجعة"
                    )
                } else {
                    LazyColumn(
                        contentPadding = fabSafeContentPadding(horizontal = 16.dp, top = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(auditLogs, key = { it.id }, contentType = { "audit_log" }) { log ->
                            Card(
                                shape = RoundedCornerShape(10.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(log.action, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                        Text(df.format(Date(log.timestamp)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(log.details, style = MaterialTheme.typography.bodySmall)
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text("المستخدم: ${log.userName}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (totalAuditLogsCount > auditLogs.size) {
                            item(key = "load_more_audit_logs") {
                                OutlinedButton(
                                    onClick = { auditLogsLimit += 50 },
                                    modifier = Modifier.fillMaxWidth().testTag("load_more_audit_logs_button")
                                ) {
                                    Text("عرض المزيد (${auditLogs.size} / $totalAuditLogsCount)")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // User Form Dialog (Add / Edit)
    if (showUserDialog && userToEdit != null) {
        val wasNew = isNewUser
        UserFormDialog(
            user = userToEdit!!,
            isNew = isNewUser,
            viewModel = viewModel,
            actorUser = currentUser,
            existingUsers = users,
            externalError = userFormServerError,
            onDismiss = {
                userFormServerError = null
                showUserDialog = false
            },
            onSave = { updatedUser, newPin ->
                userFormServerError = null
                viewModel.saveUser(
                    user = updatedUser,
                    newPin = newPin,
                    isNew = wasNew,
                    onError = { err -> userFormServerError = err }
                ) {
                    userFormServerError = null
                    showUserDialog = false
                    if (wasNew && !appLockEnabled) {
                        showUnprotectedUsersWarning = true
                    }
                }
            }
        )
    }

    if (showUnprotectedUsersWarning) {
        AlertDialog(
            onDismissRequest = { showUnprotectedUsersWarning = false },
            modifier = Modifier.testTag("users_unprotected_warning_dialog"),
            icon = {
                Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFD97706))
            },
            title = {
                Text("تنبيه بخصوص حسابات الموظفين", fontWeight = FontWeight.Bold)
            },
            text = {
                Text("حسابات الموظفين لن تعمل إلا بعد تفعيل كلمة المرور من إعدادات الأمان")
            },
            confirmButton = {
                Button(
                    onClick = { showUnprotectedUsersWarning = false },
                    modifier = Modifier.testTag("users_unprotected_warning_ok_btn")
                ) {
                    Text("حسناً، فهمت")
                }
            }
        )
    }

    // Delete / Deactivate Confirmation Dialog
    if (userToDelete != null) {
        val target = userToDelete!!
        AlertDialog(
            onDismissRequest = { userToDelete = null },
            title = { Text("حذف أو تعطيل المستخدم") },
            text = {
                Text("هل أنت متأكد من حذف حساب ${target.fullName}؟ إذا كان للمستخدم عمليات مسجلة (فواتير، سجلات تدقيق) فسيتم تعطيل حسابه لمنع ضياع البيانات التاريخية.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteUser(target)
                        userToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("تأكيد العملية")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { userToDelete = null }) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Admin Reset PIN Dialog
    if (showResetPinDialog != null) {
        val target = showResetPinDialog!!
        var tempPin by remember(target.id) { mutableStateOf("") }
        var serverError by remember(target.id) { mutableStateOf<String?>(null) }
        var isResetting by remember(target.id) { mutableStateOf(false) }

        val pinValidation = remember(tempPin) {
            com.example.core.security.AuthManager.validatePinStrength(tempPin)
        }
        val livePinError = if (tempPin.isNotEmpty() && pinValidation.isFailure) {
            pinValidation.exceptionOrNull()?.message
        } else {
            null
        }
        val displayedError = livePinError ?: serverError

        AlertDialog(
            onDismissRequest = {
                if (!isResetting) showResetPinDialog = null
            },
            modifier = Modifier.testTag("reset_pin_dialog"),
            title = { Text("إعادة تعيين رمز PIN") },
            text = {
                Column {
                    Text("تعيين رمز PIN مؤقت وقوي للمستخدم ${target.fullName}. سيلتزم المستخدم بتغييره عند أول تسجيل دخول.")
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = tempPin,
                        onValueChange = { input ->
                            if (input.length <= 8 && input.all { c -> c.isDigit() }) {
                                tempPin = input
                                serverError = null
                            }
                        },
                        label = { Text("رمز PIN المؤقت (4-8 أرقام، غير مكرر أو متسلسل)") },
                        isError = displayedError != null,
                        supportingText = {
                            if (displayedError != null) {
                                Text(
                                    text = displayedError,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("reset_pin_error")
                                )
                            }
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reset_pin_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val validRes = com.example.core.security.AuthManager.validatePinStrength(tempPin)
                        if (validRes.isFailure) {
                            serverError = validRes.exceptionOrNull()?.message
                            return@Button
                        }
                        isResetting = true
                        viewModel.saveUser(
                            user = target,
                            newPin = validRes.getOrThrow(),
                            isNew = false,
                            onError = { err ->
                                isResetting = false
                                serverError = err
                            }
                        ) {
                            isResetting = false
                            showResetPinDialog = null
                        }
                    },
                    enabled = pinValidation.isSuccess && !isResetting,
                    modifier = Modifier.testTag("reset_pin_confirm_btn")
                ) {
                    Text("إعادة التعيين")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showResetPinDialog = null },
                    enabled = !isResetting
                ) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
fun UserFormDialog(
    user: UserEntity,
    isNew: Boolean,
    viewModel: MainViewModel? = null,
    actorUser: UserEntity? = viewModel?.currentUser?.collectAsState()?.value,
    existingUsers: List<UserEntity> = viewModel?.users?.collectAsState()?.value ?: emptyList(),
    externalError: String? = null,
    onDismiss: () -> Unit,
    onSave: (UserEntity, String?) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()

    // If actorUser is null (e.g., standalone UI test), treat as full ADMIN
    val isActorAdmin = actorUser == null || actorUser.role == UserRole.ADMIN.name

    fun canGrantPermission(permKey: String): Boolean {
        if (isActorAdmin) return true
        return Permissions.canActorGrantPermission(actorUser!!, permKey)
    }

    var fullName by remember(user.id) { mutableStateOf(user.fullName) }
    var username by remember(user.id) { mutableStateOf(user.username) }
    var newPinInput by remember(user.id, isNew) { mutableStateOf("") }
    var localError by remember(user.id) { mutableStateOf<String?>(null) }
    var selectedRole by remember(user.id, user.role) { mutableStateOf(user.role) }
    var isActive by remember(user.id, user.isActive) { mutableStateOf(user.isActive) }

    val normalizedUsername = remember(username) {
        com.example.core.security.AuthManager.normalizeUsername(username)
    }
    val usernameValidation = remember(username) {
        com.example.core.security.AuthManager.validateUsername(username)
    }
    val duplicateUsernameUser = remember(normalizedUsername, existingUsers, user.id) {
        if (normalizedUsername.isEmpty()) null
        else existingUsers.firstOrNull {
            it.id != user.id && com.example.core.security.AuthManager.normalizeUsername(it.username) == normalizedUsername
        }
    }
    val usernameErrorMessage = when {
        username.isNotBlank() && usernameValidation.isFailure -> usernameValidation.exceptionOrNull()?.message
        duplicateUsernameUser != null -> "اسم المستخدم «${duplicateUsernameUser.username}» مستخدم بالفعل (حتى لو كان معطلاً)"
        else -> null
    }

    val pinValidation = remember(newPinInput) {
        com.example.core.security.AuthManager.validatePinStrength(newPinInput)
    }
    val pinErrorMessage = if ((isNew || newPinInput.isNotBlank()) && newPinInput.isNotEmpty() && pinValidation.isFailure) {
        pinValidation.exceptionOrNull()?.message
    } else {
        null
    }
    val isPinValidForSave = if (isNew) pinValidation.isSuccess else (newPinInput.isBlank() || pinValidation.isSuccess)
    val isFormValid = fullName.isNotBlank() &&
        usernameValidation.isSuccess &&
        duplicateUsernameUser == null &&
        isPinValidForSave
    val formError = localError ?: externalError

    // Track the base template role (SALES, WAREHOUSE, ACCOUNTANT) so we can show
    // "مخصص (معدّل من: ...)" and switch back if permissions match the template again.
    var baseTemplateRole by remember(user.id, user.role) {
        val initialRole = UserRole.fromString(user.role)
        mutableStateOf(
            if (initialRole in Permissions.TEMPLATE_ROLES) initialRole else null
        )
    }

    var dependencyNotice by remember(user.id) { mutableStateOf<String?>(null) }

    // Accurately load saved permissions
    var currentPermissions by remember(user.id, user.permissions, user.role) {
        val rawInitial = user.getEffectivePermissions()
        val initialPerms = if (isNew && !isActorAdmin) {
            rawInitial.filter { canGrantPermission(it) }.toSet()
        } else {
            rawInitial
        }
        mutableStateOf(initialPerms)
    }

    // Helper to update permissions and automatically switch between template role and CUSTOM
    fun updatePermissionsWithRoleSync(newPerms: Set<String>) {
        val normalized = Permissions.normalize(newPerms)
        currentPermissions = normalized
        if (selectedRole != UserRole.ADMIN.name) {
            selectedRole = Permissions.resolveRoleForPermissions(normalized, baseTemplateRole).name
        }
    }

    val enabledBiometricUserIds = viewModel?.biometricSettings?.enabledUserIds?.collectAsState()?.value ?: emptySet()
    val isBiometricEnabledForUser = enabledBiometricUserIds.contains(user.id)
    var showBiometricAdminDialog by remember { mutableStateOf(false) }
    var biometricAdminPin by remember { mutableStateOf("") }
    var biometricDialogError by remember { mutableStateOf<String?>(null) }

    val roles = remember(isActorAdmin) {
        buildList {
            if (isActorAdmin) add(UserRole.ADMIN.name)
            add(UserRole.SALES.name)
            add(UserRole.WAREHOUSE.name)
            add(UserRole.ACCOUNTANT.name)
            add(UserRole.CUSTOM.name)
        }
    }

    val isPermissionsEditable = selectedRole != UserRole.ADMIN.name

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .fillMaxHeight(0.92f)
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .fillMaxSize()
            ) {
                Text(
                    text = if (isNew) "إضافة مستخدم / موظف" else "تعديل بيانات الموظف",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )

                val grouped = remember(isActorAdmin, actorUser?.id, user.id, currentPermissions) {
                    Permissions.getAllDefinitions()
                        .filter { def -> isActorAdmin || canGrantPermission(def.key) || (actorUser?.id == user.id && currentPermissions.contains(def.key)) }
                        .groupBy { it.group }
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .testTag("user_form_scroll_list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (formError != null) {
                        item {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("user_form_error")
                            ) {
                                Text(
                                    text = formError,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }

                    item {
                        OutlinedTextField(
                            value = fullName,
                            onValueChange = {
                                fullName = it
                                localError = null
                            },
                            label = { Text("الاسم بالكامل *") },
                            modifier = Modifier.fillMaxWidth().testTag("user_fullname_input"),
                            singleLine = true
                        )
                    }

                    item {
                        OutlinedTextField(
                            value = username,
                            onValueChange = {
                                username = it
                                localError = null
                            },
                            label = { Text("اسم المستخدم (للدخول) *") },
                            isError = usernameErrorMessage != null,
                            supportingText = {
                                if (usernameErrorMessage != null) {
                                    Text(
                                        text = usernameErrorMessage,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.testTag("user_username_error")
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("user_username_input"),
                            singleLine = true
                        )
                    }

                    item {
                        OutlinedTextField(
                            value = newPinInput,
                            onValueChange = { input ->
                                if (input.length <= 8 && input.all { c -> c.isDigit() }) {
                                    newPinInput = input
                                    localError = null
                                }
                            },
                            label = {
                                Text(if (isNew) "رمز PIN المؤقت (4-8 أرقام، قوي) *" else "تعيين PIN جديد (اتركه فارغاً للإبقاء على الحالي)")
                            },
                            isError = pinErrorMessage != null,
                            supportingText = {
                                if (pinErrorMessage != null) {
                                    Text(
                                        text = pinErrorMessage,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.testTag("user_pin_error")
                                    )
                                } else if (isNew || newPinInput.isNotBlank()) {
                                    Text("سيُطلب من الموظف تغيير الرمز عند أول تسجيل دخول")
                                }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("user_pin_input"),
                            singleLine = true
                        )
                    }

                    item {
                        Text("الدور الوظيفي:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            roles.forEach { r ->
                                FilterChip(
                                    selected = selectedRole == r,
                                    onClick = {
                                        dependencyNotice = null
                                        when (r) {
                                            UserRole.ADMIN.name -> {
                                                selectedRole = UserRole.ADMIN.name
                                                baseTemplateRole = null
                                                currentPermissions = Permissions.getAllPermissions().toSet()
                                            }
                                            UserRole.CUSTOM.name -> {
                                                // Copy current role's permissions instead of starting empty
                                                val copied = if (selectedRole == UserRole.ADMIN.name) {
                                                    Permissions.getAllPermissions().filter { canGrantPermission(it) }.toSet()
                                                } else {
                                                    currentPermissions.filter { canGrantPermission(it) }.toSet()
                                                }
                                                selectedRole = UserRole.CUSTOM.name
                                                currentPermissions = copied
                                            }
                                            else -> {
                                                val targetRole = UserRole.fromString(r)
                                                baseTemplateRole = targetRole
                                                val defaults = Permissions.getDefaultPermissionsForRole(targetRole)
                                                    .filter { canGrantPermission(it) }
                                                    .toSet()
                                                currentPermissions = defaults
                                                selectedRole = Permissions.resolveRoleForPermissions(defaults, targetRole).name
                                            }
                                        }
                                    },
                                    label = { Text(UserRole.getArabicNameFor(r), fontSize = 12.sp) },
                                    modifier = Modifier.testTag("role_chip_$r")
                                )
                            }
                        }

                        if (selectedRole == UserRole.CUSTOM.name && baseTemplateRole != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "مخصص (معدّل من: ${baseTemplateRole!!.getArabicName()})",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.testTag("custom_modified_from_label")
                            )
                        }
                    }

                    // Permissions Header + Reset to Role Defaults Button
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (selectedRole == UserRole.CUSTOM.name) "تخصيص الصلاحيات (دور مخصص):" else "الصلاحيات الممنوحة لهذا الدور:",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            val resetTargetRole = baseTemplateRole ?: UserRole.fromString(selectedRole).takeIf { it in Permissions.TEMPLATE_ROLES }
                            if (isPermissionsEditable && resetTargetRole != null) {
                                TextButton(
                                    onClick = {
                                        dependencyNotice = null
                                        val defaults = Permissions.getDefaultPermissionsForRole(resetTargetRole)
                                            .filter { canGrantPermission(it) }
                                            .toSet()
                                        currentPermissions = defaults
                                        selectedRole = Permissions.resolveRoleForPermissions(defaults, resetTargetRole).name
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.testTag("reset_role_defaults_btn")
                                ) {
                                    Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("إعادة الضبط للافتراضي", fontSize = 11.sp)
                                }
                            }
                        }

                        if (dependencyNotice != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("perm_dependency_notice")
                            ) {
                                Row(
                                    modifier = Modifier.padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.Info,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = dependencyNotice!!,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer
                                    )
                                }
                            }
                        }
                    }

                    grouped.forEach { (groupName, perms) ->
                        item {
                            val selectedInGroup = perms.count { currentPermissions.contains(it.key) }
                            val totalInGroup = perms.size
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = groupName,
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "($selectedInGroup من $totalInGroup)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.testTag("group_counter_$groupName")
                                            )
                                        }
                                        if (isPermissionsEditable) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                TextButton(
                                                    onClick = {
                                                        val grantableKeys = perms.map { it.key }.filter { canGrantPermission(it) }
                                                        val deps = grantableKeys.flatMap { Permissions.getRequiredDependencies(it) }
                                                            .filter { canGrantPermission(it) }
                                                            .toSet()
                                                        val missingDeps = deps - currentPermissions - grantableKeys.toSet()
                                                        if (missingDeps.isNotEmpty()) {
                                                            dependencyNotice = "تمت إضافة الصلاحيات المعتمدة تلقائياً: ${missingDeps.joinToString("، ") { Permissions.getPermissionDescription(it) }}"
                                                        }
                                                        updatePermissionsWithRoleSync(currentPermissions + grantableKeys + deps)
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                                    modifier = Modifier
                                                        .height(28.dp)
                                                        .testTag("group_select_all_$groupName")
                                                ) {
                                                    Text("تحديد الكل", fontSize = 11.sp)
                                                }
                                                TextButton(
                                                    onClick = {
                                                        val groupKeys = perms.map { it.key }.toSet()
                                                        updatePermissionsWithRoleSync(currentPermissions - groupKeys)
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                                    modifier = Modifier
                                                        .height(28.dp)
                                                        .testTag("group_clear_all_$groupName")
                                                ) {
                                                    Text("إلغاء الكل", fontSize = 11.sp)
                                                }
                                            }
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    perms.forEach { def ->
                                        val isChecked = currentPermissions.contains(def.key)
                                        val canToggleThis = isPermissionsEditable && (canGrantPermission(def.key) || isChecked)
                                        val isSensitive = Permissions.isSensitivePermission(def.key)

                                        fun handleToggle(wantChecked: Boolean) {
                                            if (!canToggleThis) return
                                            if (wantChecked) {
                                                if (!canGrantPermission(def.key)) return
                                                val requiredDeps = Permissions.getRequiredDependencies(def.key)
                                                    .filter { canGrantPermission(it) }
                                                val newlyAddedDeps = requiredDeps - currentPermissions
                                                if (newlyAddedDeps.isNotEmpty()) {
                                                    dependencyNotice = "تمت إضافة الصلاحيات المعتمدة تلقائياً: ${newlyAddedDeps.joinToString("، ") { Permissions.getPermissionDescription(it) }} (مطلوبة لـ ${def.label})"
                                                } else {
                                                    dependencyNotice = null
                                                }
                                                updatePermissionsWithRoleSync(currentPermissions + def.key + requiredDeps)
                                            } else {
                                                dependencyNotice = null
                                                updatePermissionsWithRoleSync(currentPermissions - def.key)
                                            }
                                        }

                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable(enabled = canToggleThis) {
                                                    handleToggle(!isChecked)
                                                }
                                                .padding(vertical = 3.dp)
                                        ) {
                                            Checkbox(
                                                checked = isChecked,
                                                onCheckedChange = { checked ->
                                                    handleToggle(checked)
                                                },
                                                enabled = canToggleThis,
                                                modifier = Modifier.testTag("perm_checkbox_${def.key}")
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = def.label,
                                                style = MaterialTheme.typography.bodySmall,
                                                modifier = Modifier.weight(1f)
                                            )
                                            if (isChecked && isSensitive) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Surface(
                                                    color = MaterialTheme.colorScheme.errorContainer,
                                                    shape = RoundedCornerShape(6.dp),
                                                    modifier = Modifier.testTag("sensitive_badge_${def.key}")
                                                ) {
                                                    Text(
                                                        text = "صلاحية حساسة",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = isActive,
                                onCheckedChange = { isActive = it },
                                modifier = Modifier.testTag("user_active_switch")
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (isActive) "حساب نشط" else "حساب معطل")
                        }
                    }

                    // Biometric Enrollment Section per User
                    if (viewModel != null) {
                        item {
                            val isAppLockedEnabled = viewModel.appLockEnabled.collectAsState().value
                            val canToggleBiometric = isAppLockedEnabled && !isNew && isActive && !user.mustChangePin && newPinInput.isBlank()
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                            Icon(Icons.Default.Fingerprint, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "السماح بالدخول بالبصمة لهذا المستخدم",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                            )
                                        }
                                        Switch(
                                            checked = isBiometricEnabledForUser && canToggleBiometric,
                                            enabled = canToggleBiometric || isBiometricEnabledForUser,
                                            onCheckedChange = { wantEnable ->
                                                if (wantEnable) {
                                                    biometricAdminPin = ""
                                                    biometricDialogError = null
                                                    showBiometricAdminDialog = true
                                                } else {
                                                    viewModel.disableBiometricForUser(user)
                                                }
                                            },
                                            modifier = Modifier.testTag("user_biometric_switch")
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = com.example.core.security.BiometricSettingsManager.SHARED_BIOMETRIC_WARNING,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.testTag("user_biometric_warning")
                                    )
                                    if (!canToggleBiometric) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = if (!isAppLockedEnabled) "يرجى تفعيل كلمة المرور من إعدادات الأمان أولاً قبل تفعيل البصمة."
                                            else if (isNew) "احفظ المستخدم أولاً وقم بتغيير الرمز الافتراضي قبل تفعيل البصمة."
                                            else if (user.mustChangePin || newPinInput.isNotBlank()) "لا يمكن تفعيل البصمة لمستخدم مطالب بتغيير رمز PIN."
                                            else "الحساب معطل حالياً.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = {
                            if (!isFormValid) {
                                localError = usernameErrorMessage ?: pinErrorMessage ?: "يرجى استكمال الحقول المطلوبة بشكل صحيح"
                                return@Button
                            }
                            val resolvedRole = if (selectedRole == UserRole.ADMIN.name) {
                                UserRole.ADMIN.name
                            } else {
                                Permissions.resolveRoleForPermissions(currentPermissions, baseTemplateRole).name
                            }
                            val updatedPermissions = if (resolvedRole == UserRole.ADMIN.name) {
                                Permissions.getAllPermissions().joinToString(",")
                            } else {
                                Permissions.normalize(currentPermissions).joinToString(",")
                            }
                            val updated = user.copy(
                                fullName = fullName.trim(),
                                username = normalizedUsername,
                                role = resolvedRole,
                                permissions = updatedPermissions,
                                isActive = isActive
                            )
                            val pinToSave = newPinInput.trim().ifBlank { null }?.let {
                                com.example.util.PhoneNumberFormatter.normalizeArabicDigits(it)
                            }
                            onSave(updated, pinToSave)
                        },
                        enabled = isFormValid,
                        modifier = Modifier.weight(1.5f).testTag("save_user_btn")
                    ) {
                        Text("حفظ المستخدم")
                    }
                }
            }
        }
    }

    if (showBiometricAdminDialog && viewModel != null) {
        AlertDialog(
            onDismissRequest = { showBiometricAdminDialog = false },
            title = { Text("تفعيل الدخول بالبصمة") },
            text = {
                Column {
                    Text(
                        text = com.example.core.security.BiometricSettingsManager.SHARED_BIOMETRIC_WARNING,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("أدخل رمز PIN للمدير ثم صادق بالبصمة لتأكيد التفعيل للمستخدم: ${user.fullName}")
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = biometricAdminPin,
                        onValueChange = { if (it.length <= 8 && it.all { c -> c.isDigit() }) biometricAdminPin = it },
                        label = { Text("رمز PIN للمدير") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("biometric_admin_pin_input")
                    )
                    if (biometricDialogError != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(biometricDialogError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            val adminRes = viewModel.verifyAdminPin(biometricAdminPin, "تفعيل البصمة للمستخدم ${user.fullName}")
                            if (adminRes.isFailure) {
                                biometricDialogError = adminRes.exceptionOrNull()?.message ?: "رمز PIN للمدير غير صحيح"
                                return@launch
                            }
                            val adminUser = adminRes.getOrThrow()
                            val capability = viewModel.biometricAuthenticator.checkCapability(context)
                            val allowWeak = viewModel.biometricSettings.isUserEligibleForWeakBiometric(user) &&
                                    capability == com.example.core.security.BiometricCapability.WEAK_ONLY
                            val cipherRes = viewModel.biometricSettings.getCipherForPrompt(allowWeakFallback = allowWeak)
                            if (cipherRes.isFailure) {
                                biometricDialogError = cipherRes.exceptionOrNull()?.message ?: "تعذر تهيئة مفتاح البصمة"
                                return@launch
                            }
                            val activity = context as? androidx.fragment.app.FragmentActivity
                            viewModel.biometricAuthenticator.authenticate(
                                activity = activity,
                                title = "تأكيد تفعيل البصمة",
                                subtitle = "صادق بالبصمة لتفعيل الدخول للمستخدم ${user.fullName}",
                                allowWeakBiometric = allowWeak,
                                cipher = cipherRes.getOrNull()
                            ) { authResult ->
                                when (authResult) {
                                    is com.example.core.security.BiometricAuthResult.Success -> {
                                        viewModel.enableBiometricForUser(user, adminUser) { success, err ->
                                            if (success) {
                                                showBiometricAdminDialog = false
                                            } else {
                                                biometricDialogError = err
                                            }
                                        }
                                    }
                                    is com.example.core.security.BiometricAuthResult.Cancelled -> {
                                        biometricDialogError = "تم إلغاء التحقق من البصمة"
                                    }
                                    is com.example.core.security.BiometricAuthResult.Failed -> {
                                        biometricDialogError = "فشل التحقق من البصمة"
                                    }
                                    is com.example.core.security.BiometricAuthResult.Error -> {
                                        biometricDialogError = authResult.message
                                    }
                                    is com.example.core.security.BiometricAuthResult.KeyInvalidated -> {
                                        biometricDialogError = authResult.message
                                    }
                                }
                            }
                        }
                    },
                    modifier = Modifier.testTag("confirm_enable_biometric_btn")
                ) {
                    Text("تأكيد وتفعيل")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showBiometricAdminDialog = false }) {
                    Text("إلغاء")
                }
            }
        )
    }
}
