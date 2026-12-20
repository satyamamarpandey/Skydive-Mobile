import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

/// What a pointer command lands on, as the gate judged it.
struct PointerTarget: Equatable {
    var box: PixelRect
    /// Where the pointer should end up: the centre of an element, the point of a coordinate.
    var aim: PixelPoint
    /// The text the gate judged. The click is sent only while the text under the pointer still hashes the same.
    var judgedText: String
    var hash: UInt64 { TextHash.of(judgedText) }

    /// The tolerance for this target: 6 px, but never more than half of the smaller side (so "within tolerance" means "inside the box").
    func tolerance(_ base: Double) -> Double { max(2, min(base, 0.5 * min(box.w, box.h))) }
}

enum TargetResolver {
    /// A coordinate with no text under it is judged by a box this wide around it.
    static let bareHalfSize = 12.0

    /// The target of `cmd` on the newest frame. For an element the frame must still show the text the model was shown at its box: if it does
    /// not, the screen has changed since the gate looked and nothing moves (spec 9.5 starts "gate on the newest observation").
    static func resolve(_ cmd: Command, on frame: ScreenFrame) -> Result<PointerTarget, ControllerFailure> {
        let a = cmd.args
        if let e = a.element {
            guard e.x.isFinite, e.y.isFinite, e.w.isFinite, e.h.isFinite, e.w > 0, e.h > 0 else { return .failure(.notSupported("the element has no position")) }
            let box = PixelRect(x: e.x, y: e.y, w: e.w, h: e.h)
            if TextHash.of(frame.table.textInBox(box)) != TextHash.of(e.name) { return .failure(.screenChanged("the text at the target is not the text the gate judged")) }
            return .success(PointerTarget(box: box, aim: box.center, judgedText: e.name))
        }
        if let name = a.name {
            guard let row = frame.table.row(named: name) else { return .failure(.screenChanged("no single row on the screen is named \"\(name)\"")) }
            return .success(PointerTarget(box: row.rect, aim: row.rect.center, judgedText: frame.table.textInBox(row.rect)))
        }
        if let x = a.x, let y = a.y {
            let p = PixelPoint(x: x, y: y)
            guard x >= 0, y >= 0, x <= frame.table.frameWidth, y <= frame.table.frameHeight else { return .failure(.notSupported("the point is outside the screen")) }
            if let row = frame.table.rowAt(p, radius: 0) { return .success(PointerTarget(box: row.rect, aim: p, judgedText: frame.table.textInBox(row.rect))) }
            let box = PixelRect(x: x - bareHalfSize, y: y - bareHalfSize, w: 2 * bareHalfSize, h: 2 * bareHalfSize)
            return .success(PointerTarget(box: box, aim: p, judgedText: frame.table.textInBox(box)))
        }
        return .failure(.notSupported("the command has no target"))
    }
}

enum ClickKind: Equatable {
    case single
    case double
    /// Button held this long (at most 2,000 ms, the board's limit).
    case long(holdMs: Int)
}

/// The click sequence of spec 9.5. For one acting command: the token is made from the newest frame (the text hash, the box, the frame
/// number, the time); the pointer is moved with visual correction while every frame is checked against the token; and only on a frame
/// newer than the last move, with the pointer inside the box, the same text in the box, no blocked-screen marker and a token younger than
/// 1,500 ms, is the button sent. Any mismatch: no click, and the failure goes back so that the planner takes a new turn.
final class ClickSequence {
    let planner: MovePlanner
    let sender: Sender
    let frames: FrameProvider
    let clock: ControllerClock
    let screens: SensitiveScreens

    init(planner: MovePlanner, sender: Sender, frames: FrameProvider, clock: ControllerClock, screens: SensitiveScreens = .shared) {
        self.planner = planner; self.sender = sender; self.frames = frames; self.clock = clock; self.screens = screens
    }

    func blocked(_ f: ScreenFrame) -> Bool { screens.blocked(ocrText: f.table.texts) != nil }

    /// Moves to the target and verifies, and returns the verified frame; the caller sends the button. Used by click, double, long and drag.
    func arrive(at target: PointerTarget, scope: ActionScope) async -> Result<MoveReport, ControllerFailure> {
        guard let start = await planner.freshFrame(minSeq: -1, notBeforeMs: clock.nowMs - planner.config.maxFrameAgeMs) else { return .failure(.noFreshFrame) }
        if blocked(start) { return .failure(.screenChanged("a blocked screen is showing")) }
        // The 1,500 ms of the click token start when the gate issued the action's `GateToken` (the Actor judges and performs in one step, so
        // that is a few milliseconds before this line); an action that did not say starts the clock here. Never later than now.
        let issued = min(scope.issuedAtMs ?? clock.nowMs, clock.nowMs)
        let token = ClickToken(textHash: target.hash, box: target.box, frameSeq: start.seq, issuedAtMs: issued)
        let clockRef = clock, screensRef = screens
        let result = await planner.move(to: target.aim, tolerance: target.tolerance(planner.config.tolerancePx), scope: scope) { f in
            if clockRef.nowMs - token.issuedAtMs >= VisualRecheck.maxTokenAgeMs { return .screenChanged("the token is too old") }
            if screensRef.blocked(ocrText: f.table.texts) != nil { return .screenChanged("a blocked screen is showing") }
            if TextHash.of(f.table.textInBox(token.box)) != token.textHash { return .screenChanged("the text under the target changed") }
            return nil
        }
        guard case .success(let report) = result else { return result }
        // The frame the planner stopped on shows the pointer in place. It must be a frame captured after the board finished the last move.
        let f = report.frame
        if f.atMs < planner.lastMoveEndMs + planner.config.frameLatencyMs { return .failure(.screenChanged("no frame since the last move")) }
        if clock.nowMs - f.atMs > planner.config.maxFrameAgeMs { return .failure(.noFreshFrame) }
        let re = RecheckFrame(seq: f.seq, pointer: report.pointer.position, textInBox: f.table.textInBox(token.box), blockedMarker: blocked(f))
        switch VisualRecheck.verify(token: token, lastMoveFrameSeq: planner.lastMoveFrameSeq, frame: re, nowMs: clock.nowMs) {
        case .click:
            // The frame must show one pointer, not two: with a second pointer-like shape next to it, "the pointer is inside the box" may be
            // true of a drawing while the real pointer is on the control beside it (security review of I13).
            if planner.sensor.lookalikes(f, near: report.pointer.position) > 1 {
                return .failure(.screenChanged("more than one pointer-like shape is at the target, so Updraft cannot tell where the click would land"))
            }
            return .success(report)
        case .abort(let why): return .failure(.screenChanged(why))
        }
    }

    func run(_ target: PointerTarget, kind: ClickKind, scope: ActionScope) async -> ControllerFailure? {
        switch await arrive(at: target, scope: scope) {
        case .failure(let f): return f
        case .success: break
        }
        switch kind {
        case .single:
            if let f = await sender.play(.button(.left, .click), scope: scope, settleMaxMs: 400) { return f }
        case .double:
            if let f = await sender.play(.button(.left, .click), scope: scope) { return f }
            if let f = await sender.play(.button(.left, .click), scope: scope, settleMaxMs: 600) { return f }
        case .long(let ms):
            let hold = min(max(ms, 1), BridgeProtocol.maxHoldMs)
            if let f = await sender.play(.button(.left, .click, holdMs: hold), scope: scope, settleMaxMs: Double(hold) + 600) { return f }
        }
        planner.noteMotionFinished()
        return nil
    }
}
