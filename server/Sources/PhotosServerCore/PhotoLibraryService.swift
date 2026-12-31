import Foundation
import Photos
import ImageIO
import UniformTypeIdentifiers
import AppKit
import CryptoKit

public enum PhotoServiceError: LocalizedError {
    case unauthorized(String)
    case assetNotFound(String)
    case albumNotFound(String)
    case resourceUnavailable(String)
    case operationFailed(String)

    public var errorDescription: String? {
        switch self {
        case .unauthorized(let msg),
             .assetNotFound(let msg),
             .albumNotFound(let msg),
             .resourceUnavailable(let msg),
             .operationFailed(let msg):
            return msg
        }
    }
}

public final class PhotoLibraryService: NSObject, PHPhotoLibraryChangeObserver {
    private let cacheRoot: URL
    private let thumbCacheDir: URL
    private let mediaCacheDir: URL
    private let sqliteReader: SQLiteSceneReader
    private let metaLock = NSLock()
    private var cachedExtraMeta: [String: SQLiteSceneReader.ExtraMetadata] = [:]
    private var lastMetaRefresh: Date = .distantPast

    private let observerLock = NSLock()
    private var isObserverRegistered = false
    private var _libraryVersion: Int64 = 1
    private var pendingChangeWorkItem: DispatchWorkItem?
    private let changeQueue = DispatchQueue(label: "com.applephotos.macserver.librarychange", qos: .utility)

    private struct FullSyncSnapshot {
        let libraryVersion: Int64
        let createdAt: Date
        let assets: [AssetDTO]
        let nextSyncToken: String
    }

    private let fullSyncLock = NSLock()
    private var cachedFullSyncSnapshot: FullSyncSnapshot?

    /// Called whenever `.photoslibrary` changes (from Photos.app, iCloud sync, or server write APIs).
    public var onLibraryChanged: ((Int64, String) -> Void)?

    public var libraryVersion: Int64 {
        observerLock.lock()
        defer { observerLock.unlock() }
        return _libraryVersion
    }

    public init(cacheDirectory: URL? = nil, sqliteReader: SQLiteSceneReader = SQLiteSceneReader()) {
        let base = cacheDirectory ?? FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first!
            .appendingPathComponent("MacPhotosServer", isDirectory: true)
        self.cacheRoot = base
        self.thumbCacheDir = base.appendingPathComponent("thumbs", isDirectory: true)
        self.mediaCacheDir = base.appendingPathComponent("media", isDirectory: true)
        self.sqliteReader = sqliteReader
        super.init()
        try? FileManager.default.createDirectory(at: thumbCacheDir, withIntermediateDirectories: true)
        try? FileManager.default.createDirectory(at: mediaCacheDir, withIntermediateDirectories: true)
        registerChangeObserverIfAuthorized()
    }

    deinit {
        observerLock.lock()
        let wasRegistered = isObserverRegistered
        isObserverRegistered = false
        pendingChangeWorkItem?.cancel()
        observerLock.unlock()
        if wasRegistered {
            PHPhotoLibrary.shared().unregisterChangeObserver(self)
        }
    }

    public func registerChangeObserverIfAuthorized() {
        guard isAuthorized else { return }
        observerLock.lock()
        let shouldRegister = !isObserverRegistered
        if shouldRegister {
            isObserverRegistered = true
        }
        observerLock.unlock()
        if shouldRegister {
            PHPhotoLibrary.shared().register(self)
        }
    }

    public func photoLibraryDidChange(_ changeInstance: PHChange) {
        scheduleLibraryChangeBroadcast(reason: "libraryChanged")
    }

    private func notifyMutationCompleted(reason: String = "mutation") {
        // Invalidate SQLite metadata cache TTL so any new metadata is picked up promptly
        metaLock.lock()
        lastMetaRefresh = .distantPast
        metaLock.unlock()
        fullSyncLock.lock()
        cachedFullSyncSnapshot = nil
        fullSyncLock.unlock()
        scheduleLibraryChangeBroadcast(reason: reason, debounceSeconds: 0.15)
    }

