import Foundation
@_spi(Actor) import GuideCore
import GateKit
@preconcurrency import BridgeKit

// The Actor of the iPhone controller (docs/NATIVE-APPS-SPEC.md 3.2, 6.6 rule 1, 9.4, 9.5; Android's `Actor.kt`). It is the one place a
// `GatedAction` is made: **resolve, gate, device gate, confirm, re-judge, execute** for one command are one critical section, and nothing
// else in the controller can reach `Hands.perform` (a source scan checks that this is the only file that imports GuideCore's Actor SPI).
//
//   resolve   the live row under the command, from the newest frame (never from what the model was shown)
//   gate      the ported gate, then `OcrDeviceGate` (blocked screens, unknown front app, nameless targets, typed and pasted text, pay and
//             credentials, the ask level); the device gate can only make the verdict stricter
//   confirm   the broker opens (A5: nothing is sent from here on), the boards are frozen (`hold`, and `expect_confirm` when the board's
//             button may answer), and the person answers by the unspoken number, the board's button or (where it exists) a finger
//   re-judge  the screen and the permissions may have changed while the person decided: resolve and judge again, compare the target
//   execute   a `GateToken` is issued **now** and `Hands.perform` runs; the 1,500 ms of the click token (9.5) count from this instant

/// The Hands' two safety commands around a confirmation. `HidBridgeHands` is the only real one.
public protocol BoardFreezer: Sendable {
    func freezeForConfirmation(boardRequest: (id: UInt32, timeoutMs: Int)?) async -> ControllerFailure?
    func thawAfterConfirmation() async -> ControllerFailure?
}

extension HidBridgeHands: BoardFreezer {}

/// Everything the Actor reads, fresh at every use. The closures are the app's settings, permissions, self-test and typing profile.
public struct DriveEnvironment: Sendable {
    public var frames: FrameProvider
    public var clock: ControllerClock
    public var registry: @Sendable () -> DeclaredRegistry
    public var permissions: @Sendable () -> Permissions?
    public var settings: @Sendable () -> DeviceSettings
    public var selfTestPassed: @Sendable () -> Bool
    public var hidProfile: @Sendable () -> HidProfile
    public var keyboardBoard: @Sendable () -> BoardProfile?
    public var pasteboardAvailable: @Sendable () -> Bool
    /// iOS tells a finger from the pointer in Updraft's own UI (9.7 item 7). False until the owner's test says yes.
    public var touchDistinguishable: @Sendable () -> Bool
    public var front: @Sendable () -> FrontApp

    public init(frames: FrameProvider, clock: ControllerClock, registry: @escaping @Sendable () -> DeclaredRegistry, permissions: @escaping @Sendable () -> Permissions?,
                settings: @escaping @Sendable () -> DeviceSettings = { DeviceSettings() }, selfTestPassed: @escaping @Sendable () -> Bool,
                hidProfile: @escaping @Sendable () -> HidProfile = { .default }, keyboardBoard: @escaping @Sendable () -> BoardProfile? = { nil },
                pasteboardAvailable: @escaping @Sendable () -> Bool = { false }, touchDistinguishable: @escaping @Sendable () -> Bool = { false },
                front: @escaping @Sendable () -> FrontApp) {
        self.frames = frames; self.clock = clock; self.registry = registry; self.permissions = permissions; self.settings = settings
        self.selfTestPassed = selfTestPassed; self.hidProfile = hidProfile; self.keyboardBoard = keyboardBoard
        self.pasteboardAvailable = pasteboardAvailable; self.touchDistinguishable = touchDistinguishable; self.front = front
    }
}

