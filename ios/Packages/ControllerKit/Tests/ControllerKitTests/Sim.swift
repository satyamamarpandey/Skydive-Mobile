import Foundation
import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

// A simulated iPhone, pointer and board, on a virtual clock. The pointer has acceleration (the pixels per count depend on the counts per
// report), noise on every move, a clamp at the screen edge and a homing corner; the broadcast delivers about 5 frames a second with jitter,
// a pipeline delay and dropped frames; the OCR boxes jitter from frame to frame. Every random choice is a function of the seed and an index,
// so a run does not depend on the order of calls and a failing seed can be replayed.

struct SplitMix {
    var s: UInt64
    init(seed: UInt64, _ a: UInt64, _ b: UInt64 = 0) { s = seed &* 0x9E37_79B9_7F4A_7C15 &+ a &* 0xBF58_476D_1CE4_E5B9 &+ b &* 0x94D0_49BB_1331_11EB &+ 0x1234_5678_9ABC_DEF1; _ = next(); _ = next() }
    mutating func next() -> UInt64 {
        s = s &+ 0x9E37_79B9_7F4A_7C15
        var z = s
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
    mutating func unit() -> Double { Double(next() >> 11) / Double(1 << 53) }
    mutating func range(_ lo: Double, _ hi: Double) -> Double { lo + (hi - lo) * unit() }
    mutating func gauss() -> Double { let u1 = max(unit(), 1e-12), u2 = unit(); return (-2 * log(u1)).squareRoot() * cos(2 * .pi * u2) }
}

final class SimClock: ControllerClock, @unchecked Sendable {
    var now: Double = 10_000
    var nowMs: Double { now }
    func sleep(ms: Double) async { now += max(0, ms) }
    func advance(to t: Double) { if t > now { now = t } }
}

struct SimText: Equatable { var text: String; var rect: PixelRect }

struct SimConfig {
    var width = 200, height = 400, radius = 3
    var seed: UInt64 = 1
    var periodMs = 200.0, jitterMs = 15.0, pipelineMs = 60.0
    var dropProb = 0.10
    var ocrJitterPx = 1.5
    var moveGainNoise = 0.03, moveOffsetPx = 0.5
    var writeLatencyMs = 15.0
    var gainBase = 0.9, gainSlope = 0.12, gainCap = 12.0, yScale = 0.95
    /// Probability that the pointer is not drawn in a frame (the tracker misses it).
    var pointerHiddenProb = 0.0
    /// Off: the luma is a 4x4 stub (for the large corpora that use the oracle sensor and never look at pixels).
    var render = true
}

/// What the screen shows, as a function of the events that happened to it.
struct ScreenModel {
    var items: [SimText]
    var scroll = 0.0
    var spotlight = false
    var query = ""
    var field = ""
    var openedApp: String?
    var home = false
}

enum SimEvent {
    case scroll(Double)
    case spotlightOpen, spotlightClose, home
    case type(String)
    case paste
    case enter
    case setItems([SimText])
}

final class SimPhone: FrameProvider, @unchecked Sendable {
    let cfg: SimConfig
    let clock: SimClock
    var base: [SimText]
    private(set) var events: [(t: Double, e: SimEvent)] = []
    var apps = ["WhatsApp", "Notes", "Maps", "Safari", "Messages"]
    /// What Spotlight shows as the top hit, whatever was typed (a test sets it to make the check fail).
    var topHitOverride: String?
    var pasteboardText: String?
    var ignoreWheel = false
    var spotlightWorks = true
    var pasteWorks = true

    // the pointer's path
    struct Segment { var t0: Double; var t1: Double; var from: PixelPoint; var to: PixelPoint }
    private(set) var segments: [Segment]
    var boardFreeAt: Double = 0
    private(set) var moveCount = 0
    private(set) var clicks: [(t: Double, at: PixelPoint, holdMs: Int)] = []
    private(set) var buttonDown = false
    private(set) var downAt: PixelPoint?
    private(set) var upAt: PixelPoint?
    private(set) var keys: [(modifiers: UInt8, usage: UInt8)] = []
    private(set) var typed = ""
    private(set) var wheelNotches = 0
    var framesRendered = 0
    private var cache: [Int: ScreenFrame?] = [:]

