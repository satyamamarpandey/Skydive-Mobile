import Foundation

// The guide session (docs/NATIVE-APPS-SPEC.md 8.3, 12.2 phase I4): a state machine around one goal, driven by events from
// the app (consent, broadcast, frames, voice, buttons, timer) and acting only through small protocols, so the tests run it
// with a fake clock, fake frames, a scripted model and a fake voice. The session never taps, types or opens anything: its
// reader lets only Guide verbs through, and the only hands in the guide app are `NullHands`.

public protocol FrameSource: Sendable {
    func latest() -> (state: FrameState, frame: Frame)?
    func deleteAll()
    /// The broadcast that wrote the newest frame is still running (see `FrameStore.isLive`). There is no default on purpose:
    /// a source that cannot tell must say so itself.
    func isLive(nowMs: Double) -> Bool
}

extension FrameStore: FrameSource {}

/// Speech out. The session gives it sentences; the app speaks them with `AVSpeechSynthesizer` and calls `onFinished`
/// when the last one ends (not when it is stopped).
@MainActor
public protocol SpeechOutput: AnyObject {
    var onFinished: (() -> Void)? { get set }
    func speak(_ chunks: [String], language: String)
    func stop()
}

@MainActor
public protocol SessionSink: AnyObject {
    func sessionChanged(_ snapshot: SessionSnapshot)
}

public enum SessionEndReason: Equatable, Sendable {
    case done, user, frameCap, timeCap, broadcastEnded
    case error(String)
}

public enum SessionPhase: Equatable, Sendable {
    case idle
    case awaitingConsent
    case awaitingBroadcast
    case waiting
    case thinking
    case speaking
    case paused
    case ended(SessionEndReason)
}

/// What the UI and the Live Activity show.
public struct SessionSnapshot: Equatable, Sendable {
    public var phase: SessionPhase = .idle
    public var goal = ""
    /// The words for the current step ("Personal Hotspot, near the top").
    public var stepText = ""
    public var stepNumber = 0
    public var isListening = false
    public var framesSent = 0
    public var framesLeft = FrameGate.maxFrames
    /// Set when the app is suspended or the audio session was taken: "Open Updraft to continue".
    public var openToContinue = false
    /// The last thing the guide said or an end message, already in the user's language.
    public var message = ""
    /// What the person is saying right now, as the recogniser reports it (docs/REALTIME-VOICE-SPEC.md 8, I-S3). Shown in Updraft's own screen only,
    /// never written anywhere, cleared 1.5 s after the sentence ends and empty while the guide itself speaks.
    public var caption = ""
    /// The session wants to be called back at this time (milliseconds on the session clock), or nil.
    public var nextTickMs: Double?
    public var needsHostConsent: String?
    public var needsAcknowledgement = false
    /// The audio session is needed while the session runs and while the last words are spoken.
    public var audioNeeded = false

    public init() {}
}

/// The newest annotated picture, kept in memory only for the in-app replay and dropped when the session ends.
public struct ReplayItem: Equatable, Sendable {
    public var frame: Frame
    public var steps: [GuideStep]
}

@MainActor
public final class GuideSession {
    public enum StartResult: Equatable, Sendable { case started, needsKey(provider: String), badGoal, alreadyRunning }

    public struct Config: Sendable {
        public var maxFrames = FrameGate.maxFrames
        public var failuresBeforeEnding = 3
        public init() {}
    }

    // collaborators
    private let clock: SessionClock
    private let frames: FrameSource
    private let model: ModelClient
    private let speech: SpeechOutput
    private let consent: ConsentLedger
    private let settings: SettingsStore
    private let vault: KeyVault
    private let localizer: () -> Localizer
    public weak var sink: SessionSink?
    /// The guide finished speaking everything it had to say (not a barge-in, not a stop). The app may start a new recognition a moment later
    /// (R10), so that the words the recogniser heard of the guide's own voice are behind it, and call `recognitionRestarted()`.
    public var onSpeechFinishedNaturally: (() -> Void)?

