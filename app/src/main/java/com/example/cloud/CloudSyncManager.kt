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
    val devices: List<CloudDevice> = emptyList(),
    val pendingJoinRequests: List<JoinRequestEntry> = emptyList(),
    val currentDeviceId: String = "",
    val currentDeviceName: String = "",
    val currentDeviceIndex: Int = 0,
    val currentDeviceRole: CloudDeviceRole? = null,
    val isCurrentDeviceRegistered: Boolean = false,
    val isPendingApproval: Boolean = false,
    val isDeviceDisabled: Boolean = false,
    val needsDriveAuthorization: Boolean = false,
    val pendingDriveAuthIntent: PendingIntent? = null,
    val needsSyncPasswordRotation: Boolean = false,
    val autoSyncEnabled: Boolean = false,
    val wifiOnlySync: Boolean = true,
    val experimentalConsentAccepted: Boolean = true,
    val pendingChangesCount: Int = 0,
    val unresolvedConflictsCount: Int = 0,
    val consistencyDiscrepancies: List<IntegrityDiscrepancy> = emptyList(),
    val lastSyncLabelAr: String = "لم تتم بعد",
    val lastSyncTimestampMillis: Long = 0L,
    val isLoading: Boolean = false,
    val isSyncing: Boolean = false,
    val isJoiningStore: Boolean = false,
    val lastJoinFailed: Boolean = false,
    val syncProgress: SyncProgress? = null,
    val isOnline: Boolean = true,
    val isWifiConnected: Boolean = true,
    val clockSkewWarningAr: String? = null,
    val tableStats: List<SyncTableStats> = emptyList(),
    val pendingRowIdsByTable: Map<String, Set<String>> = emptyMap(),
    val requiresExplicitSyncConfirmation: Boolean = false,
    val requiresExplicitSyncReasonAr: String? = null,
    val errorCode: String? = null,
    val errorMessageAr: String? = null,
    val infoMessageAr: String? = null
) {
    val isSignedIn: Boolean
        get() = currentIdentity != null

    val isLinkedActive: Boolean
        get() = storeMeta != null && isCurrentDeviceRegistered && !isDeviceDisabled && !isPendingApproval

    val isSecondaryDevice: Boolean
        get() = isLinkedActive && currentDeviceRole == CloudDeviceRole.SECONDARY

    val isPrimaryDevice: Boolean
        get() = isLinkedActive && currentDeviceRole == CloudDeviceRole.PRIMARY

    val isBootstrapCompleted: Boolean
        get() = storeMeta?.bootstrapCompleted == true

    val canSyncNow: Boolean
        get() = isLinkedActive &&
            isBootstrapCompleted &&
            !requiresExplicitSyncConfirmation &&
            !needsSyncPasswordRotation
}

