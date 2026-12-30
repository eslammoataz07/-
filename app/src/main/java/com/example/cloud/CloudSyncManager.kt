package com.example.cloud

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.model.SyncConflictEntity
import com.example.data.model.UserEntity
import com.example.util.DatabaseBackupUtils
import com.example.util.IntegrityDiscrepancy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CloudSyncUiState(
    val isConfigured: Boolean = false,
    val currentIdentity: CloudIdentity? = null,
    val storeMeta: CloudStoreMeta? = null,
    val remoteInspection: RemoteStoreInspection? = null,
    val devices: List<CloudDevice> = emptyList(),
    val currentDeviceId: String = "",
    val currentDeviceName: String = "",
    val currentDeviceIndex: Int = 0,
    val isCurrentDeviceRegistered: Boolean = false,
    val needsDriveAuthorization: Boolean = false,
    val needsGoogleReauth: Boolean = false,
    val consecutiveAuthFailures: Int = 0,
    val lastAuthFailureCode: String? = null,
    val lastAuthFailureReasonAr: String? = null,
    val lastAuthFailureAtMillis: Long = 0L,
    val pendingDriveAuthIntent: PendingIntent? = null,
    val needsSyncPasswordRotation: Boolean = false,
    val isCloudDataDeleted: Boolean = false,
    val pendingInitialChoice: InitialSyncConflict? = null,
    val lastSafetyBackupPath: String? = null,
    val autoSyncEnabled: Boolean = false,
    val wifiOnlySync: Boolean = false,
    val pendingChangesCount: Int = 0,
    val unresolvedConflictsCount: Int = 0,
    val consistencyDiscrepancies: List<IntegrityDiscrepancy> = emptyList(),
    val lastConsistencyCheckMillis: Long = 0L,
    val lastConsistencyCheckIssueCount: Int = -1,
    val isCheckingConsistency: Boolean = false,
    val lastSyncLabelAr: String = "لم تتم بعد",
    val lastSyncTimestampMillis: Long = 0L,
    val isLoading: Boolean = false,
    val isSyncing: Boolean = false,
    val isRemovingDevice: Boolean = false,
    val syncProgress: SyncProgress? = null,
    val isOnline: Boolean = true,
    val isWifiConnected: Boolean = true,
    val clockSkewWarningAr: String? = null,
    val tableStats: List<SyncTableStats> = emptyList(),
    val pendingRowIdsByTable: Map<String, Set<String>> = emptyMap(),
    val requiresExplicitSyncConfirmation: Boolean = false,
    val requiresExplicitSyncReasonAr: String? = null,
    val syncBackupAdviceDismissed: Boolean = false,
    val staleBackupBannerDismissedAtMillis: Long = 0L,
    val errorCode: String? = null,
    val errorMessageAr: String? = null,
    val infoMessageAr: String? = null,
    val repairStatus: SyncRepairStatus = SyncRepairStatus(),
    val deviceHealthAlerts: List<DeviceHealthAlert> = emptyList(),
    val pendingReferencePreview: ReferenceAdoptionPreview? = null
) {
    val isSignedIn: Boolean
        get() = currentIdentity != null

    val isLinkedActive: Boolean
        get() = isCurrentDeviceRegistered && !isCloudDataDeleted

    val isLegacyStoreDetected: Boolean
        get() = remoteInspection is RemoteStoreInspection.LegacyStore

    val isUpdateRequiredForSync: Boolean
        get() = remoteInspection is RemoteStoreInspection.NewerProtocolStore ||
            errorCode == "UNSUPPORTED_PROTOCOL_VERSION"

    val canSyncNow: Boolean
        get() = isLinkedActive &&
            !requiresExplicitSyncConfirmation &&
            !needsSyncPasswordRotation &&
            !isUpdateRequiredForSync
}

/**
 * منسّق حالة «المزامنة عبر Google Drive» لشخص واحد بين أجهزته (أجهزة متساوية تماماً):
 * - تشفير طرف-لطرف (AES-256-GCM + PBKDF2 310k) بكلمة مرور مزامنة يختارها المالك وتُحفظ مغلّفة في Android Keystore.
 * - بدون جهاز أساسي أو ثانوي، بدون طلبات انضمام أو موافقات، وبدون اشتراط قفل التطبيق.
 */
