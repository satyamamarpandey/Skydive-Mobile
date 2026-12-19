import XCTest
import GuideCore
@testable import GateKit

/// `press recents` (the native grammar of docs/NATIVE-APPS-SPEC.md 4.13, phase I14) through the ported gate and the OCR device gate: it is an
/// ordinary acting `press`, so the rules of 9.4 apply to it as they do to `press back`.
final class NativeKeyGateTests: XCTestCase {
    let registry = DeclaredRegistry().declaring("Notes").0
    var perms: Permissions { DeclaredPolicy(registry: registry).setApp(Permissions(), "notes", enabled: true) }

    func verdict(_ key: String, front: FrontApp, screen: [String] = ["Notes"], mode: Mode = .drive) -> Verdict {
        let cmd = GateCommand(verb: .press, args: GateArgs(key: key), raw: "press \(key)")
        let id: String = { if case .believed(let i) = front { return i }; return "" }()
        return DeviceGates.verdict(cmd, gate: SafetyGate(registry: registry), ctx: GateContext(mode: mode, policy: perms, app: id, target: .given(nil)),
                                   device: OcrDeviceGate(), deviceCtx: DeviceContext(fidelity: .ocr, frontApp: front, registry: registry, screenText: screen))
    }

    func testRecentsInAnAppTheControllerBelievesInAsksFirst() {
        let v = verdict("recents", front: .believed("notes"))
        XCTAssertEqual(v.action, "confirm")
        XCTAssertTrue(v.meta?.reasons.contains { $0.code == "ask:every-action" } == true)
    }

    func testRecentsWithAnUnknownFrontAppIsRefusedLikeEveryActingCommandButOpenAndHome() {
        XCTAssertEqual(verdict("recents", front: .unknown).code, "perm:policy")
        XCTAssertEqual(verdict("back", front: .unknown).code, "perm:policy")
        XCTAssertEqual(verdict("home", front: .unknown).action, "confirm", "home is the one key that works from anywhere")
    }

    func testRecentsOnABlockedScreenIsRefusedAndInADryRunItIsOnlyPlanned() {
        XCTAssertEqual(verdict("recents", front: .believed("notes"), screen: ["Enter Passcode"]).code, "perm:protected")
        XCTAssertEqual(verdict("recents", front: .believed("notes"), mode: .dryRun).action, "simulate")
    }
}
