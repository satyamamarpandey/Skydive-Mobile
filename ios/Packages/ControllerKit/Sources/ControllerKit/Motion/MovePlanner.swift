import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

public struct MovePlannerConfig: Equatable, Sendable {
    /// Spec 9.3: "correct until within 6 px or 4 tries".
    public var tolerancePx = 6.0
    public var maxCorrections = 4
    /// How long to wait for a frame that shows the result of a move. Five frames a second is 200 ms; the rest is for dropped frames.
    public var frameWaitMs = 1_000.0
    /// Spec 9.3: no motion unless the newest frame is younger than this.
    public var maxFrameAgeMs = 500.0
    /// A frame counts as "after the move" when it was captured this long after the board finished (the screen needs a moment to draw).
    public var frameLatencyMs = 40.0
    /// Frames in a row with no pointer found, while tracking has not yet been given up, before the planner gives up.
    public var maxMissFrames = 3
    /// The most counts (|dx| + |dy|) one `move` command carries. The board allows 4,000 and 3,000 ms; this keeps a long move well inside both.
    public var maxCountsPerCommand = 2_500
    /// 0 means the board's default (10 counts every 8 ms). The calibration is valid for the pacing it was measured with.
    public var step = 0
    public var interval = 0
    /// Waiting for `queue_empty` beyond the computed duration of a command.
    public var settleSlackMs = 1_000.0
    /// The pointer must be seen to **follow** a move the board made before a click is allowed on it (security review of I13): a shape drawn
    /// on the screen looks like the pointer to a template match, but it does not move when the board moves. A move counts when it is at
    /// least `followMinPx` long and the tracked shape moved as commanded to within `followSlackPx` (or 35% of the move). When the pointer
    /// was found on the target with no such move, the planner nudges it this far in a direction it draws at random and watches it go.
    public var followMinPx = 24.0
    public var followSlackPx = 12.0
    public var nudgePx = 30.0
    /// The seed of the nudge directions; nil draws from the system's random numbers (tests give a seed).
    public var nudgeSeed: UInt64?
    public init() {}
}

struct MoveReport: Equatable {
    var pointer: PointerObservation
    var frame: ScreenFrame
    /// Moves after the first (spec 12.4: "reached within 4 corrections").
    var corrections: Int
    var moves: Int
    var homed: Bool

    static func == (l: MoveReport, r: MoveReport) -> Bool { l.pointer == r.pointer && l.frame.seq == r.frame.seq && l.corrections == r.corrections && l.moves == r.moves && l.homed == r.homed }
}

/// Plans in counts with the calibration (acceleration included), sends the move, looks at a fresh frame, and corrects. It never sends a
/// move without a frame younger than 500 ms and never while the pointer is lost; when it is lost, the only motion is the homing command,
/// once per move, after which the pointer is found again from the corner.
final class MovePlanner {
    let frames: FrameProvider
    let sender: Sender
    let sensor: PointerSensor
    let clock: ControllerClock
    var calibration: Calibration
    var config: MovePlannerConfig

    /// The newest frame's number when the last motion finished (spec 9.5's "last move"); a click needs a frame past it.
    private(set) var lastMoveFrameSeq = -1
    /// When the board finished the last motion; a frame counts as "after" only when it was captured later than this plus the latency.
    private(set) var lastMoveEndMs = -Double.infinity
    /// Where the pointer is believed to be (the last observation, moved by the counts sent since). nil after homing or at the start.
    private(set) var estimated: PixelPoint?
    private(set) var homings = 0
    /// Where the timing of a homing goes (9.6: "about 400 ms extra"). Local only.
    var perf: PerfSink?
    private(set) var movesSent = 0
    /// The report of the last successful `move` (for the tests and the diagnostics screen).
    private(set) var lastMove: MoveReport?

    init(frames: FrameProvider, sender: Sender, sensor: PointerSensor, clock: ControllerClock, calibration: Calibration, config: MovePlannerConfig = MovePlannerConfig()) {
        self.frames = frames; self.sender = sender; self.sensor = sensor; self.clock = clock; self.calibration = calibration; self.config = config
    }

