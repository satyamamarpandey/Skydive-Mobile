import XCTest
@testable import BridgeKit

/// "A frame with a wrong MAC or counter is never produced or accepted."
///  * produced: a randomised run of the whole client (commands, radio loss, stops, releases, refusals, strikes) against the fake board;
///    the board checks every MAC and counter itself and the run must never see a genuine MAC, counter, nonce, length, version or
///    secret failure, nor a frame outside a session;
///  * accepted: tampered, replayed, reordered and cross-keyed frames fed to a live board session are never accepted and leave its
///    counter where it was.
/// The board here is a Swift model of proto_core.c's rules (the firmware's own C tests and the shared vectors cover the C side).
struct SplitMix: RandomNumberGenerator {
    var s: UInt64
    mutating func next() -> UInt64 {
        s &+= 0x9E37_79B9_7F4A_7C15
        var z = s; z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9; z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}

final class SafetyTests: XCTestCase {
    private let forbidden: Set<ProtoError> = [.mac, .counter, .nonce, .len, .version, .noSecret, .notArmed, .opcode, .payload, .pairing]

    func randomCommand(_ g: inout SplitMix) -> BridgeCommand {
        switch Int.random(in: 0..<12, using: &g) {
        case 0: return .move(dx: Int.random(in: -300...300, using: &g), dy: Int.random(in: -300...300, using: &g))
        case 1: return .button(.left, .click)
        case 2: return .wheel(dy: Int.random(in: 1...5, using: &g))
        case 3: return .key(usage: UInt8.random(in: 4...0x73, using: &g), action: .tap)
        case 4: return .text("open settings")
        case 5: return .consumer(.playPause)
        case 6: return .home
        case 7: return .hold
        case 8: return .release
        case 9: return .releaseAll
        case 10: return .expectConfirm(requestId: UInt32.random(in: 1...9, using: &g), timeoutMs: Int.random(in: 100...2000, using: &g))
        default: return .move(dx: 5, dy: 5, step: 2, interval: 4)
        }
    }

    func runScenario(seed: UInt64) {
        var g = SplitMix(s: seed)
        let r = Rig()
        r.board.latencyMs = UInt64.random(in: 4...40, using: &g)
        r.link.start()
        for _ in 0..<120 {
            switch Int.random(in: 0..<20, using: &g) {
            case 0...9: _ = try? r.link.submit(randomCommand(&g))
            case 10: r.board.goOutOfRange(); r.run(UInt64.random(in: 20...400, using: &g)); r.board.comeBackInRange()
            case 11: r.board.pressStop()
            case 12: r.board.doublePress(); r.run(100); r.link.rearm()
            case 13: r.board.forceNextError = [ProtoError.range, .busy, .hold, .shift, .counter, .mac][Int.random(in: 0..<6, using: &g)]
            case 14: r.board.pressForConfirm()
            default: break
            }
            r.run(UInt64.random(in: 5...250, using: &g))
        }
        r.run(8000)
        for s in r.board.seen {
            if let e = s.genuine {
                XCTAssertFalse(forbidden.contains(e), "seed \(seed): the board found \(e) in a frame this client produced (\(h(s.frame)))")
            }
        }
        // the forced strikes never come twice in a row: the client drops the link after the first
        XCTAssertLessThanOrEqual(r.board.maxConsecutiveStrikes, 1, "seed \(seed)")
        XCTAssertEqual(r.board.linksDropped, 0, "seed \(seed): the board never had to drop the link for bad frames")
    }

    func testRandomisedRunsNeverProduceABadFrame() {
        for seed in 1...60 { runScenario(seed: UInt64(seed)) }
    }

    func testCountersWithinEachSessionAreStrictlyConsecutive() {
        for seed in UInt64(100)...UInt64(120) {
            var g = SplitMix(s: seed)
            let r = Rig(); r.link.start()
            for _ in 0..<60 {
                _ = try? r.link.submit(randomCommand(&g))
                if Int.random(in: 0..<10, using: &g) == 0 { r.board.goOutOfRange(); r.run(100); r.board.comeBackInRange() }
                r.run(UInt64.random(in: 10...200, using: &g))
            }
            // split the received frames at each hello and check +1 inside every part
            var last: UInt32?
            for s in r.board.seen where !(s.genuine?.isStrike ?? false) && s.genuine != .stopped {   // frames whose counter the board consumed
                guard case let .success(raw) = codec.parse(s.frame) else { return XCTFail() }
                if raw.opcode == Opcode.hello.rawValue { last = raw.counter; continue }
                if let l = last { XCTAssertEqual(raw.counter, l &+ 1, "seed \(seed)") }
                last = raw.counter
            }
        }
    }

