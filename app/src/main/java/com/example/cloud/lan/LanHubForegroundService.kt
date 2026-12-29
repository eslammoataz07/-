package com.example.cloud.lan

import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.MatgariApp
import com.example.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LanHubServiceState(
    val isRunning: Boolean = false,
    val port: Int = -1,
    val hostIp: String? = null,
    val nsdServiceName: String? = null,
    val errorAr: String? = null,
    val wakeLockHeld: Boolean = false,
    val wifiLockHeld: Boolean = false,
    val nsdReRegisterCount: Int = 0
)

/**
 * خدمة الواجهة الأمامية (Foreground Service — connectedDevice) لتشغيل خادم المزامنة المحلية
 * على جهاز المدير طوال يوم العمل مع الاحتفاظ بـ WakeLock وWifiLock وإعادة تسجيل NSD عند تغيّر الشبكة.
 */
class LanHubForegroundService : Service() {

    private var tlsServer: LanTlsServer? = null
    private var nsdHelper: LanNsdHelper? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var lastKnownHostIp: String? = null

    @Volatile
    private var sawNetworkLost: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopHubAndSelf()
            return START_NOT_STICKY
        }

        val app = application as? MatgariApp
        if (app == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification("جارٍ تشغيل المزامنة المحلية…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }

        cancelStartRequiredNotification(this)
        startHubServer(app)
        return START_STICKY
    }

    private fun startHubServer(app: MatgariApp) {
        if (tlsServer?.isRunning == true) {
            acquireLocks()
            registerNetworkCallback(app)
            return
        }
        try {
            acquireLocks()
            val server = LanTlsServer(
                identity = app.lanTlsIdentity,
                coordinator = app.lanSyncCoordinator,
                preferredPort = app.lanSyncPrefs.hubPort,
                onClientSocketError = { remoteIp, remotePort, error ->
                    val errorType = error::class.java.simpleName.ifBlank { "Exception" }
                    app.syncLogStore.append(
                        table = "lan_hub",
                        operation = "client_error",
                        result = "ip=${remoteIp ?: "unknown"} port=$remotePort errorType=$errorType msg=${error.message.orEmpty()}"
                    )
                }
            )
            val boundPort = server.start()
            tlsServer = server
            app.lanSyncPrefs.hubModeEnabled = true

            val hostIp = resolveHostIp()
            lastKnownHostIp = hostIp
            val nsd = LanNsdHelper(this, syncLogStore = app.syncLogStore)
            nsdHelper = nsd
            registerNsdHub(app, nsd, boundPort, isReRegister = false)

            _state.value = LanHubServiceState(
                isRunning = true,
                port = boundPort,
                hostIp = hostIp,
                errorAr = null,
                wakeLockHeld = wakeLock?.isHeld == true,
                wifiLockHeld = wifiLock?.isHeld == true,
                nsdReRegisterCount = 0
            )

            updateOngoingNotification(hostIp, boundPort)
            registerNetworkCallback(app)
            app.syncLogStore.append(
                table = "lan_hub",
                operation = "hub_started",
                result = "ip=${hostIp ?: "unknown"} port=$boundPort wakeLock=${wakeLock?.isHeld == true} wifiLock=${wifiLock?.isHeld == true}"
            )
        } catch (t: Throwable) {
            val errorType = t::class.java.simpleName.ifBlank { "Throwable" }
            val msg = "تعذّر تشغيل خادم المزامنة المحلية: ${t.message ?: "خطأ غير معروف"}"
            app.syncLogStore.append(
                table = "lan_hub",
                operation = "hub_start_failed",
                result = "errorType=$errorType msg=${t.message.orEmpty()}"
            )
            releaseLocks()
            unregisterNetworkCallback()
            _state.value = LanHubServiceState(isRunning = false, errorAr = msg)
            stopSelf()
        }
    }

    private fun registerNsdHub(
        app: MatgariApp,
        nsd: LanNsdHelper,
        port: Int,
        isReRegister: Boolean
    ) {
        if (isReRegister) {
            onNsdReRegisteredForTest?.invoke(lastKnownHostIp, port)
        }
        nsd.registerHub(
            hubDeviceId = app.deviceIdentity.deviceId,
            port = port,
            onRegistered = { serviceName ->
                _state.value = _state.value.copy(nsdServiceName = serviceName)
            },
            onFailed = { errorCode ->
                app.syncLogStore.append(
                    table = "lan_hub",
                    operation = "nsd_register_failed",
                    result = "ip=${lastKnownHostIp ?: "unknown"} port=$port errorCode=$errorCode"
                )
            }
        )
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        runCatching {
            if (wakeLock?.isHeld != true) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null) {
                    val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                    wakeLock = wl
                }
            }
        }
        runCatching {
            if (wifiLock?.isHeld != true) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                if (wm != null) {
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    val wfl = wm.createWifiLock(mode, WIFI_LOCK_TAG).apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                    wifiLock = wfl
                }
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
        runCatching {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        }
        wifiLock = null
    }

    private fun registerNetworkCallback(app: MatgariApp) {
        if (networkCallback != null) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    handleNetworkChange(app, reason = "network_available", forceReRegister = sawNetworkLost)
                    sawNetworkLost = false
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    handleNetworkChange(app, reason = "link_properties_changed", forceReRegister = false)
                }

                override fun onLost(network: Network) {
                    sawNetworkLost = true
                    app.syncLogStore.append(
                        table = "lan_hub",
                        operation = "network_lost",
                        result = "ip=${lastKnownHostIp ?: "unknown"} port=${tlsServer?.boundPort ?: -1}"
                    )
                }
            }
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
    }

    internal fun handleNetworkChange(
        app: MatgariApp,
        reason: String,
        forceReRegister: Boolean = false
    ) {
        if (!_state.value.isRunning && !app.lanSyncPrefs.hubModeEnabled) return
        val server = tlsServer
        if (server == null || !server.isRunning) {
            app.syncLogStore.append(
                table = "lan_hub",
                operation = "server_restart_on_network",
                result = "reason=$reason"
            )
            startHubServer(app)
            return
        }

        val currentIp = resolveHostIp()
        val ipChanged = currentIp != lastKnownHostIp
        if (!ipChanged && !forceReRegister) return

        val previousIp = lastKnownHostIp
        lastKnownHostIp = currentIp
        val port = server.boundPort
        val nsd = nsdHelper ?: LanNsdHelper(this, syncLogStore = app.syncLogStore).also { nsdHelper = it }
        registerNsdHub(app, nsd, port, isReRegister = true)
        updateOngoingNotification(currentIp, port)
        _state.value = _state.value.copy(
            hostIp = currentIp,
            port = port,
            wakeLockHeld = wakeLock?.isHeld == true,
            wifiLockHeld = wifiLock?.isHeld == true,
            nsdReRegisterCount = _state.value.nsdReRegisterCount + 1
        )
        app.syncLogStore.append(
            table = "lan_hub",
            operation = "network_changed",
            result = "reason=$reason oldIp=${previousIp ?: "none"} newIp=${currentIp ?: "none"} port=$port"
        )
    }

    private fun resolveHostIp(): String? =
        testHostIpProvider?.invoke() ?: LanTlsServer.findLocalLanIpv4()

    private fun updateOngoingNotification(hostIp: String?, boundPort: Int) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val hostLabel = hostIp ?: "الواي فاي المحلي"
        nm?.notify(NOTIFICATION_ID, buildNotification("الجهاز الرئيسي يعمل على $hostLabel:$boundPort"))
    }

    private fun stopHubAndSelf() {
        (application as? MatgariApp)?.lanSyncPrefs?.hubModeEnabled = false
        unregisterNetworkCallback()
        nsdHelper?.unregisterHub()
        nsdHelper = null
        tlsServer?.stop()
        tlsServer = null
        releaseLocks()
        lastKnownHostIp = null
        sawNetworkLost = false
        _state.value = LanHubServiceState(
            isRunning = false,
            wakeLockHeld = false,
            wifiLockHeld = false
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        unregisterNetworkCallback()
        nsdHelper?.unregisterHub()
        nsdHelper = null
        tlsServer?.stop()
        tlsServer = null
        releaseLocks()
        _state.value = LanHubServiceState(
            isRunning = false,
            wakeLockHeld = false,
            wifiLockHeld = false
        )
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        createNotificationChannel(this)
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = Intent(this, LanHubForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("متجري — الجهاز الرئيسي للمزامنة")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, "إيقاف", stopPending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "matgari_lan_hub_channel"
        const val NOTIFICATION_ID = 4108
        const val START_REQUIRED_NOTIFICATION_ID = 4109
        private const val ACTION_STOP = "com.example.cloud.lan.ACTION_STOP_HUB"
        private const val WAKE_LOCK_TAG = "matgari:lan_hub_cpu"
        private const val WIFI_LOCK_TAG = "matgari:lan_hub_wifi"

        private val _state = MutableStateFlow(LanHubServiceState())
        val state: StateFlow<LanHubServiceState> = _state.asStateFlow()

        internal var testHostIpProvider: (() -> String?)? = null
        internal var onNsdReRegisteredForTest: ((hostIp: String?, port: Int) -> Unit)? = null

        fun start(context: Context) {
            val intent = Intent(context, LanHubForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /**
         * يحاول تشغيل الخدمة بأمان ويلتقط قيود التشغيل في الخلفية على Android 12+.
         * يعيد `true` إذا نجح طلب التشغيل أو `false` إذا منعه النظام.
         */
        fun startSafe(context: Context): Boolean = startSafeWith(context) { intent ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        internal fun startSafeWith(context: Context, starter: (Intent) -> Unit): Boolean {
            val intent = Intent(context, LanHubForegroundService::class.java)
            return try {
                starter(intent)
                true
            } catch (t: Throwable) {
                val isRestricted = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    t is ForegroundServiceStartNotAllowedException) ||
                    t is IllegalStateException ||
                    t is SecurityException
                if (!isRestricted) {
                    (context.applicationContext as? MatgariApp)?.syncLogStore?.append(
                        table = "lan_hub",
                        operation = "start_failed",
                        result = "errorType=${t::class.java.simpleName} msg=${t.message.orEmpty()}"
                    )
                } else {
                    (context.applicationContext as? MatgariApp)?.syncLogStore?.append(
                        table = "lan_hub",
                        operation = "start_restricted",
                        result = "errorType=${t::class.java.simpleName} msg=${t.message.orEmpty()}"
                    )
                }
                false
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, LanHubForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }

        fun postStartRequiredNotification(context: Context) {
            createNotificationChannel(context)
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                2,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("متجري — يلزم تشغيل المزامنة المحلية")
                .setContentText("أُعيد تشغيل الهاتف. اضغط لفتح التطبيق وتشغيل الجهاز الرئيسي للمزامنة.")
                .setAutoCancel(true)
                .setContentIntent(openPending)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(START_REQUIRED_NOTIFICATION_ID, notif)
        }

        fun cancelStartRequiredNotification(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(START_REQUIRED_NOTIFICATION_ID)
        }

        fun createNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "المزامنة المحلية (واي فاي)",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "إشعار استمرار عمل الجهاز الرئيسي لاستقبال مزامنة أجهزة المتجر على الواي فاي"
                }
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.createNotificationChannel(channel)
            }
        }

        fun isBatteryOptimizationIgnored(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
            return pm.isIgnoringBatteryOptimizations(context.packageName)
        }

        @SuppressLint("BatteryLife")
        fun createBatteryOptimizationIntent(context: Context): Intent {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }
    }
}
