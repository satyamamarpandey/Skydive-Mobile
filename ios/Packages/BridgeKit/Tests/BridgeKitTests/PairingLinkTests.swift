import XCTest
@testable import BridgeKit

/// The pairing flow driven through the link controller against the fake board (which shows its code on a "LED": `pairingCode`).
final class PairingLinkTests: XCTestCase {
    let fresh = hex("404142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f")

    func rig() -> Rig {
        let r = Rig(boardSecret: nil, storeSecret: nil, random: [fresh])
        r.board.hold5s()
        return r
    }

    func testPairingEndToEndThenAnOrdinarySession() {
        let r = rig()
        r.link.beginPairing(); r.run(400)
        XCTAssertEqual(r.link.state, .pairing(.awaitingCode))
        XCTAssertNil(r.store.secret, "nothing is stored before the code is typed")
        XCTAssertEqual(r.link.submitPairingCode("4207"), .sent)
        r.run(2000)
        XCTAssertEqual(r.board.secretCommits, 1); XCTAssertEqual(r.board.secret, fresh)
        XCTAssertEqual(r.store.secret, fresh)
        XCTAssertEqual(r.link.state, .ready, "after pairing it reconnects and arms with the new secret")
        XCTAssertEqual(r.board.state, .armed)
        XCTAssertEqual(r.board.seen.map { $0.frame[1] }.prefix(2), [Opcode.pair.rawValue, Opcode.pairConfirm.rawValue])
    }

    func testAWrongCodeLeavesBothSidesUnpaired() {
        let r = rig()
        r.link.beginPairing(); r.run(400)
        XCTAssertEqual(r.link.submitPairingCode("1111"), .sent)
        r.run(1500)
        XCTAssertEqual(r.link.state, .pairing(.failed(.wrongCode)))
        XCTAssertNil(r.store.secret); XCTAssertNil(r.board.secret)
        XCTAssertEqual(r.board.secretCommits, 0); XCTAssertGreaterThanOrEqual(r.board.secretErases, 1)
        XCTAssertFalse(r.board.connected)
        XCTAssertEqual(r.board.connectCount, 1, "no automatic retry: one guess per button hold")
    }

    func testSomeoneElseWritingFirstIsReportedAndNoCodeIsAsked() {
        let r = rig()
        let other = [UInt8](repeating: 0x77, count: 32)
        // another app on the phone got in first (it shares the bond)
        r.board.hold5s()
        XCTAssertNil(r.board.rx(try! codec.encode(.pair, counter: 0, payload: other, key: other)))
        r.link.beginPairing(); r.run(500)
        XCTAssertEqual(r.link.state, .pairing(.failed(.someoneElseFirst)))
        XCTAssertEqual(r.link.submitPairingCode("4207"), .notExpected)
        XCTAssertNil(r.store.secret)
    }

    func testABoardThatIsNotInItsPairingWindowIsNotWrittenTo() {
        let r = Rig(boardSecret: testSecret, storeSecret: nil, random: [fresh])
        r.link.beginPairing(); r.run(500)
        XCTAssertEqual(r.link.state, .pairing(.failed(.notInPairingMode)))
        XCTAssertTrue(r.board.seen.isEmpty)
    }

    func testCancellingAfterPairLeavesTheBoardUnpaired() {
        let r = rig()
        r.link.beginPairing(); r.run(400)
        r.link.cancelPairing(); r.run(800)
        XCTAssertEqual(r.link.state, .pairing(.failed(.cancelled)))
        XCTAssertNil(r.store.secret); XCTAssertNil(r.board.secret)
        XCTAssertEqual(r.board.seen.last?.frame[1], Opcode.pairConfirm.rawValue)
    }

    func testLosingTheLinkWhileWaitingForTheCodeCommitsNothing() {
        let r = rig()
        r.link.beginPairing(); r.run(400)
        r.board.goOutOfRange(); r.run(300)
        XCTAssertEqual(r.link.state, .pairing(.failed(.linkLost)))
        XCTAssertNil(r.store.secret); XCTAssertEqual(r.board.secretCommits, 0)
    }

    func testTheCodeEntryTimesOutAndTheBoardEndsUnpaired() {
        let r = rig()
        r.link.beginPairing(); r.run(400)
        r.run(56_000)
        XCTAssertEqual(r.link.state, .pairing(.failed(.codeEntryTimedOut)))
        XCTAssertNil(r.board.secret); XCTAssertNil(r.store.secret)
    }
}
