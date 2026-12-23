import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

// The planner loop of the iPhone controller (docs/NATIVE-APPS-SPEC.md 3.2, 4.14, 12.4 phase I14; `Agent.kt` of the Android core): per turn read the
// screen (the OCR table of the newest frame), ask the model, run each command line the moment its newline arrives, until `done`, a stop, a
// permission refusal (which ends the run), or the turn limit. The loop decides nothing about safety: every acting command goes to the
// `DriveActor`, which resolves, gates, confirms and executes it. Everything here works with no network and no model when it stops.

public struct DriveConfig: Equatable, Sendable {
    public var language: String
    public var langs: [String]
    public init(language: String = "", langs: [String] = []) { self.language = language; self.langs = langs }
}

public protocol DriveModel: Sendable {
    func stream(_ req: ModelRequest) -> AsyncThrowingStream<String, Error>
}

/// The app's provider behind the seam: GuideCore's client and the configured provider.
public struct ClientDriveModel: DriveModel {
    public let client: ModelClient
    public let config: @Sendable () -> ProviderConfig
    public init(client: ModelClient, config: @escaping @Sendable () -> ProviderConfig) { self.client = client; self.config = config }
    public func stream(_ req: ModelRequest) -> AsyncThrowingStream<String, Error> { client.stream(config(), req) }
}

/// What a run says aloud when it is told to stop: the stop word of every shipped language, matched on partial results as well (a stop
/// that is heard too often only makes Updraft more careful).
public enum StopWords {
    static let words: Set<String> = ["stop", "stopp", "halt", "para", "parar", "detente", "alto", "pare", "arrete", "arretez", "berhenti", "dur", "durdur", "стоп", "стой", "стой", "стоп", "रुको", "रुकिए", "बंद", "थामो", "থামো", "رک", "رکو", "قف", "توقف"]
    static let cjk = ["止まれ", "止めて", "ストップ", "やめて", "停止", "停下", "别动", "停"]

    public static func matches(_ text: String) -> Bool {
        let f = MatchText.fold(text)
        if f.isEmpty { return false }
        for tok in f.split(separator: " ") {
            let bare = String(tok).trimmingCharacters(in: CharacterSet.punctuationCharacters.union(.symbols))
            if words.contains(MatchText.fold(bare)) { return true }
        }
        return cjk.contains { f.contains(MatchText.fold($0)) }
    }
}

public final class DriveSession: @unchecked Sendable {
    public static let maxTurns = 8
    public static let maxCommandsPerTurn = 14
    public static let settleWaitMs = 1_200.0

    struct StopSignal: Error {}

    final class TurnState: @unchecked Sendable {
        var results: [String] = []
        var acted = 0, ran = 0, refused = 0, count = 0
        var done: String?
        var failed: String?
        var lastRefusal = ""
        var declined = false
        /// A streamed clause that waits for the end of the sentence (nothing ran).
        var deferred = false
    }

    let actor: DriveActor
    let env: DriveEnvironment
    let model: DriveModel
    let broker: ConfirmationBroker
    let tracker: FrontAppTracker
    let audit: AuditLog?
    let readiness: @Sendable () -> DriveReadiness
    let config: @Sendable () -> DriveConfig
    let screens: SensitiveScreens
    let kill: KillSwitch?
    let instant: InstantMatcher
    public weak var ui: DriveUI?

