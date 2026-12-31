package com.applephotos.android.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.CropSquare
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.applephotos.android.data.local.AppSettings
import com.applephotos.android.data.network.PhotosApiClient
import com.applephotos.android.model.ConnectionPhase
import com.applephotos.android.model.ConnectionStatus
import com.applephotos.android.model.GridDensity
import com.applephotos.android.model.StorageState
import com.applephotos.android.model.TimelineFilter
import com.applephotos.android.model.UnifiedPhoto
import com.applephotos.android.ui.components.ConnectionStatusBadge
import com.applephotos.android.ui.components.GlassPillSurface
import com.applephotos.android.ui.components.PhotoGridView
import com.applephotos.android.ui.components.connectionStatusColor
import com.applephotos.android.ui.theme.LocalAppleColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    photos: List<UnifiedPhoto>,
    settings: AppSettings,
    timelineFilter: TimelineFilter,
    connectionStatus: ConnectionStatus,
    isSelectionMode: Boolean,
    selectedUids: Set<String>,
    apiClient: PhotosApiClient,
    onSelectFilter: (TimelineFilter) -> Unit,
    onSelectDensity: (GridDensity) -> Unit,
    onToggleSquareGrid: () -> Unit,
    onToggleSelectionMode: () -> Unit,
    onToggleSelectPhoto: (String) -> Unit,
    onDragSelectRange: (Collection<String>) -> Unit,
    onOpenPhoto: (Int, UnifiedPhoto) -> Unit,
    onOpenConnectionStatus: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPairing: () -> Unit,
    onRefresh: () -> Unit,
    onUploadSelectedLocal: (List<UnifiedPhoto>) -> Unit,
    onShareSelected: (List<UnifiedPhoto>) -> Unit,
    onDownloadSelected: (List<UnifiedPhoto>) -> Unit,
    onFavoriteSelected: (List<UnifiedPhoto>) -> Unit,
    onAddSelectedToAlbum: (List<UnifiedPhoto>) -> Unit,
    onDeleteSelected: (List<UnifiedPhoto>) -> Unit
) {
    val colors = LocalAppleColors.current
    var customPinchCols by remember(settings.gridDensity) { mutableIntStateOf(settings.gridDensity.columns) }
    var moreMenuExpanded by remember { mutableStateOf(false) }
    val pullState = rememberPullToRefreshState()

    val selectedPhotos = remember(photos, selectedUids) {
        if (selectedUids.isEmpty()) emptyList()
        else photos.filter { it.uid in selectedUids }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        if (photos.isEmpty()) {
            EmptyLibraryPlaceholder(
                isPaired = settings.isPaired,
                filter = timelineFilter,
                connectionStatus = connectionStatus,
                onOpenPairing = onOpenPairing,
                onOpenConnectionStatus = onOpenConnectionStatus,
                onRefresh = onRefresh,
                onResetFilter = { onSelectFilter(TimelineFilter.ALL) }
            )
        } else {
            PullToRefreshBox(
                isRefreshing = connectionStatus.isSyncing,
                onRefresh = onRefresh,
                state = pullState,
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        state = pullState,
                        isRefreshing = connectionStatus.isSyncing,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(top = 84.dp)
                    )
                },
                modifier = Modifier.fillMaxSize()
            ) {
                PhotoGridView(
                    photos = photos,
                    apiClient = apiClient,
                    columns = customPinchCols,
                    onColumnsPinchChanged = { newCols -> customPinchCols = newCols },
                    squareGrid = settings.squareGrid,
                    sortDirection = settings.sortDirection,
                    isSelectionMode = isSelectionMode,
                    selectedUids = selectedUids,
                    contentPadding = PaddingValues(top = 134.dp, bottom = 160.dp),
                    onPhotoClick = onOpenPhoto,
                    onToggleSelect = onToggleSelectPhoto,
                    onDragSelectRange = onDragSelectRange
                )
            }
        }

        // Top macOS Photos-inspired clean editorial header with smooth fade
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            colors.background.copy(alpha = 0.96f),
                            colors.background.copy(alpha = 0.88f),
                            colors.background.copy(alpha = 0.0f)
                        )
                    )
                )
                .statusBarsPadding()
                .padding(start = 16.dp, end = 14.dp, top = 10.dp, bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (isSelectionMode) "${selectedUids.size}장 선택됨" else "보관함",
                        color = colors.primaryText,
                        fontSize = 27.sp,
                        letterSpacing = (-0.5).sp,
                        fontWeight = FontWeight.Bold
                    )
                    val (serverCount, localOnlyCount) = remember(photos) {
                        var srv = 0
                        var loc = 0
                        for (p in photos) {
                            if (p.storageState == StorageState.LOCAL_ONLY) loc++ else srv++
                        }
                        srv to loc
                    }
                    Text(
                        text = if (timelineFilter != TimelineFilter.ALL) {
                            "${timelineFilter.label} · ${photos.size}장"
                        } else {
                            "${photos.size}장 · 맥 ${serverCount} · 미업로드 ${localOnlyCount}"
                        },
                        color = colors.secondaryText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    if (!isSelectionMode) {
                        val dotColor = connectionStatusColor(connectionStatus, colors.accentBlue)
                        val statusCaption = when {
                            connectionStatus.phase == ConnectionPhase.UNPAIRED -> "맥 서버 미연결 · 탭하여 연결"
                            connectionStatus.isSyncing -> {
                                val summary = connectionStatus.lastSyncSummary
                                if (!summary.isNullOrBlank() && summary.contains("불러오는 중")) summary else "동기화 중..."
                            }
                            connectionStatus.phase == ConnectionPhase.CONNECTED && connectionStatus.isLiveStreamConnected ->
                                "${connectionStatus.route.label} 실시간 연결됨" +
                                    (connectionStatus.latencyMs?.let { " · ${it}ms" } ?: "")
                            connectionStatus.phase == ConnectionPhase.CONNECTED ->
                                "${connectionStatus.route.label} 연결됨"
                            connectionStatus.phase == ConnectionPhase.CONNECTING -> "맥 서버 연결 확인 중..."
                            connectionStatus.phase == ConnectionPhase.RECONNECTING -> "재연결 중 · 탭하여 상태 확인"
                            connectionStatus.phase == ConnectionPhase.AUTH_EXPIRED -> "인증 만료 · 탭하여 재페어링"
                            connectionStatus.phase == ConnectionPhase.PERMISSION_REQUIRED -> "맥 사진 권한 필요 · 탭하여 확인"
                            else -> "오프라인 · 탭하여 상태 확인"
                        }
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable {
                                    if (settings.isPaired) onOpenConnectionStatus() else onOpenPairing()
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                            Text(
                                text = statusCaption,
                                color = if (connectionStatus.phase == ConnectionPhase.OFFLINE ||
                                    connectionStatus.phase == ConnectionPhase.AUTH_EXPIRED ||
                                    connectionStatus.phase == ConnectionPhase.PERMISSION_REQUIRED
                                ) dotColor else colors.secondaryText,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ConnectionStatusBadge(
                        status = connectionStatus,
                        onClick = {
                            if (settings.isPaired) onOpenConnectionStatus() else onOpenPairing()
                        }
                    )

                    GlassPillSurface(
                        modifier = Modifier.clickable { onToggleSelectionMode() }
                    ) {
                        Text(
                            text = if (isSelectionMode) "취소" else "선택",
                            color = colors.primaryText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
                        )
                    }

                    // macOS Photos-style overflow menu consolidating filter, aspect, refresh & settings
                    Box {
                        GlassPillSurface(
                            modifier = Modifier.clickable { moreMenuExpanded = true }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MoreHoriz,
                                contentDescription = "더보기",
                                tint = if (timelineFilter != TimelineFilter.ALL) colors.accentBlue else colors.primaryText,
                                modifier = Modifier
                                    .padding(7.dp)
                                    .size(19.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = moreMenuExpanded,
                            onDismissRequest = { moreMenuExpanded = false }
                        ) {
                            TimelineFilter.entries.forEach { f ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (f == timelineFilter) "✓ ${f.label}" else f.label,
                                            fontWeight = if (f == timelineFilter) FontWeight.Bold else FontWeight.Normal,
                                            color = if (f == timelineFilter) colors.accentBlue else colors.primaryText
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Outlined.FilterList, contentDescription = null)
                                    },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onSelectFilter(f)
                                    }
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(if (settings.squareGrid) "원본 비율로 보기" else "정사각형 그리드로 보기")
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (settings.squareGrid) Icons.Outlined.AspectRatio else Icons.Outlined.CropSquare,
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onToggleSquareGrid()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("동기화 새로고침") },
                                leadingIcon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                                onClick = {
                                    moreMenuExpanded = false
                                    onRefresh()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("설정") },
                                leadingIcon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                                onClick = {
                                    moreMenuExpanded = false
                                    onOpenSettings()
                                }
                            )
                        }
                    }
                }
            }
        }

        // Bottom Floating Density Segmented Pill ("연 / 월 / 일 / 모든 사진") OR Multi-Select Action Bar
        if (isSelectionMode) {
            MultiSelectFloatingBar(
                selectedPhotos = selectedPhotos,
                onUpload = { onUploadSelectedLocal(selectedPhotos) },
                onShare = { onShareSelected(selectedPhotos) },
                onDownload = { onDownloadSelected(selectedPhotos) },
                onFavorite = { onFavoriteSelected(selectedPhotos) },
                onAddToAlbum = { onAddSelectedToAlbum(selectedPhotos) },
                onDelete = { onDeleteSelected(selectedPhotos) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
            )
        } else if (photos.isNotEmpty()) {
            DensitySegmentedPill(
                activeDensity = settings.gridDensity,
                onSelectDensity = { d ->
                    customPinchCols = d.columns
                    onSelectDensity(d)
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 74.dp)
            )
        }
    }
}

