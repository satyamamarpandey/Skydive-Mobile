import GuideCore
import ReplayKit
import SwiftUI

/// The system broadcast picker (the only way to start a broadcast). It is shown in place of a button; the user taps it.
struct BroadcastPicker: UIViewRepresentable {
    func makeUIView(context: Context) -> RPSystemBroadcastPickerView {
        let v = RPSystemBroadcastPickerView(frame: CGRect(x: 0, y: 0, width: 64, height: 64))
        v.preferredExtension = (Bundle.main.bundleIdentifier ?? "") + ".broadcast"
        v.showsMicrophoneButton = false
        return v
    }
    func updateUIView(_ uiView: RPSystemBroadcastPickerView, context: Context) {}
}

/// Start a guide session, see what it is doing, and press Next, Repeat or Stop.
struct SessionView: View {
    @EnvironmentObject var app: AppEnvironment
    @EnvironmentObject var coordinator: SessionCoordinator
    @EnvironmentObject var pip: PipPointerController
    @State private var goal = ""
    @State private var prompt: ConsentPrompt?
    @State private var speechDisclosure = false
    @State private var problem = ""

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    let s = coordinator.snapshot
                    if isIdleOrEnded(s.phase) {
                        TextField(app.t("ios.session.goal"), text: $goal, axis: .vertical).textFieldStyle(.roundedBorder)
                        Button { start() } label: { Text(verbatim: app.t("ios.session.start")) }.buttonStyle(.borderedProminent).disabled(goal.isEmpty)
                        Text(verbatim: app.t("ios.session.focusTip")).font(.footnote).foregroundStyle(.secondary)
                    } else {
                        Text(verbatim: s.goal).font(.headline)
                        Text(verbatim: stateText(s)).font(.subheadline).foregroundStyle(.secondary)
                        if s.phase == .awaitingBroadcast { BroadcastPicker().frame(width: 64, height: 64) }
                        HStack {
                            Button { coordinator.next() } label: { Text(verbatim: app.t("ios.session.next")) }.buttonStyle(.borderedProminent)
                            Button { coordinator.repeatStep() } label: { Text(verbatim: app.t("ios.session.repeat")) }.buttonStyle(.bordered)
                            Button(role: .destructive) { coordinator.stop() } label: { Text(verbatim: app.t("ios.session.stop")) }.buttonStyle(.bordered)
                        }
                    }
                    if !s.stepText.isEmpty { Text(verbatim: s.stepText).font(.title3.bold()) }
                    if !s.message.isEmpty { Text(verbatim: s.message).font(.body) }
                    if s.openToContinue { Text(verbatim: app.t("ios.session.openToContinue")).foregroundStyle(.orange) }
                    if let r = coordinator.replay { AnnotatedImage(frame: r.frame, steps: r.steps).frame(maxHeight: 420) }
                    if app.settings.value.pipPointer, PipPointerController.supported {
                        PipPreview(controller: pip).frame(width: 160, height: 90).clipShape(RoundedRectangle(cornerRadius: 8))
                        if pip.verdict == .show {
                            Button { pip.start() } label: { Text(verbatim: app.t("ios.settings.pip")) }.buttonStyle(.bordered)
                        }
                    }
                    if !problem.isEmpty { Text(verbatim: problem).foregroundStyle(.red).font(.footnote) }
                }
                .padding()
            }
            .navigationTitle(app.t("ios.session.title"))
        }
        .onChange(of: coordinator.snapshot) { _, s in askForWhatIsMissing(s) }
        .onChange(of: app.pendingFromIntent) { _, action in applyPending(action) }
        .onAppear { applyPending(app.pendingFromIntent) }
        .sheet(item: Binding(get: { prompt.map(IdentifiedPrompt.init) }, set: { prompt = $0?.prompt })) { item in
            ConsentSheet(prompt: item.prompt, onAllow: { prompt = nil; allowed(item.prompt) }, onDecline: { prompt = nil; coordinator.stop() })
        }
        .alert(app.t("ios.speech.disclosure.title"), isPresented: $speechDisclosure) {
            Button(app.t("ios.speech.allow")) { app.settings.update { $0.networkSpeechAllowed = true }; Task { _ = await coordinator.startListening() } }
            Button(app.t("ios.speech.decline"), role: .cancel) {}
        } message: { Text(verbatim: app.t("ios.speech.disclosure.body")) }
    }

    /// What a Shortcut, Siri or Control Center left for the guide: a goal to start, the goal field, or the consent sheet.
    /// The session itself still asks for the broadcast warning and any missing host consent: an intent decides nothing for the user.
    private func applyPending(_ action: PendingIntentAction?) {
        guard let action, app.settings.value.onboardingDone else { return }
        app.pendingFromIntent = nil
        switch action {
        case .startGuide(let g):
            if isIdleOrEnded(coordinator.snapshot.phase) { goal = g; start() }
        case .openAsk:
            break
        case .showConsent(let host):
            let s = app.settings.value
            if let p = ConsentPrompt.make(provider: s.provider, baseUrl: s.baseUrl, ledger: app.consent, app.l), p.host == host { prompt = p }
        }
    }

    private func isIdleOrEnded(_ p: SessionPhase) -> Bool { if case .idle = p { return true }; if case .ended = p { return true }; return false }

    private func start() {
        problem = ""
        switch coordinator.begin(goal: goal) {
        case .started:
            Task { if await coordinator.startListening() == .needsDisclosure { speechDisclosure = true } }
        case .needsKey(let p): problem = app.t("ios.explain.needKey", ["provider": Providers.label(p, app.l)])
        case .badGoal, .alreadyRunning: break
        }
    }

    /// Shows the consent sheet whenever the session says it is waiting for one: first this host, then the broadcast warning.
    private func askForWhatIsMissing(_ s: SessionSnapshot) {
        guard prompt == nil, s.phase == .awaitingConsent else { return }
        let settings = app.settings.value
        if let host = s.needsHostConsent, let p = ConsentPrompt.make(provider: settings.provider, baseUrl: settings.baseUrl, ledger: app.consent, app.l), p.host == host {
            prompt = p
        } else if s.needsAcknowledgement {
            prompt = ConsentPrompt.broadcast(host: ConsentLedger.consentHost(provider: settings.provider, baseUrl: settings.baseUrl), app.l)
        }
    }

    private func allowed(_ p: ConsentPrompt) {
        switch p.kind {
        case .host: app.consent.grant(host: p.host); coordinator.hostConsentGranted()
        case .broadcast: coordinator.acknowledgeBroadcast()
        }
        askForWhatIsMissing(coordinator.snapshot)
    }

    private func stateText(_ s: SessionSnapshot) -> String {
        switch s.phase {
        case .idle: return app.t("ios.session.state.idle")
        case .awaitingConsent: return app.t("ios.session.state.awaitingConsent")
        case .awaitingBroadcast: return app.t("ios.session.state.readyToBroadcast")
        case .waiting: return app.t("ios.session.state.waiting")
        case .thinking: return app.t("ios.session.state.thinking")
        case .speaking: return app.t("ios.session.state.speaking")
        case .paused: return app.t("ios.session.state.paused")
        case .ended: return app.t("ios.session.state.ended")
        }
    }
}