    let lock = NSLock()
    var running = false
    var stopReason: StopReason?
    var paused = false
    var pauseReason = ""
    var discard = false
    var wake: CheckedContinuation<Void, Never>?
    var turnTask: Task<Void, Error>?
    var mode = DriveMode.dryRun
    var task = ""
    var snap = DriveSnapshot()
    var commandsDone = 0
    var blocked: DriveBlock?
    var notes: [String] = []
    /// The say, answer and show commands that ran.
    public private(set) var executed: [Command] = []
    /// The acting commands that the Hands **did** in the last task, in order, with the app and the visible name each had (phase I15: "save what I just
    /// did as ..."). A command is put here only when the Actor reported it ran: never a plan, a refusal, a failure, a decline or model text that did not run.
    public private(set) var ranSteps: [RanStep] = []
    /// Where the timings of 9.6 go (local only, `PerfLog`). Optional: nothing is timed without it.
    public var perf: PerfSink?
    /// "An account screen is open" (ACCOUNTS-SPEC 5). Set by the app from the account latch; it can only refuse, and it is given to the Actor and the broker.
    public var actionHold: ActionHold? { didSet { actor.actionHold = actionHold; broker.actionHold = actionHold } }
    /// The screen changed without Updraft (a touch outside its windows): the voice layer clears its queue (REALTIME-VOICE-SPEC 7.5).
    public var onUnexpectedTouch: (@Sendable () -> Void)?
    /// The command lines that an utterance's clauses already ran before this (tail) run: told to the model, with no authority (REALTIME-VOICE-SPEC 6.3).
    var pendingPrelude: [String] = []
    /// When the person's speech ended (the app calls `noteSpeechEnded` on the recogniser's final result); consumed by the first acting command.
    var speechEndedAtMs: Double?

    public init(actor: DriveActor, env: DriveEnvironment, model: DriveModel, broker: ConfirmationBroker, tracker: FrontAppTracker, audit: AuditLog?,
                readiness: @escaping @Sendable () -> DriveReadiness, config: @escaping @Sendable () -> DriveConfig = { DriveConfig() },
                kill: KillSwitch? = nil, screens: SensitiveScreens = .shared, ui: DriveUI? = nil) {
        self.actor = actor; self.env = env; self.model = model; self.broker = broker; self.tracker = tracker; self.audit = audit
        self.readiness = readiness; self.config = config; self.kill = kill; self.screens = screens; self.ui = ui
        let clock = env.clock
        self.instant = InstantMatcher(now: { clock.nowMs })
        actor.setShouldStop { [weak self] in self?.shouldStop ?? true }
        broker.onChange = { [weak self] p in self?.confirmationChanged(p) }
        tracker.onUnexpectedChange = { [weak self] in self?.pause("the screen changed without Updraft"); self?.onUnexpectedTouch?() }
        kill?.onEngage { [weak self] in self?.stop(.killSwitch) }
    }

    // MARK: state

    public var isActive: Bool { lock.lock(); defer { lock.unlock() }; return running }
    public var snapshot: DriveSnapshot { lock.lock(); defer { lock.unlock() }; return snap }
    public var currentStopReason: StopReason? { lock.lock(); defer { lock.unlock() }; return stopReason }

    var shouldStop: Bool {
        lock.lock(); let s = stopReason != nil; lock.unlock()
        return s || (kill?.isEngaged ?? false)
    }

    func publish(_ change: (inout DriveSnapshot) -> Void) {
        lock.lock(); change(&snap); let s = snap; lock.unlock()
        ui?.snapshotChanged(s)
    }

    func confirmationChanged(_ p: ConfirmationBroker.Pending?) {
        publish {
            $0.confirmation = p?.display
            // A pause that arrived while the confirmation was opening stays a pause on the screen (the Resume button depends on it).
            if case .paused = $0.phase { return }
            if p != nil { $0.phase = .awaitingConfirmation } else if $0.phase == .awaitingConfirmation { $0.phase = .working }
        }
        // Spec 9.4: "shown on the Live Activity and spoken". During a run the person is in another app, and all the Dynamic Island shows
        // there is the number: without the sentence they would be allowing something they were never told.
        if let p { ui?.speak(Self.confirmationSpeech(p.display)) }
    }

    /// What is said when a confirmation opens: what would be done (a text to type in full), why it asks, and how to answer. Never the number:
    /// it is on the screen only, and the broker draws one that this sentence does not contain (`Pending.mentioned`).
    static func confirmationSpeech(_ c: ConfirmationDisplay) -> String {
        var parts = ["Allow this?"]
        parts.append(c.preview.isEmpty ? c.description : "Type: \(c.preview)")
        if c.modelWritten { parts.append("The text was written by the model.") }
        if c.boardButtonOnly { parts.append("Press the button on the board once. Nothing else can allow this.") }
        else if c.channels.contains(.spokenNumber) { parts.append("Say the number on the screen, or press the board's button once. Say no to cancel.") }
        else { parts.append("Press the board's button once. Say no to cancel.") }
        return UTF16Text.prefix(parts.map { MatchText.displayText($0) }.joined(separator: " "), 600)
    }

