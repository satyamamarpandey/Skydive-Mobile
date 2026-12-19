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

    private let session: GuideSession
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

    init(clock: SessionClock, frames: FrameStore, model: ModelClient, consent: ConsentLedger, settings: SettingsStore, vault: KeyVault, localizer: @escaping () -> Localizer) {
        self.clock = clock; self.frames = frames; self.settings = settings; self.localizer = localizer
        session = GuideSession(clock: clock, frames: frames, model: model, speech: speech, consent: consent, settings: settings, vault: vault, localizer: localizer)
        session.sink = self
        audio.onInterruption = { [weak self] began in self?.session.audioInterrupted(began: began) }
        recognizer.onPartial = { [weak self] text in self?.session.heardWhileSpeaking(text) }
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
        ]
        // a broadcast that is already running (started from Control Center before the goal was given) has written a frame
        if frames.latestState() != nil { session.broadcastStarted() }
        return result
    }

    func acknowledgeBroadcast() { session.acknowledgeBroadcast() }
    func hostConsentGranted() { session.hostConsentGranted() }
    func next() { session.userAskedNext() }
    func repeatStep() { session.repeatStep() }
    func stop() { session.stop() }
    func setSuspended(_ on: Bool) { session.setSuspended(on) }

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
        if case .ended(let reason) = s.phase, !tornDown {
            tornDown = true
            recognizer.stop()
            observers = []
            tick?.cancel(); tick = nil
            if reason != .broadcastEnded { DarwinNotifier().post(DarwinNotice.stop(group: SharedIdentity.appGroup)) }
        }
        if !s.audioNeeded, audioActive, case .ended = s.phase { audio.deactivate(); audioActive = false }
        onChange?()
    }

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
