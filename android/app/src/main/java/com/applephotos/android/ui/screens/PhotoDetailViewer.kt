package com.applephotos.android.ui.screens

import android.net.Uri
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MotionPhotosOn
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.applephotos.android.data.network.PhotosApiClient
import com.applephotos.android.model.AssetExifResponse
import com.applephotos.android.model.StorageState
import com.applephotos.android.model.UnifiedPhoto
import com.applephotos.android.ui.components.FormatUtils
import com.applephotos.android.ui.components.GlassPillSurface
import com.applephotos.android.ui.theme.LocalAppleColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun PhotoDetailViewer(
    photos: List<UnifiedPhoto>,
    initialIndex: Int,
    apiClient: PhotosApiClient,
    loadExif: suspend (String) -> AssetExifResponse?,
    onClose: () -> Unit,
    onToggleFavorite: (UnifiedPhoto) -> Unit,
    onShare: (UnifiedPhoto) -> Unit,
    onDownload: (UnifiedPhoto) -> Unit,
    onUploadLocal: (UnifiedPhoto) -> Unit,
    onAddToAlbum: (UnifiedPhoto) -> Unit,
    onDelete: (UnifiedPhoto) -> Unit
) {
    BackHandler(onBack = onClose)
    if (photos.isEmpty()) return

    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, photos.lastIndex),
        pageCount = { photos.size }
    )
    val filmstripState = rememberLazyListState()

    var immersiveMode by remember { mutableStateOf(false) }
    var showExifSheet by remember { mutableStateOf(false) }
    var shareMenuExpanded by remember { mutableStateOf(false) }
    var verticalDragOffset by remember { mutableFloatStateOf(0f) }

    val currentPhoto = photos.getOrNull(pagerState.currentPage) ?: photos.first()

    LaunchedEffect(pagerState.currentPage) {
        val target = (pagerState.currentPage - 3).coerceAtLeast(0)
        filmstripState.animateScrollToItem(target)
    }

    val backdropAlpha = (1f - (verticalDragOffset.coerceAtLeast(0f) / 900f)).coerceIn(0.25f, 1f)
    val dragScale = (1f - (verticalDragOffset.coerceAtLeast(0f) / 2800f)).coerceIn(0.78f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = backdropAlpha))
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .offset { IntOffset(0, verticalDragOffset.coerceAtLeast(0f).roundToInt()) }
                .graphicsLayer {
                    scaleX = dragScale
                    scaleY = dragScale
                }
        ) { page ->
            val item = photos[page]
            ViewerMediaPage(
                photo = item,
                isActivePage = page == pagerState.currentPage,
                apiClient = apiClient,
                onSingleTap = { immersiveMode = !immersiveMode },
                onVerticalDragDelta = { dy ->
                    verticalDragOffset += dy
                },
                onVerticalDragEnd = {
                    when {
                        verticalDragOffset > 210f -> onClose()
                        verticalDragOffset < -160f -> {
                            verticalDragOffset = 0f
                            showExifSheet = true
                        }
                        else -> verticalDragOffset = 0f
                    }
                }
            )
        }

        // Top Gradient Header Bar with frosted back pill
        AnimatedVisibility(
            visible = !immersiveMode && verticalDragOffset <= 20f,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                GlassPillSurface(
                    darkGlass = true,
                    modifier = Modifier.clickable(onClick = onClose)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "뒤로",
                        tint = Color.White,
                        modifier = Modifier
                            .padding(8.dp)
                            .size(20.dp)
                    )
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = FormatUtils.formatFullDateTime(currentPhoto.createdAt),
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    val subtitle = currentPhoto.locationName ?: when (currentPhoto.storageState) {
                        StorageState.SERVER_ONLY -> "맥 서버"
                        StorageState.SYNCED_BOTH -> "맥 서버 · 이 기기에 저장됨"
                        StorageState.LOCAL_ONLY -> "이 기기 (미업로드)"
                    }
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 11.sp
                    )
                }

                Spacer(Modifier.width(36.dp))
            }
        }

        // Bottom 2-Tier Chrome: Mini Filmstrip Scrubber + Dark Glass Floating 5-Action Pill
        AnimatedVisibility(
            visible = !immersiveMode && verticalDragOffset <= 20f,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))
                        )
                    )
                    .navigationBarsPadding()
                    .padding(top = 14.dp, bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Tier 1: Mini Filmstrip Scrubber
                LazyRow(
                    state = filmstripState,
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                ) {
                    itemsIndexed(photos, key = { _, p -> p.uid }) { idx, p ->
                        val isCurrent = idx == pagerState.currentPage
                        val thumbModel: Any? = p.localContentUri ?: p.serverId?.let { apiClient.thumbUrl(it, 200) }
                        AsyncImage(
                            model = thumbModel,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(if (isCurrent) 38.dp else 24.dp)
                                .height(if (isCurrent) 42.dp else 34.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .then(
                                    if (isCurrent) Modifier.border(1.5.dp, Color.White, RoundedCornerShape(4.dp))
                                    else Modifier
                                )
                                .clickable {
                                    scope.launch { pagerState.scrollToPage(idx) }
                                }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Tier 2: Floating Dark Frosted 5-Button Action Pill
                GlassPillSurface(darkGlass = true) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 1. Share / Download / Upload menu
                    Box {
                        IconButton(onClick = { shareMenuExpanded = true }) {
                            Icon(
                                imageVector = if (currentPhoto.storageState == StorageState.LOCAL_ONLY)
                                    Icons.Outlined.CloudUpload else Icons.Outlined.Share,
                                contentDescription = "공유 및 저장",
                                tint = Color(0xFF0A84FF)
                            )
                        }
                        DropdownMenu(
                            expanded = shareMenuExpanded,
                            onDismissRequest = { shareMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("다른 앱으로 공유") },
                                leadingIcon = { Icon(Icons.Outlined.Share, contentDescription = null) },
                                onClick = {
                                    shareMenuExpanded = false
                                    onShare(currentPhoto)
                                }
                            )
                            if (currentPhoto.storageState == StorageState.SERVER_ONLY) {
                                DropdownMenuItem(
                                    text = { Text("안드로이드 갤러리에 원본 저장") },
                                    leadingIcon = { Icon(Icons.Outlined.Download, contentDescription = null) },
                                    onClick = {
                                        shareMenuExpanded = false
                                        onDownload(currentPhoto)
                                    }
                                )
                            }
                            if (currentPhoto.storageState == StorageState.LOCAL_ONLY) {
                                DropdownMenuItem(
                                    text = { Text("맥 사진 보관함으로 업로드") },
                                    leadingIcon = { Icon(Icons.Outlined.CloudUpload, contentDescription = null) },
                                    onClick = {
                                        shareMenuExpanded = false
                                        onUploadLocal(currentPhoto)
                                    }
                                )
                            }
                        }
                    }

                    // 2. Favorite Heart
                    IconButton(onClick = { onToggleFavorite(currentPhoto) }) {
                        Icon(
                            imageVector = if (currentPhoto.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                            contentDescription = "즐겨찾기",
                            tint = if (currentPhoto.isFavorite) Color(0xFFFF375F) else Color.White
                        )
                    }

                    // 3. Info (EXIF Bottom Sheet)
                    IconButton(onClick = { showExifSheet = true }) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = "상세 정보",
                            tint = Color.White
                        )
                    }

                    // 4. Add to Album
                    IconButton(onClick = { onAddToAlbum(currentPhoto) }) {
                        Icon(
                            imageVector = Icons.Outlined.CreateNewFolder,
                            contentDescription = "앨범에 추가",
                            tint = Color.White
                        )
                    }

                    // 5. Dual Delete Action Sheet
                    IconButton(onClick = { onDelete(currentPhoto) }) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = "삭제",
                            tint = Color(0xFFFF453A)
                        )
                    }
                }
                }
            }
        }

        if (showExifSheet) {
            ExifInfoBottomSheet(
                photo = currentPhoto,
                loadExif = loadExif,
                onDownloadToDevice = {
                    showExifSheet = false
                    onDownload(currentPhoto)
                },
                onUploadToMac = {
                    showExifSheet = false
                    onUploadLocal(currentPhoto)
                },
                onDismiss = { showExifSheet = false }
            )
        }
    }
}

