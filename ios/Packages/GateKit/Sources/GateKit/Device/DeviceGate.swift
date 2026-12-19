import Foundation
import GuideCore

// The platform stage that runs after the ported gate (docs/NATIVE-APPS-SPEC.md 2.4, 9.4, shared/spec/driver.md section 4). Whatever it
// returns is combined with the base verdict by `DeviceGates.combine`: it can turn run into confirm or refuse, and confirm into refuse,
// never the other way. This file is the iPhone's stage for fidelity `OCR` (decision N18); the Android stage is Kotlin.

/// Who wrote the command: the person's own words (instant commands, numbers they said) or the model.
public enum Origin: Sendable { case user, model }

/// How often the controller asks first (spec 6.3). iPhone: the default is *Every action*; *When it matters* is an opt-in after the
/// owner's prototype numbers exist; *Hands-free session* is not offered.
public enum AskLevel: String, Sendable { case everyAction, whenItMatters, handsFree }

public struct DeviceSettings: Equatable, Sendable {
    public var askLevel: AskLevel = .everyAction
    /// The owner's prototype numbers exist and the owner turned *When it matters* on. Until then the level is *Every action*.
    public var whenItMattersUnlocked = false
    /// "Allow with board button": pay and credential words are not refused but confirmed by the board's physical button only (H6).
    public var allowPayWithBoardButton = false
    public init(askLevel: AskLevel = .everyAction, whenItMattersUnlocked: Bool = false, allowPayWithBoardButton: Bool = false) {
        self.askLevel = askLevel; self.whenItMattersUnlocked = whenItMattersUnlocked; self.allowPayWithBoardButton = allowPayWithBoardButton
    }

    /// What really applies: hands-free is not offered on iPhone, and *When it matters* needs the unlock.
    public var effectiveAskLevel: AskLevel {
        switch askLevel {
        case .handsFree: return .everyAction
        case .whenItMatters: return whenItMattersUnlocked ? .whenItMatters : .everyAction
        case .everyAction: return .everyAction
        }
    }
}

/// What a platform rule gets to judge, after the ported gate.
public struct DeviceContext: Sendable {
    public var fidelity: Fidelity
    public var frontApp: FrontApp
    public var registry: AppRegistry?
    /// The user's task text, as the person said it.
    public var task: String
    public var origin: Origin
    /// The row the command lands on, and the focused field.
    public var target: GateElement?
    public var focused: GateElement?
    /// The text boxes of the newest frame (the rows of the OCR table), for the blocked-screen rule.
    public var screenText: [String]
    /// The text of the target's line and of the boxes within 24 px of it (`OcrTable.nearbyText`), for the word rules.
    public var nearbyText: String
    /// The text to type comes from the pasteboard route (the typing ladder, rung 2).
    public var pasted: Bool
    public var settings: DeviceSettings
    /// The on-device self-test (`SelfTest`) passed for this install, app version and OS version.
    public var selfTestPassed: Bool

    public init(fidelity: Fidelity = .ocr, frontApp: FrontApp = .unknown, registry: AppRegistry? = nil, task: String = "", origin: Origin = .model,
                target: GateElement? = nil, focused: GateElement? = nil, screenText: [String] = [], nearbyText: String = "", pasted: Bool = false,
                settings: DeviceSettings = DeviceSettings(), selfTestPassed: Bool = true) {
        self.fidelity = fidelity; self.frontApp = frontApp; self.registry = registry; self.task = task; self.origin = origin
        self.target = target; self.focused = focused; self.screenText = screenText; self.nearbyText = nearbyText; self.pasted = pasted
        self.settings = settings; self.selfTestPassed = selfTestPassed
    }
}

public protocol DeviceGate: Sendable {
    func judge(_ cmd: GateCommand, base: Verdict, ctx: DeviceContext) -> Verdict
}

public enum DeviceGates {
    /// The only way a platform verdict reaches the loop: the device stage can make the ported verdict stricter, never looser.
    /// A refusal wins; a confirmation replaces a plain run; everything else keeps the base verdict (a dry run stays a dry run).
    /// Where both are confirmations the action stays the base's (as on Android), but the device's reasons are added to it, so a
    /// restriction such as "only the board's button confirms this" (H6) is never lost behind the ported gate's own confirmation.
    public static func combine(_ base: Verdict, _ device: Verdict) -> Verdict {
        switch (base, device) {
        case (_, .refuse): return device
        case (.run, .confirm): return device
        case (.confirm(let r1, let m1), .confirm(let r2, let m2)):
            var reasons = m1.reasons
            for r in m2.reasons where !reasons.contains(where: { $0.code == r.code }) { reasons.append(r) }
            let text = reasons.count == m1.reasons.count ? r1 : (r1.isEmpty ? r2 : "\(r1); \(r2)")
            return .confirm(reason: text, meta: GateMeta(app: m1.app, cap: m1.cap ?? m2.cap, reasons: reasons))
        default: return base
        }
    }

