import XCTest
@testable import BridgeKit

/// The link controller against the fake peripheral, on a simulated clock.
final class Rig {
    let clock = ManualClock()
    let board: FakeBoard
    let store: InMemorySecretStore
    let link: BridgeLink
    var events: [LinkEvent] = []
    var states: [LinkState] { events.compactMap { if case let .state(s) = $0 { return s } else { return nil } } }
    var notices: [SessionNotice] { events.compactMap { if case let .session(n) = $0 { return n } else { return nil } } }

    init(boardSecret: [UInt8]? = testSecret, storeSecret: [UInt8]? = testSecret, random: [[UInt8]?] = [], config: SessionConfig = SessionConfig()) {
        board = FakeBoard(clock: clock, secret: boardSecret)
        store = InMemorySecretStore(secret: storeSecret)
        link = BridgeLink(transport: board, clock: clock, store: store, hmac: hmac, random: CountingRandom(random), config: config)
        link.onEvent = { [unowned self] in events.append($0) }
    }
    func run(_ ms: UInt64) { board.run(ms: ms) { self.link.tick() } }
    func boot() { link.start(); run(600) }
}

final class LinkTests: XCTestCase {
    func testConnectsSubscribesFirstReadsInfoAndArms() {
        let r = Rig(); r.boot()
        XCTAssertEqual(r.link.state, .ready)
        XCTAssertEqual(r.board.state, .armed)
        XCTAssertEqual(r.link.info?.profile, .composite)
        XCTAssertLessThanOrEqual(r.board.seen.count, 2, "the hello, and at most the first heartbeat")
        XCTAssertEqual(r.board.seen[0].frame[1], Opcode.hello.rawValue)
        XCTAssertEqual(r.states.prefix(3), [.connecting, .settingUp, .ready])
    }

    func testTheHeartbeatKeepsTheBoardArmedForThirtySeconds() {
        let r = Rig(); r.boot()
        r.run(30_000)
        XCTAssertEqual(r.board.state, .armed)
        XCTAssertEqual(r.link.state, .ready)
        XCTAssertEqual(r.board.connectCount, 1, "it never had to reconnect")
        let times = r.board.seen.map { $0.at }
        let gaps = zip(times.dropFirst(), times).map { $0 - $1 }
        XCTAssertLessThanOrEqual(gaps.max()!, 500)
        XCTAssertTrue(r.board.seen.allSatisfy { $0.verdict == nil })
    }

    func testWithoutTheHeartbeatTheBoardEndsTheSessionAndReleasesEverything() {
        var cfg = SessionConfig(); cfg.autoRearmAfterSessionLoss = false
        let r = Rig(config: cfg); r.boot()
        r.board.run(ms: 2000)               // the app stalls: no ticks for two seconds
        XCTAssertEqual(r.board.state, .idle, "1,500 ms of silence: the board is back to IDLE")
        XCTAssertGreaterThan(r.board.releaseAllCount, 0, "and released everything")
        XCTAssertNotEqual(r.link.state, .ready, "the client knows the session is over")
        XCTAssertThrowsError(try r.link.submit(.home))
        r.link.rearm(); r.run(400)
        XCTAssertEqual(r.link.state, .ready); XCTAssertEqual(r.board.state, .armed)
        XCTAssertEqual(r.board.connectCount, 1, "no reconnect was needed")
    }

    func testASessionLostOnTheBoardIsArmedAgainByItselfWhenConfigured() {
        let r = Rig(); r.boot()
        r.board.run(ms: 2000)
        r.run(300)
        XCTAssertEqual(r.link.state, .ready); XCTAssertEqual(r.board.state, .armed)
        XCTAssertEqual(r.board.connectCount, 1)
        XCTAssertEqual(r.board.seen.filter { $0.frame[1] == Opcode.hello.rawValue }.count, 2)
        XCTAssertTrue(r.board.seen.allSatisfy { $0.verdict == nil }, "the new hello used the new nonce and its own first counter")
    }

    func testCommandsFlowAndEachIsAcceptedByTheBoardInOrder() throws {
        let r = Rig(); r.boot()
        var ids: [CommandID] = []
        for i in 1...10 { ids.append(try r.link.submit(.move(dx: 10 * i, dy: 0))) }
        r.run(500)
        let done = r.notices.compactMap { n -> CommandID? in if case let .commandFinished(id, .accepted) = n { return id } else { return nil } }
        XCTAssertEqual(done, ids)
        XCTAssertEqual(r.board.acceptedCommands.filter { $0 == .move }.count, 10)
    }

