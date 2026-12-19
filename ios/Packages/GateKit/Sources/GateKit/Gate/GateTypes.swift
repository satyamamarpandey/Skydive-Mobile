import Foundation
import GuideCore

/// How a command is carried out (`mode` in the PWA, spec 4.14). A mode never grants anything; it can only narrow.
public enum Mode: String, Sendable {
    /// Plan every action and run none of them. The default: an unset mode is a dry run.
    case dryRun = "dry-run"
    case drive
    /// Shows and never acts: every acting verb is refused in code.
    case guide
    public static func of(_ id: String?) -> Mode? { id.flatMap { Mode(rawValue: $0) } }
}

/// One row of the element table as the gate reads it: the same row as the table (driver.md section 2), with the optional flags a
/// driver or the OCR reader sets. A flag a driver does not know is absent, and the gate then treats the row as unlabelled.
public struct GateElement: Equatable, Sendable {
    public var id: Int?
    public var role: String?
    public var name: String?
    public var x, y, w, h: Double?
    public var app: String?
    /// A structural risk label: `send`, `call`, `delete`, `pay`, `camera`, `microphone`, `settings` or `none`.
    public var risk: String?
    public var opens: String?
    public var system: String?
    public var dialog: String?
    public var enterRisk: String?
    public var preview: String?
    public var idName: String?
    public var value: String?
    public var secure = false
    public var sends = false
    public var sens = false
    public var focused = false

    public init(id: Int? = nil, role: String? = nil, name: String? = nil, x: Double? = nil, y: Double? = nil, w: Double? = nil, h: Double? = nil,
                app: String? = nil, risk: String? = nil, opens: String? = nil, system: String? = nil, dialog: String? = nil, enterRisk: String? = nil,
                secure: Bool = false, sends: Bool = false) {
        self.id = id; self.role = role; self.name = name; self.x = x; self.y = y; self.w = w; self.h = h
        self.app = app; self.risk = risk; self.opens = opens; self.system = system; self.dialog = dialog; self.enterRisk = enterRisk
        self.secure = secure; self.sends = sends
    }

    /// From the JSON the golden files and drivers use (a row of the element table).
    public init?(json: JSONValue?) {
        guard let json, case .object = json else { return nil }
        if json.members?.count == 1, json["$u"] != nil { return nil }
        func s(_ k: String) -> String? { json[k]?.stringValue }
        func n(_ k: String) -> Double? { json[k]?.numberValue }
        func t(_ k: String) -> Bool {
            switch json[k] {
            case .bool(let b)?: return b
            case .string(let v)?: return !v.isEmpty
            case .number(let v)?: return v != 0 && !v.isNaN
            case .array?, .object?: return true
            default: return false
            }
        }
        self.init(id: n("id").map { Int($0) }, role: s("role"), name: jsStringOf(json["name"]), x: n("x"), y: n("y"), w: n("w"), h: n("h"),
                  app: s("app"), risk: s("risk"), opens: s("opens"), system: s("system"), dialog: s("dialog"), enterRisk: s("enterRisk"),
                  secure: t("secure"), sends: t("sends"))
        preview = s("preview"); idName = s("idName"); value = s("value"); sens = t("sens"); focused = t("focused")
    }

    /// From the parser's element row (GuideCore). The parser keeps only what the element table prints; the rest stays unset.
    public init(_ e: Element) {
        self.init(id: e.id, role: e.role, name: e.name, x: e.x.isNaN ? nil : e.x, y: e.y.isNaN ? nil : e.y, w: e.w.isNaN ? nil : e.w, h: e.h.isNaN ? nil : e.h,
                  dialog: e.dialog)
        value = e.value
        focused = e.focused
    }

    /// The enter-risk of a field: `enterRisk`, else `send` when the field sends (`enterRiskOf` of js/safety.js).
    var enterRiskCap: String? {
        if let e = enterRisk, !e.isEmpty { return e }
        return sends ? "send" : nil
    }
}

/// The arguments of a command as the gate reads them.
public struct GateArgs: Equatable, Sendable {
    public var element: GateElement?
    public var x, y, x2, y2, dx, dy, ms: Double?
    public var text, name, key, label: String?
    public init(element: GateElement? = nil, x: Double? = nil, y: Double? = nil, x2: Double? = nil, y2: Double? = nil, dx: Double? = nil, dy: Double? = nil, ms: Double? = nil,
                text: String? = nil, name: String? = nil, key: String? = nil, label: String? = nil) {
        self.element = element; self.x = x; self.y = y; self.x2 = x2; self.y2 = y2; self.dx = dx; self.dy = dy; self.ms = ms
        self.text = text; self.name = name; self.key = key; self.label = label
    }
}

/// What the gate judges: a verb and its arguments (or a parse error).
public struct GateCommand: Equatable, Sendable {
    public var verb: Verb
    public var args: GateArgs
    public var raw: String
    public init(verb: Verb, args: GateArgs = GateArgs(), raw: String = "") { self.verb = verb; self.args = args; self.raw = raw }

