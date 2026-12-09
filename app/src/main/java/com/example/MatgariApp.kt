package com.example

import android.app.Application
import android.os.StrictMode
import androidx.room.InvalidationTracker
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import com.example.cloud.CloudIdentityProvider
import com.example.cloud.CloudMasterSyncWorker
import com.example.cloud.CloudSyncManager
import com.example.cloud.CloudSyncPrefs
import com.example.cloud.DeviceIdentity
import com.example.cloud.DriveAuthProvider
import com.example.cloud.DriveSyncTransport
import com.example.cloud.GoogleDriveAuthProvider
import com.example.cloud.GoogleIdentityProvider
import com.example.cloud.HttpDriveSyncTransport
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.cloud.SyncLogStore
import com.example.cloud.SyncTableRegistry
import com.example.core.security.AndroidBiometricAuthenticator
import com.example.core.security.AuthManager
import com.example.core.security.BiometricAuthenticator
import com.example.core.security.BiometricSettingsManager
import com.example.data.local.AppDatabase
import com.example.data.repository.StoreRepository
import com.example.util.AutoBackupManager
import com.example.util.DatabaseBackupUtils
import com.example.util.DisplayRefreshRateHelper
import com.example.util.PerfDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MatgariApp : Application(), ImageLoaderFactory {

    lateinit var database: AppDatabase
        private set

    lateinit var repository: StoreRepository
        private set

    lateinit var authManager: AuthManager
        private set

    lateinit var biometricSettings: BiometricSettingsManager
        private set

    lateinit var autoBackupManager: AutoBackupManager
        private set

    lateinit var googleDriveManager: com.example.util.GoogleDriveManager
        private set

    val deviceIdentity: DeviceIdentity by lazy {
        DeviceIdentity(this)
    }

    val cloudSyncPrefs: CloudSyncPrefs by lazy {
        CloudSyncPrefs(this)
    }

    val cloudIdentityProvider: CloudIdentityProvider by lazy {
        GoogleIdentityProvider(this)
    }

    val driveAuthProvider: DriveAuthProvider by lazy {
        GoogleDriveAuthProvider(this)
    }

    val driveSyncTransport: DriveSyncTransport by lazy {
        HttpDriveSyncTransport()
    }

    val syncKeyStore: SyncKeyStore by lazy {
        SyncKeyStore(this)
    }

    val syncLogStore: SyncLogStore by lazy {
        SyncLogStore(this)
    }

    lateinit var syncEngine: SyncEngine
        private set

    val cloudSyncManager: CloudSyncManager by lazy {
        CloudSyncManager(
            appContext = this,
            identityProvider = cloudIdentityProvider,
            driveAuthProvider = driveAuthProvider,
            deviceIdentity = deviceIdentity,
            prefs = cloudSyncPrefs,
            keyStore = syncKeyStore,
            syncEngine = if (::syncEngine.isInitialized) syncEngine else null,
            logStore = syncLogStore
        )
    }

    var biometricAuthenticator: BiometricAuthenticator = AndroidBiometricAuthenticator()

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        repository = StoreRepository(
            db = database,
            deviceIndexProvider = { deviceIdentity.deviceIndex }
        )
        authManager = AuthManager.getInstance(this, database)
        biometricSettings = authManager.biometricSettings
        autoBackupManager = AutoBackupManager(this, database)
        googleDriveManager = com.example.util.GoogleDriveManager(this, database)
        com.example.util.invoice.PrinterPrefs.init(this)
        com.example.util.scan.PosPrefs.init(this)
        DisplayRefreshRateHelper.init(this)
        PerfDiagnostics.init(this)
        repository.onUserBiometricInvalidated = { userId ->
            biometricSettings.disableForUser(userId)
        }
        repository.onAllBiometricsReset = {
            biometricSettings.onBackupRestoreOrWipe()
        }
        repository.isSecondaryDeviceRestrictedProvider = {
            cloudSyncManager.isSecondaryDeviceRestricted()
        }

        val performPostJoinSecurityReset: suspend () -> Unit = {
            authManager.setAppLockEnabled(true)
            biometricSettings.resetAllBiometrics()
            biometricSettings.clearAllPatterns()
            authManager.clearAllLockouts()
            authManager.logout()
        }

        // تهيئة محرك المزامنة الكاملة عبر Google Drive (appDataFolder) بتشفير E2EE
        syncEngine = SyncEngine(
            db = database,
            transport = driveSyncTransport,
            keyStore = syncKeyStore,
            deviceIdProvider = { deviceIdentity.deviceId },
            deviceNameProvider = { deviceIdentity.deviceName },
            appVersionProvider = { BuildConfig.VERSION_NAME },
            onDeviceIndexAssigned = { assignedIdx ->
                deviceIdentity.deviceIndex = assignedIdx
            },
            logStore = syncLogStore,
            currentUserIdProvider = { authManager.currentUser.value?.id },
            onCurrentUserInvalidated = {
                biometricSettings.resetAllBiometrics()
                biometricSettings.clearAllPatterns()
                authManager.logout()
            },
            onJoinCompletedPostReset = performPostJoinSecurityReset,
            isAppLockEnabledProvider = { authManager.appLockEnabled.value }
        )
        cloudSyncManager.syncEngine = syncEngine
        cloudSyncManager.isAppLockEnabledProvider = { authManager.appLockEnabled.value }
        cloudSyncManager.onSessionResetAfterSync = {
            performPostJoinSecurityReset()
        }

        // مراقبة تعديلات جميع الجداول المشمولة في المزامنة والشبكة عند ارتباط المتجر
        if (cloudSyncPrefs.linkedStoreId != null) {
            ensureCloudMasterSyncHooksRegistered()
        }

        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build()
            )
        }

        // مهام التهيئة والنسخ الاحتياطي التلقائي على خيط IO بدون تجميد الواجهة
        applicationScope.launch(Dispatchers.IO) {
            database.syncDao().setDeviceId(deviceIdentity.deviceId)
            repository.initializeCleanDatabase(
                skipDefaultAdminSeed = cloudSyncManager.isSecondaryDeviceRestricted()
            )
            authManager.syncInitialSecurityState()
            runCatching {
                DatabaseBackupUtils.backupDatabaseFile(
                    context = this@MatgariApp,
                    tag = "auto_startup",
                    database = database
                )
            }
            autoBackupManager.startScheduleAndCatchUp()
            if (cloudSyncManager.isCloudLinkActive()) {
                ensureCloudMasterSyncHooksRegistered()
                cloudSyncManager.touchDeviceLastSeenIfDue()
                cloudSyncManager.refreshLocalSyncStats()
                CloudMasterSyncWorker.scheduleOrCancel(
                    context = this@MatgariApp,
                    enabled = cloudSyncPrefs.autoSyncEnabled && !cloudSyncPrefs.requiresExplicitSyncConfirmation,
                    wifiOnly = cloudSyncPrefs.wifiOnlySync
                )
            }
        }
    }

    @Volatile
    private var cloudMasterHooksRegistered = false

    fun ensureCloudMasterSyncHooksRegistered() {
        if (cloudMasterHooksRegistered) return
        synchronized(this) {
            if (cloudMasterHooksRegistered) return
            cloudMasterHooksRegistered = true
            val trackedTables = SyncTableRegistry.ALL_TABLE_NAMES.toTypedArray()
            database.invalidationTracker.addObserver(
                object : InvalidationTracker.Observer(trackedTables) {
                    override fun onInvalidated(tables: Set<String>) {
                        cloudSyncManager.onLocalMasterTableChanged(applicationScope)
                    }
                }
            )
            cloudSyncManager.registerConnectivityCallback(applicationScope)
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("product_image_cache"))
                    .maxSizeBytes(32L * 1024L * 1024L)
                    .build()
            }
            .allowRgb565(true)
            .crossfade(false)
            .build()
    }
}