@Composable
private fun DensitySegmentedPill(
    activeDensity: GridDensity,
    onSelectDensity: (GridDensity) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppleColors.current
    GlassPillSurface(modifier = modifier) {
        Row(
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            GridDensity.entries.forEach { density ->
                val selected = density == activeDensity
                val bg by animateColorAsState(
                    targetValue = if (selected) colors.primaryText.copy(alpha = 0.14f) else Color.Transparent,
                    label = "densityBg"
                )
                Text(
                    text = density.label,
                    color = if (selected) colors.primaryText else colors.secondaryText,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(bg)
                        .clickable { onSelectDensity(density) }
                        .padding(horizontal = 13.dp, vertical = 5.dp)
                )
            }
        }
    }
}

@Composable
private fun MultiSelectFloatingBar(
    selectedPhotos: List<UnifiedPhoto>,
    onUpload: () -> Unit,
    onShare: () -> Unit,
    onDownload: () -> Unit,
    onFavorite: () -> Unit,
    onAddToAlbum: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppleColors.current
    val enabled = selectedPhotos.isNotEmpty()
    val hasLocalUnuploaded = selectedPhotos.any { it.storageState == StorageState.LOCAL_ONLY }
    val hasServerOnly = selectedPhotos.any { it.storageState == StorageState.SERVER_ONLY }

    GlassPillSurface(
        modifier = modifier.padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasLocalUnuploaded) {
                IconButton(enabled = enabled, onClick = onUpload) {
                    Icon(Icons.Outlined.CloudUpload, contentDescription = "맥으로 업로드", tint = colors.accentBlue)
                }
            }
            IconButton(enabled = enabled, onClick = onShare) {
                Icon(Icons.Outlined.Share, contentDescription = "공유", tint = if (enabled) colors.accentBlue else colors.secondaryText)
            }
            if (hasServerOnly) {
                IconButton(enabled = enabled, onClick = onDownload) {
                    Icon(Icons.Outlined.Download, contentDescription = "기기 저장", tint = colors.accentBlue)
                }
            }
            IconButton(enabled = enabled, onClick = onFavorite) {
                Icon(Icons.Outlined.FavoriteBorder, contentDescription = "즐겨찾기", tint = if (enabled) colors.primaryText else colors.secondaryText)
            }
            IconButton(enabled = enabled, onClick = onAddToAlbum) {
                Icon(Icons.Outlined.CreateNewFolder, contentDescription = "앨범에 추가", tint = if (enabled) colors.primaryText else colors.secondaryText)
            }
            IconButton(enabled = enabled, onClick = onDelete) {
                Icon(Icons.Outlined.Delete, contentDescription = "삭제", tint = if (enabled) colors.destructiveRed else colors.secondaryText)
            }
        }
    }
}

