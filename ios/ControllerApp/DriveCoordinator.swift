import AVFoundation
import BridgeKit
import ControllerKit
import Foundation
import GateKit
import GuideCore
import SwiftUI
import UIKit

/// Wires a drive session to the phone (docs/NATIVE-APPS-SPEC.md 9.1, 12.4 phase I14): the board's link behind `BridgeLinkPort`, the broadcast and
/// OCR behind `FrameProvider`, the Actor and its confirmation, the speaker and the microphone, the Live Activity, the self-test, the kill
/// switch and every stop path. All decisions are in ControllerKit; this class only connects. Not compiled locally; verified only by the macOS
/// workflow. Written but not finished: completion waits for the owner's 9.7 hardware go/no-go.
@MainActor
final class DriveCoordinator: ObservableObject {
    @Published private(set) var snapshot = DriveSnapshot()
    @Published private(set) var steps: [DriveStep] = []
    @Published private(set) var lastResult: DriveResult?
    @Published private(set) var blocker: DriveBlocker?
    @Published private(set) var calibrationText = ""
    @Published private(set) var calibrating = false
    @Published private(set) var selfTestText = ""
    /// What the microphone hears and what the spoken sentence is doing (docs/REALTIME-VOICE-SPEC.md 8): shown in this app only, never kept.
    @Published private(set) var caption = StreamCaption()
    @Published private(set) var listeningForCommand = false

    let kill: KillSwitch
    /// Phase I15: the person's workflows, the local timing log of 9.6, and the Shortcuts bound to apps (the Hands' fast path).
    let library = WorkflowLibrary(files: FileWorkflowFiles.shared)
    let perf: PerfLog
    let shortcutBindings: ShortcutBindingStore
    @Published private(set) var workflowMessage = ""
    @Published private(set) var lastTask = ""
    let settings: ControllerSettingsStore
    let audit: AuditLog
    private let guide: AppEnvironment
    private let bridge: BridgeController
    private let clock = SystemControllerClock()
    private let calibrations: CalibrationStore
    private let selfTest: SelfTestGuard
    private let frames: BroadcastFrameProvider
    private let port: BridgeLinkPort
    private let broker: ConfirmationBroker
    private let tracker: FrontAppTracker
    private let liveActivity = DriveLiveActivityController()
    private let speaker = SpeechSynthesizerOutput()
    private let recognizer = SpeechRecognizerController()
    private let audioSession = AudioSessionController()
    private let linkCache = LinkCache()
    private var stacks: [DriveMode: (session: DriveSession, key: String)] = [:]
    private var observers: [DarwinObserver] = []
    private var appObservers: [NSObjectProtocol] = []
    private var ticker: Task<Void, Never>?
    private var runTask: Task<Void, Never>?
    private var speakingUntil = 0.0
    private var uiBridges: [UIBridge] = []
    private var clauseDriver: ClauseDriver?
    /// "An account screen is open": yes or no, and nothing else (docs/ACCOUNTS-SPEC 5, AC1, AC8). Given to every session's Actor and confirmation broker, which
    /// refuse before the gate while it is on. The account latch sets it through two closures; nothing of an account is known here.
    private let actionHold = ActionHold()

    private final class Locked<T>: @unchecked Sendable {
        private let lock = NSLock()
        private var v: T
        init(_ v: T) { self.v = v }
        var value: T { get { lock.lock(); defer { lock.unlock() }; return v } set { lock.lock(); v = newValue; lock.unlock() } }
    }
    /// What the run reads from its own thread: refreshed on the main actor at the start of a run and on every link event.
    private let readinessBox = Locked(DriveReadiness())
    private let languageTag = Locked("en")
    private let speechLangTag = Locked("en-US")

