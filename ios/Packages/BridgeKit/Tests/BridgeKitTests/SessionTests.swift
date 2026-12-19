import XCTest
@testable import BridgeKit

/// The session machine alone, driven by hand: every effect is looked at.
final class SessionTests: XCTestCase {
    let nonce = hex("a0a1a2a3a4a5a6a7a8a9aaabacadaeaf")
    let infoBytes: [UInt8] = [1, 0, 3, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8]    // composite, IDLE
    func infoOf(state: UInt8 = 0, profile: UInt8 = 0) -> BoardInfo { var b = infoBytes; b[4] = profile; b[5] = state; return try! BoardInfo(parsing: b) }
    func nonceEvent(_ n: [UInt8]) -> [UInt8] { [1, 6] + n }
    func stateEvent(_ s: UInt8) -> [UInt8] { [1, 1, s] }

    func frames(_ fx: [SessionEffect]) -> [[UInt8]] { fx.compactMap { if case let .write(f) = $0 { return f } else { return nil } } }
    func notices(_ fx: [SessionEffect]) -> [SessionNotice] { fx.compactMap { if case let .notify(n) = $0 { return n } else { return nil } } }
    func disconnects(_ fx: [SessionEffect]) -> [DisconnectReason] { fx.compactMap { if case let .disconnect(r) = $0 { return r } else { return nil } } }
    func raw(_ f: [UInt8]) -> RawFrame { if case let .success(r) = codec.parse(f) { return r }; fatalError() }

    /// Up to a hello written and answered: armed. Returns the session and the clock value.
    func armedSession(config: SessionConfig = SessionConfig(), profile: UInt8 = 0) -> (BridgeSession, UInt64) {
        let s = BridgeSession(secret: testSecret, hmac: hmac, config: config)
        var now: UInt64 = 1000
        _ = s.linkDidConnect(now: now)
        _ = s.eventsDidEnable(now: now)
        _ = s.didRead(info: infoOf(profile: profile), now: now)
        let fx = s.receive(event: nonceEvent(nonce), now: now)
        XCTAssertEqual(frames(fx).count, 1)
        now += 20
        _ = s.writeDidFinish(.success, now: now)
        XCTAssertEqual(s.phase, .armed)
        return (s, now)
    }

    func testHelloIsTheVectorFrame() {
        let s = BridgeSession(secret: testSecret, hmac: hmac)
        _ = s.linkDidConnect(now: 0); _ = s.eventsDidEnable(now: 0); _ = s.didRead(info: infoOf(), now: 0)
        let fx = s.receive(event: nonceEvent(nonce), now: 0)
        let vectors = (Repo.vectors["frames"] as! [[String: Any]]).first { ($0["name"] as! String) == "hello" }!
        XCTAssertEqual(h(frames(fx)[0]), vectors["frame"] as! String)
        XCTAssertEqual(s.phase, .arming)
    }

    func testNoHelloBeforeSubscribingToEvents() {
        let s = BridgeSession(secret: testSecret, hmac: hmac)
        _ = s.linkDidConnect(now: 0)
        _ = s.didRead(info: infoOf(), now: 0)
        XCTAssertTrue(frames(s.receive(event: nonceEvent(nonce), now: 0)).isEmpty, "a nonce before the subscription is not used")
        XCTAssertEqual(s.phase, .awaitingChallenge)
        _ = s.eventsDidEnable(now: 0)
        XCTAssertTrue(frames(s.receive(event: nonceEvent(nonce), now: 1)).count == 1)
    }

    func testTheLatestNonceIsTheOneUsed() {
        let s = BridgeSession(secret: testSecret, hmac: hmac)
        _ = s.linkDidConnect(now: 0); _ = s.eventsDidEnable(now: 0)
        let older = [UInt8](repeating: 1, count: 16), newer = [UInt8](repeating: 2, count: 16)
        XCTAssertTrue(frames(s.receive(event: nonceEvent(older), now: 0)).isEmpty)   // info not read yet
        XCTAssertTrue(frames(s.receive(event: nonceEvent(newer), now: 1)).isEmpty)
        let fx = s.didRead(info: infoOf(), now: 2)
        XCTAssertEqual(raw(frames(fx)[0]).payload, newer)
    }

