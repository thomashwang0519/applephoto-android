package com.applephotos.android.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.MotionPhotosOn
import androidx.compose.material.icons.outlined.Panorama
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.applephotos.android.data.local.AppSettings
import com.applephotos.android.data.local.ServerAlbumEntity
import com.applephotos.android.data.local.ServerFolderEntity
import com.applephotos.android.data.network.PhotosApiClient
import com.applephotos.android.model.ConnectionStatus
import com.applephotos.android.model.SmartMediaTypeDTO
import com.applephotos.android.model.SortDirection
import com.applephotos.android.model.StorageState
import com.applephotos.android.model.UnifiedPhoto
import com.applephotos.android.ui.components.ConnectionStatusBadge
import com.applephotos.android.ui.components.GlassPillSurface
import com.applephotos.android.ui.components.PhotoGridView
import com.applephotos.android.ui.theme.LocalAppleColors

private sealed interface AlbumsSubScreen {
    data object Root : AlbumsSubScreen
    data class FolderDetail(val folder: ServerFolderEntity) : AlbumsSubScreen
    data class AlbumDetail(val album: ServerAlbumEntity) : AlbumsSubScreen
    data class MediaTypeDetail(val key: String, val title: String) : AlbumsSubScreen
}

@Composable
fun AlbumsScreen(
    allPhotos: List<UnifiedPhoto>,
    albums: List<ServerAlbumEntity>,
    folders: List<ServerFolderEntity>,
    smartMediaTypes: List<SmartMediaTypeDTO>,
    settings: AppSettings,
    connectionStatus: ConnectionStatus,
    isSelectionMode: Boolean,
    selectedUids: Set<String>,
    apiClient: PhotosApiClient,
    onOpenConnectionStatus: () -> Unit,
    onCreateAlbumClick: () -> Unit,
    onManualUploadClick: (targetAlbumId: String?) -> Unit,
    onOpenPhoto: (List<UnifiedPhoto>, Int) -> Unit,
    onToggleSelectionMode: () -> Unit,
    onToggleSelectPhoto: (String) -> Unit,
    onDragSelectRange: (Collection<String>) -> Unit,
    onRemoveFromAlbum: (String, List<UnifiedPhoto>) -> Unit,
    onDeleteSelected: (List<UnifiedPhoto>) -> Unit
) {
    val colors = LocalAppleColors.current
    var subScreen by remember { mutableStateOf<AlbumsSubScreen>(AlbumsSubScreen.Root) }
    var plusMenuExpanded by remember { mutableStateOf(false) }

    BackHandler(enabled = subScreen != AlbumsSubScreen.Root) {
        if (isSelectionMode) {
            onToggleSelectionMode()
        } else {
            subScreen = AlbumsSubScreen.Root
        }
    }

    val photoByServerId = remember(allPhotos) {
        allPhotos.filter { it.serverId != null }.associateBy { it.serverId!! }
    }

    when (val current = subScreen) {
        is AlbumsSubScreen.AlbumDetail -> {
            val latestAlbum = albums.firstOrNull { it.id == current.album.id } ?: current.album
            val albumPhotos = remember(latestAlbum, photoByServerId) {
                latestAlbum.assetIds.mapNotNull { photoByServerId[it] }
            }
            CollectionGridDetailScreen(
                title = latestAlbum.title,
                albumId = latestAlbum.id,
                photos = albumPhotos,
                settings = settings,
                isSelectionMode = isSelectionMode,
                selectedUids = selectedUids,
                apiClient = apiClient,
                onBack = {
                    if (isSelectionMode) onToggleSelectionMode()
                    subScreen = AlbumsSubScreen.Root
                },
                onUploadHere = { onManualUploadClick(latestAlbum.id) },
                onOpenPhoto = { idx, _ -> onOpenPhoto(albumPhotos, idx) },
                onToggleSelectionMode = onToggleSelectionMode,
                onToggleSelectPhoto = onToggleSelectPhoto,
                onDragSelectRange = onDragSelectRange,
                onRemoveFromAlbum = { selected -> onRemoveFromAlbum(latestAlbum.id, selected) },
                onDeleteSelected = onDeleteSelected
            )
            return
        }

        is AlbumsSubScreen.MediaTypeDetail -> {
            val mediaPhotos = remember(current.key, allPhotos) {
                filterPhotosByMediaType(allPhotos, current.key)
            }
            CollectionGridDetailScreen(
                title = current.title,
                albumId = null,
                photos = mediaPhotos,
                settings = settings,
                isSelectionMode = isSelectionMode,
                selectedUids = selectedUids,
                apiClient = apiClient,
                onBack = {
                    if (isSelectionMode) onToggleSelectionMode()
                    subScreen = AlbumsSubScreen.Root
                },
                onUploadHere = null,
                onOpenPhoto = { idx, _ -> onOpenPhoto(mediaPhotos, idx) },
                onToggleSelectionMode = onToggleSelectionMode,
                onToggleSelectPhoto = onToggleSelectPhoto,
                onDragSelectRange = onDragSelectRange,
                onRemoveFromAlbum = null,
                onDeleteSelected = onDeleteSelected
            )
            return
        }

        else -> Unit
    }

    val activeFolder = (subScreen as? AlbumsSubScreen.FolderDetail)?.folder
    val visibleFolders = remember(folders, activeFolder) {
        folders.filter { it.parentId == activeFolder?.id }
    }
    val visibleAlbums = remember(albums, activeFolder) {
        albums.filter { it.folderId == activeFolder?.id }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.groupedBackground),
        contentPadding = PaddingValues(bottom = 112.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (activeFolder != null) {
                        IconButton(onClick = { subScreen = AlbumsSubScreen.Root }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "뒤로", tint = colors.accentBlue)
                        }
                    }
                    Text(
                        text = activeFolder?.title ?: "앨범",
                        color = colors.primaryText,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                // Top-right connection badge + '+' button for Create New Album & Manual Upload to Mac
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ConnectionStatusBadge(
                        status = connectionStatus,
                        onClick = onOpenConnectionStatus
                    )
                    Box {
                        GlassPillSurface(
                            modifier = Modifier.clickable { plusMenuExpanded = true }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = "앨범 생성 및 업로드",
                                tint = colors.accentBlue,
                                modifier = Modifier
                                    .padding(8.dp)
                                    .size(22.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = plusMenuExpanded,
                            onDismissRequest = { plusMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("새 앨범 만들기") },
                                leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, contentDescription = null) },
                                onClick = {
                                    plusMenuExpanded = false
                                    onCreateAlbumClick()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("맥으로 사진/동영상 업로드") },
                                leadingIcon = { Icon(Icons.Outlined.CloudUpload, contentDescription = null) },
                                onClick = {
                                    plusMenuExpanded = false
                                    onManualUploadClick(null)
                                }
                            )
                        }
                    }
                }
            }
        }

        // Section 1: 나의 앨범 & 폴더 (2-column rounded cover cards)
        item {
            Text(
                text = if (activeFolder != null) "폴더 항목" else "나의 앨범",
                color = colors.primaryText,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
            )
        }

        val combinedItems: List<Any> = visibleFolders + visibleAlbums
        if (combinedItems.isEmpty()) {
            item {
                Text(
                    text = "생성된 앨범이 없습니다. 우측 상단 '+' 버튼으로 새 앨범을 만들거나 사진을 업로드해 보세요.",
                    color = colors.secondaryText,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp)
                )
            }
        } else {
            val rows = combinedItems.chunked(2)
            items(rows.size) { rowIdx ->
                val pair = rows[rowIdx]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    pair.forEach { entry ->
                        Box(modifier = Modifier.weight(1f)) {
                            when (entry) {
                                is ServerFolderEntity -> FolderQuadCard(
                                    folder = entry,
                                    apiClient = apiClient,
                                    onClick = { subScreen = AlbumsSubScreen.FolderDetail(entry) }
                                )
                                is ServerAlbumEntity -> AlbumCoverCard(
                                    album = entry,
                                    apiClient = apiClient,
                                    onClick = { subScreen = AlbumsSubScreen.AlbumDetail(entry) }
                                )
                            }
                        }
                    }
                    if (pair.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // Section 2: 미디어 유형 (iOS grouped list)
        if (activeFolder == null) {
            item {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "미디어 유형",
                    color = colors.primaryText,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                )

                val mediaRows = buildMediaTypeList(allPhotos, smartMediaTypes)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.cardBackground)
                ) {
                    mediaRows.forEachIndexed { idx, row ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    subScreen = AlbumsSubScreen.MediaTypeDetail(row.key, row.title)
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = mediaTypeIcon(row.key),
                                    contentDescription = null,
                                    tint = colors.accentBlue,
                                    modifier = Modifier.size(21.dp)
                                )
                                Text(
                                    text = row.title,
                                    color = colors.accentBlue,
                                    fontSize = 16.sp
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "${row.count}",
                                    color = colors.secondaryText,
                                    fontSize = 15.sp
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = colors.secondaryText.copy(alpha = 0.6f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        if (idx < mediaRows.lastIndex) {
                            HorizontalDivider(
                                color = colors.separator,
                                modifier = Modifier.padding(start = 48.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumCoverCard(
    album: ServerAlbumEntity,
    apiClient: PhotosApiClient,
    onClick: () -> Unit
) {
    val colors = LocalAppleColors.current
    Column(modifier = Modifier.clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(colors.cardBackground),
            contentAlignment = Alignment.Center
        ) {
            if (!album.coverAssetId.isNullOrBlank()) {
                AsyncImage(
                    model = apiClient.thumbUrl(album.coverAssetId, 520),
                    contentDescription = album.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.Folder,
                    contentDescription = null,
                    tint = colors.secondaryText.copy(alpha = 0.45f),
                    modifier = Modifier.size(42.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = album.title,
            color = colors.primaryText,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "${album.count}",
            color = colors.secondaryText,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun FolderQuadCard(
    folder: ServerFolderEntity,
    apiClient: PhotosApiClient,
    onClick: () -> Unit
) {
    val colors = LocalAppleColors.current
    val previews = folder.previewAssetIds

    Column(modifier = Modifier.clickable(onClick = onClick)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(colors.cardBackground)
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            for (r in 0..1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    for (c in 0..1) {
                        val idx = r * 2 + c
                        val previewId = previews.getOrNull(idx)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.groupedBackground),
                            contentAlignment = Alignment.Center
                        ) {
                            if (!previewId.isNullOrBlank()) {
                                AsyncImage(
                                    model = apiClient.thumbUrl(previewId, 300),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Folder,
                                    contentDescription = null,
                                    tint = colors.secondaryText.copy(alpha = 0.35f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = folder.title,
            color = colors.primaryText,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "폴더 · 앨범 ${folder.albumIds.size}개",
            color = colors.secondaryText,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun CollectionGridDetailScreen(
    title: String,
    albumId: String?,
    photos: List<UnifiedPhoto>,
    settings: AppSettings,
    isSelectionMode: Boolean,
    selectedUids: Set<String>,
    apiClient: PhotosApiClient,
    onBack: () -> Unit,
    onUploadHere: (() -> Unit)?,
    onOpenPhoto: (Int, UnifiedPhoto) -> Unit,
    onToggleSelectionMode: () -> Unit,
    onToggleSelectPhoto: (String) -> Unit,
    onDragSelectRange: (Collection<String>) -> Unit,
    onRemoveFromAlbum: ((List<UnifiedPhoto>) -> Unit)?,
    onDeleteSelected: (List<UnifiedPhoto>) -> Unit
) {
    val colors = LocalAppleColors.current
    val selectedPhotos = remember(photos, selectedUids) {
        photos.filter { it.uid in selectedUids }
    }

    Box(modifier = Modifier.fillMaxSize().background(colors.background)) {
        PhotoGridView(
            photos = photos,
            apiClient = apiClient,
            columns = 3,
            squareGrid = settings.squareGrid,
            sortDirection = SortDirection.NEWEST_TOP,
            isSelectionMode = isSelectionMode,
            selectedUids = selectedUids,
            contentPadding = PaddingValues(top = 96.dp, bottom = 128.dp),
            onPhotoClick = onOpenPhoto,
            onToggleSelect = onToggleSelectPhoto,
            onDragSelectRange = onDragSelectRange
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(colors.background.copy(alpha = 0.88f))
                .statusBarsPadding()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "뒤로", tint = colors.accentBlue)
                }
                Column {
                    Text(title, color = colors.primaryText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("${photos.size}개 항목", color = colors.secondaryText, fontSize = 12.sp)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onUploadHere != null && !isSelectionMode) {
                    GlassPillSurface(modifier = Modifier.clickable { onUploadHere() }) {
                        Icon(
                            imageVector = Icons.Outlined.CloudUpload,
                            contentDescription = "이 앨범에 업로드",
                            tint = colors.accentBlue,
                            modifier = Modifier.padding(8.dp).size(18.dp)
                        )
                    }
                }
                GlassPillSurface(modifier = Modifier.clickable { onToggleSelectionMode() }) {
                    Text(
                        text = if (isSelectionMode) "취소" else "선택",
                        color = colors.accentBlue,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
        }

        if (isSelectionMode) {
            GlassPillSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (albumId != null && onRemoveFromAlbum != null) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(enabled = selectedPhotos.isNotEmpty()) { onRemoveFromAlbum(selectedPhotos) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Outlined.RemoveCircleOutline, contentDescription = null, tint = colors.accentBlue)
                            Text("앨범에서 제거", color = colors.accentBlue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(enabled = selectedPhotos.isNotEmpty()) { onDeleteSelected(selectedPhotos) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Outlined.Delete, contentDescription = null, tint = colors.destructiveRed)
                        Text("삭제", color = colors.destructiveRed, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

private fun buildMediaTypeList(
    allPhotos: List<UnifiedPhoto>,
    serverMediaTypes: List<SmartMediaTypeDTO>
): List<SmartMediaTypeDTO> {
    val base = if (serverMediaTypes.isNotEmpty()) {
        serverMediaTypes
    } else {
        listOf(
            SmartMediaTypeDTO("favorites", "즐겨찾기", allPhotos.count { it.isFavorite }),
            SmartMediaTypeDTO("videos", "동영상", allPhotos.count { it.isVideo }),
            SmartMediaTypeDTO("livePhotos", "Live Photo", allPhotos.count { it.isLivePhoto }),
            SmartMediaTypeDTO("screenshots", "스크린샷", allPhotos.count { it.isScreenshot }),
            SmartMediaTypeDTO("panoramas", "파노라마", allPhotos.count { it.isPanorama }),
            SmartMediaTypeDTO("selfies", "셀피", allPhotos.count { it.isSelfie })
        )
    }
    val localUnuploadedCount = allPhotos.count { it.storageState == StorageState.LOCAL_ONLY }
    return base + SmartMediaTypeDTO("localUnuploaded", "이 기기 미업로드 사진", localUnuploadedCount)
}

private fun filterPhotosByMediaType(allPhotos: List<UnifiedPhoto>, key: String): List<UnifiedPhoto> =
    when (key) {
        "favorites" -> allPhotos.filter { it.isFavorite }
        "videos" -> allPhotos.filter { it.isVideo }
        "livePhotos" -> allPhotos.filter { it.isLivePhoto }
        "screenshots" -> allPhotos.filter { it.isScreenshot }
        "panoramas" -> allPhotos.filter { it.isPanorama }
        "selfies" -> allPhotos.filter { it.isSelfie }
        "localUnuploaded" -> allPhotos.filter { it.storageState == StorageState.LOCAL_ONLY }
        else -> allPhotos
    }

private fun mediaTypeIcon(key: String): ImageVector = when (key) {
    "favorites" -> Icons.Outlined.FavoriteBorder
    "videos" -> Icons.Outlined.Videocam
    "livePhotos" -> Icons.Outlined.MotionPhotosOn
    "screenshots" -> Icons.Outlined.Screenshot
    "panoramas" -> Icons.Outlined.Panorama
    "selfies" -> Icons.Outlined.PersonOutline
    "localUnuploaded" -> Icons.Outlined.PhoneAndroid
    else -> Icons.Outlined.Folder
}
