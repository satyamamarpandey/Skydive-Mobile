import XCTest
@testable import GuideCore
@testable import GateKit
@testable import ControllerKit

final class ControllerSettingsTests: XCTestCase {
    func store(_ kv: InMemoryKeyValueStore = InMemoryKeyValueStore()) -> (ControllerSettingsStore, InMemoryKeyValueStore) { (ControllerSettingsStore(store: kv), kv) }

    func testEverythingIsOffAndAskingEveryActionByDefault() {
        let (s, _) = store()
        XCTAssertTrue(s.registry.apps.isEmpty)
        XCTAssertEqual(s.deviceSettings.effectiveAskLevel, .everyAction)
        XCTAssertFalse(s.deviceSettings.allowPayWithBoardButton)
        XCTAssertFalse(s.settings.disclosureAccepted)
        XCTAssertFalse(s.settings.touchDistinguishable)
        XCTAssertEqual(s.hidProfile, .default)
    }

    func testAnAppIsDeclaredOnThenItsCapabilitiesAndItSurvivesARelaunch() {
        let (s, kv) = store()
        guard case .added(let app) = s.declare("Notes") else { return XCTFail() }
        XCTAssertFalse(s.permissions.appEnabled(app.id), "declaring grants nothing")
        s.setApp(app.id, enabled: true)
        XCTAssertTrue(s.permissions.appEnabled(app.id))
        XCTAssertTrue(s.permissions.can(s.registry, app.id, .act))
        s.setCap(app.id, .send, true)
        let again = ControllerSettingsStore(store: kv)
        XCTAssertTrue(again.permissions.can(again.registry, app.id, .send))
        XCTAssertEqual(again.registry.apps.map(\.name), ["Notes"])
    }

    func testAProtectedAppCannotBeDeclaredAndASensitiveOneNeedsTheDeviceCredential() {
        let (s, _) = store()
        XCTAssertEqual(s.declare("Settings"), .refusedProtected)
        XCTAssertEqual(s.declare("Wallet"), .refusedProtected)
        XCTAssertEqual(s.declare("Updraft"), .refusedProtected)
        guard case .added(let bank) = s.declare("Chase") else { return XCTFail() }
        XCTAssertTrue(bank.sensitive)
        s.setApp(bank.id, enabled: true)
        XCTAssertFalse(s.permissions.appEnabled(bank.id))
        s.setApp(bank.id, enabled: true, credentialOk: true)
        XCTAssertTrue(s.permissions.appEnabled(bank.id))
    }

    func testRevokeAllTurnsEverythingOffIncludingThePayOption() {
        let (s, _) = store()
        guard case .added(let app) = s.declare("Notes") else { return XCTFail() }
        s.setApp(app.id, enabled: true); s.update { $0.allowPayWithBoardButton = true }
        XCTAssertTrue(s.deviceSettings.allowPayWithBoardButton)
        s.revokeAll()
        XCTAssertFalse(s.permissions.appEnabled(app.id))
        XCTAssertFalse(s.deviceSettings.allowPayWithBoardButton)
        XCTAssertEqual(s.registry.apps.count, 1, "nothing is deleted from the list")
    }

    func testAnUnreadableRecordMeansNoPermissionsNotAllPermissions() {
        let kv = InMemoryKeyValueStore()
        kv.set(Data("{\"apps\":[{\"name\":\"Notes\",\"headers\":[\"Notes\"],\"sensitive\":false}],\"permissions\":\"not json\"}".utf8), forKey: ControllerSettingsStore.storageKey)
        let s = ControllerSettingsStore(store: kv)
        XCTAssertFalse(s.permissions.appEnabled("notes"))
        kv.set(Data("garbage".utf8), forKey: ControllerSettingsStore.storageKey)
        XCTAssertTrue(ControllerSettingsStore(store: kv).registry.apps.isEmpty)
    }

    func testRemovingAnAppDropsItsGrant() {
        let (s, _) = store()
        guard case .added(let app) = s.declare("Notes") else { return XCTFail() }
        s.setApp(app.id, enabled: true)
        s.remove(app.id)
        XCTAssertTrue(s.registry.apps.isEmpty)
        XCTAssertFalse(s.permissions.appEnabled(app.id))
    }

    func testTheHardwareFindingsReachTheTypingProfile() {
        let (s, _) = store()
        s.update { $0.pasteboardVerified = true }
        XCTAssertTrue(s.hidProfile.pasteboardVerified)
        XCTAssertFalse(s.hidProfile.shiftVerified)
    }
}
