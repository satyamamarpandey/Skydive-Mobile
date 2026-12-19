import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// The typing ladder (9.3) and the pasteboard rules (H5).
final class TypingTests: XCTestCase {
    let paste = HidProfile(pasteboardVerified: true)
    func rig(profile: HidProfile = .default, twoBoards: Bool = false, items: [SimText]? = nil) async throws -> Rig {
        Rig(cfg: SimConfig(), items: items ?? sampleItems(), calibration: try await Cal.forOracle(), profile: profile, twoBoards: twoBoards)
    }

    // MARK: rung 1

    func testUnshiftedTextIsTypedAsKeyReportsAndNeverTouchesThePasteboard() async throws {
        let r = try await rig(profile: paste)
        await expectRun(r, "type \"hello world 123\"")
        XCTAssertEqual(r.board.sent, [.text("hello world 123")])
        XCTAssertEqual(r.phone.typed, "hello world 123")
        XCTAssertTrue(r.pasteboard.writes.isEmpty)
    }

    func testLongTextGoesInCommandsOfAtMostSixtyFourCharacters() async throws {
        let r = try await rig()
        let text = String(repeating: "abc ", count: 40)   // 160 characters
        await expectRun(r, "type \"\(text)\"")
        let sent = r.board.sent.compactMap { c -> String? in if case let .text(s) = c { return s } else { return nil } }
        XCTAssertEqual(sent.map(\.count), [64, 64, 32])
        XCTAssertEqual(sent.joined(), text)
    }

    func testTypingStopsAtTheFailingChunk() async throws {
        let r = try await rig()
        r.board.refuseAt[2] = .hold
        let result = await r.run("type \"\(String(repeating: "a", count: 150))\"")
        XCTAssertEqual(result, .failed(ControllerFailure.held.message))
        XCTAssertEqual(r.board.sent.count, 2, "the first chunk, and the refused second one; no third")
    }

    func testATypeWithAnElementTapsItFirst() async throws {
        let r = try await rig()
        let e = Element(id: 1, role: "text", name: "Bluetooth", x: 20, y: 110, w: 80, h: 20)
        let result = await r.run("type #1 \"hi\"", elements: [e])
        XCTAssertEqual(result, .done)
        XCTAssertEqual(r.phone.clicks.count, 1)
        XCTAssertEqual(r.board.sent.last, .text("hi"))
        guard let clickIndex = r.board.sent.firstIndex(where: { if case .button = $0 { return true } else { return false } }) else { return XCTFail() }
        XCTAssertLessThan(clickIndex, r.board.sent.count - 1, "the field is tapped before the text is typed")
    }

    // MARK: the ladder

    func testTheRouteForEachRung() {
        let kb = BoardProfile.composite
        let unverified = HidProfile.default
        XCTAssertEqual(TypingLadder.route(for: "hello 1", profile: unverified, keyboardBoard: kb), .keys)
        XCTAssertEqual(TypingLadder.route(for: "Hello", profile: unverified, keyboardBoard: kb), .user, "Shift is stripped on a composite device; nothing verified")
        XCTAssertEqual(TypingLadder.route(for: "Hello", profile: paste, keyboardBoard: kb), .pasteboard)
        XCTAssertEqual(TypingLadder.route(for: "héllo", profile: paste, keyboardBoard: kb), .pasteboard, "no key for é")
        XCTAssertEqual(TypingLadder.route(for: "Hello", profile: paste, keyboardBoard: kb, pasteboardAvailable: false), .user)
        let shiftOK = HidProfile(shiftVerified: true, pasteboardVerified: true)
        XCTAssertEqual(TypingLadder.route(for: "Hello!", profile: shiftOK, keyboardBoard: .bleKeyboardOnly), .keysWithShift, "rung 3 replaces rung 2")
        XCTAssertEqual(TypingLadder.route(for: "Hello!", profile: shiftOK, keyboardBoard: .keyboardOnly), .keysWithShift)
        XCTAssertEqual(TypingLadder.route(for: "Hello!", profile: shiftOK, keyboardBoard: .composite), .pasteboard, "a composite device never types Shift")
        XCTAssertEqual(TypingLadder.route(for: "Hello!", profile: shiftOK, keyboardBoard: .bleHid), .pasteboard)
        XCTAssertEqual(TypingLadder.route(for: "héllo", profile: shiftOK, keyboardBoard: .bleKeyboardOnly), .pasteboard, "é has no key even on a keyboard-only profile")
        XCTAssertEqual(TypingLadder.route(for: "x", profile: paste, keyboardBoard: .pointerOnly), .user, "no keyboard at all")
        XCTAssertEqual(TypingLadder.route(for: "x", profile: paste, keyboardBoard: nil), .user)
        XCTAssertEqual(TypingLadder.route(for: "", profile: paste, keyboardBoard: kb), .user)
    }

