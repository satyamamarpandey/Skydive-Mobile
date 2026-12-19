import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// The confirmation (spec 6.4, 9.4, A5, H6): the unspoken number, the board's button, a finger.
final class ConfirmationTests: XCTestCase {
    func broker(_ codes: [Int] = [47, 62, 83, 51], clock: SimClock = SimClock()) -> (ConfirmationBroker, SimClock) {
        (ConfirmationBroker(clock: clock, codes: FixedCodes(codes)), clock)
    }
    func req(_ ch: Set<ConfirmationChannel> = [.spokenNumber, .boardButton]) -> ConfirmationRequest { ConfirmationRequest(description: "Tap text \"Send\"", reasons: ["every action asks first on iPhone"], channels: ch) }

    func testOpeningMakesTheConfirmationPendingAndClosingClearsIt() {
        let (b, _) = broker()
        XCTAssertFalse(b.isPending)
        let p = b.open(req())
        XCTAssertNotNil(p)
        XCTAssertTrue(b.isPending)
        XCTAssertNil(b.open(req()), "one at a time")
        b.close()
        XCTAssertFalse(b.isPending)
    }

    func testTheNumberOnTheScreenAllows() async {
        let (b, _) = broker()
        b.open(req())
        b.heard("confirm 47", duringSpeech: false)
        let a = await b.wait()
        XCTAssertEqual(a, .allowed(.spokenNumber))
    }

    func testAWrongNumberDoesNotAllowAndThreeCancel() async {
        let (b, _) = broker()
        b.open(req())
        b.heard("confirm 12", duringSpeech: false)
        b.heard("confirm 13", duringSpeech: false)
        XCTAssertTrue(b.isPending)
        XCTAssertEqual(b.current?.wrongNumbers, 2)
        b.heard("14", duringSpeech: false)
        let a = await b.wait()
        XCTAssertEqual(a, .declined("three wrong numbers"))
    }

    func testWhatIsHeardWhileUpdraftSpeaksIsThrownAway() {
        let (b, _) = broker()
        b.open(req())
        b.heard("confirm 47", duringSpeech: true)
        XCTAssertTrue(b.isPending)
        XCTAssertEqual(b.current?.wrongNumbers, 0)
    }

    func testAPayConfirmationIsAnsweredOnlyByTheBoardButton() async {
        let (b, _) = broker()
        let p = b.open(req([.boardButton]))!
        b.heard("confirm 47", duringSpeech: false)
        b.touch(fromFinger: true, allow: true, heldMs: 200)
        XCTAssertTrue(b.isPending)
        XCTAssertEqual(b.current?.wrongNumbers, 0, "a number that cannot count is not a wrong number")
        XCTAssertTrue(p.display.boardButtonOnly)
        b.boardConfirmed(requestId: p.boardRequestId!)
        let a = await b.wait()
        XCTAssertEqual(a, .allowed(.boardButton))
    }

    func testTheBoardsConfirmCountsOnlyForTheRequestThisAppIssued() async {
        let (b, _) = broker()
        let p = b.open(req())!
        b.boardConfirmed(requestId: (p.boardRequestId ?? 0) &+ 1)
        XCTAssertTrue(b.isPending)
        b.boardConfirmed(requestId: p.boardRequestId!)
        let a = await b.wait()
        XCTAssertEqual(a, .allowed(.boardButton))
    }

    func testNobodyAnsweringIsATimeoutAndNeverAnAllow() async {
        let (b, c) = broker()
        b.open(req())
        c.advance(to: c.now + 23_999); b.tick()
        c.advance(to: c.now + 2); b.tick()
        let a = await b.wait()
        XCTAssertEqual(a, .timedOut)
    }

    func testTheBoardsOwnTimeoutAlsoEndsIt() async {
        let (b, _) = broker()
        b.open(req())
        b.boardTimedOut()
        let a = await b.wait()
        XCTAssertEqual(a, .timedOut)
    }

