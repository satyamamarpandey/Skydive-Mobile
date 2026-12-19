import Foundation
import GuideCore

/// An app the user enabled by name (docs/NATIVE-APPS-SPEC.md 9.4: "App identity is declared, not verified"). iOS tells no app which app
/// is in front, so the controller only knows the apps the person named, and what their screens say.
public struct DeclaredApp: Equatable, Sendable {
    /// A short id from the name (`PracticeRegistry.slug`), unique in a registry.
    public let id: String
    public let name: String
    /// Text that, when OCR reads it on screen, supports the belief that this app is in front: its name and any known header.
    public let headers: [String]
    /// A bank, a payment app, a password manager or an authenticator, or marked by the person.
    public let sensitive: Bool
}

public enum DeclareResult: Equatable, Sendable {
    case added(DeclaredApp)
    /// Settings, Wallet, the App Store, Updraft itself and the like: no one can enable them (spec 6.2, protected).
    case refusedProtected
    case refusedInvalid
    case refusedFull
    case alreadyDeclared(DeclaredApp)
}

/// The apps the person declared, as an `AppRegistry` for the ported gate. Every declared app offers every capability. A name that was
/// not declared resolves to nothing, so a model cannot make the controller open or enter an app the person did not name.
public struct DeclaredRegistry: AppRegistry {
    public static let maxApps = 60
    public private(set) var apps: [DeclaredApp]
    private let screens: SensitiveScreens

    public init(apps: [DeclaredApp] = [], screens: SensitiveScreens = .shared) {
        self.apps = apps
        self.screens = screens
    }

    public var ids: [String] { apps.map(\.id) }
    public func app(_ id: String) -> DeclaredApp? { apps.first { $0.id == id } }

    /// Declares an app by name. The name is cleaned like any app name from another process (no control, hidden or direction characters,
    /// 40 characters at most). Returns the new registry and what happened.
    public func declaring(_ rawName: String, headers: [String] = [], markSensitive: Bool = false) -> (DeclaredRegistry, DeclareResult) {
        let name = cleanAppName(rawName)
        if name.isEmpty { return (self, .refusedInvalid) }
        if screens.isProtectedAppName(name) { return (self, .refusedProtected) }
        if let e = apps.first(where: { JS.same(MatchText.fold($0.name), MatchText.fold(name)) }) { return (self, .alreadyDeclared(e)) }
        if apps.count >= Self.maxApps { return (self, .refusedFull) }
        var id = PracticeRegistry.slug(name)
        if ids.contains(id) || id == homeApp {
            var i = 2
            let stem = String(id.prefix(36))
            while ids.contains("\(stem)-\(i)") { i += 1 }
            id = "\(stem)-\(i)"
        }
        let hs = ([name] + headers.map(cleanAppName)).filter { !$0.isEmpty }
        var seen: [String] = []
        for h in hs where !seen.contains(where: { JS.same($0, h) }) { seen.append(h) }
        let app = DeclaredApp(id: id, name: name, headers: seen, sensitive: markSensitive || screens.isSensitiveAppName(name))
        var r = self
        r.apps.append(app)
        return (r, .added(app))
    }

    public func removing(_ id: String) -> DeclaredRegistry { var r = self; r.apps.removeAll { $0.id == id }; return r }

    // MARK: AppRegistry

    /// By label (or id). Nil: the person did not declare such an app. `.home`: the launcher.
    public func resolveApp(_ name: String) -> AppRef? {
        let n = MatchText.fold(name)
        if n == "home" || n == "home screen" || n == "launcher" || n == "home-screen" { return .home }
        if n.isEmpty { return nil }
        let hits = apps.filter { JS.same(MatchText.fold($0.name), n) || $0.id == n }
        return hits.count == 1 ? .app(hits[0].id) : nil
    }

    public func offers(_ app: String, _ cap: Cap) -> Bool { app == homeApp || self.app(app) != nil }

    public func label(_ app: String) -> String { app == homeApp ? "Home" : (self.app(app)?.name ?? app) }

    public func category(_ app: String) -> AppCategory {
        if app == homeApp { return .normal }
        guard let a = self.app(app) else { return .protected } // an app that is not declared is never normal
        if screens.isProtectedAppName(a.name) { return .protected }
        return a.sensitive ? .sensitive : .normal
    }
}

