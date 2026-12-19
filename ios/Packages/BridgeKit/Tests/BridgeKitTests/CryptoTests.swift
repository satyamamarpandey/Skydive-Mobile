import XCTest
@testable import BridgeKit

final class CryptoTests: XCTestCase {
    func testSHA256FipsVectors() {
        XCTAssertEqual(h(SHA256Digest.hash([])), "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
        XCTAssertEqual(h(SHA256Digest.hash(Array("abc".utf8))), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        XCTAssertEqual(h(SHA256Digest.hash(Array("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".utf8))),
                       "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1")
    }

    func testSHA256PaddingBoundaries() {
        // Digests computed with Python's hashlib: the lengths on either side of the 55/56 and 63/64 byte padding edges.
        let want: [Int: String] = [
            55: "9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318",
            56: "b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a",
            63: "7d3e74a05d7db15bce4ad9ec0658ea98e3f06eeecf16b4c6fff2da457ddc2f34",
            64: "ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb",
            65: "635361c48bb9eab14198e76ea8ab7f1a41685d6ad62aa9146d301d4f17eb0ae0",
        ]
        for (n, d) in want { XCTAssertEqual(h(SHA256Digest.hash([UInt8](repeating: 0x61, count: n))), d, "\(n) bytes") }
    }

    func testSHA256MillionA() {
        XCTAssertEqual(h(SHA256Digest.hash([UInt8](repeating: 0x61, count: 1_000_000))), "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0")
    }

    /// RFC 4231 test cases 1 to 7 (the vectors file carries cases 1 to 5 and the long-key ones; all of them are checked).
    func testHMACRFC4231FromTheVectorsFile() {
        let cases = Repo.vectors["hmac_rfc4231"] as! [[String: Any]]
        XCTAssertGreaterThanOrEqual(cases.count, 7)
        for c in cases {
            let full = PureHMACSHA256().authenticate(key: hex(c["key"] as! String), message: hex(c["data"] as! String))
            let n = c["truncate"] as! Int
            XCTAssertEqual(h(Array(full.prefix(n))), c["mac"] as! String, c["name"] as! String)
        }
    }

    func testHMACKeyLongerThanABlockIsHashed() {
        // RFC 4231 test case 6: a 131-byte key.
        let key = [UInt8](repeating: 0xaa, count: 131)
        let msg = Array("Test Using Larger Than Block-Size Key - Hash Key First".utf8)
        XCTAssertEqual(h(PureHMACSHA256().authenticate(key: key, message: msg)), "60e431591ee0b67f0d8a26aacbf5b77f8e0bc6213728c5140546040f0ee37f54")
    }

    func testConstantTimeEqual() {
        XCTAssertTrue(constantTimeEqual([1, 2, 3], [1, 2, 3]))
        XCTAssertFalse(constantTimeEqual([1, 2, 3], [1, 2, 4]))
        XCTAssertFalse(constantTimeEqual([1, 2, 3], [1, 2]))
        XCTAssertTrue(constantTimeEqual([], []))
    }
}
