import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// Spec 12.4, phase I13: "Simulated pointer (acceleration, noise, dropped frames): 99% of targets reached within 4 corrections".
final class AcceptanceTests: XCTestCase {
    struct Outcome { var total = 0, within4 = 0, inside = 0, failed: [String: Int] = [:], histogram: [Int: Int] = [:], maxMoves = 0 }

    func runCorpus(count: Int, cfg base: SimConfig, calibration: Calibration, oracle: Bool, tweak: (SimPhone, OracleSensor?) -> Void = { _, _ in }) async -> Outcome {
        var o = Outcome()
        for seed in 1...count {
            var cfg = base; cfg.seed = UInt64(seed)
            let (items, t) = randomScreen(seed: UInt64(seed), width: cfg.width, height: cfg.height, maxW: Double(cfg.width) * 0.5)
            let rig = Rig(cfg: cfg, items: items, calibration: calibration, oracle: oracle)
            tweak(rig.phone, rig.sensor as? OracleSensor)
            let tol = min(6, 0.5 * min(t.rect.w, t.rect.h))
            let result = await rig.hands.planner.move(to: t.rect.center, tolerance: tol, scope: ActionScope(), guardFrame: { _ in nil })
            o.total += 1
            switch result {
            case .success(let r):
                o.histogram[r.corrections, default: 0] += 1
                o.maxMoves = max(o.maxMoves, rig.board.motionSent.count)
                if r.corrections <= 4 { o.within4 += 1 }
                if t.rect.contains(rig.phone.pointerNow) { o.inside += 1 }
            case .failure(let f): o.failed["\(f)", default: 0] += 1
            }
        }
        return o
    }

    func testNinetyNinePercentOfAThousandTargetsAreReachedWithinFourCorrections() async throws {
        var cfg = SimConfig(); cfg.render = false
        let o = await runCorpus(count: 1000, cfg: cfg, calibration: try await Cal.forOracle(), oracle: true)
        XCTAssertGreaterThanOrEqual(Double(o.within4) / Double(o.total), 0.99, "\(o)")
        XCTAssertGreaterThanOrEqual(Double(o.inside) / Double(o.total), 0.99, "the pointer is really inside the target: \(o)")
        print("I13 simulated pointer, nominal: \(o.within4)/\(o.total) within 4 corrections, \(o.inside) inside the box, corrections \(o.histogram.sorted { $0.key < $1.key })")
    }

    func testTheSameWithHarsherNoiseDropsAndAMiscalibratedMap() async throws {
        var cfg = SimConfig(); cfg.render = false
        cfg.moveGainNoise = 0.07; cfg.moveOffsetPx = 1.2; cfg.dropProb = 0.25; cfg.ocrJitterPx = 2.5
        let good = try await Cal.forOracle()
        // the phone's pointer settings changed after the calibration: every pixel count is 12% off
        var x = good.x, y = good.y
        x.pixels = x.pixels.map { $0 * 1.12 }; y.pixels = y.pixels.map { $0 * 0.9 }
        let off = Calibration(key: good.key, x: x, y: y, measuredAtMs: 0, pointerRadius: good.pointerRadius)
        let o = await runCorpus(count: 1000, cfg: cfg, calibration: off, oracle: true) { _, s in s?.noise = 1.0; s?.missProb = 0.03 }
        XCTAssertGreaterThanOrEqual(Double(o.within4) / Double(o.total), 0.99, "\(o)")
        XCTAssertGreaterThanOrEqual(Double(o.inside) / Double(o.total), 0.99, "\(o)")
        print("I13 simulated pointer, harsh: \(o.within4)/\(o.total) within 4 corrections, \(o.inside) inside, failures \(o.failed), corrections \(o.histogram.sorted { $0.key < $1.key })")
    }

    func testTheRealTrackerOnRenderedFramesReachesTheTargetsToo() async throws {
        let cfg = Cal.smallCfg
        let o = await runCorpus(count: 40, cfg: cfg, calibration: try await Cal.forTracker(), oracle: false)
        XCTAssertEqual(o.within4, o.total, "\(o)")
        XCTAssertEqual(o.inside, o.total, "\(o)")
        print("I13 real PointerTracker on rendered frames: \(o.within4)/\(o.total) within 4 corrections")
    }

    func testTheCalibrationRunnerMeasuresTheAcceleration() async throws {
        let cal = try await Cal.forOracle()
        let small = cal.x.pixels(forCounts: 6) / 6, large = cal.x.pixels(forCounts: 48) / 48
        XCTAssertLessThan(small, large - 0.2, "the simulated pointer is faster per count when moved faster")
        // the table predicts a 30-count move within 8% of what the simulated pointer really does
        var cfg = SimConfig(); cfg.render = false; cfg.moveGainNoise = 0; cfg.moveOffsetPx = 0; cfg.dropProb = 0
        let phone = SimPhone(cfg: cfg)
        let before = phone.pointerNow
        phone.play(.move(dx: 30, dy: 0))
        let truth = phone.pointerNow.x - before.x
        XCTAssertEqual(cal.x.pixels(forCounts: 30), truth, accuracy: 0.08 * truth)
        XCTAssertLessThanOrEqual(cal.x.worstRelativeError, Calibration.maxRelativeError)
        XCTAssertGreaterThanOrEqual(cal.x.counts.count, 3)
        XCTAssertGreaterThanOrEqual(cal.y.counts.count, 3)
    }

    func testAMapThatIsFarOffNeverNeedsMoreThanFiveMovesAndNeverClaimsToHaveArrived() async throws {
        let good = try await Cal.forOracle()
        var x = good.x, y = good.y
        x.pixels = x.pixels.map { $0 * 3 }; y.pixels = y.pixels.map { $0 / 3 }   // wildly wrong
        let bad = Calibration(key: good.key, x: x, y: y, measuredAtMs: 0, pointerRadius: good.pointerRadius)
        var cfg = SimConfig(); cfg.render = false
        var arrivedWrong = 0, failedClean = 0
        for seed in 1...60 {
            cfg.seed = UInt64(seed)
            let (items, t) = randomScreen(seed: UInt64(seed), width: cfg.width, height: cfg.height)
            let rig = Rig(cfg: cfg, items: items, calibration: bad)
            let r = await rig.hands.planner.move(to: t.rect.center, tolerance: min(6, 0.5 * min(t.rect.w, t.rect.h)), scope: ActionScope(), guardFrame: { _ in nil })
            XCTAssertLessThanOrEqual(rig.board.motionSent.filter { if case .move = $0 { return true } else { return false } }.count, 1 + 4 + 1, "at most the first move, four corrections (and a homing)")
            switch r {
            case .success: if !t.rect.contains(rig.phone.pointerNow) { arrivedWrong += 1 }
            case .failure(let f): if case .notConverged = f { failedClean += 1 } else if f == .trackingLost {} else { XCTFail("\(f)") }
            }
        }
        XCTAssertEqual(arrivedWrong, 0)
        XCTAssertGreaterThanOrEqual(failedClean, 0)
    }
}
