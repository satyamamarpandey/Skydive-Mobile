import GuideCore
import SwiftUI

struct SavedAnswersView: View {
    @EnvironmentObject var app: AppEnvironment
    @State private var revision = 0

    var body: some View {
        NavigationStack {
            let items = app.saved.all
            List {
                if items.isEmpty { Text(verbatim: app.t("ios.saved.empty")).foregroundStyle(.secondary) }
                ForEach(items) { item in
                    VStack(alignment: .leading, spacing: 4) {
                        if !item.question.isEmpty { Text(verbatim: item.question).font(.headline) }
                        Text(verbatim: item.text)
                        ForEach(Array(item.steps.enumerated()), id: \.offset) { _, s in Text(verbatim: s).font(.footnote).foregroundStyle(.secondary) }
                    }
                    .swipeActions { Button(role: .destructive) { app.saved.delete(id: item.id); revision += 1 } label: { Text(verbatim: app.t("ios.saved.delete")) } }
                }
            }
            .id(revision)
            .navigationTitle(app.t("ios.saved.title"))
            .toolbar { if !items.isEmpty { Button(role: .destructive) { app.saved.deleteAll(); revision += 1 } label: { Text(verbatim: app.t("ios.saved.deleteAll")) } } }
        }
    }
}
