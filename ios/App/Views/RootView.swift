import GuideCore
import SwiftUI

/// The four tabs, and onboarding on first launch. Every string is `Text(verbatim:)` or a plain `String` argument: no model text
/// or catalog text is ever parsed as Markdown (`AppTests/SourceRulesTests.swift` checks the sources for that).
struct RootView: View {
    @EnvironmentObject var app: AppEnvironment

    var body: some View {
        Group {
            if app.settings.value.onboardingDone {
                TabView {
                    SessionView().tabItem { tab("ios.session.title", "waveform") }
                    ExplainView().tabItem { tab("ios.explain.title", "photo") }
                    SavedAnswersView().tabItem { tab("ios.saved.title", "bookmark") }
                    SettingsView().tabItem { tab("ios.settings.title", "gearshape") }
                }
            } else {
                OnboardingView()
            }
        }
    }

    private func tab(_ key: String, _ symbol: String) -> some View {
        Label { Text(verbatim: app.t(key)) } icon: { Image(systemName: symbol) }
    }
}
