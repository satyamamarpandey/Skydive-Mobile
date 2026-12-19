import Foundation

// View models of the app shell (phase I2). They hold no SwiftUI and no Apple framework: the app wraps each in an
// `ObservableObject` that republishes `onChange`. Every user-visible sentence comes from a `Localizer`.

// MARK: - Onboarding

public final class OnboardingModel {
    public enum Step: Int, CaseIterable, Equatable, Sendable { case welcome, privacy, provider, ready }

    public private(set) var step: Step = .welcome
    public private(set) var finished = false
    public var onChange: (() -> Void)?
    private let settings: SettingsStore
    private let vault: KeyVault

    public init(settings: SettingsStore, vault: KeyVault) { self.settings = settings; self.vault = vault }

    public var isFirst: Bool { step == .welcome }
    public var isLast: Bool { step == .ready }

    /// The provider step needs a usable choice: the demo, a provider with no key, or one whose key is saved.
    public var canContinue: Bool {
        guard step == .provider else { return true }
        let s = settings.value
        guard let p = Providers.table[s.provider] else { return false }
        return !p.needsKey || vault.hasKey(for: s.provider)
    }

    public func next() {
        guard canContinue, let n = Step(rawValue: step.rawValue + 1) else { return }
        step = n; onChange?()
    }
    public func back() {
        guard let p = Step(rawValue: step.rawValue - 1) else { return }
        step = p; onChange?()
    }
    /// Marks onboarding done (only from the last step).
    public func finish() {
        guard isLast, canContinue else { return }
        settings.update { $0.onboardingDone = true }
        finished = true; onChange?()
    }
    public var progress: Double { Double(step.rawValue + 1) / Double(Step.allCases.count) }
}

// MARK: - Provider and key

public final class ProviderSettingsModel {
    public enum Notice: Equatable, Sendable { case none, keySaved, keyForgotten, keyEmpty, keyInvalid, keychainFailed, baseUrlInvalid }

    public private(set) var notice: Notice = .none
    public var keyDraft = ""
    public var onChange: (() -> Void)?
    private let settings: SettingsStore
    private let vault: KeyVault

    public init(settings: SettingsStore, vault: KeyVault) { self.settings = settings; self.vault = vault }

    public var providers: [ProviderInfo] { Providers.offered.compactMap { Providers.table[$0] } }
    public var current: AppSettings { settings.value }
    public var info: ProviderInfo? { Providers.table[settings.value.provider] }
    public var needsKey: Bool { info?.needsKey ?? false }
    public var keySaved: Bool { vault.hasKey(for: settings.value.provider) }
    public var takesAddress: Bool { info?.local == true && settings.value.provider != "demo" }

    public func select(_ provider: String) {
        guard Providers.offered.contains(provider) else { return }
        settings.update { $0.provider = provider; $0.baseUrl = ""; $0.model = "" }
        keyDraft = ""; notice = .none; onChange?()
    }

    public func setModel(_ m: String) { settings.update { $0.model = m }; onChange?() }

    public func setBaseUrl(_ u: String) {
        let trial: AppSettings = { var t = settings.value; t.baseUrl = jsTrim(u); return t }()
        if trial.baseUrlProblem != nil { notice = .baseUrlInvalid; onChange?(); return }
        settings.update { $0.baseUrl = u }
        notice = .none; onChange?()
    }

    /// Saves `keyDraft` for the current provider and clears the draft either way so the key does not linger in a text field.
    public func saveKey() {
        let provider = settings.value.provider
        defer { keyDraft = ""; onChange?() }
        do { try vault.save(keyDraft, for: provider); notice = .keySaved }
        catch KeyVault.Failure.empty { notice = .keyEmpty }
        catch KeyVault.Failure.invalid { notice = .keyInvalid }
        catch { notice = .keychainFailed }
    }

    public func forgetKey() {
        do { try vault.forget(provider: settings.value.provider); notice = .keyForgotten } catch { notice = .keychainFailed }
        onChange?()
    }

