import Foundation

/// Consent per host (docs/NATIVE-APPS-SPEC.md 8.5, I2): a picture or a question leaves the iPhone only for a host the
/// user allowed by name. The demo provider sends nothing and needs no consent. A "server on this device" does need it: on an
/// iPhone `localhost` is not the user's own machine but whichever app is listening on that port, so the user is asked once per
/// host and port, and asked again when the port changes.
public struct ConsentRecord: Codable, Equatable, Sendable {
    public var host: String
    public var version: Int
    public var grantedAtMs: Double
}

/// The read side of the ledger. Intents, the Live Activity buttons and the Control Center control get only this: they can ask
/// whether a host is allowed and can never allow one (docs/NATIVE-APPS-SPEC.md 8.4: no intent changes consent).
public protocol ConsentReading: AnyObject, Sendable {
    func isGranted(host: String) -> Bool
    func mayContact(provider: String, baseUrl: String) -> Bool
}

public final class ConsentLedger: @unchecked Sendable, ConsentReading {
    /// Raise this when the consent text changes in a way that needs the user to agree again; older records stop counting.
    public static let currentVersion = 1
    public static let storageKey = "updraft.consent.v1"
    private let store: KeyValueStore
    private let clock: SessionClock
    private let lock = NSLock()
    private var records: [String: ConsentRecord]

    public init(store: KeyValueStore, clock: SessionClock = SystemSessionClock()) {
        self.store = store; self.clock = clock
        if let d = store.data(forKey: Self.storageKey), let list = try? JSONDecoder().decode([ConsentRecord].self, from: d) {
            records = Dictionary(list.map { (Self.key($0.host), $0) }, uniquingKeysWith: { a, _ in a })
        } else { records = [:] }
    }

    private static func key(_ host: String) -> String { host.lowercased() }

    /// The host a request of this provider would reach, or nil when it needs no consent (only the demo, which sends nothing).
    public static func consentHost(provider: String, baseUrl: String) -> String? {
        guard let p = Providers.table[provider], provider != "demo", !p.builtin else { return nil }
        let h = Providers.providerHost(provider, baseUrl)
        return h.isEmpty ? nil : h
    }

    public func isGranted(host: String) -> Bool {
        lock.lock(); defer { lock.unlock() }
        guard let r = records[Self.key(host)] else { return false }
        return r.version >= Self.currentVersion
    }

    /// True when a frame or a question may be sent with this configuration right now.
    public func mayContact(provider: String, baseUrl: String) -> Bool {
        guard let host = Self.consentHost(provider: provider, baseUrl: baseUrl) else { return true }
        return isGranted(host: host)
    }

    public func grant(host: String) {
        let h = jsTrim(host)
        if h.isEmpty { return }
        lock.lock(); defer { lock.unlock() }
        records[Self.key(h)] = ConsentRecord(host: h, version: Self.currentVersion, grantedAtMs: clock.nowMs)
        save()
    }

    public func revoke(host: String) {
        lock.lock(); defer { lock.unlock() }
        records[Self.key(host)] = nil
        save()
    }

    public func revokeAll() {
        lock.lock(); defer { lock.unlock() }
        records = [:]
        save()
    }

    /// The hosts currently allowed, sorted.
    public var grantedHosts: [String] {
        lock.lock(); defer { lock.unlock() }
        return records.values.filter { $0.version >= Self.currentVersion }.map(\.host).sorted()
    }

    private func save() {
        let list = records.values.sorted { $0.host < $1.host }
        store.set(list.isEmpty ? nil : try? JSONEncoder().encode(list), forKey: Self.storageKey)
    }
}
