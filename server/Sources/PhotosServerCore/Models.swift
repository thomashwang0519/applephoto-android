import Foundation

public struct ServerInfoResponse: Codable {
    public let serverName: String
    public let version: String
    public let pairingRequired: Bool
    public let libraryId: String?
    public let lanHost: String?
    public let tailscaleHost: String?
    public let photosAuthorized: Bool?
    public let libraryVersion: Int64?
    public let certFingerprint: String?

    public init(
        serverName: String,
        version: String = "1.2.0",
        pairingRequired: Bool = true,
        libraryId: String? = nil,
        lanHost: String? = nil,
        tailscaleHost: String? = nil,
        photosAuthorized: Bool? = nil,
        libraryVersion: Int64? = nil,
        certFingerprint: String? = nil
    ) {
        self.serverName = serverName
        self.version = version
        self.pairingRequired = pairingRequired
        self.libraryId = libraryId
        self.lanHost = lanHost
        self.tailscaleHost = tailscaleHost
        self.photosAuthorized = photosAuthorized
        self.libraryVersion = libraryVersion
        self.certFingerprint = certFingerprint
    }
}

public struct ServerStatusResponse: Codable {
    public let serverName: String
    public let version: String
    public let libraryId: String
    public let photosAuthorized: Bool
    public let lanHost: String
    public let tailscaleHost: String?
    public let port: UInt16
    public let libraryVersion: Int64
    public let assetCount: Int
    public let serverTimeMs: Int64
    public let activeLiveClients: Int
    public let certFingerprint: String?

    public init(
        serverName: String,
        version: String = "1.2.0",
        libraryId: String,
        photosAuthorized: Bool,
        lanHost: String,
        tailscaleHost: String?,
        port: UInt16,
        libraryVersion: Int64,
        assetCount: Int,
        serverTimeMs: Int64,
        activeLiveClients: Int,
        certFingerprint: String? = nil
    ) {
        self.serverName = serverName
        self.version = version
        self.libraryId = libraryId
        self.photosAuthorized = photosAuthorized
        self.lanHost = lanHost
        self.tailscaleHost = tailscaleHost
        self.port = port
        self.libraryVersion = libraryVersion
        self.assetCount = assetCount
        self.serverTimeMs = serverTimeMs
        self.activeLiveClients = activeLiveClients
        self.certFingerprint = certFingerprint
    }
}

public struct LibraryChangeEvent: Codable, Equatable {
    public let version: Int64
    public let timestampMs: Int64
    public let reason: String

    public init(version: Int64, timestampMs: Int64, reason: String) {
        self.version = version
        self.timestampMs = timestampMs
        self.reason = reason
    }
}

public struct ActiveClientInfo: Equatable, Identifiable {
    public let id: String
    public let deviceName: String
    public let remoteAddress: String
    public let connectedAtMs: Int64
    public let lastSeenMs: Int64
    public let isLiveStream: Bool

    public init(
        id: String,
        deviceName: String,
        remoteAddress: String,
        connectedAtMs: Int64,
        lastSeenMs: Int64,
        isLiveStream: Bool
    ) {
        self.id = id
        self.deviceName = deviceName
        self.remoteAddress = remoteAddress
        self.connectedAtMs = connectedAtMs
        self.lastSeenMs = lastSeenMs
        self.isLiveStream = isLiveStream
    }
}

public struct PairRequest: Codable {
    public let pin: String
    public let deviceName: String
    public let deviceId: String?

    public init(pin: String, deviceName: String, deviceId: String? = nil) {
        self.pin = pin
        self.deviceName = deviceName
        self.deviceId = deviceId
    }
}

public struct PairResponse: Codable {
    public let token: String
    public let serverName: String
    public let libraryId: String
    public let certFingerprint: String?

    public init(token: String, serverName: String, libraryId: String, certFingerprint: String? = nil) {
        self.token = token
        self.serverName = serverName
        self.libraryId = libraryId
        self.certFingerprint = certFingerprint
    }
}

public struct QRPairingPayload: Codable {
    public let name: String
    public let host: String
    public let tailscaleHost: String?
    public let port: UInt16
    public let pin: String
    public let certFingerprint: String?

