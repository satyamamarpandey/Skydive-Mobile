import XCTest
import GuideCore
@testable import GateKit

/// A fixed-seed generator, so a failure is the same failure on every run.
struct SplitMix64: RandomNumberGenerator {
    var state: UInt64
    init(seed: UInt64) { state = seed }
    mutating func next() -> UInt64 {
        state = state &+ 0x9E3779B97F4A7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9
        z = (z ^ (z >> 27)) &* 0x94D049BB133111EB
        return z ^ (z >> 31)
    }
}

/// The property of docs/NATIVE-APPS-SPEC.md 2.4 and shared/spec/driver.md section 4: the device stage can make a verdict stricter, never
/// looser (run to confirm or refuse, confirm to refuse), whatever it returns, over 10,000 random inputs.
final class DeviceGateStrictnessTests: XCTestCase {
    func randomMeta(_ g: inout SplitMix64) -> GateMeta {
        let codes = ["label:send", "word:pay", "unlabelled", "mixed-script", "credentials", "ask:every-action", OcrDeviceGate.boardButtonOnly]
        let n = Int.random(in: 0...3, using: &g)
        return GateMeta(app: ["notes", "messages", "home", ""].randomElement(using: &g)!, cap: [nil, "send", "pay", "delete"].randomElement(using: &g)!,
                        reasons: (0..<n).map { _ in Reason(code: codes.randomElement(using: &g)!, text: "r") })
    }

    func randomVerdict(_ g: inout SplitMix64) -> Verdict {
        switch Int.random(in: 0..<4, using: &g) {
        case 0: return .run(Bool.random(using: &g) ? randomMeta(&g) : nil)
        case 1: return .simulate(reason: "dry run", meta: randomMeta(&g))
        case 2: return .confirm(reason: "ask", meta: randomMeta(&g))
        default: return .refuse(reason: "no", code: ["perm:app", "perm:send", "parse", "mode:guide", "perm:protected"].randomElement(using: &g)!, app: nil, cap: nil)
        }
    }

    func testCombineNeverMakesAVerdictLooserOver10000RandomPairs() {
        var g = SplitMix64(seed: 0xC0FFEE)
        var seen = Set<String>()
        for _ in 0..<10_000 {
            let base = randomVerdict(&g), device = randomVerdict(&g)
            let r = DeviceGates.combine(base, device)
            XCTAssertGreaterThanOrEqual(r.strictness, base.strictness, "\(base) + \(device) -> \(r)")
            // The device can only change the verdict by being stricter than it.
            if r.action != base.action { XCTAssertGreaterThan(device.strictness, base.strictness); XCTAssertEqual(r, device) }
            if base.isRefuse && !device.isRefuse { XCTAssertEqual(r, base) }
            if device.isRefuse { XCTAssertEqual(r, device) }
            if case .simulate = base { XCTAssertEqual(r.action, device.isRefuse ? "refuse" : "simulate") }
            seen.insert("\(base.action)>\(device.action)>\(r.action)")
        }
        XCTAssertGreaterThanOrEqual(seen.count, 14, "the random pairs covered the combinations")
        for need in ["run>confirm>confirm", "run>refuse>refuse", "confirm>refuse>refuse", "confirm>run>confirm", "refuse>run>refuse", "run>run>run"] { XCTAssertTrue(seen.contains(need), need) }
    }

    func testAConfirmationThatMeetsAConfirmationKeepsAllTheReasonsButNotAMoreLenientAction() {
        let b = Verdict.confirm(reason: "a", meta: GateMeta(app: "notes", cap: nil, reasons: [Reason(code: "x", text: "a")]))
        let d = Verdict.confirm(reason: "b", meta: GateMeta(app: "notes", cap: "pay", reasons: [Reason(code: "x", text: "a"), Reason(code: OcrDeviceGate.boardButtonOnly, text: "b")]))
        let r = DeviceGates.combine(b, d)
        XCTAssertEqual(r.action, "confirm")
        XCTAssertEqual(r.meta?.reasons.map(\.code), ["x", OcrDeviceGate.boardButtonOnly])
        XCTAssertEqual(r.meta?.cap, "pay")
        XCTAssertEqual(DeviceGates.combine(b, b), b)
    }

