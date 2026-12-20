import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// The click sequence of 9.5.
final class ClickTests: XCTestCase {
    func element(_ id: Int, _ t: SimText) -> Element { Element(id: id, role: "text", name: t.text, x: t.rect.x, y: t.rect.y, w: t.rect.w, h: t.rect.h) }

    func rig(_ cfg: SimConfig = SimConfig(), items: [SimText]? = nil, calibration: Calibration? = nil) async throws -> Rig {
        let cal: Calibration
        if let c = calibration { cal = c } else { cal = try await Cal.forOracle() }
        return Rig(cfg: cfg, items: items ?? sampleItems(), calibration: cal)
    }

    func testATapOnAnElementMovesThenClicksOnceInsideItsBox() async throws {
        let items = sampleItems()
        let r = try await rig(items: items)
        let t = items[1]   // "Bluetooth"
        let result = await r.run("tap #1", elements: [element(1, t)])
        XCTAssertEqual(result, .done)
        XCTAssertEqual(r.phone.clicks.count, 1)
        XCTAssertTrue(t.rect.contains(r.phone.clicks[0].at), "clicked at \(r.phone.clicks[0].at)")
        guard case .button(.left, .click, _)? = r.board.sent.last else { return XCTFail("the click is the last command: \(r.board.sent)") }
        XCTAssertFalse(r.observer.acted.isEmpty)
    }

    func testATapOnACoordinateClicksWithinTheTolerance() async throws {
        let r = try await rig()
        let result = await r.run("tap 60 70")
        XCTAssertEqual(result, .done)
        XCTAssertLessThanOrEqual(r.phone.clicks[0].at.distance(to: PixelPoint(x: 60, y: 70)), 7)
    }

    func testAFocusIsATapAndATapOnABareSpotWorksToo() async throws {
        let items = sampleItems()
        let r = try await rig(items: items)
        let f = await r.run("focus #2", elements: [Element(id: 2, role: "text", name: "Bluetooth", x: 20, y: 110, w: 80, h: 20)])
        XCTAssertEqual(f, .done)
        let bare = await r.run("tap 100 360")   // no text near it: judged by an empty text
        XCTAssertEqual(bare, .done)
        XCTAssertEqual(r.phone.clicks.count, 2)
    }

