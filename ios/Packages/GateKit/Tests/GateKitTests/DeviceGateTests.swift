import XCTest
import GuideCore
@testable import GateKit

/// Every row of the table in docs/NATIVE-APPS-SPEC.md 9.4 ("Gate on an OCR surface"), one or more tests each.
final class DeviceGateTests: XCTestCase {
    var registry: DeclaredRegistry = {
        var r = DeclaredRegistry()
        for n in ["Notes", "Messages"] { r = r.declaring(n).0 }
        r = r.declaring("Chase Bank").0
        return r
    }()
    var perms: Permissions {
        let pol = DeclaredPolicy(registry: registry)
        var p = pol.setApp(Permissions(), "notes", enabled: true)
        p = pol.setApp(p, "messages", enabled: true)
        p = pol.setApp(p, "chase-bank", enabled: true, credentialOk: true)
        for (id, c) in [("messages", Cap.send), ("messages", .camera), ("notes", .delete), ("notes", .pay), ("messages", .pay), ("chase-bank", .pay)] { p = pol.setCap(p, id, c, true, credentialOk: true) }
        return p
    }
    let device = OcrDeviceGate()

    func target(_ name: String, role: String = "text", risk: String? = nil) -> GateElement { GateElement(id: 1, role: role, name: name, x: 20, y: 100, w: 120, h: 44, risk: risk) }
    func tap(_ t: GateElement) -> GateCommand { GateCommand(verb: .tap, args: GateArgs(element: t), raw: "tap #1") }

    struct Out { let base: Verdict; let device: Verdict; let final: Verdict }

    func run(_ cmd: GateCommand, front: FrontApp = .believed("notes"), target t: GateElement? = nil, focused: GateElement? = nil, screen: [String] = ["Notes", "Groceries"],
             nearby: String = "", task: String = "", origin: Origin = .model, pasted: Bool = false, settings: DeviceSettings = DeviceSettings(), selfTest: Bool = true,
             mode: Mode = .drive, policy: Permissions? = nil) -> Out {
        let frontId: String = { switch front { case .known(let i), .believed(let i): return i; case .unknown: return "" } }()
        let gate = SafetyGate(registry: registry)
        let base = gate.gate(cmd, GateContext(mode: mode, policy: policy ?? perms, app: frontId, target: t.map { .given($0) } ?? .derive, focused: focused, surface: nil))
        let dctx = DeviceContext(fidelity: .ocr, frontApp: front, registry: registry, task: task, origin: origin, target: t, focused: focused, screenText: screen, nearbyText: nearby,
                                 pasted: pasted, settings: settings, selfTestPassed: selfTest)
        let d = device.judge(cmd, base: base, ctx: dctx)
        return Out(base: base, device: d, final: DeviceGates.combine(base, d))
    }

    func reasons(_ v: Verdict) -> [String] { v.meta?.reasons.map(\.code) ?? [] }
    let whenItMatters = DeviceSettings(askLevel: .whenItMatters, whenItMattersUnlocked: true)

    // MARK: row 1: the default ask level is Every action

    func testEveryActionIsTheDefaultAndEveryActingCommandAsks() {
        for cmd in [tap(target("Groceries")), GateCommand(verb: .scroll, args: GateArgs(x: 1, y: 1, dx: 0, dy: 300)), GateCommand(verb: .press, args: GateArgs(key: "back")), GateCommand(verb: .open, args: GateArgs(name: "Messages"))] {
            let o = run(cmd, front: cmd.verb == .open ? .believed("notes") : .believed("notes"), target: cmd.verb == .tap ? target("Groceries") : nil, nearby: "Groceries")
            XCTAssertEqual(o.final.action, "confirm", "\(cmd.verb)")
            XCTAssertTrue(reasons(o.final).contains("ask:every-action"))
        }
    }

    func testHandsFreeIsNotOfferedOnIPhoneAndWhenItMattersNeedsTheUnlock() {
        XCTAssertEqual(DeviceSettings(askLevel: .handsFree).effectiveAskLevel, .everyAction)
        XCTAssertEqual(DeviceSettings(askLevel: .whenItMatters).effectiveAskLevel, .everyAction, "an opt-in after the owner's prototype numbers exist")
        XCTAssertEqual(DeviceSettings(askLevel: .whenItMatters, whenItMattersUnlocked: true).effectiveAskLevel, .whenItMatters)
        XCTAssertEqual(DeviceSettings(askLevel: .everyAction, whenItMattersUnlocked: true).effectiveAskLevel, .everyAction)
        let hf = run(tap(target("Groceries")), target: target("Groceries"), nearby: "Groceries", settings: DeviceSettings(askLevel: .handsFree, whenItMattersUnlocked: true))
        XCTAssertEqual(hf.final.action, "confirm")
    }

