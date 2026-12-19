import XCTest
@testable import BridgeKit

final class CodecTests: XCTestCase {
    func testEncodeRefusesWhatTheBoardWouldCallBad() {
        XCTAssertThrowsError(try codec.encode(.ping, counter: 1, payload: [], key: [1, 2, 3])) { XCTAssertEqual($0 as? FrameBuildError, .badKeyLength(3)) }
        XCTAssertThrowsError(try codec.encode(.text, counter: 1, payload: [UInt8](repeating: 0, count: 167), key: testSecret)) { XCTAssertEqual($0 as? FrameBuildError, .payloadTooLong(167)) }
        XCTAssertThrowsError(try codec.encode(.ping, counter: 0xFFFF_FFFF, payload: [], key: testSecret)) { XCTAssertEqual($0 as? FrameBuildError, .reservedCounter) }
        XCTAssertNoThrow(try codec.encode(.ping, counter: 0xFFFF_FFFE, payload: [], key: testSecret))
    }

    func testLongestFrameIs180BytesAndRoundTrips() throws {
        let f = try codec.encode(.text, counter: 7, payload: [UInt8](repeating: 0x61, count: 166), key: testSecret)
        XCTAssertEqual(f.count, 180)
        XCTAssertTrue(codec.verifies(f, key: testSecret))
        guard case let .success(raw) = codec.parse(f) else { return XCTFail() }
        XCTAssertEqual(raw.payload.count, 166); XCTAssertEqual(raw.counter, 7)
    }

    func testEverySingleBitFlipBreaksTheMAC() throws {
        let f = try codec.encode(.move, counter: 123456, payload: [100, 0, 0xD8, 0xFF, 0, 0], key: testSecret)
        for byte in 0..<f.count {
            for bit in 0..<8 {
                var t = f; t[byte] ^= UInt8(1 << bit)
                XCTAssertFalse(codec.verifies(t, key: testSecret), "byte \(byte) bit \(bit)")
            }
        }
    }

    func testAnotherKeyNeverVerifies() throws {
        var other = testSecret; other[31] ^= 1
        let f = try codec.encode(.ping, counter: 9, payload: [], key: testSecret)
        XCTAssertFalse(codec.verifies(f, key: other))
    }

    func testParseBounds() {
        XCTAssertEqual(codec.parse([UInt8](repeating: 1, count: 13)), .failure(.len))
        XCTAssertEqual(codec.parse([UInt8](repeating: 1, count: 181)), .failure(.len))
        var f = [UInt8](repeating: 0, count: 14); f[0] = 2
        XCTAssertEqual(codec.parse(f), .failure(.version))
    }

    func testFirstCounterDependsOnTheSecretAndTheNonce() {
        let n = [UInt8](repeating: 1, count: 16)
        var n2 = n; n2[0] = 2
        XCTAssertNotEqual(codec.firstCounter(secret: testSecret, nonce: n), codec.firstCounter(secret: testSecret, nonce: n2))
        var s2 = testSecret; s2[0] ^= 1
        XCTAssertNotEqual(codec.firstCounter(secret: testSecret, nonce: n), codec.firstCounter(secret: s2, nonce: n))
    }
}
