import AVFoundation
import Foundation
import GuideCore
import SwiftUI
import UIKit

/// Wires one `GuideSession` to the phone: the audio session that keeps the app alive, the microphone and the speaker, the
/// Darwin notifications from the broadcast extension, and a timer for the session's own deadlines. All decisions are in
/// GuideCore; this class only connects. Not compiled locally; verified only by the macOS workflow.
@MainActor
final class SessionCoordinator: ObservableObject, SessionSink {
    @Published private(set) var snapshot = SessionSnapshot()
    @Published private(set) var replay: ReplayItem?
    /// What voice input can do right now (nil until a session has started).
    @Published private(set) var voiceDecision: SpeechInputPolicy.Decision?
    @Published private(set) var micDenied = false
    var onChange: (() -> Void)?
    /// Called after every session change, for things that follow the session (the pointer window).
    var onSessionUpdate: (() -> Void)?

    private let session: GuideSession
    private let flag: SessionFlagStore
    private let liveActivity: LiveActivityController
    private let dispatcher: ControlDispatcher
    private let clock: SessionClock
    private let frames: FrameStore
    private let settings: SettingsStore
    private let localizer: () -> Localizer
    private let speech = SpeechSynthesizerOutput()
    private let audio = AudioSessionController()
    private let recognizer = SpeechRecognizerController()
    private var observers: [DarwinObserver] = []
    private var tick: Task<Void, Never>?
    private var audioActive = false
    private var tornDown = true

    init(clock: SessionClock, frames: FrameStore, model: ModelClient, consent: ConsentLedger, settings: SettingsStore, vault: KeyVault, flag: SessionFlagStore, localizer: @escaping () -> Localizer) {
        self.clock = clock; self.frames = frames; self.settings = settings; self.localizer = localizer; self.flag = flag
        flag.set(active: false) // a flag left by an earlier run means nothing now
        liveActivity = LiveActivityController(clock: clock)
        let session = GuideSession(clock: clock, frames: frames, model: model, speech: speech, consent: consent, settings: settings, vault: vault, localizer: localizer)
        self.session = session
        dispatcher = ControlDispatcher(session: session, settings: { settings.value }, consent: consent, notifier: DarwinNotifier(), group: SharedIdentity.appGroup)
        session.sink = self
        audio.onInterruption = { [weak self] began in self?.session.audioInterrupted(began: began) }
        recognizer.onPartial = { [weak self] text in self?.session.heardPartial(text) }
        // the guide finished speaking: a moment later a new recognition begins, so that its own voice is not part of what the person says next (R10)
        session.onSpeechFinishedNaturally = { [weak self] in self?.restartRecognitionSoon() }
        recognizer.onFinal = { [weak self] text in self?.session.heard(final: text) }
        recognizer.onListening = { [weak self] on in self?.session.setListening(on) }
    }

    // MARK: control (called by the views)

    func begin(goal: String) -> GuideSession.StartResult {
        let result = session.start(goal: goal)
        guard result == .started else { return result }
        tornDown = false
        do { try audio.activate(); audioActive = true } catch { /* the session still works by text; the Live Activity will say so */ }
        let group = SharedIdentity.appGroup
        observers = [
            DarwinObserver(name: DarwinNotice.frame(group: group)) { [weak self] in self?.session.frameArrived() },
            DarwinObserver(name: DarwinNotice.started(group: group)) { [weak self] in self?.session.broadcastStarted() },
            DarwinObserver(name: DarwinNotice.ended(group: group)) { [weak self] in self?.session.broadcastEnded() },
            DarwinObserver(name: DarwinNotice.stopRequested(group: group)) { [weak self] in self?.session.stop() },
        ]
        // A broadcast that is already running (started from Control Center before the goal was given) has written a frame and
        // keeps its state fresh. Pictures left by a broadcast that is gone (the extension was killed) are deleted, never adopted.
        if frames.isLive(nowMs: clock.nowMs) { session.broadcastStarted() } else { frames.purgeIfDead(nowMs: clock.nowMs) }
        return result
    }

    /// A button on the Live Activity or in Control Center. The dispatcher decides (Next needs an allowed host; Stop always works).
    func control(_ command: ControlCommand) { dispatcher.handle(command) }

    /// A session is going (not idle, not ended): the account's daily check waits for it (docs/ACCOUNTS-SPEC 3.7).
    var isRunActive: Bool { session.isActive }

    func acknowledgeBroadcast() { session.acknowledgeBroadcast() }
    func hostConsentGranted() { session.hostConsentGranted() }
    func next() { session.userAskedNext() }
    func repeatStep() { session.repeatStep() }
    func stop() { session.stop() }
    func setSuspended(_ on: Bool) { session.setSuspended(on) }

    /// The app came to the front: delete pictures a dead broadcast left in the App Group (a running one is left alone).
    func purgeDeadFrames() { frames.purgeIfDead(nowMs: clock.nowMs) }

    /// Starts the microphone if the user turned voice on and the language can be recognised (on the device, or over the
    /// network after the disclosure). Returns what the view must do next.
    func startListening() async -> SpeechInputPolicy.Decision {
        let s = settings.value
        guard s.voiceOn else { return .unavailable }
        let tag = VoiceText.speechTag(s.speechLang, localizer().tag, Locale.preferredLanguages.first ?? "")
        let d = SpeechRecognizerController.decision(speechTag: tag, networkAllowed: s.networkSpeechAllowed)
        voiceDecision = d
        guard d == .onDevice || d == .network else { return d }
        guard await SpeechRecognizerController.requestPermissions() else { micDenied = true; return .unavailable }
        do { try recognizer.start(speechTag: tag, onDevice: d == .onDevice) } catch { return .unavailable }
        return d
    }

    // MARK: session callbacks

    func sessionChanged(_ s: SessionSnapshot) {
        snapshot = s
        replay = session.replay
        scheduleTick(s.nextTickMs)
        flag.set(active: s.phase != .idle && !isEnded(s.phase))
        liveActivity.apply(s, localizer: localizer())
        if case .ended = s.phase, !tornDown {
            tornDown = true
            recognizer.stop()
            observers = []
            tick?.cancel(); tick = nil
            // Always ask the extension to stop, also when the session ended because "the broadcast ended": that news arrives as a
            // Darwin notification, which any app can post. If it was false the broadcast would go on recording with no session;
            // if it was true nobody is listening and the post does nothing.
            DarwinNotifier().post(DarwinNotice.stop(group: SharedIdentity.appGroup))
        }
        if !s.audioNeeded, audioActive, case .ended = s.phase { audio.deactivate(); audioActive = false }
        onChange?()
        onSessionUpdate?()
    }

    private var restartTask: Task<Void, Never>?

    /// 600 ms after the guide's last word (its tail can still reach the microphone): a new recognition, unless the guide speaks again.
    private func restartRecognitionSoon() {
        restartTask?.cancel()
        restartTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(600))
            guard !Task.isCancelled, let self, self.snapshot.phase != .speaking else { return }
            self.recognizer.restartRecognition()
            self.session.recognitionRestarted()
        }
    }

    private func isEnded(_ p: SessionPhase) -> Bool { if case .ended = p { return true }; return false }

    private func scheduleTick(_ at: Double?) {
        tick?.cancel(); tick = nil
        guard let at else { return }
        let delay = max(0, at - clock.nowMs)
        tick = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(Int(delay.rounded(.up))))
            guard !Task.isCancelled else { return }
            self?.session.tick()
        }
    }
}
