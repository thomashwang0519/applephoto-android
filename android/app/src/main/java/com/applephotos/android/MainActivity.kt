package com.applephotos.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.applephotos.android.model.UnifiedPhoto
import com.applephotos.android.ui.MainViewModel
import com.applephotos.android.ui.components.AlbumPickerSheet
import com.applephotos.android.ui.components.ConnectionStatusSheet
import com.applephotos.android.ui.components.CreateAlbumDialog
import com.applephotos.android.ui.components.DeleteActionSheet
import com.applephotos.android.ui.components.FloatingPillTabBar
import com.applephotos.android.ui.components.MainTab
import com.applephotos.android.ui.components.UploadProgressBanner
import com.applephotos.android.ui.screens.AlbumsScreen
import com.applephotos.android.ui.screens.LibraryScreen
import com.applephotos.android.ui.screens.PairingModalSheet
import com.applephotos.android.ui.screens.PhotoDetailViewer
import com.applephotos.android.ui.screens.SearchScreen
import com.applephotos.android.ui.screens.SettingsModalSheet
import com.applephotos.android.ui.theme.ApplePhotosTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: MainViewModel = viewModel()
            val settings by vm.settings.collectAsState()

            ApplePhotosTheme(themePreference = settings.themePreference) {
                MacPhotosRootApp(vm = vm)
            }
        }
    }
}