    // state
    private var gate = FrameGate()
    private var started = false
    private var ended: SessionEndReason?
    private var goal = ""
    private var acknowledged = false
    private var broadcastRunning = false
    private var pauses = Set<Pause>()
    private var modelActive = false
    private var speaking = false
    private var speechStartedMs = 0.0
    private var spokenNow = ""
    private var speechQueue: [String] = []
    private var doneSeen = false
    private var turns = 0
    private var failures = 0
    private var told: [String] = []
    private var pendingQuestion: String?
    private var stepText = ""
    private var stepNumber = 0
    private var message = ""
    private var lastSpoken: [String] = []
    private var listening = false
    private var modelTask: Task<Void, Never>?
    private var lastTurnHadPlace = false
    private var generation = 0
    private var replaySteps: [GuideStep] = []
    private var firstPlaceSpoken = false
    public private(set) var replay: ReplayItem?
    public private(set) var requestsMade = 0

    // the partial results (I-S3)
    /// "next" and "repeat" act on a partial that has stayed the same this long (the 150 ms hold of today's early commands).
    public static let partialHoldMs = 150.0
    /// The caption is cleared this long after the sentence ends.
    public static let captionClearMs = 1_500.0
    private var caption = ""
    private var partialText = ""
    private var partialSinceMs = 0.0
    private var partialIntent: VoiceIntent?
    private var partialTainted = false
    private var actedEarly: VoiceIntent?
    private var captionClearAtMs: Double?

    private enum Pause: Hashable { case audio, suspended }

    public init(clock: SessionClock, frames: FrameSource, model: ModelClient, speech: SpeechOutput, consent: ConsentLedger,
                settings: SettingsStore, vault: KeyVault, localizer: @escaping () -> Localizer) {
        self.clock = clock; self.frames = frames; self.model = model; self.speech = speech
        self.consent = consent; self.settings = settings; self.vault = vault; self.localizer = localizer
        speech.onFinished = { [weak self] in MainActor.assumeIsolated { self?.speechFinished() } }
    }

    // MARK: derived state

    private var host: String? {
        let s = settings.value
        return ConsentLedger.consentHost(provider: s.provider, baseUrl: s.baseUrl)
    }
    private var needsHostConsent: String? { host.flatMap { consent.isGranted(host: $0) ? nil : $0 } }
    private var readyToSend: Bool { needsHostConsent == nil && acknowledged }

    /// A session has been started and has not ended.
    public var isActive: Bool { started && ended == nil }

    public var phase: SessionPhase {
        if let e = ended { return .ended(e) }
        if !started { return .idle }
        if !readyToSend { return .awaitingConsent }
        if !broadcastRunning { return .awaitingBroadcast }
        if !pauses.isEmpty { return .paused }
        if speaking { return .speaking }
        if modelActive { return .thinking }
        return .waiting
    }

    public var snapshot: SessionSnapshot {
        var s = SessionSnapshot()
        s.phase = phase; s.goal = goal; s.stepText = stepText; s.stepNumber = stepNumber; s.isListening = listening
        s.framesSent = gate.framesSent; s.framesLeft = gate.framesLeft; s.message = message; s.caption = caption
        s.openToContinue = pauses.contains(.suspended) || pauses.contains(.audio)
        s.needsHostConsent = started && ended == nil ? needsHostConsent : nil
        s.needsAcknowledgement = started && ended == nil && !acknowledged
        s.audioNeeded = ended == nil ? started : speaking
        if started, ended == nil, broadcastRunning { s.nextTickMs = nextTick() }
        if started, ended == nil, let due = partialDueMs { s.nextTickMs = min(s.nextTickMs ?? due, due) }
        return s
    }

    private func publish() { sink?.sessionChanged(snapshot) }

    // MARK: starting

