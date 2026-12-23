import Foundation
import GuideCore
import SwiftUI

/// Builds the real implementations behind the GuideCore protocols and owns the view models. Views read from it and call it;
/// every model's `onChange` bumps `revision`, which makes SwiftUI redraw. Not compiled locally; verified only by the macOS workflow.
@MainActor
final class AppEnvironment: ObservableObject {
    /// One environment for the whole process. A Live Activity button or a Shortcut can start the app in the background, before any
    /// scene exists; they reach the same session through this instance (`UpdraftApp.init` creates it at launch).
    static let shared = AppEnvironment()

    @Published private(set) var revision = 0
    /// Set when the app comes to the front after an App Intent queued something; the guide tab takes it and clears it.
    @Published var pendingFromIntent: PendingIntentAction?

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
    let pip = PipPointerController()
    /// What an App Intent left for the app to do when it is next in front.
    let pending: PendingIntentStore
    let intentRunner: ScreenshotIntentRunner
    /// The optional account (docs/ACCOUNTS-SPEC): nil unless the build has a configuration, and then nothing of it exists: no screen, no request, no string.
    /// The rest of the app never reads it to decide anything (AC1); it only learns "an account screen is about to open" and "is open: yes or no".
    let account: AccountEnvironment?

    init() {
        // the App Group's defaults, shared with the share extension and the widgets; in memory if the entitlement is missing
        let defaults: KeyValueStore = UserDefaultsStore.shared() ?? InMemoryKeyValueStore()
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
        frames.setHold(false) // and a "an account screen is open" marker left by an app that was killed means nothing now

        self.settings = settings; self.vault = vault; self.consent = consent; self.saved = saved; self.frameStore = frames
        self.language = language
        self.onboarding = OnboardingModel(settings: settings, vault: vault)
        self.provider = ProviderSettingsModel(settings: settings, vault: vault)
        self.explain = ExplainModel(settings: settings, vault: vault, consent: consent, client: client, saved: saved, localizer: { language.localizer })
        let pending = PendingIntentStore(store: defaults, clock: clock)
        self.pending = pending
        self.intentRunner = ScreenshotIntentRunner(settings: { settings.value }, vault: vault, consent: consent, client: client, pending: pending,
                                                   localizer: { language.localizer })
        self.coordinator = SessionCoordinator(clock: clock, frames: frames, model: client, consent: consent, settings: settings, vault: vault,
                                              flag: SessionFlagStore(store: defaults, clock: clock), localizer: { language.localizer })
        // the account: only when the build was configured for it. An account screen stops the guide session, asks the broadcast to finish and makes the frames
        // that still arrive be dropped unread (AC8, AC12); the session is ended through its normal Stop path before the latch is granted.
        let account = AccountEnvironment(info: Bundle.main.infoDictionary ?? [:], bundleId: Bundle.main.bundleIdentifier ?? "", defaults: defaults)
        self.account = account
        if let account {
            let notifier = DarwinNotifier()
            account.beforeHold.append { [weak coordinator = self.coordinator] in
                coordinator?.stop()
                notifier.post(DarwinNotice.stop(group: SharedIdentity.appGroup))
            }
            account.heldChanged.append { [frames] held in frames.setHold(held) }
            account.runActive = { [weak coordinator = self.coordinator] in coordinator?.isRunActive ?? false }
        }
        let redraw: () -> Void = { [weak self] in self?.bump() }
        onboarding.onChange = redraw; provider.onChange = redraw; language.onChange = redraw; explain.onChange = redraw
        coordinator.onChange = redraw
        let hub = ControlHub.shared
        hub.handler = { [weak self] command in self?.coordinator.control(command) }
        hub.openGuide = { [weak self] in self?.bump() }
        coordinator.onSessionUpdate = { [weak self] in
            guard let self else { return }
            self.pip.update(settings: self.settings.value, snapshot: self.coordinator.snapshot, replay: self.coordinator.replay)
        }
    }

    /// Does what an App Intent queued. Called each time the app becomes active.
    func consumePending() -> PendingIntentAction? { pending.take() }

    var l: Localizer { language.localizer }
    func t(_ key: String, _ params: [String: String] = [:]) -> String { l.t(key, params) }
    func bump() {
        revision += 1
        pip.update(settings: settings.value, snapshot: coordinator.snapshot, replay: coordinator.replay) // the setting may have changed
    }
}