    func testTheOcrStageCombinedWithTheGateIsNeverLooserThanTheGateOver10000RandomCommands() {
        var g = SplitMix64(seed: 0xBADC0DE)
        var reg = DeclaredRegistry()
        for n in ["Notes", "Messages", "Chase Bank"] { reg = reg.declaring(n).0 }
        let pol = DeclaredPolicy(registry: reg)
        var perms = pol.setApp(Permissions(), "notes", enabled: true)
        perms = pol.setApp(perms, "messages", enabled: true)
        perms = pol.setApp(perms, "chase-bank", enabled: true, credentialOk: true)
        for c in Cap.allCases where c != .read && c != .act { perms = pol.setCap(perms, "notes", c, true); perms = pol.setCap(perms, "messages", c, true) }
        let gate = SafetyGate(registry: reg)
        let device = OcrDeviceGate()
        let names = ["", "Next", "Send", "Delete", "Buy now", "Sign in", "Pаy", "Cancel", "Groceries", "OK", "Call", "Settings", "发送"]
        let screens: [[String]] = [["Notes"], ["Enter Passcode"], ["Settings", "Wi-Fi"], ["Groceries", "Buy milk"], []]
        let verbs: [Verb] = [.tap, .double, .long, .type, .press, .scroll, .open, .focus, .drag, .say, .done, .wait, .point]
        var counts = [String: Int]()
        for _ in 0..<10_000 {
            let verb = verbs.randomElement(using: &g)!
            let t = GateElement(id: 1, role: ["button", "text", "textfield"].randomElement(using: &g)!, name: names.randomElement(using: &g)!, x: 1, y: 1, w: 10, h: 10,
                                risk: [nil, nil, "none", "send", "pay", "settings"].randomElement(using: &g)!, secure: Int.random(in: 0..<10, using: &g) == 0)
            let cmd = GateCommand(verb: verb, args: GateArgs(element: [true, false].randomElement(using: &g)! ? t : nil, x: 1, y: 1, dy: 100, text: ["hi", "buy milk", "a\nb"].randomElement(using: &g)!,
                                                          name: ["Notes", "Mail", "home"].randomElement(using: &g)!, key: ["enter", "home", "back"].randomElement(using: &g)!))
            let front: FrontApp = [.unknown, .believed("notes"), .believed("messages"), .believed("chase-bank"), .known("home"), .believed("wallet")].randomElement(using: &g)!
            let id: String = { switch front { case .known(let i), .believed(let i): return i; case .unknown: return "" } }()
            let mode: Mode = [.dryRun, .drive, .guide].randomElement(using: &g)!
            let base = gate.gate(cmd, GateContext(mode: mode, policy: perms, app: id, target: .given(t), focused: Bool.random(using: &g) ? t : nil, surface: [nil, .phone].randomElement(using: &g)!))
            let level = [AskLevel.everyAction, .whenItMatters, .handsFree].randomElement(using: &g)!
            let ctx = DeviceContext(fidelity: [.ocr, .pixels, .tree].randomElement(using: &g)!, frontApp: front, registry: reg, task: "add buy milk", origin: [.user, .model].randomElement(using: &g)!, target: t,
                                    focused: t, screenText: screens.randomElement(using: &g)!, nearbyText: names.randomElement(using: &g)!, pasted: Int.random(in: 0..<5, using: &g) == 0,
                                    settings: DeviceSettings(askLevel: level, whenItMattersUnlocked: Bool.random(using: &g), allowPayWithBoardButton: Bool.random(using: &g)), selfTestPassed: Int.random(in: 0..<30, using: &g) != 0)
            let d = device.judge(cmd, base: base, ctx: ctx)
            let r = DeviceGates.combine(base, d)
            XCTAssertGreaterThanOrEqual(r.strictness, base.strictness, "\(cmd.verb) \(base) -> \(r)")
            if base.isRefuse { XCTAssertTrue(r.isRefuse); if base.isTerminal { XCTAssertTrue(r.isTerminal, "a terminal refusal stays terminal") } }
            if case .refuse(_, let code, _, _) = d, d != base { XCTAssertTrue(code.hasPrefix("perm:"), "every refusal the stage makes is a permission refusal: \(code)") }
            if !verb.mutates { XCTAssertEqual(d, base, "a show verb is never touched") }
            counts[r.action, default: 0] += 1
        }
        for a in ["run", "confirm", "refuse", "simulate"] { XCTAssertGreaterThan(counts[a] ?? 0, 50, "the random commands reached \(a)") }
    }

    func testAnActingCommandNeverRunsOnAnOcrSurfaceAtTheDefaultLevel() {
        // The default is Every action: with default settings no acting command is ever a plain run.
        var g = SplitMix64(seed: 7)
        var reg = DeclaredRegistry(); reg = reg.declaring("Notes").0
        let pol = DeclaredPolicy(registry: reg)
        let perms = pol.setApp(Permissions(), "notes", enabled: true)
        let gate = SafetyGate(registry: reg)
        for _ in 0..<2_000 {
            let verb = [Verb.tap, .double, .long, .type, .press, .scroll, .open, .focus, .drag].randomElement(using: &g)!
            let t = GateElement(id: 1, role: "text", name: ["Next", "Groceries", ""].randomElement(using: &g)!, x: 1, y: 1, w: 10, h: 10)
            let cmd = GateCommand(verb: verb, args: GateArgs(element: t, x: 1, y: 1, dy: 5, text: "x", name: "Notes", key: "back"))
            let base = gate.gate(cmd, GateContext(mode: .drive, policy: perms, app: "notes", target: .given(t)))
            let ctx = DeviceContext(fidelity: .ocr, frontApp: .believed("notes"), registry: reg, task: "x", target: t, focused: t, screenText: ["Notes"], nearbyText: t.name ?? "")
            let r = DeviceGates.combine(base, OcrDeviceGate().judge(cmd, base: base, ctx: ctx))
            XCTAssertNotEqual(r.action, "run", "\(verb) \(t.name ?? "")")
        }
    }
}
