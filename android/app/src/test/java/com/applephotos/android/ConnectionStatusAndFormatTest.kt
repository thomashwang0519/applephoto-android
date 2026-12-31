package com.applephotos.android

import com.applephotos.android.model.ConnectionPhase
import com.applephotos.android.model.ConnectionRoute
import com.applephotos.android.model.ConnectionStatus
import com.applephotos.android.model.LibraryChangeEvent
import com.applephotos.android.model.ServerStatusResponse
import com.applephotos.android.model.SyncResponse
import com.applephotos.android.ui.components.FormatUtils
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
