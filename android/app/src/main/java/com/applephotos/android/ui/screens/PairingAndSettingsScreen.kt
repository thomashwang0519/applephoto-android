package com.applephotos.android.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.applephotos.android.data.local.AppSettings
import com.applephotos.android.model.ConnectionStatus
import com.applephotos.android.model.DiscoveredServer
import com.applephotos.android.model.QRPairingPayload
import com.applephotos.android.model.SortDirection
import com.applephotos.android.model.ThemePreference
import com.applephotos.android.ui.components.FormatUtils
import com.applephotos.android.ui.components.connectionStatusColor
import com.applephotos.android.ui.theme.LocalAppleColors
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingModalSheet(
    discoveredServers: List<DiscoveredServer>,
    initialHost: String,
    initialTailscaleHost: String,
    initialPort: Int,
    parseQr: (String) -> QRPairingPayload?,
    onPair: (lanHost: String, tailscaleHost: String?, port: Int, pin: String, certFingerprint: String?) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalAppleColors.current
    val context = LocalContext.current

    var host by remember { mutableStateOf(initialHost) }
    var tailscaleHost by remember { mutableStateOf(initialTailscaleHost) }
    var portText by remember { mutableStateOf(initialPort.toString()) }
    var pin by remember { mutableStateOf("") }
    var showQrScanner by remember { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) showQrScanner = true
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
                text = "맥 사진 서버 연결",
                color = colors.primaryText,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "맥 상단 메뉴바의 Mac Photos Server 아이콘을 눌러 QR 코드를 스캔하거나 6자리 PIN을 입력하세요.",
                color = colors.secondaryText,
                fontSize = 13.sp
            )

            // QR Code Scanner button or inline preview
            if (showQrScanner) {
                QrScannerPreview(
                    onQrRawDetected = { raw ->
                        val parsed = parseQr(raw)
                        if (parsed != null) {
                            showQrScanner = false
                            host = parsed.host
                            tailscaleHost = parsed.tailscaleHost ?: ""
                            portText = parsed.port.toString()
                            pin = parsed.pin
                            onPair(parsed.host, parsed.tailscaleHost, parsed.port, parsed.pin, parsed.certFingerprint)
                        }
                    }
                )
            } else {
                Button(
                    onClick = {
                        val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                            PackageManager.PERMISSION_GRANTED
                        if (hasCam) showQrScanner = true
                        else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, tint = Color.White)
                    Spacer(Modifier.size(8.dp))
                    Text("맥 메뉴바 QR 코드로 즉시 연결", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }

            // Bonjour Auto-discovered Macs on the same Wi-Fi
            if (discoveredServers.isNotEmpty()) {
                Text(
                    text = "같은 Wi-Fi에서 자동 발견된 Mac",
                    color = colors.secondaryText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.cardBackground)
                ) {
                    discoveredServers.forEachIndexed { idx, srv ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    host = srv.host
                                    portText = srv.port.toString()
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(Icons.Outlined.LaptopMac, contentDescription = null, tint = colors.accentBlue)
                            Column {
                                Text(srv.name, color = colors.primaryText, fontWeight = FontWeight.SemiBold)
                                Text("${srv.host}:${srv.port}", color = colors.secondaryText, fontSize = 12.sp)
                            }
                        }
                        if (idx < discoveredServers.lastIndex) {
                            HorizontalDivider(color = colors.separator)
                        }
                    }
                }
            }

            // Manual / Tailscale input form
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.cardBackground)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("로컬 Wi-Fi IP 주소 (예: 192.168.0.10)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = tailscaleHost,
                    onValueChange = { tailscaleHost = it },
                    label = { Text("Tailscale 원격 IP (선택 · 예: 100.90.1.2)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it },
                        label = { Text("포트") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { if (it.length <= 6) pin = it },
                        label = { Text("6자리 PIN") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true,
                        modifier = Modifier.weight(1.4f)
                    )
                }

                Button(
                    enabled = (host.isNotBlank() || tailscaleHost.isNotBlank()) && pin.length == 6,
                    onClick = {
                        val port = portText.toIntOrNull() ?: 8765
                        val cleanHost = host.trim()
                        val bonjourFp = discoveredServers.firstOrNull {
                            cleanHost.isNotBlank() && it.host.equals(cleanHost, ignoreCase = true) && it.port == port
                        }?.certFingerprint
                        onPair(cleanHost, tailscaleHost.trim().ifBlank { null }, port, pin.trim(), bonjourFp)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("PIN으로 페어링 연결", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}

@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
@Composable
private fun QrScannerPreview(
    onQrRawDetected: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember { BarcodeScanning.getClient() }
    var consumed by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { scanner.close() }
            executor.shutdown()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black)
    ) {
        AndroidView(
            factory = { ctx ->
                val previewView = PreviewView(ctx)
                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                cameraProviderFuture.addListener({
                    val provider = cameraProviderFuture.get()
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()

                    analysis.setAnalyzer(executor) { imageProxy ->
                        val mediaImg = imageProxy.image
                        if (mediaImg != null && !consumed) {
                            val input = InputImage.fromMediaImage(mediaImg, imageProxy.imageInfo.rotationDegrees)
                            scanner.process(input)
                                .addOnSuccessListener { barcodes ->
                                    val raw = barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue
                                    if (!raw.isNullOrBlank() && !consumed) {
                                        consumed = true
                                        onQrRawDetected(raw)
                                    }
                                }
                                .addOnCompleteListener { imageProxy.close() }
                        } else {
                            imageProxy.close()
                        }
                    }

                    runCatching {
                        provider.unbindAll()
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            analysis
                        )
                    }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            },
            modifier = Modifier.fillMaxWidth().height(220.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsModalSheet(
    settings: AppSettings,
    connectionStatus: ConnectionStatus,
    onChangeSortDirection: (SortDirection) -> Unit,
    onChangeTheme: (ThemePreference) -> Unit,
    onToggleIncludeAllFolders: (Boolean) -> Unit,
    onTogglePreferTailscale: (Boolean) -> Unit,
    onSaveLanHost: (String) -> Unit,
    onSaveTailscaleHost: (String) -> Unit,
    onOpenConnectionStatus: () -> Unit,
    onClearThumbnailCache: () -> Unit,
    onOpenPairing: () -> Unit,
    onUnpair: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalAppleColors.current
    var lanInput by remember(settings.lanHost) { mutableStateOf(settings.lanHost) }
    var tailscaleInput by remember(settings.tailscaleHost) { mutableStateOf(settings.tailscaleHost) }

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
            Text("설정", color = colors.primaryText, fontSize = 22.sp, fontWeight = FontWeight.Bold)

            // 1. Timeline & Theme Preferences
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.cardBackground)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("화면 및 타임라인", color = colors.secondaryText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Apple 방식 하단 최신순 정렬", color = colors.primaryText, fontSize = 15.sp)
                        Text("켜면 맨 아래에 최신 사진이 오고 위로 스크롤해 과거로 이동합니다", color = colors.secondaryText, fontSize = 12.sp)
                    }
                    Switch(
                        checked = settings.sortDirection == SortDirection.NEWEST_BOTTOM,
                        onCheckedChange = { bottom ->
                            onChangeSortDirection(if (bottom) SortDirection.NEWEST_BOTTOM else SortDirection.NEWEST_TOP)
                        }
                    )
                }

                HorizontalDivider(color = colors.separator)

                Text("색상 테마", color = colors.primaryText, fontSize = 15.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemePreference.entries.forEach { pref ->
                        val active = settings.themePreference == pref
                        Text(
                            text = pref.label,
                            color = if (active) Color.White else colors.primaryText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) colors.accentBlue else colors.groupedBackground)
                                .clickable { onChangeTheme(pref) }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                HorizontalDivider(color = colors.separator)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("기기의 모든 이미지 폴더 통합 표시", color = colors.primaryText, fontSize = 15.sp)
                        Text("끄면 기본 카메라·스크린샷·다운로드 폴더만 타임라인에 표시합니다", color = colors.secondaryText, fontSize = 12.sp)
                    }
                    Switch(
                        checked = settings.includeAllLocalFolders,
                        onCheckedChange = onToggleIncludeAllFolders
                    )
                }
            }

            // 2. Mac Server & Tailscale Connection
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.cardBackground)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("맥 사진 서버 연결", color = colors.secondaryText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)

                if (settings.isPaired) {
                    val statusDot = connectionStatusColor(connectionStatus, colors.accentBlue)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.groupedBackground)
                            .clickable { onOpenConnectionStatus() }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(statusDot)
                                )
                                Text(
                                    text = "${settings.serverName} · ${connectionStatus.shortStatusLabel}",
                                    color = colors.primaryText,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Text(
                                text = "마지막 동기화: ${FormatUtils.formatRelativeTime(connectionStatus.lastSyncedAtMs)}",
                                color = colors.secondaryText,
                                fontSize = 12.sp
                            )
                        }
                        Text(
                            text = "상태 보기",
                            color = colors.accentBlue,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    OutlinedTextField(
                        value = lanInput,
                        onValueChange = { lanInput = it },
                        label = { Text("로컬 Wi-Fi 주소") },
                        singleLine = true,
                        trailingIcon = {
                            TextButton(onClick = { onSaveLanHost(lanInput) }) {
                                Text("저장", color = colors.accentBlue)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = tailscaleInput,
                        onValueChange = { tailscaleInput = it },
                        label = { Text("Tailscale 원격 주소") },
                        singleLine = true,
                        trailingIcon = {
                            TextButton(onClick = { onSaveTailscaleHost(tailscaleInput) }) {
                                Text("저장", color = colors.accentBlue)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (settings.tailscaleHost.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Tailscale 원격 주소 우선 사용", color = colors.primaryText, fontSize = 14.sp)
                            Switch(
                                checked = settings.preferTailscale,
                                onCheckedChange = onTogglePreferTailscale
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(onClick = onOpenPairing) {
                            Text("다른 맥과 재페어링", color = colors.accentBlue)
                        }
                        TextButton(onClick = onUnpair) {
                            Text("연결 해제", color = colors.destructiveRed)
                        }
                    }
                } else {
                    Button(
                        onClick = onOpenPairing,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("맥 사진 서버 페어링하기", color = Color.White)
                    }
                }
            }

            // 3. Offline Thumbnail Cache management
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.cardBackground)
                    .clickable { onClearThumbnailCache() }
                    .padding(16.dp)
            ) {
                Text("오프라인 썸네일 디스크 캐시 비우기", color = colors.accentBlue, fontWeight = FontWeight.SemiBold)
                Text("맥 서버 사진과 로컬 사진 원본은 삭제되지 않습니다.", color = colors.secondaryText, fontSize = 12.sp)
            }

            Spacer(Modifier.height(14.dp))
        }
    }
}
