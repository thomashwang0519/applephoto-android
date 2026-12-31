package com.applephotos.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.applephotos.android.data.local.ServerAlbumEntity
import com.applephotos.android.model.UploadProgress
import com.applephotos.android.ui.theme.LocalAppleColors

@Composable
fun CreateAlbumDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalAppleColors.current
    var title by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.cardBackground,
        title = {
            Text("새 앨범", color = colors.primaryText, fontWeight = FontWeight.Bold)
        },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                placeholder = { Text("이 앨범의 이름 입력") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                enabled = title.trim().isNotEmpty(),
                onClick = { onConfirm(title.trim()) }
            ) {
                Text("저장", color = colors.accentBlue, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("취소", color = colors.secondaryText)
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumPickerSheet(
    title: String,
    albums: List<ServerAlbumEntity>,
    includeLibraryRootOption: Boolean = false,
    onSelectLibraryRoot: (() -> Unit)? = null,
    onSelectAlbum: (ServerAlbumEntity) -> Unit,
    onCreateNewAlbum: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalAppleColors.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.groupedBackground
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text(
                text = title,
                color = colors.primaryText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 12.dp)
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.cardBackground)
            ) {
                if (includeLibraryRootOption && onSelectLibraryRoot != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectLibraryRoot() }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, tint = colors.accentBlue)
                        Column {
                            Text("맥 사진 보관함 전체에 저장", color = colors.primaryText, fontWeight = FontWeight.SemiBold)
                            Text("특정 앨범 지정 없이 보관함 타임라인에 업로드", color = colors.secondaryText, fontSize = 12.sp)
                        }
                    }
                    HorizontalDivider(color = colors.separator)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onCreateNewAlbum() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, tint = colors.accentBlue)
                    Text("새 앨범 만들기...", color = colors.accentBlue, fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(Modifier.height(12.dp))

            if (albums.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.cardBackground)
                ) {
                    items(albums, key = { it.id }) { album ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectAlbum(album) }
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Folder,
                                    contentDescription = null,
                                    tint = colors.accentBlue
                                )
                                Text(album.title, color = colors.primaryText, fontSize = 15.sp)
                            }
                            Text("${album.count}", color = colors.secondaryText, fontSize = 13.sp)
                        }
                        HorizontalDivider(color = colors.separator)
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
fun UploadProgressBanner(
    progress: UploadProgress,
    modifier: Modifier = Modifier
) {
    if (!progress.active) return
    val colors = LocalAppleColors.current

    GlassPillSurface(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(18.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.2.dp,
                color = colors.accentBlue
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "맥으로 업로드 중 (${progress.currentIndex}/${progress.totalCount})",
                        color = colors.primaryText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${(progress.fraction * 100).toInt()}%",
                        color = colors.accentBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { progress.fraction },
                    color = colors.accentBlue,
                    trackColor = colors.separator,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                )
            }
            Icon(
                imageVector = Icons.Outlined.CloudUpload,
                contentDescription = null,
                tint = colors.accentBlue,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
