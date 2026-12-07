package com.example.cloud

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val currentDeviceId: String = "",
    val currentDeviceName: String = "",
    val currentDeviceRole: CloudDeviceRole? = null,
    val isCurrentDeviceRegistered: Boolean = false,
    val isDeviceDisabled: Boolean = false,
    val autoSyncEnabled: Boolean = false,
    val wifiOnlySync: Boolean = true,
    val experimentalConsentAccepted: Boolean = false,
    val pendingChangesCount: Int = 0,
    val lastSyncLabelAr: String = "لم تتم بعد",
    val lastSyncTimestampMillis: Long = 0L,
    val isLoading: Boolean = false,
    val isSyncing: Boolean = false,
    val syncProgress: SyncProgress? = null,
    val isOnline: Boolean = true,
    val isWifiConnected: Boolean = true,
    val clockSkewWarningAr: String? = null,
    val tableStats: List<SyncTableStats> = emptyList(),
    val pendingRowIdsByTable: Map<String, Set<String>> = emptyMap(),
    val hasPendingResumableJoin: Boolean = false,
    val lastBootstrapSummaryAr: String? = null,
    val requiresExplicitSyncConfirmation: Boolean = false,
    val requiresExplicitSyncReasonAr: String? = null,
    val errorCode: String? = null,
    val errorMessageAr: String? = null,
    val infoMessageAr: String? = null
) {
    /** هل يوجد مستخدم مسجّل الدخول حالياً */
    val isSignedIn: Boolean
        get() = currentIdentity != null

    /** هل الجهاز مرتبط حالياً بمتجر سحابي بشكل فعّال (غير معطّل) */
    val isLinkedActive: Boolean
        get() = storeMeta != null && isCurrentDeviceRegistered && !isDeviceDisabled

    /** هل هذا الجهاز ثانوي ومرتبط بشكل فعّال (تُطبّق عليه قيود الجهاز الثانوي) */
    val isSecondaryDevice: Boolean
        get() = isLinkedActive && currentDeviceRole == CloudDeviceRole.SECONDARY

    /** هل هذا الجهاز هو الأساسي الفعّال */
    val isPrimaryDevice: Boolean
        get() = isLinkedActive && currentDeviceRole == CloudDeviceRole.PRIMARY

    /** هل اكتمل الرفع الأولي لبيانات المتجر الأساسية على الجهاز الأساسي */
    val isBootstrapCompleted: Boolean
        get() = storeMeta?.bootstrapCompleted == true

    /** هل يمكن تنفيذ المزامنة التزايدية للبيانات الأساسية الآن */
    val canSyncMasterData: Boolean
        get() = isLinkedActive &&
            isBootstrapCompleted &&
            experimentalConsentAccepted &&
            !hasPendingResumableJoin &&
            !requiresExplicitSyncConfirmation
}

/**
 * منسّق حالة «الحساب والمزامنة» بنموذج:
 * «متجر واحد = حساب Google واحد» مع جهاز أساسي (PRIMARY) وأجهزة ثانوية (SECONDARY)،
 * ومع مزامنة البيانات الأساسية التجريبية (المرحلة ج: 9 جداول أساسية فقط بلا فواتير أو أرصدة أو مخزون).
 */
