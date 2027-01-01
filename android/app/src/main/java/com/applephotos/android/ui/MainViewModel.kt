package com.applephotos.android.ui

import android.app.Application
import android.app.PendingIntent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.applephotos.android.MacPhotosApp
import com.applephotos.android.data.local.AppSettings
import com.applephotos.android.data.local.ServerAlbumEntity
import com.applephotos.android.data.local.ServerFolderEntity
import com.applephotos.android.data.repository.TimelineMerger
import com.applephotos.android.model.AssetExifResponse
import com.applephotos.android.model.ConnectionStatus
import com.applephotos.android.model.DeletePlan
import com.applephotos.android.model.DiscoveredServer
import com.applephotos.android.model.GridDensity
import com.applephotos.android.model.QRPairingPayload
import com.applephotos.android.model.SearchSuggestionsResponse
import com.applephotos.android.model.SmartMediaTypeDTO
import com.applephotos.android.model.SortDirection
import com.applephotos.android.model.StorageState
import com.applephotos.android.model.ThemePreference
import com.applephotos.android.model.TimelineFilter
import com.applephotos.android.model.UnifiedPhoto
import com.applephotos.android.model.UploadProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface ViewerContext {
    data object MainTimeline : ViewerContext
    data class Album(val albumId: String, val title: String) : ViewerContext
    data class SmartMedia(val key: String, val title: String) : ViewerContext
    data object SearchResults : ViewerContext
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MacPhotosApp
    val repository = app.repository
    val settingsStore = app.settingsStore

    val settings: StateFlow<AppSettings> = settingsStore.settings
    val connectionStatus: StateFlow<ConnectionStatus> = repository.connectionStatus
    val isOnline: StateFlow<Boolean> = repository.isOnline
    val isSyncing: StateFlow<Boolean> = repository.isSyncing
    val uploadProgress: StateFlow<UploadProgress> = repository.uploadProgress
    val albums: StateFlow<List<ServerAlbumEntity>> = repository.albumsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val folders: StateFlow<List<ServerFolderEntity>> = repository.foldersFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val smartMediaTypes: StateFlow<List<SmartMediaTypeDTO>> = repository.smartMediaTypes
    val searchSuggestions: StateFlow<SearchSuggestionsResponse> = repository.searchSuggestions

    val discoveredServers: StateFlow<List<DiscoveredServer>> = repository.discoveredServers

    private val _timelineFilter = MutableStateFlow(TimelineFilter.ALL)
    val timelineFilter: StateFlow<TimelineFilter> = _timelineFilter.asStateFlow()

    private val sortDirectionFlow = settings
        .map { it.sortDirection }
        .distinctUntilChanged()

    val allUnifiedPhotos: StateFlow<List<UnifiedPhoto>> = combine(
        repository.serverAssetsFlow,
        repository.localMediaFlow,
        repository.localLinksFlow,
        sortDirectionFlow
    ) { srv, loc, links, sortDir ->
        TimelineMerger.merge(
            serverAssets = srv,
            localItems = loc,
            explicitLinks = links,
            sortDirection = sortDir,
            filter = TimelineFilter.ALL
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filteredTimelinePhotos: StateFlow<List<UnifiedPhoto>> = combine(
        allUnifiedPhotos,
        _timelineFilter
    ) { all, filter ->
        when (filter) {
            TimelineFilter.ALL -> all
            TimelineFilter.SERVER -> all.filter { it.storageState != StorageState.LOCAL_ONLY }
            TimelineFilter.LOCAL_UNUPLOADED -> all.filter { it.storageState == StorageState.LOCAL_ONLY }
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Multi-selection state
    private val _isSelectionMode = MutableStateFlow(false)
    val isSelectionMode: StateFlow<Boolean> = _isSelectionMode.asStateFlow()

    private val _selectedUids = MutableStateFlow<Set<String>>(emptySet())
    val selectedUids: StateFlow<Set<String>> = _selectedUids.asStateFlow()

    // Detail viewer state
    private val _activeViewerState = MutableStateFlow<Pair<List<UnifiedPhoto>, Int>?>(null)
    val activeViewerState: StateFlow<Pair<List<UnifiedPhoto>, Int>?> = _activeViewerState.asStateFlow()

    // Search state
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchResults = MutableStateFlow<List<UnifiedPhoto>>(emptyList())
    val searchResults: StateFlow<List<UnifiedPhoto>> = _searchResults.asStateFlow()

    // Active Delete Plan Sheet
    private val _activeDeletePlan = MutableStateFlow<DeletePlan?>(null)
    val activeDeletePlan: StateFlow<DeletePlan?> = _activeDeletePlan.asStateFlow()

    private var pendingSystemDeleteLocalIds: List<Long> = emptyList()

    // Events (toast messages, system delete intent sender, share URIs)
    private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toastEvents: SharedFlow<String> = _toastEvents.asSharedFlow()

    private val _systemDeleteIntentEvents = MutableSharedFlow<PendingIntent>(extraBufferCapacity = 1)
    val systemDeleteIntentEvents: SharedFlow<PendingIntent> = _systemDeleteIntentEvents.asSharedFlow()

    private val _shareUrisEvents = MutableSharedFlow<List<Uri>>(extraBufferCapacity = 1)
    val shareUrisEvents: SharedFlow<List<Uri>> = _shareUrisEvents.asSharedFlow()

    init {
        viewModelScope.launch {
            repository.refreshLocalMedia()
        }
    }

    fun onAppForegrounded() {
        viewModelScope.launch {
            repository.refreshLocalMedia()
        }
        repository.onAppForegrounded()
    }

    fun onAppBackgrounded() {
        repository.onAppBackgrounded()
    }

    fun onMediaPermissionGranted() {
        viewModelScope.launch {
            repository.refreshLocalMedia()
        }
    }

    fun refreshAll(forceFull: Boolean = false) {
        viewModelScope.launch {
            repository.refreshLocalMedia()
            if (settings.value.isPaired) {
                repository.syncFromServer(forceFull = forceFull).onFailure { err ->
                    _toastEvents.tryEmit(err.message ?: "오프라인 캐시 모드: 맥 서버에 연결할 수 없습니다.")
                }
            }
        }
    }

    fun reconnectNow() {
        repository.reconnectNow()
        _toastEvents.tryEmit("맥 서버 연결을 다시 확인합니다...")
    }

    fun switchPreferredRoute(preferTailscale: Boolean) {
        repository.switchPreferredRoute(preferTailscale)
        _toastEvents.tryEmit(
            if (preferTailscale) "Tailscale 원격 경로로 전환합니다." else "로컬 Wi-Fi 경로로 전환합니다."
        )
    }

    fun updateLanHost(host: String) {
        val clean = host.trim()
        if (clean.isBlank()) return
        repository.updateLanHostAndReconnect(clean)
        _toastEvents.tryEmit("로컬 Wi-Fi 주소를 저장하고 재연결합니다.")
    }

    fun updateTailscaleHost(host: String) {
        repository.updateTailscaleHostAndReconnect(host.trim())
        _toastEvents.tryEmit("Tailscale 주소를 저장했습니다.")
    }

    fun unpairServer() {
        repository.unpair()
        _toastEvents.tryEmit("맥 서버 연결을 해제했습니다.")
    }

    fun setTimelineFilter(filter: TimelineFilter) {
        _timelineFilter.value = filter
    }

    fun setGridDensity(density: GridDensity) {
        settingsStore.setGridDensity(density)
    }

    fun setSquareGrid(square: Boolean) {
        settingsStore.setSquareGrid(square)
    }

    fun setSortDirection(direction: SortDirection) {
        settingsStore.setSortDirection(direction)
    }

    fun setThemePreference(pref: ThemePreference) {
        settingsStore.setThemePreference(pref)
    }

    fun setIncludeAllLocalFolders(includeAll: Boolean) {
        settingsStore.setIncludeAllLocalFolders(includeAll)
        viewModelScope.launch { repository.refreshLocalMedia() }
    }

    // Selection controls
    fun enterSelectionMode(initialUid: String? = null) {
        _isSelectionMode.value = true
        _selectedUids.value = if (initialUid != null) setOf(initialUid) else emptySet()
    }

    fun exitSelectionMode() {
        _isSelectionMode.value = false
        _selectedUids.value = emptySet()
    }

    fun toggleSelection(uid: String) {
        val cur = _selectedUids.value.toMutableSet()
        if (!cur.add(uid)) cur.remove(uid)
        _selectedUids.value = cur
        if (!_isSelectionMode.value && cur.isNotEmpty()) {
            _isSelectionMode.value = true
        }
    }

    fun selectRange(uids: Collection<String>) {
        if (!_isSelectionMode.value) _isSelectionMode.value = true
        _selectedUids.value = _selectedUids.value + uids
    }

    // Viewer navigation
    fun openViewer(list: List<UnifiedPhoto>, index: Int) {
        if (list.isEmpty()) return
        _activeViewerState.value = list to index.coerceIn(0, list.lastIndex)
    }

    fun closeViewer() {
        _activeViewerState.value = null
    }

    // Pairing
    fun parseQrPayload(raw: String): QRPairingPayload? = repository.parseQrPayload(raw)

    fun pairServer(
        lanHost: String,
        tailscaleHost: String?,
        port: Int,
        pin: String,
        certFingerprint: String? = null,
        onSuccess: () -> Unit
    ) {
        viewModelScope.launch {
            repository.pairWithServer(lanHost, tailscaleHost, port, pin, certFingerprint)
                .onSuccess { name ->
                    _toastEvents.tryEmit("$name 보관함과 보안 연결되었습니다.")
                    onSuccess()
                }
                .onFailure { err ->
                    _toastEvents.tryEmit(err.message ?: "페어링에 실패했습니다.")
                }
        }
    }

    // Mutations
    fun toggleFavorite(photos: List<UnifiedPhoto>) {
        if (photos.isEmpty()) return
        val nextFav = photos.any { !it.isFavorite }
        viewModelScope.launch {
            repository.toggleFavorite(photos, nextFav)
                .onFailure { _toastEvents.tryEmit(it.message ?: "즐겨찾기 변경 실패") }
        }
    }

    fun createAlbum(title: String, initialPhotos: List<UnifiedPhoto> = emptyList()) {
        viewModelScope.launch {
            repository.createAlbum(title, initialPhotos)
                .onSuccess {
                    _toastEvents.tryEmit("'$title' 앨범을 생성했습니다.")
                    exitSelectionMode()
                }
                .onFailure { _toastEvents.tryEmit(it.message ?: "앨범 생성 실패") }
        }
    }

    fun addPhotosToAlbum(albumId: String, albumTitle: String, photos: List<UnifiedPhoto>) {
        viewModelScope.launch {
            repository.addPhotosToAlbum(albumId, photos)
                .onSuccess { count ->
                    _toastEvents.tryEmit("'$albumTitle' 앨범에 ${count}장을 추가했습니다.")
                    exitSelectionMode()
                }
                .onFailure { _toastEvents.tryEmit(it.message ?: "앨범 추가 실패") }
        }
    }

    fun removePhotosFromAlbum(albumId: String, photos: List<UnifiedPhoto>) {
        viewModelScope.launch {
            repository.removePhotosFromAlbum(albumId, photos)
                .onSuccess { count ->
                    _toastEvents.tryEmit("앨범에서 ${count}장을 제거했습니다.")
                    exitSelectionMode()
                }
                .onFailure { _toastEvents.tryEmit(it.message ?: "앨범 제거 실패") }
        }
    }

    fun uploadUris(uris: List<Uri>, targetAlbumId: String?) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            repository.uploadUrisToMac(uris, targetAlbumId)
                .onSuccess { count ->
                    _toastEvents.tryEmit("맥 사진 보관함에 ${count}개 항목을 업로드했습니다.")
                    exitSelectionMode()
                }
                .onFailure { _toastEvents.tryEmit(it.message ?: "업로드 실패") }
        }
    }

    fun uploadSelectedLocalPhotos(photos: List<UnifiedPhoto>, targetAlbumId: String? = null) {
        val uris = photos
            .filter { it.storageState == StorageState.LOCAL_ONLY && !it.localContentUri.isNullOrBlank() }
            .map { Uri.parse(it.localContentUri) }
        if (uris.isEmpty()) {
            _toastEvents.tryEmit("선택한 항목이 이미 맥 서버에 있습니다.")
            return
        }
        uploadUris(uris, targetAlbumId)
    }

    fun downloadPhotosToDevice(photos: List<UnifiedPhoto>) {
        viewModelScope.launch {
            repository.downloadToDevice(photos)
                .onSuccess { count ->
                    if (count > 0) {
                        _toastEvents.tryEmit("안드로이드 갤러리에 원본 ${count}개를 저장했습니다.")
                    } else {
                        _toastEvents.tryEmit("이미 이 기기에 저장된 항목입니다.")
                    }
                    exitSelectionMode()
                }
                .onFailure { _toastEvents.tryEmit(it.message ?: "다운로드 실패") }
        }
    }

    fun sharePhotos(photos: List<UnifiedPhoto>) {
        viewModelScope.launch {
            repository.prepareShareUris(photos)
                .onSuccess { uris ->
                    if (uris.isNotEmpty()) _shareUrisEvents.tryEmit(uris)
                }
                .onFailure { _toastEvents.tryEmit(it.message ?: "공유 파일 준비 실패") }
        }
    }

    // Dual-Deletion workflow
    fun promptDelete(photos: List<UnifiedPhoto>) {
        if (photos.isEmpty()) return
        _activeDeletePlan.value = TimelineMerger.buildDeletePlan(photos)
    }

    fun dismissDeletePrompt() {
        _activeDeletePlan.value = null
    }

    fun confirmDeleteDeviceOnly() {
        val plan = _activeDeletePlan.value ?: return
        _activeDeletePlan.value = null
        viewModelScope.launch {
            repository.requestDeleteFromDeviceOnly(plan)
                .onSuccess { pendingIntent ->
                    if (pendingIntent != null) {
                        pendingSystemDeleteLocalIds = plan.deviceOnlyTargets.mapNotNull { it.localId }
                        _systemDeleteIntentEvents.tryEmit(pendingIntent)
                    } else {
                        _toastEvents.tryEmit("기기에서 ${plan.deviceOnlyTargets.size}장을 삭제했습니다 (맥 서버에 유지됨).")
                        exitSelectionMode()
                    }
                }
                .onFailure { _toastEvents.tryEmit(it.message ?: "기기 삭제 실패") }
        }
    }

    fun confirmDeleteEverywhere() {
        val plan = _activeDeletePlan.value ?: return
        _activeDeletePlan.value = null
        viewModelScope.launch {
            repository.requestDeleteEverywhere(plan)
                .onSuccess { pendingIntent ->
                    exitSelectionMode()
                    closeViewer()
                    if (pendingIntent != null) {
                        pendingSystemDeleteLocalIds = plan.deleteEverywhereLocalIds
                        _systemDeleteIntentEvents.tryEmit(pendingIntent)
                    } else {
                        _toastEvents.tryEmit("삭제를 완료했습니다.")
                    }
                }
                .onFailure { _toastEvents.tryEmit(it.message ?: "삭제 실패") }
        }
    }

    fun onSystemDeleteCompleted(granted: Boolean) {
        val ids = pendingSystemDeleteLocalIds
        pendingSystemDeleteLocalIds = emptyList()
        if (granted) {
            viewModelScope.launch {
                repository.onSystemLocalDeleteConfirmed(ids)
                exitSelectionMode()
                _toastEvents.tryEmit("기기 저장소에서 삭제를 완료했습니다.")
            }
        }
    }

    // Search
    fun updateSearchQuery(q: String) {
        _searchQuery.value = q
        if (q.isBlank()) {
            _searchResults.value = emptyList()
            return
        }
        viewModelScope.launch {
            _searchResults.value = repository.searchUnified(q, allUnifiedPhotos.value)
        }
    }

    suspend fun loadExif(serverId: String): AssetExifResponse? =
        repository.fetchExif(serverId).getOrNull()

    fun clearImageDiskCache(onDone: () -> Unit) {
        viewModelScope.launch {
            runCatching { app.imageLoader.diskCache?.clear() }
            onDone()
            _toastEvents.tryEmit("썸네일 캐시를 비웠습니다.")
        }
    }
}
