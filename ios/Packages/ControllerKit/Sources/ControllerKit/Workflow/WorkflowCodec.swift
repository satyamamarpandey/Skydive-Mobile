import Foundation
import GuideCore
import GateKit

// Import, export and storage form of a workflow (docs/NATIVE-APPS-SPEC.md 4.11): JSON, validated member by member and re-serialised in canonical
// form. Nothing that is not named by the format survives: unknown members are refused, not ignored, and every line is parsed and written again.

public enum WorkflowCodec {
    private static let topKeys: Set<String> = ["id", "v", "name", "createdAt", "imported", "platform", "inputs", "steps"]

    /// The canonical file.
    public static func encode(_ w: Workflow) -> String { json(w).serialized() }

    static func json(_ w: Workflow) -> JSONValue {
        .object([
            JSONMember(key: "id", value: .string(w.id)),
            JSONMember(key: "v", value: .number(Double(WorkflowLimits.formatVersion))),
            JSONMember(key: "name", value: .string(w.name)),
            JSONMember(key: "createdAt", value: .number(Double(w.createdAt))),
            JSONMember(key: "imported", value: .bool(w.imported)),
            JSONMember(key: "platform", value: .string(w.platform.rawValue)),
            JSONMember(key: "inputs", value: .array(w.inputs.map { .object([JSONMember(key: "key", value: .string($0.key)), JSONMember(key: "label", value: .string($0.label))]) })),
            JSONMember(key: "steps", value: .array(w.steps.map { .object([JSONMember(key: "app", value: .string($0.app)), JSONMember(key: "line", value: .string($0.line))]) })),
        ])
    }

    /// Validates a workflow value (from a file or from the app) and returns it with every line in canonical form.
    public static func validate(_ w: Workflow) -> Result<Workflow, WorkflowError> {
        let name = w.name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, name.utf16.count <= WorkflowLimits.maxName, WorkflowText.isClean(name) else { return .failure(.badName) }
        guard isValidId(w.id) else { return .failure(.badFormat("the id")) }
        guard w.createdAt >= 0, w.createdAt < 10_000_000_000_000 else { return .failure(.badFormat("createdAt")) }
        guard w.inputs.count <= WorkflowLimits.maxInputs else { return .failure(.badInput("at most \(WorkflowLimits.maxInputs)")) }
        var seen = Set<String>()
        var inputs: [WorkflowInput] = []
        for i in w.inputs {
            guard WorkflowLimits.isValidKey(i.key) else { return .failure(.badInput("the key \"\(UTF16Text.prefix(i.key, 24))\" must be lower-case letters, digits and _, starting with a letter, at most 20")) }
            guard seen.insert(i.key).inserted else { return .failure(.badInput("the key \(i.key) is used twice")) }
            let label = i.label.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !label.isEmpty, label.utf16.count <= WorkflowLimits.maxLabel, WorkflowText.isClean(label) else { return .failure(.badInput("the label of \(i.key) is empty or too long")) }
            inputs.append(WorkflowInput(key: i.key, label: label))
        }
        guard !w.steps.isEmpty else { return .failure(.noSteps) }
        guard w.steps.count <= WorkflowLimits.maxSteps else { return .failure(.tooManySteps) }
        var steps: [WorkflowStep] = []
        for (n, s) in w.steps.enumerated() {
            guard isValidApp(s.app) else { return .failure(.badStep(index: n, why: "the app name is empty, too long or has characters that cannot be seen")) }
            switch StepLine.parse(s.line) {
            case .failure(let p): return .failure(.badStep(index: n, why: p.message))
            case .success(let parsed):
                if case .command(let c) = parsed, c.verb == .type {
                    for k in Placeholders.keys(in: c.args.text ?? "") ?? [] where !seen.contains(k) { return .failure(.badStep(index: n, why: WorkflowError.unknownInput(k).message)) }
                }
                steps.append(WorkflowStep(app: s.app, line: parsed.canonical))
            }
        }
        var out = w
        out.name = name; out.inputs = inputs; out.steps = steps
        return .success(out)
    }

