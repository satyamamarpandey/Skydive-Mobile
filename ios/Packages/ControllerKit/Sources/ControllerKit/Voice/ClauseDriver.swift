import Foundation
import GuideCore
import GateKit

// The driver of the real-time voice layer for the controller (docs/REALTIME-VOICE-SPEC.md 3, 12.4 phase I-S2). `ClauseStream` (GateKit) is the
// pure state machine; this class is the one place that turns its events into the calls that already exist, and feeds what happened back:
//
//   commit(clause)   ->  DriveSession.runClause(text, streamed:)   the clause door: instant matcher, parser, Actor (gate, device gate, confirmation)
//   tail(task)       ->  DriveSession.run(task:, prelude:)         one model run for the whole sentence, told what already ran
//   control          ->  DriveSession.stop / the pending confirmation answered no
//
// It makes no `Utterance`, no command line and no `GatedAction`: the only text that goes through the door is a raw span of what the person said
// (R11). It opens no microphone: the app starts listening (a touch in Updraft's own screen) and tells the driver what the recogniser heard.
// Inputs are delivered in order, one at a time; a run's answer comes back as another input.

public final class ClauseDriver: @unchecked Sendable {
    /// The most characters of the live text kept for the caption.
    static let captionChars = StreamConstants.maxUtteranceChars
    /// The caption is cleared this long after the sentence ends.
    public static let captionClearMs = 1_500.0

    private let session: DriveSession
    private let mode: DriveMode
    private let clock: ControllerClock
    private let langs: [String]
    private let config: StreamConfig
    private let caps: Set<String>

    private let qlock = NSLock()
    private struct Item { var t: Double; var input: StreamInput; var gen: Int?; var reset: Bool }
    private var queue: [Item] = []
    private var draining = false
    private var inFlight = 0
    private var ticker: Task<Void, Never>?

    // state read and written only by the drain loop (one at a time)
    private var stream: ClauseStream?
    private var groupOpen = false
    private var heldNow: (on: Bool, why: String)?
    private var caption = StreamCaption()
    private var captionEndedAt: Double?
    private var clauseText: [Int: String] = [:]
    private var engineGen: Int?
    private var restartPending = false

    /// Where the caption goes (the main actor in the app). Called only when it changed.
    public var onCaption: (@Sendable (StreamCaption) -> Void)?
    /// The layer ended the sentence (`StableText`, or a stop) before the recogniser's own final: the app must cancel that recognition and start a new
    /// one (R10). The driver then expects the next recognition to carry a higher number, and drops what an older one still delivers. Without this
    /// callback the driver cannot tell a late result from a new one, so it keeps the number it has.
    public var onRecognitionEnded: (@Sendable () -> Void)?

    /// The kinds the controller's hands can do for a spoken clause, and the door can match: no numbers, no device phrases, no `undo` (the iPhone
    /// matcher has no such kind), and `type` and `press` stay with the model path, so a sentence that holds them goes whole to the model.
    public static let capabilities: Set<String> = ["scroll", "page", "again", "clear", "back", "home", "open"]

    /// The languages whose stream word lists a native speaker has reviewed (REALTIME-VOICE-SPEC K2). A missing negation in an unreviewed list could let
    /// "don't go back" run `back`, so for every other language the sentence stays one piece, as it was before streaming: the layer cuts nothing and
    /// runs nothing early. English only until the owner has reviewers; the 13 other lists are marked "not reviewed" in their source files.
    public static let reviewedLanguages: Set<String> = ["en"]

    /// Whether this driver cuts sentences at all: the setting is on and every language the person speaks has a reviewed list.
    public let streams: Bool

    public init(session: DriveSession, mode: DriveMode = .drive, clock: ControllerClock, langs: [String], config: StreamConfig = StreamConfig()) {
        self.session = session; self.mode = mode; self.clock = clock; self.langs = langs
        let primary = langs.map { String($0.lowercased().split(separator: "-").first ?? "") }.filter { !$0.isEmpty }
        let reviewed = primary.allSatisfy { Self.reviewedLanguages.contains($0) }
        streams = config.stream && reviewed
        var c = config
        c.stream = streams
        if !streams { c.earlyOpen = false }
        self.config = c
        self.caps = Self.capabilities
    }

    // MARK: what the app tells the driver (all of these return at once; the work is done in order)

    /// Listening was opened by a touch. A new `ClauseStream` is made, with the apps as they are now.
    ///
    /// `speaking`: Updraft's own voice is in the air at this moment (an answer that goes on after its run ended, or the 600 ms after it). A new stream
    /// knows nothing of what was said to the one before it, so the app says it here, in the same step: the first recognition starts tainted (R4), and
    /// nothing of it is cut, committed or sent to the model. `speaking(false)` lifts it, as for speech that starts while listening.
    public func listen(generation: Int, speaking: Bool = false) {
        enqueue(.listen, gen: generation, reset: true)
        if speaking { enqueue(.speaking(true), gen: nil) }      // behind the listen, so it taints the recognition the new stream just opened
    }

