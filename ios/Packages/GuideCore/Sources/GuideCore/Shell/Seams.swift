import Foundation

// The seams between GuideCore and the platform (docs/NATIVE-APPS-SPEC.md 12.2 I2 to I4). Every protocol here has a fake in
// this file, so view models and the session run on Linux. The app target holds the thin Apple-framework implementations
// (UserDefaults, Keychain, FileManager, URLSession, AVFoundation, Speech).

/// Small non-secret settings and records (consent, saved answers). `UserDefaults` in the app. Never holds a key.
public protocol KeyValueStore: AnyObject, Sendable {
    func data(forKey key: String) -> Data?
    func set(_ data: Data?, forKey key: String)
}

public final class InMemoryKeyValueStore: KeyValueStore, @unchecked Sendable {
    private let lock = NSLock()
    private var items: [String: Data] = [:]
    public init() {}
    public func data(forKey key: String) -> Data? { lock.lock(); defer { lock.unlock() }; return items[key] }
    public func set(_ data: Data?, forKey key: String) { lock.lock(); defer { lock.unlock() }; items[key] = data }
    public var keys: [String] { lock.lock(); defer { lock.unlock() }; return items.keys.sorted() }
}

public struct SecretStoreError: Error, Equatable, CustomStringConvertible {
    public let description: String
    public init(_ description: String) { self.description = description }
}

/// Where API keys live: the Keychain in the app (`kSecAttrAccessibleWhenUnlockedThisDeviceOnly`, never synced).
public protocol SecretStore: AnyObject, Sendable {
    func read(account: String) throws -> String?
    func write(_ secret: String, account: String) throws
    func delete(account: String) throws
}

public final class InMemorySecretStore: SecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var items: [String: String] = [:]
    /// Tests set this to make the next calls fail like a locked or missing Keychain.
    public var failure: SecretStoreError?
    public init() {}
    public func read(account: String) throws -> String? { lock.lock(); defer { lock.unlock() }; if let failure { throw failure }; return items[account] }
    public func write(_ secret: String, account: String) throws { lock.lock(); defer { lock.unlock() }; if let failure { throw failure }; items[account] = secret }
    public func delete(account: String) throws { lock.lock(); defer { lock.unlock() }; if let failure { throw failure }; items[account] = nil }
    public var accounts: [String] { lock.lock(); defer { lock.unlock() }; return items.keys.sorted() }
}

/// Milliseconds on a clock the tests can move. (Named `SessionClock` so it never collides with Swift's own `Clock`.)
public protocol SessionClock: Sendable {
    var nowMs: Double { get }
}

public struct SystemSessionClock: SessionClock {
    public init() {}
    /// Wall-clock time. `ProcessInfo.systemUptime` and `mach_absolute_time` are "required reason" APIs and are not used.
    public var nowMs: Double { (Date().timeIntervalSince1970 * 1000).rounded() }
}

public final class FakeClock: SessionClock, @unchecked Sendable {
    private let lock = NSLock()
    private var value: Double
    public init(_ start: Double = 0) { value = start }
    public var nowMs: Double { lock.lock(); defer { lock.unlock() }; return value }
    public func advance(_ ms: Double) { lock.lock(); value += ms; lock.unlock() }
    public func set(_ ms: Double) { lock.lock(); value = ms; lock.unlock() }
}