    /// The configuration for a request, or nil when a key is missing or the address is not allowed.
    public func config() -> ProviderConfig? {
        let s = settings.value
        guard let p = Providers.table[s.provider], s.baseUrlProblem == nil else { return nil }
        let key = vault.key(for: s.provider) ?? ""
        if p.needsKey && key.isEmpty { return nil }
        return ProviderConfig(provider: s.provider, model: s.model, key: key, baseUrl: s.baseUrl)
    }

    public func noticeText(_ l: Localizer) -> String {
        switch notice {
        case .none: return ""
        case .keySaved: return l.t("ios.settings.keySaved")
        case .keyForgotten: return l.t("ios.settings.keyForgotten")
        case .keyEmpty: return l.t("ios.settings.keyEmpty")
        case .keyInvalid: return l.t("ios.settings.keyInvalid")
        case .keychainFailed: return l.t("ios.settings.keychainFailed")
        case .baseUrlInvalid: return l.t("ios.settings.baseUrlInvalid")
        }
    }

    /// The sentence that says where the request and the key go (shown on the settings screen and in the consent sheet).
    public func egressText(_ l: Localizer) -> String {
        let s = settings.value
        return Providers.egress(s.provider, s.baseUrl, l)
    }
}

// MARK: - Consent

/// What the consent sheet shows. Nil when no consent is needed.
public struct ConsentPrompt: Equatable, Sendable {
    public enum Kind: Equatable, Sendable { case host, broadcast, intentStart }
    public var kind: Kind
    public var host: String
    public var title: String
    public var body: String
    public var allow: String
    public var decline: String
    /// The goal a Shortcut or Siri supplied, shown on the start sheet (empty for the other kinds).
    public var goal: String = ""

    public static func make(provider: String, baseUrl: String, ledger: ConsentLedger, _ l: Localizer) -> ConsentPrompt? {
        guard let host = ConsentLedger.consentHost(provider: provider, baseUrl: baseUrl), !ledger.isGranted(host: host) else { return nil }
        let local = Providers.table[provider]?.local == true
        return ConsentPrompt(kind: .host, host: host, title: l.t("ios.consent.title", ["host": host]),
                             body: l.t(local ? "ios.consent.bodyLocalServer" : "ios.consent.body", ["host": host]) + "\n\n" + Providers.egress(provider, baseUrl, l),
                             allow: l.t("ios.consent.allow", ["host": host]), decline: l.t("ios.consent.decline"))
    }

    /// The sheet that shows a goal left by a Shortcut or Siri. Allow here is the person's own Start tap: an intent never starts a session.
    public static func intentStart(goal: String, _ l: Localizer) -> ConsentPrompt {
        var p = ConsentPrompt(kind: .intentStart, host: "", title: l.t("ios.intent.start.title"), body: l.t("ios.intent.start.body"),
                              allow: l.t("ios.intent.start.allow"), decline: l.t("ios.consent.decline"))
        p.goal = goal
        return p
    }

    /// The sheet before a broadcast session starts: it says plainly that everything on the screen is visible (docs/NATIVE-APPS-SPEC.md 8.5).
    public static func broadcast(host: String?, _ l: Localizer) -> ConsentPrompt {
        let target = host ?? ""
        return ConsentPrompt(kind: .broadcast, host: target, title: l.t("ios.consent.broadcast.title"),
                             // nil only for the demo, which sends nothing; a server on this iPhone is named like any other host
                             body: host == nil ? l.t("ios.consent.broadcast.bodyLocal") : l.t("ios.consent.broadcast.body", ["host": target]),
                             allow: l.t("ios.consent.broadcast.start"), decline: l.t("ios.consent.decline"))
    }
}

// MARK: - Language

public final class LanguageModel {
    public static let nativeNames: [String: String] = [
        "en": "English", "es": "Español", "hi": "हिन्दी", "pt-BR": "Português (Brasil)", "id": "Bahasa Indonesia", "ar": "العربية", "fr": "Français",
        "bn": "বাংলা", "ru": "Русский", "ja": "日本語", "zh-Hans": "简体中文", "de": "Deutsch", "tr": "Türkçe", "ur": "اردو",
    ]
    private let settings: SettingsStore
    private let deviceLanguages: [String]
    public var onChange: (() -> Void)?

