package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.components.WidthClass
import com.example.ui.components.rememberWidthClass

enum class SettingsPage {
    HUB,
    STORE,
    PRINT,
    SECURITY,
    DATA,
    CLOUD,
    PAIRED_DEVICES,
    CONFLICTS,
    MEDIA
}

data class SettingsHubItem(
    val title: String,
    val description: String,
    val icon: ImageVector,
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
    onNavigateToConflictTarget: (ConflictActionTarget) -> Unit = {},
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

    val context = LocalContext.current
    val settingsState by viewModel.storeSettings.collectAsStateWithLifecycle()
    val initial = settingsState ?: StoreSettingsEntity()

    val permissions = rememberSettingsPermissions(viewModel)
    val dialogs = rememberSettingsDialogState()
    val display = rememberSettingsDisplayState(context)
    val security = rememberSettingsSecurityState(viewModel, context, permissions.currentUser, dialogs.recoveryRefreshTick)
    val form = rememberSettingsFormState(viewModel, initial)

    fun handleBackNavigation() {
        if ((settingsPage == SettingsPage.STORE && form.hasUnsavedStoreChanges) ||
            (settingsPage == SettingsPage.PRINT && form.hasUnsavedPrintChanges)
        ) {
            dialogs.pendingBackAction = { settingsPage = SettingsPage.HUB }
            dialogs.showUnsavedStoreChangesDialog = true
        } else if (settingsPage != SettingsPage.HUB) {
            settingsPage = SettingsPage.HUB
        } else if (form.hasUnsavedStoreChanges || form.hasUnsavedPrintChanges) {
            dialogs.pendingBackAction = onBack
            dialogs.showUnsavedStoreChangesDialog = true
        } else {
            onBack()
        }
    }

    BackHandler { handleBackNavigation() }

    if (!permissions.canEditSettings &&
        (settingsPage == SettingsPage.STORE || settingsPage == SettingsPage.PRINT || settingsPage == SettingsPage.CLOUD)
    ) {
        settingsPage = SettingsPage.HUB
    }
    if (settingsPage == SettingsPage.PAIRED_DEVICES &&
        permissions.currentUser?.role != UserRole.ADMIN.name
    ) {
        settingsPage = SettingsPage.HUB
    }

    val isWide = rememberWidthClass() != WidthClass.COMPACT
    val hubCards = rememberSettingsHubCards(
        permissions = permissions,
        onSelectPage = { settingsPage = it },
        onNavigateToUsers = onNavigateToUsers
    )

    Scaffold(
        topBar = { SettingsTopBar(settingsPage = settingsPage, onBack = ::handleBackNavigation) },
        bottomBar = {
            if (permissions.canEditSettings && (settingsPage == SettingsPage.STORE || settingsPage == SettingsPage.PRINT)) {
                SettingsBottomSaveBar(
                    isSaveButtonEnabled = form.isSaveButtonEnabledFor(settingsPage),
                    onSave = { form.saveStoreSettings() }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = if (settingsPage == SettingsPage.PRINT && isWide) 1100.dp else 720.dp)
                    .fillMaxWidth()
            ) {
                when (settingsPage) {
                    SettingsPage.HUB -> SettingsHubSection(hubCards = hubCards, isWide = isWide)
                    SettingsPage.STORE -> StoreSettingsPageContent(
                        viewModel = viewModel,
                        context = context,
                        form = form,
                        permissions = permissions,
                        security = security,
                        display = display,
                        onBack = ::handleBackNavigation
                    )
                    SettingsPage.PRINT -> PrintSettingsPageContent(
                        baseSettings = form.buildEffectiveStoreBase(),
                        draft = form.printDraft,
                        onDraftChange = {
                            form.printDraft = it
                            form.settingsSaveError = null
                        },
                        isWide = isWide,
                        onBack = ::handleBackNavigation,
                        onShowMessage = { viewModel.showMessage(it) }
                    )
                    SettingsPage.SECURITY -> SecuritySettingsPageContent(
                        viewModel = viewModel,
                        permissions = permissions,
                        security = security,
                        dialogs = dialogs,
                        onBack = { settingsPage = SettingsPage.HUB }
                    )
                    SettingsPage.DATA -> DataSettingsPageContent(
                        permissions = permissions,
                        onBack = { settingsPage = SettingsPage.HUB },
                        onNavigateToBackup = onNavigateToBackup,
                        onRequestReset = { dialogs.showResetOperationalDialog = true }
                    )
                    SettingsPage.CLOUD -> CloudSyncSettingsPage(
                        viewModel = viewModel,
                        currentStoreName = initial.storeName,
                        onBack = { settingsPage = SettingsPage.HUB },
                        onNavigateToSecurity = { settingsPage = SettingsPage.SECURITY },
                        onNavigateToUsers = onNavigateToUsers,
                        onNavigateToBackup = onNavigateToBackup,
                        onNavigateToPairedDevices = { settingsPage = SettingsPage.PAIRED_DEVICES },
                        onNavigateToConflicts = { settingsPage = SettingsPage.CONFLICTS }
                    )
                    SettingsPage.PAIRED_DEVICES -> PairedDevicesScreen(
                        currentUser = permissions.currentUser,
                        allUsers = security.allUsers,
                        onBack = { settingsPage = SettingsPage.HUB }
                    )
                    SettingsPage.CONFLICTS -> SyncConflictsScreen(
                        viewModel = viewModel,
                        onBack = { settingsPage = SettingsPage.HUB },
                        onNavigateToTarget = { target ->
                            if (target == ConflictActionTarget.MEDIA) {
                                settingsPage = SettingsPage.MEDIA
                            } else {
                                onNavigateToConflictTarget(target)
                            }
                        }
                    )
                    SettingsPage.MEDIA -> MediaSettingsPage(
                        viewModel = viewModel,
                        onBack = { settingsPage = SettingsPage.HUB }
                    )
                }
            }
        }
    }

    SettingsDialogsHost(
        viewModel = viewModel,
        settingsPage = settingsPage,
        form = form,
        security = security,
        dialogs = dialogs
    )
}
