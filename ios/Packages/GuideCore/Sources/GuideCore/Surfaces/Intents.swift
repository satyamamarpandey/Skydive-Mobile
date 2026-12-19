import Foundation

// App Intents and Shortcuts (docs/NATIVE-APPS-SPEC.md 8.4, phase I6), without the AppIntents framework. The intent structs in
// `App/Intents` only call this file.
//
// The rules (every one has a test):
//  - No intent changes settings, keys, provider or consent. Everything here takes read-only views of them.
//  - No intent sends a picture or a question to a host the user has not allowed: it first says what is missing, and an intent
//    that cannot run queues "open the consent sheet" for the next time the app is in front.
//  - What an intent hands to the app is a small, cleaned, expiring record, never a picture and never a key.

/// What an intent asks the app to do when it next comes to the front.
public enum PendingIntentAction: Codable, Equatable, Sendable {
    /// Start a guide session with this goal (the session itself asks for consent and the broadcast warning).
    case startGuide(goal: String)
    /// Open the guide tab with the goal field ready.
    case openAsk
    /// Show the consent sheet for this host.
    case showConsent(host: String)
}

/// What the app does with a pending action when it comes to the front (security review: a Shortcut-supplied goal must never
/// start a session or turn the microphone on by itself). The only way to a running session is the person's own tap on Start in
/// the app: `.proposeStart` fills the goal field and shows the goal on a sheet; nothing here begins anything.
public enum PendingApplication: Equatable, Sendable {
    /// Prefill the goal and show it on the start sheet. The session begins only when the person taps Start.
    case proposeStart(goal: String)
    /// Show the consent sheet for this host.
    case showConsent(host: String)
    /// Open the guide tab (nothing to prefill).
    case focusGoalField
    /// Nothing to do (not onboarded yet, or a session is already running).
    case none
}

public enum PendingIntentRouting {
    /// Decides what the app shows for a pending action. Pure; the app decides nothing else. No case starts a session.
    public static func application(for action: PendingIntentAction, sessionIsIdle: Bool, onboardingDone: Bool) -> PendingApplication {
        guard onboardingDone else { return .none }
        switch action {
        case .startGuide(let g):
            let goal = ModelText.clean(g, max: PendingIntentStore.goalMax)
            return sessionIsIdle && !goal.isEmpty ? .proposeStart(goal: goal) : .none
        case .openAsk: return .focusGoalField
        case .showConsent(let h): return .showConsent(host: h)
        }
    }
}

/// One pending action in the App Group. Written by an intent, read once by the app, expires after two minutes.
public final class PendingIntentStore: @unchecked Sendable {
    public static let storageKey = "updraft.pending.v1"
    public static let ttlMs = 120_000.0
    public static let goalMax = 300
    private struct Entry: Codable { var action: PendingIntentAction; var atMs: Double }
    private let store: KeyValueStore
    private let clock: SessionClock

    public init(store: KeyValueStore, clock: SessionClock = SystemSessionClock()) { self.store = store; self.clock = clock }

    /// Replaces any older pending action. A goal is cleaned and cut like a typed one; an empty goal is not stored.
    public func post(_ action: PendingIntentAction) {
        var a = action
        switch action {
        case .startGuide(let g):
            let c = ModelText.clean(g, max: Self.goalMax)
            guard !c.isEmpty else { return }
            a = .startGuide(goal: c)
        case .showConsent(let h):
            let c = jsTrim(h)
            guard !c.isEmpty, c.utf16.count <= 253 else { return }
            a = .showConsent(host: c)
        case .openAsk: break
        }
        if let d = try? JSONEncoder().encode(Entry(action: a, atMs: clock.nowMs)) { store.set(d, forKey: Self.storageKey) }
    }

    /// The pending action, once: reading removes it. Nil when none, expired or unreadable.
    public func take() -> PendingIntentAction? {
        guard let d = store.data(forKey: Self.storageKey) else { return nil }
        store.set(nil, forKey: Self.storageKey)
        guard let e = try? JSONDecoder().decode(Entry.self, from: d) else { return nil }
        let age = clock.nowMs - e.atMs
        return age >= -60_000 && age <= Self.ttlMs ? e.action : nil
    }
}

/// Whether an intent may send something to a model right now.
public enum IntentClearance: Equatable, Sendable {
    case clear
    case needsOnboarding
    case needsKey(provider: String)
    case needsConsent(host: String)
    case badAddress
}

public struct IntentGate: Sendable {
    private let settings: @Sendable () -> AppSettings
    private let vault: KeyVault
    private let consent: ConsentReading

    public init(settings: @escaping @Sendable () -> AppSettings, vault: KeyVault, consent: ConsentReading) {
        self.settings = settings; self.vault = vault; self.consent = consent
    }

