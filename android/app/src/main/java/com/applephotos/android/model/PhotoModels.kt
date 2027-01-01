package com.applephotos.android.model

import kotlinx.serialization.Serializable

@Serializable
data class ServerInfoResponse(
    val serverName: String,
    val version: String = "1.2.0",
    val pairingRequired: Boolean = true,
    val libraryId: String? = null,
    val lanHost: String? = null,
    val tailscaleHost: String? = null,
    val photosAuthorized: Boolean? = null,
    val libraryVersion: Long? = null,
    val certFingerprint: String? = null
)

@Serializable
data class ServerStatusResponse(
    val serverName: String,
    val version: String = "1.2.0",
    val libraryId: String = "",
    val photosAuthorized: Boolean = true,
    val lanHost: String = "",
    val tailscaleHost: String? = null,
    val port: Int = 8765,
    val libraryVersion: Long = 0L,
    val assetCount: Int = 0,
    val serverTimeMs: Long = 0L,
    val activeLiveClients: Int = 0,
    val certFingerprint: String? = null
)

@Serializable
data class LibraryChangeEvent(
    val version: Long = 0L,
    val timestampMs: Long = 0L,
    val reason: String = ""
)

@Serializable
data class PairRequest(
    val pin: String,
    val deviceName: String,
    val deviceId: String? = null
)

@Serializable
data class PairResponse(
    val token: String,
    val serverName: String,
    val libraryId: String,
    val certFingerprint: String? = null
)

@Serializable
data class QRPairingPayload(
    val name: String,
    val host: String,
    val tailscaleHost: String? = null,
    val port: Int = 8765,
    val pin: String,
    val certFingerprint: String? = null
)

@Serializable
data class AssetDTO(
    val id: String,
    val filename: String,
    val mediaType: String,
    val subtypes: List<String> = emptyList(),
    val width: Int = 0,
    val height: Int = 0,
    val createdAt: Long,
    val modifiedAt: Long = createdAt,
    val durationMs: Long = 0L,
    val fileSize: Long = 0L,
    val isFavorite: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationName: String? = null,
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val sceneLabels: List<String> = emptyList()
)

@Serializable
data class SyncResponse(
    val fullSync: Boolean,
    val upserted: List<AssetDTO>,
    val deletedIds: List<String> = emptyList(),
    val nextSyncToken: String = "",
    val hasMore: Boolean = false,
    val nextOffset: Int? = null,
    val totalCount: Int? = null
)

@Serializable
data class FolderDTO(
    val id: String,
    val title: String,
    val parentId: String? = null,
    val subFolderIds: List<String> = emptyList(),
    val albumIds: List<String> = emptyList(),
    val previewAssetIds: List<String> = emptyList()
)

@Serializable
data class AlbumDTO(
    val id: String,
    val title: String,
    val folderId: String? = null,
    val count: Int = 0,
    val coverAssetId: String? = null,
    val assetIds: List<String> = emptyList()
)

@Serializable
data class SmartMediaTypeDTO(
    val key: String,
    val title: String,
    val count: Int
)

@Serializable
data class AlbumsResponse(
    val folders: List<FolderDTO> = emptyList(),
    val albums: List<AlbumDTO> = emptyList(),
    val mediaTypes: List<SmartMediaTypeDTO> = emptyList()
)

@Serializable
data class AlbumRefDTO(
    val id: String,
    val title: String
)

@Serializable
data class AssetExifResponse(
    val id: String,
    val filename: String,
    val width: Int,
    val height: Int,
    val fileSize: Long,
    val createdAt: Long,
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val lensModel: String? = null,
    val focalLength: String? = null,
    val fNumber: String? = null,
    val exposureTime: String? = null,
    val iso: Int? = null,
    val codec: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationName: String? = null,
    val albums: List<AlbumRefDTO> = emptyList()
)

@Serializable
data class SearchSuggestionsResponse(
    val years: List<String> = emptyList(),
    val places: List<String> = emptyList(),
    val scenes: List<String> = emptyList(),
    val cameras: List<String> = emptyList()
)

@Serializable
data class SearchResponse(
    val query: String,
    val assetIds: List<String> = emptyList()
)

@Serializable
data class FavoriteMutationRequest(
    val ids: List<String>,
    val isFavorite: Boolean
)

@Serializable
data class DeleteMutationRequest(
    val ids: List<String>
)

@Serializable
data class CreateAlbumRequest(
    val title: String,
    val assetIds: List<String>? = null
)

@Serializable
data class CreateAlbumResponse(
    val albumId: String,
    val title: String
)

@Serializable
data class AlbumItemsMutationRequest(
    val albumId: String,
    val addIds: List<String>? = null,
    val removeIds: List<String>? = null
)

@Serializable
data class UploadResponse(
    val asset: AssetDTO
)

@Serializable
data class MutationResultResponse(
    val ok: Boolean,
    val affectedCount: Int
)

