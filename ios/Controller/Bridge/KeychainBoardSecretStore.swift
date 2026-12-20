import BridgeKit
import Foundation
import Security

/// The board's pairing secret in the Keychain (docs/NATIVE-APPS-SPEC.md 7.4 and 10.4): a generic password, `kSecAttrAccessibleWhenUnlockedThisDeviceOnly`,
/// never synchronised, and in the app's PRIVATE access group only, never in the group the share extension reads. The secret is what
/// binds the board to Updraft (any other app on the phone can reach the board's characteristics through the bond), so the extension
/// that shares the API key must not be able to read it.
///
/// Which group is private is not hard-coded: the store asks the Keychain which group a new item lands in when none is named. That is the
/// FIRST entry of `keychain-access-groups`, which is why the entitlements of the app list `$(AppIdentifierPrefix)$(UPDRAFT_BUNDLE_ID)`
/// before `$(AppIdentifierPrefix)$(UPDRAFT_BUNDLE_ID).shared` once the controller joins the app (phase I14; the guide app's entitlements
/// are unchanged until then). If the default group turns out to be the shared one, the store refuses to store anything: it fails closed.
/// Not compiled locally; verified only by the macOS workflow (the Keychain test skips itself on an unsigned build).
final class KeychainBoardSecretStore: BoardSecretStore, BoardIdentityStore, @unchecked Sendable {
    struct StoreError: Error, Equatable { let message: String }

    private let service = "dev.updraft.bridge"
    private let account = "pairing-secret"
    private let sharedGroup: String
    private var resolvedGroup: String?

    /// `sharedGroup` is the group the extensions share (`SharedIdentity.keychainGroup`); the secret is never put there. Empty on an
    /// unsigned simulator build, where the Keychain does not work at all.
    init(sharedGroup: String) { self.sharedGroup = sharedGroup }

    /// The group a new item lands in by default, found by adding and deleting a probe item.
    private func privateGroup() throws -> String {
        if let g = resolvedGroup { return g }
        let probe: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                    kSecAttrService as String: service,
                                    kSecAttrAccount as String: "group-probe",
                                    kSecAttrSynchronizable as String: kCFBooleanFalse as Any,
                                    kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
                                    kSecValueData as String: Data([0]),
                                    kSecReturnAttributes as String: true]
        var out: CFTypeRef?
        var status = SecItemAdd(probe as CFDictionary, &out)
        if status == errSecDuplicateItem {
            var q = probe; q.removeValue(forKey: kSecValueData as String); q.removeValue(forKey: kSecAttrAccessible as String)
            q[kSecMatchLimit as String] = kSecMatchLimitOne
            status = SecItemCopyMatching(q as CFDictionary, &out)
        }
        guard status == errSecSuccess, let attrs = out as? [String: Any], let group = attrs[kSecAttrAccessGroup as String] as? String else {
            throw StoreError(message: "Keychain probe failed (\(status))")
        }
        SecItemDelete([kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: "group-probe",
                       kSecAttrAccessGroup as String: group] as CFDictionary)
        guard sharedGroup.isEmpty || group != sharedGroup else { throw StoreError(message: "the default Keychain group is the shared one") }
        resolvedGroup = group
        return group
    }

    private let identityAccount = "board-peripheral-id"

    private func query(account: String? = nil) throws -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: account ?? self.account,
         kSecAttrAccessGroup as String: try privateGroup(),
         kSecAttrSynchronizable as String: kCFBooleanFalse as Any]
    }

    func loadSecret() throws -> [UInt8]? {
        var q = try query()
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        let status = SecItemCopyMatching(q as CFDictionary, &out)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = out as? Data else { throw StoreError(message: "Keychain read failed (\(status))") }
        return [UInt8](data)
    }

    func saveSecret(_ secret: [UInt8]) throws {
        let q = try query()
        let changes: [String: Any] = [kSecValueData as String: Data(secret), kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        let update = SecItemUpdate(q as CFDictionary, changes as CFDictionary)
        if update == errSecSuccess { return }
        guard update == errSecItemNotFound else { throw StoreError(message: "Keychain update failed (\(update))") }
        var add = q
        add[kSecValueData as String] = Data(secret)
        add[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        let status = SecItemAdd(add as CFDictionary, nil)
        guard status == errSecSuccess else { throw StoreError(message: "Keychain add failed (\(status))") }
    }

    func deleteSecret() throws {
        let status = SecItemDelete(try query() as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw StoreError(message: "Keychain delete failed (\(status))") }
    }

    // The paired board's CBPeripheral identifier (an opaque UUID local to this phone) lives next to the secret, in the same private group,
    // so forgetting the board removes both and no other app or extension can change which peripheral the app trusts.
    func loadPeripheralID() throws -> String? {
        var q = try query(account: identityAccount)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        let status = SecItemCopyMatching(q as CFDictionary, &out)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = out as? Data else { throw StoreError(message: "Keychain read failed (\(status))") }
        return String(data: data, encoding: .utf8)
    }

    func savePeripheralID(_ id: String) throws {
        let q = try query(account: identityAccount)
        let changes: [String: Any] = [kSecValueData as String: Data(id.utf8), kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        let update = SecItemUpdate(q as CFDictionary, changes as CFDictionary)
        if update == errSecSuccess { return }
        guard update == errSecItemNotFound else { throw StoreError(message: "Keychain update failed (\(update))") }
        var add = q
        add[kSecValueData as String] = Data(id.utf8)
        add[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        let status = SecItemAdd(add as CFDictionary, nil)
        guard status == errSecSuccess else { throw StoreError(message: "Keychain add failed (\(status))") }
    }

    func deletePeripheralID() throws {
        let status = SecItemDelete(try query(account: identityAccount) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw StoreError(message: "Keychain delete failed (\(status))") }
    }
}