    func testCountersAreStrictlyPlusOneAfterHello() throws {
        let (s, t0) = armedSession()
        var now = t0
        var all: [UInt32] = []
        for i in 0..<20 {
            let (_, fx) = try s.submit(.move(dx: 10 + i, dy: 0), now: now)
            for f in frames(fx) { all.append(raw(f).counter) }
            now += 10
            for f in frames(s.writeDidFinish(.success, now: now)) { all.append(raw(f).counter) }
        }
        XCTAssertEqual(all.count, 20)
        let c0 = s.producedCounters[0]
        XCTAssertEqual(s.producedCounters, (0..<UInt32(s.producedCounters.count)).map { c0 &+ $0 })
    }

    func testOneWriteIsOutstandingAtATime() throws {
        let (s, t0) = armedSession()
        let (_, a) = try s.submit(.move(dx: 10, dy: 0), now: t0)
        let (_, b) = try s.submit(.move(dx: 20, dy: 0), now: t0)
        XCTAssertEqual(frames(a).count, 1); XCTAssertTrue(frames(b).isEmpty)
        XCTAssertEqual(s.queuedCommandCount, 1)
        let next = frames(s.writeDidFinish(.success, now: t0 + 5))
        XCTAssertEqual(next.count, 1); XCTAssertEqual(raw(next[0]).payload.prefix(2), [20, 0])
    }

    func testAnAuthenticRefusalConsumesItsCounterAndIsNotAStrike() throws {
        let (s, t0) = armedSession()
        _ = try s.submit(.move(dx: 10, dy: 0), now: t0)
        let fx = s.writeDidFinish(.attError(ProtoError.range.attCode), now: t0 + 5)
        XCTAssertEqual(notices(fx).last, .commandFinished(1, .refused(.range)))
        XCTAssertTrue(disconnects(fx).isEmpty)
        let (_, next) = try s.submit(.move(dx: 11, dy: 0), now: t0 + 6)
        XCTAssertEqual(raw(frames(next)[0]).counter, s.producedCounters[1] &+ 1, "the refused counter is spent")
    }

    func testAStrikeDropsTheLinkAndSendsNothingMore() throws {
        let (s, t0) = armedSession()
        _ = try s.submit(.move(dx: 10, dy: 0), now: t0)
        _ = try s.submit(.move(dx: 11, dy: 0), now: t0)
        let fx = s.writeDidFinish(.attError(ProtoError.counter.attCode), now: t0 + 5)
        XCTAssertEqual(disconnects(fx), [.strike(.counter)])
        XCTAssertTrue(frames(fx).isEmpty, "the queued command is dropped, not sent into a broken session")
        XCTAssertEqual(s.phase, .disconnected)
        XCTAssertThrowsError(try s.submit(.home, now: t0 + 6))
    }

    func testEveryStrikeCodeEndsTheSession() throws {
        for e in ProtoError.allCases where e.isStrike && e != .pairing {
            let (s, t0) = armedSession()
            _ = try s.submit(.home, now: t0)
            let fx = s.writeDidFinish(.attError(e.attCode), now: t0 + 1)
            XCTAssertEqual(disconnects(fx), [.strike(e)], "\(e)")
        }
    }

    func testUnknownAttErrorsEndTheSession() throws {
        for code: UInt8 in [0x05, 0x08, 0x0F, 0x01, 0xFF] {
            let (s, t0) = armedSession()
            _ = try s.submit(.home, now: t0)
            XCTAssertEqual(disconnects(s.writeDidFinish(.attError(code), now: t0 + 1)), [.unexpectedAnswer(code)])
        }
    }

