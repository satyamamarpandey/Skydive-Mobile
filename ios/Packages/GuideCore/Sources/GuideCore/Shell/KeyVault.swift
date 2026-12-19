import Foundation

/// API keys, one per provider, in a `SecretStore` (the Keychain in the app). A key is never put in settings, in the App
/// Group, in a log or in a message: `Providers.redact` is applied to anything that could carry one.
public struct KeyVault: Sendable {
    public enum Failure: Error, Equatable, CustomStringConvertible {
        case empty
        case invalid
        case store(String)
        public var description: String {
            switch self { case .empty: return "empty key"; case .invalid: return "invalid key"; case .store(let m): return "key store: \(m)" }
        }
    }

    public static let maxLength = 512
    private let store: SecretStore
    public init(store: SecretStore) { self.store = store }

    static func account(_ provider: String) -> String { "provider.\(provider)" }

    /// Trims and checks a key as typed or pasted. A key has no spaces or control characters inside and is at most 512 characters.
    public static func normalize(_ raw: String) throws -> String {
        let k = jsTrim(raw)
        if k.isEmpty { throw Failure.empty }
        if k.utf16.count > maxLength { throw Failure.invalid }
        for u in k.unicodeScalars where u.value <= 0x20 || (u.value >= 0x7F && u.value <= 0x9F) || u.value == 0x2028 || u.value == 0x2029 { throw Failure.invalid }
        return k
    }

    public func key(for provider: String) -> String? {
        guard let s = try? store.read(account: Self.account(provider)), !s.isEmpty else { return nil }
        return s
    }

    public func hasKey(for provider: String) -> Bool { key(for: provider) != nil }

    public func save(_ raw: String, for provider: String) throws {
        let k = try Self.normalize(raw)
        do { try store.write(k, account: Self.account(provider)) } catch { throw Failure.store(Providers.redact("\(error)", k)) }
    }

    public func forget(provider: String) throws {
        do { try store.delete(account: Self.account(provider)) } catch { throw Failure.store("\(error)") }
    }

    /// Forgets the key of every offered provider. Stops at the first Keychain failure.
    public func forgetAll() throws {
        for p in Providers.offered { try forget(provider: p) }
    }
}
