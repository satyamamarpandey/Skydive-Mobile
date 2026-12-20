import XCTest
@testable import BridgeKit

final class SelectionTests: XCTestCase {
    let a = "11111111-2222-3333-4444-5555555555AA"
    let b = "66666666-7777-8888-9999-0000000003F2"
    let c = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"

    func make(remembered: String? = nil) -> (BoardSelection, InMemoryIdentityStore) {
        let s = InMemoryIdentityStore(id: remembered)
        return (BoardSelection(store: s), s)
    }

    func testMultipleCandidatesNeverAutoConnect() {
        let (sel, _) = make()
        sel.beginPairingScan(nowMs: 0)
        XCTAssertEqual(sel.discovered(id: a, name: "Updraft", rssi: -50, nowMs: 100), .collect)
        XCTAssertEqual(sel.discovered(id: b, name: "Updraft", rssi: -60, nowMs: 200), .collect)
        XCTAssertEqual(sel.candidates.count, 2)
        XCTAssertNil(sel.autoPick)
        XCTAssertNil(sel.connectTarget)
        XCTAssertEqual(sel.mode, .scanning)
    }

    func testSingleCandidateIsStillNotAutoPicked() {
        let (sel, _) = make()
        sel.beginPairingScan(nowMs: 0)
        sel.discovered(id: a, name: "Updraft", rssi: -50, nowMs: 100)
        XCTAssertNil(sel.autoPick)
        XCTAssertNil(sel.connectTarget)
    }

    func testOnlyTheTappedCandidateIsConnected() {
        let (sel, store) = make()
        sel.beginPairingScan(nowMs: 0)
        sel.discovered(id: a, name: "Updraft", rssi: -50, nowMs: 10)
        sel.discovered(id: b, name: "Updraft", rssi: -60, nowMs: 20)
        XCTAssertTrue(sel.select(id: b))
        XCTAssertEqual(sel.connectTarget, b)
        XCTAssertEqual(sel.discovered(id: a, name: "Updraft", rssi: -40, nowMs: 30), .ignore)
        XCTAssertEqual(sel.discovered(id: b, name: "Updraft", rssi: -60, nowMs: 30), .connect)
        XCTAssertNil(store.id, "nothing is remembered before the secret is saved")
    }

    func testCannotSelectAPeripheralThatWasNotListed() {
        let (sel, _) = make()
        sel.beginPairingScan(nowMs: 0)
        sel.discovered(id: a, name: nil, rssi: -50, nowMs: 10)
        XCTAssertFalse(sel.select(id: c))
        XCTAssertNil(sel.connectTarget)
    }

    func testCandidatesAfterTheWindowAreIgnored() {
        let (sel, _) = make()
        sel.beginPairingScan(nowMs: 1_000)
        XCTAssertTrue(sel.isScanWindowOpen(nowMs: 5_999))
        XCTAssertFalse(sel.isScanWindowOpen(nowMs: 6_000))
        XCTAssertEqual(sel.discovered(id: a, name: nil, rssi: -50, nowMs: 6_000), .ignore)
        XCTAssertTrue(sel.candidates.isEmpty)
    }

    func testDuplicateAdvertisementsUpdateOneRowAndSortStrongestFirst() {
        let (sel, _) = make()
        sel.beginPairingScan(nowMs: 0)
        sel.discovered(id: a, name: "X", rssi: -80, nowMs: 1)
        sel.discovered(id: b, name: "X", rssi: -60, nowMs: 2)
        sel.discovered(id: a.lowercased(), name: "X", rssi: -40, nowMs: 3)
        XCTAssertEqual(sel.candidates.map(\.id), [BoardSelection.normalize(a), BoardSelection.normalize(b)])
        XCTAssertEqual(sel.candidates[0].rssi, -40)
    }

    func testCommitRemembersTheSelectedPeripheralOnly() {
        let (sel, store) = make()
        sel.beginPairingScan(nowMs: 0)
        sel.discovered(id: a, name: nil, rssi: -50, nowMs: 1)
        sel.discovered(id: b, name: nil, rssi: -50, nowMs: 1)
        sel.select(id: a)
        XCTAssertTrue(sel.commitPairing())
        XCTAssertEqual(store.id, a)
        XCTAssertEqual(sel.mode, .remembered)
    }

    func testCommitWithoutASelectionDoesNothing() {
        let (sel, store) = make()
        sel.beginPairingScan(nowMs: 0)
        sel.discovered(id: a, name: nil, rssi: -50, nowMs: 1)
        XCTAssertFalse(sel.commitPairing())
        XCTAssertNil(store.id)
    }

    func testRememberedIdentityConnectsOnlyThatPeripheral() {
        let (sel, _) = make(remembered: a)
        sel.beginNormalConnect()
        XCTAssertEqual(sel.connectTarget, a)
        XCTAssertEqual(sel.discovered(id: a.lowercased(), name: nil, rssi: -90, nowMs: 0), .connect)
        XCTAssertEqual(sel.discovered(id: b, name: "Updraft", rssi: -30, nowMs: 0), .ignore)
    }

    func testUnknownPeripheralAfterPairingIsIgnoredAndNeverListed() {
        let (sel, _) = make()
        sel.beginPairingScan(nowMs: 0)
        sel.discovered(id: a, name: nil, rssi: -50, nowMs: 1)
        sel.select(id: a); sel.commitPairing()
        XCTAssertEqual(sel.discovered(id: c, name: "Updraft", rssi: -20, nowMs: 2), .ignore)
        XCTAssertTrue(sel.candidates.isEmpty)
        XCTAssertEqual(sel.connectTarget, a)
    }

