import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// ACCOUNTS-SPEC 5 and AC8 for the controller, on the simulated phone and board: while an account screen is open (the app holds `ActionHold` from the account
/// latch) the Actor refuses every command before the gate, a run cannot start, a clause heard by the voice layer waits, and no confirmation can be answered
/// "allow". `ControllerKit` knows a yes or no and nothing about accounts: nothing here imports an account module (AC1).
final class AccountHoldTests: XCTestCase {
    func rig(_ replies: [String] = []) async throws -> (DriveRig, ActionHold) {
        let r = try await DriveRig.make(replies: replies)
        let hold = ActionHold()
        r.session.actionHold = hold
        return (r, hold)
    }
    func tap(_ r: DriveRig) -> Command { r.command("tap #1", elements: [r.element("Bluetooth").withId(1)]) }

    func testTheActorRefusesBeforeTheGateAndSendsNothingToTheBoard() async throws {
        let (r, hold) = try await rig()
        hold.set(true)
        let rep = await r.actor.process(tap(r), task: "open bluetooth", mode: .drive, origin: .model)
        XCTAssertEqual(rep.outcome, .cancelled); XCTAssertEqual(rep.code, ActionHold.code); XCTAssertEqual(rep.detail, ActionHold.refusal)
        XCTAssertTrue(r.board.sent.isEmpty, "not even a hold or a release")
        XCTAssertFalse(r.broker.isPending, "no confirmation was opened")
        XCTAssertTrue(r.phone.clicks.isEmpty)
        // a dry run is refused too: nothing is planned while a sign-in is open
        let dry = await r.actor.process(tap(r), task: "x", mode: .dryRun, origin: .model)
        XCTAssertEqual(dry.code, ActionHold.code)
        // released: the same command works again, through the usual confirmation
        hold.set(false)
        let t = r.answer(DriveRig.boardButton)
        let ok = await r.actor.process(tap(r), task: "open bluetooth", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(ok.outcome, .ran)
    }

    func testARunDoesNotStartAndSaysWhy() async throws {
        let (r, hold) = try await rig(["tap #1\n"])
        hold.set(true)
        let result = await r.session.run(task: "open bluetooth", mode: .drive)
        XCTAssertFalse(result.ok); XCTAssertEqual(result.summary, "blocked: sign-in open"); XCTAssertEqual(result.blocked?.code, ActionHold.code)
        XCTAssertTrue(r.model.requests.isEmpty, "the model is not even asked")
        XCTAssertTrue(r.board.sent.isEmpty)
        XCTAssertEqual(r.audit.list().filter { $0.code == ActionHold.code }.count, 1)
    }

    func testAConfirmationCannotBeAnsweredAllowWhileTheHoldIsOn() async throws {
        let (r, hold) = try await rig()
        let t = r.answer { b, p in hold.set(true); DriveRig.boardButton(b, p) }       // the latch is taken while the person is deciding
        let rep = await r.actor.process(tap(r), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertNotEqual(rep.outcome, .ran); XCTAssertEqual(rep.outcome, .cancelled)
        XCTAssertTrue(r.phone.clicks.isEmpty); XCTAssertTrue(r.board.motionSent.isEmpty)
        XCTAssertFalse(r.broker.isPending)
    }

    func testDecliningStaysPossibleWhileTheHoldIsOn() async throws {
        let (r, hold) = try await rig()
        let t = r.answer { b, _ in hold.set(true); b.heard("no", duringSpeech: false) }
        let rep = await r.actor.process(tap(r), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(rep.outcome, .declined)
    }

    func testAStreamedClauseWaitsAndAClauseAtTheEndIsRefused() async throws {
        let (r, hold) = try await rig()
        hold.set(true)
        let early = await r.session.runClause("scroll down", streamed: true, firstOfUtterance: true)
        XCTAssertEqual(early, .deferred)
        let final = await r.session.runClause("scroll down", streamed: false, firstOfUtterance: true)
        XCTAssertEqual(final, .failed)
        XCTAssertTrue(r.board.sent.isEmpty); XCTAssertFalse(r.broker.isPending)
    }

    func testTheVoiceLayerHoldsEveryCommitWithTheWordLatch() async throws {
        let (r, hold) = try await rig()
        let d = ClauseDriver(session: r.session, mode: .drive, clock: r.clock, langs: ["en"], config: StreamConfig(stream: true, earlyOpen: true, stableMs: 350))
        final class Last: @unchecked Sendable { var c = StreamCaption() }
        let last = Last()
        d.onCaption = { last.c = $0 }
        d.listen(generation: 1); await d.settle()
        hold.set(true)
        var said: [String] = []
        for w in "scroll down".split(separator: " ") {
            said.append(String(w)); r.clock.advance(to: r.clock.now + 250); d.partial(said.joined(separator: " "), generation: 1); await d.settle()
        }
        r.clock.advance(to: r.clock.now + 100)
        d.final("scroll down", generation: 1, confidence: 0.9); await d.settle()
        XCTAssertTrue(r.board.sent.isEmpty); XCTAssertFalse(r.broker.isPending); XCTAssertTrue(r.model.requests.isEmpty)
        XCTAssertEqual(last.c.note, .held("a sign-in screen is open"))
    }

    func testStoppingForAnAccountScreenIsANormalStopWithItsOwnReason() async throws {
        XCTAssertEqual(StopReason.accountScreen.auditCode, "stop:accountScreen")
        XCTAssertEqual(StopReason.accountScreen.message, "an account screen opened")
        let (r, _) = try await rig()
        r.session.stop(.accountScreen)                    // works with no run, no network and no model (A9)
        XCTAssertNil(r.session.currentStopReason, "stopping an idle session changes nothing")
    }

    func testTheHoldCarriesNoAccountState() {
        let h = ActionHold()
        XCTAssertFalse(h.isHeld); h.set(true); XCTAssertTrue(h.isHeld); h.set(false); XCTAssertFalse(h.isHeld)
        XCTAssertEqual(ActionHold.refusal, "blocked: sign-in open")
    }

    /// AC1: the safety layer does not import or name an account module.
    func testNoControllerKitSourceNamesAnAccountModule() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Sources/ControllerKit")
        let e = FileManager.default.enumerator(at: root, includingPropertiesForKeys: nil)!
        var n = 0
        for case let url as URL in e where url.pathExtension == "swift" {
            n += 1
            let text = try String(contentsOf: url, encoding: .utf8)
            for line in text.split(separator: "\n") where line.hasPrefix("import ") || line.hasPrefix("@preconcurrency import ") || line.hasPrefix("@testable import ") {
                XCTAssertFalse(line.contains("AccountKit"), "\(url.lastPathComponent): \(line)")
            }
            XCTAssertFalse(text.contains("AccountSession") || text.contains("AuthLatch") || text.contains("AccountKit"), url.lastPathComponent)
        }
        XCTAssertGreaterThan(n, 30)
    }
}