@Composable
private fun EmptyLibraryPlaceholder(
    isPaired: Boolean,
    filter: TimelineFilter,
    connectionStatus: ConnectionStatus,
    onOpenPairing: () -> Unit,
    onOpenConnectionStatus: () -> Unit,
    onRefresh: () -> Unit,
    onResetFilter: () -> Unit
) {
    val colors = LocalAppleColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (isPaired && filter == TimelineFilter.ALL && connectionStatus.isSyncing) {
            CircularProgressIndicator(
                color = colors.accentBlue,
                strokeWidth = 3.dp,
                modifier = Modifier.size(32.dp)
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "맥 사진 보관함과 동기화하는 중...",
                color = colors.primaryText,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "최초 동기화는 보관함 크기에 따라 수 초 정도 걸릴 수 있습니다.",
                color = colors.secondaryText,
                fontSize = 13.sp
            )
            return
        }

        val hasBlockingError = isPaired && filter == TimelineFilter.ALL &&
            (connectionStatus.phase == ConnectionPhase.PERMISSION_REQUIRED ||
                connectionStatus.phase == ConnectionPhase.AUTH_EXPIRED ||
                connectionStatus.phase == ConnectionPhase.OFFLINE)

        Text(
            text = when {
                filter != TimelineFilter.ALL -> "'${filter.label}' 조건에 해당하는 사진이 없습니다"
                !isPaired -> "맥 사진 서버와 연결하거나 기기 사진 권한을 허용해 주세요"
                connectionStatus.phase == ConnectionPhase.PERMISSION_REQUIRED -> "맥에서 사진 보관함 접근 권한이 필요합니다"
                connectionStatus.phase == ConnectionPhase.AUTH_EXPIRED -> "맥 서버 인증이 만료되었습니다"
                connectionStatus.phase == ConnectionPhase.OFFLINE -> "맥 서버에 연결할 수 없습니다"
                else -> "표시할 사진이 없습니다"
            },
            color = colors.primaryText,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (hasBlockingError && !connectionStatus.errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = connectionStatus.errorMessage,
                color = colors.secondaryText,
                fontSize = 13.sp
            )
        }
        Spacer(Modifier.height(14.dp))
        when {
            filter != TimelineFilter.ALL -> {
                GlassPillSurface(modifier = Modifier.clickable { onResetFilter() }) {
                    Text(
                        text = "전체 통합 보기로 돌아가기",
                        color = colors.accentBlue,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                    )
                }
            }
            !isPaired -> {
                GlassPillSurface(modifier = Modifier.clickable { onOpenPairing() }) {
                    Text(
                        text = "맥 사진 서버 연결하기",
                        color = colors.accentBlue,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                    )
                }
            }
            hasBlockingError -> {
                GlassPillSurface(modifier = Modifier.clickable { onOpenConnectionStatus() }) {
                    Text(
                        text = "연결 상태 확인하기",
                        color = colors.accentBlue,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                    )
                }
            }
            else -> {
                GlassPillSurface(modifier = Modifier.clickable { onRefresh() }) {
                    Text(
                        text = "동기화 새로고침",
                        color = colors.accentBlue,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }
}