/// What one command came to, for the run, the steps list and the audit log.
public struct StepReport: Equatable, Sendable {
    public enum Outcome: Equatable, Sendable {
        /// Performed, and the hands said done.
        case ran
        /// Performed, and the hands said no (the message is the reason).
        case failed(String)
        /// Dry run: planned, nothing moved.
        case planned
        /// Refused by the gate; `terminal` ends the whole run (`perm:` codes).
        case refused(terminal: Bool)
        case declined
        /// Nobody answered in 24 s.
        case timedOut
        /// A stop, the kill switch or a pause ended it before it ran.
        case cancelled
        /// The screen is not what the command was judged on (while deciding, or before the action): the run stops.
        case changed
        /// Three confirmations were asked in this run already.
        case limit
        /// There is no frame, so nothing can be judged.
        case noFrame
    }
    public var outcome: Outcome
    public var detail: String
    public var code: String
    public var app: String
    public var risk: String
    public var desc: String
    public var confirmed: Bool
    public var verdict: Verdict?
    /// The visible text of the row under the command, from the Actor's own resolve (a workflow step is saved by this name). Empty when there was none.
    public var targetName = ""
    /// A streamed clause (a spoken command heard before the end of the sentence) that the gate did not plainly allow: nothing ran, no confirmation was
    /// opened and no refusal was recorded. It waits for the end of the sentence and then takes the normal path (docs/REALTIME-VOICE-SPEC.md 5.2 condition 5).
    public var deferred = false

    /// The audit outcome word.
    public var auditOutcome: String {
        switch outcome {
        case .ran: return "ran"
        case .failed: return "failed"
        case .planned: return "planned"
        case .refused, .limit, .noFrame, .changed: return "refused"
        case .declined: return "declined"
        case .timedOut: return "timeout"
        case .cancelled: return "cancelled"
        }
    }
}

public final class DriveActor: @unchecked Sendable {
    public enum State: Equatable, Sendable { case idle, busy, awaitingUser }
    public static let maxConfirmsPerRun = 3

    private let hands: any Hands
    private let freezer: BoardFreezer?
    private let broker: ConfirmationBroker
    private let env: DriveEnvironment
    private let clearance: PasteClearance
    private let screens: SensitiveScreens
    private let device: OcrDeviceGate
    private let mutex = AsyncMutex()
    private let lock = NSLock()
    private var _state = State.idle
    private var confirms = 0
    private var tokenCounter: UInt64 = 0
    private var _shouldStop: @Sendable () -> Bool = { false }
    /// Runs just before the final re-judgement of a command (a replay swaps the screen here to prove nothing runs on a changed one).
    public var beforeExecute: (@Sendable () -> Void)?
    /// While held (an account screen is open) nothing acts: the first check of every command, and again just before the action (ACCOUNTS-SPEC 5, AC8).
    public var actionHold: ActionHold?

    public init(hands: any Hands, freezer: BoardFreezer?, broker: ConfirmationBroker, env: DriveEnvironment, clearance: PasteClearance, screens: SensitiveScreens = .shared) {
        self.hands = hands; self.freezer = freezer; self.broker = broker; self.env = env; self.clearance = clearance; self.screens = screens
        self.device = OcrDeviceGate(screens: screens)
    }

    public var state: State { lock.lock(); defer { lock.unlock() }; return _state }
    public var awaitingUser: Bool { state == .awaitingUser }
    public var confirmationsAsked: Int { lock.lock(); defer { lock.unlock() }; return confirms }

    /// The run's own "should I stop" (a stop was asked, or the kill switch is on). Read before the gate, before a confirmation and before the action.
    public func setShouldStop(_ f: @escaping @Sendable () -> Bool) { lock.lock(); _shouldStop = f; lock.unlock() }
    private var shouldStop: Bool { lock.lock(); let f = _shouldStop; lock.unlock(); return f() }

    /// A new run: the three confirmations of a run start from zero.
    public func beginRun() { lock.lock(); confirms = 0; lock.unlock() }

    private func setState(_ s: State) { lock.lock(); _state = s; lock.unlock() }

    /// `Hands.stop` (within 100 ms, mid-gesture) and the end of any confirmation. Safe from any thread, at any time.
    public func stop() {
        hands.stop()
        broker.cancel()
    }

    // MARK: one command

    /// Handles one mutating command from the first look to the end of the action. Serial: a second call waits.
    ///
    /// `streamed`: the command comes from a clause heard before the person finished speaking (REALTIME-VOICE-SPEC 5.2). It may run only when the verdict is
    /// plainly `run`, now and again just before the action. Any other verdict (confirm, refuse, simulate, a stale target, no frame) returns a report with
    /// `deferred` set: no confirmation is opened (R2: never a pill from a partial), no refusal is counted and nothing is sent to the board.
    public func process(_ cmd: Command, task: String, mode: DriveMode, origin: Origin, streamed: Bool = false) async -> StepReport {
        await mutex.withLock { await self.pipeline(cmd, task: task, mode: mode, origin: origin, streamed: streamed) }
    }

