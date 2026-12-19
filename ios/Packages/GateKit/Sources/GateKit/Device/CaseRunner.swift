import Foundation
import GuideCore

/// Runs one recorded call of the PWA (`{module, function, args}` as in shared/golden) through the Swift port and returns the result as
/// JSON. The golden tests and the on-device self-test share it, so the 300 cases a phone checks run exactly the code the full corpus
/// proves. Covers `textnorm`, `safety`, `permissions` and `apps` (the stateless modules); `instant` is a session and is replayed by its own test.
public enum CaseRunner {
    static let registry = PracticeRegistry.shared
    static let policy = PracticePolicy(registry: PracticeRegistry.shared)
    static let gate = SafetyGate(registry: PracticeRegistry.shared)

    /// The functions this runner knows, as `module.function`.
    public static let functions: [String] = [
        "textnorm.displayText", "textnorm.showBidi", "textnorm.fold", "textnorm.skeleton", "textnorm.collapseSpaced", "textnorm.squeezeCjk", "textnorm.matchForms", "textnorm.mixedScript",
        "safety.classify", "safety.isRisky", "safety.gate", "safety.describe", "safety.describeParts",
        "permissions.defaultPermissions", "permissions.allowAll", "permissions.normalizePermissions", "permissions.appEnabled", "permissions.can", "permissions.canGuide",
        "permissions.canSpeak", "permissions.maySpeak", "permissions.enabledPracticeIds", "permissions.accessSummary", "permissions.reconcile", "permissions.setApp",
        "permissions.setCap", "permissions.applyRecommended", "permissions.addRealApp", "permissions.removeRealApp", "permissions.setRealApp", "permissions.setRealCap",
        "permissions.setDevice", "permissions.setAllowUnlisted", "permissions.revokeAll", "permissions.viewScreen",
        "apps.appName", "apps.appOffers", "apps.resolveApp", "apps.slug",
    ]

    /// `undefined` as the golden files write it.
    static func undefined(_ v: JSONValue?) -> Bool { v == nil || (v?.members?.count == 1 && v?["$u"] != nil) }
    private static func str(_ v: JSONValue?) -> String? { undefined(v) ? nil : v?.stringValue }

    private static func truthy(_ v: JSONValue?) -> Bool {
        if undefined(v) { return false }
        switch v {
        case .string(let s)?: return !s.isEmpty
        case .bool(let b)?: return b
        case .number(let n)?: return n != 0 && !n.isNaN
        case .array?, .object?: return true
        default: return false
        }
    }

    static func gateArgs(_ a: JSONValue?) -> GateArgs {
        func d(_ k: String) -> Double? { a?[k]?.numberValue }
        func s(_ k: String) -> String? { a?[k]?.stringValue }
        return GateArgs(element: GateElement(json: a?["element"]), x: d("x"), y: d("y"), x2: d("x2"), y2: d("y2"), dx: d("dx"), dy: d("dy"), ms: d("ms"),
                        text: s("text"), name: s("name"), key: s("key"), label: s("label"))
    }

    /// A command as the PWA made it: null and undefined are no command, an `error` makes it a parse error.
    public static func gateLine(_ e: JSONValue?) -> GateLine? {
        guard let e, !undefined(e), case .object = e else { return nil }
        if truthy(e["error"]) { return .parseError(e["error"]?.stringValue ?? "") }
        guard let verb = Verb(rawValue: e["verb"]?.stringValue ?? "") else { return .parseError("unknown verb") }
        return .command(GateCommand(verb: verb, args: gateArgs(e["args"]), raw: e["raw"]?.stringValue ?? ""))
    }

    static func context(_ e: JSONValue?) -> GateContext {
        let c = undefined(e) ? nil : e
        let mode: Mode = { guard let m = str(c?["mode"]), !m.isEmpty else { return .dryRun }; return Mode.of(m) ?? .drive }()
        let t = c?["target"]
        let target: TargetRef = undefined(t) ? .derive : (t!.isNull ? .given(nil) : .given(GateElement(json: t)))
        return GateContext(mode: mode, policy: undefined(c?["policy"]) ? nil : Permissions.read(c?["policy"]), app: str(c?["app"]) ?? "", target: target,
                           focused: GateElement(json: c?["focused"]), surface: Surface.of(str(c?["surface"])))
    }

    public struct Unsupported: Error, Equatable { public let name: String }

