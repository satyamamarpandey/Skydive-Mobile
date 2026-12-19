import XCTest
import GuideCore
@testable import GateKit

/// The ported gate, one behaviour at a time (the goldens prove it agrees with js/safety.js on 3,600 cases).
final class SafetyGateTests: XCTestCase {
    let reg = PracticeRegistry.shared
    var gate: SafetyGate { SafetyGate(registry: reg) }
    let policy = PracticePolicy().allowAll()

    func el(_ name: String, role: String = "button", risk: String? = nil, dialog: String? = nil) -> GateElement {
        GateElement(id: 1, role: role, name: name, x: 10, y: 10, w: 80, h: 40, risk: risk, dialog: dialog)
    }
    func tap(_ e: GateElement) -> GateCommand { GateCommand(verb: .tap, args: GateArgs(element: e), raw: "tap #1") }
    func ctx(_ app: String = "messages", mode: Mode = .drive, surface: Surface? = nil, policy: Permissions? = nil, target: GateElement? = nil) -> GateContext {
        GateContext(mode: mode, policy: policy ?? self.policy, app: app, target: target.map { .given($0) } ?? .derive, surface: surface)
    }

    func testGuideModeShowsAndNeverActs() {
        XCTAssertEqual(gate.gate(tap(el("Next")), ctx(mode: .guide)), .refuse(reason: "Guide mode shows and never acts", code: "mode:guide"))
        XCTAssertEqual(gate.gate(GateCommand(verb: .say, args: GateArgs(text: "hi")), ctx(mode: .guide)), .run())
    }

    func testAScreenshotCannotBeTapped() {
        XCTAssertEqual(gate.gate(tap(el("Next")), ctx(surface: .photo)).code, "mode:photo")
    }

    func testNoPolicyMeansNothingRuns() {
        var c = ctx(); c.policy = nil
        let v = gate.gate(tap(el("Next")), c)
        XCTAssertEqual(v.code, "perm:policy")
        XCTAssertTrue(v.isTerminal)
    }

    func testAnEmptyFrontAppFailsClosed() {
        XCTAssertEqual(gate.gate(tap(el("Next")), ctx("")).code, "perm:policy")
    }

    func testAppsAreOffUntilTheUserTurnsThemOn() {
        let v = gate.gate(tap(el("Next")), ctx(policy: Permissions()))
        XCTAssertEqual(v, .refuse(reason: "Messages is not permitted. Turn it on in Apps & permissions.", code: "perm:app", app: "messages", cap: nil))
    }

    func testAMissingCapabilityIsATerminalRefusal() {
        let p = PracticePolicy().setApp(Permissions(), "messages", true) // read and act only
        let v = gate.gate(tap(el("Send", risk: "send")), ctx(policy: p))
        XCTAssertEqual(v.code, "perm:send")
        XCTAssertTrue(v.isTerminal)
        XCTAssertEqual(v.reason, "Messages does not have \"Send messages and replies\" permission.")
    }

    func testAStructuralLabelAsksEvenWithTheCapabilityOn() {
        let v = gate.gate(tap(el("Go", risk: "send")), ctx())
        guard case .confirm(_, let meta) = v else { return XCTFail("\(v)") }
        XCTAssertEqual(meta.cap, "send")
        XCTAssertEqual(meta.reasons.map(\.code), ["label:send"])
    }

    func testAHarmlessLabelSkipsTheWordFallback() {
        XCTAssertEqual(gate.gate(tap(el("Delete", risk: "none")), ctx()), .run(GateMeta(app: "messages", cap: nil, reasons: [])))
    }

    func testTheWordFallbackJudgesAControlWithNoLabel() {
        guard case .confirm(_, let m) = gate.gate(tap(el("Delete all")), ctx("notes")) else { return XCTFail() }
        XCTAssertEqual(m.cap, "delete")
        XCTAssertEqual(m.reasons.first?.code, "word:delete")
        XCTAssertEqual(m.reasons.first?.params, ["category": "delete", "name": "Delete all"])
    }

    func testTheDialogTextIsJudgedWhenTheNameSaysNothing() {
        guard case .confirm(_, let m) = gate.gate(tap(el("OK", dialog: "Delete this note?")), ctx("notes")) else { return XCTFail() }
        XCTAssertEqual(m.cap, "delete")
        XCTAssertTrue(m.reasons[0].text.contains("dialog: Delete this note?"))
    }

    func testCancelRemovesTheCapabilityNeedButNotTheConfirmationOnAPhone() {
        // The dialog says "Delete this note?", which would need the delete capability, but a back-out name removes that need.
        let v = gate.gate(tap(el("Cancel", dialog: "Delete this note?")), ctx("notes", surface: .phone))
        guard case .confirm(_, let m) = v else { return XCTFail("\(v)") }
        XCTAssertNil(m.cap)
        XCTAssertEqual(m.reasons.map(\.code), ["unlabelled"])
    }

    func testAMixedAlphabetNameAsks() {
        guard case .confirm(_, let m) = gate.gate(tap(el("Pаy")), ctx("shop")) else { return XCTFail() }
        XCTAssertTrue(m.reasons.map(\.code).contains("mixed-script"))
    }

    func testOnThePhoneSurfaceAnUnlabelledControlAlwaysAsksAndAnativeSurfaceDoesNotAddThat() {
        XCTAssertEqual(gate.gate(tap(el("Next")), ctx(surface: .phone)).action, "confirm")
        XCTAssertEqual(gate.gate(tap(el("Next")), ctx(surface: nil)).action, "run")
    }