    /// The first frame newer than `minSeq` and captured at or after `notBeforeMs`, younger than the frame-age limit.
    func freshFrame(minSeq: Int, notBeforeMs: Double) async -> ScreenFrame? {
        let floorMs = max(notBeforeMs, clock.nowMs - config.maxFrameAgeMs)
        if let n = frames.newest(), n.seq > minSeq, n.atMs >= floorMs, clock.nowMs - n.atMs <= config.maxFrameAgeMs { return n }
        guard let f = await frames.next(after: minSeq, capturedAtOrAfterMs: floorMs, timeoutMs: config.frameWaitMs) else { return nil }
        return clock.nowMs - f.atMs <= config.maxFrameAgeMs ? f : nil
    }

    /// A frame that shows the pointer where the last motion left it.
    func frameAfterLastMove() async -> ScreenFrame? {
        await freshFrame(minSeq: lastMoveFrameSeq, notBeforeMs: lastMoveEndMs + config.frameLatencyMs)
    }

    private var nudgeState: UInt64 = 0
    /// 0 ..< n, unpredictable to anything on the screen (xorshift over a seed from the system unless the config gives one).
    private func draw(_ n: Int) -> Int {
        if nudgeState == 0 { nudgeState = config.nudgeSeed ?? UInt64.random(in: 1...UInt64.max); if nudgeState == 0 { nudgeState = 0x9E3779B97F4A7C15 } }
        nudgeState ^= nudgeState << 13; nudgeState ^= nudgeState >> 7; nudgeState ^= nudgeState << 17
        return Int((nudgeState >> 33) % UInt64(max(1, n)))
    }

    /// A nudge of `nudgePx` in one of the directions that keeps the pointer well inside the frame (at the edge the system clamps it, and a
    /// clamped pointer would look like a shape that does not follow).
    private func nudge(from p: PixelPoint, in t: OcrTable) -> (dx: Double, dy: Double) {
        let d = config.nudgePx, room = 2 * config.nudgePx
        var options: [(Double, Double)] = []
        if p.x + room <= t.frameWidth { options.append((d, 0)) }
        if p.x - room >= 0 { options.append((-d, 0)) }
        if p.y + room <= t.frameHeight { options.append((0, d)) }
        if p.y - room >= 0 { options.append((0, -d)) }
        if options.isEmpty { options = [(d, 0), (-d, 0), (0, d), (0, -d)] }
        return options[draw(options.count)]
    }

