package com.example

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import com.example.data.model.ItemType
import com.example.data.model.Permissions
import com.example.data.model.SaleEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.components.CalculatorDialog
import com.example.ui.components.SimpleAlertsDialog
import com.example.ui.components.UserSwitchBadge
import com.example.ui.components.WidthClass
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.rememberWidthClass
import com.example.ui.navigation.AppScreen
import com.example.ui.screens.*
import com.example.ui.theme.MatgariTheme

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.util.DisplayRefreshRateHelper
import com.example.util.applyPreferredRefreshRate

class MainActivity : FragmentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val pendingDeepLinkScreen = kotlinx.coroutines.flow.MutableStateFlow<AppScreen?>(null)
    private val pendingDeepLinkSettingsPage = kotlinx.coroutines.flow.MutableStateFlow<SettingsPage?>(null)
    private val pendingDeepLinkNoteId = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    private fun handleNavigationIntent(incomingIntent: android.content.Intent?) {
        val target = incomingIntent?.getStringExtra(com.example.util.AutoBackupManager.EXTRA_OPEN_SCREEN)
        if (target == com.example.util.AutoBackupManager.EXTRA_OPEN_SCREEN_BACKUP) {
            pendingDeepLinkScreen.value = AppScreen.Backup
            incomingIntent.removeExtra(com.example.util.AutoBackupManager.EXTRA_OPEN_SCREEN)
        }
        val syncTarget = incomingIntent?.getStringExtra(com.example.cloud.CloudSyncManager.EXTRA_OPEN_SCREEN)
        if (syncTarget == com.example.cloud.CloudSyncManager.EXTRA_OPEN_SCREEN_CLOUD_SYNC) {
            pendingDeepLinkSettingsPage.value = SettingsPage.CLOUD
            pendingDeepLinkScreen.value = AppScreen.Settings
            incomingIntent.removeExtra(com.example.cloud.CloudSyncManager.EXTRA_OPEN_SCREEN)
            incomingIntent.removeExtra(com.example.cloud.CloudSyncManager.EXTRA_FOCUS_REAUTH)
        }
        val openNoteId = incomingIntent?.getStringExtra(com.example.util.NoteReminderScheduler.EXTRA_OPEN_NOTE_ID)
        if (!openNoteId.isNullOrBlank()) {
            pendingDeepLinkNoteId.value = openNoteId
            incomingIntent.removeExtra(com.example.util.NoteReminderScheduler.EXTRA_OPEN_NOTE_ID)
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNavigationIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        val app = application as? MatgariApp
        if (app?.isDatabaseReady() == true) {
            app.cloudSyncManager.startForegroundSync(lifecycleScope)
            if (app.lanSyncPrefs.hubModeEnabled && !com.example.cloud.lan.LanHubForegroundService.state.value.isRunning) {
                com.example.cloud.lan.LanHubForegroundService.startSafe(this)
            }
            app.lanPeerAutoSyncController.startForeground()
        }
    }

    override fun onResume() {
        super.onResume()
        val highRefresh = DisplayRefreshRateHelper.isHighRefreshRateEnabledNonBlocking()
        applyPreferredRefreshRate(this, highRefresh)
        com.example.util.PerfDiagnostics.attachToActivity(this)
    }

    override fun onStop() {
        super.onStop()
        val app = application as? MatgariApp
        if (app?.isDatabaseReady() == true) {
            app.cloudSyncManager.stopForegroundSync()
            app.lanPeerAutoSyncController.stopForeground()
            viewModel.invalidateScreenReauth()
        }
    }

    override fun onDestroy() {
        com.example.util.PerfDiagnostics.detachFromActivity(this)
        super.onDestroy()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val highRefresh = DisplayRefreshRateHelper.isHighRefreshRateEnabledNonBlocking()
        applyPreferredRefreshRate(this, highRefresh)
        com.example.util.PerfDiagnostics.attachToActivity(this)
        enableEdgeToEdge()
        handleNavigationIntent(intent)

        setContent {
            val matgariApp = application as? MatgariApp
            val dbFailure by matgariApp?.dbStartupFailure?.collectAsStateWithLifecycle()
                ?: remember { mutableStateOf<DbStartupFailure?>(null) }

            if (dbFailure != null) {
                MatgariTheme {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        DatabaseStartupErrorScreen(
                            failure = dbFailure!!,
                            onRetry = { matgariApp?.retryDatabaseStartup() }
                        )
                    }
                }
            } else {
                LaunchedEffect(matgariApp) {
                    androidx.compose.runtime.withFrameNanos { }
                    matgariApp?.onFirstScreenDisplayed()
                }
                MatgariRootApp(
                    viewModel = viewModel,
                    pendingDeepLinkScreen = pendingDeepLinkScreen,
                    pendingDeepLinkSettingsPage = pendingDeepLinkSettingsPage,
                    pendingDeepLinkNoteId = pendingDeepLinkNoteId
                )
            }
        }
    }
}

