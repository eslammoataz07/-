package com.example

import android.accounts.Account
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * اختبارات الجزء 1: إصلاح إشعار «أعد ربط حساب جوجل» المتكرر:
 * - فشل واحد عابر أو فشل مصادقة واحد لا يُصدر إشعاراً
 * - 3 حالات فشل مصادقة متتالية تُصدر إشعاراً واحداً فقط على قناة IMPORTANCE_LOW مع FLAG_ONLY_ALERT_ONCE ورابط شاشة المزامنة
 * - عدم تكرار الإشعار خلال 24 ساعة ثم السماح به بعد انقضاء 24 ساعة (بساعة قابلة للحقن)
 * - نجاح المزامنة يُلغي الإشعار ويصفّر عدّاد الفشل المتتالي
 * - التجديد الصامت يستخدم الحساب المحفوظ، وعند HTTP 401 يُمسح الرمز وتُجرى محاولة تجديد صامتة واحدة قبل ReauthRequired
 * - تسجيل السبب النظيف في SyncLogStore دون تسريب أي رموز وصول
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GoogleReauthNotificationTest {

    private lateinit var app: MatgariApp
    private lateinit var db: AppDatabase
    private lateinit var transport: InMemoryDriveSyncTransport
    private lateinit var keyStore: SyncKeyStore
    private lateinit var prefs: CloudSyncPrefs
    private lateinit var logStore: SyncLogStore
    private lateinit var notificationManager: NotificationManager

    private var currentTimeMs = 1_750_000_000_000L
    private val storeId = "store_reauth_test"
    private val syncPassword = "ReauthTestPassword#2026"

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(CloudSyncPrefs.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("ks_reauth_test", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("matgari_google_identity_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("matgari_drive_token_enc", Context.MODE_PRIVATE).edit().clear().commit()

        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        transport = InMemoryDriveSyncTransport()
        keyStore = SyncKeyStore(app, "ks_reauth_test")
        prefs = CloudSyncPrefs(app).apply { clear() }
        logStore = SyncLogStore(prefs = null)
        notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancelAll()
    }

    @After
    fun tearDown() {
        notificationManager.cancelAll()
        db.close()
    }

    private suspend fun createLinkedManager(
        driveAuth: DriveAuthProvider,
        customTransport: DriveSyncTransport = transport
    ): CloudSyncManager {
        val identity = FakeIdentityProvider(configured = true).apply {
            setIdentityForTest(CloudIdentity(storeId, "owner@store.com"))
        }
        val engine = SyncEngine(
            db = db,
            transport = customTransport,
            keyStore = keyStore,
            deviceIdProvider = { "dev_reauth_1" },
            deviceNameProvider = { "جهاز اختبار" },
            logStore = logStore
        )
        val manager = CloudSyncManager(
            appContext = app,
            identityProvider = identity,
            driveAuthProvider = driveAuth,
            deviceIdentity = DeviceIdentity(app),
            prefs = prefs,
            keyStore = keyStore,
            syncEngine = engine,
            logStore = logStore,
            clock = { currentTimeMs }
        )
        manager.createStoreWithPassword("متجر الاختبار", syncPassword).getOrThrow()
        return manager
    }

    @Test
    fun singleTransientOrAuthFailure_doesNotEmitNotification() = runBlocking {
        val fakeAuth = FakeDriveAuthProvider(initialToken = "valid_token_1")
        val manager = createLinkedManager(fakeAuth)
        val shadowNm = Shadows.shadowOf(notificationManager)

        // 1) خطأ شبكة عابر لا يزيد عدّاد فشل المصادقة ولا يصدر إشعاراً
        fakeAuth.clearAccessToken()
        fakeAuth.nextAuthorizeOverride = DriveAuthResult.Error("NETWORK_ERROR", "لا يوجد اتصال")
        val netRes = manager.syncNow(manual = false, allowInteractiveAuth = false)
        assertTrue(netRes.isFailure)
        assertEquals(0, prefs.consecutiveAuthFailures)
        assertNull(shadowNm.getNotification(CloudSyncManager.SYNC_REAUTH_NOTIFICATION_ID))

        // 2) فشل مصادقة واحد (1) وفشلان متتاليان (2) لا يُصدران إشعاراً
        fakeAuth.forceReauthRequired = true
        fakeAuth.reauthReasonCode = "HAS_RESOLUTION"

        assertTrue(manager.syncNow(manual = false, allowInteractiveAuth = false).isFailure)
        assertEquals(1, prefs.consecutiveAuthFailures)
        assertTrue(manager.state.value.needsGoogleReauth)
        assertNull(shadowNm.getNotification(CloudSyncManager.SYNC_REAUTH_NOTIFICATION_ID))

        assertTrue(manager.syncNow(manual = false, allowInteractiveAuth = false).isFailure)
        assertEquals(2, prefs.consecutiveAuthFailures)
        assertNull(shadowNm.getNotification(CloudSyncManager.SYNC_REAUTH_NOTIFICATION_ID))
    }

    @Test
    fun threeConsecutiveAuthFailures_emitsSingleLowImportanceNotification_andThrottles24Hours() = runBlocking {
        val fakeAuth = FakeDriveAuthProvider(initialToken = "valid_token_1")
        val manager = createLinkedManager(fakeAuth)
        val shadowNm = Shadows.shadowOf(notificationManager)

        fakeAuth.forceReauthRequired = true
        fakeAuth.reauthReasonCode = "HAS_RESOLUTION"

        // الفشل 1 و 2: لا إشعار
        manager.syncNow(manual = false, allowInteractiveAuth = false)
        manager.syncNow(manual = false, allowInteractiveAuth = false)
        assertNull(shadowNm.getNotification(CloudSyncManager.SYNC_REAUTH_NOTIFICATION_ID))

        // الفشل 3: يصدر إشعار واحد على قناة IMPORTANCE_LOW
        manager.syncNow(manual = false, allowInteractiveAuth = false)
        assertEquals(3, prefs.consecutiveAuthFailures)
        val notif = shadowNm.getNotification(CloudSyncManager.SYNC_REAUTH_NOTIFICATION_ID)
        assertNotNull("يجب إصدار إشعار بعد 3 إخفاقات متتالية", notif)
        assertEquals(CloudSyncManager.SYNC_NOTIFICATION_CHANNEL_ID, notif!!.channelId)
        assertTrue(
            "يجب تفعيل FLAG_ONLY_ALERT_ONCE",
            (notif.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0
        )
        assertTrue(
            "يجب تفعيل FLAG_AUTO_CANCEL",
            (notif.flags and Notification.FLAG_AUTO_CANCEL) != 0
        )
        val channel = notificationManager.getNotificationChannel(CloudSyncManager.SYNC_NOTIFICATION_CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel!!.importance)

        // التحقق من أن الضغط يفتح شاشة المزامنة
        val pendingShadow = Shadows.shadowOf(notif.contentIntent)
        val savedIntent = pendingShadow.savedIntent
        assertEquals(
            CloudSyncManager.EXTRA_OPEN_SCREEN_CLOUD_SYNC,
            savedIntent.getStringExtra(CloudSyncManager.EXTRA_OPEN_SCREEN)
        )
        val firstNotifiedAt = prefs.lastReauthNotificationMillis
        assertEquals(currentTimeMs, firstNotifiedAt)

        // مسح الإشعار محاكاةً لتجاهل المستخدم، ثم الفشل 4 بعد 12 ساعة -> لا يجب إعادة الإرسال خلال 24 ساعة
        notificationManager.cancel(CloudSyncManager.SYNC_REAUTH_NOTIFICATION_ID)
        currentTimeMs += 12L * 60L * 60L * 1000L
        manager.syncNow(manual = false, allowInteractiveAuth = false)
        assertEquals(4, prefs.consecutiveAuthFailures)
        assertNull(
            "ممنوع تكرار الإشعار قبل مرور 24 ساعة",
            shadowNm.getNotification(CloudSyncManager.SYNC_REAUTH_NOTIFICATION_ID)
        )
        assertEquals(firstNotifiedAt, prefs.lastReauthNotificationMillis)

        // بعد 23 ساعة و59 دقيقة -> ما زال محظوراً
        currentTimeMs = firstNotifiedAt + CloudSyncManager.REAUTH_NOTIFY_COOLDOWN_MS - 60_000L
        manager.syncNow(manual = false, allowInteractiveAuth = false)
        assertNull(shadowNm.getNotification(CloudSyncManager.SYNC_REAUTH_NOTIFICATION_ID))

        // بعد 24 ساعة + ثانية -> يُسمح بإرسال إشعار جديد
        currentTimeMs = firstNotifiedAt + CloudSyncManager.REAUTH_NOTIFY_COOLDOWN_MS + 1_000L
        manager.syncNow(manual = false, allowInteractiveAuth = false)
        assertNotNull(
            "بعد مرور 24 ساعة يُسمح بإصدار تذكير جديد",
            shadowNm.getNotification(CloudSyncManager.SYNC_REAUTH_NOTIFICATION_ID)
        )
        assertEquals(currentTimeMs, prefs.lastReauthNotificationMillis)
    }

    @Test
    fun successfulSync_cancelsReauthNotification_andResetsCounter() = runBlocking {
        val fakeAuth = FakeDriveAuthProvider(initialToken = "valid_token_1")
        val manager = createLinkedManager(fakeAuth)
        val shadowNm = Shadows.shadowOf(notificationManager)

        fakeAuth.forceReauthRequired = true
        repeat(3) { manager.syncNow(manual = false, allowInteractiveAuth = false) }
        assertNotNull(shadowNm.getNotification(CloudSyncManager.SYNC_REAUTH_NOTIFICATION_ID))
        assertEquals(3, prefs.consecutiveAuthFailures)
        assertTrue(manager.state.value.needsGoogleReauth)

        // استعادة التفويض ونجاح المزامنة
        fakeAuth.forceReauthRequired = false
        fakeAuth.saveAccessToken("fresh_token_2")
        val okRes = manager.syncNow(manual = false, allowInteractiveAuth = false)
        assertTrue("يجب نجاح المزامنة: ${okRes.exceptionOrNull()}", okRes.isSuccess)
        assertEquals(0, prefs.consecutiveAuthFailures)
        assertFalse(prefs.needsGoogleReauth)
        assertFalse(manager.state.value.needsGoogleReauth)
        assertNull(
            "يجب إلغاء إشعار إعادة الربط تلقائياً فور نجاح المزامنة",
            shadowNm.getNotification(CloudSyncManager.SYNC_REAUTH_NOTIFICATION_ID)
        )
    }

    @Test
    fun http401_triggersOneSilentRefreshAndRetry_succeedsWithoutReauthFailure() = runBlocking {
        val expiredToken = "expired_tok_secret_123"
        val freshToken = "fresh_tok_secret_456"
        val tokenAwareTransport = object : DriveSyncTransport by transport {
            var rejectedOnce = false
            override suspend fun listFiles(
                accessToken: String,
                namePrefix: String?,
                pageToken: String?
            ): DriveSyncFileListPage {
                if (accessToken == expiredToken) {
                    rejectedOnce = true
                    throw IllegalStateException("DRIVE_HTTP_401: Unauthorized")
                }
                return transport.listFiles(accessToken, namePrefix, pageToken)
            }
            override suspend fun listChanges(accessToken: String, pageToken: String): DriveSyncChangesPage {
                if (accessToken == expiredToken) {
                    rejectedOnce = true
                    throw IllegalStateException("DRIVE_HTTP_401: Unauthorized")
                }
                return transport.listChanges(accessToken, pageToken)
            }
        }

        val fakeAuth = FakeDriveAuthProvider(initialToken = "bootstrap_ok_token")
        val manager = createLinkedManager(fakeAuth, tokenAwareTransport)

        // نضع الرمز المنتهي في الكاش ثم نجهز الرمز الجديد للتجديد الصامت
        fakeAuth.saveAccessToken(expiredToken)
        fakeAuth.authorizeQueue.addLast(DriveAuthResult.Authorized(freshToken))

        val res = manager.syncNow(manual = false, allowInteractiveAuth = false)
        assertTrue("المحاولة الثانية بعد التجديد الصامت يجب أن تنجح: ${res.exceptionOrNull()}", res.isSuccess)
        assertTrue("يجب أن يكون الخادم رفض الرمز القديم بـ 401 أولاً", tokenAwareTransport.rejectedOnce)
        assertEquals(1, fakeAuth.invalidateCalls)
        assertEquals(expiredToken, fakeAuth.lastInvalidatedToken)
        assertEquals(0, prefs.consecutiveAuthFailures)
        assertFalse(manager.state.value.needsGoogleReauth)

        // التأكد أن سجل المزامنة لم يُسرّب أي رمز وصول
        val allLogText = logStore.getEntries().joinToString("\n") { "${it.operation}:${it.result}" }
        assertFalse("ممنوع تسريب الرمز القديم في السجل", allLogText.contains(expiredToken))
        assertFalse("ممنوع تسريب الرمز الجديد في السجل", allLogText.contains(freshToken))
    }

    @Test
    fun http401AfterSilentRetry_recordsCleanReasonWithoutLeakingSecrets() = runBlocking {
        val always401Transport = object : DriveSyncTransport by transport {
            var fail401 = false
            override suspend fun listFiles(
                accessToken: String,
                namePrefix: String?,
                pageToken: String?
            ): DriveSyncFileListPage {
                if (fail401) throw IllegalStateException("DRIVE_HTTP_401: Unauthorized")
                return transport.listFiles(accessToken, namePrefix, pageToken)
            }
            override suspend fun listChanges(accessToken: String, pageToken: String): DriveSyncChangesPage {
                if (fail401) throw IllegalStateException("DRIVE_HTTP_401: Unauthorized")
                return transport.listChanges(accessToken, pageToken)
            }
        }

        val fakeAuth = FakeDriveAuthProvider(initialToken = "tok_initial_secret")
        val manager = createLinkedManager(fakeAuth, always401Transport)
        always401Transport.fail401 = true
        fakeAuth.authorizeQueue.addLast(DriveAuthResult.Authorized("tok_refreshed_still_401"))

        val res = manager.syncNow(manual = false, allowInteractiveAuth = false)
        assertTrue(res.isFailure)
        assertEquals("HTTP_401_AFTER_RETRY", prefs.lastAuthFailureCode)
        assertEquals("HTTP_401_AFTER_RETRY", manager.state.value.lastAuthFailureCode)
        assertEquals(1, prefs.consecutiveAuthFailures)
        assertEquals(2, fakeAuth.invalidateCalls)

        val logText = logStore.getEntries().joinToString("\n") { "${it.table}:${it.operation}:${it.result}" }
        assertTrue(logText.contains("HTTP_401_AFTER_RETRY"))
        assertFalse(logText.contains("tok_initial_secret"))
        assertFalse(logText.contains("tok_refreshed_still_401"))
    }

    @Test
    fun googleDriveAuthProvider_usesPersistedAccountForSilentRefresh_andReportsNoSavedAccountCleanly() = runBlocking {
        var capturedAccount: Account? = null
        var capturedScope: String? = null
        var invalidatedToken: String? = null

        // 1) بدون حساب محفوظ -> يعيد NO_SAVED_ACCOUNT مباشرة في الخلفية
        val noAccountProvider = GoogleDriveAuthProvider(
            appContext = app,
            accountEmailProvider = { null },
            clock = { currentTimeMs }
        )
        val noAccountRes = noAccountProvider.authorizeDriveAppData(allowInteractiveResolution = false)
        assertTrue(noAccountRes is DriveAuthResult.ReauthRequired)
        assertEquals("NO_SAVED_ACCOUNT", (noAccountRes as DriveAuthResult.ReauthRequired).reasonCode)

        // 2) بوجود حساب محفوظ -> يمرر الحساب المحفوظ (com.google) مباشرة إلى مسار التجديد الصامت
        val withAccountProvider = GoogleDriveAuthProvider(
            appContext = app,
            accountEmailProvider = { "merchant.owner@gmail.com" },
            clock = { currentTimeMs },
            directTokenFetcher = { account, scope ->
                capturedAccount = account
                capturedScope = scope
                "silent_refreshed_token_xyz"
            },
            directTokenInvalidator = { tok -> invalidatedToken = tok }
        )
        val authRes = withAccountProvider.authorizeDriveAppData(allowInteractiveResolution = false)
        assertTrue("يجب نجاح التجديد الصامت باستخدام الحساب المحفوظ", authRes is DriveAuthResult.Authorized)
        assertEquals("silent_refreshed_token_xyz", (authRes as DriveAuthResult.Authorized).accessToken)
        assertEquals(Account("merchant.owner@gmail.com", GoogleIdentityProvider.GOOGLE_ACCOUNT_TYPE), capturedAccount)
        assertEquals("oauth2:${CloudIdentity.DRIVE_APPDATA_SCOPE}", capturedScope)

        // 3) خطأ شبكة عابر أثناء التجديد الصامت -> DriveAuthResult.Error وليس ReauthRequired
        withAccountProvider.invalidateAccessToken("silent_refreshed_token_xyz")
        assertEquals("silent_refreshed_token_xyz", invalidatedToken)
        assertNull(withAccountProvider.getCachedAccessToken())

        val networkErrorProvider = GoogleDriveAuthProvider(
            appContext = app,
            accountEmailProvider = { "merchant.owner@gmail.com" },
            clock = { currentTimeMs },
            directTokenFetcher = { _, _ -> throw IOException("Temporary network drop") }
        )
        val netRes = networkErrorProvider.authorizeDriveAppData(allowInteractiveResolution = false)
        assertTrue("خطأ الشبكة العابر يجب ألا يُعامل كـ ReauthRequired", netRes is DriveAuthResult.Error)
        assertEquals("NETWORK_ERROR", (netRes as DriveAuthResult.Error).code)
    }
}