enum class StorageState {
    SERVER_ONLY,
    SYNCED_BOTH,
    LOCAL_ONLY
}

enum class TimelineFilter(val label: String) {
    ALL("전체 통합"),
    SERVER("맥 서버"),
    LOCAL_UNUPLOADED("미업로드 기기 사진")
}

enum class GridDensity(val columns: Int, val label: String) {
    YEARS(7, "연"),
    MONTHS(5, "월"),
    DAYS(3, "일"),
    ALL(4, "모든 사진")
}

enum class SortDirection {
    NEWEST_TOP,
    NEWEST_BOTTOM
}

enum class ThemePreference(val label: String) {
    SYSTEM("시스템 연동"),
    LIGHT("라이트"),
    DARK("OLED 다크")
}

data class LocalMediaItem(
    val localId: Long,
    val contentUri: String,
    val filename: String,
    val isVideo: Boolean,
    val width: Int,
    val height: Int,
    val createdAt: Long,
    val durationMs: Long,
    val fileSize: Long,
    val bucketName: String
)

data class UnifiedPhoto(
    val uid: String,
    val serverId: String?,
    val localId: Long?,
    val localContentUri: String?,
    val storageState: StorageState,
    val filename: String,
    val isVideo: Boolean,
    val isLivePhoto: Boolean,
    val isScreenshot: Boolean,
    val isPanorama: Boolean,
    val isSelfie: Boolean,
    val isFavorite: Boolean,
    val width: Int,
    val height: Int,
    val createdAt: Long,
    val durationMs: Long,
    val fileSize: Long,
    val localFileSize: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationName: String? = null,
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val sceneLabels: List<String> = emptyList(),
    val localBucketName: String? = null
) {
    val aspectRatio: Float
        get() = if (width > 0 && height > 0) {
            (width.toFloat() / height.toFloat()).coerceIn(0.45f, 2.4f)
        } else {
            1f
        }
}

data class DiscoveredServer(
    val name: String,
    val host: String,
    val port: Int,
    val certFingerprint: String? = null
)

enum class ConnectionPhase {
    UNPAIRED,
    CONNECTING,
    CONNECTED,
    SYNCING,
    RECONNECTING,
    OFFLINE,
    AUTH_EXPIRED,
    PERMISSION_REQUIRED
}

enum class ConnectionRoute(val label: String) {
    NONE("미연결"),
    LAN("로컬 Wi-Fi"),
    TAILSCALE("Tailscale")
}

data class ConnectionStatus(
    val phase: ConnectionPhase = ConnectionPhase.UNPAIRED,
    val route: ConnectionRoute = ConnectionRoute.NONE,
    val serverName: String = "",
    val activeHost: String = "",
    val port: Int = 8765,
    val latencyMs: Long? = null,
    val isLiveStreamConnected: Boolean = false,
    val isSyncing: Boolean = false,
    val lastSyncedAtMs: Long = 0L,
    val lastConnectedAtMs: Long = 0L,
    val lastSyncSummary: String? = null,
    val errorMessage: String? = null,
    val reconnectAttempt: Int = 0,
    val serverAssetCount: Int? = null
) {
    val isOnline: Boolean
        get() = phase == ConnectionPhase.CONNECTED || phase == ConnectionPhase.SYNCING

    val shortStatusLabel: String
        get() = when {
            phase == ConnectionPhase.UNPAIRED -> "미연결"
            isSyncing -> "동기화 중"
            phase == ConnectionPhase.CONNECTED && isLiveStreamConnected -> "${route.label} · 실시간"
            phase == ConnectionPhase.CONNECTED -> "${route.label} 연결됨"
            phase == ConnectionPhase.CONNECTING -> "연결 확인 중"
            phase == ConnectionPhase.RECONNECTING -> "재연결 중"
            phase == ConnectionPhase.AUTH_EXPIRED -> "재페어링 필요"
            phase == ConnectionPhase.PERMISSION_REQUIRED -> "맥 권한 필요"
            else -> "오프라인"
        }
}

data class UploadProgress(
    val active: Boolean = false,
    val currentIndex: Int = 0,
    val totalCount: Int = 0,
    val currentFilename: String = "",
    val fraction: Float = 0f
)

data class DeletePlan(
    val totalSelectedCount: Int,
    // Safe device-only targets: ONLY items already backed up on Mac server (SYNCED_BOTH)
    val deviceOnlyTargets: List<UnifiedPhoto>,
    val deviceOnlyProtectedLocalCount: Int,
    val deviceOnlyBytesFreed: Long,
    // Full deletion targets: both Mac server and Android device
    val deleteEverywhereServerIds: List<String>,
    val deleteEverywhereLocalUris: List<String>,
    val deleteEverywhereLocalIds: List<Long>,
    val deleteEverywhereUnuploadedCount: Int
) {
    val canDeleteFromDeviceOnly: Boolean
        get() = deviceOnlyTargets.isNotEmpty()
}