@Composable
fun DatabaseStartupErrorScreen(
    failure: DbStartupFailure,
    onRetry: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("db_startup_error_screen"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.size(84.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (failure.isDiskFull) Icons.Default.SdStorage else Icons.Default.ErrorOutline,
                        contentDescription = "خطأ في قاعدة البيانات",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(44.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = if (failure.isDiskFull) "مساحة التخزين ممتلئة" else "تعذر فتح قاعدة البيانات",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("db_startup_error_title")
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = failure.messageAr,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            if (failure.technicalSummary.isNotBlank()) {
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = failure.technicalSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onRetry,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("db_startup_retry_btn")
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("إعادة المحاولة")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatgariRootApp(
    viewModel: MainViewModel,
    pendingDeepLinkScreen: kotlinx.coroutines.flow.MutableStateFlow<AppScreen?> = remember {
        kotlinx.coroutines.flow.MutableStateFlow(null)
    },
    pendingDeepLinkSettingsPage: kotlinx.coroutines.flow.MutableStateFlow<SettingsPage?> = remember {
        kotlinx.coroutines.flow.MutableStateFlow(null)
    },
    pendingDeepLinkNoteId: kotlinx.coroutines.flow.MutableStateFlow<String?> = remember {
        kotlinx.coroutines.flow.MutableStateFlow(null)
    }
) {
    MatgariTheme {
        // Ensure RTL for Arabic Interface
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            val deepLinkScreen by pendingDeepLinkScreen.collectAsStateWithLifecycle()
            val deepLinkSettingsPage by pendingDeepLinkSettingsPage.collectAsStateWithLifecycle()
            val deepLinkNoteId by pendingDeepLinkNoteId.collectAsStateWithLifecycle()
            val settingsPageSaver = remember {
                androidx.compose.runtime.saveable.Saver<SettingsPage?, String>(
                    save = { it?.name.orEmpty() },
                    restore = { raw -> if (raw.isBlank()) null else SettingsPage.entries.firstOrNull { it.name == raw } }
                )
            }
            var currentScreen by rememberSaveable(stateSaver = AppScreen.Saver) {
                mutableStateOf(pendingDeepLinkScreen.value ?: AppScreen.Dashboard)
            }
            var pendingSettingsTargetPage by rememberSaveable(stateSaver = settingsPageSaver) {
                mutableStateOf<SettingsPage?>(null)
            }
            var previousScreen by rememberSaveable(stateSaver = AppScreen.Saver) {
                mutableStateOf<AppScreen>(AppScreen.Dashboard)
            }
            var lastNonProtectedScreen by rememberSaveable(stateSaver = AppScreen.Saver) {
                mutableStateOf<AppScreen>(AppScreen.Dashboard)
            }
            var reauthTicker by remember { mutableLongStateOf(0L) }

                    LaunchedEffect(deepLinkScreen, deepLinkSettingsPage) {
                        deepLinkSettingsPage?.let { page ->
                            pendingSettingsTargetPage = page
                            pendingDeepLinkSettingsPage.value = null
                        }
                        deepLinkScreen?.let { targetScreen ->
                            currentScreen = targetScreen
                            pendingDeepLinkScreen.value = null
                        }
                    }

                    LaunchedEffect(currentScreen) {
                        com.example.util.PerfDiagnostics.setCurrentScreen(currentScreen.title)
                        com.example.util.LocalCrashLogger.setCurrentScreen(currentScreen.title)
                        if (currentScreen !is AppScreen.Settings && currentScreen !is AppScreen.Backup) {
                            lastNonProtectedScreen = currentScreen
                        }
                        if (previousScreen != currentScreen) {
                            if (previousScreen is AppScreen.Settings || previousScreen is AppScreen.Backup) {
                                viewModel.invalidateScreenReauth()
                            }
                            previousScreen = currentScreen
                        }
                    }

                    LaunchedEffect(currentScreen) {
                        if (currentScreen is AppScreen.Settings || currentScreen is AppScreen.Backup) {
                            while (true) {
                                reauthTicker = System.currentTimeMillis()
                                kotlinx.coroutines.delay(1000)
                            }
                        }
                    }

                    var selectedSaleForDetails by remember { mutableStateOf<SaleEntity?>(null) }
                    var showUserSwitchDialog by rememberSaveable { mutableStateOf(false) }
                    var showGlobalSearchDialog by rememberSaveable { mutableStateOf(false) }
                    var showGlobalQuickActions by rememberSaveable { mutableStateOf(false) }
                    var showSimpleAlertsDialog by rememberSaveable { mutableStateOf(false) }
                    var showCalculatorDialog by rememberSaveable { mutableStateOf(false) }
                    var showNotesDialog by rememberSaveable { mutableStateOf(false) }
                    var activeDeepLinkNoteId by rememberSaveable { mutableStateOf<String?>(null) }
                    var preselectedBarcodeProductIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }

                    LaunchedEffect(deepLinkNoteId) {
                        if (!deepLinkNoteId.isNullOrBlank()) {
                            activeDeepLinkNoteId = deepLinkNoteId
                            showNotesDialog = true
                            pendingDeepLinkNoteId.value = null
                        }
                    }

                    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
                    val hasDueNoteReminder by viewModel.hasDueNoteReminder.collectAsStateWithLifecycle()
                    val isLocked by viewModel.isLocked.collectAsStateWithLifecycle()
                    val isAuthReady by viewModel.isAuthReady.collectAsStateWithLifecycle()
                    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
                    val skipScreenReauth by viewModel.skipScreenReauthAfterUnlock.collectAsStateWithLifecycle()
                    val passwordResetNotice by viewModel.passwordResetNotice.collectAsStateWithLifecycle()
                    val pendingPinChangeUser by viewModel.pendingPinChangeUser.collectAsStateWithLifecycle()
                    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
                    val users by viewModel.users.collectAsStateWithLifecycle()
                    val lowStockCount by viewModel.lowStockAlertCount.collectAsStateWithLifecycle()
                    val customerDebtsCount by viewModel.customerDebtsAlertCount.collectAsStateWithLifecycle()
                    val supplierDebtsCount by viewModel.supplierDebtsAlertCount.collectAsStateWithLifecycle()

                    LaunchedEffect(appLockEnabled, currentUser?.id, isAuthReady) {
                        if (!isAuthReady || (!appLockEnabled && currentUser == null)) {
                            viewModel.authManager.syncInitialSecurityState()
                        }
                    }

                    // Inactivity auto-lock listener
                    LaunchedEffect(settings?.inactivityLockMinutes) {
                        val lockMins = settings?.inactivityLockMinutes ?: 0
                        if (lockMins > 0) {
                            while (true) {
                                viewModel.authManager.checkInactivityAutoLock(lockMins)
                                kotlinx.coroutines.delay(15000)
                            }
                        }
                    }

                    val totalAlerts = lowStockCount + customerDebtsCount + supplierDebtsCount

                    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
                    val snackbarHostState = remember { SnackbarHostState() }

                    // Display snackbar messages
                    LaunchedEffect(snackbarMessage) {
                        snackbarMessage?.let { msg ->
                            snackbarHostState.showSnackbar(msg)
                            viewModel.clearMessage()
                        }
                    }

                    // Handle back presses when inside sub-screens
                    val isSubScreen = currentScreen !is AppScreen.Dashboard &&
                            currentScreen !is AppScreen.Pos &&
                            currentScreen !is AppScreen.Products &&
                            currentScreen !is AppScreen.Customers &&
                            currentScreen !is AppScreen.More

                    if (isSubScreen) {
                        BackHandler {
                            currentScreen = AppScreen.More
                        }
                    }

                    var showHelpAboutBeforeLogin by rememberSaveable { mutableStateOf(false) }

                    LaunchedEffect(pendingPinChangeUser?.id) {
                        if (pendingPinChangeUser != null) {
                            showHelpAboutBeforeLogin = false
                            showUserSwitchDialog = false
                            showGlobalSearchDialog = false
                            showGlobalQuickActions = false
                            showSimpleAlertsDialog = false
                            showCalculatorDialog = false
                            showNotesDialog = false
                        }
                    }

                    if (pendingPinChangeUser != null) {
                        BackHandler(enabled = true) {
                            // Consume back press while mandatory PIN change is pending
                        }
                    }

                    val isSessionBlocked = appLockEnabled && (
                            isLocked ||
                            currentUser == null ||
                            pendingPinChangeUser != null ||
                            currentUser?.mustChangePin == true
                    )

                    if (!isAuthReady) {
                        AuthStartupLoadingScreen(
                            storeName = settings?.storeName?.ifBlank { "متجري" } ?: "متجري"
                        )
                    } else if (isSessionBlocked) {
                        if (showHelpAboutBeforeLogin && pendingPinChangeUser == null) {
                            AboutScreen(onBack = { showHelpAboutBeforeLogin = false })
                        } else {
                            LoginScreen(
                                viewModel = viewModel,
                                onLoginSuccess = {
                                    showHelpAboutBeforeLogin = false
                                },
                                onHelpClick = {
                                    if (pendingPinChangeUser == null) {
                                        showHelpAboutBeforeLogin = true
                                    }
                                },
                                renderMustChangeDialog = false
                            )
                        }
                    } else {
                        Scaffold(
                            modifier = Modifier.fillMaxSize(),
                            contentWindowInsets = WindowInsets.safeDrawing,
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                        topBar = {
                            if (!isSubScreen) {
                                TopAppBar(
                                    title = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(vertical = 4.dp)
                                        ) {
                                            androidx.compose.foundation.Image(
                                                painter = androidx.compose.ui.res.painterResource(id = R.drawable.app_logo),
                                                contentDescription = "شعار متجري",
                                                modifier = Modifier
                                                    .size(38.dp)
                                                    .testTag("top_bar_app_logo")
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column {
                                                Text(
                                                    text = settings?.storeName?.ifBlank { "متجري" } ?: "متجري",
                                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1
                                                )
                                                Text(
                                                    text = "إدارة المبيعات والمخزون الذكية",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    },
                                    actions = {
                                        IconButton(
                                            onClick = { showGlobalQuickActions = true },
                                            modifier = Modifier.testTag("global_quick_action_button")
                                        ) {
                                            Icon(
                                                Icons.Default.AddCircle,
                                                contentDescription = "إجراءات سريعة",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        IconButton(
                                            onClick = { showSimpleAlertsDialog = true },
                                            modifier = Modifier.testTag("global_alerts_button")
                                        ) {
                                            BadgedBox(
                                                badge = {
                                                    if (totalAlerts > 0) {
                                                        Badge(
                                                            containerColor = MaterialTheme.colorScheme.error
                                                        ) {
                                                            Text("$totalAlerts")
                                                        }
                                                    }
                                                }
                                            ) {
                                                Icon(
                                                    imageVector = if (totalAlerts > 0) Icons.Default.NotificationsActive else Icons.Default.Notifications,
                                                    contentDescription = "التنبيهات",
                                                    tint = if (totalAlerts > 0) Color(0xFFE65100) else MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                        }
                                        if (currentUser != null) {
                                            IconButton(
                                                onClick = { showNotesDialog = true },
                                                modifier = Modifier.testTag("topbar_notes_btn")
                                            ) {
                                                BadgedBox(
                                                    badge = {
                                                        if (hasDueNoteReminder) {
                                                            Badge(
                                                                containerColor = MaterialTheme.colorScheme.error,
                                                                modifier = Modifier
                                                                    .size(8.dp)
                                                                    .testTag("topbar_notes_due_dot")
                                                            )
                                                        }
                                                    }
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.StickyNote2,
                                                        contentDescription = "الملاحظات",
                                                        tint = MaterialTheme.colorScheme.onSurface
                                                    )
                                                }
                                            }
                                            IconButton(
                                                onClick = { showCalculatorDialog = true },
                                                modifier = Modifier.testTag("topbar_calculator_btn")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Calculate,
                                                    contentDescription = "آلة حاسبة",
                                                    tint = MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = { showGlobalSearchDialog = true },
                                            modifier = Modifier.testTag("global_search_button")
                                        ) {
                                            Icon(Icons.Default.Search, contentDescription = "بحث شامل")
                                        }
                                        if (appLockEnabled) {
                                            UserSwitchBadge(
                                                user = currentUser,
                                                onSwitchClick = { showUserSwitchDialog = true },
                                                onLockClick = { viewModel.lockApp() }
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                    },
                                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
                                )
                            }
                        },
                        bottomBar = {
                            val widthClass = rememberWidthClass()
                            if (!isSubScreen && widthClass == WidthClass.COMPACT) {
                                NavigationBar(
                                    tonalElevation = 6.dp,
                                    modifier = Modifier.testTag("bottom_nav_bar")
                                ) {
                                    NavigationBarItem(
                                        selected = currentScreen is AppScreen.Dashboard,
                                        onClick = { currentScreen = AppScreen.Dashboard },
                                        icon = { Icon(Icons.Default.Dashboard, contentDescription = "الرئيسية") },
                                        label = { Text("الرئيسية") },
                                        modifier = Modifier.testTag("nav_dashboard")
                                    )
                                    if (AppScreen.canAccess(currentUser, AppScreen.Pos)) {
                                        NavigationBarItem(
                                            selected = currentScreen is AppScreen.Pos,
                                            onClick = { currentScreen = AppScreen.Pos },
                                            icon = { Icon(Icons.Default.PointOfSale, contentDescription = "المبيعات") },
                                            label = { Text("المبيعات") },
                                            modifier = Modifier.testTag("nav_pos")
                                        )
                                    }
                                    if (AppScreen.canAccess(currentUser, AppScreen.Products)) {
                                        NavigationBarItem(
                                            selected = currentScreen is AppScreen.Products,
                                            onClick = { currentScreen = AppScreen.Products },
                                            icon = { Icon(Icons.Default.Category, contentDescription = "الأصناف") },
                                            label = { Text("الأصناف") },
                                            modifier = Modifier.testTag("nav_products")
                                        )
                                    }
                                    if (AppScreen.canAccess(currentUser, AppScreen.Customers)) {
                                        NavigationBarItem(
                                            selected = currentScreen is AppScreen.Customers,
                                            onClick = { currentScreen = AppScreen.Customers },
                                            icon = { Icon(Icons.Default.People, contentDescription = "العملاء") },
                                            label = { Text("العملاء") },
                                            modifier = Modifier.testTag("nav_customers")
                                        )
                                    }
                                    NavigationBarItem(
                                        selected = currentScreen is AppScreen.More,
                                        onClick = { currentScreen = AppScreen.More },
                                        icon = { Icon(Icons.Default.Menu, contentDescription = "المزيد") },
                                        label = { Text("المزيد") },
                                        modifier = Modifier.testTag("nav_more")
                                    )
                                }
                            }
                        }
                    ) { innerPadding ->
                        val widthClass = rememberWidthClass()
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                        ) {
                            if (!isSubScreen && widthClass != WidthClass.COMPACT) {
                                NavigationRail(
                                    modifier = Modifier.testTag("nav_rail")
                                ) {
                                    NavigationRailItem(
                                        selected = currentScreen is AppScreen.Dashboard,
                                        onClick = { currentScreen = AppScreen.Dashboard },
                                        icon = { Icon(Icons.Default.Dashboard, contentDescription = "الرئيسية") },
                                        label = { Text("الرئيسية") },
                                        modifier = Modifier.testTag("nav_dashboard")
                                    )
                                    if (AppScreen.canAccess(currentUser, AppScreen.Pos)) {
                                        NavigationRailItem(
                                            selected = currentScreen is AppScreen.Pos,
                                            onClick = { currentScreen = AppScreen.Pos },
                                            icon = { Icon(Icons.Default.PointOfSale, contentDescription = "المبيعات") },
                                            label = { Text("المبيعات") },
                                            modifier = Modifier.testTag("nav_pos")
                                        )
                                    }
                                    if (AppScreen.canAccess(currentUser, AppScreen.Products)) {
                                        NavigationRailItem(
                                            selected = currentScreen is AppScreen.Products,
                                            onClick = { currentScreen = AppScreen.Products },
                                            icon = { Icon(Icons.Default.Category, contentDescription = "الأصناف") },
                                            label = { Text("الأصناف") },
                                            modifier = Modifier.testTag("nav_products")
                                        )
                                    }
                                    if (AppScreen.canAccess(currentUser, AppScreen.Customers)) {
                                        NavigationRailItem(
                                            selected = currentScreen is AppScreen.Customers,
                                            onClick = { currentScreen = AppScreen.Customers },
                                            icon = { Icon(Icons.Default.People, contentDescription = "العملاء") },
                                            label = { Text("العملاء") },
                                            modifier = Modifier.testTag("nav_customers")
                                        )
                                    }
                                    NavigationRailItem(
                                        selected = currentScreen is AppScreen.More,
                                        onClick = { currentScreen = AppScreen.More },
                                        icon = { Icon(Icons.Default.Menu, contentDescription = "المزيد") },
                                        label = { Text("المزيد") },
                                        modifier = Modifier.testTag("nav_more")
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                contentAlignment = Alignment.TopCenter
                            ) {
                                val isWideFullScreen = currentScreen is AppScreen.Pos || currentScreen is AppScreen.Dashboard
                                Box(
                                    modifier = if (widthClass != WidthClass.COMPACT && !isWideFullScreen) {
                                        Modifier.widthIn(max = 840.dp).fillMaxSize()
                                    } else {
                                        Modifier.fillMaxSize()
                                    }
                                ) {
                                    val isProtectedScreen = appLockEnabled && (currentScreen is AppScreen.Settings || currentScreen is AppScreen.Backup)
                                    val isReauthValid = !isProtectedScreen || ((reauthTicker >= 0L || skipScreenReauth) && viewModel.isScreenReauthenticated())

                                    if (currentUser != null && !AppScreen.canAccess(currentUser, currentScreen)) {
                                        AccessDeniedScreen(
                                            screen = currentScreen,
                                            currentUser = currentUser,
                                            onBackToDashboard = { currentScreen = AppScreen.Dashboard }
                                        )
                                    } else if (isProtectedScreen && !isReauthValid) {
                                        ScreenReauthGate(
                                            screen = currentScreen,
                                            currentUser = currentUser,
                                            viewModel = viewModel,
                                            onCancel = {
                                                currentScreen = lastNonProtectedScreen
                                            }
                                        )
                                    } else {
                                        when (currentScreen) {
                                            is AppScreen.Dashboard -> {
                                                DashboardScreen(
                                                    viewModel = viewModel,
                                                    onNavigateToPos = { currentScreen = AppScreen.Pos },
                                                    onNavigateToProducts = { currentScreen = AppScreen.Products },
                                                    onNavigateToCustomers = { currentScreen = AppScreen.Customers },
                                                    onNavigateToExpenses = { currentScreen = AppScreen.ExpensesIncome },
                                                    onNavigateToInventory = { currentScreen = AppScreen.Inventory },
                                                    onNavigateToOrders = { currentScreen = AppScreen.Orders },
                                                    onNavigateToPurchases = { currentScreen = AppScreen.Purchases },
                                                    onNavigateToSuppliers = { currentScreen = AppScreen.Suppliers },
                                                    onSelectSale = { sale ->
                                                        selectedSaleForDetails = sale
                                                        currentScreen = AppScreen.Pos
                                                    },
                                                    onNavigateToBackup = { currentScreen = AppScreen.Backup },
                                                    onNavigateToCloudSync = {
                                                        pendingSettingsTargetPage = SettingsPage.CLOUD
                                                        currentScreen = AppScreen.Settings
                                                    },
                                                    onNavigateToConflicts = {
                                                        pendingSettingsTargetPage = SettingsPage.CONFLICTS
                                                        currentScreen = AppScreen.Settings
                                                    }
                                                )
                                            }
                                            is AppScreen.Pos -> {
                                                PosScreen(
                                                    viewModel = viewModel,
                                                    initialSelectedSale = selectedSaleForDetails,
                                                    onClearSelectedSale = { selectedSaleForDetails = null }
                                                )
                                            }
                                            is AppScreen.Products -> {
                                                ProductsScreen(
                                                    viewModel = viewModel,
                                                    onOpenBarcodePrinting = { selectedIds ->
                                                        preselectedBarcodeProductIds = selectedIds
                                                        currentScreen = AppScreen.BarcodePrint
                                                    }
                                                )
                                            }
                                            is AppScreen.BarcodePrint -> {
                                                BarcodePrintScreen(
                                                    viewModel = viewModel,
                                                    initialSelectedProductIds = preselectedBarcodeProductIds,
                                                    onBack = { currentScreen = AppScreen.Products }
                                                )
                                            }
                                            is AppScreen.Customers -> {
                                                CustomersScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.Dashboard })
                                            }
                                            is AppScreen.Inventory -> {
                                                InventoryScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.More })
                                            }
                                            is AppScreen.Orders -> {
                                                OrdersScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.More })
                                            }
                                            is AppScreen.More -> {
                                                MoreScreen(
                                                    currentUser = currentUser,
                                                    onNavigate = { screen -> currentScreen = screen }
                                                )
                                            }
                                            is AppScreen.Purchases -> {
                                                PurchasesScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.More })
                                            }
                                            is AppScreen.Suppliers -> {
                                                SuppliersScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.More })
                                            }
                                            is AppScreen.Accounts -> {
                                                AccountsScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.More })
                                            }
                                            is AppScreen.ExpensesIncome -> {
                                                ExpensesIncomeScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.More })
                                            }
                                            is AppScreen.Returns -> {
                                                ReturnsScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.More })
                                            }
                                            is AppScreen.Reports -> {
                                                ReportsScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.More })
                                            }
                                            is AppScreen.ActivityLog -> {
                                                ActivityLogScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.More })
                                            }
                                            is AppScreen.Users -> {
                                                UsersScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.More })
                                            }
                                            is AppScreen.Backup -> {
                                                BackupScreen(viewModel = viewModel, onBack = { currentScreen = AppScreen.More })
                                            }
                                            is AppScreen.Settings -> {
                                                SettingsScreen(
                                                    viewModel = viewModel,
                                                    onBack = { currentScreen = AppScreen.More },
                                                    onNavigateToUsers = { currentScreen = AppScreen.Users },
                                                    onNavigateToBackup = { currentScreen = AppScreen.Backup },
                                                    onNavigateToConflictTarget = { target ->
                                                        when (target) {
                                                            ConflictActionTarget.INVENTORY -> currentScreen = AppScreen.Inventory
                                                            ConflictActionTarget.PRODUCTS -> currentScreen = AppScreen.Products
                                                            ConflictActionTarget.CUSTOMERS -> currentScreen = AppScreen.Customers
                                                            ConflictActionTarget.SALES -> currentScreen = AppScreen.Pos
                                                            ConflictActionTarget.ORDERS -> currentScreen = AppScreen.Orders
                                                            ConflictActionTarget.PURCHASES -> currentScreen = AppScreen.Purchases
                                                            ConflictActionTarget.USERS -> currentScreen = AppScreen.Users
                                                            ConflictActionTarget.MEDIA -> {
                                                                pendingSettingsTargetPage = SettingsPage.MEDIA
                                                                currentScreen = AppScreen.Settings
                                                            }
                                                            ConflictActionTarget.NONE -> Unit
                                                        }
                                                    },
                                                    initialPage = pendingSettingsTargetPage ?: SettingsPage.HUB,
                                                    onInitialPageConsumed = { pendingSettingsTargetPage = null }
                                                )
                                            }
                                            is AppScreen.About -> {
                                                AboutScreen(onBack = { currentScreen = AppScreen.More })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Global Quick Actions Dialog
                    if (showGlobalQuickActions) {
                        QuickActionsMenuDialog(
                            currentUser = currentUser,
                            onDismiss = { showGlobalQuickActions = false },
                            onQuickSale = {
                                showGlobalQuickActions = false
                                currentScreen = AppScreen.Pos
                            },
                            onQuickOrder = {
                                showGlobalQuickActions = false
                                currentScreen = AppScreen.Orders
                            },
                            onQuickProduct = {
                                showGlobalQuickActions = false
                                currentScreen = AppScreen.Products
                            },
                            onQuickCustomer = {
                                showGlobalQuickActions = false
                                currentScreen = AppScreen.Customers
                            },
                            onQuickSupplier = {
                                showGlobalQuickActions = false
                                currentScreen = AppScreen.Suppliers
                            },
                            onQuickPurchase = {
                                showGlobalQuickActions = false
                                currentScreen = AppScreen.Purchases
                            },
                            onQuickExpense = {
                                showGlobalQuickActions = false
                                currentScreen = AppScreen.ExpensesIncome
                            },
                            onQuickIncome = {
                                showGlobalQuickActions = false
                                currentScreen = AppScreen.ExpensesIncome
                            }
                        )
                    }

                    // User Switcher Dialog
                    if (showUserSwitchDialog) {
                        UserSwitchDialog(
                            users = users,
                            currentUser = currentUser,
                            onSelectUser = { user ->
                                showUserSwitchDialog = false
                                viewModel.switchUser(user.id)
                            },
                            onManageUsers = {
                                showUserSwitchDialog = false
                                currentScreen = AppScreen.Users
                            },
                            onDismiss = { showUserSwitchDialog = false }
                        )
                    }

                    // Global Search Dialog
                    if (showGlobalSearchDialog) {
                        GlobalSearchDialog(
                            viewModel = viewModel,
                            onDismiss = { showGlobalSearchDialog = false },
                            onNavigateToProduct = {
                                showGlobalSearchDialog = false
                                currentScreen = AppScreen.Products
                            },
                            onNavigateToCustomer = {
                                showGlobalSearchDialog = false
                                currentScreen = AppScreen.Customers
                            },
                            onNavigateToSupplier = {
                                showGlobalSearchDialog = false
                                currentScreen = AppScreen.Suppliers
                            },
                            onNavigateToOrder = {
                                showGlobalSearchDialog = false
                                currentScreen = AppScreen.Orders
                            },
                            onNavigateToInvoice = { sale ->
                                showGlobalSearchDialog = false
                                selectedSaleForDetails = sale
                                currentScreen = AppScreen.Pos
                            }
                        )
                    }

                    // Simple Alerts Dialog (lazy-loads filtered alert lists only when open)
                    if (showSimpleAlertsDialog) {
                        val alertProducts by remember(viewModel) { viewModel.observeLowStockAlertItems() }
                            .collectAsStateWithLifecycle(initialValue = emptyList())
                        val alertCustomers by remember(viewModel) { viewModel.observeCustomersWithDebtAlert() }
                            .collectAsStateWithLifecycle(initialValue = emptyList())
                        val alertSuppliers by remember(viewModel) { viewModel.observeSuppliersWithDebtAlert() }
                            .collectAsStateWithLifecycle(initialValue = emptyList())
                        SimpleAlertsDialog(
                            products = alertProducts,
                            customers = alertCustomers,
                            suppliers = alertSuppliers,
                            currency = settings?.currencySymbol ?: "ج.م",
                            onNavigateToProducts = {
                                showSimpleAlertsDialog = false
                                currentScreen = AppScreen.Products
                            },
                            onNavigateToCustomers = {
                                showSimpleAlertsDialog = false
                                currentScreen = AppScreen.Customers
                            },
                            onNavigateToSuppliers = {
                                showSimpleAlertsDialog = false
                                currentScreen = AppScreen.Suppliers
                            },
                            onDismiss = { showSimpleAlertsDialog = false }
                        )
                    }

                    // Calculator Dialog
                    if (showCalculatorDialog && currentUser != null) {
                        CalculatorDialog(
                            onDismiss = { showCalculatorDialog = false }
                        )
                    }

                    // Notes Dialog
                    if (showNotesDialog && currentUser != null) {
                        NotesDialog(
                            viewModel = viewModel,
                            initialOpenNoteId = activeDeepLinkNoteId,
                            onInitialNoteHandled = { activeDeepLinkNoteId = null },
                            onDismiss = {
                                showNotesDialog = false
                                activeDeepLinkNoteId = null
                            }
                        )
                    }
                    } // End of else block

                    // Root-level Mandatory Change PIN Dialog: always visible and non-bypassable while pendingPinChangeUser != null
                    val activePendingUser = if (appLockEnabled) {
                        pendingPinChangeUser ?: currentUser?.takeIf { it.mustChangePin }
                    } else null
                    if (activePendingUser != null) {
                        MustChangePinDialog(
                            user = activePendingUser,
                            viewModel = viewModel,
                            onSuccess = {
                                showHelpAboutBeforeLogin = false
                            }
                        )
                    }

                    // Prominent notice after password reset via recovery questions
                    if (passwordResetNotice != null && activePendingUser == null && !isSessionBlocked) {
                        AlertDialog(
                            onDismissRequest = { viewModel.dismissPasswordResetNotice() },
                            modifier = Modifier.testTag("password_reset_notice_dialog"),
                            icon = {
                                Icon(
                                    Icons.Default.SecurityUpdateWarning,
                                    contentDescription = null,
                                    tint = Color(0xFFD97706)
                                )
                            },
                            title = {
                                Text("تنبيه أمني هام", fontWeight = FontWeight.Bold)
                            },
                            text = {
                                Text(passwordResetNotice ?: "")
                            },
                            confirmButton = {
                                Button(
                                    onClick = { viewModel.dismissPasswordResetNotice() },
                                    modifier = Modifier.testTag("password_reset_notice_dismiss_btn")
                                ) {
                                    Text("حسناً، فهمت")
                                }
                            }
                        )
                    }

                    // Optional biometric suggestion after first mandatory PIN change or enabling password
                    val biometricSuggestionUser by viewModel.biometricSuggestionUser.collectAsStateWithLifecycle()
                    if (biometricSuggestionUser != null && pendingPinChangeUser == null && appLockEnabled) {
                        BiometricSuggestionDialog(
                            user = biometricSuggestionUser!!,
                            viewModel = viewModel,
                            onDismiss = { viewModel.dismissBiometricSuggestion() }
                        )
                    }
                }
            }
}