    /// Begins a session with a goal. Nothing is sent until consent (this host) and the broadcast acknowledgement are in
    /// and the broadcast is running.
    public func start(goal raw: String) -> StartResult {
        if started && ended == nil { return .alreadyRunning }
        let g = ModelText.clean(raw, max: 300)
        if g.isEmpty { return .badGoal }
        let s = settings.value
        if let p = Providers.table[s.provider], p.needsKey, !vault.hasKey(for: s.provider) { return .needsKey(provider: s.provider) }
        reset()
        goal = g; started = true
        gate = FrameGate(pacing: s.pacing)
        publish()
        return .started
    }

    private func reset() {
        modelTask?.cancel(); modelTask = nil; generation += 1; replaySteps = []
        ended = nil; started = false; goal = ""; acknowledged = false; broadcastRunning = false; pauses = []
        modelActive = false; speaking = false; speechQueue = []; doneSeen = false; turns = 0; failures = 0; told = []
        pendingQuestion = nil; stepText = ""; stepNumber = 0; message = ""; lastSpoken = []; listening = false
        replay = nil; requestsMade = 0; firstPlaceSpoken = false
        resetPartials()
    }

    /// The user agreed to the broadcast warning for this session (the sheet is shown on every start).
    public func acknowledgeBroadcast() { guard started, ended == nil else { return }; acknowledged = true; evaluate(); publish() }

    /// The user allowed the provider host.
    public func hostConsentGranted() { guard started, ended == nil else { return }; evaluate(); publish() }

    public func broadcastStarted() {
        guard started, ended == nil, !broadcastRunning else { return }
        broadcastRunning = true
        gate.start(at: clock.nowMs)
        gate.pacing = settings.value.pacing
        publish()
        frameArrived()
    }

    public func broadcastEnded() {
        guard started, ended == nil else { return }
        finish(.broadcastEnded)
    }

    // MARK: events

    /// The extension wrote a picture (or the app wants to look at what is there).
    public func frameArrived() {
        guard started, ended == nil, broadcastRunning, let (state, _) = frames.latest() else { return }
        gate.frameArrived(seq: state.seq, epoch: state.e, at: clock.nowMs)
        evaluate(); publish()
    }

    public func userAskedNext() {
        guard started, ended == nil else { return }
        interruptSpeech()
        gate.userAsked()
        evaluate(); publish()
    }

    public func repeatStep() {
        guard started, ended == nil else { return }
        interruptSpeech()
        speechQueue = lastSpoken
        speakNext(); publish()
    }

    public func stop() { guard started, ended == nil else { return }; finish(.user) }

    /// A final recognised phrase.
    public func userSaid(_ text: String) {
        guard started, ended == nil else { return }
        switch VoiceIntent.match(text, localizer()) {
        case .next: userAskedNext()
        case .repeatStep: repeatStep()
        case .stop: stop()
        case .question(let q):
            if q.isEmpty { return }
            interruptSpeech()
            pendingQuestion = q
            gate.userAsked()
            evaluate(); publish()
        }
    }

    /// A partial recognition result, whatever the guide is doing (I-S3; docs/REALTIME-VOICE-SPEC.md 4, 7.1, 8):
    ///   * the words are shown as a caption, unless the guide is speaking (then the recogniser may only be hearing the guide);
    ///   * "stop" ends the session at once, on any partial (R5: it can only end something; it needs no model and no network);
    ///   * "next" and "repeat" act when the partial has stayed the same for 150 ms (`tick()` makes it so), not while the guide speaks or has
    ///     spoken in this recognition (R4), and once only: the final that repeats them is dropped (V4);
    ///   * while the guide speaks, barge-in is exactly the policy it was (`BargeInPolicy`).
    public func heardPartial(_ text: String) {
        guard started, ended == nil else { return }
        let intent = VoiceIntent.match(text, localizer())
        if intent == .stop { stop(); return }
        if speaking || partialTainted {
            partialIntent = nil
            if !caption.isEmpty { caption = ""; publish() }
            heardWhileSpeaking(text)
            return
        }
        let said = ModelText.clean(text, max: 300)
        if said != partialText { partialText = said; partialSinceMs = clock.nowMs }
        caption = said
        captionClearAtMs = nil
        switch intent {
        case .next, .repeatStep: partialIntent = actedEarly == nil ? intent : nil
        default: partialIntent = nil
        }
        publish()
    }

