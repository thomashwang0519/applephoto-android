import Foundation
import SQLite3

/// Read-only helper for `.photoslibrary/database/Photos.sqlite` to extract AI scene classifications,
/// camera metadata, and place labels without ever mutating the database.
/// shortcut: reads standard macOS Photos.sqlite tables read-only; gracefully returns empty metadata if Full Disk Access is absent.
public final class SQLiteSceneReader {
    public struct ExtraMetadata {
        public var filename: String?
        public var fileSize: Int64?
        public var cameraMake: String?
        public var cameraModel: String?
        public var locationName: String?
        public var sceneLabels: [String] = []
    }

    private let libraryURL: URL?

    public init(libraryURL: URL? = nil) {
        self.libraryURL = libraryURL ?? Self.resolveSystemPhotoLibraryURL()
    }

    public static func resolveSystemPhotoLibraryURL() -> URL? {
        // Check user's Photos preferences plist for custom System Photo Library path first
        let home = FileManager.default.homeDirectoryForCurrentUser
        let prefsPlist = home.appendingPathComponent("Library/Containers/com.apple.Photos/Data/Library/Preferences/com.apple.Photos.plist")
        if let dict = NSDictionary(contentsOf: prefsPlist),
           let customPath = dict["IPXDefaultLibraryURLBookmark"] as? Data {
            var stale = false
            if let url = try? URL(resolvingBookmarkData: customPath, options: [.withoutUI], relativeTo: nil, bookmarkDataIsStale: &stale) {
                return url
            }
        }
        let defaultPath = home.appendingPathComponent("Pictures/Photos Library.photoslibrary")
        if FileManager.default.fileExists(atPath: defaultPath.path) {
            return defaultPath
        }
        return nil
    }

    /// Keyed by UUID prefix (e.g. `B84E8479-475C-4727-A4A4-B77AA9980897` from `UUID/L0/001`).
    public func loadExtraMetadataByUUID() -> [String: ExtraMetadata] {
        guard let libURL = libraryURL else { return [:] }
        let dbPath = libURL.appendingPathComponent("database/Photos.sqlite").path
        guard FileManager.default.isReadableFile(atPath: dbPath) else { return [:] }

        var db: OpaquePointer?
        let flags = SQLITE_OPEN_READONLY | SQLITE_OPEN_NOMUTEX
        // Use immutable=0 read-only URI so we never acquire write locks against photolibraryd
        guard sqlite3_open_v2(dbPath, &db, flags, nil) == SQLITE_OK, let db else {
            if let db { sqlite3_close(db) }
            return [:]
        }
        defer { sqlite3_close(db) }
        sqlite3_busy_timeout(db, 500)

        var result: [String: ExtraMetadata] = [:]

        // 1. Extended attributes (camera make/model, original filename/size & title if present)
        let attrCandidates = [
            """
            SELECT a.ZUUID, e.ZCAMERAMAKE, e.ZCAMERAMODEL, addattr.ZTITLE, addattr.ZORIGINALFILENAME, addattr.ZORIGINALFILESIZE
            FROM ZASSET a
            LEFT JOIN ZEXTENDEDATTRIBUTES e ON a.ZEXTENDEDATTRIBUTES = e.Z_PK
            LEFT JOIN ZADDITIONALASSETATTRIBUTES addattr ON a.ZADDITIONALATTRIBUTES = addattr.Z_PK
            WHERE a.ZTRASHEDSTATE = 0 AND a.ZHIDDEN = 0;
            """,
            """
            SELECT a.ZUUID, NULL, NULL, addattr.ZTITLE, addattr.ZORIGINALFILENAME, addattr.ZORIGINALFILESIZE
            FROM ZASSET a
            LEFT JOIN ZADDITIONALASSETATTRIBUTES addattr ON a.ZADDITIONALATTRIBUTES = addattr.Z_PK
            WHERE a.ZTRASHEDSTATE = 0;
            """,
            """
            SELECT a.ZUUID, NULL, NULL, addattr.ZTITLE, NULL, NULL
            FROM ZASSET a
            LEFT JOIN ZADDITIONALASSETATTRIBUTES addattr ON a.ZADDITIONALATTRIBUTES = addattr.Z_PK
            WHERE a.ZTRASHEDSTATE = 0;
            """
        ]

        for sql in attrCandidates {
            var stmt: OpaquePointer?
            if sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt {
                defer { sqlite3_finalize(stmt) }
                while sqlite3_step(stmt) == SQLITE_ROW {
                    guard let uuidC = sqlite3_column_text(stmt, 0) else { continue }
                    let uuid = String(cString: uuidC)
                    var meta = result[uuid] ?? ExtraMetadata()
                    if let makeC = sqlite3_column_text(stmt, 1) {
                        meta.cameraMake = String(cString: makeC)
                    }
                    if let modelC = sqlite3_column_text(stmt, 2) {
                        meta.cameraModel = String(cString: modelC)
                    }
                    if let titleC = sqlite3_column_text(stmt, 3) {
                        let t = String(cString: titleC).trimmingCharacters(in: .whitespacesAndNewlines)
                        if !t.isEmpty { meta.sceneLabels.append(t) }
                    }
                    if let fnameC = sqlite3_column_text(stmt, 4) {
                        let f = String(cString: fnameC).trimmingCharacters(in: .whitespacesAndNewlines)
                        if !f.isEmpty { meta.filename = f }
                    }
                    if sqlite3_column_type(stmt, 5) != SQLITE_NULL {
                        let sz = sqlite3_column_int64(stmt, 5)
                        if sz > 0 { meta.fileSize = sz }
                    }
                    result[uuid] = meta
                }
                break
            }
        }

        // 2. Search index tokens (PSI / ZSEARCHINDEX or keyword tables used by Apple Photos for AI scenes, places, categories)
        let searchSQLCandidates = [
            """
            SELECT a.ZUUID, k.ZTITLE
            FROM ZASSET a
            JOIN ZADDITIONALASSETATTRIBUTES aa ON a.ZADDITIONALATTRIBUTES = aa.Z_PK
            JOIN Z_1KEYWORDS ak ON ak.Z_1ASSETATTRIBUTES = aa.Z_PK
            JOIN ZKEYWORD k ON k.Z_PK = ak.Z_38KEYWORDS
            WHERE a.ZTRASHEDSTATE = 0;
            """
        ]
        for sql in searchSQLCandidates {
            var stmt: OpaquePointer?
            if sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt {
                defer { sqlite3_finalize(stmt) }
                while sqlite3_step(stmt) == SQLITE_ROW {
                    guard let uuidC = sqlite3_column_text(stmt, 0),
                          let kwC = sqlite3_column_text(stmt, 1) else { continue }
                    let uuid = String(cString: uuidC)
                    let kw = String(cString: kwC).trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !kw.isEmpty else { continue }
                    var meta = result[uuid] ?? ExtraMetadata()
                    if !meta.sceneLabels.contains(kw) {
                        meta.sceneLabels.append(kw)
                    }
                    result[uuid] = meta
                }
            }
        }

        // 3. Also inspect Photos search.psi sqlite index if available for scene/place text tokens
        let psiPath = libURL.appendingPathComponent("database/search/psi.sqlite").path
        if FileManager.default.isReadableFile(atPath: psiPath) {
            enrichFromPsiDatabase(psiPath: psiPath, into: &result)
        }

        return result
    }