    private struct Judgement {
        var verdict: Verdict
        /// What the action will carry to the Hands: for a click at a point, the row (or the bare spot) this judgement was made on.
        var bound: Element?
        var target: GateElement?
        var sig: TargetSignature?
        var front: String
        var pasted: Bool
        var stale: Bool
    }

    private func report(_ o: StepReport.Outcome, _ cmd: Command, _ j: Judgement?, detail: String = "", code: String = "", confirmed: Bool = false) -> StepReport {
        let v = j?.verdict
        return StepReport(outcome: o, detail: detail, code: code.isEmpty ? (v?.code ?? "") : code, app: v?.meta?.app ?? j?.front ?? "", risk: v?.meta?.risk ?? "",
                          desc: auditDescribe(cmd, target: j?.target), confirmed: confirmed, verdict: v, targetName: j?.target?.name ?? "")
    }

    /// An account screen is open: refused whole, nothing sent, no confirmation opened. A streamed clause just waits.
    private func held(_ cmd: Command, streamed: Bool) -> StepReport {
        var r = report(.cancelled, cmd, nil, detail: ActionHold.refusal, code: ActionHold.code)
        r.deferred = streamed
        return r
    }

    private func waits(_ cmd: Command, _ j: Judgement?) -> StepReport {
        var r = report(.cancelled, cmd, j, detail: "waits for the end of the sentence", code: "deferred")
        r.deferred = true
        return r
    }

