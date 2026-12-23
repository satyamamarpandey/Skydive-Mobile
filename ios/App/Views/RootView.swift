import GuideCore
import SwiftUI

/// The four tabs, and onboarding on first launch. Every string is `Text(verbatim:)` or a plain `String` argument: no model text
/// or catalog text is ever parsed as Markdown (`AppTests/SourceRulesTests.swift` checks the sources for that).
struct RootView: View {
    enum Tab: Hashable { case guide, explain, saved, settings }
    @EnvironmentObject var app: AppEnvironment
    @State private var tab: Tab = .guide

    var body: some View {
        Group {
            if app.settings.value.onboardingDone {
                TabView(selection: $tab) {
                    WalledTab { SessionView() }.tabItem { tabLabel("ios.session.title", "waveform") }.tag(Tab.guide)
                    WalledTab { ExplainView() }.tabItem { tabLabel("ios.explain.title", "photo") }.tag(Tab.explain)
                    SavedAnswersView().tabItem { tabLabel("ios.saved.title", "bookmark") }.tag(Tab.saved)
                    SettingsView().tabItem { tabLabel("ios.settings.title", "gearshape") }.tag(Tab.settings)
                }
                // a Shortcut, Siri or the Control Center control asked for the guide: show it
                .onChange(of: app.pendingFromIntent) { _, action in if action != nil { tab = .guide } }
            } else {
                OnboardingView()
            }
        }
    }

    private func tabLabel(_ key: String, _ symbol: String) -> some View {
        Label { Text(verbatim: app.t(key)) } icon: { Image(systemName: symbol) }
    }
}
