package com.applephotos.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SyncProblem
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.applephotos.android.data.local.AppSettings
import com.applephotos.android.model.ConnectionPhase
import com.applephotos.android.model.ConnectionRoute
import com.applephotos.android.model.ConnectionStatus
import com.applephotos.android.ui.theme.LocalAppleColors
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionStatusSheet(
    status: ConnectionStatus,
    settings: AppSettings,
    onSyncNow: () -> Unit,
    onForceFullSync: () -> Unit,
    onReconnectNow: () -> Unit,
    onSwitchRoute: (preferTailscale: Boolean) -> Unit,
    onOpenPairing: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalAppleColors.current
    val accent = connectionStatusColor(status, colors.accentBlue)

    // Tick every 5 seconds while sheet is visible so relative time ("방금 전" / "15초 전") stays live
    var nowTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000L)
            nowTick = System.currentTimeMillis()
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "서버 연결 및 동기화 상태",
                color = colors.primaryText,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold
            )

            // 1. Live Status Hero Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.cardBackground)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        val spinning = status.isSyncing ||
                            status.phase == ConnectionPhase.CONNECTING ||
                            status.phase == ConnectionPhase.RECONNECTING
                        if (spinning) {
                            CircularProgressIndicator(
                                color = accent,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(22.dp)
                            )
                        } else {
                            val heroIcon = when (status.phase) {
                                ConnectionPhase.CONNECTED -> Icons.Outlined.CloudDone
                                ConnectionPhase.AUTH_EXPIRED -> Icons.Outlined.VpnKey
                                ConnectionPhase.PERMISSION_REQUIRED -> Icons.Outlined.SyncProblem
                                ConnectionPhase.OFFLINE -> Icons.Outlined.CloudOff
                                else -> Icons.Outlined.Dns
                            }
                            Icon(
                                imageVector = heroIcon,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        val headline = when {
                            status.phase == ConnectionPhase.UNPAIRED -> "맥 서버와 연결되지 않음"
                            status.isSyncing -> "맥 보관함과 동기화 중..."
                            status.phase == ConnectionPhase.CONNECTED && status.isLiveStreamConnected ->
                                "실시간 연결됨 (${status.route.label})"
                            status.phase == ConnectionPhase.CONNECTED ->
                                "연결됨 (${status.route.label})"
                            status.phase == ConnectionPhase.CONNECTING -> "맥 서버 연결 확인 중..."
                            status.phase == ConnectionPhase.RECONNECTING ->
                                "자동 재연결 시도 중 (${status.reconnectAttempt.coerceAtLeast(1)}회)"
                            status.phase == ConnectionPhase.AUTH_EXPIRED -> "인증이 만료되었습니다"
                            status.phase == ConnectionPhase.PERMISSION_REQUIRED -> "맥 사진 보관함 권한 필요"
                            else -> "맥 서버에 연결할 수 없음"
                        }
                        Text(
                            text = headline,
                            color = colors.primaryText,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val subline = when {
                            !settings.isPaired -> "QR 코드 또는 6자리 PIN으로 맥을 연결하세요."
                            status.serverName.isNotBlank() -> "${status.serverName} · ${status.activeHost}:${status.port}"
                            else -> "${settings.activeHost}:${settings.port}"
                        }
                        Text(
                            text = subline,
                            color = colors.secondaryText,
                            fontSize = 13.sp
                        )
                    }
                }

                if (!status.errorMessage.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(accent.copy(alpha = 0.10f))
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = status.errorMessage,
                            color = colors.primaryText,
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                    }
                }
            }

            // 2. Telemetry Details Card (when paired)
            if (settings.isPaired) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.cardBackground)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatusDetailRow(
                        label = "실시간 자동 동기화",
                        value = if (status.isLiveStreamConnected) "활성 · 변경 즉시 반영" else "대기 중",
                        valueColor = if (status.isLiveStreamConnected) Color(0xFF34C759) else colors.secondaryText
                    )
                    HorizontalDivider(color = colors.separator)
                    StatusDetailRow(
                        label = "전송 암호화",
                        value = if (settings.hasPinnedCertificate) {
                            "HTTPS · 인증서 고정 (${settings.certFingerprint.take(12)})"
                        } else {
                            "재페어링 필요"
                        },
                        valueColor = if (settings.hasPinnedCertificate) Color(0xFF34C759) else colors.secondaryText
                    )
                    HorizontalDivider(color = colors.separator)
                    StatusDetailRow(
                        label = "연결 경로",
                        value = when (status.route) {
                            ConnectionRoute.LAN -> "로컬 Wi-Fi (${status.activeHost})"
                            ConnectionRoute.TAILSCALE -> "Tailscale 원격 (${status.activeHost})"
                            ConnectionRoute.NONE -> "미연결"
                        },
                        valueColor = colors.primaryText
                    )
                    if (status.latencyMs != null && status.isOnline) {
                        HorizontalDivider(color = colors.separator)
                        StatusDetailRow(
                            label = "서버 응답 속도",
                            value = "${status.latencyMs} ms",
                            valueColor = if (status.latencyMs < 80) Color(0xFF34C759) else colors.primaryText
                        )
                    }
                    HorizontalDivider(color = colors.separator)
                    StatusDetailRow(
                        label = "마지막 동기화",
                        value = FormatUtils.formatRelativeTime(status.lastSyncedAtMs, nowTick),
                        valueColor = colors.primaryText
                    )
                    if (!status.lastSyncSummary.isNullOrBlank()) {
                        HorizontalDivider(color = colors.separator)
                        StatusDetailRow(
                            label = "최근 동기화 결과",
                            value = status.lastSyncSummary,
                            valueColor = colors.secondaryText
                        )
                    }
                    if (status.serverAssetCount != null && status.serverAssetCount > 0) {
                        HorizontalDivider(color = colors.separator)
                        StatusDetailRow(
                            label = "맥 보관함 항목",
                            value = "${status.serverAssetCount}개",
                            valueColor = colors.primaryText
                        )
                    }
                }

                // 3. Route Switcher (when both LAN and Tailscale are configured)
                if (settings.lanHost.isNotBlank() && settings.tailscaleHost.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(colors.cardBackground)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "접속 경로 빠른 전환",
                            color = colors.secondaryText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val lanSelected = !settings.preferTailscale
                            RouteChoiceChip(
                                title = "로컬 Wi-Fi",
                                subtitle = settings.lanHost,
                                selected = lanSelected,
                                modifier = Modifier.weight(1f),
                                onClick = { onSwitchRoute(false) }
                            )
                            RouteChoiceChip(
                                title = "Tailscale",
                                subtitle = settings.tailscaleHost,
                                selected = !lanSelected,
                                modifier = Modifier.weight(1f),
                                onClick = { onSwitchRoute(true) }
                            )
                        }
                    }
                }

                // 4. Primary Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        enabled = !status.isSyncing,
                        onClick = onSyncNow,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Sync, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("지금 동기화", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }

                    OutlinedButton(
                        onClick = onReconnectNow,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, tint = colors.accentBlue, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("다시 연결", color = colors.accentBlue, fontWeight = FontWeight.SemiBold)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !status.isSyncing) { onForceFullSync() }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Outlined.Bolt, contentDescription = null, tint = colors.secondaryText, modifier = Modifier.size(16.dp))
                        Text("전체 재동기화", color = colors.secondaryText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                if (status.phase == ConnectionPhase.AUTH_EXPIRED) onOpenPairing()
                                else onOpenSettings()
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Outlined.Settings, contentDescription = null, tint = colors.accentBlue, modifier = Modifier.size(16.dp))
                        Text(
                            text = if (status.phase == ConnectionPhase.AUTH_EXPIRED) "다시 페어링" else "서버 설정",
                            color = colors.accentBlue,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            } else {
                Button(
                    onClick = onOpenPairing,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.Wifi, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("맥 사진 서버 페어링하기", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun StatusDetailRow(
    label: String,
    value: String,
    valueColor: Color
) {
    val colors = LocalAppleColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = colors.secondaryText,
            fontSize = 13.sp
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun RouteChoiceChip(
    title: String,
    subtitle: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalAppleColors.current
    val bg = if (selected) colors.accentBlue.copy(alpha = 0.14f) else colors.groupedBackground
    val titleColor = if (selected) colors.accentBlue else colors.primaryText

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = title,
            color = titleColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = subtitle,
            color = colors.secondaryText,
            fontSize = 11.sp,
            maxLines = 1
        )
    }
}
