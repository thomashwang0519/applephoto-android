package com.applephotos.android.data.network

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedTrustManager

object CertificatePinVerifier {

    fun normalizeFingerprint(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = raw
            .trim()
            .lowercase()
            .replace(":", "")
            .replace(" ", "")
        return if (cleaned.length == 64 && cleaned.all { it in '0'..'9' || it in 'a'..'f' }) {
            cleaned
        } else {
            ""
        }
    }

    fun sha256Hex(encodedCertificate: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(encodedCertificate)
        val sb = StringBuilder(64)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_DIGITS[v ushr 4])
            sb.append(HEX_DIGITS[v and 0x0F])
        }
        return sb.toString()
    }

    fun sha256Hex(certificate: X509Certificate): String = sha256Hex(certificate.encoded)

    fun constantTimeMatches(expectedFingerprint: String?, actualFingerprint: String?): Boolean {
        val cleanExpected = normalizeFingerprint(expectedFingerprint)
        val cleanActual = normalizeFingerprint(actualFingerprint)
        if (cleanExpected.isEmpty() || cleanActual.isEmpty()) return false
        return MessageDigest.isEqual(
            cleanExpected.toByteArray(Charsets.US_ASCII),
            cleanActual.toByteArray(Charsets.US_ASCII)
        )
    }

    fun validateLeafCertificate(chain: Array<out X509Certificate>?): X509Certificate {
        if (chain.isNullOrEmpty()) {
            throw CertificateException("서버 TLS 인증서 체인이 비어 있습니다.")
        }
        val leaf = chain[0]
        leaf.checkValidity()
        if (chain.size == 1) {
            try {
                leaf.verify(leaf.publicKey)
            } catch (e: Exception) {
                throw CertificateException("유효하지 않은 자체 서명 서버 인증서입니다.", e)
            }
        }
        return leaf
    }

    private val HEX_DIGITS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )
}

/**
 * Strict SHA-256 certificate-fingerprint-pinning TrustManager used for all authenticated
 * traffic (API, SSE, Coil images, ExoPlayer video/Live Photo streams, uploads, route probes).
 * Never falls back to system CAs or TOFU.
 */
class PinnedFingerprintTrustManager(
    private val expectedFingerprintProvider: () -> String
) : X509ExtendedTrustManager() {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Client certificates are not used.")
    }

    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        socket: Socket?
    ) {
        throw CertificateException("Client certificates are not used.")
    }

    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        engine: SSLEngine?
    ) {
        throw CertificateException("Client certificates are not used.")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        verifyPinnedServer(chain)
    }

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        socket: Socket?
    ) {
        verifyPinnedServer(chain)
    }

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        engine: SSLEngine?
    ) {
        verifyPinnedServer(chain)
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun verifyPinnedServer(chain: Array<out X509Certificate>?) {
        val leaf = CertificatePinVerifier.validateLeafCertificate(chain)
        val expected = CertificatePinVerifier.normalizeFingerprint(expectedFingerprintProvider())
        if (expected.isEmpty()) {
            throw CertificateException("저장된 맥 서버 보안 인증서 지문이 없습니다. 다시 페어링해 주세요.")
        }
        val actual = CertificatePinVerifier.sha256Hex(leaf)
        if (!CertificatePinVerifier.constantTimeMatches(expected, actual)) {
            throw CertificateException("맥 서버 TLS 인증서 지문이 일치하지 않아 연결을 차단했습니다.")
        }
    }
}

/**
 * Isolated TrustManager used ONLY during a one-time `/api/pair` request (before any Bearer token exists).
 * - When `expectedFingerprint` is provided (QR code scan or Bonjour TXT `fp`), strictly enforces that pin.
 * - When `expectedFingerprint` is absent (manual IP / remote Tailscale IP + 6-digit PIN), validates the
 *   self-signed X.509 certificate and captures its SHA-256 fingerprint so it is permanently pinned on success.
 */