    private func enrichFromPsiDatabase(psiPath: String, into result: inout [String: ExtraMetadata]) {
        var psiDb: OpaquePointer?
        guard sqlite3_open_v2(psiPath, &psiDb, SQLITE_OPEN_READONLY | SQLITE_OPEN_NOMUTEX, nil) == SQLITE_OK,
              let psiDb else {
            if let psiDb { sqlite3_close(psiDb) }
            return
        }
        defer { sqlite3_close(psiDb) }
        sqlite3_busy_timeout(psiDb, 300)

        // Apple Photos psi.sqlite stores human-readable place & AI scene strings in `groups` linked via `ga` to `assets`
        let sql = """
        SELECT printf('%016X-%016X', a.uuid_0, a.uuid_1), g.content_string, g.category
        FROM groups g
        JOIN ga ON ga.groupid = g.rowid
        JOIN assets a ON a.rowid = ga.assetid
        WHERE g.content_string IS NOT NULL AND length(g.content_string) > 1
        LIMIT 50000;
        """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(psiDb, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return }
        defer { sqlite3_finalize(stmt) }

        // Map existing UUIDs without hyphens for fast lookup if byte-order matches, or fallback gracefully
        var normalizedKeyMap: [String: String] = [:]
        for key in result.keys {
            normalizedKeyMap[key.replacingOccurrences(of: "-", with: "").uppercased()] = key
        }

        while sqlite3_step(stmt) == SQLITE_ROW {
            guard let textC = sqlite3_column_text(stmt, 1) else { continue }
            let label = String(cString: textC).trimmingCharacters(in: .whitespacesAndNewlines)
            guard !label.isEmpty else { continue }
            if let rawUuidC = sqlite3_column_text(stmt, 0) {
                let raw = String(cString: rawUuidC).replacingOccurrences(of: "-", with: "").uppercased()
                if let matchedUUID = normalizedKeyMap[raw] {
                    let category = sqlite3_column_int(stmt, 2)
                    var meta = result[matchedUUID] ?? ExtraMetadata()
                    // Place categories in Apple Photos PSI are typically 1-15, scene/keywords > 1000
                    if category > 0 && category <= 20 && meta.locationName == nil {
                        meta.locationName = label
                    } else if meta.sceneLabels.count < 12 && !meta.sceneLabels.contains(label) {
                        meta.sceneLabels.append(label)
                    }
                    result[matchedUUID] = meta
                }
            }
        }
    }
}
