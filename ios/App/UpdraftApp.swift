import GuideCore
import SwiftUI

@main
struct UpdraftApp: App {
    @StateObject private var app = AppEnvironment()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(app)
                .environmentObject(app.coordinator)
                .environment(\.layoutDirection, app.language.isRightToLeft ? .rightToLeft : .leftToRight)
                .onChange(of: scenePhase) { _, phase in
                    // iOS may suspend the app when voice is off: tell the session so the Live Activity can say "Open Updraft to continue"
                    app.coordinator.setSuspended(phase == .background && !app.settings.value.voiceOn)
                }
        }
    }
}
