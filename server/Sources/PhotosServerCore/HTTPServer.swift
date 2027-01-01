import Foundation
import Network
import zlib

public enum GzipCompressor {
    /// Compresses data into RFC 1952 gzip format using system zlib (`windowBits = MAX_WBITS + 16`).
    public static func compress(_ data: Data) -> Data? {
        guard !data.isEmpty, data.count <= Int(uInt.max) else { return nil }
        var stream = z_stream()
        let initStatus = deflateInit2_(
            &stream,
            Z_DEFAULT_COMPRESSION,
            Z_DEFLATED,
            MAX_WBITS + 16,
            8,
            Z_DEFAULT_STRATEGY,
            ZLIB_VERSION,
            Int32(MemoryLayout<z_stream>.size)
        )
        guard initStatus == Z_OK else { return nil }
        defer { deflateEnd(&stream) }

        let chunkSize = 65_536
        var output = Data(capacity: max(1024, data.count / 5))
        var buffer = [UInt8](repeating: 0, count: chunkSize)

        let ok: Bool = data.withUnsafeBytes { rawBuffer in
            guard let basePtr = rawBuffer.bindMemory(to: Bytef.self).baseAddress else { return false }
            stream.next_in = UnsafeMutablePointer<Bytef>(mutating: basePtr)
            stream.avail_in = uInt(data.count)

            repeat {
                let produced: Int = buffer.withUnsafeMutableBufferPointer { outBuf in
                    stream.next_out = outBuf.baseAddress
                    stream.avail_out = uInt(chunkSize)
                    let ret = deflate(&stream, Z_FINISH)
                    if ret == Z_STREAM_ERROR { return -1 }
                    return chunkSize - Int(stream.avail_out)
                }
                if produced < 0 { return false }
                if produced > 0 {
                    output.append(buffer, count: produced)
                }
            } while stream.avail_out == 0
            return stream.avail_in == 0
        }

        return ok ? output : nil
    }
}

public struct ParsedHTTPRequest {
    public let method: String
    public let rawTarget: String
    public let path: String
    public let queryItems: [String: String]
    public let headers: [String: String] // lowercased keys
    public let bodyData: Data
    public let tempBodyFileURL: URL?

    public func header(_ name: String) -> String? {
        headers[name.lowercased()]
    }

    public var bearerToken: String? {
        guard let auth = header("authorization") else { return nil }
        let prefix = "bearer "
        if auth.lowercased().hasPrefix(prefix) {
            return String(auth.dropFirst(prefix.count)).trimmingCharacters(in: .whitespaces)
        }
        return nil
    }

    public var acceptsGzip: Bool {
        guard let encoding = header("accept-encoding")?.lowercased() else { return false }
        return encoding.contains("gzip")
    }
}

public enum ByteRangeResult: Equatable {
    case full(totalLength: UInt64)
    case partial(start: UInt64, end: UInt64, totalLength: UInt64)
    case unsatisfiable(totalLength: UInt64)

    public static func parse(rangeHeader: String?, totalLength: UInt64) -> ByteRangeResult {
        guard let rangeHeader, rangeHeader.lowercased().hasPrefix("bytes=") else {
            return .full(totalLength: totalLength)
        }
        guard totalLength > 0 else {
            return .unsatisfiable(totalLength: 0)
        }
        let spec = rangeHeader.dropFirst("bytes=".count).split(separator: ",").first.map(String.init) ?? ""
        let parts = spec.split(separator: "-", omittingEmptySubsequences: false).map(String.init)
        guard parts.count == 2 else {
            return .unsatisfiable(totalLength: totalLength)
        }

        let startStr = parts[0].trimmingCharacters(in: .whitespaces)
        let endStr = parts[1].trimmingCharacters(in: .whitespaces)

        if startStr.isEmpty {
            // Suffix range: bytes=-500
            guard let suffixLen = UInt64(endStr), suffixLen > 0 else {
                return .unsatisfiable(totalLength: totalLength)
            }
            let clamped = min(suffixLen, totalLength)
            return .partial(start: totalLength - clamped, end: totalLength - 1, totalLength: totalLength)
        } else {
            guard let start = UInt64(startStr), start < totalLength else {
                return .unsatisfiable(totalLength: totalLength)
            }
            if endStr.isEmpty {
                return .partial(start: start, end: totalLength - 1, totalLength: totalLength)
            }
            guard let parsedEnd = UInt64(endStr), parsedEnd >= start else {
                return .unsatisfiable(totalLength: totalLength)
            }
            let end = min(parsedEnd, totalLength - 1)
            return .partial(start: start, end: end, totalLength: totalLength)
        }
    }
}

public enum HTTPRequestParser {
    public struct HeaderSection {
        public let method: String
        public let rawTarget: String
        public let path: String
        public let queryItems: [String: String]
        public let headers: [String: String]
        public let contentLength: Int
        public let headerByteCount: Int
    }