    private final class LinkCache: @unchecked Sendable {
        private let lock = NSLock()
        private var state: LinkState?
        private var phase: BridgeKit.SessionPhase?
        func set(_ s: LinkState?, _ p: BridgeKit.SessionPhase?) { lock.lock(); state = s; phase = p; lock.unlock() }
        func get() -> (LinkState?, BridgeKit.SessionPhase?) { lock.lock(); defer { lock.unlock() }; return (state, phase) }
    }

    init(guide: AppEnvironment, bridge: BridgeController, defaults: KeyValueStore, account: AccountEnvironment? = nil) {
        self.guide = guide; self.bridge = bridge
        kill = KillSwitch(store: defaults)
        settings = ControllerSettingsStore(store: defaults)
        audit = AuditLog(store: KeyValueAuditStore(store: defaults))
        perf = PerfLog(store: KeyValuePerfStore(store: defaults))
        shortcutBindings = ShortcutBindingStore(store: defaults)
        calibrations = CalibrationStore(store: defaults)
        selfTest = SelfTestGuard(store: defaults, appVersion: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0",
                                 osVersion: ProcessInfo.processInfo.operatingSystemVersionString)
        let store = FrameStore(fileSystem: FileManagerFileSystem(), root: SharedIdentity.container?.path ?? NSTemporaryDirectory(), clock: SystemSessionClock())
        let tagBox = languageTag
        tagBox.value = guide.language.localizer.tag
        frames = BroadcastFrameProvider(store: store, clock: clock, appLanguage: { tagBox.value })
        port = BridgeLinkPort(link: bridge.link, clock: clock, onQueue: { work in DispatchQueue.main.async(execute: work) })
        broker = ConfirmationBroker(clock: clock)
        let settingsRef = settings
        tracker = FrontAppTracker(registry: { settingsRef.registry })
        selfTest.runIfNeeded()          // once per install, app update and OS update (A13); the report is shown in the setup screen
        selfTestText = selfTest.actingAllowed ? "Safety check passed on this device." : "Safety check failed or has not run: nothing will act. \(selfTest.failedFunctions.joined(separator: ", "))"
        frames.onFrame = { [weak self] f in Task { @MainActor in self?.frameArrived(f) } }
        kill.onEngage { [weak self] in Task { @MainActor in self?.refreshBlocker() } }
        bridge.onLinkEvent = { [weak self] e in MainActor.assumeIsolated { self?.linkEvent(e) } }
        linkCache.set(bridge.linkState, bridge.link.session?.phase)
        ControllerHub.shared.handler = { [weak self] c in
            switch c {
            case .liveActivityStop: self?.stopAll(.liveActivityStop)
            case .controlCenterOff: self?.kill.engage(); self?.stopAll(.controlCenter)
            }
        }
        speaker.onFinished = { [weak self] in
            self?.speakingUntil = Date().timeIntervalSince1970 * 1000 + 600
            // the tail of the sentence can still reach the microphone: the voice layer treats the recognition as tainted for 600 ms more
            Task { @MainActor [weak self] in try? await Task.sleep(for: .milliseconds(600)); self?.clauseDriver?.speaking(false) }
        }
        recognizer.onPartial = { [weak self] t in self?.heard(t) }
        // the same results, with the number of the recognition they belong to, for the voice layer (R10: a late result of an ended one is not read)
        recognizer.onResult = { [weak self] text, isFinal, gen in
            guard let d = self?.clauseDriver else { return }
            if isFinal { d.final(text, generation: gen) } else { d.partial(text, generation: gen) }
        }
        // The final result ends an utterance: what was heard in it while Updraft spoke, or before a confirmation opened, does not ride along
        // into the next one (`ConfirmationBroker.utteranceEnded`).
        recognizer.onFinal = { [weak self] t in self?.heard(t); self?.currentSessions().forEach { $0.noteSpeechEnded(); $0.utteranceEnded() } }
        // The one front app iOS reports is this one. While Updraft is anything but in the background (in front, or under Spotlight, Control
        // Center or an alert) no other app is believed to be in front, so the pointer never acts in Updraft's own screens under another
        // app's permissions (`FrontAppTracker.setOwnAppInFront`). (device): the order of these notices around an app launch.
        tracker.setOwnAppInFront(UIApplication.shared.applicationState != .background)
        let t = tracker
        let center = NotificationCenter.default
        appObservers = [
            center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { _ in t.setOwnAppInFront(false) },
            center.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { _ in t.setOwnAppInFront(true) },
            center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { _ in t.setOwnAppInFront(true) },
        ]
        refreshBlocker()
        // The account screens (docs/ACCOUNTS-SPEC 5, IA4): before the latch is granted whatever runs is stopped through the normal Stop path, the microphone is
        // closed and the broadcast is asked to finish; while it is held nothing acts and every frame that arrives is dropped unread (AC8, AC12).
        account?.onAudit = { [audit, clock] code in audit.record(AuditEntry(t: clock.nowMs, kind: "account", outcome: "done", code: code, desc: "")) }
        account?.beforeHold.append { [weak self] in self?.accountScreenWillOpen() }
        account?.heldChanged.append { [weak self] held in self?.accountHeld(held) }
        // The account's daily check is skipped while a run is active (ACCOUNTS-SPEC 3.7): for this app that is a drive run or an open microphone too.
        if let account {
            let guideActive = account.runActive
            account.runActive = { [weak self] in guideActive() || self?.runTask != nil || self?.clauseDriver != nil }
        }
    }

