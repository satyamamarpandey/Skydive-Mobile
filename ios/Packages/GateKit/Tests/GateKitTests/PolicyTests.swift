import XCTest
import GuideCore
@testable import GateKit

final class PermissionsTests: XCTestCase {
    let policy = PracticePolicy()

    func testEverythingIsOffUntilTheUserTurnsItOn() {
        let p = policy.defaultPermissions()
        XCTAssertFalse(p.appEnabled("notes"))
        XCTAssertFalse(p.can(policy.registry, "notes", .act))
        XCTAssertTrue(p.device.microphone)
        XCTAssertFalse(p.device.liveCamera)
        XCTAssertFalse(p.allowUnlisted)
    }

    func testSwitchingAnAppOnGrantsOnlyWhatDefaultOnLists() {
        let p = policy.setApp(Permissions(), "messages", true)
        XCTAssertTrue(p.can(policy.registry, "messages", .read))
        XCTAssertTrue(p.can(policy.registry, "messages", .act))
        XCTAssertFalse(p.can(policy.registry, "messages", .send), "a high-risk capability is never on by default")
        XCTAssertEqual(p.rev, 1)
    }

    func testSwitchingAnAppOffClearsEveryCapability() {
        var p = policy.setApp(Permissions(), "messages", true)
        p = policy.setCap(p, "messages", .send, true)
        XCTAssertTrue(p.can(policy.registry, "messages", .send))
        p = policy.setApp(p, "messages", false)
        XCTAssertFalse(p.appEnabled("messages"))
        XCTAssertEqual(p.apps["messages"]?.caps["send"], false)
    }

    func testACapabilityAnAppDoesNotOfferCannotBeSwitchedOn() {
        let p = policy.setApp(Permissions(), "weather", true)
        XCTAssertEqual(policy.setCap(p, "weather", .pay, true), p)
        XCTAssertFalse(p.can(policy.registry, "weather", .pay))
    }

    func testAnUnknownAppIsIgnored() {
        let p = Permissions()
        XCTAssertEqual(policy.setApp(p, "bank", true), p)
    }

    func testNormalizeDropsWhatItDoesNotKnowAndNeverTrustsStoredCapsOfAnOffApp() throws {
        let raw = try JSONParser.parse("""
        {"rev": 3, "practice": {"notes": {"enabled": false, "caps": {"act": true, "delete": true}}, "bank": {"enabled": true, "caps": {"act": true}}},
         "real": {"__proto__": {"name": "x"}, "Bad Key": {"name": "y"}, "ok-app": {"name": "Ok", "enabled": true, "caps": {"speak": true}}},
         "device": {"microphone": false, "liveCamera": "yes"}, "allowUnlisted": 1}
        """)
        let p = policy.normalize(raw)
        XCTAssertEqual(p.apps.keys, ["notes"])
        XCTAssertEqual(p.apps["notes"]?.caps["act"], false)
        XCTAssertEqual(p.real.keys, ["ok-app"])
        XCTAssertFalse(p.device.microphone)
        XCTAssertFalse(p.device.liveCamera, "only true turns the live camera on")
        XCTAssertFalse(p.allowUnlisted)
        XCTAssertEqual(p.rev, 3)
    }

    func testNormalizeIsTotal() {
        for raw in [JSONValue.null, .string("x"), .number(4), .array([.null]), .object([])] { XCTAssertEqual(policy.normalize(raw), Permissions()) }
    }

    func testRevokeAllTurnsEverythingOffAndKeepsTheList() {
        var p = policy.allowAll()
        p = policy.addRealApp(p, name: "WhatsApp", catalogId: "whatsapp", nowMs: 5)
        let r = policy.revokeAll(p)
        XCTAssertTrue(policy.enabledIds(r).isEmpty)
        XCTAssertEqual(r.real["whatsapp"]?.enabled, false)
        XCTAssertFalse(r.device.microphone)
        XCTAssertEqual(r.apps.count, 6)
    }