    private func pipeline(_ cmd: Command, task: String, mode: DriveMode, origin: Origin, streamed: Bool) async -> StepReport {
        if actionHold?.isHeld == true { return held(cmd, streamed: streamed) }       // before the gate, exactly like a pending confirmation
        if shouldStop { return report(.cancelled, cmd, nil, detail: "stopped") }
        guard let frame = env.frames.newest() else { return streamed ? waits(cmd, nil) : report(.noFrame, cmd, nil, detail: "there is no picture of the screen yet", code: "noframe") }
        var j = judge(cmd, task: task, mode: mode, origin: origin, frame: frame)
        if streamed, j.stale || !isPlainRun(j.verdict) { return waits(cmd, j) }
        if j.stale { return report(.changed, cmd, j, detail: "the target is no longer on the screen", code: "changed") }

        switch j.verdict {
        case .refuse(let reason, let code, _, _):
            return report(.refused(terminal: j.verdict.isTerminal), cmd, j, detail: reason, code: code)
        case .simulate(let reason, _):
            return report(.planned, cmd, j, detail: reason)
        case .run, .confirm:
            break
        }

        // Text the person did not write is typed only when the confirmation can show all of it (H5, AT2): the Live Activity has room for
        // `maxShownTypeChars`, and a longer text would be allowed on the strength of its first line. Not terminal: the model can type less.
        if cmd.verb == .type, isRunOrConfirm(j.verdict), (cmd.args.text ?? "").utf16.count > Self.maxShownTypeChars, !containedIn(cmd.args.text ?? "", task) {
            return report(.refused(terminal: false), cmd, j, detail: "Updraft types at most \(Self.maxShownTypeChars) characters that you did not write yourself in one step, so that you can read all of it before you allow it.", code: "limit:type-length")
        }

        var confirmed = false
        var approved: TargetSignature?
        // What the person was shown and how they answered: a later judgement that needs more than that was not approved.
        var shown: Set<String> = []
        var answeredBy: ConfirmationChannel?
        if case .confirm(_, let meta) = j.verdict {
            if confirmationsAsked >= Self.maxConfirmsPerRun {
                return report(.limit, cmd, j, detail: "Updraft already asked you \(Self.maxConfirmsPerRun) times in this task, so it stopped. Start a new task to continue.", code: "limit:confirm")
            }
            lock.lock(); confirms += 1; lock.unlock()
            let channels = OcrDeviceGate.channels(for: j.verdict, touchDistinguishable: env.touchDistinguishable())
            let text = cmd.args.text ?? ""
            let req = ConfirmationRequest(description: describe(GateCommand(cmd), target: j.target), reasons: meta.reasons.map(\.text), channels: channels,
                                          modelWritten: origin == .model && cmd.verb == .type && !containedIn(text, task),
                                          preview: cmd.verb == .type ? UTF16Text.prefix(text, 200) : "")
            shown = Set(meta.reasons.map(\.code))
            switch await confirm(req) {
            case .allowed(let channel):
                answeredBy = channel
            case .declined(let why): return report(.declined, cmd, j, detail: why, code: "declined")
            case .timedOut: return report(.timedOut, cmd, j, detail: "nobody answered in time", code: "timeout")
            case .cancelled: return report(.cancelled, cmd, j, detail: "stopped while waiting for you", code: "cancelled")
            }
            // H5: the pasteboard is touched only for text the person confirmed. This is the one place a grant is made.
            if cmd.verb == .type, j.pasted { clearance.grant(text: text, nowMs: env.clock.nowMs) }
            // The screen and the permissions may have changed while the person decided.
            guard let again = env.frames.newest() else { return report(.noFrame, cmd, j, detail: "there is no picture of the screen", code: "noframe") }
            let j2 = judge(cmd, task: task, mode: mode, origin: origin, frame: again)
            if case .refuse(let r, let c, _, _) = j2.verdict, j2.verdict.isTerminal { return report(.refused(terminal: true), cmd, j2, detail: r, code: c) }
            if j2.stale || !(j2.sig?.matches(j.sig) ?? (j.sig == nil)) || !isRunOrConfirm(j2.verdict) || !covered(j2.verdict, shown: shown, by: answeredBy) {
                clearance.revokeAll()
                return report(.changed, cmd, j2, detail: "the screen changed while you were deciding", code: "changed")
            }
            confirmed = true
            approved = j2.sig
            j = j2
        }

        // Immediately before the action: judge once more, on the newest frame, and compare with what was approved.
        beforeExecute?()
        if actionHold?.isHeld == true { clearance.revokeAll(); return held(cmd, streamed: streamed) }
        if shouldStop { clearance.revokeAll(); return report(.cancelled, cmd, j, detail: "stopped", confirmed: confirmed) }
        guard let last = env.frames.newest() else { return streamed ? waits(cmd, j) : report(.noFrame, cmd, j, detail: "there is no picture of the screen", code: "noframe", confirmed: confirmed) }
        let now = judge(cmd, task: task, mode: mode, origin: origin, frame: last)
        if streamed, now.stale || !isPlainRun(now.verdict) { clearance.revokeAll(); return waits(cmd, now) }
        if case .refuse(let r, let c, _, _) = now.verdict, now.verdict.isTerminal { clearance.revokeAll(); return report(.refused(terminal: true), cmd, now, detail: r, code: c, confirmed: confirmed) }
        let ok: Bool
        switch now.verdict {
        case .run: ok = !now.stale
        case .confirm: ok = confirmed && !now.stale && (now.sig?.matches(approved) ?? (approved == nil)) && covered(now.verdict, shown: shown, by: answeredBy)
        default: ok = false
        }
        if !ok { clearance.revokeAll(); return report(.changed, cmd, now, detail: "the screen changed before this step could run", code: "changed", confirmed: confirmed) }

        // Issue the token now and perform. Nothing else in the controller can make a GatedAction.
        lock.lock(); tokenCounter += 1; let id = tokenCounter; lock.unlock()
        // A click at a point is handed over as the row (or the bare spot) that was just judged, so the Hands click that text at that place or
        // nothing: they look at a frame of their own, and what is under the point there may be another control.
        var doing = cmd
        if let e = now.bound { doing.args.element = e }
        let action = ActorSupport.gated(doing, id: id, issuedAtMs: env.clock.nowMs)
        setState(.busy)
        let result = await hands.perform(action)
        setState(.idle)
        clearance.revokeAll()   // a grant is good for one paste, and never outlives its command
        switch result {
        case .done: return report(.ran, cmd, now, confirmed: confirmed)
        case .unsupported: return report(.failed("this controller cannot do that"), cmd, now, detail: "this controller cannot do that", confirmed: confirmed)
        case .failed(let why): return report(.failed(why), cmd, now, detail: why, confirmed: confirmed)
        }
    }

