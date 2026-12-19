import Foundation

// The share extension (docs/NATIVE-APPS-SPEC.md 8.2, 8.5, phase I7): "Explain with Updraft" from the share sheet, with the
// answer shown inside the extension. `ShareViewController` only loads the image, hosts a SwiftUI view and calls this file.
//
// The rule that matters: the API key is read through the shared Keychain access group and nowhere else. The extension has no
// copy of the key, cannot write or delete one, and refuses to run with a store that does not say which group it reads.

/// A secret store that knows which Keychain access group it reads. `KeychainSecretStore` is one.
public protocol GroupedSecretStore: SecretStore {
    var accessGroup: String? { get }
}

public final class InMemoryGroupedSecretStore: GroupedSecretStore, @unchecked Sendable {
    private let inner = InMemorySecretStore()
    public let accessGroup: String?
    public init(accessGroup: String?) { self.accessGroup = accessGroup }
    public func read(account: String) throws -> String? { try inner.read(account: account) }
    public func write(_ secret: String, account: String) throws { try inner.write(secret, account: account) }
    public func delete(account: String) throws { try inner.delete(account: account) }
}

/// The only secret store the share extension is given: read-only, and only through the one shared group.
public final class SharedGroupKeyReader: SecretStore, @unchecked Sendable {
    private let inner: GroupedSecretStore
    private let expectedGroup: String

    public init(_ inner: GroupedSecretStore, expectedGroup: String) { self.inner = inner; self.expectedGroup = expectedGroup }

    public func read(account: String) throws -> String? {
        guard !expectedGroup.isEmpty, inner.accessGroup == expectedGroup else {
            throw SecretStoreError("The key can only be read through the shared Keychain group.")
        }
        return try inner.read(account: account)
    }

    public func write(_ secret: String, account: String) throws { throw SecretStoreError("The share extension cannot save a key.") }
    public func delete(account: String) throws { throw SecretStoreError("The share extension cannot delete a key.") }

    /// A `KeyVault` over this reader. Its `save` and `forget` throw.
    public static func vault(_ store: GroupedSecretStore, expectedGroup: String) -> KeyVault {
        KeyVault(store: SharedGroupKeyReader(store, expectedGroup: expectedGroup))
    }
}

public enum ShareInput {
    /// The raw size above which the extension does not even decode the picture. An extension is killed at a small memory limit.
    public static let maxInputBytes = 25_000_000

    /// Type identifiers of images the extension can read, best first.
    public static let imageTypes = ["public.png", "public.jpeg", "public.heic", "public.heif", "public.tiff", "com.compuserve.gif", "org.webmproject.webp", "public.image"]

    /// The first of an item's type identifiers that is an image, in the order of `imageTypes`.
    public static func preferredImageType(from identifiers: [String]) -> String? {
        let have = Set(identifiers)
        return imageTypes.first { have.contains($0) }
    }

    public static func acceptsSize(_ bytes: Int) -> Bool { bytes > 0 && bytes <= maxInputBytes }
}

public enum ShareReadiness: Equatable, Sendable {
    case ready
    case needsOnboarding
    case needsKey(provider: String)
    case needsConsent(host: String)
    case badAddress
}

/// One run of "Explain with Updraft": wraps the same `ExplainModel` as the app, over the settings and consent in the App Group
/// and a key reader that can only read.
public final class ShareFlow {
    public let explain: ExplainModel
    private let settings: SettingsStore
    private let vault: KeyVault
    private let consent: ConsentLedger
    private let localizer: () -> Localizer

    public init(settings: SettingsStore, vault: KeyVault, consent: ConsentLedger, client: ModelClient, saved: SavedAnswerStore, localizer: @escaping () -> Localizer) {
        self.settings = settings; self.vault = vault; self.consent = consent; self.localizer = localizer
        explain = ExplainModel(settings: settings, vault: vault, consent: consent, client: client, saved: saved, localizer: localizer)
    }

    public func readiness() -> ShareReadiness {
        let s = settings.value
        if !s.onboardingDone { return .needsOnboarding }
        guard let info = Providers.table[s.provider], s.baseUrlProblem == nil else { return .badAddress }
        if info.needsKey && !vault.hasKey(for: s.provider) { return .needsKey(provider: s.provider) }
        if let host = ConsentLedger.consentHost(provider: s.provider, baseUrl: s.baseUrl), !consent.isGranted(host: host) { return .needsConsent(host: host) }
        return .ready
    }

    /// The consent prompt to show when `readiness()` is `.needsConsent`: the same text as the app's sheet.
    public func consentPrompt() -> ConsentPrompt? {
        let s = settings.value
        return ConsentPrompt.make(provider: s.provider, baseUrl: s.baseUrl, ledger: consent, localizer())
    }

    /// Gives the model the picture. Nothing is sent until `ask`.
    public func load(_ frame: Frame?) { explain.setImage(frame) }

    /// Sends the picture, but only when `readiness()` is `.ready`; otherwise says what is missing and sends nothing.
    public func ask() async {
        guard case .ready = readiness() else { return }
        await explain.ask()
    }

    /// The user tapped Allow on the consent prompt. Allows exactly the host the prompt named, then asks.
    public func allowAndAsk(_ prompt: ConsentPrompt) async {
        guard prompt.kind == .host, case .needsConsent(let host) = readiness(), host == prompt.host else { return }
        await explain.allowHostAndAsk(host)
    }

    /// The sentence for the current situation, in the user's language; empty when the answer or the picture is showing.
    public func statusText() -> String {
        let l = localizer()
        switch readiness() {
        case .needsOnboarding: return l.t("ios.share.needsOnboarding")
        case .needsKey(let p): return l.t("ios.explain.needKey", ["provider": Providers.label(p, l)])
        case .needsConsent(let h): return l.t("ios.consent.title", ["host": h])
        case .badAddress: return l.t("ios.settings.baseUrlInvalid")
        case .ready: return explain.statusText()
        }
    }
}
