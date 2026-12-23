import XCTest
@testable import GuideCore

/// ACCOUNTS-SPEC AC12 and T-CAPTURE for the broadcast: while an account screen is open (the app writes `hold.json` next to the frames) every buffer that still
/// arrives is dropped before anything is read from it: no luma hash, no JPEG, no `FrameStore` write, no notice. The marker carries a time and nothing else.
final class AccountHoldFrameTests: XCTestCase {
    struct Rig { let sampler: BroadcastSampler, fs: InMemoryFileSystem, notifier: RecordingNotifier, clock: FakeClock, store: FrameStore }
    func rig() throws -> Rig {
        let fs = InMemoryFileSystem(), clock = FakeClock(1_000_000), notifier = RecordingNotifier()
        let store = FrameStore(fileSystem: fs, root: "/g", clock: clock)
        let s = BroadcastSampler(store: store, notifier: notifier, group: "g", clock: clock)
        try s.start()
        return Rig(sampler: s, fs: fs, notifier: notifier, clock: clock, store: store)
    }
    func hash(_ v: UInt8) -> LumaHash { LumaHash(cells: [UInt8](repeating: v, count: 1024))! }

    func testWhileHeldABufferIsDroppedBeforeItIsReadAndNothingIsWritten() throws {
        let r = try rig()
        r.store.setHold(true)
        let writesBefore = r.fs.writeLog.count
        var hashed = false, encoded = false
        let o = r.sampler.handle(width: 1170, height: 2532, hash: { hashed = true; return hash(10) }, encode: { _, _ in encoded = true; return TestJPEG.bytes() })
        XCTAssertEqual(o, .held)
        XCTAssertFalse(hashed, "no hash is taken (so none is kept)"); XCTAssertFalse(encoded, "no JPEG")
        XCTAssertEqual(r.fs.writeLog.count, writesBefore, "no FrameStore write")
        XCTAssertEqual(r.notifier.posted, ["g.started"], "no frame notice")
        XCTAssertEqual(r.sampler.heldCount, 1)
        XCTAssertNil(r.store.latestState())
    }

    func testTheHeartbeatDoesNotRefreshTheStateWhileHeld() throws {
        let r = try rig()
        XCTAssertEqual(r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in TestJPEG.bytes() }).isWrote, true)
        r.store.setHold(true)
        r.clock.advance(2_500)
        let before = r.fs.writeLog.count
        r.sampler.heartbeat()
        XCTAssertEqual(r.fs.writeLog.count, before)
    }

    func testReleasingTheHoldLetsFramesThroughAgain() throws {
        let r = try rig()
        r.store.setHold(true)
        XCTAssertEqual(r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in TestJPEG.bytes() }), .held)
        r.store.setHold(false)
        r.clock.advance(300)             // the extension re-reads the marker at most every 250 ms
        guard case .wrote = r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in TestJPEG.bytes() }) else { return XCTFail() }
    }

    func testTheMarkerIsReadAtMostEveryQuarterSecond() throws {
        let r = try rig()
        r.store.setHold(true)
        _ = r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in nil })
        r.store.setHold(false)           // released at once, but a buffer 10 ms later still sees the cached answer
        r.clock.advance(10)
        XCTAssertEqual(r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in TestJPEG.bytes() }), .held)
    }

    func testAMarkerLeftByAnAppThatDiedExpires() throws {
        let r = try rig()
        r.store.setHold(true)
        XCTAssertTrue(r.store.holdIsOn(nowMs: r.clock.nowMs + 14_000))
        XCTAssertFalse(r.store.holdIsOn(nowMs: r.clock.nowMs + 16_000), "the app refreshes it every 5 s while the screen is open")
        XCTAssertFalse(r.store.holdIsOn(nowMs: r.clock.nowMs - 16_000), "and a time far in the future is not trusted either")
    }

    func testDeletingTheFramesDoesNotDeleteTheHoldAndTheMarkerHoldsOnlyATime() throws {
        let r = try rig()
        r.store.setHold(true)
        r.store.deleteAll()
        XCTAssertTrue(r.store.holdIsOn(nowMs: r.clock.nowMs))
        let marker = String(decoding: try r.fs.read("/g/hold.json"), as: UTF8.self)
        XCTAssertEqual(marker.replacingOccurrences(of: #"\d+(\.\d+)?"#, with: "N", options: .regularExpression), #"{"t":N}"#)
        r.store.setHold(false)
        XCTAssertFalse(r.store.holdIsOn(nowMs: r.clock.nowMs)); XCTAssertFalse(r.fs.exists("/g/hold.json"))
    }

    @MainActor
    func testAGuideSessionThatEndsForAnAccountScreenSendsNoPictureAfterwards() async throws {
        // the app ends the session through the normal Stop path before the latch is granted; a late frame notice or a late "next" then does nothing
        let r = SessionRig([.success("say \"x\"\n")]).running()
        r.session.stop()
        XCTAssertEqual(r.session.phase, .ended(.user))
        r.frames.put(); r.session.frameArrived(); r.session.userAskedNext()
        await r.session.settled()
        XCTAssertEqual(r.model.count, 0, "no picture is sent after the session ended")
        XCTAssertTrue(r.speech.spoken.isEmpty)
    }
}

private extension BroadcastSampler.Outcome { var isWrote: Bool { if case .wrote = self { return true }; return false } }
