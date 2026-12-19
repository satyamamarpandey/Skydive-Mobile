import XCTest
@testable import BridgeKit

final class PairingTests: XCTestCase {
    let secretBytes = hex("404142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f")
    func info(_ state: UInt8) -> BoardInfo { try! BoardInfo(parsing: [1, 0, 3, 0, 3, state, 1, 2, 3, 4, 5, 6, 7, 8]) }
    func writes(_ fx: [PairingEffect]) -> [[UInt8]] { fx.compactMap { if case let .write(f) = $0 { return f } else { return nil } } }
    func phases(_ fx: [PairingEffect]) -> [PairingPhase] { fx.compactMap { if case let .notify(p) = $0 { return p } else { return nil } } }
    func flow(_ store: InMemorySecretStore = InMemorySecretStore(), random: [[UInt8]?]? = nil) -> PairingFlow {
        PairingFlow(hmac: hmac, random: CountingRandom(random ?? [secretBytes]), store: store)
    }

    func testTheFramesAreTheVectorFrames() {
        let store = InMemorySecretStore(); let f = flow(store)
        let p = Repo.vectors["pairing"] as! [String: Any]
        let b = f.begin(info: info(4), now: 0)
        XCTAssertEqual(h(writes(b)[0]), p["pair_frame"] as! String)
        XCTAssertEqual(f.phase, .sending)
        _ = f.writeDidFinish(.success, now: 10)
        XCTAssertEqual(f.phase, .awaitingCode)
        let (r, fx) = f.submitCode("4207", now: 20)
        XCTAssertEqual(r, .sent)
        XCTAssertEqual(h(writes(fx)[0]), p["confirm_match"] as! String)
        _ = f.writeDidFinish(.success, now: 30)
        XCTAssertEqual(f.phase, .paired)
        XCTAssertEqual(store.secret, secretBytes)
    }

    func testTheCodeIsNotAskedForBeforeThePairWasAccepted() {
        let f = flow()
        _ = f.begin(info: info(4), now: 0)
        XCTAssertEqual(f.phase, .sending)
        let (r, fx) = f.submitCode("4207", now: 5)
        XCTAssertEqual(r, .notExpected); XCTAssertTrue(fx.isEmpty, "no pair_confirm while pair is unanswered")
        let idle = flow()
        XCTAssertEqual(idle.submitCode("4207", now: 0).0, .notExpected)
    }

    func testSomeoneElseWasFirst() {
        let store = InMemorySecretStore(); let f = flow(store)
        _ = f.begin(info: info(4), now: 0)
        let fx = f.writeDidFinish(.attError(ProtoError.pairing.attCode), now: 10)
        XCTAssertEqual(phases(fx), [.failed(.someoneElseFirst)])
        XCTAssertNil(store.secret, "nothing is stored for a pairing that did not start")
        XCTAssertEqual(f.submitCode("1234", now: 11).0, .notExpected)
    }

    func testWrongCodeClearsTheStoredSecret() {
        let store = InMemorySecretStore(); let f = flow(store)
        _ = f.begin(info: info(4), now: 0); _ = f.writeDidFinish(.success, now: 1)
        let (r, fx) = f.submitCode("0000", now: 2)
        XCTAssertEqual(r, .sent); XCTAssertEqual(writes(fx).count, 1)
        XCTAssertNotNil(store.secret, "stored before pair_confirm leaves, so a failing store stops the pairing instead of orphaning the board")
        let done = f.writeDidFinish(.attError(ProtoError.pairing.attCode), now: 3)
        XCTAssertEqual(phases(done), [.failed(.wrongCode)])
        XCTAssertNil(store.secret)
    }

    func testCodesWithLeadingZerosAndOnlyFourDigitsAreAccepted() {
        for (s, want) in [("0042", 42), ("0000", 0), ("9999", 9999), ("4207", 4207)] {
            let f = flow(); _ = f.begin(info: info(4), now: 0); _ = f.writeDidFinish(.success, now: 1)
            let (r, fx) = f.submitCode(s, now: 2)
            XCTAssertEqual(r, .sent, s)
            guard case let .success(raw) = codec.parse(writes(fx)[0]) else { return XCTFail() }
            XCTAssertEqual(raw.payload, [1] + putLE16(UInt16(want)), s)
        }
        for bad in ["", "123", "12345", "12a4", " 123", "１２３４", "-123", "12.4"] {
            let f = flow(); _ = f.begin(info: info(4), now: 0); _ = f.writeDidFinish(.success, now: 1)
            let (r, fx) = f.submitCode(bad, now: 2)
            XCTAssertEqual(r, .invalid, bad); XCTAssertTrue(fx.isEmpty)
            XCTAssertEqual(f.phase, .awaitingCode, "a typing mistake does not end the pairing")
        }
    }

    func testCancelSendsTheCancelPayloadAndStoresNothing() {
        let store = InMemorySecretStore(); let f = flow(store)
        _ = f.begin(info: info(4), now: 0); _ = f.writeDidFinish(.success, now: 1)
        let fx = f.cancel(now: 2)
        guard case let .success(raw) = codec.parse(writes(fx)[0]) else { return XCTFail() }
        XCTAssertEqual(raw.opcode, Opcode.pairConfirm.rawValue); XCTAssertEqual(raw.payload, [0]); XCTAssertEqual(raw.counter, 1)
        XCTAssertEqual(phases(f.writeDidFinish(.success, now: 3)), [.failed(.cancelled)])
        XCTAssertNil(store.secret)
    }

