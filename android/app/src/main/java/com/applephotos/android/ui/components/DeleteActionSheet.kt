package com.applephotos.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.applephotos.android.model.DeletePlan
import com.applephotos.android.ui.theme.LocalAppleColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeleteActionSheet(
    plan: DeletePlan,
    onDeleteDeviceOnly: () -> Unit,
    onDeleteEverywhere: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalAppleColors.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.groupedBackground.copy(alpha = 0.96f),
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.cardBackground)
            ) {
                Text(
                    text = "선택한 ${plan.totalSelectedCount}개 항목을 어떻게 삭제할까요?",
                    color = colors.secondaryText,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                )

                HorizontalDivider(color = colors.separator)

                // Option 1: Delete from Android device only (keeps Mac server original intact)
                val deviceOnlyEnabled = plan.canDeleteFromDeviceOnly
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = deviceOnlyEnabled) { onDeleteDeviceOnly() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val title = if (deviceOnlyEnabled) {
                        "안드로이드 기기에서만 삭제 (${plan.deviceOnlyTargets.size}장 · ${FormatUtils.formatBytes(plan.deviceOnlyBytesFreed)} 확보)"
                    } else if (plan.deviceOnlyProtectedLocalCount > 0) {
                        "안드로이드 기기에서만 삭제 불가 (미업로드 사진)"
                    } else {
                        "안드로이드 기기에서만 삭제 (기기에 저장된 사본 없음)"
                    }

                    Text(
                        text = title,
                        color = if (deviceOnlyEnabled) colors.accentBlue else colors.secondaryText.copy(alpha = 0.6f),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(3.dp))
                    val sub = when {
                        deviceOnlyEnabled && plan.deviceOnlyProtectedLocalCount > 0 ->
                            "맥 서버에는 남아 계속 조회·다운로드 가능하며, 미업로드 기기 사진 ${plan.deviceOnlyProtectedLocalCount}장은 보호됩니다."
                        deviceOnlyEnabled ->
                            "맥 서버에는 원본이 그대로 남아 앱에서 계속 조회 및 재다운로드할 수 있습니다."
                        plan.deviceOnlyProtectedLocalCount > 0 ->
                            "아직 맥 서버에 업로드되지 않은 사진입니다. 기기 용량만 비우려면 먼저 맥으로 업로드해 주세요."
                        else ->
                            "현재 맥 서버에만 보관된 사진입니다."
                    }
                    Text(
                        text = sub,
                        color = colors.secondaryText,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }

                HorizontalDivider(color = colors.separator)

                // Option 2: Delete from BOTH Mac server and Android device
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onDeleteEverywhere() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "서버와 안드로이드 모두 삭제 (완전 삭제)",
                        color = colors.destructiveRed,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(3.dp))
                    val warn = if (plan.deleteEverywhereUnuploadedCount > 0) {
                        "맥 보관함과 이 기기에서 모두 삭제합니다 (미업로드 기기 사진 ${plan.deleteEverywhereUnuploadedCount}장 영구 삭제 포함)"
                    } else {
                        "맥 사진 보관함과 안드로이드 기기 양쪽에서 모두 삭제합니다."
                    }
                    Text(
                        text = warn,
                        color = if (plan.deleteEverywhereUnuploadedCount > 0) colors.destructiveRed.copy(alpha = 0.85f) else colors.secondaryText,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // Cancel button
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.cardBackground)
                    .clickable { onDismiss() }
                    .padding(vertical = 15.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "취소",
                    color = colors.accentBlue,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