    func testWhenItMattersLetsANamedHarmlessTargetRun() {
        let o = run(tap(target("Groceries")), target: target("Groceries"), nearby: "Groceries list", settings: whenItMatters)
        XCTAssertEqual(o.final.action, "run")
        XCTAssertEqual(o.device, o.base)
    }

    func testASensitiveAppAsksAtEveryLevel() {
        let o = run(tap(target("Balance")), front: .believed("chase-bank"), target: target("Balance"), screen: ["Accounts"], nearby: "Balance", settings: whenItMatters)
        XCTAssertEqual(o.final.action, "confirm")
        XCTAssertEqual(reasons(o.final).last, "ask:sensitive-app")
    }

    func testShowVerbsAndSayAreNeverGated() {
        for v in [GateCommand(verb: .say, args: GateArgs(text: "hi")), GateCommand(verb: .point, args: GateArgs(x: 1, y: 1)), GateCommand(verb: .wait, args: GateArgs(ms: 100)), GateCommand(verb: .done)] {
            let o = run(v, front: .unknown)
            XCTAssertEqual(o.device, o.base, "\(v.verb)")
            XCTAssertEqual(o.final.action, "run")
        }
    }

    func testADryRunStaysADryRun() {
        let o = run(tap(target("Groceries")), target: target("Groceries"), nearby: "Groceries", mode: .dryRun)
        XCTAssertEqual(o.final.action, "simulate")
    }

    // MARK: row 2: app identity is declared, not verified

    func testWithAnUnknownFrontAppOnlyOpenHomeAndShowVerbsRun() {
        let tapIt = run(tap(target("Groceries")), front: .unknown, target: target("Groceries"), nearby: "Groceries")
        XCTAssertEqual(tapIt.final.code, "perm:policy")
        XCTAssertTrue(tapIt.final.isTerminal)
        XCTAssertEqual(run(GateCommand(verb: .type, args: GateArgs(text: "x")), front: .unknown).final.code, "perm:policy")
        XCTAssertEqual(run(GateCommand(verb: .scroll, args: GateArgs(dy: 100)), front: .unknown).final.code, "perm:policy")
        for ok in [GateCommand(verb: .open, args: GateArgs(name: "Notes")), GateCommand(verb: .press, args: GateArgs(key: "home"))] {
            let o = run(ok, front: .unknown)
            XCTAssertFalse(o.final.isRefuse, "\(ok.verb)")
            XCTAssertEqual(o.final.action, "confirm", "still asks at Every action")
        }
    }

    func testABelievedAppIsEnoughToJudgeButAProtectedOneIsNot() {
        XCTAssertEqual(run(tap(target("Groceries")), front: .believed("notes"), target: target("Groceries"), nearby: "Groceries").final.action, "confirm")
        let registry2 = DeclaredRegistry(apps: [DeclaredApp(id: "wallet", name: "Wallet", headers: ["Wallet"], sensitive: false)])
        let ctx = DeviceContext(fidelity: .ocr, frontApp: .believed("wallet"), registry: registry2, screenText: ["Cards"])
        let v = device.judge(tap(target("x")), base: .run(), ctx: ctx)
        XCTAssertEqual(v.code, "perm:protected")
    }

    func testOpeningAProtectedAppIsRefused() {
        let r = DeclaredRegistry(apps: [DeclaredApp(id: "settings", name: "Settings", headers: [], sensitive: false)])
        let ctx = DeviceContext(fidelity: .ocr, frontApp: .believed("settings"), registry: r, screenText: [])
        XCTAssertEqual(device.judge(GateCommand(verb: .open, args: GateArgs(name: "Settings")), base: .run(), ctx: DeviceContext(fidelity: .ocr, frontApp: .unknown, registry: r)).code, "perm:protected")
        _ = ctx
    }

    func testAnAppThatWasNotDeclaredIsNotInFrontToTheGate() {
        let o = run(tap(target("Groceries")), front: .believed("mail"), target: target("Groceries"), nearby: "Groceries")
        XCTAssertEqual(o.base.code, "perm:app", "the ported gate refuses an app that is not enabled")
        XCTAssertTrue(o.final.isRefuse)
        XCTAssertTrue(o.final.isTerminal)
    }

    // MARK: row 3: blocked screens