    func move(to aim: PixelPoint, tolerance: Double, scope: ActionScope, guardFrame: (ScreenFrame) -> ControllerFailure?) async -> Result<MoveReport, ControllerFailure> {
        var moves = 0, misses = 0
        var homed = false
        var predicted = estimated
        // What the last move of this call should have done to the shape being tracked: where it was seen before, and how far it was sent.
        var sent: (from: PixelPoint, dx: Double, dy: Double)?
        var followed = false, nudged = false
        // Even the first frame must show the pointer where the last motion left it, not in the middle of it.
        var minSeq = lastMoveFrameSeq
        var notBefore = max(clock.nowMs - config.maxFrameAgeMs, lastMoveEndMs + config.frameLatencyMs)
        while true {
            if scope.isCancelled { return .failure(.cancelled) }
            guard let f = await freshFrame(minSeq: minSeq, notBeforeMs: notBefore) else { return .failure(.noFreshFrame) }
            if scope.isCancelled { return .failure(.cancelled) }
            if let stop = guardFrame(f) { return .failure(stop) }
            guard let o = sensor.read(f, predicted: predicted) else {
                minSeq = f.seq; notBefore = f.atMs
                if !sensor.isTracking {
                    if homed { return .failure(.trackingLost) }
                    if let fail = await home(scope: scope) { return .failure(fail) }
                    homed = true; predicted = nil; misses = 0; sent = nil
                    minSeq = lastMoveFrameSeq; notBefore = lastMoveEndMs + config.frameLatencyMs
                    continue
                }
                misses += 1
                if misses > config.maxMissFrames { return .failure(.trackingLost) }
                continue
            }
            misses = 0
            estimated = o.position
            // Did the shape follow the move the board just made? Only a move long enough to tell counts.
            if let s = sent {
                let len = (s.dx * s.dx + s.dy * s.dy).squareRoot()
                let ex = (o.position.x - s.from.x) - s.dx, ey = (o.position.y - s.from.y) - s.dy
                if len >= config.followMinPx, (ex * ex + ey * ey).squareRoot() <= max(config.followSlackPx, 0.35 * len) { followed = true }
                sent = nil
            }
            var dx = aim.x - o.position.x, dy = aim.y - o.position.y
            let dist = (dx * dx + dy * dy).squareRoot()
            if dist <= tolerance {
                if followed {
                    let report = MoveReport(pointer: o, frame: f, corrections: max(0, moves - 1), moves: moves, homed: homed)
                    lastMove = report
                    return .success(report)
                }
                // On the target, and nothing in this call showed that what the tracker sees is the pointer the board moves (it was found here
                // without a move, or only by moves too short to tell). Nudge it once and watch; a drawing stays where it is.
                if nudged { return .failure(.screenChanged("the pointer on the screen did not move when the board moved it")) }
                nudged = true
                (dx, dy) = nudge(from: o.position, in: f.table)
            }
            if moves >= 1 + config.maxCorrections + (nudged ? 2 : 0) { return .failure(.notConverged(distancePx: dist)) }
            guard sensor.motionAllowed(nowMs: clock.nowMs, homing: false) else { return .failure(sensor.isTracking ? .noFreshFrame : .trackingLost) }
            var c = calibration.counts(forDelta: dx, dy)
            if c.dx == 0 && c.dy == 0 {
                // The error is above the tolerance but below what one count moves: nudge by one count along the longer axis.
                if abs(dx) >= abs(dy) { c.dx = dx < 0 ? -1 : 1 } else { c.dy = dy < 0 ? -1 : 1 }
            }
            if let fail = await sendMove(dx: c.dx, dy: c.dy, scope: scope) { return .failure(fail) }
            moves += 1
            let moved = calibration.pixels(forCounts: c.dx, c.dy)
            sent = (o.position, moved.dx, moved.dy)
            predicted = PixelPoint(x: o.position.x + moved.dx, y: o.position.y + moved.dy)
            estimated = predicted
            minSeq = lastMoveFrameSeq; notBefore = lastMoveEndMs + config.frameLatencyMs
        }
    }

    /// The pieces one move is cut into: each within the board's limits, summing exactly to (dx, dy).
    func chunks(dx: Int, dy: Int) -> [(dx: Int, dy: Int)] {
        let total = abs(dx) + abs(dy)
        guard total > 0 else { return [] }
        let n = (total + config.maxCountsPerCommand - 1) / config.maxCountsPerCommand
        return (0..<n).compactMap { i in
            let cx = dx * (i + 1) / n - dx * i / n, cy = dy * (i + 1) / n - dy * i / n
            return cx == 0 && cy == 0 ? nil : (cx, cy)
        }
    }

    /// Sends the counts as one or more `move` commands and waits for the board to play them.
    func sendMove(dx: Int, dy: Int, scope: ActionScope) async -> ControllerFailure? {
        for c in chunks(dx: dx, dy: dy) {
            let duration = MoveMath.durationMs(dx: c.dx, dy: c.dy, step: config.step, interval: config.interval)
            if let fail = await sender.play(.move(dx: c.dx, dy: c.dy, step: config.step, interval: config.interval), scope: scope, settleMaxMs: Double(duration) + config.settleSlackMs) { return fail }
            movesSent += 1
        }
        noteMotionFinished()
        return nil
    }

    /// Homing (4.8): the only motion allowed while the pointer is lost. It needs a frame younger than 500 ms all the same.
    func home(scope: ActionScope) async -> ControllerFailure? {
        guard sensor.motionAllowed(nowMs: clock.nowMs, homing: true) else { return .noFreshFrame }
        let timer = PerfTimer(clock)
        if let fail = await sender.play(.home, scope: scope, settleMaxMs: Double(Homing.durationMs) + config.settleSlackMs) { timer.finish(.homing, ok: false, into: perf); return fail }
        timer.finish(.homing, ok: true, into: perf)
        homings += 1
        sensor.reset()
        estimated = nil
        noteMotionFinished()
        return nil
    }

    /// Wheel reports, a button going down or up and a click are motion too, as far as "a frame after the last one" is concerned.
    func noteMotionFinished() {
        lastMoveEndMs = clock.nowMs
        lastMoveFrameSeq = frames.newest()?.seq ?? lastMoveFrameSeq
    }
}
