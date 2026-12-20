import XCTest
import GuideCore
@testable import GateKit

/// Regression tests of the security review of the iPhone controller (I10 to I16), GateKit's part: what the blocked-screen rule reads, and
/// what the pointer tracker can say about a frame with more than one pointer-like shape.
final class SecurityReviewI16Tests: XCTestCase {
    private func box(_ text: String, _ x: Double, _ y: Double, w: Double = 60, h: Double = 8, confidence: Double = 1) -> OcrBox {
        OcrBox(text: text, rect: PixelRect(x: x, y: y, w: w, h: h), confidence: confidence)
    }

    /// The table for the model holds 120 rows. A page that draws more than that above a real sheet used to push the sheet's words out of
    /// `texts`, the only thing the blocked-screen rule reads: the controller then acted and typed on a passcode or payment sheet.
    func testACrowdedScreenCannotPushAPasscodeOrPaymentMarkerOutOfTheBlockedScreenCheck() {
        for marker in ["Enter Passcode", "Double Click to Pay", "“Maps” Would Like to Access Your Contacts"] {
            var boxes: [OcrBox] = []
            for i in 0..<150 { boxes.append(box("row \(i)", 10, 10 + Double(i) * 10)) }      // 150 lines of harmless text
            boxes.append(box(marker, 10, 1_540, w: 300))                                     // the real sheet, at the bottom
            let t = OcrLayout.build(boxes, frameWidth: 720, frameHeight: 1_560)
            XCTAssertTrue(t.truncated)
            XCTAssertEqual(t.rows.count, 120)
            XCTAssertFalse(t.rows.contains { $0.name == marker }, "the model's table is still capped")
            XCTAssertNotNil(SensitiveScreens.shared.blocked(ocrText: t.texts), "\(marker) must still block")
            XCTAssertFalse(OcrDeviceGate().frameMayBeSent(screenText: t.texts))
        }
    }

    func testAMarkerPastTheEightiethCharacterOfALineStillBlocks() {
        let filler = Array(repeating: "lorem", count: 16).joined(separator: " ")      // 95 characters
        let t = OcrLayout.build([box(filler + " enter your password", 10, 300, w: 700, h: 12)], frameWidth: 720, frameHeight: 1_560)
        XCTAssertEqual(t.rows.count, 1)
        XCTAssertFalse(t.rows[0].name.contains("password"), "the name is cut at 80 for the model")
        XCTAssertNotNil(SensitiveScreens.shared.blocked(ocrText: t.texts))
    }

    func testAMarkerTheRecogniserWasNotSureOfStillBlocksAndIsNotARow() {
        let t = OcrLayout.build([box("Notes", 10, 100), box("Double Click to Pay", 10, 1_500, w: 300, confidence: 0.2)], frameWidth: 720, frameHeight: 1_560)
        XCTAssertEqual(t.rows.map(\.name), ["Notes"])
        XCTAssertEqual(SensitiveScreens.shared.blocked(ocrText: t.texts)?.id, "face-id")
    }

    func testAnOrdinaryScreenHasNothingUnlistedAndIsNotBlocked() {
        let t = OcrLayout.build([box("Notes", 10, 100), box("Meeting ideas", 10, 140)], frameWidth: 720, frameHeight: 1_560)
        XCTAssertTrue(t.unlisted.isEmpty)
        XCTAssertEqual(t.texts, ["Notes", "Meeting ideas"])
        XCTAssertNil(SensitiveScreens.shared.blocked(ocrText: t.texts))
    }

    func testTheTrackerCountsThePointerLikeShapesNearAPlace() {
        let t = PointerTracker(template: PointerTemplate(radius: 3))
        let one = PointerFixtures.drawn(discs: [(20, 16)])
        XCTAssertEqual(t.candidates(one, around: PixelPoint(x: 20, y: 16)).count, 1)
        let two = PointerFixtures.drawn(discs: [(20, 16), (31, 16)])
        XCTAssertEqual(t.candidates(two, around: PixelPoint(x: 20, y: 16)).count, 2, "a drawing of a pointer next to the pointer")
        XCTAssertEqual(t.candidates(PointerFixtures.drawn(discs: []), around: PixelPoint(x: 20, y: 16)).count, 0)
        // the tracker itself would have followed either: that is why the click asks
        XCTAssertNotNil(t.update(two))
    }

    func testTheBeliefEndsWhenTheControllersOwnScreenIsShown() {
        let (reg, res) = DeclaredRegistry().declaring("Notes")
        guard case .added(let app) = res else { return XCTFail("declare") }
        _ = reg
        let b = FrontAppBelief()
        b.updraftOpened(app, atMs: 0)
        b.observe(FrameEvidence(table: OcrLayout.build([box("Notes", 10, 100)], frameWidth: 720, frameHeight: 1_560), atMs: 100))
        XCTAssertEqual(b.frontApp, .believed(app.id))
        b.ownAppShown()
        XCTAssertEqual(b.frontApp, .unknown)
        XCTAssertNil(b.opened)
    }
}