    /// May the model be shown the text of the screen in front? Only when Updraft believes a declared app is in front and the person gave that
    /// app `read` (spec 6.1, driver.md section 3 rule 4). With an unknown app in front the screen could be anything on the phone: the model gets
    /// the sentence that it may only open an app or go home, and none of the text.
    static func mayShowScreen(front: FrontApp, registry: DeclaredRegistry, permissions: Permissions?) -> Bool {
        guard let p = permissions else { return false }
        switch front {
        case .known(let id), .believed(let id): return p.can(registry, id, .read)
        case .unknown: return false
        }
    }

    // MARK: stopping, pausing

    /// Every stop path ends here (the app's Stop, the Live Activity, Control Center, the board's button, a lost link, the end of the broadcast,
    /// a failed self-test, the kill switch, the person's voice). It takes effect at once, mid-gesture: the Hands release everything, a pending
    /// confirmation is cancelled, the model stream is cancelled. It needs no network and no model, and works in every state, also paused.
    public func stop(_ reason: StopReason) {
        lock.lock()
        let was = running
        if was, stopReason == nil { stopReason = reason }
        let t = turnTask
        let w = wake; wake = nil
        lock.unlock()
        actor.stop()
        t?.cancel()
        w?.resume()
    }

    /// Nothing new runs until `resume`. A confirmation that is up is cancelled first.
    @discardableResult
    public func pause(_ reason: String) -> Bool {
        lock.lock()
        guard running, !paused, stopReason == nil else { lock.unlock(); return false }
        paused = true; pauseReason = reason
        lock.unlock()
        broker.cancel()
        publish { $0.phase = .paused(reason) }
        return true
    }

    /// Never automatic. Drops the rest of the turn and starts the next on a fresh screen.
    @discardableResult
    public func resume() -> Bool {
        lock.lock()
        guard paused else { lock.unlock(); return false }
        paused = false; discard = true
        let t = turnTask
        let w = wake; wake = nil
        lock.unlock()
        publish { $0.phase = .working }
        t?.cancel()
        w?.resume()
        return true
    }

    func whenResumed() async throws {
        while true {
            lock.lock()
            if stopReason != nil { lock.unlock(); throw StopSignal() }
            if !paused { lock.unlock(); return }
            lock.unlock()
            await withCheckedContinuation { (c: CheckedContinuation<Void, Never>) in
                lock.lock()
                if paused, stopReason == nil { wake = c; lock.unlock() } else { lock.unlock(); c.resume() }
            }
        }
    }

    func checkStop() throws {
        if shouldStop {
            lock.lock(); if stopReason == nil, kill?.isEngaged == true { stopReason = .killSwitch }; lock.unlock()
            throw StopSignal()
        }
    }

    // MARK: inputs from outside

    /// What the recogniser heard (a partial or a final). "Stop" always counts (also while Updraft speaks); a confirmation number does not count
    /// while it speaks. Stop and cancel are also read as the last clause of a longer sentence ("scroll down, stop"): only when Updraft is not
    /// speaking (its own sentence may end in such a word, REALTIME-VOICE-SPEC 7.1). A cancel word answers a confirmation that is up with no,
    /// else it stops the run. Both can only end something, and neither needs the model or the network (R5).
    public func heard(_ text: String, whileSpeaking: Bool) {
        guard isActive else { return }
        if StopWords.matches(text) { stop(.spokenStop); return }
        switch SpokenControls.parse(text, langs: config().langs, lastClause: !whileSpeaking) {
        case .stop?: stop(.spokenStop); return
        case .cancel?:
            if broker.isPending { broker.decline() } else { stop(.spokenStop) }
            return
        case nil: break
        }
        broker.heard(text, duringSpeech: whileSpeaking)
    }