    public init(settings: SettingsStore, deviceLanguages: [String]) { self.settings = settings; self.deviceLanguages = deviceLanguages }

    /// (tag, name in its own language), in the app's fixed order.
    public var choices: [(tag: String, name: String)] { I18n.supported.map { ($0, Self.nativeNames[$0] ?? $0) } }
    /// "" means "same as the iPhone".
    public var selection: String { settings.value.language }
    public var effectiveTag: String { I18n.pickLocale(settings.value.language.isEmpty ? nil : settings.value.language, deviceLanguages) }
    public var isRightToLeft: Bool { I18n.isRtl(effectiveTag) }
    public var localizer: Localizer { Localizer.native(effectiveTag) }

    public func select(_ tag: String) {
        guard tag.isEmpty || I18n.supported.contains(tag) else { return }
        settings.update { $0.language = tag }
        onChange?()
    }
}

// MARK: - Explain a screenshot

public enum ExplainLimits {
    public static let maxEdge = 1_568
    public static let maxJPEGBytes = 4_000_000
    public static let jpegQuality = 0.7
}

/// Routes the demo provider to the scripted client and everything else to the real one.
public struct RoutingModelClient: ModelClient {
    private let real: ModelClient
    public init(real: ModelClient) { self.real = real }
    public func stream(_ cfg: ProviderConfig, _ req: ModelRequest) -> AsyncThrowingStream<String, Error> {
        cfg.provider == "demo" ? DemoModelClient().stream(cfg, req) : real.stream(cfg, req)
    }
}

/// One request to the model about one picture, and the reading of its reply. Shared by the explain screen, the share
/// extension and the screenshot intent. The caller has already checked key and consent: this never does, and never writes anything.
public enum ExplainEngine {
    /// `(nil, answer)` with a non-empty answer, or a failure.
    public static func perform(frame image: Frame, question: String, settings s: AppSettings, key: String, client: ModelClient, localizer l: Localizer) async -> (ExplainModel.Failure?, GuideAnswer) {
        let q = jsTrim(question).isEmpty ? l.t("ios.explain.defaultQuestion") : UTF16Text.prefix(jsTrim(question), 500)
        let turn = TurnInput(task: q, screen: ScreenInfo(kind: .photo, width: Double(image.width), height: Double(image.height)), turn: 0, language: l.tag)
        let req = ModelRequest(system: Prompts.system(.guide), messages: [ChatMessage(role: "user", content: Prompts.turnMessage(turn))],
                               image: ImageAttachment(mime: "image/jpeg", base64: Data(image.jpeg).base64EncodedString()), maxTokens: 900)
        let cfg = ProviderConfig(provider: s.provider, model: s.model, key: key, baseUrl: s.baseUrl)
        let reader = GuideReplyReader(width: Double(image.width), height: Double(image.height), strings: LocationPhrase.Strings(l),
                                      userWords: [question], linkWord: l.t("ios.guide.linkWord"))
        var result = GuideAnswer()
        do {
            for try await piece in client.stream(cfg, req) {
                try Task.checkCancellation()
                for e in reader.feed(piece) { result.apply(e) }
            }
            for e in reader.finish() { result.apply(e) }
        } catch is CancellationError { return (.model("cancelled"), result) }
        catch { return (.model(Providers.redact("\(error)", key)), result) }
        if result.isEmpty, !reader.prose.isEmpty { result.written = ModelText.clean(reader.prose.joined(separator: "\n"), max: ModelText.answerMax) }
        if result.isEmpty { return (.noAnswer, result) }
        return (nil, result)
    }
}

public final class ExplainModel {
    public enum State: Equatable, Sendable {
        case idle
        case ready
        case asking
        case answered
        case needsKey(provider: String)
        case needsConsent(host: String)
        case failed(Failure)
    }
    public enum Failure: Equatable, Sendable { case noImage, notImage, tooBig, noAnswer, model(String) }