    func testTheCodeEntryTimesOutByItselfAndCancels() {
        let f = flow()
        _ = f.begin(info: info(4), now: 0); _ = f.writeDidFinish(.success, now: 1000)
        XCTAssertTrue(f.tick(now: 1000 + 54_999).isEmpty)
        let fx = f.tick(now: 1000 + 55_000)
        XCTAssertEqual(writes(fx).count, 1)
        XCTAssertEqual(phases(f.writeDidFinish(.success, now: 57_000)), [.failed(.codeEntryTimedOut)])
    }

    func testALateCodeIsNotSent() {
        let f = flow()
        _ = f.begin(info: info(4), now: 0); _ = f.writeDidFinish(.success, now: 0)
        let (r, fx) = f.submitCode("4207", now: 56_000)
        XCTAssertEqual(r, .notExpected)
        guard case let .success(raw) = codec.parse(writes(fx)[0]) else { return XCTFail() }
        XCTAssertEqual(raw.payload, [0], "only the cancel goes out")
    }

    func testABoardNotInPairingModeGetsNoPairFrame() {
        for state: UInt8 in [0, 1, 2] {
            let f = flow(); let fx = f.begin(info: info(state), now: 0)
            XCTAssertTrue(writes(fx).isEmpty); XCTAssertEqual(f.phase, .failed(.notInPairingMode))
        }
        let f = flow(); _ = f.begin(info: info(3), now: 0)
        XCTAssertEqual(f.phase, .failed(.boardStopped))
    }

    func testAStoreThatFailsStopsThePairingWithACancel() {
        let store = InMemorySecretStore(); store.failSaves = true
        let f = flow(store); _ = f.begin(info: info(4), now: 0); _ = f.writeDidFinish(.success, now: 1)
        let (r, fx) = f.submitCode("4207", now: 2)
        XCTAssertEqual(r, .storeFailed)
        guard case let .success(raw) = codec.parse(writes(fx)[0]) else { return XCTFail() }
        XCTAssertEqual(raw.payload, [0], "a cancel, never a pair_confirm with the code")
        XCTAssertEqual(phases(f.writeDidFinish(.success, now: 3)), [.failed(.secretNotStored)])
    }

    func testLinkLostBeforeTheConfirmCommitsNothing() {
        let store = InMemorySecretStore(); let f = flow(store)
        _ = f.begin(info: info(4), now: 0); _ = f.writeDidFinish(.success, now: 1)
        XCTAssertEqual(phases(f.linkDidDisconnect(now: 2)), [.failed(.linkLost)])
        XCTAssertNil(store.secret)
    }

    func testLinkLostDuringTheConfirmKeepsTheSecretBecauseTheBoardMayHaveCommitted() {
        let store = InMemorySecretStore(); let f = flow(store)
        _ = f.begin(info: info(4), now: 0); _ = f.writeDidFinish(.success, now: 1)
        _ = f.submitCode("4207", now: 2)
        XCTAssertEqual(phases(f.writeDidFinish(.failed, now: 3)), [.failed(.outcomeUnknown)])
        XCTAssertEqual(store.secret, secretBytes)
        let g = flow(InMemorySecretStore()); _ = g.begin(info: info(4), now: 0); _ = g.writeDidFinish(.success, now: 1); _ = g.submitCode("4207", now: 2)
        XCTAssertEqual(phases(g.linkDidDisconnect(now: 3)), [.failed(.outcomeUnknown)])
    }

    func testAnAllZeroSecretIsNeverSent() {
        let f = flow(random: [[UInt8](repeating: 0, count: 32), secretBytes])
        XCTAssertEqual(writes(f.begin(info: info(4), now: 0)).count, 1)
        let g = flow(random: [[UInt8](repeating: 0, count: 32), [UInt8](repeating: 0, count: 32)])
        XCTAssertTrue(writes(g.begin(info: info(4), now: 0)).isEmpty); XCTAssertEqual(g.phase, .failed(.noRandomness))
        let k = flow(random: [nil]); _ = k.begin(info: info(4), now: 0); XCTAssertEqual(k.phase, .failed(.noRandomness))
    }

    func testSecurityErrorsMeanTheLinkIsNotEncrypted() {
        let f = flow(); _ = f.begin(info: info(4), now: 0)
        XCTAssertEqual(phases(f.writeDidFinish(.attError(0x05), now: 1)), [.failed(.notBonded(0x05))])
    }

    func testPairFramesAreKeyedByTheCandidateAndConfirmFollowsAtCounterOne() {
        let f = flow(); let b = f.begin(info: info(4), now: 0)
        XCTAssertTrue(codec.verifies(writes(b)[0], key: secretBytes))
        _ = f.writeDidFinish(.success, now: 1)
        let (_, fx) = f.submitCode("1234", now: 2)
        XCTAssertTrue(codec.verifies(writes(fx)[0], key: secretBytes))
        XCTAssertEqual(f.producedCounters, [0, 1])
    }
}