    /// The recogniser delivered the final result of an utterance: the next thing heard is a new one (`ConfirmationBroker.utteranceEnded`).
    public func utteranceEnded() { broker.utteranceEnded() }

    public func boardEvent(_ e: BoardEvent) {
        switch e {
        case .stopPressed: stop(.boardButton)
        case .linkLost:
            lock.lock(); let drive = running && mode == .drive; lock.unlock()
            if drive { stop(.linkLoss) }
        case .confirmed(let id): broker.boardConfirmed(requestId: id)
        case .confirmTimedOut: broker.boardTimedOut()
        case .armed: break
        }
    }

    /// The recogniser's final result for what the person said arrived: the clock for "end of speech to first action" (9.6) starts now.
    public func noteSpeechEnded() { lock.lock(); if ranSteps.isEmpty { speechEndedAtMs = env.clock.nowMs }; lock.unlock() }

    public func broadcastEnded() { stop(.broadcastEnded) }
    public func selfTestFailed() { stop(.selfTestFailed) }

    /// Every frame the broadcast delivers, in order: the belief about the front app, and the pause when the screen changed on its own.
    public func frameArrived(_ f: ScreenFrame) { tracker.observe(f) }

    /// About every 250 ms while a run is active: the confirmation's 24 s.
    public func tick() { broker.tick() }

    // MARK: audit

    func record(_ e: AuditEntry) { audit?.record(e) }

    func entry(kind: String = "cmd", app: String = "", verb: String = "", risk: String = "", outcome: String, confirmed: Bool = false, code: String = "", desc: String = "") -> AuditEntry {
        AuditEntry(t: env.clock.nowMs, kind: kind, app: app, verb: verb, risk: risk, outcome: outcome, confirmed: confirmed, code: code, desc: desc)
    }

    // MARK: the run

    /// Runs one request. The result says how it ended; it never throws.
    public func run(task taskText: String, mode runMode: DriveMode) async -> DriveResult {
        await runCore(task: taskText, mode: runMode) { result in try await self.loop(&result) }
    }

    /// The tail of a spoken utterance (REALTIME-VOICE-SPEC 6.2): one model run for the whole final transcript, told which command lines the
    /// utterance's earlier clauses already ran ("Already done for this request"). The lines carry no authority: they are never run again and
    /// loosen nothing in the gate. `sameUtterance` keeps the three confirmations of the clauses that came first (one utterance is one task).
    public func run(task taskText: String, mode runMode: DriveMode, prelude: [String], sameUtterance: Bool) async -> DriveResult {
        setPrelude(Self.cleanPrelude(prelude))
        defer { setPrelude([]) }
        return await runCore(task: taskText, mode: runMode, fresh: !sameUtterance) { result in try await self.loop(&result) }
    }

    private func setPrelude(_ lines: [String]) { lock.lock(); pendingPrelude = lines; lock.unlock() }
    func takePrelude() -> [String] { lock.lock(); defer { lock.unlock() }; return pendingPrelude }

    /// At most six lines of at most 120 characters, readable text only.
    static func cleanPrelude(_ lines: [String]) -> [String] {
        lines.suffix(6).map { UTF16Text.prefix(MatchText.displayText($0), 120) }.filter { !$0.isEmpty }
    }

