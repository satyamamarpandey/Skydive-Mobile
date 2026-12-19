import Foundation
import GuideCore

/// `FileSystem` over `FileManager`, for the App Group container. Files are written atomically with data protection
/// `completeUnlessOpen` and the `frames` folder is excluded from backups: the extension can create a frame while the phone is locked; the app can read it once it is open.
/// Not compiled locally; verified only by the macOS workflow (see ios/VERIFY-ON-MAC.md).
struct FileManagerFileSystem: FileSystem {
    func createDirectory(_ path: String) throws {
        try FileManager.default.createDirectory(atPath: path, withIntermediateDirectories: true,
                                                attributes: [.protectionKey: FileProtectionType.completeUnlessOpen])
        // Screen pictures never belong in an iCloud or computer backup, not even the three that exist while a broadcast runs.
        var url = URL(fileURLWithPath: path, isDirectory: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? url.setResourceValues(values)
    }

    func write(_ data: Data, to path: String) throws {
        try data.write(to: URL(fileURLWithPath: path), options: [.atomic, .completeFileProtectionUnlessOpen])
    }

    func read(_ path: String) throws -> Data {
        try Data(contentsOf: URL(fileURLWithPath: path))
    }

    func remove(_ path: String) throws {
        do { try FileManager.default.removeItem(atPath: path) }
        catch let e as NSError where e.domain == NSCocoaErrorDomain && e.code == NSFileNoSuchFileError { /* already gone */ }
    }

    func list(_ directory: String) -> [String] {
        ((try? FileManager.default.contentsOfDirectory(atPath: directory)) ?? []).sorted()
    }

    func exists(_ path: String) -> Bool { FileManager.default.fileExists(atPath: path) }
}
