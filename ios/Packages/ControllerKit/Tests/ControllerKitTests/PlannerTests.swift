import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// The move planner: when it may send, what it sends, and how it ends.
final class PlannerTests: XCTestCase {
    func rig(_ cfg: SimConfig = SimConfig(), calibration: Calibration? = nil) async throws -> Rig {
        var c = cfg; c.render = true
        return Rig(cfg: c, items: sampleItems(), calibration: try await Cal.forOracle())
    }

    func testNoMotionIsSentWithoutAFrame() async throws {
        let r = try await rig()
        r.spy.mode = .none
        let result = await r.run("tap 60 70")
        XCTAssertEqual(result, .failed(ControllerFailure.noFreshFrame.message))
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testNoMotionIsSentOnAFrameOlderThanFiveHundredMilliseconds() async throws {
        let r = try await rig()
        let old = r.phone.frame(0)
        r.clock.advance(to: old.atMs + 501)
        r.spy.mode = .frozen(old)
        let result = await r.run("tap 60 70")
        XCTAssertEqual(result, .failed(ControllerFailure.noFreshFrame.message))
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testWhenTheSensorNeverFindsThePointerTheOnlyMotionIsOneHoming() async throws {
        let r = try await rig()
        (r.sensor as! OracleSensor).missProb = 1
        let result = await r.run("tap 60 70")
        XCTAssertEqual(result, .failed(ControllerFailure.trackingLost.message))
        XCTAssertEqual(r.board.sent, [.home], "one homing, and no move, no click")
        XCTAssertTrue(r.phone.clicks.isEmpty)
    }

    func testLostTrackingIsReacquiredByHomingThenTheMoveAndClickFollow() async throws {
        let r = try await rig()
        (r.sensor as! OracleSensor).forcedMisses = 1
        let result = await r.run("tap 60 70")
        XCTAssertEqual(result, .done)
        XCTAssertEqual(r.board.sent.first, .home)
        XCTAssertTrue(r.board.sent.contains { if case .move = $0 { return true } else { return false } })
        XCTAssertEqual(r.phone.clicks.count, 1)
        XCTAssertEqual(r.hands.planner.homings, 1)
    }

    func testHomingAlsoNeedsAFrameYoungerThanFiveHundredMilliseconds() async throws {
        let r = try await rig()
        let result = await r.hands.planner.home(scope: ActionScope())   // the sensor has seen no frame yet
        XCTAssertEqual(result, .noFreshFrame)
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testALongMoveIsCutIntoCommandsThatTheBoardAccepts() async throws {
        let r = try await rig()
        for (dx, dy) in [(3900, 100), (-3700, 250), (2400, -2400), (0, 3999), (-1, 1)] {
            let chunks = r.hands.planner.chunks(dx: dx, dy: dy)
            XCTAssertEqual(chunks.map(\.dx).reduce(0, +), dx)
            XCTAssertEqual(chunks.map(\.dy).reduce(0, +), dy)
            for c in chunks {
                XCTAssertLessThanOrEqual(abs(c.dx) + abs(c.dy), BridgeProtocol.maxMoveCounts)
                XCTAssertLessThanOrEqual(MoveMath.durationMs(dx: c.dx, dy: c.dy, step: 0, interval: 0), BridgeProtocol.maxMoveDurationMs)
                XCTAssertNoThrow(try BridgeCommand.move(dx: c.dx, dy: c.dy).payload())
            }
        }
        XCTAssertTrue(r.hands.planner.chunks(dx: 0, dy: 0).isEmpty)
    }

    func testEverySentMoveIsRelativeAndWithinTheBoardsLimits() async throws {
        let r = try await rig()
        _ = await r.run("tap 180 380")
        let moves = r.board.sent.compactMap { c -> (Int, Int)? in if case let .move(dx, dy, _, _) = c { return (dx, dy) } else { return nil } }
        XCTAssertFalse(moves.isEmpty)
        for (dx, dy) in moves {
            XCTAssertLessThanOrEqual(abs(dx) + abs(dy), 4000)
            XCTAssertNoThrow(try BridgeCommand.move(dx: dx, dy: dy).payload())
        }
    }

    func testAFrameUsedToJudgeAMoveWasCapturedAfterTheBoardFinishedIt() async throws {
        var cfg = SimConfig(); cfg.dropProb = 0
        let r2 = Rig(cfg: cfg, items: sampleItems(), calibration: try await Cal.forOracle())
        let result = await r2.run("tap 150 300")
        XCTAssertEqual(result, .done)
        let lastMove = r2.phone.segments.last { $0.t1 > $0.t0 && $0.t1 > 0 }!
        let used = r2.hands.planner.lastMove!.frame
        XCTAssertGreaterThanOrEqual(used.atMs, lastMove.t1 + 40, "a frame captured while the pointer was still moving would show it short of the target")
        XCTAssertGreaterThanOrEqual(r2.phone.clicks[0].t, lastMove.t1)
    }

    func testEveryBoardRefusalAndLinkLossStopsTheActionAfterOneCommand() async throws {
        let cases: [(String, (SimBoard) -> Void, ControllerFailure)] = [
            ("E_BUSY", { $0.refuseAt[1] = .busy }, .refused(.busy)),
            ("E_HOLD", { $0.refuseAt[1] = .hold }, .held),
            ("E_STOPPED", { $0.refuseAt[1] = .stopped }, .boardStopped),
            ("E_RANGE", { $0.refuseAt[1] = .range }, .refused(.range)),
            ("E_TIMEOUT as the settle result", { $0.settleOverride[1] = .boardTimeout }, .boardTimeout),
            ("E_TIMEOUT as a refusal", { $0.refuseAt[1] = .timeout }, .boardTimeout),
            ("a dropped command, link lost", { $0.dropAt[1] = .linkLost }, .linkLost),
            ("a dropped command, session ended", { $0.dropAt[1] = .sessionEnded }, .linkLost),
            ("a dropped command, stop", { $0.dropAt[1] = .stopped }, .boardStopped),
            ("a dropped command, confirmation pending", { $0.dropAt[1] = .confirmationPending }, .confirmationPending),
            ("interrupted by a stop", { $0.settleOverride[1] = .interrupted(.stopped) }, .boardStopped),
            ("interrupted by a link loss", { $0.settleOverride[1] = .interrupted(.notReady) }, .linkLost),
            ("no queue_empty", { $0.settleOverride[1] = .timedOut }, .linkLost),
            ("rejected by the session: confirmation pending", { $0.rejectAt[1] = .confirmationPending }, .confirmationPending),
            ("rejected by the session: not armed", { $0.rejectAt[1] = .notArmed }, .linkLost),
            ("rejected by the session: held", { $0.rejectAt[1] = .held }, .held),
            ("rejected by the session: queue full", { $0.rejectAt[1] = .queueFull }, .rejected(.queueFull)),
        ]
        for (name, arm, expected) in cases {
            let r = try await rig()
            arm(r.board)
            let result = await r.run("tap 150 300")
            XCTAssertEqual(result, .failed(expected.message), name)
            XCTAssertEqual(r.board.sent.count, 1, "\(name): nothing is sent after the refusal")
            XCTAssertTrue(r.phone.clicks.isEmpty, name)
        }
    }

    func testARefusalAfterTheMoveStillSendsNoClick() async throws {
        let r = try await rig()
        // the second command is the click (or a correction): the board refuses it
        r.board.refuseAt[2] = .busy
        let result = await r.run("tap 150 300")
        guard case .failed = result else { return XCTFail("\(result)") }
        XCTAssertTrue(r.phone.clicks.isEmpty)
        XCTAssertLessThanOrEqual(r.board.sent.count, 2)
    }

    func testSenderMapsEveryProtocolErrorToAFailureWithASentence() {
        for e in ProtoError.allCases {
            let f = Sender.failure(refused: e)
            XCTAssertGreaterThan(f.message.count, 10, "\(e)")
        }
        XCTAssertEqual(Sender.failure(refused: .hold), .held)
        XCTAssertEqual(Sender.failure(refused: .timeout), .boardTimeout)
        for why in [DropReason.sessionEnded, .stopped, .linkLost, .confirmationPending, .held, .notAccepted] { XCTAssertGreaterThan(Sender.failure(dropped: why).message.count, 10) }
    }

    func testAMoveIsNotSentWhenTheFrameBecameOlderThanFiveHundredMillisecondsWhileThePlannerWasThinking() async throws {
        let r = try await rig()
        (r.sensor as! OracleSensor).onRead = { [unowned r] in r.clock.now += 600 }
        let result = await r.run("tap 150 300")
        XCTAssertEqual(result, .failed(ControllerFailure.noFreshFrame.message))
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testTheCorrectionsAreAtMostFourAfterTheFirstMove() async throws {
        let good = try await Cal.forOracle()
        var x = good.x, y = good.y
        x.pixels = x.pixels.map { $0 * 3 }; y.pixels = y.pixels.map { $0 * 3 }
        let bad = Calibration(key: good.key, x: x, y: y, measuredAtMs: 0, pointerRadius: good.pointerRadius)
        let r = Rig(cfg: SimConfig(), items: sampleItems(), calibration: bad)
        let result = await r.hands.planner.move(to: PixelPoint(x: 170, y: 380), tolerance: 6, scope: ActionScope(), guardFrame: { _ in nil })
        guard case .failure(.notConverged) = result else { return XCTFail("\(result)") }
        XCTAssertEqual(r.board.motionSent.count, 5, "the first move and four corrections, then it gives up")
    }
}