    /// The moment a held "next" or "repeat" is due, or the moment the caption is to be cleared.
    private var partialDueMs: Double? {
        var due: Double?
        if partialIntent != nil { due = partialSinceMs + Self.partialHoldMs }
        if let c = captionClearAtMs { due = min(due ?? c, c) }
        return due
    }

    private func firePartialIfDue() {
        if let i = partialIntent, !speaking, !partialTainted, clock.nowMs - partialSinceMs >= Self.partialHoldMs {
            partialIntent = nil
            actedEarly = i
            if i == .next { userAskedNext() } else if i == .repeatStep { repeatStep() }
        }
        if let c = captionClearAtMs, clock.nowMs >= c { captionClearAtMs = nil; caption = ""; partialText = "" }
    }

    /// The app ended the recognition and started a new one (R10): what was heard before, and the guide's own voice in it, no longer counts.
    public func recognitionRestarted() {
        partialTainted = false; partialIntent = nil; actedEarly = nil; partialText = ""
        if !caption.isEmpty { caption = ""; publish() }
    }

    private func resetPartials() { caption = ""; partialText = ""; partialIntent = nil; partialTainted = false; actedEarly = nil; captionClearAtMs = nil }

    /// A partial recognition result while the guide is speaking: may cut the speech off.
    public func heardWhileSpeaking(_ partial: String) {
        guard speaking else { return }
        if BargeInPolicy.shouldInterrupt(heard: partial, whileSpeaking: spokenNow, speechAgeMs: clock.nowMs - speechStartedMs) { interruptSpeech(); publish() }
    }

    /// A final recognised phrase from the microphone. While the guide is speaking, the recogniser may only have heard the
    /// guide: such a phrase is dropped unless it passes the barge-in rules.
    public func heard(final text: String) {
        guard started, ended == nil else { return }
        // the sentence ends: the caption stays for 1.5 s, the next recognition is a clean one
        let acted = actedEarly
        actedEarly = nil; partialIntent = nil
        let wasTainted = partialTainted
        partialTainted = false
        if !caption.isEmpty { captionClearAtMs = clock.nowMs + Self.captionClearMs; publish() }
        if speaking, !BargeInPolicy.shouldInterrupt(heard: text, whileSpeaking: spokenNow, speechAgeMs: clock.nowMs - speechStartedMs) { return }
        // what a held partial already did is not done again by its own final (V4)
        if let acted, VoiceIntent.match(text, localizer()) == acted, !wasTainted { return }
        userSaid(text)
    }

    public func setListening(_ on: Bool) { guard listening != on else { return }; listening = on; publish() }

    /// The audio session was interrupted (a call, Siri) or given back.
    public func audioInterrupted(began: Bool) {
        guard started, ended == nil else { return }
        if began { pauses.insert(.audio); interruptSpeech() } else { pauses.remove(.audio); evaluate() }
        publish()
    }

    /// The app is suspended (voice turned off, or iOS suspended it): nothing is sent until it comes back.
    public func setSuspended(_ on: Bool) {
        guard started, ended == nil else { return }
        if on { pauses.insert(.suspended) } else { pauses.remove(.suspended); evaluate() }
        publish()
    }

    /// The timer the session asked for (`snapshot.nextTickMs`) fired.
    public func tick() {
        guard started, ended == nil else { return }
        firePartialIfDue()
        if broadcastRunning, gate.timeLeftMs(at: clock.nowMs) <= 0 { finish(.timeCap); return }
        evaluate(); publish()
    }

    // MARK: the gate

    private func nextTick() -> Double? {
        guard case .wait(let until) = gate.decide(at: clock.nowMs) else { return nil }
        return until
    }

    private func evaluate() {
        guard started, ended == nil, readyToSend, broadcastRunning, pauses.isEmpty else { return }
        switch gate.decide(at: clock.nowMs) {
        case .capReached(let cap): finish(cap == .frames ? .frameCap : .timeCap)
        case .wait: break
        case .send:
            // a picture goes out only while nothing is being said and no request runs; an explicit ask interrupts speech first
            if speaking { return }
            sendTurn()
        }
    }

