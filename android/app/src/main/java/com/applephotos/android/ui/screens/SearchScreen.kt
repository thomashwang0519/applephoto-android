package com.applephotos.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.applephotos.android.data.local.AppSettings
import com.applephotos.android.data.network.PhotosApiClient
import com.applephotos.android.model.ConnectionStatus
import com.applephotos.android.model.SearchSuggestionsResponse
import com.applephotos.android.model.SortDirection
import com.applephotos.android.model.UnifiedPhoto
import com.applephotos.android.ui.components.ConnectionStatusBadge
import com.applephotos.android.ui.components.PhotoGridView
import com.applephotos.android.ui.theme.LocalAppleColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    query: String,
    results: List<UnifiedPhoto>,
    suggestions: SearchSuggestionsResponse,
    settings: AppSettings,
    connectionStatus: ConnectionStatus,
    apiClient: PhotosApiClient,
    onOpenConnectionStatus: () -> Unit,
    onQueryChange: (String) -> Unit,
    onClearRecentSearches: () -> Unit,
    onOpenPhoto: (List<UnifiedPhoto>, Int) -> Unit
) {
    val colors = LocalAppleColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.groupedBackground)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 16.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "검색",
                color = colors.primaryText,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold
            )
            ConnectionStatusBadge(
                status = connectionStatus,
                onClick = onOpenConnectionStatus
            )
        }

        // Apple Photos pill search field
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.cardBackground)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = colors.secondaryText,
                modifier = Modifier.size(20.dp)
            )

            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = "날짜, 장소, 사물·장면, 카메라, 파일명",
                        color = colors.secondaryText,
                        fontSize = 15.sp
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(color = colors.primaryText, fontSize = 15.sp),
                    cursorBrush = SolidColor(colors.accentBlue),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(22.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Clear,
                        contentDescription = "지우기",
                        tint = colors.secondaryText,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (query.isNotBlank()) {
            Text(
                text = "검색 결과 ${results.size}개",
                color = colors.secondaryText,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
            )
            PhotoGridView(
                photos = results,
                apiClient = apiClient,
                columns = 3,
                squareGrid = settings.squareGrid,
                sortDirection = SortDirection.NEWEST_TOP,
                isSelectionMode = false,
                selectedUids = emptySet(),
                contentPadding = PaddingValues(top = 6.dp, bottom = 112.dp),
                onPhotoClick = { idx, _ -> onOpenPhoto(results, idx) },
                onToggleSelect = {},
                onDragSelectRange = {},
                modifier = Modifier.weight(1f)
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                if (settings.recentSearches.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("최근 검색", color = colors.primaryText, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Text(
                                text = "지우기",
                                color = colors.accentBlue,
                                fontSize = 13.sp,
                                modifier = Modifier.clickable { onClearRecentSearches() }
                            )
                        }
                        SuggestionChipGroup(items = settings.recentSearches, onTap = onQueryChange)
                    }
                }

                if (suggestions.scenes.isNotEmpty()) {
                    SuggestionSection("AI 장면 및 키워드 (.photoslibrary)", suggestions.scenes, onQueryChange)
                } else {
                    SuggestionSection(
                        title = "빠른 필터 추천",
                        items = listOf("즐겨찾기", "Live", "동영상", "스크린샷", "미업로드"),
                        onTap = onQueryChange
                    )
                }

                if (suggestions.places.isNotEmpty()) {
                    SuggestionSection("촬영 장소", suggestions.places, onQueryChange)
                }

                if (suggestions.years.isNotEmpty()) {
                    SuggestionSection("연도별", suggestions.years, onQueryChange)
                }

                if (suggestions.cameras.isNotEmpty()) {
                    SuggestionSection("촬영 기기", suggestions.cameras, onQueryChange)
                }

                Spacer(Modifier.height(100.dp))
            }
        }
    }
}

@Composable
private fun SuggestionSection(
    title: String,
    items: List<String>,
    onTap: (String) -> Unit
) {
    val colors = LocalAppleColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = colors.primaryText, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        SuggestionChipGroup(items = items, onTap = onTap)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SuggestionChipGroup(
    items: List<String>,
    onTap: (String) -> Unit
) {
    val colors = LocalAppleColors.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items.forEach { token ->
            Text(
                text = token,
                color = colors.primaryText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.cardBackground)
                    .clickable { onTap(token) }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}
