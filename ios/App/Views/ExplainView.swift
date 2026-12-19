import GuideCore
import PhotosUI
import SwiftUI

/// Explain a picked or pasted screenshot: question, answer in words, marks on the picture, save (words only).
struct ExplainView: View {
    @EnvironmentObject var app: AppEnvironment
    @State private var pick: PhotosPickerItem?
    @State private var consent: ConsentPrompt?

    var body: some View {
        let m = app.explain
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        PhotosPicker(selection: $pick, matching: .screenshots) { Text(verbatim: app.t("ios.explain.pick")) }.buttonStyle(.bordered)
                        Button { m.setImage(ImageLoading.frameFromPasteboard()) } label: { Text(verbatim: app.t("ios.explain.paste")) }.buttonStyle(.bordered)
                    }
                    if let image = m.image { AnnotatedImage(frame: image, steps: m.answer?.steps ?? []).frame(maxHeight: 420) }
                    TextField(app.t("ios.explain.question"), text: Binding(get: { m.question }, set: { m.question = $0 }), axis: .vertical)
                        .textFieldStyle(.roundedBorder)
                    HStack {
                        Button { Task { await m.ask() } } label: { Text(verbatim: app.t("ios.explain.ask")) }
                            .buttonStyle(.borderedProminent).disabled(m.image == nil || m.state == .asking)
                        if m.state == .asking { Button { m.cancel() } label: { Text(verbatim: app.t("ios.explain.cancel")) }.buttonStyle(.bordered) }
                    }
                    let status = m.statusText()
                    if !status.isEmpty { Text(verbatim: status).font(.footnote).foregroundStyle(m.state == .asking ? Color.secondary : Color.red) }
                    if let a = m.answer { AnswerView(answer: a); saveButton(m) }
                }
                .padding()
            }
            .navigationTitle(app.t("ios.explain.title"))
        }
        .onChange(of: pick) { _, item in
            guard let item else { return }
            Task {
                let data = try? await item.loadTransferable(type: Data.self)
                m.setImage(data.flatMap { ImageLoading.frame(from: $0) })
                pick = nil
            }
        }
        .onChange(of: m.state) { _, state in
            if case .needsConsent = state { consent = ConsentPrompt.make(provider: app.settings.value.provider, baseUrl: app.settings.value.baseUrl, ledger: app.consent, app.l) }
        }
        .sheet(item: Binding(get: { consent.map(IdentifiedPrompt.init) }, set: { consent = $0?.prompt })) { item in
            ConsentSheet(prompt: item.prompt, onAllow: { consent = nil; Task { await m.allowHostAndAsk(item.prompt.host) } }, onDecline: { consent = nil })
        }
    }

    @ViewBuilder private func saveButton(_ m: ExplainModel) -> some View {
        Button { m.save() } label: { Text(verbatim: m.saved == nil ? app.t("ios.explain.save") : app.t("ios.explain.saved")) }
            .buttonStyle(.bordered).disabled(m.saved != nil)
    }
}

struct IdentifiedPrompt: Identifiable { let prompt: ConsentPrompt; var id: String { prompt.host + prompt.title } }

/// The words of an answer: sentences, the places, the written steps. Always plain text.
struct AnswerView: View {
    @EnvironmentObject var app: AppEnvironment
    let answer: GuideAnswer

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(answer.spoken.enumerated()), id: \.offset) { _, s in Text(verbatim: s).font(.headline) }
            ForEach(Array(answer.steps.enumerated()), id: \.offset) { _, s in
                Text(verbatim: s.number > 0 ? app.t("ios.explain.step", ["n": String(s.number)]) + ": " + s.location : s.location)
            }
            if !answer.written.isEmpty { Text(verbatim: answer.written).font(.body) }
            if answer.refusedLines > 0 { Text(verbatim: app.t("ios.explain.refusedLines")).font(.footnote).foregroundStyle(.secondary) }
        }
        .textSelection(.enabled)
    }
}
