import ControllerKit
import UIKit
import XCTest

/// The device side of the controller's Hands (phase I13), compiled into this test bundle from `ios/Controller/Hands`. The Hands themselves,
/// the typing ladder and every rule about the pasteboard are tested on Linux in ControllerKit. Not compiled locally; verified only by the
/// macOS workflow.
final class ControllerHandsTests: XCTestCase {
    override func setUp() { UIPasteboard.general.items = [] }
    override func tearDown() { UIPasteboard.general.items = [] }

    func testTheWriterPutsTheTextOnThePasteboardAndClearThenRemovesIt() {
        let writer = UIPasteboardWriter()
        XCTAssertTrue(writer.write(PasteboardItem(text: "Hello, World!")))
        XCTAssertTrue(UIPasteboard.general.hasStrings)
        writer.clear()
        XCTAssertFalse(UIPasteboard.general.hasStrings)
    }

    func testClearLeavesWhatThePersonCopiedAfterTheWrite() {
        let writer = UIPasteboardWriter()
        XCTAssertTrue(writer.write(PasteboardItem(text: "ours")))
        UIPasteboard.general.string = "theirs"
        writer.clear()
        XCTAssertTrue(UIPasteboard.general.hasStrings, "a copy made after our write is the person's")
    }

    func testClearWithoutAWriteDoesNothing() {
        UIPasteboard.general.string = "theirs"
        UIPasteboardWriter().clear()
        XCTAssertTrue(UIPasteboard.general.hasStrings)
    }

    func testThePasteboardItemIsLocalOnlyWithATenSecondExpiry() {
        let item = PasteboardItem(text: "x")
        XCTAssertTrue(item.localOnly)
        XCTAssertEqual(item.expiresAfterSeconds, 10)
    }

    func testTheDefaultProfileVerifiesNothing() {
        XCTAssertFalse(HidProfile.default.shiftVerified)
        XCTAssertFalse(HidProfile.default.pasteboardVerified)
    }
}