    func testHelloRefusedForMACMeansTheSecretIsWrong() {
        let s = BridgeSession(secret: testSecret, hmac: hmac)
        _ = s.linkDidConnect(now: 0); _ = s.eventsDidEnable(now: 0); _ = s.didRead(info: infoOf(), now: 0)
        _ = s.receive(event: nonceEvent(nonce), now: 0)
        XCTAssertEqual(disconnects(s.writeDidFinish(.attError(ProtoError.mac.attCode), now: 5)), [.secretRejected(.mac)])
        let t = BridgeSession(secret: testSecret, hmac: hmac)
        _ = t.linkDidConnect(now: 0); _ = t.eventsDidEnable(now: 0); _ = t.didRead(info: infoOf(), now: 0)
        _ = t.receive(event: nonceEvent(nonce), now: 0)
        XCTAssertEqual(disconnects(t.writeDidFinish(.attError(ProtoError.noSecret.attCode), now: 5)), [.secretRejected(.noSecret)])
    }

    func testHeartbeatPingsEvery400msAndNeverLeavesAGapOver500() throws {
        let (s, t0) = armedSession()
        var now = t0, lastWrite = t0, gaps: [UInt64] = []
        for _ in 0..<400 {            // 20 s at 50 ms ticks
            now += 50
            for _ in frames(s.tick(now: now)) { gaps.append(now - lastWrite); lastWrite = now; _ = s.writeDidFinish(.success, now: now) }
        }
        XCTAssertGreaterThan(gaps.count, 40)
        XCTAssertLessThanOrEqual(gaps.max()!, UInt64(BridgeProtocol.heartbeatMaxGapMs))
        XCTAssertGreaterThanOrEqual(gaps.min()!, 400)
    }

    func testACommandCountsAsTheHeartbeat() throws {
        let (s, t0) = armedSession()
        _ = try s.submit(.move(dx: 10, dy: 0), now: t0 + 300)
        _ = s.writeDidFinish(.success, now: t0 + 310)
        XCTAssertTrue(frames(s.tick(now: t0 + 600)).isEmpty, "300 ms after a command no ping is due")
        XCTAssertEqual(frames(s.tick(now: t0 + 720)).count, 1)
    }

    func testStopEventEndsTheRunAndNothingIsSentUntilRearmed() throws {
        let (s, t0) = armedSession()
        let (id, _) = try s.submit(.move(dx: 10, dy: 0), now: t0)
        _ = try s.submit(.move(dx: 12, dy: 0), now: t0)
        let fx = s.receive(event: [1, 2], now: t0 + 5)
        XCTAssertEqual(s.phase, .stopped)
        XCTAssertTrue(notices(fx).contains(.stopPressed))
        XCTAssertTrue(notices(fx).contains(.commandFinished(id, .dropped(.stopped))))
        XCTAssertThrowsError(try s.submit(.home, now: t0 + 6)) { XCTAssertEqual($0 as? CommandError, .stopped) }
        // the late answer of the write that was in flight does nothing
        XCTAssertTrue(frames(s.writeDidFinish(.success, now: t0 + 10)).isEmpty)
        XCTAssertEqual(s.phase, .stopped)
        for t in stride(from: t0 + 50, to: t0 + 5000, by: 50) { XCTAssertTrue(frames(s.tick(now: UInt64(t))).isEmpty, "no heartbeat after a stop") }
        XCTAssertEqual(s.phase, .stopped)
    }

    func testRearmNeedsTheBoardsDoublePressAndAFreshNonce() throws {
        let (s, t0) = armedSession()
        _ = s.receive(event: [1, 2], now: t0)
        XCTAssertTrue(frames(s.rearm(now: t0 + 1)).isEmpty, "no nonce since the stop")
        XCTAssertTrue(frames(s.receive(event: stateEvent(0), now: t0 + 1)).isEmpty, "the double press released the latch")
        XCTAssertTrue(frames(s.receive(event: nonceEvent([UInt8](repeating: 9, count: 16)), now: t0 + 2)).count == 1, "the nonce after a rearm request starts the hello")
        XCTAssertEqual(s.phase, .arming)
    }

