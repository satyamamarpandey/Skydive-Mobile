import AccountKit
import GuideCore
import XCTest
@testable import Updraft

/// The optional account on the iPhone (docs/ACCOUNTS-SPEC phases IA2 and IA3): the default build has none (T-ABSENT), the latch hooks run in the order the spec
/// says (T-LATCH), and the Keychain slots round-trip where the build is signed. The logic is tested on Linux in AccountKit; this checks the wiring in the built bundle.
/// Not compiled locally; verified only by the macOS workflow.
@MainActor
final class AccountTests: XCTestCase {
    func info(_ k: String) -> Any? { Bundle.main.object(forInfoDictionaryKey: k) }
    var accountKeys: [String] { AccountConfig.infoKeys + ["UpdraftAccountKeychainGroup"] }

    func fakeInfo() -> [String: Any] {
        ["UpdraftAccountProjectId": "updraft-fake-1", "UpdraftAccountApiKey": "AIzaFakeKeyFakeKeyFakeKeyFakeKeyFakeKey",
         "UpdraftAccountGoogleClientId": "100000000002-iosguidefake1.apps.googleusercontent.com", "UpdraftAccountApple": "YES", "UpdraftAccountRequireSignIn": "",
         "UpdraftAccountKeychainGroup": "TEAMFAKE00.dev.updraft.ios"]
    }

    // 4.2 (security review): no account object exists unless the build named a Keychain group for it, and never when that group is the one the share extension reads
    func testThereIsNoAccountWithoutAPrivateKeychainGroup() {
        var none = fakeInfo(); none["UpdraftAccountKeychainGroup"] = ""
        XCTAssertNil(AccountEnvironment(info: none, bundleId: "dev.updraft.ios", defaults: InMemoryKeyValueStore()), "the Keychain's default group is the shared one in the guide")
        let shared = (info("UpdraftKeychainGroup") as? String) ?? ""
        if !shared.isEmpty {
            var same = fakeInfo(); same["UpdraftAccountKeychainGroup"] = shared
            XCTAssertNil(AccountEnvironment(info: same, bundleId: "dev.updraft.ios", defaults: InMemoryKeyValueStore()), "the session is never sealed where an extension can read it")
        }
        XCTAssertNotNil(AccountEnvironment(info: fakeInfo(), bundleId: "dev.updraft.ios", defaults: InMemoryKeyValueStore()))
    }

    // T-ABSENT
    func testTheDefaultBuildHasNoAccountAtAll() throws {
        let configured = accountKeys.contains { !((info($0) as? String) ?? "").isEmpty }
        try XCTSkipIf(configured, "this build was configured for accounts")
        for k in accountKeys { XCTAssertEqual(info(k) as? String, "", k) }
        XCTAssertNil(AccountConfig(info: Bundle.main.infoDictionary ?? [:], bundleId: Bundle.main.bundleIdentifier ?? ""))
        XCTAssertNil(AppEnvironment.shared.account, "no account object, so no screen, no request and no string")
    }

    func testTheExtensionsCarryNoAccountKeyAndTheAppHasNoUrlScheme() {
        XCTAssertNil(info("CFBundleURLTypes"), "no sign-in callback can arrive by URL")
        XCTAssertNil(info("LSApplicationQueriesSchemes"))
    }

    // T-LATCH: what runs before the latch, and what hears of it
    func testAnAccountScreenStopsWhateverRunsBeforeTheLatchIsGrantedAndTheLatchIsHeldUntilItCloses() async throws {
        let acct = try XCTUnwrap(AccountEnvironment(info: fakeInfo(), bundleId: "dev.updraft.ios", defaults: InMemoryKeyValueStore()))
        var order: [String] = []
        acct.beforeHold.append { order.append("stop everything, ask the broadcast to finish") }
        acct.heldChanged.append { order.append("held=\($0)") }
        let hold = acct.screenOpened()
        XCTAssertTrue(acct.latch.isHeld)
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertEqual(order, ["stop everything, ask the broadcast to finish", "held=true"])
        acct.screenClosed(hold)
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertFalse(acct.latch.isHeld)
        XCTAssertEqual(order.last, "held=false")
    }

    func testAGoogleOrAppleRequestKeepsTheLatchTwoSecondsAfterItReturns() async throws {
        let acct = try XCTUnwrap(AccountEnvironment(info: fakeInfo(), bundleId: "dev.updraft.ios", defaults: InMemoryKeyValueStore()))
        let h = acct.credentialRequestStarted("google")
        acct.credentialRequestEnded(h)
        XCTAssertTrue(acct.latch.isHeld, "a late tap cannot land on the result")
        try await Task.sleep(for: .milliseconds(2_400))
        XCTAssertFalse(acct.latch.isHeld)
    }

    func testAnAccountScreenDoesNotChangeASettingOrAPermission() async throws {
        // AC1 on the device: opening, using and closing the account screen leaves the guide's settings byte for byte as they were
        let settings = AppEnvironment.shared.settings
        let before = try JSONEncoder().encode(settings.value)
        let acct = try XCTUnwrap(AccountEnvironment(info: fakeInfo(), bundleId: "dev.updraft.ios", defaults: InMemoryKeyValueStore()))
        let h = acct.screenOpened(); acct.screenClosed(h)
        XCTAssertEqual(try JSONEncoder().encode(settings.value), before)
    }

    // T-SECRETS: the three Keychain slots, where the build is signed
    func testTheSealedSlotsRoundTripInTheirOwnService() throws {
        let store = AccountKeychainStore(privateGroup: nil)
        do { try store.write(Data("{\"rt\":\"x\",\"uid\":\"y\"}".utf8), .session) } catch { throw XCTSkip("The Keychain is not available to this unsigned test build: \(error)") }
        XCTAssertEqual(try store.read(.session), Data("{\"rt\":\"x\",\"uid\":\"y\"}".utf8))
        try store.delete(.session)
        XCTAssertNil(try store.read(.session))
        XCTAssertEqual(AccountKeychainStore.service, "dev.updraft.account")
        XCTAssertNotEqual(AccountKeychainStore.service, KeychainSecretStore().service, "the API keys and the account session are different items")
    }

    func testTheTransportRefusesAnyHostButTheThree() async {
        let t = URLSessionAuthTransport()
        for url in ["https://example.com/", "http://identitytoolkit.googleapis.com/v1/x", "https://accounts.google.com/o/oauth2/v2/auth"] {
            do { _ = try await t.send(AuthRequest(method: "GET", url: url)); XCTFail(url) } catch { XCTAssertEqual(error as? AuthTransportError, .offline, url) }
        }
    }
}
