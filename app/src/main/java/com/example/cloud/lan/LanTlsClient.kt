package com.example.cloud.lan

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocket

/**
 * عميل TLS مثبّت البصمة (Certificate Pinning) يتصل بالجهاز الرئيسي (Hub).
 * يرفض أي شهادة لا تطابق بصمة SHA-256 المحفوظة أثناء الربط بـ QR.
 */
class LanTlsClient(
    private val host: String,
    private val port: Int,
    private val pinnedFingerprintSha256: String,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS
) : LanClientTransport {

    private val sslContext = LanTlsIdentity.createPinnedClientSslContext(pinnedFingerprintSha256)

    @Throws(IOException::class)
    override suspend fun send(request: LanRequest): LanResponse = withContext(Dispatchers.IO) {
        val rawSocket = sslContext.socketFactory.createSocket() as SSLSocket
        try {
            rawSocket.soTimeout = readTimeoutMs
            rawSocket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            rawSocket.startHandshake()

            val output = DataOutputStream(BufferedOutputStream(rawSocket.outputStream))
            val input = DataInputStream(BufferedInputStream(rawSocket.inputStream))

            LanWireFraming.writeFrame(output, request.toJson())
            val rawResp = LanWireFraming.readFrame(input)
            LanResponse.fromJson(rawResp)
                ?: throw IOException("Invalid JSON response from LAN Hub")
        } finally {
            runCatching { rawSocket.close() }
        }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 5_000
        const val DEFAULT_READ_TIMEOUT_MS = 20_000
    }
}
