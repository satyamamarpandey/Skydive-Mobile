import Foundation
import GuideCore
import SwiftUI

/// Builds the real implementations behind the GuideCore protocols and owns the view models. Views read from it and call it;
/// every model's `onChange` bumps `revision`, which makes SwiftUI redraw. Not compiled locally; verified only by the macOS workflow.
@MainActor
final class AppEnvironment: ObservableObject {
    @Published private(set) var revision = 0

    let settings: SettingsStore
    let vault: KeyVault
    let consent: ConsentLedger
    let saved: SavedAnswerStore
    let frameStore: FrameStore
    let onboarding: OnboardingModel
    let provider: ProviderSettingsModel
    let language: LanguageModel
    let explain: ExplainModel
    let coordinator: SessionCoordinator

    init() {
        let defaults = UserDefaultsStore()
        let clock = SystemSessionClock()
        let settings = SettingsStore(store: defaults)
        let vault = KeyVault(store: KeychainSecretStore())
        let consent = ConsentLedger(store: defaults, clock: clock)
        let saved = SavedAnswerStore(store: defaults, clock: clock)
        let language = LanguageModel(settings: settings, deviceLanguages: Locale.preferredLanguages)
        let client = RoutingModelClient(real: ProviderModelClient(transport: URLSessionTransport()))
        // The App Group container is missing only when the entitlement is (a misconfigured build): fall back to a temporary
        // folder so the app still runs; the broadcast cannot share frames in that case.
        let root = SharedIdentity.container?.path ?? NSTemporaryDirectory()
        let frames = FrameStore(fileSystem: FileManagerFileSystem(), root: root, clock: clock)
        frames.deleteAll() // frames never outlive a session, and never survive an app start

        self.settings = settings; self.vault = vault; self.consent = consent; self.saved = saved; self.frameStore = frames
        self.language = language
        self.onboarding = OnboardingModel(settings: settings, vault: vault)
        self.provider = ProviderSettingsModel(settings: settings, vault: vault)
        self.explain = ExplainModel(settings: settings, vault: vault, consent: consent, client: client, saved: saved, localizer: { language.localizer })
        self.coordinator = SessionCoordinator(clock: clock, frames: frames, model: client, consent: consent, settings: settings, vault: vault,
                                              localizer: { language.localizer })
        let redraw: () -> Void = { [weak self] in self?.bump() }
        onboarding.onChange = redraw; provider.onChange = redraw; language.onChange = redraw; explain.onChange = redraw
        coordinator.onChange = redraw
    }

    var l: Localizer { language.localizer }
    func t(_ key: String, _ params: [String: String] = [:]) -> String { l.t(key, params) }
    func bump() { revision += 1 }
}

