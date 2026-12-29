package com.example

import android.app.Application
import android.content.Context
import android.os.StrictMode
import androidx.annotation.VisibleForTesting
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
import com.example.util.StorageSpaceHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

data class DbStartupFailure(
    val messageAr: String,
    val technicalSummary: String = "",
    val isDiskFull: Boolean = false
)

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
        GoogleDriveAuthProvider(
            appContext = this,
            accountEmailProvider = {
                cloudIdentityProvider.currentIdentity?.email
                    ?: GoogleIdentityProvider.getPersistedEmail(this)
                    ?: cloudSyncPrefs.signedInEmail
            }
        )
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

    val mediaPrefs: com.example.util.media.MediaPrefs by lazy {
        com.example.util.media.MediaPrefs(this)
    }

    val mediaStorage: com.example.util.media.MediaStorage by lazy {
        com.example.util.media.MediaStorage(this)
    }

    val mediaSyncCoordinator: com.example.cloud.MediaSyncCoordinator by lazy {
        com.example.cloud.MediaSyncCoordinator(
            db = database,
            storage = mediaStorage,
            prefs = mediaPrefs,
            transport = driveSyncTransport,
            keyStore = syncKeyStore,
            logStore = syncLogStore
        )
    }

    val lanSyncPrefs: com.example.cloud.lan.LanSyncPrefs by lazy {
        com.example.cloud.lan.LanSyncPrefs(this)
    }

    val lanTlsIdentity: com.example.cloud.lan.LanTlsIdentity by lazy {
        com.example.cloud.lan.LanTlsIdentity.loadOrCreate(
            context = this,
            commonName = "Matgari ${deviceIdentity.deviceName}"
        )
    }

    val lanPairingManager: com.example.cloud.lan.LanPairingManager by lazy {
        com.example.cloud.lan.LanPairingManager()
    }

    val lanSyncCoordinator: com.example.cloud.lan.LanSyncCoordinator by lazy {
        com.example.cloud.lan.LanSyncCoordinator(
            db = database,
            prefs = lanSyncPrefs,
            deviceIdProvider = { deviceIdentity.deviceId },
            deviceNameProvider = { deviceIdentity.deviceName },
            deviceIndexProvider = { deviceIdentity.deviceIndex },
            onDeviceIndexAssigned = { assignedIdx ->
                deviceIdentity.deviceIndex = assignedIdx
            },
            storeIdProvider = { cloudSyncPrefs.linkedStoreId },
            pairingManager = lanPairingManager,
            currentUserIdProvider = {
                authManager.currentUser.value?.id ?: authManager.pendingPinChangeUser.value?.id
            },
            onCurrentUserInvalidated = {
                authManager.onCurrentUserRemovedFromSync()
            },
            safetyBackupCreator = { tag ->
                DatabaseBackupUtils.backupDatabaseFileResult(this, tag, database)
            },
            syncLogStore = syncLogStore
        )
    }

    val lanPeerAutoSyncController: com.example.cloud.lan.LanPeerAutoSyncController by lazy {
        com.example.cloud.lan.LanPeerAutoSyncController(
            appContext = this,
            prefs = lanSyncPrefs,
            coordinator = lanSyncCoordinator,
            scope = applicationScope,
            syncLogStore = syncLogStore
        )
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

    private val _dbStartupFailure = MutableStateFlow<DbStartupFailure?>(null)
    val dbStartupFailure: StateFlow<DbStartupFailure?> = _dbStartupFailure.asStateFlow()

    @VisibleForTesting
    internal var databaseOpenerForTesting: ((Context) -> AppDatabase)? = null

    @VisibleForTesting
    internal var dbHealthVerifierForTesting: ((AppDatabase) -> Unit)? = null

    @VisibleForTesting
    internal var strictModeThreadPolicyForTesting: StrictMode.ThreadPolicy? = null

    fun isDatabaseReady(): Boolean = ::database.isInitialized && ::repository.isInitialized && _dbStartupFailure.value == null

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        com.example.util.LocalCrashLogger.install(this)

        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                strictModeThreadPolicyForTesting ?: StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build()
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .detectActivityLeaks()
                    .penaltyLog()
                    .build()
            )
        }

        initializeApplicationComponents()
    }

    fun retryDatabaseStartup() {
        _dbStartupFailure.value = null
        initializeApplicationComponents()
    }

    private fun initializeApplicationComponents() {
        val dbResult = runCatching {
            databaseOpenerForTesting?.invoke(this) ?: AppDatabase.getInstance(this)
        }
        val openedDb = dbResult.getOrElse { t ->
            runCatching {
                com.example.util.LocalCrashLogger.recordCrash(
                    context = this,
                    throwable = t,
                    screenName = "StartupDbBuilder"
                )
            }
            _dbStartupFailure.value = classifyDbFailure(t)
            return
        }

        database = openedDb
        repository = StoreRepository(
            db = database,
            deviceIndexProvider = { deviceIdentity.deviceIndex }
        )
        authManager = AuthManager.getInstance(this, database, deferInitialPrefsLoad = true)
        biometricSettings = authManager.biometricSettings
        autoBackupManager = AutoBackupManager(this, database, deferInitialPrefsLoad = true)
        googleDriveManager = com.example.util.GoogleDriveManager(this, database, deferInitialPrefsLoad = true)

        repository.onUserBiometricInvalidated = { userId ->
            biometricSettings.disableForUser(userId)
        }
        repository.onAllBiometricsReset = {
            biometricSettings.onBackupRestoreOrWipe()
        }

        // تهيئة محرك المزامنة المتساوية عبر Google Drive (appDataFolder) بتشفير E2EE
        syncEngine = SyncEngine(
            db = database,
            transport = driveSyncTransport,
            keyStore = syncKeyStore,
            deviceIdProvider = { deviceIdentity.deviceId },
            deviceNameProvider = { deviceIdentity.deviceName },
            appVersionProvider = { BuildConfig.VERSION_NAME },
            appVersionCodeProvider = { BuildConfig.VERSION_CODE },
            dbVersionProvider = { AppDatabase.CURRENT_DB_VERSION },
            deviceIndexProvider = { deviceIdentity.deviceIndex },
            onDeviceIndexAssigned = { assignedIdx ->
                deviceIdentity.deviceIndex = assignedIdx
            },
            registeredAtProvider = { cloudSyncPrefs.registeredAtMillis },
            onRegisteredAtAssigned = { regAt ->
                cloudSyncPrefs.registeredAtMillis = regAt
            },
            logStore = syncLogStore,
            currentUserIdProvider = {
                authManager.currentUser.value?.id ?: authManager.pendingPinChangeUser.value?.id
            },
            onCurrentUserInvalidated = {
                authManager.onCurrentUserRemovedFromSync()
            },
            defaultSafetyBackupCreator = { reasonTag ->
                cloudSyncManager.createVerifiedSafetyBackup(reasonTag)
            },
            lanBridge = object : com.example.cloud.lan.LanDriveSyncBridge {
                override suspend fun onLocalOutboxPushedToDrive(
                    itemsWithLines: List<Pair<Long, com.example.cloud.SyncLogLine>>,
                    maxOutboxSeq: Long
                ) = lanSyncCoordinator.onLocalOutboxPushedToDrive(itemsWithLines, maxOutboxSeq)

                override suspend fun onRemoteLinesPulledFromDrive(
                    remoteDeviceId: String,
                    segmentSeq: Long,
                    lines: List<com.example.cloud.SyncLogLine>
                ) = lanSyncCoordinator.onRemoteLinesPulledFromDrive(remoteDeviceId, segmentSeq, lines)

                override suspend fun getPendingLanRelayLines(limit: Int): com.example.cloud.lan.LanRelayBatch =
                    lanSyncCoordinator.getPendingLanRelayLines(limit)

                override suspend fun markLanRelayLinesUploaded(maxLanSeq: Long) =
                    lanSyncCoordinator.markLanRelayLinesUploaded(maxLanSeq)
            }
        )
        cloudSyncManager.syncEngine = syncEngine

        // مهام قراءة التفضيلات، فحص فتح قاعدة البيانات، والنسخ الاحتياطي التلقائي على خيط IO بدون تجميد الواجهة أو مخالفة StrictMode
        applicationScope.launch(Dispatchers.IO) {
            runCatching {
                biometricSettings.reloadFromPrefs()
                authManager.reloadFromPrefs()
                autoBackupManager.reloadFromPrefs()
                googleDriveManager.reloadFromPrefs()
                com.example.util.invoice.PrinterPrefs.init(this@MatgariApp)
                com.example.util.scan.PosPrefs.init(this@MatgariApp)
                DisplayRefreshRateHelper.init(this@MatgariApp)
                PerfDiagnostics.init(this@MatgariApp)
            }

            val openFailure = runCatching {
                dbHealthVerifierForTesting?.invoke(database) ?: run {
                    database.openHelper.writableDatabase
                }
            }.exceptionOrNull()
            if (openFailure != null) {
                runCatching {
                    com.example.util.LocalCrashLogger.recordCrash(
                        context = this@MatgariApp,
                        throwable = openFailure,
                        screenName = "StartupDbOpen"
                    )
                }
                _dbStartupFailure.value = classifyDbFailure(openFailure)
                return@launch
            }

            runCatching {
                if (cloudSyncPrefs.linkedStoreId != null) {
                    ensureCloudMasterSyncHooksRegistered()
                }
                database.syncDao().setDeviceId(deviceIdentity.deviceId)
                database.syncDao().setActiveUserId(authManager.currentUser.value?.id)
                repository.initializeCleanDatabase()
                authManager.syncInitialSecurityState(markReadyIfEmpty = true)
                database.syncDao().setActiveUserId(authManager.currentUser.value?.id)
                if (lanSyncPrefs.hubModeEnabled && !com.example.cloud.lan.LanHubForegroundService.state.value.isRunning) {
                    val started = com.example.cloud.lan.LanHubForegroundService.startSafe(this@MatgariApp)
                    if (!started) {
                        com.example.cloud.lan.LanHubForegroundService.postStartRequiredNotification(this@MatgariApp)
                    }
                } else if (lanSyncPrefs.isPairedToHub && !lanSyncPrefs.hubModeEnabled) {
                    ensureLanPeerAutoSyncHooksRegistered()
                }
                autoBackupManager.startScheduleAndCatchUp()
                if (cloudSyncManager.isCloudLinkActive()) {
                    ensureCloudMasterSyncHooksRegistered()
                    cloudSyncManager.refreshLocalSyncStats()
                    CloudMasterSyncWorker.scheduleOrCancel(
                        context = this@MatgariApp,
                        enabled = cloudSyncPrefs.autoSyncEnabled && !cloudSyncPrefs.requiresExplicitSyncConfirmation,
                        wifiOnly = cloudSyncPrefs.wifiOnlySync
                    )
                }
            }.onFailure { err ->
                runCatching {
                    com.example.util.LocalCrashLogger.recordCrash(
                        context = this@MatgariApp,
                        throwable = err,
                        screenName = "StartupDbInit"
                    )
                }
                if (_dbStartupFailure.value == null) {
                    _dbStartupFailure.value = classifyDbFailure(err)
                }
            }
        }
    }

    private fun classifyDbFailure(t: Throwable): DbStartupFailure {
        val isDiskFull = StorageSpaceHelper.isDiskFullThrowable(t)
        val messageAr = if (isDiskFull) {
            "مساحة التخزين ممتلئة؛ تعذر فتح قاعدة بيانات المتجر. يرجى تفريغ مساحة على الجهاز ثم إعادة المحاولة."
        } else {
            "تعذر فتح قاعدة بيانات المتجر (تلف في ملف البيانات أو تعذر الترقية). يُرجى الاحتفاظ بنسخة من ملفات التطبيق قبل أي إجراء ثم الضغط على إعادة المحاولة."
        }
        val summary = "${t::class.java.simpleName}: ${t.message?.take(180).orEmpty()}".trim()
        return DbStartupFailure(
            messageAr = messageAr,
            technicalSummary = summary,
            isDiskFull = isDiskFull
        )
    }

    private val firstScreenBackupScheduled = AtomicBoolean(false)

    /**
     * يُستدعى بعد عرض الشاشة الأولى للمستخدم حتى لا يزاحم النسخ الاحتياطي التلقائي
     * وفحص سلامة قاعدة البيانات (PRAGMA integrity_check) زمن بدء التشغيل.
     * يعمل بحد أقصى مرة واحدة كل 24 ساعة.
     */
    fun onFirstScreenDisplayed() {
        if (!firstScreenBackupScheduled.compareAndSet(false, true)) return
        applicationScope.launch(Dispatchers.IO) {
            delay(STARTUP_BACKUP_DELAY_MS)
            if (!isDatabaseReady()) {
                firstScreenBackupScheduled.set(false)
                return@launch
            }
            val prefs = getSharedPreferences(STARTUP_BACKUP_PREFS_NAME, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val lastRunMs = prefs.getLong(KEY_LAST_AUTO_STARTUP_BACKUP_MS, 0L)
            if (lastRunMs > 0L && now >= lastRunMs && (now - lastRunMs) < STARTUP_BACKUP_INTERVAL_MS) {
                return@launch
            }
            val backupFile = runCatching {
                DatabaseBackupUtils.backupDatabaseFile(
                    context = this@MatgariApp,
                    tag = "auto_startup",
                    database = database
                )
            }.getOrNull()
            if (backupFile != null) {
                prefs.edit().putLong(KEY_LAST_AUTO_STARTUP_BACKUP_MS, System.currentTimeMillis()).apply()
            }
        }
    }

    companion object {
        private const val STARTUP_BACKUP_PREFS_NAME = "matgari_startup_prefs"
        private const val KEY_LAST_AUTO_STARTUP_BACKUP_MS = "last_auto_startup_backup_ms"
        private const val STARTUP_BACKUP_INTERVAL_MS = 24L * 60L * 60L * 1000L
        private const val STARTUP_BACKUP_DELAY_MS = 2_500L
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

    @Volatile
    private var lanPeerHooksRegistered = false

    fun ensureLanPeerAutoSyncHooksRegistered() {
        if (lanPeerHooksRegistered) return
        synchronized(this) {
            if (lanPeerHooksRegistered) return
            lanPeerHooksRegistered = true
            val trackedTables = SyncTableRegistry.ALL_TABLE_NAMES.toTypedArray()
            database.invalidationTracker.addObserver(
                object : InvalidationTracker.Observer(trackedTables) {
                    override fun onInvalidated(tables: Set<String>) {
                        lanPeerAutoSyncController.onLocalTableChanged()
                    }
                }
            )
            lanPeerAutoSyncController.registerWifiConnectivityCallback()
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
