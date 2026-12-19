import Foundation

// The frame store in the App Group (docs/NATIVE-APPS-SPEC.md 8.5): at most 3 JPEGs, a small state file, one crop. The
// extension writes; the app reads. Every file operation goes through `FileSystem`, so the logic runs on Linux with an
// in-memory one; the app and the extension use a `FileManager` one (with file protection `completeUnlessOpen`).

public protocol FileSystem: Sendable {
    func createDirectory(_ path: String) throws
    /// Writes the whole file atomically (readers never see half a file).
    func write(_ data: Data, to path: String) throws
    func read(_ path: String) throws -> Data
    func remove(_ path: String) throws
    /// File names (not paths) in a directory; empty when it does not exist.
    func list(_ directory: String) -> [String]
    func exists(_ path: String) -> Bool
}

public struct FileSystemError: Error, Equatable, CustomStringConvertible {
    public let description: String
    public init(_ description: String) { self.description = description }
}

public final class InMemoryFileSystem: FileSystem, @unchecked Sendable {
    private let lock = NSLock()
    private var files: [String: Data] = [:]
    private var dirs: Set<String> = []
    /// Tests set these to make the next call of that kind fail.
    public var failWrites = false
    public private(set) var writeLog: [String] = []
    public init() {}

    public func createDirectory(_ path: String) throws { lock.lock(); dirs.insert(path); lock.unlock() }
    public func write(_ data: Data, to path: String) throws {
        lock.lock(); defer { lock.unlock() }
        if failWrites { throw FileSystemError("disk full") }
        files[path] = data; writeLog.append(path)
    }
    public func read(_ path: String) throws -> Data {
        lock.lock(); defer { lock.unlock() }
        guard let d = files[path] else { throw FileSystemError("no such file \(path)") }
        return d
    }
    public func remove(_ path: String) throws {
        lock.lock(); defer { lock.unlock() }
        files[path] = nil
        if dirs.contains(path) { dirs.remove(path); for k in files.keys where k.hasPrefix(path + "/") { files[k] = nil } }
    }
    public func list(_ directory: String) -> [String] {
        lock.lock(); defer { lock.unlock() }
        let p = directory + "/"
        return files.keys.filter { $0.hasPrefix(p) && !$0.dropFirst(p.count).contains("/") }.map { String($0.dropFirst(p.count)) }.sorted()
    }
    public func exists(_ path: String) -> Bool { lock.lock(); defer { lock.unlock() }; return files[path] != nil || dirs.contains(path) }
    public var allPaths: [String] { lock.lock(); defer { lock.unlock() }; return files.keys.sorted() }
}

/// `state.json`: what the app needs to know about the newest frame.
public struct FrameState: Codable, Equatable, Sendable {
    /// Counts up from 1 within one broadcast.
    public var seq: Int
    public var w: Int
    public var h: Int
    /// Milliseconds when the frame was written.
    public var t: Double
    /// Changes at the start of every broadcast, so `seq` restarting at 1 is never mistaken for an old frame.
    public var e: Int
}

public struct FrameStoreError: Error, Equatable, CustomStringConvertible {
    public let description: String
    public init(_ description: String) { self.description = description }
}

public final class FrameStore: @unchecked Sendable {
    public static let framesDirectory = "frames"
    public static let stateFile = "state.json"
    public static let cropFile = "crop.jpg"

    private let fs: FileSystem
    private let root: String
    private let clock: SessionClock
    private let keep: Int
    private let maxBytes: Int
    private let lock = NSLock()
    private var seq = 0
    private var epoch = 0

    public init(fileSystem: FileSystem, root: String, clock: SessionClock, keep: Int = ExtensionBudget.framesKept, maxBytes: Int = ExtensionBudget.maxJPEGBytes) {
        fs = fileSystem; self.root = root; self.clock = clock; self.keep = keep; self.maxBytes = maxBytes
    }

    private var framesDir: String { "\(root)/\(Self.framesDirectory)" }
    private var statePath: String { "\(root)/\(Self.stateFile)" }
    private func framePath(_ seq: Int) -> String { "\(framesDir)/\(String(format: "%08d", seq)).jpg" }

    /// Starts a broadcast (or the app): makes `frames/`, deletes everything left over, and picks a new epoch.
    public func prepare() throws {
        lock.lock(); defer { lock.unlock() }
        try fs.createDirectory(framesDir)
        removeEverything()
        seq = 0
        epoch = Int(clock.nowMs) & 0x7FFF_FFFF
    }

