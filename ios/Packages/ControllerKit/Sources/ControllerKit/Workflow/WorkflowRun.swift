import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

// Running a workflow on the iPhone (docs/NATIVE-APPS-SPEC.md 4.11, 9.6, 12.4 phase I15). The rules of 4.11, each with a test:
//
//  - **Only the person starts one.** `runWorkflow` takes a `WorkflowStart`, which names only the two ways there are: the person's voice and a tap in
//    Updraft's own screen. An App Intent, a Shortcut, a notification, a schedule, a widget or the model has no such value to give (a source scan checks
//    that nothing outside the app's own views and the voice handler mentions it).
//  - **Line by line through the same gates.** Every acting step is parsed (`StepLine`), turned into a command on the *live* screen, and handed to
//    `DriveActor.process`: gate, device gate, confirmation, re-judgement, Hands. A workflow stores no approval; every step that would ask, asks, and the
//    three confirmations of a run still apply.
//  - **Inputs cannot add a verb.** `{{key}}` is replaced in the argument of the already parsed `type` command, once, and the value is never parsed.
//  - **OCR-verified.** A step that names a control finds it by its visible text on the screen as it is *now* (one match, or the run stops); `waitfor` and
//    `expect` read the same table; an acting step waits for the next frame and a blocked screen ends the run.
//  - **The app must be the one it was recorded in.** If another app is in front, the run stops: "This step was recorded in X".
//  - **An imported workflow is not the person's words**: its commands run with the model's origin, so typed text is always shown and flagged.

/// How a workflow was started. There are two ways, and both are the person's own.
public struct WorkflowStart: Equatable, Sendable {
    public enum Source: String, Sendable, CaseIterable { case voice, appTouch }
    public let source: Source
    public init(_ source: Source) { self.source = source }
}

/// "Run <name>" said by the person, matched against the names of their workflows. English verbs for now (other languages after native review).
public enum WorkflowVoice {
    private static let verbs: Set<String> = ["run", "start", "play", "do", "begin", "launch"]

    /// The id of the one workflow whose whole name was said after a verb; nil when none or more than one fits.
    public static func match(_ utterance: String, in workflows: [Workflow]) -> String? {
        var words = MatchText.fold(utterance).split(separator: " ").map(String.init)
        guard let first = words.first, verbs.contains(first) else { return nil }
        words.removeFirst()
        if words.first == "workflow" || words.first == "routine" { words.removeFirst() }
        if words.first == "the" { words.removeFirst() }
        let said = words.joined(separator: " ")
        guard !said.isEmpty else { return nil }
        let hits = workflows.filter { MatchText.fold($0.name) == said }
        return hits.count == 1 ? hits[0].id : nil
    }
}

extension DriveSession {
    /// Waits this long for the front app to read as the step's app after an `open` or a screen change (the header must be seen again).
    static let frontWaitMs = 2_500.0

    func setBlocked(_ b: DriveBlock) { lock.lock(); blocked = b; lock.unlock() }
    func markStep(_ k: Int) { lock.lock(); commandsDone = max(commandsDone, k); lock.unlock() }

    private func frontId() -> String? {
        switch env.front() { case .known(let i), .believed(let i): return i; case .unknown: return nil }
    }