    init(cfg: SimConfig = SimConfig(), clock: SimClock = SimClock(), items: [SimText] = []) {
        self.cfg = cfg; self.clock = clock; self.base = items
        let start = PixelPoint(x: Double(cfg.width) / 2, y: Double(cfg.height) / 2)
        segments = [Segment(t0: -1e9, t1: -1e9, from: start, to: start)]
    }

    // MARK: truth

    func pointer(at t: Double) -> PixelPoint {
        var cur = segments[0].to
        for s in segments {
            if t >= s.t1 { cur = s.to; continue }
            if t <= s.t0 { return cur }
            let f = (t - s.t0) / max(1e-9, s.t1 - s.t0)
            return PixelPoint(x: s.from.x + (s.to.x - s.from.x) * f, y: s.from.y + (s.to.y - s.from.y) * f)
        }
        return cur
    }
    var pointerNow: PixelPoint { pointer(at: .infinity) }

    func model(at t: Double) -> ScreenModel {
        var m = ScreenModel(items: base)
        for (et, e) in events where et <= t {
            switch e {
            case .scroll(let d): m.scroll += d
            case .spotlightOpen: m.spotlight = true; m.query = ""; m.home = false
            case .spotlightClose: m.spotlight = false; m.query = ""
            case .home: m.home = true; m.spotlight = false; m.openedApp = nil
            case .type(let s): if m.spotlight { m.query += s } else { m.field += s }
            case .paste: if !m.spotlight, let p = pasteboardAtEvent[et] { m.field += p }
            case .enter:
                if m.spotlight { m.openedApp = topHit(for: m.query); m.spotlight = false; m.query = ""; m.home = false }
            case .setItems(let i): m.items = i
            }
        }
        return m
    }
    private var pasteboardAtEvent: [Double: String] = [:]

    func topHit(for query: String) -> String? {
        if let o = topHitOverride, !query.isEmpty { return o }
        return apps.first { $0.lowercased().hasPrefix(query) && !query.isEmpty }
    }

    func rows(_ m: ScreenModel) -> [SimText] {
        if m.spotlight {
            var r = [SimText(text: "Cancel", rect: PixelRect(x: 165, y: 20, w: 30, h: 16)),
                     SimText(text: m.query.isEmpty ? "Search" : m.query, rect: PixelRect(x: 10, y: 20, w: 130, h: 18))]
            if let hit = topHit(for: m.query) {
                r.append(SimText(text: "Top Hit", rect: PixelRect(x: 10, y: 60, w: 60, h: 14)))
                r.append(SimText(text: hit, rect: PixelRect(x: 10, y: 80, w: 100, h: 18)))
                r.append(SimText(text: "Siri Suggestions", rect: PixelRect(x: 10, y: 120, w: 100, h: 14)))
            }
            return r
        }
        var r = m.items.map { SimText(text: $0.text, rect: PixelRect(x: $0.rect.x, y: $0.rect.y - m.scroll, w: $0.rect.w, h: $0.rect.h)) }
        if let app = m.openedApp { r.append(SimText(text: app, rect: PixelRect(x: 60, y: 6, w: 80, h: 14))) }
        if !m.field.isEmpty { r.append(SimText(text: m.field, rect: PixelRect(x: 10, y: Double(cfg.height) - 26, w: min(180, Double(m.field.count) * 6), h: 16))) }
        return r
    }

    // MARK: frames

    func captureTime(_ k: Int) -> Double {
        var g = SplitMix(seed: cfg.seed, UInt64(k), 11)
        return Double(k) * cfg.periodMs + g.range(-cfg.jitterMs, cfg.jitterMs) + 100
    }
    func availableAt(_ k: Int) -> Double { captureTime(k) + cfg.pipelineMs }
    func dropped(_ k: Int) -> Bool { var g = SplitMix(seed: cfg.seed, UInt64(k), 12); return g.unit() < cfg.dropProb }

