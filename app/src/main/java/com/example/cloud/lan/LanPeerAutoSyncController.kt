package com.example.cloud.lan

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.example.cloud.SyncLogStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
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
 * 5) عند الفشل: يعيد المحاولة بفواصل متزايدة (2، 5، 10، 30 ثانية)، ويعيد البحث عن الرئيسي
 *    عبر NSD في كل إعادة محاولة مع الإبقاء على نفس الربط وبصمة شهادة TLS المثبّتة.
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
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val syncLogStore: SyncLogStore? = null,
    private val backoffDelaysMs: List<Long> = DEFAULT_BACKOFF_DELAYS_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val delayFn: suspend (Long) -> Unit = { delay(it) }
) {
    private val stateLock = Any()
    private val syncMutex = Mutex()
    private var debounceJob: Job? = null
    private var periodicJob: Job? = null
    private var retryJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var isForegroundActive: Boolean = false

    @Volatile
    private var isSyncRunning: Boolean = false

    @Volatile
    private var pendingResyncRequested: Boolean = false

    @Volatile
    private var lastForegroundTriggerMs: Long = 0L

    @Volatile
    private var sawWifiLost: Boolean = false

    @Volatile
    private var consecutiveFailures: Int = 0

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
            debounceJob = scope.launch(ioDispatcher) {
                delayFn(debounceDelayMs)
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
                    scope.launch(ioDispatcher) {
                        triggerSyncOnce()
                    }
                }
            }
        }
    }

    fun startForeground() {
        if (!isPeerAutoSyncEligible()) return
        isForegroundActive = true
        val now = clock()
        if (now - lastForegroundTriggerMs >= foregroundCooldownMs) {
            lastForegroundTriggerMs = now
            scope.launch(ioDispatcher) {
                triggerSyncOnce(rediscoverOnFailure = true)
            }
        }
        periodicJob?.cancel()
        periodicJob = scope.launch(ioDispatcher) {
            while (true) {
                delayFn(periodicIntervalMs)
                if (isPeerAutoSyncEligible()) {
                    // لا نقاطع إعادة محاولة جارية عبر مؤقت التراجع.
                    val hasPendingRetry = synchronized(stateLock) { retryJob?.isActive == true }
                    if (!hasPendingRetry) {
                        triggerSyncOnce(rediscoverOnFailure = true)
                    }
                }
            }
        }
    }

    fun stopForeground() {
        isForegroundActive = false
        periodicJob?.cancel()
        periodicJob = null
        synchronized(stateLock) {
            retryJob?.cancel()
            retryJob = null
        }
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
                    handleWifiAvailable(reconnectedAfterLoss)
                }

                override fun onLost(network: Network) {
                    sawWifiLost = true
                    if (isPeerAutoSyncEligible()) {
                        val reason = "انقطع اتصال الواي فاي"
                        syncLogStore?.append(
                            table = "lan_peer",
                            operation = "wifi_lost",
                            result = "host=${prefs.pairedHubHost ?: "unknown"} port=${prefs.pairedHubPort}"
                        )
                        coordinator.updateConnectionStatus(
                            connectionState = LanConnectionState.DISCONNECTED,
                            retryAttempt = consecutiveFailures,
                            nextRetryDelayMs = 0L,
                            lastFailureReasonAr = reason,
                            hubReachable = false
                        )
                    }
                }
            }
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
        }
    }

    internal fun handleWifiAvailable(reconnectedAfterLoss: Boolean) {
        if (!isPeerAutoSyncEligible()) return
        val now = clock()
        val hadRetryPending = synchronized(stateLock) {
            val active = retryJob?.isActive == true
            if (active || reconnectedAfterLoss) {
                retryJob?.cancel()
                retryJob = null
            }
            active
        }
        val shouldSkipStartupDuplicate = !reconnectedAfterLoss && !hadRetryPending &&
            (isSyncRunning || (lastForegroundTriggerMs > 0L && (now - lastForegroundTriggerMs) < foregroundCooldownMs))
        if (shouldSkipStartupDuplicate) return
        lastForegroundTriggerMs = now
        scope.launch(ioDispatcher) {
            triggerSyncOnce(
                rediscoverOnFailure = true,
                forceRediscoverFirst = reconnectedAfterLoss || hadRetryPending
            )
        }
    }

    suspend fun triggerSyncOnce(
        rediscoverOnFailure: Boolean = true,
        forceRediscoverFirst: Boolean = false
    ): LanSyncCycleResult? {
        if (!isPeerAutoSyncEligible()) return null
        return syncMutex.withLock {
            var lastResult: LanSyncCycleResult? = null
            synchronized(stateLock) {
                isSyncRunning = true
                if (!forceRediscoverFirst) {
                    retryJob?.cancel()
                    retryJob = null
                }
            }
            try {
                while (isPeerAutoSyncEligible() && !coordinator.applier.isApplyingRemote) {
                    synchronized(stateLock) {
                        pendingResyncRequested = false
                        debounceJob?.cancel()
                        debounceJob = null
                    }
                    lastResult = runSingleSyncCycleLocked(
                        rediscoverOnFailure = rediscoverOnFailure,
                        forceRediscoverFirst = forceRediscoverFirst
                    )
                    handleSyncCycleOutcome(lastResult)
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

    private fun handleSyncCycleOutcome(result: LanSyncCycleResult?) {
        if (result == null) {
            val reason = "تعذّر العثور على بيانات الربط مع الجهاز الرئيسي"
            consecutiveFailures = 0
            cancelRetryJob()
            coordinator.updateConnectionStatus(
                connectionState = LanConnectionState.DISCONNECTED,
                retryAttempt = 0,
                nextRetryDelayMs = 0L,
                lastFailureReasonAr = reason,
                hubReachable = false
            )
            return
        }

        if (result.ok) {
            val hadFailures = consecutiveFailures > 0
            consecutiveFailures = 0
            cancelRetryJob()
            if (hadFailures) {
                syncLogStore?.append(
                    table = "lan_peer",
                    operation = "sync_recovered",
                    result = "host=${prefs.pairedHubHost ?: "unknown"} port=${prefs.pairedHubPort} pushed=${result.pushedCount} pulled=${result.pulledCount}"
                )
            }
            coordinator.updateConnectionStatus(
                connectionState = LanConnectionState.CONNECTED,
                retryAttempt = 0,
                nextRetryDelayMs = 0L,
                lastFailureReasonAr = null,
                hubReachable = true
            )
            return
        }

        val errCode = result.errorCode
        val unrecoverable = errCode in UNRECOVERABLE_ERROR_CODES
        val attempt = consecutiveFailures + 1
        consecutiveFailures = attempt
        val reason = buildString {
            append(result.messageAr)
            val errType = result.errorType ?: errCode
            if (!errType.isNullOrBlank()) {
                append(" ($errType)")
            }
        }

        syncLogStore?.append(
            table = "lan_peer",
            operation = if (unrecoverable) "sync_stopped" else "sync_failed",
            result = "host=${prefs.pairedHubHost ?: "unknown"} port=${prefs.pairedHubPort} type=${result.errorType ?: errCode ?: "UNKNOWN"} attempt=$attempt msg=${result.messageAr}"
        )

        if (unrecoverable || backoffDelaysMs.isEmpty()) {
            cancelRetryJob()
            coordinator.updateConnectionStatus(
                connectionState = LanConnectionState.DISCONNECTED,
                retryAttempt = attempt,
                nextRetryDelayMs = 0L,
                lastFailureReasonAr = reason,
                hubReachable = false
            )
            return
        }

        val delayMs = backoffDelaysMs[(attempt - 1).coerceIn(0, backoffDelaysMs.lastIndex)]
        if (isForegroundActive && isPeerAutoSyncEligible()) {
            coordinator.updateConnectionStatus(
                connectionState = LanConnectionState.RETRYING,
                retryAttempt = attempt,
                nextRetryDelayMs = delayMs,
                lastFailureReasonAr = reason,
                hubReachable = false
            )
            scheduleRetry(delayMs)
        } else {
            coordinator.updateConnectionStatus(
                connectionState = LanConnectionState.DISCONNECTED,
                retryAttempt = attempt,
                nextRetryDelayMs = 0L,
                lastFailureReasonAr = reason,
                hubReachable = false
            )
        }
    }

    private fun scheduleRetry(delayMs: Long) {
        synchronized(stateLock) {
            retryJob?.cancel()
            retryJob = scope.launch(ioDispatcher) {
                delayFn(delayMs)
                synchronized(stateLock) {
                    retryJob = null
                }
                if (isForegroundActive && isPeerAutoSyncEligible()) {
                    // كل إعادة محاولة تعيد اكتشاف عنوان الجهاز الرئيسي عبر NSD دون تغيير بصمة TLS أو بيانات الربط.
                    triggerSyncOnce(rediscoverOnFailure = true, forceRediscoverFirst = true)
                }
            }
        }
    }

    private fun cancelRetryJob() {
        synchronized(stateLock) {
            retryJob?.cancel()
            retryJob = null
        }
    }

    private suspend fun runSingleSyncCycleLocked(
        rediscoverOnFailure: Boolean,
        forceRediscoverFirst: Boolean
    ): LanSyncCycleResult? {
        val hubId = prefs.pairedHubId ?: return null
        val fp = prefs.pairedHubFingerprint ?: return null
        var host = prefs.pairedHubHost
        var port = prefs.pairedHubPort

        var alreadyDiscovered = false
        if (forceRediscoverFirst || host.isNullOrBlank()) {
            alreadyDiscovered = true
            val found = discoverHub(hubId)
            if (found != null) {
                host = found.host
                port = found.port
                // نحدّث IP والمنفذ فقط دون المساس ببيانات الربط أو بصمة شهادة TLS المثبّتة.
                prefs.pairedHubHost = found.host
                prefs.pairedHubPort = found.port
            } else if (host.isNullOrBlank()) {
                return LanSyncCycleResult(
                    ok = false,
                    errorCode = "HUB_UNREACHABLE",
                    errorType = "HubNotDiscovered",
                    messageAr = "تعذّر العثور على الجهاز الرئيسي على الواي فاي"
                )
            }
        }

        val currentHost = host ?: return null
        val client = transportFactory(currentHost, port, fp)
        val result = coordinator.syncWithHub(client)
        if (result.ok || result.errorCode != "HUB_UNREACHABLE") {
            return result
        }

        if (!rediscoverOnFailure || alreadyDiscovered) return result

        val found = discoverHub(hubId)
        if (found != null) {
            val ipChanged = found.host != currentHost || found.port != port
            prefs.pairedHubHost = found.host
            prefs.pairedHubPort = found.port
            if (ipChanged) {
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
        val nsd = LanNsdHelper(appContext, syncLogStore = syncLogStore)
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
        val DEFAULT_BACKOFF_DELAYS_MS: List<Long> = listOf(2_000L, 5_000L, 10_000L, 30_000L)

        private val UNRECOVERABLE_ERROR_CODES = setOf(
            LanResponse.ERR_UNAUTHORIZED,
            LanResponse.ERR_REVOKED,
            LanResponse.ERR_SNAPSHOT_REQUIRED,
            LanResponse.ERR_UNSUPPORTED_PROTOCOL_VERSION
        )
    }
}
