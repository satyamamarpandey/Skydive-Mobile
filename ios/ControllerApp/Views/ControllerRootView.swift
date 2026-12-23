import BridgeKit
import ControllerKit
import GuideCore
import SwiftUI

/// The controller's tabs: Drive, Board, Setup, Settings (the guide's provider and language screen, reused). Every string is verbatim. English
/// only until the controller's strings are localised. Not compiled locally; verified only by the macOS workflow.
struct ControllerRootView: View {
    var body: some View {
        TabView {
            // with `requireSignIn` and no sign-in, the wall takes the place of the task input (docs/ACCOUNTS-SPEC 7.1); a screen, never a check in a run path
            WalledTab { DriveView() }.tabItem { Label("Drive", systemImage: "hand.point.up.left") }
            WalledTab { WorkflowsView() }.tabItem { Label("Workflows", systemImage: "list.number") }
            BoardTab().tabItem { Label("Board", systemImage: "cable.connector") }
            SetupView().tabItem { Label("Setup", systemImage: "checklist") }
            SettingsView().tabItem { Label("Settings", systemImage: "gearshape") }
        }
    }
}

private struct BoardTab: View {
    @EnvironmentObject var bridge: BridgeController
    var body: some View { NavigationStack { BoardInfoView(controller: bridge).navigationTitle("Board") } }
}

struct DriveView: View {
    @EnvironmentObject var drive: DriveCoordinator
    @State private var task = ""
    @State private var mode: DriveMode = .dryRun
    /// The text in the field was put there by a Shortcut, Siri or an App Intent and has not been edited since.
    @State private var prefilled = false
    @ObservedObject private var prefill = ControllerPrefill.shared

    private var running: Bool { drive.snapshot.phase.isRunning }

    var body: some View {
        NavigationStack {
            Form {
                if drive.kill.isEngaged {
                    Section {
                        Text(verbatim: "The controller is switched off.")
                        Button("Turn it on") { drive.kill.release(); drive.refreshBlocker() }
                    }
                }
                Section {
                    // More than one line: a task that was filled in from outside must be readable to its end before Run is tapped.
                    TextField("What should Updraft do?", text: $task, axis: .vertical).lineLimit(1...8).disabled(running)
                        .onChange(of: task) { _, new in if prefilled, new != filledText { prefilled = false } }
                    if prefilled { Text(verbatim: "A Shortcut or Siri filled this in. It is not something you typed: read all of it before you tap Run.").font(.footnote).foregroundStyle(.orange) }
                    Picker("Mode", selection: $mode) { Text(verbatim: "Dry run: plan only").tag(DriveMode.dryRun); Text(verbatim: "Drive: act, asking first").tag(DriveMode.drive) }
                        .pickerStyle(.segmented).disabled(running)
                    if let b = (mode == .drive ? drive.blocker : nil) { Text(verbatim: b.message).font(.footnote).foregroundStyle(.secondary) }
                    if running { Button("Stop", role: .destructive) { drive.stopAll(.appStop) } }
                    else { Button(mode == .drive ? "Run" : "Plan") { drive.start(task: task, mode: mode) } }
                    // The microphone opens only on this touch. What is said is cut into steps; the early ones run while you are still speaking
                    // if the controller is set to act without asking each time, and otherwise wait for the end of the sentence.
                    if drive.listeningForCommand { Button("Stop listening") { drive.stopListeningForCommand() } }
                    else if !running { Button("Speak") { drive.listenForCommand(mode: mode) } }
                }
                if drive.listeningForCommand || !drive.caption.text.isEmpty { CaptionView(caption: drive.caption) }
                if let c = drive.snapshot.confirmation { ConfirmationCard(c: c) }
                if case .paused = drive.snapshot.phase { Section { Button("Resume") { drive.resume() } } }
                Section {
                    Text(verbatim: statusText).font(.footnote)
                    ForEach(Array(drive.steps.enumerated()), id: \.offset) { _, s in Text(verbatim: "\(s.status): \(s.desc)\(s.detail.isEmpty ? "" : " (\(s.detail))")").font(.footnote) }
                } header: { Text(verbatim: "Steps") }
                if let r = drive.lastResult { Section { Text(verbatim: r.summary) } header: { Text(verbatim: "Result") } }
            }
            .navigationTitle("Drive")
            // an App Intent or a Shortcut can only fill the field; the person taps Run
            .onChange(of: prefill.revision) { _, _ in if case .task(let t)? = prefill.take()?.kind { fill(t) } }
            .onAppear { if case .task(let t)? = prefill.take()?.kind { fill(t) } }
        }
    }

