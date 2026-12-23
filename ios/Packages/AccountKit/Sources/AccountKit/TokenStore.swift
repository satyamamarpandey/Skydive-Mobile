import Foundation

/// The three places the session keeps things (4.2). On the phone all three are Keychain items in the app's private group; the guide app's share
/// extension, the broadcast and the widgets never read them (they have no account code and are not in that group).
public enum TokenSlot: String, CaseIterable, Sendable {
    /// `{"rt": <refresh token>, "uid": <localId>}`
    case session
    /// The address and `emailVerified` for display, and the open existing-account notice. Never in the settings blob, so no export or diagnostic can carry it.
    case display
    /// The salt and the last 8 salted SHA-256 hashes of `localId` values this install has held (3.4 step 4).
    case seen
}

public protocol TokenStore: AnyObject, Sendable {
    func read(_ slot: TokenSlot) throws -> Data?
    func write(_ data: Data, _ slot: TokenSlot) throws
    func delete(_ slot: TokenSlot) throws
}

public struct TokenStoreError: Error, Equatable, Sendable { public let message: String; public init(_ m: String) { message = m } }

public final class InMemoryTokenStore: TokenStore, @unchecked Sendable {
    private let lock = NSLock()
    private var items: [TokenSlot: Data] = [:]
    public var failWrites = false
    public init() {}
    public func read(_ slot: TokenSlot) throws -> Data? { lock.lock(); defer { lock.unlock() }; return items[slot] }
    public func write(_ data: Data, _ slot: TokenSlot) throws {
        lock.lock(); defer { lock.unlock() }
        if failWrites { throw TokenStoreError("write failed") }
        items[slot] = data
    }
    public func delete(_ slot: TokenSlot) throws { lock.lock(); items[slot] = nil; lock.unlock() }
    /// Test access to the raw bytes.
    public func raw(_ slot: TokenSlot) -> Data? { lock.lock(); defer { lock.unlock() }; return items[slot] }
    public func setRaw(_ data: Data?, _ slot: TokenSlot) { lock.lock(); items[slot] = data; lock.unlock() }
}

struct SealedSession: Codable, Equatable { var rt: String; var uid: String }

struct DisplayRecord: Codable, Equatable {
    var email: String
    var emailVerified: Bool
    var providers: [String]
    var notice: ExistingAccountNotice?
}

/// The existing-account notice of 3.4 step 4 and 3.6: shown when a federated sign-in lands on an account this install has never held. It names the
/// creation date and every sign-in method the account has now, marks each one this device did not just use, and stays until the person answers. It is
/// a banner on the Account screen, never a toast.
public struct ExistingAccountNotice: Codable, Equatable, Sendable {
    public struct Method: Codable, Equatable, Sendable {
        public var providerId: String
        /// The method this device just used.
        public var usedHere: Bool
    }
    public var createdAtMs: Double?
    public var methods: [Method]
}

struct SeenAccounts: Codable, Equatable {
    var salt: String
    var hashes: [String]
}
