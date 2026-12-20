import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

/// The Hands of the iPhone controller (docs/NATIVE-APPS-SPEC.md 9.3). It accepts only a `GatedAction`, which only the gate can make, and
/// turns the command into what the board can do: paced relative moves with visual correction, the click sequence of 9.5, wheel reports,
/// key reports, Spotlight and the typing ladder. It decides nothing: the verdict was given before, and every check here is a second look
/// at the screen the verdict was about.
///
/// Rules that hold for every command (each has a test):
///  - nothing is sent while the app's own confirmation is pending, while the board is in HOLD or waiting for its confirmation, or after its
///    stop button (A5, H6, spec 9.4); the check is in `Sender.play`, the only place a command is handed to a board;
///  - no motion without a frame younger than 500 ms, and none while the pointer is lost except the homing command (9.3);
///  - no click when the text in the target's box changed, the pointer is not in the box, a blocked screen shows, or the token is 1,500 ms old (9.5);
///  - no typing on a blocked screen, and no pasteboard for text the user did not clear (H5);
///  - any refusal of the board or loss of the link ends the action: nothing more is sent, everything is released.
///
/// A device item for every number that depends on the phone (9.6, 9.7): the calibration, the pointer's size, the scroll step.
public final class HidBridgeHands: Hands, @unchecked Sendable {
    let sender: Sender
    let planner: MovePlanner
    let click: ClickSequence
    let gestures: Gestures
    let typer: TypeAction
    let opener: AppOpener
    let frames: FrameProvider
    let clock: ControllerClock
    let screens: SensitiveScreens
    private let pasteboard: PasteboardWriting?
    private let observer: HandsObserver?
    private let lock = NSLock()
    private var scope: ActionScope?
    private var profile: HidProfile
    /// The timings of 9.6 (local only): a tracked click, a keyboard shortcut and a homing. `ShortcutFastPath` times its own route.
    public var perf: PerfSink? { get { lock.lock(); defer { lock.unlock() }; return _perf } set { lock.lock(); _perf = newValue; lock.unlock(); planner.perf = newValue } }
    private var _perf: PerfSink?

    /// For tests and for hardware that is not the tracker: any `PointerSensor`.
    init(pointer: BridgePort, keyboard: BridgePort?, frames: FrameProvider, sensor: PointerSensor, calibration: Calibration, confirmation: ConfirmationState,
         clock: ControllerClock, profile: HidProfile, pasteboard: PasteboardWriting?, clearance: PasteClearance, fastPath: AppFastPath?, observer: HandsObserver?,
         screens: SensitiveScreens, planning: MovePlannerConfig, gestures gestureConfig: GestureConfig) {
        let sender = Sender(pointer: pointer, keyboard: keyboard, confirmation: confirmation)
        let planner = MovePlanner(frames: frames, sender: sender, sensor: sensor, clock: clock, calibration: calibration, config: planning)
        let click = ClickSequence(planner: planner, sender: sender, frames: frames, clock: clock, screens: screens)
        self.sender = sender; self.planner = planner; self.click = click; self.frames = frames; self.clock = clock; self.screens = screens
        self.gestures = Gestures(planner: planner, click: click, sender: sender, frames: frames, clock: clock, config: gestureConfig)
        self.typer = TypeAction(sender: sender, planner: planner, frames: frames, clock: clock, screens: screens, pasteboard: pasteboard, clearance: clearance, profile: profile)
        self.opener = AppOpener(sender: sender, planner: planner, frames: frames, clock: clock, screens: screens, fastPath: fastPath, profile: profile)
        self.pasteboard = pasteboard; self.observer = observer; self.profile = profile
    }

