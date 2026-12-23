import ControllerKit
import Foundation
import GuideCore
import SwiftUI

/// The controller app's one environment: the guide's `AppEnvironment` (provider, key, language, consent: reused as they are), the board's
/// link, and the drive coordinator. Created at launch, scene or no scene, because the Stop button of the Live Activity or Control Center may
/// start the app in the background. Not compiled locally; verified only by the macOS workflow.
@MainActor
final class ControllerEnvironment: ObservableObject {
    static let shared = ControllerEnvironment()
    let guide = AppEnvironment.shared
    let bridge: BridgeController
    let drive: DriveCoordinator

    init() {
        let defaults: KeyValueStore = UserDefaultsStore.shared() ?? InMemoryKeyValueStore()
        bridge = BridgeController(sharedKeychainGroup: SharedIdentity.keychainGroup)
        drive = DriveCoordinator(guide: guide, bridge: bridge, defaults: defaults, account: guide.account)
        drive.observeBroadcast()
        bridge.start()
    }
}
