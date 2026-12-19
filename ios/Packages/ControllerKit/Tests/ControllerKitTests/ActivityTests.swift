import XCTest
@testable import GuideCore
@testable import GateKit
@testable import ControllerKit

final class ActivityTests: XCTestCase {
    func snap(_ phase: DrivePhase, confirmation: ConfirmationDisplay? = nil, step: String = "Tap text \"Wallpaper\"") -> DriveSnapshot {
        var s = DriveSnapshot(); s.phase = phase; s.mode = .drive; s.step = 3; s.stepText = step; s.confirmation = confirmation; return s
    }
    func display(_ ch: Set<ConfirmationChannel>, model: Bool = false) -> ConfirmationDisplay {
        ConfirmationDisplay(description: "Type 5 characters into text \"Search\"", reasons: ["x"], code: "97", channels: ch, modelWritten: model, preview: "hello", deadlineMs: 1)
    }

    func testIdleHasNoActivityAndEveryOtherPhaseHasOne() {
        XCTAssertNil(DriveActivityContent.make(snap(.idle)))
        let phases: [DrivePhase] = [.thinking, .working, .awaitingConfirmation, .paused("touch"), .done, .stopped(.boardButton), .blocked, .error("boom")]
        for p in phases { XCTAssertNotNil(DriveActivityContent.make(snap(p)), "\(p)") }
        XCTAssertEqual(DriveActivityContent.make(snap(.stopped(.boardButton)))?.detail, "the board's stop button was pressed")
        XCTAssertTrue(DriveActivityContent.make(snap(.done))!.isFinal)
        XCTAssertFalse(DriveActivityContent.make(snap(.working))!.isFinal)
    }

    func testAConfirmationShowsTheNumberAndHowToAnswerAndNothingElseCanAllow() {
        let st = DriveActivityContent.make(snap(.awaitingConfirmation, confirmation: display([.spokenNumber, .boardButton], model: true)))!
        XCTAssertEqual(st.status, .confirming)
        XCTAssertEqual(st.code, "97")
        XCTAssertTrue(st.howToAnswer.hasPrefix("Say the number"), st.howToAnswer)
        XCTAssertTrue(st.howToAnswer.contains("board's button"))
        XCTAssertFalse(st.howToAnswer.contains("touch"), "no touch channel is offered")
        XCTAssertTrue(st.detail.contains("written by the model"))
        XCTAssertFalse(st.detail.contains("97") || st.howToAnswer.contains("97"), "the number is in `code` only")
    }

    func testAPayConfirmationShowsNoNumberAndSaysOnlyTheBoardButtonAllowsIt() {
        let st = DriveActivityContent.make(snap(.awaitingConfirmation, confirmation: display([.boardButton])))!
        XCTAssertEqual(st.code, "")
        XCTAssertTrue(st.headline.contains("Board button only"))
        XCTAssertTrue(st.howToAnswer.contains("Press the button on the board once"))
    }

    func testTheTouchChannelIsNamedOnlyWhenItIsOffered() {
        let st = DriveActivityContent.make(snap(.awaitingConfirmation, confirmation: display([.spokenNumber, .boardButton, .touch])))!
        XCTAssertTrue(st.howToAnswer.contains("touch Allow in Updraft"))
    }

    func testTheStateStaysUnderTheActivityLimitWhateverIsInIt() throws {
        let long = String(repeating: "word ", count: 2_000)
        for p in [DrivePhase.awaitingConfirmation, .working, .error(long), .paused(long)] {
            var s = snap(p, confirmation: ConfirmationDisplay(description: long, reasons: [long], code: "12", channels: [.spokenNumber], modelWritten: true, preview: long, deadlineMs: 0), step: long)
            s.task = long
            let st = DriveActivityContent.make(s)!
            XCTAssertLessThan(DriveActivityContent.encodedSize(st), DriveActivityContent.maxEncodedBytes, "\(p)")
        }
    }

    func testTheStateRoundTripsAsActivityKitNeedsIt() throws {
        let st = DriveActivityContent.make(snap(.awaitingConfirmation, confirmation: display([.spokenNumber])))!
        let back = try JSONDecoder().decode(DriveActivityState.self, from: JSONEncoder().encode(st))
        XCTAssertEqual(back, st)
        XCTAssertEqual(back.hashValue, st.hashValue)
    }
}
