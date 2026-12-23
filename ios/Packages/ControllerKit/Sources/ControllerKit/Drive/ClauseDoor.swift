import Foundation
import GuideCore
import GateKit

// The clause door of the drive session (docs/REALTIME-VOICE-SPEC.md 5.2, 6.3, 12.4 phase I-S2). A spoken sentence is cut into clauses by
// GateKit's `ClauseStream`; each local clause comes here as the person's own words and runs through the same planner path as a typed
// task: the instant matcher, the command parser, the Actor (resolve, gate, device gate, confirmation, re-judge, execute). Nothing else
// can start an action from speech. The door adds one restriction and one allowance:
//
//   * a clause heard before the end of the sentence (`streamed`) runs only when it is on the early allowlist (scroll, page, again, clear,
//     back, home and, with the person's setting, `open` of a declared, enabled, non-sensitive app) AND the gate's verdict is plainly `run`.
//     Any other verdict (confirm, refuse), a blocked screen, a pending confirmation, a run that is going or a preflight that fails make
//     the clause wait: `deferred`, no pill, no refusal recorded, nothing sent to the board. At the end of the sentence it comes again as a
//     normal clause with today's confirmation.
//   * the model is never asked from here.

/// What came of a clause handed to the door.
public enum ClauseStart: Equatable, Sendable {
    /// It ran to its end (the Hands said done).
    case ran
    /// It did not run and waits for the end of the sentence (streamed clauses only).
    case deferred
    /// It did not run: refused, stopped, no longer on the screen, or not a command the matcher knows.
    case failed
}

extension DriveSession {
    /// Runs one clause of a spoken sentence. `text` is the raw span the person said (R11): the door matches it itself, on the real screen, with
    /// its own 15 s memory for "again". `firstOfUtterance` starts the three confirmations of the sentence; the clauses after it share them.
    public func runClause(_ text: String, streamed: Bool, firstOfUtterance: Bool, mode runMode: DriveMode = .drive) async -> ClauseStart {
        if streamed {
            // Silent checks: a clause that waits leaves no audit entry, no refusal, no phase change.
            if actionHold?.isHeld == true || isActive || shouldStop || broker.isPending || actor.awaitingUser { return .deferred }
            if DrivePreflight.check(mode: runMode, readiness()) != nil { return .deferred }
        }
        let box = ClauseBox()
        let result = await runCore(task: text, mode: runMode, fresh: firstOfUtterance) { result in
            try await self.clauseBody(&result, text: text, streamed: streamed, box: box)
        }
        if box.deferred { return .deferred }
        if streamed, result.summary == "a task is already running" { return .deferred }
        return result.ok ? .ran : .failed
    }

    final class ClauseBox: @unchecked Sendable { var deferred = false }

    /// The verbs a streamed clause may carry: scroll, clear, `press back`, `press home`, `open`.
    static func earlyAllowed(_ c: Command) -> Bool {
        switch c.verb {
        case .scroll, .clear, .open: return c.args.element == nil
        case .press: return c.args.element == nil && (c.args.key == "back" || c.args.key == "home")
        default: return false
        }
    }

    /// `open` before the end of the sentence needs one more thing than the gate: the app is declared, enabled and not sensitive.
    func earlyOpenAllowed(_ c: Command) -> Bool {
        guard c.verb == .open else { return true }
        let registry = env.registry()
        guard case .app(let id)? = registry.resolveApp(c.args.name ?? ""), let app = registry.app(id), !app.sensitive,
              let p = env.permissions(), p.appEnabled(id) else { return false }
        return true
    }

    func clauseBody(_ result: inout DriveResult, text: String, streamed: Bool, box: ClauseBox) async throws {
        guard let first = env.frames.newest() else {
            result.ok = false; result.summary = "there is no picture of the screen"
            if streamed { box.deferred = true }
            return
        }
        let t = first.table
        let before = instant.lastScroll
        guard let lines = instant.match(text, screen: ScreenSize(width: t.frameWidth, height: t.frameHeight), langs: config().langs) else {
            result.ok = false; result.summary = "that is not something Updraft does without the model"
            if streamed { box.deferred = true }
            return
        }
        let parser = LineParser(ParseOptions(elements: t.elements, bounds: Bounds(width: t.frameWidth, height: t.frameHeight), native: true))
        let cmds = parser.feed(lines) + parser.flush()
        var commands: [Command] = []
        for p in cmds { if case .command(let c) = p { commands.append(c) } }
        if streamed, commands.isEmpty || !commands.allSatisfy({ Self.earlyAllowed($0) && earlyOpenAllowed($0) }) {
            instant.restore(lastScroll: before)
            box.deferred = true; result.ok = true; result.summary = "waits for the end of the sentence"
            return
        }
        result.instant = true
        publish { $0.phase = .working }
        let turn = TurnState()
        for (i, c) in cmds.enumerated() {
            try await handle(c, more: i < cmds.count - 1, origin: .user, turn: turn, streamed: streamed)
            if turn.done != nil || turn.deferred { break }
        }
        if turn.deferred {
            instant.restore(lastScroll: before)
            box.deferred = true; result.ok = true; result.summary = "waits for the end of the sentence"
            return
        }
        summarise(turn, &result)
        result.commands = commandsDone
    }
}
