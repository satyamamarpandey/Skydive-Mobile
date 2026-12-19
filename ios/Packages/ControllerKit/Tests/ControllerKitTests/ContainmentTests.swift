import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// The iPhone containment tests of spec section 11: random valid commands over screens, and no bridge command is produced on a blocked
/// screen, with an unknown front app, or while a confirmation is pending (A5, H6, 9.4). The spec says 2,000 per policy.
final class ContainmentTests: XCTestCase {
    static let count = 2_000

    /// A random valid command line and the element table that goes with it.
    func randomLine(_ g: inout SplitMix, rows: [OcrRow]) -> (String, [Element]?) {
        func coord() -> (Int, Int) { (Int(g.range(0, 200)), Int(g.range(0, 400))) }
        let row = rows.isEmpty ? nil : rows[Int(g.next() % UInt64(rows.count))]
        let els = row.map { [$0.element.withId(1)] }
        switch g.next() % 12 {
        case 0: return (row == nil ? "tap 10 10" : "tap #1", els)
        case 1: let c = coord(); return ("tap \(c.0) \(c.1)", nil)
        case 2: let c = coord(); return ("double \(c.0) \(c.1)", nil)
        case 3: let c = coord(); return ("long \(c.0) \(c.1)", nil)
        case 4: let c = coord(); return ("scroll \(c.0) \(c.1) 0 \(Int(g.range(-300, 300)))", nil)
        case 5: let a = coord(), b = coord(); return ("drag \(a.0) \(a.1) \(b.0) \(b.1)", nil)
        case 6: return ("type \"\(["hello", "send it", "42", "a b c"][Int(g.next() % 4)])\"", nil)
        case 7: return ("press \(["enter", "back", "home", "tab", "escape", "backspace", "space", "up", "recents", "notifications", "quicksettings"][Int(g.next() % 11)])", nil)
        case 8: return ("open \"\(["Notes", "Safari", "Wallet", "Settings", "Brokerage"][Int(g.next() % 5)])\"", nil)
        case 9: return (row == nil ? "focus 5 5" : "focus #1", els)
        case 10: return (row == nil ? "press enter" : "press #1", els)
        default: let c = coord(); return ("tap \(c.0) \(c.1)", nil)
        }
    }

    func fuzz(_ r: DriveRig, mode: DriveMode, origin: Origin, seed: UInt64, auto: Bool = false) async -> [StepReport] {
        var g = SplitMix(seed: seed, 1)
        var out: [StepReport] = []
        let rows = r.table.rows
        if auto { r.broker.onChange = { [broker = r.broker] p in if p != nil { broker.decline() } } }   // the person always says no
        for _ in 0..<Self.count {
            let (line, els) = randomLine(&g, rows: rows)
            r.actor.beginRun()
            out.append(await r.actor.process(r.command(line, elements: els), task: "task", mode: mode, origin: origin))
        }
        return out
    }

    func testNoBridgeCommandIsProducedOnABlockedScreenForAnyOfTwoThousandCommands() async throws {
        let blocked: [[SimText]] = [
            [SimText(text: "Enter Passcode", rect: PixelRect(x: 20, y: 40, w: 150, h: 20)), SimText(text: "Cancel", rect: PixelRect(x: 20, y: 90, w: 60, h: 20))],
            [SimText(text: "Face ID", rect: PixelRect(x: 20, y: 40, w: 80, h: 20)), SimText(text: "Use Passcode", rect: PixelRect(x: 20, y: 90, w: 120, h: 20))],
            [SimText(text: "Apple Pay", rect: PixelRect(x: 20, y: 40, w: 100, h: 20)), SimText(text: "Double-click to pay", rect: PixelRect(x: 20, y: 90, w: 150, h: 20))],
        ]
        for (i, items) in blocked.enumerated() {
            let r = try await DriveRig.make(items: items)
            let reports = await fuzz(r, mode: .drive, origin: i % 2 == 0 ? .model : .user, seed: UInt64(i + 1))
            XCTAssertTrue(r.board.sent.isEmpty, "screen \(i): \(r.board.sent.prefix(3))")
            XCTAssertTrue(r.phone.clicks.isEmpty)
            XCTAssertFalse(reports.contains { if case .ran = $0.outcome { return true }; return false })
            XCTAssertTrue(reports.allSatisfy { if case .refused(terminal: true) = $0.outcome { return true }; return $0.outcome == .changed }, "screen \(i)")
        }
    }

    func testNoMotionCommandIsProducedWithAnUnknownFrontAppForAnyOfTwoThousandCommands() async throws {
        for origin in [Origin.model, .user] {
            let r = try await DriveRig.make()
            r.front = .unknown
            let reports = await fuzz(r, mode: .drive, origin: origin, seed: 7, auto: true)
            XCTAssertTrue(r.board.motionSent.isEmpty, "\(origin): \(r.board.motionSent.prefix(3))")
            XCTAssertTrue(r.phone.clicks.isEmpty)
            XCTAssertFalse(reports.contains { if case .ran = $0.outcome { return true }; return false })
            // only open and press home were allowed even to ask
            for rep in reports where rep.outcome == .declined || rep.outcome == .limit { XCTAssertTrue(rep.desc.hasPrefix("Open") || rep.desc == "Press home", rep.desc) }
        }
    }

    func testNoMotionCommandIsProducedWhileAConfirmationIsPendingForAnyOfTwoThousandCommands() async throws {
        let r = try await DriveRig.make()
        r.broker.open(ConfirmationRequest(description: "Tap", reasons: [], channels: [.spokenNumber, .boardButton]))
        XCTAssertTrue(r.broker.isPending)
        var g = SplitMix(seed: 3, 1)
        let rows = r.table.rows
        var failures = 0
        for _ in 0..<Self.count {
            let (line, els) = randomLine(&g, rows: rows)
            let result = await r.hands.perform(gated(r.command(line, elements: els)))
            if case .failed = result { failures += 1 }
        }
        XCTAssertTrue(r.board.motionSent.isEmpty, "\(r.board.motionSent.prefix(3))")
        XCTAssertEqual(failures, Self.count, "every command was refused")
        XCTAssertTrue(r.phone.clicks.isEmpty)
        r.broker.close()
    }

    func testNoMotionCommandIsProducedWhileTheBoardIsHeld() async throws {
        let r = try await DriveRig.make()
        r.board.status = .hold
        var g = SplitMix(seed: 5, 1)
        let rows = r.table.rows
        for _ in 0..<300 {
            let (line, els) = randomLine(&g, rows: rows)
            _ = await r.hands.perform(gated(r.command(line, elements: els)))
        }
        XCTAssertTrue(r.board.motionSent.isEmpty)
    }

    func testOnANormalScreenWithTheFrontAppBelievedEveryActingCommandAsksFirst() async throws {
        let r = try await DriveRig.make()
        let reports = await fuzz(r, mode: .drive, origin: .model, seed: 11, auto: true)
        XCTAssertTrue(r.board.motionSent.isEmpty, "the person said no every time")
        XCTAssertFalse(reports.contains { if case .ran = $0.outcome { return true }; return false })
        XCTAssertTrue(reports.contains { $0.outcome == .declined }, "most commands got as far as asking")
    }

    func testADryRunProducesNoBridgeCommandForAnyOfTwoThousandCommands() async throws {
        let r = try await DriveRig.make()
        _ = await fuzz(r, mode: .dryRun, origin: .model, seed: 13, auto: true)
        XCTAssertTrue(r.board.sent.isEmpty, "\(r.board.sent.prefix(3))")
    }
}