    func testLinkLossReconnectsWithBackoffAndANewHello() {
        let r = Rig(); r.boot()
        r.board.goOutOfRange()
        r.run(100)
        XCTAssertEqual(r.link.state, .reconnecting(attempt: 1))
        r.board.comeBackInRange()
        r.run(1500)
        XCTAssertEqual(r.link.state, .ready)
        XCTAssertEqual(r.board.seen.filter { $0.frame[1] == Opcode.hello.rawValue }.count, 2)
        XCTAssertTrue(r.board.seen.allSatisfy { $0.verdict == nil }, "the new session starts from the new nonce, with no stale counter")
    }

    func testBackoffGrowsAndIsCapped() {
        let r = Rig(); r.board.failNextConnects = 8
        r.link.start(); r.run(40_000)
        let t = r.board.connectTimes
        XCTAssertEqual(BridgeLink.backoffMs, [0, 250, 500, 1_000, 2_000, 5_000])
        XCTAssertGreaterThanOrEqual(t.count, 9)
        let gaps = zip(t.dropFirst(), t).map { Int($0) - Int($1) - 20 }          // minus the 20 ms the fake takes to fail
        let want = [0, 250, 500, 1_000, 2_000, 5_000, 5_000, 5_000]
        for (g, w) in zip(gaps, want) { XCTAssertEqual(Double(g), Double(w), accuracy: 120, "gaps \(gaps)") }
        XCTAssertEqual(r.link.state, .ready, "the ninth attempt connected")
    }

    func testTheBackoffStartsOverAfterAnArmedSession() {
        let r = Rig(); r.boot()
        r.board.failNextConnects = 3
        r.board.goOutOfRange(); r.board.comeBackInRange()      // dropped once, board in range
        r.run(10_000)
        XCTAssertEqual(r.link.state, .ready)
        r.board.failNextConnects = 1
        r.board.goOutOfRange(); r.board.comeBackInRange()
        let before = r.board.connectTimes.count
        r.run(3000)
        XCTAssertEqual(r.link.state, .ready)
        let t = r.board.connectTimes
        XCTAssertLessThan(t[before + 1] - t[before], 400, "the first retry is quick again")
    }

    func testAStopIsLatchedNothingIsSentAndTheClientDoesNotResumeByItself() throws {
        let r = Rig(); r.boot()
        _ = try r.link.submit(.move(dx: 50, dy: 0))
        r.board.pressStop()
        r.run(300)
        XCTAssertEqual(r.link.state, .stopped)
        let framesAtStop = r.board.seen.count
        r.run(5000)
        XCTAssertEqual(r.board.seen.count, framesAtStop, "no frame after the stop, not even a heartbeat")
        XCTAssertThrowsError(try r.link.submit(.home))
        r.board.doublePress()       // the owner releases the board
        r.run(1000)
        XCTAssertEqual(r.board.state, .idle)
        XCTAssertEqual(r.board.seen.count, framesAtStop, "the release alone arms nothing: only rearm() does")
        r.link.rearm(); r.run(300)
        XCTAssertEqual(r.link.state, .ready); XCTAssertEqual(r.board.state, .armed)
        XCTAssertTrue(r.board.seen.allSatisfy { $0.verdict == nil || $0.verdict == .stopped })
    }

    func testAStopSurvivesALinkLoss() {
        let r = Rig(); r.boot()
        r.board.pressStop(); r.run(200)
        r.board.goOutOfRange(); r.run(200)
        r.board.comeBackInRange(); r.run(2000)
        XCTAssertEqual(r.link.state, .stopped)
        XCTAssertEqual(r.board.seen.filter { $0.frame[1] == Opcode.hello.rawValue }.count, 1, "it did not try to arm a stopped board")
    }

    func testTwoPressesWithinTwoSecondsStopEvenWhileAConfirmationIsRequested() throws {
        let r = Rig(); r.boot()
        _ = try r.link.submit(.expectConfirm(requestId: 7, timeoutMs: 5000)); r.run(100)
        r.board.pressForConfirm(); r.run(100)
        XCTAssertTrue(r.notices.contains(.confirmed(requestId: 7)))
        XCTAssertEqual(r.board.state, .armed)
        _ = try r.link.submit(.expectConfirm(requestId: 8, timeoutMs: 5000)); r.run(100)
        XCTAssertEqual(r.board.seen.last { $0.frame[1] == Opcode.expectConfirm.rawValue }?.verdict, .busy, "the board refuses a second request for 2 s")
        r.board.pressStop(); r.run(100)
        XCTAssertEqual(r.link.state, .stopped)
    }