    func frame(_ k: Int) -> ScreenFrame {
        if let c = cache[k], let f = c { return f }
        let t = captureTime(k)
        let m = model(at: t)
        let rowsNow = rows(m)
        var g = SplitMix(seed: cfg.seed, UInt64(k), 13)
        // OCR boxes with jitter
        var boxes: [OcrBox] = []
        for (i, r) in rowsNow.enumerated() {
            var j = SplitMix(seed: cfg.seed, UInt64(k), 100 + UInt64(i))
            let dx = j.range(-cfg.ocrJitterPx, cfg.ocrJitterPx), dy = j.range(-cfg.ocrJitterPx, cfg.ocrJitterPx)
            boxes.append(OcrBox(text: r.text, rect: PixelRect(x: r.rect.x + dx, y: r.rect.y + dy, w: r.rect.w, h: r.rect.h), confidence: 0.95))
        }
        let table = OcrLayout.build(boxes, frameWidth: Double(cfg.width), frameHeight: Double(cfg.height))
        if !cfg.render {
            framesRendered += 1
            let f = ScreenFrame(luma: LumaFrame(width: 4, height: 4, pixels: [UInt8](repeating: 215, count: 16), seq: k, atMs: t), table: table)
            cache[k] = f
            return f
        }
        // luma
        var px = [UInt8](repeating: 215, count: cfg.width * cfg.height)
        for i in 0..<px.count { px[i] = UInt8(truncatingIfNeeded: 215 + Int(g.next() % 9) - 4) }
        func fill(_ r: PixelRect, _ v: UInt8) {
            let x0 = max(0, Int(r.x)), x1 = min(cfg.width, Int(r.maxX)), y0 = max(0, Int(r.y)), y1 = min(cfg.height, Int(r.maxY))
            if x0 >= x1 || y0 >= y1 { return }
            for y in y0..<y1 { for x in x0..<x1 { px[y * cfg.width + x] = v } }
        }
        if m.spotlight { fill(PixelRect(x: 0, y: 50, w: Double(cfg.width), h: 200), 150) }
        if m.home { fill(PixelRect(x: 0, y: 100, w: Double(cfg.width), h: 100), 120) }
        for r in rowsNow { fill(r.rect, 182) }
        var hid = SplitMix(seed: cfg.seed, UInt64(k), 14)
        if hid.unit() >= cfg.pointerHiddenProb {
            let p = pointer(at: t)
            let cx = Int(p.x.rounded()), cy = Int(p.y.rounded()), r = cfg.radius
            for dy in -r...r { for dx in -r...r where dx * dx + dy * dy <= r * r {
                let x = cx + dx, y = cy + dy
                if x >= 0, y >= 0, x < cfg.width, y < cfg.height { px[y * cfg.width + x] = 40 }
            } }
        }
        framesRendered += 1
        let f = ScreenFrame(luma: LumaFrame(width: cfg.width, height: cfg.height, pixels: px, seq: k, atMs: t), table: table)
        cache[k] = f
        return f
    }

    func newest() -> ScreenFrame? {
        var k = Int(((clock.now - 100 - cfg.pipelineMs) / cfg.periodMs).rounded(.down)) + 1
        while k >= 0 && (availableAt(k) > clock.now || dropped(k)) { k -= 1; if k < Int(clock.now / cfg.periodMs) - 8 { return nil } }
        return k >= 0 ? frame(k) : nil
    }

    func next(after seq: Int, capturedAtOrAfterMs c: Double, timeoutMs: Double) async -> ScreenFrame? {
        let deadline = clock.now + timeoutMs
        var k = max(seq + 1, 0)
        // skip frames that were captured too early
        while captureTime(k) < c { k += 1 }
        while true {
            if availableAt(k) > deadline { clock.advance(to: deadline); return nil }
            if !dropped(k) { clock.advance(to: availableAt(k)); return frame(k) }
            k += 1
        }
    }