    public static func parseHeaderSection(from buffer: Data) -> HeaderSection? {
        let delimiter = Data("\r\n\r\n".utf8)
        guard let range = buffer.range(of: delimiter) else { return nil }
        let headerBytes = buffer.subdata(in: 0..<range.lowerBound)
        guard let headerString = String(data: headerBytes, encoding: .utf8)
                ?? String(data: headerBytes, encoding: .isoLatin1) else {
            return nil
        }

        let lines = headerString.components(separatedBy: "\r\n")
        guard let requestLine = lines.first else { return nil }
        let reqParts = requestLine.split(separator: " ", maxSplits: 2).map(String.init)
        guard reqParts.count >= 2 else { return nil }

        let method = reqParts[0].uppercased()
        let rawTarget = reqParts[1]

        var path = rawTarget
        var queryItems: [String: String] = [:]
        if let comps = URLComponents(string: "http://localhost\(rawTarget.hasPrefix("/") ? rawTarget : "/\(rawTarget)")") {
            path = comps.path
            for item in comps.queryItems ?? [] {
                queryItems[item.name] = item.value ?? ""
            }
        }

        var headers: [String: String] = [:]
        for line in lines.dropFirst() where !line.isEmpty {
            if let colon = line.firstIndex(of: ":") {
                let key = line[..<colon].trimmingCharacters(in: .whitespaces).lowercased()
                let value = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
                headers[key] = value
            }
        }

        let contentLength = max(0, Int(headers["content-length"] ?? "0") ?? 0)
        return HeaderSection(
            method: method,
            rawTarget: rawTarget,
            path: path,
            queryItems: queryItems,
            headers: headers,
            contentLength: contentLength,
            headerByteCount: range.upperBound
        )
    }
}

public final class PhotosHTTPServer {
    private struct SSEClient {
        let deviceKey: String
        let connectionId: String
        let connection: NWConnection
        let deviceName: String
        let remoteAddress: String
        let connectedAtMs: Int64
        var lastSeenMs: Int64
    }

    public let port: UInt16
    public let serverName: String
    private let authManager: AuthManager
    private let photoService: PhotoLibraryService
    private let queue = DispatchQueue(label: "com.applephotos.macserver.network", qos: .userInitiated)
    private var listener: NWListener?
    private var pathMonitor: NWPathMonitor?
    private var heartbeatTimer: DispatchSourceTimer?
    private var shouldBeRunning = false
    private var restartAttempt = 0
    private var restartWorkItem: DispatchWorkItem?

    private let clientLock = NSLock()
    private var sseClients: [String: SSEClient] = [:] // keyed by deviceKey (1 live stream per device)
    private var recentApiClients: [String: ActiveClientInfo] = [:] // keyed by deviceKey

    public var onStateChanged: ((Bool, String?) -> Void)?
    public var onClientsChanged: (([ActiveClientInfo]) -> Void)?
    public var onPairingUpdated: (() -> Void)?
    public var onNetworkChanged: (() -> Void)?
    public var onLibraryActivity: ((Int64, String, Date) -> Void)?

    public init(
        port: UInt16 = 8765,
        serverName: String = Host.current().localizedName ?? "Mac",
        authManager: AuthManager,
        photoService: PhotoLibraryService
    ) {
        self.port = port
        self.serverName = serverName
        self.authManager = authManager
        self.photoService = photoService

        self.photoService.onLibraryChanged = { [weak self] version, reason in
            self?.broadcastLibraryChange(version: version, reason: reason)
        }
    }

    public var isRunning: Bool {
        listener != nil
    }

    public var activeLiveClientCount: Int {
        clientLock.lock()
        defer { clientLock.unlock() }
        return sseClients.count
    }

    public func currentActiveClients() -> [ActiveClientInfo] {
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        clientLock.lock()
        // Prune non-SSE recent clients older than 90 seconds
        recentApiClients = recentApiClients.filter { nowMs - $0.value.lastSeenMs < 90_000 }
        // Deduplicate strictly by deviceKey: live SSE stream supersedes recent HTTP API activity for the same device
        var combined: [String: ActiveClientInfo] = recentApiClients
        for (deviceKey, client) in sseClients {
            let info = ActiveClientInfo(
                id: deviceKey,
                deviceName: client.deviceName,
                remoteAddress: client.remoteAddress,
                connectedAtMs: client.connectedAtMs,
                lastSeenMs: client.lastSeenMs,
                isLiveStream: true
            )
            combined[deviceKey] = info
        }
        clientLock.unlock()
        return combined.values.sorted {
            if $0.isLiveStream != $1.isLiveStream { return $0.isLiveStream }
            return $0.lastSeenMs > $1.lastSeenMs
        }
    }

    public func start() throws {
        shouldBeRunning = true
        restartWorkItem?.cancel()
        restartWorkItem = nil
        startPathMonitorIfNeeded()
        startHeartbeatTimerIfNeeded()
        try startListenerInternal()
    }

    /// Re-verifies listener health after macOS wake-from-sleep or network changes.
    public func ensureHealthy() {
        queue.async { [weak self] in
            guard let self, self.shouldBeRunning else { return }
            if self.listener == nil {
                try? self.startListenerInternal()
            }
            self.onNetworkChanged?()
        }
    }

