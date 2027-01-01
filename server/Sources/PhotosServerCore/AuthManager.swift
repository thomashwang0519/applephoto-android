import Foundation
import Security
import Network
import CoreImage
import Darwin

public struct PairedDevice: Codable, Identifiable, Equatable {
    public var id: String { deviceId ?? tokenPrefix }
    public let deviceId: String?
    public let deviceName: String
    public let tokenHash: String
    public let tokenPrefix: String
    public let pairedAt: Int64

    public init(
        deviceId: String? = nil,
        deviceName: String,
        tokenHash: String,
        tokenPrefix: String,
        pairedAt: Int64
    ) {
        self.deviceId = deviceId
        self.deviceName = deviceName
        self.tokenHash = tokenHash
        self.tokenPrefix = tokenPrefix
        self.pairedAt = pairedAt
    }
}

public struct AuthenticatedDevice: Equatable {
    public let deviceKey: String
    public let deviceName: String
    public let tokenPrefix: String
}

private struct PersistedAuthState: Codable {
    var libraryId: String
    var devices: [PairedDevice]
    var rawTokens: [String: String] // token -> deviceName
}

public final class AuthManager {
    private let lock = NSLock()
    private let storageURL: URL
    public let tlsManager: TLSIdentityManager
    private var state: PersistedAuthState
    private(set) public var currentPin: String
    private var failedAttempts: Int = 0
    private var lockoutUntil: Date = .distantPast

    public init(storageDirectory: URL? = nil) {
        let baseDir: URL
        if let storageDirectory {
            baseDir = storageDirectory
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
            baseDir = appSupport.appendingPathComponent("MacPhotosServer", isDirectory: true)
        }
        try? FileManager.default.createDirectory(at: baseDir, withIntermediateDirectories: true)
        self.storageURL = baseDir.appendingPathComponent("auth.json")
        self.tlsManager = TLSIdentityManager(storageDirectory: baseDir)
        self.currentPin = Self.generateSixDigitPin()

        if let data = try? Data(contentsOf: storageURL),
           let loaded = try? JSONDecoder().decode(PersistedAuthState.self, from: data) {
            self.state = loaded
            if deduplicateDevicesLocked() {
                saveLocked()
            }
        } else {
            self.state = PersistedAuthState(
                libraryId: UUID().uuidString,
                devices: [],
                rawTokens: [:]
            )
            saveLocked()
        }
    }

    public var libraryId: String {
        lock.lock()
        defer { lock.unlock() }
        return state.libraryId
    }

    public var tlsCertificateFingerprint: String {
        tlsManager.certificateFingerprint
    }

    public func makeTLSOptions() -> NWProtocolTLS.Options {
        tlsManager.makeTLSOptions()
    }

    public var pairedDevices: [PairedDevice] {
        lock.lock()
        defer { lock.unlock() }
        return state.devices
    }

    @discardableResult
    public func rotatePin() -> String {
        lock.lock()
        defer { lock.unlock() }
        currentPin = Self.generateSixDigitPin()
        failedAttempts = 0
        lockoutUntil = .distantPast
        return currentPin
    }

    public enum PairError: Error, Equatable {
        case lockedOut(secondsRemaining: Int)
        case invalidPin
    }