    func testTheModelViewHidesWhatTheAppMayNotShow() throws {
        let screen = try JSONParser.parse(#"{"appId": "messages", "elements": [{"id": 1, "name": "Ava: secret", "sens": true, "value": "v"}, {"id": 2, "name": "Send"}]}"#)
        let off = policy.viewScreen(screen, Permissions())!
        XCTAssertEqual(off["blocked"]?.boolValue, true)
        XCTAssertEqual(off["elements"]?.arrayValue?.count, 0)
        let noRead = policy.viewScreen(screen, policy.setCap(policy.setApp(Permissions(), "messages", true), "messages", .read, false))!
        XCTAssertEqual(noRead["redacted"]?.boolValue, true)
        XCTAssertEqual(noRead["elements"]?.arrayValue?.first?["name"]?.stringValue, "[hidden]")
        XCTAssertNil(noRead["elements"]?.arrayValue?.first?["value"])
        XCTAssertEqual(noRead["elements"]?.arrayValue?.last?["name"]?.stringValue, "Send")
    }

    func testTheAccessSummaryNamesWhatIsAndIsNotPermitted() {
        let p = policy.setApp(Permissions(), "notes", true)
        let s = policy.accessSummary(p)
        XCTAssertTrue(s.contains("Notes (read content, tap, type and scroll)"))
        XCTAssertTrue(s.contains("Not permitted, do not open or use: Directory, Messages"))
    }

    func testIsoStringIsJavaScriptsToISOString() {
        XCTAssertEqual(isoString(1_700_000_000_000), "2023-11-14T22:13:20.000Z")
        XCTAssertEqual(isoString(0), "1970-01-01T00:00:00.000Z")
        XCTAssertEqual(isoString(951_782_400_123), "2000-02-29T00:00:00.123Z")
    }

    func testOrderedMapKeepsInsertionOrderLikeAJavaScriptObject() {
        var m = OrderedMap<Int>()
        m["b"] = 1; m["a"] = 2; m["b"] = 3
        XCTAssertEqual(m.keys, ["b", "a"])
        m["b"] = nil
        XCTAssertEqual(m.keys, ["a"])
    }
}

final class DeclaredRegistryTests: XCTestCase {
    func registry(_ names: [String]) -> DeclaredRegistry {
        var r = DeclaredRegistry()
        for n in names { r = r.declaring(n).0 }
        return r
    }

    func testAnAppIsKnownOnlyByTheNameThePersonGave() {
        let r = registry(["Notes", "Messages"])
        XCTAssertEqual(r.resolveApp("notes"), .app("notes"))
        XCTAssertEqual(r.resolveApp("  MESSAGES "), .app("messages"))
        XCTAssertNil(r.resolveApp("Mail"), "an app that was not declared resolves to nothing")
        XCTAssertNil(r.resolveApp(""))
    }

    func testTheLauncherIsAlwaysThere() {
        let r = registry([])
        for n in ["home", "Home Screen", "launcher"] { XCTAssertEqual(r.resolveApp(n), .home) }
        XCTAssertTrue(r.offers("home", .pay))
        XCTAssertEqual(r.label("home"), "Home")
    }

    func testDeclaredAppsOfferEveryCapabilityAndUndeclaredOnesNone() {
        let r = registry(["Notes"])
        for c in Cap.allCases { XCTAssertTrue(r.offers("notes", c)) }
        XCTAssertFalse(r.offers("mail", .act))
    }

    func testProtectedAppsCannotBeDeclared() {
        var r = DeclaredRegistry()
        for name in ["Settings", "Wallet", "App Store", "Updraft", "Passwords", "Ajustes", "设置", "Einstellungen", "Sеttings"] {
            let (next, result) = r.declaring(name)
            XCTAssertEqual(result, .refusedProtected, name)
            r = next
        }
        XCTAssertTrue(r.apps.isEmpty)
    }

    func testBanksAndPasswordManagersAreSensitive() {
        let r = registry(["Chase Bank", "1Password", "Notes"])
        XCTAssertEqual(r.category("chase-bank"), .sensitive)
        XCTAssertEqual(r.category("1password"), .sensitive)
        XCTAssertEqual(r.category("notes"), .normal)
        XCTAssertEqual(r.declaring("Photos", markSensitive: true).0.category("photos"), .sensitive)
    }

    func testAnAppThatWasNotDeclaredIsNeverNormal() {
        XCTAssertEqual(registry(["Notes"]).category("mail"), .protected)
    }

    func testANameIsCleanedAndDuplicatesAreRefused() {
        var r = DeclaredRegistry()
        var res: DeclareResult
        (r, res) = r.declaring("  No\u{202E}tes\u{200B}  ")
        guard case .added(let app) = res else { return XCTFail("\(res)") }
        XCTAssertEqual(app.name, "Notes")
        (r, res) = r.declaring("notes")
        guard case .alreadyDeclared = res else { return XCTFail("\(res)") }
        (_, res) = r.declaring("   \u{200B} ")
        XCTAssertEqual(res, .refusedInvalid)
    }

    func testTwoNamesWithTheSameSlugGetDifferentIds() {
        let r = registry(["My App", "My-App!"])
        XCTAssertEqual(r.ids, ["my-app", "my-app-2"])
        XCTAssertEqual(r.resolveApp("my app"), .app("my-app"))
        XCTAssertEqual(r.resolveApp("my-app!"), .app("my-app-2"))
    }

