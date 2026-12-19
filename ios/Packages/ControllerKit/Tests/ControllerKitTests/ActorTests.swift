import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// The Actor: resolve, gate, confirm, re-judge, execute (spec 9.4, 9.5, 6.6). Every test is a rule of the spec.
final class ActorTests: XCTestCase {
    func rig(items: [SimText]? = nil, profile: HidProfile = .default) async throws -> DriveRig { try await DriveRig.make(items: items, profile: profile) }

    func tap(_ r: DriveRig, _ name: String) -> Command { r.command("tap #1", elements: [r.element(name).withId(1)]) }

    func testADryRunPlansTheStepAndSendsNothingToTheBoard() async throws {
        let r = try await rig()
        let rep = await r.actor.process(tap(r, "Bluetooth"), task: "open bluetooth", mode: .dryRun, origin: .model)
        XCTAssertEqual(rep.outcome, .planned)
        XCTAssertTrue(r.board.sent.isEmpty)
        XCTAssertTrue(r.phone.clicks.isEmpty)
    }

    func testTheDefaultAskLevelIsEveryActionSoATapAsksAndTheBoardButtonAllowsIt() async throws {
        let r = try await rig()
        XCTAssertEqual(r.settings.effectiveAskLevel, .everyAction)
        let t = r.answer(DriveRig.boardButton)
        let rep = await r.actor.process(tap(r, "Bluetooth"), task: "open bluetooth", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(rep.outcome, .ran, rep.detail)
        XCTAssertTrue(rep.confirmed)
        XCTAssertEqual(r.phone.clicks.count, 1)
        XCTAssertEqual(r.board.sent[0], .hold, "the board holds while the confirmation is up")
        guard case .expectConfirm(let id, let ms) = r.board.sent[1] else { return XCTFail("\(r.board.sent)") }
        XCTAssertGreaterThan(id, 0); XCTAssertEqual(ms, 24_000)
        XCTAssertEqual(r.board.sent[2], .release, "released before the action, after the answer")
        XCTAssertEqual(r.board.motionSent.first.map { r.board.sent.firstIndex(of: $0)! }.map { $0 > 2 }, true)
    }

    func testNothingIsSentToTheBoardWhileTheConfirmationIsPending() async throws {
        let r = try await rig()
        let seen = Counter()
        let t = r.answer { b, p in seen.set(r.board.motionSent.count, b.isPending); DriveRig.boardButton(b, p) }
        _ = await r.actor.process(tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(seen.motion, 0)
        XCTAssertTrue(seen.pending)
    }

    func testTheNumberOnTheScreenAllowsAnOrdinaryTap() async throws {
        let r = try await rig()
        let t = r.answer(DriveRig.sayNumber)
        let rep = await r.actor.process(tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(rep.outcome, .ran)
    }

    func testDecliningMovesNothingAndReleasesTheBoard() async throws {
        let r = try await rig()
        let t = r.answer { b, _ in b.heard("no", duringSpeech: false) }
        let rep = await r.actor.process(tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(rep.outcome, .declined)
        XCTAssertTrue(r.board.motionSent.isEmpty)
        XCTAssertEqual(r.board.sent.last, .release)
        XCTAssertFalse(r.broker.isPending)
    }

    func testNoAnswerIsATimeoutNeverAnAllow() async throws {
        let r = try await rig()
        let t = r.answer { b, _ in r.clock.advance(to: r.clock.now + 24_500); b.tick() }
        let rep = await r.actor.process(tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(rep.outcome, .timedOut)
        XCTAssertTrue(r.phone.clicks.isEmpty)
    }

    func testAFourthConfirmationInOneRunIsRefusedWithoutAsking() async throws {
        let r = try await rig()
        r.actor.beginRun()
        for _ in 0..<3 {
            let t = r.answer { b, _ in b.decline() }
            let rep = await r.actor.process(tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model)
            await t.value
            XCTAssertEqual(rep.outcome, .declined)
        }
        let rep = await r.actor.process(tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model)
        XCTAssertEqual(rep.outcome, .limit)
        XCTAssertEqual(rep.code, "limit:confirm")
        XCTAssertEqual(r.actor.confirmationsAsked, 3)
        r.actor.beginRun()
        XCTAssertEqual(r.actor.confirmationsAsked, 0)
    }

    func testWithAnUnknownFrontAppOnlyOpenAndHomeMayEvenAsk() async throws {
        let r = try await rig()
        r.front = .unknown
        let tapRep = await r.actor.process(tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model)
        XCTAssertEqual(tapRep.outcome, .refused(terminal: true))
        XCTAssertEqual(tapRep.code, "perm:policy")
        for line in ["open \"Notes\"", "press home"] {
            let t = r.answer { b, _ in b.decline() }
            let rep = await r.actor.process(r.command(line), task: "x", mode: .drive, origin: .model)
            await t.value
            XCTAssertEqual(rep.outcome, .declined, "\(line) is allowed to ask")
        }
        XCTAssertTrue(r.board.motionSent.isEmpty)
    }

    func testABlockedScreenRefusesEveryActingCommandAndSendsNothing() async throws {
        let r = try await rig(items: [SimText(text: "Enter Passcode", rect: PixelRect(x: 20, y: 40, w: 150, h: 20)), SimText(text: "Cancel", rect: PixelRect(x: 20, y: 90, w: 60, h: 20))])
        for line in ["tap 30 100", "press home", "scroll 100 200 0 300", "type \"hi\"", "open \"Notes\""] {
            let rep = await r.actor.process(r.command(line), task: "x", mode: .drive, origin: .user)
            XCTAssertEqual(rep.outcome, .refused(terminal: true), line)
            XCTAssertEqual(rep.code, "perm:protected", line)
        }
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testPayAndCredentialWordsAreRefusedUnlessTheBoardButtonOptionIsOn() async throws {
        let r = try await rig(items: riskItems())
        // even with the pay capability on for the app: the permission is not the confirmation, and the device gate refuses the word itself
        r.permissions = DeclaredPolicy(registry: r.registry).setCap(r.permissions!, r.appId, .pay, true)
        for name in ["Checkout", "Login"] {
            let rep = await r.actor.process(tap(r, name), task: "x", mode: .drive, origin: .model)
            XCTAssertEqual(rep.outcome, .refused(terminal: true), name)
            XCTAssertTrue(rep.code == "perm:pay" || rep.code == "perm:credentials", "\(name) \(rep.code)")
        }
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testWithTheBoardButtonOptionOnPayIsConfirmedByTheBoardButtonAlone() async throws {
        let r = try await rig(items: riskItems())
        r.permissions = DeclaredPolicy(registry: r.registry).setCap(r.permissions!, r.appId, .pay, true)
        r.settings.allowPayWithBoardButton = true
        let spoken = Counter()
        let t = r.answer { b, p in
            b.heard("confirm \(p.code)", duringSpeech: false)          // the number does not count for pay
            spoken.set(r.board.motionSent.count, b.isPending)
            b.touch(fromFinger: true, allow: true, heldMs: 500)       // nor does a touch
            if b.isPending { DriveRig.boardButton(b, p) }
        }
        let rep = await r.actor.process(tap(r, "Checkout"), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertTrue(spoken.pending, "still pending after the number")
        XCTAssertEqual(rep.outcome, .ran, rep.detail)
        let channels = OcrDeviceGate.channels(for: rep.verdict!, touchDistinguishable: true)
        XCTAssertEqual(channels, [.boardButton])
    }

    func testTheScreenChangingWhileThePersonDecidesStopsTheStepWithoutAClick() async throws {
        let r = try await rig()
        let t = r.answer { b, p in
            r.changeScreen()
            DriveRig.boardButton(b, p)
        }
        let rep = await r.actor.process(tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(rep.outcome, .changed)
        XCTAssertTrue(r.phone.clicks.isEmpty)
        XCTAssertTrue(r.board.motionSent.isEmpty)
    }

    func testTheScreenChangingBetweenTheJudgementAndTheActionIsCaughtByTheFinalCheck() async throws {
        let r = try await rig()
        let t = r.answer(DriveRig.boardButton)
        r.actor.beforeExecute = { r.changeScreen() }
        let rep = await r.actor.process(tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(rep.outcome, .changed)
        XCTAssertEqual(rep.detail, "the screen changed before this step could run")
        XCTAssertTrue(r.board.motionSent.isEmpty)
    }

    func testATargetThatIsNotOnTheScreenAnyMoreIsNotRun() async throws {
        let r = try await rig()
        let gone = Element(id: 1, role: "text", name: "Wi-Fi", x: 20, y: 110, w: 80, h: 20)
        let rep = await r.actor.process(r.command("tap #1", elements: [gone]), task: "x", mode: .drive, origin: .model)
        XCTAssertEqual(rep.outcome, .changed)
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testATargetWithNoTextNearItAlwaysAsksAndSaysSo() async throws {
        let r = try await rig()
        let seen = Reasons()
        let t = r.answer { b, _ in seen.set(b.current!.request.reasons); b.decline() }
        _ = await r.actor.process(r.command("tap 100 360"), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertTrue(seen.list.contains { $0.contains("no text near it") }, "\(seen.list)")
    }

    func testTextTheModelWroteIsMarkedAsSuchOnTheConfirmation() async throws {
        let r = try await rig()
        let flags = Reasons()
        for (task, expect) in [("say hello please", false), ("write something nice", true)] {
            let t = r.answer { b, _ in flags.flag = b.current!.request.modelWritten; flags.text = b.current!.request.preview; b.decline() }
            r.actor.beginRun()
            _ = await r.actor.process(r.command("type \"hello\""), task: task, mode: .drive, origin: .model)
            await t.value
            XCTAssertEqual(flags.flag, expect, task)
            XCTAssertEqual(flags.text, "hello", "the confirmation shows the exact text")
        }
    }

    func testTypedTextReachesTheBoardOnlyAfterTheAnswer() async throws {
        let r = try await rig()
        let n = Counter()
        let t = r.answer { b, p in n.set(r.board.sent.filter { if case .text = $0 { return true }; return false }.count, true); DriveRig.boardButton(b, p) }
        let rep = await r.actor.process(r.command("type \"hello\""), task: "hello", mode: .drive, origin: .user)
        await t.value
        XCTAssertEqual(n.motion, 0)
        XCTAssertEqual(rep.outcome, .ran, rep.detail)
        XCTAssertEqual(r.phone.typed, "hello")
    }

    func testAnAppThePersonDidNotDeclareCannotBeOpened() async throws {
        let r = try await rig()
        let rep = await r.actor.process(r.command("open \"Brokerage\""), task: "x", mode: .drive, origin: .model)
        XCTAssertEqual(rep.outcome, .refused(terminal: true))
        XCTAssertEqual(rep.code, "perm:app")
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testAFailedSelfTestRefusesEverything() async throws {
        let r = try await rig()
        r.selfTest = false
        let rep = await r.actor.process(tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model)
        XCTAssertEqual(rep.outcome, .refused(terminal: true))
        XCTAssertEqual(rep.code, "perm:policy")
    }

    func testTwoCommandsNeverRunAtTheSameTime() async throws {
        let r = try await rig()
        let first = Task { await r.actor.process(self.tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model) }
        let second = Task { await r.actor.process(self.tap(r, "Battery"), task: "x", mode: .drive, origin: .model) }
        func waitPending() async -> ConfirmationBroker.Pending? {
            for _ in 0..<5_000 { if let p = r.broker.current { return p }; try? await Task.sleep(nanoseconds: 200_000) }
            return nil
        }
        guard let p1 = await waitPending() else { return XCTFail("no confirmation") }
        try? await Task.sleep(nanoseconds: 30_000_000)   // the second command has had every chance to start
        XCTAssertEqual(r.actor.confirmationsAsked, 1, "the second command waits for the first")
        XCTAssertEqual(r.phone.clicks.count, 0)
        DriveRig.boardButton(r.broker, p1)
        // the second confirmation opens only after the first command is over
        var p2: ConfirmationBroker.Pending?
        for _ in 0..<5_000 { if let p = r.broker.current, p.code != p1.code { p2 = p; break }; try? await Task.sleep(nanoseconds: 200_000) }
        guard let p2 else { return XCTFail("no second confirmation") }
        DriveRig.boardButton(r.broker, p2)
        let (a, b) = (await first.value, await second.value)
        XCTAssertEqual([a.outcome, b.outcome], [.ran, .ran])
        XCTAssertEqual(r.phone.clicks.count, 2)
    }

    func testTheActorIsAwaitingTheUserOnlyWhileAConfirmationIsUp() async throws {
        let r = try await rig()
        XCTAssertEqual(r.actor.state, .idle)
        let states = Counter()
        let t = r.answer { b, p in states.flag = r.actor.awaitingUser; DriveRig.boardButton(b, p) }
        _ = await r.actor.process(tap(r, "Bluetooth"), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertTrue(states.flag)
        XCTAssertEqual(r.actor.state, .idle)
    }

    func testTheClickTokensClockStartsAtTheGateNotAtThePerform() async throws {
        // a token issued 2 s ago is too old for the click, whatever happens afterwards
        let r = try await rig()
        let old = GatedAction(token: GateToken(id: 1, command: r.command("tap #1", elements: [r.element("Bluetooth").withId(1)]), issuedAtMs: r.clock.nowMs - 2_000))
        let result = await r.hands.perform(old)
        XCTAssertTrue(result.failureText?.contains("token is too old") == true, "\(result)")
        XCTAssertTrue(r.phone.clicks.isEmpty)
        // an action that does not say when it was issued starts the clock at the move, as before
        let unsaid = GatedAction(token: GateToken(id: 2, command: r.command("tap #1", elements: [r.element("Bluetooth").withId(1)])))
        let ok = await r.hands.perform(unsaid)
        XCTAssertEqual(ok, .done)
    }

    func testGrantsAreMadeOnlyAfterTheConfirmationAndNeverSurviveTheCommand() async throws {
        let r = try await rig(profile: HidProfile(pasteboardVerified: true))
        // declined: no grant, the pasteboard is never touched
        let t1 = r.answer { b, _ in XCTAssertEqual(r.clearance.count, 0); b.decline() }
        let d = await r.actor.process(r.command("type \"Hello World\""), task: "x", mode: .drive, origin: .model)
        await t1.value
        XCTAssertEqual(d.outcome, .declined)
        XCTAssertEqual(r.clearance.count, 0)
        XCTAssertTrue(r.pasteboard.writes.isEmpty)
        // confirmed: one grant, one paste, cleared
        let t2 = r.answer { b, p in XCTAssertEqual(r.clearance.count, 0, "not before the answer"); DriveRig.boardButton(b, p) }
        let ok = await r.actor.process(r.command("type \"Hello World\""), task: "x", mode: .drive, origin: .model)
        await t2.value
        XCTAssertEqual(ok.outcome, .ran, ok.detail)
        XCTAssertEqual(r.pasteboard.writes.map(\.text), ["Hello World"])
        XCTAssertNil(r.pasteboard.current)
        XCTAssertEqual(r.clearance.count, 0)
    }

    func testPastedTextAlwaysAsksAndSaysItIsPasted() async throws {
        let r = try await rig(profile: HidProfile(pasteboardVerified: true))
        let reasons = Reasons()
        let t = r.answer { b, _ in reasons.set(b.current!.request.reasons); b.decline() }
        _ = await r.actor.process(r.command("type \"Hello World\""), task: "type Hello World", mode: .drive, origin: .user)
        await t.value
        XCTAssertTrue(reasons.list.contains { $0.contains("pasted") }, "\(reasons.list)")
    }

    func testPressRecentsIsTheAppSwitcherShortcutAndNotificationsAreRefusedByTheHands() async throws {
        let r = try await rig()
        let t = r.answer(DriveRig.boardButton)
        let rep = await r.actor.process(r.command("press recents"), task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(rep.outcome, .ran, rep.detail)
        XCTAssertTrue(r.board.sent.contains(.key(modifiers: Keys.leftGUI, usage: Keys.tab, action: .tap)))
        let t2 = r.answer(DriveRig.boardButton)
        let n = await r.actor.process(r.command("press notifications"), task: "x", mode: .drive, origin: .model)
        await t2.value
        guard case .failed(let why) = n.outcome else { return XCTFail("\(n)") }
        XCTAssertTrue(why.contains("no keyboard shortcut"), why)
    }

    final class Counter: @unchecked Sendable {
        private let lock = NSLock()
        private var m = 0, p = false, f = false
        var motion: Int { lock.lock(); defer { lock.unlock() }; return m }
        var pending: Bool { lock.lock(); defer { lock.unlock() }; return p }
        var flag: Bool { get { lock.lock(); defer { lock.unlock() }; return f } set { lock.lock(); f = newValue; lock.unlock() } }
        func set(_ motion: Int, _ pending: Bool) { lock.lock(); m = motion; p = pending; lock.unlock() }
    }
    final class Reasons: @unchecked Sendable {
        var list: [String] = []; var flag = false; var text = ""
        func set(_ l: [String]) { list = l }
    }
}

extension Element {
    func withId(_ i: Int) -> Element { var e = self; e.id = i; return e }
}

final class SignatureTests: XCTestCase {
    func testTheSignatureIsTheOneOfTheSpecWithAnEmptyIdNameOnAnOcrRow() {
        let e = GateElement(id: 1, role: "text", name: "Send", x: 0, y: 0, w: 10, h: 10)
        XCTAssertEqual(TargetSignature.string(app: "notes", element: e), "notes|text|send|||")
    }

    func testAnIdNameChangesTheSignatureAndSoDoesTheAppOrTheName() {
        var e = GateElement(id: 1, role: "text", name: "Send", x: 0, y: 0, w: 10, h: 10)
        let c = PixelPoint(x: 5, y: 5)
        let a = TargetSignature(app: "notes", element: e, center: c)
        XCTAssertTrue(a.matches(TargetSignature(app: "notes", element: e, center: PixelPoint(x: 20, y: 5))))
        XCTAssertFalse(a.matches(TargetSignature(app: "notes", element: e, center: PixelPoint(x: 60, y: 5))), "moved too far")
        XCTAssertFalse(a.matches(TargetSignature(app: "mail", element: e, center: c)))
        e.idName = "btn_send"
        let b = TargetSignature(app: "notes", element: e, center: c)
        XCTAssertFalse(a.matches(b))
        XCTAssertEqual(b.text, "notes|text|send|||btn_send")
        e.idName = nil; e.name = "Delete"
        XCTAssertFalse(a.matches(TargetSignature(app: "notes", element: e, center: c)))
    }
}