    // MARK: one turn

    private func sendTurn() {
        guard let (state, frame) = frames.latest() else { return }
        // The extension can be killed without telling anyone (memory, a crash), and any app can post the "started" notification.
        // A picture is sent only while the extension itself keeps saying it is alive; otherwise the broadcast is over.
        guard frames.isLive(nowMs: clock.nowMs) else { finish(.broadcastEnded); return }
        let s = settings.value
        let key = vault.key(for: s.provider) ?? ""
        guard let info = Providers.table[s.provider], !(info.needsKey && key.isEmpty), s.baseUrlProblem == nil else { finish(.error(localizer().t("ios.explain.needKey", ["provider": Providers.label(s.provider, localizer())]))); return }
        guard consent.mayContact(provider: s.provider, baseUrl: s.baseUrl) else { return }

        gate.sent(at: clock.nowMs)
        modelActive = true; requestsMade += 1
        let l = localizer()
        var notes = told.suffix(6).map { "You already told the user: \($0)" }
        if let q = pendingQuestion { notes.append("The user now says: \(q)") }
        pendingQuestion = nil
        let turn = TurnInput(task: goal, screen: ScreenInfo(kind: .phone, width: Double(frame.width), height: Double(frame.height)), turn: turns, notes: notes, language: l.tag)
        turns += 1
        let req = ModelRequest(system: Prompts.system(.guide), messages: [ChatMessage(role: "user", content: Prompts.turnMessage(turn))],
                               image: ImageAttachment(mime: "image/jpeg", base64: Data(frame.jpeg).base64EncodedString()), maxTokens: 700)
        let cfg = ProviderConfig(provider: s.provider, model: s.model, key: key, baseUrl: s.baseUrl)
        // only the goal counts as the user's own words: the microphone also hears videos and other people (AT13)
        let reader = GuideReplyReader(width: Double(frame.width), height: Double(frame.height), strings: LocationPhrase.Strings(l),
                                      userWords: [goal], linkWord: l.t("ios.guide.linkWord"))
        _ = state
        lastTurnHadPlace = false; replaySteps = []; lastSpoken = []
        let client = model, gen = generation
        publish()
        modelTask = Task { @MainActor [weak self] in
            var failure: String?
            var answer = GuideAnswer()
            do {
                for try await piece in client.stream(cfg, req) {
                    try Task.checkCancellation()
                    guard let self, self.ended == nil, self.generation == gen else { return }
                    for e in reader.feed(piece) { answer.apply(e); self.handle(e, frame: frame) }
                }
                guard let self, self.ended == nil, self.generation == gen else { return }
                for e in reader.finish() { answer.apply(e); self.handle(e, frame: frame) }
            } catch is CancellationError {
                return
            } catch {
                failure = Providers.redact("\(error)", key)
            }
            guard let self, self.generation == gen else { return }
            self.turnFinished(answer: answer, reader: reader, failure: failure, frame: frame)
        }
    }

    private func handle(_ e: ReplyEvent, frame: Frame) {
        switch e {
        case .say(let t):
            guard !t.isEmpty else { return }
            message = t; told.append(t); lastSpoken.append(t)
            enqueue(t)
        case .step(let st):
            if !lastTurnHadPlace {
                lastTurnHadPlace = true
                stepNumber += 1; stepText = st.location
                lastSpoken.append(st.location)
                enqueue(st.location)
            }
            replaySteps.append(st)
            replay = ReplayItem(frame: frame, steps: replaySteps)
        case .clear: replay = nil; replaySteps = []
        // the message is also the last line of the Live Activity (Lock Screen): no address the user did not name
        case .answer(let t): if message.isEmpty { message = LinkGuard.neutralize(t, userWords: [goal], word: localizer().t("ios.guide.linkWord")) }
        case .done: doneSeen = true
        case .refused, .malformed: break
        }
        publish()
    }