/**
 * منسّق حالة «المزامنة السحابية عبر Google Drive» لنموذج «متجر واحد = حساب Gmail واحد مشترك»
 * بتشفير طرف-لطرف (AES-256-GCM + PBKDF2 310k) ونطاق `drive.appdata` فقط (Google Drive مباشر فقط).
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
    private val foregroundCooldownMs: Long = FOREGROUND_SYNC_COOLDOWN_MS
) {
    var onSessionResetAfterSync: (suspend (reasonAr: String) -> Unit)? = null
    var isAppLockEnabledProvider: (() -> Boolean)? = null

    private var debounceSyncJob: Job? = null
    private var foregroundPollingJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var lastForegroundTriggerMs: Long = 0L

    private val _state = MutableStateFlow(buildInitialState())
    val state: StateFlow<CloudSyncUiState> = _state.asStateFlow()

    val unresolvedConflictsFlow: Flow<List<SyncConflictEntity>>
        get() = syncEngine?.db?.syncDao()?.observeUnresolvedConflicts() ?: flowOf(emptyList())

    private fun buildInitialState(): CloudSyncUiState {
        val configured = identityProvider.isConfigured()
        val identity = identityProvider.currentIdentity
        val savedRole = CloudDeviceRole.fromString(prefs.deviceRole)
        val hasSavedLink = !prefs.linkedStoreId.isNullOrBlank() && savedRole != null
        val lastTs = prefs.lastSyncTimestampMillis
        return CloudSyncUiState(
            isConfigured = configured,
            currentIdentity = identity,
            currentDeviceId = deviceIdentity.deviceId,
            currentDeviceName = deviceIdentity.deviceName,
            currentDeviceIndex = deviceIdentity.deviceIndex,
            currentDeviceRole = savedRole,
            isCurrentDeviceRegistered = hasSavedLink,
            isDeviceDisabled = prefs.isDeviceDisabled,
            autoSyncEnabled = prefs.autoSyncEnabled,
            wifiOnlySync = prefs.wifiOnlySync,
            experimentalConsentAccepted = true,
            lastSyncTimestampMillis = lastTs,
            lastSyncLabelAr = formatSyncTimeLabel(lastTs, prefs.lastSyncStatus),
            clockSkewWarningAr = prefs.lastClockSkewWarning,
            requiresExplicitSyncConfirmation = prefs.requiresExplicitSyncConfirmation,
            requiresExplicitSyncReasonAr = prefs.requiresExplicitSyncReason,
            errorCode = prefs.lastErrorCode,
            errorMessageAr = prefs.lastErrorArabic
        )
    }

    private fun isAppLockSatisfied(): Boolean {
        val provider = isAppLockEnabledProvider ?: return true
        return provider()
    }

    fun isCloudLinkActive(): Boolean {
        val s = _state.value
        if (s.isLinkedActive) return true
        return !prefs.linkedStoreId.isNullOrBlank() &&
            !prefs.deviceRole.isNullOrBlank() &&
            !prefs.isDeviceDisabled
    }

    fun isSecondaryDeviceRestricted(): Boolean {
        val s = _state.value
        if (s.isSecondaryDevice) return true
        return !prefs.linkedStoreId.isNullOrBlank() &&
            CloudDeviceRole.fromString(prefs.deviceRole) == CloudDeviceRole.SECONDARY &&
            !prefs.isDeviceDisabled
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
        keyStore.clear()
        driveAuthProvider.clearAccessToken()
        prefs.clearAll()
        deviceIdentity.deviceIndex = 0
        updatePeriodicSyncSchedule()
        _state.update {
            buildInitialState().copy(
                storeMeta = null,
                devices = emptyList(),
                pendingJoinRequests = emptyList(),
                isCurrentDeviceRegistered = false,
                currentDeviceRole = null,
                infoMessageAr = "تم فصل الربط السحابي محلياً بعد مسح بيانات المتجر."
            )
        }
    }

    // =========================================================================
    // Sign-In & Drive Authorization (`drive.appdata` ONLY)
    // =========================================================================

    suspend fun signInWithGoogle(activityContext: Context): Result<CloudIdentity> {
        _state.update { it.copy(isLoading = true, errorCode = null, errorMessageAr = null) }
        val signInRes = identityProvider.signIn(activityContext)
        if (signInRes.isFailure) {
            val err = signInRes.exceptionOrNull()
            recordFailure(err)
            return Result.failure(err ?: IllegalStateException("SIGN_IN_FAILED"))
        }
        val identity = signInRes.getOrThrow()
        prefs.linkedAccountEmail = identity.email
        _state.update { it.copy(currentIdentity = identity, isLoading = false) }

        // Authorize Google Drive (appDataFolder ONLY)
        when (val auth = driveAuthProvider.authorizeDriveAppData(allowInteractiveResolution = true)) {
            is DriveAuthResult.Authorized -> {
                _state.update { it.copy(needsDriveAuthorization = false, pendingDriveAuthIntent = null) }
                refreshCloudStatus()
            }
            is DriveAuthResult.NeedsUserResolution -> {
                _state.update {
                    it.copy(
                        needsDriveAuthorization = true,
                        pendingDriveAuthIntent = auth.pendingIntent,
                        infoMessageAr = auth.messageAr
                    )
                }
            }
            is DriveAuthResult.ReauthRequired -> {
                _state.update { it.copy(needsDriveAuthorization = true, errorCode = "REAUTH_REQUIRED", errorMessageAr = auth.reason) }
            }
            is DriveAuthResult.Error -> {
                _state.update { it.copy(errorCode = auth.code, errorMessageAr = auth.messageAr) }
            }
        }
        return Result.success(identity)
    }

    /**
     * ربط فوري ومزامنة بضغطة واحدة عبر حساب Gmail فقط (للجهاز الأول أو أي جهاز إضافي):
     * - بعد اختيار حساب Gmail، ينشئ المتجر أو ينضم إليه تلقائياً بدون كلمة مرور إضافية أو موافقة يدوية.
     */
    suspend fun connectWithGmailOnly(
        activityContext: Context,
        storeName: String,
        actor: UserEntity? = null
    ): Result<SyncCycleReport> {
        _state.update { it.copy(isLoading = true, errorCode = null, errorMessageAr = null) }
        val signInRes = identityProvider.signIn(activityContext)
        if (signInRes.isFailure) {
            val err = signInRes.exceptionOrNull()
            recordFailure(err)
            return Result.failure(err ?: IllegalStateException("SIGN_IN_FAILED"))
        }
        return finishGmailAutoLink(signInRes.getOrThrow(), storeName, actor)
    }

    /**
     * معالجة نتيجة شاشة اختيار حساب Gmail (GoogleSignIn Intent) وإكمال الربط والمزامنة تلقائياً.
     */
    suspend fun handleGmailSignInIntentCompleted(
        result: Result<CloudIdentity>,
        storeName: String,
        actor: UserEntity? = null
    ): Result<SyncCycleReport> {
        if (result.isFailure) {
            val err = result.exceptionOrNull()
            recordFailure(err)
            return Result.failure(err ?: IllegalStateException("SIGN_IN_FAILED"))
        }
        return finishGmailAutoLink(result.getOrThrow(), storeName, actor)
    }

    suspend fun finishGmailAutoLink(
        identity: CloudIdentity,
        storeName: String,
        actor: UserEntity? = null
    ): Result<SyncCycleReport> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        prefs.linkedAccountEmail = identity.email
        val joining = !isCloudLinkActive()
        _state.update {
            it.copy(
                currentIdentity = identity,
                isLoading = false,
                isSyncing = true,
                isJoiningStore = joining,
                lastJoinFailed = false,
                syncProgress = if (joining) {
                    SyncProgress(phaseLabelAr = "جاري تحميل بيانات المتجر والمستخدمين...", completedSteps = 0, totalSteps = 4)
                } else {
                    it.syncProgress
                },
                errorCode = null,
                errorMessageAr = null
            )
        }

        val token = obtainAccessToken(allowInteractive = true)
        if (token == null) {
            _state.update { it.copy(isSyncing = false, isLoading = false, isJoiningStore = false) }
            return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        }

        val res = engine.autoConnectWithGmail(
            accessToken = token,
            storeId = identity.uid,
            storeName = storeName,
            actor = actor,
            onProgress = { p -> _state.update { it.copy(syncProgress = p) } }
        )
        return if (res.isSuccess) {
            val report = res.getOrThrow()
            val meta = report.storeMeta
            val myEntry = meta?.findDevice(deviceIdentity.deviceId)
            val myRole = myEntry?.role ?: CloudDeviceRole.PRIMARY
            val myIndex = myEntry?.deviceIndex ?: 0
            val now = clock()
            deviceIdentity.deviceIndex = myIndex
            prefs.linkedStoreId = identity.uid
            prefs.linkedStoreName = meta?.name ?: storeName
            prefs.linkedAccountEmail = identity.email
            prefs.deviceRole = myRole.name
            prefs.isDeviceDisabled = false
            prefs.autoSyncEnabled = true
            prefs.lastSyncTimestampMillis = now
            prefs.lastSyncStatus = if (myRole == CloudDeviceRole.PRIMARY) {
                "تم ربط الحساب ورفع بيانات المتجر بنجاح"
            } else {
                "تم ربط الجهاز ومزامنة بيانات المتجر بنجاح"
            }
            prefs.lastErrorCode = null
            prefs.lastErrorArabic = null
            updatePeriodicSyncSchedule()
            _state.update {
                it.copy(
                    currentIdentity = identity,
                    storeMeta = meta,
                    devices = meta?.approvedDevices ?: emptyList(),
                    pendingJoinRequests = emptyList(),
                    currentDeviceRole = myRole,
                    currentDeviceIndex = myIndex,
                    isCurrentDeviceRegistered = true,
                    isPendingApproval = false,
                    isDeviceDisabled = false,
                    needsDriveAuthorization = false,
                    pendingDriveAuthIntent = null,
                    needsSyncPasswordRotation = false,
                    autoSyncEnabled = true,
                    isLoading = false,
                    isSyncing = false,
                    isJoiningStore = false,
                    lastJoinFailed = false,
                    syncProgress = null,
                    lastSyncTimestampMillis = now,
                    lastSyncLabelAr = formatSyncTimeLabel(now, prefs.lastSyncStatus),
                    infoMessageAr = if (myRole == CloudDeviceRole.PRIMARY) {
                        "تم ربط حساب Gmail بنجاح. سجّل بنفس الحساب على أي جهاز آخر للمزامنة التلقائية."
                    } else {
                        "تم ربط هذا الجهاز ومزامنة كافة بيانات المتجر بنجاح."
                    }
                )
            }
            refreshLocalSyncStats()
            if (report.currentUserInvalidated) {
                onSessionResetAfterSync?.invoke("تمت مزامنة مستخدمي المتجر. سجّل الدخول بحسابك ورقمك السري.")
            }
            Result.success(report)
        } else {
            recordFailure(res.exceptionOrNull(), isJoinFailure = joining)
            Result.failure(res.exceptionOrNull() ?: IllegalStateException("SYNC_FAILED"))
        }
    }

    suspend fun onDriveAuthorizationCompleted(result: DriveAuthResult, storeName: String = "متجري") {
        when (result) {
            is DriveAuthResult.Authorized -> {
                _state.update {
                    it.copy(
                        needsDriveAuthorization = false,
                        pendingDriveAuthIntent = null,
                        errorCode = null,
                        errorMessageAr = null
                    )
                }
                val id = identityProvider.currentIdentity
                if (id != null && !isCloudLinkActive()) {
                    finishGmailAutoLink(id, storeName)
                } else {
                    refreshCloudStatus()
                }
            }
            is DriveAuthResult.ReauthRequired -> {
                _state.update { it.copy(needsDriveAuthorization = true, errorCode = "REAUTH_REQUIRED", errorMessageAr = result.reason) }
            }
            is DriveAuthResult.Error -> {
                _state.update { it.copy(errorCode = result.code, errorMessageAr = result.messageAr) }
            }
            is DriveAuthResult.NeedsUserResolution -> {
                _state.update { it.copy(needsDriveAuthorization = true, pendingDriveAuthIntent = result.pendingIntent) }
            }
        }
    }

    suspend fun signOutAndUnlink(): Result<Unit> {
        debounceSyncJob?.cancel()
        stopForegroundSync()
        identityProvider.signOut()
        driveAuthProvider.clearAccessToken()
        keyStore.clear()
        prefs.clearAll()
        deviceIdentity.deviceIndex = 0
        updatePeriodicSyncSchedule()
        _state.update {
            buildInitialState().copy(
                currentIdentity = null,
                storeMeta = null,
                devices = emptyList(),
                pendingJoinRequests = emptyList(),
                isCurrentDeviceRegistered = false,
                currentDeviceRole = null,
                infoMessageAr = "تم تسجيل الخروج وفصل الجهاز عن مزامنة Google Drive."
            )
        }
        return Result.success(Unit)
    }

    // =========================================================================
    // Primary Setup & Secondary Join Approval Workflow
    // =========================================================================

    suspend fun createStoreAsPrimary(
        storeName: String,
        syncPassword: String,
        actor: UserEntity? = null
    ): Result<CloudStoreMeta> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val identity = identityProvider.currentIdentity
            ?: return Result.failure(IllegalStateException("NOT_SIGNED_IN"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))

        _state.update { it.copy(isSyncing = true, errorCode = null, errorMessageAr = null) }
        val res = engine.createStoreAsPrimary(
            accessToken = token,
            storeId = identity.uid,
            storeName = storeName,
            syncPassword = syncPassword,
            actor = actor,
            onProgress = { p -> _state.update { it.copy(syncProgress = p) } }
        )
        return if (res.isSuccess) {
            val meta = res.getOrThrow()
            prefs.linkedStoreId = identity.uid
            prefs.linkedAccountEmail = identity.email
            prefs.deviceRole = CloudDeviceRole.PRIMARY.name
            prefs.isDeviceDisabled = false
            prefs.autoSyncEnabled = true
            prefs.lastSyncTimestampMillis = clock()
            prefs.lastSyncStatus = "تم الربط والرفع الأولي بنجاح"
            deviceIdentity.deviceIndex = 0
            updatePeriodicSyncSchedule()
            _state.update {
                it.copy(
                    storeMeta = meta,
                    devices = meta.approvedDevices,
                    currentDeviceRole = CloudDeviceRole.PRIMARY,
                    currentDeviceIndex = 0,
                    isCurrentDeviceRegistered = true,
                    isPendingApproval = false,
                    isDeviceDisabled = false,
                    autoSyncEnabled = true,
                    isSyncing = false,
                    syncProgress = null,
                    lastSyncTimestampMillis = prefs.lastSyncTimestampMillis,
                    lastSyncLabelAr = formatSyncTimeLabel(prefs.lastSyncTimestampMillis, prefs.lastSyncStatus),
                    infoMessageAr = "تم تفعيل المزامنة السحابية المشفّرة على Google Drive بنجاح."
                )
            }
            refreshLocalSyncStats()
            Result.success(meta)
        } else {
            recordFailure(res.exceptionOrNull())
            Result.failure(res.exceptionOrNull() ?: IllegalStateException("UNKNOWN"))
        }
    }

    suspend fun requestJoinAsSecondary(syncPassword: String): Result<CloudStoreMeta> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val identity = identityProvider.currentIdentity
            ?: return Result.failure(IllegalStateException("NOT_SIGNED_IN"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))

        _state.update { it.copy(isLoading = true, errorCode = null, errorMessageAr = null) }
        val res = engine.requestJoinAsSecondary(token, syncPassword)
        return if (res.isSuccess) {
            val meta = res.getOrThrow()
            val alreadyApproved = meta.isDeviceApprovedAndActive(deviceIdentity.deviceId)
            prefs.linkedStoreId = identity.uid
            prefs.linkedAccountEmail = identity.email
            prefs.deviceRole = CloudDeviceRole.SECONDARY.name
            _state.update {
                it.copy(
                    storeMeta = meta,
                    devices = meta.approvedDevices,
                    currentDeviceRole = CloudDeviceRole.SECONDARY,
                    isPendingApproval = !alreadyApproved,
                    isLoading = false,
                    infoMessageAr = if (alreadyApproved) {
                        "الجهاز معتمد بالفعل — يمكنك استكمال سحب بيانات المتجر."
                    } else {
                        "تم إرسال طلب الانضمام بنجاح. افتح شاشة المزامنة على الجهاز الأساسي ووافق على الطلب."
                    }
                )
            }
            if (alreadyApproved) {
                completeSecondaryJoinIfApproved()
            }
            Result.success(meta)
        } else {
            recordFailure(res.exceptionOrNull())
            Result.failure(res.exceptionOrNull() ?: IllegalStateException("UNKNOWN"))
        }
    }

    suspend fun completeSecondaryJoinIfApproved(): Result<SyncCycleReport> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))

        _state.update {
            it.copy(
                isSyncing = true,
                isJoiningStore = true,
                lastJoinFailed = false,
                syncProgress = SyncProgress(phaseLabelAr = "جاري تحميل بيانات المتجر والمستخدمين...", completedSteps = 0, totalSteps = 4),
                errorCode = null,
                errorMessageAr = null
            )
        }
        val res = engine.completeJoinIfApproved(
            accessToken = token,
            onProgress = { p -> _state.update { it.copy(syncProgress = p) } }
        )
        return if (res.isSuccess) {
            val report = res.getOrThrow()
            val meta = report.storeMeta
            val myDev = meta?.findDevice(deviceIdentity.deviceId)
            val idx = myDev?.deviceIndex ?: deviceIdentity.deviceIndex
            deviceIdentity.deviceIndex = idx
            prefs.deviceRole = CloudDeviceRole.SECONDARY.name
            prefs.isDeviceDisabled = false
            prefs.autoSyncEnabled = true
            prefs.lastSyncTimestampMillis = clock()
            prefs.lastSyncStatus = "تم الانضمام وسحب البيانات بنجاح"
            updatePeriodicSyncSchedule()
            _state.update {
                it.copy(
                    storeMeta = meta,
                    devices = meta?.approvedDevices ?: emptyList(),
                    currentDeviceRole = CloudDeviceRole.SECONDARY,
                    currentDeviceIndex = idx,
                    isCurrentDeviceRegistered = true,
                    isPendingApproval = false,
                    isDeviceDisabled = false,
                    autoSyncEnabled = true,
                    isSyncing = false,
                    isJoiningStore = false,
                    lastJoinFailed = false,
                    syncProgress = null,
                    lastSyncTimestampMillis = prefs.lastSyncTimestampMillis,
                    lastSyncLabelAr = formatSyncTimeLabel(prefs.lastSyncTimestampMillis, prefs.lastSyncStatus),
                    infoMessageAr = "تم انضمام الجهاز الثانوي وسحب كافة بيانات المتجر ومستخدميه بنجاح."
                )
            }
            refreshLocalSyncStats()
            if (report.currentUserInvalidated) {
                onSessionResetAfterSync?.invoke("تمت مزامنة مستخدمي المتجر. سجّل الدخول بحسابك ورقمك السري.")
            }
            Result.success(report)
        } else {
            recordFailure(res.exceptionOrNull(), isJoinFailure = true)
            Result.failure(res.exceptionOrNull() ?: IllegalStateException("UNKNOWN"))
        }
    }

    suspend fun approveJoinRequest(request: JoinRequestEntry): Result<CloudStoreMeta> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        val res = engine.approveJoinRequest(token, request)
        return if (res.isSuccess) {
            val updated = res.getOrThrow()
            val remaining = engine.listPendingJoinRequests(token).getOrDefault(emptyList())
            _state.update {
                it.copy(
                    storeMeta = updated,
                    devices = updated.approvedDevices,
                    pendingJoinRequests = remaining,
                    infoMessageAr = "تمت الموافقة على انضمام الجهاز «${request.deviceName}»."
                )
            }
            Result.success(updated)
        } else {
            recordFailure(res.exceptionOrNull())
            Result.failure(res.exceptionOrNull() ?: IllegalStateException("UNKNOWN"))
        }
    }

    suspend fun rejectJoinRequest(deviceId: String): Result<Unit> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        val res = engine.rejectJoinRequest(token, deviceId)
        if (res.isSuccess) {
            val remaining = engine.listPendingJoinRequests(token).getOrDefault(emptyList())
            _state.update { it.copy(pendingJoinRequests = remaining, infoMessageAr = "تم رفض طلب الانضمام.") }
        } else {
            recordFailure(res.exceptionOrNull())
        }
        return res
    }

    suspend fun setDeviceActive(deviceId: String, active: Boolean): Result<CloudStoreMeta> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        val res = engine.setDeviceActive(token, deviceId, active)
        if (res.isSuccess) {
            val updated = res.getOrThrow()
            _state.update {
                it.copy(
                    storeMeta = updated,
                    devices = updated.approvedDevices,
                    infoMessageAr = if (active) "تم تفعيل الجهاز." else "تم تعطيل الجهاز وإيقاف مزامنته."
                )
            }
        } else {
            recordFailure(res.exceptionOrNull())
        }
        return res
    }

    suspend fun transferPrimaryRole(newPrimaryDeviceId: String): Result<CloudStoreMeta> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        val token = obtainAccessToken(allowInteractive = true)
            ?: return Result.failure(IllegalStateException("REAUTH_REQUIRED"))
        val res = engine.transferPrimaryRole(token, newPrimaryDeviceId)
        if (res.isSuccess) {
            val updated = res.getOrThrow()
            val myRole = updated.findDevice(deviceIdentity.deviceId)?.role ?: CloudDeviceRole.SECONDARY
            prefs.deviceRole = myRole.name
            _state.update {
                it.copy(
                    storeMeta = updated,
                    devices = updated.approvedDevices,
                    currentDeviceRole = myRole,
                    infoMessageAr = "تم نقل الدور الأساسي إلى «${updated.primaryDeviceName}»."
                )
            }
        } else {
            recordFailure(res.exceptionOrNull())
        }
        return res
    }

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
                    infoMessageAr = "تم تغيير كلمة مرور المزامنة وإعادة تشفير اللقطة (الإصدار ${updated.keyVersion}). سيُطلب من الأجهزة الأخرى إدخال الكلمة الجديدة."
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
    // Sync Execution, Consistency Check, Conflicts & Scheduling
    // =========================================================================

    suspend fun syncNow(manual: Boolean = true, allowInteractiveAuth: Boolean = manual): Result<SyncCycleReport> {
        val engine = syncEngine ?: return Result.failure(IllegalStateException("SYNC_ENGINE_NOT_READY"))
        if (!isAppLockSatisfied()) {
            val err = IllegalStateException("APP_LOCK_REQUIRED")
            recordFailure(err)
            return Result.failure(err)
        }
        if (prefs.requiresExplicitSyncConfirmation) {
            val err = IllegalStateException("SYNC_CONFIRMATION_REQUIRED")
            recordFailure(err)
            return Result.failure(err)
        }
        if (!manual && prefs.wifiOnlySync && !isWifiCurrentlyConnected()) {
            return Result.success(SyncCycleReport())
        }

        val token = obtainAccessToken(allowInteractive = allowInteractiveAuth)
        if (token == null) {
            if (!allowInteractiveAuth) {
                notifyGoogleReauthRequired()
            }
            val err = IllegalStateException("REAUTH_REQUIRED")
            recordFailure(err)
            return Result.failure(err)
        }

        _state.update { it.copy(isSyncing = true, errorCode = null, errorMessageAr = null) }
        val res = engine.syncNow(
            accessToken = token,
            onProgress = { p -> _state.update { it.copy(syncProgress = p) } }
        )
        return if (res.isSuccess) {
            val report = res.getOrThrow()
            val now = clock()
            val meta = report.storeMeta
            val myRole = meta?.findDevice(deviceIdentity.deviceId)?.role ?: _state.value.currentDeviceRole
            if (myRole != null) prefs.deviceRole = myRole.name
            prefs.lastSyncTimestampMillis = now
            prefs.lastSyncStatus = "مزامنة ناجحة (رفع ${report.pushedRecords} / سحب ${report.pulledRecords})"
            prefs.lastErrorCode = null
            prefs.lastErrorArabic = null
            prefs.lastClockSkewWarning = report.clockSkewWarningAr

            val pendingRequests = if (myRole == CloudDeviceRole.PRIMARY) {
                engine.listPendingJoinRequests(token).getOrDefault(emptyList())
            } else emptyList()

            _state.update {
                it.copy(
                    storeMeta = meta ?: it.storeMeta,
                    devices = meta?.approvedDevices ?: it.devices,
                    pendingJoinRequests = pendingRequests,
                    currentDeviceRole = myRole,
                    currentDeviceIndex = deviceIdentity.deviceIndex,
                    isSyncing = false,
                    syncProgress = null,
                    needsSyncPasswordRotation = false,
                    lastSyncTimestampMillis = now,
                    lastSyncLabelAr = formatSyncTimeLabel(now, prefs.lastSyncStatus),
                    clockSkewWarningAr = report.clockSkewWarningAr,
                    infoMessageAr = if (manual) {
                        "اكتملت المزامنة: تم رفع ${report.pushedRecords} وسحب ${report.pulledRecords} سجل."
                    } else it.infoMessageAr
                )
            }
            refreshLocalSyncStats()
            Result.success(report)
        } else {
            val err = res.exceptionOrNull()
            val msg = err?.message.orEmpty().uppercase()
            if (msg.contains("DEVICE_DISABLED")) {
                prefs.isDeviceDisabled = true
                prefs.autoSyncEnabled = false
                updatePeriodicSyncSchedule()
                _state.update { it.copy(isDeviceDisabled = true, autoSyncEnabled = false) }
            } else if (msg.contains("SYNC_KEY_ROTATED")) {
                _state.update { it.copy(needsSyncPasswordRotation = true) }
            } else if (msg.contains("401") || msg.contains("REAUTH")) {
                driveAuthProvider.clearAccessToken()
                if (!allowInteractiveAuth) notifyGoogleReauthRequired()
            }
            recordFailure(err)
            Result.failure(err ?: IllegalStateException("SYNC_FAILED"))
        }
    }

    /** توافق مع الاستدعاءات القائمة مثل CloudMasterSyncWorker و UI. */
    suspend fun syncMasterDataNow(manual: Boolean = true): Result<SyncCycleReport> =
        syncNow(manual = manual, allowInteractiveAuth = manual)

    suspend fun refreshCloudStatus(): Result<CloudStoreMeta?> {
        val engine = syncEngine ?: return Result.success(null)
        val token = obtainAccessToken(allowInteractive = false) ?: return Result.success(null)
        val metaRes = engine.fetchStoreMeta(token)
        if (metaRes.isSuccess) {
            val meta = metaRes.getOrNull()
            val myId = deviceIdentity.deviceId
            val myEntry = meta?.findDevice(myId)
            val isPrimary = meta?.primaryDeviceId == myId
            val pendingRequests = if (isPrimary) {
                engine.listPendingJoinRequests(token).getOrDefault(emptyList())
            } else emptyList()
            if (myEntry != null) {
                deviceIdentity.deviceIndex = myEntry.deviceIndex
                prefs.deviceRole = myEntry.role.name
                prefs.isDeviceDisabled = !myEntry.active
            }
            _state.update {
                it.copy(
                    isConfigured = identityProvider.isConfigured(),
                    currentIdentity = identityProvider.currentIdentity,
                    storeMeta = meta,
                    devices = meta?.approvedDevices ?: emptyList(),
                    pendingJoinRequests = pendingRequests,
                    currentDeviceIndex = deviceIdentity.deviceIndex,
                    currentDeviceRole = myEntry?.role ?: it.currentDeviceRole,
                    isCurrentDeviceRegistered = myEntry != null,
                    isPendingApproval = meta != null && myEntry == null && it.isPendingApproval,
                    isDeviceDisabled = myEntry != null && !myEntry.active,
                    needsSyncPasswordRotation = meta != null && keyStore.hasStoredKey() && keyStore.getKeyVersion() != meta.keyVersion
                )
            }
            refreshLocalSyncStats()
        }
        return metaRes
    }

    suspend fun refreshLocalSyncStats() {
        val engine = syncEngine ?: return
        val stats = engine.getTableStats()
        val pendingTotal = engine.countTotalPendingOutbox()
        val pendingRows = engine.db.syncDao().getPendingOutboxBatch(500)
            .groupBy { it.tableName }
            .mapValues { (_, list) -> list.map { it.entityId }.toSet() }
        val conflicts = engine.db.syncDao().getUnresolvedConflicts()
        _state.update {
            it.copy(
                tableStats = stats,
                pendingChangesCount = pendingTotal,
                pendingRowIdsByTable = pendingRows,
                unresolvedConflictsCount = conflicts.size
            )
        }
    }

    suspend fun resolveConflict(conflictId: String) {
        syncEngine?.db?.syncDao()?.resolveConflict(conflictId)
        refreshLocalSyncStats()
    }

    suspend fun runConsistencyCheck(): List<IntegrityDiscrepancy> {
        val engine = syncEngine ?: return emptyList()
        val list = engine.recomputer.verifyConsistency()
        _state.update { it.copy(consistencyDiscrepancies = list) }
        return list
    }

    suspend fun recomputeAllBalancesAndStock(): List<IntegrityDiscrepancy> {
        val engine = syncEngine ?: return emptyList()
        engine.recomputer.recomputeAll()
        val remaining = engine.recomputer.verifyConsistency()
        _state.update {
            it.copy(
                consistencyDiscrepancies = remaining,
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

    fun onLocalMasterTableChanged(scope: CoroutineScope) {
        // منع حلقة التغذية الراجعة أثناء تطبيق البيانات السحابية
        if (syncEngine?.isApplyingRemote == true) return
        if (!isCloudLinkActive() || !prefs.autoSyncEnabled || prefs.requiresExplicitSyncConfirmation) return

        debounceSyncJob?.cancel()
        debounceSyncJob = scope.launch(Dispatchers.IO) {
            delay(debounceDelayMs)
            if (syncEngine?.isApplyingRemote == true) return@launch
            syncNow(manual = false, allowInteractiveAuth = false)
        }
    }

    fun startForegroundSync(scope: CoroutineScope) {
        if (!isCloudLinkActive() || !prefs.autoSyncEnabled || prefs.requiresExplicitSyncConfirmation) return
        val now = clock()
        if (now - lastForegroundTriggerMs >= foregroundCooldownMs) {
            lastForegroundTriggerMs = now
            scope.launch(Dispatchers.IO) {
                syncNow(manual = false, allowInteractiveAuth = false)
            }
        }
        foregroundPollingJob?.cancel()
        foregroundPollingJob = scope.launch(Dispatchers.IO) {
            while (true) {
                delay(FOREGROUND_POLL_INTERVAL_MS)
                if (isCloudLinkActive() && prefs.autoSyncEnabled && !prefs.requiresExplicitSyncConfirmation) {
                    syncNow(manual = false, allowInteractiveAuth = false)
                }
            }
        }
    }

    fun stopForegroundSync() {
        foregroundPollingJob?.cancel()
        foregroundPollingJob = null
    }

    suspend fun touchDeviceLastSeenIfDue() {
        if (isCloudLinkActive() && prefs.autoSyncEnabled) {
            refreshCloudStatus()
        }
    }

    fun registerConnectivityCallback(scope: CoroutineScope) {
        if (networkCallback != null) return
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val wifi = isWifiCurrentlyConnected()
                    _state.update { it.copy(isOnline = true, isWifiConnected = wifi) }
                    if (isCloudLinkActive() && prefs.autoSyncEnabled && !prefs.requiresExplicitSyncConfirmation) {
                        scope.launch(Dispatchers.IO) {
                            syncNow(manual = false, allowInteractiveAuth = false)
                        }
                    }
                }

                override fun onLost(network: Network) {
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

    private suspend fun obtainAccessToken(allowInteractive: Boolean): String? {
        driveAuthProvider.getCachedAccessToken()?.let { return it }
        return when (val auth = driveAuthProvider.authorizeDriveAppData(allowInteractive)) {
            is DriveAuthResult.Authorized -> auth.accessToken
            is DriveAuthResult.NeedsUserResolution -> {
                _state.update {
                    it.copy(
                        needsDriveAuthorization = true,
                        pendingDriveAuthIntent = auth.pendingIntent,
                        infoMessageAr = auth.messageAr
                    )
                }
                null
            }
            is DriveAuthResult.ReauthRequired -> {
                _state.update { it.copy(needsDriveAuthorization = true) }
                null
            }
            is DriveAuthResult.Error -> null
        }
    }

    private fun notifyGoogleReauthRequired() {
        runCatching {
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    SYNC_NOTIFICATION_CHANNEL_ID,
                    "مزامنة متجري السحابية",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                nm.createNotificationChannel(ch)
            }
            val intent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                appContext,
                4011,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(appContext, SYNC_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("أعد ربط حساب جوجل")
                .setContentText("توقفت مزامنة متجري على Google Drive مؤقتاً. افتح إعدادات المزامنة لإعادة ربط حساب جوجل.")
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

    private fun recordFailure(err: Throwable?, isJoinFailure: Boolean = false) {
        val translated = translateAuthThrowable(err)
        prefs.lastErrorCode = translated.code
        prefs.lastErrorArabic = translated.messageAr
        _state.update {
            it.copy(
                isLoading = false,
                isSyncing = false,
                isJoiningStore = false,
                lastJoinFailed = isJoinFailure || it.lastJoinFailed,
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
        const val PRIMARY_ONLY_MESSAGE = "هذه العملية مسموحة من الجهاز الأساسي فقط."
        const val CANNOT_DISABLE_LOCK_WHILE_LINKED =
            "لا يمكن إيقاف حماية التطبيق (قفل المستخدمين) أثناء ارتباط المتجر بالمزامنة السحابية. افصل المزامنة أولاً."
        private const val SYNC_NOTIFICATION_CHANNEL_ID = "matgari_drive_sync_alerts"
        private const val SYNC_REAUTH_NOTIFICATION_ID = 4011
    }
}