    /// The final verdict for a command: the ported gate first, then the platform stage, combined.
    public static func verdict(_ cmd: GateCommand, gate: SafetyGate, ctx gateCtx: GateContext, device: DeviceGate?, deviceCtx: DeviceContext) -> Verdict {
        let base = gate.gate(cmd, gateCtx)
        guard let device else { return base }
        return combine(base, device.judge(cmd, base: base, ctx: deviceCtx))
    }
}

/// True when `text` already appears in the user's own words (after folding), so the model added nothing (`containedIn` of js/agent.js).
public func containedIn(_ text: String, _ task: String) -> Bool {
    let t = MatchText.fold(text)
    return t.isEmpty || MatchText.fold(task).containsScalars(t)
}

/// How a confirmation can be given on iPhone (spec 9.4): the unspoken two-digit number, the board's button, a touch in the app.
public enum ConfirmationChannel: Hashable, Sendable { case spokenNumber, boardButton, touch }

/// The iPhone stage for fidelity `OCR` (decision N18). Every rule of the table in spec 9.4 is one numbered step in `judge`.
public struct OcrDeviceGate: DeviceGate {
    private let screens: SensitiveScreens
    private let lexicon: RiskLexicon

    public init(screens: SensitiveScreens = .shared, lexicon: RiskLexicon = .shared) { self.screens = screens; self.lexicon = lexicon }

    public static let boardButtonOnly = "board-button-only"

    public func judge(_ cmd: GateCommand, base: Verdict, ctx: DeviceContext) -> Verdict {
        let verb = cmd.verb
        // Show verbs, `say`, `done` and `wait` change nothing: the base verdict stands.
        guard verb.mutates else { return base }
        // The platform stage is written for OCR and below. A tree-fidelity driver has other rules (Android's).
        guard ctx.fidelity != .tree else { return base }

        let frontId: String = { switch ctx.frontApp { case .known(let i), .believed(let i): return i; case .unknown: return "" } }()
        let opensOrHome = verb == .open || (verb == .press && cmd.args.key == "home")

        // 0. The safety self-test of this install must have passed (spec 2.5).
        if !ctx.selfTestPassed { return refuse("Updraft's safety check failed on this device, so nothing runs.", "perm:policy") }

        // 3. Blocked screens: no acting command runs and no frame goes to the model.
        if let hit = screens.blocked(ocrText: ctx.screenText) {
            return refuse("This looks like \(hit.reason). Updraft does not act on it.", "perm:protected")
        }

        // 2. App identity is declared, not verified. Unknown: only `open`, `press home` and the show verbs run.
        if frontId.isEmpty && !opensOrHome {
            return refuse("Updraft cannot tell which app is in front, so it only opens an app or goes home.", "perm:policy")
        }
        if !frontId.isEmpty, let reg = ctx.registry, reg.category(frontId) == .protected {
            return refuse("\(reg.label(frontId)) is not an app Updraft may act in.", "perm:protected")
        }
        if verb == .open, let reg = ctx.registry, case .app(let id)? = reg.resolveApp(cmd.args.name ?? ""), reg.category(id) == .protected {
            return refuse("\(reg.label(id)) is not an app Updraft may open.", "perm:protected")
        }

        // 6. `pay` and credential words are refused, not confirmed (H6), unless the person allowed the board button.
        let word = payOrCredentialWord(cmd, base: base, ctx: ctx)
        var reasons: [Reason] = []
        if let w = word {
            if !ctx.settings.allowPayWithBoardButton {
                return refuse("This involves \(w == "pay" ? "a payment" : "a password or sign-in"), which Updraft does not do on iPhone.", "perm:\(w)")
            }
            reasons.append(Reason(code: Self.boardButtonOnly, text: "this involves \(w == "pay" ? "a payment" : "a password or sign-in"): only the board's button confirms it", params: ["category": w]))
        }

        // 4. Every target is judged by nearby text; a target with no text within 24 px is nameless and always asks (E22).
        if isClick(cmd), judgedNameless(ctx) {
            reasons.append(Reason(code: "nameless-target", text: "this control has no text near it, so Updraft cannot tell what it does"))
        }
        if isClick(cmd), let c = nearbyCategory(ctx), c != "pay", c != "credentials" {
            reasons.append(Reason(code: "nearby:\(c)", text: "the text near it is about \(c == "send" ? "sending" : c == "delete" ? "deleting" : "a call")", params: ["category": c]))
        }

        // 5. `type` always asks unless the text is contained in the user's task; pasted text always asks (H5, AT2).
        if verb == .type {
            if ctx.pasted {
                reasons.append(Reason(code: "pasted-text", text: "this text is pasted from the clipboard"))
            } else if !containedIn(cmd.args.text ?? "", ctx.task) {
                reasons.append(Reason(code: "typed:model", text: "the text was written by the model"))
            }
        }

        // 1. The ask level. Every action is the default; so is a sensitive app, whatever the level (invariant I12a).
        let sensitiveFront = !frontId.isEmpty && ctx.registry?.category(frontId) == .sensitive
        if ctx.settings.effectiveAskLevel == .everyAction || sensitiveFront {
            reasons.append(Reason(code: sensitiveFront ? "ask:sensitive-app" : "ask:every-action", text: sensitiveFront ? "this app is sensitive, so every action asks first" : "every action asks first on iPhone"))
        }

        if reasons.isEmpty { return base }
        let meta = GateMeta(app: frontId, cap: base.meta?.cap ?? (word), reasons: (base.meta?.reasons ?? []) + reasons)
        return .confirm(reason: meta.reasons.map(\.text).joined(separator: "; "), meta: meta)
    }