    private func turnFinished(answer: GuideAnswer, reader: GuideReplyReader, failure: String?, frame: Frame) {
        modelTask = nil; modelActive = false; gate.completed()
        guard ended == nil else { return }
        if let failure {
            failures += 1
            message = localizer().t("ios.session.end.error", ["reason": ModelText.clean(failure, max: 200)])
            if failures >= 3 { finish(.error(failure)); return }
        } else {
            failures = 0
            if answer.isEmpty {
                if !reader.prose.isEmpty {
                    let l = localizer()
                    let t = UTF16Text.prefix(LinkGuard.neutralize(ModelText.clean(reader.prose.joined(separator: " "), max: ModelText.sayMax), userWords: [goal], word: l.t("ios.guide.linkWord")), ModelText.sayMax)
                    message = t; told.append(t); enqueue(t)
                }
                else { let t = localizer().t("ios.session.noReply"); message = t; enqueue(t) }
            }
        }
        if doneSeen && !speaking && speechQueue.isEmpty { finish(.done); return }
        evaluate(); publish()
    }

    // MARK: speech

    private func enqueue(_ text: String) {
        guard settings.value.voiceOn else { return }
        speechQueue.append(text)
        if !speaking { speakNext() }
    }

    private func speakNext() {
        guard settings.value.voiceOn, !speaking, !speechQueue.isEmpty else { return }
        let text = speechQueue.removeFirst()
        let chunks = VoiceText.chunkText(text, localizer().tag)
        guard !chunks.isEmpty else { speakNext(); return }
        speaking = true; spokenNow = text; speechStartedMs = clock.nowMs
        partialTainted = true; partialIntent = nil // R4: what the recogniser hears from now on in this recognition may be the guide itself
        speech.speak(chunks, language: VoiceText.speechTag(settings.value.speechLang, localizer().tag))
    }

    private func speechFinished() {
        guard speaking else { return }
        speaking = false; spokenNow = ""
        if !speechQueue.isEmpty { speakNext(); publish(); return }
        if ended == nil { onSpeechFinishedNaturally?() }
        if ended == nil, doneSeen, !modelActive { finish(.done); return }
        if ended == nil { evaluate() }
        publish()
    }

    /// Stops what is being said and drops what was queued (barge-in, a button, a new question).
    private func interruptSpeech() {
        guard speaking || !speechQueue.isEmpty else { return }
        speechQueue = []; speaking = false; spokenNow = ""
        speech.stop()
    }

    // MARK: ending

    private func finish(_ reason: SessionEndReason) {
        guard ended == nil else { return }
        modelTask?.cancel(); modelTask = nil; modelActive = false
        let wasSpeaking = speaking
        speechQueue = []
        ended = reason
        replay = nil
        frames.deleteAll()
        let l = localizer()
        var final: String?
        switch reason {
        case .done: final = nil
        case .user: final = nil
        case .frameCap: final = l.t("ios.session.end.frameCap", ["count": String(FrameGate.maxFrames)])
        case .timeCap: final = l.t("ios.session.end.timeCap", ["count": String(Int(FrameGate.maxDurationMs / 60_000))])
        case .broadcastEnded: final = l.t("ios.session.end.broadcast")
        case .error(let r): final = l.t("ios.session.end.error", ["reason": ModelText.clean(r, max: 200)])
        }
        if let final {
            message = final
            if wasSpeaking { speech.stop(); speaking = false }
            if settings.value.voiceOn, reason != .broadcastEnded {
                let chunks = VoiceText.chunkText(final, l.tag)
                if !chunks.isEmpty { speaking = true; speech.speak(chunks, language: VoiceText.speechTag(settings.value.speechLang, l.tag)) }
            }
        } else if reason == .user {
            message = l.t("ios.session.end.user"); interruptSpeechHard()
        } else if reason == .done, message.isEmpty { message = l.t("ios.session.end.done") }
        publish()
    }

    private func interruptSpeechHard() { if speaking { speech.stop() }; speaking = false }

    /// Waits for the request in flight (tests and shutdown).
    public func settled() async { await modelTask?.value }
}