    func testANonceAfterAStopDoesNotRearmByItself() {
        let (s, t0) = armedSession()
        _ = s.receive(event: [1, 2], now: t0)
        XCTAssertTrue(frames(s.receive(event: stateEvent(0), now: t0 + 1)).isEmpty)
        XCTAssertTrue(frames(s.receive(event: nonceEvent([UInt8](repeating: 9, count: 16)), now: t0 + 2)).isEmpty)
        XCTAssertEqual(s.phase, .stopped)
        XCTAssertEqual(frames(s.rearm(now: t0 + 3)).count, 1)
    }

    func testEventsOnlyDowngrade() throws {
        let (s, t0) = armedSession()
        _ = s.receive(event: stateEvent(1), now: t0)           // "armed" while armed: nothing
        XCTAssertEqual(s.phase, .armed)
        _ = s.receive(event: stateEvent(2), now: t0)           // "hold": a downgrade
        XCTAssertEqual(s.phase, .hold)
        _ = s.receive(event: stateEvent(1), now: t0)           // "armed" can not release a hold
        XCTAssertEqual(s.phase, .hold)
        XCTAssertThrowsError(try s.submit(.move(dx: 5, dy: 0), now: t0)) { XCTAssertEqual($0 as? CommandError, .held) }
    }

    func testAForgedConfirmForAnotherRequestIsIgnored() throws {
        let (s, t0) = armedSession()
        _ = try s.submit(.expectConfirm(requestId: 0xC0FF_EE01, timeoutMs: 5000), now: t0)
        _ = s.writeDidFinish(.success, now: t0 + 5)
        XCTAssertTrue(s.isConfirmationPending)
        XCTAssertTrue(notices(s.receive(event: [1, 3, 0x02, 0xEE, 0xFF, 0xC0], now: t0 + 10)).isEmpty)   // another id
        XCTAssertTrue(s.isConfirmationPending)
        XCTAssertEqual(notices(s.receive(event: [1, 3, 0x01, 0xEE, 0xFF, 0xC0], now: t0 + 20)), [.confirmed(requestId: 0xC0FF_EE01)])
        XCTAssertFalse(s.isConfirmationPending)
        XCTAssertTrue(notices(s.receive(event: [1, 3, 0x01, 0xEE, 0xFF, 0xC0], now: t0 + 30)).isEmpty, "a confirmation answers once")
    }

    func testAConfirmWithNoRequestIsIgnored() {
        let (s, t0) = armedSession()
        XCTAssertTrue(notices(s.receive(event: [1, 3, 1, 0, 0, 0], now: t0)).isEmpty)
    }

    func testMotionIsRefusedWhileAConfirmationIsPending() throws {
        let (s, t0) = armedSession()
        let (_, q) = try s.submit(.move(dx: 5, dy: 0), now: t0)           // in flight
        XCTAssertEqual(frames(q).count, 1)
        _ = try s.submit(.expectConfirm(requestId: 5, timeoutMs: 3000), now: t0)
        let (idMotion, _) = try s.submit(.button(.left, .click), now: t0)  // queued behind it, validated before the request existed
        _ = s.writeDidFinish(.success, now: t0 + 5)                        // sends expectConfirm
        let fx = s.writeDidFinish(.success, now: t0 + 10)                  // request accepted: the click waiting behind it is dropped
        XCTAssertTrue(notices(fx).contains(.commandFinished(idMotion, .dropped(.confirmationPending))))
        XCTAssertTrue(frames(fx).isEmpty)
        XCTAssertThrowsError(try s.submit(.home, now: t0 + 11)) { XCTAssertEqual($0 as? CommandError, .confirmationPending) }
        XCTAssertNoThrow(try s.submit(.releaseAll, now: t0 + 12))
    }