    public func partial(_ text: String, generation: Int, unstableFrom: Int? = nil) { enqueue(.partial(text, unstableFrom: unstableFrom), gen: generation) }
    public func final(_ text: String, generation: Int, confidence: Double? = nil) { enqueue(.final(text, conf: confidence), gen: generation) }
    public func speaking(_ on: Bool) { enqueue(.speaking(on), gen: nil) }
    /// A touch outside Updraft's windows: the queue is cleared.
    public func touch() { enqueue(.touch, gen: nil) }
    public func stopListening() {
        enqueue(.stopListening, gen: nil)
        ticker?.cancel(); ticker = nil
    }

    /// Starts the 50 ms tick (the hold times and the end of an utterance are read on it). Tests call `tick()` themselves.
    public func startTicker() {
        guard ticker == nil else { return }
        let clock = self.clock
        ticker = Task { [weak self] in
            while !Task.isCancelled {
                await clock.sleep(ms: StreamConstants.tickMs)
                self?.tick()
            }
        }
    }

    public func tick() { enqueue(.tick, gen: nil) }

    // MARK: the queue

    private func enqueue(_ input: StreamInput, gen: Int?, reset: Bool = false) {
        let t = clock.nowMs
        qlock.lock()
        queue.append(Item(t: t, input: input, gen: gen, reset: reset))
        let start = !draining
        draining = true
        qlock.unlock()
        if start { Task { [self] in await drain() } }
    }

    private func next() -> Item? {
        qlock.lock(); defer { qlock.unlock() }
        if queue.isEmpty { draining = false; return nil }
        return queue.removeFirst()
    }

    private func drain() async {
        while let item = next() { process(item.t, item.input, gen: item.gen, reset: item.reset) }
    }

    /// True when nothing is queued and no run started by the driver is going (tests wait on this).
    var isIdle: Bool {
        qlock.lock(); defer { qlock.unlock() }
        return queue.isEmpty && !draining && inFlight == 0
    }

    func settle() async {
        for _ in 0..<20_000 { if isIdle { return }; try? await Task.sleep(nanoseconds: 200_000) }
    }

    private func runStarted() { qlock.lock(); inFlight += 1; qlock.unlock() }
    private func runEnded() { qlock.lock(); inFlight -= 1; qlock.unlock() }
    private var ourRuns: Int { qlock.lock(); defer { qlock.unlock() }; return inFlight }

    // MARK: one input

    private func world() -> StreamWorld {
        let registry = session.env.registry()
        let perms = session.env.permissions()
        let apps = registry.apps.map { StreamApp(names: [$0.name], permitted: perms?.appEnabled($0.id) == true, sensitive: $0.sensitive) }
        return StreamWorld(apps: apps)
    }

    private func process(_ t: Double, _ input: StreamInput, gen: Int?, reset: Bool) {
        if reset || (stream == nil && input == .listen) {
            stream = ClauseStream(langs: langs, flavor: .full, config: config, world: world(), caps: caps)
            groupOpen = false; heldNow = nil; caption = StreamCaption(); clauseText = [:]; engineGen = gen; captionEndedAt = nil
        }
        guard let stream else { return }
        // R10 at the engine boundary: a result of a recognition that ended (an older generation) is dropped before anything reads it
        if let g = gen, input.isResult, !acceptGeneration(g) { return } // nothing reads it, and the caption says nothing
        // Not streaming (the setting is off, or a language whose lists nobody reviewed): a sentence is one thing at the end. The partials only
        // feed the caption; nothing is cut, committed or run until the recogniser's final (the stop words of a run that is going are read by
        // `DriveSession.heard`, which the app feeds with every partial as before).
        if !streams, case .partial(let text, _, _, _) = input {
            caption.text = UTF16Text.prefix(text, Self.captionChars); captionEndedAt = nil
            if caption.state == .listening { caption.state = .hearing }
            publish(); return
        }
        refreshHold(stream, t)
        feed(stream, t, input)
        if let g = gen, input.isFinal { engineGen = g + 1 } // the engine starts the next recognition after its own final
        if restartPending {
            restartPending = false
            if let end = onRecognitionEnded { end(); engineGen = (engineGen ?? 0) + 1 }
        }
        clearCaptionIfDue(t)
    }

    private func acceptGeneration(_ g: Int) -> Bool {
        guard let e = engineGen else { engineGen = g; return true }
        if g < e { return false }
        engineGen = g
        return true
    }