    public func pair(pin: String, deviceName: String, deviceId: String? = nil) -> Result<String, PairError> {
        lock.lock()
        defer { lock.unlock() }

        let now = Date()
        if now < lockoutUntil {
            let remaining = max(1, Int(ceil(lockoutUntil.timeIntervalSince(now))))
            return .failure(.lockedOut(secondsRemaining: remaining))
        }

        let trimmedPin = pin.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.constantTimeEquals(trimmedPin, currentPin) else {
            failedAttempts += 1
            if failedAttempts >= 5 {
                lockoutUntil = now.addingTimeInterval(30)
                failedAttempts = 0
            }
            return .failure(.invalidPin)
        }

        failedAttempts = 0
        let token = Self.generateHexToken(byteCount: 32)
        let prefix = String(token.prefix(8))
        let cleanName = deviceName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "Android 기기" : deviceName.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanDeviceId = deviceId?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty

        // Replace any existing pairing for the same device (matching deviceId, or legacy same deviceName)
        var removedPrefixes = Set<String>()
        state.devices.removeAll { existing in
            let isSameDevice: Bool
            if let cleanDeviceId, let existingId = existing.deviceId, !existingId.isEmpty {
                isSameDevice = existingId == cleanDeviceId
            } else {
                isSameDevice = existing.deviceName.caseInsensitiveCompare(cleanName) == .orderedSame
            }
            if isSameDevice {
                removedPrefixes.insert(existing.tokenPrefix)
            }
            return isSameDevice
        }
        if !removedPrefixes.isEmpty {
            state.rawTokens = state.rawTokens.filter { !removedPrefixes.contains(String($0.key.prefix(8))) }
        }

        let device = PairedDevice(
            deviceId: cleanDeviceId,
            deviceName: cleanName,
            tokenHash: prefix,
            tokenPrefix: prefix,
            pairedAt: Int64(now.timeIntervalSince1970 * 1000)
        )
        state.devices.append(device)
        state.rawTokens[token] = cleanName
        // Rotate PIN after each successful pairing so one-time PIN cannot be reused
        currentPin = Self.generateSixDigitPin()
        saveLocked()
        return .success(token)
    }

    public func validateBearerToken(_ token: String?) -> Bool {
        authenticate(token: token) != nil
    }

    public func deviceName(forToken token: String?) -> String? {
        authenticate(token: token)?.deviceName
    }

    public func authenticate(token: String?) -> AuthenticatedDevice? {
        guard let token, !token.isEmpty else { return nil }
        lock.lock()
        defer { lock.unlock() }
        for (existing, name) in state.rawTokens {
            if Self.constantTimeEquals(existing, token) {
                let prefix = String(existing.prefix(8))
                let matchedDevice = state.devices.first(where: { $0.tokenPrefix == prefix })
                let key = matchedDevice?.deviceId?.nilIfEmpty
                    ?? matchedDevice?.tokenPrefix
                    ?? prefix
                return AuthenticatedDevice(
                    deviceKey: key,
                    deviceName: matchedDevice?.deviceName ?? name,
                    tokenPrefix: prefix
                )
            }
        }
        return nil
    }

    /// Removes legacy duplicate device records (keeping the most recently paired entry per deviceId/deviceName).
    @discardableResult
    private func deduplicateDevicesLocked() -> Bool {
        guard state.devices.count > 1 else { return false }
        let sortedNewestFirst = state.devices.sorted { $0.pairedAt > $1.pairedAt }
        var seenKeys = Set<String>()
        var kept: [PairedDevice] = []
        var keptPrefixes = Set<String>()

        for dev in sortedNewestFirst {
            let dedupKey = dev.deviceId?.nilIfEmpty?.lowercased()
                ?? "name:\(dev.deviceName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased())"
            if seenKeys.insert(dedupKey).inserted {
                kept.append(dev)
                keptPrefixes.insert(dev.tokenPrefix)
            }
        }

        guard kept.count < state.devices.count else { return false }
        state.devices = kept.reversed()
        state.rawTokens = state.rawTokens.filter { keptPrefixes.contains(String($0.key.prefix(8))) }
        return true
    }

    public func revokeAllDevices() {
        lock.lock()
        defer { lock.unlock() }
        state.devices.removeAll()
        state.rawTokens.removeAll()
        currentPin = Self.generateSixDigitPin()
        saveLocked()
    }

    private func saveLocked() {
        guard let data = try? JSONEncoder().encode(state) else { return }
        try? data.write(to: storageURL, options: .atomic)
        chmod(storageURL.path, S_IRUSR | S_IWUSR)
    }

    private static func generateSixDigitPin() -> String {
        var value: UInt32 = 0
        _ = SecRandomCopyBytes(kSecRandomDefault, MemoryLayout<UInt32>.size, &value)
        let pin = value % 1_000_000
        return String(format: "%06u", pin)
    }