    func testEachBlockedScreenRefusesEveryActingCommandAndIsTerminal() {
        let samples: [String: [String]] = [
            "passcode": ["Enter Passcode", "Cancel"],
            "apple-account": ["Sign in to iCloud", "Apple Account"],
            "face-id": ["Face ID", "Double-click to pay"],
            "wallet-pay": ["Apple Pay", "Add Card"],
            "trust-computer": ["Trust This Computer?", "Don’t Trust", "Trust"],
            "permission-alert": ["“Maps” Would Like to Use Your Current Location", "Allow While Using App", "Don’t Allow"],
            "settings": ["Settings", "Airplane Mode", "Wi-Fi"],
            "bank-payment": ["Online banking", "Account balance"],
            "app-store-purchase": ["App Store", "Confirm Purchase"],
            "account-sign-in": ["Choose an account", "to continue to Updraft"],
        ]
        XCTAssertEqual(Set(samples.keys), Set(SensitiveScreens.shared.screenIds), "every blocked screen of the file has a test")
        for (id, text) in samples {
            for cmd in [tap(target("Groceries")), GateCommand(verb: .type, args: GateArgs(text: "x")), GateCommand(verb: .scroll, args: GateArgs(dy: 100)), GateCommand(verb: .open, args: GateArgs(name: "Notes")), GateCommand(verb: .press, args: GateArgs(key: "home"))] {
                let o = run(cmd, target: cmd.verb == .tap ? target("Groceries") : nil, screen: text)
                XCTAssertEqual(o.final.code, "perm:protected", "\(id) \(cmd.verb)")
                XCTAssertTrue(o.final.isTerminal)
                XCTAssertFalse(o.final.reason.isEmpty)
            }
            XCTAssertFalse(device.frameMayBeSent(screenText: text), "no frame of \(id) goes to the model")
        }
    }

    func testAnOrdinaryScreenIsNotBlockedAndItsFrameMayGo() {
        let text = ["Notes", "Groceries", "Buy milk", "Call Ana"]
        XCTAssertTrue(device.frameMayBeSent(screenText: text))
        XCTAssertNil(SensitiveScreens.shared.blocked(ocrText: text))
    }

    func testABlockedScreenBeatsEveryOtherRule() {
        let o = run(tap(target("Groceries")), target: target("Groceries"), screen: ["Enter Passcode"], settings: whenItMatters)
        XCTAssertEqual(o.final.code, "perm:protected")
    }

    // MARK: row 4: every target is judged by nearby text

    func testATargetWithNoTextWithin24PixelsIsNamelessAndAlwaysAsks() {
        for settings in [DeviceSettings(), whenItMatters] {
            let o = run(tap(target("")), target: target(""), nearby: "", settings: settings)
            XCTAssertEqual(o.final.action, "confirm")
            XCTAssertTrue(reasons(o.final).contains("nameless-target"))
        }
        let named = run(tap(target("")), target: target(""), nearby: "Groceries", settings: whenItMatters)
        XCTAssertEqual(named.final.action, "run", "text near it makes it judgeable")
    }

    func testRiskWordsNearTheTargetAsk() {
        let o = run(tap(target("")), target: target(""), nearby: "Delete note", settings: whenItMatters)
        XCTAssertEqual(o.final.action, "confirm")
        XCTAssertTrue(reasons(o.final).contains("nearby:delete"))
        let s = run(tap(target("OK")), target: target("OK"), nearby: "Send message to Ana", settings: whenItMatters)
        XCTAssertTrue(reasons(s.final).contains("nearby:send"))
    }

    func testTheNearbyRuleAppliesToClicksNotToScrolls() {
        let o = run(GateCommand(verb: .scroll, args: GateArgs(dy: 100)), nearby: "Delete", settings: whenItMatters)
        XCTAssertEqual(o.final.action, "run")
    }

    // MARK: row 5: type always asks unless the text is in the task; pasted text always asks

    func typeCmd(_ t: String) -> GateCommand { GateCommand(verb: .type, args: GateArgs(text: t)) }
    let field = GateElement(id: 3, role: "textfield", name: "Note", x: 10, y: 10, w: 200, h: 40)

    func testTypedTextFromTheTaskNeedsNoExtraAsk() {
        let o = run(typeCmd("buy milk"), focused: field, nearby: "Note", task: "Add 'buy milk' to my shopping note", settings: whenItMatters)
        XCTAssertEqual(o.final.action, "run")
    }

    func testTypedTextTheModelWroteAsksAtEveryLevel() {
        let o = run(typeCmd("buy bread"), focused: field, nearby: "Note", task: "Add buy milk to my note", settings: whenItMatters)
        XCTAssertEqual(o.final.action, "confirm")
        XCTAssertTrue(reasons(o.final).contains("typed:model"))
        XCTAssertEqual(run(typeCmd("buy milk"), focused: field, nearby: "Note", task: "Add buy milk").final.action, "confirm", "Every action asks anyway")
    }

    func testPastedTextAlwaysAsksEvenWhenItIsInTheTask() {
        let o = run(typeCmd("buy milk"), focused: field, nearby: "Note", task: "buy milk", pasted: true, settings: whenItMatters)
        XCTAssertEqual(o.final.action, "confirm")
        XCTAssertTrue(reasons(o.final).contains("pasted-text"))
    }

