import GuideCore
import SwiftUI

/// The sheet that names the host (or the broadcast warning) and waits for a yes. Allow runs `onAllow`; the sheet never decides alone.
struct ConsentSheet: View {
    let prompt: ConsentPrompt
    let onAllow: () -> Void
    let onDecline: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(verbatim: prompt.title).font(.title2.bold())
            if !prompt.goal.isEmpty { Text(verbatim: prompt.goal).font(.headline).padding(12).frame(maxWidth: .infinity, alignment: .leading).background(.thinMaterial, in: RoundedRectangle(cornerRadius: 10)) }
            ScrollView { Text(verbatim: prompt.body).font(.body) }
            Button { onAllow() } label: { Text(verbatim: prompt.allow).frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent)
            Button { onDecline() } label: { Text(verbatim: prompt.decline).frame(maxWidth: .infinity) }.buttonStyle(.bordered)
        }
        .padding()
        .presentationDetents([.medium, .large])
    }
}