    /// `pointer` is the board that moves the pointer. `keyboard` is a second board that types (a keyboard-only profile next to a pointer-only
    /// one: "two accessories", 9.3 rung 3); without it the pointer board types too.
    public convenience init(pointer: BridgePort, keyboard: BridgePort? = nil, frames: FrameProvider, calibration: Calibration, confirmation: ConfirmationState,
                            clock: ControllerClock = SystemControllerClock(), profile: HidProfile = .default, pasteboard: PasteboardWriting? = nil,
                            clearance: PasteClearance = PasteClearance(), fastPath: AppFastPath? = nil, observer: HandsObserver? = nil,
                            planning: MovePlannerConfig = MovePlannerConfig(), gestures: GestureConfig = GestureConfig()) {
        self.init(pointer: pointer, keyboard: keyboard, frames: frames, sensor: TrackerSensor(radius: calibration.pointerRadius), calibration: calibration,
                  confirmation: confirmation, clock: clock, profile: profile, pasteboard: pasteboard, clearance: clearance, fastPath: fastPath, observer: observer,
                  screens: .shared, planning: planning, gestures: gestures)
    }

    // MARK: Hands

    public var capabilities: Set<HandCap> {
        guard let p = sender.pointer.boardProfile else { return [] }
        var caps: Set<HandCap> = []
        if p.hasMouse { caps.formUnion([.tap, .scroll]) }
        if (sender.keyboard?.boardProfile ?? p).hasKeyboard { caps.formUnion([.text, .keys, .global, .launch]) }
        return caps
    }

    /// Takes effect at once, mid-gesture: the running action is cancelled, every button and key is released on every board, and the
    /// pasteboard is cleared. Needs no network and no model.
    public func stop() {
        lock.lock(); let s = scope; lock.unlock()
        s?.cancel()
        sender.releaseEverything()
        pasteboard?.clear()
    }

    /// A confirmation is about to be shown (spec 9.4): "the app sends the board `hold`, which makes the board reject motion until `release`".
    /// With `boardRequest` the board's button may answer too (`expect_confirm`, at most 24,000 ms): the board lights its white pulse and
    /// the one press that does not stop sends `confirm(id)`. Whatever is running is cancelled first, so nothing is in flight. Returns the
    /// failure when a board did not take it (the caller then does not show a confirmation that cannot be answered safely).
    public func freezeForConfirmation(boardRequest: (id: UInt32, timeoutMs: Int)?) async -> ControllerFailure? {
        lock.lock(); let s = scope; lock.unlock()
        s?.cancel()
        sender.releaseEverything()
        if let f = await sender.playSafety(.hold) { return f }
        if let r = boardRequest, let f = await sender.playSafety(.expectConfirm(requestId: r.id, timeoutMs: r.timeoutMs), onlyPointer: true) { return f }
        return nil
    }

    /// The confirmation was answered (or abandoned): `release` on every board. After a stop the boards refuse it, which is right.
    public func thawAfterConfirmation() async -> ControllerFailure? { await sender.playSafety(.release) }

    public func perform(_ action: GatedAction) async -> ActionResult {
        let cmd = action.command
        guard cmd.verb.mutates else { return .unsupported }
        let mine = ActionScope(issuedAtMs: action.token.issuedAtMs > 0 ? action.token.issuedAtMs : nil)
        guard begin(mine) else { return .failed(ControllerFailure.busy.message) }
        defer { end() }

        let sentBefore = sender.commandsSent
        let timer = PerfTimer(clock)
        let failure = await dispatch(cmd, scope: mine)
        if sender.commandsSent != sentBefore { observer?.handsActed(atMs: clock.nowMs) }
        if let stage = Self.perfStage(cmd) { timer.finish(stage, ok: failure == nil, into: perf) }
        if let failure {
            if mine.isCancelled { sender.releaseEverything() }
            return .failed(failure.message)
        }
        return .done
    }

    /// Which stage of 9.6 an action is the measure of: a click on a visible target, or a navigation key (a keyboard shortcut).
    static func perfStage(_ cmd: Command) -> PerfStage? {
        switch cmd.verb {
        case .tap, .double, .long, .focus: return .trackedClick
        case .press:
            if cmd.args.element != nil { return .trackedClick }
            return ["home", "back", "recents"].contains(cmd.args.key ?? "") ? .fastPath : nil
        default: return nil
        }
    }