private class PairingHandshakeTrustManager(
    private val expectedFingerprint: String?,
    private val capturedFingerprint: AtomicReference<String>
) : X509ExtendedTrustManager() {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Client certificates are not used.")
    }

    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        socket: Socket?
    ) {
        throw CertificateException("Client certificates are not used.")
    }

    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        engine: SSLEngine?
    ) {
        throw CertificateException("Client certificates are not used.")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        verifyAndCapture(chain)
    }

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        socket: Socket?
    ) {
        verifyAndCapture(chain)
    }

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        engine: SSLEngine?
    ) {
        verifyAndCapture(chain)
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun verifyAndCapture(chain: Array<out X509Certificate>?) {
        val leaf = CertificatePinVerifier.validateLeafCertificate(chain)
        val actual = CertificatePinVerifier.sha256Hex(leaf)
        val cleanExpected = CertificatePinVerifier.normalizeFingerprint(expectedFingerprint)
        if (cleanExpected.isNotEmpty() && !CertificatePinVerifier.constantTimeMatches(cleanExpected, actual)) {
            throw CertificateException("QR 또는 로컬 탐색의 인증서 지문과 서버 TLS 인증서가 일치하지 않습니다.")
        }
        capturedFingerprint.set(actual)
    }
}

fun OkHttpClient.Builder.applyPinnedServerTls(
    expectedFingerprintProvider: () -> String
): OkHttpClient.Builder {
    val trustManager = PinnedFingerprintTrustManager(expectedFingerprintProvider)
    val sslContext = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
    }
    val verifier = HostnameVerifier { hostname, session ->
        if (hostname.isNullOrBlank()) return@HostnameVerifier false
        val expected = CertificatePinVerifier.normalizeFingerprint(expectedFingerprintProvider())
        if (expected.isEmpty()) return@HostnameVerifier false
        val peerLeaf = runCatching {
            session.peerCertificates.firstOrNull() as? X509Certificate
        }.getOrNull() ?: return@HostnameVerifier false
        val actual = CertificatePinVerifier.sha256Hex(peerLeaf)
        CertificatePinVerifier.constantTimeMatches(expected, actual)
    }
    return this
        .sslSocketFactory(sslContext.socketFactory, trustManager)
        .hostnameVerifier(verifier)
        .protocols(listOf(Protocol.HTTP_1_1))
}

fun buildIsolatedPairingOkHttpClient(
    expectedFingerprint: String?,
    capturedFingerprint: AtomicReference<String>
): OkHttpClient {
    val trustManager = PairingHandshakeTrustManager(expectedFingerprint, capturedFingerprint)
    val sslContext = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
    }
    val cleanExpected = CertificatePinVerifier.normalizeFingerprint(expectedFingerprint)
    val verifier = HostnameVerifier { hostname, session ->
        if (hostname.isNullOrBlank()) return@HostnameVerifier false
        val peerLeaf = runCatching {
            session.peerCertificates.firstOrNull() as? X509Certificate
        }.getOrNull() ?: return@HostnameVerifier false
        val actual = CertificatePinVerifier.sha256Hex(peerLeaf)
        if (cleanExpected.isNotEmpty() && !CertificatePinVerifier.constantTimeMatches(cleanExpected, actual)) {
            return@HostnameVerifier false
        }
        val captured = capturedFingerprint.get()
        captured.isNotEmpty() && CertificatePinVerifier.constantTimeMatches(captured, actual)
    }
    return OkHttpClient.Builder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .connectTimeout(4_000, TimeUnit.MILLISECONDS)
        .readTimeout(10_000, TimeUnit.MILLISECONDS)
        .writeTimeout(10_000, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .sslSocketFactory(sslContext.socketFactory, trustManager)
        .hostnameVerifier(verifier)
        .protocols(listOf(Protocol.HTTP_1_1))
        .build()
}