    /// Writes one frame, then the state that points at it, then deletes frames beyond the newest `keep`.
    @discardableResult
    public func append(jpeg: [UInt8], width: Int, height: Int) throws -> FrameState {
        guard jpeg.count >= 4, jpeg[0] == 0xFF, jpeg[1] == 0xD8 else { throw FrameStoreError("not a JPEG") }
        guard jpeg.count <= maxBytes else { throw FrameStoreError("frame is \(jpeg.count) bytes, over the \(maxBytes) limit") }
        guard width > 0, height > 0 else { throw FrameStoreError("frame has no size") }
        lock.lock(); defer { lock.unlock() }
        let next = seq + 1
        try fs.write(Data(jpeg), to: framePath(next))
        let state = FrameState(seq: next, w: width, h: height, t: clock.nowMs, e: epoch)
        try fs.write(try JSONEncoder().encode(state), to: statePath)
        seq = next
        prune(newest: next)
        return state
    }

    /// The state of the newest frame, or nil when there is none or the file is unreadable.
    public func latestState() -> FrameState? {
        guard let d = try? fs.read(statePath), let s = try? JSONDecoder().decode(FrameState.self, from: d), s.seq > 0 else { return nil }
        return s
    }

    public func frame(seq: Int) -> Frame? {
        guard let s = latestState(), let d = try? fs.read(framePath(seq)) else { return nil }
        // the size in state.json is only right for the newest frame; older frames are not sized, so only the newest is returned
        guard seq == s.seq else { return nil }
        return Frame(jpeg: Array(d), width: s.w, height: s.h)
    }

    public func latest() -> (state: FrameState, frame: Frame)? {
        guard let s = latestState(), let f = frame(seq: s.seq) else { return nil }
        return (s, f)
    }

    /// File names currently in `frames/`.
    public var frameFiles: [String] { fs.list(framesDir) }

    /// A small crop for the expanded Live Activity.
    public func writeCrop(jpeg: [UInt8]) throws {
        guard jpeg.count >= 4, jpeg[0] == 0xFF, jpeg[1] == 0xD8, jpeg.count <= 200_000 else { throw FrameStoreError("bad crop") }
        try fs.write(Data(jpeg), to: "\(root)/\(Self.cropFile)")
    }

    /// Deletes every frame, the state and the crop (broadcast finished, session ended, app start).
    public func deleteAll() {
        lock.lock(); defer { lock.unlock() }
        removeEverything()
        seq = 0
    }

    private func removeEverything() {
        for n in fs.list(framesDir) { try? fs.remove("\(framesDir)/\(n)") }
        try? fs.remove(statePath)
        try? fs.remove("\(root)/\(Self.cropFile)")
    }

    private func prune(newest: Int) {
        for n in fs.list(framesDir) {
            guard n.hasSuffix(".jpg"), let v = Int(n.dropLast(4)) else { try? fs.remove("\(framesDir)/\(n)"); continue }
            if v <= newest - keep { try? fs.remove("\(framesDir)/\(n)") }
        }
    }
}

/// Names of the Darwin notifications between the extension and the app. They carry no payload: the app reads `state.json`.
public enum DarwinNotice {
    public static func frame(group: String) -> String { "\(group).frame" }
    public static func ended(group: String) -> String { "\(group).ended" }
    public static func started(group: String) -> String { "\(group).started" }
    /// Posted by the app to ask the extension to end the broadcast (there is no other way to stop it from the app).
    public static func stop(group: String) -> String { "\(group).stop" }
    /// Posted by a Live Activity button, the Control Center control or an intent that ran outside the app: "the user pressed Stop".
    /// The app, if it is alive, ends its session on this. It is not `stop`, which only the extension listens to.
    public static func stopRequested(group: String) -> String { "\(group).stopRequested" }
}

public protocol Notifier: Sendable {
    func post(_ name: String)
}

public final class RecordingNotifier: Notifier, @unchecked Sendable {
    private let lock = NSLock()
    private var names: [String] = []
    public init() {}
    public func post(_ name: String) { lock.lock(); names.append(name); lock.unlock() }
    public var posted: [String] { lock.lock(); defer { lock.unlock() }; return names }
}
