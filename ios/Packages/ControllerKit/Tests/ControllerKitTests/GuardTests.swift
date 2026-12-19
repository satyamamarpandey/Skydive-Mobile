import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// A5, H6 and spec 9.4: nothing is sent while a confirmation is pending or the board is in HOLD; stop works mid-gesture.
final class GuardTests: XCTestCase {
    func rig(profile: HidProfile = .default, fastPath: AppFastPath? = nil) async throws -> Rig {
        Rig(cfg: SimConfig(), items: sampleItems(), calibration: try await Cal.forOracle(), profile: profile, fastPath: fastPath)
    }

    /// One of each acting verb.
    let lines = ["tap 60 70", "double 60 70", "long 60 70", "drag 40 70 150 300", "scroll 100 200 0 200", "type \"hello\"", "press enter", "press home", "open \"Notes\""]

    func testNothingIsSentWhileTheAppsOwnConfirmationIsPending() async throws {
        for line in lines {
            let r = try await rig()
            r.confirmation.set(true)
            let result = await r.run(line)
            XCTAssertEqual(result, .failed(ControllerFailure.confirmationPending.message), line)
            XCTAssertTrue(r.board.sent.isEmpty, line)
            XCTAssertEqual(r.board.releaseAllCount, 0, line)
        }
    }

    func testNothingIsSentWhileTheBoardIsInHoldOrWaitsForItsConfirmation() async throws {
        let states: [(PortStatus, ControllerFailure)] = [(.hold, .held), (.confirmationPending, .confirmationPending), (.stopped, .boardStopped), (.notReady, .linkLost)]
        for (status, expected) in states {
            for line in lines {
                let r = try await rig()
                r.board.status = status
                let result = await r.run(line)
                XCTAssertEqual(result, .failed(expected.message), "\(status) \(line)")
                XCTAssertTrue(r.board.sent.isEmpty, "\(status) \(line)")
            }
        }
    }

    func testAHoldOnTheKeyboardBoardAloneAlsoStopsEverything() async throws {
        let r = Rig(cfg: SimConfig(), items: sampleItems(), calibration: try await Cal.forOracle(), twoBoards: true)
        r.keyboardBoard!.status = .hold
        let result = await r.run("tap 60 70")
        XCTAssertEqual(result, .failed(ControllerFailure.held.message))
        XCTAssertTrue(r.board.sent.isEmpty && r.keyboardBoard!.sent.isEmpty)
    }

    func testAConfirmationThatStartsMidwayStopsTheActionAtOnce() async throws {
        let r = try await rig()
        r.board.onSend = { [unowned r] n, _ in if n == 1 { r.confirmation.set(true) } }
        let result = await r.run("tap 150 300")
        XCTAssertEqual(result, .failed(ControllerFailure.confirmationPending.message))
        XCTAssertEqual(r.board.sent.count, 1, "the first move was already on its way; nothing after it")
        XCTAssertTrue(r.phone.clicks.isEmpty)
    }

    func testAnActionRunsAgainOnceTheConfirmationIsAnswered() async throws {
        let r = try await rig()
        r.confirmation.set(true)
        _ = await r.run("tap 60 70")
        r.confirmation.set(false)
        let result = await r.run("tap 60 70")
        XCTAssertEqual(result, .done)
        XCTAssertEqual(r.phone.clicks.count, 1)
    }

    func testTheSafetyCommandsStillGetThroughWhileAConfirmationIsPending() async throws {
        let r = try await rig()
        r.confirmation.set(true)
        let sender = r.hands.sender
        for c in [BridgeCommand.releaseAll, .hold, .release] {
            XCTAssertNil(sender.blocker(for: c, scope: ActionScope()), "\(c)")
        }
        for c in [BridgeCommand.move(dx: 1, dy: 0), .button(.left, .click), .wheel(dy: 1), .key(usage: 4, action: .tap), .text("a"), .consumer(.home), .home] {
            XCTAssertEqual(sender.blocker(for: c, scope: ActionScope()), .confirmationPending, "\(c)")
        }
    }

