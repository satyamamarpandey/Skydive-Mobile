import Foundation

/// The App Group and Keychain group the app and its extensions share. The names come from the Info.plist of the running
/// bundle (`UpdraftAppGroup`, `UpdraftKeychainGroup`), which `project.yml` derives from one setting, so they cannot disagree.
enum SharedIdentity {
    static var appGroup: String { string("UpdraftAppGroup") }
    static var keychainGroup: String { string("UpdraftKeychainGroup") }

    /// The folder every process of the guide shares (frames, state). `nil` when the entitlement is missing.
    static var container: URL? { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroup) }

    private static func string(_ key: String) -> String {
        (Bundle.main.object(forInfoDictionaryKey: key) as? String) ?? ""
    }
}