    public static func call(_ name: String, args a: [JSONValue], nowMs: Double = 0) throws -> JSONValue {
        func s(_ i: Int) -> String? { i < a.count ? str(a[i]) : nil }
        func arg(_ i: Int) -> JSONValue? { i < a.count ? a[i] : nil }
        func opt(_ v: String?) -> JSONValue { v.map { .string($0) } ?? .null }
        func perms(_ i: Int = 0) -> Permissions { arg(i).flatMap { Permissions.read($0) } ?? Permissions() }
        func isTrue(_ i: Int) -> Bool { arg(i)?.boolValue == true }
        func nameArg(_ i: Int) -> String? { jsStringOf(undefined(arg(i)) ? nil : arg(i)) }
        func cmd(_ i: Int) throws -> GateCommand {
            if case .command(let c)? = gateLine(arg(i)) { return c }
            throw Unsupported(name: "\(name): not a command")
        }
        switch name {
        case "textnorm.displayText": return .string(MatchText.displayText(s(0)))
        case "textnorm.showBidi": return .string(MatchText.showBidi(s(0)))
        case "textnorm.fold": return .string(MatchText.fold(s(0)))
        case "textnorm.skeleton": return .string(MatchText.skeleton(s(0)))
        case "textnorm.collapseSpaced": return .string(MatchText.collapseSpaced(s(0)))
        case "textnorm.squeezeCjk": return .string(MatchText.squeezeCjk(s(0)))
        case "textnorm.matchForms": return .array(MatchText.matchForms(s(0)).map { .string($0) })
        case "textnorm.mixedScript": return .bool(MatchText.mixedScript(s(0)))
        case "safety.classify": return opt(classify(s(0)))
        case "safety.isRisky": return .bool(isRisky(s(0)))
        case "safety.gate": return gate.gate(gateLine(arg(0)), context(arg(1))).json
        case "safety.describe": return .string(describe(try cmd(0), target: GateElement(json: arg(1))))
        case "safety.describeParts": return .array(describeParts(try cmd(0), target: GateElement(json: arg(1))).map(\.json))
        case "permissions.defaultPermissions": return policy.defaultPermissions().json
        case "permissions.allowAll": return policy.allowAll().json
        case "permissions.normalizePermissions": return policy.normalize(arg(0)).json
        case "permissions.appEnabled": return .bool(perms().appEnabled(s(1) ?? ""))
        case "permissions.can": return .bool(Cap.of(s(2)).map { perms().can(registry, s(1) ?? "", $0) } ?? false)
        case "permissions.canGuide": return .bool(perms().canGuide(s(1)))
        case "permissions.canSpeak": return .bool(perms().canSpeak(s(1)))
        case "permissions.maySpeak": return .bool(perms().maySpeak(Surface.of(s(1)), appKey: s(2) ?? ""))
        case "permissions.enabledPracticeIds": return .array(policy.enabledIds(perms()).map { .string($0) })
        case "permissions.accessSummary": return .string(policy.accessSummary(perms()))
        case "permissions.reconcile": return policy.reconcile(perms(), scannedIds: (arg(1)?.arrayValue ?? []).compactMap { $0.stringValue }, nowMs: nowMs).json
        case "permissions.setApp": return policy.setApp(perms(), s(1) ?? "", truthy(arg(2))).json
        case "permissions.setCap":
            guard let cap = Cap.of(s(2)) else { return perms().json }
            return policy.setCap(perms(), s(1) ?? "", cap, isTrue(3)).json
        case "permissions.applyRecommended": return policy.applyRecommended(perms(), nowMs: nowMs).json
        case "permissions.addRealApp": return policy.addRealApp(perms(), name: nameArg(1), catalogId: s(2), nowMs: nowMs).json
        case "permissions.removeRealApp": return policy.removeRealApp(perms(), s(1) ?? "").json
        case "permissions.setRealApp": return policy.setRealApp(perms(), s(1) ?? "", truthy(arg(2))).json
        case "permissions.setRealCap": return policy.setRealCap(perms(), s(1) ?? "", s(2) ?? "", isTrue(3)).json
        case "permissions.setDevice": return policy.setDevice(perms(), s(1) ?? "", isTrue(2)).json
        case "permissions.setAllowUnlisted": return policy.setAllowUnlisted(perms(), isTrue(1)).json
        case "permissions.revokeAll": return policy.revokeAll(perms()).json
        case "permissions.viewScreen": return policy.viewScreen(arg(0), perms(1)) ?? .null
        case "apps.appName": return .string(registry.appName(s(0)))
        case "apps.appOffers": return .bool(Cap.of(s(1)).map { registry.offers(s(0) ?? "", $0) } ?? false)
        case "apps.resolveApp": return opt(registry.resolveId(nameArg(0)))
        case "apps.slug": return .string(PracticeRegistry.slug(nameArg(0)))
        default: throw Unsupported(name: name)
        }
    }
}