    func testNoMotionAtAllWhenTheScreenAlreadyDiffersFromWhatTheGateJudged() async throws {
        let r = try await rig()
        let wrong = Element(id: 1, role: "text", name: "Wi-Fi", x: 20, y: 110, w: 80, h: 20)   // the box now says "Bluetooth"
        let result = await r.run("tap #1", elements: [wrong])
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.contains("not the text the gate judged"), why)
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testNoClickWhenTheTextInTheBoxChangesWhileThePointerMoves() async throws {
        let items = sampleItems()
        let r = try await rig(items: items)
        var changed = items
        changed[3].text = "Delete All"
        // the screen changes 150 ms after the action starts, before the pointer has arrived and been checked
        r.phone.schedule(.setItems(changed), at: r.clock.now + 150)
        let result = await r.run("tap #1", elements: [element(1, items[3])])
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.contains("text under the target changed"), why)
        XCTAssertTrue(r.phone.clicks.isEmpty)
        XCTAssertFalse(r.board.sent.contains { if case .button = $0 { return true } else { return false } })
    }

    func testNoClickWhenABlockedScreenAppearsMeanwhile() async throws {
        let items = sampleItems()
        let r = try await rig(items: items)
        r.phone.schedule(.setItems(items + [SimText(text: "Enter your passcode", rect: PixelRect(x: 20, y: 300, w: 150, h: 20))]), at: r.clock.now + 150)
        let result = await r.run("tap #1", elements: [element(1, items[1])])
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.contains("blocked screen"), why)
        XCTAssertTrue(r.phone.clicks.isEmpty)
    }

    func testNoClickWhenTheTokenIsOlderThan1500Milliseconds() async throws {
        let items = sampleItems()
        let r = try await rig(items: items)
        r.board.onSend = { [unowned r] n, _ in if n == 1 { r.clock.now += 1_600 } }   // a slow link: the first move takes its time
        let result = await r.run("tap #1", elements: [element(1, items[3])])
        guard case .failed(let why) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(why.contains("token is too old"), why)
        XCTAssertTrue(r.phone.clicks.isEmpty)
    }

    func testNoClickWhenThePointerCannotBeBroughtIntoTheBox() async throws {
        let good = try await Cal.forOracle()
        var x = good.x, y = good.y
        x.pixels = x.pixels.map { $0 * 3 }; y.pixels = y.pixels.map { $0 * 3 }
        let bad = Calibration(key: good.key, x: x, y: y, measuredAtMs: 0, pointerRadius: good.pointerRadius)
        let items = sampleItems()
        let r = try await rig(items: items, calibration: bad)
        let result = await r.run("tap #1", elements: [element(1, items[4])])
        guard case .failed = result else { return XCTFail("\(result)") }
        XCTAssertTrue(r.phone.clicks.isEmpty)
        XCTAssertLessThanOrEqual(r.board.sent.count, 1 + 4 + 1)
    }

    func testTheClickIsSentOnlyAfterTheBoardFinishedTheLastMove() async throws {
        let r = try await rig(SimConfig(), items: sampleItems())
        _ = await r.run("tap 150 300")
        let lastMove = r.phone.segments.last!
        XCTAssertGreaterThan(r.phone.clicks[0].t, lastMove.t1)
        XCTAssertTrue(r.hands.planner.lastMove!.frame.seq > 0)
    }

    func testADoubleTapIsTwoClicksAndALongPressIsOneLongClick() async throws {
        let r = try await rig()
        let d = await r.run("double 60 70")
        XCTAssertEqual(d, .done)
        XCTAssertEqual(r.phone.clicks.count, 2)
        let l = await r.run("long 60 70")
        XCTAssertEqual(l, .done)
        XCTAssertEqual(r.phone.clicks.count, 3)
        XCTAssertEqual(r.phone.clicks[2].holdMs, 700)
        XCTAssertLessThanOrEqual(700, BridgeProtocol.maxHoldMs)
    }

    func testAClickWithAnAlreadyArrivedPointerSendsNoMove() async throws {
        let r = try await rig()
        _ = await r.run("tap 60 70")
        let before = r.board.sent.count
        _ = await r.run("tap 60 70")
        let after = r.board.sent.dropFirst(before)
        // Security review of I13: a pointer found on the target with no move could be a drawing of one, so the planner nudges it, watches it
        // follow, and brings it back. The old rule here ("at most a nudge and the click") was the hole.
        let moves = after.filter { if case .move = $0 { return true } else { return false } }.count
        XCTAssertGreaterThanOrEqual(moves, 2, "the nudge that shows the pointer follows, and the way back")
        XCTAssertLessThanOrEqual(moves, 4, "and no more than that and a correction or two")
        XCTAssertEqual(r.phone.clicks.count, 2)
    }

    func testOCRJitterNeverMakesAClickLandOutsideTheTarget() async throws {
        var wrong = 0, done = 0, aborted = 0
        let cal = try await Cal.forOracle()
        for seed in 1...60 {
            var cfg = SimConfig(); cfg.seed = UInt64(seed); cfg.render = false; cfg.ocrJitterPx = 2.5; cfg.dropProb = 0.2
            let (items, t) = randomScreen(seed: UInt64(seed), width: cfg.width, height: cfg.height, maxW: 100)
            let rig = Rig(cfg: cfg, items: items, calibration: cal)
            let result = await rig.run("tap #1", elements: [element(1, t)])
            if result == .done { done += 1 } else { aborted += 1 }
            for c in rig.phone.clicks where !t.rect.contains(c.at) { wrong += 1 }
        }
        XCTAssertEqual(wrong, 0, "no click outside the box in any of the \(done + aborted) runs")
        XCTAssertGreaterThanOrEqual(done, 54, "aborts are allowed, but rare (\(aborted))")
    }

    func testTargetResolverUsesTheNameWhenOnlyOneRowCarriesIt() async throws {
        let r = try await rig()
        let frame = r.phone.frame(3)
        var cmd = makeCommand("tap 1 1")
        cmd.args = CommandArgs(); cmd.args.name = "Battery"
        guard case .success(let t) = TargetResolver.resolve(cmd, on: frame) else { return XCTFail() }
        XCTAssertTrue(PixelRect(x: 10, y: 150, w: 100, h: 40).contains(t.aim))
        cmd.args.name = "Nothing"
        guard case .failure = TargetResolver.resolve(cmd, on: frame) else { return XCTFail() }
        cmd.args = CommandArgs()
        guard case .failure(.notSupported) = TargetResolver.resolve(cmd, on: frame) else { return XCTFail() }
        cmd.args.x = 500; cmd.args.y = 5
        guard case .failure(.notSupported) = TargetResolver.resolve(cmd, on: frame) else { return XCTFail("outside the screen") }
    }

    func testTheToleranceNeverExceedsHalfOfTheSmallerSide() {
        let small = PointerTarget(box: PixelRect(x: 0, y: 0, w: 30, h: 8), aim: PixelPoint(x: 15, y: 4), judgedText: "x")
        XCTAssertEqual(small.tolerance(6), 4)
        let tiny = PointerTarget(box: PixelRect(x: 0, y: 0, w: 2, h: 2), aim: PixelPoint(x: 1, y: 1), judgedText: "x")
        XCTAssertEqual(tiny.tolerance(6), 2)
        let big = PointerTarget(box: PixelRect(x: 0, y: 0, w: 200, h: 60), aim: PixelPoint(x: 100, y: 30), judgedText: "x")
        XCTAssertEqual(big.tolerance(6), 6)
    }

    func testNoClickOnAFrameThatIsOlderThanFiveHundredMillisecondsByTheTimeTheClickIsDue() async throws {
        let r = try await rig()
        await expectRun(r, "tap 60 70")
        XCTAssertEqual(r.phone.clicks.count, 1)
        (r.sensor as! OracleSensor).onRead = { [unowned r] in r.clock.now += 600 }
        let result = await r.run("tap 60 70")   // the pointer is already there: no move, but the planner took its time
        XCTAssertEqual(result, .failed(ControllerFailure.noFreshFrame.message))
        XCTAssertEqual(r.phone.clicks.count, 1)
    }

    func testTheTypingActionChecksForABlockedScreenItself() async throws {
        var items = sampleItems(); items.append(SimText(text: "Enter your passcode", rect: PixelRect(x: 10, y: 330, w: 150, h: 20)))
        let r = Rig(cfg: SimConfig(), items: items, calibration: try await Cal.forOracle())
        let result = await r.hands.typer.run(text: "hello", scope: ActionScope())
        guard case .screenChanged? = result else { return XCTFail("\(String(describing: result))") }
        XCTAssertTrue(r.board.sent.isEmpty)
    }
}