    func testATouchNeedsTheChannelAFingerTheArmDelayAndAHold() {
        let (b, c) = broker()
        b.open(req([.spokenNumber, .boardButton]))
        b.touch(fromFinger: true, allow: true, heldMs: 200)
        XCTAssertTrue(b.isPending, "the touch channel is not offered")
        b.close()
        b.open(req([.touch, .boardButton]))
        b.touch(fromFinger: true, allow: true, heldMs: 200)
        XCTAssertTrue(b.isPending, "inside the arm delay")
        c.advance(to: c.now + 800)
        b.touch(fromFinger: false, allow: true, heldMs: 200)
        XCTAssertTrue(b.isPending, "the pointer is not a finger")
        b.touch(fromFinger: true, allow: true, heldMs: 30)
        XCTAssertTrue(b.isPending, "too short")
        b.touch(fromFinger: true, allow: true, heldMs: 120)
        XCTAssertNotNil(b.current)
    }

    func testNoAndCancelDeclineAndAStopCancels() async {
        let (b, _) = broker()
        b.open(req()); b.heard("no", duringSpeech: false)
        let a = await b.wait(); XCTAssertEqual(a, .declined("you said no")); b.close()
        b.open(req()); b.heard("cancel that", duringSpeech: false)
        let a2 = await b.wait(); XCTAssertEqual(a2, .declined("you said no")); b.close()
        b.open(req()); b.cancel()
        let a3 = await b.wait(); XCTAssertEqual(a3, .cancelled)
    }

    func testAnAnswerGivenBeforeWaitIsStillDelivered() async {
        let (b, _) = broker()
        b.open(req())
        b.decline()
        b.heard("confirm 47", duringSpeech: false)   // too late: the first answer stands
        let a = await b.wait()
        XCTAssertEqual(a, .declined("you said no"))
    }

    func testEachConfirmationGetsADifferentTwoDigitNumber() {
        let b = ConfirmationBroker(clock: SimClock(), codes: RandomConfirmationCodes())
        var last: Int?
        for _ in 0..<200 {
            let p = b.open(req())!
            XCTAssertTrue((10...99).contains(p.code))
            XCTAssertNotEqual(p.code, last)
            last = p.code
            b.close()
        }
    }

    func testSpokenNumbersInEveryFormARecogniserMayGive() {
        XCTAssertEqual(SpokenNumber.numbers(in: "confirm 47"), [47])
        XCTAssertEqual(SpokenNumber.numbers(in: "confirm forty-seven"), [47])
        XCTAssertEqual(SpokenNumber.numbers(in: "forty seven"), [47])
        XCTAssertEqual(SpokenNumber.numbers(in: "four seven"), [47])
        XCTAssertEqual(SpokenNumber.numbers(in: "4 7"), [47])
        XCTAssertEqual(SpokenNumber.numbers(in: "٤٧"), [47])
        XCTAssertEqual(SpokenNumber.numbers(in: "nineteen"), [19])
        XCTAssertEqual(SpokenNumber.numbers(in: "yes please"), [])
    }

    func testTheNumberIsInTheDisplayAndNowhereElse() {
        let (b, _) = broker()
        let p = b.open(ConfirmationRequest(description: "Tap text \"Send\"", reasons: ["every action asks first on iPhone"], channels: [.spokenNumber]))!
        XCTAssertEqual(p.display.code, "47")
        XCTAssertFalse(p.display.description.contains("47"))
        XCTAssertFalse(p.display.reasons.joined().contains("47"))
    }

    func testTheOnChangeCallbackSeesOpenAndClose() {
        let (b, _) = broker()
        let seen = Seen()
        b.onChange = { seen.add($0 != nil) }
        b.open(req()); b.close()
        XCTAssertEqual(seen.values, [true, false])
    }

    final class Seen: @unchecked Sendable { var values: [Bool] = []; func add(_ v: Bool) { values.append(v) } }
}
