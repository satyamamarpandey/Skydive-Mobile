import Foundation

/// How often the guide looks at the screen (docs/NATIVE-APPS-SPEC.md 8.3).
public enum Pacing: String, Codable, Equatable, Sendable, CaseIterable {
    /// A picture is sent when the user says "next" or taps Next.
    case onRequest
    /// A picture is sent when the screen has been still for 600 ms after a change, at most one every 3 s.
    case followMe
}

/// Everything the user can set, except keys (Keychain) and consent (`ConsentLedger`). Stored as one JSON value.
public struct AppSettings: Codable, Equatable, Sendable {
    public var provider: String = "demo"
    public var model: String = ""
    public var baseUrl: String = ""
    /// A tag from `I18n.supported`, or "" for the iPhone's language.
    public var language: String = ""
    /// A tag from `VoiceText.speechLangs`, or "" to derive it from the language.
    public var speechLang: String = ""
    public var pacing: Pacing = .onRequest
    public var voiceOn: Bool = true
    public var onboardingDone: Bool = false
    /// The user accepted that iOS may send audio to Apple's speech service when on-device recognition is missing.
    public var networkSpeechAllowed: Bool = false
    /// Phase I8: show the marked picture in a small Picture-in-Picture window during a session. Off until the user turns it on.
    public var pipPointer: Bool = false

    public init() {}

    /// Every key is optional on load, so a value stored by an older version (without `pipPointer`, say) keeps the rest of the
    /// settings instead of being thrown away.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let d = AppSettings()
        provider = try c.decodeIfPresent(String.self, forKey: .provider) ?? d.provider
        model = try c.decodeIfPresent(String.self, forKey: .model) ?? d.model
        baseUrl = try c.decodeIfPresent(String.self, forKey: .baseUrl) ?? d.baseUrl
        language = try c.decodeIfPresent(String.self, forKey: .language) ?? d.language
        speechLang = try c.decodeIfPresent(String.self, forKey: .speechLang) ?? d.speechLang
        pacing = try c.decodeIfPresent(Pacing.self, forKey: .pacing) ?? d.pacing
        voiceOn = try c.decodeIfPresent(Bool.self, forKey: .voiceOn) ?? d.voiceOn
        onboardingDone = try c.decodeIfPresent(Bool.self, forKey: .onboardingDone) ?? d.onboardingDone
        networkSpeechAllowed = try c.decodeIfPresent(Bool.self, forKey: .networkSpeechAllowed) ?? d.networkSpeechAllowed
        pipPointer = try c.decodeIfPresent(Bool.self, forKey: .pipPointer) ?? d.pipPointer
    }

    /// The same value with anything invalid replaced by its default. Applied on every load, so a hand-edited or corrupt
    /// store can never produce a provider or address the request rules would refuse.
    public func sanitized() -> AppSettings {
        var s = self
        if !Providers.offered.contains(s.provider) { s.provider = "demo" }
        if !(s.language.isEmpty || I18n.supported.contains(s.language)) { s.language = "" }
        s.speechLang = VoiceText.validSpeechLang(s.speechLang)
        s.model = UTF16Text.prefix(jsTrim(s.model), 100)
        s.baseUrl = jsTrim(s.baseUrl)
        if s.baseUrlProblem != nil { s.baseUrl = "" }
        return s
    }

    /// Why the address cannot be used, or nil. Only the local-server providers take an address of their own.
    public var baseUrlProblem: String? {
        guard Providers.table[provider]?.local == true, !baseUrl.isEmpty else { return nil }
        var base = baseUrl
        while base.hasSuffix("/") { base.removeLast() }
        do { try Providers.assertBaseUrl(provider, baseUrl); try Providers.assertSameTarget(base + "/chat/completions", as: base) } catch { return "\(error)" }
        return nil
    }
}

extension Providers {
    /// The providers the iOS app offers, in menu order. `nano` (Chrome's built-in model) is never offered.
    public static let offered: [String] = ["demo", "openai", "anthropic", "gemini", "openrouter", "ollama", "custom"]
}

/// Loads and saves `AppSettings` in a `KeyValueStore`.
public final class SettingsStore: @unchecked Sendable {
    public static let storageKey = "updraft.settings.v1"
    private let store: KeyValueStore
    private let lock = NSLock()
    private var current: AppSettings

    public init(store: KeyValueStore) {
        self.store = store
        if let d = store.data(forKey: Self.storageKey), let s = try? JSONDecoder().decode(AppSettings.self, from: d) { current = s.sanitized() }
        else { current = AppSettings() }
    }

    public var value: AppSettings { lock.lock(); defer { lock.unlock() }; return current }

    /// Changes the settings, sanitises them and writes them. Returns the stored value.
    @discardableResult
    public func update(_ change: (inout AppSettings) -> Void) -> AppSettings {
        lock.lock(); defer { lock.unlock() }
        var next = current
        change(&next)
        next = next.sanitized()
        current = next
        if let d = try? JSONEncoder().encode(next) { store.set(d, forKey: Self.storageKey) }
        return next
    }

    /// The language the app shows: the setting, else the iPhone's preferred languages, else English.
    public func localizer(deviceLanguages: [String]) -> Localizer {
        Localizer.native(I18n.pickLocale(value.language.isEmpty ? nil : value.language, deviceLanguages))
    }
}
