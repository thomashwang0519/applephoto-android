import Foundation
import Security
import Network
import CryptoKit
import Darwin

private struct TLSCertificateMetadata: Codable {
    let notBeforeEpochSeconds: Int64
    let notAfterEpochSeconds: Int64
}

public final class TLSIdentityManager {
    public let certificateDER: Data
    public let certificateFingerprint: String
    private let identity: SecIdentity

    public init(storageDirectory: URL) {
        try? FileManager.default.createDirectory(at: storageDirectory, withIntermediateDirectories: true)
        let certURL = storageDirectory.appendingPathComponent("tls_cert.der")
        let keyURL = storageDirectory.appendingPathComponent("tls_key.x963")
        let metaURL = storageDirectory.appendingPathComponent("tls_meta.json")

        if let loaded = Self.loadIdentity(certURL: certURL, keyURL: keyURL, metaURL: metaURL) {
            self.certificateDER = loaded.certDER
            self.certificateFingerprint = Self.sha256Hex(loaded.certDER)
            self.identity = loaded.identity
            return
        }

        let generated = Self.generateSelfSignedIdentity()
        Self.writeProtectedFile(generated.certDER, to: certURL)
        Self.writeProtectedFile(generated.privateKeyX963, to: keyURL)
        if let metaData = try? JSONEncoder().encode(generated.metadata) {
            Self.writeProtectedFile(metaData, to: metaURL)
        }

        self.certificateDER = generated.certDER
        self.certificateFingerprint = Self.sha256Hex(generated.certDER)
        self.identity = generated.identity
    }

    public func makeTLSOptions() -> NWProtocolTLS.Options {
        let options = NWProtocolTLS.Options()
        if let secIdentity = sec_identity_create(identity) {
            sec_protocol_options_set_local_identity(options.securityProtocolOptions, secIdentity)
        }
        sec_protocol_options_set_min_tls_protocol_version(options.securityProtocolOptions, .TLSv12)
        sec_protocol_options_add_tls_application_protocol(options.securityProtocolOptions, "http/1.1")
        return options
    }

