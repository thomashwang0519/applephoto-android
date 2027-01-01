import XCTest
import Network
import Security
import CryptoKit
@testable import PhotosServerCore

final class PhotosServerTests: XCTestCase {
    func testByteRangeParsing() {
        XCTAssertEqual(
            ByteRangeResult.parse(rangeHeader: nil, totalLength: 1000),
            .full(totalLength: 1000)
        )
        XCTAssertEqual(
            ByteRangeResult.parse(rangeHeader: "bytes=0-499", totalLength: 1000),
            .partial(start: 0, end: 499, totalLength: 1000)
        )
        XCTAssertEqual(
            ByteRangeResult.parse(rangeHeader: "bytes=500-", totalLength: 1000),
            .partial(start: 500, end: 999, totalLength: 1000)
        )
        XCTAssertEqual(
            ByteRangeResult.parse(rangeHeader: "bytes=-200", totalLength: 1000),
            .partial(start: 800, end: 999, totalLength: 1000)
        )
        XCTAssertEqual(
            ByteRangeResult.parse(rangeHeader: "bytes=1200-1500", totalLength: 1000),
            .unsatisfiable(totalLength: 1000)
        )
    }

    func testHTTPHeaderAndPercentEncodedAssetIdParsing() {
        let raw = "GET /api/media/thumb?id=B84E8479-475C%2FL0%2F001&w=480 HTTP/1.1\r\nHost: localhost:8765\r\nAuthorization: Bearer abc123token\r\nContent-Length: 0\r\n\r\n"
        let parsed = HTTPRequestParser.parseHeaderSection(from: Data(raw.utf8))
        XCTAssertNotNil(parsed)
        XCTAssertEqual(parsed?.method, "GET")
        XCTAssertEqual(parsed?.path, "/api/media/thumb")
        XCTAssertEqual(parsed?.queryItems["id"], "B84E8479-475C/L0/001")
        XCTAssertEqual(parsed?.queryItems["w"], "480")
        XCTAssertEqual(parsed?.headers["authorization"], "Bearer abc123token")
    }

