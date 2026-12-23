import GuideCore
import SwiftUI

@main
struct UpdraftControllerApp: App {
    @StateObject private var env = ControllerEnvironment.shared
    @Environment(\.scenePhase) private var scenePhase

    init() { _ = ControllerEnvironment.shared }

    var body: some Scene {
        WindowGroup {
            ControllerRootView()
                .environmentObject(env)
                .environmentObject(env.guide)
                .environmentObject(env.bridge)
                .environmentObject(env.drive)
                // The account hears of the foreground and the background here as in the guide (docs/ACCOUNTS-SPEC AC9, 3.7): a re-authentication does
                // not carry over into the background, and the daily check and a Keychain that was locked at launch are tried when the app is in front.
                .onChange(of: scenePhase) { _, phase in
                    if phase == .active { env.guide.account?.appBecameActive() }
                    if phase == .background { env.guide.account?.appEnteredBackground() }
                }
        }
    }
}