    public private(set) var state: State = .idle
    public private(set) var image: Frame?
    public private(set) var answer: GuideAnswer?
    public private(set) var saved: SavedAnswer?
    public var question = ""
    public var onChange: (() -> Void)?

    private let settings: SettingsStore
    private let vault: KeyVault
    private let consent: ConsentLedger
    private let client: ModelClient
    private let store: SavedAnswerStore
    private let localizer: () -> Localizer
    private var cancelRun: (() -> Void)?

    public init(settings: SettingsStore, vault: KeyVault, consent: ConsentLedger, client: ModelClient, saved: SavedAnswerStore, localizer: @escaping () -> Localizer) {
        self.settings = settings; self.vault = vault; self.consent = consent; self.client = client; self.store = saved; self.localizer = localizer
    }

    /// Takes a picture the app already scaled and encoded (JPEG). Rejects anything that is not a JPEG or is too large.
    public func setImage(_ frame: Frame?) {
        answer = nil; saved = nil
        guard let frame else { image = nil; state = .idle; changed(); return }
        if frame.jpeg.count < 4 || frame.jpeg[0] != 0xFF || frame.jpeg[1] != 0xD8 || frame.width <= 0 || frame.height <= 0 { image = nil; state = .failed(.notImage) }
        else if frame.jpeg.count > ExplainLimits.maxJPEGBytes { image = nil; state = .failed(.tooBig) }
        else { image = frame; state = .ready }
        changed()
    }

    public func allowHostAndAsk(_ host: String) async {
        consent.grant(host: host)
        await ask()
    }

    public func cancel() { cancelRun?(); cancelRun = nil; if state == .asking { state = image == nil ? .idle : .ready; changed() } }

    public func ask() async {
        guard state != .asking else { return }
        guard let image else { state = .failed(.noImage); changed(); return }
        let s = settings.value
        guard let info = Providers.table[s.provider], s.baseUrlProblem == nil else { state = .failed(.model("address")); changed(); return }
        let key = vault.key(for: s.provider) ?? ""
        if info.needsKey && key.isEmpty { state = .needsKey(provider: s.provider); changed(); return }
        if let host = ConsentLedger.consentHost(provider: s.provider, baseUrl: s.baseUrl), !consent.isGranted(host: host) { state = .needsConsent(host: host); changed(); return }

        state = .asking; answer = nil; saved = nil; changed()
        let l = localizer()
        let q = question, client = self.client
        let run = Task { await ExplainEngine.perform(frame: image, question: q, settings: s, key: key, client: client, localizer: l) }
        cancelRun = { run.cancel() }
        let (failure, result) = await run.value
        cancelRun = nil
        if state != .asking { return } // cancelled meanwhile
        if let failure { state = .failed(failure); changed(); return }
        answer = result; state = .answered; changed()
    }

    /// Saves the current answer (words only).
    public func save() {
        guard let answer, saved == nil else { return }
        saved = store.add(question: jsTrim(question), answer: answer)
        changed()
    }

    /// The sentence for the current state, in the user's language. Empty when there is nothing to say.
    public func statusText() -> String {
        let l = localizer()
        switch state {
        case .idle, .ready, .answered: return ""
        case .asking: return l.t("ios.explain.thinking")
        case .needsKey(let p): return l.t("ios.explain.needKey", ["provider": Providers.label(p, l)])
        case .needsConsent(let h): return l.t("ios.consent.title", ["host": h])
        case .failed(let f):
            switch f {
            case .noImage: return l.t("ios.explain.noImage")
            case .notImage: return l.t("ui.photo.notImage")
            case .tooBig: return l.t("ios.explain.imageTooBig")
            case .noAnswer: return l.t("ios.explain.noAnswer")
            case .model(let m): return l.t("ios.explain.failed", ["reason": ModelText.clean(m, max: 300)])
            }
        }
    }

    private func changed() { onChange?() }
}