    func testAuthPinPairingRotationAndLockout() throws {
        let tempDir = FileManager.default.temporaryDirectory.appendingPathComponent("auth_test_\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let auth = AuthManager(storageDirectory: tempDir)
        let firstPin = auth.currentPin
        XCTAssertEqual(firstPin.count, 6)

        let pairRes = auth.pair(pin: firstPin, deviceName: "Pixel 9")
        guard case .success(let token) = pairRes else {
            return XCTFail("Expected pairing to succeed")
        }
        XCTAssertEqual(token.count, 64)
        XCTAssertTrue(auth.validateBearerToken(token))
        XCTAssertNotEqual(auth.currentPin, firstPin)

        for _ in 0..<5 {
            XCTAssertEqual(auth.pair(pin: "000000", deviceName: "Attacker"), .failure(.invalidPin))
        }
        if case .failure(.lockedOut(let remaining)) = auth.pair(pin: auth.currentPin, deviceName: "Locked") {
            XCTAssertGreaterThan(remaining, 0)
        } else {
            XCTFail("Expected lockout after 5 invalid PIN attempts")
        }

        let reloaded = AuthManager(storageDirectory: tempDir)
        XCTAssertTrue(reloaded.validateBearerToken(token))
        XCTAssertEqual(reloaded.pairedDevices.first?.deviceName, "Pixel 9")
    }

    func testTailscaleCGNATDetectionAndQRGeneration() {
        XCTAssertTrue(NetworkDiscovery.isTailscaleCGNAT("100.64.0.1"))
        XCTAssertTrue(NetworkDiscovery.isTailscaleCGNAT("100.101.42.19"))
        XCTAssertTrue(NetworkDiscovery.isTailscaleCGNAT("100.127.255.254"))
        XCTAssertFalse(NetworkDiscovery.isTailscaleCGNAT("100.128.0.1"))
        XCTAssertFalse(NetworkDiscovery.isTailscaleCGNAT("192.168.0.15"))

        let payload = QRPairingPayload(
            name: "TestMac",
            host: "192.168.0.10",
            tailscaleHost: "100.90.1.2",
            port: 8765,
            pin: "123456",
            certFingerprint: String(repeating: "a1b2c3d4", count: 8)
        )
        XCTAssertNotNil(NetworkDiscovery.makePairingQRImage(payload: payload))
    }

    func testTLSIdentityPersistencePermissionsAndPinnedHTTPSHandshake() async throws {
        let tempDir = FileManager.default.temporaryDirectory.appendingPathComponent("tls_test_\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let auth1 = AuthManager(storageDirectory: tempDir)
        let fp1 = auth1.tlsCertificateFingerprint
        XCTAssertEqual(fp1.count, 64)
        XCTAssertEqual(TLSIdentityManager.normalizeFingerprint(fp1.uppercased()), fp1)

        // Verify 0600 POSIX permissions on persisted private key and certificate
        let keyPath = tempDir.appendingPathComponent("tls_key.x963").path
        let certPath = tempDir.appendingPathComponent("tls_cert.der").path
        let keyPerms = (try FileManager.default.attributesOfItem(atPath: keyPath)[.posixPermissions] as? NSNumber)?.uint16Value
        let certPerms = (try FileManager.default.attributesOfItem(atPath: certPath)[.posixPermissions] as? NSNumber)?.uint16Value
        XCTAssertEqual(keyPerms, 0o600)
        XCTAssertEqual(certPerms, 0o600)

        // Reloading from the same directory preserves the pinned certificate identity
        let auth2 = AuthManager(storageDirectory: tempDir)
        XCTAssertEqual(auth2.tlsCertificateFingerprint, fp1)

        // Start a real TLS NWListener and verify pinned HTTPS succeeds while mismatched fingerprint rejects
        let queue = DispatchQueue(label: "test.tls.nwlistener")
        let params = NWParameters(tls: auth2.makeTLSOptions(), tcp: NWProtocolTCP.Options())
        let listener = try NWListener(using: params, on: .any)
        let readyExp = expectation(description: "TLS listener ready")
        listener.stateUpdateHandler = { state in
            if case .ready = state { readyExp.fulfill() }
        }
        listener.newConnectionHandler = { conn in
            conn.start(queue: queue)
            conn.receive(minimumIncompleteLength: 1, maximumLength: 16_384) { _, _, _, _ in
                let body = #"{"ok":true}"#
                let resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: \(body.utf8.count)\r\nConnection: close\r\n\r\n\(body)"
                conn.send(content: Data(resp.utf8), completion: .contentProcessed { _ in conn.cancel() })
            }
        }
        listener.start(queue: queue)
        await fulfillment(of: [readyExp], timeout: 5.0)
        defer { listener.cancel() }

        let port = try XCTUnwrap(listener.port?.rawValue)
        let url = URL(string: "https://127.0.0.1:\(port)/api/info")!

        final class PinningSessionDelegate: NSObject, URLSessionDelegate {
            let expectedFingerprint: String
            init(expectedFingerprint: String) { self.expectedFingerprint = expectedFingerprint }
            func urlSession(
                _ session: URLSession,
                didReceive challenge: URLAuthenticationChallenge,
                completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
            ) {
                guard let trust = challenge.protectionSpace.serverTrust,
                      let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
                      let leaf = chain.first else {
                    return completionHandler(.cancelAuthenticationChallenge, nil)
                }
                let actual = TLSIdentityManager.sha256Hex(SecCertificateCopyData(leaf) as Data)
                if actual == expectedFingerprint {
                    completionHandler(.useCredential, URLCredential(trust: trust))
                } else {
                    completionHandler(.cancelAuthenticationChallenge, nil)
                }
            }
        }

        let validSession = URLSession(
            configuration: .ephemeral,
            delegate: PinningSessionDelegate(expectedFingerprint: fp1),
            delegateQueue: nil
        )
        let (data, resp) = try await validSession.data(from: url)
        XCTAssertEqual((resp as? HTTPURLResponse)?.statusCode, 200)
        XCTAssertEqual(String(data: data, encoding: .utf8), #"{"ok":true}"#)

        let wrongFp = String(repeating: "0", count: 64)
        let wrongSession = URLSession(
            configuration: .ephemeral,
            delegate: PinningSessionDelegate(expectedFingerprint: wrongFp),
            delegateQueue: nil
        )
        do {
            _ = try await wrongSession.data(from: url)
            XCTFail("HTTPS request with mismatched certificate fingerprint must be rejected")
        } catch {
            // Expected TLS cancellation error
        }
    }

    func testAndroidJSONContractRoundTrip() throws {
        let qrJson = """
        {"name":"My Mac","host":"192.168.0.15","tailscaleHost":"100.88.1.4","port":8765,"pin":"482910"}
        """
        let decodedQR = try JSONDecoder().decode(QRPairingPayload.self, from: Data(qrJson.utf8))
        XCTAssertEqual(decodedQR.name, "My Mac")
        XCTAssertEqual(decodedQR.tailscaleHost, "100.88.1.4")
        XCTAssertEqual(decodedQR.pin, "482910")

        let sampleAsset = AssetDTO(
            id: "B84E8479-475C/L0/001",
            filename: "IMG_1024.HEIC",
            mediaType: "image",
            subtypes: ["livePhoto"],
            width: 4032,
            height: 3024,
            createdAt: 1_735_000_000_000,
            modifiedAt: 1_735_000_000_000,
            durationMs: 0,
            fileSize: 3_400_000,
            isFavorite: true,
            latitude: 37.5665,
            longitude: 126.9780,
            locationName: "서울특별시",
            cameraMake: "Apple",
            cameraModel: "iPhone 15 Pro",
            sceneLabels: ["음식", "실내"]
        )
        let sync = SyncResponse(
            fullSync: true,
            upserted: [sampleAsset],
            deletedIds: [],
            nextSyncToken: "tok123",
            hasMore: true,
            nextOffset: 2500,
            totalCount: 28822
        )
        let encoded = try JSONEncoder().encode(sync)
        let roundTripped = try JSONDecoder().decode(SyncResponse.self, from: encoded)
        XCTAssertEqual(roundTripped.upserted.first, sampleAsset)
        XCTAssertEqual(roundTripped.nextSyncToken, "tok123")
        XCTAssertTrue(roundTripped.hasMore)
        XCTAssertEqual(roundTripped.nextOffset, 2500)
        XCTAssertEqual(roundTripped.totalCount, 28822)
    }

    func testSSEFrameFormattingAndDeviceTokenLookup() throws {
        let tempDir = FileManager.default.temporaryDirectory.appendingPathComponent("auth_sse_\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let auth = AuthManager(storageDirectory: tempDir)
        let pairRes = auth.pair(pin: auth.currentPin, deviceName: "Galaxy Z Fold")
        guard case .success(let token) = pairRes else {
            return XCTFail("Expected pairing to succeed")
        }
        XCTAssertEqual(auth.deviceName(forToken: token), "Galaxy Z Fold")
        XCTAssertNil(auth.deviceName(forToken: "invalid"))

        let event = LibraryChangeEvent(version: 42, timestampMs: 1_735_000_000_000, reason: "libraryChanged")
        let frame = PhotosHTTPServer.formatSSEFrame(event: "change", body: event)
        let frameStr = try XCTUnwrap(String(data: frame, encoding: .utf8))
        XCTAssertTrue(frameStr.hasPrefix("event: change\ndata: "))
        XCTAssertTrue(frameStr.hasSuffix("\n\n"))

        let status = ServerStatusResponse(
            serverName: "TestMac",
            libraryId: "lib-1",
            photosAuthorized: true,
            lanHost: "192.168.0.10",
            tailscaleHost: "100.80.1.2",
            port: 8765,
            libraryVersion: 42,
            assetCount: 120,
            serverTimeMs: 1_735_000_000_000,
            activeLiveClients: 1
        )
        let statusEncoded = try JSONEncoder().encode(status)
        let statusDecoded = try JSONDecoder().decode(ServerStatusResponse.self, from: statusEncoded)
        XCTAssertEqual(statusDecoded.libraryVersion, 42)
        XCTAssertEqual(statusDecoded.activeLiveClients, 1)
    }

    func testRepeatedPairingFromSameDeviceReplacesInsteadOfDuplicating() throws {
        let tempDir = FileManager.default.temporaryDirectory.appendingPathComponent("auth_dedup_\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let auth = AuthManager(storageDirectory: tempDir)

        guard case .success(let token1) = auth.pair(pin: auth.currentPin, deviceName: "samsung SM-F966N", deviceId: "dev-123") else {
            return XCTFail("First pairing should succeed")
        }
        XCTAssertEqual(auth.pairedDevices.count, 1)
        XCTAssertTrue(auth.validateBearerToken(token1))

        guard case .success(let token2) = auth.pair(pin: auth.currentPin, deviceName: "samsung SM-F966N", deviceId: "dev-123") else {
            return XCTFail("Second pairing should succeed")
        }
        XCTAssertEqual(auth.pairedDevices.count, 1)
        XCTAssertFalse(auth.validateBearerToken(token1))
        XCTAssertTrue(auth.validateBearerToken(token2))

        guard case .success(let token3) = auth.pair(pin: auth.currentPin, deviceName: "Google Pixel 9", deviceId: "dev-999") else {
            return XCTFail("Different device pairing should succeed")
        }
        XCTAssertEqual(auth.pairedDevices.count, 2)
        XCTAssertTrue(auth.validateBearerToken(token2))
        XCTAssertTrue(auth.validateBearerToken(token3))
    }

    func testLargeMultiChunkJSONGzipAndFileStreamingNeverDeadlocks() async throws {
        let tempDir = FileManager.default.temporaryDirectory.appendingPathComponent("stream_test_\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let auth = AuthManager(storageDirectory: tempDir)
        let photoService = PhotoLibraryService(cacheDirectory: tempDir)
        let httpServer = PhotosHTTPServer(port: 0, serverName: "Test", authManager: auth, photoService: photoService)

        var bigAssets: [AssetDTO] = []
        bigAssets.reserveCapacity(6_000)
        for idx in 0..<6_000 {
            let subtypes: [String] = (idx % 3 == 0) ? ["livePhoto"] : []
            let ts: Int64 = 1_735_000_000_000 + Int64(idx) * 1000
            let fav = (idx % 10 == 0)
            bigAssets.append(
                AssetDTO(
                    id: "B84E8479-475C-4727-A4A4-\(100000 + idx)/L0/001",
                    filename: "IMG_\(10000 + idx).HEIC",
                    mediaType: "image",
                    subtypes: subtypes,
                    width: 4032,
                    height: 3024,
                    createdAt: ts,
                    modifiedAt: ts,
                    durationMs: 0,
                    fileSize: 3_210_000,
                    isFavorite: fav,
                    latitude: 37.5665,
                    longitude: 126.9780,
                    locationName: "서울특별시",
                    cameraMake: "Apple",
                    cameraModel: "iPhone 16 Pro",
                    sceneLabels: ["풍경", "야외"]
                )
            )
        }
        let bigSync = SyncResponse(
            fullSync: true,
            upserted: bigAssets,
            deletedIds: [],
            nextSyncToken: "tok_full_6000",
            hasMore: false,
            nextOffset: nil,
            totalCount: bigAssets.count
        )

        let smallThumbURL = tempDir.appendingPathComponent("thumb.jpg")
        let smallThumbBytes = Data((0..<42_500).map { UInt8($0 & 0xFF) })
        try smallThumbBytes.write(to: smallThumbURL)

        let largeVideoURL = tempDir.appendingPathComponent("video.mp4")
        let largeVideoBytes = Data((0..<1_350_000).map { UInt8(($0 * 7) & 0xFF) })
        try largeVideoBytes.write(to: largeVideoURL)

        let listenerQueue = DispatchQueue(label: "test.nwlistener")
        let listener = try NWListener(using: .tcp, on: .any)
        let readyExp = expectation(description: "listener ready")

        listener.stateUpdateHandler = { state in
            if case .ready = state {
                readyExp.fulfill()
            }
        }
        listener.newConnectionHandler = { conn in
            conn.start(queue: listenerQueue)
            conn.receive(minimumIncompleteLength: 1, maximumLength: 16_384) { data, _, _, _ in
                guard let data, let header = HTTPRequestParser.parseHeaderSection(from: data) else {
                    conn.cancel()
                    return
                }
                let acceptsGzip = (header.headers["accept-encoding"] ?? "").lowercased().contains("gzip")
                switch header.path {
                case "/json-raw":
                    httpServer.sendJSON(connection: conn, status: 200, body: bigSync, acceptsGzip: false)
                case "/json-gzip":
                    httpServer.sendJSON(connection: conn, status: 200, body: bigSync, acceptsGzip: acceptsGzip)
                case "/thumb":
                    httpServer.streamFile(
                        connection: conn,
                        fileURL: smallThumbURL,
                        mimeType: "image/jpeg",
                        rangeHeader: header.headers["range"],
                        cacheControl: "no-cache",
                        downloadFilename: nil
                    )
                case "/video":
                    httpServer.streamFile(
                        connection: conn,
                        fileURL: largeVideoURL,
                        mimeType: "video/mp4",
                        rangeHeader: header.headers["range"],
                        cacheControl: "no-cache",
                        downloadFilename: nil
                    )
                default:
                    conn.cancel()
                }
            }
        }
        listener.start(queue: listenerQueue)
        await fulfillment(of: [readyExp], timeout: 5.0)
        defer { listener.cancel() }

        let assignedPort = try XCTUnwrap(listener.port?.rawValue)
        let sessionCfg = URLSessionConfiguration.ephemeral
        sessionCfg.timeoutIntervalForRequest = 5.0
        sessionCfg.timeoutIntervalForResource = 5.0
        let session = URLSession(configuration: sessionCfg)

        var rawReq = URLRequest(url: URL(string: "http://127.0.0.1:\(assignedPort)/json-raw")!)
        rawReq.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        let (rawData, rawResp) = try await session.data(for: rawReq)
        XCTAssertEqual((rawResp as? HTTPURLResponse)?.statusCode, 200)
        XCTAssertGreaterThan(rawData.count, 1_500_000)
        let decodedRaw = try JSONDecoder().decode(SyncResponse.self, from: rawData)
        XCTAssertEqual(decodedRaw.upserted.count, 6_000)

        var gzReq = URLRequest(url: URL(string: "http://127.0.0.1:\(assignedPort)/json-gzip")!)
        gzReq.setValue("gzip", forHTTPHeaderField: "Accept-Encoding")
        let (gzData, gzResp) = try await session.data(for: gzReq)
        XCTAssertEqual((gzResp as? HTTPURLResponse)?.statusCode, 200)
        let decodedGz = try JSONDecoder().decode(SyncResponse.self, from: gzData)
        XCTAssertEqual(decodedGz.upserted.count, 6_000)

        let (thumbData, thumbResp) = try await session.data(from: URL(string: "http://127.0.0.1:\(assignedPort)/thumb")!)
        XCTAssertEqual((thumbResp as? HTTPURLResponse)?.statusCode, 200)
        XCTAssertEqual(thumbData, smallThumbBytes)

        let (vidData, vidResp) = try await session.data(from: URL(string: "http://127.0.0.1:\(assignedPort)/video")!)
        XCTAssertEqual((vidResp as? HTTPURLResponse)?.statusCode, 200)
        XCTAssertEqual(vidData, largeVideoBytes)

        var rangeReq = URLRequest(url: URL(string: "http://127.0.0.1:\(assignedPort)/video")!)
        rangeReq.setValue("bytes=100000-700000", forHTTPHeaderField: "Range")
        let (rangeData, rangeResp) = try await session.data(for: rangeReq)
        XCTAssertEqual((rangeResp as? HTTPURLResponse)?.statusCode, 206)
        XCTAssertEqual(rangeData, largeVideoBytes.subdata(in: 100_000..<700_001))
    }
}
