package com.example.cloud.lan

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.MatgariApp
import com.example.cloud.SyncLogStore
import com.example.data.local.AppDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * اختبارات ثبات المزامنة المحلية (LAN) وإعادة الاتصال التلقائي:
 * 1) قفل شاشة الجهاز الرئيسي 15 دقيقة: بقاء WakeLock وWifiLock والخادم نشطين ثم تحريرهما عند الإيقاف.
 * 2) إعادة تشغيل الراوتر وتغيّر IP: إعادة تسجيل NSD وتحديث الإشعار وتسجيل الحدث.
 * 3) الجهاز الفرعي: فواصل إعادة المحاولة المتزايدة (2، 5، 10، 30 ثانية) وإعادة اكتشاف الرئيسي
 *    في كل إعادة محاولة مع الحفاظ على بصمة شهادة TLS المثبّتة وتحديث حالة الاتصال.
 * 4) إعادة تشغيل الهاتف (BOOT_COMPLETED) وتقييد التشغيل من الخلفية: إشعار للمستخدم للتشغيل.
 * 5) الأخطاء غير القابلة للاستعادة (UNAUTHORIZED): التحوّل إلى غير متصل وإيقاف المحاولات.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LanStabilityAndReconnectTest {

    private lateinit var app: MatgariApp
    private val openDbs = mutableListOf<AppDatabase>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.syncLogStore.clear()
        LanHubForegroundService.testHostIpProvider = null
        LanHubForegroundService.onNsdReRegisteredForTest = null
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancelAll()
    }

    @After
    fun tearDown() {
        LanHubForegroundService.testHostIpProvider = null
        LanHubForegroundService.onNsdReRegisteredForTest = null
        runCatching { LanHubForegroundService.stop(app) }
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun newPrefs(prefix: String): LanSyncPrefs =
        LanSyncPrefs(app, "lan_stab_${prefix}_${UUID.randomUUID()}")

    private fun newDb(): AppDatabase {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)
        return db
    }

    @Test
    fun hub_screenLocked15Minutes_keepsWakeLockAndWifiLock_andReleasesOnStop() {
        LanHubForegroundService.testHostIpProvider = { "192.168.1.10" }
        val controller = Robolectric.buildService(LanHubForegroundService::class.java)
        controller.create().startCommand(0, 1)

        val startedState = LanHubForegroundService.state.value
        assertTrue("Hub should be running", startedState.isRunning)
        assertTrue("WakeLock should be held while Hub runs", startedState.wakeLockHeld)
        assertTrue("WifiLock should be held while Hub runs", startedState.wifiLockHeld)

        // Simulate 15 minutes with screen locked (idle looper advance)
        shadowOf(app.mainLooper).idleFor(15, TimeUnit.MINUTES)

        val after15Min = LanHubForegroundService.state.value
        assertTrue("Hub should remain running after 15 minutes", after15Min.isRunning)
        assertTrue("WakeLock must remain held after 15 minutes", after15Min.wakeLockHeld)
        assertTrue("WifiLock must remain held after 15 minutes", after15Min.wifiLockHeld)

        // Stop via ACTION_STOP intent and destroy service
        val stopIntent = Intent(app, LanHubForegroundService::class.java).apply {
            action = "com.example.cloud.lan.ACTION_STOP_HUB"
        }
        controller.withIntent(stopIntent).startCommand(0, 2)
        controller.destroy()

        val stoppedState = LanHubForegroundService.state.value
        assertFalse("Hub should stop cleanly", stoppedState.isRunning)
        assertFalse("WakeLock must be released on stop", stoppedState.wakeLockHeld)
        assertFalse("WifiLock must be released on stop", stoppedState.wifiLockHeld)
        assertFalse("hubModeEnabled should be cleared on explicit stop", app.lanSyncPrefs.hubModeEnabled)
    }

    @Test
    fun hub_routerRestartIpChange_reRegistersNsd_updatesNotification_andLogsEvent() {
        var currentIp = "192.168.1.10"
        val reRegisteredIps = mutableListOf<String?>()
        LanHubForegroundService.testHostIpProvider = { currentIp }
        LanHubForegroundService.onNsdReRegisteredForTest = { hostIp, _ ->
            reRegisteredIps.add(hostIp)
        }

        val controller = Robolectric.buildService(LanHubForegroundService::class.java)
        controller.create().startCommand(0, 1)
        val service = controller.get()

        assertEquals("192.168.1.10", LanHubForegroundService.state.value.hostIp)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val initialNotif = shadowOf(nm).getNotification(LanHubForegroundService.NOTIFICATION_ID)
        assertNotNull(initialNotif)
        val initialText = initialNotif.extras.getCharSequence("android.text")?.toString().orEmpty()
        assertTrue("Initial notification should include 192.168.1.10, got: $initialText", initialText.contains("192.168.1.10"))

        // Simulate router restart assigning a new IP
        currentIp = "192.168.1.55"
        service.handleNetworkChange(app, reason = "network_available", forceReRegister = true)

        val updatedState = LanHubForegroundService.state.value
        assertEquals("192.168.1.55", updatedState.hostIp)
        assertTrue("NSD should re-register on IP change", updatedState.nsdReRegisterCount >= 1)
        assertEquals(listOf("192.168.1.55"), reRegisteredIps)

        val updatedNotif = shadowOf(nm).getNotification(LanHubForegroundService.NOTIFICATION_ID)
        assertNotNull(updatedNotif)
        val updatedText = updatedNotif.extras.getCharSequence("android.text")?.toString().orEmpty()
        assertTrue("Notification should update to new IP 192.168.1.55, got: $updatedText", updatedText.contains("192.168.1.55"))

        val logEntry = app.syncLogStore.getEntries().firstOrNull { it.operation == "network_changed" }
        assertNotNull("IP change should be logged in SyncLogStore", logEntry)
        assertTrue(logEntry!!.result.contains("oldIp=192.168.1.10"))
        assertTrue(logEntry.result.contains("newIp=192.168.1.55"))

        controller.destroy()
    }

    @Test
    fun peer_routerRestart_backoff2_5_10_30s_rediscoversEveryRetry_preservesTlsPin_andUpdatesStatus() = runBlocking {
        val db = newDb()
        val prefs = newPrefs("peer_backoff")
        val logStore = SyncLogStore(
            prefs = app.getSharedPreferences("log_backoff_${UUID.randomUUID()}", Context.MODE_PRIVATE),
            clock = { 1_700_000_000_000L }
        )

        val originalFp = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99"
        val originalToken = "peer-secret-token-123"
        prefs.pairedHubId = "hub_device_1"
        prefs.pairedHubName = "Main Hub"
        prefs.pairedHubHost = "192.168.1.10"
        prefs.pairedHubPort = 8943
        prefs.pairedHubFingerprint = originalFp
        prefs.pairedPeerToken = originalToken
        prefs.needsInitialSnapshot = false
        prefs.hubModeEnabled = false

        val coordinator = LanSyncCoordinator(
            db = db,
            prefs = prefs,
            deviceIdProvider = { "peer_1" },
            deviceNameProvider = { "Cashier" },
            deviceIndexProvider = { 2 },
            onDeviceIndexAssigned = {},
            syncLogStore = logStore,
            clock = { 1_700_000_000_000L }
        )

        val recordedBackoffDelays = CopyOnWriteArrayList<Long>()
        val retryStates = CopyOnWriteArrayList<Pair<Int, Long>>()
        val rediscoveryCalls = AtomicInteger(0)
        val observedPins = CopyOnWriteArrayList<String>()
        val attempts = AtomicInteger(0)
        val recovered = CompletableDeferred<Unit>()
        val peerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        try {
            val controller = LanPeerAutoSyncController(
                appContext = app,
                prefs = prefs,
                coordinator = coordinator,
                scope = peerScope,
                transportFactory = { host, _, fp ->
                    object : LanClientTransport {
                        override suspend fun send(request: LanRequest): LanResponse {
                            val n = attempts.incrementAndGet()
                            observedPins.add(fp)
                            // Fail first 4 cycles (to exercise 2s, 5s, 10s, 30s), succeed on #5 when host is .88
                            if (n <= 4 || host != "192.168.1.88") {
                                throw SocketTimeoutException("Router restarting (attempt $n)")
                            }
                            return LanResponse(ok = true, items = emptyList(), hasMore = false)
                        }
                    }
                },
                hubRediscoverer = {
                    val c = rediscoveryCalls.incrementAndGet()
                    val ip = if (c >= 4) "192.168.1.88" else "192.168.1.10"
                    DiscoveredLanHub("MatgariHub-hub_devi", ip, 8943, "hub_device_1")
                },
                periodicIntervalMs = 600_000L,
                syncLogStore = logStore,
                delayFn = { ms ->
                    if (ms >= 600_000L) {
                        // Park periodic loop
                        CompletableDeferred<Unit>().await()
                    } else {
                        val st = coordinator.runtimeStatus.value
                        assertEquals(LanConnectionState.RETRYING, st.connectionState)
                        retryStates.add(st.retryAttempt to st.nextRetryDelayMs)
                        recordedBackoffDelays.add(ms)
                        if (recordedBackoffDelays.size == 4) {
                            // Proceed immediately to attempt #5 which succeeds
                        }
                    }
                }
            )

            controller.startForeground()
            withTimeout(10_000L) {
                while (coordinator.runtimeStatus.value.connectionState != LanConnectionState.CONNECTED) {
                    kotlinx.coroutines.delay(15L)
                }
                recovered.complete(Unit)
            }

            // Exact escalating backoff sequence: 2s, 5s, 10s, 30s
            assertEquals(listOf(2_000L, 5_000L, 10_000L, 30_000L), recordedBackoffDelays.toList())
            assertEquals(
                listOf(1 to 2_000L, 2 to 5_000L, 3 to 10_000L, 4 to 30_000L),
                retryStates.toList()
            )

            val finalStatus = coordinator.runtimeStatus.value
            assertEquals(LanConnectionState.CONNECTED, finalStatus.connectionState)
            assertEquals(0, finalStatus.retryAttempt)
            assertEquals(0L, finalStatus.nextRetryDelayMs)
            assertNull(finalStatus.lastFailureReasonAr)
            assertTrue(finalStatus.lastSyncAtMs > 0L)

            // Rediscovery must run on every retry
            assertTrue("Expected >= 4 NSD rediscoveries, got ${rediscoveryCalls.get()}", rediscoveryCalls.get() >= 4)

            // IP updated, TLS pin and peer token strictly preserved
            assertEquals("192.168.1.88", prefs.pairedHubHost)
            assertEquals(originalFp, prefs.pairedHubFingerprint)
            assertEquals(originalToken, prefs.pairedPeerToken)
            assertTrue("Every attempt must use pinned TLS cert", observedPins.all { it == originalFp })

            // SyncLogStore recorded error details (host, port, error type, timestamp) and recovery
            val failLogs = logStore.getEntries().filter { it.operation == "sync_failed" }
            assertTrue("Expected sync_failed entries in SyncLogStore", failLogs.isNotEmpty())
            assertTrue(failLogs.any { it.result.contains("SocketTimeoutException") && it.result.contains("port=8943") && it.timestamp > 0L })
            assertTrue(logStore.getEntries().any { it.operation == "sync_recovered" })

            controller.stopForeground()
        } finally {
            peerScope.cancel()
        }
    }

    @Test
    fun bootReceiver_whenRestricted_postsStartRequiredNotification_andLogsRestriction() {
        app.lanSyncPrefs.hubModeEnabled = true

        // Simulate Android 12+ background FGS restriction
        val started = LanHubForegroundService.startSafeWith(app) {
            throw IllegalStateException("Background start not allowed")
        }
        assertFalse(started)
        assertTrue(
            "SyncLogStore should record background start restriction",
            app.syncLogStore.getEntries().any { it.operation == "start_restricted" }
        )

        LanHubForegroundService.postStartRequiredNotification(app)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notif = shadowOf(nm).getNotification(LanHubForegroundService.START_REQUIRED_NOTIFICATION_ID)
        assertNotNull("User must be notified to start the Hub after restricted boot", notif)
        val text = notif.extras.getCharSequence("android.text")?.toString().orEmpty()
        assertTrue(text.contains("أُعيد تشغيل الهاتف"))

        // When hubModeEnabled is false, receiver must be a no-op
        app.lanSyncPrefs.hubModeEnabled = false
        nm.cancelAll()
        val receiver = LanHubBootReceiver()
        receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(nm).getNotification(LanHubForegroundService.START_REQUIRED_NOTIFICATION_ID))
    }

    @Test
    fun peer_unrecoverableAuthError_transitionsToDisconnected_andStopsRetrying() = runBlocking {
        val db = newDb()
        val prefs = newPrefs("peer_unauth")
        val logStore = SyncLogStore(
            prefs = app.getSharedPreferences("log_unauth_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        )

        prefs.pairedHubId = "hub_1"
        prefs.pairedHubHost = "192.168.1.20"
        prefs.pairedHubPort = 8943
        prefs.pairedHubFingerprint = "AA:BB"
        prefs.pairedPeerToken = "revoked-token"
        prefs.needsInitialSnapshot = false
        prefs.hubModeEnabled = false

        val coordinator = LanSyncCoordinator(
            db = db,
            prefs = prefs,
            deviceIdProvider = { "peer_2" },
            deviceNameProvider = { "Cashier2" },
            deviceIndexProvider = { 3 },
            onDeviceIndexAssigned = {},
            syncLogStore = logStore
        )

        val attempts = AtomicInteger(0)
        val retryScheduled = AtomicInteger(0)
        val peerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        try {
            val controller = LanPeerAutoSyncController(
                appContext = app,
                prefs = prefs,
                coordinator = coordinator,
                scope = peerScope,
                transportFactory = { _, _, _ ->
                    object : LanClientTransport {
                        override suspend fun send(request: LanRequest): LanResponse {
                            attempts.incrementAndGet()
                            return LanResponse.error(LanResponse.ERR_UNAUTHORIZED, "الجهاز غير مصرح له")
                        }
                    }
                },
                periodicIntervalMs = 600_000L,
                syncLogStore = logStore,
                delayFn = { ms ->
                    if (ms >= 600_000L) {
                        CompletableDeferred<Unit>().await()
                    } else {
                        retryScheduled.incrementAndGet()
                    }
                }
            )

            controller.startForeground()
            withTimeout(5_000L) {
                while (attempts.get() == 0 || coordinator.runtimeStatus.value.lastFailureReasonAr == null) {
                    kotlinx.coroutines.delay(15L)
                }
            }
            assertEquals(LanConnectionState.DISCONNECTED, coordinator.runtimeStatus.value.connectionState)
            assertEquals(0L, coordinator.runtimeStatus.value.nextRetryDelayMs)
            assertEquals(0, retryScheduled.get())
            assertTrue(logStore.getEntries().any { it.operation == "sync_stopped" })

            controller.stopForeground()
        } finally {
            peerScope.cancel()
        }
    }
}
