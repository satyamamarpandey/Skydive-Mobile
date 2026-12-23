import GuideCore
import SwiftUI

@main
struct UpdraftApp: App {
    @StateObject private var app = AppEnvironment.shared
    @Environment(\.scenePhase) private var scenePhase

    init() {
        // created at launch, scene or no scene: a Live Activity button may start the app in the background
        _ = AppEnvironment.shared
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(app)
                .environmentObject(app.coordinator)
                .environmentObject(app.pip)
                .environment(\.layoutDirection, app.language.isRightToLeft ? .rightToLeft : .leftToRight)
                .onAppear { if app.pendingFromIntent == nil { app.pendingFromIntent = app.consumePending() } }
                .onChange(of: scenePhase) { _, phase in
                    // iOS may suspend the app when voice is off: tell the session so the Live Activity can say "Open Updraft to continue"
                    app.coordinator.setSuspended(phase == .background && !app.settings.value.voiceOn)
                    if phase == .active { app.coordinator.purgeDeadFrames(); app.pendingFromIntent = app.consumePending(); app.account?.appBecameActive() }
                    if phase == .background { app.account?.appEnteredBackground() }
                }
        }
    }
}