    func testStopMidGestureCancelsTheActionReleasesTheBoardAndSendsNoClick() async throws {
        let r = try await rig()
        r.board.onSend = { [unowned r] n, _ in if n == 1 { r.hands.stop() } }
        let result = await r.run("tap 150 300")
        XCTAssertEqual(result, .failed(ControllerFailure.cancelled.message))
        XCTAssertGreaterThanOrEqual(r.board.releaseAllCount, 1)
        XCTAssertTrue(r.phone.clicks.isEmpty)
        XCTAssertEqual(r.board.sent.count, 1)
    }

    func testStopReleasesEveryBoardAndClearsThePasteboard() async throws {
        let r = Rig(cfg: SimConfig(), items: sampleItems(), calibration: try await Cal.forOracle(), twoBoards: true)
        r.hands.stop()
        XCTAssertEqual(r.board.releaseAllCount, 1)
        XCTAssertEqual(r.keyboardBoard!.releaseAllCount, 1)
        XCTAssertEqual(r.pasteboard.clears, 1)
    }

    func testTheHandsDoNotRefuseANewActionAfterAStop() async throws {
        let r = try await rig()
        r.hands.stop()
        let result = await r.run("tap 60 70")
        XCTAssertEqual(result, .done)
    }

    func testOnlyActingVerbsAreAccepted() async throws {
        let r = try await rig()
        for line in ["wait 100", "say \"hi\"", "point 10 10", "done", "note \"x\"", "box 1 1 10 10", "clear"] {
            let result = await r.run(line)
            XCTAssertEqual(result, .unsupported, line)
        }
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testASecondActionWhileOneRunsIsRefusedAsBusy() async throws {
        final class Reenter: AppFastPath, @unchecked Sendable {
            var hands: HidBridgeHands!
            var inner: ActionResult?
            func open(appNamed name: String) async -> Bool { inner = await hands.perform(gated("tap 60 70")); return true }
        }
        let fp = Reenter()
        let r = try await rig(fastPath: fp)
        fp.hands = r.hands
        let outer = await r.run("open \"Notes\"")
        XCTAssertEqual(outer, .done)
        XCTAssertEqual(fp.inner, .failed(ControllerFailure.busy.message))
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testNothingActsOnABlockedScreen() async throws {
        for text in ["Enter your passcode", "Apple Account", "Face ID", "Add Card", "Trust This Computer"] {
            var items = sampleItems(); items.append(SimText(text: text, rect: PixelRect(x: 10, y: 330, w: 150, h: 20)))
            let r = Rig(cfg: SimConfig(), items: items, calibration: try await Cal.forOracle())
            for line in ["tap 60 70", "press home", "type \"hello\"", "open \"Notes\""] {
                let result = await r.run(line)
                guard case .failed(let why) = result else { return XCTFail("\(text) \(line): \(result)") }
                XCTAssertTrue(why.contains("blocked"), why)
            }
            XCTAssertTrue(r.board.sent.isEmpty, text)
        }
    }

    func testCapabilitiesFollowTheBoardsProfile() async throws {
        let r = try await rig()
        let all: Set<HandCap> = [.tap, .scroll, .text, .keys, .global, .launch]
        XCTAssertEqual(r.hands.capabilities, all)
        r.board.boardProfile = .keyboardOnly
        XCTAssertEqual(r.hands.capabilities, [.text, .keys, .global, .launch])
        r.board.boardProfile = .pointerOnly
        XCTAssertEqual(r.hands.capabilities, [.tap, .scroll])
        r.board.boardProfile = nil
        XCTAssertTrue(r.hands.capabilities.isEmpty)
        let two = Rig(cfg: SimConfig(), items: [], calibration: try await Cal.forOracle(), twoBoards: true)
        XCTAssertEqual(two.hands.capabilities, all)
    }

    func testAPointerOnlyBoardCannotTypeAndAKeyboardOnlyBoardCannotTap() async throws {
        let r = try await rig()
        r.board.boardProfile = .pointerOnly
        let typed = await r.run("type \"hello\"")
        guard case .failed(let why) = typed else { return XCTFail() }
        XCTAssertTrue(why.contains("not supported"), why)
        r.board.boardProfile = .keyboardOnly
        let tap = await r.run("tap 60 70")
        guard case .failed(let why2) = tap else { return XCTFail() }
        XCTAssertTrue(why2.contains("not supported"), why2)
        XCTAssertTrue(r.board.sent.isEmpty)
    }
}