    // MARK: what the board does

    /// Starts at the later of now and the end of the previous command; returns the time it ends.
    func play(_ cmd: BridgeCommand, config: SimConfig? = nil) {
        let start = max(clock.now, boardFreeAt)
        switch cmd {
        case let .move(dx, dy, step, interval):
            let end = start + Double(MoveMath.durationMs(dx: dx, dy: dy, step: step, interval: interval))
            let from = pointer(at: start)
            var px = 0.0, py = 0.0
            for r in MoveMath.reports(dx: dx, dy: dy, step: step == 0 ? BridgeProtocol.defaultStep : step) {
                let speed = (Double(r.0 * r.0 + r.1 * r.1)).squareRoot()
                let gain = cfg.gainBase + cfg.gainSlope * min(speed, cfg.gainCap)
                px += Double(r.0) * gain; py += Double(r.1) * gain * cfg.yScale
            }
            var g = SplitMix(seed: cfg.seed, UInt64(moveCount), 21)
            let scale = 1 + cfg.moveGainNoise * g.gauss()
            px = px * scale + cfg.moveOffsetPx * g.gauss(); py = py * scale + cfg.moveOffsetPx * g.gauss()
            moveCount += 1
            let r = Double(cfg.radius)
            let to = PixelPoint(x: min(Double(cfg.width - 1) - r, max(r, from.x + px)), y: min(Double(cfg.height - 1) - r, max(r, from.y + py)))
            segments.append(Segment(t0: start, t1: end, from: from, to: to))
            boardFreeAt = end
        case .home:
            let end = start + Double(Homing.durationMs)
            let from = pointer(at: start)
            segments.append(Segment(t0: start, t1: end, from: from, to: PixelPoint(x: Double(cfg.radius), y: Double(cfg.radius))))
            boardFreeAt = end
        case let .button(_, action, hold):
            let p = pointer(at: start)
            switch action {
            case .click: clicks.append((start, p, hold == 0 ? BridgeProtocol.defaultHoldMs : hold)); boardFreeAt = start + Double(hold == 0 ? 20 : hold)
            case .down: buttonDown = true; downAt = p; boardFreeAt = start + 10
            case .up:
                buttonDown = false; upAt = p; boardFreeAt = start + 10
                if let d = downAt, d.distance(to: p) > 20 { events.append((start + 10, .scroll(30))) }
            }
        case let .wheel(dy, dx):
            let n = max(abs(dy), abs(dx))
            wheelNotches += dy
            if !ignoreWheel { events.append((start + 8, .scroll(Double(-dy) * 40))) }
            boardFreeAt = start + Double(n) * 8
        case let .key(mods, usage, action):
            guard action == .tap || action == .down else { return }
            keys.append((mods, usage))
            if mods & 0x08 != 0 && usage == 0x2C { if spotlightWorks { events.append((start + 20, .spotlightOpen)) } }
            else if mods & 0x08 != 0 && usage == 0x0B { events.append((start + 20, .home)) }
            else if mods & 0x08 != 0 && usage == 0x19 { if pasteWorks { pasteboardAtEvent[start + 20] = pasteboardText; events.append((start + 20, .paste)) } }
            else if usage == 0x28 { events.append((start + 20, .enter)) }
            else if usage == 0x29 { events.append((start + 20, .spotlightClose)) }
            boardFreeAt = start + 25
        case let .text(s):
            typed += s
            events.append((start + Double(s.count) * 20, .type(s)))
            boardFreeAt = start + Double(s.count) * 20
        case let .consumer(u):
            if u == .home { events.append((start + 20, .home)) }
            boardFreeAt = start + 40
        default: break
        }
    }