    private func refuse(_ reason: String, _ code: String) -> Verdict { .refuse(reason: reason, code: code) }

    /// A frame may go to a model only when its OCR text is not a blocked screen (spec 9.4: "no frame is sent to the model").
    public func frameMayBeSent(screenText: [String]) -> Bool { screens.blocked(ocrText: screenText) == nil }

    private func isClick(_ cmd: GateCommand) -> Bool {
        switch cmd.verb {
        case .tap, .double, .long, .focus: return true
        case .press: return cmd.args.element != nil
        default: return false
        }
    }

    /// The element a command lands on: the one it names, else the target, else the focused field.
    private func landing(_ cmd: GateCommand, _ ctx: DeviceContext) -> GateElement? {
        switch cmd.verb {
        case .type: return cmd.args.element != nil ? ctx.target : (ctx.focused ?? ctx.target)
        case .press: return cmd.args.key == "enter" ? ctx.focused : (cmd.args.element != nil ? ctx.target : nil)
        default: return ctx.target
        }
    }

    private func judgedNameless(_ ctx: DeviceContext) -> Bool {
        guard let t = ctx.target else { return false }
        let own = MatchText.displayText(t.name)
        return own.isEmpty && MatchText.displayText(ctx.nearbyText).isEmpty
    }

    /// The risk category of the text near the target (name, line and boxes within 24 px).
    private func nearbyCategory(_ ctx: DeviceContext) -> String? {
        if let c = lexicon.classify(ctx.nearbyText) { return c.rawValue }
        if let c = lexicon.classify(ctx.target?.name) { return c.rawValue }
        return nil
    }

    /// `pay` or `credentials` when the base verdict, the target's own text or the text near it says so; else nil.
    private func payOrCredentialWord(_ cmd: GateCommand, base: Verdict, ctx: DeviceContext) -> String? {
        var cats: [String] = []
        if let m = base.meta {
            if let c = m.cap, c == "pay" { cats.append("pay") }
            for r in m.reasons where r.code == "credentials" || r.code == "label:pay" || r.code == "word:pay" || r.code == "secure-field" { cats.append(r.code == "credentials" || r.code == "secure-field" ? "credentials" : "pay") }
        }
        let el = landing(cmd, ctx)
        for text in [el?.name, ctx.nearbyText, ctx.target?.dialog] {
            if let c = lexicon.classify(text), c == .pay || c == .credentials { cats.append(c.rawValue) }
        }
        if el?.secure == true || el?.role == "password" { cats.append("credentials") }
        if cats.contains("pay") { return "pay" }
        return cats.contains("credentials") ? "credentials" : nil
    }

    /// How a confirmation may be given (spec 9.4): a pay or credential word only by the board's button; anything else by the unspoken
    /// number, the board's button or a touch in the app, the touch only where iOS tells a finger from the pointer (a device item).
    public static func channels(for verdict: Verdict, touchDistinguishable: Bool) -> Set<ConfirmationChannel> {
        guard case .confirm(_, let meta) = verdict else { return [] }
        if meta.reasons.contains(where: { $0.code == boardButtonOnly }) { return [.boardButton] }
        var c: Set<ConfirmationChannel> = [.spokenNumber, .boardButton]
        if touchDistinguishable { c.insert(.touch) }
        return c
    }
}
