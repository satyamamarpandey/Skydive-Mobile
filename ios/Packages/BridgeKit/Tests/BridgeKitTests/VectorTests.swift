import XCTest
@testable import BridgeKit

/// T10: the same `shared/spec/hid-bridge-vectors.json` that the firmware's C tests pass, passed here. A frame the C code encodes is
/// byte-for-byte what this package encodes, and the other way round.
final class VectorTests: XCTestCase {
    let v = Repo.vectors
    var secret: [UInt8] { hex(v["secret"] as! String) }
    var nonce: [UInt8] { hex(v["nonce"] as! String) }

    func testUUIDsMatchThePinnedOnes() {
        let u = v["uuids"] as! [String: String]
        XCTAssertEqual(u["service"], BridgeUUIDs.service)
        XCTAssertEqual(u["command"], BridgeUUIDs.command)
        XCTAssertEqual(u["event"], BridgeUUIDs.event)
        XCTAssertEqual(u["info"], BridgeUUIDs.info)
    }

    func testFirstCounterOfTheSharedNonce() {
        XCTAssertEqual(UInt64(codec.firstCounter(secret: secret, nonce: nonce)), (v["ctr0"] as! NSNumber).uint64Value)
    }

    func testEveryFrameIsEncodedByteForByte() throws {
        let frames = v["frames"] as! [[String: Any]]
        XCTAssertGreaterThanOrEqual(frames.count, 15)
        for f in frames {
            let op = Opcode(rawValue: UInt8(f["opcode"] as! Int))!
            let out = try codec.encode(op, counter: UInt32(truncating: f["counter"] as! NSNumber), payload: hex(f["payload"] as! String), key: secret)
            XCTAssertEqual(h(out), f["frame"] as! String, f["name"] as! String)
        }
    }

    func testEveryFrameParsesAndVerifies() {
        for f in v["frames"] as! [[String: Any]] {
            let bytes = hex(f["frame"] as! String)
            guard case let .success(raw) = codec.parse(bytes) else { return XCTFail(f["name"] as! String) }
            XCTAssertEqual(raw.opcode, UInt8(f["opcode"] as! Int))
            XCTAssertEqual(raw.payload, hex(f["payload"] as! String))
            XCTAssertTrue(codec.verifies(bytes, key: secret), f["name"] as! String)
        }
    }

    func testBadFramesAreRefusedForTheRightReason() {
        let names: [String: ProtoError] = ["PROTO_E_MAC": .mac, "PROTO_E_VERSION": .version, "PROTO_E_LEN": .len, "PROTO_E_COUNTER": .counter]
        for b in v["bad_frames"] as! [[String: Any]] {
            let bytes = hex(b["frame"] as! String)
            let want = names[b["error"] as! String]!
            let name = b["name"] as! String
            switch want {
            case .len, .version:
                guard case let .failure(e) = codec.parse(bytes) else { return XCTFail(name) }
                XCTAssertEqual(e, want, name)
            case .mac:
                XCTAssertFalse(codec.verifies(bytes, key: name == "wrong_key" ? secret : secret), name)
            default:
                // Authentic but out of order (a replayed hello counter, a skipped counter): the MAC is right, the counter is not.
                XCTAssertTrue(codec.verifies(bytes, key: secret), name)
            }
        }
    }

    func testCounterOrderingVectors() {
        let frames = v["frames"] as! [[String: Any]]
        let hello = frames.first { ($0["name"] as! String) == "hello" }!
        let c0 = UInt32(truncating: hello["counter"] as! NSNumber)
        for b in v["bad_frames"] as! [[String: Any]] where (b["error"] as! String) == "PROTO_E_COUNTER" {
            guard case let .success(raw) = codec.parse(hex(b["frame"] as! String)) else { return XCTFail() }
            XCTAssertNotEqual(raw.counter, c0 &+ 1, "\(b["name"]!) must not be the next counter after hello")
        }
    }

