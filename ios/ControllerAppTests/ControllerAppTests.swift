import ControllerKit
import XCTest

/// The controller app's own configuration (phase I14), checked in the built bundle. Not compiled locally; verified only by the macOS workflow.
final class ControllerAppTests: XCTestCase {
    func info(_ k: String) -> Any? { Bundle.main.object(forInfoDictionaryKey: k) }

    func testTheBluetoothPurposeStringAndBackgroundModesAreHere() {
        XCTAssertTrue((info("NSBluetoothAlwaysUsageDescription") as? String ?? "").contains("Updraft board"))
        let modes = info("UIBackgroundModes") as? [String] ?? []
        XCTAssertEqual(Set(modes), ["audio", "bluetooth-central"])
    }

    func testTheControllerHasItsOwnAppGroup() {
        XCTAssertTrue((info("UpdraftAppGroup") as? String ?? "").hasSuffix(".controller"))
    }

    func testTheActivityStateRoundTrips() throws {
        let s = DriveActivityState(status: .confirming, headline: "Allow this?", code: "42")
        XCTAssertEqual(try JSONDecoder().decode(DriveActivityState.self, from: JSONEncoder().encode(s)), s)
    }
}