class CloudSyncManager(
    private val appContext: Context,
    var identityProvider: CloudIdentityProvider,
    var driveAuthProvider: DriveAuthProvider,
    val deviceIdentity: DeviceIdentity,
    val prefs: CloudSyncPrefs,
    val keyStore: SyncKeyStore = SyncKeyStore(appContext),
    var syncEngine: SyncEngine? = null,
    val logStore: SyncLogStore = SyncLogStore(appContext),
    var clock: () -> Long = { System.currentTimeMillis() },
    private val debounceDelayMs: Long = AUTO_SYNC_DEBOUNCE_MS,
    private val foregroundCooldownMs: Long = FOREGROUND_SYNC_COOLDOWN_MS,
    var safetyBackupCreator: (suspend () -> String?)? = null
) {
    private var debounceSyncJob: Job? = null
    private var foregroundPollingJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** كلمة مرور المزامنة المؤقتة في الذاكرة فقط أثناء عرض شاشة الاختيار الأولي (لا تُحفظ على القرص أبداً). */
    @Volatile
    private var pendingChoicePasswordInMemory: String? = null

    @Volatile
    private var lastForegroundTriggerMs: Long = 0L
    private val autoSyncLock = Any()
    private var activeAutoSyncJob: Job? = null
    private var pendingResync: Boolean = false
    @Volatile
    private var sawNetworkLost: Boolean = false

    private val _state = MutableStateFlow(buildInitialState())
    val state: StateFlow<CloudSyncUiState> = _state.asStateFlow()

    val unresolvedConflictsFlow: Flow<List<SyncConflictEntity>>
        get() = syncEngine?.db?.syncDao()?.observeUnresolvedConflicts() ?: flowOf(emptyList())

    val allConflictsFlow: Flow<List<SyncConflictEntity>>
        get() = syncEngine?.db?.syncDao()?.observeAllConflicts() ?: flowOf(emptyList())

    val pendingOutboxCountFlow: Flow<Int>
        get() = syncEngine?.db?.syncDao()?.observePendingOutboxCount() ?: flowOf(0)

    private fun buildInitialState(): CloudSyncUiState {
        val configured = identityProvider.isConfigured()
        val identity = identityProvider.currentIdentity
        val hasSavedLink = !prefs.linkedStoreId.isNullOrBlank()
        val lastTs = prefs.lastSyncTimestampMillis
        return CloudSyncUiState(
            isConfigured = configured,
            currentIdentity = identity,
            currentDeviceId = deviceIdentity.deviceId,
            currentDeviceName = deviceIdentity.deviceName,
            currentDeviceIndex = deviceIdentity.deviceIndex,
            isCurrentDeviceRegistered = hasSavedLink,
            needsGoogleReauth = prefs.needsGoogleReauth,
            consecutiveAuthFailures = prefs.consecutiveAuthFailures,
            lastAuthFailureCode = prefs.lastAuthFailureCode,
            lastAuthFailureReasonAr = prefs.lastAuthFailureReason,
            lastAuthFailureAtMillis = prefs.lastAuthFailureAtMillis,
            isCloudDataDeleted = prefs.cloudDataDeletedOnDrive,
            autoSyncEnabled = prefs.autoSyncEnabled,
            wifiOnlySync = prefs.wifiOnlySync,
            lastSyncTimestampMillis = lastTs,
            lastSyncLabelAr = formatSyncTimeLabel(lastTs, prefs.lastSyncStatus),
            lastConsistencyCheckMillis = prefs.lastConsistencyCheckMillis,
            lastConsistencyCheckIssueCount = prefs.lastConsistencyCheckIssueCount,
            clockSkewWarningAr = prefs.lastClockSkewWarning,
            requiresExplicitSyncConfirmation = prefs.requiresExplicitSyncConfirmation,
            requiresExplicitSyncReasonAr = prefs.requiresExplicitSyncReason,
            syncBackupAdviceDismissed = prefs.syncBackupAdviceDismissed,
            staleBackupBannerDismissedAtMillis = prefs.staleBackupBannerDismissedAtMillis,
            errorCode = prefs.lastErrorCode,
            errorMessageAr = prefs.lastErrorArabic
        )
    }

    fun dismissSyncBackupAdvice() {
        prefs.syncBackupAdviceDismissed = true
        _state.update { it.copy(syncBackupAdviceDismissed = true) }
    }

    fun dismissStaleBackupBanner() {
        val now = clock()
        prefs.staleBackupBannerDismissedAtMillis = now
        _state.update { it.copy(staleBackupBannerDismissedAtMillis = now) }
    }

    fun isCloudLinkActive(): Boolean {
        val s = _state.value
        if (s.isCloudDataDeleted || prefs.cloudDataDeletedOnDrive) return false
        if (s.isLinkedActive) return true
        return !prefs.linkedStoreId.isNullOrBlank()
    }

    fun pauseSyncForRestore() {
        debounceSyncJob?.cancel()
        syncEngine?.pauseForRestore()
    }

    fun resumeSyncAfterRestore() {
        syncEngine?.resumeAfterRestore()
    }

    fun markRequiresExplicitSyncConfirmation(reasonAr: String) {
        debounceSyncJob?.cancel()
        stopForegroundSync()
        prefs.requiresExplicitSyncConfirmation = true
        prefs.requiresExplicitSyncReason = reasonAr
        prefs.autoSyncEnabled = false
        updatePeriodicSyncSchedule()
        _state.update {
            it.copy(
                autoSyncEnabled = false,
                requiresExplicitSyncConfirmation = true,
                requiresExplicitSyncReasonAr = reasonAr,
                infoMessageAr = reasonAr
            )
        }
        logStore.append("all", "sync_paused", reasonAr)
    }

    suspend fun confirmReuploadAfterRestoreOrWipe(actor: UserEntity? = null): Result<Unit> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        val res = engine.reuploadFullSnapshotAfterRestore(token, actor)
        return if (res.isSuccess) {
            prefs.requiresExplicitSyncConfirmation = false
            prefs.requiresExplicitSyncReason = null
            _state.update {
                it.copy(
                    storeMeta = res.getOrNull(),
                    requiresExplicitSyncConfirmation = false,
                    requiresExplicitSyncReasonAr = null,
                    infoMessageAr = "تم اعتماد البيانات المستعادة ورفع لقطة جديدة مشفّرة على Google Drive."
                )
            }
            Result.success(Unit)
        } else {
            recordFailure(res.exceptionOrNull())
            Result.failure(res.exceptionOrNull() ?: IllegalStateException("UNKNOWN"))
        }
    }

    fun confirmSyncAfterRestoreOrWipe() {
        prefs.requiresExplicitSyncConfirmation = false
        prefs.requiresExplicitSyncReason = null
        _state.update {
            it.copy(
                requiresExplicitSyncConfirmation = false,
                requiresExplicitSyncReasonAr = null,
                infoMessageAr = "تم تأكيد استئناف المزامنة السحابية."
            )
        }
    }

    fun clearLocalLinkOnStoreWipe() {
        debounceSyncJob?.cancel()
        stopForegroundSync()
        pendingChoicePasswordInMemory = null
        keyStore.clear()
        driveAuthProvider.clearAccessToken()
        prefs.clearAll()
        cancelReauthNotification()
        deviceIdentity.deviceIndex = 0
        updatePeriodicSyncSchedule()
        _state.update {
            buildInitialState().copy(
                storeMeta = null,
                remoteInspection = null,
                devices = emptyList(),
                isCurrentDeviceRegistered = false,
                needsGoogleReauth = false,
                consecutiveAuthFailures = 0,
                lastAuthFailureCode = null,
                lastAuthFailureReasonAr = null,
                lastAuthFailureAtMillis = 0L,
                isCloudDataDeleted = false,
                pendingInitialChoice = null,
                infoMessageAr = "تم فصل الربط السحابي محلياً بعد مسح بيانات المتجر."
            )
        }
    }

    suspend fun createVerifiedSafetyBackup(tag: String = "pre_sync_overwrite"): String? {
        safetyBackupCreator?.let { return it.invoke() }
        val db = syncEngine?.db ?: return null
        val sqliteBackup = DatabaseBackupUtils.backupDatabaseFile(
            context = appContext,
            tag = tag,
            database = db
        )
        if (sqliteBackup != null && sqliteBackup.exists() && sqliteBackup.length() > 0L) {
            return sqliteBackup.absolutePath
        }
        // Fallback for in-memory or non-standard DB files: verified streaming GZIP JSON backup via BackupHelper
        return try {
            val backupDir = java.io.File(appContext.filesDir, "db_backups").apply { mkdirs() }
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(clock()))
            val outFile = java.io.File(backupDir, "safety_${tag}_${ts}.json.gz")
            val res = com.example.util.BackupHelper.writeFullBackupToFile(
                db = db,
                outputFile = outFile,
                gzipOutput = true
            )
            if (res.file.exists() && res.file.length() > 0L) res.file.absolutePath else null
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun createDefaultSafetyBackup(): String? = createVerifiedSafetyBackup("pre_sync_overwrite")

    // =========================================================================
    // 1. Sign-In & Drive Authorization (`drive.appdata` ONLY)
    // =========================================================================

    suspend fun signInWithGoogle(activityContext: Context): Result<CloudIdentity> {
        _state.update { it.copy(isLoading = true, errorCode = null, errorMessageAr = null, infoMessageAr = null) }
        val signInRes = identityProvider.signIn(activityContext)
        if (signInRes.isFailure) {
            val err = signInRes.exceptionOrNull()
            recordFailure(err)
            return Result.failure(err ?: IllegalStateException("SIGN_IN_FAILED"))
        }
        return finishSignInAndInspectDrive(signInRes.getOrThrow())
    }

    suspend fun handleGoogleSignInIntentResult(result: Result<CloudIdentity>): Result<CloudIdentity> {
        if (result.isFailure) {
            val err = result.exceptionOrNull()
            recordFailure(err)
            return Result.failure(err ?: IllegalStateException("SIGN_IN_FAILED"))
        }
        return finishSignInAndInspectDrive(result.getOrThrow())
    }

    private suspend fun finishSignInAndInspectDrive(identity: CloudIdentity): Result<CloudIdentity> {
        prefs.linkedAccountEmail = identity.email
        _state.update { it.copy(currentIdentity = identity, isLoading = true) }

        when (val auth = driveAuthProvider.authorizeDriveAppData(allowInteractiveResolution = true)) {
            is DriveAuthResult.Authorized -> {
                clearAuthFailureStateAndCancelNotification()
                _state.update {
                    it.copy(
                        needsDriveAuthorization = false,
                        needsGoogleReauth = false,
                        consecutiveAuthFailures = 0,
                        lastAuthFailureCode = null,
                        lastAuthFailureReasonAr = null,
                        lastAuthFailureAtMillis = 0L,
                        pendingDriveAuthIntent = null
                    )
                }
                refreshCloudStatus()
            }
            is DriveAuthResult.NeedsUserResolution -> {
                _state.update {
                    it.copy(
                        isLoading = false,
                        needsDriveAuthorization = true,
                        pendingDriveAuthIntent = auth.pendingIntent,
                        infoMessageAr = auth.messageAr
                    )
                }
            }
            is DriveAuthResult.ReauthRequired -> {
                recordAuthFailureOnly(auth.reasonCode, auth.reason, auth.technicalDetail)
            }
            is DriveAuthResult.Error -> {
                _state.update { it.copy(isLoading = false, errorCode = auth.code, errorMessageAr = auth.messageAr) }
            }
        }
        return Result.success(identity)
    }

    suspend fun onDriveAuthorizationCompleted(result: DriveAuthResult) {
        when (result) {
            is DriveAuthResult.Authorized -> {
                clearAuthFailureStateAndCancelNotification()
                _state.update {
                    it.copy(
                        needsDriveAuthorization = false,
                        needsGoogleReauth = false,
                        consecutiveAuthFailures = 0,
                        lastAuthFailureCode = null,
                        lastAuthFailureReasonAr = null,
                        lastAuthFailureAtMillis = 0L,
                        pendingDriveAuthIntent = null,
                        errorCode = null,
                        errorMessageAr = null
                    )
                }
                refreshCloudStatus()
            }
            is DriveAuthResult.ReauthRequired -> {
                recordAuthFailureOnly(result.reasonCode, result.reason, result.technicalDetail)
            }
            is DriveAuthResult.Error -> {
                _state.update { it.copy(errorCode = result.code, errorMessageAr = result.messageAr) }
            }
            is DriveAuthResult.NeedsUserResolution -> {
                _state.update { it.copy(needsDriveAuthorization = true, pendingDriveAuthIntent = result.pendingIntent) }
            }
        }
    }

    // =========================================================================
    // 2. First Device Create OR Peer Join (with Single Initial Data Choice)
    // =========================================================================

    suspend fun createStoreWithPassword(
        storeName: String,
        syncPassword: String,
        actor: UserEntity? = null
    ): Result<CloudStoreMeta> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val identity = identityProvider.currentIdentity
            ?: return Result.failure(IllegalStateException("NOT_SIGNED_IN"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))

        _state.update { it.copy(isSyncing = true, errorCode = null, errorMessageAr = null, infoMessageAr = null) }
        val res = engine.createNewStore(
            accessToken = token,
            storeId = identity.uid,
            storeName = storeName,
            syncPassword = syncPassword,
            actor = actor,
            onProgress = { p -> _state.update { it.copy(syncProgress = p) } }
        )
        return if (res.isSuccess) {
            val meta = res.getOrThrow()
            markLinkedLocally(identity, meta, "تم تفعيل المزامنة ورفع بيانات المتجر بنجاح")
            Result.success(meta)
        } else {
            val err = res.exceptionOrNull()
            if (err?.message.orEmpty().contains("LEGACY_PROTOCOL_STORE")) {
                refreshCloudStatus()
            }
            recordFailure(err)
            Result.failure(err ?: IllegalStateException("UNKNOWN"))
        }
    }

    suspend fun joinStoreWithPassword(
        syncPassword: String,
        actor: UserEntity? = null
    ): Result<ConnectToStoreResult> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val identity = identityProvider.currentIdentity
            ?: return Result.failure(IllegalStateException("NOT_SIGNED_IN"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))

        _state.update {
            it.copy(
                isSyncing = true,
                errorCode = null,
                errorMessageAr = null,
                infoMessageAr = null,
                pendingInitialChoice = null
            )
        }
        val res = engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = null,
            createSafetyBackup = { createDefaultSafetyBackup() },
            actor = actor,
            onProgress = { p -> _state.update { it.copy(syncProgress = p) } }
        )
        return handleConnectOutcome(identity, syncPassword, res)
    }

    suspend fun resolveInitialSyncChoice(
        choice: InitialSyncChoice,
        actor: UserEntity? = null
    ): Result<ConnectToStoreResult> {
        if (choice == InitialSyncChoice.CANCEL) {
            pendingChoicePasswordInMemory = null
            _state.update {
                it.copy(
                    pendingInitialChoice = null,
                    isSyncing = false,
                    syncProgress = null,
                    infoMessageAr = "تم الإلغاء دون تعديل أي بيانات محلية أو سحابية."
                )
            }
            return Result.success(ConnectToStoreResult.Cancelled)
        }

        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val identity = identityProvider.currentIdentity
            ?: return Result.failure(IllegalStateException("NOT_SIGNED_IN"))
        val password = pendingChoicePasswordInMemory
            ?: return Result.failure(IllegalStateException("SYNC_PASSWORD_INVALID"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))

        _state.update { it.copy(isSyncing = true, errorCode = null, errorMessageAr = null) }
        val res = engine.connectToExistingStore(
            accessToken = token,
            syncPassword = password,
            initialChoice = choice,
            createSafetyBackup = { createDefaultSafetyBackup() },
            actor = actor,
            onProgress = { p -> _state.update { it.copy(syncProgress = p) } }
        )
        return handleConnectOutcome(identity, password, res)
    }

    private suspend fun handleConnectOutcome(
        identity: CloudIdentity,
        syncPassword: String,
        res: Result<ConnectToStoreResult>
    ): Result<ConnectToStoreResult> {
        if (res.isFailure) {
            recordFailure(res.exceptionOrNull())
            return res
        }
        return when (val outcome = res.getOrThrow()) {
            is ConnectToStoreResult.NeedsInitialChoice -> {
                pendingChoicePasswordInMemory = syncPassword
                _state.update {
                    it.copy(
                        isSyncing = false,
                        isLoading = false,
                        syncProgress = null,
                        pendingInitialChoice = outcome.conflict
                    )
                }
                Result.success(outcome)
            }
            is ConnectToStoreResult.Cancelled -> {
                pendingChoicePasswordInMemory = null
                _state.update {
                    it.copy(isSyncing = false, isLoading = false, syncProgress = null, pendingInitialChoice = null)
                }
                Result.success(outcome)
            }
            is ConnectToStoreResult.Connected -> {
                pendingChoicePasswordInMemory = null
                val meta = outcome.report.storeMeta
                val backupNote = outcome.safetyBackupPath?.let { "\nتم حفظ نسخة احتياطية محلية في:\n$it" }.orEmpty()
                val msg = "تم ربط الجهاز ومزامنة البيانات بنجاح.$backupNote"
                if (meta != null) {
                    markLinkedLocally(identity, meta, msg, safetyBackupPath = outcome.safetyBackupPath)
                }
                Result.success(outcome)
            }
        }
    }

    suspend fun resetLegacyStoreAndStartFresh(
        storeName: String,
        syncPassword: String,
        actor: UserEntity? = null
    ): Result<LegacyResetOutcome> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val identity = identityProvider.currentIdentity
            ?: return Result.failure(IllegalStateException("NOT_SIGNED_IN"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))

        _state.update { it.copy(isSyncing = true, errorCode = null, errorMessageAr = null, infoMessageAr = null) }
        val res = engine.resetLegacyStoreAndCreateFresh(
            accessToken = token,
            storeId = identity.uid,
            storeName = storeName,
            syncPassword = syncPassword,
            createSafetyBackup = { createDefaultSafetyBackup() },
            actor = actor,
            onProgress = { p -> _state.update { it.copy(syncProgress = p) } }
        )
        return if (res.isSuccess) {
            val outcome = res.getOrThrow()
            val backupNote = outcome.safetyBackupPath?.let { "\nتم حفظ نسخة احتياطية محلية في:\n$it" }.orEmpty()
            markLinkedLocally(
                identity = identity,
                meta = outcome.storeMeta,
                infoMsg = "تم حذف بيانات المزامنة القديمة والبدء من جديد بنجاح.$backupNote",
                safetyBackupPath = outcome.safetyBackupPath
            )
            Result.success(outcome)
        } else {
            recordFailure(res.exceptionOrNull())
            Result.failure(res.exceptionOrNull() ?: IllegalStateException("UNKNOWN"))
        }
    }

    private suspend fun markLinkedLocally(
        identity: CloudIdentity,
        meta: CloudStoreMeta,
        infoMsg: String,
        safetyBackupPath: String? = null
    ) {
        val now = clock()
        prefs.linkedStoreId = identity.uid
        prefs.linkedStoreName = meta.name
        prefs.linkedAccountEmail = identity.email
        prefs.cloudDataDeletedOnDrive = false
        prefs.autoSyncEnabled = true
        prefs.lastSyncTimestampMillis = now
        prefs.lastSyncStatus = "مزامنة مفعّلة"
        prefs.lastErrorCode = null
        prefs.lastErrorArabic = null
        clearAuthFailureStateAndCancelNotification()
        updatePeriodicSyncSchedule()
        _state.update {
            it.copy(
                currentIdentity = identity,
                storeMeta = meta,
                remoteInspection = RemoteStoreInspection.ActiveStore(meta),
                devices = meta.devices,
                currentDeviceIndex = deviceIdentity.deviceIndex,
                isCurrentDeviceRegistered = true,
                isCloudDataDeleted = false,
                pendingInitialChoice = null,
                lastSafetyBackupPath = safetyBackupPath ?: it.lastSafetyBackupPath,
                needsDriveAuthorization = false,
                needsGoogleReauth = false,
                consecutiveAuthFailures = 0,
                lastAuthFailureCode = null,
                lastAuthFailureReasonAr = null,
                lastAuthFailureAtMillis = 0L,
                pendingDriveAuthIntent = null,
                needsSyncPasswordRotation = false,
                autoSyncEnabled = true,
                isLoading = false,
                isSyncing = false,
                syncProgress = null,
                lastSyncTimestampMillis = now,
                lastSyncLabelAr = formatSyncTimeLabel(now, prefs.lastSyncStatus),
                errorCode = null,
                errorMessageAr = null,
                infoMessageAr = infoMsg
            )
        }
        refreshLocalSyncStats()
    }

    // =========================================================================
    // 3. Unlink This Device (keeps local data) & Delete Cloud Sync Data
    // =========================================================================

    /**
     * فك الربط من هذا الجهاز فقط: يوقف المزامنة ويمسح إعدادات الربط ومفتاح المزامنة المحلي
     * دون حذف أي بيانات محلية من قاعدة بيانات المتجر ودون حذف بيانات Google Drive.
     */
    suspend fun unlinkThisDevice(): Result<Unit> {
        debounceSyncJob?.cancel()
        stopForegroundSync()
        pendingChoicePasswordInMemory = null
        identityProvider.signOut()
        driveAuthProvider.clearAccessToken()
        keyStore.clear()
        prefs.clearAll()
        cancelReauthNotification()
        deviceIdentity.deviceIndex = 0
        updatePeriodicSyncSchedule()
        _state.update {
            buildInitialState().copy(
                currentIdentity = null,
                storeMeta = null,
                remoteInspection = null,
                devices = emptyList(),
                isCurrentDeviceRegistered = false,
                needsGoogleReauth = false,
                consecutiveAuthFailures = 0,
                lastAuthFailureCode = null,
                lastAuthFailureReasonAr = null,
                lastAuthFailureAtMillis = 0L,
                isCloudDataDeleted = false,
                pendingInitialChoice = null,
                infoMessageAr = "تم فك الربط من هذا الجهاز. بياناتك المحلية محفوظة كما هي."
            )
        }
        return Result.success(Unit)
    }

    /** توافق مع الاستدعاءات القائمة */
    suspend fun signOutAndUnlink(): Result<Unit> = unlinkThisDevice()

    /**
     * إزالة جهاز آخر من قائمة الأجهزة (للمدير فقط):
     * يخرجه من شرط التنظيف (GC) ويلزمه الانضمام من جديد إذا عاد لاحقاً.
     */
    suspend fun removeDevice(targetDeviceId: String, actor: UserEntity?): Result<CloudStoreMeta> {
        if (actor?.role != com.example.data.model.UserRole.ADMIN.name) {
            val err = SecurityException("إزالة الأجهزة متاحة للمدير فقط")
            recordFailure(err)
            return Result.failure(err)
        }
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        _state.update { it.copy(isRemovingDevice = true, errorCode = null, errorMessageAr = null, infoMessageAr = null) }
        val res = engine.removeDevice(
            accessToken = token,
            targetDeviceId = targetDeviceId,
            actor = actor
        )
        return if (res.isSuccess) {
            val updatedMeta = res.getOrThrow()
            _state.update {
                it.copy(
                    isRemovingDevice = false,
                    storeMeta = updatedMeta,
                    remoteInspection = RemoteStoreInspection.ActiveStore(updatedMeta),
                    devices = updatedMeta.devices,
                    infoMessageAr = "تمت إزالة الجهاز من المزامنة وإخراجه من شرط التنظيف. لو عاد لاحقاً سيلزمه الانضمام من جديد."
                )
            }
            Result.success(updatedMeta)
        } else {
            _state.update { it.copy(isRemovingDevice = false) }
            recordFailure(res.exceptionOrNull())
            res
        }
    }

    /**
     * حذف بيانات المزامنة من Google Drive فقط ثم فك ربط هذا الجهاز (البيانات المحلية تبقى كما هي).
     * تتوقف باقي الأجهزة المرتبطة تلقائياً برسالة «تم حذف بيانات المزامنة من Google Drive».
     */
    suspend fun deleteCloudSyncDataAndUnlink(): Result<Int> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        _state.update { it.copy(isSyncing = true, errorCode = null, errorMessageAr = null) }
        val delRes = engine.deleteAllCloudSyncData(token)
        if (delRes.isFailure) {
            recordFailure(delRes.exceptionOrNull())
            return delRes
        }
        val deletedCount = delRes.getOrThrow()
        unlinkThisDevice()
        _state.update {
            it.copy(
                infoMessageAr = "تم حذف بيانات المزامنة من Google Drive ($deletedCount ملف). بياناتك المحلية محفوظة على هذا الجهاز."
            )
        }
        return Result.success(deletedCount)
    }

    /**
     * إعادة رفع بيانات هذا الجهاز إلى Google Drive بعد اكتشاف حذف بيانات المزامنة من السحابة.
     */
    suspend fun reuploadAfterCloudDeleted(
        storeName: String,
        syncPassword: String,
        actor: UserEntity? = null
    ): Result<CloudStoreMeta> {
        return createStoreWithPassword(storeName, syncPassword, actor)
    }

    // =========================================================================
    // 4. Sync Password Change & Rotation (Any Equal Peer)
    // =========================================================================

    suspend fun changeSyncPassword(newPassword: String): Result<CloudStoreMeta> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        _state.update { it.copy(isSyncing = true, errorCode = null, errorMessageAr = null) }
        val res = engine.changeSyncPassword(token, newPassword)
        return if (res.isSuccess) {
            val updated = res.getOrThrow()
            _state.update {
                it.copy(
                    storeMeta = updated,
                    isSyncing = false,
                    needsSyncPasswordRotation = false,
                    infoMessageAr = "تم تغيير كلمة مرور المزامنة وإعادة تشفير البيانات (الإصدار ${updated.keyVersion}). أدخل الكلمة الجديدة على باقي أجهزتك."
                )
            }
            Result.success(updated)
        } else {
            recordFailure(res.exceptionOrNull())
            Result.failure(res.exceptionOrNull() ?: IllegalStateException("UNKNOWN"))
        }
    }

    suspend fun enterRotatedSyncPassword(newPassword: String): Result<CloudStoreMeta> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        val res = engine.updateLocalSyncPasswordAfterRotation(token, newPassword)
        if (res.isSuccess) {
            _state.update {
                it.copy(
                    storeMeta = res.getOrNull(),
                    needsSyncPasswordRotation = false,
                    errorCode = null,
                    errorMessageAr = null,
                    infoMessageAr = "تم تحديث كلمة مرور المزامنة بنجاح."
                )
            }
        } else {
            recordFailure(res.exceptionOrNull())
        }
        return res
    }

    // =========================================================================
    // 5. Sync Execution, Cloud-Deletion Handling, Consistency & Conflicts
    // =========================================================================

    suspend fun repairSync(allowInteractiveAuth: Boolean = true): Result<SyncCycleReport> =
        syncNow(manual = true, allowInteractiveAuth = allowInteractiveAuth, forceRepairNow = true)

    suspend fun syncNow(
        manual: Boolean = true,
        allowInteractiveAuth: Boolean = manual,
        forceRepairNow: Boolean = false
    ): Result<SyncCycleReport> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        if (prefs.requiresExplicitSyncConfirmation) {
            val err = IllegalStateException("SYNC_CONFIRMATION_REQUIRED")
            recordFailure(err)
            return Result.failure(err)
        }
        if (prefs.cloudDataDeletedOnDrive) {
            val err = IllegalStateException("CLOUD_DATA_DELETED")
            recordFailure(err)
            return Result.failure(err)
        }
        if (!manual && prefs.wifiOnlySync && !isWifiCurrentlyConnected()) {
            return Result.success(SyncCycleReport())
        }

        val tokenOutcome = obtainAccessTokenDetailed(allowInteractive = allowInteractiveAuth)
        val initialToken = when (tokenOutcome) {
            is TokenOutcome.Success -> tokenOutcome.token
            is TokenOutcome.TransientError -> {
                val err = tokenOutcome.cause ?: IllegalStateException(tokenOutcome.code)
                recordFailure(err)
                return Result.failure(err)
            }
            is TokenOutcome.NeedsResolution -> {
                val err = IllegalStateException("REAUTH_REQUIRED")
                handleAuthFailure(
                    reasonCode = tokenOutcome.reasonCode,
                    reasonAr = tokenOutcome.reasonAr,
                    technicalDetail = tokenOutcome.technicalDetail,
                    allowInteractiveAuth = allowInteractiveAuth
                )
                return Result.failure(err)
            }
        }

        _state.update { it.copy(isSyncing = true, errorCode = null, errorMessageAr = null) }
        var res = engine.syncNow(
            accessToken = initialToken,
            createSafetyBackup = { createVerifiedSafetyBackup("pre_large_delete_sync") },
            onProgress = { p -> _state.update { it.copy(syncProgress = p) } },
            forceRepairNow = forceRepairNow
        )

        // عند تلقي HTTP 401: امسح الرمز المنتهي وحاول تجديداً صامتاً مرة واحدة قبل إعلان الحاجة لإعادة الربط
        if (res.isFailure && isHttp401OrReauthError(res.exceptionOrNull())) {
            driveAuthProvider.invalidateAccessToken(initialToken)
            logStore.append("auth", "401_silent_refresh_retry", "HTTP_401 detected — clearing token and attempting 1 silent refresh")
            when (val refreshed = obtainAccessTokenDetailed(allowInteractive = false)) {
                is TokenOutcome.Success -> {
                    res = engine.syncNow(
                        accessToken = refreshed.token,
                        createSafetyBackup = { createVerifiedSafetyBackup("pre_large_delete_sync") },
                        onProgress = { p -> _state.update { it.copy(syncProgress = p) } },
                        forceRepairNow = forceRepairNow
                    )
                    if (res.isFailure && isHttp401OrReauthError(res.exceptionOrNull())) {
                        driveAuthProvider.invalidateAccessToken(refreshed.token)
                        val err = res.exceptionOrNull() ?: IllegalStateException("REAUTH_REQUIRED:HTTP_401_AFTER_RETRY")
                        handleAuthFailure(
                            reasonCode = "HTTP_401_AFTER_RETRY",
                            reasonAr = "أعد ربط حساب جوجل — انتهت صلاحية تفويض Google Drive حتى بعد محاولة التجديد التلقائي.",
                            technicalDetail = "HTTP_401_AFTER_SILENT_RETRY",
                            allowInteractiveAuth = allowInteractiveAuth
                        )
                        return Result.failure(err)
                    }
                }
                is TokenOutcome.TransientError -> {
                    val err = refreshed.cause ?: IllegalStateException(refreshed.code)
                    recordFailure(err)
                    return Result.failure(err)
                }
                is TokenOutcome.NeedsResolution -> {
                    val code = "HTTP_401_${refreshed.reasonCode}"
                    val err = IllegalStateException("REAUTH_REQUIRED:$code")
                    handleAuthFailure(
                        reasonCode = code,
                        reasonAr = refreshed.reasonAr,
                        technicalDetail = "HTTP_401|${refreshed.technicalDetail}",
                        allowInteractiveAuth = allowInteractiveAuth
                    )
                    return Result.failure(err)
                }
            }
        }

        return if (res.isSuccess) {
            val report = res.getOrThrow()
            val now = clock()
            val meta = report.storeMeta
            prefs.cloudDataDeletedOnDrive = false
            prefs.lastSyncTimestampMillis = now
            prefs.lastSyncStatus = "مزامنة ناجحة (رفع ${report.pushedRecords} / سحب ${report.pulledRecords})"
            prefs.lastErrorCode = null
            prefs.lastErrorArabic = null
            prefs.lastClockSkewWarning = report.clockSkewWarningAr
            clearAuthFailureStateAndCancelNotification()

            val safetyNote = report.safetyBackupPath?.let { "\nتم حفظ نسخة أمان محلية تلقائياً في:\n$it" }.orEmpty()
            val missingWarn = report.missingSegmentWarningAr?.takeIf { it.isNotBlank() }
            val corruptWarn = report.corruptSegmentWarningAr?.takeIf { it.isNotBlank() }
                ?: if (report.failedLinesCount > 0 || report.corruptFilesSkipped > 0) {
                    "تعذّر قراءة بعض أسطر ملفات المزامنة (${report.corruptFilesSkipped} ملف). لم تُعتَبر مستلمة بالكامل — راجع سجل المزامنة أو التعارضات."
                } else null
            val activeWarn = corruptWarn ?: missingWarn
            _state.update {
                val activeWarnCode = when {
                    corruptWarn != null -> "CORRUPT_SEGMENT"
                    missingWarn != null -> "MISSING_SEGMENT"
                    else -> it.errorCode
                }
                it.copy(
                    storeMeta = meta ?: it.storeMeta,
                    remoteInspection = meta?.let { m -> RemoteStoreInspection.ActiveStore(m) } ?: it.remoteInspection,
                    devices = meta?.devices ?: it.devices,
                    currentDeviceIndex = deviceIdentity.deviceIndex,
                    isCloudDataDeleted = false,
                    needsDriveAuthorization = false,
                    needsGoogleReauth = false,
                    consecutiveAuthFailures = 0,
                    lastAuthFailureCode = null,
                    lastAuthFailureReasonAr = null,
                    lastAuthFailureAtMillis = 0L,
                    pendingDriveAuthIntent = null,
                    isSyncing = false,
                    syncProgress = null,
                    needsSyncPasswordRotation = false,
                    lastSafetyBackupPath = report.safetyBackupPath ?: it.lastSafetyBackupPath,
                    lastSyncTimestampMillis = now,
                    lastSyncLabelAr = formatSyncTimeLabel(
                        now,
                        when {
                            corruptWarn != null -> "تحذير: ملف غير مكتمل"
                            missingWarn != null -> "تحذير: ملف مفقود"
                            else -> prefs.lastSyncStatus
                        }
                    ),
                    clockSkewWarningAr = report.clockSkewWarningAr,
                    errorCode = if (activeWarn != null) activeWarnCode else it.errorCode,
                    errorMessageAr = activeWarn ?: it.errorMessageAr,
                    infoMessageAr = when {
                        activeWarn != null -> null
                        report.snapshotRequestFulfilled ->
                            "تم إنشاء لقطة سحابية جديدة تلقائياً لمساعدة جهاز آخر في إصلاح المزامنة."
                        report.segmentCollisionRecovered ->
                            "تم حل تصادم رقم ملف المزامنة تلقائياً ورفع نفس العمليات برقم جديد بأمان."
                        report.safetyBackupPath != null ->
                            "اكتملت المزامنة (رفع ${report.pushedRecords} / سحب ${report.pulledRecords}).$safetyNote"
                        manual ->
                            "اكتملت المزامنة: تم رفع ${report.pushedRecords} وسحب ${report.pulledRecords} سجل."
                        else -> it.infoMessageAr
                    },
                    deviceHealthAlerts = report.deviceHealthAlerts
                )
            }
            refreshRepairStatus(initialToken)
            refreshLocalSyncStats()
            Result.success(report)
        } else {
            val err = res.exceptionOrNull()
            val msg = err?.message.orEmpty().uppercase()
            if (msg.contains("CLOUD_DATA_DELETED") || msg.contains("STORE_DELETED_FROM_DRIVE")) {
                handleCloudDataDeletedOnDrive()
            } else if (msg.contains("DEVICE_REMOVED_REJOIN_REQUIRED")) {
                handleDeviceRemovedFromStore()
            } else if (msg.contains("SYNC_KEY_ROTATED")) {
                _state.update { it.copy(needsSyncPasswordRotation = true) }
            }
            recordFailure(err)
            Result.failure(err ?: IllegalStateException("SYNC_FAILED"))
        }
    }

    private fun handleDeviceRemovedFromStore() {
        debounceSyncJob?.cancel()
        stopForegroundSync()
        keyStore.clear()
        prefs.autoSyncEnabled = false
        prefs.linkedStoreId = null
        prefs.lastErrorCode = "DEVICE_REMOVED_REJOIN_REQUIRED"
        prefs.lastErrorArabic = "تمت إزالة هذا الجهاز من المتجر بواسطة المدير. للعودة للمزامنة يلزم الانضمام من جديد بكلمة مرور المزامنة."
        updatePeriodicSyncSchedule()
        _state.update {
            it.copy(
                isCurrentDeviceRegistered = false,
                autoSyncEnabled = false,
                isSyncing = false,
                syncProgress = null,
                errorCode = "DEVICE_REMOVED_REJOIN_REQUIRED",
                errorMessageAr = prefs.lastErrorArabic
            )
        }
        logStore.append("devices", "device_removed_self", "تمت إزالة هذا الجهاز من المتجر — أُوقفت المزامنة حتى إعادة الانضمام")
    }

    private fun handleCloudDataDeletedOnDrive() {
        debounceSyncJob?.cancel()
        stopForegroundSync()
        prefs.cloudDataDeletedOnDrive = true
        prefs.autoSyncEnabled = false
        updatePeriodicSyncSchedule()
        _state.update {
            it.copy(
                isCloudDataDeleted = true,
                autoSyncEnabled = false,
                storeMeta = null,
                remoteInspection = RemoteStoreInspection.NoStore,
                errorCode = "CLOUD_DATA_DELETED",
                errorMessageAr = "تم حذف بيانات المزامنة من Google Drive"
            )
        }
        logStore.append("all", "cloud_data_deleted", "تم حذف بيانات المزامنة من Google Drive — تم إيقاف المزامنة التلقائية بأمان")
    }

    suspend fun syncMasterDataNow(manual: Boolean = true): Result<SyncCycleReport> =
        syncNow(manual = manual, allowInteractiveAuth = manual)

    suspend fun refreshCloudStatus(): Result<RemoteStoreInspection> {
        val engine = syncEngine ?: return Result.success(RemoteStoreInspection.NoStore)
        val token = obtainAccessToken(allowInteractive = false)
            ?: return Result.success(RemoteStoreInspection.NoStore)
        _state.update { it.copy(isLoading = true) }
        val inspRes = engine.inspectRemoteStore(token)
        if (inspRes.isSuccess) {
            val insp = inspRes.getOrThrow()
            val wasLinked = !prefs.linkedStoreId.isNullOrBlank()
            when (insp) {
                is RemoteStoreInspection.NoStore -> {
                    if (wasLinked) {
                        handleCloudDataDeletedOnDrive()
                    }
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isConfigured = identityProvider.isConfigured(),
                            currentIdentity = identityProvider.currentIdentity,
                            remoteInspection = insp,
                            storeMeta = null,
                            devices = emptyList()
                        )
                    }
                }
                is RemoteStoreInspection.LegacyStore -> {
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isConfigured = identityProvider.isConfigured(),
                            currentIdentity = identityProvider.currentIdentity,
                            remoteInspection = insp,
                            storeMeta = insp.meta,
                            devices = insp.meta.devices,
                            isCurrentDeviceRegistered = false
                        )
                    }
                }
                is RemoteStoreInspection.NewerProtocolStore -> {
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isConfigured = identityProvider.isConfigured(),
                            currentIdentity = identityProvider.currentIdentity,
                            remoteInspection = insp,
                            storeMeta = insp.meta,
                            devices = insp.meta.devices,
                            errorCode = "UNSUPPORTED_PROTOCOL_VERSION",
                            errorMessageAr = "حدّث التطبيق — يوجد جهاز آخر على إصدار بروتوكول أحدث (${insp.remoteProtocolVersion} مقابل ${insp.supportedProtocolVersion}). أُوقفت المزامنة لحماية بياناتك."
                        )
                    }
                }
                is RemoteStoreInspection.ActiveStore -> {
                    val meta = insp.meta
                    val wasRemoved = deviceIdentity.deviceId in meta.removedDevices
                    if (wasRemoved) {
                        handleDeviceRemovedFromStore()
                    }
                    val myEntry = if (wasRemoved) null else meta.findDevice(deviceIdentity.deviceId)
                    if (myEntry != null) {
                        deviceIdentity.deviceIndex = myEntry.deviceIndex
                    }
                    val registered = myEntry != null && keyStore.hasStoredKey()
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isConfigured = identityProvider.isConfigured(),
                            currentIdentity = identityProvider.currentIdentity,
                            remoteInspection = insp,
                            storeMeta = meta,
                            devices = meta.devices,
                            currentDeviceIndex = deviceIdentity.deviceIndex,
                            isCurrentDeviceRegistered = registered,
                            isCloudDataDeleted = false,
                            needsSyncPasswordRotation = registered && keyStore.getKeyVersion() != meta.keyVersion
                        )
                    }
                }
            }
            refreshLocalSyncStats()
        } else {
            recordFailure(inspRes.exceptionOrNull())
        }
        return inspRes
    }

    suspend fun refreshLocalSyncStats() {
        val engine = syncEngine ?: return
        val stats = engine.getTableStats()
        val pendingTotal = engine.countTotalPendingOutbox()
        val pendingRows = engine.db.syncDao().getPendingOutboxBatch(500)
            .groupBy { it.tableName }
            .mapValues { (_, list) -> list.map { it.entityId }.toSet() }
        val conflicts = engine.db.syncDao().getUnresolvedConflicts()
        val repair = engine.getSyncRepairStatus(null)
        _state.update {
            it.copy(
                tableStats = stats,
                pendingChangesCount = pendingTotal,
                pendingRowIdsByTable = pendingRows,
                unresolvedConflictsCount = conflicts.size,
                repairStatus = repair
            )
        }
    }

    suspend fun refreshRepairStatus(accessTokenOverride: String? = null): SyncRepairStatus {
        val engine = syncEngine ?: return SyncRepairStatus()
        val token = accessTokenOverride ?: obtainAccessToken(allowInteractive = false)
        val status = engine.getSyncRepairStatus(token)
        _state.update { it.copy(repairStatus = status) }
        return status
    }

    suspend fun resolveConflict(conflictId: String) {
        syncEngine?.db?.syncDao()?.resolveConflict(conflictId)
        refreshLocalSyncStats()
    }

    suspend fun fetchDeviceParityComparisons(): Result<List<DeviceParityComparison>> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = false)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        return engine.fetchDeviceParityComparisons(token)
    }

    suspend fun checkPendingReferenceSnapshot(): Result<ReferenceAdoptionPreview?> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = false)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        val res = engine.checkPendingReferenceSnapshot(token)
        if (res.isSuccess) {
            _state.update { it.copy(pendingReferencePreview = res.getOrNull()) }
        }
        return res
    }

    suspend fun publishReferenceSnapshot(actor: UserEntity?): Result<CloudStoreMeta> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        val res = engine.publishReferenceSnapshot(
            accessToken = token,
            actor = actor,
            createSafetyBackup = { createVerifiedSafetyBackup("pre_publish_reference") }
        )
        if (res.isSuccess) {
            val meta = res.getOrThrow()
            _state.update {
                it.copy(
                    pendingReferencePreview = null,
                    infoMessageAr = "تم اعتماد هذا الجهاز كمرجع للمتجر (رقم المرجع #${meta.referenceEpoch}). سيُطلب التأكيد من الأجهزة الأخرى عند مزامنتها."
                )
            }
            refreshLocalSyncStats()
        } else {
            recordFailure(res.exceptionOrNull())
        }
        return res
    }

    suspend fun adoptReferenceSnapshot(expectedEpoch: Long): Result<SyncEngine.ReferenceAdoptionResult> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        val exportDir = java.io.File(appContext.filesDir, "sync_exports")
        val res = engine.adoptReferenceSnapshot(
            accessToken = token,
            expectedEpoch = expectedEpoch,
            exportDir = exportDir,
            createSafetyBackup = { createVerifiedSafetyBackup("pre_adopt_reference_epoch_$expectedEpoch") }
        )
        if (res.isSuccess) {
            val outcome = res.getOrThrow()
            val reportNote = outcome.exportedReportPath?.let { "\nتم تصدير السجلات المحلية في:\n$it" }.orEmpty()
            val backupNote = outcome.safetyBackupPath?.let { "\nتم حفظ نسخة الأمان في:\n$it" }.orEmpty()
            _state.update {
                it.copy(
                    pendingReferencePreview = null,
                    lastSafetyBackupPath = outcome.safetyBackupPath ?: it.lastSafetyBackupPath,
                    infoMessageAr = "تم اعتماد المرجع #${outcome.referenceEpoch} بنجاح.$reportNote$backupNote"
                )
            }
            refreshLocalSyncStats()
        } else {
            recordFailure(res.exceptionOrNull())
        }
        return res
    }

    fun exportLocalOnlyRecordsToAppDir(preview: ReferenceAdoptionPreview): Result<java.io.File> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val exportDir = java.io.File(appContext.filesDir, "sync_exports")
        return engine.exportLocalOnlyRecordsReport(preview, exportDir)
    }

    suspend fun previewMissingRecordMerge(forceNewRequest: Boolean = false): Result<MissingRecordMergePreview> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = false)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        return engine.previewMissingRecordMerge(token, forceNewRequest = forceNewRequest)
    }

    suspend fun executeMissingRecordMerge(
        conflictChoices: Map<String, MergeConflictChoice> = emptyMap()
    ): Result<MissingRecordMergeResult> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        val res = engine.executeMissingRecordMerge(
            accessToken = token,
            conflictChoices = conflictChoices,
            createSafetyBackup = { createVerifiedSafetyBackup("pre_missing_record_merge") }
        )
        if (res.isSuccess) {
            val out = res.getOrThrow()
            _state.update {
                it.copy(
                    lastSafetyBackupPath = out.safetyBackupPath ?: it.lastSafetyBackupPath,
                    infoMessageAr = "تم دمج السجلات الناقصة: إرسال ${out.missingRecordsSent} عملية (${out.enqueuedBundleRows} سجل)، تجاهل ${out.skippedTombstonedCount} محذوف، واستلام ${out.pulledAfterSync} سجل."
                )
            }
            refreshLocalSyncStats()
        } else {
            recordFailure(res.exceptionOrNull())
        }
        return res
    }

    fun exportParityReportText(comparisons: List<DeviceParityComparison>): String =
        formatParityReportText(comparisons, clock())

    suspend fun skipCorruptSegment(fileName: String, actor: UserEntity?): Result<Long> {
        if (actor?.role != com.example.data.model.UserRole.ADMIN.name) {
            val err = SecurityException("تخطي الملف التالف متاح للمدير فقط")
            recordFailure(err)
            return Result.failure(err)
        }
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val res = engine.skipCorruptSegment(fileName, actor)
        if (res.isSuccess) {
            _state.update {
                it.copy(
                    infoMessageAr = "تم تخطي الملف التالف ($fileName) وتقديم المؤشر وتسجيل العملية في السجل."
                )
            }
            refreshLocalSyncStats()
        } else {
            recordFailure(res.exceptionOrNull())
        }
        return res
    }

    suspend fun runConsistencyCheck(): List<IntegrityDiscrepancy> {
        val engine = syncEngine ?: return emptyList()
        _state.update { it.copy(isCheckingConsistency = true) }
        return try {
            val list = engine.recomputer.verifyConsistency()
            val now = clock()
            val dupVoidCount = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.example.util.IntegrityChecker(engine.db).recordDuplicateVoidConflicts(now)
            }
            prefs.lastConsistencyCheckMillis = now
            prefs.lastConsistencyCheckIssueCount = list.size
            _state.update {
                it.copy(
                    consistencyDiscrepancies = list,
                    lastConsistencyCheckMillis = now,
                    lastConsistencyCheckIssueCount = list.size,
                    isCheckingConsistency = false,
                    infoMessageAr = when {
                        list.isEmpty() && dupVoidCount == 0 ->
                            "فحص الاتساق مكتمل: كل الأرصدة والمخزون متطابقة تماماً."
                        list.isEmpty() && dupVoidCount > 0 ->
                            "الأرصدة متطابقة، لكن تم رصد $dupVoidCount حركة إلغاء قديمة مكررة في تعارضات المزامنة للمراجعة (لم يُحذف شيء تلقائياً)."
                        dupVoidCount > 0 ->
                            "فحص الاتساق رصد ${list.size} فرق في الأرصدة/المخزون و$dupVoidCount حركة إلغاء قديمة مكررة للمراجعة."
                        else ->
                            "فحص الاتساق رصد ${list.size} فرق في الأرصدة أو المخزون."
                    }
                )
            }
            refreshLocalSyncStats()
            list
        } catch (t: Throwable) {
            _state.update { it.copy(isCheckingConsistency = false) }
            recordFailure(t)
            emptyList()
        }
    }

    suspend fun recomputeAllBalancesAndStock(): List<IntegrityDiscrepancy> {
        val engine = syncEngine ?: return emptyList()
        _state.update { it.copy(isCheckingConsistency = true) }
        engine.recomputer.recomputeAll()
        val remaining = engine.recomputer.verifyConsistency()
        val now = clock()
        prefs.lastConsistencyCheckMillis = now
        prefs.lastConsistencyCheckIssueCount = remaining.size
        _state.update {
            it.copy(
                consistencyDiscrepancies = remaining,
                lastConsistencyCheckMillis = now,
                lastConsistencyCheckIssueCount = remaining.size,
                isCheckingConsistency = false,
                infoMessageAr = if (remaining.isEmpty()) {
                    "تمت إعادة الحساب بنجاح: كل الأرصدة والمخزون متطابقة تماماً."
                } else {
                    "تمت إعادة الحساب وبقي ${remaining.size} فرق يحتاج مراجعة."
                }
            )
        }
        refreshLocalSyncStats()
        return remaining
    }

    fun setAutoSyncEnabled(enabled: Boolean) {
        prefs.autoSyncEnabled = enabled
        _state.update { it.copy(autoSyncEnabled = enabled) }
        updatePeriodicSyncSchedule()
    }

    fun setWifiOnlySync(wifiOnly: Boolean) {
        prefs.wifiOnlySync = wifiOnly
        _state.update { it.copy(wifiOnlySync = wifiOnly) }
        updatePeriodicSyncSchedule()
    }

    fun updateDeviceName(newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isBlank()) return
        deviceIdentity.deviceName = trimmed
        _state.update { it.copy(currentDeviceName = trimmed) }
    }

    @Volatile
    private var bulkOperationSuppressCount: Int = 0

    @Volatile
    private var hadLocalChangesDuringBulkOp: Boolean = false

    fun beginBulkLocalMutation() {
        bulkOperationSuppressCount++
        debounceSyncJob?.cancel()
    }

    fun endBulkLocalMutation(scope: CoroutineScope? = null) {
        if (bulkOperationSuppressCount > 0) {
            bulkOperationSuppressCount--
        }
        if (bulkOperationSuppressCount == 0 && hadLocalChangesDuringBulkOp) {
            hadLocalChangesDuringBulkOp = false
            if (scope != null) {
                onLocalMasterTableChanged(scope)
            }
        }
    }

    fun onLocalMasterTableChanged(scope: CoroutineScope) {
        if (syncEngine?.isApplyingRemote == true) return
        if (!isCloudLinkActive() || !prefs.autoSyncEnabled || prefs.requiresExplicitSyncConfirmation) return
        if (bulkOperationSuppressCount > 0) {
            hadLocalChangesDuringBulkOp = true
            return
        }

        debounceSyncJob?.cancel()
        debounceSyncJob = scope.launch(Dispatchers.IO) {
            delay(debounceDelayMs)
            if (syncEngine?.isApplyingRemote == true || bulkOperationSuppressCount > 0) return@launch
            requestCoalescedAutoSync(scope, enforceCooldown = false)
        }
    }

    internal fun requestCoalescedAutoSync(scope: CoroutineScope, enforceCooldown: Boolean): Boolean {
        if (!isCloudLinkActive() || !prefs.autoSyncEnabled || prefs.requiresExplicitSyncConfirmation) return false
        val jobToStart: Job? = synchronized(autoSyncLock) {
            if (activeAutoSyncJob?.isActive == true) {
                pendingResync = true
                return true
            }
            val now = clock()
            if (enforceCooldown && lastForegroundTriggerMs > 0L && (now - lastForegroundTriggerMs) < foregroundCooldownMs) {
                return false
            }
            lastForegroundTriggerMs = now
            pendingResync = false
            val job = scope.launch(Dispatchers.IO) {
                try {
                    while (true) {
                        syncNow(manual = false, allowInteractiveAuth = false)
                        val runAnother = synchronized(autoSyncLock) {
                            if (pendingResync && isCloudLinkActive() && prefs.autoSyncEnabled && !prefs.requiresExplicitSyncConfirmation) {
                                pendingResync = false
                                lastForegroundTriggerMs = clock()
                                true
                            } else {
                                pendingResync = false
                                false
                            }
                        }
                        if (!runAnother) break
                    }
                } finally {
                    synchronized(autoSyncLock) {
                        pendingResync = false
                        activeAutoSyncJob = null
                    }
                }
            }
            activeAutoSyncJob = job
            job
        }
        return jobToStart != null
    }

    fun startForegroundSync(scope: CoroutineScope) {
        if (!isCloudLinkActive() || !prefs.autoSyncEnabled || prefs.requiresExplicitSyncConfirmation) return
        requestCoalescedAutoSync(scope, enforceCooldown = true)
        foregroundPollingJob?.cancel()
        foregroundPollingJob = scope.launch(Dispatchers.IO) {
            while (true) {
                delay(FOREGROUND_POLL_INTERVAL_MS)
                if (isCloudLinkActive() && prefs.autoSyncEnabled && !prefs.requiresExplicitSyncConfirmation) {
                    requestCoalescedAutoSync(scope, enforceCooldown = false)
                }
            }
        }
    }

    fun stopForegroundSync() {
        foregroundPollingJob?.cancel()
        foregroundPollingJob = null
    }

    suspend fun touchDeviceLastSeenIfDue() {
        if (!isCloudLinkActive() || !prefs.autoSyncEnabled) return
        val inFlightOrRecent = synchronized(autoSyncLock) {
            activeAutoSyncJob?.isActive == true ||
                (lastForegroundTriggerMs > 0L && (clock() - lastForegroundTriggerMs) < foregroundCooldownMs)
        }
        if (inFlightOrRecent) return
        refreshCloudStatus()
    }

    fun registerConnectivityCallback(scope: CoroutineScope) {
        if (networkCallback != null) return
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val wifi = isWifiCurrentlyConnected()
                    _state.update { it.copy(isOnline = true, isWifiConnected = wifi) }
                    val reconnectedAfterLoss = sawNetworkLost
                    sawNetworkLost = false
                    if (isCloudLinkActive() && prefs.autoSyncEnabled && !prefs.requiresExplicitSyncConfirmation) {
                        requestCoalescedAutoSync(scope, enforceCooldown = !reconnectedAfterLoss)
                    }
                }

                override fun onLost(network: Network) {
                    sawNetworkLost = true
                    _state.update { it.copy(isOnline = false, isWifiConnected = false) }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        }
    }

    fun getDiagnosticsInfo(): CloudDiagnosticsInfo {
        val (sha1, sha256) = AppSignatureHelper.getSigningFingerprints(appContext)
        return CloudDiagnosticsInfo(
            packageName = appContext.packageName,
            sha1 = sha1,
            sha256 = sha256,
            googleSignInConfigured = identityProvider.isConfigured(),
            webClientIdPresent = identityProvider.hasWebClientId(),
            driveScope = CloudIdentity.DRIVE_APPDATA_SCOPE,
            deviceId = deviceIdentity.deviceId,
            deviceName = deviceIdentity.deviceName,
            deviceIndex = deviceIdentity.deviceIndex,
            lastErrorCode = prefs.lastErrorCode,
            lastErrorArabic = prefs.lastErrorArabic
        )
    }

    fun updatePeriodicSyncSchedule() {
        CloudMasterSyncWorker.scheduleOrCancel(
            context = appContext,
            enabled = isCloudLinkActive() && prefs.autoSyncEnabled && !prefs.requiresExplicitSyncConfirmation,
            wifiOnly = prefs.wifiOnlySync
        )
    }

    private sealed class TokenOutcome {
        data class Success(val token: String) : TokenOutcome()
        data class NeedsResolution(
            val reasonCode: String,
            val reasonAr: String,
            val technicalDetail: String
        ) : TokenOutcome()
        data class TransientError(
            val code: String,
            val messageAr: String,
            val cause: Throwable? = null
        ) : TokenOutcome()
    }

    private fun isHttp401OrReauthError(err: Throwable?): Boolean {
        val msg = err?.message.orEmpty().uppercase()
        return msg.contains("401") || msg.contains("REAUTH") || msg.contains("UNAUTHENTICATED")
    }

    private suspend fun obtainAccessTokenDetailed(allowInteractive: Boolean): TokenOutcome {
        driveAuthProvider.getCachedAccessToken()?.let { return TokenOutcome.Success(it) }
        return when (val auth = driveAuthProvider.authorizeDriveAppData(allowInteractive)) {
            is DriveAuthResult.Authorized -> TokenOutcome.Success(auth.accessToken)
            is DriveAuthResult.NeedsUserResolution -> {
                _state.update {
                    it.copy(
                        needsDriveAuthorization = true,
                        pendingDriveAuthIntent = auth.pendingIntent,
                        infoMessageAr = auth.messageAr
                    )
                }
                TokenOutcome.NeedsResolution(
                    reasonCode = "HAS_RESOLUTION",
                    reasonAr = auth.messageAr,
                    technicalDetail = "HAS_RESOLUTION"
                )
            }
            is DriveAuthResult.ReauthRequired -> {
                TokenOutcome.NeedsResolution(
                    reasonCode = auth.reasonCode,
                    reasonAr = auth.reason,
                    technicalDetail = auth.technicalDetail
                )
            }
            is DriveAuthResult.Error -> {
                TokenOutcome.TransientError(
                    code = auth.code,
                    messageAr = auth.messageAr,
                    cause = auth.cause
                )
            }
        }
    }

    private suspend fun obtainAccessToken(allowInteractive: Boolean): String? {
        return (obtainAccessTokenDetailed(allowInteractive) as? TokenOutcome.Success)?.token
    }

    private fun recordAuthFailureOnly(reasonCode: String, reasonAr: String, technicalDetail: String) {
        val now = clock()
        val cleanCode = reasonCode.trim().ifBlank { "REAUTH_REQUIRED" }.take(64)
        val cleanDetail = technicalDetail.trim().ifBlank { cleanCode }.take(120)
        prefs.needsGoogleReauth = true
        prefs.lastAuthFailureCode = cleanCode
        prefs.lastAuthFailureReason = reasonAr
        prefs.lastAuthFailureAtMillis = now
        prefs.lastErrorCode = cleanCode
        prefs.lastErrorArabic = reasonAr
        _state.update {
            it.copy(
                isLoading = false,
                isSyncing = false,
                syncProgress = null,
                needsDriveAuthorization = true,
                needsGoogleReauth = true,
                lastAuthFailureCode = cleanCode,
                lastAuthFailureReasonAr = reasonAr,
                lastAuthFailureAtMillis = now,
                errorCode = cleanCode,
                errorMessageAr = reasonAr
            )
        }
        logStore.append("auth", "reauth_required", "branch=$cleanCode detail=$cleanDetail")
    }

    private fun handleAuthFailure(
        reasonCode: String,
        reasonAr: String,
        technicalDetail: String,
        allowInteractiveAuth: Boolean
    ) {
        val now = clock()
        val cleanCode = reasonCode.trim().ifBlank { "REAUTH_REQUIRED" }.take(64)
        val cleanDetail = technicalDetail.trim().ifBlank { cleanCode }.take(120)
        val nextCount = prefs.consecutiveAuthFailures + 1
        prefs.consecutiveAuthFailures = nextCount
        prefs.needsGoogleReauth = true
        prefs.lastAuthFailureCode = cleanCode
        prefs.lastAuthFailureReason = reasonAr
        prefs.lastAuthFailureAtMillis = now
        prefs.lastErrorCode = cleanCode
        prefs.lastErrorArabic = reasonAr

        _state.update {
            it.copy(
                isLoading = false,
                isSyncing = false,
                syncProgress = null,
                needsDriveAuthorization = true,
                needsGoogleReauth = true,
                consecutiveAuthFailures = nextCount,
                lastAuthFailureCode = cleanCode,
                lastAuthFailureReasonAr = reasonAr,
                lastAuthFailureAtMillis = now,
                errorCode = cleanCode,
                errorMessageAr = reasonAr
            )
        }
        logStore.append(
            table = "auth",
            operation = "reauth_required",
            result = "branch=$cleanCode consecutive=$nextCount detail=$cleanDetail"
        )

        if (!allowInteractiveAuth) {
            maybeNotifyGoogleReauthRequired(consecutiveCount = nextCount, now = now)
        }
    }

    private fun clearAuthFailureStateAndCancelNotification() {
        prefs.consecutiveAuthFailures = 0
        prefs.needsGoogleReauth = false
        prefs.lastAuthFailureCode = null
        prefs.lastAuthFailureReason = null
        prefs.lastAuthFailureAtMillis = 0L
        cancelReauthNotification()
    }

    private fun cancelReauthNotification() {
        runCatching {
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.cancel(SYNC_REAUTH_NOTIFICATION_ID)
        }
    }

    private fun maybeNotifyGoogleReauthRequired(consecutiveCount: Int, now: Long) {
        if (consecutiveCount < REAUTH_NOTIFY_MIN_CONSECUTIVE_FAILURES) return
        val lastNotified = prefs.lastReauthNotificationMillis
        if (lastNotified > 0L && (now - lastNotified) < REAUTH_NOTIFY_COOLDOWN_MS) {
            return
        }
        prefs.lastReauthNotificationMillis = now
        notifyGoogleReauthRequired()
    }

    private fun notifyGoogleReauthRequired() {
        runCatching {
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    SYNC_NOTIFICATION_CHANNEL_ID,
                    "مزامنة متجري السحابية (تنبيه صامت)",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "تنبيه صامت عند توقف تفويض Google Drive للمزامنة السحابية"
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(ch)
            }
            val intent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_SCREEN, EXTRA_OPEN_SCREEN_CLOUD_SYNC)
                putExtra(EXTRA_FOCUS_REAUTH, true)
            }
            val pi = PendingIntent.getActivity(
                appContext,
                SYNC_REAUTH_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(appContext, SYNC_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("أعد ربط حساب جوجل")
                .setContentText("توقفت مزامنة متجري على Google Drive مؤقتاً. افتح شاشة المزامنة لإعادة ربط حساب جوجل.")
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(SYNC_REAUTH_NOTIFICATION_ID, notification)
        }
    }

    private fun isWifiCurrentlyConnected(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
            val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (_: Throwable) {
            true
        }
    }

    private fun recordFailure(err: Throwable?) {
        val translated = translateAuthThrowable(err)
        prefs.lastErrorCode = translated.code
        prefs.lastErrorArabic = translated.messageAr
        _state.update {
            it.copy(
                isLoading = false,
                isSyncing = false,
                syncProgress = null,
                errorCode = translated.code,
                errorMessageAr = translated.messageAr
            )
        }
        logStore.append("all", "error", "${translated.code}: ${translated.messageAr}")
    }

    private fun formatSyncTimeLabel(ts: Long, status: String?): String {
        if (ts <= 0L) return "لم تتم بعد"
        val df = SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.US)
        val suffix = status?.takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""
        return "${df.format(Date(ts))}$suffix"
    }

    companion object {
        const val AUTO_SYNC_DEBOUNCE_MS = 15_000L
        const val FOREGROUND_SYNC_COOLDOWN_MS = 30_000L
        const val FOREGROUND_POLL_INTERVAL_MS = 3L * 60L * 1000L
        const val REAUTH_NOTIFY_MIN_CONSECUTIVE_FAILURES = 3
        const val REAUTH_NOTIFY_COOLDOWN_MS = 24L * 60L * 60L * 1000L
        const val SYNC_NOTIFICATION_CHANNEL_ID = "matgari_drive_sync_reauth_low_v2"
        const val SYNC_REAUTH_NOTIFICATION_ID = 4011
        const val EXTRA_OPEN_SCREEN = "extra_open_screen"
        const val EXTRA_OPEN_SCREEN_CLOUD_SYNC = "cloud_sync"
        const val EXTRA_FOCUS_REAUTH = "extra_focus_reauth"
    }
}
