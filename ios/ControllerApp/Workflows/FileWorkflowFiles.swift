import ControllerKit
import Foundation

/// One JSON file per workflow in the app's private Application Support folder, excluded from backups (docs/NATIVE-APPS-SPEC.md 4.11). The library
/// above it validates every file it reads, so a file edited on disk is either still a valid workflow or nothing. Not compiled locally; verified
/// only by the macOS workflow.
final class FileWorkflowFiles: WorkflowFiles, @unchecked Sendable {
    static let shared = FileWorkflowFiles()
    private let dir: URL
    private let lock = NSLock()

    init(directory: URL? = nil) {
        let base = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("workflows", isDirectory: true)
        dir = base
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUnlessOpen])
        var v = URLResourceValues(); v.isExcludedFromBackup = true
        var u = base; try? u.setResourceValues(v)
    }

    private func url(_ id: String) -> URL? {
        // the library only asks for ids of the form [a-z0-9-]{1,40}; anything else is not a file name here
        guard id.range(of: "^[a-z0-9-]{1,40}$", options: .regularExpression) != nil else { return nil }
        return dir.appendingPathComponent(id + ".json")
    }

    func names() -> [String] {
        lock.lock(); defer { lock.unlock() }
        let all = (try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []
        return all.filter { $0.hasSuffix(".json") }.map { String($0.dropLast(5)) }.sorted()
    }
    func read(_ id: String) -> String? {
        lock.lock(); defer { lock.unlock() }
        guard let u = url(id), let d = try? Data(contentsOf: u), d.count <= WorkflowLimits.maxFileBytes else { return nil }
        return String(data: d, encoding: .utf8)
    }
    func write(_ id: String, _ text: String) {
        lock.lock(); defer { lock.unlock() }
        guard let u = url(id) else { return }
        try? Data(text.utf8).write(to: u, options: [.atomic, .completeFileProtectionUnlessOpen])
    }
    func remove(_ id: String) {
        lock.lock(); defer { lock.unlock() }
        if let u = url(id) { try? FileManager.default.removeItem(at: u) }
    }
}