    /// The part every run shares (a model run and a workflow run, `WorkflowRun.swift`): one run at a time, the preflight, the stop paths and the end.
    func runCore(task taskText: String, mode runMode: DriveMode, fresh: Bool = true, body: (inout DriveResult) async throws -> Void) async -> DriveResult {
        lock.lock()
        if running { lock.unlock(); var r = DriveResult(); r.ok = false; r.summary = "a task is already running"; return r }
        running = true; stopReason = nil; paused = false; discard = false; mode = runMode; task = taskText
        commandsDone = 0; blocked = nil; notes = []
        if fresh { executed = []; ranSteps = [] }
        lock.unlock()
        defer { lock.lock(); running = false; turnTask = nil; speechEndedAtMs = nil; lock.unlock() }
        if fresh { actor.beginRun() }
        tracker.reset()
        publish { $0 = DriveSnapshot(); $0.mode = runMode; $0.task = taskText; $0.phase = .thinking }

        var result = DriveResult()
        if actionHold?.isHeld == true {
            // an account screen is open: nothing starts (the first check, before the preflight)
            record(entry(kind: "run", outcome: "refused", code: ActionHold.code, desc: "Run not started"))
            result.ok = false; result.summary = ActionHold.refusal
            result.blocked = DriveBlock(app: "", code: ActionHold.code, reason: ActionHold.refusal)
            publish { $0.phase = .blocked }
            return result
        }
        if let b = DrivePreflight.check(mode: runMode, readiness()) {
            record(entry(kind: "run", outcome: "refused", code: b.code, desc: "Run not started"))
            result.ok = false; result.summary = "blocked: \(b.message)"
            result.blocked = DriveBlock(app: "", code: b.code, reason: b.message)
            publish { $0.phase = .blocked }
            return result
        }
        do {
            try await body(&result)
        } catch is StopSignal {
            return stoppedResult(&result)
        } catch is CancellationError {
            if currentStopReason != nil || shouldStop { return stoppedResult(&result) }
            result.ok = false; result.summary = "cancelled"
        } catch {
            if currentStopReason != nil || shouldStop { return stoppedResult(&result) }
            result.ok = false; result.summary = "\(error)"
            publish { $0.phase = .error(result.summary) }
            return result
        }
        if currentStopReason != nil || shouldStop { return stoppedResult(&result) }
        result.commands = commandsDone
        if let b = blocked {
            result.ok = false; result.blocked = b; result.summary = "blocked: \(b.reason)"
            publish { $0.phase = .blocked }
        } else {
            publish { $0.phase = result.ok ? .done : .error(result.summary) }
        }
        return result
    }

    func stoppedResult(_ r: inout DriveResult) -> DriveResult {
        lock.lock(); let why = stopReason ?? (kill?.isEngaged == true ? StopReason.killSwitch : StopReason.appStop); lock.unlock()
        actor.stop()
        r.ok = false; r.stopped = why; r.summary = "stopped: \(why.message)"; r.commands = commandsDone
        record(entry(kind: "stop", outcome: "stopped", code: why.auditCode, desc: "Stopped: \(why.message)"))
        publish { $0.phase = .stopped(why); $0.confirmation = nil }
        return r
    }

