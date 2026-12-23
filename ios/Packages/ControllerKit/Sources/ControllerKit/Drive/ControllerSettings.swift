import Foundation
import GuideCore
import GateKit

// The controller's own settings (docs/NATIVE-APPS-SPEC.md 6.3, 9.4): the apps the person declared and what each may do, the pay option, what
// the hardware tests found, and whether the disclosure was accepted. They are changed only by touches in Updraft's own screens: nothing in
// this file is reachable from a run, an intent, the Live Activity, a share or the model (D1 to D7, A14). Stored locally, never sent.

public struct ControllerSettings: Codable, Equatable, Sendable {
    public struct AppRecord: Codable, Equatable, Sendable {
        public var name: String
        public var headers: [String]
        public var sensitive: Bool
    }
    public var apps: [AppRecord] = []
    /// The permissions as `Permissions.json` writes them.
    public var permissions = ""
    /// "Allow with board button" (H6): pay and credential words are confirmed by the board's button instead of refused.
    public var allowPayWithBoardButton = false
    /// What the owner's hardware tests found (9.7 items 1 and 6). Both default to no.
    public var shiftVerified = false
    public var pasteboardVerified = false
    /// A finger can be told from the pointer in Updraft's own UI (9.7 item 7). Default no: the touch channel is then not offered.
    public var touchDistinguishable = false
    public var disclosureAccepted = false
    /// Spoken sentences are cut into clauses and the early ones run before the sentence ends (docs/REALTIME-VOICE-SPEC.md). Off: a sentence is
    /// one task at the end, as before. Changed only by a touch in Updraft's own screen.
    public var streamVoice = true
    /// `open` of a declared, enabled, non-sensitive app may run when its clause is complete, before the sentence ends (owner decision: on).
    public var earlyOpen = true
    public init() {}

    // A stored record from before these two settings has no key for them: decoding must keep everything else.
    private enum CodingKeys: String, CodingKey {
        case apps, permissions, allowPayWithBoardButton, shiftVerified, pasteboardVerified, touchDistinguishable, disclosureAccepted, streamVoice, earlyOpen
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        apps = try c.decodeIfPresent([AppRecord].self, forKey: .apps) ?? []
        permissions = try c.decodeIfPresent(String.self, forKey: .permissions) ?? ""
        allowPayWithBoardButton = try c.decodeIfPresent(Bool.self, forKey: .allowPayWithBoardButton) ?? false
        shiftVerified = try c.decodeIfPresent(Bool.self, forKey: .shiftVerified) ?? false
        pasteboardVerified = try c.decodeIfPresent(Bool.self, forKey: .pasteboardVerified) ?? false
        touchDistinguishable = try c.decodeIfPresent(Bool.self, forKey: .touchDistinguishable) ?? false
        disclosureAccepted = try c.decodeIfPresent(Bool.self, forKey: .disclosureAccepted) ?? false
        streamVoice = try c.decodeIfPresent(Bool.self, forKey: .streamVoice) ?? true
        earlyOpen = try c.decodeIfPresent(Bool.self, forKey: .earlyOpen) ?? true
    }
}

public final class ControllerSettingsStore: @unchecked Sendable {
    public static let storageKey = "updraft.controller.settings.v1"
    private let store: KeyValueStore
    private let lock = NSLock()
    private var value: ControllerSettings

    public init(store: KeyValueStore) {
        self.store = store
        value = store.data(forKey: Self.storageKey).flatMap { try? JSONDecoder().decode(ControllerSettings.self, from: $0) } ?? ControllerSettings()
    }

    public var settings: ControllerSettings { lock.lock(); defer { lock.unlock() }; return value }

    public var registry: DeclaredRegistry {
        var r = DeclaredRegistry()
        for a in settings.apps { r = r.declaring(a.name, headers: Array(a.headers.dropFirst()), markSensitive: a.sensitive).0 }
        return r
    }

    private var policy: DeclaredPolicy { DeclaredPolicy(registry: registry) }

    /// The permissions, cleaned against the declared apps on every read (an app that is gone has no grant; an unreadable record means none).
    public var permissions: Permissions {
        let raw = settings.permissions.isEmpty ? nil : (try? JSONParser.parse(settings.permissions))
        return policy.normalize(raw)
    }

    /// What the gate reads for the ask level and the pay option. The ask level is *Every action*, always, until the owner's numbers exist.
    public var deviceSettings: DeviceSettings { DeviceSettings(askLevel: .everyAction, whenItMattersUnlocked: false, allowPayWithBoardButton: settings.allowPayWithBoardButton) }

    public var hidProfile: HidProfile { HidProfile(shiftVerified: settings.shiftVerified, pasteboardVerified: settings.pasteboardVerified) }

    private func save(_ s: ControllerSettings) {
        lock.lock(); value = s; lock.unlock()
        store.set(try? JSONEncoder().encode(s), forKey: Self.storageKey)
    }

    private func savePermissions(_ p: Permissions) { var s = settings; s.permissions = p.json.serialized(); save(s) }

    /// Declares an app by the name the person gave. Returns what happened; a protected name (Settings, Wallet ...) is refused.
    @discardableResult
    public func declare(_ name: String, headers: [String] = [], sensitive: Bool = false) -> DeclareResult {
        let (r, res) = registry.declaring(name, headers: headers, markSensitive: sensitive)
        guard case .added(let app) = res else { return res }
        var s = settings
        s.apps.append(.init(name: app.name, headers: app.headers, sensitive: app.sensitive))
        _ = r
        save(s)
        return res
    }

    public func remove(_ id: String) {
        guard let app = registry.app(id) else { return }
        var s = settings
        s.apps.removeAll { $0.name == app.name }
        save(s)
        savePermissions(permissions)
    }

    /// A sensitive app needs the device credential (`credentialOk`), asked by the screen.
    public func setApp(_ id: String, enabled: Bool, credentialOk: Bool = false) { savePermissions(policy.setApp(permissions, id, enabled: enabled, credentialOk: credentialOk)) }

    public func setCap(_ id: String, _ cap: Cap, _ on: Bool, credentialOk: Bool = false) { savePermissions(policy.setCap(permissions, id, cap, on, credentialOk: credentialOk)) }

    /// "Revoke all": every app and capability off, the pay option off, the disclosure kept.
    public func revokeAll() {
        var s = settings
        s.allowPayWithBoardButton = false
        save(s)
        savePermissions(policy.revokeAll(permissions))
    }

    public func update(_ change: (inout ControllerSettings) -> Void) { var s = settings; change(&s); save(s) }
}