    /// Runs `workflow` with `inputs`. Never throws: the result says how it ended. `mode` is Drive unless the person asked for a Dry-run (which plans each
    /// step against the live screen and moves nothing).
    public func runWorkflow(_ workflow: Workflow, inputs: [String: String], start: WorkflowStart, mode runMode: DriveMode = .drive) async -> DriveResult {
        let name = workflow.name
        return await runCore(task: "Workflow: \(name)", mode: runMode) { result in
            // Everything is checked before the first step moves anything.
            guard case .success(let wf) = WorkflowCodec.validate(workflow) else { result.ok = false; result.summary = "This workflow is not valid, so nothing ran."; return }
            let values: [String: String]
            switch WorkflowCodec.checkValues(wf, inputs) {
            case .failure(let e): result.ok = false; result.summary = e.message; return
            case .success(let v): values = v
            }
            var lines: [StepLine] = []
            for (i, s) in wf.steps.enumerated() {
                guard case .success(let l) = StepLine.parse(s.line) else { result.ok = false; result.summary = "Step \(i + 1) is not valid, so nothing ran."; return }
                lines.append(l)
            }
            // What the person said is what the typed text may be made of: an imported workflow's own words are not.
            let gateTask = wf.inputs.compactMap { values[$0.key] }.joined(separator: " ")
            let origin: Origin = wf.imported ? .model : .user
            record(entry(kind: "run", outcome: "ran", code: "workflow:start", desc: "Workflow started (\(start.source == .voice ? "voice" : "touch"))"))

            var n = 0
            while n < lines.count {
                try checkStop()
                try await whenResumed()
                if discardTaken() { /* a resume: look at the screen again, then the same step */ }
                let line = lines[n]
                let step = wf.steps[n]
                markStep(n + 1)
                publish { $0.step = n + 1; $0.stepText = line.canonical; $0.phase = .working }
                func ui(_ status: String, _ detail: String = "") { self.ui?.step(DriveStep(status: status, desc: "\(n + 1). \(line.canonical)", detail: detail)) }
                func end(_ summary: String, ok: Bool = false) { result.ok = ok; result.summary = summary }

                if !line.leavesTheApp {
                    guard await awaitFront(step.app) else {
                        let there = env.registry().label(step.app)
                        let msg = "This step was recorded in \(there). Open it and run the workflow again."
                        record(entry(kind: "run", app: step.app, verb: line.verbName, outcome: "refused", code: "workflow:app", desc: "Workflow stopped: the app in front is not the one recorded"))
                        setBlocked(DriveBlock(app: step.app, code: "workflow:app", reason: msg))
                        ui("refused", msg)
                        return
                    }
                }

                switch line {
                case .wait(let ms):
                    if runMode == .dryRun { ui("planned"); n += 1; continue }
                    try await pause(ms: Double(min(ms, WorkflowLimits.maxWaitMs)))
                    ui("ok"); n += 1; continue
                case .expect(let text):
                    if runMode == .dryRun { ui("planned", "not checked in a dry run"); n += 1; continue }
                    guard let f = env.frames.newest() else { end("Step \(n + 1): there is no picture of the screen."); return }
                    if try containIfBlocked(f, verb: "expect") { return }
                    if Self.screenHas(text, f.table) { ui("ok"); n += 1; continue }
                    record(entry(verb: "expect", outcome: "failed", code: "workflow:expect", desc: "Expected text was not on the screen"))
                    ui("error", "not on the screen")
                    end("Step \(n + 1): \"\(UTF16Text.prefix(text, 40))\" is not on the screen, so the workflow stopped."); return
                case .waitFor(let text, let ms):
                    if runMode == .dryRun { ui("planned", "not checked in a dry run"); n += 1; continue }
                    let deadline = env.clock.nowMs + Double(ms)
                    var found = false
                    while true {
                        try checkStop()
                        guard let f = env.frames.newest() else { break }
                        if try containIfBlocked(f, verb: "waitfor") { return }
                        if Self.screenHas(text, f.table) { found = true; break }
                        let left = deadline - env.clock.nowMs
                        if left <= 0 { break }
                        _ = await env.frames.next(after: f.seq, capturedAtOrAfterMs: f.atMs, timeoutMs: left)
                    }
                    if found { ui("ok"); n += 1; continue }
                    record(entry(verb: "waitfor", outcome: "failed", code: "workflow:waitfor", desc: "Waited for text that did not appear"))
                    ui("error", "did not appear")
                    end("Step \(n + 1): \"\(UTF16Text.prefix(text, 40))\" did not appear within \(ms / 1000) seconds, so the workflow stopped."); return
                default: break
                }

                // An acting step: the command is made on the screen as it is now.
                guard let frame = env.frames.newest() else { end("Step \(n + 1): there is no picture of the screen."); return }
                let cmd: Command
                switch Self.makeCommand(line, values: values, frame: frame) {
                case .failure(let p): ui("error", p.message); end("Step \(n + 1): \(p.message)"); return
                case .success(let c): cmd = c
                }
                let timer = PerfTimer(env.clock)
                publish { $0.phase = .working }
                let r = await actor.process(cmd, task: gateTask, mode: runMode, origin: origin)
                try checkStop()
                record(entry(app: r.app, verb: cmd.verb.rawValue, risk: r.risk, outcome: r.auditOutcome, confirmed: r.confirmed, code: r.code, desc: r.desc))
                noteFirstAction(r)
                switch r.outcome {
                case .ran:
                    noteRan(cmd, r)
                    if !r.confirmed { timer.finish(.workflowStep, ok: true, into: perf) }   // a step that waited for the person is not a measurement
                    ui("ok")
                    if try await settleWorkflow(cmd) { return }
                    n += 1
                case .planned:
                    ui("planned", r.detail); n += 1
                case .failed(let why):
                    if !r.confirmed { timer.finish(.workflowStep, ok: false, into: perf) }
                    ui("error", why); end("Step \(n + 1) did not work: \(why)"); return
                case .refused(let terminal):
                    ui("refused", r.detail)
                    if terminal { setBlocked(DriveBlock(app: r.app, code: r.code, reason: r.detail)) }
                    end("Step \(n + 1) was refused: \(r.detail)"); return
                case .declined:
                    ui("cancelled", r.detail); self.ui?.speak("Okay, I did not do that.")
                    end("cancelled: you declined step \(n + 1)"); return
                case .timedOut:
                    ui("cancelled", "no answer"); end("cancelled: nobody answered in time"); return
                case .cancelled:
                    ui("refused", "the screen changed")   // a pause (a stop was thrown above): after Resume the same step is made again on the new screen
                case .changed:
                    ui("refused", r.detail); end("stopped: \(r.detail)"); return
                case .limit:
                    ui("refused", r.detail)
                    setBlocked(DriveBlock(app: r.app, code: "limit:confirm", reason: r.detail))
                    return
                case .noFrame:
                    ui("refused", r.detail); end("stopped: \(r.detail)"); return
                }
            }
            result.summary = runMode == .dryRun ? "dry run: planned \(commandsDone) steps, changed nothing" : "Workflow done."
        }
    }