    func loop(_ result: inout DriveResult) async throws {
        let runMode = mode
        // The person's own words may be an instant command ("go home", "scroll down"): those run as the person's, in both modes.
        if let first = env.frames.newest() {
            let t = first.table
            if let text = instant.match(task, screen: ScreenSize(width: t.frameWidth, height: t.frameHeight), langs: config().langs) {
                result.instant = true
                publish { $0.phase = .working }
                let parser = LineParser(ParseOptions(elements: t.elements, bounds: Bounds(width: t.frameWidth, height: t.frameHeight), native: true))
                let turn = TurnState()
                let cmds = parser.feed(text) + parser.flush()
                for (i, c) in cmds.enumerated() {
                    try await handle(c, more: i < cmds.count - 1, origin: .user, turn: turn)
                    if turn.done != nil { break }
                }
                if !discardTaken() { summarise(turn, &result); result.commands = commandsDone; return }
            }
        }

        let done = takePrelude()
        if !done.isEmpty { notes.append("Already done for this request: \(done.joined(separator: "; ")). Do not do these again.") }
        var history: [ChatMessage] = []
        var results: [String] = []
        var turnNo = 0
        while turnNo < Self.maxTurns {
            try checkStop()
            try await whenResumed()
            _ = discardTaken()
            guard let frame = env.frames.newest() else { result.ok = false; result.summary = "there is no picture of the screen"; return }
            let t = frame.table
            let isBlocked = screens.blocked(ocrText: t.texts) != nil
            let unreadable = !Self.mayShowScreen(front: env.front(), registry: env.registry(), permissions: env.permissions())
            let cfg = config()
            publish { $0.phase = .thinking }
            for i in history.indices where history[i].role == "user" { history[i].content = Prompts.omitElementTable(history[i].content) }
            history.append(ChatMessage(role: "user", content: ActPrompt.turn(task: task, frame: frame, front: env.front(), registry: env.registry(), permissions: env.permissions(), turn: turnNo,
                                                                         results: results, notes: notes, language: cfg.language, blocked: isBlocked, unreadable: unreadable)))
            let req = ModelRequest(system: ActPrompt.system(mode: runMode), messages: history, image: nil, maxTokens: 700)
            let parser = LineParser(ParseOptions(elements: isBlocked || unreadable ? nil : t.elements, bounds: Bounds(width: t.frameWidth, height: t.frameHeight), native: true))
            let turn = TurnState()
            let reply = ReplyBox()
            let stream = model.stream(req)
            let job = Task { [self] in
                for try await chunk in stream {
                    try Task.checkCancellation()
                    try checkStop()
                    reply.text += chunk
                    let batch = parser.feed(chunk)
                    for (i, c) in batch.enumerated() {
                        if turn.count >= Self.maxCommandsPerTurn { break }
                        try await handle(c, more: i < batch.count - 1, origin: .model, turn: turn)
                        if turn.done != nil { break }
                    }
                    if turn.done != nil || turn.count >= Self.maxCommandsPerTurn { break }
                }
            }
            // A stop that arrived after this turn's stop check and before this line found no turn to cancel. It is looked for again here, under the
            // same lock `stop` takes: whichever of the two came first, the turn is cancelled and does not wait for a model that may say nothing (R5).
            lock.lock(); turnTask = job; let stopAsked = stopReason != nil; lock.unlock()
            if stopAsked || shouldStop { job.cancel() }
            do { try await job.value } catch is CancellationError {
                lock.lock(); let dropped = discard && stopReason == nil; lock.unlock()
                if !dropped { throw CancellationError() }
            }
            lock.lock(); turnTask = nil; lock.unlock()
            try checkStop()
            if turn.done == nil, !discardPeek() {
                let rest = parser.flush()
                for (i, c) in rest.enumerated() {
                    try await handle(c, more: i < rest.count - 1, origin: .model, turn: turn)
                    if turn.done != nil { break }
                }
            }
            history.append(ChatMessage(role: "assistant", content: reply.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "(no commands)" : reply.text))
            results = turn.results
            // A pause (or a resume that dropped the turn) never ends the run by itself: wait for the person, then look at the screen again.
            if isPaused || discardPeek() {
                try await whenResumed()
                _ = discardTaken()
                results = turn.results + [Self.touchLine]
                turnNo += 1
                continue
            }
            if blocked != nil { return }
            if let f = turn.failed { result.ok = false; result.summary = f; return }
            if let d = turn.done { result.summary = d; if turn.declined { result.ok = false }; return }
            if turn.count == 0 {
                let prose = parser.prose.joined(separator: " ")
                if !prose.isEmpty { ui?.speak(UTF16Text.prefix(prose, 600)) }
                result.summary = prose.isEmpty ? "the model wrote no commands" : "answered"; result.ok = !prose.isEmpty
                return
            }
            if turn.ran == 0 && turn.refused > 0 {
                result.ok = false
                result.summary = turn.lastRefusal.isEmpty ? "nothing could run" : "blocked: \(turn.lastRefusal)"
                return
            }
            if runMode != .drive || turn.acted == 0 {
                result.summary = runMode == .dryRun ? "dry run: planned \(commandsDone) steps, changed nothing" : "finished"
                return
            }
            if turnNo == Self.maxTurns - 1 { result.summary = "stopped after \(Self.maxTurns) turns"; result.ok = false }
            turnNo += 1
        }
        result.turns = turnNo
    }

    final class ReplyBox: @unchecked Sendable { var text = "" }

    public static let touchLine = "the user touched the screen; look at it again"
    var isPaused: Bool { lock.lock(); defer { lock.unlock() }; return paused }