    func testNoIdentityMeansNoTargetOutsidePairing() {
        let (sel, _) = make()
        sel.beginNormalConnect()
        XCTAssertNil(sel.connectTarget)
        XCTAssertEqual(sel.discovered(id: a, name: nil, rssi: -50, nowMs: 0), .ignore)
    }

    func testForgettingTheBoardClearsTheIdentity() {
        let (sel, store) = make(remembered: a)
        sel.beginNormalConnect()
        sel.forget()
        XCTAssertNil(store.id)
        XCTAssertNil(sel.rememberedID)
        XCTAssertNil(sel.connectTarget)
        sel.beginNormalConnect()
        XCTAssertEqual(sel.discovered(id: a, name: nil, rssi: -50, nowMs: 0), .ignore)
    }

    func testStartingANewPairingForgetsTheOldIdentity() {
        let (sel, store) = make(remembered: a)
        sel.beginPairingScan(nowMs: 0)
        XCTAssertNil(store.id)
        XCTAssertEqual(sel.discovered(id: a, name: nil, rssi: -50, nowMs: 1), .collect, "the old board is just a candidate now")
    }

    func testAbandonedPairingRemembersNothing() {
        let (sel, store) = make()
        sel.beginPairingScan(nowMs: 0)
        sel.discovered(id: a, name: nil, rssi: -50, nowMs: 1)
        sel.select(id: a)
        sel.abandonPairing()
        XCTAssertNil(store.id)
        XCTAssertNil(sel.connectTarget)
    }

    func testLinkStatesDriveTheCommit() {
        let (sel, store) = make()
        sel.beginPairingScan(nowMs: 0)
        sel.discovered(id: a, name: nil, rssi: -50, nowMs: 1)
        sel.select(id: a)
        sel.handle(linkState: .pairing(.awaitingCode), secretIsSaved: { false })
        XCTAssertNil(store.id)
        sel.handle(linkState: .pairing(.confirming), secretIsSaved: { true })
        XCTAssertEqual(store.id, a)
    }

    func testFailedPairingKeepsIdentityOnlyWhenTheSecretWasKept() {
        for kept in [false, true] {
            let (sel, store) = make()
            sel.beginPairingScan(nowMs: 0)
            sel.discovered(id: a, name: nil, rssi: -50, nowMs: 1)
            sel.select(id: a)
            sel.handle(linkState: .pairing(.failed(.cancelled)), secretIsSaved: { kept })
            XCTAssertEqual(store.id, kept ? a : nil)
        }
    }

    func testFailedSaveDoesNotClaimAnIdentity() {
        let (sel, store) = make()
        store.failSaves = true
        sel.beginPairingScan(nowMs: 0)
        sel.discovered(id: a, name: nil, rssi: -50, nowMs: 1)
        sel.select(id: a)
        XCTAssertFalse(sel.commitPairing())
        XCTAssertNil(store.id)
    }

    func testLabelsShowNameSignalAndLastFourHex() {
        XCTAssertEqual(BoardCandidate(id: b, name: "Updraft Bridge", rssi: -50).shortID, "03F2")
        XCTAssertEqual(BoardCandidate(id: b, name: "Updraft Bridge", rssi: -50).label, "Updraft Bridge, strong signal, ID 03F2")
        XCTAssertEqual(BoardCandidate(id: a, name: nil, rssi: -90).label, "Unnamed board, weak signal, ID 55AA")
        XCTAssertEqual(BoardSelection.displayName("A\nB\u{7}C"), "ABC")
        XCTAssertEqual(BoardSelection.displayName(String(repeating: "x", count: 100)).count, 24)
    }

    func testSignalBuckets() {
        XCTAssertEqual(SignalBucket(rssi: -40), .strong)
        XCTAssertEqual(SignalBucket(rssi: -55), .strong)
        XCTAssertEqual(SignalBucket(rssi: -56), .good)
        XCTAssertEqual(SignalBucket(rssi: -71), .fair)
        XCTAssertEqual(SignalBucket(rssi: -86), .weak)
        XCTAssertEqual(SignalBucket(rssi: 127), .weak)
    }

    func testMalformedIdentifiersAndLegacyAdoption() {
        let (sel, store) = make()
        sel.beginPairingScan(nowMs: 0)
        XCTAssertEqual(sel.discovered(id: "not-a-uuid", name: nil, rssi: -50, nowMs: 1), .ignore)
        sel.adoptLegacy(id: "garbage")
        XCTAssertNil(store.id)
        sel.adoptLegacy(id: a)
        XCTAssertEqual(store.id, a)
        sel.adoptLegacy(id: b)
        XCTAssertEqual(store.id, a, "an existing identity is never replaced")
    }

    func testCandidateListIsBounded() {
        let (sel, _) = make()
        sel.beginPairingScan(nowMs: 0)
        for i in 0..<20 { sel.discovered(id: String(format: "00000000-0000-0000-0000-%012d", i), name: nil, rssi: -50, nowMs: 1) }
        XCTAssertEqual(sel.candidates.count, BoardSelection.maxCandidates)
    }
}