    func schedule(_ e: SimEvent, at t: Double) { events.append((t, e)); events.sort { $0.t < $1.t } }
}

/// The board as the Hands see it.
final class SimBoard: BridgePort, @unchecked Sendable {
    let phone: SimPhone
    var boardProfile: BoardProfile? = .composite
    var status: PortStatus = .ready
    private(set) var sent: [BridgeCommand] = []
    private(set) var releaseAllCount = 0
    var allowShift = false
    /// 1-based index (among all commands) to a refusal.
    var refuseAt: [Int: ProtoError] = [:]
    var rejectAt: [Int: BridgeKit.CommandError] = [:]
    var dropAt: [Int: DropReason] = [:]
    var settleOverride: [Int: SettleResult] = [:]
    var onSend: ((Int, BridgeCommand) -> Void)?
    private var settleCalls = 0

    init(phone: SimPhone) { self.phone = phone }

    var motionSent: [BridgeCommand] { sent.filter { $0.isMotion } }

    func send(_ command: BridgeCommand) async -> SendResult {
        let n = sent.count + 1
        if let r = rejectAt[n] { sent.append(command); return .rejected(r) }
        do { _ = try command.payload(allowShift: allowShift) } catch let e as BridgeKit.CommandError { return .rejected(e) } catch { return .rejected(.payload("?")) }
        if let p = boardProfile {
            if command.needsMouse, !p.hasMouse { return .rejected(.profile) }
            if command.needsKeyboard, !p.hasKeyboard { return .rejected(.profile) }
        }
        sent.append(command)
        onSend?(n, command)
        await phone.clock.sleep(ms: phone.cfg.writeLatencyMs)
        if let e = refuseAt[n] { return .refused(e) }
        if let d = dropAt[n] { return .dropped(d) }
        if status != .ready, command.isMotion { return .refused(.hold) }
        phone.play(command)
        return .accepted
    }

    func settle(maxMs: Double) async -> SettleResult {
        settleCalls += 1
        if let o = settleOverride[sent.count] { return o }
        let end = phone.boardFreeAt + 10
        if end - phone.clock.now > maxMs { phone.clock.advance(to: phone.clock.now + maxMs); return .timedOut }
        phone.clock.advance(to: end)
        return .idle
    }

    func releaseAllNow() { releaseAllCount += 1 }
}

/// A sensor with its own failure modes: the true position with noise, a share of frames in which the pointer is not found, and the
/// tracker's habit of giving up only after several misses.
final class OracleSensor: PointerSensor {
    let phone: SimPhone
    var noise = 0.7
    var missProb = 0.01
    var lostAfter = 3
    /// The first this many reads return nothing, whatever the frame shows.
    var forcedMisses = 0
    /// Called at the start of every read (a test uses it to let time pass while the planner is thinking).
    var onRead: (() -> Void)?
    private(set) var misses = 0
    private(set) var lost = true
    private var lastAt: Double?
    private var n = 0

