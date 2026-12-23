import Foundation
import GuideCore
import Security

/// API keys in the iOS Keychain: generic passwords in the shared access group (so the share extension can read the key),
/// `kSecAttrAccessibleWhenUnlockedThisDeviceOnly` (never in a backup, never on another device), never synchronised.
/// Not compiled locally; verified only by the macOS workflow. On an unsigned simulator build the Keychain answers
/// errSecMissingEntitlement (-34018); `AppTests/PlatformTests.swift` skips the Keychain test in that case.
final class KeychainSecretStore: GroupedSecretStore, @unchecked Sendable {
    /// The service name. The API keys use the default; the account session uses its own (`AccountKeychainStore`, ACCOUNTS-SPEC 4.2).
    let service: String
    /// The shared access group this store reads and writes (nil: the app's default group). The share extension refuses a store
    /// whose group is not the expected one (`SharedGroupKeyReader`).
    let accessGroup: String?

    init(service: String = "dev.updraft.keys", accessGroup: String? = SharedIdentity.keychainGroup.isEmpty ? nil : SharedIdentity.keychainGroup) {
        self.service = service; self.accessGroup = accessGroup
    }

    private func query(_ account: String) -> [String: Any] {
        var q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                kSecAttrService as String: service,
                                kSecAttrAccount as String: account,
                                kSecAttrSynchronizable as String: kCFBooleanFalse as Any]
        if let accessGroup { q[kSecAttrAccessGroup as String] = accessGroup }
        return q
    }

    func read(account: String) throws -> String? {
        var q = query(account)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        let status = SecItemCopyMatching(q as CFDictionary, &out)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = out as? Data else { throw SecretStoreError("Keychain read failed (\(status))") }
        return String(data: data, encoding: .utf8)
    }

    func write(_ secret: String, account: String) throws {
        let data = Data(secret.utf8)
        // the protection class is set again on every save, so an item can never keep a weaker one it was once created with
        let changes: [String: Any] = [kSecValueData as String: data,
                                      kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        let update = SecItemUpdate(query(account) as CFDictionary, changes as CFDictionary)
        if update == errSecSuccess { return }
        guard update == errSecItemNotFound else { throw SecretStoreError("Keychain update failed (\(update))") }
        var add = query(account)
        add[kSecValueData as String] = data
        add[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        let status = SecItemAdd(add as CFDictionary, nil)
        guard status == errSecSuccess else { throw SecretStoreError("Keychain add failed (\(status))") }
    }

    func delete(account: String) throws {
        let status = SecItemDelete(query(account) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw SecretStoreError("Keychain delete failed (\(status))") }
    }
}
