package com.example.cloud.lan

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * إدارة هوية TLS للجهاز الرئيسي (Hub) وتثبيت البصمة (Certificate Pinning) للأجهزة الفرعية.
 * يستخدم زوج مفاتيح EC P-256 وشهادة X.509 v3 ذاتية التوقيع تُبنى بـ DER/ASN.1 قياسي
 * بدون أي مكتبات خارجية، وتُحفظ محلياً في ملف PKCS12 داخل filesDir.
 */
class LanTlsIdentity(
    private val keyPair: KeyPair,
    val certificate: X509Certificate
) {
    val fingerprintSha256: String = certificateFingerprintSha256(certificate)

    fun createServerSslContext(): SSLContext {
        val password = CharArray(0)
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            load(null, password)
            setKeyEntry(KEY_ALIAS, keyPair.private, password, arrayOf(certificate))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, password)
        }
        return SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, SecureRandom())
        }
    }

    companion object {
        private const val KEYSTORE_FILE_NAME = "lan_hub_tls.p12"
        private const val PREFS_NAME = "matgari_lan_tls_internal_prefs"
        private const val KEY_STORE_PASSWORD = "keystore_password_b64"
        private const val KEY_ALIAS = "matgari_lan_hub"
        private const val CERT_NOT_BEFORE_OFFSET_MS = 365L * 24L * 60L * 60L * 1000L
        private const val CERT_VALIDITY_YEARS_MS = 10L * 365L * 24L * 60L * 60L * 1000L
        private val secureRandom = SecureRandom()

        fun loadOrCreate(context: Context, commonName: String = "Matgari LAN Hub"): LanTlsIdentity {
            val appCtx = context.applicationContext
            val file = File(appCtx.filesDir, KEYSTORE_FILE_NAME)
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existingPassB64 = prefs.getString(KEY_STORE_PASSWORD, null)
            if (file.exists() && !existingPassB64.isNullOrBlank()) {
                val loaded = runCatching {
                    val pass = String(android.util.Base64.decode(existingPassB64, android.util.Base64.NO_WRAP), Charsets.UTF_8).toCharArray()
                    val ks = KeyStore.getInstance("PKCS12")
                    file.inputStream().use { ks.load(it, pass) }
                    val priv = ks.getKey(KEY_ALIAS, pass) as? PrivateKey
                    val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate
                    if (priv != null && cert != null) {
                        LanTlsIdentity(KeyPair(cert.publicKey, priv), cert)
                    } else {
                        null
                    }
                }.getOrNull()
                if (loaded != null) return loaded
            }

            val created = generateInMemory(commonName)
            val passBytes = ByteArray(24).also { secureRandom.nextBytes(it) }
            val passStr = android.util.Base64.encodeToString(passBytes, android.util.Base64.NO_WRAP)
            val passChars = passStr.toCharArray()
            val ks = KeyStore.getInstance("PKCS12").apply {
                load(null, passChars)
                setKeyEntry(KEY_ALIAS, created.keyPair.private, passChars, arrayOf(created.certificate))
            }
            file.outputStream().use { ks.store(it, passChars) }
            prefs.edit().putString(KEY_STORE_PASSWORD, passStr).apply()
            return created
        }

        fun generateInMemory(commonName: String = "Matgari LAN Hub"): LanTlsIdentity {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
            val keyPair = kpg.generateKeyPair()
            val cert = buildSelfSignedCertificate(keyPair, commonName)
            return LanTlsIdentity(keyPair, cert)
        }

        fun certificateFingerprintSha256(cert: X509Certificate): String {
            return sha256Hex(cert.encoded)
        }

        fun createPinnedClientSslContext(expectedFingerprintSha256: String): SSLContext {
            val normalizedExpected = normalizeFingerprint(expectedFingerprintSha256)
            require(normalizedExpected.length == 64) { "Invalid SHA-256 certificate fingerprint" }
            val trustManager = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    throw CertificateException("Client certificates are not trusted here")
                }

                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    if (chain.isNullOrEmpty()) {
                        throw CertificateException("Server presented empty certificate chain")
                    }
                    val leaf = chain[0]
                    leaf.checkValidity()
                    val actual = certificateFingerprintSha256(leaf)
                    if (!constantTimeEquals(actual, normalizedExpected)) {
                        throw CertificateException("TLS certificate fingerprint mismatch")
                    }
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            return SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
            }
        }

        fun normalizeFingerprint(fp: String): String {
            return fp.trim().replace(":", "").lowercase(Locale.ROOT)
        }

        fun formatFingerprintShort(fp: String): String {
            val clean = normalizeFingerprint(fp).uppercase(Locale.ROOT)
            if (clean.length < 16) return clean
            return clean.take(16).chunked(4).joinToString(":") + "…"
        }

        fun generateSecureToken(byteCount: Int = 24): String {
            val buf = ByteArray(byteCount)
            secureRandom.nextBytes(buf)
            return buf.joinToString("") { "%02x".format(it) }
        }

        fun generatePairingCode(byteCount: Int = 12): String {
            val buf = ByteArray(byteCount)
            secureRandom.nextBytes(buf)
            return buf.joinToString("") { "%02x".format(it) }
        }

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

        fun constantTimeEquals(a: String, b: String): Boolean {
            val ab = a.toByteArray(Charsets.UTF_8)
            val bb = b.toByteArray(Charsets.UTF_8)
            return MessageDigest.isEqual(ab, bb)
        }

        // --- Minimal RFC 5280 DER Encoder for self-signed X.509 v3 ECDSA-SHA256 cert ---

        private fun buildSelfSignedCertificate(keyPair: KeyPair, commonName: String): X509Certificate {
            val nowMs = System.currentTimeMillis()
            val notBefore = Date(nowMs - CERT_NOT_BEFORE_OFFSET_MS)
            val notAfter = Date(nowMs + CERT_VALIDITY_YEARS_MS)

            val serialBytes = ByteArray(16).also { secureRandom.nextBytes(it) }
            val serial = BigInteger(1, serialBytes)

            // OID 1.2.840.10045.4.3.2 (ecdsa-with-SHA256), no NULL parameter per RFC 5758
            val sigAlgId = derSequence(derOid(intArrayOf(1, 2, 840, 10045, 4, 3, 2)))

            // Subject / Issuer DN: CN=<commonName>
            val cnRdn = derSet(
                derSequence(
                    derOid(intArrayOf(2, 5, 4, 3)),
                    derUtf8String(commonName.ifBlank { "Matgari LAN Hub" })
                )
            )
            val name = derSequence(cnRdn)

            val validity = derSequence(
                derGeneralizedTime(notBefore),
                derGeneralizedTime(notAfter)
            )

            // Extensions: BasicConstraints (CA:FALSE, critical), KeyUsage (digitalSignature, critical)
            val basicConstraints = derSequence(
                derOid(intArrayOf(2, 5, 29, 19)),
                derBoolean(true),
                derOctetString(derSequence())
            )
            val keyUsage = derSequence(
                derOid(intArrayOf(2, 5, 29, 15)),
                derBoolean(true),
                derOctetString(derBitString(byteArrayOf(0x80.toByte()), unusedBits = 7))
            )
            val extensions = derContextExplicit(3, derSequence(basicConstraints, keyUsage))

            val version = derContextExplicit(0, derInteger(BigInteger.valueOf(2))) // v3

            val tbsCert = derSequence(
                version,
                derInteger(serial),
                sigAlgId,
                name,
                validity,
                name,
                keyPair.public.encoded,
                extensions
            )

            val signature = Signature.getInstance("SHA256withECDSA").apply {
                initSign(keyPair.private, secureRandom)
                update(tbsCert)
            }.sign()

            val fullCertDer = derSequence(
                tbsCert,
                sigAlgId,
                derBitString(signature, unusedBits = 0)
            )

            val cf = CertificateFactory.getInstance("X.509")
            return cf.generateCertificate(ByteArrayInputStream(fullCertDer)) as X509Certificate
        }

        private fun derTag(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(content.size + 6)
            out.write(tag)
            writeDerLength(out, content.size)
            out.write(content)
            return out.toByteArray()
        }

        private fun writeDerLength(out: ByteArrayOutputStream, len: Int) {
            if (len < 128) {
                out.write(len)
            } else {
                var tmp = len
                val buf = ByteArray(4)
                var count = 0
                while (tmp > 0) {
                    buf[count++] = (tmp and 0xFF).toByte()
                    tmp = tmp ushr 8
                }
                out.write(0x80 or count)
                for (i in count - 1 downTo 0) {
                    out.write(buf[i].toInt())
                }
            }
        }

        private fun derSequence(vararg parts: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            for (p in parts) out.write(p)
            return derTag(0x30, out.toByteArray())
        }

        private fun derSet(vararg parts: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            for (p in parts) out.write(p)
            return derTag(0x31, out.toByteArray())
        }

        private fun derContextExplicit(tagNumber: Int, content: ByteArray): ByteArray =
            derTag(0xA0 or tagNumber, content)

        private fun derBoolean(value: Boolean): ByteArray =
            derTag(0x01, byteArrayOf(if (value) 0xFF.toByte() else 0x00))

        private fun derInteger(value: BigInteger): ByteArray =
            derTag(0x02, value.toByteArray())

        private fun derBitString(bytes: ByteArray, unusedBits: Int): ByteArray {
            val content = ByteArray(bytes.size + 1)
            content[0] = unusedBits.toByte()
            System.arraycopy(bytes, 0, content, 1, bytes.size)
            return derTag(0x03, content)
        }

        private fun derOctetString(bytes: ByteArray): ByteArray = derTag(0x04, bytes)

        private fun derUtf8String(value: String): ByteArray =
            derTag(0x0C, value.toByteArray(Charsets.UTF_8))

        private fun derGeneralizedTime(date: Date): ByteArray {
            val sdf = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            return derTag(0x18, sdf.format(date).toByteArray(Charsets.US_ASCII))
        }

        private fun derOid(arcs: IntArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(arcs[0] * 40 + arcs[1])
            for (i in 2 until arcs.size) {
                var v = arcs[i]
                if (v == 0) {
                    out.write(0)
                } else {
                    val buf = ByteArray(5)
                    var n = 0
                    while (v > 0) {
                        buf[n++] = (v and 0x7F).toByte()
                        v = v ushr 7
                    }
                    for (j in n - 1 downTo 0) {
                        val b = buf[j].toInt() and 0x7F
                        out.write(if (j > 0) (b or 0x80) else b)
                    }
                }
            }
            return derTag(0x06, out.toByteArray())
        }
    }
}