    func discardTaken() -> Bool { lock.lock(); defer { lock.unlock() }; let d = discard; discard = false; return d }
    func discardPeek() -> Bool { lock.lock(); defer { lock.unlock() }; return discard }

    func summarise(_ turn: TurnState, _ r: inout DriveResult) {
        if blocked != nil { return }
        if let f = turn.failed { r.ok = false; r.summary = f; return }
        if let d = turn.done { r.summary = d; if turn.declined { r.ok = false }; return }
        if turn.ran == 0 && turn.refused > 0 { r.ok = false; r.summary = turn.lastRefusal.isEmpty ? "nothing could run" : "blocked: \(turn.lastRefusal)"; return }
        r.summary = mode == .dryRun ? "dry run: nothing was changed" : "done"
    }

    // MARK: one command

    func block(app: String, code: String, reason: String, turn: TurnState) {
        blocked = DriveBlock(app: app, code: code, reason: reason)
        turn.done = "blocked: \(reason)"
    }

    func handle(_ parsed: ParsedLine, more: Bool, origin: Origin, turn: TurnState, streamed: Bool = false) async throws {
        try checkStop()
        try await whenResumed()
        if discardPeek() { return }
        if turn.failed != nil { return }
        turn.count += 1
        commandsDone += 1
        publish { $0.step = self.commandsDone }
        guard case .command(let cmd) = parsed else {
            if case .error(let e) = parsed { turn.results.append("\(e.raw): not run (\(e.message))"); ui?.step(DriveStep(status: "error", desc: UTF16Text.prefix(MatchText.displayText(e.raw), 120), detail: e.message)) }
            return
        }
        let desc = describe(GateCommand(cmd))
        func step(_ status: String, _ detail: String = "") { ui?.step(DriveStep(status: status, desc: desc, detail: detail)) }
        publish { $0.stepText = desc }
        let a = cmd.args

        switch cmd.verb {
        case .say:
            executed.append(cmd); ui?.speak(a.text ?? ""); step("ok"); turn.ran += 1; return
        case .note:
            notes.append(a.text ?? ""); step("ok"); turn.ran += 1; return
        case .done:
            turn.done = (a.text ?? "").isEmpty ? "done" : a.text; step("ok"); turn.ran += 1; return
        case .wait:
            step("ok"); turn.ran += 1
            await env.clock.sleep(ms: min(a.ms ?? 0, 3_000))
            try checkStop()
            return
        case .answer:
            executed.append(cmd); ui?.answer(a.text ?? ""); step("ok"); turn.ran += 1; return
        default: break
        }
        if cmd.verb.isShow {
            // No overlay on iPhone (the pointer is the system's): a show command is recorded and acknowledged, never acted on.
            executed.append(cmd); step("ok"); turn.ran += 1; return
        }
        guard cmd.verb.mutates else { step("ok"); return }

        publish { $0.phase = .working }
        let r = await actor.process(cmd, task: task, mode: mode, origin: origin, streamed: streamed)
        try checkStop()
        if r.deferred { turn.deferred = true; commandsDone -= 1; return } // nothing ran, nothing is recorded: the clause waits for the end of the sentence
        record(entry(app: r.app, verb: cmd.verb.rawValue, risk: r.risk, outcome: r.auditOutcome, confirmed: r.confirmed, code: r.code, desc: r.desc))
        noteFirstAction(r)
        switch r.outcome {
        case .ran:
            noteRan(cmd, r)
            turn.acted += 1; turn.ran += 1; step("ok"); turn.results.append("\(cmd.raw): ok")
            await settleAndContain(cmd, turn: turn, more: more)
        case .failed(let why):
            turn.acted += 1; turn.ran += 1; step("error", why); turn.results.append("\(cmd.raw): failed (\(why))")
            await settleAndContain(cmd, turn: turn, more: more)
        case .planned:
            turn.ran += 1; step("planned", r.detail); turn.results.append("\(cmd.raw): planned only (dry run)")
        case .refused(let terminal):
            turn.refused += 1; turn.lastRefusal = r.detail
            step("refused", r.detail); turn.results.append("\(cmd.raw): refused (\(r.detail))")
            if terminal { block(app: r.app, code: r.code, reason: r.detail, turn: turn) }
        case .declined:
            step("cancelled", r.detail); turn.results.append("\(cmd.raw): the user declined")
            ui?.speak("Okay, I did not do that.")
            turn.done = "cancelled: you declined a step"; turn.declined = true
        case .timedOut:
            step("cancelled", "no answer"); turn.results.append("\(cmd.raw): nobody answered")
            turn.done = "cancelled: nobody answered in time"; turn.declined = true
        case .cancelled:
            // a stop is thrown by `checkStop` above; what is left is a pause
            step("refused", "the screen changed"); turn.results.append("\(cmd.raw): not run (the user touched the screen)")
        case .changed:
            step("refused", r.detail); turn.refused += 1; turn.lastRefusal = r.detail
            turn.results.append("\(cmd.raw): not run (\(r.detail))"); turn.failed = "stopped: \(r.detail)"
        case .limit:
            step("refused", r.detail); turn.refused += 1
            block(app: r.app, code: "limit:confirm", reason: r.detail, turn: turn)
        case .noFrame:
            step("refused", r.detail); turn.refused += 1; turn.failed = "stopped: \(r.detail)"
        }
    }