/// The mutators of the Apps and permissions panel on iPhone (docs/ARCHITECTURE.md 5.2 D1 to D7), the counterpart of `PracticePolicy` for
/// declared apps. Pure: each function returns a new `Permissions` with `rev + 1`, or the same value when nothing changes. They are called
/// by the settings screens only: no run, intent, share, notification, workflow or model output reaches them.
public struct DeclaredPolicy: Sendable {
    public let registry: DeclaredRegistry
    public init(registry: DeclaredRegistry) { self.registry = registry }

    /// Switching an app on grants `read` and `act` (a sensitive app starts without `read`); switching it off clears every capability.
    public func defaultCaps(_ id: String) -> Set<Cap> { registry.category(id) == .sensitive ? [.act] : [.read, .act] }

    private func caps(_ on: Set<Cap>) -> OrderedMap<Bool> {
        var m = OrderedMap<Bool>()
        for c in Cap.allCases { m[c.rawValue] = on.contains(c) }
        return m
    }

    /// A clean state from anything. Total. Only declared, non-protected apps keep a grant; only known capabilities are kept; a capability
    /// is on only if the app is on (D3). Unknown keys are dropped.
    public func normalize(_ raw: JSONValue?) -> Permissions {
        guard let read = Permissions.read(raw) else { return Permissions() }
        var out = Permissions()
        out.rev = read.rev
        out.scannedAt = read.scannedAt.map { UTF16Text.prefix($0, 40) }
        for (id, g) in read.apps.pairs where registry.app(id) != nil && registry.category(id) != .protected {
            var c = OrderedMap<Bool>()
            for cap in Cap.allCases { c[cap.rawValue] = g.enabled && g.caps[cap.rawValue] == true }
            out.apps[id] = AppGrant(enabled: g.enabled, caps: c, isNew: g.isNew && !g.enabled)
        }
        out.device = read.device
        return out
    }

    /// D2 and D3. A protected or undeclared app is never enabled. A sensitive app needs the device credential (`credentialOk`).
    public func setApp(_ p: Permissions, _ id: String, enabled: Bool, credentialOk: Bool = false) -> Permissions {
        guard registry.app(id) != nil, registry.category(id) != .protected else { return p }
        if enabled && registry.category(id) == .sensitive && !credentialOk { return p }
        var q = p
        q.apps[id] = AppGrant(enabled: enabled, caps: caps(enabled ? defaultCaps(id) : []))
        q.rev = p.rev + 1
        return q
    }

    public func setCap(_ p: Permissions, _ id: String, _ cap: Cap, _ on: Bool, credentialOk: Bool = false) -> Permissions {
        guard p.appEnabled(id), registry.app(id) != nil, registry.category(id) != .protected else { return p }
        if on && cap == .read && registry.category(id) == .sensitive && !credentialOk { return p }
        guard var g = p.apps[id], (g.caps[cap.rawValue] == true) != on else { return p }
        g.caps[cap.rawValue] = on
        g.isNew = false
        var q = p
        q.apps[id] = g
        q.rev = p.rev + 1
        return q
    }

    /// "Revoke all": every app, every capability and every device switch off. Nothing is deleted from the list.
    public func revokeAll(_ p: Permissions) -> Permissions {
        var q = p
        for id in q.apps.keys { q.apps[id] = AppGrant(enabled: false, caps: caps([]), isNew: false) }
        q.device = DeviceSwitches(microphone: false, camera: false, liveCamera: false, screenCapture: false)
        q.real = OrderedMap()
        q.allowUnlisted = false
        q.rev = p.rev + 1
        return q
    }

    /// The "access" block of the turn message for the model (advisory; the gate is the control).
    public func accessSummary(_ p: Permissions) -> String {
        var on: [String] = []
        for a in registry.apps where p.appEnabled(a.id) {
            let caps = Cap.allCases.filter { p.can(registry, a.id, $0) }.map { JS.lowercase(Caps.label($0)) }
            on.append("\(a.name) (\(caps.isEmpty ? "no actions" : caps.joined(separator: ", ")))")
        }
        return on.isEmpty ? "Apps you may use: none." : "Apps you may use: \(on.joined(separator: ", "))."
    }
}