    func liveBoard() -> (Rig, [[UInt8]]) {
        let r = Rig(); r.boot()
        for i in 1...6 { _ = try? r.link.submit(.move(dx: 10 * i, dy: 0)) }
        r.run(600)
        return (r, r.board.seen.filter { $0.verdict == nil }.map { $0.frame })
    }

    func testTamperedFramesAreNeverAccepted() {
        let (r, good) = liveBoard()
        XCTAssertGreaterThan(good.count, 6)
        let counterBefore = r.board.lastCounter
        var g = SplitMix(s: 42)
        var tried = 0
        for _ in 0..<600 {
            var f = good[Int.random(in: 0..<good.count, using: &g)]
            let kind = Int.random(in: 0..<4, using: &g)
            switch kind {
            case 0: f[Int.random(in: 0..<f.count, using: &g)] ^= UInt8(1 << Int.random(in: 0..<8, using: &g))   // flip a bit anywhere
            case 1: f.removeLast()                                                                           // truncate
            case 2: f.append(0)                                                                              // extend
            default: let i = f.count - 1 - Int.random(in: 0..<8, using: &g); f[i] ^= 0xFF                      // damage the MAC
            }
            let before = r.board.lastCounter
            XCTAssertNotNil(r.board.rx(f), "a tampered frame was accepted: \(h(f))")
            XCTAssertEqual(r.board.lastCounter, before)
            tried += 1
            if r.board.strikes >= 3 { r.board.strikes = 0 }   // (the real board would have dropped the link; this test only feeds frames)
        }
        XCTAssertEqual(tried, 600); XCTAssertEqual(r.board.lastCounter, counterBefore)
    }

    func testReplayedAndReorderedFramesAreRefused() {
        let (r, good) = liveBoard()
        let last = r.board.lastCounter
        for f in good { XCTAssertEqual(r.board.rx(f), .counter, "a replay of an accepted frame is refused"); r.board.strikes = 0 }
        XCTAssertEqual(r.board.lastCounter, last)
        // a frame that skips ahead is authentic but out of order
        let skip = try! codec.encode(.ping, counter: last &+ 2, payload: [], key: testSecret)
        XCTAssertEqual(r.board.rx(skip), .counter); r.board.strikes = 0
        // the right next counter is still accepted: nothing above moved it
        let next = try! codec.encode(.ping, counter: last &+ 1, payload: [], key: testSecret)
        XCTAssertNil(r.board.rx(next))
    }

    func testAFrameKeyedByAnotherSecretIsNeverAccepted() {
        let (r, _) = liveBoard()
        var other = testSecret; other[5] ^= 1
        let f = try! codec.encode(.ping, counter: r.board.lastCounter &+ 1, payload: [], key: other)
        XCTAssertEqual(r.board.rx(f), .mac)
    }

    func testTheBoardModelDropsTheLinkAfterThreeBadFramesAndOneGoodFrameResetsTheCount() {
        let (r, _) = liveBoard()
        let bad = [UInt8](repeating: 0, count: 20)
        _ = r.board.rx(bad); _ = r.board.rx(bad)
        XCTAssertEqual(r.board.strikes, 2)
        let ok = try! codec.encode(.ping, counter: r.board.lastCounter &+ 1, payload: [], key: testSecret)
        XCTAssertNil(r.board.rx(ok))
        XCTAssertEqual(r.board.strikes, 0)
        _ = r.board.rx(bad); _ = r.board.rx(bad); _ = r.board.rx(bad)
        XCTAssertEqual(r.board.strikes, 3)
    }

    func testTheEncoderCannotBeAskedForABadFrame() {
        // every way of getting a frame out is `FrameCodec.encode`; it refuses what the board refuses as a strike
        XCTAssertThrowsError(try codec.encode(.ping, counter: 1, payload: [], key: []))
        XCTAssertThrowsError(try codec.encode(.ping, counter: 0xFFFF_FFFF, payload: [], key: testSecret))
        for n in [0, 1, 100, 166] { XCTAssertTrue(codec.verifies(try codec.encode(.text, counter: 5, payload: [UInt8](repeating: 1, count: n), key: testSecret), key: testSecret)) }
    }
}
