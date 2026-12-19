import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

public struct GestureConfig: Equatable, Sendable {
    /// Pixels the content moves for one wheel notch. A device item (9.7): measure it, like the calibration.
    public var scrollPxPerNotch = 40.0
    /// HID: a positive wheel value is "away from the user", which scrolls the content down the screen. "Scroll down" (dy > 0) therefore sends a
    /// negative wheel value.
    public var wheelSign = -1
    public var scrollTolerancePx = 12.0
    public var dragTolerancePx = 10.0
    /// The share of pixels that must differ for "the screen changed" after a scroll or a drag.
    public var changeFraction = 0.02
    public init() {}
}

/// Scroll and drag (spec 9.3: "button-down move, or wheel reports; verified by frame change").
final class Gestures {
    let planner: MovePlanner
    let click: ClickSequence
    let sender: Sender
    let frames: FrameProvider
    let clock: ControllerClock
    var config: GestureConfig

    init(planner: MovePlanner, click: ClickSequence, sender: Sender, frames: FrameProvider, clock: ControllerClock, config: GestureConfig = GestureConfig()) {
        self.planner = planner; self.click = click; self.sender = sender; self.frames = frames; self.clock = clock; self.config = config
    }

    /// Wheel notches for a scroll of `px` pixels: at least one notch for any non-zero scroll.
    func notches(forPixels px: Double, sign: Int) -> Int {
        guard px != 0 else { return 0 }
        let n = Int((abs(px) / config.scrollPxPerNotch).rounded())
        return (px < 0 ? -1 : 1) * max(1, n) * sign
    }

    /// `scroll X Y DX DY`: move the pointer to (X, Y), send the wheel, and check that the screen changed. DY above zero scrolls down.
    func scroll(_ cmd: Command, scope: ActionScope) async -> ControllerFailure? {
        let a = cmd.args
        guard let x = a.x, let y = a.y else { return .notSupported("scroll needs a point") }
        let dx = a.dx ?? 0, dy = a.dy ?? 0
        guard dx != 0 || dy != 0 else { return .notSupported("scroll by nothing") }
        let target = PixelPoint(x: x, y: y)
        let scr = click.screens
        let moved = await planner.move(to: target, tolerance: config.scrollTolerancePx, scope: scope) { f in
            scr.blocked(ocrText: f.table.texts) != nil ? .screenChanged("a blocked screen is showing") : nil
        }
        let before: ScreenFrame
        switch moved {
        case .failure(let f): return f
        case .success(let r): before = r.frame
        }
        var vertical = notches(forPixels: dy, sign: config.wheelSign)   // content down = away from the user
        var horizontal = notches(forPixels: dx, sign: 1)                 // positive pan is to the right
        let limit = BridgeProtocol.maxWheel
        while vertical != 0 || horizontal != 0 {
            let v = max(-limit, min(limit, vertical)), h = max(-limit, min(limit, horizontal))
            let reports = max(abs(v), abs(h))
            if let f = await sender.play(.wheel(dy: v, dx: h), scope: scope, settleMaxMs: Double(reports * 8) + 800) { return f }
            vertical -= v; horizontal -= h
        }
        planner.noteMotionFinished()
        guard let after = await planner.frameAfterLastMove() else { return .noFreshFrame }
        if !FrameDiff.changed(before, after, minFraction: config.changeFraction) { return .noEffect("the screen did not change after the scroll") }
        return nil
    }

    /// `drag X1 Y1 X2 Y2`: the click sequence's checks at the start, button down, a moved pointer with visual correction, button up.
    /// Whatever goes wrong while the button is down, everything is released.
    func drag(_ cmd: Command, scope: ActionScope) async -> ControllerFailure? {
        let a = cmd.args
        guard let x1 = a.x, let y1 = a.y, let x2 = a.x2, let y2 = a.y2 else { return .notSupported("drag needs two points") }
        var startCmd = cmd
        startCmd.args = CommandArgs()
        startCmd.args.x = x1; startCmd.args.y = y1
        guard let frame = await planner.freshFrame(minSeq: -1, notBeforeMs: clock.nowMs - planner.config.maxFrameAgeMs) else { return .noFreshFrame }
        let target: PointerTarget
        switch TargetResolver.resolve(startCmd, on: frame) {
        case .failure(let f): return f
        case .success(let t): target = t
        }
        let before: ScreenFrame
        switch await click.arrive(at: target, scope: scope) {
        case .failure(let f): return f
        case .success(let r): before = r.frame
        }
        if let f = await sender.play(.button(.left, .down), scope: scope, settleMaxMs: 400) { sender.releaseEverything(); return f }
        let scr = click.screens
        let moved = await planner.move(to: PixelPoint(x: x2, y: y2), tolerance: config.dragTolerancePx, scope: scope) { f in
            scr.blocked(ocrText: f.table.texts) != nil ? .screenChanged("a blocked screen is showing") : nil
        }
        if case .failure(let f) = moved { sender.releaseEverything(); return f }
        if let f = await sender.play(.button(.left, .up), scope: scope, settleMaxMs: 400) { sender.releaseEverything(); return f }
        planner.noteMotionFinished()
        guard let after = await planner.frameAfterLastMove() else { return .noFreshFrame }
        if !FrameDiff.changed(before, after, minFraction: config.changeFraction) { return .noEffect("the screen did not change after the drag") }
        return nil
    }
}