@Composable
private fun ViewerMediaPage(
    photo: UnifiedPhoto,
    isActivePage: Boolean,
    apiClient: PhotosApiClient,
    onSingleTap: () -> Unit,
    onVerticalDragDelta: (Float) -> Unit,
    onVerticalDragEnd: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    var scale by remember(photo.uid) { mutableFloatStateOf(1f) }
    var pan by remember(photo.uid) { mutableStateOf(Offset.Zero) }
    var isPlayingLivePhoto by remember(photo.uid) { mutableStateOf(false) }

    if (photo.isVideo) {
        VideoStreamPlayer(
            photo = photo,
            isActivePage = isActivePage,
            apiClient = apiClient,
            onTapToggleChrome = onSingleTap
        )
        return
    }

    val fullImageModel: Any? = remember(photo.serverId, photo.localContentUri) {
        photo.localContentUri ?: photo.serverId?.let { apiClient.fullImageUrl(it, download = false) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(photo.uid) {
                detectTapGestures(
                    onTap = { onSingleTap() },
                    onDoubleTap = {
                        if (scale > 1.1f) {
                            scale = 1f
                            pan = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    },
                    onLongPress = {
                        if (photo.isLivePhoto && photo.serverId != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            isPlayingLivePhoto = true
                        }
                    },
                    onPress = {
                        tryAwaitRelease()
                        isPlayingLivePhoto = false
                    }
                )
            }
            .pointerInput(photo.uid, scale) {
                if (scale <= 1.04f) {
                    detectVerticalDragGestures(
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            onVerticalDragDelta(dragAmount)
                        },
                        onDragEnd = { onVerticalDragEnd() },
                        onDragCancel = { onVerticalDragEnd() }
                    )
                } else {
                    detectTransformGestures { _, panChange, zoomChange, _ ->
                        val nextScale = (scale * zoomChange).coerceIn(1f, 5f)
                        scale = nextScale
                        pan = if (nextScale <= 1.02f) Offset.Zero else (pan + panChange)
                    }
                }
            }
    ) {
        AsyncImage(
            model = fullImageModel,
            contentDescription = photo.filename,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = pan.x
                    translationY = pan.y
                }
        )

        // Live Photo video overlay when long-pressed or badge tapped
        if (photo.isLivePhoto && photo.serverId != null && isPlayingLivePhoto && isActivePage) {
            LivePhotoVideoOverlay(
                liveUrl = apiClient.liveVideoUrl(photo.serverId),
                apiClient = apiClient,
                onFinished = { isPlayingLivePhoto = false }
            )
        }

        // Top-left LIVE capsule badge (always dark frosted glass for contrast)
        if (photo.isLivePhoto && photo.serverId != null) {
            GlassPillSurface(
                darkGlass = true,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 16.dp, top = 62.dp)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        isPlayingLivePhoto = !isPlayingLivePhoto
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MotionPhotosOn,
                        contentDescription = null,
                        tint = if (isPlayingLivePhoto) Color(0xFFFFD60A) else Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "LIVE",
                        color = if (isPlayingLivePhoto) Color(0xFFFFD60A) else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun LivePhotoVideoOverlay(
    liveUrl: String,
    apiClient: PhotosApiClient,
    onFinished: () -> Unit
) {
    val context = LocalContext.current
    val player = remember(liveUrl) {
        val okFactory = OkHttpDataSource.Factory(apiClient.okHttpClient)
        val mediaSourceFactory = DefaultMediaSourceFactory(DefaultDataSource.Factory(context, okFactory))
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .build().apply {
                setMediaItem(MediaItem.fromUri(liveUrl))
                playWhenReady = true
                prepare()
            }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    onFinished()
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                this.player = player
            }
        },
        modifier = Modifier.fillMaxSize()
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoStreamPlayer(
    photo: UnifiedPhoto,
    isActivePage: Boolean,
    apiClient: PhotosApiClient,
    onTapToggleChrome: () -> Unit
) {
    val context = LocalContext.current
    val streamUri = remember(photo.serverId, photo.localContentUri) {
        photo.localContentUri?.let(Uri::parse)
            ?: photo.serverId?.let { Uri.parse(apiClient.videoStreamUrl(it)) }
    }

    val player = remember(streamUri) {
        val okFactory = OkHttpDataSource.Factory(apiClient.okHttpClient)
        val mediaSourceFactory = DefaultMediaSourceFactory(DefaultDataSource.Factory(context, okFactory))
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .build().apply {
                if (streamUri != null) {
                    setMediaItem(MediaItem.fromUri(streamUri))
                    prepare()
                }
            }
    }

    var isPlaying by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(photo.durationMs.coerceAtLeast(1L)) }

    LaunchedEffect(isActivePage) {
        if (isActivePage) {
            player.playWhenReady = true
            isPlaying = true
        } else {
            player.pause()
            isPlaying = false
        }
    }

    LaunchedEffect(player, isActivePage) {
        while (isActivePage) {
            positionMs = player.currentPosition.coerceAtLeast(0L)
            if (player.duration > 0L) durationMs = player.duration
            isPlaying = player.isPlaying
            delay(250)
        }
    }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(onClick = onTapToggleChrome)
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    this.player = player
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Slim floating dark frosted video controls above filmstrip
        GlassPillSurface(
            darkGlass = true,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 18.dp, end = 18.dp, bottom = 126.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        if (player.isPlaying) player.pause() else player.play()
                        isPlaying = player.isPlaying
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        contentDescription = "재생/일시정지",
                        tint = Color.White
                    )
                }

                Text(
                    text = FormatUtils.formatDuration(positionMs),
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )

                Slider(
                    value = (positionMs.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f),
                    onValueChange = { frac ->
                        val seekTo = (frac * durationMs).toLong()
                        positionMs = seekTo
                        player.seekTo(seekTo)
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color(0xFF0A84FF),
                        inactiveTrackColor = Color.White.copy(alpha = 0.28f)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                )

                Text(
                    text = FormatUtils.formatDuration(durationMs),
                    color = Color.White.copy(alpha = 0.80f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )

                IconButton(
                    onClick = {
                        isMuted = !isMuted
                        player.volume = if (isMuted) 0f else 1f
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = if (isMuted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                        contentDescription = "음소거",
                        tint = Color.White
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ExifInfoBottomSheet(
    photo: UnifiedPhoto,
    loadExif: suspend (String) -> AssetExifResponse?,
    onDownloadToDevice: () -> Unit,
    onUploadToMac: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalAppleColors.current
    var exif by remember(photo.uid) { mutableStateOf<AssetExifResponse?>(null) }

    LaunchedEffect(photo.serverId) {
        if (photo.serverId != null) {
            exif = loadExif(photo.serverId)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.groupedBackground
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = FormatUtils.formatFullDateTime(photo.createdAt),
                color = colors.primaryText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )

            // Storage Status Card + Quick Action
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.cardBackground)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val statusLabel = when (photo.storageState) {
                    StorageState.SERVER_ONLY -> "보관 위치: 맥 서버 (.photoslibrary)"
                    StorageState.SYNCED_BOTH -> "보관 위치: 맥 서버 + 이 기기에 저장됨 (${FormatUtils.formatBytes(photo.localFileSize)})"
                    StorageState.LOCAL_ONLY -> "보관 위치: 이 기기에만 있음 (미업로드 · ${FormatUtils.formatBytes(photo.localFileSize)})"
                }
                Text(statusLabel, color = colors.primaryText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)

                if (photo.storageState == StorageState.SERVER_ONLY) {
                    Text(
                        text = "안드로이드 기기에 원본 다운로드",
                        color = colors.accentBlue,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { onDownloadToDevice() }
                    )
                } else if (photo.storageState == StorageState.LOCAL_ONLY) {
                    Text(
                        text = "맥 사진 보관함으로 업로드",
                        color = colors.accentBlue,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { onUploadToMac() }
                    )
                }
            }

            // Camera & EXIF Card (Apple Photos Camera Card style)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.cardBackground)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val camTitle = listOfNotNull(
                    exif?.cameraMake ?: photo.cameraMake,
                    exif?.cameraModel ?: photo.cameraModel
                ).joinToString(" ").ifBlank { photo.filename }

                Text(camTitle, color = colors.primaryText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                if (!exif?.lensModel.isNullOrBlank()) {
                    Text(exif!!.lensModel!!, color = colors.secondaryText, fontSize = 12.sp)
                }

                Text(
                    text = "${photo.filename} · ${photo.width} × ${photo.height} · ${FormatUtils.formatBytes(exif?.fileSize ?: photo.fileSize)}",
                    color = colors.secondaryText,
                    fontSize = 12.sp
                )

                val specs = listOfNotNull(
                    exif?.iso?.let { "ISO $it" },
                    exif?.focalLength,
                    exif?.fNumber,
                    exif?.exposureTime
                )
                if (specs.isNotEmpty()) {
                    HorizontalDivider(color = colors.separator)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        specs.forEach { sp ->
                            Text(sp, color = colors.secondaryText, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            // Location & Belonging Albums
            val locText = exif?.locationName ?: photo.locationName
            val albums = exif?.albums.orEmpty()
            if (!locText.isNullOrBlank() || albums.isNotEmpty() || photo.sceneLabels.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.cardBackground)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!locText.isNullOrBlank()) {
                        Text("촬영 장소: $locText", color = colors.primaryText, fontSize = 13.sp)
                    }
                    if (albums.isNotEmpty()) {
                        Text("포함된 앨범", color = colors.secondaryText, fontSize = 12.sp)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            albums.forEach { alb ->
                                Text(
                                    text = alb.title,
                                    color = colors.accentBlue,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(colors.accentBlue.copy(alpha = 0.12f))
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                    if (photo.sceneLabels.isNotEmpty()) {
                        Text("분석 태그: ${photo.sceneLabels.joinToString(", ")}", color = colors.secondaryText, fontSize = 12.sp)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}