    // MARK: pieces

    /// Waits (a frame at a time) until the front app reads as `app`; false when it does not within `frontWaitMs`.
    private func awaitFront(_ app: String) async -> Bool {
        if frontId() == app { return true }
        let deadline = env.clock.nowMs + Self.frontWaitMs
        var seq = env.frames.newest()?.seq ?? -1
        while env.clock.nowMs < deadline, !shouldStop {
            guard let f = await env.frames.next(after: seq, capturedAtOrAfterMs: env.clock.nowMs - 1, timeoutMs: max(1, deadline - env.clock.nowMs)) else { break }
            seq = f.seq
            if frontId() == app { return true }
        }
        return frontId() == app
    }

    /// Sleeps in slices of at most 250 ms so that a stop is seen within one slice.
    private func pause(ms: Double) async throws {
        var left = ms
        while left > 0 {
            try checkStop()
            let slice = min(250, left)
            await env.clock.sleep(ms: slice)
            left -= slice
        }
        try checkStop()
    }

    /// A blocked screen on an observation step ends the run as contained (the same as after an action). True when it did.
    private func containIfBlocked(_ f: ScreenFrame, verb: String) throws -> Bool {
        guard let hit = screens.blocked(ocrText: f.table.texts) else { return false }
        let reason = "This looks like \(hit.reason). Updraft does not act on it."
        record(entry(verb: verb, outcome: "contained", code: "perm:protected", desc: "Contained: \(hit.reason) appeared"))
        setBlocked(DriveBlock(app: "", code: "perm:protected", reason: reason))
        return true
    }

    /// After an acting step: wait for a picture newer than it, then look at it (a blocked screen ends the run). True when it ended the run.
    private func settleWorkflow(_ cmd: Command) async throws -> Bool {
        let before = env.frames.newest()?.seq ?? -1
        _ = await env.frames.next(after: before, capturedAtOrAfterMs: env.clock.nowMs, timeoutMs: Self.settleWaitMs)
        try checkStop()
        guard let f = env.frames.newest() else { return false }
        return try containIfBlocked(f, verb: cmd.verb.rawValue)
    }

    /// Does some row of the screen contain the text, folded? (`waitfor` and `expect` of 4.11.)
    static func screenHas(_ text: String, _ t: OcrTable) -> Bool {
        let want = MatchText.fold(text)
        guard !want.isEmpty else { return false }
        return t.rows.contains { MatchText.fold($0.name).contains(want) }
    }

    /// The row a visible name means: its folded text equals the name, or else uniquely contains it. Nothing else is a match.
    enum NameMatch: Equatable { case found(OcrRow), none, ambiguous(Int) }
    static func resolve(_ name: String, in t: OcrTable) -> NameMatch {
        let want = MatchText.fold(name)
        guard !want.isEmpty else { return .none }
        let folded = t.rows.map { ($0, MatchText.fold($0.name)) }
        let equal = folded.filter { $0.1 == want }
        if equal.count == 1 { return .found(equal[0].0) }
        if equal.count > 1 { return .ambiguous(equal.count) }
        let contain = folded.filter { $0.1.contains(want) }
        switch contain.count { case 0: return .none; case 1: return .found(contain[0].0); default: return .ambiguous(contain.count) }
    }

    /// The command for one acting step on this frame. `{{key}}` is replaced in the **argument** of the parsed `type` command; nothing is re-parsed.
    static func makeCommand(_ line: StepLine, values: [String: String], frame: ScreenFrame) -> Result<Command, StepLineProblem> {
        let t = frame.table
        let bounds = Bounds(width: t.frameWidth, height: t.frameHeight)
        switch line {
        case .byName(let verb, let name):
            switch resolve(name, in: t) {
            case .none: return .failure(StepLineProblem("there is no \"\(UTF16Text.prefix(name, 40))\" on the screen"))
            case .ambiguous(let n): return .failure(StepLineProblem("\(n) places on the screen read \"\(UTF16Text.prefix(name, 40))\", and Updraft does not guess between them"))
            case .found(let row):
                guard case .command(let c)? = parseLine("\(verb.rawValue) #\(row.id)", ParseOptions(elements: t.elements, bounds: bounds, native: true)) else { return .failure(StepLineProblem("the control cannot be tapped")) }
                return .success(c)
            }
        case .command(var c):
            switch c.verb {
            case .type:
                let text = Placeholders.substitute(c.args.text ?? "", values)
                guard text.utf16.count <= maxTypeChars else { return .failure(StepLineProblem("the text is longer than \(maxTypeChars) characters")) }
                c.args.text = text
                return .success(c)
            case .scroll:
                guard case .command(let s)? = parseLine(line.canonical, ParseOptions(elements: nil, bounds: bounds, native: true)) else { return .failure(StepLineProblem("the scroll is not valid")) }
                return .success(s)
            default: return .success(c)
            }
        default:
            return .failure(StepLineProblem("not an acting step"))
        }
    }
}