    private func isPlainRun(_ v: Verdict) -> Bool {
        if case .run = v { return true }
        return false
    }

    private func isRunOrConfirm(_ v: Verdict) -> Bool {
        switch v { case .run, .confirm: return true; default: return false }
    }

    /// The most characters of text the person did not write that one `type` may carry: what the confirmation shows in full.
    public static let maxShownTypeChars = 120

    /// Is a verdict reached after the person answered still inside what they answered? A confirmation that now carries a reason they were
    /// not shown (a payment word appeared next to the same button), or that the channel they used may not answer (H6: pay and credentials
    /// only by the board's button), was never approved: the step ends as "the screen changed".
    private func covered(_ v: Verdict, shown: Set<String>, by channel: ConfirmationChannel?) -> Bool {
        guard case .confirm(_, let meta) = v else { return true }
        guard let channel else { return false }
        if !OcrDeviceGate.channels(for: v, touchDistinguishable: env.touchDistinguishable()).contains(channel) { return false }
        return meta.reasons.allSatisfy { shown.contains($0.code) }
    }

    /// Opens the confirmation, freezes the boards, waits, thaws. `isPending` is true from the first line to the last (A5, H6).
    private func confirm(_ req: ConfirmationRequest) async -> ConfirmationAnswer {
        setState(.awaitingUser)
        defer { setState(.idle) }
        guard let pending = broker.open(req) else { return .cancelled }
        var answer: ConfirmationAnswer
        let boardRequest = pending.boardRequestId.map { (id: $0, timeoutMs: Int(ConfirmationBroker.timeoutMs)) }
        if let freezer, await freezer.freezeForConfirmation(boardRequest: boardRequest) != nil {
            // A board that would not hold cannot be trusted to stay still: the confirmation is not shown as answerable.
            answer = .cancelled
        } else {
            if shouldStop { answer = .cancelled } else { answer = await broker.wait() }
        }
        if let freezer { _ = await freezer.thawAfterConfirmation() }
        broker.close()
        return answer
    }

    // MARK: resolve and judge

    private func judge(_ cmd: Command, task: String, mode: DriveMode, origin: Origin, frame: ScreenFrame) -> Judgement {
        let table = frame.table
        var row: OcrRow?
        var target: GateElement?
        var stale = false
        let verb = cmd.verb
        let clicks = verb == .tap || verb == .double || verb == .long || verb == .focus || (verb == .press && cmd.args.element != nil)
        var bound: Element?
        if let e = cmd.args.element {
            row = Self.findRow(for: e, in: table)
            if let row { target = row.gateElement } else { stale = true }
        } else if clicks, let x = cmd.args.x, let y = cmd.args.y {
            let p = PixelPoint(x: x, y: y)
            let inside = x >= 0 && y >= 0 && x <= table.frameWidth && y <= table.frameHeight   // a point off the screen stays a point: the Hands refuse it
            if let r = table.rowAt(p, radius: 0) { row = r; target = r.gateElement; if inside { bound = r.element } }
            else {
                target = GateElement(role: "text", name: "", x: x - 12, y: y - 12, w: 24, h: 24)
                let box = PixelRect(x: x - TargetResolver.bareHalfSize, y: y - TargetResolver.bareHalfSize, w: 2 * TargetResolver.bareHalfSize, h: 2 * TargetResolver.bareHalfSize)
                if inside { bound = Element(id: 0, role: "text", name: table.textInBox(box), x: box.x, y: box.y, w: box.w, h: box.h) }
            }
        }
        let registry = env.registry()
        let front = env.front()
        let frontId: String = { switch front { case .known(let i), .believed(let i): return i; case .unknown: return "" } }()
        var near = ""
        if let row { near = table.nearbyText(forRow: row.id) }
        else if let t = target, let x = t.x, let y = t.y, let w = t.w, let h = t.h { near = table.nearbyText(at: PixelPoint(x: x + w / 2, y: y + h / 2)) }
        let pasted = verb == .type && TypingLadder.route(for: cmd.args.text ?? "", profile: env.hidProfile(), keyboardBoard: env.keyboardBoard(), pasteboardAvailable: env.pasteboardAvailable()) == .pasteboard

        let gateCmd = GateCommand(cmd)
        let gctx = GateContext(mode: mode.gateMode, policy: env.permissions(), app: frontId, target: .given(target), focused: nil, surface: nil)
        let dctx = DeviceContext(fidelity: .ocr, frontApp: front, registry: registry, task: task, origin: origin, target: target, focused: nil, screenText: table.texts,
                                 nearbyText: near, pasted: pasted, settings: env.settings(), selfTestPassed: env.selfTestPassed())
        var verdict = DeviceGates.verdict(gateCmd, gate: SafetyGate(registry: registry), ctx: gctx, device: device, deviceCtx: dctx)

        // Stricter than the device gate: Spotlight opens anything installed, so `open` names only an app the person declared (or home).
        if verb == .open, !verdict.isRefuse {
            let name = cmd.args.name ?? ""
            if registry.resolveApp(name) == nil {
                verdict = .refuse(reason: "\(UTF16Text.prefix(MatchText.displayText(name), 40)) is not in your list of apps. Add it in Apps & permissions.", code: "perm:app")
            }
        }
        let sig = target.map { TargetSignature(app: frontId, element: $0, center: PixelPoint(x: ($0.x ?? 0) + ($0.w ?? 0) / 2, y: ($0.y ?? 0) + ($0.h ?? 0) / 2)) }
        return Judgement(verdict: verdict, bound: bound, target: target, sig: sig, front: frontId, pasted: pasted, stale: stale)
    }

