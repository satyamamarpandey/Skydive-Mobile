import BridgeKit
import CoreBluetooth
import CryptoKit
import XCTest

/// The app side of the HID bridge client (phase I12), compiled into this test bundle from `ios/Controller/Bridge`. Nothing here creates
/// a `CBCentralManager`: the host app has no Bluetooth purpose string yet (it gets one when the controller joins the app, phase I14),
/// and creating a central without one ends the process. The protocol, the session and the reconnect logic are tested on Linux in BridgeKit.
/// Not compiled locally; verified only by the macOS workflow.
final class BridgeControllerTests: XCTestCase {
    func testTheUUIDsAreTheOnesTheFirmwarePins() {
        XCTAssertEqual(CBUUID(string: BridgeUUIDs.service).uuidString.lowercased(), "377d6472-c6bf-4e23-b9e1-6000a77c16b9")
        XCTAssertEqual(CBUUID(string: BridgeUUIDs.command).uuidString.lowercased(), "2adf854c-d166-420f-891a-8a78d42270b9")
        XCTAssertEqual(CBUUID(string: BridgeUUIDs.event).uuidString.lowercased(), "9261b75f-85e4-4b67-88d8-49c741c988d9")
        XCTAssertEqual(CBUUID(string: BridgeUUIDs.info).uuidString.lowercased(), "d13941a0-eec3-41da-83b9-cac970067180")
    }

    /// CryptoKit and the package's own HMAC agree (the app uses CryptoKit; the Linux tests use the plain one).
    func testCryptoKitHMACMatchesThePureImplementation() {
        let key = [UInt8](0..<32)
        for n in [0, 1, 14, 55, 56, 64, 100, 180] {
            let msg = [UInt8](repeating: 0x5A, count: n)
            XCTAssertEqual(CryptoKitHMACSHA256().authenticate(key: key, message: msg), PureHMACSHA256().authenticate(key: key, message: msg), "\(n) bytes")
        }
        let long = [UInt8](repeating: 0xAA, count: 131)   // RFC 4231 case 6: a key longer than the block
        XCTAssertEqual(Hex.encode(CryptoKitHMACSHA256().authenticate(key: long, message: Array("Test Using Larger Than Block-Size Key - Hash Key First".utf8))),
                       "60e431591ee0b67f0d8a26aacbf5b77f8e0bc6213728c5140546040f0ee37f54")
    }

    func testEveryStateAndFailureHasASentence() {
        let states: [LinkState] = [.off, .needsPairing, .connecting, .settingUp, .ready, .stopped, .reconnecting(attempt: 2), .secretRejected, .boardInPairingMode,
                                   .unsupportedBoard(2), .linkTooNarrow(100), .unavailable(.bluetoothOff), .unavailable(.bluetoothUnauthorized), .pairing(.awaitingCode)]
        for s in states { XCTAssertGreaterThan(BridgeStatusText.text(for: s).count, 10, "\(s)") }
        let failures: [PairingFailure] = [.notInPairingMode, .boardStopped, .someoneElseFirst, .wrongCode, .codeEntryTimedOut, .cancelled, .linkLost, .outcomeUnknown,
                                          .notBonded(5), .refused(.payload), .secretNotStored, .noRandomness]
        for f in failures { XCTAssertGreaterThan(BridgeStatusText.text(for: f).count, 10, "\(f)") }
    }

    func testTheWordsTellTheUserWhatToDoWhenSomeoneElseWasFirstOrTheCodeWasWrong() {
        XCTAssertTrue(BridgeStatusText.text(for: PairingFailure.someoneElseFirst).contains("Hold the board's button"))
        XCTAssertTrue(BridgeStatusText.text(for: PairingFailure.someoneElseFirst).contains("Do not type"))
        XCTAssertTrue(BridgeStatusText.text(for: PairingFailure.wrongCode).contains("Hold its button"))
    }
}
