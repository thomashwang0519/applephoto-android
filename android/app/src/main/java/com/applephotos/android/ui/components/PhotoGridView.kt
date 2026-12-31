package com.applephotos.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.MotionPhotosOn
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.applephotos.android.data.network.PhotosApiClient
import com.applephotos.android.model.SortDirection
import com.applephotos.android.model.StorageState
import com.applephotos.android.model.UnifiedPhoto
import com.applephotos.android.ui.theme.LocalAppleColors
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.max
import kotlin.math.roundToInt

private val ALLOWED_COLUMNS = listOf(1, 3, 4, 5, 7)

@Composable
fun PhotoGridView(
    photos: List<UnifiedPhoto>,
    apiClient: PhotosApiClient,
    columns: Int,
    onColumnsPinchChanged: ((Int) -> Unit)? = null,
    squareGrid: Boolean,
    sortDirection: SortDirection,
    isSelectionMode: Boolean,
    selectedUids: Set<String>,
    contentPadding: PaddingValues,
    onPhotoClick: (index: Int, photo: UnifiedPhoto) -> Unit,
    onToggleSelect: (String) -> Unit,
    onDragSelectRange: (Collection<String>) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppleColors.current
    val haptic = LocalHapticFeedback.current
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()

    // Anchor at bottom newest item when Apple bottom-start sort direction is active
    var initialAnchorApplied by remember(sortDirection) { mutableStateOf(false) }
    LaunchedEffect(photos.size, sortDirection) {
        if (!initialAnchorApplied && photos.isNotEmpty() && sortDirection == SortDirection.NEWEST_BOTTOM) {
            initialAnchorApplied = true
            gridState.scrollToItem(photos.lastIndex)
        }
    }

    var activeCols by remember(columns) { mutableIntStateOf(columns) }
    var lastLongPressEndedAtMs by remember { mutableStateOf(0L) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            // Two-finger pinch-to-zoom density control without interfering with 1-finger scroll
            .pointerInput(onColumnsPinchChanged, activeCols) {
                if (onColumnsPinchChanged == null) return@pointerInput
                awaitEachGesture {
                    var cumulativeZoom = 1f
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) {
                            val z = event.calculateZoom()
                            if (z != 1f) {
                                cumulativeZoom *= z
                                val idx = ALLOWED_COLUMNS.indexOf(activeCols).takeIf { it >= 0 } ?: 2
                                if (cumulativeZoom > 1.28f && idx > 0) {
                                    val next = ALLOWED_COLUMNS[idx - 1]
                                    activeCols = next
                                    cumulativeZoom = 1f
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onColumnsPinchChanged(next)
                                } else if (cumulativeZoom < 0.76f && idx < ALLOWED_COLUMNS.lastIndex) {
                                    val next = ALLOWED_COLUMNS[idx + 1]
                                    activeCols = next
                                    cumulativeZoom = 1f
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onColumnsPinchChanged(next)
                                }
                                event.changes.forEach { it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            // Long-press + drag multi-selection across rows and columns
            .pointerInput(photos) {
                var anchorIndex = -1
                var lastHoverIndex = -1
                var pointerPos = Offset.Zero

                detectDragGesturesAfterLongPress(
                    onDragStart = { startOffset ->
                        pointerPos = startOffset
                        val hit = gridState.itemIndexAtOffset(startOffset)
                        if (hit != null && hit in photos.indices) {
                            anchorIndex = hit
                            lastHoverIndex = hit
                            lastLongPressEndedAtMs = System.currentTimeMillis() + 10_000L
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onDragSelectRange(listOf(photos[hit].uid))
                        }
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        pointerPos = change.position
                        if (anchorIndex >= 0) {
                            val hit = gridState.itemIndexAtOffset(pointerPos)
                            if (hit != null && hit in photos.indices && hit != lastHoverIndex) {
                                lastHoverIndex = hit
                                val lo = min(anchorIndex, hit)
                                val hi = max(anchorIndex, hit)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onDragSelectRange(photos.subList(lo, hi + 1).map { it.uid })
                            }
                        }
                    },
                    onDragEnd = {
                        anchorIndex = -1
                        lastHoverIndex = -1
                        lastLongPressEndedAtMs = System.currentTimeMillis() + 300L
                    },
                    onDragCancel = {
                        anchorIndex = -1
                        lastHoverIndex = -1
                        lastLongPressEndedAtMs = System.currentTimeMillis() + 300L
                    }
                )
            }
    ) {
        val spacing = if (activeCols >= 5) 1.dp else 2.dp
        LazyVerticalGrid(
            columns = GridCells.Fixed(activeCols),
            state = gridState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
            modifier = Modifier.fillMaxSize()
        ) {
            itemsIndexed(
                items = photos,
                key = { _, item -> item.uid }
            ) { index, photo ->
                val isSelected = photo.uid in selectedUids
                PhotoGridCell(
                    photo = photo,
                    apiClient = apiClient,
                    squareGrid = squareGrid,
                    compactBadges = activeCols >= 5,
                    isSelectionMode = isSelectionMode,
                    isSelected = isSelected,
                    onClick = {
                        if (System.currentTimeMillis() < lastLongPressEndedAtMs) {
                            return@PhotoGridCell
                        }
                        if (isSelectionMode) {
                            onToggleSelect(photo.uid)
                        } else {
                            onPhotoClick(index, photo)
                        }
                    }
                )
            }
        }

        if (photos.size >= 24) {
            FastDateScrubber(
                photos = photos,
                gridState = gridState,
                contentPadding = contentPadding,
                onScrubToIndex = { targetIdx ->
                    scope.launch {
                        gridState.scrollToItem(targetIdx)
                    }
                },
                modifier = Modifier.align(Alignment.CenterEnd)
            )
        }
    }
}

private fun LazyGridState.itemIndexAtOffset(offset: Offset): Int? {
    val x = offset.x.roundToInt()
    // info.offset.y is relative to the content start (after top contentPadding), not the Box top.
    val y = offset.y.roundToInt() + layoutInfo.viewportStartOffset
    return layoutInfo.visibleItemsInfo.firstOrNull { info ->
        x >= info.offset.x &&
            x <= (info.offset.x + info.size.width) &&
            y >= info.offset.y &&
            y <= (info.offset.y + info.size.height)
    }?.index
}

@Composable
private fun PhotoGridCell(
    photo: UnifiedPhoto,
    apiClient: PhotosApiClient,
    squareGrid: Boolean,
    compactBadges: Boolean,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val colors = LocalAppleColors.current
    val imageModel: Any? = remember(photo.serverId, photo.localContentUri) {
        photo.localContentUri ?: photo.serverId?.let { apiClient.thumbUrl(it, 480) }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .background(colors.cardBackground)
            .clickable(onClick = onClick)
    ) {
        AsyncImage(
            model = imageModel,
            contentDescription = photo.filename,
            contentScale = if (squareGrid) ContentScale.Crop else ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .padding(if (!squareGrid) 4.dp else 0.dp)
        )

        if (!compactBadges) {
            // Subtle bottom gradient for badge legibility when needed
            if (photo.isFavorite || photo.isVideo) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.48f))
                            )
                        )
                )
            }

            // Top-left: Live Photo concentric icon
            if (photo.isLivePhoto) {
                Icon(
                    imageVector = Icons.Outlined.MotionPhotosOn,
                    contentDescription = "Live Photo",
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp)
                        .size(15.dp)
                )
            }

            // Top-right: Storage status indicator (subtle macOS Photos-style translucent overlay glyph)
            if (!isSelectionMode) {
                when (photo.storageState) {
                    StorageState.SYNCED_BOTH -> {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(5.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.44f))
                                .border(0.6.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                                .padding(3.5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PhoneAndroid,
                                contentDescription = "맥 서버 + 기기에 저장됨",
                                tint = Color.White,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                    StorageState.LOCAL_ONLY -> {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(5.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.48f))
                                .border(0.6.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                                .padding(3.5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CloudUpload,
                                contentDescription = "미업로드 기기 사진",
                                tint = Color.White,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                    StorageState.SERVER_ONLY -> Unit
                }
            }

            // Bottom-left: Favorite heart
            if (photo.isFavorite) {
                Icon(
                    imageVector = Icons.Filled.Favorite,
                    contentDescription = "즐겨찾기",
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(5.dp)
                        .size(14.dp)
                )
            }

            // Bottom-right: Video duration
            if (photo.isVideo) {
                Text(
                    text = FormatUtils.formatDuration(photo.durationMs),
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(horizontal = 5.dp, vertical = 3.dp)
                )
            }
        }

        // Multi-selection overlay (placed top-right so video durations stay unobstructed)
        if (isSelectionMode) {
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = 0.22f))
                )
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "선택됨",
                    tint = colors.accentBlue,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                )
            } else {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.28f))
                        .border(1.5.dp, Color.White, CircleShape)
                )
            }
        }
    }
}