    func testConfirmTimeoutEventClearsThePending() throws {
        let (s, t0) = armedSession()
        _ = try s.submit(.expectConfirm(requestId: 5, timeoutMs: 3000), now: t0)
        _ = s.writeDidFinish(.success, now: t0 + 5)
        XCTAssertEqual(notices(s.receive(event: [1, 7], now: t0 + 3000)), [.confirmTimedOut])
        XCTAssertFalse(s.isConfirmationPending)
    }

    func testAConfirmationThatNeverAnswersIsClearedByTheClient() throws {
        let (s, t0) = armedSession()
        _ = try s.submit(.expectConfirm(requestId: 5, timeoutMs: 1000), now: t0)
        _ = s.writeDidFinish(.success, now: t0 + 5)
        XCTAssertTrue(s.isConfirmationPending)
        _ = s.tick(now: t0 + 1000)
        XCTAssertTrue(s.isConfirmationPending)
        XCTAssertTrue(notices(s.tick(now: t0 + 2100)).contains(.confirmTimedOut))
        XCTAssertFalse(s.isConfirmationPending)
    }

    func testUrgentCommandsGoFirst() throws {
        let (s, t0) = armedSession()
        _ = try s.submit(.move(dx: 10, dy: 0), now: t0)       // in flight
        _ = try s.submit(.move(dx: 20, dy: 0), now: t0)
        _ = try s.submit(.releaseAll, now: t0)
        let next = frames(s.writeDidFinish(.success, now: t0 + 5))
        XCTAssertEqual(raw(next[0]).opcode, Opcode.releaseAll.rawValue)
    }

    func testHoldThenReleaseTracksThePhaseFromAcceptedWritesOnly() throws {
        let (s, t0) = armedSession()
        _ = try s.submit(.hold, now: t0)
        XCTAssertEqual(s.phase, .armed, "not held until the board accepted the hold")
        _ = s.writeDidFinish(.success, now: t0 + 5)
        XCTAssertEqual(s.phase, .hold)
        _ = try s.submit(.release, now: t0 + 6)
        _ = s.writeDidFinish(.success, now: t0 + 10)
        XCTAssertEqual(s.phase, .armed)
    }

    func testProfilesRefuseWhatTheBoardHasNoDeviceFor() throws {
        let (kb, t0) = armedSession(profile: BoardProfile.keyboardOnly.rawValue)
        XCTAssertThrowsError(try kb.submit(.move(dx: 5, dy: 0), now: t0)) { XCTAssertEqual($0 as? CommandError, .profile) }
        XCTAssertThrowsError(try kb.submit(.home, now: t0))
        XCTAssertNoThrow(try kb.submit(.consumer(.mute), now: t0))
        let (ptr, t1) = armedSession(profile: BoardProfile.pointerOnly.rawValue)
        XCTAssertThrowsError(try ptr.submit(.text("a"), now: t1)) { XCTAssertEqual($0 as? CommandError, .profile) }
        XCTAssertNoThrow(try ptr.submit(.wheel(dy: 1), now: t1))
    }

    func testAnUnknownProfileNumberMeansNoUsableOutput() throws {
        let (s, t0) = armedSession(profile: 9)
        for c: BridgeCommand in [.move(dx: 5, dy: 0), .text("a"), .consumer(.mute), .button(.left, .click)] {
            XCTAssertThrowsError(try s.submit(c, now: t0)) { XCTAssertEqual($0 as? CommandError, .profile) }
        }
        XCTAssertNoThrow(try s.submit(.releaseAll, now: t0))
    }

    func testNothingIsQueuedBeforeTheSessionIsArmed() {
        let s = BridgeSession(secret: testSecret, hmac: hmac)
        XCTAssertThrowsError(try s.submit(.home, now: 0)) { XCTAssertEqual($0 as? CommandError, .notArmed) }
        _ = s.linkDidConnect(now: 0)
        XCTAssertThrowsError(try s.submit(.releaseAll, now: 0))
    }