    private func feed(_ stream: ClauseStream, _ t: Double, _ input: StreamInput) {
        if captionEndedAt != nil, case .partial = input { var c = StreamCaption(); c.state = caption.state; caption = c; clauseText = [:]; captionEndedAt = nil } // a new sentence
        let events = stream.feed(t, input)
        if case .partial(let text, _, _, _) = input { caption.text = UTF16Text.prefix(text, Self.captionChars) }
        if case .final(let text, _, _) = input { caption.text = UTF16Text.prefix(text, Self.captionChars) }
        var tainted = false
        for e in events {
            if case .drop(let why) = e.event, ["tainted", "stale", "held"].contains(why) { tainted = true }
        }
        if tainted, case .partial = input { caption.text = "" }
        for e in events { handle(e) }
        publish()
    }

    /// R12: nothing commits while a run could not start: a confirmation is up, a run that is not ours is going, or the controller is not ready.
    private func refreshHold(_ stream: ClauseStream, _ t: Double) {
        var want: (on: Bool, why: String)?
        if session.actionHold?.isHeld == true { want = (true, "latch") }       // an account screen is open (ACCOUNTS-SPEC 5)
        else if session.broker.isPending { want = (true, "confirm") }
        else if session.isActive && ourRuns == 0 { want = (true, "service") }
        else if DrivePreflight.check(mode: mode, session.readiness()) != nil { want = (true, "service") }
        if want?.on == heldNow?.on && want?.why == heldNow?.why { return }
        heldNow = want
        for e in stream.feed(t, .hold(on: want?.on ?? false, why: want?.why)) { handle(e) }
    }

    private func clearCaptionIfDue(_ t: Double) {
        guard let ended = captionEndedAt, t - ended >= Self.captionClearMs, caption.state != .acting, caption.state != .thinking, caption.state != .confirm else { return }
        captionEndedAt = nil
        var c = StreamCaption(); c.state = caption.state
        caption = c; clauseText = [:]
        publish()
    }

    // MARK: events to calls

    private func handle(_ te: TimedStreamEvent) {
        switch te.event {
        case .state(let s):
            caption.state = s
            if s == .listening || s == .off { groupOpen = false }
        case .commit(let id, let text, _, _, let phase):
            let first = !groupOpen
            groupOpen = true
            clauseText[id] = text
            caption.clauses.removeAll { $0.id == id }
            caption.clauses.append(CaptionClause(id: id, text: text, status: .running))
            runStarted()
            let session = self.session, mode = self.mode
            Task { [weak self] in
                let r = await session.runClause(text, streamed: phase == .partial, firstOfUtterance: first, mode: mode)
                self?.runEnded()
                switch r {
                case .ran: self?.feedBack(.done(.clause(id), ok: true))
                case .deferred: self?.feedBack(.deferred(id))
                case .failed: self?.feedBack(.done(.clause(id), ok: false))
                }
            }
        case .deferred(let id):
            if let i = caption.clauses.firstIndex(where: { $0.id == id }) { caption.clauses[i].status = .waiting }
        case .done(let rid, let ok):
            if case .clause(let id) = rid, let i = caption.clauses.firstIndex(where: { $0.id == id }) {
                caption.clauses[i].status = ok ? .done : .failed
                if !ok { caption.note = .failed(caption.clauses[i].text) }
            }
        case .cancel: caption.struck = true
        case .revisedAfterRun(let id): caption.note = .revisedAfterRun(clauseText[id] ?? "")
        case .drop(let why):
            if why == "busy" { caption.note = .busy }
            if why == "held" { caption.note = .held(Self.heldReason(session, mode)) }
        case .control(let c):
            switch c {
            case .stop: session.stop(.spokenStop)
            case .cancel:
                if session.broker.isPending { session.broker.decline() } else if session.isActive { session.stop(.spokenStop) }
            }
            if c == .stop { restartPending = true }
        case .final(_, let via, let low):
            if low { caption.note = .misheard }
            captionEndedAt = te.t
            if via == "stable" { restartPending = true } // the layer ended the sentence: the engine's recognition must end too (R10); on its own final it has restarted itself
        case .tail(let task, let prelude):
            let same = groupOpen
            runStarted()
            let session = self.session, mode = self.mode
            Task { [weak self] in
                let r = await session.run(task: task, mode: mode, prelude: prelude, sameUtterance: same)
                self?.runEnded()
                self?.feedBack(.done(.tail, ok: r.ok))
            }
        case .notUnderstood(let text, _, _): caption.note = .notUnderstood(text)
        }
    }

    private static func heldReason(_ s: DriveSession, _ mode: DriveMode) -> String {
        if s.actionHold?.isHeld == true { return "a sign-in screen is open" }
        if s.broker.isPending { return "a confirmation is waiting for you" }
        if let b = DrivePreflight.check(mode: mode, s.readiness()) { return b.message }
        return "a step is still running"
    }

    private func feedBack(_ input: StreamInput) { enqueue(input, gen: nil) }

    private func publish() { onCaption?(caption) }
}

private extension StreamInput {
    var isResult: Bool { if case .partial = self { return true }; if case .final = self { return true }; return false }
    var isFinal: Bool { if case .final = self { return true }; return false }
}
