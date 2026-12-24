package com.example.cloud.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLHandshakeException

/**
 * اختبار حقيقي لمصافحة TLS المشفّرة وتثبيت بصمة الشهادة (Certificate Pinning)
 * باستخدام Conscrypt/JDK `SSLEngine` مباشرةً (يتحقق فعلياً من شهادة EC P-256 v3 وTrustManager
 * وتشفير البيانات بدون تقييد JDK 17+ العاكس على `InetAddress.holder()`).
 */
class LanTlsHandshakeJvmTest {

    @Test
    fun test_self_signed_ec_cert_is_valid_v3_non_ca() {
        val identity = LanTlsIdentity.generateInMemory("Matgari Hub Cert Test")
        val cert = identity.certificate
        assertEquals(3, cert.version)
        assertEquals(-1, cert.basicConstraints) // CA:FALSE
        assertEquals(64, identity.fingerprintSha256.length)
        cert.checkValidity()
        cert.verify(cert.publicKey)
    }

    @Test
    fun test_real_tls_handshake_accepts_pinned_fingerprint_and_rejects_mismatch() {
        val identity = LanTlsIdentity.generateInMemory("Matgari Loopback Hub")
        val serverCtx = identity.createServerSslContext()

        // 1) Valid pinned fingerprint completes full TLS handshake & encrypted data exchange
        val goodClientCtx = LanTlsIdentity.createPinnedClientSslContext(identity.fingerprintSha256)
        val serverEngine = serverCtx.createSSLEngine().apply { useClientMode = false }
        val clientEngine = goodClientCtx.createSSLEngine().apply { useClientMode = true }
        runHandshake(clientEngine, serverEngine)

        val secretMsg = "matgari_lan_encrypted_ping_متجري"
        val appSize = maxOf(clientEngine.session.applicationBufferSize, serverEngine.session.applicationBufferSize)
        val netSize = maxOf(clientEngine.session.packetBufferSize, serverEngine.session.packetBufferSize)

        val plainOut = ByteBuffer.wrap(secretMsg.toByteArray(Charsets.UTF_8))
        val wire = ByteBuffer.allocate(netSize)
        val wrapRes = clientEngine.wrap(plainOut, wire)
        assertEquals(SSLEngineResult.Status.OK, wrapRes.status)
        wire.flip()

        val plainIn = ByteBuffer.allocate(appSize)
        val unwrapRes = serverEngine.unwrap(wire, plainIn)
        assertEquals(SSLEngineResult.Status.OK, unwrapRes.status)
        plainIn.flip()
        val received = ByteArray(plainIn.remaining()).also { plainIn.get(it) }
        assertEquals(secretMsg, String(received, Charsets.UTF_8))

        // 2) Wrong fingerprint MUST fail TLS handshake with SSLHandshakeException
        val badClientCtx = LanTlsIdentity.createPinnedClientSslContext("a".repeat(64))
        val serverEngine2 = serverCtx.createSSLEngine().apply { useClientMode = false }
        val badClientEngine = badClientCtx.createSSLEngine().apply { useClientMode = true }
        try {
            runHandshake(badClientEngine, serverEngine2)
            fail("يجب رفض مصافحة TLS عند عدم تطابق بصمة الشهادة")
        } catch (e: SSLHandshakeException) {
            assertTrue(e.message.orEmpty().isNotBlank())
        }
    }

    @Test
    fun test_wire_framing_round_trip() {
        val baos = ByteArrayOutputStream()
        LanWireFraming.writeFrame(DataOutputStream(baos), "{\"cmd\":\"PING\",\"ar\":\"متجري\"}")
        val decoded = LanWireFraming.readFrame(DataInputStream(ByteArrayInputStream(baos.toByteArray())))
        assertEquals("{\"cmd\":\"PING\",\"ar\":\"متجري\"}", decoded)
    }

    private fun runHandshake(client: SSLEngine, server: SSLEngine) {
        val appBufSize = maxOf(client.session.applicationBufferSize, server.session.applicationBufferSize)
        val netBufSize = maxOf(client.session.packetBufferSize, server.session.packetBufferSize)
        val empty = ByteBuffer.allocate(0)
        val cApp = ByteBuffer.allocate(appBufSize)
        val sApp = ByteBuffer.allocate(appBufSize)
        var cToS = ByteBuffer.allocate(netBufSize)
        var sToC = ByteBuffer.allocate(netBufSize)

        client.beginHandshake()
        server.beginHandshake()

        var iterations = 0
        while (
            client.handshakeStatus != SSLEngineResult.HandshakeStatus.FINISHED &&
            client.handshakeStatus != SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING ||
            server.handshakeStatus != SSLEngineResult.HandshakeStatus.FINISHED &&
            server.handshakeStatus != SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING
        ) {
            if (++iterations > 100) fail("TLS handshake did not converge")

            // Client step
            when (client.handshakeStatus) {
                SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
                    cToS.clear()
                    client.wrap(empty, cToS)
                    cToS.flip()
                    if (cToS.hasRemaining()) {
                        var res = server.unwrap(cToS, sApp)
                        while (res.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_TASK) {
                            runDelegatedTasks(server)
                            res = server.unwrap(cToS, sApp)
                        }
                        while (cToS.hasRemaining() && server.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_UNWRAP) {
                            server.unwrap(cToS, sApp)
                            runDelegatedTasks(server)
                        }
                    }
                }
                SSLEngineResult.HandshakeStatus.NEED_TASK -> runDelegatedTasks(client)
                else -> Unit
            }

            // Server step
            when (server.handshakeStatus) {
                SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
                    sToC.clear()
                    server.wrap(empty, sToC)
                    sToC.flip()
                    if (sToC.hasRemaining()) {
                        client.unwrap(sToC, cApp)
                        runDelegatedTasks(client)
                        while (sToC.hasRemaining() && client.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_UNWRAP) {
                            client.unwrap(sToC, cApp)
                            runDelegatedTasks(client)
                        }
                    }
                }
                SSLEngineResult.HandshakeStatus.NEED_TASK -> runDelegatedTasks(server)
                else -> Unit
            }
        }
    }

    private fun runDelegatedTasks(engine: SSLEngine) {
        while (true) {
            val task = engine.delegatedTask ?: break
            task.run()
        }
    }
}
