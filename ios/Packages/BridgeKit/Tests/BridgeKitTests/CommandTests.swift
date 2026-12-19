import XCTest
@testable import BridgeKit

final class CommandTests: XCTestCase {
    func testMoveRulesOfSection42() throws {
        XCTAssertEqual(try BridgeCommand.move(dx: 3750, dy: 0).payload().count, 6)               // longest default move: 3,750 counts, 3,000 ms
        XCTAssertThrowsError(try BridgeCommand.move(dx: 3751, dy: 0).payload())                  // 376 reports x 8 ms > 3,000 ms
        XCTAssertThrowsError(try BridgeCommand.move(dx: 0, dy: 0).payload())
        XCTAssertThrowsError(try BridgeCommand.move(dx: 3000, dy: 1500).payload())               // |dx|+|dy| over 4,000
        XCTAssertThrowsError(try BridgeCommand.move(dx: 10, dy: 0, step: 128).payload())
        XCTAssertThrowsError(try BridgeCommand.move(dx: 10, dy: 0, interval: 51).payload())
        XCTAssertThrowsError(try BridgeCommand.move(dx: 40_000, dy: 0, step: 127).payload())     // not a 16-bit count
        XCTAssertNoThrow(try BridgeCommand.move(dx: 4000, dy: 0, step: 127).payload())           // 32 reports
        XCTAssertEqual(MoveMath.durationMs(dx: 100, dy: 0, step: 0, interval: 0), 80)
    }

    func testButtonRules() throws {
        XCTAssertEqual(try BridgeCommand.button(.right, .click, holdMs: 2000).payload(), [2, 3, 0xD0, 0x07])
        XCTAssertThrowsError(try BridgeCommand.button(.left, .click, holdMs: 2001).payload())
        XCTAssertThrowsError(try BridgeCommand.button(.left, .down, holdMs: 5).payload()) { XCTAssertEqual($0 as? CommandError, .payload("hold_ms applies to click only")) }
    }

    func testWheelKeyConsumerAndConfirmRules() throws {
        XCTAssertEqual(try BridgeCommand.wheel(dy: -30, dx: 0).payload(), [0xE2, 0])
        XCTAssertThrowsError(try BridgeCommand.wheel(dy: 31).payload())
        XCTAssertThrowsError(try BridgeCommand.wheel(dy: 0, dx: 0).payload())
        XCTAssertThrowsError(try BridgeCommand.key(usage: 0x03, action: .tap).payload())
        XCTAssertThrowsError(try BridgeCommand.key(usage: 0x74, action: .tap).payload())
        XCTAssertNoThrow(try BridgeCommand.key(usage: 0xE7, action: .down).payload())
        XCTAssertThrowsError(try BridgeCommand.key(modifiers: 0x02, usage: 0x04, action: .tap).payload()) { XCTAssertEqual($0 as? CommandError, .shiftNotAllowed(nil)) }
        XCTAssertNoThrow(try BridgeCommand.key(modifiers: 0x02, usage: 0x04, action: .tap).payload(allowShift: true))
        for u in KeyMap.consumerUsages { XCTAssertNotNil(ConsumerUsage(rawValue: u)) }
        XCTAssertEqual(KeyMap.consumerUsages.count, 8)
        XCTAssertThrowsError(try BridgeCommand.expectConfirm(requestId: 1, timeoutMs: 0).payload())
        XCTAssertThrowsError(try BridgeCommand.expectConfirm(requestId: 1, timeoutMs: 24_001).payload())
        XCTAssertEqual(try BridgeCommand.expectConfirm(requestId: 0x01020304, timeoutMs: 24_000).payload(), [4, 3, 2, 1, 0xC0, 0x5D])
    }

