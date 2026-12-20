import ControllerKit
import GuideCore
import SwiftUI

/// The Workflows tab (phase I15, docs/NATIVE-APPS-SPEC.md 4.11): the person's workflows, their steps (an imported one shows them before its first
/// run), inputs, Run and Dry run buttons, "save what I just did", import and export. A workflow starts only from the buttons here (a tap) or from
/// "run <name>" said by the person. Every string is verbatim; English only until the controller's strings are localised. Not compiled locally;
/// verified only by the macOS workflow.
struct WorkflowsView: View {
    @EnvironmentObject var drive: DriveCoordinator
    @ObservedObject private var prefill = ControllerPrefill.shared
    @State private var revision = 0
    @State private var selected: String?
    @State private var newName = ""
    @State private var importText = ""
    @State private var exported = ""

    private var workflows: [Workflow] { drive.library.list() }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text(verbatim: "A workflow repeats steps you did once. It asks first, every time, exactly as a normal task does, and it stops if another app is in front.").font(.footnote)
                    if !drive.workflowMessage.isEmpty { Text(verbatim: drive.workflowMessage).font(.footnote) }
                }
                Section {
                    TextField("Name for what you just did", text: $newName)
                    Button("Save what I just did") { drive.saveLastTask(as: newName, inputs: []); newName = ""; revision += 1 }.disabled(newName.isEmpty || drive.lastTask.isEmpty)
                } header: { Text(verbatim: "Save") }
                Section {
                    ForEach(workflows, id: \.id) { w in WorkflowRow(w: w, selected: $selected, onChange: { revision += 1 }) }
                } header: { Text(verbatim: "Your workflows") }
                Section {
                    TextField("Paste a workflow file", text: $importText, axis: .vertical).lineLimit(3...8).font(.system(.footnote, design: .monospaced))
                    Button("Import") { drive.importWorkflow(importText); importText = ""; revision += 1 }.disabled(importText.isEmpty)
                    if !exported.isEmpty { Text(verbatim: exported).font(.system(.footnote, design: .monospaced)).textSelection(.enabled) }
                } header: { Text(verbatim: "Import") } footer: { Text(verbatim: "An imported workflow was not written by you: its steps are shown before the first run, and every text it types is shown to you first.") }
            }
            .navigationTitle("Workflows")
            .id(revision)
            .onChange(of: prefill.revision) { _, _ in if case .workflow(let id)? = prefill.take()?.kind { selected = id } }
        }
    }
}

private struct WorkflowRow: View {
    @EnvironmentObject var drive: DriveCoordinator
    let w: Workflow
    @Binding var selected: String?
    let onChange: () -> Void
    @State private var values: [String: String] = [:]

    var body: some View {
        DisclosureGroup(isExpanded: Binding(get: { selected == w.id }, set: { selected = $0 ? w.id : nil })) {
            if w.imported { Text(verbatim: "Imported. Read the steps before you run it.").font(.footnote).foregroundStyle(.orange) }
            ForEach(Array(w.steps.enumerated()), id: \.offset) { i, s in Text(verbatim: "\(i + 1). \(s.line)").font(.system(.footnote, design: .monospaced)) }
            ForEach(w.inputs, id: \.key) { i in TextField(i.label, text: Binding(get: { values[i.key] ?? "" }, set: { values[i.key] = $0 })) }
            Button("Run") { drive.startWorkflow(w, inputs: values, source: .appTouch, dryRun: false) }
            Button("Dry run: plan only") { drive.startWorkflow(w, inputs: values, source: .appTouch, dryRun: true) }
            Button("Delete", role: .destructive) { drive.library.delete(w.id); onChange() }
        } label: { Text(verbatim: w.name) }
    }
}