    @State private var filledText = ""
    private func fill(_ t: String) { filledText = t; task = t; prefilled = true }

    private var statusText: String {
        switch drive.snapshot.phase {
        case .idle: return "Ready."
        case .thinking: return "Thinking."
        case .working: return "Working."
        case .awaitingConfirmation: return "Waiting for you."
        case .paused(let why): return "Paused: \(why)."
        case .done: return "Done."
        case .stopped(let r): return "Stopped: \(r.message)."
        case .blocked: return "Stopped for safety."
        case .error(let m): return "Stopped: \(m)"
        }
    }
}

/// The words being said and what each step of the sentence is doing. Shown here only; nothing of it is written anywhere.
private struct CaptionView: View {
    let caption: StreamCaption

    var body: some View {
        Section {
            if !caption.stateText.isEmpty { Text(verbatim: caption.stateText).font(.footnote).foregroundStyle(.secondary) }
            if !caption.text.isEmpty { Text(verbatim: caption.text).font(.body).strikethrough(caption.struck) }
            ForEach(caption.clauses, id: \.id) { c in
                Text(verbatim: "\(mark(c.status)) \(c.text)").font(.footnote)
            }
            if let n = caption.note { Text(verbatim: n.text).font(.footnote).foregroundStyle(.orange) }
        } header: { Text(verbatim: "Hearing") }
    }

    private func mark(_ s: CaptionClause.Status) -> String {
        switch s { case .running: return "..."; case .done: return "done:"; case .failed: return "failed:"; case .waiting: return "waits:" }
    }
}

/// The confirmation, in the app. The number is shown here and on the Lock Screen and is never spoken. There is no Allow button unless the
/// touch channel was offered (only where iOS tells a finger from the pointer, a device item): the pointer could press it.
private struct ConfirmationCard: View {
    @EnvironmentObject var drive: DriveCoordinator
    let c: ConfirmationDisplay
    @State private var pressedAt: Date?

    var body: some View {
        Section {
            Text(verbatim: c.description).font(.headline)
            if c.modelWritten { Text(verbatim: "The text was written by the model.").font(.footnote) }
            if !c.preview.isEmpty { Text(verbatim: c.preview).font(.system(.body, design: .monospaced)) }
            ForEach(c.reasons, id: \.self) { Text(verbatim: $0).font(.footnote).foregroundStyle(.secondary) }
            if c.boardButtonOnly { Text(verbatim: "Press the button on the board once. Nothing else can allow this.") }
            else {
                if c.channels.contains(.spokenNumber) { Text(verbatim: c.code).font(.system(size: 56, weight: .bold, design: .rounded)).accessibilityLabel("Confirmation number") }
                Text(verbatim: "Say the number, or press the board's button once. Say no to cancel.").font(.footnote)
            }
            Button("Cancel", role: .cancel) { drive.decline() }
            if c.channels.contains(.touch) {
                Text(verbatim: "Allow").frame(maxWidth: .infinity).padding().background(.tint, in: RoundedRectangle(cornerRadius: 10))
                    .gesture(DragGesture(minimumDistance: 0)
                        .onChanged { _ in if pressedAt == nil { pressedAt = Date() } }
                        .onEnded { _ in
                            // `fromFinger` is what iOS reports about the event; until the owner's test (9.7 item 7) shows it can, the channel is not offered at all
                            drive.touch(allow: true, fromFinger: true, heldMs: Date().timeIntervalSince(pressedAt ?? Date()) * 1000); pressedAt = nil
                        })
            }
        }
    }
}

struct SetupView: View {
    @EnvironmentObject var drive: DriveCoordinator
    @EnvironmentObject var guide: AppEnvironment
    @State private var appName = ""
    @State private var revision = 0