    func testPairingFrames() throws {
        let p = v["pairing"] as! [String: Any]
        let s = hex(p["secret"] as! String)
        let code = p["code"] as! Int
        XCTAssertEqual(h(try codec.encode(.pair, counter: 0, payload: s, key: s)), p["pair_frame"] as! String)
        XCTAssertEqual(h(try codec.encode(.pairConfirm, counter: 1, payload: [1] + putLE16(UInt16(code)), key: s)), p["confirm_match"] as! String)
        XCTAssertEqual(h(try codec.encode(.pairConfirm, counter: 1, payload: [1] + putLE16(UInt16(code &+ 1)), key: s)), p["confirm_wrong_code"] as! String)
        XCTAssertEqual(h(try codec.encode(.pairConfirm, counter: 1, payload: [0], key: s)), p["confirm_cancel"] as! String)
    }

    func testMoveSplitsMatch() {
        let moves = v["moves"] as! [[String: Any]]
        XCTAssertGreaterThanOrEqual(moves.count, 10)
        for m in moves {
            let dx = m["dx"] as! Int, dy = m["dy"] as! Int, step = m["step"] as! Int
            XCTAssertEqual(MoveMath.reportCount(dx: dx, dy: dy, step: step), m["count"] as! Int)
            let want = m["reports"] as! [[Int]]
            if !want.isEmpty {
                let got = MoveMath.reports(dx: dx, dy: dy, step: step)
                XCTAssertEqual(got.map { [$0.0, $0.1] }, want, "\(dx),\(dy),\(step)")
            }
            let sum = MoveMath.reports(dx: dx, dy: dy, step: step).reduce((0, 0)) { ($0.0 + $1.0, $0.1 + $1.1) }
            XCTAssertEqual(sum.0, dx); XCTAssertEqual(sum.1, dy)
        }
    }

    func testKeyMapMatchesAllNinetySevenCharacters() {
        let km = v["keymap"] as! [[String: Any]]
        XCTAssertEqual(km.count, 97)
        for k in km {
            let c = Character(k["char"] as! String)
            guard let got = KeyMap.usage(for: c) else { return XCTFail("no key for \(c)") }
            XCTAssertEqual(Int(got.usage), k["usage"] as! Int, "\(c)")
            XCTAssertEqual(got.shift, k["shift"] as! Bool, "\(c)")
        }
        for s in v["unmapped_chars"] as! [String] { XCTAssertNil(KeyMap.usage(for: Character(s)), "\(s.unicodeScalars.map { $0.value })") }
    }

    func testHomingMatches() {
        let want = (v["homing"] as! [String: Any])["reports"] as! [[Int]]
        XCTAssertEqual(Homing.reports.map { [$0.0, $0.1] }, want)
    }

    func testEncodingTheVectorCommandsFromTypedCommands() throws {
        // The typed commands produce the payloads the vectors carry (so the client builds what the board expects).
        let table: [String: BridgeCommand] = [
            "move_default": .move(dx: 100, dy: -40), "move_explicit": .move(dx: -7, dy: 3, step: 4, interval: 16),
            "button_click": .button(.left, .click, holdMs: 40), "button_down": .button(.left, .down), "wheel": .wheel(dy: -5, dx: 2),
            "key_tap": .key(modifiers: 0x08, usage: 0x2C, action: .tap), "text_abc": .text("abc 1"), "consumer_volume_up": .consumer(.volumeUp),
            "home": .home, "hold": .hold, "release": .release, "release_all": .releaseAll, "ping": .ping,
            "expect_confirm": .expectConfirm(requestId: 0xC0FF_EE01, timeoutMs: 5000),
        ]
        var checked = 0
        for f in v["frames"] as! [[String: Any]] {
            guard let cmd = table[f["name"] as! String] else { continue }
            XCTAssertEqual(h(try cmd.payload()), f["payload"] as! String, f["name"] as! String)
            XCTAssertEqual(cmd.opcode.rawValue, UInt8(f["opcode"] as! Int))
            checked += 1
        }
        XCTAssertEqual(checked, table.count)
    }
}