    // MARK: account screens

    /// First line: nothing acts from here on. Then the usual stop (the Hands release, a confirmation is cancelled, the model stream ends), the microphone and the
    /// speaker are closed, what was seen is forgotten, and the broadcast is asked to finish. No network is needed for any of it.
    private func accountScreenWillOpen() {
        actionHold.set(true)
        frames.setDiscarding(true)
        stopAll(.accountScreen)
        if clauseDriver != nil { stopListeningForCommand() }
        recognizer.stop(); speaker.stop(); ticker?.cancel(); ticker = nil; audioSession.deactivate()
        frames.reset()
        DarwinNotifier().post(DarwinNotice.stop(group: SharedIdentity.appGroup))
        refreshBlocker()
    }

    /// The latch changed. Released does not reopen the microphone and does not restart anything: listening needs a new touch (driver.md 13).
    private func accountHeld(_ held: Bool) {
        actionHold.set(held)
        frames.setDiscarding(held)
        refreshBlocker()
    }

    // MARK: stacks (one per mode; the drive one needs a calibration)

    private var calibrationKey: CalibrationKey? {
        guard let f = frames.newest() else { return nil }
        return CalibrationKey(device: UIDevice.current.model, landscape: f.table.frameWidth > f.table.frameHeight, frameWidth: Int(f.table.frameWidth), frameHeight: Int(f.table.frameHeight))
    }

    private func environment() -> DriveEnvironment {
        let s = settings, t = tracker
        return DriveEnvironment(frames: frames, clock: clock, registry: { s.registry }, permissions: { s.permissions }, settings: { s.deviceSettings },
                                selfTestPassed: { [selfTest] in selfTest.actingAllowed }, hidProfile: { s.hidProfile }, keyboardBoard: { [port] in port.boardProfile },
                                pasteboardAvailable: { s.settings.pasteboardVerified }, touchDistinguishable: { s.settings.touchDistinguishable }, front: { t.frontApp })
    }

