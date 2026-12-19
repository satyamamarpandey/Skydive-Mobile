import GuideCore
import SwiftUI

@main
struct UpdraftApp: App {
    var body: some Scene {
        WindowGroup {
            RootView()
        }
    }
}

/// Phase I0 placeholder. The real onboarding, consent and session screens arrive in I2.
struct RootView: View {
    var body: some View {
        VStack(spacing: 12) {
            Text("Updraft Guide")
                .font(.title)
            Text("Skeleton build. Nothing here sees your screen yet.")
                .font(.footnote)
                .foregroundStyle(.secondary)
        }
        .padding()
    }
}