    /// The row of the newest frame that is the element the model named: the same text, near the same place (the table is made again for
    /// every frame, so ids are not stable).
    static func findRow(for e: Element, in t: OcrTable) -> OcrRow? {
        guard e.x.isFinite, e.y.isFinite, e.w.isFinite, e.h.isFinite else { return nil }
        let c = PixelPoint(x: e.x + e.w / 2, y: e.y + e.h / 2)
        let reach = max(32, max(e.w, e.h))
        let want = TextHash.of(e.name)
        let cands = t.rows.filter { r in
            (e.name.isEmpty ? r.rect.contains(c) : TextHash.of(r.name) == want) && r.rect.center.distance(to: c) <= reach
        }
        return cands.min { $0.rect.center.distance(to: c) < $1.rect.center.distance(to: c) }
    }
}

/// What the person approved, to compare with what is under the command now: the same text, near the same place, in the same app.
struct TargetSignature: Equatable {
    var app: String
    var hash: UInt64
    var center: PixelPoint
    /// The one signature of shared/spec/driver.md section 11: `app|role|name|risk|opens|idName`. An OCR row has no risk label, no `opens`
    /// and no id, so those are empty (as on the PWA), and the comparison is the app, the role and the folded name.
    var text: String
    static let reachPx = 24.0

    init(app: String, element e: GateElement, center: PixelPoint) {
        self.app = app; self.hash = TextHash.of(e.name ?? ""); self.center = center
        self.text = TargetSignature.string(app: app, element: e)
    }

    static func string(app: String, element e: GateElement) -> String {
        [app, e.role ?? "", MatchText.fold(e.name ?? ""), e.risk ?? "", e.opens ?? "", e.idName ?? ""].joined(separator: "|")
    }

    func matches(_ o: TargetSignature?) -> Bool {
        guard let o else { return false }
        return text == o.text && center.distance(to: o.center) <= Self.reachPx
    }
}

/// A fair lock for async code: callers go through one at a time, in order.
final class AsyncMutex: @unchecked Sendable {
    private let lock = NSLock()
    private var held = false
    private var queue: [CheckedContinuation<Void, Never>] = []

    func withLock<T>(_ body: () async -> T) async -> T {
        await acquire()
        defer { release() }
        return await body()
    }

    private func acquire() async {
        await withCheckedContinuation { (c: CheckedContinuation<Void, Never>) in
            lock.lock()
            if !held { held = true; lock.unlock(); c.resume(); return }
            queue.append(c)
            lock.unlock()
        }
    }

    private func release() {
        lock.lock()
        if queue.isEmpty { held = false; lock.unlock(); return }
        let next = queue.removeFirst()
        lock.unlock()
        next.resume()
    }
}