    private func makeSession(_ mode: DriveMode, calibration: Calibration?) -> DriveSession {
        let s = settings
        let hands: any Hands
        var freezer: BoardFreezer?
        if mode == .drive, let calibration {
            let h = HidBridgeHands(pointer: port, frames: frames, calibration: calibration, confirmation: broker, clock: clock, profile: s.hidProfile,
                                   pasteboard: UIPasteboardWriter(), clearance: clearance,
                                   fastPath: ShortcutFastPath(bindings: shortcutBindings, registry: { s.registry }, launcher: ShortcutsLauncher(), frames: frames, clock: clock, perf: perf),
                                   observer: tracker)
            h.perf = perf
            hands = h; freezer = h
        } else { hands = NullHands() }       // a dry run moves nothing: its Actor has no hands
        let env = environment()
        let actor = DriveActor(hands: hands, freezer: freezer, broker: broker, env: env, clearance: clearance)
        let settingsStore = guide.settings, vault = guide.vault
        let model = ClientDriveModel(client: RoutingModelClient(real: ProviderModelClient(transport: URLSessionTransport())), config: {
            let v = settingsStore.value
            return ProviderConfig(provider: v.provider, model: v.model, key: vault.key(for: v.provider) ?? "", baseUrl: v.baseUrl)
        })
        let session = DriveSession(actor: actor, env: env, model: model, broker: broker, tracker: tracker, audit: audit, readiness: { [readinessBox] in readinessBox.value },
                                   config: { [languageTag, speechLangTag] in DriveConfig(language: languageTag.value, langs: [speechLangTag.value, languageTag.value]) }, kill: kill)
        session.perf = perf
        session.onUnexpectedTouch = { [weak self] in Task { @MainActor in self?.clauseDriver?.touch() } }
        session.actionHold = actionHold
        let ui = UIBridge(owner: self)
        uiBridges.append(ui)
        session.ui = ui
        return session
    }

    private let clearance = PasteClearance()

    private func readiness() -> DriveReadiness {
        var r = DriveReadiness()
        let (link, phase) = linkCache.get()
        r.killSwitchEngaged = kill.isEngaged
        r.selfTestPassed = selfTest.actingAllowed
        r.disclosureAccepted = settings.settings.disclosureAccepted
        let v = guide.settings.value
        r.providerAllowed = guide.consent.mayContact(provider: v.provider, baseUrl: v.baseUrl)
        r.broadcastLive = frames.isLive
        r.frameAgeMs = frames.newest().map { clock.nowMs - $0.atMs }
        r.link = link; r.sessionPhase = phase; r.boardProfile = port.boardProfile
        r.calibrated = calibrationKey.flatMap { calibrations.calibration(for: $0) } != nil
        return r
    }

    func refreshBlocker() {
        let r = readiness()
        readinessBox.value = r
        blocker = DrivePreflight.check(mode: .drive, r)
    }

    // MARK: running

    func start(task: String, mode: DriveMode) {
        guard runTask == nil, !task.trimmingCharacters(in: .whitespaces).isEmpty else { return }
        if clauseDriver != nil { stopListeningForCommand() }   // a typed task takes the microphone over
        languageTag.value = guide.language.localizer.tag
        speechLangTag.value = currentSpeechTag()
        refreshBlocker()
        let cal = calibrationKey.flatMap { calibrations.calibration(for: $0) }
        let key = "\(mode)-\(cal?.measuredAtMs ?? 0)"
        if stacks[mode]?.key != key { stacks[mode] = (makeSession(mode, calibration: cal), key) }
        guard let session = stacks[mode]?.session else { return }
        steps = []; lastResult = nil; lastTask = task; workflowMessage = ""
        try? audioSession.activate()          // keeps the app alive in the background while the person is in other apps (9.7 item 5)
        startListening()
        startTicker(session)
        runTask = Task { [weak self] in
            let result = await session.run(task: task, mode: mode)
            await MainActor.run { self?.finished(result) }
        }
    }

    private func session(for mode: DriveMode) -> DriveSession? {
        languageTag.value = guide.language.localizer.tag
        refreshBlocker()
        let cal = calibrationKey.flatMap { calibrations.calibration(for: $0) }
        let key = "\(mode)-\(cal?.measuredAtMs ?? 0)"
        if stacks[mode]?.key != key { stacks[mode] = (makeSession(mode, calibration: cal), key) }
        return stacks[mode]?.session
    }