    private static func generateHexToken(byteCount: Int) -> String {
        var bytes = [UInt8](repeating: 0, count: byteCount)
        _ = SecRandomCopyBytes(kSecRandomDefault, byteCount, &bytes)
        return bytes.map { String(format: "%02x", $0) }.joined()
    }

    private static func constantTimeEquals(_ lhs: String, _ rhs: String) -> Bool {
        let a = Array(lhs.utf8)
        let b = Array(rhs.utf8)
        guard a.count == b.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<a.count {
            diff |= (a[i] ^ b[i])
        }
        return diff == 0
    }
}

private extension String {
    var nilIfEmpty: String? {
        isEmpty ? nil : self
    }
}

public enum NetworkDiscovery {
    public struct HostAddresses: Equatable {
        public let lanIP: String
        public let tailscaleIP: String?
    }

    /// Detects active IPv4 addresses on LAN (en0/en1/bridge) and Tailscale CGNAT (100.64.0.0/10 on utun*).
    public static func detectAddresses() -> HostAddresses {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr else {
            return HostAddresses(lanIP: "127.0.0.1", tailscaleIP: nil)
        }
        defer { freeifaddrs(ifaddr) }

        var lanCandidates: [(name: String, ip: String)] = []
        var tailscaleIP: String?

        var ptr: UnsafeMutablePointer<ifaddrs>? = firstAddr
        while let current = ptr {
            let flags = Int32(current.pointee.ifa_flags)
            let isUp = (flags & IFF_UP) != 0 && (flags & IFF_LOOPBACK) == 0
            if isUp, let addr = current.pointee.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) {
                let name = String(cString: current.pointee.ifa_name)
                var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(addr, socklen_t(addr.pointee.sa_len), &hostname, socklen_t(hostname.count), nil, 0, NI_NUMERICHOST) == 0 {
                    let ip = String(cString: hostname)
                    if isTailscaleCGNAT(ip) {
                        tailscaleIP = ip
                    } else if !ip.hasPrefix("169.254.") {
                        lanCandidates.append((name, ip))
                    }
                }
            }
            ptr = current.pointee.ifa_next
        }

        let preferredLan = lanCandidates.first(where: { $0.name == "en0" })?.ip
            ?? lanCandidates.first(where: { $0.name.hasPrefix("en") })?.ip
            ?? lanCandidates.first?.ip
            ?? "127.0.0.1"

        return HostAddresses(lanIP: preferredLan, tailscaleIP: tailscaleIP)
    }

    /// Tailscale uses Carrier-Grade NAT block 100.64.0.0/10 (100.64.0.0 - 100.127.255.255).
    public static func isTailscaleCGNAT(_ ip: String) -> Bool {
        let parts = ip.split(separator: ".").compactMap { Int($0) }
        guard parts.count == 4 else { return false }
        return parts[0] == 100 && (parts[1] >= 64 && parts[1] <= 127)
    }

    public static func makePairingQRImage(payload: QRPairingPayload, scale: CGFloat = 7.0) -> CGImage? {
        guard let jsonData = try? JSONEncoder().encode(payload),
              let filter = CIFilter(name: "CIQRCodeGenerator") else {
            return nil
        }
        filter.setValue(jsonData, forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        guard let output = filter.outputImage else { return nil }

        if let baseCG = output.cgImage {
            let s = max(1, Int(scale))
            let width = baseCG.width * s
            let height = baseCG.height * s
            let colorSpace = CGColorSpaceCreateDeviceRGB()
            if let ctx = CGContext(
                data: nil,
                width: width,
                height: height,
                bitsPerComponent: 8,
                bytesPerRow: 0,
                space: colorSpace,
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) {
                ctx.interpolationQuality = .none
                ctx.draw(baseCG, in: CGRect(x: 0, y: 0, width: width, height: height))
                if let scaledCG = ctx.makeImage() {
                    return scaledCG
                }
            }
            return baseCG
        }

        let scaled = output.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let context = CIContext(options: [.useSoftwareRenderer: true])
        return context.createCGImage(scaled, from: scaled.extent)
    }
}
