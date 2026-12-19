import Foundation
import GuideCore

/// The category of risk a text names, in any shipped language, or nil (`classify` of js/safety.js).
public func classify(_ text: String?, lexicon: RiskLexicon = .shared) -> String? { lexicon.classify(text)?.rawValue }

public func isRisky(_ text: String?, lexicon: RiskLexicon = .shared) -> Bool { lexicon.isRisky(text) }

/// What the gate judges: a command, or a line the parser could not read.
public enum GateLine: Equatable, Sendable {
    case command(GateCommand)
    case parseError(String)
}

/// The safety gate: every command passes here before it runs, and this is the only place that decides whether it runs (js/safety.js,
/// docs/NATIVE-APPS-SPEC.md 2.4). The algorithm is the PWA's, ported unchanged; `registry` answers the questions about apps. The
/// platform rules of spec 9.4 are a second stage (`DeviceGate`) that runs after this one and can only make a verdict stricter.
///
///  1. Mode. Guide shows and never acts: every verb outside the Guide verbs is refused in code.
///  2. Permissions (fail closed): the front app and the app a tap would open must be enabled, and the capability the target needs must
///     be on. A refusal is terminal for the run (`perm:` codes).
///  3. Risk: structural labels first, then a word fallback on the normalised name and dialog text, in every shipped language. Risky
///     steps need a confirmation every time, even with the capability on.
///  4. Dry-run plans every action and runs none of them.
public struct SafetyGate: Sendable {
    public let registry: AppRegistry
    private let lexicon: RiskLexicon

    public init(registry: AppRegistry, lexicon: RiskLexicon = .shared) { self.registry = registry; self.lexicon = lexicon }

    public func gate(_ cmd: GateCommand, _ ctx: GateContext = GateContext()) -> Verdict { gate(.command(cmd), ctx) }

    public func gate(_ line: GateLine?, _ ctx: GateContext = GateContext()) -> Verdict {
        guard let line else { return refuse("empty", "parse") }
        let cmd: GateCommand
        switch line {
        case .parseError(let m): return refuse(m, "parse")
        case .command(let c): cmd = c
        }
        let verb = cmd.verb
        if ctx.mode == .guide && !verb.allowedInGuide { return refuse("Guide mode shows and never acts", "mode:guide") }
        if !verb.mutates { return .run() }
        if ctx.surface == .photo { return refuse("A screenshot cannot be tapped", "mode:photo") }

        // ---------- permission stage (fail closed) ----------
        guard let p = ctx.policy else { return refuse("Permissions could not be read, so nothing runs.", "perm:policy") }
        let a = cmd.args
        let target: GateElement?
        switch ctx.target {
        case .given(let t): target = t
        case .derive: target = a.element
        }
        let focused = ctx.focused
        let front = ctx.app

        var skipToRisk = false
        if verb == .press && a.key == "home" {
            skipToRisk = true
        } else if target?.system == "home" {
            skipToRisk = true
        } else if verb == .open {
            switch registry.resolveApp(a.name ?? "") {
            case .home?, nil: skipToRisk = true
            case .app(let id)?:
                if !p.appEnabled(id) { return notPermitted(id) }
                skipToRisk = true
            }
        }

        var risk = Risk(cap: nil, reasons: [])
        if !skipToRisk {
            if front.isEmpty { return refuse("Permissions could not be read, so nothing runs.", "perm:policy") }
            if front != homeApp && !p.appEnabled(front) { return notPermitted(front) }
            if let opens = target?.opens, !opens.isEmpty, !p.appEnabled(opens) { return notPermitted(opens) }
            if front != homeApp {
                if !p.can(registry, front, .act) { return lacks(.act, front) }
                risk = riskOf(cmd, target, focused, ctx.surface)
                if let c = Cap.of(risk.cap), registry.offers(front, c), !p.can(registry, front, c) { return lacks(c, front) }
            } else {
                // Nothing risky is reachable from the home screen itself.
                risk = riskOf(cmd, target, focused, ctx.surface)
                risk.cap = nil
            }
        }

        let reasonText = risk.reasons.map(\.text).joined(separator: "; ")
        let meta = GateMeta(app: front, cap: risk.cap, reasons: risk.reasons)
        if ctx.mode == .dryRun { return .simulate(reason: risk.confirm ? "would ask first: \(reasonText)" : "dry run", meta: meta) }
        if risk.confirm { return .confirm(reason: reasonText, meta: meta) }
        return .run(meta)
    }

    private func refuse(_ reason: String, _ code: String, app: String? = nil, cap: Cap? = nil) -> Verdict {
        .refuse(reason: reason, code: code, app: app, cap: cap?.rawValue)
    }

    private func labelOf(_ id: String) -> String { id == homeApp ? "Home screen" : registry.label(id) }

    private func notPermitted(_ id: String) -> Verdict { refuse("\(labelOf(id)) is not permitted. Turn it on in Apps & permissions.", "perm:app", app: id) }

    private func lacks(_ cap: Cap, _ id: String) -> Verdict { refuse("\(labelOf(id)) does not have \"\(Caps.label(cap))\" permission.", "perm:\(cap.rawValue)", app: id, cap: cap) }

    /// What a command lands on and what it needs. `cap` is a wire id: a risk label the gate does not know stays a string.
    struct Risk { var cap: String?; var reasons: [Reason]; var confirm: Bool { !reasons.isEmpty } }

    private static let structural: Set<String> = ["send", "call", "delete", "pay", "camera", "microphone"]
    private static let phrase: [String: String] = [
        "send": "sends a message", "call": "places a call", "delete": "deletes something", "pay": "places an order",
        "camera": "attaches a photo", "microphone": "records a voice message", "credentials": "involves a password or sign-in",
    ]

