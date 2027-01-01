package com.applephotos.android.data.repository

import android.app.PendingIntent
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import com.applephotos.android.data.local.AppDatabase
import com.applephotos.android.data.local.AppSettings
import com.applephotos.android.data.local.LocalLinkEntity
import com.applephotos.android.data.local.LocalMediaManager
import com.applephotos.android.data.local.ServerAlbumEntity
import com.applephotos.android.data.local.ServerAssetEntity
import com.applephotos.android.data.local.ServerFolderEntity
import com.applephotos.android.data.local.SettingsStore
import com.applephotos.android.data.network.ApiHttpException
import com.applephotos.android.data.network.BonjourScanner
import com.applephotos.android.data.network.PhotosApiClient
import com.applephotos.android.model.AssetExifResponse
import com.applephotos.android.model.ConnectionPhase
import com.applephotos.android.model.ConnectionRoute
import com.applephotos.android.model.ConnectionStatus
import com.applephotos.android.model.DeletePlan
import com.applephotos.android.model.DiscoveredServer
import com.applephotos.android.model.LocalMediaItem
import com.applephotos.android.model.QRPairingPayload
import com.applephotos.android.model.SearchSuggestionsResponse
import com.applephotos.android.model.SmartMediaTypeDTO
import com.applephotos.android.model.StorageState
import com.applephotos.android.model.UnifiedPhoto
import com.applephotos.android.model.UploadProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.decodeFromString
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

