import Foundation
import GuideCore

/// The capabilities of an app (ARCHITECTURE.md 5.2, spec 6.1). On a real phone every app "offers" every one of them.
public enum Cap: String, CaseIterable, Sendable {
    case read, act, settings, send, call, delete, pay, camera, microphone

    /// The capability with this wire id, or nil (a risk label the gate does not know is not a capability).
    public static func of(_ id: String?) -> Cap? { id.flatMap { Cap(rawValue: $0) } }
}

/// What the permission panel shows for one capability (`CAPS` in js/apps.js), from `practice-apps.json`.
public struct CapInfo: Equatable, Sendable {
    public let label: String
    public let desc: String
    public let confirms: Bool
    public let tier: String
    public var highRisk: Bool { tier == "high" }
}

public enum Caps {
    public static let info: [Cap: CapInfo] = {
        let caps = GateResources.require("practice-apps.json")["caps"]?.members ?? []
        var out: [Cap: CapInfo] = [:]
        for m in caps {
            guard let c = Cap(rawValue: m.key) else { preconditionFailure("practice-apps.json names a capability the port does not know: \(m.key)") }
            out[c] = CapInfo(label: m.value["label"]?.stringValue ?? "", desc: m.value["desc"]?.stringValue ?? "", confirms: m.value["confirms"]?.boolValue ?? false, tier: m.value["tier"]?.stringValue ?? "")
        }
        precondition(Set(out.keys) == Set(Cap.allCases), "practice-apps.json must list every capability")
        return out
    }()

    public static func label(_ c: Cap) -> String { info[c]?.label ?? c.rawValue }

    /// `HIGH_RISK`: the capabilities that need a confirmation every time.
    public static var highRisk: Set<Cap> { Set(info.filter { $0.value.highRisk }.map(\.key)) }
}

/// How much the user's app list trusts an app (spec 6.2).
public enum AppCategory: Sendable { case normal, sensitive, `protected` }

/// The launcher, as the gate and the permission model name it.
public let homeApp = "home"

/// What a spoken or written app name resolves to.
public enum AppRef: Equatable, Sendable {
    case home
    case app(String)
}

/// What the gate asks about apps (docs/NATIVE-APPS-SPEC.md 2.4). In the PWA these are six practice apps; on iPhone they are the apps
/// the user declared by name (`DeclaredRegistry`). The gate algorithm does not change.
public protocol AppRegistry: Sendable {
    /// By label or alias. Nil: there is no such app. `.home`: the launcher.
    func resolveApp(_ name: String) -> AppRef?
    /// PracticeRegistry: `APP_CAPS`. Device registries: always true.
    func offers(_ app: String, _ cap: Cap) -> Bool
    func label(_ app: String) -> String
    func category(_ app: String) -> AppCategory
}
