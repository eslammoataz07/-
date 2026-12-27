package com.example.cloud.lan

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * متحكم المزامنة المحلية التلقائية للجهاز الفرعي (Peer) — يعمل مستقلّاً عن فتح شاشة الإعدادات:
 * 1) بعد أي تغيير محلي في قاعدة البيانات (debounce).
 * 2) عند فتح التطبيق / عودته للواجهة.
 * 3) عند رجوع شبكة الواي فاي (حتى بدون إنترنت).
 * 4) دورياً أثناء وجود التطبيق مفتوحاً في الواجهة.
 * 5) مع إعادة اكتشاف عنوان IP والمنفذ للجهاز الرئيسي عبر NSD تلقائياً إذا تغيّرا،
 *    مع الإبقاء على نفس بصمة شهادة TLS المثبّتة (Pinning).
 */
class LanPeerAutoSyncController(
    private val appContext: Context,
    private val prefs: LanSyncPrefs,
    private val coordinator: LanSyncCoordinator,
    private val scope: CoroutineScope,
    private val transportFactory: (host: String, port: Int, fingerprint: String) -> LanClientTransport = { host, port, fp ->
        LanTlsClient(host = host, port = port, pinnedFingerprintSha256 = fp)
    },
    private val hubRediscoverer: (suspend (targetHubId: String) -> DiscoveredLanHub?)? = null,
    private val debounceDelayMs: Long = DEFAULT_DEBOUNCE_DELAY_MS,
    private val foregroundCooldownMs: Long = DEFAULT_FOREGROUND_COOLDOWN_MS,
    private val periodicIntervalMs: Long = DEFAULT_PERIODIC_INTERVAL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val stateLock = Any()
    private val syncMutex = Mutex()
    private var debounceJob: Job? = null
    private var periodicJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var isSyncRunning: Boolean = false
    @Volatile
    private var pendingResyncRequested: Boolean = false
    @Volatile
    private var lastForegroundTriggerMs: Long = 0L
    @Volatile
    private var sawWifiLost: Boolean = false

    private fun isPeerAutoSyncEligible(): Boolean =
        prefs.isPairedToHub && !prefs.hubModeEnabled && !prefs.needsInitialSnapshot

    fun onLocalTableChanged() {
        if (coordinator.applier.isApplyingRemote) return
        if (!isPeerAutoSyncEligible()) return
        synchronized(stateLock) {
            // يلغي مؤقت الانتظار (debounce) فقط، ولا يلغي أي دورة مزامنة جارية.
            debounceJob?.cancel()
            if (isSyncRunning) {
                pendingResyncRequested = true
            }
            debounceJob = scope.launch(Dispatchers.IO) {
                delay(debounceDelayMs)
                if (coordinator.applier.isApplyingRemote || !isPeerAutoSyncEligible()) return@launch
                val shouldStart = synchronized(stateLock) {
                    debounceJob = null
                    if (isSyncRunning) {
                        pendingResyncRequested = true
                        false
                    } else {
                        true
                    }
                }
                if (shouldStart) {
                    scope.launch(Dispatchers.IO) {
                        triggerSyncOnce()
                    }
                }
            }
        }
    }

    fun startForeground() {
        if (!isPeerAutoSyncEligible()) return
        val now = clock()
        if (now - lastForegroundTriggerMs >= foregroundCooldownMs) {
            lastForegroundTriggerMs = now
            scope.launch(Dispatchers.IO) {
                triggerSyncOnce()
            }
        }
        periodicJob?.cancel()
        periodicJob = scope.launch(Dispatchers.IO) {
            while (true) {
                delay(periodicIntervalMs)
                if (isPeerAutoSyncEligible()) {
                    triggerSyncOnce()
                }
            }
        }
    }

    fun stopForeground() {
        periodicJob?.cancel()
        periodicJob = null
    }

    fun registerWifiConnectivityCallback() {
        if (networkCallback != null) return
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val reconnectedAfterLoss = sawWifiLost
                    sawWifiLost = false
                    if (!isPeerAutoSyncEligible()) return
                    val now = clock()
                    val shouldSkipStartupDuplicate = !reconnectedAfterLoss &&
                        (isSyncRunning || (lastForegroundTriggerMs > 0L && (now - lastForegroundTriggerMs) < foregroundCooldownMs))
                    if (shouldSkipStartupDuplicate) return
                    lastForegroundTriggerMs = now
                    scope.launch(Dispatchers.IO) {
                        triggerSyncOnce(rediscoverOnFailure = true)
                    }
                }

                override fun onLost(network: Network) {
                    sawWifiLost = true
                }
            }
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
        }
    }

    suspend fun triggerSyncOnce(rediscoverOnFailure: Boolean = true): LanSyncCycleResult? {
        if (!isPeerAutoSyncEligible()) return null
        return syncMutex.withLock {
            var lastResult: LanSyncCycleResult? = null
            synchronized(stateLock) {
                isSyncRunning = true
            }
            try {
                while (isPeerAutoSyncEligible() && !coordinator.applier.isApplyingRemote) {
                    synchronized(stateLock) {
                        pendingResyncRequested = false
                        debounceJob?.cancel()
                        debounceJob = null
                    }
                    lastResult = runSingleSyncCycleLocked(rediscoverOnFailure)
                    val shouldRunFollowUp = synchronized(stateLock) {
                        pendingResyncRequested && isPeerAutoSyncEligible() && !coordinator.applier.isApplyingRemote
                    }
                    if (!shouldRunFollowUp) break
                }
                lastResult
            } finally {
                synchronized(stateLock) {
                    isSyncRunning = false
                }
            }
        }
    }

    private suspend fun runSingleSyncCycleLocked(rediscoverOnFailure: Boolean): LanSyncCycleResult? {
        val hubId = prefs.pairedHubId ?: return null
        val fp = prefs.pairedHubFingerprint ?: return null
        val host = prefs.pairedHubHost
        val port = prefs.pairedHubPort

        var result: LanSyncCycleResult? = null
        if (!host.isNullOrBlank()) {
            val client = transportFactory(host, port, fp)
            result = coordinator.syncWithHub(client)
            if (result.ok || result.errorCode != "HUB_UNREACHABLE") {
                return result
            }
        }

        if (!rediscoverOnFailure) return result

        val found = discoverHub(hubId)
        if (found != null) {
            val ipChanged = found.host != host || found.port != port
            prefs.pairedHubHost = found.host
            prefs.pairedHubPort = found.port
            if (ipChanged || host.isNullOrBlank()) {
                val retryClient = transportFactory(found.host, found.port, fp)
                return coordinator.syncWithHub(retryClient)
            }
        }
        return result
    }

    private suspend fun discoverHub(targetHubId: String): DiscoveredLanHub? {
        if (hubRediscoverer != null) {
            return hubRediscoverer.invoke(targetHubId)
        }
        val nsd = LanNsdHelper(appContext)
        val foundDeferred = CompletableDeferred<DiscoveredLanHub?>()
        return try {
            nsd.startDiscovery(
                targetHubDeviceId = targetHubId,
                onHubFound = { discovered ->
                    if (!foundDeferred.isCompleted) {
                        foundDeferred.complete(discovered)
                    }
                }
            )
            withTimeoutOrNull(NSD_REDISCOVERY_TIMEOUT_MS) {
                foundDeferred.await()
            }
        } finally {
            nsd.stopDiscovery()
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_DELAY_MS = 1_500L
        const val DEFAULT_FOREGROUND_COOLDOWN_MS = 3_000L
        const val DEFAULT_PERIODIC_INTERVAL_MS = 30_000L
        const val NSD_REDISCOVERY_TIMEOUT_MS = 6_000L
    }
}