    var body: some View {
        let s = drive.settings
        NavigationStack {
            Form {
                Section {
                    Text(verbatim: "Updraft Controller drives your iPhone through the Updraft board, a keyboard and pointer, and reads the screen with the broadcast. It asks before every action. It never acts on a passcode, password, payment or Settings screen. You can stop it at any time: the Stop button, the board's button, the Lock Screen, Control Center, or by saying stop.").font(.footnote)
                    Toggle("I understand and accept", isOn: Binding(get: { s.settings.disclosureAccepted }, set: { v in s.update { $0.disclosureAccepted = v }; drive.refreshBlocker(); revision += 1 }))
                }
                Section {
                    Text(verbatim: drive.calibrationText.isEmpty ? "Turn on AssistiveTouch, start the broadcast, then calibrate once." : drive.calibrationText).font(.footnote)
                    Button("Calibrate the pointer") { drive.calibrate() }.disabled(drive.calibrating)
                } header: { Text(verbatim: "Pointer") }
                Section {
                    TextField("App name, as it appears under its icon", text: $appName).textInputAutocapitalization(.words)
                    Button("Add app") { s.declare(appName); appName = ""; revision += 1 }.disabled(appName.isEmpty)
                    ForEach(s.registry.apps, id: \.id) { a in
                        Toggle(a.name, isOn: Binding(get: { s.permissions.appEnabled(a.id) }, set: { v in s.setApp(a.id, enabled: v); revision += 1 }))
                    }
                } header: { Text(verbatim: "Apps Updraft may use") } footer: { Text(verbatim: "Everything is off until you turn it on. Sensitive apps need your device passcode and are not offered here.") }
                Section {
                    Toggle("Allow payments and sign-ins with the board button", isOn: Binding(get: { s.settings.allowPayWithBoardButton }, set: { v in s.update { $0.allowPayWithBoardButton = v }; revision += 1 }))
                    Text(verbatim: "Off by default. When on, a payment or sign-in step is allowed only by pressing the button on the board. The app's number and touch never allow it.").font(.footnote)
                }
                Section {
                    ForEach(s.registry.apps, id: \.id) { a in
                        TextField("Shortcut that opens \(a.name)", text: Binding(get: { drive.shortcutBindings.shortcut(for: a.id) ?? "" }, set: { v in if v.isEmpty { drive.shortcutBindings.unbind(appId: a.id) } else { _ = drive.shortcutBindings.bind(appId: a.id, shortcut: v) }; revision += 1 }))
                    }
                } header: { Text(verbatim: "Fast path: your Shortcuts") } footer: { Text(verbatim: "Optional. Opening an app by a Shortcut you made is faster than Spotlight. It is used only after the open was allowed, and only if the screen shows the app afterwards.") }
                Section {
                    Toggle("Cut what I say into steps", isOn: Binding(get: { s.settings.streamVoice }, set: { v in s.update { $0.streamVoice = v }; revision += 1 }))
                    Toggle("Open an app as soon as I have named it", isOn: Binding(get: { s.settings.earlyOpen }, set: { v in s.update { $0.earlyOpen = v }; revision += 1 }))
                    Text(verbatim: "Speaking is started with the Speak button, never by itself. Steps that need your confirmation always wait for the end of the sentence, and every step still goes through the same checks. With Open an app off, an open waits for the end of the sentence too. Sentences are cut into steps in English only for now; in other languages a sentence is one task at the end.").font(.footnote)
                } header: { Text(verbatim: "Speaking") }
                Section {
                    Toggle("Keep a timing log", isOn: Binding(get: { drive.perf.isEnabled }, set: { drive.perf.setEnabled($0); revision += 1 }))
                    ForEach(drive.perf.summary(), id: \.stage) { p in Text(verbatim: "\(p.stage.rawValue): \(p.count) runs, median \(p.medianMs) ms, 90% under \(p.p90Ms) ms, target \(p.stage.budgetMs) ms, over target \(p.overBudget)").font(.footnote) }
                    Button("Clear timings", role: .destructive) { drive.perf.clear(); revision += 1 }
                } header: { Text(verbatim: "Timing (on this phone only)") } footer: { Text(verbatim: "Times only: no text, no app names, nothing from your screen. It never leaves the phone.") }
                Section {
                    Text(verbatim: drive.selfTestText).font(.footnote)
                    Button("Revoke all", role: .destructive) { s.revokeAll(); revision += 1 }
                    Button("Switch the controller off", role: .destructive) { drive.kill.engage(); drive.refreshBlocker() }
                }
                Section {
                    ForEach(drive.audit.list(limit: 20).indices, id: \.self) { i in
                        let e = drive.audit.list(limit: 20)[i]
                        Text(verbatim: "\(e.outcome): \(e.desc)").font(.footnote)
                    }
                    Button("Clear the log", role: .destructive) { drive.audit.clear(); revision += 1 }
                } header: { Text(verbatim: "Activity log (on this phone only)") }
            }
            .navigationTitle("Setup")
            .id(revision)
        }
    }
}