    init(phone: SimPhone) { self.phone = phone }
    func read(_ frame: ScreenFrame, predicted: PixelPoint?) -> PointerObservation? {
        lastAt = frame.atMs
        n += 1
        defer { onRead?() }
        var g = SplitMix(seed: phone.cfg.seed, UInt64(frame.seq), 31 + UInt64(n))
        let p = phone.pointer(at: frame.atMs)
        // after homing the oracle needs a frame to re-acquire
        if forcedMisses > 0 { forcedMisses -= 1; misses += 1; lost = true; return nil }
        if g.unit() < missProb { misses += 1; if misses >= lostAfter { lost = true }; return nil }
        misses = 0; lost = false
        return PointerObservation(position: PixelPoint(x: p.x + noise * g.gauss(), y: p.y + noise * g.gauss()), confidence: 0.9, seq: frame.seq)
    }
    var isTracking: Bool { !lost }
    func motionAllowed(nowMs: Double, homing: Bool) -> Bool {
        guard let a = lastAt, nowMs - a <= 500 else { return false }
        return homing || !lost
    }
    func reset() { lost = true; misses = 0 }
}

final class SimPasteboard: PasteboardWriting, @unchecked Sendable {
    let phone: SimPhone
    var allowWrite = true
    private(set) var writes: [PasteboardItem] = []
    private(set) var clears = 0
    private(set) var current: PasteboardItem?
    init(phone: SimPhone) { self.phone = phone }
    func write(_ item: PasteboardItem) -> Bool {
        guard allowWrite else { return false }
        writes.append(item); current = item; phone.pasteboardText = item.text
        return true
    }
    func clear() { clears += 1; current = nil; phone.pasteboardText = nil }
}

final class SimObserver: HandsObserver, @unchecked Sendable {
    private(set) var acted: [Double] = []
    private(set) var opened: [String] = []
    func handsActed(atMs: Double) { acted.append(atMs) }
    func handsOpened(appNamed: String, atMs: Double) { opened.append(appNamed) }
}

struct SimFastPath: AppFastPath {
    let known: Set<String>
    func open(appNamed name: String) async -> Bool { known.contains(name) }
}

// MARK: building blocks for tests

func makeCommand(_ line: String, elements: [Element]? = nil) -> Command {
    guard case .command(let c)? = parseLine(line, ParseOptions(elements: elements, native: true)) else { fatalError("not a command: \(line)") }
    return c
}

func gated(_ line: String, elements: [Element]? = nil) -> GatedAction {
    GatedAction(token: GateToken(id: 1, command: makeCommand(line, elements: elements)))
}

func gated(_ cmd: Command) -> GatedAction { GatedAction(token: GateToken(id: 1, command: cmd)) }

let simKey = CalibrationKey(device: "sim", landscape: false, frameWidth: 200, frameHeight: 400)

/// A calibration measured the way the app measures it: the runner moves known counts in a quiet copy of the sim.
func measureCalibration(cfg: SimConfig = SimConfig(), tracker: Bool = false) async throws -> Calibration {
    var c = cfg
    c.dropProb = 0; c.ocrJitterPx = 0
    let phone = SimPhone(cfg: c)
    let board = SimBoard(phone: phone)
    let sensor: PointerSensor = tracker ? TrackerSensor(radius: c.radius) : OracleSensor(phone: phone)
    if let o = sensor as? OracleSensor { o.missProb = 0 }
    let runner = try CalibrationRunner(pointer: board, frames: phone, sensor: sensor, confirmation: ConfirmationFlag(), clock: phone.clock,
                                       key: CalibrationKey(device: "sim", landscape: false, frameWidth: c.width, frameHeight: c.height), pointerRadius: c.radius, repeats: 3)
    switch await runner.run() {
    case .success(let cal): return cal
    case .failure(let f): throw NSError(domain: "calibration", code: 1, userInfo: [NSLocalizedDescriptionKey: "\(f)"])
    }
}

/// A full rig: phone, board, hands, with the usual doubles.
final class Rig {
    let phone: SimPhone
    let board: SimBoard
    let keyboardBoard: SimBoard?
    let confirmation = ConfirmationFlag()
    let observer = SimObserver()
    let pasteboard: SimPasteboard
    let clearance = PasteClearance()
    let sensor: PointerSensor
    let spy: SpyFrames
    let hands: HidBridgeHands
    var clock: SimClock { phone.clock }

    init(cfg: SimConfig = SimConfig(), items: [SimText] = [], calibration: Calibration, profile: HidProfile = .default, oracle: Bool = true, twoBoards: Bool = false,
         fastPath: AppFastPath? = nil, planning: MovePlannerConfig = MovePlannerConfig(), boardProfile: BoardProfile = .composite) {
        let phone = SimPhone(cfg: cfg, items: items)
        let board = SimBoard(phone: phone)
        board.boardProfile = twoBoards ? .pointerOnly : boardProfile
        let kb: SimBoard? = twoBoards ? { let b = SimBoard(phone: phone); b.boardProfile = .bleKeyboardOnly; return b }() : nil
        let pasteboard = SimPasteboard(phone: phone)
        let sensor: PointerSensor = oracle ? OracleSensor(phone: phone) : TrackerSensor(radius: cfg.radius)
        self.phone = phone; self.board = board; self.keyboardBoard = kb; self.pasteboard = pasteboard; self.sensor = sensor
        let spy = SpyFrames(phone); self.spy = spy
        hands = HidBridgeHands(pointer: board, keyboard: kb, frames: spy, sensor: sensor, calibration: calibration, confirmation: confirmation, clock: phone.clock,
                               profile: profile, pasteboard: pasteboard, clearance: clearance, fastPath: fastPath, observer: observer, screens: .shared,
                               planning: planning, gestures: GestureConfig())
    }

