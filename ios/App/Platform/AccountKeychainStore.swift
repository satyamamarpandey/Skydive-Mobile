import AccountKit
import Foundation

/// The sealed account session (docs/ACCOUNTS-SPEC 4.2): generic passwords of service `dev.updraft.account`, one per slot (`session`, `display`, `seen`),
/// `kSecAttrAccessibleWhenUnlockedThisDeviceOnly`, never synchronised, in the **app's private** access group and never in the group the share extension
/// reads (the extensions have no account code and no way to read this). The Keychain calls are `KeychainSecretStore`'s, which sets the protection class on
/// every save; this class only gives the three slots their names. Not compiled locally; verified only by the macOS workflow.
final class AccountKeychainStore: TokenStore, @unchecked Sendable {
    static let service = "dev.updraft.account"
    private let store: KeychainSecretStore

    /// `privateGroup` is `<TeamID>.<bundle id>` of this app (the `UpdraftAccountKeychainGroup` Info.plist key). With none, the Keychain's default group is used.
    init(privateGroup: String?) { store = KeychainSecretStore(service: Self.service, accessGroup: privateGroup) }

    func read(_ slot: TokenSlot) throws -> Data? { try store.read(account: slot.rawValue).map { Data($0.utf8) } }

    func write(_ data: Data, _ slot: TokenSlot) throws {
        guard let text = String(data: data, encoding: .utf8) else { throw TokenStoreError("not text") }
        try store.write(text, account: slot.rawValue)
    }

    func delete(_ slot: TokenSlot) throws { try store.delete(account: slot.rawValue) }
}