    public func clearance() -> IntentClearance {
        let s = settings()
        if !s.onboardingDone { return .needsOnboarding }
        guard let info = Providers.table[s.provider], s.baseUrlProblem == nil else { return .badAddress }
        if info.needsKey && !vault.hasKey(for: s.provider) { return .needsKey(provider: s.provider) }
        if let host = ConsentLedger.consentHost(provider: s.provider, baseUrl: s.baseUrl), !consent.isGranted(host: host) { return .needsConsent(host: host) }
        return .clear
    }

    /// The sentence an intent says (or throws) when it cannot go on, in the user's language.
    public static func message(_ c: IntentClearance, _ l: Localizer) -> String {
        switch c {
        case .clear: return ""
        case .needsOnboarding: return l.t("ios.intent.needsOnboarding")
        case .needsKey(let p): return l.t("ios.explain.needKey", ["provider": Providers.label(p, l)])
        case .needsConsent(let h): return l.t("ios.intent.needsConsent", ["host": h])
        case .badAddress: return l.t("ios.settings.baseUrlInvalid")
        }
    }
}

public enum IntentOutcome: Equatable, Sendable {
    /// The app will do this when it opens (the intent has `openAppWhenRun`).
    case queued(PendingIntentAction)
    case rejected(Reason)
    public enum Reason: Equatable, Sendable { case emptyGoal }
}

/// "Ask Updraft" and "Start guide": both only queue a goal for the app. The session, the consent sheet and the broadcast
/// warning all happen in the app, in front of the user.
public struct IntentRouter: Sendable {
    private let pending: PendingIntentStore
    public init(pending: PendingIntentStore) { self.pending = pending }

    /// With a question: start a session with it. Without: just open the guide tab.
    public func askUpdraft(question: String?) -> IntentOutcome {
        let goal = ModelText.clean(question, max: PendingIntentStore.goalMax)
        let a: PendingIntentAction = goal.isEmpty ? .openAsk : .startGuide(goal: goal)
        pending.post(a)
        return .queued(a)
    }

    public func startGuide(goal: String) -> IntentOutcome {
        let g = ModelText.clean(goal, max: PendingIntentStore.goalMax)
        guard !g.isEmpty else { return .rejected(.emptyGoal) }
        pending.post(.startGuide(goal: g))
        return .queued(.startGuide(goal: g))
    }
}

/// "Explain screenshot": one Guide turn on one picture, answered as text for the Shortcut to speak or show. No broadcast.
public struct ScreenshotIntentRunner: Sendable {
    public enum Result: Equatable, Sendable {
        case text(String)
        /// Nothing was sent. `message` says what to do; for a missing consent the sheet was queued for the app.
        case blocked(IntentClearance, message: String)
        case failed(String)
    }

    public static let maxAnswerChars = 1_500
    private let gate: IntentGate
    private let settings: @Sendable () -> AppSettings
    private let vault: KeyVault
    private let client: ModelClient
    private let pending: PendingIntentStore
    private let localizer: @Sendable () -> Localizer

    public init(settings: @escaping @Sendable () -> AppSettings, vault: KeyVault, consent: ConsentReading, client: ModelClient,
                pending: PendingIntentStore, localizer: @escaping @Sendable () -> Localizer) {
        gate = IntentGate(settings: settings, vault: vault, consent: consent)
        self.settings = settings; self.vault = vault; self.client = client; self.pending = pending; self.localizer = localizer
    }

    public func run(frame: Frame, question: String?) async -> Result {
        let l = localizer()
        let c = gate.clearance()
        guard c == .clear else {
            if case .needsConsent(let host) = c { pending.post(.showConsent(host: host)) }
            return .blocked(c, message: IntentGate.message(c, l))
        }
        if frame.jpeg.count < 4 || frame.jpeg[0] != 0xFF || frame.jpeg[1] != 0xD8 || frame.width <= 0 || frame.height <= 0 { return .failed(l.t("ui.photo.notImage")) }
        if frame.jpeg.count > ExplainLimits.maxJPEGBytes { return .failed(l.t("ios.explain.imageTooBig")) }
        let s = settings()
        let key = vault.key(for: s.provider) ?? ""
        let (failure, answer) = await ExplainEngine.perform(frame: frame, question: question ?? "", settings: s, key: key, client: client, localizer: l)
        if let failure {
            switch failure {
            case .noAnswer: return .failed(l.t("ios.explain.noAnswer"))
            case .model(let m): return .failed(l.t("ios.explain.failed", ["reason": ModelText.clean(m, max: 300)]))
            default: return .failed(l.t("ios.explain.noAnswer"))
            }
        }
        // The Shortcut usually speaks this text ("screenshot, explain, speak") and can hand it to any other action, so it never
        // carries a web address that came from the picture rather than from the question.
        let text = LinkGuard.neutralize(answer.plainText, userWords: [question ?? ""], word: l.t("ios.guide.linkWord"))
        return .text(UTF16Text.prefix(text, Self.maxAnswerChars))
    }
}