class PhotosRepository(
    private val context: Context,
    val settingsStore: SettingsStore,
    val apiClient: PhotosApiClient,
    val database: AppDatabase,
    val localMediaManager: LocalMediaManager,
    val bonjourScanner: BonjourScanner = BonjourScanner(context)
) {
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dao = database.photosDao()

    val serverAssetsFlow = dao.observeServerAssets()
    val albumsFlow = dao.observeAlbums()
    val foldersFlow = dao.observeFolders()
    val localLinksFlow = dao.observeLocalLinks()

    private val _localMediaFlow = MutableStateFlow<List<LocalMediaItem>>(emptyList())
    val localMediaFlow: StateFlow<List<LocalMediaItem>> = _localMediaFlow.asStateFlow()

    private val _smartMediaTypes = MutableStateFlow<List<SmartMediaTypeDTO>>(emptyList())
    val smartMediaTypes: StateFlow<List<SmartMediaTypeDTO>> = _smartMediaTypes.asStateFlow()

    private val _searchSuggestions = MutableStateFlow(SearchSuggestionsResponse())
    val searchSuggestions: StateFlow<SearchSuggestionsResponse> = _searchSuggestions.asStateFlow()

    private val _discoveredServers = MutableStateFlow<List<DiscoveredServer>>(emptyList())
    val discoveredServers: StateFlow<List<DiscoveredServer>> = _discoveredServers.asStateFlow()

    private val _connectionStatus = MutableStateFlow(initialConnectionStatus(settingsStore.settings.value))
    val connectionStatus: StateFlow<ConnectionStatus> = _connectionStatus.asStateFlow()

    private val _isOnline = MutableStateFlow(false)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _uploadProgress = MutableStateFlow(UploadProgress())
    val uploadProgress: StateFlow<UploadProgress> = _uploadProgress.asStateFlow()

    // Sync serialization & coalescing
    private val syncMutex = Mutex()
    private val syncPending = AtomicBoolean(false)
    private val pendingForceFull = AtomicBoolean(false)
    private val lastSuggestionsFetchMs = AtomicLong(0L)
    private val lastKnownServerLibraryVersion = AtomicLong(-1L)

    // Foreground live connection supervisor & network monitoring
    private val lifecycleLock = Any()
    private val isForeground = AtomicBoolean(false)
    private var connectionLoopJob: Job? = null
    private var bonjourMonitorJob: Job? = null
    private var networkCallbackRegistered = false
    private val reconnectNudge = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    @Volatile
    private var lastNetworkNudgeMs = 0L
    @Volatile
    private var lastNetworkSignature: String? = null

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private fun buildTransportSignature(network: Network?, caps: NetworkCapabilities?): String? {
        if (network == null || caps == null) return null
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        val transports = buildString {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) append("W")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) append("C")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) append("V")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) append("E")
        }
        return "${network.networkHandle}:$transports"
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val caps = runCatching { connectivityManager?.getNetworkCapabilities(network) }.getOrNull()
            val sig = buildTransportSignature(network, caps) ?: return
            val prev = lastNetworkSignature
            lastNetworkSignature = sig
            // Ignore initial callback firing immediately upon registration when nothing changed
            if (prev == null || prev == sig) return
            triggerNetworkReconnectNudge(transportChanged = true)
        }

        override fun onLost(network: Network) {
            val prev = lastNetworkSignature
            if (prev != null && prev.startsWith("${network.networkHandle}:")) {
                lastNetworkSignature = null
                triggerNetworkReconnectNudge(transportChanged = true)
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            // IMPORTANT: Samsung/Android fires onCapabilitiesChanged continuously on Wi-Fi RSSI signal changes!
            // Only react when the active network handle or transport set (Wi-Fi / Cellular / VPN) actually changes.
            val sig = buildTransportSignature(network, networkCapabilities) ?: return
            val prev = lastNetworkSignature
            if (prev == null) {
                lastNetworkSignature = sig
                return
            }
            if (prev != sig) {
                lastNetworkSignature = sig
                triggerNetworkReconnectNudge(transportChanged = true)
            }
        }
    }

    init {
        repoScope.launch {
            localMediaManager.observeChanges().collect {
                refreshLocalMedia()
            }
        }
        repoScope.launch {
            connectionStatus.collect { st ->
                _isOnline.value = st.isOnline
                _isSyncing.value = st.isSyncing
            }
        }
    }

    private fun initialConnectionStatus(s: AppSettings): ConnectionStatus =
        if (!s.isPaired) {
            ConnectionStatus(phase = ConnectionPhase.UNPAIRED)
        } else {
            ConnectionStatus(
                phase = ConnectionPhase.CONNECTING,
                route = if (s.preferTailscale && s.tailscaleHost.isNotBlank()) ConnectionRoute.TAILSCALE else ConnectionRoute.LAN,
                serverName = s.serverName,
                activeHost = s.activeHost,
                port = s.port,
                lastSyncedAtMs = s.lastSyncedAtMs
            )
        }

    private fun updateStatus(transform: (ConnectionStatus) -> ConnectionStatus) {
        _connectionStatus.update(transform)
    }

    // MARK: - Foreground Live Connection & Auto-Reconnect Lifecycle

    fun onAppForegrounded() {
        val wasForeground = isForeground.getAndSet(true)
        registerNetworkCallbackIfNeeded()
        startBonjourMonitorIfNeeded()

        if (!settingsStore.settings.value.isPaired) {
            updateStatus { ConnectionStatus(phase = ConnectionPhase.UNPAIRED) }
            return
        }

        if (!wasForeground || connectionLoopJob?.isActive != true) {
            restartConnectionLoop()
        } else {
            reconnectNudge.tryEmit(Unit)
            repoScope.launch { syncFromServer() }
        }
    }

    fun onAppBackgrounded() {
        isForeground.set(false)
        synchronized(lifecycleLock) {
            connectionLoopJob?.cancel()
            connectionLoopJob = null
            bonjourMonitorJob?.cancel()
            bonjourMonitorJob = null
        }
        unregisterNetworkCallbackIfNeeded()
        updateStatus { it.copy(isLiveStreamConnected = false) }
    }

    fun reconnectNow() {
        if (!settingsStore.settings.value.isPaired) {
            updateStatus { ConnectionStatus(phase = ConnectionPhase.UNPAIRED) }
            return
        }
        startBonjourMonitorIfNeeded()
        restartConnectionLoop()
    }

    fun switchPreferredRoute(preferTailscale: Boolean) {
        apiClient.clearVerifiedHost()
        settingsStore.setPreferTailscale(preferTailscale)
        if (settingsStore.settings.value.isPaired && isForeground.get()) {
            restartConnectionLoop()
        }
    }

    fun updateLanHostAndReconnect(host: String) {
        apiClient.clearVerifiedHost()
        settingsStore.updateLanHost(host)
        if (settingsStore.settings.value.isPaired && isForeground.get()) {
            restartConnectionLoop()
        }
    }

    fun updateTailscaleHostAndReconnect(host: String) {
        apiClient.clearVerifiedHost()
        settingsStore.updateTailscaleHost(host)
        if (settingsStore.settings.value.isPaired && isForeground.get()) {
            restartConnectionLoop()
        }
    }

    fun unpair() {
        synchronized(lifecycleLock) {
            connectionLoopJob?.cancel()
            connectionLoopJob = null
        }
        apiClient.clearVerifiedHost()
        lastKnownServerLibraryVersion.set(-1L)
        settingsStore.unpair()
        updateStatus { ConnectionStatus(phase = ConnectionPhase.UNPAIRED) }
    }

    private fun triggerNetworkReconnectNudge(transportChanged: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastNetworkNudgeMs < 1_200L) return
        lastNetworkNudgeMs = now
        if (!isForeground.get() || !settingsStore.settings.value.isPaired) return
        val st = _connectionStatus.value
        if (transportChanged && st.isLiveStreamConnected && !st.isSyncing) {
            restartConnectionLoop()
        } else if (!st.isOnline) {
            reconnectNudge.tryEmit(Unit)
        }
    }

    private fun registerNetworkCallbackIfNeeded() {
        synchronized(lifecycleLock) {
            if (networkCallbackRegistered) return
            val cm = connectivityManager ?: return
            runCatching {
                val active = cm.activeNetwork
                val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
                lastNetworkSignature = buildTransportSignature(active, activeCaps)
                val req = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                cm.registerNetworkCallback(req, networkCallback)
                networkCallbackRegistered = true
            }
        }
    }

    private fun unregisterNetworkCallbackIfNeeded() {
        synchronized(lifecycleLock) {
            if (!networkCallbackRegistered) return
            val cm = connectivityManager ?: return
            runCatching { cm.unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
            lastNetworkSignature = null
        }
    }

    private fun startBonjourMonitorIfNeeded() {
        synchronized(lifecycleLock) {
            if (bonjourMonitorJob?.isActive == true) return
            bonjourMonitorJob = repoScope.launch {
                var previousHosts = emptySet<String>()
                runCatching {
                    bonjourScanner.discoverServers().collect { list ->
                        _discoveredServers.value = list
                        val newHosts = list.map { "${it.host}:${it.port}" }.toSet()
                        if (newHosts != previousHosts) {
                            previousHosts = newHosts
                            val st = _connectionStatus.value
                            // If currently offline/reconnecting, wake reconnect loop immediately when Mac appears on Wi-Fi!
                            if (settingsStore.settings.value.isPaired &&
                                (st.phase == ConnectionPhase.OFFLINE || st.phase == ConnectionPhase.RECONNECTING)
                            ) {
                                reconnectNudge.tryEmit(Unit)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun restartConnectionLoop() {
        synchronized(lifecycleLock) {
            connectionLoopJob?.cancel()
            connectionLoopJob = repoScope.launch {
                runLiveConnectionLoop()
            }
        }
    }

    private suspend fun runLiveConnectionLoop() {
        var attempt = 0
        while (repoScope.isActive && isForeground.get()) {
            val s = settingsStore.settings.value
            if (!s.isPaired) {
                updateStatus { ConnectionStatus(phase = ConnectionPhase.UNPAIRED) }
                return
            }
            if (!s.hasPinnedCertificate) {
                updateStatus { cur ->
                    cur.copy(
                        phase = ConnectionPhase.AUTH_EXPIRED,
                        isLiveStreamConnected = false,
                        errorMessage = "HTTPS 보안 연결이 적용되었습니다. 맥 메뉴바 QR 코드로 다시 한 번 페어링해 주세요."
                    )
                }
                reconnectNudge.first()
                continue
            }

            updateStatus { cur ->
                cur.copy(
                    phase = if (attempt == 0) ConnectionPhase.CONNECTING else ConnectionPhase.RECONNECTING,
                    serverName = s.serverName,
                    activeHost = s.activeHost,
                    port = s.port,
                    isLiveStreamConnected = false,
                    reconnectAttempt = attempt
                )
            }

            try {
                val probe = apiClient.probeBestRoute(_discoveredServers.value)
                attempt = 0

                if (!probe.status.photosAuthorized) {
                    updateStatus { cur ->
                        cur.copy(
                            phase = ConnectionPhase.PERMISSION_REQUIRED,
                            route = probe.route,
                            serverName = probe.status.serverName,
                            activeHost = probe.host,
                            port = probe.port,
                            latencyMs = probe.latencyMs,
                            isLiveStreamConnected = false,
                            serverAssetCount = probe.status.assetCount,
                            errorMessage = "맥 메뉴바의 MacPhotosServer에서 사진 보관함 접근 권한을 허용해 주세요."
                        )
                    }
                    waitForRetryOrNudge(8_000L)
                    continue
                }

                val nowMs = System.currentTimeMillis()
                updateStatus { cur ->
                    cur.copy(
                        phase = ConnectionPhase.CONNECTED,
                        route = probe.route,
                        serverName = probe.status.serverName,
                        activeHost = probe.host,
                        port = probe.port,
                        latencyMs = probe.latencyMs,
                        lastConnectedAtMs = nowMs,
                        serverAssetCount = probe.status.assetCount,
                        errorMessage = null,
                        reconnectAttempt = 0
                    )
                }

                // Trigger an immediate sync on connect/foreground resume so nothing is stale
                val serverVer = probe.status.libraryVersion
                val prevVer = lastKnownServerLibraryVersion.getAndSet(serverVer)
                repoScope.launch {
                    syncFromServer(refreshAlbumsOnNoAssetDiff = prevVer != serverVer || prevVer < 0L)
                }

                // Maintain long-lived SSE stream for instant (<1s) push updates from Mac PhotoKit
                apiClient.streamEvents(
                    host = probe.host,
                    port = probe.port,
                    onConnected = { ev ->
                        val prev = lastKnownServerLibraryVersion.getAndSet(ev.version)
                        updateStatus { cur ->
                            cur.copy(
                                phase = if (cur.isSyncing) ConnectionPhase.SYNCING else ConnectionPhase.CONNECTED,
                                isLiveStreamConnected = true,
                                lastConnectedAtMs = System.currentTimeMillis(),
                                errorMessage = null
                            )
                        }
                        if (prev in 0 until ev.version) {
                            repoScope.launch { syncFromServer(refreshAlbumsOnNoAssetDiff = true) }
                        }
                    },
                    onChange = { ev ->
                        lastKnownServerLibraryVersion.set(ev.version)
                        repoScope.launch { syncFromServer(refreshAlbumsOnNoAssetDiff = true) }
                    }
                )

                // Stream closed cleanly (e.g. Mac server restarted or Wi-Fi switched) -> reconnect fast
                updateStatus { cur ->
                    cur.copy(
                        phase = ConnectionPhase.RECONNECTING,
                        isLiveStreamConnected = false,
                        errorMessage = "실시간 연결이 끊겨 다시 연결 중입니다."
                    )
                }
                attempt = 1
                waitForRetryOrNudge(2_000L)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (httpErr: ApiHttpException) {
                when (httpErr.statusCode) {
                    401 -> {
                        updateStatus { cur ->
                            cur.copy(
                                phase = ConnectionPhase.AUTH_EXPIRED,
                                isLiveStreamConnected = false,
                                errorMessage = "인증 토큰이 만료되었거나 맥에서 연결 해제되었습니다. 다시 페어링해 주세요."
                            )
                        }
                        // Pause auto-retry until user re-pairs or explicitly taps reconnect
                        reconnectNudge.first()
                    }
                    403 -> {
                        updateStatus { cur ->
                            cur.copy(
                                phase = ConnectionPhase.PERMISSION_REQUIRED,
                                isLiveStreamConnected = false,
                                errorMessage = httpErr.message
                            )
                        }
                        waitForRetryOrNudge(8_000L)
                    }
                    else -> {
                        attempt++
                        val delayMs = backoffDelayMs(attempt)
                        updateStatus { cur ->
                            cur.copy(
                                phase = if (attempt >= 3) ConnectionPhase.OFFLINE else ConnectionPhase.RECONNECTING,
                                isLiveStreamConnected = false,
                                reconnectAttempt = attempt,
                                errorMessage = httpErr.message
                            )
                        }
                        waitForRetryOrNudge(delayMs)
                    }
                }
            } catch (err: Exception) {
                if (!isForeground.get()) return
                attempt++
                val delayMs = backoffDelayMs(attempt)
                val friendly = diagnoseNetworkError(err, settingsStore.settings.value)
                updateStatus { cur ->
                    cur.copy(
                        phase = if (attempt >= 3) ConnectionPhase.OFFLINE else ConnectionPhase.RECONNECTING,
                        isLiveStreamConnected = false,
                        reconnectAttempt = attempt,
                        errorMessage = friendly
                    )
                }
                waitForRetryOrNudge(delayMs)
            }
        }
    }

    private suspend fun waitForRetryOrNudge(delayMs: Long) {
        withTimeoutOrNull(delayMs) {
            reconnectNudge.first()
        }
    }

    private fun backoffDelayMs(attempt: Int): Long = when (attempt) {
        1 -> 2_000L
        2 -> 4_000L
        3 -> 8_000L
        else -> 15_000L
    }

    private fun diagnoseNetworkError(err: Throwable, s: AppSettings): String {
        val hasTailscale = s.tailscaleHost.isNotBlank()
        val isCertMismatch = err is SSLPeerUnverifiedException ||
            err is CertificateException ||
            (err is SSLHandshakeException && err.cause is CertificateException)
        if (isCertMismatch) {
            return "맥 서버의 보안 인증서가 변경되었거나 일치하지 않습니다. 맥 메뉴바 QR 코드로 다시 페어링해 주세요."
        }
        return when (err) {
            is SSLException -> "맥 서버와 보안(HTTPS) 연결 중 오류가 발생했습니다. 맥에서 최신 MacPhotosServer를 실행 중인지 확인하세요."
            is SocketTimeoutException -> if (hasTailscale) {
                "맥 서버 응답 시간 초과 — Mac이 깨어 있고 MacPhotosServer와 Tailscale이 실행 중인지 확인하세요."
            } else {
                "맥 서버 응답 시간 초과 — 같은 Wi-Fi에 연결되어 있고 MacPhotosServer가 실행 중인지 확인하세요."
            }
            is ConnectException -> "맥 서버 포트가 닫혀 있습니다. Mac 상단 메뉴바에서 MacPhotosServer 실행 상태를 확인하세요."
            is NoRouteToHostException, is UnknownHostException -> if (hasTailscale) {
                "맥 서버에 도달할 수 없습니다. Wi-Fi 또는 Tailscale VPN 연결 상태를 확인하세요."
            } else {
                "같은 Wi-Fi 네트워크에서 맥을 찾을 수 없습니다. 원격 접속은 Tailscale 주소를 설정하세요."
            }
            else -> err.message?.takeIf { it.isNotBlank() } ?: "맥 서버에 연결할 수 없습니다."
        }
    }

    // MARK: - Local Media & Pairing

    suspend fun refreshLocalMedia() {
        val includeAll = settingsStore.settings.value.includeAllLocalFolders
        _localMediaFlow.value = localMediaManager.queryLocalMedia(includeAll)
    }

    fun parseQrPayload(rawJson: String): QRPairingPayload? =
        runCatching { apiClient.json.decodeFromString<QRPairingPayload>(rawJson) }.getOrNull()

    suspend fun pairWithServer(
        lanHost: String,
        tailscaleHost: String?,
        port: Int,
        pin: String,
        expectedCertFingerprint: String? = null
    ): Result<String> = runCatching {
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val deviceId = settingsStore.getOrCreateDeviceId()
        val primaryHost = lanHost.ifBlank { tailscaleHost ?: "" }
        require(primaryHost.isNotBlank()) { "서버 주소를 입력해 주세요." }

        var usedTailscale = lanHost.isBlank()
        val verified = try {
            apiClient.pair(primaryHost, port, pin, deviceName, deviceId, expectedCertFingerprint)
        } catch (e: Exception) {
            val isCertPinFailure = e is SSLPeerUnverifiedException ||
                e is CertificateException ||
                e.cause is CertificateException
            if (!isCertPinFailure && !tailscaleHost.isNullOrBlank() && tailscaleHost != primaryHost) {
                usedTailscale = true
                apiClient.pair(tailscaleHost, port, pin, deviceName, deviceId, expectedCertFingerprint)
            } else {
                throw e
            }
        }
        val resp = verified.response

        settingsStore.savePairing(
            serverName = resp.serverName,
            lanHost = lanHost.ifBlank { primaryHost },
            tailscaleHost = tailscaleHost,
            port = port,
            token = resp.token,
            libraryId = resp.libraryId,
            certFingerprint = verified.pinnedCertFingerprint
        )
        if (usedTailscale && !tailscaleHost.isNullOrBlank()) {
            settingsStore.setPreferTailscale(true)
        }

        updateStatus {
            ConnectionStatus(
                phase = ConnectionPhase.CONNECTED,
                route = if (usedTailscale) ConnectionRoute.TAILSCALE else ConnectionRoute.LAN,
                serverName = resp.serverName,
                activeHost = settingsStore.settings.value.activeHost,
                port = port,
                lastConnectedAtMs = System.currentTimeMillis()
            )
        }

        // Start full sync & live SSE connection asynchronously so pairing UI dismisses immediately
        if (isForeground.get()) {
            restartConnectionLoop()
        } else {
            repoScope.launch { syncFromServer(forceFull = true) }
        }
        resp.serverName
    }

    // MARK: - Serialized Incremental Sync

    suspend fun syncFromServer(
        forceFull: Boolean = false,
        refreshAlbumsOnNoAssetDiff: Boolean = true
    ): Result<Unit> {
        val initialSettings = settingsStore.settings.value
        if (!initialSettings.isPaired) return Result.success(Unit)

        if (!syncMutex.tryLock()) {
            if (forceFull) pendingForceFull.set(true)
            syncPending.set(true)
            return Result.success(Unit)
        }

        var nextForceFull = forceFull
        var nextRefreshAlbums = refreshAlbumsOnNoAssetDiff
        var lastResult: Result<Unit> = Result.success(Unit)

        try {
            while (true) {
                syncPending.set(false)
                val currentSettings = settingsStore.settings.value
                if (!currentSettings.isPaired) {
                    lastResult = Result.success(Unit)
                    break
                }
                if (!currentSettings.hasPinnedCertificate) {
                    val msg = "HTTPS 보안 연결이 적용되었습니다. 맥 메뉴바 QR 코드로 다시 한 번 페어링해 주세요."
                    updateStatus { cur ->
                        cur.copy(
                            phase = ConnectionPhase.AUTH_EXPIRED,
                            isSyncing = false,
                            isLiveStreamConnected = false,
                            errorMessage = msg
                        )
                    }
                    lastResult = Result.failure(SSLPeerUnverifiedException(msg))
                    break
                }

                updateStatus { cur ->
                    cur.copy(
                        isSyncing = true,
                        phase = if (cur.isOnline) ConnectionPhase.SYNCING else cur.phase
                    )
                }

                lastResult = try {
                    val token = if (nextForceFull) "" else currentSettings.syncToken
                    val isPagedFullRequest = token.isBlank()
                    var syncResp = apiClient.syncAssets(
                        sinceToken = token,
                        limit = if (isPagedFullRequest) 2_500 else null,
                        offset = 0
                    )

                    var totalUpsertedCount = 0
                    val firstEntities = syncResp.upserted.map(ServerAssetEntity::fromDto)
                    totalUpsertedCount += firstEntities.size
                    val wasFullSync = syncResp.fullSync

                    if (syncResp.fullSync) {
                        dao.replaceAllAssets(firstEntities)
                    } else {
                        if (firstEntities.isNotEmpty()) {
                            firstEntities.chunked(500).forEach { dao.upsertAssets(it) }
                        }
                        if (syncResp.deletedIds.isNotEmpty()) dao.deleteAssetsByIds(syncResp.deletedIds)
                    }

                    // Stream remaining pages for large libraries (20k-100k+ photos) while newest photos are already visible!
                    while (syncResp.hasMore && syncResp.nextOffset != null) {
                        val totalHint = syncResp.totalCount
                        updateStatus { cur ->
                            cur.copy(
                                lastSyncSummary = if (totalHint != null && totalHint > 0) {
                                    "${totalUpsertedCount}/${totalHint}장 불러오는 중..."
                                } else {
                                    "${totalUpsertedCount}장 불러오는 중..."
                                }
                            )
                        }
                        syncResp = apiClient.syncAssets(
                            sinceToken = "",
                            limit = 5_000,
                            offset = syncResp.nextOffset!!
                        )
                        val pageEntities = syncResp.upserted.map(ServerAssetEntity::fromDto)
                        if (pageEntities.isNotEmpty()) {
                            pageEntities.chunked(500).forEach { dao.upsertAssets(it) }
                            totalUpsertedCount += pageEntities.size
                        }
                    }

                    if (syncResp.nextSyncToken.isNotBlank()) {
                        settingsStore.updateSyncToken(syncResp.nextSyncToken)
                    }

                    val hasAssetChanges = wasFullSync || totalUpsertedCount > 0 || syncResp.deletedIds.isNotEmpty()

                    if (hasAssetChanges || nextRefreshAlbums) {
                        val albumsResp = apiClient.fetchAlbums()
                        dao.replaceAlbumsAndFolders(
                            albums = albumsResp.albums.map(ServerAlbumEntity::fromDto),
                            folders = albumsResp.folders.map(ServerFolderEntity::fromDto)
                        )
                        _smartMediaTypes.value = albumsResp.mediaTypes
                    }

                    val now = System.currentTimeMillis()
                    settingsStore.updateLastSyncedAt(now)
                    val summary = when {
                        wasFullSync -> "전체 ${totalUpsertedCount}장 동기화됨"
                        totalUpsertedCount > 0 && syncResp.deletedIds.isNotEmpty() ->
                            "${totalUpsertedCount}장 반영 · ${syncResp.deletedIds.size}장 삭제됨"
                        totalUpsertedCount > 0 -> "${totalUpsertedCount}장 새로 반영됨"
                        syncResp.deletedIds.isNotEmpty() -> "${syncResp.deletedIds.size}장 삭제 반영됨"
                        else -> "최신 상태"
                    }

                    val refreshedSettings = settingsStore.settings.value
                    val effectiveHost = apiClient.currentEffectiveHost()
                    val activeRoute = if (effectiveHost.isNotBlank() && effectiveHost == refreshedSettings.tailscaleHost) {
                        ConnectionRoute.TAILSCALE
                    } else {
                        ConnectionRoute.LAN
                    }

                    updateStatus { cur ->
                        cur.copy(
                            phase = ConnectionPhase.CONNECTED,
                            route = activeRoute,
                            serverName = refreshedSettings.serverName,
                            activeHost = effectiveHost,
                            port = refreshedSettings.port,
                            isSyncing = false,
                            lastSyncedAtMs = now,
                            lastConnectedAtMs = now,
                            lastSyncSummary = summary,
                            errorMessage = null,
                            reconnectAttempt = 0
                        )
                    }

                    // Refresh search suggestions asynchronously without holding up sync completion UI
                    if (hasAssetChanges || (now - lastSuggestionsFetchMs.get() > 120_000L)) {
                        lastSuggestionsFetchMs.set(now)
                        repoScope.launch {
                            runCatching {
                                _searchSuggestions.value = apiClient.fetchSearchSuggestions()
                            }
                        }
                    }
                    Result.success(Unit)
                } catch (httpErr: ApiHttpException) {
                    val phase = when (httpErr.statusCode) {
                        401 -> ConnectionPhase.AUTH_EXPIRED
                        403 -> ConnectionPhase.PERMISSION_REQUIRED
                        else -> ConnectionPhase.OFFLINE
                    }
                    updateStatus { cur ->
                        cur.copy(
                            phase = phase,
                            isSyncing = false,
                            isLiveStreamConnected = false,
                            errorMessage = httpErr.message
                        )
                    }
                    Result.failure(httpErr)
                } catch (e: Exception) {
                    val friendly = diagnoseNetworkError(e, settingsStore.settings.value)
                    updateStatus { cur ->
                        cur.copy(
                            phase = if (isForeground.get()) ConnectionPhase.RECONNECTING else ConnectionPhase.OFFLINE,
                            isSyncing = false,
                            isLiveStreamConnected = false,
                            errorMessage = friendly
                        )
                    }
                    Result.failure(e)
                }

                if (syncPending.getAndSet(false)) {
                    nextForceFull = pendingForceFull.getAndSet(false)
                    nextRefreshAlbums = true
                    continue
                }
                break
            }
        } finally {
            syncMutex.unlock()
            updateStatus { cur ->
                if (cur.isSyncing) {
                    cur.copy(
                        isSyncing = false,
                        phase = if (cur.phase == ConnectionPhase.SYNCING) ConnectionPhase.CONNECTED else cur.phase
                    )
                } else {
                    cur
                }
            }
        }
        return lastResult
    }

    // MARK: - Mutations

    suspend fun toggleFavorite(photos: List<UnifiedPhoto>, targetFavorite: Boolean): Result<Unit> = runCatching {
        val serverIds = photos.mapNotNull { it.serverId }
        require(serverIds.isNotEmpty()) { "맥 서버에 업로드된 사진만 즐겨찾기를 설정할 수 있습니다." }
        // Optimistic Room update for instant UI responsiveness
        dao.updateFavorite(serverIds, targetFavorite)
        try {
            apiClient.setFavorite(serverIds, targetFavorite)
            updateStatus { it.copy(lastConnectedAtMs = System.currentTimeMillis()) }
        } catch (e: Exception) {
            dao.updateFavorite(serverIds, !targetFavorite)
            throw e
        }
    }

    suspend fun createAlbum(title: String, selectedPhotos: List<UnifiedPhoto>): Result<String> = runCatching {
        val serverIds = selectedPhotos.mapNotNull { it.serverId }
        val created = apiClient.createAlbum(title, serverIds.ifEmpty { null })
        syncFromServer()
        created.albumId
    }

    suspend fun addPhotosToAlbum(albumId: String, photos: List<UnifiedPhoto>): Result<Int> = runCatching {
        val serverIds = photos.mapNotNull { it.serverId }
        require(serverIds.isNotEmpty()) { "먼저 사진을 맥 서버에 업로드한 뒤 앨범에 추가할 수 있습니다." }
        val res = apiClient.modifyAlbumItems(albumId = albumId, addIds = serverIds)
        syncFromServer()
        res.affectedCount
    }

    suspend fun removePhotosFromAlbum(albumId: String, photos: List<UnifiedPhoto>): Result<Int> = runCatching {
        val serverIds = photos.mapNotNull { it.serverId }
        val res = apiClient.modifyAlbumItems(albumId = albumId, removeIds = serverIds)
        syncFromServer()
        res.affectedCount
    }

    suspend fun uploadUrisToMac(
        uris: List<Uri>,
        targetAlbumId: String?
    ): Result<Int> = runCatching {
        if (uris.isEmpty()) return@runCatching 0
        var uploadedCount = 0
        try {
            for ((index, uri) in uris.withIndex()) {
                val meta = localMediaManager.inspectUri(uri)
                _uploadProgress.value = UploadProgress(
                    active = true,
                    currentIndex = index + 1,
                    totalCount = uris.size,
                    currentFilename = meta.filename,
                    fraction = 0f
                )
                val resp = apiClient.uploadStream(
                    contentResolver = context.contentResolver,
                    uri = uri,
                    filename = meta.filename,
                    isVideo = meta.isVideo,
                    fileSize = meta.fileSize,
                    createdAtMs = meta.createdAtMs,
                    targetAlbumId = targetAlbumId,
                    onProgress = { frac ->
                        _uploadProgress.value = _uploadProgress.value.copy(fraction = frac)
                    }
                )
                dao.upsertAssets(listOf(ServerAssetEntity.fromDto(resp.asset)))
                if (meta.localMediaId != null) {
                    dao.upsertLocalLink(
                        LocalLinkEntity(
                            serverId = resp.asset.id,
                            localMediaId = meta.localMediaId,
                            localUri = uri.toString(),
                            filename = meta.filename,
                            fileSize = if (meta.fileSize > 0) meta.fileSize else resp.asset.fileSize
                        )
                    )
                }
                uploadedCount++
            }
            syncFromServer()
            refreshLocalMedia()
        } finally {
            _uploadProgress.value = UploadProgress(active = false)
        }
        uploadedCount
    }

    suspend fun downloadToDevice(photos: List<UnifiedPhoto>): Result<Int> = runCatching {
        var count = 0
        for (photo in photos) {
            if (photo.storageState != StorageState.SERVER_ONLY) continue
            val srvId = photo.serverId ?: continue
            val saved = apiClient.openOriginalDownloadStream(srvId, photo.isVideo) { mime, stream ->
                localMediaManager.saveStreamToMediaStore(
                    filename = photo.filename,
                    isVideo = photo.isVideo,
                    createdAtMs = photo.createdAt,
                    mimeTypeHint = mime,
                    inputStream = stream
                )
            }
            dao.upsertLocalLink(
                LocalLinkEntity(
                    serverId = srvId,
                    localMediaId = saved.localId,
                    localUri = saved.contentUri,
                    filename = photo.filename,
                    fileSize = saved.bytesWritten
                )
            )
            count++
        }
        refreshLocalMedia()
        count
    }

    suspend fun prepareShareUris(photos: List<UnifiedPhoto>): Result<List<Uri>> = runCatching {
        val result = ArrayList<Uri>(photos.size)
        for (photo in photos) {
            if (!photo.localContentUri.isNullOrBlank()) {
                result.add(Uri.parse(photo.localContentUri))
            } else if (photo.serverId != null) {
                val uri = apiClient.openOriginalDownloadStream(photo.serverId, photo.isVideo) { _, stream ->
                    localMediaManager.saveStreamToShareCache(photo.filename, stream)
                }
                result.add(uri)
            }
        }
        result
    }

    suspend fun requestDeleteFromDeviceOnly(plan: DeletePlan): Result<PendingIntent?> = runCatching {
        require(plan.canDeleteFromDeviceOnly) { "서버에 백업된 로컬 사본이 없습니다." }
        val uris = plan.deviceOnlyTargets.mapNotNull { it.localContentUri }
        val pendingIntent = localMediaManager.deleteOrRequestSystemConfirmation(uris)
        if (pendingIntent == null) {
            val localIds = plan.deviceOnlyTargets.mapNotNull { it.localId }
            if (localIds.isNotEmpty()) dao.deleteLinksByLocalIds(localIds)
            refreshLocalMedia()
        }
        pendingIntent
    }

    suspend fun requestDeleteEverywhere(plan: DeletePlan): Result<PendingIntent?> = runCatching {
        if (plan.deleteEverywhereServerIds.isNotEmpty()) {
            apiClient.deleteOnServer(plan.deleteEverywhereServerIds)
            dao.deleteAssetsByIds(plan.deleteEverywhereServerIds)
            dao.deleteLinksByServerIds(plan.deleteEverywhereServerIds)
        }
        val pendingIntent = if (plan.deleteEverywhereLocalUris.isNotEmpty()) {
            localMediaManager.deleteOrRequestSystemConfirmation(plan.deleteEverywhereLocalUris)
        } else {
            null
        }
        if (pendingIntent == null && plan.deleteEverywhereLocalIds.isNotEmpty()) {
            dao.deleteLinksByLocalIds(plan.deleteEverywhereLocalIds)
            refreshLocalMedia()
        }
        pendingIntent
    }

    suspend fun onSystemLocalDeleteConfirmed(localIds: List<Long>) {
        if (localIds.isNotEmpty()) {
            dao.deleteLinksByLocalIds(localIds)
        }
        refreshLocalMedia()
    }

    suspend fun fetchExif(serverId: String): Result<AssetExifResponse> = runCatching {
        apiClient.fetchExif(serverId)
    }

    suspend fun searchUnified(
        query: String,
        currentTimeline: List<UnifiedPhoto>
    ): List<UnifiedPhoto> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        settingsStore.addRecentSearch(clean)

        val serverMatchedIds: Set<String> = if (settingsStore.settings.value.isPaired) {
            runCatching { apiClient.search(clean).assetIds.toSet() }.getOrDefault(emptySet())
        } else {
            emptySet()
        }

        val tokens = clean.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        val dateFmt = java.text.SimpleDateFormat("yyyy년 M월 d일 yyyy-MM-dd", java.util.Locale.KOREA)

        return currentTimeline.filter { item ->
            if (item.serverId != null && item.serverId in serverMatchedIds) {
                return@filter true
            }
            val dateText = dateFmt.format(java.util.Date(item.createdAt)).lowercase()
            val haystack = buildString {
                append(item.filename.lowercase()).append(' ')
                append(dateText).append(' ')
                if (item.locationName != null) append(item.locationName.lowercase()).append(' ')
                if (item.cameraModel != null) append(item.cameraModel.lowercase()).append(' ')
                if (item.cameraMake != null) append(item.cameraMake.lowercase()).append(' ')
                for (s in item.sceneLabels) append(s.lowercase()).append(' ')
                if (item.isFavorite) append("즐겨찾기 하트 ")
                if (item.isVideo) append("동영상 비디오 ")
                if (item.isLivePhoto) append("라이브 live ")
                if (item.isScreenshot) append("스크린샷 캡처 ")
                if (item.storageState == StorageState.LOCAL_ONLY) append("로컬 미업로드 기기 ")
            }
            tokens.all { haystack.contains(it) }
        }
    }
}