    func testTheClientNeverPingsBecauseItIsAskedTo() {
        let (s, t0) = armedSession()
        XCTAssertThrowsError(try s.submit(.ping, now: t0))
    }

    func testAWriteThatNeverAnswersEndsTheLink() throws {
        let (s, t0) = armedSession()
        _ = try s.submit(.home, now: t0)
        XCTAssertTrue(disconnects(s.tick(now: t0 + 3000)).isEmpty)
        XCTAssertEqual(disconnects(s.tick(now: t0 + 3001)), [.writeTimeout])
    }

    func testCounterNearTheEndStartsANewSessionInsteadOfUsingFFFFFFFF() throws {
        // The hello counter is forced to 0xFFFFFFFD: ping -> 0xFFFFFFFE; the next would be the reserved value.
        let s = BridgeSession(secret: testSecret, hmac: ForcedCtr0HMAC(first4: [0xFD, 0xFF, 0xFF, 0xFF]))
        _ = s.linkDidConnect(now: 0); _ = s.eventsDidEnable(now: 0); _ = s.didRead(info: infoOf(), now: 0)
        let hello = frames(s.receive(event: nonceEvent(nonce), now: 0))[0]
        XCTAssertEqual(raw(hello).counter, 0xFFFF_FFFD)
        _ = s.writeDidFinish(.success, now: 1)
        let (_, fx) = try s.submit(.home, now: 2)
        XCTAssertEqual(raw(frames(fx)[0]).counter, 0xFFFF_FFFE)
        let end = s.writeDidFinish(.success, now: 3)
        XCTAssertTrue(frames(end).isEmpty)
        let more = s.tick(now: 1000)
        XCTAssertTrue(disconnects(end + more).contains(.counterExhausted), "a new session is needed, not a frame with 0xFFFFFFFF")
        XCTAssertFalse(s.producedCounters.contains(0xFFFF_FFFF))
    }

    func testAHelloWhoseCounterWouldBeFFFFFFFFIsNeverSent() {
        let s = BridgeSession(secret: testSecret, hmac: ForcedCtr0HMAC(first4: [0xFF, 0xFF, 0xFF, 0xFF]))
        _ = s.linkDidConnect(now: 0); _ = s.eventsDidEnable(now: 0); _ = s.didRead(info: infoOf(), now: 0)
        let fx = s.receive(event: nonceEvent(nonce), now: 0)
        XCTAssertTrue(frames(fx).isEmpty)
        XCTAssertEqual(disconnects(fx), [.reservedFirstCounter])
    }

    func testABoardThatIsAlreadyStoppedShowsStoppedAtOnce() {
        let s = BridgeSession(secret: testSecret, hmac: hmac)
        _ = s.linkDidConnect(now: 0); _ = s.eventsDidEnable(now: 0)
        let fx = s.didRead(info: infoOf(state: 3), now: 0)
        XCTAssertEqual(s.phase, .stopped)
        XCTAssertTrue(frames(fx).isEmpty)
        XCTAssertTrue(frames(s.receive(event: nonceEvent(nonce), now: 1)).isEmpty)
    }

    func testABoardInPairingModeGetsNoHello() {
        let s = BridgeSession(secret: testSecret, hmac: hmac)
        _ = s.linkDidConnect(now: 0); _ = s.eventsDidEnable(now: 0); _ = s.didRead(info: infoOf(state: 4), now: 0)
        XCTAssertTrue(frames(s.receive(event: nonceEvent(nonce), now: 1)).isEmpty)
        XCTAssertEqual(s.phase, .awaitingChallenge)
        // the window ends: the board goes IDLE and draws a new nonce; the one seen during pairing is not reused
        XCTAssertTrue(frames(s.receive(event: stateEvent(0), now: 2)).isEmpty)
        XCTAssertEqual(frames(s.receive(event: nonceEvent([UInt8](repeating: 3, count: 16)), now: 3)).count, 1)
    }
}