    func testNoMoreThanSixtyApps() {
        var r = DeclaredRegistry()
        for i in 0..<DeclaredRegistry.maxApps { r = r.declaring("App number \(i)").0 }
        XCTAssertEqual(r.apps.count, 60)
        XCTAssertEqual(r.declaring("One more").1, .refusedFull)
    }

    func testTheHeadersIncludeTheNameFirst() {
        let (_, res) = DeclaredRegistry().declaring("Notes", headers: ["All iCloud", "Notes"])
        guard case .added(let app) = res else { return XCTFail() }
        XCTAssertEqual(app.headers, ["Notes", "All iCloud"])
    }

    func testTheGateAsksTheDeclaredRegistryWhoIsAllowedToBeOpened() {
        let r = registry(["Notes"])
        let gate = SafetyGate(registry: r)
        var p = Permissions()
        p = DeclaredPolicy(registry: r).setApp(p, "notes", enabled: true)
        let open = GateCommand(verb: .open, args: GateArgs(name: "Notes"))
        XCTAssertEqual(gate.gate(open, GateContext(mode: .drive, policy: p, app: "home")).action, "run")
        let other = GateCommand(verb: .open, args: GateArgs(name: "Mail"))
        // an app that was not declared resolves to nothing: the gate treats it like the launcher and the device stage refuses what it cannot place
        XCTAssertEqual(gate.gate(other, GateContext(mode: .drive, policy: p, app: "home")).action, "run")
        XCTAssertNil(r.resolveApp("Mail"))
    }
}

final class DeclaredPolicyTests: XCTestCase {
    func make() -> (DeclaredPolicy, DeclaredRegistry) {
        var r = DeclaredRegistry()
        for n in ["Notes", "Chase Bank"] { r = r.declaring(n).0 }
        return (DeclaredPolicy(registry: r), r)
    }

    func testAnAppSwitchedOnGetsReadAndAct() {
        let (pol, r) = make()
        let p = pol.setApp(Permissions(), "notes", enabled: true)
        XCTAssertTrue(p.can(r, "notes", .read)); XCTAssertTrue(p.can(r, "notes", .act)); XCTAssertFalse(p.can(r, "notes", .send))
    }

    func testASensitiveAppNeedsTheDeviceCredentialAndStartsWithoutRead() {
        let (pol, r) = make()
        XCTAssertEqual(pol.setApp(Permissions(), "chase-bank", enabled: true), Permissions(), "no credential, no change")
        let p = pol.setApp(Permissions(), "chase-bank", enabled: true, credentialOk: true)
        XCTAssertTrue(p.can(r, "chase-bank", .act))
        XCTAssertFalse(p.can(r, "chase-bank", .read))
        XCTAssertEqual(pol.setCap(p, "chase-bank", .read, true), p, "read in a sensitive app needs the credential too")
        XCTAssertTrue(pol.setCap(p, "chase-bank", .read, true, credentialOk: true).can(r, "chase-bank", .read))
    }

    func testAnUndeclaredAppCannotBeEnabledAndNormalizeDropsIt() throws {
        let (pol, _) = make()
        XCTAssertEqual(pol.setApp(Permissions(), "mail", enabled: true), Permissions())
        let raw = try JSONParser.parse(#"{"practice": {"mail": {"enabled": true, "caps": {"act": true}}, "notes": {"enabled": true, "caps": {"act": true, "bogus": true}}}}"#)
        let p = pol.normalize(raw)
        XCTAssertEqual(p.apps.keys, ["notes"])
        XCTAssertEqual(p.apps["notes"]?.caps.count, Cap.allCases.count)
        XCTAssertNil(p.apps["notes"]?.caps["bogus"])
    }

    func testRevokeAllKeepsTheListAndTurnsDevicesOff() {
        let (pol, _) = make()
        var p = pol.setApp(Permissions(), "notes", enabled: true)
        p = pol.revokeAll(p)
        XCTAssertFalse(p.appEnabled("notes"))
        XCTAssertFalse(p.device.microphone)
        XCTAssertEqual(p.apps.keys, ["notes"])
    }

    func testTheAccessSummaryListsOnlyDeclaredEnabledApps() {
        let (pol, _) = make()
        XCTAssertEqual(pol.accessSummary(Permissions()), "Apps you may use: none.")
        XCTAssertEqual(pol.accessSummary(pol.setApp(Permissions(), "notes", enabled: true)), "Apps you may use: Notes (read content, tap, type and scroll).")
    }
}
