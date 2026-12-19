import Foundation
import GuideCore

/// Settings, consent records and saved answers (words only) in `UserDefaults`. Never a key, never a picture.
/// Declared in the privacy manifest as UserDefaults, reason CA92.1. Not compiled locally; verified only by the macOS workflow.
final class UserDefaultsStore: KeyValueStore, @unchecked Sendable {
    private let defaults: UserDefaults
    init(_ defaults: UserDefaults = .standard) { self.defaults = defaults }
    func data(forKey key: String) -> Data? { defaults.data(forKey: key) }
    func set(_ data: Data?, forKey key: String) {
        if let data { defaults.set(data, forKey: key) } else { defaults.removeObject(forKey: key) }
    }
}