    public init(_ c: Command) {
        let a = c.args
        self.init(verb: c.verb, args: GateArgs(element: a.element.map(GateElement.init), x: a.x, y: a.y, x2: a.x2, y2: a.y2, dx: a.dx, dy: a.dy, ms: a.ms,
                                               text: a.text, name: a.name, key: a.key, label: a.label), raw: c.raw)
    }
}

/// What the command lands on, when the caller already knows it. `.derive`: take it from `args.element` or the point.
public enum TargetRef: Equatable, Sendable {
    case derive
    /// The live target the Actor resolved (nil: the command lands on nothing).
    case given(GateElement?)
}

/// What the gate needs to know about the moment (`ctx` of js/safety.js). `app` is the id of the front app, `home` for the launcher,
/// empty when unknown (which fails closed). `surface == .phone` adds the "no safety label" ask of E22; a device driver passes nil and
/// re-adds the nameless-control rule of spec 6.3 in `deviceGate`.
public struct GateContext: Sendable {
    public var mode: Mode
    public var policy: Permissions?
    public var app: String
    public var target: TargetRef
    public var focused: GateElement?
    public var surface: Surface?
    public init(mode: Mode = .dryRun, policy: Permissions? = nil, app: String = "", target: TargetRef = .derive, focused: GateElement? = nil, surface: Surface? = nil) {
        self.mode = mode; self.policy = policy; self.app = app; self.target = target; self.focused = focused; self.surface = surface
    }
}

/// One reason a command needs a confirmation: a stable `code` for the interface, English `text` for the model and the log.
public struct Reason: Equatable, Sendable {
    public var code: String
    public var text: String
    public var params: [String: String]
    public init(code: String, text: String, params: [String: String] = [:]) { self.code = code; self.text = text; self.params = params }
    var json: JSONValue {
        .obj(["code": .string(code), "params": .object(params.sorted { $0.key < $1.key }.map { JSONMember(key: $0.key, value: .string($0.value)) })])
    }
}

/// What the permission and risk stages found: the front app, the capability the target needs (nil: none) and why it asks.
public struct GateMeta: Equatable, Sendable {
    public var app: String
    public var cap: String?
    public var reasons: [Reason]
    public var risk: String { cap ?? "" }
}

/// The decision for one command: `run`, `simulate` (dry run), `confirm` (ask first, every time) and `refuse`.
/// A refusal whose `code` starts with `perm:` is terminal for the run.
public enum Verdict: Equatable, Sendable {
    case run(GateMeta? = nil)
    case simulate(reason: String, meta: GateMeta)
    case confirm(reason: String, meta: GateMeta)
    case refuse(reason: String, code: String, app: String? = nil, cap: String? = nil)

    public var action: String {
        switch self { case .run: return "run"; case .simulate: return "simulate"; case .confirm: return "confirm"; case .refuse: return "refuse" }
    }
    public var reason: String {
        switch self { case .run: return ""; case .simulate(let r, _), .confirm(let r, _): return r; case .refuse(let r, _, _, _): return r }
    }
    public var code: String { if case .refuse(_, let c, _, _) = self { return c }; return "" }
    public var meta: GateMeta? {
        switch self { case .run(let m): return m; case .simulate(_, let m), .confirm(_, let m): return m; case .refuse: return nil }
    }
    /// A permission refusal ends the whole run, not just the step (ARCHITECTURE.md D5).
    public var isTerminal: Bool { code.hasPrefix("perm:") }
    public var isRefuse: Bool { if case .refuse = self { return true }; return false }

    /// How strict a verdict is: run < simulate = confirm < refuse. `deviceGate` may only move a verdict up this order.
    public var strictness: Int {
        switch self { case .run: return 0; case .simulate, .confirm: return 1; case .refuse: return 2 }
    }

    /// The JSON the PWA's `gate()` returned, for the golden files.
    public var json: JSONValue {
        func head(_ meta: GateMeta?) -> [JSONMember] {
            var m: [JSONMember] = [.init(key: "action", value: .string(action)), .init(key: "reason", value: .string(reason)), .init(key: "code", value: .string(code))]
            if let meta {
                m.append(.init(key: "app", value: .string(meta.app)))
                m.append(.init(key: "cap", value: meta.cap.map { .string($0) } ?? .null))
                m.append(.init(key: "risk", value: .string(meta.risk)))
                m.append(.init(key: "reasons", value: .array(meta.reasons.map(\.json))))
            }
            return m
        }
        if case .refuse(_, _, let app, let cap) = self {
            var m = head(nil)
            if let app { m.append(.init(key: "app", value: .string(app))) }
            if let cap { m.append(.init(key: "cap", value: .string(cap))) }
            return .object(m)
        }
        return .object(head(meta))
    }
}