    func testANewlineOrATabIsNeverTypedAsAKey() {
        XCTAssertFalse(TypingLadder.allKeys("a\nb", allowShift: true))
        XCTAssertFalse(TypingLadder.allKeys("a\tb", allowShift: true))
        XCTAssertTrue(TypingLadder.allKeys("a-b=c;d'e,f.g/h`i[j]k\\l 0123456789", allowShift: false))
        XCTAssertFalse(TypingLadder.allKeys("A", allowShift: false))
        XCTAssertTrue(TypingLadder.allKeys("A_+{}|:\"<>?~!@#$%^&*()", allowShift: true))
        XCTAssertEqual(TypingLadder.route(for: "line one\nline two", profile: paste, keyboardBoard: .composite), .pasteboard)
    }

    func testTextThatNeedsShiftAndHasNoVerifiedRouteAsksThePersonToTypeIt() async throws {
        let r = try await rig()
        let result = await r.run("type \"Hello World\"")
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.hasPrefix("needs you:"), why)
        XCTAssertTrue(r.board.sent.isEmpty)
        XCTAssertTrue(r.pasteboard.writes.isEmpty)
    }

    // MARK: rung 2, the pasteboard (H5)

    func testClearedTextIsPastedFromALocalOnlyItemThatExpiresAndIsThenCleared() async throws {
        let r = try await rig(profile: paste)
        r.clearance.grant(text: "Hello, World!", nowMs: r.clock.now)
        await expectRun(r, "type \"Hello, World!\"")
        XCTAssertEqual(r.pasteboard.writes, [PasteboardItem(text: "Hello, World!")])
        XCTAssertTrue(r.pasteboard.writes[0].localOnly)
        XCTAssertEqual(r.pasteboard.writes[0].expiresAfterSeconds, 10)
        XCTAssertEqual(r.board.sent, [.key(modifiers: 0x08, usage: 0x19, action: .tap)], "Cmd-V and nothing else")
        XCTAssertNil(r.pasteboard.current, "cleared after the paste")
        XCTAssertGreaterThanOrEqual(r.pasteboard.clears, 1)
        XCTAssertTrue(r.phone.model(at: r.clock.now).field.contains("Hello, World!"))
    }

    func testTextTheUserDidNotClearNeverReachesThePasteboard() async throws {
        let r = try await rig(profile: paste)
        let result = await r.run("type \"Hello, World!\"")
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.hasPrefix("needs you:"), why)
        XCTAssertTrue(r.pasteboard.writes.isEmpty)
        XCTAssertTrue(r.board.sent.isEmpty)
        r.clearance.grant(text: "Another text", nowMs: r.clock.now)
        let other = await r.run("type \"Hello, World!\"")
        guard case .failed = other else { return XCTFail("a clearance is for one text only") }
        XCTAssertTrue(r.pasteboard.writes.isEmpty)
    }

    func testAClearanceIsGoodForOnePasteOnly() async throws {
        let r = try await rig(profile: paste)
        r.clearance.grant(text: "Hello, World!", nowMs: r.clock.now)
        await expectRun(r, "type \"Hello, World!\"")
        let again = await r.run("type \"Hello, World!\"")
        guard case .failed = again else { return XCTFail("\(again)") }
        XCTAssertEqual(r.pasteboard.writes.count, 1)
    }

    func testAClearanceExpires() {
        let c = PasteClearance()
        c.grant(text: "x", nowMs: 1_000)
        XCTAssertEqual(c.count, 1)
        XCTAssertFalse(c.consume(text: "x", nowMs: 1_000 + PasteClearance.ttlMs + 1))
        c.grant(text: "y", nowMs: 5)
        XCTAssertTrue(c.consume(text: "y", nowMs: 6))
        XCTAssertFalse(c.consume(text: "y", nowMs: 7))
        c.grant(text: "z", nowMs: 5); c.revokeAll()
        XCTAssertEqual(c.count, 0)
    }

    func testThePasteboardIsClearedWhenThePasteFails() async throws {
        for failure in ["refused", "dropped", "confirmation", "stop"] {
            let r = try await rig(profile: paste)
            r.clearance.grant(text: "Hello, World!", nowMs: r.clock.now)
            switch failure {
            case "refused": r.board.refuseAt[1] = .busy
            case "dropped": r.board.dropAt[1] = .linkLost
            case "confirmation": r.board.onSend = { [unowned r] _, _ in r.confirmation.set(true) }; r.board.settleOverride[1] = .interrupted(.confirmationPending)
            default: r.board.onSend = { [unowned r] _, _ in r.hands.stop() }
            }
            let result = await r.run("type \"Hello, World!\"")
            guard case .failed = result else { return XCTFail("\(failure): \(result)") }
            XCTAssertNil(r.pasteboard.current, failure)
            XCTAssertGreaterThanOrEqual(r.pasteboard.clears, 1, failure)
        }
    }

    func testNothingIsWrittenWhileAConfirmationIsPendingOrTheBoardHolds() async throws {
        for status in [PortStatus.hold, .confirmationPending, .stopped] {
            let r = try await rig(profile: paste)
            r.clearance.grant(text: "Hello, World!", nowMs: r.clock.now)
            r.board.status = status
            _ = await r.run("type \"Hello, World!\"")
            XCTAssertTrue(r.pasteboard.writes.isEmpty, "\(status)")
        }
        let r = try await rig(profile: paste)
        r.clearance.grant(text: "Hello, World!", nowMs: r.clock.now)
        r.confirmation.set(true)
        _ = await r.run("type \"Hello, World!\"")
        XCTAssertTrue(r.pasteboard.writes.isEmpty)
    }

    func testWhenTheSystemWillNotLetTheAppWriteThePasteboardThePersonIsAsked() async throws {
        let r = try await rig(profile: paste)
        r.pasteboard.allowWrite = false
        r.clearance.grant(text: "Hello, World!", nowMs: r.clock.now)
        let result = await r.run("type \"Hello, World!\"")
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.contains("did not let Updraft write the pasteboard"), why)
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testAPasteThatChangesNothingOnTheScreenIsReported() async throws {
        let r = try await rig(profile: paste)
        r.phone.pasteWorks = false
        r.clearance.grant(text: "Hello, World!", nowMs: r.clock.now)
        let result = await r.run("type \"Hello, World!\"")
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.contains("changed nothing"), why)
        XCTAssertNil(r.pasteboard.current)
    }

    func testThePasteboardItemIsAlwaysLocalOnlyAndExpiresInTenSeconds() {
        let i = PasteboardItem(text: "secret")
        XCTAssertTrue(i.localOnly)
        XCTAssertEqual(i.expiresAfterSeconds, 10)
        XCTAssertEqual(PasteboardItem.expirySeconds, 10)
    }

    // MARK: H5: never on a blocked screen

    func testNoTypingAndNoPasteboardOnAScreenWithAPasswordOrPaymentMarker() async throws {
        for marker in ["Enter your password", "Enter passcode", "Card Number", "Security Code", "Apple Pay"] {
            var items = sampleItems(); items.append(SimText(text: marker, rect: PixelRect(x: 10, y: 330, w: 150, h: 20)))
            let r = try await rig(profile: HidProfile(pasteboardVerified: true), items: items)
            r.clearance.grant(text: "Hello, World!", nowMs: r.clock.now)
            for line in ["type \"hello\"", "type \"Hello, World!\""] {
                let result = await r.run(line)
                guard case .failed(let why) = result else { return XCTFail("\(marker): \(result)") }
                XCTAssertTrue(why.contains("blocked"), why)
            }
            XCTAssertTrue(r.board.sent.isEmpty, marker)
            XCTAssertTrue(r.pasteboard.writes.isEmpty, marker)
        }
    }

    func testTypingStopsWhenABlockedScreenAppearsBetweenChunks() async throws {
        let r = try await rig()
        var items = sampleItems(); items.append(SimText(text: "Enter your password", rect: PixelRect(x: 10, y: 330, w: 150, h: 20)))
        r.board.onSend = { [unowned r] n, _ in if n == 1 { r.phone.schedule(.setItems(items), at: r.clock.now - 400) } }
        let result = await r.run("type \"\(String(repeating: "a", count: 150))\"")
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.contains("blocked"), why)
        XCTAssertEqual(r.board.sent.count, 1)
    }

    // MARK: rung 3, a keyboard-only profile

    func testShiftedTextIsTypedByAKeyboardOnlyBoardThatTheOwnerVerified() async throws {
        let r = try await rig(profile: HidProfile(shiftVerified: true), twoBoards: true)
        r.keyboardBoard!.allowShift = true
        await expectRun(r, "type \"Hello, World!\"")
        XCTAssertEqual(r.keyboardBoard!.sent, [.text("Hello, World!")])
        XCTAssertTrue(r.board.sent.isEmpty, "the pointer board types nothing")
        XCTAssertTrue(r.pasteboard.writes.isEmpty, "rung 2 is not used")
    }

    func testAKeyboardBoardBuiltWithoutAllowShiftRefusesAndTheLadderMovesOn() async throws {
        let r = try await rig(profile: HidProfile(shiftVerified: true, pasteboardVerified: true), twoBoards: true)
        r.keyboardBoard!.allowShift = false
        r.clearance.grant(text: "Hello, World!", nowMs: r.clock.now)
        await expectRun(r, "type \"Hello, World!\"")
        XCTAssertTrue(r.phone.typed.isEmpty, "nothing was half-typed")
        XCTAssertEqual(r.pasteboard.writes.count, 1, "rung 2 took over")
        XCTAssertEqual(r.keyboardBoard!.sent, [.key(modifiers: 0x08, usage: 0x19, action: .tap)])

        let r2 = try await rig(profile: HidProfile(shiftVerified: true), twoBoards: true)
        r2.keyboardBoard!.allowShift = false
        let result = await r2.run("type \"Hello, World!\"")
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.hasPrefix("needs you:"), why)
        XCTAssertTrue(r2.phone.typed.isEmpty)
    }

    func testUnshiftedTextStillGoesToTheKeyboardBoardWhenThereAreTwo() async throws {
        let r = try await rig(twoBoards: true)
        await expectRun(r, "type \"hello\"")
        XCTAssertEqual(r.keyboardBoard!.sent, [.text("hello")])
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testTheProfileIsCodableForTheSettingsScreen() throws {
        let p = HidProfile(shiftVerified: true, pasteboardVerified: false, homeKey: .consumerHome)
        let d = try JSONEncoder().encode(p)
        XCTAssertEqual(try JSONDecoder().decode(HidProfile.self, from: d), p)
        XCTAssertFalse(HidProfile.default.shiftVerified)
        XCTAssertFalse(HidProfile.default.pasteboardVerified)
    }
}
