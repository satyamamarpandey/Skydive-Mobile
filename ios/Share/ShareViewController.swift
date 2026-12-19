import GuideCore
import SwiftUI
import UIKit

/// "Explain with Updraft" from the share sheet (docs/NATIVE-APPS-SPEC.md 8.2, phase I7): loads the one picture that was shared,
/// shows it with the answer inside the extension, and closes. All decisions are `ShareFlow`, `SharedGroupKeyReader` and
/// `ShareInput` in GuideCore (tested on Linux). The key is read through the shared Keychain group by a reader that cannot write.
/// Not compiled locally; verified only by the macOS workflow. (device): check the extension stays under its memory limit with a
/// large screenshot, and that the answer appears while the host app stays in front.
final class ShareViewController: UIViewController {
    private var model: ShareModel?

    override func viewDidLoad() {
        super.viewDidLoad()
        let model = ShareModel(close: { [weak self] in self?.extensionContext?.completeRequest(returningItems: nil) })
        self.model = model
        let host = UIHostingController(rootView: ShareView(model: model))
        addChild(host)
        host.view.frame = view.bounds
        host.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(host.view)
        host.didMove(toParent: self)
        let providers = ((extensionContext?.inputItems as? [NSExtensionItem]) ?? []).flatMap { $0.attachments ?? [] }
        Task { await model.load(providers: providers) }
    }
}

@MainActor
final class ShareModel: ObservableObject {
    enum Phase: Equatable { case loading, loaded, notAnImage }

    @Published private(set) var revision = 0
    @Published private(set) var phase: Phase = .loading
    let flow: ShareFlow
    let close: () -> Void
    private let language: LanguageModel

    init(close: @escaping () -> Void) {
        self.close = close
        // the same settings, consent and saved answers as the app (the App Group's defaults), and the key through the shared group only
        let defaults: KeyValueStore = UserDefaultsStore.shared() ?? InMemoryKeyValueStore()
        let clock = SystemSessionClock()
        let settings = SettingsStore(store: defaults)
        let language = LanguageModel(settings: settings, deviceLanguages: Locale.preferredLanguages)
        self.language = language
        let vault = SharedGroupKeyReader.vault(KeychainSecretStore(), expectedGroup: SharedIdentity.keychainGroup)
        flow = ShareFlow(settings: settings, vault: vault, consent: ConsentLedger(store: defaults, clock: clock),
                         client: RoutingModelClient(real: ProviderModelClient(transport: URLSessionTransport())),
                         saved: SavedAnswerStore(store: defaults, clock: clock), localizer: { language.localizer })
        flow.explain.onChange = { [weak self] in self?.revision += 1 }
    }

    var l: Localizer { language.localizer }
    var isRightToLeft: Bool { language.isRightToLeft }
    func t(_ key: String, _ params: [String: String] = [:]) -> String { l.t(key, params) }

    /// Reads the first picture among the shared items. Nothing is sent: that waits for the Explain button.
    func load(providers: [NSItemProvider]) async {
        for p in providers {
            guard let type = ShareInput.preferredImageType(from: p.registeredTypeIdentifiers) else { continue }
            let data: Data? = await withCheckedContinuation { c in
                p.loadDataRepresentation(forTypeIdentifier: type) { d, _ in c.resume(returning: d) }
            }
            if let data, ShareInput.acceptsSize(data.count), let frame = ImageLoading.frame(from: data) {
                flow.load(frame); phase = .loaded; revision += 1
                return
            }
        }
        phase = .notAnImage; revision += 1
    }

    func ask() { Task { await flow.ask(); revision += 1 } }
    func allow(_ prompt: ConsentPrompt) { Task { await flow.allowAndAsk(prompt); revision += 1 } }
}

struct ShareView: View {
    @ObservedObject var model: ShareModel

    var body: some View {
        let _ = model.revision
        let explain = model.flow.explain
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(verbatim: model.t("ios.share.title")).font(.headline)
                Spacer()
                Button { model.close() } label: { Text(verbatim: model.t("ios.share.close")) }
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    switch model.phase {
                    case .loading: Text(verbatim: model.t("ios.share.loading")).foregroundStyle(.secondary)
                    case .notAnImage: Text(verbatim: model.t("ios.share.notAnImage")).foregroundStyle(.red)
                    case .loaded: loaded(explain)
                    }
                }
            }
        }
        .padding()
        .environment(\.layoutDirection, model.isRightToLeft ? .rightToLeft : .leftToRight)
    }

    @ViewBuilder private func loaded(_ explain: ExplainModel) -> some View {
        if let image = explain.image { AnnotatedImage(frame: image, steps: explain.answer?.steps ?? []).frame(maxHeight: 260) }
        if explain.answer == nil, explain.state != .asking {
            TextField(model.t("ios.explain.question"), text: Binding(get: { explain.question }, set: { explain.question = $0 }), axis: .vertical)
                .textFieldStyle(.roundedBorder)
        }
        if case .needsConsent = model.flow.readiness(), let prompt = model.flow.consentPrompt() {
            Text(verbatim: prompt.title).font(.title3.bold())
            Text(verbatim: prompt.body).font(.footnote)
            Text(verbatim: model.t("ios.share.noteConsent")).font(.footnote).foregroundStyle(.secondary)
            Button { model.allow(prompt) } label: { Text(verbatim: prompt.allow).frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent)
        } else if explain.answer == nil {
            Button { model.ask() } label: { Text(verbatim: model.t("ios.explain.ask")).frame(maxWidth: .infinity) }
                .buttonStyle(.borderedProminent).disabled(explain.state == .asking || model.flow.readiness() != .ready)
        }
        let status = model.flow.statusText()
        if !status.isEmpty, !(model.flow.readiness().isConsent) { Text(verbatim: status).font(.footnote).foregroundStyle(explain.state == .asking ? Color.secondary : Color.red) }
        if let a = explain.answer {
            VStack(alignment: .leading, spacing: 8) {
                ForEach(Array(a.spoken.enumerated()), id: \.offset) { _, s in Text(verbatim: s).font(.headline) }
                ForEach(Array(a.steps.enumerated()), id: \.offset) { _, s in
                    Text(verbatim: s.number > 0 ? model.t("ios.explain.step", ["n": String(s.number)]) + ": " + s.location : s.location)
                }
                if !a.written.isEmpty { Text(verbatim: a.written) }
            }
            .textSelection(.enabled)
            Button { explain.save() } label: { Text(verbatim: explain.saved == nil ? model.t("ios.explain.save") : model.t("ios.explain.saved")) }
                .buttonStyle(.bordered).disabled(explain.saved != nil)
        }
    }
}

private extension ShareReadiness {
    var isConsent: Bool { if case .needsConsent = self { return true }; return false }
}