    /// Puts a command the Hands did on the ledger of what ran (`ranSteps`).
    func noteRan(_ cmd: Command, _ r: StepReport) {
        var app = r.app
        switch cmd.verb {
        case .open:
            if case .app(let id)? = env.registry().resolveApp(cmd.args.name ?? "") { app = id } else { app = "" }
        case .press where cmd.args.element == nil && (cmd.args.key == "home" || cmd.args.key == "recents"):
            app = homeApp
        default: break
        }
        lock.lock(); ranSteps.append(RanStep(app: app, command: cmd, targetName: r.targetName)); lock.unlock()
    }

    /// "End of speech to first action" (9.6), once per spoken request: from `noteSpeechEnded` to the first acting command that was performed.
    func noteFirstAction(_ r: StepReport) {
        lock.lock(); let t = speechEndedAtMs; if t != nil { speechEndedAtMs = nil }; lock.unlock()
        guard let t else { return }
        switch r.outcome {
        case .ran, .failed: perf?.record(.speechToFirstAction, ms: env.clock.nowMs - t, ok: r.outcome == .ran)
        default: lock.lock(); speechEndedAtMs = t; lock.unlock()   // a refusal or a question is not an action: keep waiting for the first one
        }
    }

    /// After an action: wait for a picture newer than it, then look at it. A blocked screen that appears ends the run as contained: nothing is
    /// sent to the board for it (the Hands refuse on a blocked screen anyway) and the model is not shown it.
    func settleAndContain(_ cmd: Command, turn: TurnState, more: Bool) async {
        if more { return }
        let before = env.frames.newest()?.seq ?? -1
        _ = await env.frames.next(after: before, capturedAtOrAfterMs: env.clock.nowMs, timeoutMs: Self.settleWaitMs)
        if let f = env.frames.newest(), let hit = screens.blocked(ocrText: f.table.texts) {
            let reason = "This looks like \(hit.reason). Updraft does not act on it."
            record(entry(verb: cmd.verb.rawValue, outcome: "contained", code: "perm:protected", desc: "Contained: \(hit.reason) appeared"))
            block(app: "", code: "perm:protected", reason: reason, turn: turn)
        }
    }
}

/// Stops a run from outside the session, for the code that has the Live Activity, Control Center and app buttons: each button is a
/// `GuideControlling` with its own reason (`ControlDispatcher` calls `stop()`; `next` and `repeat` do nothing on a drive session).
@MainActor
public final class DriveControlAdapter: GuideControlling {
    let session: DriveSession
    let reason: StopReason
    public init(session: DriveSession, reason: StopReason) { self.session = session; self.reason = reason }
    public var isActive: Bool { session.isActive }
    public func userAskedNext() {}
    public func repeatStep() {}
    public func stop() { session.stop(reason) }
}
