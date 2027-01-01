package com.applephotos.android.data.network

import android.content.ContentResolver
import android.net.Uri
import android.os.SystemClock
import com.applephotos.android.data.local.SettingsStore
import com.applephotos.android.model.AlbumItemsMutationRequest
import com.applephotos.android.model.AlbumsResponse
import com.applephotos.android.model.AssetExifResponse
import com.applephotos.android.model.ConnectionRoute
import com.applephotos.android.model.CreateAlbumRequest
import com.applephotos.android.model.CreateAlbumResponse
import com.applephotos.android.model.DeleteMutationRequest
import com.applephotos.android.model.DiscoveredServer
import com.applephotos.android.model.FavoriteMutationRequest
import com.applephotos.android.model.LibraryChangeEvent
import com.applephotos.android.model.MutationResultResponse
import com.applephotos.android.model.PairRequest
import com.applephotos.android.model.PairResponse
import com.applephotos.android.model.SearchResponse
import com.applephotos.android.model.SearchSuggestionsResponse
import com.applephotos.android.model.ServerInfoResponse
import com.applephotos.android.model.ServerStatusResponse
import com.applephotos.android.model.SyncResponse
import com.applephotos.android.model.UploadResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLPeerUnverifiedException

class ApiHttpException(
    val statusCode: Int,
    override val message: String
) : IOException(message)

data class RouteProbeResult(
    val route: ConnectionRoute,
    val host: String,
    val port: Int,
    val latencyMs: Long,
    val status: ServerStatusResponse
)

data class VerifiedPairResult(
    val response: PairResponse,
    val pinnedCertFingerprint: String
)

class PhotosApiClient(private val settingsStore: SettingsStore) {

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val octetMediaType = "application/octet-stream".toMediaType()

    /**
     * Runtime-verified reachable host (LAN or Tailscale) without overwriting the user's saved `preferTailscale` preference.
     * Automatically heals back to LAN when returning to home Wi-Fi.
     */
    @Volatile
    private var verifiedActiveHost: String? = null

    fun clearVerifiedHost() {
        verifiedActiveHost = null
    }

    fun currentEffectiveHost(): String {
        val s = settingsStore.settings.value
        return verifiedActiveHost?.takeIf { it.isNotBlank() } ?: s.activeHost
    }

    private fun buildAuthAndRoutingInterceptor(): okhttp3.Interceptor = okhttp3.Interceptor { chain ->
        val original = chain.request()
        val s = settingsStore.settings.value
        val pinHost = original.header(HEADER_PIN_HOST) != null

        val builder = original.newBuilder().removeHeader(HEADER_PIN_HOST)

        if (s.bearerToken.isNotBlank() &&
            s.hasPinnedCertificate &&
            original.url.isHttps &&
            original.header("Authorization") == null
        ) {
            builder.header("Authorization", "Bearer ${s.bearerToken}")
        }

        // For media URLs cached by Compose/Coil/Media3, transparently reroute stale LAN/Tailscale host to effective host
        val effectiveHost = currentEffectiveHost()
        if (!pinHost && effectiveHost.isNotBlank() && original.url.encodedPath.startsWith("/api/media/")) {
            val reqHost = original.url.host
            val knownHosts = setOf(s.lanHost, s.tailscaleHost).filter { it.isNotBlank() }
            if (reqHost in knownHosts && reqHost != effectiveHost) {
                val rerouted = original.url.newBuilder()
                    .host(effectiveHost)
                    .port(s.port)
                    .build()
                builder.url(rerouted)
            }
        }

        chain.proceed(builder.build())
    }

