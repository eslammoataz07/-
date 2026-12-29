package com.example.cloud.lan

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * خادم TLS محلي يعمل على الجهاز الرئيسي (Hub).
 * يقبل الطلبات المؤطرة بطول 4 بايت ويمررها إلى [LanSyncCoordinator.handleHubRequest].
 */
class LanTlsServer(
    private val identity: LanTlsIdentity,
    private val coordinator: LanSyncCoordinator,
    private val preferredPort: Int = LanSyncPrefs.DEFAULT_PORT,
    private val socketTimeoutMs: Int = DEFAULT_SOCKET_TIMEOUT_MS,
    private val onClientError: ((Throwable) -> Unit)? = null,
    private val onClientSocketError: ((remoteIp: String?, remotePort: Int, Throwable) -> Unit)? = null
) {
    private var serverSocket: SSLServerSocket? = null
    private var scope: CoroutineScope? = null
    private var acceptJob: Job? = null

    @Volatile
    var boundPort: Int = -1
        private set

    val isRunning: Boolean
        get() = serverSocket?.let { !it.isClosed } == true

    fun start(): Int {
        if (isRunning) return boundPort

        val sslCtx = identity.createServerSslContext()
        val factory = sslCtx.serverSocketFactory
        val ss = try {
            factory.createServerSocket(preferredPort) as SSLServerSocket
        } catch (_: Exception) {
            // Fallback to an ephemeral port if preferred port is occupied
            factory.createServerSocket(0) as SSLServerSocket
        }
        ss.reuseAddress = true
        ss.needClientAuth = false // App-level per-device token + TLS pinning authenticates peers
        serverSocket = ss
        boundPort = ss.localPort

        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = serverScope
        acceptJob = serverScope.launch {
            while (isActive && !ss.isClosed) {
                val client = try {
                    ss.accept() as SSLSocket
                } catch (e: Exception) {
                    if (ss.isClosed) {
                        break
                    } else {
                        onClientSocketError?.invoke(null, boundPort, e)
                        onClientError?.invoke(e)
                        continue
                    }
                }
                serverScope.launch {
                    handleClient(client)
                }
            }
        }
        return boundPort
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = -1
        scope?.cancel()
        scope = null
    }

    private suspend fun handleClient(socket: SSLSocket) {
        try {
            socket.soTimeout = socketTimeoutMs
            socket.startHandshake()
            val input = DataInputStream(BufferedInputStream(socket.inputStream))
            val output = DataOutputStream(BufferedOutputStream(socket.outputStream))
            val rawRequest = LanWireFraming.readFrame(input)
            val request = LanRequest.fromJson(rawRequest)
            val response = if (request == null) {
                LanResponse.error(LanResponse.ERR_BAD_REQUEST, "طلب مزامنة غير صالح")
            } else {
                coordinator.handleHubRequest(request)
            }
            LanWireFraming.writeFrame(output, response.toJson())
        } catch (e: Exception) {
            onClientSocketError?.invoke(socket.inetAddress?.hostAddress, socket.port, e)
            onClientError?.invoke(e)
        } finally {
            runCatching { socket.close() }
        }
    }

    companion object {
        const val DEFAULT_SOCKET_TIMEOUT_MS = 20_000

        /**
         * يعيد عنوان IPv4 المحلي للواي فاي / الشبكة المحلية إن وجد.
         */
        fun findLocalLanIpv4(): String? {
            return runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
                var fallback: String? = null
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val name = iface.name.lowercase()
                    for (addr in iface.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("eth")) {
                                return@runCatching ip
                            }
                            if (fallback == null) fallback = ip
                        }
                    }
                }
                fallback
            }.getOrNull()
        }
    }
}
