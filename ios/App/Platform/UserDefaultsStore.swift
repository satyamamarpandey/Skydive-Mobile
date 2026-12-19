import Foundation
import GuideCore

/// Settings, consent records, saved answers (words only) and the small hand-over records (the pending intent action, the "a
/// session is running" flag) in `UserDefaults`. Never a key, never a picture.
/// The app and its extensions share one suite, the App Group's, so the share extension sees the same provider, language and
/// consent as the app. Privacy manifest: UserDefaults, reason 1C8F.1 (data shared within the App Group); nothing uses the
/// standard defaults. Not compiled locally; verified only by the macOS workflow.
final class UserDefaultsStore: KeyValueStore, @unchecked Sendable {
    private let defaults: UserDefaults
    init(_ defaults: UserDefaults) { self.defaults = defaults }

    /// The App Group's defaults, or nil when the entitlement is missing (a misconfigured build: callers then keep things in memory).
    static func shared() -> UserDefaultsStore? {
        let group = SharedIdentity.appGroup
        guard !group.isEmpty, let d = UserDefaults(suiteName: group) else { return nil }
        return UserDefaultsStore(d)
    }

    func data(forKey key: String) -> Data? { defaults.data(forKey: key) }
    func set(_ data: Data?, forKey key: String) {
        if let data { defaults.set(data, forKey: key) } else { defaults.removeObject(forKey: key) }
    }
}