    private func currentSpeechTag() -> String {
        VoiceText.speechTag(guide.settings.value.speechLang, guide.language.localizer.tag, Locale.preferredLanguages.first ?? "")
    }

    // MARK: spoken sentences (docs/REALTIME-VOICE-SPEC.md, phases I-S2)

    /// The person tapped "Speak": the microphone opens (a touch in Updraft's own screen is the only way) and what they say is cut into clauses by
    /// the voice layer. Every clause goes through the clause door of the drive session, which is the planner's own path: the gate, the device
    /// gate, the confirmation and the Actor. A clause heard before the end of the sentence runs only if it is on the early list and the gate says
    /// plainly "run"; otherwise it waits for the end of the sentence. Whatever is not a local command goes to the model as one task.
    func listenForCommand(mode: DriveMode) {
        // not while an account screen is open (or in the 2 s after a sign-in step): the microphone stays closed then (ACCOUNTS-SPEC 5 item 3)
        guard clauseDriver == nil, runTask == nil, !actionHold.isHeld, guide.settings.value.voiceOn else { return }
        languageTag.value = guide.language.localizer.tag
        speechLangTag.value = currentSpeechTag()
        guard let session = session(for: mode) else { return }
        steps = []; lastResult = nil; workflowMessage = ""; caption = StreamCaption()
        let st = settings.settings
        let cfg = StreamConfig(stream: st.streamVoice, earlyOpen: st.earlyOpen, stableMs: Double(VoiceText.stableMs))
        let driver = ClauseDriver(session: session, mode: mode, clock: clock, langs: [speechLangTag.value, languageTag.value], config: cfg)
        driver.onCaption = { [weak self] c in Task { @MainActor in self?.caption = c } }
        driver.onRecognitionEnded = { [weak self] in Task { @MainActor in self?.recognizer.restartRecognition() } }
        clauseDriver = driver
        listeningForCommand = true
        try? audioSession.activate()
        startTicker(session)
        Task {
            guard await SpeechRecognizerController.requestPermissions() else { stopListeningForCommand(); return }
            let tag = currentSpeechTag()
            let d = SpeechRecognizerController.decision(speechTag: tag, networkAllowed: guide.settings.value.networkSpeechAllowed)
            guard d == .onDevice || d == .network else { stopListeningForCommand(); return }
            do { try recognizer.start(speechTag: tag, onDevice: d == .onDevice) } catch { stopListeningForCommand(); return }
            // R4: Updraft may still be speaking (an answer goes on after its run ended, and nothing stops the voice when listening is closed and
            // opened again by two taps). A new driver knows nothing of that speech, so it is told here and starts tainted: what the microphone
            // hears first is then never cut into steps or sent to the model as the person's words.
            let own = ownVoiceAudible
            driver.listen(generation: recognizer.generation, speaking: own)
            if own, !speaker.isSpeaking {
                // only the 600 ms after the last word are left: no `onFinished` will come to lift the taint, so it is lifted when they are over
                let wait = max(0, speakingUntil - Date().timeIntervalSince1970 * 1000)
                Task { @MainActor [weak self, weak driver] in
                    try? await Task.sleep(for: .milliseconds(Int(wait) + 1))
                    guard let self, let driver, self.clauseDriver === driver, !self.ownVoiceAudible else { return }
                    driver.speaking(false)
                }
            }
            driver.startTicker()
        }
    }

    /// Updraft's own voice is in the air: the synthesiser is speaking, or its last word ended less than 600 ms ago (`speakingUntil` is infinite
    /// while a sentence is being spoken and is set to "now + 600" by `onFinished`).
    private var ownVoiceAudible: Bool {
        if speaker.isSpeaking { return true }
        return speakingUntil.isFinite && Date().timeIntervalSince1970 * 1000 < speakingUntil
    }

    func stopListeningForCommand() {
        clauseDriver?.stopListening()
        clauseDriver = nil
        listeningForCommand = false
        caption = StreamCaption()
        if runTask == nil { recognizer.stop(); ticker?.cancel(); ticker = nil; audioSession.deactivate() }
    }

