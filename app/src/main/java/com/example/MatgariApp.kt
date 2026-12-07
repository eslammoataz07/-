package com.example

import android.app.Application
import android.os.StrictMode
import androidx.room.InvalidationTracker
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import com.example.cloud.CloudMasterSyncWorker
import com.example.cloud.CloudStore
import com.example.cloud.FirestoreCloudStore
import com.example.cloud.SyncEngine
import com.example.cloud.SyncLogStore
import com.example.cloud.SyncTableRegistry
import com.example.core.security.AndroidBiometricAuthenticator
import com.example.core.security.AuthManager
import com.example.core.security.BiometricAuthenticator
import com.example.core.security.BiometricSettingsManager
import com.example.data.local.AppDatabase
import com.example.data.repository.StoreRepository
import com.example.util.AutoBackupManager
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

    val deviceIdentity: com.example.cloud.DeviceIdentity by lazy {
        com.example.cloud.DeviceIdentity(this)
    }

    val cloudSyncPrefs: com.example.cloud.CloudSyncPrefs by lazy {
        com.example.cloud.CloudSyncPrefs(this)
    }

    val cloudIdentityProvider: com.example.cloud.CloudIdentityProvider by lazy {
        com.example.cloud.GoogleIdentityProvider(this)
    }

    val syncLogStore: SyncLogStore by lazy {
        SyncLogStore(this)
    }

    val cloudStore: CloudStore by lazy {
        FirestoreCloudStore(this)
    }

    lateinit var syncEngine: SyncEngine
        private set

    val cloudSyncManager: com.example.cloud.CloudSyncManager by lazy {
        com.example.cloud.CloudSyncManager(
            appContext = this,
            backend = com.example.cloud.FirebaseCloudBackend(
                appContext = this,
                identityProvider = cloudIdentityProvider
            ),
            deviceIdentity = deviceIdentity,
            prefs = cloudSyncPrefs,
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

        // تهيئة محرك مزامنة البيانات الأساسية (المرحلة ج) وربط إبطال الجلسات وتصفير البصمة والنمط
        syncEngine = SyncEngine(
            db = database,
            cloudStore = cloudStore,
            deviceIdProvider = { deviceIdentity.deviceId },
            logStore = syncLogStore,
            currentUserIdProvider = { authManager.currentUser.value?.id },
            onCurrentUserInvalidated = {
                biometricSettings.resetAllBiometrics()
                biometricSettings.clearAllPatterns()
                authManager.logout()
            },
            isAppLockEnabledProvider = { authManager.appLockEnabled.value }
        )
        cloudSyncManager.syncEngine = syncEngine
        cloudSyncManager.isAppLockEnabledProvider = { authManager.appLockEnabled.value }
        cloudSyncManager.onSessionResetAfterSync = {
            biometricSettings.resetAllBiometrics()
            biometricSettings.clearAllPatterns()
            authManager.logout()
        }

        // مراقبة تعديلات الجداول الأساسية الـ9 والشبكة فقط عندما يكون المتجر مرتبطاً بالسحابة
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

        // Initialize clean database without any demo data and sync initial security state
        applicationScope.launch {
            database.syncDao().setDeviceId(deviceIdentity.deviceId)
            repository.initializeCleanDatabase()
            authManager.syncInitialSecurityState()
            autoBackupManager.startScheduleAndCatchUp()
            if (cloudSyncManager.isCloudLinkActive()) {
                ensureCloudMasterSyncHooksRegistered()
                cloudSyncManager.touchDeviceLastSeenIfDue()
                cloudSyncManager.refreshLocalSyncStats()
                CloudMasterSyncWorker.scheduleOrCancel(
                    context = this@MatgariApp,
                    enabled = cloudSyncPrefs.autoSyncEnabled && cloudSyncPrefs.experimentalConsentAccepted,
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
            val masterTableNames = SyncTableRegistry.TABLE_NAMES.toTypedArray()
            database.invalidationTracker.addObserver(
                object : InvalidationTracker.Observer(masterTableNames) {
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