    func run(_ line: String, elements: [Element]? = nil) async -> ActionResult { await hands.perform(gated(line, elements: elements)) }
}

/// Sample items for a screen.
func sampleItems() -> [SimText] {
    [SimText(text: "Wallpaper", rect: PixelRect(x: 20, y: 60, w: 120, h: 20)),
     SimText(text: "Bluetooth", rect: PixelRect(x: 20, y: 110, w: 80, h: 20)),
     SimText(text: "Battery", rect: PixelRect(x: 20, y: 160, w: 70, h: 20)),
     SimText(text: "Sounds", rect: PixelRect(x: 20, y: 210, w: 70, h: 20)),
     SimText(text: "Notes", rect: PixelRect(x: 120, y: 260, w: 60, h: 20))]
}


/// Calibrations are measured once per test run (the tracker one takes seconds).
enum Cal {
    nonisolated(unsafe) static var oracle: Calibration?
    nonisolated(unsafe) static var tracker: Calibration?
    static func forOracle() async throws -> Calibration {
        if let c = oracle { return c }
        var cfg = SimConfig(); cfg.render = false
        let c = try await measureCalibration(cfg: cfg)
        oracle = c
        return c
    }
    static var smallCfg: SimConfig { var c = SimConfig(); c.width = 120; c.height = 240; return c }
    static func forTracker() async throws -> Calibration {
        if let c = tracker { return c }
        let c = try await measureCalibration(cfg: smallCfg, tracker: true)
        tracker = c
        return c
    }
}

/// Frames that never come, or only old ones.
final class SpyFrames: FrameProvider, @unchecked Sendable {
    let inner: FrameProvider
    var mode: Mode = .pass
    enum Mode { case pass, none, frozen(ScreenFrame?) }
    private(set) var nextCalls: [(after: Int, capturedAtOrAfter: Double)] = []
    init(_ inner: FrameProvider) { self.inner = inner }
    func newest() -> ScreenFrame? {
        switch mode { case .pass: return inner.newest(); case .none: return nil; case .frozen(let f): return f }
    }
    func next(after seq: Int, capturedAtOrAfterMs c: Double, timeoutMs: Double) async -> ScreenFrame? {
        nextCalls.append((seq, c))
        switch mode {
        case .pass: return await inner.next(after: seq, capturedAtOrAfterMs: c, timeoutMs: timeoutMs)
        case .none: return nil
        case .frozen(let f): return f.flatMap { $0.seq > seq ? $0 : nil }
        }
    }
}

/// A screen of random rows, each on its own band of the screen (rows on one line would be merged into one by the OCR layout), and the one
/// that is the target.
func randomScreen(seed: UInt64, width: Int, height: Int, count: Int = 8, minW: Double = 40, maxW: Double = 120) -> (items: [SimText], target: SimText) {
    var g = SplitMix(seed: seed, 5)
    let band = Double(height - 20) / Double(count)
    var items: [SimText] = []
    for i in 0..<count {
        let w = g.range(minW, maxW), h = g.range(22, min(30, band - 4))
        items.append(SimText(text: "Item \(i)", rect: PixelRect(x: g.range(4, Double(width) - 4 - w), y: 10 + Double(i) * band + g.range(0, band - 4 - h), w: w, h: h)))
    }
    return (items, items[Int(g.range(0, Double(count)))])
}


func expectRun(_ r: Rig, _ line: String, _ expected: ActionResult = .done, _ message: String = "", file: StaticString = #filePath, line ln: UInt = #line) async {
    let got = await r.run(line)
    XCTAssertEqual(got, expected, message.isEmpty ? line : message, file: file, line: ln)
}
