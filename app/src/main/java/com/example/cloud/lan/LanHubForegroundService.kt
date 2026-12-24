package com.example.cloud.lan

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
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
    val errorAr: String? = null
)

/**
 * خدمة الواجهة الأمامية (Foreground Service — connectedDevice) لتشغيل خادم المزامنة المحلية
 * على جهاز المدير طوال يوم العمل بدون قيود مهلة dataSync.
 */
class LanHubForegroundService : Service() {

    private var tlsServer: LanTlsServer? = null
    private var nsdHelper: LanNsdHelper? = null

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

        startHubServer(app)
        return START_STICKY
    }

    private fun startHubServer(app: MatgariApp) {
        if (tlsServer?.isRunning == true) return
        try {
            val server = LanTlsServer(
                identity = app.lanTlsIdentity,
                coordinator = app.lanSyncCoordinator,
                preferredPort = app.lanSyncPrefs.hubPort
            )
            val boundPort = server.start()
            tlsServer = server
            app.lanSyncPrefs.hubModeEnabled = true

            val hostIp = LanTlsServer.findLocalLanIpv4()
            val nsd = LanNsdHelper(this)
            nsdHelper = nsd
            nsd.registerHub(
                hubDeviceId = app.deviceIdentity.deviceId,
                port = boundPort,
                onRegistered = { serviceName ->
                    _state.value = _state.value.copy(nsdServiceName = serviceName)
                }
            )

            _state.value = LanHubServiceState(
                isRunning = true,
                port = boundPort,
                hostIp = hostIp,
                errorAr = null
            )

            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val hostLabel = hostIp ?: "الواي فاي المحلي"
            nm?.notify(NOTIFICATION_ID, buildNotification("الجهاز الرئيسي يعمل على $hostLabel:$boundPort"))
        } catch (t: Throwable) {
            val msg = "تعذّر تشغيل خادم المزامنة المحلية: ${t.message ?: "خطأ غير معروف"}"
            _state.value = LanHubServiceState(isRunning = false, errorAr = msg)
            stopSelf()
        }
    }

    private fun stopHubAndSelf() {
        (application as? MatgariApp)?.lanSyncPrefs?.hubModeEnabled = false
        nsdHelper?.unregisterHub()
        nsdHelper = null
        tlsServer?.stop()
        tlsServer = null
        _state.value = LanHubServiceState(isRunning = false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        nsdHelper?.unregisterHub()
        nsdHelper = null
        tlsServer?.stop()
        tlsServer = null
        _state.value = LanHubServiceState(isRunning = false)
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "المزامنة المحلية (واي فاي)",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "إشعار استمرار عمل الجهاز الرئيسي لاستقبال مزامنة أجهزة المتجر على الواي فاي"
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.createNotificationChannel(channel)
        }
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
        private const val CHANNEL_ID = "matgari_lan_hub_channel"
        private const val NOTIFICATION_ID = 4108
        private const val ACTION_STOP = "com.example.cloud.lan.ACTION_STOP_HUB"

        private val _state = MutableStateFlow(LanHubServiceState())
        val state: StateFlow<LanHubServiceState> = _state.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, LanHubForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, LanHubForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