    private val mediaDispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 16
    }

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(mediaDispatcher)
        .connectTimeout(4000, TimeUnit.MILLISECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .applyPinnedServerTls { settingsStore.settings.value.certFingerprint }
        .addInterceptor(buildAuthAndRoutingInterceptor())
        .build()

    private val probeClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .writeTimeout(3500, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .applyPinnedServerTls { settingsStore.settings.value.certFingerprint }
        .addInterceptor(buildAuthAndRoutingInterceptor())
        .build()

    private val sseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5000, TimeUnit.MILLISECONDS)
        .readTimeout(35, TimeUnit.SECONDS) // Matches server 15s SSE heartbeat to detect dropped sockets fast
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .applyPinnedServerTls { settingsStore.settings.value.certFingerprint }
        .addInterceptor(buildAuthAndRoutingInterceptor())
        .build()

    fun baseUrl(hostOverride: String? = null, portOverride: Int? = null): String {
        val s = settingsStore.settings.value
        val host = hostOverride ?: currentEffectiveHost()
        val port = portOverride ?: s.port
        val formattedHost = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
        return "https://$formattedHost:$port"
    }

    fun thumbUrl(serverId: String, widthPx: Int = 480): String =
        "${baseUrl()}/api/media/thumb?id=${encodeParam(serverId)}&w=$widthPx"

    fun fullImageUrl(serverId: String, download: Boolean = false): String =
        "${baseUrl()}/api/media/full?id=${encodeParam(serverId)}&download=${if (download) "1" else "0"}"

    fun liveVideoUrl(serverId: String): String =
        "${baseUrl()}/api/media/live?id=${encodeParam(serverId)}"

    fun videoStreamUrl(serverId: String): String =
        "${baseUrl()}/api/media/video?id=${encodeParam(serverId)}"

    suspend fun checkServerInfo(host: String, port: Int): ServerInfoResponse = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl(host, port)}/api/info")
            .header(HEADER_PIN_HOST, "1")
            .get()
            .build()
        executeJson(req, probeClient)
    }

    suspend fun checkServerStatus(host: String, port: Int): Pair<ServerStatusResponse, Long> =
        withContext(Dispatchers.IO) {
            val started = SystemClock.elapsedRealtime()
            val req = Request.Builder()
                .url("${baseUrl(host, port)}/api/status")
                .header(HEADER_PIN_HOST, "1")
                .get()
                .build()
            val resp: ServerStatusResponse = executeJson(req, probeClient)
            val latency = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
            resp to latency
        }

    /**
     * Probes configured LAN, Bonjour-discovered LAN, and Tailscale routes concurrently
     * and returns the fastest healthy route (preferring LAN when both are reachable unless user prefers Tailscale).
     */
    suspend fun probeBestRoute(discoveredServers: List<DiscoveredServer> = emptyList()): RouteProbeResult =
        withContext(Dispatchers.IO) {
            val s = settingsStore.settings.value
            data class Candidate(val route: ConnectionRoute, val host: String, val port: Int, val fromBonjour: Boolean)

            val candidates = LinkedHashMap<String, Candidate>()
            fun addCandidate(route: ConnectionRoute, host: String, port: Int, fromBonjour: Boolean = false) {
                val clean = host.trim()
                if (clean.isBlank()) return
                val key = "$clean:$port"
                if (key !in candidates) {
                    candidates[key] = Candidate(route, clean, port, fromBonjour)
                }
            }

            if (s.lanHost.isNotBlank()) addCandidate(ConnectionRoute.LAN, s.lanHost, s.port)
            if (s.tailscaleHost.isNotBlank()) addCandidate(ConnectionRoute.TAILSCALE, s.tailscaleHost, s.port)

            // Include Bonjour-discovered servers (prioritizing same serverName) to auto-heal DHCP IP changes
            val matchingBonjour = discoveredServers.filter {
                s.serverName.isBlank() || it.name.equals(s.serverName, ignoreCase = true)
            }
            for (srv in matchingBonjour) {
                addCandidate(ConnectionRoute.LAN, srv.host, srv.port, fromBonjour = true)
            }
            if (matchingBonjour.isEmpty()) {
                for (srv in discoveredServers) {
                    addCandidate(ConnectionRoute.LAN, srv.host, srv.port, fromBonjour = true)
                }
            }

            if (candidates.isEmpty()) {
                throw IOException("설정된 맥 서버 주소가 없습니다.")
            }

            val outcomes = coroutineScope {
                candidates.values.map { cand ->
                    async {
                        runCatching {
                            val (status, latency) = checkServerStatus(cand.host, cand.port)
                            // If discovered via Bonjour and we know our libraryId, ensure it's the same Mac library
                            if (cand.fromBonjour && s.libraryId.isNotBlank() &&
                                status.libraryId.isNotBlank() && status.libraryId != s.libraryId
                            ) {
                                throw IOException("다른 Mac 사진 보관함입니다.")
                            }
                            RouteProbeResult(
                                route = cand.route,
                                host = cand.host,
                                port = cand.port,
                                latencyMs = latency,
                                status = status
                            )
                        }
                    }
                }.awaitAll()
            }

            val successes = outcomes.mapNotNull { it.getOrNull() }
            if (successes.isNotEmpty()) {
                val preferredRoute = if (s.preferTailscale) ConnectionRoute.TAILSCALE else ConnectionRoute.LAN
                val chosen = successes.firstOrNull { it.route == preferredRoute }
                    ?: successes.minBy { it.latencyMs }

                // Auto-heal saved LAN/Tailscale metadata from server response without overwriting user's preferTailscale setting
                settingsStore.syncServerMetadata(
                    serverName = chosen.status.serverName,
                    libraryId = chosen.status.libraryId,
                    lanHost = if (chosen.route == ConnectionRoute.LAN) chosen.host else chosen.status.lanHost,
                    tailscaleHost = chosen.status.tailscaleHost
                )
                verifiedActiveHost = chosen.host
                return@withContext chosen
            }

            // Surface explicit auth/permission errors over generic network timeouts
            val failures = outcomes.mapNotNull { it.exceptionOrNull() }
            val authErr = failures.filterIsInstance<ApiHttpException>()
                .firstOrNull { it.statusCode == 401 || it.statusCode == 403 }
            if (authErr != null) throw authErr

            throw failures.firstOrNull() ?: IOException("맥 서버에 연결할 수 없습니다.")
        }

    /**
     * Opens a long-lived Server-Sent Events stream (`/api/events`) to receive instant
     * macOS PhotoKit library change notifications. Suspends until disconnected or cancelled.
     */
    suspend fun streamEvents(
        host: String,
        port: Int,
        onConnected: (LibraryChangeEvent) -> Unit,
        onChange: (LibraryChangeEvent) -> Unit
    ) = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl(host, port)}/api/events")
            .header(HEADER_PIN_HOST, "1")
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .get()
            .build()

        val call = sseClient.newCall(req)
        val completionHandle = currentCoroutineContext().job.invokeOnCompletion {
            call.cancel()
        }
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val text = runCatching { resp.body?.string() ?: "" }.getOrDefault("")
                    val errMsg = runCatching {
                        json.decodeFromString<Map<String, String>>(text)["error"]
                    }.getOrNull() ?: "실시간 스트림 연결 실패 (HTTP ${resp.code})"
                    throw ApiHttpException(resp.code, errMsg)
                }

                val source = resp.body?.source() ?: throw IOException("빈 SSE 응답 스트림")
                var eventType = "message"
                val dataBuffer = StringBuilder()

                while (currentCoroutineContext().isActive) {
                    val line = source.readUtf8Line() ?: break
                    when {
                        line.isEmpty() -> {
                            if (dataBuffer.isNotEmpty()) {
                                val payload = dataBuffer.toString().trim()
                                dataBuffer.setLength(0)
                                val parsed = runCatching {
                                    json.decodeFromString<LibraryChangeEvent>(payload)
                                }.getOrNull()
                                if (parsed != null) {
                                    when (eventType) {
                                        "connected" -> onConnected(parsed)
                                        "change" -> onChange(parsed)
                                    }
                                }
                            }
                            eventType = "message"
                        }
                        line.startsWith(":") -> {
                            // Server heartbeat comment (": ping ...") keeps socket alive
                        }
                        line.startsWith("event:") -> {
                            eventType = line.removePrefix("event:").trim()
                        }
                        line.startsWith("data:") -> {
                            if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                            dataBuffer.append(line.removePrefix("data:").trim())
                        }
                    }
                }
            }
        } catch (io: IOException) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("SSE stream cancelled", io)
            }
            throw io
        } finally {
            completionHandle.dispose()
            call.cancel()
        }
    }

    suspend fun pair(
        host: String,
        port: Int,
        pin: String,
        deviceName: String,
        deviceId: String? = null,
        expectedCertFingerprint: String? = null
    ): VerifiedPairResult = withContext(Dispatchers.IO) {
        val capturedFp = AtomicReference("")
        val pairingClient = buildIsolatedPairingOkHttpClient(expectedCertFingerprint, capturedFp)
        try {
            val body = json.encodeToString(PairRequest(pin = pin, deviceName = deviceName, deviceId = deviceId))
                .toRequestBody(jsonMediaType)
            val req = Request.Builder()
                .url("${baseUrl(host, port)}/api/pair")
                .header(HEADER_PIN_HOST, "1")
                .post(body)
                .build()
            val resp: PairResponse = executeJson(req, pairingClient)
            val verifiedTlsFp = CertificatePinVerifier.normalizeFingerprint(capturedFp.get())
            if (verifiedTlsFp.isEmpty()) {
                throw SSLPeerUnverifiedException("맥 서버 TLS 인증서 지문을 확인할 수 없습니다.")
            }
            if (!resp.certFingerprint.isNullOrBlank() &&
                !CertificatePinVerifier.constantTimeMatches(verifiedTlsFp, resp.certFingerprint)
            ) {
                throw SSLPeerUnverifiedException("응답 본문의 서버 인증서 지문이 TLS 세션과 일치하지 않습니다.")
            }
            VerifiedPairResult(response = resp, pinnedCertFingerprint = verifiedTlsFp)
        } finally {
            pairingClient.connectionPool.evictAll()
        }
    }

    suspend fun syncAssets(
        sinceToken: String,
        limit: Int? = null,
        offset: Int = 0
    ): SyncResponse = withHostFallback { base ->
        val query = buildString {
            append("since=").append(encodeParam(sinceToken))
            if (limit != null && limit > 0) {
                append("&limit=").append(limit)
                append("&offset=").append(offset.coerceAtLeast(0))
            }
        }
        val req = Request.Builder()
            .url("$base/api/sync?$query")
            .header(HEADER_PIN_HOST, "1")
            .get()
            .build()
        executeJson(req)
    }

    suspend fun fetchAlbums(): AlbumsResponse = withHostFallback { base ->
        val req = Request.Builder()
            .url("$base/api/albums")
            .header(HEADER_PIN_HOST, "1")
            .get()
            .build()
        executeJson(req)
    }

    suspend fun fetchSearchSuggestions(): SearchSuggestionsResponse = withHostFallback { base ->
        val req = Request.Builder()
            .url("$base/api/search/suggestions")
            .header(HEADER_PIN_HOST, "1")
            .get()
            .build()
        executeJson(req)
    }

    suspend fun search(query: String): SearchResponse = withHostFallback { base ->
        val req = Request.Builder()
            .url("$base/api/search?q=${encodeParam(query)}")
            .header(HEADER_PIN_HOST, "1")
            .get()
            .build()
        executeJson(req)
    }

    suspend fun fetchExif(serverId: String): AssetExifResponse = withHostFallback { base ->
        val req = Request.Builder()
            .url("$base/api/assets/exif?id=${encodeParam(serverId)}")
            .header(HEADER_PIN_HOST, "1")
            .get()
            .build()
        executeJson(req)
    }

    suspend fun setFavorite(ids: List<String>, favorite: Boolean): MutationResultResponse = withHostFallback { base ->
        val body = json.encodeToString(FavoriteMutationRequest(ids, favorite)).toRequestBody(jsonMediaType)
        val req = Request.Builder()
            .url("$base/api/assets/favorite")
            .header(HEADER_PIN_HOST, "1")
            .post(body)
            .build()
        executeJson(req)
    }

    suspend fun deleteOnServer(ids: List<String>): MutationResultResponse = withHostFallback { base ->
        val body = json.encodeToString(DeleteMutationRequest(ids)).toRequestBody(jsonMediaType)
        val req = Request.Builder()
            .url("$base/api/assets/delete")
            .header(HEADER_PIN_HOST, "1")
            .post(body)
            .build()
        executeJson(req)
    }

    suspend fun createAlbum(title: String, initialAssetIds: List<String>? = null): CreateAlbumResponse =
        withHostFallback { base ->
            val body = json.encodeToString(CreateAlbumRequest(title, initialAssetIds)).toRequestBody(jsonMediaType)
            val req = Request.Builder()
                .url("$base/api/albums/create")
                .header(HEADER_PIN_HOST, "1")
                .post(body)
                .build()
            executeJson(req)
        }

    suspend fun modifyAlbumItems(
        albumId: String,
        addIds: List<String>? = null,
        removeIds: List<String>? = null
    ): MutationResultResponse = withHostFallback { base ->
        val body = json.encodeToString(AlbumItemsMutationRequest(albumId, addIds, removeIds))
            .toRequestBody(jsonMediaType)
        val req = Request.Builder()
            .url("$base/api/albums/items")
            .header(HEADER_PIN_HOST, "1")
            .post(body)
            .build()
        executeJson(req)
    }

    suspend fun uploadStream(
        contentResolver: ContentResolver,
        uri: Uri,
        filename: String,
        isVideo: Boolean,
        fileSize: Long,
        createdAtMs: Long,
        targetAlbumId: String?,
        onProgress: (Float) -> Unit
    ): UploadResponse = withHostFallback { base ->
        val streamingBody = object : RequestBody() {
            override fun contentType() = octetMediaType
            override fun contentLength(): Long = if (fileSize > 0L) fileSize else -1L

            override fun writeTo(sink: BufferedSink) {
                val input = contentResolver.openInputStream(uri)
                    ?: throw IOException("파일을 읽을 수 없습니다: $uri")
                input.use { stream ->
                    val buffer = ByteArray(65_536)
                    var uploaded = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        sink.write(buffer, 0, read)
                        uploaded += read
                        if (fileSize > 0L) {
                            onProgress((uploaded.toFloat() / fileSize.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
        }

        val builder = Request.Builder()
            .url("$base/api/upload")
            .header(HEADER_PIN_HOST, "1")
            .header("X-Filename", encodeParam(filename))
            .header("X-Media-Type", if (isVideo) "video" else "image")
            .header("X-Created-At", createdAtMs.toString())
            .post(streamingBody)

        if (!targetAlbumId.isNullOrBlank()) {
            builder.header("X-Album-Id", encodeParam(targetAlbumId))
        }

        executeJson(builder.build())
    }

    suspend fun <T> openOriginalDownloadStream(
        serverId: String,
        isVideo: Boolean,
        consumer: suspend (mimeType: String?, stream: InputStream) -> T
    ): T = withHostFallback { base ->
        val endpoint = if (isVideo) {
            "$base/api/media/video?id=${encodeParam(serverId)}"
        } else {
            "$base/api/media/full?id=${encodeParam(serverId)}&download=1"
        }
        val req = Request.Builder()
            .url(endpoint)
            .header(HEADER_PIN_HOST, "1")
            .get()
            .build()
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw ApiHttpException(resp.code, "원본 다운로드 실패 (HTTP ${resp.code})")
            }
            val body = resp.body ?: throw IOException("빈 응답입니다.")
            val mime = resp.header("Content-Type")
            consumer(mime, body.byteStream())
        }
    }

    /**
     * Automatically tries primary host (LAN or Tailscale) and seamlessly falls back to the secondary host
     * ONLY on network/transport IOException (never on HTTP auth/permission/client errors).
     */
    private suspend fun <T> withHostFallback(block: suspend (baseUrl: String) -> T): T =
        withContext(Dispatchers.IO) {
            val s = settingsStore.settings.value
            val primaryHost = currentEffectiveHost()
            val primary = baseUrl(primaryHost, s.port)
            try {
                block(primary)
            } catch (httpErr: ApiHttpException) {
                throw httpErr
            } catch (primaryErr: IOException) {
                val fallbackHost = listOf(s.lanHost, s.tailscaleHost)
                    .firstOrNull { it.isNotBlank() && it != primaryHost }
                if (!fallbackHost.isNullOrBlank()) {
                    val secondary = baseUrl(fallbackHost, s.port)
                    val res = block(secondary)
                    verifiedActiveHost = fallbackHost
                    res
                } else {
                    throw primaryErr
                }
            }
        }

    @OptIn(ExperimentalSerializationApi::class)
    private inline fun <reified T> executeJson(request: Request, client: OkHttpClient = okHttpClient): T {
        client.newCall(request).execute().use { resp: Response ->
            if (!resp.isSuccessful) {
                val text = runCatching { resp.body?.string() ?: "" }.getOrDefault("")
                val errMsg = runCatching {
                    json.decodeFromString<Map<String, String>>(text)["error"]
                }.getOrNull() ?: "서버 요청 실패 (HTTP ${resp.code})"
                throw ApiHttpException(resp.code, errMsg)
            }
            val body = resp.body ?: throw IOException("빈 서버 응답입니다.")
            // Stream-decode directly from InputStream to avoid giant UTF-16 String OOM on large photo libraries
            return json.decodeFromStream(body.byteStream())
        }
    }

    companion object {
        private const val HEADER_PIN_HOST = "X-ApplePhotos-Pin-Host"

        fun encodeParam(raw: String): String =
            URLEncoder.encode(raw, Charsets.UTF_8.name()).replace("+", "%20")
    }
}
