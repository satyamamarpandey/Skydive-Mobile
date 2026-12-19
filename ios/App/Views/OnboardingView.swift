import GuideCore
import SwiftUI

struct OnboardingView: View {
    @EnvironmentObject var app: AppEnvironment

    var body: some View {
        let m = app.onboarding
        VStack(alignment: .leading, spacing: 16) {
            ProgressView(value: m.progress)
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text(verbatim: app.t("ios.onboarding.\(key(m.step)).title")).font(.largeTitle.bold())
                    Text(verbatim: app.t("ios.onboarding.\(key(m.step)).body")).font(.body)
                    if m.step == .provider { ProviderPicker() }
                }
            }
            HStack {
                if !m.isFirst { Button { m.back() } label: { Text(verbatim: app.t("ios.onboarding.back")) } }
                Spacer()
                if m.isLast {
                    Button { m.finish() } label: { Text(verbatim: app.t("ios.onboarding.finish")) }.buttonStyle(.borderedProminent)
                } else {
                    Button { m.next() } label: { Text(verbatim: app.t("ios.onboarding.next")) }.buttonStyle(.borderedProminent).disabled(!m.canContinue)
                }
            }
        }
        .padding()
    }

    private func key(_ s: OnboardingModel.Step) -> String {
        switch s { case .welcome: return "welcome"; case .privacy: return "privacy"; case .provider: return "provider"; case .ready: return "ready" }
    }
}