class CloudSyncManager(
    private val appContext: Context,
    var backend: CloudBackend,
    val deviceIdentity: DeviceIdentity,
    val prefs: CloudSyncPrefs,
    var clock: () -> Long = { System.currentTimeMillis() },
    var syncEngine: SyncEngine? = null,
    val logStore: SyncLogStore = SyncLogStore(appContext)
) {
    val identityProvider: CloudIdentityProvider
        get() = backend.identityProvider

    var onSessionResetAfterSync: (suspend (reasonAr: String) -> Unit)? = null
    var isAppLockEnabledProvider: (() -> Boolean)? = null

    private var debounceSyncJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val _state = MutableStateFlow(buildInitialState())
    val state: StateFlow<CloudSyncUiState> = _state.asStateFlow()

    private fun buildInitialState(): CloudSyncUiState {
        val configured = backend.isConfigured()
        val identity = if (configured) identityProvider.currentIdentity else null
        val savedRole = CloudDeviceRole.fromString(prefs.deviceRole)
        val hasSavedLink = !prefs.linkedStoreId.isNullOrBlank() && savedRole != null
        val lastTs = prefs.lastSyncTimestampMillis
        return CloudSyncUiState(
            isConfigured = configured,
            currentIdentity = identity,
            currentDeviceId = deviceIdentity.deviceId,
            currentDeviceName = deviceIdentity.deviceName,
            currentDeviceRole = savedRole,
            isCurrentDeviceRegistered = hasSavedLink,
            isDeviceDisabled = prefs.isDeviceDisabled,
            autoSyncEnabled = prefs.autoSyncEnabled,
            wifiOnlySync = prefs.wifiOnlySync,
            experimentalConsentAccepted = prefs.experimentalConsentAccepted,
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

    fun confirmSyncAfterRestoreOrWipe() {
        prefs.requiresExplicitSyncConfirmation = false
        prefs.requiresExplicitSyncReason = null
        _state.update {
            it.copy(
                requiresExplicitSyncConfirmation = false,
                requiresExplicitSyncReasonAr = null,
                errorCode = null,
                errorMessageAr = null,
                infoMessageAr = "تم تأكيد متابعة المزامنة. يمكنك الآن المزامنة يدوياً أو تفعيل المزامنة التلقائية."
            )
        }
        updatePeriodicSyncSchedule()
        logStore.append("all", "sync_confirmed", "أكّد المستخدم متابعة المزامنة بعد الاستعادة أو المسح")
    }

    fun isCloudLinkActive(): Boolean {
        val s = _state.value
        if (s.isLinkedActive) return true
        return !prefs.linkedStoreId.isNullOrBlank() && !prefs.isDeviceDisabled
    }

    fun isSecondaryDeviceRestricted(): Boolean {
        val s = _state.value
        if (s.isSecondaryDevice) return true
        return !prefs.linkedStoreId.isNullOrBlank() &&
            !prefs.isDeviceDisabled &&
            CloudDeviceRole.fromString(prefs.deviceRole) == CloudDeviceRole.SECONDARY
    }

    private fun recordError(throwable: Throwable?): CloudAuthErrorTranslation {
        val translated = translateAuthThrowable(throwable)
        prefs.lastErrorCode = translated.code
        prefs.lastErrorArabic = translated.messageAr
        _state.update {
            it.copy(
                isLoading = false,
                isSyncing = false,
                syncProgress = null,
                errorCode = translated.code,
                errorMessageAr = translated.messageAr,
                infoMessageAr = null
            )
        }
        return translated
    }

    private fun clearBannerMessages() {
        _state.update { it.copy(errorMessageAr = null, infoMessageAr = null) }
    }

    fun setExperimentalConsentAccepted(accepted: Boolean) {
        prefs.experimentalConsentAccepted = accepted
        _state.update { it.copy(experimentalConsentAccepted = accepted) }
        updatePeriodicSyncSchedule()
    }

    fun setAutoSyncEnabled(enabled: Boolean) {
        prefs.autoSyncEnabled = enabled
        _state.update { it.copy(autoSyncEnabled = enabled) }
        updatePeriodicSyncSchedule()
    }

    fun setWifiOnlySync(enabled: Boolean) {
        prefs.wifiOnlySync = enabled
        _state.update { it.copy(wifiOnlySync = enabled) }
        updatePeriodicSyncSchedule()
    }

    private fun updatePeriodicSyncSchedule() {
        val shouldSchedule = prefs.autoSyncEnabled &&
            prefs.experimentalConsentAccepted &&
            !prefs.requiresExplicitSyncConfirmation &&
            isAppLockSatisfied() &&
            isCloudLinkActive()
        CloudMasterSyncWorker.scheduleOrCancel(
            context = appContext,
            enabled = shouldSchedule,
            wifiOnly = prefs.wifiOnlySync
        )
    }

    fun checkConnectivitySnapshot(): Pair<Boolean, Boolean> {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true to true
            val network = cm.activeNetwork ?: return false to false
            val caps = cm.getNetworkCapabilities(network) ?: return false to false
            val online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            online to wifi
        } catch (_: Throwable) {
            true to true
        }
    }

    fun isNetworkEligibleForAutoSync(): Boolean {
        val (online, wifi) = checkConnectivitySnapshot()
        _state.update { it.copy(isOnline = online, isWifiConnected = wifi) }
        if (!online) return false
        if (prefs.wifiOnlySync && !wifi) return false
        return true
    }

    suspend fun refreshLocalSyncStats() {
        val (online, wifi) = checkConnectivitySnapshot()
        val engine = syncEngine
        if (engine == null) {
            _state.update { it.copy(isOnline = online, isWifiConnected = wifi) }
            return
        }
        val isPrimary = _state.value.isPrimaryDevice ||
            CloudDeviceRole.fromString(prefs.deviceRole) == CloudDeviceRole.PRIMARY
        val stats = runCatching { engine.getTableStats(isPrimary) }.getOrDefault(emptyList())
        val pendingTotal = stats.sumOf { it.pendingUploadCount }
        val pendingIds = if (isCloudLinkActive()) {
            runCatching { engine.getPendingRowIdsByTable(BADGE_TABLES, isPrimary) }
                .getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
        val resumableJoin = runCatching { engine.hasPendingResumableJoin() }.getOrDefault(false)
        _state.update {
            it.copy(
                isOnline = online,
                isWifiConnected = wifi,
                tableStats = stats,
                pendingChangesCount = pendingTotal,
                pendingRowIdsByTable = pendingIds,
                hasPendingResumableJoin = resumableJoin
            )
        }
    }

    suspend fun refresh() {
        val configured = backend.isConfigured()
        if (!configured) {
            _state.value = CloudSyncUiState(
                isConfigured = false,
                currentIdentity = null,
                currentDeviceId = deviceIdentity.deviceId,
                currentDeviceName = deviceIdentity.deviceName,
                autoSyncEnabled = prefs.autoSyncEnabled,
                wifiOnlySync = prefs.wifiOnlySync,
                experimentalConsentAccepted = prefs.experimentalConsentAccepted,
                lastSyncLabelAr = prefs.lastSyncStatus ?: "لم تتم بعد",
                errorCode = prefs.lastErrorCode,
                errorMessageAr = null
            )
            return
        }

        val identity = identityProvider.currentIdentity
        if (identity == null) {
            _state.update {
                it.copy(
                    isConfigured = true,
                    currentIdentity = null,
                    storeMeta = null,
                    devices = emptyList(),
                    currentDeviceRole = null,
                    isCurrentDeviceRegistered = false,
                    isDeviceDisabled = false,
                    isLoading = false
                )
            }
            return
        }

        prefs.signedInUid = identity.uid
        prefs.signedInEmail = identity.email
        _state.update { it.copy(isConfigured = true, currentIdentity = identity, isLoading = true) }

        val metaRes = backend.getStoreMeta(identity.uid)
        if (metaRes.isFailure) {
            recordError(metaRes.exceptionOrNull())
            return
        }

        val meta = metaRes.getOrNull()
        if (meta == null) {
            clearLinkedStorePrefsOnly()
            _state.update {
                it.copy(
                    isConfigured = true,
                    currentIdentity = identity,
                    storeMeta = null,
                    devices = emptyList(),
                    currentDeviceRole = null,
                    isCurrentDeviceRegistered = false,
                    isDeviceDisabled = false,
                    isLoading = false
                )
            }
            return
        }

        loadStoreDevices(identity, meta)
    }

    private suspend fun loadStoreDevices(identity: CloudIdentity, meta: CloudStoreMeta) {
        val devicesRes = backend.listDevices(meta.storeId)
        if (devicesRes.isFailure) {
            recordError(devicesRes.exceptionOrNull())
            return
        }
        val devices = devicesRes.getOrNull().orEmpty()
        val myDeviceId = deviceIdentity.deviceId
        val myDevice = devices.find { it.deviceId == myDeviceId }

        if (myDevice != null && !myDevice.active) {
            handleDeviceDisabled(meta)
            _state.update {
                it.copy(
                    isConfigured = true,
                    currentIdentity = identity,
                    storeMeta = meta,
                    devices = devices,
                    currentDeviceId = myDeviceId,
                    currentDeviceName = deviceIdentity.deviceName,
                    currentDeviceRole = myDevice.role,
                    isCurrentDeviceRegistered = true,
                    isDeviceDisabled = true,
                    isLoading = false
                )
            }
            return
        }

        if (myDevice != null) {
            val effectiveRole = if (meta.primaryDeviceId == myDeviceId) {
                CloudDeviceRole.PRIMARY
            } else {
                myDevice.role
            }
            prefs.linkedStoreId = meta.storeId
            prefs.linkedStoreName = meta.name
            prefs.deviceRole = effectiveRole.name
            prefs.isDeviceDisabled = false
            _state.update {
                it.copy(
                    isConfigured = true,
                    currentIdentity = identity,
                    storeMeta = meta,
                    devices = devices,
                    currentDeviceId = myDeviceId,
                    currentDeviceName = deviceIdentity.deviceName,
                    currentDeviceRole = effectiveRole,
                    isCurrentDeviceRegistered = true,
                    isDeviceDisabled = false,
                    isLoading = false
                )
            }
        } else {
            clearLinkedStorePrefsOnly()
            _state.update {
                it.copy(
                    isConfigured = true,
                    currentIdentity = identity,
                    storeMeta = meta,
                    devices = devices,
                    currentDeviceId = myDeviceId,
                    currentDeviceName = deviceIdentity.deviceName,
                    currentDeviceRole = null,
                    isCurrentDeviceRegistered = false,
                    isDeviceDisabled = false,
                    isLoading = false
                )
            }
        }
        refreshLocalSyncStats()
        updatePeriodicSyncSchedule()
    }

    private fun clearLinkedStorePrefsOnly() {
        prefs.linkedStoreId = null
        prefs.linkedStoreName = null
        prefs.deviceRole = null
        prefs.isDeviceDisabled = false
    }

    private fun handleDeviceDisabled(meta: CloudStoreMeta?) {
        prefs.isDeviceDisabled = true
        prefs.linkedStoreId = null
        prefs.deviceRole = null
        val translated = translateAuthError("DEVICE_DISABLED")
        prefs.lastErrorCode = translated.code
        prefs.lastErrorArabic = translated.messageAr
        _state.update {
            it.copy(
                storeMeta = meta ?: it.storeMeta,
                isDeviceDisabled = true,
                isLoading = false,
                errorCode = translated.code,
                errorMessageAr = translated.messageAr
            )
        }
    }

    suspend fun signIn(activityContext: Context): Result<CloudIdentity> {
        clearBannerMessages()
        _state.update { it.copy(isLoading = true) }
        val res = identityProvider.signIn(activityContext)
        if (res.isFailure) {
            recordError(res.exceptionOrNull())
            return res
        }
        val identity = res.getOrThrow()
        prefs.signedInUid = identity.uid
        prefs.signedInEmail = identity.email
        prefs.lastErrorCode = null
        prefs.lastErrorArabic = null
        refresh()
        return res
    }

    suspend fun signOut(): Result<Unit> {
        clearBannerMessages()
        _state.update { it.copy(isLoading = true) }
        val res = identityProvider.signOut()
        stopForegroundSync()
        clearLinkedStorePrefsOnly()
        prefs.signedInUid = null
        prefs.signedInEmail = null
        prefs.lastSeenUpdatedAt = 0L
        updatePeriodicSyncSchedule()
        _state.update {
            it.copy(
                currentIdentity = null,
                storeMeta = null,
                devices = emptyList(),
                currentDeviceRole = null,
                isCurrentDeviceRegistered = false,
                isDeviceDisabled = false,
                pendingRowIdsByTable = emptyMap(),
                isLoading = false,
                infoMessageAr = "تم تسجيل الخروج من حساب Google دون المساس ببيانات المتجر المحلية."
            )
        }
        return res
    }

    suspend fun createStoreAsPrimary(storeName: String): Result<CloudStoreMeta> {
        clearBannerMessages()
        val identity = identityProvider.currentIdentity
            ?: return Result.failure(IllegalStateException("يجب تسجيل الدخول أولاً"))
        _state.update { it.copy(isLoading = true) }
        val res = backend.createStoreAsPrimary(
            storeName = storeName,
            deviceId = deviceIdentity.deviceId,
            deviceName = deviceIdentity.deviceName,
            appVersion = deviceIdentity.appVersion
        )
        if (res.isFailure) {
            recordError(res.exceptionOrNull())
            return res
        }
        val meta = res.getOrThrow()
        prefs.lastSeenUpdatedAt = clock()
        loadStoreDevices(identity, meta)
        _state.update {
            it.copy(
                infoMessageAr = "تم إنشاء المتجر السحابي «${meta.name}» وتسجيل هذا الجهاز كجهاز أساسي."
            )
        }
        return res
    }

    suspend fun joinStoreAsSecondary(): Result<CloudDevice> {
        clearBannerMessages()
        val identity = identityProvider.currentIdentity
            ?: return Result.failure(IllegalStateException("يجب تسجيل الدخول أولاً"))
        val meta = _state.value.storeMeta ?: backend.getStoreMeta(identity.uid).getOrNull()
            ?: return Result.failure(IllegalStateException("لا يوجد متجر سحابي مرتبط بهذا الحساب"))

        _state.update { it.copy(isLoading = true) }
        val res = backend.joinStoreAsSecondary(
            storeId = meta.storeId,
            deviceId = deviceIdentity.deviceId,
            deviceName = deviceIdentity.deviceName,
            appVersion = deviceIdentity.appVersion
        )
        if (res.isFailure) {
            val err = res.exceptionOrNull()
            if (err?.message?.contains("DEVICE_DISABLED", ignoreCase = true) == true) {
                handleDeviceDisabled(meta)
            } else {
                recordError(err)
            }
            return res
        }
        prefs.lastSeenUpdatedAt = clock()
        loadStoreDevices(identity, meta)
        _state.update {
            it.copy(
                infoMessageAr = "تم تسجيل هذا الجهاز كجهاز ثانوي."
            )
        }
        return res
    }

    suspend fun setDeviceActive(deviceId: String, active: Boolean): Result<Unit> {
        clearBannerMessages()
        val s = _state.value
        val storeId = s.storeMeta?.storeId
            ?: return Result.failure(IllegalStateException("لا يوجد متجر مرتبط"))
        if (!s.isPrimaryDevice) {
            val err = IllegalStateException(PRIMARY_ONLY_MESSAGE)
            recordError(err)
            return Result.failure(err)
        }
        if (!active && deviceId == deviceIdentity.deviceId) {
            val err = IllegalStateException("لا يمكن تعطيل الجهاز الأساسي الحالي. انقل الدور الأساسي أولاً.")
            recordError(err)
            return Result.failure(err)
        }
        _state.update { it.copy(isLoading = true) }
        val res = backend.setDeviceActive(storeId, deviceId, active)
        if (res.isFailure) {
            recordError(res.exceptionOrNull())
            return res
        }
        refresh()
        _state.update {
            it.copy(
                infoMessageAr = if (active) "تم إعادة تفعيل الجهاز بنجاح." else "تم تعطيل الجهاز وإيقاف ربطه بالمتجر."
            )
        }
        return res
    }

    suspend fun transferPrimaryRoleTo(targetDevice: CloudDevice): Result<CloudStoreMeta> {
        clearBannerMessages()
        val s = _state.value
        val storeId = s.storeMeta?.storeId
            ?: return Result.failure(IllegalStateException("لا يوجد متجر مرتبط"))
        if (!s.isPrimaryDevice) {
            val err = IllegalStateException(PRIMARY_ONLY_MESSAGE)
            recordError(err)
            return Result.failure(err)
        }
        if (!targetDevice.active) {
            val err = IllegalStateException("لا يمكن نقل الدور إلى جهاز معطّل.")
            recordError(err)
            return Result.failure(err)
        }
        _state.update { it.copy(isLoading = true) }
        val res = backend.transferPrimaryRole(
            storeId = storeId,
            newPrimaryDeviceId = targetDevice.deviceId,
            newPrimaryDeviceName = targetDevice.name
        )
        if (res.isFailure) {
            recordError(res.exceptionOrNull())
            return res
        }
        refresh()
        _state.update {
            it.copy(
                infoMessageAr = "تم نقل دور الجهاز الأساسي إلى «${targetDevice.name}»، وأصبح هذا الجهاز ثانوياً."
            )
        }
        return res
    }

    suspend fun emergencyPromoteSelfToPrimary(): Result<CloudStoreMeta> {
        clearBannerMessages()
        val s = _state.value
        val storeId = s.storeMeta?.storeId
            ?: return Result.failure(IllegalStateException("لا يوجد متجر مرتبط"))
        if (!s.isSecondaryDevice) {
            val err = IllegalStateException("هذا الإجراء مخصص للجهاز الثانوي النشط فقط.")
            recordError(err)
            return Result.failure(err)
        }
        _state.update { it.copy(isLoading = true) }
        val res = backend.transferPrimaryRole(
            storeId = storeId,
            newPrimaryDeviceId = deviceIdentity.deviceId,
            newPrimaryDeviceName = deviceIdentity.deviceName
        )
        if (res.isFailure) {
            recordError(res.exceptionOrNull())
            return res
        }
        refresh()
        _state.update {
            it.copy(
                infoMessageAr = "تم تعيين هذا الجهاز كأساسي بنجاح، وتم تحويل الجهاز الأساسي السابق إلى ثانوي."
            )
        }
        return res
    }

    suspend fun touchDeviceLastSeenIfDue(): Boolean {
        if (!backend.isConfigured()) return false
        if (!identityProvider.isSignedIn) return false
        val storeId = prefs.linkedStoreId ?: return false
        if (prefs.isDeviceDisabled) return false

        val now = clock()
        val lastUpdated = prefs.lastSeenUpdatedAt
        if (lastUpdated > 0L && (now - lastUpdated) < ONE_DAY_MS) {
            return false
        }

        val res = backend.updateDeviceLastSeen(
            storeId = storeId,
            deviceId = deviceIdentity.deviceId,
            nowMillis = now
        )
        return if (res.isSuccess) {
            prefs.lastSeenUpdatedAt = now
            true
        } else {
            val err = res.exceptionOrNull()
            if (err?.message?.contains("DEVICE_DISABLED", ignoreCase = true) == true) {
                handleDeviceDisabled(_state.value.storeMeta)
            }
            false
        }
    }

    suspend fun bootstrapPrimaryStore(): Result<BootstrapResult> {
        clearBannerMessages()
        val s = _state.value
        val storeId = s.storeMeta?.storeId
            ?: return Result.failure(IllegalStateException("لا يوجد متجر مرتبط"))
        if (!s.isPrimaryDevice) {
            val err = IllegalStateException(PRIMARY_ONLY_MESSAGE)
            recordError(err)
            return Result.failure(err)
        }
        if (!isAppLockSatisfied()) {
            val err = IllegalStateException("APP_LOCK_REQUIRED")
            recordError(err)
            return Result.failure(err)
        }
        if (!prefs.experimentalConsentAccepted) {
            val err = IllegalStateException(EXPERIMENTAL_CONSENT_REQUIRED_AR)
            recordError(err)
            return Result.failure(err)
        }
        val engine = syncEngine
            ?: return Result.failure(IllegalStateException("محرك المزامنة غير مهيّأ"))

        _state.update { it.copy(isSyncing = true, syncProgress = null) }
        val res = engine.bootstrapPrimaryStore(storeId) { progress ->
            _state.update { it.copy(syncProgress = progress) }
        }
        if (res.isFailure) {
            recordError(res.exceptionOrNull())
            return res
        }

        val outcome = res.getOrThrow()
        val now = clock()
        prefs.lastSyncTimestampMillis = now
        prefs.lastSyncStatus = formatSyncTimeLabel(now, null)
        val summaryLines = SyncTableRegistry.TABLES.joinToString(" • ") { spec ->
            "${spec.labelAr}: ${outcome.perTableCounts[spec.tableName] ?: 0}"
        }
        val summaryMsg = "اكتمل الرفع الأولي بنجاح (${outcome.totalUploaded} سجل).\n$summaryLines"
        _state.update {
            it.copy(
                storeMeta = it.storeMeta?.copy(bootstrapCompleted = true),
                isSyncing = false,
                syncProgress = null,
                lastSyncTimestampMillis = now,
                lastSyncLabelAr = formatSyncTimeLabel(now, null),
                lastBootstrapSummaryAr = summaryMsg,
                infoMessageAr = summaryMsg
            )
        }
        (appContext as? com.example.MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
        refreshLocalSyncStats()
        updatePeriodicSyncSchedule()
        return res
    }

    suspend fun joinStoreAsSecondaryWithMasterSync(): Result<SecondaryJoinResult> {
        clearBannerMessages()
        val identity = identityProvider.currentIdentity
            ?: return Result.failure(IllegalStateException("يجب تسجيل الدخول أولاً"))
        val meta = backend.getStoreMeta(identity.uid).getOrNull() ?: _state.value.storeMeta
            ?: return Result.failure(IllegalStateException("لا يوجد متجر سحابي مرتبط بهذا الحساب"))

        if (!meta.bootstrapCompleted) {
            val err = IllegalStateException(PRIMARY_BOOTSTRAP_REQUIRED_AR)
            recordError(err)
            return Result.failure(err)
        }
        if (!isAppLockSatisfied()) {
            val err = IllegalStateException("APP_LOCK_REQUIRED")
            recordError(err)
            return Result.failure(err)
        }
        if (!prefs.experimentalConsentAccepted) {
            val err = IllegalStateException(EXPERIMENTAL_CONSENT_REQUIRED_AR)
            recordError(err)
            return Result.failure(err)
        }
        val engine = syncEngine
            ?: return Result.failure(IllegalStateException("محرك المزامنة غير مهيّأ"))

        _state.update { it.copy(isLoading = true, isSyncing = true, syncProgress = null) }

        val joinDevRes = backend.joinStoreAsSecondary(
            storeId = meta.storeId,
            deviceId = deviceIdentity.deviceId,
            deviceName = deviceIdentity.deviceName,
            appVersion = deviceIdentity.appVersion
        )
        if (joinDevRes.isFailure) {
            val err = joinDevRes.exceptionOrNull()
            if (err?.message?.contains("DEVICE_DISABLED", ignoreCase = true) == true) {
                handleDeviceDisabled(meta)
            } else {
                recordError(err)
            }
            return Result.failure(err ?: IllegalStateException("فشل الانضمام للمتجر"))
        }

        prefs.lastSeenUpdatedAt = clock()
        loadStoreDevices(identity, meta)

        val pullRes = engine.joinSecondaryAndPullAll(
            storeId = meta.storeId,
            appContext = appContext,
            onProgress = { progress ->
                _state.update { it.copy(isSyncing = true, syncProgress = progress) }
            },
            onJoinCompletedResetAuth = {
                onSessionResetAfterSync?.invoke(SECONDARY_JOIN_RELOGIN_MESSAGE)
            }
        )
        if (pullRes.isFailure) {
            recordError(pullRes.exceptionOrNull())
            refreshLocalSyncStats()
            return pullRes
        }

        val outcome = pullRes.getOrThrow()
        val now = clock()
        prefs.lastSyncTimestampMillis = now
        prefs.lastSyncStatus = formatSyncTimeLabel(now, null)
        _state.update {
            it.copy(
                isLoading = false,
                isSyncing = false,
                syncProgress = null,
                lastSyncTimestampMillis = now,
                lastSyncLabelAr = formatSyncTimeLabel(now, null),
                hasPendingResumableJoin = false,
                infoMessageAr = "$SECONDARY_JOIN_RELOGIN_MESSAGE\n$ZERO_STOCK_BALANCE_NOTICE_AR (تم تنزيل ${outcome.totalPulled} سجل)"
            )
        }
        (appContext as? com.example.MatgariApp)?.ensureCloudMasterSyncHooksRegistered()
        refreshLocalSyncStats()
        updatePeriodicSyncSchedule()
        return pullRes
    }

    suspend fun syncMasterDataNow(manual: Boolean = true): Result<SyncRunResult> {
        if (manual) clearBannerMessages()
        val engine = syncEngine
            ?: return Result.failure(IllegalStateException("محرك المزامنة غير مهيّأ"))

        if (!isAppLockSatisfied()) {
            val err = IllegalStateException("APP_LOCK_REQUIRED")
            if (manual) recordError(err)
            return Result.failure(err)
        }

        if (engine.isPausedForRestore()) {
            val err = IllegalStateException("SYNC_PAUSED_FOR_RESTORE")
            if (manual) recordError(err)
            return Result.failure(err)
        }

        if (prefs.requiresExplicitSyncConfirmation) {
            val err = IllegalStateException("SYNC_CONFIRMATION_REQUIRED")
            if (manual) recordError(err)
            return Result.failure(err)
        }

        if (!prefs.experimentalConsentAccepted) {
            val err = IllegalStateException(EXPERIMENTAL_CONSENT_REQUIRED_AR)
            if (manual) recordError(err)
            return Result.failure(err)
        }

        val storeId = _state.value.storeMeta?.storeId ?: prefs.linkedStoreId
            ?: return Result.failure(IllegalStateException("لا يوجد متجر مرتبط"))

        if (!isCloudLinkActive()) {
            return Result.failure(IllegalStateException("DEVICE_DISABLED"))
        }

        if (!manual && !isNetworkEligibleForAutoSync()) {
            return Result.failure(IllegalStateException("NETWORK_NOT_ELIGIBLE"))
        }

        val isPrimary = _state.value.isPrimaryDevice ||
            CloudDeviceRole.fromString(prefs.deviceRole) == CloudDeviceRole.PRIMARY

        _state.update { it.copy(isSyncing = true, syncProgress = null) }
        val res = engine.syncOnce(
            storeId = storeId,
            isPrimary = isPrimary,
            manual = manual,
            onProgress = { progress ->
                _state.update { it.copy(syncProgress = progress) }
            }
        )
        if (res.isFailure) {
            val err = res.exceptionOrNull()
            if (manual || err?.message != "SYNC_BACKOFF_ACTIVE") {
                recordError(err)
            } else {
                _state.update { it.copy(isSyncing = false, syncProgress = null) }
            }
            refreshLocalSyncStats()
            return res
        }

        val outcome = res.getOrThrow()
        val now = clock()
        prefs.lastSyncTimestampMillis = now
        prefs.lastSyncStatus = formatSyncTimeLabel(now, null)
        prefs.lastClockSkewWarning = outcome.clockSkewWarningAr
        prefs.lastErrorCode = null
        prefs.lastErrorArabic = null

        _state.update {
            it.copy(
                isSyncing = false,
                syncProgress = null,
                lastSyncTimestampMillis = now,
                lastSyncLabelAr = formatSyncTimeLabel(now, null),
                clockSkewWarningAr = outcome.clockSkewWarningAr,
                errorCode = null,
                errorMessageAr = null,
                infoMessageAr = if (manual) {
                    "اكتملت المزامنة بنجاح (رفع ${outcome.pushedCount}، سحب ${outcome.pulledCount}، حذف ${outcome.deletedCount})."
                } else it.infoMessageAr
            )
        }
        refreshLocalSyncStats()
        return res
    }

    fun onLocalMasterTableChanged(scope: CoroutineScope) {
        if (!isCloudLinkActive()) return
        if (syncEngine?.isPausedForRestore() == true) return
        scope.launch(Dispatchers.IO) {
            refreshLocalSyncStats()
        }
        if (!prefs.autoSyncEnabled || !prefs.experimentalConsentAccepted) return
        if (prefs.requiresExplicitSyncConfirmation || !isAppLockSatisfied()) return
        if (_state.value.hasPendingResumableJoin) return
        debounceSyncJob?.cancel()
        debounceSyncJob = scope.launch(Dispatchers.IO) {
            delay(AUTO_SYNC_DEBOUNCE_MS)
            if (prefs.autoSyncEnabled &&
                prefs.experimentalConsentAccepted &&
                !prefs.requiresExplicitSyncConfirmation &&
                isAppLockSatisfied() &&
                isCloudLinkActive() &&
                isNetworkEligibleForAutoSync()
            ) {
                syncMasterDataNow(manual = false)
            }
        }
    }

    fun startForegroundSync(scope: CoroutineScope) {
        val engine = syncEngine ?: return
        val storeId = _state.value.storeMeta?.storeId ?: prefs.linkedStoreId ?: return
        if (!isCloudLinkActive() || !prefs.experimentalConsentAccepted) return
        if (prefs.requiresExplicitSyncConfirmation || !isAppLockSatisfied() || engine.isPausedForRestore()) return
        (appContext as? com.example.MatgariApp)?.ensureCloudMasterSyncHooksRegistered()

        scope.launch(Dispatchers.IO) {
            refreshLocalSyncStats()
            val canLive = (_state.value.isBootstrapCompleted || prefs.lastSyncTimestampMillis > 0L) &&
                !_state.value.hasPendingResumableJoin &&
                !prefs.requiresExplicitSyncConfirmation &&
                isAppLockSatisfied() &&
                isNetworkEligibleForAutoSync()
            if (canLive) {
                engine.startRealtimeListeners(storeId, scope) {
                    scope.launch(Dispatchers.IO) {
                        refreshLocalSyncStats()
                    }
                }
                if (prefs.autoSyncEnabled) {
                    syncMasterDataNow(manual = false)
                }
            }
        }
    }

    fun stopForegroundSync() {
        syncEngine?.stopRealtimeListeners()
    }

    fun registerConnectivityCallback(scope: CoroutineScope) {
        if (networkCallback != null) return
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val (online, wifi) = checkConnectivitySnapshot()
                    _state.update { it.copy(isOnline = online, isWifiConnected = wifi) }
                    if (prefs.autoSyncEnabled &&
                        prefs.experimentalConsentAccepted &&
                        !prefs.requiresExplicitSyncConfirmation &&
                        isAppLockSatisfied() &&
                        isCloudLinkActive() &&
                        isNetworkEligibleForAutoSync()
                    ) {
                        scope.launch(Dispatchers.IO) {
                            syncMasterDataNow(manual = false)
                        }
                    }
                }

                override fun onLost(network: Network) {
                    val (online, wifi) = checkConnectivitySnapshot()
                    _state.update { it.copy(isOnline = online, isWifiConnected = wifi) }
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    val online = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    val wifi = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    _state.update { it.copy(isOnline = online, isWifiConnected = wifi) }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        }
    }

    fun unregisterConnectivityCallback() {
        val cb = networkCallback ?: return
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
        networkCallback = null
    }

    suspend fun clearLocalLinkOnStoreWipe() {
        stopForegroundSync()
        try {
            if (backend.isConfigured()) {
                identityProvider.signOut()
            }
        } catch (_: Throwable) {
        }
        prefs.clear()
        updatePeriodicSyncSchedule()
        _state.value = CloudSyncUiState(
            isConfigured = backend.isConfigured(),
            currentIdentity = null,
            currentDeviceId = deviceIdentity.deviceId,
            currentDeviceName = deviceIdentity.deviceName,
            autoSyncEnabled = prefs.autoSyncEnabled,
            wifiOnlySync = prefs.wifiOnlySync
        )
    }

    fun getDiagnosticsInfo(): CloudDiagnosticsInfo {
        val (sha1, sha256) = AppSignatureHelper.getSigningFingerprints(appContext)
        return CloudDiagnosticsInfo(
            packageName = appContext.packageName,
            sha1 = sha1,
            sha256 = sha256,
            firebaseConfigured = backend.isConfigured(),
            webClientIdPresent = backend.hasWebClientId(),
            firestoreDatabaseId = backend.firestoreDatabaseId(),
            deviceId = deviceIdentity.deviceId,
            deviceName = deviceIdentity.deviceName,
            lastErrorCode = prefs.lastErrorCode,
            lastErrorArabic = prefs.lastErrorArabic
        )
    }

    private fun formatSyncTimeLabel(timestampMs: Long, fallback: String?): String {
        if (timestampMs > 0L) {
            return SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()).format(Date(timestampMs))
        }
        return fallback?.takeIf { it.isNotBlank() } ?: "لم تتم بعد"
    }

    companion object {
        const val ONE_DAY_MS = 24L * 60L * 60L * 1000L
        const val AUTO_SYNC_DEBOUNCE_MS = 5_000L
        const val PRIMARY_ONLY_MESSAGE = "متاح على الجهاز الأساسي فقط"
        const val CANNOT_DISABLE_LOCK_WHILE_LINKED = "لا يمكن إيقاف الحماية أثناء ربط المزامنة"
        const val EXPERIMENTAL_CONSENT_REQUIRED_AR =
            "يرجى تأكيد إقرار «أفهم أن المخزون والأرصدة لا تتزامن بعد» قبل تفعيل المزامنة."
        const val PRIMARY_BOOTSTRAP_REQUIRED_AR =
            "لم يُكمل الجهاز الأساسي رفع بيانات المتجر الأساسية بعد. افتح الجهاز الأساسي واضغط «رفع بيانات المتجر الأساسية» أولاً."
        const val SECONDARY_JOIN_RELOGIN_MESSAGE = "سجّل الدخول بمستخدمي المتجر"
        const val ZERO_STOCK_BALANCE_NOTICE_AR =
            "ملاحظة: المخزون والأرصدة مضبوطة على 0 حتى تفعيل مزامنة الفواتير والحركات في المرحلة القادمة."
        val BADGE_TABLES: Set<String> = setOf(
            SyncTableRegistry.TABLE_PRODUCTS,
            SyncTableRegistry.TABLE_CUSTOMERS,
            SyncTableRegistry.TABLE_SUPPLIERS,
            SyncTableRegistry.TABLE_USERS
        )
    }
}