    private func startListenerInternal() throws {
        guard listener == nil else { return }
        guard let nwPort = NWEndpoint.Port(rawValue: port) else {
            throw PhotoServiceError.operationFailed("유효하지 않은 포트 번호: \(port)")
        }

        let tcpOptions = NWProtocolTCP.Options()
        tcpOptions.enableKeepalive = true
        tcpOptions.keepaliveIdle = 15
        tcpOptions.keepaliveInterval = 5
        tcpOptions.keepaliveCount = 3
        tcpOptions.noDelay = true

        let tlsOptions = authManager.makeTLSOptions()
        let params = NWParameters(tls: tlsOptions, tcp: tcpOptions)
        params.allowLocalEndpointReuse = true
        let newListener = try NWListener(using: params, on: nwPort)

        let txtRecord = NWTXTRecord([
            "v": "3",
            "tls": "1",
            "name": serverName,
            "lib": String(authManager.libraryId.prefix(16)),
            "fp": authManager.tlsCertificateFingerprint
        ])
        newListener.service = NWListener.Service(name: serverName, type: "_applephotos._tcp", txtRecord: txtRecord)

        newListener.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready:
                self.restartAttempt = 0
                self.onStateChanged?(true, nil)
            case .failed(let error):
                self.listener?.cancel()
                self.listener = nil
                self.onStateChanged?(false, error.localizedDescription)
                self.scheduleAutoRestart()
            case .cancelled:
                self.listener = nil
                if !self.shouldBeRunning {
                    self.onStateChanged?(false, nil)
                }
            default:
                break
            }
        }

        newListener.newConnectionHandler = { [weak self] connection in
            self?.handleConnection(connection)
        }

        self.listener = newListener
        newListener.start(queue: queue)
    }

    private func scheduleAutoRestart() {
        guard shouldBeRunning else { return }
        restartWorkItem?.cancel()
        restartAttempt = min(restartAttempt + 1, 5)
        let delay = min(10.0, pow(2.0, Double(restartAttempt - 1)))
        let item = DispatchWorkItem { [weak self] in
            guard let self, self.shouldBeRunning, self.listener == nil else { return }
            do {
                try self.startListenerInternal()
            } catch {
                self.onStateChanged?(false, error.localizedDescription)
                self.scheduleAutoRestart()
            }
        }
        restartWorkItem = item
        queue.asyncAfter(deadline: .now() + delay, execute: item)
    }

    private func startPathMonitorIfNeeded() {
        guard pathMonitor == nil else { return }
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            self.onNetworkChanged?()
            if path.status == .satisfied && self.shouldBeRunning && self.listener == nil {
                try? self.startListenerInternal()
            }
        }
        monitor.start(queue: queue)
        pathMonitor = monitor
    }

    private func startHeartbeatTimerIfNeeded() {
        guard heartbeatTimer == nil else { return }
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + 15, repeating: 15)
        timer.setEventHandler { [weak self] in
            self?.sendSSEHeartbeats()
        }
        timer.resume()
        heartbeatTimer = timer
    }

    public func stop() {
        shouldBeRunning = false
        restartWorkItem?.cancel()
        restartWorkItem = nil
        pathMonitor?.cancel()
        pathMonitor = nil
        heartbeatTimer?.cancel()
        heartbeatTimer = nil

        clientLock.lock()
        let activeStreams = Array(sseClients.values)
        sseClients.removeAll()
        recentApiClients.removeAll()
        clientLock.unlock()
        for client in activeStreams {
            client.connection.cancel()
        }

        listener?.cancel()
        listener = nil
        onClientsChanged?([])
        onStateChanged?(false, nil)
    }

    // MARK: - Connection Streaming Reader

    private func handleConnection(_ connection: NWConnection) {
        connection.start(queue: queue)
        var headerBuffer = Data()
        var parsedHeader: HTTPRequestParser.HeaderSection?
        var memoryBody = Data()
        var tempFileURL: URL?
        var tempFileHandle: FileHandle?
        var receivedBodyBytes = 0
        var requestDispatched = false

        let headerTimeout = DispatchWorkItem { [weak connection] in
            if !requestDispatched {
                connection?.cancel()
            }
        }
        queue.asyncAfter(deadline: .now() + 25, execute: headerTimeout)

        func cleanupAndCancel() {
            headerTimeout.cancel()
            try? tempFileHandle?.close()
            if let tempFileURL {
                try? FileManager.default.removeItem(at: tempFileURL)
            }
            connection.cancel()
        }

        func receiveNext() {
            connection.receive(minimumIncompleteLength: 1, maximumLength: 262_144) { [weak self] data, _, isComplete, error in
                guard let self else {
                    cleanupAndCancel()
                    return
                }
                if error != nil {
                    cleanupAndCancel()
                    return
                }

                if let chunk = data, !chunk.isEmpty {
                    if parsedHeader == nil {
                        headerBuffer.append(chunk)
                        if headerBuffer.count > 65_536 && HTTPRequestParser.parseHeaderSection(from: headerBuffer) == nil {
                            headerTimeout.cancel()
                            self.sendJSON(connection: connection, status: 431, body: ErrorResponse(error: "Header too large"))
                            return
                        }
                        if let header = HTTPRequestParser.parseHeaderSection(from: headerBuffer) {
                            parsedHeader = header
                            if header.path == "/api/upload" {
                                headerTimeout.cancel()
                            }
                            let initialBody = headerBuffer.subdata(in: header.headerByteCount..<headerBuffer.count)
                            headerBuffer.removeAll(keepingCapacity: false)

                            // Stream large uploads (> 1 MB or /api/upload) straight to a temporary file
                            if header.path == "/api/upload" || header.contentLength > 1_048_576 {
                                let tmp = FileManager.default.temporaryDirectory
                                    .appendingPathComponent("upload_\(UUID().uuidString).bin")
                                FileManager.default.createFile(atPath: tmp.path, contents: nil)
                                tempFileURL = tmp
                                tempFileHandle = try? FileHandle(forWritingTo: tmp)
                            }

                            if !initialBody.isEmpty {
                                if let fh = tempFileHandle {
                                    try? fh.write(contentsOf: initialBody)
                                } else {
                                    memoryBody.append(initialBody)
                                }
                                receivedBodyBytes += initialBody.count
                            }
                        }
                    } else {
                        if let fh = tempFileHandle {
                            try? fh.write(contentsOf: chunk)
                        } else {
                            memoryBody.append(chunk)
                        }
                        receivedBodyBytes += chunk.count
                    }
                }

                if let header = parsedHeader, receivedBodyBytes >= header.contentLength {
                    requestDispatched = true
                    headerTimeout.cancel()
                    try? tempFileHandle?.close()
                    tempFileHandle = nil
                    let request = ParsedHTTPRequest(
                        method: header.method,
                        rawTarget: header.rawTarget,
                        path: header.path,
                        queryItems: header.queryItems,
                        headers: header.headers,
                        bodyData: memoryBody,
                        tempBodyFileURL: tempFileURL
                    )
                    Task {
                        await self.route(request: request, connection: connection)
                    }
                    return
                }

                if isComplete {
                    cleanupAndCancel()
                } else {
                    receiveNext()
                }
            }
        }

        receiveNext()
    }

    // MARK: - Router

    private func route(request: ParsedHTTPRequest, connection: NWConnection) async {
        defer {
            // Clean up temp upload file if handler didn't move it
            if let tmp = request.tempBodyFileURL {
                try? FileManager.default.removeItem(at: tmp)
            }
        }

        // Public endpoints
        if request.method == "GET" && request.path == "/api/info" {
            let addrs = NetworkDiscovery.detectAddresses()
            sendJSON(
                connection: connection,
                status: 200,
                body: ServerInfoResponse(
                    serverName: serverName,
                    version: "1.1.0",
                    pairingRequired: true,
                    libraryId: authManager.libraryId,
                    lanHost: addrs.lanIP,
                    tailscaleHost: addrs.tailscaleIP,
                    photosAuthorized: photoService.isAuthorized,
                    libraryVersion: photoService.libraryVersion,
                    certFingerprint: authManager.tlsCertificateFingerprint
                )
            )
            return
        }

        if request.method == "POST" && request.path == "/api/pair" {
            guard let pairReq = try? JSONDecoder().decode(PairRequest.self, from: request.bodyData) else {
                sendJSON(connection: connection, status: 400, body: ErrorResponse(error: "잘못된 페어링 요청입니다."))
                return
            }
            switch authManager.pair(pin: pairReq.pin, deviceName: pairReq.deviceName, deviceId: pairReq.deviceId) {
            case .success(let token):
                onPairingUpdated?()
                sendJSON(
                    connection: connection,
                    status: 200,
                    body: PairResponse(
                        token: token,
                        serverName: serverName,
                        libraryId: authManager.libraryId,
                        certFingerprint: authManager.tlsCertificateFingerprint
                    )
                )
            case .failure(.invalidPin):
                sendJSON(connection: connection, status: 401, body: ErrorResponse(error: "PIN 번호가 일치하지 않습니다."))
            case .failure(.lockedOut(let sec)):
                sendJSON(connection: connection, status: 429, body: ErrorResponse(error: "인증 시도가 너무 많습니다. \(sec)초 후 다시 시도해 주세요."))
            }
            return
        }

        // Bearer Token Authentication (also accept ?token= query param for Media3/ExoPlayer fallback if needed)
        let candidateToken = request.bearerToken ?? request.queryItems["token"]
        guard let authenticatedDevice = authManager.authenticate(token: candidateToken) else {
            sendJSON(connection: connection, status: 401, body: ErrorResponse(error: "인증이 만료되었거나 유효하지 않은 토큰입니다."))
            return
        }

        let remoteAddr = Self.remoteAddressString(for: connection)
        recordRecentApiClient(device: authenticatedDevice, remoteAddress: remoteAddr)

        // Real-time Server-Sent Events stream for instant library sync
        if request.method == "GET" && request.path == "/api/events" {
            registerSSEClient(connection: connection, device: authenticatedDevice, remoteAddress: remoteAddr)
            return
        }

        do {
            if photoService.authorizationStatus == .notDetermined && request.path != "/api/status" {
                _ = await photoService.requestAuthorization()
            }
            switch (request.method, request.path) {
            case ("GET", "/api/status"):
                let addrs = NetworkDiscovery.detectAddresses()
                let resp = ServerStatusResponse(
                    serverName: serverName,
                    version: "1.1.0",
                    libraryId: authManager.libraryId,
                    photosAuthorized: photoService.isAuthorized,
                    lanHost: addrs.lanIP,
                    tailscaleHost: addrs.tailscaleIP,
                    port: port,
                    libraryVersion: photoService.libraryVersion,
                    assetCount: photoService.quickAssetCount(),
                    serverTimeMs: Int64(Date().timeIntervalSince1970 * 1000),
                    activeLiveClients: activeLiveClientCount,
                    certFingerprint: authManager.tlsCertificateFingerprint
                )
                sendJSON(connection: connection, status: 200, body: resp)

            case ("GET", "/api/sync"):
                let since = request.queryItems["since"]
                let limit = request.queryItems["limit"].flatMap(Int.init)
                let offset = request.queryItems["offset"].flatMap(Int.init) ?? 0
                let resp = try photoService.syncAssets(sinceTokenBase64: since, limit: limit, offset: offset)
                sendJSON(connection: connection, status: 200, body: resp, acceptsGzip: request.acceptsGzip)

            case ("GET", "/api/albums"):
                let resp = try photoService.fetchAlbumsHierarchy()
                sendJSON(connection: connection, status: 200, body: resp, acceptsGzip: request.acceptsGzip)

            case ("GET", "/api/search/suggestions"):
                let resp = try photoService.searchSuggestions()
                sendJSON(connection: connection, status: 200, body: resp, acceptsGzip: request.acceptsGzip)

            case ("GET", "/api/search"):
                let q = request.queryItems["q"] ?? ""
                let resp = try photoService.searchAssets(query: q)
                sendJSON(connection: connection, status: 200, body: resp, acceptsGzip: request.acceptsGzip)

            case ("GET", "/api/assets/exif"):
                guard let id = request.queryItems["id"], !id.isEmpty else {
                    sendJSON(connection: connection, status: 400, body: ErrorResponse(error: "id 파라미터가 필요합니다."))
                    return
                }
                let resp = try await photoService.fetchAssetExif(assetId: id)
                sendJSON(connection: connection, status: 200, body: resp)

            case ("GET", "/api/media/thumb"):
                guard let id = request.queryItems["id"], !id.isEmpty else {
                    sendJSON(connection: connection, status: 400, body: ErrorResponse(error: "id 파라미터가 필요합니다."))
                    return
                }
                let width = Int(request.queryItems["w"] ?? "480") ?? 480
                let fileURL = try await photoService.thumbnailFileURL(assetId: id, targetWidth: width)
                streamFile(
                    connection: connection,
                    fileURL: fileURL,
                    mimeType: "image/jpeg",
                    rangeHeader: request.header("range"),
                    cacheControl: "private, max-age=31536000, immutable",
                    downloadFilename: nil
                )

            case ("GET", "/api/media/full"):
                guard let id = request.queryItems["id"], !id.isEmpty else {
                    sendJSON(connection: connection, status: 400, body: ErrorResponse(error: "id 파라미터가 필요합니다."))
                    return
                }
                let forDownload = request.queryItems["download"] == "1"
                let media = try await photoService.fullImageOrOriginalFile(assetId: id, forDownload: forDownload)
                streamFile(
                    connection: connection,
                    fileURL: media.fileURL,
                    mimeType: media.mimeType,
                    rangeHeader: request.header("range"),
                    cacheControl: "private, max-age=86400",
                    downloadFilename: forDownload ? media.downloadFilename : nil
                )

            case ("GET", "/api/media/live"):
                guard let id = request.queryItems["id"], !id.isEmpty else {
                    sendJSON(connection: connection, status: 400, body: ErrorResponse(error: "id 파라미터가 필요합니다."))
                    return
                }
                let media = try await photoService.livePhotoVideoFile(assetId: id)
                streamFile(
                    connection: connection,
                    fileURL: media.fileURL,
                    mimeType: media.mimeType,
                    rangeHeader: request.header("range"),
                    cacheControl: "private, max-age=86400",
                    downloadFilename: nil
                )

            case ("GET", "/api/media/video"):
                guard let id = request.queryItems["id"], !id.isEmpty else {
                    sendJSON(connection: connection, status: 400, body: ErrorResponse(error: "id 파라미터가 필요합니다."))
                    return
                }
                let media = try await photoService.videoStreamFile(assetId: id)
                streamFile(
                    connection: connection,
                    fileURL: media.fileURL,
                    mimeType: media.mimeType,
                    rangeHeader: request.header("range"),
                    cacheControl: "private, max-age=86400",
                    downloadFilename: nil
                )

            case ("POST", "/api/assets/favorite"):
                let body = try JSONDecoder().decode(FavoriteMutationRequest.self, from: request.bodyData)
                let count = try await photoService.setFavorite(ids: body.ids, isFavorite: body.isFavorite)
                sendJSON(connection: connection, status: 200, body: MutationResultResponse(ok: true, affectedCount: count))

            case ("POST", "/api/assets/delete"):
                let body = try JSONDecoder().decode(DeleteMutationRequest.self, from: request.bodyData)
                let count = try await photoService.deleteAssets(ids: body.ids)
                sendJSON(connection: connection, status: 200, body: MutationResultResponse(ok: true, affectedCount: count))

            case ("POST", "/api/albums/create"):
                let body = try JSONDecoder().decode(CreateAlbumRequest.self, from: request.bodyData)
                let resp = try await photoService.createAlbum(title: body.title, initialAssetIds: body.assetIds)
                sendJSON(connection: connection, status: 200, body: resp)

            case ("POST", "/api/albums/items"):
                let body = try JSONDecoder().decode(AlbumItemsMutationRequest.self, from: request.bodyData)
                let count = try await photoService.modifyAlbumItems(albumId: body.albumId, addIds: body.addIds, removeIds: body.removeIds)
                sendJSON(connection: connection, status: 200, body: MutationResultResponse(ok: true, affectedCount: count))

            case ("POST", "/api/upload"):
                guard let tempURL = request.tempBodyFileURL,
                      FileManager.default.fileExists(atPath: tempURL.path) else {
                    sendJSON(connection: connection, status: 400, body: ErrorResponse(error: "업로드 파일 본문이 비어 있습니다."))
                    return
                }
                let rawFilename = request.header("x-filename")?.removingPercentEncoding ?? "UPLOAD.JPG"
                let mediaType = request.header("x-media-type") ?? "image"
                let createdAtMs = request.header("x-created-at").flatMap(Int64.init)
                let albumId = request.header("x-album-id")?.removingPercentEncoding
                let imported = try await photoService.importUploadedFile(
                    tempFileURL: tempURL,
                    originalFilename: rawFilename,
                    mediaType: mediaType,
                    createdAtMs: createdAtMs,
                    targetAlbumId: albumId
                )
                sendJSON(connection: connection, status: 200, body: UploadResponse(asset: imported))

            default:
                sendJSON(connection: connection, status: 404, body: ErrorResponse(error: "Not Found: \(request.path)"))
            }
        } catch let err as PhotoServiceError {
            let code: Int
            switch err {
            case .unauthorized: code = 403
            case .assetNotFound, .albumNotFound: code = 404
            case .resourceUnavailable, .operationFailed: code = 500
            }
            sendJSON(connection: connection, status: code, body: ErrorResponse(error: err.localizedDescription))
        } catch {
            sendJSON(connection: connection, status: 500, body: ErrorResponse(error: error.localizedDescription))
        }
    }

    // MARK: - SSE Real-Time Event Stream & Client Tracking

    private func recordRecentApiClient(device: AuthenticatedDevice, remoteAddress: String) {
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let key = device.deviceKey
        var changed = false
        clientLock.lock()
        let prev = recentApiClients[key]
        if prev == nil || prev?.remoteAddress != remoteAddress || (nowMs - (prev?.lastSeenMs ?? 0)) > 5_000 {
            recentApiClients[key] = ActiveClientInfo(
                id: key,
                deviceName: device.deviceName,
                remoteAddress: remoteAddress,
                connectedAtMs: prev?.connectedAtMs ?? nowMs,
                lastSeenMs: nowMs,
                isLiveStream: false
            )
            changed = true
        }
        clientLock.unlock()
        if changed {
            onClientsChanged?(currentActiveClients())
        }
    }

    private func registerSSEClient(connection: NWConnection, device: AuthenticatedDevice, remoteAddress: String) {
        let deviceKey = device.deviceKey
        let connectionId = UUID().uuidString
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let client = SSEClient(
            deviceKey: deviceKey,
            connectionId: connectionId,
            connection: connection,
            deviceName: device.deviceName,
            remoteAddress: remoteAddress,
            connectedAtMs: nowMs,
            lastSeenMs: nowMs
        )

        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed, .cancelled:
                self?.removeSSEClient(deviceKey: deviceKey, connectionId: connectionId)
            default:
                break
            }
        }

        // Monitor client EOF so disconnects are detected immediately
        func watchForClientClose() {
            connection.receive(minimumIncompleteLength: 1, maximumLength: 1024) { [weak self] _, _, isComplete, error in
                if isComplete || error != nil {
                    self?.removeSSEClient(deviceKey: deviceKey, connectionId: connectionId)
                    connection.cancel()
                } else {
                    watchForClientClose()
                }
            }
        }
        watchForClientClose()

        clientLock.lock()
        // Replace any previous SSE stream for this exact device so reconnects never accumulate duplicates
        let superseded = sseClients.updateValue(client, forKey: deviceKey)
        clientLock.unlock()
        superseded?.connection.cancel()
        onClientsChanged?(currentActiveClients())

        let initialEvent = LibraryChangeEvent(
            version: photoService.libraryVersion,
            timestampMs: nowMs,
            reason: "connected"
        )
        let payload = Self.formatSSEFrame(event: "connected", body: initialEvent)
        let header = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\nX-Accel-Buffering: no\r\n\r\n"
        var packet = Data(header.utf8)
        packet.append(payload)

        connection.send(content: packet, completion: .contentProcessed { [weak self] err in
            if err != nil {
                self?.removeSSEClient(deviceKey: deviceKey, connectionId: connectionId)
                connection.cancel()
            }
        })
    }

    private func removeSSEClient(deviceKey: String, connectionId: String) {
        clientLock.lock()
        var removed = false
        if sseClients[deviceKey]?.connectionId == connectionId {
            sseClients.removeValue(forKey: deviceKey)
            removed = true
        }
        clientLock.unlock()
        if removed {
            onClientsChanged?(currentActiveClients())
        }
    }

    private func broadcastLibraryChange(version: Int64, reason: String) {
        let now = Date()
        onLibraryActivity?(version, reason, now)
        let event = LibraryChangeEvent(
            version: version,
            timestampMs: Int64(now.timeIntervalSince1970 * 1000),
            reason: reason
        )
        let frame = Self.formatSSEFrame(event: "change", body: event)

        clientLock.lock()
        let snapshot = Array(sseClients.values)
        clientLock.unlock()

        for client in snapshot {
            client.connection.send(content: frame, completion: .contentProcessed { [weak self] err in
                if err != nil {
                    self?.removeSSEClient(deviceKey: client.deviceKey, connectionId: client.connectionId)
                    client.connection.cancel()
                }
            })
        }
    }

    private func sendSSEHeartbeats() {
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let pingFrame = Data(": ping \(nowMs)\n\n".utf8)

        clientLock.lock()
        let snapshot = Array(sseClients.values)
        clientLock.unlock()

        for client in snapshot {
            client.connection.send(content: pingFrame, completion: .contentProcessed { [weak self] err in
                guard let self else { return }
                if err != nil {
                    self.removeSSEClient(deviceKey: client.deviceKey, connectionId: client.connectionId)
                    client.connection.cancel()
                } else {
                    self.clientLock.lock()
                    if self.sseClients[client.deviceKey]?.connectionId == client.connectionId {
                        self.sseClients[client.deviceKey]?.lastSeenMs = nowMs
                    }
                    self.clientLock.unlock()
                }
            })
        }
    }

    public static func formatSSEFrame<T: Encodable>(event: String, body: T) -> Data {
        let jsonString = (try? JSONEncoder().encode(body)).flatMap { String(data: $0, encoding: .utf8) } ?? "{}"
        return Data("event: \(event)\ndata: \(jsonString)\n\n".utf8)
    }

    private static func remoteAddressString(for connection: NWConnection) -> String {
        switch connection.endpoint {
        case .hostPort(let host, _):
            return "\(host)"
        default:
            return "unknown"
        }
    }

    // MARK: - HTTP Response Writers (JSON + Range File Streaming)

    public func sendJSON<T: Encodable>(
        connection: NWConnection,
        status: Int,
        body: T,
        acceptsGzip: Bool = false
    ) {
        let rawPayload = (try? JSONEncoder().encode(body)) ?? Data("{}".utf8)
        let payload: Data
        let encodingHeader: String
        if acceptsGzip,
           rawPayload.count >= 4_096,
           let compressed = GzipCompressor.compress(rawPayload),
           compressed.count < rawPayload.count {
            payload = compressed
            encodingHeader = "Content-Encoding: gzip\r\nVary: Accept-Encoding\r\n"
        } else {
            payload = rawPayload
            encodingHeader = ""
        }

        let header = "HTTP/1.1 \(status) \(Self.statusPhrase(status))\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            encodingHeader +
            "Content-Length: \(payload.count)\r\n" +
            "Connection: close\r\n\r\n"
        let headerData = Data(header.utf8)

        if payload.count <= 262_144 {
            var packet = headerData
            packet.append(payload)
            connection.send(
                content: packet,
                contentContext: .finalMessage,
                isComplete: true,
                completion: .contentProcessed { [weak self] _ in
                    self?.gracefulClose(connection)
                }
            )
        } else {
            // IMPORTANT: On NWConnection TCP streams, EVERY `.defaultMessage` write must pass `isComplete: true`!
            // Passing `isComplete: false` on `.defaultMessage` leaves `.defaultMessage` open forever and deadlocks
            // any subsequent `.finalMessage` chunk in Network.framework's send queue.
            let firstEnd = min(262_144, payload.count)
            var firstPacket = headerData
            firstPacket.append(payload.subdata(in: 0..<firstEnd))
            let isOnlyChunk = firstEnd >= payload.count
            connection.send(
                content: firstPacket,
                contentContext: isOnlyChunk ? .finalMessage : .defaultMessage,
                isComplete: true,
                completion: .contentProcessed { [weak self] err in
                    if err != nil {
                        connection.cancel()
                        return
                    }
                    if isOnlyChunk {
                        self?.gracefulClose(connection)
                    } else {
                        self?.pumpDataChunks(connection: connection, data: payload, offset: firstEnd)
                    }
                }
            )
        }
    }

    private func pumpDataChunks(connection: NWConnection, data: Data, offset: Int) {
        guard offset < data.count else {
            gracefulClose(connection)
            return
        }
        let end = min(offset + 262_144, data.count)
        let chunk = data.subdata(in: offset..<end)
        let isFinal = end >= data.count
        connection.send(
            content: chunk,
            contentContext: isFinal ? .finalMessage : .defaultMessage,
            isComplete: true,
            completion: .contentProcessed { [weak self] err in
                if err != nil {
                    connection.cancel()
                    return
                }
                if isFinal {
                    self?.gracefulClose(connection)
                } else {
                    self?.pumpDataChunks(connection: connection, data: data, offset: end)
                }
            }
        )
    }

    /// Allows TCP FIN to flush cleanly to the peer before cancelling the NWConnection (prevents RST truncation on large payloads).
    private func gracefulClose(_ connection: NWConnection) {
        var closed = false
        let finish = {
            guard !closed else { return }
            closed = true
            connection.cancel()
        }
        // Close immediately once peer acknowledges FIN / closes its side
        connection.receive(minimumIncompleteLength: 1, maximumLength: 16) { _, _, isComplete, error in
            if isComplete || error != nil {
                finish()
            }
        }
        // Fallback safety cleanup after 15 seconds (long enough for slow Tailscale/cellular links to drain TCP buffer)
        queue.asyncAfter(deadline: .now() + 15.0) {
            finish()
        }
    }

    public func streamFile(
        connection: NWConnection,
        fileURL: URL,
        mimeType: String,
        rangeHeader: String?,
        cacheControl: String,
        downloadFilename: String?
    ) {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: fileURL.path),
              let totalSize = (attrs[.size] as? NSNumber)?.uint64Value,
              let fileHandle = try? FileHandle(forReadingFrom: fileURL) else {
            sendJSON(connection: connection, status: 404, body: ErrorResponse(error: "미디어 파일을 열 수 없습니다."))
            return
        }

        let rangeResult = ByteRangeResult.parse(rangeHeader: rangeHeader, totalLength: totalSize)
        var status = 200
        var startOffset: UInt64 = 0
        var bytesToSend: UInt64 = totalSize
        var extraHeaders = "Accept-Ranges: bytes\r\nCache-Control: \(cacheControl)\r\n"

        if let downloadFilename {
            let encodedName = downloadFilename.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? "download"
            extraHeaders += "Content-Disposition: attachment; filename*=UTF-8''\(encodedName)\r\n"
        }

        switch rangeResult {
        case .full(let total):
            status = 200
            startOffset = 0
            bytesToSend = total
        case .partial(let start, let end, let total):
            status = 206
            startOffset = start
            bytesToSend = (end - start) + 1
            extraHeaders += "Content-Range: bytes \(start)-\(end)/\(total)\r\n"
        case .unsatisfiable(let total):
            try? fileHandle.close()
            let hdr = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */\(total)\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            connection.send(content: Data(hdr.utf8), contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in
                connection.cancel()
            })
            return
        }

        let header = "HTTP/1.1 \(status) \(Self.statusPhrase(status))\r\nContent-Type: \(mimeType)\r\nContent-Length: \(bytesToSend)\r\n\(extraHeaders)Connection: close\r\n\r\n"
        let headerData = Data(header.utf8)
        try? fileHandle.seek(toOffset: startOffset)

        // Fast single-packet path for thumbnails & small files (<= 256 KB): avoids extra send syscall & TCP split
        if bytesToSend <= 262_144 {
            let bodyData = (bytesToSend > 0 ? (try? fileHandle.read(upToCount: Int(bytesToSend))) : Data()) ?? Data()
            try? fileHandle.close()
            var packet = headerData
            packet.append(bodyData)
            connection.send(
                content: packet,
                contentContext: .finalMessage,
                isComplete: true,
                completion: .contentProcessed { [weak self] _ in
                    self?.gracefulClose(connection)
                }
            )
            return
        }

        // Large file streaming path (> 256 KB): every intermediate `.defaultMessage` write MUST pass `isComplete: true`
        connection.send(
            content: headerData,
            contentContext: .defaultMessage,
            isComplete: true,
            completion: .contentProcessed { [weak self] err in
                if err != nil {
                    try? fileHandle.close()
                    connection.cancel()
                    return
                }
                self?.pumpFileChunks(connection: connection, fileHandle: fileHandle, remaining: bytesToSend)
            }
        )
    }

    private func pumpFileChunks(connection: NWConnection, fileHandle: FileHandle, remaining: UInt64) {
        guard remaining > 0 else {
            try? fileHandle.close()
            gracefulClose(connection)
            return
        }
        let chunkSize = Int(min(262_144, remaining))
        guard let chunk = try? fileHandle.read(upToCount: chunkSize), !chunk.isEmpty else {
            try? fileHandle.close()
            connection.cancel()
            return
        }
        let nextRemaining = remaining - UInt64(chunk.count)
        let isFinal = nextRemaining == 0
        connection.send(
            content: chunk,
            contentContext: isFinal ? .finalMessage : .defaultMessage,
            isComplete: true,
            completion: .contentProcessed { [weak self] err in
                if err != nil {
                    try? fileHandle.close()
                    connection.cancel()
                    return
                }
                if isFinal {
                    try? fileHandle.close()
                    self?.gracefulClose(connection)
                    return
                }
                self?.pumpFileChunks(connection: connection, fileHandle: fileHandle, remaining: nextRemaining)
            }
        )
    }

    private static func statusPhrase(_ code: Int) -> String {
        switch code {
        case 200: return "OK"
        case 206: return "Partial Content"
        case 400: return "Bad Request"
        case 401: return "Unauthorized"
        case 403: return "Forbidden"
        case 404: return "Not Found"
        case 416: return "Range Not Satisfiable"
        case 429: return "Too Many Requests"
        default: return "Error"
        }
    }
}