    private func begin(_ s: ActionScope) -> Bool {
        lock.lock(); defer { lock.unlock() }
        if scope != nil { return false }
        scope = s
        return true
    }

    private func end() { lock.lock(); scope = nil; lock.unlock() }

    // MARK: dispatch

    private func dispatch(_ cmd: Command, scope: ActionScope) async -> ControllerFailure? {
        // Nothing starts while a confirmation is pending or the board holds; and without a frame there is no way to know the screen is not blocked.
        if let b = sender.blocker(for: .home, scope: scope) { return b }
        guard let frame = await planner.freshFrame(minSeq: -1, notBeforeMs: clock.nowMs - planner.config.maxFrameAgeMs) else { return .noFreshFrame }
        if screens.blocked(ocrText: frame.table.texts) != nil { return .screenChanged("a blocked screen is showing, so Updraft does not act") }
        let caps = capabilities
        func need(_ c: HandCap, _ what: String) -> ControllerFailure? { caps.contains(c) ? nil : .notSupported("\(what) needs a board profile that has it") }

        switch cmd.verb {
        case .tap, .focus:
            if let n = need(.tap, "tapping") { return n }
            return await clickCommand(cmd, frame: frame, kind: .single, scope: scope)
        case .double:
            if let n = need(.tap, "tapping") { return n }
            return await clickCommand(cmd, frame: frame, kind: .double, scope: scope)
        case .long:
            if let n = need(.tap, "pressing") { return n }
            return await clickCommand(cmd, frame: frame, kind: .long(holdMs: 700), scope: scope)
        case .drag:
            if let n = need(.tap, "dragging") { return n }
            return await gestures.drag(cmd, scope: scope)
        case .scroll:
            if let n = need(.scroll, "scrolling") { return n }
            return await gestures.scroll(cmd, scope: scope)
        case .type:
            if let n = need(.text, "typing") { return n }
            if cmd.args.element != nil {
                if let n = need(.tap, "tapping the field") { return n }
                if let f = await clickCommand(cmd, frame: frame, kind: .single, scope: scope) { return f }
            }
            return await typer.run(text: cmd.args.text ?? "", scope: scope)
        case .press:
            if cmd.args.element != nil {
                if let n = need(.tap, "pressing") { return n }
                return await clickCommand(cmd, frame: frame, kind: .single, scope: scope)
            }
            if let n = need(.keys, "keys") { return n }
            return await pressKey(cmd.args.key ?? "", scope: scope)
        case .open:
            if let n = need(.launch, "opening an app") { return n }
            let name = cmd.args.name ?? ""
            let r = await opener.open(name: name, scope: scope)
            if r.failure == nil { observer?.handsOpened(appNamed: name, atMs: clock.nowMs) }
            return r.failure
        default:
            return .notSupported("\(cmd.verb.rawValue) is not an action")
        }
    }

    private func clickCommand(_ cmd: Command, frame: ScreenFrame, kind: ClickKind, scope: ActionScope) async -> ControllerFailure? {
        switch TargetResolver.resolve(cmd, on: frame) {
        case .failure(let f): return f
        case .success(let t): return await click.run(t, kind: kind, scope: scope)
        }
    }

    private func pressKey(_ key: String, scope: ActionScope) async -> ControllerFailure? {
        let steps: [BridgeCommand]
        switch key {
        case "home": steps = Keys.steps(for: .home, profile: profile)
        case "back": steps = Keys.steps(for: .back, profile: profile)
        // `press recents` (native grammar, spec 4.13) is the App Switcher shortcut. Notifications and Quick Settings (Control Center) are swipes
        // from the screen edge, which a keyboard cannot make: refused, not guessed.
        case "recents": steps = Keys.steps(for: .appSwitcher, profile: profile)
        case "notifications", "quicksettings": return .notSupported("\(key) has no keyboard shortcut on iPhone")
        default:
            guard let c = Keys.command(forKey: key) else { return .notSupported("the key \"\(key)\"") }
            steps = [c]
        }
        for s in steps { if let f = await sender.play(s, scope: scope, settleMaxMs: 500) { return f } }
        return nil
    }
}