    private func scheduleLibraryChangeBroadcast(reason: String, debounceSeconds: TimeInterval = 0.35) {
        fullSyncLock.lock()
        cachedFullSyncSnapshot = nil
        fullSyncLock.unlock()
        observerLock.lock()
        pendingChangeWorkItem?.cancel()
        let item = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.observerLock.lock()
            self._libraryVersion += 1
            let nextVersion = self._libraryVersion
            let callback = self.onLibraryChanged
            self.observerLock.unlock()
            callback?(nextVersion, reason)
        }
        pendingChangeWorkItem = item
        observerLock.unlock()
        changeQueue.asyncAfter(deadline: .now() + debounceSeconds, execute: item)
    }

    // MARK: - Authorization

    public var authorizationStatus: PHAuthorizationStatus {
        PHPhotoLibrary.authorizationStatus(for: .readWrite)
    }

    public var isAuthorized: Bool {
        let status = authorizationStatus
        return status == .authorized || status == .limited
    }

    public func requestAuthorization() async -> PHAuthorizationStatus {
        let status = await PHPhotoLibrary.requestAuthorization(for: .readWrite)
        if status == .authorized || status == .limited {
            registerChangeObserverIfAuthorized()
        }
        return status
    }

    public func quickAssetCount() -> Int {
        guard isAuthorized else { return 0 }
        let opts = PHFetchOptions()
        opts.includeHiddenAssets = false
        return PHAsset.fetchAssets(with: opts).count
    }

    private func ensureAuthorized() throws {
        guard isAuthorized else {
            throw PhotoServiceError.unauthorized("맥에서 사진 보관함 접근 권한이 허용되지 않았습니다. 메뉴바의 MacPhotosServer에서 권한을 허용해 주세요.")
        }
        registerChangeObserverIfAuthorized()
    }

    private func refreshedExtraMetadata(force: Bool = false) -> [String: SQLiteSceneReader.ExtraMetadata] {
        metaLock.lock()
        defer { metaLock.unlock() }
        if force || Date().timeIntervalSince(lastMetaRefresh) > 120 || cachedExtraMeta.isEmpty {
            let loaded = sqliteReader.loadExtraMetadataByUUID()
            if !loaded.isEmpty {
                cachedExtraMeta = loaded
            }
            lastMetaRefresh = Date()
        }
        return cachedExtraMeta
    }

    // MARK: - Sync (Full + Persistent Change Token Incremental + Progressive Paging)

    public func syncAssets(
        sinceTokenBase64: String?,
        limit: Int? = nil,
        offset: Int = 0
    ) throws -> SyncResponse {
        try ensureAuthorized()

        if let sinceTokenBase64,
           !sinceTokenBase64.isEmpty,
           let previousToken = Self.decodeChangeToken(sinceTokenBase64) {
            do {
                let currentToken = PHPhotoLibrary.shared().currentChangeToken
                let nextTokenString = Self.encodeChangeToken(currentToken)
                let changes = try PHPhotoLibrary.shared().fetchPersistentChanges(since: previousToken)
                var upsertedIds = Set<String>()
                var deletedIds = Set<String>()

                for change in changes {
                    let details = try change.changeDetails(for: .asset)
                    upsertedIds.formUnion(details.insertedLocalIdentifiers)
                    upsertedIds.formUnion(details.updatedLocalIdentifiers)
                    deletedIds.formUnion(details.deletedLocalIdentifiers)
                }
                upsertedIds.subtract(deletedIds)

                // Fast path: nothing changed — skip SQLite and selfie scans!
                if upsertedIds.isEmpty && deletedIds.isEmpty {
                    return SyncResponse(
                        fullSync: false,
                        upserted: [],
                        deletedIds: [],
                        nextSyncToken: nextTokenString
                    )
                }

                var upsertedDTOs: [AssetDTO] = []
                if !upsertedIds.isEmpty {
                    let extraMeta = refreshedExtraMetadata()
                    let selfieIds = fetchSelfieIdentifiers()
                    let opts = PHFetchOptions()
                    opts.includeHiddenAssets = false
                    let fetched = PHAsset.fetchAssets(withLocalIdentifiers: Array(upsertedIds), options: opts)
                    // Any asset that became hidden or trashed won't appear in `fetched`, so mark remaining as deleted
                    var foundIds = Set<String>()
                    fetched.enumerateObjects { asset, _, _ in
                        autoreleasepool {
                            foundIds.insert(asset.localIdentifier)
                            upsertedDTOs.append(self.makeAssetDTO(asset: asset, extraMeta: extraMeta, selfieIds: selfieIds))
                        }
                    }
                    let disappeared = upsertedIds.subtracting(foundIds)
                    deletedIds.formUnion(disappeared)
                }

                return SyncResponse(
                    fullSync: false,
                    upserted: upsertedDTOs,
                    deletedIds: Array(deletedIds),
                    nextSyncToken: nextTokenString
                )
            } catch {
                // Token expired or invalid -> seamlessly fall back to full sync
            }
        }

        let snapshot = loadOrBuildFullSyncSnapshot()
        let dtos = snapshot.assets
        let total = dtos.count

        if let rawLimit = limit, rawLimit > 0 {
            let clampedLimit = min(max(100, rawLimit), 10_000)
            let clampedOffset = min(max(0, offset), total)
            let end = min(clampedOffset + clampedLimit, total)
            let slice = clampedOffset < end ? Array(dtos[clampedOffset..<end]) : []
            let hasMore = end < total
            return SyncResponse(
                fullSync: clampedOffset == 0,
                upserted: slice,
                deletedIds: [],
                // Emit persistent sync token only on the final page so interrupted initial syncs safely resume/complete
                nextSyncToken: hasMore ? "" : snapshot.nextSyncToken,
                hasMore: hasMore,
                nextOffset: hasMore ? end : nil,
                totalCount: total
            )
        }

        return SyncResponse(
            fullSync: true,
            upserted: dtos,
            deletedIds: [],
            nextSyncToken: snapshot.nextSyncToken,
            hasMore: false,
            nextOffset: nil,
            totalCount: total
        )
    }

    private func loadOrBuildFullSyncSnapshot() -> FullSyncSnapshot {
        fullSyncLock.lock()
        defer { fullSyncLock.unlock() }

        let currentVer = libraryVersion
        if let cached = cachedFullSyncSnapshot,
           cached.libraryVersion == currentVer,
           Date().timeIntervalSince(cached.createdAt) < 25.0 {
            return cached
        }

        let currentToken = PHPhotoLibrary.shared().currentChangeToken
        let nextTokenString = Self.encodeChangeToken(currentToken)
        let extraMeta = refreshedExtraMetadata()
        let selfieIds = fetchSelfieIdentifiers()
        let opts = PHFetchOptions()
        opts.includeHiddenAssets = false
        opts.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        let allAssets = PHAsset.fetchAssets(with: opts)
        var dtos: [AssetDTO] = []
        dtos.reserveCapacity(allAssets.count)
        allAssets.enumerateObjects { asset, _, _ in
            autoreleasepool {
                dtos.append(self.makeAssetDTO(asset: asset, extraMeta: extraMeta, selfieIds: selfieIds))
            }
        }

        let built = FullSyncSnapshot(
            libraryVersion: currentVer,
            createdAt: Date(),
            assets: dtos,
            nextSyncToken: nextTokenString
        )
        cachedFullSyncSnapshot = built
        return built
    }

    // MARK: - Albums, Nested Folders & Smart Media Types

    public func fetchAlbumsHierarchy() throws -> AlbumsResponse {
        try ensureAuthorized()
        var folders: [FolderDTO] = []
        var albums: [AlbumDTO] = []

        let topList = PHCollectionList.fetchTopLevelUserCollections(with: nil)
        traverseCollections(fetchResult: topList, parentFolderId: nil, folders: &folders, albums: &albums)

        let mediaTypes: [SmartMediaTypeDTO] = [
            SmartMediaTypeDTO(key: "favorites", title: "즐겨찾기", count: countSmartAlbum(.smartAlbumFavorites)),
            SmartMediaTypeDTO(key: "videos", title: "동영상", count: countSmartAlbum(.smartAlbumVideos)),
            SmartMediaTypeDTO(key: "livePhotos", title: "Live Photo", count: countSmartAlbum(.smartAlbumLivePhotos)),
            SmartMediaTypeDTO(key: "screenshots", title: "스크린샷", count: countSmartAlbum(.smartAlbumScreenshots)),
            SmartMediaTypeDTO(key: "panoramas", title: "파노라마", count: countSmartAlbum(.smartAlbumPanoramas)),
            SmartMediaTypeDTO(key: "selfies", title: "셀피", count: countSmartAlbum(.smartAlbumSelfPortraits))
        ]

        return AlbumsResponse(folders: folders, albums: albums, mediaTypes: mediaTypes)
    }

    @discardableResult
    private func traverseCollections(
        fetchResult: PHFetchResult<PHCollection>,
        parentFolderId: String?,
        folders: inout [FolderDTO],
        albums: inout [AlbumDTO]
    ) -> [String] {
        var collectedPreviewAssetIds: [String] = []

        for idx in 0..<fetchResult.count {
            let collection = fetchResult.object(at: idx)
            if let assetCollection = collection as? PHAssetCollection {
                let opts = PHFetchOptions()
                opts.includeHiddenAssets = false
                opts.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
                let assets = PHAsset.fetchAssets(in: assetCollection, options: opts)
                var ids: [String] = []
                ids.reserveCapacity(assets.count)
                for aIdx in 0..<assets.count {
                    ids.append(assets.object(at: aIdx).localIdentifier)
                }
                let cover = ids.first
                if let cover, collectedPreviewAssetIds.count < 4 {
                    collectedPreviewAssetIds.append(cover)
                }
                albums.append(
                    AlbumDTO(
                        id: assetCollection.localIdentifier,
                        title: assetCollection.localizedTitle ?? "무제 앨범",
                        folderId: parentFolderId,
                        count: ids.count,
                        coverAssetId: cover,
                        assetIds: ids
                    )
                )
            } else if let folderList = collection as? PHCollectionList {
                let folderId = folderList.localIdentifier
                let children = PHCollection.fetchCollections(in: folderList, options: nil)
                var childAlbumIds: [String] = []
                var childFolderIds: [String] = []
                for cIdx in 0..<children.count {
                    let child = children.object(at: cIdx)
                    if child is PHAssetCollection {
                        childAlbumIds.append(child.localIdentifier)
                    } else if child is PHCollectionList {
                        childFolderIds.append(child.localIdentifier)
                    }
                }
                let childPreviews = traverseCollections(
                    fetchResult: children,
                    parentFolderId: folderId,
                    folders: &folders,
                    albums: &albums
                )
                for p in childPreviews where collectedPreviewAssetIds.count < 4 && !collectedPreviewAssetIds.contains(p) {
                    collectedPreviewAssetIds.append(p)
                }
                folders.append(
                    FolderDTO(
                        id: folderId,
                        title: folderList.localizedTitle ?? "폴더",
                        parentId: parentFolderId,
                        subFolderIds: childFolderIds,
                        albumIds: childAlbumIds,
                        previewAssetIds: Array(childPreviews.prefix(4))
                    )
                )
            }
        }
        return collectedPreviewAssetIds
    }

    private func countSmartAlbum(_ subtype: PHAssetCollectionSubtype) -> Int {
        let collections = PHAssetCollection.fetchAssetCollections(with: .smartAlbum, subtype: subtype, options: nil)
        guard let first = collections.firstObject else { return 0 }
        let opts = PHFetchOptions()
        opts.includeHiddenAssets = false
        return PHAsset.fetchAssets(in: first, options: opts).count
    }

    private func fetchSelfieIdentifiers() -> Set<String> {
        let collections = PHAssetCollection.fetchAssetCollections(with: .smartAlbum, subtype: .smartAlbumSelfPortraits, options: nil)
        guard let first = collections.firstObject else { return [] }
        let assets = PHAsset.fetchAssets(in: first, options: nil)
        var ids = Set<String>()
        assets.enumerateObjects { asset, _, _ in
            ids.insert(asset.localIdentifier)
        }
        return ids
    }

    // MARK: - Search & Suggestions

    public func searchSuggestions() throws -> SearchSuggestionsResponse {
        try ensureAuthorized()
        let extraMeta = refreshedExtraMetadata()

        let opts = PHFetchOptions()
        opts.includeHiddenAssets = false
        let allAssets = PHAsset.fetchAssets(with: opts)

        var yearCounts: [String: Int] = [:]
        var placeCounts: [String: Int] = [:]
        var sceneCounts: [String: Int] = [:]
        var cameraCounts: [String: Int] = [:]
        let calendar = Calendar(identifier: .gregorian)

        allAssets.enumerateObjects { asset, _, _ in
            autoreleasepool {
                if let date = asset.creationDate {
                    let year = "\(calendar.component(.year, from: date))년"
                    yearCounts[year, default: 0] += 1
                }
                let uuid = Self.uuidPrefix(of: asset.localIdentifier)
                if let meta = extraMeta[uuid] {
                    if let loc = meta.locationName, !loc.isEmpty {
                        placeCounts[loc, default: 0] += 1
                    }
                    if let cam = meta.cameraModel, !cam.isEmpty {
                        cameraCounts[cam, default: 0] += 1
                    }
                    for label in meta.sceneLabels {
                        sceneCounts[label, default: 0] += 1
                    }
                }
            }
        }

        let years = yearCounts.keys.sorted(by: >)
        let places = placeCounts.sorted { $0.value > $1.value }.prefix(12).map(\.key)
        let scenes = sceneCounts.sorted { $0.value > $1.value }.prefix(16).map(\.key)
        let cameras = cameraCounts.sorted { $0.value > $1.value }.prefix(8).map(\.key)

        return SearchSuggestionsResponse(years: years, places: places, scenes: scenes, cameras: cameras)
    }

    public func searchAssets(query: String) throws -> SearchResponse {
        try ensureAuthorized()
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            return SearchResponse(query: query, assetIds: [])
        }

        let tokens = trimmed.lowercased().split(whereSeparator: \.isWhitespace).map(String.init)
        let extraMeta = refreshedExtraMetadata()
        let albumsResp = try fetchAlbumsHierarchy()
        var albumNamesByAsset: [String: [String]] = [:]
        for album in albumsResp.albums {
            let lowerTitle = album.title.lowercased()
            for id in album.assetIds {
                albumNamesByAsset[id, default: []].append(lowerTitle)
            }
        }

        let opts = PHFetchOptions()
        opts.includeHiddenAssets = false
        opts.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        let allAssets = PHAsset.fetchAssets(with: opts)
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "ko_KR")
        formatter.dateFormat = "yyyy년 M월 d일 yyyy-MM-dd"

        var matchedIds: [String] = []
        allAssets.enumerateObjects { asset, _, _ in
            let id = asset.localIdentifier
            let uuid = Self.uuidPrefix(of: id)
            let meta = extraMeta[uuid]
            var searchableParts: [String] = []

            if let date = asset.creationDate {
                searchableParts.append(formatter.string(from: date).lowercased())
            }
            if let fname = (asset.value(forKey: "filename") as? String)?.lowercased() {
                searchableParts.append(fname)
            }
            if asset.isFavorite {
                searchableParts.append("즐겨찾기 favorite 하트")
            }
            if asset.mediaType == .video {
                searchableParts.append("동영상 비디오 영상 video")
            }
            if asset.mediaSubtypes.contains(.photoLive) {
                searchableParts.append("live 라이브포토 라이브")
            }
            if asset.mediaSubtypes.contains(.photoScreenshot) {
                searchableParts.append("스크린샷 캡처 screenshot")
            }
            if let meta {
                if let loc = meta.locationName { searchableParts.append(loc.lowercased()) }
                if let make = meta.cameraMake { searchableParts.append(make.lowercased()) }
                if let model = meta.cameraModel { searchableParts.append(model.lowercased()) }
                for s in meta.sceneLabels { searchableParts.append(s.lowercased()) }
            }
            if let albumTitles = albumNamesByAsset[id] {
                searchableParts.append(contentsOf: albumTitles)
            }

            let haystack = searchableParts.joined(separator: " ")
            if tokens.allSatisfy({ haystack.contains($0) }) {
                matchedIds.append(id)
            }
        }

        return SearchResponse(query: query, assetIds: matchedIds)
    }

    // MARK: - Media Serving (Thumbnails, Full-Res, Live Photo Video, Video Stream, EXIF)

    public func thumbnailFileURL(assetId: String, targetWidth: Int) async throws -> URL {
        try ensureAuthorized()
        let clampedWidth = max(160, min(1200, targetWidth))
        let asset = try fetchSingleAsset(id: assetId)
        let modStamp = Int64((asset.modificationDate ?? asset.creationDate ?? Date(timeIntervalSince1970: 0)).timeIntervalSince1970)
        let cacheKey = Self.sha256Hex("\(assetId)_\(modStamp)_\(clampedWidth)")
        let cachedFile = thumbCacheDir.appendingPathComponent("\(cacheKey).jpg")
        if FileManager.default.fileExists(atPath: cachedFile.path) {
            return cachedFile
        }

        let aspect = asset.pixelWidth > 0 && asset.pixelHeight > 0
            ? CGFloat(asset.pixelHeight) / CGFloat(asset.pixelWidth)
            : 1.0
        let size = CGSize(width: CGFloat(clampedWidth), height: max(160, CGFloat(clampedWidth) * aspect))

        let jpegData: Data = try await withCheckedThrowingContinuation { continuation in
            let options = PHImageRequestOptions()
            options.deliveryMode = .highQualityFormat
            options.resizeMode = .fast
            options.isNetworkAccessAllowed = true
            options.isSynchronous = false

            var resumed = false
            PHImageManager.default().requestImage(
                for: asset,
                targetSize: size,
                contentMode: .aspectFit,
                options: options
            ) { image, info in
                if let degraded = info?[PHImageResultIsDegradedKey] as? Bool, degraded {
                    return
                }
                guard !resumed else { return }
                resumed = true

                if let error = info?[PHImageErrorKey] as? Error {
                    continuation.resume(throwing: error)
                    return
                }
                guard let nsImage = image,
                      let cgImage = nsImage.cgImage(forProposedRect: nil, context: nil, hints: nil),
                      let encoded = Self.encodeJPEG(cgImage: cgImage, quality: 0.82) else {
                    continuation.resume(throwing: PhotoServiceError.resourceUnavailable("썸네일 생성에 실패했습니다."))
                    return
                }
                continuation.resume(returning: encoded)
            }
        }

        try? jpegData.write(to: cachedFile, options: .atomic)
        return cachedFile
    }

    public struct MediaResourceFile {
        public let fileURL: URL
        public let mimeType: String
        public let downloadFilename: String
    }

    public func fullImageOrOriginalFile(assetId: String, forDownload: Bool) async throws -> MediaResourceFile {
        try ensureAuthorized()
        let asset = try fetchSingleAsset(id: assetId)
        let modStamp = Int64((asset.modificationDate ?? asset.creationDate ?? Date(timeIntervalSince1970: 0)).timeIntervalSince1970)

        if forDownload {
            let resources = PHAssetResource.assetResources(for: asset)
            let preferredTypes: [PHAssetResourceType] = asset.mediaType == .video
                ? [.fullSizeVideo, .video]
                : [.fullSizePhoto, .photo]
            guard let chosen = preferredTypes.compactMap({ t in resources.first(where: { $0.type == t }) }).first ?? resources.first else {
                throw PhotoServiceError.resourceUnavailable("원본 리소스를 찾을 수 없습니다.")
            }
            let ext = (chosen.originalFilename as NSString).pathExtension
            let cacheFile = mediaCacheDir.appendingPathComponent("\(Self.sha256Hex("\(assetId)_\(modStamp)_orig")).\(ext.isEmpty ? "bin" : ext)")
            if !FileManager.default.fileExists(atPath: cacheFile.path) {
                try await writeResourceToDisk(resource: chosen, destination: cacheFile)
            }
            let mime = UTType(chosen.uniformTypeIdentifier)?.preferredMIMEType ?? Self.mimeType(forExtension: ext)
            return MediaResourceFile(fileURL: cacheFile, mimeType: mime, downloadFilename: chosen.originalFilename)
        } else {
            // High-res display JPEG (up to 3840px long edge) for instant smooth zoom on all Android devices
            let cacheFile = mediaCacheDir.appendingPathComponent("\(Self.sha256Hex("\(assetId)_\(modStamp)_display")).jpg")
            if FileManager.default.fileExists(atPath: cacheFile.path) {
                let baseName = ((asset.value(forKey: "filename") as? String) as NSString?)?.deletingPathExtension ?? "photo"
                return MediaResourceFile(fileURL: cacheFile, mimeType: "image/jpeg", downloadFilename: "\(baseName).jpg")
            }

            let maxEdge: CGFloat = 3840
            let w = CGFloat(max(asset.pixelWidth, 1))
            let h = CGFloat(max(asset.pixelHeight, 1))
            let scale = min(1.0, maxEdge / max(w, h))
            let targetSize = CGSize(width: round(w * scale), height: round(h * scale))

            let jpegData: Data = try await withCheckedThrowingContinuation { continuation in
                let options = PHImageRequestOptions()
                options.deliveryMode = .highQualityFormat
                options.resizeMode = .exact
                options.isNetworkAccessAllowed = true
                options.isSynchronous = false

                var resumed = false
                PHImageManager.default().requestImage(
                    for: asset,
                    targetSize: targetSize,
                    contentMode: .aspectFit,
                    options: options
                ) { image, info in
                    if let degraded = info?[PHImageResultIsDegradedKey] as? Bool, degraded {
                        return
                    }
                    guard !resumed else { return }
                    resumed = true
                    if let err = info?[PHImageErrorKey] as? Error {
                        continuation.resume(throwing: err)
                        return
                    }
                    guard let nsImage = image,
                          let cgImage = nsImage.cgImage(forProposedRect: nil, context: nil, hints: nil),
                          let data = Self.encodeJPEG(cgImage: cgImage, quality: 0.90) else {
                        continuation.resume(throwing: PhotoServiceError.resourceUnavailable("고해상도 이미지를 불러올 수 없습니다."))
                        return
                    }
                    continuation.resume(returning: data)
                }
            }

            try? jpegData.write(to: cacheFile, options: .atomic)
            let baseName = ((asset.value(forKey: "filename") as? String) as NSString?)?.deletingPathExtension ?? "photo"
            return MediaResourceFile(fileURL: cacheFile, mimeType: "image/jpeg", downloadFilename: "\(baseName).jpg")
        }
    }

    public func livePhotoVideoFile(assetId: String) async throws -> MediaResourceFile {
        try ensureAuthorized()
        let asset = try fetchSingleAsset(id: assetId)
        let resources = PHAssetResource.assetResources(for: asset)
        guard let paired = resources.first(where: { $0.type == .fullSizePairedVideo })
                ?? resources.first(where: { $0.type == .pairedVideo }) else {
            throw PhotoServiceError.resourceUnavailable("Live Photo 비디오 스트림이 없습니다.")
        }
        let modStamp = Int64((asset.modificationDate ?? asset.creationDate ?? Date(timeIntervalSince1970: 0)).timeIntervalSince1970)
        let ext = (paired.originalFilename as NSString).pathExtension.isEmpty ? "mov" : (paired.originalFilename as NSString).pathExtension
        let cacheFile = mediaCacheDir.appendingPathComponent("\(Self.sha256Hex("\(assetId)_\(modStamp)_live")).\(ext)")
        if !FileManager.default.fileExists(atPath: cacheFile.path) {
            try await writeResourceToDisk(resource: paired, destination: cacheFile)
        }
        let mime = UTType(paired.uniformTypeIdentifier)?.preferredMIMEType ?? Self.mimeType(forExtension: ext)
        return MediaResourceFile(fileURL: cacheFile, mimeType: mime, downloadFilename: paired.originalFilename)
    }

    public func videoStreamFile(assetId: String) async throws -> MediaResourceFile {
        try ensureAuthorized()
        let asset = try fetchSingleAsset(id: assetId)
        let resources = PHAssetResource.assetResources(for: asset)
        guard let videoRes = resources.first(where: { $0.type == .fullSizeVideo })
                ?? resources.first(where: { $0.type == .video }) else {
            throw PhotoServiceError.resourceUnavailable("동영상 리소스를 찾을 수 없습니다.")
        }
        let modStamp = Int64((asset.modificationDate ?? asset.creationDate ?? Date(timeIntervalSince1970: 0)).timeIntervalSince1970)
        let ext = (videoRes.originalFilename as NSString).pathExtension.isEmpty ? "mov" : (videoRes.originalFilename as NSString).pathExtension
        let cacheFile = mediaCacheDir.appendingPathComponent("\(Self.sha256Hex("\(assetId)_\(modStamp)_video")).\(ext)")
        if !FileManager.default.fileExists(atPath: cacheFile.path) {
            try await writeResourceToDisk(resource: videoRes, destination: cacheFile)
        }
        let mime = UTType(videoRes.uniformTypeIdentifier)?.preferredMIMEType ?? Self.mimeType(forExtension: ext)
        return MediaResourceFile(fileURL: cacheFile, mimeType: mime, downloadFilename: videoRes.originalFilename)
    }

    public func fetchAssetExif(assetId: String) async throws -> AssetExifResponse {
        try ensureAuthorized()
        let asset = try fetchSingleAsset(id: assetId)
        let resources = PHAssetResource.assetResources(for: asset)
        let primary = resources.first(where: { $0.type == .fullSizePhoto || $0.type == .photo || $0.type == .fullSizeVideo || $0.type == .video }) ?? resources.first
        let filename = primary?.originalFilename ?? (asset.value(forKey: "filename") as? String) ?? "Unknown"
        let fileSize = Self.resourceFileSize(primary)
        let codec = primary.flatMap { UTType($0.uniformTypeIdentifier)?.localizedDescription ?? $0.uniformTypeIdentifier }

        let extra = refreshedExtraMetadata()[Self.uuidPrefix(of: assetId)]
        var cameraMake = extra?.cameraMake
        var cameraModel = extra?.cameraModel
        var lensModel: String?
        var focalLength: String?
        var fNumber: String?
        var exposureTime: String?
        var iso: Int?

        if asset.mediaType == .image {
            let imageData: Data? = await withCheckedContinuation { continuation in
                let opts = PHImageRequestOptions()
                opts.isNetworkAccessAllowed = true
                opts.version = .current
                PHImageManager.default().requestImageDataAndOrientation(for: asset, options: opts) { data, _, _, _ in
                    continuation.resume(returning: data)
                }
            }
            if let imageData,
               let src = CGImageSourceCreateWithData(imageData as CFData, nil),
               let props = CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any] {
                if let tiff = props[kCGImagePropertyTIFFDictionary] as? [CFString: Any] {
                    cameraMake = (tiff[kCGImagePropertyTIFFMake] as? String) ?? cameraMake
                    cameraModel = (tiff[kCGImagePropertyTIFFModel] as? String) ?? cameraModel
                }
                if let exif = props[kCGImagePropertyExifDictionary] as? [CFString: Any] {
                    lensModel = exif[kCGImagePropertyExifLensModel] as? String
                    if let fl = exif[kCGImagePropertyExifFocalLenIn35mmFilm] as? Double ?? exif[kCGImagePropertyExifFocalLength] as? Double {
                        focalLength = "\(Int(round(fl))) mm"
                    }
                    if let fn = exif[kCGImagePropertyExifFNumber] as? Double {
                        fNumber = String(format: "ƒ/%.2g", fn)
                    }
                    if let exp = exif[kCGImagePropertyExifExposureTime] as? Double, exp > 0 {
                        if exp >= 1.0 {
                            exposureTime = String(format: "%.1fs", exp)
                        } else {
                            exposureTime = "1/\(max(1, Int(round(1.0 / exp))))s"
                        }
                    }
                    if let isos = exif[kCGImagePropertyExifISOSpeedRatings] as? [Int], let firstIso = isos.first {
                        iso = firstIso
                    }
                }
            }
        }

        let collections = PHAssetCollection.fetchAssetCollectionsContaining(asset, with: .album, options: nil)
        var albumRefs: [AlbumRefDTO] = []
        collections.enumerateObjects { col, _, _ in
            albumRefs.append(AlbumRefDTO(id: col.localIdentifier, title: col.localizedTitle ?? "무제 앨범"))
        }

        return AssetExifResponse(
            id: asset.localIdentifier,
            filename: filename,
            width: asset.pixelWidth,
            height: asset.pixelHeight,
            fileSize: fileSize,
            createdAt: Int64((asset.creationDate ?? Date()).timeIntervalSince1970 * 1000),
            cameraMake: cameraMake,
            cameraModel: cameraModel,
            lensModel: lensModel,
            focalLength: focalLength,
            fNumber: fNumber,
            exposureTime: exposureTime,
            iso: iso,
            codec: codec,
            latitude: asset.location?.coordinate.latitude,
            longitude: asset.location?.coordinate.longitude,
            locationName: extra?.locationName,
            albums: albumRefs
        )
    }

    // MARK: - Official PhotoKit Mutations

    public func setFavorite(ids: [String], isFavorite: Bool) async throws -> Int {
        try ensureAuthorized()
        let fetched = PHAsset.fetchAssets(withLocalIdentifiers: ids, options: nil)
        guard fetched.count > 0 else { return 0 }

        try await PHPhotoLibrary.shared().performChanges {
            fetched.enumerateObjects { asset, _, _ in
                let req = PHAssetChangeRequest(for: asset)
                req.isFavorite = isFavorite
            }
        }
        notifyMutationCompleted(reason: "favorite")
        return fetched.count
    }

    public func deleteAssets(ids: [String]) async throws -> Int {
        try ensureAuthorized()
        let fetched = PHAsset.fetchAssets(withLocalIdentifiers: ids, options: nil)
        guard fetched.count > 0 else { return 0 }

        try await PHPhotoLibrary.shared().performChanges {
            PHAssetChangeRequest.deleteAssets(fetched)
        }
        notifyMutationCompleted(reason: "delete")
        return fetched.count
    }

    public func createAlbum(title: String, initialAssetIds: [String]?) async throws -> CreateAlbumResponse {
        try ensureAuthorized()
        let cleanTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanTitle.isEmpty else {
            throw PhotoServiceError.operationFailed("앨범 이름을 입력해 주세요.")
        }

        var placeholderId: String?
        try await PHPhotoLibrary.shared().performChanges {
            let createReq = PHAssetCollectionChangeRequest.creationRequestForAssetCollection(withTitle: cleanTitle)
            placeholderId = createReq.placeholderForCreatedAssetCollection.localIdentifier
            if let initialAssetIds, !initialAssetIds.isEmpty {
                let assets = PHAsset.fetchAssets(withLocalIdentifiers: initialAssetIds, options: nil)
                createReq.addAssets(assets)
            }
        }
        guard let albumId = placeholderId else {
            throw PhotoServiceError.operationFailed("앨범 생성에 실패했습니다.")
        }
        notifyMutationCompleted(reason: "album")
        return CreateAlbumResponse(albumId: albumId, title: cleanTitle)
    }

    public func modifyAlbumItems(albumId: String, addIds: [String]?, removeIds: [String]?) async throws -> Int {
        try ensureAuthorized()
        let collections = PHAssetCollection.fetchAssetCollections(withLocalIdentifiers: [albumId], options: nil)
        guard let album = collections.firstObject else {
            throw PhotoServiceError.albumNotFound("앨범을 찾을 수 없습니다.")
        }

        var affected = 0
        try await PHPhotoLibrary.shared().performChanges {
            guard let changeReq = PHAssetCollectionChangeRequest(for: album) else { return }
            if let addIds, !addIds.isEmpty {
                let toAdd = PHAsset.fetchAssets(withLocalIdentifiers: addIds, options: nil)
                changeReq.addAssets(toAdd)
                affected += toAdd.count
            }
            if let removeIds, !removeIds.isEmpty {
                let toRemove = PHAsset.fetchAssets(withLocalIdentifiers: removeIds, options: nil)
                changeReq.removeAssets(toRemove)
                affected += toRemove.count
            }
        }
        notifyMutationCompleted(reason: "album")
        return affected
    }

    public func importUploadedFile(
        tempFileURL: URL,
        originalFilename: String,
        mediaType: String,
        createdAtMs: Int64?,
        targetAlbumId: String?
    ) async throws -> AssetDTO {
        try ensureAuthorized()
        let ext = (originalFilename as NSString).pathExtension
        let finalTempURL = tempFileURL.deletingPathExtension().appendingPathExtension(ext.isEmpty ? (mediaType == "video" ? "mp4" : "jpg") : ext)
        if finalTempURL != tempFileURL {
            try? FileManager.default.removeItem(at: finalTempURL)
            try FileManager.default.moveItem(at: tempFileURL, to: finalTempURL)
        }
        defer { try? FileManager.default.removeItem(at: finalTempURL) }

        var targetAlbum: PHAssetCollection?
        if let targetAlbumId, !targetAlbumId.isEmpty {
            targetAlbum = PHAssetCollection.fetchAssetCollections(withLocalIdentifiers: [targetAlbumId], options: nil).firstObject
        }

        var createdId: String?
        try await PHPhotoLibrary.shared().performChanges {
            let creationReq = PHAssetCreationRequest.forAsset()
            let resOpts = PHAssetResourceCreationOptions()
            resOpts.originalFilename = originalFilename
            let resType: PHAssetResourceType = (mediaType.lowercased() == "video") ? .video : .photo
            creationReq.addResource(with: resType, fileURL: finalTempURL, options: resOpts)
            if let createdAtMs, createdAtMs > 0 {
                creationReq.creationDate = Date(timeIntervalSince1970: TimeInterval(createdAtMs) / 1000.0)
            }
            if let placeholder = creationReq.placeholderForCreatedAsset {
                createdId = placeholder.localIdentifier
                if let targetAlbum, let albumReq = PHAssetCollectionChangeRequest(for: targetAlbum) {
                    albumReq.addAssets([placeholder] as NSArray)
                }
            }
        }

        guard let newId = createdId else {
            throw PhotoServiceError.operationFailed("업로드한 파일을 사진 보관함에 추가하지 못했습니다.")
        }
        let asset = try fetchSingleAsset(id: newId)
        notifyMutationCompleted(reason: "upload")
        let extraMeta = refreshedExtraMetadata()
        let selfieIds = fetchSelfieIdentifiers()
        return makeAssetDTO(asset: asset, extraMeta: extraMeta, selfieIds: selfieIds)
    }

    // MARK: - Internal Helpers

    private func fetchSingleAsset(id: String) throws -> PHAsset {
        let fetched = PHAsset.fetchAssets(withLocalIdentifiers: [id], options: nil)
        guard let asset = fetched.firstObject else {
            throw PhotoServiceError.assetNotFound("사진을 찾을 수 없습니다: \(id)")
        }
        return asset
    }

    private func writeResourceToDisk(resource: PHAssetResource, destination: URL) async throws {
        let tempDest = destination.appendingPathExtension("part.\(UUID().uuidString)")
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            let opts = PHAssetResourceRequestOptions()
            opts.isNetworkAccessAllowed = true
            PHAssetResourceManager.default().writeData(for: resource, toFile: tempDest, options: opts) { error in
                if let error {
                    try? FileManager.default.removeItem(at: tempDest)
                    continuation.resume(throwing: error)
                } else {
                    do {
                        if FileManager.default.fileExists(atPath: destination.path) {
                            try? FileManager.default.removeItem(at: tempDest)
                        } else {
                            try FileManager.default.moveItem(at: tempDest, to: destination)
                        }
                        continuation.resume(returning: ())
                    } catch {
                        try? FileManager.default.removeItem(at: tempDest)
                        continuation.resume(throwing: error)
                    }
                }
            }
        }
    }

    private func makeAssetDTO(
        asset: PHAsset,
        extraMeta: [String: SQLiteSceneReader.ExtraMetadata],
        selfieIds: Set<String>
    ) -> AssetDTO {
        var subtypes: [String] = []
        if asset.mediaSubtypes.contains(.photoLive) { subtypes.append("livePhoto") }
        if asset.mediaSubtypes.contains(.photoScreenshot) { subtypes.append("screenshot") }
        if asset.mediaSubtypes.contains(.photoPanorama) { subtypes.append("panorama") }
        if asset.mediaSubtypes.contains(.photoHDR) { subtypes.append("hdr") }
        if selfieIds.contains(asset.localIdentifier) { subtypes.append("selfie") }

        let uuid = Self.uuidPrefix(of: asset.localIdentifier)
        let extra = extraMeta[uuid]

        // Avoid per-asset PHAssetResource.assetResources(for:) XPC calls during bulk sync
        // (calling it on 5,000+ assets takes 30-100s and times out clients).
        let filename = (asset.value(forKey: "filename") as? String)
            ?? extra?.filename
            ?? (asset.mediaType == .video ? "VID.MOV" : "IMG.JPG")
        let fileSize = extra?.fileSize ?? 0

        let createdMs = Int64((asset.creationDate ?? Date(timeIntervalSince1970: 0)).timeIntervalSince1970 * 1000)
        let modifiedMs = Int64((asset.modificationDate ?? asset.creationDate ?? Date(timeIntervalSince1970: 0)).timeIntervalSince1970 * 1000)

        return AssetDTO(
            id: asset.localIdentifier,
            filename: filename,
            mediaType: asset.mediaType == .video ? "video" : "image",
            subtypes: subtypes,
            width: asset.pixelWidth,
            height: asset.pixelHeight,
            createdAt: createdMs,
            modifiedAt: modifiedMs,
            durationMs: Int64(asset.duration * 1000),
            fileSize: fileSize,
            isFavorite: asset.isFavorite,
            latitude: asset.location?.coordinate.latitude,
            longitude: asset.location?.coordinate.longitude,
            locationName: extra?.locationName,
            cameraMake: extra?.cameraMake,
            cameraModel: extra?.cameraModel,
            sceneLabels: extra?.sceneLabels ?? []
        )
    }

    private static func resourceFileSize(_ resource: PHAssetResource?) -> Int64 {
        guard let resource else { return 0 }
        if let size = resource.value(forKey: "fileSize") as? Int64 { return size }
        if let num = resource.value(forKey: "fileSize") as? NSNumber { return num.int64Value }
        return 0
    }

    private static func uuidPrefix(of localIdentifier: String) -> String {
        if let slash = localIdentifier.firstIndex(of: "/") {
            return String(localIdentifier[..<slash])
        }
        return localIdentifier
    }

    private static func sha256Hex(_ input: String) -> String {
        let digest = SHA256.hash(data: Data(input.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    private static func encodeJPEG(cgImage: CGImage, quality: CGFloat) -> Data? {
        let mutableData = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(mutableData, UTType.jpeg.identifier as CFString, 1, nil) else {
            return nil
        }
        let props: [CFString: Any] = [kCGImageDestinationLossyCompressionQuality: quality]
        CGImageDestinationAddImage(dest, cgImage, props as CFDictionary)
        guard CGImageDestinationFinalize(dest) else { return nil }
        return mutableData as Data
    }

    private static func encodeChangeToken(_ token: PHPersistentChangeToken) -> String {
        guard let data = try? NSKeyedArchiver.archivedData(withRootObject: token, requiringSecureCoding: true) else {
            return ""
        }
        return data.base64EncodedString()
    }

    private static func decodeChangeToken(_ base64: String) -> PHPersistentChangeToken? {
        guard let data = Data(base64Encoded: base64) else { return nil }
        return try? NSKeyedUnarchiver.unarchivedObject(ofClass: PHPersistentChangeToken.self, from: data)
    }

    public static func mimeType(forExtension ext: String) -> String {
        switch ext.lowercased() {
        case "jpg", "jpeg": return "image/jpeg"
        case "heic": return "image/heic"
        case "heif": return "image/heif"
        case "png": return "image/png"
        case "gif": return "image/gif"
        case "webp": return "image/webp"
        case "mov": return "video/quicktime"
        case "mp4", "m4v": return "video/mp4"
        default: return "application/octet-stream"
        }
    }
}