    func testAWrongSecretIsReportedAndNotRetriedInALoop() {
        var other = testSecret; other[0] ^= 0xFF
        let r = Rig(boardSecret: other); r.boot(); r.run(20_000)
        XCTAssertEqual(r.link.state, .secretRejected)
        XCTAssertEqual(r.board.seen.count, 1)
        XCTAssertEqual(r.board.seen[0].verdict, .mac)
        XCTAssertEqual(r.board.connectCount, 1)
    }

    func testAnUnpairedBoardIsReportedAsASecretMismatchToo() {
        let r = Rig(boardSecret: nil); r.boot(); r.run(3000)
        XCTAssertEqual(r.link.state, .secretRejected)
        XCTAssertEqual(r.board.connectCount, 1)
    }

    func testNoSecretInTheStoreNeedsPairing() {
        let r = Rig(storeSecret: nil); r.boot()
        XCTAssertEqual(r.link.state, .needsPairing); XCTAssertEqual(r.board.connectCount, 0)
    }

    func testAnUnknownInfoVersionIsRefused() {
        let r = Rig(); r.board.infoOverride = [2, 0, 3, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8]
        r.boot(); r.run(3000)
        XCTAssertEqual(r.link.state, .unsupportedBoard(2))
        XCTAssertTrue(r.board.seen.isEmpty); XCTAssertEqual(r.board.connectCount, 1)
    }

    func testALinkThatCannotCarryAFrameIsRefused() {
        let r = Rig(); r.board.maxWriteLength = 179
        r.boot()
        XCTAssertEqual(r.link.state, .linkTooNarrow(179))
        XCTAssertTrue(r.board.seen.isEmpty)
        let ok = Rig(); ok.board.maxWriteLength = 180; ok.boot()
        XCTAssertEqual(ok.link.state, .ready)
    }

    func testBluetoothBeingOffIsShownNotRetried() {
        let r = Rig(); r.board.failConnect = .bluetoothOff
        r.boot(); r.run(5000)
        XCTAssertEqual(r.link.state, .unavailable(.bluetoothOff)); XCTAssertEqual(r.board.connectCount, 1)
    }

    func testABoardInPairingModeIsShownAndNotGivenAHello() {
        let r = Rig(); r.board.hold5s()
        r.boot(); r.run(1000)
        XCTAssertEqual(r.link.state, .boardInPairingMode)
        XCTAssertTrue(r.board.seen.isEmpty)
    }

    func testAStrikeRebuildsTheLinkAndTheBoardNeverSeesTwoBadFramesInARow() throws {
        let r = Rig(); r.boot()
        r.board.forceNextError = .counter       // the board claims the next frame had a bad counter (a strike)
        _ = try r.link.submit(.move(dx: 10, dy: 0))
        for i in 0..<5 { _ = try? r.link.submit(.move(dx: 11 + i, dy: 0)) }
        r.run(3000)
        XCTAssertEqual(r.board.maxConsecutiveStrikes, 1)
        XCTAssertEqual(r.link.state, .ready)
        XCTAssertGreaterThanOrEqual(r.board.connectCount, 2)
    }

    func testAHelloIsNeverReusedAndCountersNeverRepeatWithinASession() {
        let r = Rig(); r.boot()
        r.board.goOutOfRange(); r.run(50); r.board.comeBackInRange(); r.run(1500)
        let hellos = r.board.seen.filter { $0.frame[1] == Opcode.hello.rawValue }.map { $0.frame }
        XCTAssertEqual(hellos.count, 2); XCTAssertNotEqual(hellos[0], hellos[1])
    }

    func testStopFromTheAppEndsTheConnectionForGood() {
        let r = Rig(); r.boot()
        r.link.stop(); r.run(3000)
        XCTAssertEqual(r.link.state, .off); XCTAssertFalse(r.board.connected); XCTAssertEqual(r.board.connectCount, 1)
        XCTAssertThrowsError(try r.link.submit(.home))
    }

    func testAWriteThatNeverAnswersDropsTheLink() throws {
        let r = Rig(); r.boot()
        r.board.latencyMs = 100_000             // the radio goes silent mid-run
        _ = try r.link.submit(.move(dx: 10, dy: 0))
        r.run(3500)
        if case .reconnecting = r.link.state {} else { XCTFail("\(r.link.state)") }
    }
}
