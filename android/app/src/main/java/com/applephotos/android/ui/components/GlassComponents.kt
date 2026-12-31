package com.applephotos.android.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SyncProblem
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.applephotos.android.model.ConnectionPhase
import com.applephotos.android.model.ConnectionStatus
import com.applephotos.android.ui.theme.LocalAppleColors

enum class MainTab(val title: String, val icon: ImageVector) {
    LIBRARY("보관함", Icons.Outlined.PhotoLibrary),
    ALBUMS("앨범", Icons.Outlined.CollectionsBookmark),
    SEARCH("검색", Icons.Outlined.Search)
}

@Composable
fun GlassPillSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(50),
    darkGlass: Boolean = false,
    content: @Composable RowScope.() -> Unit
) {
    val colors = LocalAppleColors.current
    val useDark = darkGlass || colors.isDark

    // Balanced frosted glass: visible separation on pure white without harsh flat outlines
    val surfaceBrush = if (useDark) {
        Brush.verticalGradient(
            colors = listOf(
                Color(0xD62C2C2E),
                Color(0xC21C1C1E)
            )
        )
    } else {
        Brush.verticalGradient(
            colors = listOf(
                Color(0xF5FBFBFD),
                Color(0xE8ECECF1)
            )
        )
    }

    val specularBorder = if (useDark) {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.34f),
                Color.White.copy(alpha = 0.14f),
                Color.White.copy(alpha = 0.24f)
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.90f),
                Color.Black.copy(alpha = 0.10f),
                Color.Black.copy(alpha = 0.12f)
            )
        )
    }

    Row(
        modifier = modifier
            .shadow(
                elevation = if (useDark) 14.dp else 8.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = if (useDark) 0.40f else 0.14f),
                spotColor = Color.Black.copy(alpha = if (useDark) 0.40f else 0.18f)
            )
            .clip(shape)
            .background(surfaceBrush)
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (useDark) 0.08f else 0.50f),
                            Color.Transparent
                        ),
                        endY = size.height * 0.48f
                    )
                )
            }
            .border(width = 0.8.dp, brush = specularBorder, shape = shape),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
fun FloatingPillTabBar(
    selectedTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppleColors.current
    GlassPillSurface(
        modifier = modifier.padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MainTab.entries.forEach { tab ->
                val selected = tab == selectedTab
                val pillBg by animateColorAsState(
                    targetValue = if (selected) {
                        if (colors.isDark) Color(0x33FFFFFF) else Color(0x16000000)
                    } else {
                        Color.Transparent
                    },
                    label = "tabBg"
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) colors.accentBlue else colors.primaryText.copy(alpha = 0.72f),
                    label = "tabFg"
                )

                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(pillBg)
                        .clickable { onSelectTab(tab) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.title,
                        tint = fg,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = tab.title,
                        color = fg,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

fun connectionStatusColor(status: ConnectionStatus, accentBlue: Color): Color = when {
    status.isSyncing -> accentBlue
    status.phase == ConnectionPhase.CONNECTED -> Color(0xFF34C759)
    status.phase == ConnectionPhase.CONNECTING || status.phase == ConnectionPhase.RECONNECTING -> Color(0xFFFF9500)
    status.phase == ConnectionPhase.AUTH_EXPIRED || status.phase == ConnectionPhase.PERMISSION_REQUIRED -> Color(0xFFFF3B30)
    status.phase == ConnectionPhase.OFFLINE -> Color(0xFFFF453A)
    else -> Color(0xFF8E8E93)
}

@Composable
fun ConnectionStatusBadge(
    status: ConnectionStatus,
    onClick: () -> Unit
) {
    val colors = LocalAppleColors.current
    val tintColor by animateColorAsState(
        targetValue = connectionStatusColor(status, colors.accentBlue),
        label = "connBadgeTint"
    )
    val showSpinner = status.isSyncing ||
        status.phase == ConnectionPhase.CONNECTING ||
        status.phase == ConnectionPhase.RECONNECTING

    val icon = when (status.phase) {
        ConnectionPhase.AUTH_EXPIRED -> Icons.Outlined.VpnKey
        ConnectionPhase.PERMISSION_REQUIRED -> Icons.Outlined.SyncProblem
        ConnectionPhase.OFFLINE -> Icons.Outlined.CloudOff
        else -> Icons.Outlined.Dns
    }

    GlassPillSurface(
        shape = CircleShape,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier.padding(8.dp),
            contentAlignment = Alignment.Center
        ) {
            if (showSpinner) {
                CircularProgressIndicator(
                    color = tintColor,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = status.shortStatusLabel,
                    tint = tintColor,
                    modifier = Modifier.size(18.dp)
                )
                // Small live dot in corner when SSE push stream is actively connected
                if (status.phase == ConnectionPhase.CONNECTED && status.isLiveStreamConnected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF34C759))
                    )
                }
            }
        }
    }
}
