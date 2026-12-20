import Foundation
import GuideCore
import GateKit

// "Save what I just did as ..." (docs/NATIVE-APPS-SPEC.md 4.11): a workflow is made from the commands that **actually ran** in the last task, never
// from what the model wrote and nothing ran. `DriveSession` keeps that list (`ranSteps`): a command is put on it only when the Actor reported that
// the Hands did it. Words the person said in that task can become `{{input}}`s; nothing else can.

/// One command that ran, with what was under it.
public struct RanStep: Equatable, Sendable {
    /// The declared app the person was in when it ran (`homeApp` for a step that leaves the app; the opened app for `open`).
    public var app: String
    public var command: Command
    /// The visible text of the target, from the OCR row the Actor judged. Empty when there was none.
    public var targetName: String
    public init(app: String, command: Command, targetName: String) { self.app = app; self.command = command; self.targetName = targetName }
}

/// A word or phrase the person said in the task that should become an input of the workflow.
public struct RecordedInput: Equatable, Sendable {
    public var key: String
    public var label: String
    public var value: String
    public init(key: String, label: String, value: String) { self.key = key; self.label = label; self.value = value }
}

public enum WorkflowRecorder {
    /// The steps for what ran. Fails (and saves nothing) when a step cannot be written so that it is safe to repeat: no visible name, a sideways scroll,
    /// a drag, a text that already contains `{{`, or an input that is not in the person's own words or was never typed.
    public static func steps(from ran: [RanStep], task: String, inputs: [RecordedInput]) -> Result<[WorkflowStep], WorkflowError> {
        for i in inputs {
            guard WorkflowLimits.isValidKey(i.key) else { return .failure(.badInput("the key \"\(UTF16Text.prefix(i.key, 24))\" is not valid")) }
            guard !i.value.isEmpty, containedIn(i.value, task), !MatchText.fold(i.value).isEmpty else { return .failure(.notRecorded("\"\(UTF16Text.prefix(i.label, 30))\" can only be a part of what you said for this task.")) }
        }
        var out: [WorkflowStep] = []
        var used = Set<String>()
        func add(_ app: String, _ s: StepLine, _ at: Int) -> WorkflowError? {
            out.append(WorkflowStep(app: app, line: s.canonical)); return nil
        }
        for (n, r) in ran.enumerated() {
            let c = r.command
            let name = r.targetName.trimmingCharacters(in: .whitespacesAndNewlines)
            switch c.verb {
            case .tap, .double, .long, .focus, .press where c.args.element != nil:
                guard !name.isEmpty else { return .failure(.unnamedStep(index: n, what: c.verb.rawValue)) }
                guard !r.app.isEmpty else { return .failure(.notRecorded("Step \(n + 1) ran while Updraft did not know which app was in front.")) }
                let verb: Verb = c.verb == .press ? .tap : c.verb
                _ = add(r.app, .byName(verb: verb, name: String(name.prefix(WorkflowLimits.maxText))), n)
            case .type:
                var text = c.args.text ?? ""
                if text.contains("{{") { return .failure(.notRecorded("Step \(n + 1) types text with {{ in it, which a workflow uses for inputs.")) }
                guard !r.app.isEmpty else { return .failure(.notRecorded("Step \(n + 1) ran while Updraft did not know which app was in front.")) }
                if c.args.element != nil {
                    guard !name.isEmpty else { return .failure(.unnamedStep(index: n, what: "tap the field")) }
                    _ = add(r.app, .byName(verb: .tap, name: String(name.prefix(WorkflowLimits.maxText))), n)
                }
                for i in inputs where text.contains(i.value) { text = text.replacingOccurrences(of: i.value, with: "{{\(i.key)}}"); used.insert(i.key) }
                var tc = c; tc.args.text = text; tc.args.element = nil
                _ = add(r.app, .command(tc), n)
            case .open:
                guard let nm = c.args.name, !nm.isEmpty, !r.app.isEmpty else { return .failure(.notRecorded("Step \(n + 1) opened an app that is not in your list.")) }
                _ = add(r.app, .command(c), n)
            case .press:
                _ = add(r.app.isEmpty ? homeApp : r.app, .command(c), n)
            case .scroll:
                guard (c.args.dx ?? 0) == 0, let dy = c.args.dy, dy != 0 else { return .failure(.notRecorded("Step \(n + 1) scrolled sideways, which a workflow cannot repeat.")) }
                guard !r.app.isEmpty else { return .failure(.notRecorded("Step \(n + 1) ran while Updraft did not know which app was in front.")) }
                _ = add(r.app, .command(c), n)
            default:
                return .failure(.notRecorded("Step \(n + 1) (\(c.verb.rawValue)) cannot be saved in a workflow."))
            }
        }
        for i in inputs where !used.contains(i.key) { return .failure(.notRecorded("\"\(UTF16Text.prefix(i.label, 30))\" was not typed in this task, so it cannot be an input.")) }
        return .success(out)
    }

    /// Records and stores it. The library validates the result again.
    @discardableResult
    public static func save(name: String, ran: [RanStep], task: String, inputs: [RecordedInput], into library: WorkflowLibrary) -> Result<Workflow, WorkflowError> {
        switch steps(from: ran, task: task, inputs: inputs) {
        case .failure(let e): return .failure(e)
        case .success(let s): return library.add(name: name, inputs: inputs.map { WorkflowInput(key: $0.key, label: $0.label) }, steps: s)
        }
    }
}