    func testOpeningAnAppNeedsThatAppEnabled() {
        let cmd = GateCommand(verb: .open, args: GateArgs(name: "Shop"))
        XCTAssertEqual(gate.gate(cmd, ctx("home", policy: Permissions())).code, "perm:app")
        XCTAssertEqual(gate.gate(cmd, ctx("home")).action, "run")
    }

    func testPressHomeAndTheHomeScreenNeedNoApp() {
        let home = GateCommand(verb: .press, args: GateArgs(key: "home"))
        XCTAssertEqual(gate.gate(home, ctx("zzz", policy: Permissions())).action, "run")
        XCTAssertEqual(gate.gate(tap(el("Messages")), ctx("home", policy: Permissions())).action, "run", "a row that opens nothing needs no app")
    }

    func testAnIconThatOpensAnAppThatIsOffIsRefused() {
        var icon = el("Shop", role: "app"); icon.opens = "shop"
        var p = policy; p = PracticePolicy().setApp(p, "shop", false)
        XCTAssertEqual(gate.gate(tap(icon), ctx("home", policy: p)).code, "perm:app")
    }

    func testEnterInAFieldThatSendsAsksAndNeedsTheCapability() {
        let field = GateElement(id: 2, role: "textfield", name: "Message", x: 0, y: 0, w: 100, h: 30, enterRisk: "send")
        let cmd = GateCommand(verb: .press, args: GateArgs(key: "enter"))
        var c = ctx(); c.focused = field
        guard case .confirm(_, let m) = gate.gate(cmd, c) else { return XCTFail() }
        XCTAssertEqual(m.cap, "send")
        XCTAssertEqual(m.reasons.first?.code, "enter:send")
        let noSend = PracticePolicy().setApp(Permissions(), "messages", true)
        c.policy = noSend
        XCTAssertEqual(gate.gate(cmd, c).code, "perm:send")
    }

    func testALineBreakInTypedTextPressesEnter() {
        let field = GateElement(id: 2, role: "textfield", name: "Message", x: 0, y: 0, w: 100, h: 30, sends: true)
        let cmd = GateCommand(verb: .type, args: GateArgs(text: "hi\nthere"))
        var c = ctx(); c.focused = field
        guard case .confirm(_, let m) = gate.gate(cmd, c) else { return XCTFail() }
        XCTAssertEqual(m.reasons.first?.code, "linebreak")
        XCTAssertEqual(m.cap, "send")
    }

    func testTypingIntoAPasswordFieldAsks() {
        let field = GateElement(id: 2, role: "password", name: "Password", x: 0, y: 0, w: 100, h: 30)
        let cmd = GateCommand(verb: .type, args: GateArgs(text: "x"))
        var c = ctx(); c.focused = field
        guard case .confirm(_, let m) = gate.gate(cmd, c) else { return XCTFail() }
        XCTAssertEqual(m.reasons.map(\.code), ["secure-field"])
    }

    func testADryRunPlansAndNeverRuns() {
        let v = gate.gate(tap(el("Send", risk: "send")), ctx(mode: .dryRun))
        guard case .simulate(let reason, _) = v else { return XCTFail() }
        XCTAssertTrue(reason.hasPrefix("would ask first: "))
        XCTAssertEqual(gate.gate(tap(el("Next")), ctx(mode: .dryRun)).reason, "dry run")
    }

    func testAParseErrorAndNoCommandAreRefused() {
        XCTAssertEqual(gate.gate(.parseError("bad"), ctx()), .refuse(reason: "bad", code: "parse"))
        XCTAssertEqual(gate.gate(nil, ctx()), .refuse(reason: "empty", code: "parse"))
    }

    func testTheVerdictJsonHasTheShapeOfTheGoldenFiles() {
        let v = gate.gate(tap(el("Delete all")), ctx("notes"))
        XCTAssertEqual(v.json["action"]?.stringValue, "confirm")
        XCTAssertEqual(v.json["risk"]?.stringValue, "delete")
        XCTAssertEqual(v.json["reasons"]?.arrayValue?.count, 1)
        XCTAssertNil(gate.gate(GateCommand(verb: .say), ctx()).json["app"], "a verb that does nothing returns no meta")
    }

    func testDescribeShowsWhatWillHappen() {
        XCTAssertEqual(describe(tap(el("Send", role: "button"))), "Tap button \"Send\"")
        XCTAssertEqual(describe(GateCommand(verb: .type, args: GateArgs(text: "hello")), target: el("To", role: "textfield")), "Type \"hello\" into textfield \"To\"")
        XCTAssertEqual(describe(GateCommand(verb: .scroll, args: GateArgs(dy: -300))), "Scroll up")
        XCTAssertEqual(describe(GateCommand(verb: .tap, args: GateArgs(x: 3, y: 4))), "Tap at 3, 4")
    }

    func testDescribeCutsALongNameAndShowsHiddenCharactersNotObeysThem() {
        let long = String(repeating: "x", count: 200)
        let parts = describeParts(tap(el(long)))
        XCTAssertEqual(parts[2], .name(String(repeating: "x", count: 79) + "…"))
        XCTAssertEqual(describeParts(GateCommand(verb: .open, args: GateArgs(name: "Not\u{202E}es")))[1], .name("Notes"), "a direction override never reaches the sentence")
    }
}