@Composable
private fun MacPhotosRootApp(vm: MainViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val timelinePhotos by vm.filteredTimelinePhotos.collectAsState()
    val allPhotos by vm.allUnifiedPhotos.collectAsState()
    val timelineFilter by vm.timelineFilter.collectAsState()
    val albums by vm.albums.collectAsState()
    val folders by vm.folders.collectAsState()
    val smartMediaTypes by vm.smartMediaTypes.collectAsState()
    val suggestions by vm.searchSuggestions.collectAsState()
    val searchQuery by vm.searchQuery.collectAsState()
    val searchResults by vm.searchResults.collectAsState()
    val connectionStatus by vm.connectionStatus.collectAsState()
    val uploadProgress by vm.uploadProgress.collectAsState()
    val isSelectionMode by vm.isSelectionMode.collectAsState()
    val selectedUids by vm.selectedUids.collectAsState()
    val viewerState by vm.activeViewerState.collectAsState()
    val deletePlan by vm.activeDeletePlan.collectAsState()
    val discoveredServers by vm.discoveredServers.collectAsState()

    var currentTab by remember { mutableStateOf(MainTab.LIBRARY) }
    var showConnectionSheet by remember { mutableStateOf(false) }
    var showPairingSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showCreateAlbumDialog by remember { mutableStateOf(false) }
    var photosPendingNewAlbum by remember { mutableStateOf<List<UnifiedPhoto>>(emptyList()) }
    var photosPendingAlbumPick by remember { mutableStateOf<List<UnifiedPhoto>?>(null) }
    var pendingUploadUris by remember { mutableStateOf<List<Uri>?>(null) }
    var directUploadAlbumId by remember { mutableStateOf<String?>(null) }

    // Automatically reconnect live SSE stream & sync whenever app enters foreground
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.onAppForegrounded()
                Lifecycle.Event.ON_STOP -> vm.onAppBackgrounded()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.onAppBackgrounded()
        }
    }

    // Request Android local photo permissions on first launch for unified timeline
    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        vm.onMediaPermissionGranted()
    }
    LaunchedEffect(Unit) {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        mediaPermLauncher.launch(perms)
    }

    // Android System Photo Picker for manual upload to Mac
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val preselectedAlbum = directUploadAlbumId
            directUploadAlbumId = null
            if (preselectedAlbum != null) {
                vm.uploadUris(uris, preselectedAlbum)
            } else {
                pendingUploadUris = uris
            }
        }
    }

    // Android 11+ MediaStore.createDeleteRequest confirmation launcher
    val systemDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        vm.onSystemDeleteCompleted(result.resultCode == Activity.RESULT_OK)
    }

    LaunchedEffect(Unit) {
        vm.toastEvents.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        vm.systemDeleteIntentEvents.collect { pendingIntent ->
            val req = IntentSenderRequest.Builder(pendingIntent.intentSender).build()
            systemDeleteLauncher.launch(req)
        }
    }

    LaunchedEffect(Unit) {
        vm.shareUrisEvents.collect { uris ->
            if (uris.isEmpty()) return@collect
            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = "*/*"
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            context.startActivity(Intent.createChooser(intent, "사진 공유"))
        }
    }

    BackHandler(enabled = isSelectionMode) {
        vm.exitSelectionMode()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (currentTab) {
            MainTab.LIBRARY -> LibraryScreen(
                photos = timelinePhotos,
                settings = settings,
                timelineFilter = timelineFilter,
                connectionStatus = connectionStatus,
                isSelectionMode = isSelectionMode,
                selectedUids = selectedUids,
                apiClient = vm.repository.apiClient,
                onSelectFilter = vm::setTimelineFilter,
                onSelectDensity = vm::setGridDensity,
                onToggleSquareGrid = { vm.setSquareGrid(!settings.squareGrid) },
                onToggleSelectionMode = {
                    if (isSelectionMode) vm.exitSelectionMode() else vm.enterSelectionMode()
                },
                onToggleSelectPhoto = vm::toggleSelection,
                onDragSelectRange = vm::selectRange,
                onOpenPhoto = { idx, _ -> vm.openViewer(timelinePhotos, idx) },
                onOpenConnectionStatus = { showConnectionSheet = true },
                onOpenSettings = { showSettingsSheet = true },
                onOpenPairing = { showPairingSheet = true },
                onRefresh = { vm.refreshAll() },
                onUploadSelectedLocal = { selected ->
                    val localUris = selected
                        .mapNotNull { it.localContentUri?.let(Uri::parse) }
                    if (localUris.isNotEmpty()) pendingUploadUris = localUris
                },
                onShareSelected = vm::sharePhotos,
                onDownloadSelected = vm::downloadPhotosToDevice,
                onFavoriteSelected = vm::toggleFavorite,
                onAddSelectedToAlbum = { selected -> photosPendingAlbumPick = selected },
                onDeleteSelected = vm::promptDelete
            )

            MainTab.ALBUMS -> AlbumsScreen(
                allPhotos = allPhotos,
                albums = albums,
                folders = folders,
                smartMediaTypes = smartMediaTypes,
                settings = settings,
                connectionStatus = connectionStatus,
                isSelectionMode = isSelectionMode,
                selectedUids = selectedUids,
                apiClient = vm.repository.apiClient,
                onOpenConnectionStatus = {
                    if (settings.isPaired) showConnectionSheet = true else showPairingSheet = true
                },
                onCreateAlbumClick = {
                    photosPendingNewAlbum = emptyList()
                    showCreateAlbumDialog = true
                },
                onManualUploadClick = { targetAlbumId ->
                    if (!settings.isPaired) {
                        showPairingSheet = true
                    } else {
                        directUploadAlbumId = targetAlbumId
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                        )
                    }
                },
                onOpenPhoto = { list, idx -> vm.openViewer(list, idx) },
                onToggleSelectionMode = {
                    if (isSelectionMode) vm.exitSelectionMode() else vm.enterSelectionMode()
                },
                onToggleSelectPhoto = vm::toggleSelection,
                onDragSelectRange = vm::selectRange,
                onRemoveFromAlbum = vm::removePhotosFromAlbum,
                onDeleteSelected = vm::promptDelete
            )

            MainTab.SEARCH -> SearchScreen(
                query = searchQuery,
                results = searchResults,
                suggestions = suggestions,
                settings = settings,
                connectionStatus = connectionStatus,
                apiClient = vm.repository.apiClient,
                onOpenConnectionStatus = {
                    if (settings.isPaired) showConnectionSheet = true else showPairingSheet = true
                },
                onQueryChange = vm::updateSearchQuery,
                onClearRecentSearches = vm.settingsStore::clearRecentSearches,
                onOpenPhoto = { list, idx -> vm.openViewer(list, idx) }
            )
        }

        // Non-blocking floating upload progress banner
        UploadProgressBanner(
            progress = uploadProgress,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
        )

        // Bottom Floating Pill Tab Bar ('보관함' / '앨범' / '검색')
        if (!isSelectionMode && viewerState == null) {
            FloatingPillTabBar(
                selectedTab = currentTab,
                onSelectTab = { next ->
                    vm.exitSelectionMode()
                    currentTab = next
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
            )
        }

        // Full-Screen Immersive Detail Viewer
        val activeViewer = viewerState
        if (activeViewer != null) {
            // Keep viewer items live-synced with latest favorite/storageState changes
            val uidMap = remember(allPhotos) { allPhotos.associateBy { it.uid } }
            val liveViewerList = remember(activeViewer.first, uidMap) {
                activeViewer.first.map { uidMap[it.uid] ?: it }
            }
            if (liveViewerList.isEmpty()) {
                vm.closeViewer()
            } else {
                PhotoDetailViewer(
                    photos = liveViewerList,
                    initialIndex = activeViewer.second,
                    apiClient = vm.repository.apiClient,
                    loadExif = vm::loadExif,
                    onClose = vm::closeViewer,
                    onToggleFavorite = { vm.toggleFavorite(listOf(it)) },
                    onShare = { vm.sharePhotos(listOf(it)) },
                    onDownload = { vm.downloadPhotosToDevice(listOf(it)) },
                    onUploadLocal = { photo ->
                        if (!settings.isPaired) {
                            showPairingSheet = true
                        } else {
                            vm.uploadSelectedLocalPhotos(listOf(photo))
                        }
                    },
                    onAddToAlbum = { photosPendingAlbumPick = listOf(it) },
                    onDelete = { vm.promptDelete(listOf(it)) }
                )
            }
        }
    }

    // Dual-Option Delete Action Sheet ('안드로이드 기기에서만 삭제' vs '서버와 안드로이드 모두 삭제')
    val activePlan = deletePlan
    if (activePlan != null) {
        DeleteActionSheet(
            plan = activePlan,
            onDeleteDeviceOnly = vm::confirmDeleteDeviceOnly,
            onDeleteEverywhere = vm::confirmDeleteEverywhere,
            onDismiss = vm::dismissDeletePrompt
        )
    }

    // Add selected photos to album picker sheet
    val toAlbumPhotos = photosPendingAlbumPick
    if (toAlbumPhotos != null) {
        AlbumPickerSheet(
            title = "앨범에 추가",
            albums = albums,
            includeLibraryRootOption = false,
            onSelectAlbum = { album ->
                photosPendingAlbumPick = null
                vm.addPhotosToAlbum(album.id, album.title, toAlbumPhotos)
            },
            onCreateNewAlbum = {
                photosPendingNewAlbum = toAlbumPhotos
                photosPendingAlbumPick = null
                showCreateAlbumDialog = true
            },
            onDismiss = { photosPendingAlbumPick = null }
        )
    }

    // Upload target album chooser sheet (Library Root vs Specific Album)
    val uploadUris = pendingUploadUris
    if (uploadUris != null) {
        AlbumPickerSheet(
            title = "맥 사진 보관함 업로드 위치 선택 (${uploadUris.size}개)",
            albums = albums,
            includeLibraryRootOption = true,
            onSelectLibraryRoot = {
                pendingUploadUris = null
                vm.uploadUris(uploadUris, targetAlbumId = null)
            },
            onSelectAlbum = { album ->
                pendingUploadUris = null
                vm.uploadUris(uploadUris, targetAlbumId = album.id)
            },
            onCreateNewAlbum = {
                showCreateAlbumDialog = true
            },
            onDismiss = { pendingUploadUris = null }
        )
    }

    if (showCreateAlbumDialog) {
        CreateAlbumDialog(
            onConfirm = { newTitle ->
                showCreateAlbumDialog = false
                vm.createAlbum(newTitle, photosPendingNewAlbum)
                photosPendingNewAlbum = emptyList()
            },
            onDismiss = {
                showCreateAlbumDialog = false
                photosPendingNewAlbum = emptyList()
            }
        )
    }

    if (showConnectionSheet) {
        ConnectionStatusSheet(
            status = connectionStatus,
            settings = settings,
            onSyncNow = { vm.refreshAll(forceFull = false) },
            onForceFullSync = { vm.refreshAll(forceFull = true) },
            onReconnectNow = vm::reconnectNow,
            onSwitchRoute = vm::switchPreferredRoute,
            onOpenPairing = {
                showConnectionSheet = false
                showPairingSheet = true
            },
            onOpenSettings = {
                showConnectionSheet = false
                showSettingsSheet = true
            },
            onDismiss = { showConnectionSheet = false }
        )
    }

    if (showPairingSheet) {
        PairingModalSheet(
            discoveredServers = discoveredServers,
            initialHost = settings.lanHost,
            initialTailscaleHost = settings.tailscaleHost,
            initialPort = settings.port,
            parseQr = vm::parseQrPayload,
            onPair = { lan, ts, port, pin, certFp ->
                vm.pairServer(lan, ts, port, pin, certFp) {
                    showPairingSheet = false
                }
            },
            onDismiss = { showPairingSheet = false }
        )
    }

    if (showSettingsSheet) {
        SettingsModalSheet(
            settings = settings,
            connectionStatus = connectionStatus,
            onChangeSortDirection = vm::setSortDirection,
            onChangeTheme = vm::setThemePreference,
            onToggleIncludeAllFolders = vm::setIncludeAllLocalFolders,
            onTogglePreferTailscale = vm::switchPreferredRoute,
            onSaveLanHost = vm::updateLanHost,
            onSaveTailscaleHost = vm::updateTailscaleHost,
            onOpenConnectionStatus = {
                showSettingsSheet = false
                showConnectionSheet = true
            },
            onClearThumbnailCache = { vm.clearImageDiskCache {} },
            onOpenPairing = {
                showSettingsSheet = false
                showPairingSheet = true
            },
            onUnpair = {
                vm.unpairServer()
                showSettingsSheet = false
            },
            onDismiss = { showSettingsSheet = false }
        )
    }
}