    func testTextRules() throws {
        XCTAssertEqual(try BridgeCommand.text("open mail\n").payload(), Array("open mail\n".utf8))
        XCTAssertThrowsError(try BridgeCommand.text("").payload())
        XCTAssertThrowsError(try BridgeCommand.text(String(repeating: "a", count: 65)).payload()) { XCTAssertEqual($0 as? CommandError, .lengthOfText) }
        XCTAssertNoThrow(try BridgeCommand.text(String(repeating: "a", count: 64)).payload())
        XCTAssertThrowsError(try BridgeCommand.text("caf\u{e9}").payload()) { XCTAssertEqual($0 as? CommandError, .unmappedCharacter("\u{e9}")) }
        XCTAssertThrowsError(try BridgeCommand.text("\r\n").payload())
        XCTAssertThrowsError(try BridgeCommand.text("Hello").payload()) { XCTAssertEqual($0 as? CommandError, .shiftNotAllowed("H")) }   // Shift is off until the typing test says otherwise
        XCTAssertNoThrow(try BridgeCommand.text("Hello!").payload(allowShift: true))
    }

    func testEveryCommandHasItsOpcodeAndMotionFlags() {
        XCTAssertEqual(BridgeCommand.home.opcode, .home)
        XCTAssertTrue(BridgeCommand.home.isMotion && BridgeCommand.home.needsMouse)
        XCTAssertTrue(BridgeCommand.text("a").needsKeyboard && !BridgeCommand.text("a").needsMouse)
        XCTAssertFalse(BridgeCommand.hold.isMotion); XCTAssertTrue(BridgeCommand.hold.isUrgent && BridgeCommand.releaseAll.isUrgent)
        XCTAssertFalse(BridgeCommand.release.isUrgent)
    }

    func testInfoAndEventParsing() throws {
        let info = try BoardInfo(parsing: [1, 0, 3, 1, 3, 4, 1, 2, 3, 4, 5, 6, 7, 8])
        XCTAssertEqual(info.firmwareString, "0.3.1"); XCTAssertEqual(info.profile, .bleHid); XCTAssertEqual(info.state, .pairing)
        XCTAssertEqual(info.buildHashHex, "0102030405060708")
        XCTAssertThrowsError(try BoardInfo(parsing: [2] + [UInt8](repeating: 0, count: 13))) { XCTAssertEqual($0 as? BoardInfo.ParseError, .unsupportedVersion(2)) }
        XCTAssertThrowsError(try BoardInfo(parsing: [1, 2, 3]))
        let unknown = try BoardInfo(parsing: [1, 0, 0, 0, 9, 0, 0, 0, 0, 0, 0, 0, 0, 0])
        XCTAssertNil(unknown.profile); XCTAssertEqual(unknown.profileNumber, 9)   // no usable output, never a guess
        XCTAssertEqual(BoardEvent(parsing: [1, 3, 1, 0, 0, 0xC0]), .confirm(requestId: 0xC000_0001))
        XCTAssertEqual(BoardEvent(parsing: [1, 6] + [UInt8](repeating: 7, count: 16)), .nonce([UInt8](repeating: 7, count: 16)))
        XCTAssertNil(BoardEvent(parsing: [1, 6, 1, 2]))        // a short nonce is not an event
        XCTAssertNil(BoardEvent(parsing: [2, 2]))              // unknown version
        XCTAssertNil(BoardEvent(parsing: [1, 0x55]))           // unknown event
        XCTAssertEqual(BoardEvent(parsing: [1, 5, 19]), .error(.timeout))
    }

    func testErrorCodesAndAttMapping() {
        XCTAssertEqual(ProtoError.allCases.count, 19)
        XCTAssertEqual(ProtoError.mac.attCode, 0x84)
        XCTAssertEqual(ProtoError(attCode: 0x84), .mac)
        XCTAssertNil(ProtoError(attCode: 0x05)); XCTAssertNil(ProtoError(attCode: 0x08)); XCTAssertNil(ProtoError(attCode: 0x0F))
        XCTAssertNil(ProtoError(attCode: 0x80)); XCTAssertNil(ProtoError(attCode: 0x80 + 20))
        let strikes: Set<ProtoError> = [.len, .version, .noSecret, .mac, .counter, .nonce, .notArmed, .pairing]
        for e in ProtoError.allCases { XCTAssertEqual(e.isStrike, strikes.contains(e), "\(e)") }
    }
}