@Composable
private fun FastDateScrubber(
    photos: List<UnifiedPhoto>,
    gridState: LazyGridState,
    contentPadding: PaddingValues,
    onScrubToIndex: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppleColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var lastMonthLabel by remember { mutableStateOf("") }

    val observedFraction by remember(photos.size) {
        derivedStateOf {
            if (photos.size <= 1) 0f
            else (gridState.firstVisibleItemIndex.toFloat() / (photos.size - 1).toFloat()).coerceIn(0f, 1f)
        }
    }

    val displayFraction = if (isDragging) dragFraction else observedFraction
    val activeIndex = ((photos.size - 1) * displayFraction).roundToInt().coerceIn(0, (photos.size - 1).coerceAtLeast(0))
    val activeMonth = photos.getOrNull(activeIndex)?.let { FormatUtils.formatMonthYear(it.createdAt) } ?: ""

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .padding(
                top = contentPadding.calculateTopPadding() + 12.dp,
                bottom = contentPadding.calculateBottomPadding() + 12.dp
            )
            .width(if (isDragging) 160.dp else 28.dp)
    ) {
        val trackHeightPx = with(density) { (maxHeight - 36.dp).toPx().coerceAtLeast(1f) }
        val thumbOffsetY = (trackHeightPx * displayFraction).roundToInt()

        if (isDragging && activeMonth.isNotBlank()) {
            GlassPillSurface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(x = with(density) { (-34).dp.roundToPx() }, y = thumbOffsetY) }
            ) {
                Text(
                    text = activeMonth,
                    color = colors.primaryText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        // Scrubber Pill Handle
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxHeight()
                .width(28.dp)
                .pointerInput(photos.size, trackHeightPx) {
                    detectDragGestures(
                        onDragStart = { start ->
                            isDragging = true
                            dragFraction = (start.y / trackHeightPx).coerceIn(0f, 1f)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            dragFraction = (dragFraction + (dragAmount.y / trackHeightPx)).coerceIn(0f, 1f)
                            val target = ((photos.size - 1) * dragFraction).roundToInt().coerceIn(0, photos.lastIndex)
                            val label = FormatUtils.formatMonthYear(photos[target].createdAt)
                            if (label != lastMonthLabel) {
                                lastMonthLabel = label
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            onScrubToIndex(target)
                        },
                        onDragEnd = { isDragging = false },
                        onDragCancel = { isDragging = false }
                    )
                }
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 3.dp)
                    .offset { IntOffset(x = 0, y = thumbOffsetY) }
                    .width(if (isDragging) 7.dp else 4.dp)
                    .height(36.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (isDragging) colors.accentBlue
                        else colors.secondaryText.copy(alpha = 0.55f)
                    )
            )
        }
    }
}
