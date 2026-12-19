import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// Scroll and drag (9.3): "button-down move, or wheel reports; verified by frame change".
final class GestureTests: XCTestCase {
    func rig() async throws -> Rig { Rig(cfg: SimConfig(), items: sampleItems(), calibration: try await Cal.forOracle()) }
    func wheels(_ r: Rig) -> [(Int, Int)] { r.board.sent.compactMap { if case let .wheel(dy, dx) = $0 { return (dy, dx) } else { return nil } } }

    func testScrollDownIsANegativeWheelAndScrollUpIsPositive() async throws {
        let r = try await rig()
        let down = await r.run("scroll 100 200 0 200")
        XCTAssertEqual(down, .done)
        XCTAssertEqual(wheels(r).map { $0.0 }, [-5], "200 px at 40 px a notch, content moving up the screen")
        let up = await r.run("scroll 100 200 0 -80")
        XCTAssertEqual(up, .done)
        XCTAssertEqual(wheels(r).map { $0.0 }, [-5, 2])
    }

    func testTheWheelIsSentWithThePointerAtTheRequestedPoint() async throws {
        let r = try await rig()
        _ = await r.run("scroll 150 300 0 80")
        let at = r.phone.pointerNow
        XCTAssertLessThanOrEqual(at.distance(to: PixelPoint(x: 150, y: 300)), 13)
        guard let firstWheel = r.board.sent.firstIndex(where: { if case .wheel = $0 { return true } else { return false } }) else { return XCTFail() }
        XCTAssertTrue(r.board.sent[..<firstWheel].contains { if case .move = $0 { return true } else { return false } })
    }

    func testALongScrollIsCutIntoWheelCommandsOfAtMostThirtyNotches() async throws {
        let r = try await rig()
        let result = await r.run("scroll 100 200 0 2000")
        XCTAssertEqual(result, .done)
        let w = wheels(r).map { $0.0 }
        XCTAssertEqual(w, [-30, -20])
        XCTAssertTrue(w.allSatisfy { abs($0) <= BridgeProtocol.maxWheel })
    }

    func testAScrollThatChangesNothingIsReportedAsNoEffect() async throws {
        let r = try await rig()
        r.phone.ignoreWheel = true   // the end of the content
        let result = await r.run("scroll 100 200 0 200")
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.contains("did not change"), why)
    }

    func testAHorizontalScrollUsesThePanField() async throws {
        let r = try await rig()
        _ = await r.run("scroll 100 200 120 0")
        XCTAssertEqual(wheels(r).first?.1, 3)
        XCTAssertEqual(wheels(r).first?.0, 0)
        let notchSmall = r.hands.gestures.notches(forPixels: 5, sign: -1)
        XCTAssertEqual(notchSmall, -1, "any scroll is at least one notch")
        XCTAssertEqual(r.hands.gestures.notches(forPixels: 0, sign: -1), 0)
    }

    func testADragPressesMovesAndReleases() async throws {
        let r = try await rig()
        let result = await r.run("drag 40 70 150 300")
        XCTAssertEqual(result, .done)
        let buttons = r.board.sent.compactMap { c -> ButtonAction? in if case let .button(_, a, _) = c { return a } else { return nil } }
        XCTAssertEqual(buttons, [.down, .up])
        XCTAssertLessThanOrEqual(r.phone.downAt!.distance(to: PixelPoint(x: 40, y: 70)), 7)
        XCTAssertLessThanOrEqual(r.phone.upAt!.distance(to: PixelPoint(x: 150, y: 300)), 11)
        XCTAssertFalse(r.phone.buttonDown)
    }

    func testAFailureWhileTheButtonIsDownReleasesEverything() async throws {
        let r = try await rig()
        r.board.onSend = { [unowned r] n, c in if case .button(_, .down, _) = c { r.board.refuseAt[n + 1] = .busy } }
        let result = await r.run("drag 40 70 150 300")
        guard case .failed = result else { return XCTFail("\(result)") }
        XCTAssertGreaterThanOrEqual(r.board.releaseAllCount, 1)
        XCTAssertFalse(r.board.sent.contains { if case .button(_, .up, _) = $0 { return true } else { return false } }, "no 'up' after a refusal: the release is release_all")
    }

    func testAConfirmationThatStartsDuringADragReleasesTheButton() async throws {
        let r = try await rig()
        r.board.onSend = { [unowned r] _, c in if case .button(_, .down, _) = c { r.confirmation.set(true) } }
        let result = await r.run("drag 40 70 150 300")
        XCTAssertEqual(result, .failed(ControllerFailure.confirmationPending.message))
        XCTAssertGreaterThanOrEqual(r.board.releaseAllCount, 1)
    }

    func testNoButtonGoesDownWhenTheTextAtTheStartChanged() async throws {
        let items = sampleItems()
        let r = try await rig()
        var changed = items; changed[0].text = "Delete everything"
        r.phone.schedule(.setItems(changed), at: r.clock.now + 150)
        let result = await r.run("drag 40 70 150 300")
        guard case .failed = result else { return XCTFail("\(result)") }
        XCTAssertFalse(r.board.sent.contains { if case .button = $0 { return true } else { return false } })
    }

    func testADragWhoseScreenDoesNotChangeIsReportedAsNoEffect() async throws {
        let r = try await rig()
        let result = await r.run("drag 40 70 50 75")   // too short to move anything in the simulation
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.contains("did not change"), why)
    }

    func testFrameDiffSeesAScreenChangeAndIgnoresThePointer() async throws {
        var cfg = SimConfig(); cfg.dropProb = 0
        let phone = SimPhone(cfg: cfg, items: sampleItems())
        let a = phone.frame(2)
        phone.play(.move(dx: 40, dy: 40))
        let b = phone.frame(6)
        XCTAssertFalse(FrameDiff.changed(a, b), "the pointer moved, the screen did not")
        phone.schedule(.scroll(60), at: 0)
        phone.play(.wheel(dy: -1))
        let c = phone.frame(10)
        XCTAssertTrue(FrameDiff.changed(a, c))
        XCTAssertEqual(FrameDiff.changedFraction(a.luma, LumaFrame(width: 1, height: 1, pixels: [0])), 1)
    }
}
