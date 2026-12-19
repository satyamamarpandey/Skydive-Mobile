import GuideCore
import XCTest
@testable import Updraft

final class SmokeTests: XCTestCase {
    func testAppGroupAndKeychainGroupComeFromTheInfoPlist() {
        XCTAssertTrue(SharedIdentity.appGroup.hasPrefix("group."))
        XCTAssertTrue(SharedIdentity.appGroup.hasSuffix(".guide"))
        XCTAssertFalse(SharedIdentity.keychainGroup.isEmpty)
    }

    func testGuideCoreIsLinked() {
        XCTAssertEqual(Prompts.languageRule("en"), "")
        XCTAssertTrue(NullHands().capabilities.isEmpty)
    }
}
