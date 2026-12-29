package com.example.cloud.lan

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.example.cloud.SyncLogStore
import java.util.concurrent.atomic.AtomicBoolean

data class DiscoveredLanHub(
    val serviceName: String,
    val host: String,
    val port: Int,
    val hubDeviceId: String?
)

/**
 * مساعد اكتشاف وإعلان خدمة المزامنة المحلية عبر NSD (`_matgari._tcp.`) مع MulticastLock.
 */
class LanNsdHelper(
    context: Context,
    private val syncLogStore: SyncLogStore? = null,
    private val onError: ((operation: String, errorCode: Int) -> Unit)? = null
) {
    private val appContext = context.applicationContext
    private val nsdManager: NsdManager? =
        appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var multicastLock: WifiManager.MulticastLock? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val isRegistered = AtomicBoolean(false)
    private val isDiscovering = AtomicBoolean(false)
    @Volatile
    private var lastRegisteredPort: Int = -1

    fun registerHub(
        hubDeviceId: String,
        port: Int,
        onRegistered: ((serviceName: String) -> Unit)? = null,
        onFailed: ((errorCode: Int) -> Unit)? = null
    ) {
        unregisterHub()
        val mgr = nsdManager ?: return
        acquireMulticastLock()

        val shortId = hubDeviceId.take(8)
        val info = NsdServiceInfo().apply {
            serviceName = "${LanSyncPrefs.NSD_SERVICE_NAME_PREFIX}$shortId"
            serviceType = LanSyncPrefs.NSD_SERVICE_TYPE
            setPort(port)
            setAttribute("hubId", hubDeviceId)
            setAttribute("v", "1")
        }

        lastRegisteredPort = port
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                isRegistered.set(true)
                onRegistered?.invoke(serviceInfo.serviceName)
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                isRegistered.set(false)
                recordNsdError("register_failed", "service=${serviceInfo.serviceName} port=$port errorCode=$errorCode", errorCode)
                onFailed?.invoke(errorCode)
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                isRegistered.set(false)
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                isRegistered.set(false)
                recordNsdError("unregister_failed", "service=${serviceInfo.serviceName} port=$port errorCode=$errorCode", errorCode)
            }
        }
        registrationListener = listener
        runCatching { mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { t ->
                recordNsdError(
                    "register_exception",
                    "port=$port type=${t::class.java.simpleName} msg=${t.message.orEmpty()}",
                    -1
                )
                onFailed?.invoke(-1)
            }
    }

    fun unregisterHub() {
        val mgr = nsdManager
        val listener = registrationListener
        registrationListener = null
        if (mgr != null && listener != null) {
            runCatching { mgr.unregisterService(listener) }
        }
        isRegistered.set(false)
        releaseMulticastLock()
    }

    fun startDiscovery(
        targetHubDeviceId: String? = null,
        onHubFound: (DiscoveredLanHub) -> Unit,
        onHubLost: ((serviceName: String) -> Unit)? = null
    ) {
        stopDiscovery()
        val mgr = nsdManager ?: return
        acquireMulticastLock()

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                isDiscovering.set(true)
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("_matgari._tcp")) return
                if (!serviceInfo.serviceName.startsWith(LanSyncPrefs.NSD_SERVICE_NAME_PREFIX)) return
                resolveService(mgr, serviceInfo, targetHubDeviceId, onHubFound)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                onHubLost?.invoke(serviceInfo.serviceName)
            }

            override fun onDiscoveryStopped(serviceType: String) {
                isDiscovering.set(false)
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                isDiscovering.set(false)
                recordNsdError("start_discovery_failed", "type=$serviceType errorCode=$errorCode", errorCode)
                runCatching { mgr.stopServiceDiscovery(this) }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                isDiscovering.set(false)
                recordNsdError("stop_discovery_failed", "type=$serviceType errorCode=$errorCode", errorCode)
            }
        }
        discoveryListener = listener
        runCatching {
            mgr.discoverServices(LanSyncPrefs.NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { t ->
            recordNsdError(
                "start_discovery_exception",
                "type=${t::class.java.simpleName} msg=${t.message.orEmpty()}",
                -1
            )
        }
    }

    private fun resolveService(
        mgr: NsdManager,
        serviceInfo: NsdServiceInfo,
        targetHubDeviceId: String?,
        onHubFound: (DiscoveredLanHub) -> Unit
    ) {
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                recordNsdError(
                    "resolve_failed",
                    "service=${info.serviceName} port=${info.port} errorCode=$errorCode",
                    errorCode
                )
            }
            override fun onServiceResolved(info: NsdServiceInfo) {
                val hostAddr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    info.hostAddresses.firstOrNull { !it.isLoopbackAddress }?.hostAddress
                } else {
                    @Suppress("DEPRECATION")
                    info.host?.hostAddress
                } ?: return
                val hubId = info.attributes["hubId"]?.toString(Charsets.UTF_8)
                if (!targetHubDeviceId.isNullOrBlank() && hubId != null && hubId != targetHubDeviceId) {
                    return
                }
                onHubFound(
                    DiscoveredLanHub(
                        serviceName = info.serviceName,
                        host = hostAddr,
                        port = info.port,
                        hubDeviceId = hubId
                    )
                )
            }
        }
        runCatching {
            @Suppress("DEPRECATION")
            mgr.resolveService(serviceInfo, resolveListener)
        }
    }

    fun stopDiscovery() {
        val mgr = nsdManager
        val listener = discoveryListener
        discoveryListener = null
        if (mgr != null && listener != null) {
            runCatching { mgr.stopServiceDiscovery(listener) }
        }
        isDiscovering.set(false)
        releaseMulticastLock()
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        val lock = wifiManager?.createMulticastLock("matgari_lan_nsd")?.apply {
            setReferenceCounted(false)
        }
        multicastLock = lock
        runCatching { lock?.acquire() }
    }

    private fun releaseMulticastLock() {
        if (!isRegistered.get() && !isDiscovering.get()) {
            runCatching {
                if (multicastLock?.isHeld == true) multicastLock?.release()
            }
            multicastLock = null
        }
    }

    private fun recordNsdError(operation: String, detail: String, errorCode: Int) {
        syncLogStore?.append("lan_nsd", operation, detail)
        onError?.invoke(operation, errorCode)
    }
}