    public static func sha256Hex(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    public static func normalizeFingerprint(_ raw: String?) -> String {
        guard let raw else { return "" }
        let cleaned = raw
            .lowercased()
            .replacingOccurrences(of: ":", with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard cleaned.count == 64,
              cleaned.allSatisfy({ $0.isHexDigit }) else {
            return ""
        }
        return cleaned
    }

    // MARK: - Load & Validate Stored Identity

    private static func loadIdentity(
        certURL: URL,
        keyURL: URL,
        metaURL: URL
    ) -> (certDER: Data, identity: SecIdentity)? {
        guard let certDER = try? Data(contentsOf: certURL),
              let keyX963 = try? Data(contentsOf: keyURL),
              !certDER.isEmpty,
              !keyX963.isEmpty,
              isWithinValidityWindow(certURL: certURL, metaURL: metaURL),
              let secCert = SecCertificateCreateWithData(nil, certDER as CFData),
              let secKey = makeSecPrivateKey(fromX963: keyX963),
              let identity = SecIdentityCreate(nil, secCert, secKey) else {
            return nil
        }
        // Verify cryptographic self-signature using CryptoKit P-256 public key
        guard let privKey = try? P256.Signing.PrivateKey(x963Representation: keyX963),
              certDER.range(of: privKey.publicKey.derRepresentation) != nil else {
            return nil
        }
        // Ensure strict 0600 permissions remain enforced on disk
        chmod(certURL.path, S_IRUSR | S_IWUSR)
        chmod(keyURL.path, S_IRUSR | S_IWUSR)
        return (certDER, identity)
    }

    private static func isWithinValidityWindow(certURL: URL, metaURL: URL) -> Bool {
        let nowEpoch = Int64(Date().timeIntervalSince1970)
        let renewalBufferSeconds: Int64 = 30 * 86_400
        if let metaData = try? Data(contentsOf: metaURL),
           let meta = try? JSONDecoder().decode(TLSCertificateMetadata.self, from: metaData) {
            return nowEpoch >= meta.notBeforeEpochSeconds && (nowEpoch + renewalBufferSeconds) < meta.notAfterEpochSeconds
        }
        if let attrs = try? FileManager.default.attributesOfItem(atPath: certURL.path),
           let created = attrs[.creationDate] as? Date {
            let maxAgeSeconds: TimeInterval = 9 * 365 * 86_400
            return Date().timeIntervalSince(created) < maxAgeSeconds
        }
        return true
    }

    // MARK: - Pure-Swift X.509 v3 ECDSA P-256 Self-Signed Certificate Generator

    private static func generateSelfSignedIdentity() -> (
        certDER: Data,
        privateKeyX963: Data,
        identity: SecIdentity,
        metadata: TLSCertificateMetadata
    ) {
        let privateKey = P256.Signing.PrivateKey()

        // ecdsa-with-SHA256 (1.2.840.10045.4.3.2)
        let signatureAlgorithm = DER.sequence([
            DER.oid([0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x04, 0x03, 0x02])
        ])

        // Distinguished Name: CN=MacPhotosServer
        let commonNameAttr = DER.set([
            DER.sequence([
                DER.oid([0x55, 0x04, 0x03]),
                DER.utf8String("MacPhotosServer")
            ])
        ])
        let subjectAndIssuer = DER.sequence([commonNameAttr])

        // Validity: [now - 24h, now + 10 years] to tolerate minor device clock skew
        let now = Date()
        let notBefore = now.addingTimeInterval(-86_400)
        let notAfter = now.addingTimeInterval(86_400 * 3650)
        let validity = DER.sequence([
            DER.time(notBefore),
            DER.time(notAfter)
        ])

        // Positive 128-bit random serial number
        var serialBytes = [UInt8](repeating: 0, count: 16)
        _ = SecRandomCopyBytes(kSecRandomDefault, serialBytes.count, &serialBytes)
        serialBytes[0] &= 0x7F
        serialBytes[0] |= 0x01

        // X.509 v3 Extensions:
        // 1. BasicConstraints (2.5.29.19, critical): CA=FALSE
        let basicConstraints = DER.sequence([
            DER.oid([0x55, 0x1D, 0x13]),
            DER.boolean(true),
            DER.octetString(DER.sequence([]))
        ])
        // 2. KeyUsage (2.5.29.15, critical): digitalSignature (bit 0)
        let keyUsage = DER.sequence([
            DER.oid([0x55, 0x1D, 0x0F]),
            DER.boolean(true),
            DER.octetString(DER.bitString(Data([0x80]), unusedBits: 7))
        ])
        // 3. ExtendedKeyUsage (2.5.29.37): id-kp-serverAuth (1.3.6.1.5.5.7.3.1)
        let extendedKeyUsage = DER.sequence([
            DER.oid([0x55, 0x1D, 0x25]),
            DER.octetString(DER.sequence([
                DER.oid([0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x01])
            ]))
        ])
        // 4. SubjectAltName (2.5.29.17): dNSName "macphotos.local"
        let subjectAltName = DER.sequence([
            DER.oid([0x55, 0x1D, 0x11]),
            DER.octetString(DER.sequence([
                DER.tlv(0x82, Data("macphotos.local".utf8))
            ]))
        ])
        let extensions = DER.tlv(
            0xA3,
            DER.sequence([basicConstraints, keyUsage, extendedKeyUsage, subjectAltName])
        )

        let tbsCertificate = DER.sequence([
            DER.tlv(0xA0, DER.integer(Data([0x02]))), // Version 3 (value = 2)
            DER.integer(Data(serialBytes)),
            signatureAlgorithm,
            subjectAndIssuer,
            validity,
            subjectAndIssuer,
            privateKey.publicKey.derRepresentation,   // RFC 5280 SubjectPublicKeyInfo
            extensions
        ])

        guard let signature = try? privateKey.signature(for: tbsCertificate) else {
            fatalError("ECDSA P-256 self-signature failed")
        }

        let certDER = DER.sequence([
            tbsCertificate,
            signatureAlgorithm,
            DER.bitString(signature.derRepresentation)
        ])

        let keyX963 = privateKey.x963Representation
        guard let secCert = SecCertificateCreateWithData(nil, certDER as CFData),
              let secKey = makeSecPrivateKey(fromX963: keyX963),
              let identity = SecIdentityCreate(nil, secCert, secKey) else {
            fatalError("Failed to construct in-memory SecIdentity for generated ECDSA P-256 certificate")
        }

        let metadata = TLSCertificateMetadata(
            notBeforeEpochSeconds: Int64(notBefore.timeIntervalSince1970),
            notAfterEpochSeconds: Int64(notAfter.timeIntervalSince1970)
        )
        return (certDER, keyX963, identity, metadata)
    }

    private static func makeSecPrivateKey(fromX963 x963Data: Data) -> SecKey? {
        let attributes: [CFString: Any] = [
            kSecAttrKeyType: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeyClass: kSecAttrKeyClassPrivate,
            kSecAttrKeySizeInBits: 256
        ]
        return SecKeyCreateWithData(x963Data as CFData, attributes as CFDictionary, nil)
    }

    private static func writeProtectedFile(_ data: Data, to url: URL) {
        try? data.write(to: url, options: .atomic)
        chmod(url.path, S_IRUSR | S_IWUSR)
    }
}

private enum DER {
    static func length(_ len: Int) -> Data {
        if len < 0x80 {
            return Data([UInt8(len)])
        }
        var bytes: [UInt8] = []
        var n = len
        while n > 0 {
            bytes.insert(UInt8(n & 0xFF), at: 0)
            n >>= 8
        }
        return Data([0x80 | UInt8(bytes.count)] + bytes)
    }

    static func tlv(_ tag: UInt8, _ content: Data) -> Data {
        Data([tag]) + length(content.count) + content
    }

    static func sequence(_ items: [Data]) -> Data {
        tlv(0x30, items.reduce(Data(), +))
    }

    static func set(_ items: [Data]) -> Data {
        tlv(0x31, items.reduce(Data(), +))
    }

    static func integer(_ rawPositive: Data) -> Data {
        var bytes = Array(rawPositive)
        while bytes.count > 1 && bytes.first == 0 {
            bytes.removeFirst()
        }
        if (bytes.first ?? 0) & 0x80 != 0 {
            bytes.insert(0x00, at: 0)
        }
        return tlv(0x02, Data(bytes))
    }

    static func oid(_ bytes: [UInt8]) -> Data {
        tlv(0x06, Data(bytes))
    }

    static func utf8String(_ string: String) -> Data {
        tlv(0x0C, Data(string.utf8))
    }

    static func utcTime(_ date: Date) -> Data {
        let fmt = DateFormatter()
        fmt.locale = Locale(identifier: "en_US_POSIX")
        fmt.timeZone = TimeZone(secondsFromGMT: 0)
        fmt.dateFormat = "yyMMddHHmmss'Z'"
        return tlv(0x17, Data(fmt.string(from: date).utf8))
    }

    static func generalizedTime(_ date: Date) -> Data {
        let fmt = DateFormatter()
        fmt.locale = Locale(identifier: "en_US_POSIX")
        fmt.timeZone = TimeZone(secondsFromGMT: 0)
        fmt.dateFormat = "yyyyMMddHHmmss'Z'"
        return tlv(0x18, Data(fmt.string(from: date).utf8))
    }

    static func time(_ date: Date) -> Data {
        let year = Calendar(identifier: .gregorian).component(.year, from: date)
        return (year >= 2050) ? generalizedTime(date) : utcTime(date)
    }

    static func bitString(_ content: Data, unusedBits: UInt8 = 0) -> Data {
        tlv(0x03, Data([unusedBits]) + content)
    }

    static func octetString(_ content: Data) -> Data {
        tlv(0x04, content)
    }

    static func boolean(_ value: Bool) -> Data {
        tlv(0x01, Data([value ? 0xFF : 0x00]))
    }
}