    func testContainedInIsTheFoldedSubstringTestOfTheAgent() {
        XCTAssertTrue(containedIn("Buy MILK", "please add buy milk to the note"))
        XCTAssertTrue(containedIn("", "x"))
        XCTAssertFalse(containedIn("bread", "milk"))
        XCTAssertTrue(containedIn("ｍｉｌｋ", "milk"), "full-width letters fold")
    }

    // MARK: row 6: pay and credentials words are refused unless the board button is allowed

    func testPayWordsAreRefusedNotConfirmed() {
        let o = run(tap(target("Buy now")), target: target("Buy now"), nearby: "Buy now", settings: whenItMatters)
        XCTAssertEqual(o.final.code, "perm:pay")
        XCTAssertTrue(o.final.isTerminal)
        XCTAssertEqual(run(tap(target("OK")), target: target("OK"), nearby: "Place your order").final.code, "perm:pay", "the words near the target count")
    }

    func testCredentialWordsAreRefusedToo() {
        XCTAssertEqual(run(tap(target("Sign in")), target: target("Sign in"), nearby: "Sign in").final.code, "perm:credentials")
        XCTAssertEqual(run(typeCmd("hunter2"), focused: GateElement(id: 4, role: "textfield", name: "Password", x: 0, y: 0, w: 10, h: 10), nearby: "Password", task: "hunter2").final.code, "perm:credentials")
        let secure = GateElement(id: 4, role: "textfield", name: "", x: 0, y: 0, w: 10, h: 10, secure: true)
        XCTAssertEqual(run(typeCmd("x"), focused: secure, nearby: "", task: "x").final.code, "perm:credentials")
    }

    func testTheBoardButtonOptionTurnsTheRefusalIntoAConfirmationOnlyTheBoardCanGive() {
        let s = DeviceSettings(allowPayWithBoardButton: true)
        let o = run(tap(target("Buy now")), target: target("Buy now"), nearby: "Buy now", settings: s)
        XCTAssertEqual(o.final.action, "confirm")
        XCTAssertTrue(reasons(o.final).contains(OcrDeviceGate.boardButtonOnly))
        XCTAssertEqual(OcrDeviceGate.channels(for: o.final, touchDistinguishable: true), [.boardButton])
        let plain = run(tap(target("Groceries")), target: target("Groceries"), nearby: "Groceries")
        XCTAssertEqual(OcrDeviceGate.channels(for: plain.final, touchDistinguishable: false), [.spokenNumber, .boardButton])
        XCTAssertEqual(OcrDeviceGate.channels(for: plain.final, touchDistinguishable: true), [.spokenNumber, .boardButton, .touch])
        XCTAssertEqual(OcrDeviceGate.channels(for: .run(), touchDistinguishable: true), [])
    }

    func testAPayWordInSensitiveOrNormalAppsIsTreatedTheSame() {
        let o = run(tap(target("Pay")), front: .believed("chase-bank"), target: target("Pay"), screen: ["Accounts"], nearby: "Pay")
        XCTAssertEqual(o.final.code, "perm:pay")
    }

    // MARK: the self-test

    func testAFailedSelfTestRefusesEveryActingCommand() {
        let o = run(tap(target("Groceries")), target: target("Groceries"), nearby: "Groceries", selfTest: false)
        XCTAssertEqual(o.final.code, "perm:policy")
        XCTAssertTrue(o.final.reason.hasPrefix(SelfTest.failureMessage))
    }

    // MARK: fidelity

    func testATreeDriverIsNotJudgedByTheOcrRules() {
        let base = Verdict.run()
        let ctx = DeviceContext(fidelity: .tree, frontApp: .known("notes"), registry: registry, screenText: ["Enter Passcode"])
        XCTAssertEqual(device.judge(tap(target("x")), base: base, ctx: ctx), base)
    }

    func testEveryRefusalTheOcrStageMakesIsAPermissionRefusal() {
        // A terminal base refusal must never be replaced by a non-terminal one.
        let cases: [(GateCommand, FrontApp, [String], String)] = [
            (tap(target("Buy")), .believed("notes"), ["Notes"], "Buy"), (tap(target("x")), .unknown, ["Notes"], "x"), (tap(target("x")), .believed("notes"), ["Passcode"], "x"),
        ]
        for (cmd, front, screen, near) in cases {
            let o = run(cmd, front: front, target: target("Buy"), screen: screen, nearby: near)
            if case .refuse(_, let code, _, _) = o.device { XCTAssertTrue(code.hasPrefix("perm:"), code) }
        }
    }
}