@Composable
fun UserSwitchDialog(
    users: List<UserEntity>,
    currentUser: UserEntity?,
    onSelectUser: (UserEntity) -> Unit,
    onManageUsers: () -> Unit = {},
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("تبديل المستخدم الحالي", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }

                Spacer(modifier = Modifier.height(12.dp))

                users.forEach { user ->
                    val isCurrent = user.id == currentUser?.id
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clickable { onSelectUser(user) },
                        colors = CardDefaults.cardColors(
                            containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp).fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(user.fullName, fontWeight = FontWeight.Bold)
                                Text("الدور: ${UserRole.getArabicNameFor(user.role)}", style = MaterialTheme.typography.bodySmall)
                            }
                            if (isCurrent) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }

                if (AppScreen.canAccess(currentUser, AppScreen.Users)) {
                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedButton(
                        onClick = onManageUsers,
                        modifier = Modifier.fillMaxWidth().testTag("manage_users_button")
                    ) {
                        Icon(Icons.Default.ManageAccounts, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("إدارة الموظفين والمستخدمين")
                    }
                }
            }
        }
    }
}

@Composable
fun AccessDeniedScreen(
    screen: AppScreen,
    currentUser: UserEntity?,
    onBackToDashboard: () -> Unit
) {
    val reqPerm = AppScreen.requiredPermission(screen)
    val permDesc = reqPerm?.let { Permissions.getPermissionDescription(it) } ?: screen.title
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("access_denied_screen"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier.size(84.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = "ليس لديك صلاحية",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(44.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "ليس لديك صلاحية",
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("access_denied_title")
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "عفواً ${currentUser?.fullName ?: ""}، حسابك الحالي لا يملك صلاحية فتح شاشة «${screen.title}» ($permDesc).",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onBackToDashboard,
            modifier = Modifier.testTag("access_denied_back_btn")
        ) {
            Icon(Icons.Default.Home, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("العودة إلى الرئيسية")
        }
    }
}

@Composable
fun AuthStartupLoadingScreen(storeName: String = "متجري") {
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("auth_loading_screen"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(id = R.drawable.app_logo),
                contentDescription = "شعار متجري",
                modifier = Modifier.size(64.dp)
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = storeName,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(16.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                strokeWidth = 2.5.dp
            )
        }
    }
}

@Composable
fun GlobalSearchDialog(
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onNavigateToProduct: (String) -> Unit,
    onNavigateToCustomer: (String) -> Unit,
    onNavigateToSupplier: (String) -> Unit = {},
    onNavigateToOrder: (String) -> Unit = {},
    onNavigateToInvoice: (SaleEntity) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val showThumbsInPos by viewModel.showThumbsInPos.collectAsStateWithLifecycle()
    val productThumbMap by viewModel.productThumbMap.collectAsStateWithLifecycle()
    val showThumbs = (settings?.mediaEnabled == true) && showThumbsInPos

    val canViewProducts = AppScreen.canAccess(currentUser, AppScreen.Products)
    val canViewCustomers = AppScreen.canAccess(currentUser, AppScreen.Customers)
    val canViewSuppliers = AppScreen.canAccess(currentUser, AppScreen.Suppliers)
    val canViewOrders = AppScreen.canAccess(currentUser, AppScreen.Orders)
    val canViewSales = AppScreen.canAccess(currentUser, AppScreen.Pos)

    val trimmedQuery = query.trim()

    val matchedProductsFlow = remember(trimmedQuery, canViewProducts) {
        if (trimmedQuery.isBlank() || !canViewProducts) kotlinx.coroutines.flow.flowOf(emptyList())
        else viewModel.searchProductsLimited(trimmedQuery, 5)
    }
    val matchedProducts by matchedProductsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val matchedCustomersFlow = remember(trimmedQuery, canViewCustomers) {
        if (trimmedQuery.isBlank() || !canViewCustomers) kotlinx.coroutines.flow.flowOf(emptyList())
        else viewModel.searchCustomersLimited(trimmedQuery, 5)
    }
    val matchedCustomers by matchedCustomersFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val matchedSuppliersFlow = remember(trimmedQuery, canViewSuppliers) {
        if (trimmedQuery.isBlank() || !canViewSuppliers) kotlinx.coroutines.flow.flowOf(emptyList())
        else viewModel.searchSuppliersLimited(trimmedQuery, 5)
    }
    val matchedSuppliers by matchedSuppliersFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val matchedOrdersFlow = remember(trimmedQuery, canViewOrders) {
        if (trimmedQuery.isBlank() || !canViewOrders) kotlinx.coroutines.flow.flowOf(emptyList())
        else viewModel.getOrdersPaged("ALL", trimmedQuery, 5)
    }
    val matchedOrders by matchedOrdersFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val matchedSalesFlow = remember(trimmedQuery, canViewSales) {
        if (trimmedQuery.isBlank() || !canViewSales) kotlinx.coroutines.flow.flowOf(emptyList())
        else viewModel.getSalesHistoryPaged(trimmedQuery, 5)
    }
    val matchedSales by matchedSalesFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.85f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("البحث الشامل في المتجر", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("ابحث عن منتج، عميل، مورد، طلب، فاتورة...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth().testTag("global_search_input"),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                if (query.isNotBlank() && matchedProducts.isEmpty() && matchedCustomers.isEmpty() && matchedSuppliers.isEmpty() && matchedOrders.isEmpty() && matchedSales.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("لا توجد نتائج مطابقة لـ \"$query\"", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (matchedProducts.isNotEmpty()) {
                            item { Text("المنتجات:", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
                            items(matchedProducts, key = { it.id }, contentType = { "product" }) { p ->
                                val thumbHash = if (showThumbs) productThumbMap[p.id] else null
                                Card(modifier = Modifier.fillMaxWidth().clickable { onNavigateToProduct(p.id) }) {
                                    Row(
                                        modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (!thumbHash.isNullOrBlank()) {
                                            com.example.ui.components.MediaLocalThumbBox(
                                                thumbHash = thumbHash,
                                                storage = viewModel.mediaStorage,
                                                contentDescriptionText = p.name,
                                                size = 36.dp,
                                                cornerRadius = 8.dp
                                            ) {
                                                Box(modifier = Modifier.fillMaxSize())
                                            }
                                        }
                                        Text(p.name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                        Text("${p.sellPrice} ج.م")
                                    }
                                }
                            }
                        }

                        if (matchedCustomers.isNotEmpty()) {
                            item { Text("العملاء:", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
                            items(matchedCustomers, key = { it.id }, contentType = { "customer" }) { c ->
                                Card(modifier = Modifier.fillMaxWidth().clickable { onNavigateToCustomer(c.id) }) {
                                    Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(c.name, fontWeight = FontWeight.Bold)
                                        Text(c.phone)
                                    }
                                }
                            }
                        }

                        if (matchedSuppliers.isNotEmpty()) {
                            item { Text("الموردون:", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
                            items(matchedSuppliers, key = { it.id }, contentType = { "supplier" }) { s ->
                                Card(modifier = Modifier.fillMaxWidth().clickable { onNavigateToSupplier(s.id) }) {
                                    Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(s.name, fontWeight = FontWeight.Bold)
                                        Text(s.phone)
                                    }
                                }
                            }
                        }

                        if (matchedOrders.isNotEmpty()) {
                            item { Text("الطلبات (أونلاين):", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
                            items(matchedOrders, key = { it.id }, contentType = { "order" }) { o ->
                                Card(modifier = Modifier.fillMaxWidth().clickable { onNavigateToOrder(o.id) }) {
                                    Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("طلب #${o.orderNumber} (${o.customerName})", fontWeight = FontWeight.Bold)
                                        Text("${o.finalAmount} ج.م")
                                    }
                                }
                            }
                        }

                        if (matchedSales.isNotEmpty()) {
                            item { Text("فواتير المبيعات:", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
                            items(matchedSales, key = { it.id }, contentType = { "sale" }) { s ->
                                Card(modifier = Modifier.fillMaxWidth().clickable { onNavigateToInvoice(s) }) {
                                    Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("فاتورة #${s.invoiceNumber} (${s.customerName})", fontWeight = FontWeight.Bold)
                                        Text("${s.finalAmount} ج.م")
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

@Composable
fun ScreenReauthGate(
    screen: AppScreen,
    currentUser: UserEntity?,
    viewModel: MainViewModel,
    onCancel: () -> Unit
) {
    BackHandler { onCancel() }

    val context = androidx.compose.ui.platform.LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var pinInput by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var lockoutSeconds by remember { mutableLongStateOf(0L) }
    var isSubmitting by remember { mutableStateOf(false) }

    // Lockout countdown timer
    LaunchedEffect(Unit) {
        while (true) {
            val remaining = viewModel.authManager.getRemainingReauthLockoutSeconds()
            lockoutSeconds = remaining
            kotlinx.coroutines.delay(1000)
        }
    }

    val globalBiometricEnabled by viewModel.biometricSettings.globalBiometricEnabled.collectAsStateWithLifecycle()
    val enabledBiometricUserIds by viewModel.biometricSettings.enabledUserIds.collectAsStateWithLifecycle()
    val capability = remember(context, globalBiometricEnabled, enabledBiometricUserIds) {
        viewModel.biometricAuthenticator.checkCapability(context)
    }

    val canUseBiometric = remember(currentUser, globalBiometricEnabled, enabledBiometricUserIds, capability) {
        val u = currentUser
        u != null &&
                globalBiometricEnabled &&
                enabledBiometricUserIds.contains(u.id) &&
                viewModel.biometricSettings.canUserAuthenticateWithBiometric(u, capability)
    }

    fun submitPin() {
        if (pinInput.isBlank()) {
            errorMessage = "الرجاء إدخال رمز PIN"
            return
        }
        if (lockoutSeconds > 0) {
            errorMessage = "التحقق مقفل مؤقتاً لتكرار المحاولات الخاطئة. انتظر $lockoutSeconds ثانية"
            return
        }
        isSubmitting = true
        errorMessage = null
        viewModel.reauthenticateScreenWithPin(pinInput, screen.title) { success, err ->
            isSubmitting = false
            if (!success) {
                pinInput = ""
                errorMessage = err ?: "رمز PIN غير صحيح"
            }
        }
    }

    fun triggerBiometric() {
        val u = currentUser ?: return
        errorMessage = null
        val allowWeak = viewModel.biometricSettings.isUserEligibleForWeakBiometric(u) &&
                capability == com.example.core.security.BiometricCapability.WEAK_ONLY
        val cipherResult = viewModel.biometricSettings.getCipherForPrompt(allowWeakFallback = allowWeak)
        if (cipherResult.isFailure) {
            errorMessage = cipherResult.exceptionOrNull()?.message
            return
        }
        val activity = context as? androidx.fragment.app.FragmentActivity
        viewModel.biometricAuthenticator.authenticate(
            activity = activity,
            title = "إعادة التحقق بالبصمة",
            subtitle = "أكّد هويتك لفتح ${screen.title}",
            allowWeakBiometric = allowWeak,
            cipher = cipherResult.getOrNull()
        ) { authResult ->
            when (authResult) {
                is com.example.core.security.BiometricAuthResult.Success -> {
                    viewModel.reauthenticateScreenWithBiometric(screen.title, authResult, capability) { success, err ->
                        if (!success) {
                            errorMessage = err
                        }
                    }
                }
                is com.example.core.security.BiometricAuthResult.Cancelled -> {
                    // Biometric cancellation does not increment lockout
                }
                is com.example.core.security.BiometricAuthResult.Failed -> {
                    // Biometric failure does not increment PIN lockout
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("reauth_gate_screen"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(0.92f).dialogMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(64.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = "إعادة التحقق من الهوية",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )

                Text(
                    text = "يرجى تأكيد هويتك لفتح شاشة «${screen.title}». تنتهي صلاحية التحقق تلقائياً لحماية أمان البيانات.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp, bottom = 16.dp)
                )

                OutlinedTextField(
                    value = pinInput,
                    onValueChange = {
                        if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                            pinInput = it
                            errorMessage = null
                        }
                    },
                    label = { Text("رمز PIN الخاص بك") },
                    singleLine = true,
                    enabled = lockoutSeconds <= 0 && !isSubmitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("reauth_pin_input")
                )

                if (lockoutSeconds > 0) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .testTag("reauth_lockout_message")
                    ) {
                        Text(
                            text = "تم قفل إعادة التحقق لتكرار المحاولات الخاطئة. انتظر $lockoutSeconds ثانية",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp)
                        )
                    }
                }

                if (errorMessage != null && lockoutSeconds <= 0) {
                    Text(
                        text = errorMessage!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .testTag("reauth_error_message")
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                Button(
                    onClick = { submitPin() },
                    enabled = pinInput.length >= 4 && lockoutSeconds <= 0 && !isSubmitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("reauth_submit_btn"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("تأكيد ومتابعة", fontWeight = FontWeight.Bold)
                    }
                }

                if (canUseBiometric) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { triggerBiometric() },
                        enabled = !isSubmitting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("reauth_biometric_btn"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Fingerprint, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("التحقق بالبصمة", fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .testTag("reauth_cancel_btn"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("إلغاء والعودة")
                }
            }
        }
    }
}

@Composable
fun BiometricSuggestionDialog(
    user: UserEntity,
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var isEnrollStep by remember { mutableStateOf(false) }
    var adminPinInput by remember { mutableStateOf("") }
    var enrollError by remember { mutableStateOf<String?>(null) }
    var isProcessing by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag("biometric_suggestion_dialog")
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(56.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Fingerprint,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (!isEnrollStep) {
                    Text(
                        text = "تفعيل الدخول بالبصمة؟",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Text(
                        text = "تم تحديث رمز PIN بنجاح! هل ترغب في تفعيل الدخول السريع بالبصمة لحساب (${user.fullName})؟ يتطلب ذلك إدخال رمز PIN للمدير والمصادقة بالبصمة مرة واحدة.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )

                    Button(
                        onClick = { isEnrollStep = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("accept_biometric_suggestion_btn")
                    ) {
                        Text("تفعيل الآن", fontWeight = FontWeight.Bold)
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dismiss_biometric_suggestion_btn")
                    ) {
                        Text("لاحقاً")
                    }
                } else {
                    Text(
                        text = "تأكيد تفعيل البصمة",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Text(
                        text = "أدخل رمز PIN للمدير ثم صادق بالبصمة لتأكيد التفعيل لحساب (${user.fullName}):",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )

                    OutlinedTextField(
                        value = adminPinInput,
                        onValueChange = {
                            if (it.length <= 8 && it.all { c -> c.isDigit() }) {
                                adminPinInput = it
                                enrollError = null
                            }
                        },
                        label = { Text("رمز PIN للمدير") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("suggestion_biometric_admin_pin_input")
                    )

                    if (enrollError != null) {
                        Text(
                            text = enrollError!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .testTag("suggestion_biometric_error")
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Button(
                        onClick = {
                            coroutineScope.launch {
                                isProcessing = true
                                enrollError = null
                                val adminRes = viewModel.verifyAdminPin(
                                    adminPinInput,
                                    "تفعيل البصمة للمستخدم ${user.fullName}"
                                )
                                if (adminRes.isFailure) {
                                    isProcessing = false
                                    enrollError = adminRes.exceptionOrNull()?.message ?: "رمز PIN للمدير غير صحيح"
                                    return@launch
                                }
                                val adminUser = adminRes.getOrThrow()
                                val capability = viewModel.biometricAuthenticator.checkCapability(context)
                                val allowWeak = viewModel.biometricSettings.isUserEligibleForWeakBiometric(user) &&
                                        capability == com.example.core.security.BiometricCapability.WEAK_ONLY
                                val cipherRes = viewModel.biometricSettings.getCipherForPrompt(allowWeakFallback = allowWeak)
                                if (cipherRes.isFailure) {
                                    isProcessing = false
                                    enrollError = cipherRes.exceptionOrNull()?.message ?: "تعذر تهيئة مفتاح البصمة"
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
                                                isProcessing = false
                                                if (success) {
                                                    onDismiss()
                                                } else {
                                                    enrollError = err
                                                }
                                            }
                                        }
                                        is com.example.core.security.BiometricAuthResult.Cancelled -> {
                                            isProcessing = false
                                            enrollError = "تم إلغاء التحقق من البصمة"
                                        }
                                        is com.example.core.security.BiometricAuthResult.Failed -> {
                                            isProcessing = false
                                            enrollError = "فشل التحقق من البصمة"
                                        }
                                        is com.example.core.security.BiometricAuthResult.Error -> {
                                            isProcessing = false
                                            enrollError = authResult.message
                                        }
                                        is com.example.core.security.BiometricAuthResult.KeyInvalidated -> {
                                            isProcessing = false
                                            enrollError = authResult.message
                                        }
                                    }
                                }
                            }
                        },
                        enabled = adminPinInput.length >= 4 && !isProcessing,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("suggestion_confirm_enroll_btn")
                    ) {
                        if (isProcessing) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text("تأكيد وتفعيل", fontWeight = FontWeight.Bold)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("suggestion_cancel_enroll_btn")
                    ) {
                        Text("إلغاء")
                    }
                }
            }
        }
    }
}