    /// What a command lands on and what it needs. Each reason is a stable code for the interface and English text for the model and the
    /// log. On the phone surface an actionable target without a structural risk label never runs without a confirmation (I12, E22).
    func riskOf(_ cmd: GateCommand, _ target: GateElement?, _ focused: GateElement?, _ surface: Surface?) -> Risk {
        let a = cmd.args
        let verb = cmd.verb
        var reasons: [Reason] = []
        var cap: String?
        let clicks = verb == .tap || verb == .double || verb == .long || (verb == .press && a.element != nil)

        if verb == .type {
            let field = a.element != nil ? target : (focused ?? target)
            if (a.text ?? "").unicodeScalars.contains("\n") {
                reasons.append(Reason(code: "linebreak", text: "the text has a line break, which presses Enter"))
                if let er = field?.enterRiskCap { cap = er }
            }
            if let f = field, f.secure || f.role == "password" { reasons.append(Reason(code: "secure-field", text: "this types into a password field")) }
        }
        if verb == .press && a.key == "enter", let f = focused, let er = f.enterRiskCap {
            cap = er
            let nm = MatchText.displayText(f.name)
            reasons.append(Reason(code: "enter:\(er)", text: "Enter in \(nm.isEmpty ? "this field" : nm) \(Self.phrase[er] ?? "sends it")", params: ["name": nm]))
        }
        if clicks, let t = target {
            let name = MatchText.displayText(t.name)
            if t.risk == "none" {
                // labelled as harmless: the word fallback is not applied
            } else if t.risk == "settings" {
                cap = "settings"
            } else if let r = t.risk, Self.structural.contains(r) {
                cap = r
                reasons.append(Reason(code: "label:\(r)", text: "\"\(name)\" \(Self.phrase[r]!)", params: ["name": name]))
            } else {
                // No (known) label: judge the words, in every shipped language.
                var c = classify(name, lexicon: lexicon)
                var via = name
                if c == nil, let d = t.dialog, !d.isEmpty { c = classify(d, lexicon: lexicon); via = "dialog: \(MatchText.displayText(d))" }
                if backsOut(name) { c = nil } // removes the capability need, not the confirmation
                if c == "credentials" {
                    reasons.append(Reason(code: "credentials", text: "\"\(name)\" involves a password or sign-in", params: ["name": name]))
                } else if let c {
                    cap = c
                    reasons.append(Reason(code: "word:\(c)", text: "\"\(name)\" can \(c) (\(via))", params: ["category": c, "name": name]))
                }
                if MatchText.mixedScript(name) { reasons.append(Reason(code: "mixed-script", text: "\"\(name)\" mixes alphabets, which can hide what it does", params: ["name": name])) }
                if surface == .phone { reasons.append(Reason(code: "unlabelled", text: "this control has no safety label")) }
            }
        }
        return Risk(cap: cap, reasons: reasons)
    }

    /// `backsOut` of js/safety.js: a control named "Cancel" or "Not now" removes the capability need (never the confirmation).
    func backsOut(_ rawName: String) -> Bool {
        let t = MatchText.displayText(rawName)
        if t.isEmpty || MatchText.mixedScript(t) { return false }
        if BackOut.matches(t) {
            let rest = BackOut.dropLeading(t)
            if classify(rest, lexicon: lexicon) == nil { return true }
        }
        return lexicon.backWords.contains(MatchText.fold(t)) && classify(t, lexicon: lexicon) == nil
    }
}

/// The two English back-out patterns of js/safety.js, by hand (no regular expression, spec 2.3 rule 1):
///
///     BACKS_OUT    /^(cancel|no|not now|don['’]?t\b.*|keep\b.*|close|back|dismiss|never mind)$/i
///     LEADING_BACK /^(cancel|not now|never mind|don['’]?t|dismiss|close|keep|back|no)\b/i
///
/// The `i` flag without `u` folds ASCII only. `\b` is between an ASCII word character and anything else.
enum BackOut {
    private static func asciiLower(_ s: String) -> [Unicode.Scalar] {
        s.unicodeScalars.map { $0.value >= 0x41 && $0.value <= 0x5A ? Unicode.Scalar($0.value + 32)! : $0 }
    }

    private static func has(_ s: [Unicode.Scalar], _ head: String) -> Bool {
        let h = Array(head.unicodeScalars)
        return s.count >= h.count && Array(s[0..<h.count]) == h
    }

    private static func boundaryAfter(_ s: [Unicode.Scalar], _ end: Int) -> Bool { end >= s.count || !isASCIIWord(s[end]) }

    private static let exact: Set<String> = ["cancel", "no", "not now", "close", "back", "dismiss", "never mind"]
    private static let dont = ["don't", "don\u{2019}t", "dont"]

    static func matches(_ t: String) -> Bool {
        let s = asciiLower(t)
        if exact.contains(JS.string(s)) { return true }
        for h in dont where has(s, h) && boundaryAfter(s, h.unicodeScalars.count) { return true }
        return has(s, "keep") && boundaryAfter(s, 4)
    }

    /// `t.replace(LEADING_BACK, '')`.
    static func dropLeading(_ t: String) -> String {
        let s = asciiLower(t)
        for h in ["cancel", "not now", "never mind", "don't", "don\u{2019}t", "dont", "dismiss", "close", "keep", "back", "no"] where has(s, h) && boundaryAfter(s, h.unicodeScalars.count) {
            return JS.string(Array(t.unicodeScalars.dropFirst(h.unicodeScalars.count)))
        }
        return t
    }
}
