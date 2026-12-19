import GuideCore
import SwiftUI

@main
struct UpdraftControllerApp: App {
    @StateObject private var env = ControllerEnvironment.shared

    init() { _ = ControllerEnvironment.shared }

    var body: some Scene {
        WindowGroup {
            ControllerRootView()
                .environmentObject(env)
                .environmentObject(env.guide)
                .environmentObject(env.bridge)
                .environmentObject(env.drive)
        }
    }
}
