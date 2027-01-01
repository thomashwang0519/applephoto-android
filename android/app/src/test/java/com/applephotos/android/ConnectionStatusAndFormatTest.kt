package com.applephotos.android

import com.applephotos.android.data.network.CertificatePinVerifier
import com.applephotos.android.data.network.PinnedFingerprintTrustManager
import com.applephotos.android.model.ConnectionPhase
import com.applephotos.android.model.ConnectionRoute
import com.applephotos.android.model.ConnectionStatus
import com.applephotos.android.model.LibraryChangeEvent
import com.applephotos.android.model.QRPairingPayload
import com.applephotos.android.model.ServerStatusResponse
import com.applephotos.android.model.SyncResponse
import com.applephotos.android.ui.components.FormatUtils
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64

class ConnectionStatusAndFormatTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    @Test
    fun `connection status labels and online state reflect live sync phases accurately`() {
        val liveLan = ConnectionStatus(
            phase = ConnectionPhase.CONNECTED,
            route = ConnectionRoute.LAN,
            isLiveStreamConnected = true
        )
        assertTrue(liveLan.isOnline)
        assertEquals("로컬 Wi-Fi · 실시간", liveLan.shortStatusLabel)

        val syncingWhileConnected = liveLan.copy(isSyncing = true, phase = ConnectionPhase.SYNCING)
        assertTrue(syncingWhileConnected.isOnline)
        assertEquals("동기화 중", syncingWhileConnected.shortStatusLabel)

        val authExpired = ConnectionStatus(phase = ConnectionPhase.AUTH_EXPIRED)
        assertFalse(authExpired.isOnline)
        assertEquals("재페어링 필요", authExpired.shortStatusLabel)

        val reconnecting = ConnectionStatus(phase = ConnectionPhase.RECONNECTING, reconnectAttempt = 2)
        assertFalse(reconnecting.isOnline)
        assertEquals("재연결 중", reconnecting.shortStatusLabel)
    }

    @Test
    fun `relative time formatter produces crisp Korean labels`() {
        val now = 1_735_000_000_000L
        assertEquals("기록 없음", FormatUtils.formatRelativeTime(0L, now))
        assertEquals("방금 전", FormatUtils.formatRelativeTime(now - 5_000L, now))
        assertEquals("25초 전", FormatUtils.formatRelativeTime(now - 25_000L, now))
        assertEquals("3분 전", FormatUtils.formatRelativeTime(now - 180_000L, now))
    }

    @Test
    fun `status and SSE change event payloads round-trip cleanly`() {
        val status = ServerStatusResponse(
            serverName = "MyMac",
            libraryId = "lib-abc",
            photosAuthorized = true,
            lanHost = "192.168.0.20",
            tailscaleHost = "100.88.1.5",
            port = 8765,
            libraryVersion = 7L,
            assetCount = 340,
            serverTimeMs = 1_735_000_000_000L,
            activeLiveClients = 1
        )
        val decoded = json.decodeFromString<ServerStatusResponse>(json.encodeToString(status))
        assertEquals(status, decoded)

        val event = json.decodeFromString<LibraryChangeEvent>(
            """{"version":8,"timestampMs":1735000001000,"reason":"libraryChanged"}"""
        )
        assertEquals(8L, event.version)
        assertEquals(event.reason, "libraryChanged")
    }

    @Test
    fun `paged and legacy SyncResponse JSON payloads deserialize seamlessly`() {
        val paged = json.decodeFromString<SyncResponse>(
            """{"fullSync":true,"upserted":[],"deletedIds":[],"nextSyncToken":"","hasMore":true,"nextOffset":2500,"totalCount":28822}"""
        )
        assertTrue(paged.fullSync)
        assertTrue(paged.hasMore)
        assertEquals(2500, paged.nextOffset)
        assertEquals(28822, paged.totalCount)

        val legacy = json.decodeFromString<SyncResponse>(
            """{"fullSync":false,"upserted":[],"deletedIds":[],"nextSyncToken":"tok_abc"}"""
        )
        assertFalse(legacy.fullSync)
        assertFalse(legacy.hasMore)
        assertEquals(null, legacy.nextOffset)
        assertEquals("tok_abc", legacy.nextSyncToken)
    }

    @Test
    fun `certificate fingerprint normalization and QR payload pinning fields validate strictly`() {
        val rawUpperColons = "27:9E:68:A7:EF:0C:59:1F:1A:62:C7:B8:72:23:BD:24:84:85:DF:D6:F9:66:E2:34:CF:04:AE:8F:3D:42:39:AC"
        val normalized = CertificatePinVerifier.normalizeFingerprint(rawUpperColons)
        assertEquals("279e68a7ef0c591f1a62c7b87223bd248485dfd6f966e234cf04ae8f3d4239ac", normalized)
        assertTrue(CertificatePinVerifier.constantTimeMatches(rawUpperColons, normalized))
        assertEquals("", CertificatePinVerifier.normalizeFingerprint("not-a-valid-sha256"))
        assertFalse(CertificatePinVerifier.constantTimeMatches(normalized, "0".repeat(64)))

        val qr = json.decodeFromString<QRPairingPayload>(
            """{"name":"My Mac","host":"192.168.0.15","tailscaleHost":"100.88.1.4","port":8765,"pin":"482910","certFingerprint":"$normalized"}"""
        )
        assertEquals(normalized, qr.certFingerprint)

        // Empty chain or missing pin must always throw CertificateException
        val unpinnedTm = PinnedFingerprintTrustManager { "" }
        assertThrows(CertificateException::class.java) {
            unpinnedTm.checkServerTrusted(emptyArray(), "ECDHE_ECDSA")
        }

        // Cross-platform test: real X.509 v3 ECDSA P-256 certificate generated by Mac TLSIdentityManager
        val certDer = Base64.getDecoder().decode(
            "MIIBgzCCASmgAwIBAgIQTeIbDRbI9YNFqwJ22BHggzAKBggqhkjOPQQDAjAaMRgwFgYDVQQDDA9NYWNQaG90b3NTZXJ2ZXIwHhcNMjYxMjMwMTE1MTIyWhcNMzYxMjI4MTE1MTIyWjAaMRgwFgYDVQQDDA9NYWNQaG90b3NTZXJ2ZXIwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAASMeSPlh+pf3jrw6utblXeBYc9uvLfIguzF8SKd9PR0HR9rrhr7/N9HW+bA28z9xDzLY9665V1oP++Gt+MmpDOZo1EwTzAMBgNVHRMBAf8EAjAAMA4GA1UdDwEB/wQEAwIHgDATBgNVHSUEDDAKBggrBgEFBQcDATAaBgNVHREEEzARgg9tYWNwaG90b3MubG9jYWwwCgYIKoZIzj0EAwIDSAAwRQIgXGpUjSzviJx1oFFK2q4WhN7c4jMPHbd1W2XRPAByudYCIQDOLut5ifuVOr8PKD2E7EsdffUmkSug8ZQD0kLofEK5Cg=="
        )
        val expectedMacFp = "55a56e715ae7983932e9c3b564e88ec7a6a888f44d07f45cd902a911927c405c"
        val x509 = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        assertEquals(expectedMacFp, CertificatePinVerifier.sha256Hex(x509))

        // Matching pinned fingerprint succeeds
        val matchingTm = PinnedFingerprintTrustManager { expectedMacFp }
        matchingTm.checkServerTrusted(arrayOf(x509), "ECDHE_ECDSA")

        // Different pinned fingerprint strictly rejects (MITM blocked)
        val mismatchTm = PinnedFingerprintTrustManager { "f".repeat(64) }
        assertThrows(CertificateException::class.java) {
            mismatchTm.checkServerTrusted(arrayOf(x509), "ECDHE_ECDSA")
        }
    }
}