    // MARK: workflows (phase I15)

    /// Runs a workflow. Called only by a tap in the Workflows screen or by the voice handler below: `WorkflowStart` has no other source, and no
    /// intent, widget or notification file mentions this method (a source scan checks it).
    func startWorkflow(_ w: Workflow, inputs: [String: String], source: WorkflowStart.Source, dryRun: Bool) {
        guard runTask == nil else { return }
        if clauseDriver != nil { stopListeningForCommand() }
        let mode: DriveMode = dryRun ? .dryRun : .drive
        guard let session = session(for: mode) else { return }
        steps = []; lastResult = nil; workflowMessage = ""
        try? audioSession.activate()
        startListening()
        startTicker(session)
        runTask = Task { [weak self] in
            let result = await session.runWorkflow(w, inputs: inputs, start: WorkflowStart(source), mode: mode)
            await MainActor.run { self?.lastTask = ""; self?.finished(result) }
        }
    }

    /// What the recogniser heard while the Workflows screen is listening: "run <name>" starts a workflow that has no inputs; one with inputs only
    /// selects it, because the inputs are typed in the screen.
    func voiceWorkflow(_ text: String) -> Workflow? {
        let all = library.list()
        guard let id = WorkflowVoice.match(text, in: all), let w = all.first(where: { $0.id == id }) else { return nil }
        if w.inputs.isEmpty { startWorkflow(w, inputs: [:], source: .voice, dryRun: false) }
        return w
    }

    /// "Save what I just did as ...": from the commands that ran in the last task.
    func saveLastTask(as name: String, inputs: [RecordedInput]) {
        guard let session = stacks[.drive]?.session ?? stacks[.dryRun]?.session else { workflowMessage = "Nothing has run yet."; return }
        switch WorkflowRecorder.save(name: name, ran: session.ranSteps, task: lastTask, inputs: inputs, into: library) {
        case .success(let w): workflowMessage = "Saved \"\(w.name)\"."
        case .failure(let e): workflowMessage = e.message
        }
    }

    func importWorkflow(_ text: String) {
        switch library.importFile(text) {
        case .success(let w): workflowMessage = "Imported \"\(w.name)\". Read its steps before the first run."
        case .failure(let e): workflowMessage = e.message
        }
    }

    private func finished(_ r: DriveResult) {
        lastResult = r
        runTask = nil
        ticker?.cancel(); ticker = nil
        recognizer.stop(); speaker.stop(); audioSession.deactivate()
        frames.reset()
        DarwinNotifier().post(DarwinNotice.stop(group: SharedIdentity.appGroup))      // frames never outlive a run: end the broadcast
        refreshBlocker()
    }