    /// An imported file: size, JSON, members, types, then `validate`. The result is marked imported and has a **new id**: a file cannot choose
    /// which of the person's workflows it replaces.
    public static func decodeImport(_ text: String, newId: String, nowMs: Int) -> Result<Workflow, WorkflowError> {
        guard text.utf8.count <= WorkflowLimits.maxFileBytes else { return .failure(.tooBig) }
        guard let v = try? JSONParser.parse(text), let members = v.members else { return .failure(.notJSON) }
        guard Set(members.map(\.key)).count == members.count else { return .failure(.badFormat("a member is written twice")) }
        for m in members where !topKeys.contains(m.key) { return .failure(.badFormat("\"\(UTF16Text.prefix(m.key, 24))\" is not part of the format")) }
        guard v["v"]?.numberValue == Double(WorkflowLimits.formatVersion) else { return .failure(.badFormat("v must be \(WorkflowLimits.formatVersion)")) }
        guard let name = v["name"]?.stringValue else { return .failure(.badName) }
        guard let plat = v["platform"]?.stringValue, let platform = WorkflowPlatform(rawValue: plat) else { return .failure(.badFormat("platform must be android or ios")) }
        guard case .array(let rawInputs)? = v["inputs"], case .array(let rawSteps)? = v["steps"] else { return .failure(.badFormat("inputs and steps must be lists")) }
        guard rawInputs.count <= WorkflowLimits.maxInputs else { return .failure(.badInput("at most \(WorkflowLimits.maxInputs)")) }
        guard rawSteps.count <= WorkflowLimits.maxSteps else { return .failure(.tooManySteps) }
        var inputs: [WorkflowInput] = []
        for r in rawInputs {
            guard let ms = r.members, Set(ms.map(\.key)) == ["key", "label"], ms.count == 2, let k = r["key"]?.stringValue, let l = r["label"]?.stringValue else { return .failure(.badInput("each input is {key, label}")) }
            inputs.append(WorkflowInput(key: k, label: l))
        }
        var steps: [WorkflowStep] = []
        for (n, r) in rawSteps.enumerated() {
            guard let ms = r.members, Set(ms.map(\.key)) == ["app", "line"], ms.count == 2, let a = r["app"]?.stringValue, let l = r["line"]?.stringValue else { return .failure(.badStep(index: n, why: "each step is {app, line}")) }
            steps.append(WorkflowStep(app: a, line: l))
        }
        let created = v["createdAt"]?.numberValue.flatMap { $0.isFinite && $0 == $0.rounded() && $0 >= 0 && $0 < 1e13 ? Int($0) : nil } ?? nowMs
        let w = Workflow(id: newId, name: name, createdAt: created, imported: true, platform: platform, inputs: inputs, steps: steps)
        return validate(w)
    }

    /// Reads one of the app's own files back. Same checks; the id and the imported flag are the file's.
    public static func decodeStored(_ text: String) -> Result<Workflow, WorkflowError> {
        guard let v = try? JSONParser.parse(text), let id = v["id"]?.stringValue else { return .failure(.notJSON) }
        let imported = v["imported"]?.boolValue ?? true
        switch decodeImport(text, newId: id, nowMs: 0) {
        case .failure(let e): return .failure(e)
        case .success(var w): w.imported = imported; return .success(w)
        }
    }

    static func isValidId(_ id: String) -> Bool {
        let u = Array(id.unicodeScalars)
        return (1...40).contains(u.count) && u.allSatisfy { ($0.value >= 0x61 && $0.value <= 0x7A) || ($0.value >= 0x30 && $0.value <= 0x39) || $0 == "-" }
    }

    static func isValidApp(_ a: String) -> Bool { WorkflowText.isCleanLine(a, max: WorkflowLimits.maxApp) && a == a.trimmingCharacters(in: .whitespaces) }

    // MARK: values for a run

    /// The inputs the person gave for a run: every declared input, nothing else, each a single clean line.
    public static func checkValues(_ w: Workflow, _ values: [String: String]) -> Result<[String: String], WorkflowError> {
        for k in values.keys where !w.inputs.contains(where: { $0.key == k }) { return .failure(.unknownInput(k)) }
        var out: [String: String] = [:]
        for i in w.inputs {
            guard let raw = values[i.key] else { return .failure(.missingInput(i.label)) }
            let v = raw.trimmingCharacters(in: .whitespaces)
            if v.isEmpty { return .failure(.missingInput(i.label)) }
            if v.utf16.count > WorkflowLimits.maxInputValue { return .failure(.badInputValue(key: i.label, why: "longer than \(WorkflowLimits.maxInputValue) characters")) }
            if !WorkflowText.isClean(v) { return .failure(.badInputValue(key: i.label, why: "it has a line break or a character that cannot be seen")) }
            out[i.key] = v
        }
        return .success(out)
    }
}
