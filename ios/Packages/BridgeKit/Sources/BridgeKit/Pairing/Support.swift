// What the pairing flow and the link controller need from the platform, as protocols. The app supplies the Keychain store
// (ios/Controller/Bridge/KeychainBoardSecretStore.swift) and the system random source; the tests supply fakes.

public protocol BoardSecretStore: AnyObject {
    /// The 32-byte pairing secret, or nil when this phone is not paired with a board.
    func loadSecret() throws -> [UInt8]?
    func saveSecret(_ secret: [UInt8]) throws
    func deleteSecret() throws
}

public protocol SecureRandomSource: AnyObject {
    /// `count` cryptographically secure random bytes; nil when the system could not provide them (the caller then refuses to go on).
    func randomBytes(count: Int) -> [UInt8]?
}

/// `SystemRandomNumberGenerator` is the operating system's secure generator on Apple platforms and on Linux.
public final class SystemRandomSource: SecureRandomSource {
    public init() {}
    public func randomBytes(count: Int) -> [UInt8]? {
        var g = SystemRandomNumberGenerator()
        return (0..<count).map { _ in UInt8.random(in: 0...255, using: &g) }
    }
}

public final class InMemorySecretStore: BoardSecretStore {
    public private(set) var secret: [UInt8]?
    public var failSaves = false
    public init(secret: [UInt8]? = nil) { self.secret = secret }
    public struct StoreError: Error, Equatable {}
    public func loadSecret() throws -> [UInt8]? { secret }
    public func saveSecret(_ s: [UInt8]) throws { if failSaves { throw StoreError() }; secret = s }
    public func deleteSecret() throws { secret = nil }
}