    private func startTicker(_ s: DriveSession) {
        ticker?.cancel()
        ticker = Task { [weak s] in
            while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(250)); s?.tick() }
        }
    }

    private func startListening() {
        guard guide.settings.value.voiceOn else { return }
        Task {
            guard await SpeechRecognizerController.requestPermissions() else { return }
            let tag = VoiceText.speechTag(guide.settings.value.speechLang, guide.language.localizer.tag, Locale.preferredLanguages.first ?? "")
            let d = SpeechRecognizerController.decision(speechTag: tag, networkAllowed: guide.settings.value.networkSpeechAllowed)
            guard d == .onDevice || d == .network else { return }
            try? recognizer.start(speechTag: tag, onDevice: d == .onDevice)
        }
    }

    private func currentSessions() -> [DriveSession] { stacks.values.map(\.session) }

    private func heard(_ text: String) {
        let speaking = Date().timeIntervalSince1970 * 1000 < speakingUntil
        for s in currentSessions() { s.heard(text, whileSpeaking: speaking) }
    }

    /// Every stop path of the app and its buttons ends here.
    func stopAll(_ reason: StopReason) {
        for s in currentSessions() { s.stop(reason) }
        if clauseDriver != nil { stopListeningForCommand() }   // Stop closes the microphone a spoken sentence opened
    }
    func resume() { for s in currentSessions() { s.resume() } }
    func decline() { broker.decline() }

    /// A touch on Allow in the app: counts only where iOS tells a finger from the pointer (a device item), and only if the touch channel was offered.
    func touch(allow: Bool, fromFinger: Bool, heldMs: Double) { broker.touch(fromFinger: fromFinger, allow: allow, heldMs: heldMs) }

    // MARK: events

    private func linkEvent(_ e: LinkEvent) {
        port.handle(e)
        linkCache.set(bridge.linkState, bridge.link.session?.phase)
        for b in BoardEvent.map(e) { for s in currentSessions() { s.boardEvent(b) } }
        refreshBlocker()
    }

    private func frameArrived(_ f: ScreenFrame) { for s in currentSessions() { s.frameArrived(f) } }

    /// Darwin notices from the broadcast extension: a frame, the end of the broadcast, a Stop pressed outside the app.
    func observeBroadcast() {
        let g = SharedIdentity.appGroup
        observers = [
            DarwinObserver(name: DarwinNotice.frame(group: g)) { [weak self] in self?.frames.frameWritten() },
            DarwinObserver(name: DarwinNotice.started(group: g)) { [weak self] in self?.refreshBlocker() },
            DarwinObserver(name: DarwinNotice.ended(group: g)) { [weak self] in self?.currentSessions().forEach { $0.broadcastEnded() }; self?.refreshBlocker() },
            DarwinObserver(name: DarwinNotice.stopRequested(group: g)) { [weak self] in self?.stopAll(.liveActivityStop) },
        ]
        if !selfTest.actingAllowed { currentSessions().forEach { $0.selfTestFailed() } }
    }

    // MARK: calibration (the setup screen)

    func calibrate() {
        guard !calibrating, let key = calibrationKey else { calibrationText = "Start the broadcast first, with the pointer showing on screen."; return }
        calibrating = true; calibrationText = "Calibrating. Do not touch the phone."
        Task {
            defer { Task { @MainActor in calibrating = false; refreshBlocker() } }
            do {
                let runner = try CalibrationRunner(pointer: port, frames: frames, confirmation: broker, clock: clock, key: key, pointerRadius: 10)
                switch await runner.run() {
                case .success(let c): calibrations.save(c); calibrationText = "Calibrated (worst error \(Int(max(c.x.worstRelativeError, c.y.worstRelativeError) * 100)) %)."
                case .failure(let f): calibrationText = "Calibration failed: \(f)"
                }
            } catch { calibrationText = "Calibration failed: \(error)" }
        }
    }

    // MARK: what the session tells the screens

    fileprivate func apply(snapshot s: DriveSnapshot) { snapshot = s; liveActivity.apply(s) }
    fileprivate func apply(step: DriveStep) { steps.append(step) }
    fileprivate func say(_ text: String) {
        speakingUntil = .infinity
        clauseDriver?.speaking(true)
        speaker.speak(VoiceText.chunkText(text, guide.language.localizer.tag), language: VoiceText.speechTag(guide.settings.value.speechLang, guide.language.localizer.tag, Locale.preferredLanguages.first ?? ""))
    }

    private final class UIBridge: DriveUI, @unchecked Sendable {
        weak var owner: DriveCoordinator?
        init(owner: DriveCoordinator) { self.owner = owner }
        func snapshotChanged(_ s: DriveSnapshot) { Task { @MainActor in owner?.apply(snapshot: s) } }
        func step(_ s: DriveStep) { Task { @MainActor in owner?.apply(step: s) } }
        func speak(_ text: String) { Task { @MainActor in owner?.say(text) } }
        func answer(_ text: String) { Task { @MainActor in owner?.say(text) } }
    }
}