    public init(
        name: String,
        host: String,
        tailscaleHost: String?,
        port: UInt16,
        pin: String,
        certFingerprint: String? = nil
    ) {
        self.name = name
        self.host = host
        self.tailscaleHost = tailscaleHost
        self.port = port
        self.pin = pin
        self.certFingerprint = certFingerprint
    }
}

public struct AssetDTO: Codable, Equatable {
    public let id: String
    public let filename: String
    public let mediaType: String       // "image" | "video"
    public let subtypes: [String]      // ["livePhoto", "screenshot", "panorama", "hdr", "selfie"]
    public let width: Int
    public let height: Int
    public let createdAt: Int64        // epoch ms
    public let modifiedAt: Int64       // epoch ms
    public let durationMs: Int64
    public let fileSize: Int64
    public let isFavorite: Bool
    public let latitude: Double?
    public let longitude: Double?
    public let locationName: String?
    public let cameraMake: String?
    public let cameraModel: String?
    public let sceneLabels: [String]
}

public struct SyncResponse: Codable {
    public let fullSync: Bool
    public let upserted: [AssetDTO]
    public let deletedIds: [String]
    public let nextSyncToken: String
    public let hasMore: Bool
    public let nextOffset: Int?
    public let totalCount: Int?

    public init(
        fullSync: Bool,
        upserted: [AssetDTO],
        deletedIds: [String],
        nextSyncToken: String,
        hasMore: Bool = false,
        nextOffset: Int? = nil,
        totalCount: Int? = nil
    ) {
        self.fullSync = fullSync
        self.upserted = upserted
        self.deletedIds = deletedIds
        self.nextSyncToken = nextSyncToken
        self.hasMore = hasMore
        self.nextOffset = nextOffset
        self.totalCount = totalCount
    }
}

public struct FolderDTO: Codable {
    public let id: String
    public let title: String
    public let parentId: String?
    public let subFolderIds: [String]
    public let albumIds: [String]
    public let previewAssetIds: [String]
}

public struct AlbumDTO: Codable {
    public let id: String
    public let title: String
    public let folderId: String?
    public let count: Int
    public let coverAssetId: String?
    public let assetIds: [String]
}

public struct SmartMediaTypeDTO: Codable {
    public let key: String
    public let title: String
    public let count: Int
}

public struct AlbumsResponse: Codable {
    public let folders: [FolderDTO]
    public let albums: [AlbumDTO]
    public let mediaTypes: [SmartMediaTypeDTO]
}

public struct AlbumRefDTO: Codable {
    public let id: String
    public let title: String
}

public struct AssetExifResponse: Codable {
    public let id: String
    public let filename: String
    public let width: Int
    public let height: Int
    public let fileSize: Int64
    public let createdAt: Int64
    public let cameraMake: String?
    public let cameraModel: String?
    public let lensModel: String?
    public let focalLength: String?
    public let fNumber: String?
    public let exposureTime: String?
    public let iso: Int?
    public let codec: String?
    public let latitude: Double?
    public let longitude: Double?
    public let locationName: String?
    public let albums: [AlbumRefDTO]
}

public struct SearchSuggestionsResponse: Codable {
    public let years: [String]
    public let places: [String]
    public let scenes: [String]
    public let cameras: [String]
}

public struct SearchResponse: Codable {
    public let query: String
    public let assetIds: [String]
}

public struct FavoriteMutationRequest: Codable {
    public let ids: [String]
    public let isFavorite: Bool
}

public struct DeleteMutationRequest: Codable {
    public let ids: [String]
}

public struct CreateAlbumRequest: Codable {
    public let title: String
    public let assetIds: [String]?
}

public struct CreateAlbumResponse: Codable {
    public let albumId: String
    public let title: String
}

public struct AlbumItemsMutationRequest: Codable {
    public let albumId: String
    public let addIds: [String]?
    public let removeIds: [String]?
}

public struct UploadResponse: Codable {
    public let asset: AssetDTO
}

public struct MutationResultResponse: Codable {
    public let ok: Bool
    public let affectedCount: Int
}

public struct ErrorResponse: Codable {
    public let error: String
}
