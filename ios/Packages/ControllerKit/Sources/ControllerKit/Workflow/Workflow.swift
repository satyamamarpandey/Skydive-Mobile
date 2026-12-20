import Foundation
import GuideCore
import GateKit

// Workflows on the iPhone (docs/NATIVE-APPS-SPEC.md 4.11, 12.4 phase I15). A workflow is **data, never a stored permission**: a name, up to five
// inputs and up to forty steps, each step an app and one command line. The file format is shared with Android:
//
//   { id, v: 1, name <= 40, createdAt, imported: bool, platform: "android" | "ios",
//     inputs: [{ key: [a-z][a-z0-9_]{0,19}, label <= 40 }]            (at most 5)
//     steps:  [{ app, line }]                                          (at most 40, line <= 300) }
//
// `createdAt` is milliseconds since 1970 as an integer. Members are written in that order, and the file is always re-serialised in this canonical
// form, so an imported file cannot carry anything the format does not name.

public enum WorkflowLimits {
    public static let maxSteps = 40
    public static let maxInputs = 5
    public static let maxLine = 300
    public static let maxName = 40
    public static let maxLabel = 40
    public static let maxApp = 64
    /// The most workflows the app keeps.
    public static let maxStored = 30
    /// `waitfor "text" MS` waits at most this long (4.11).
    public static let maxWaitForMs = 30_000
    public static let defaultWaitForMs = 3_000
    /// `wait MS` is the grammar's own limit.
    public static let maxWaitMs = 10_000
    /// The text of a `waitfor`, an `expect` or a visible name.
    public static let maxText = 120
    /// What a person may give for one input.
    public static let maxInputValue = 300
    /// The size of a file `import` will read.
    public static let maxFileBytes = 100_000
    public static let formatVersion = 1
    /// The key of an input: `[a-z][a-z0-9_]{0,19}`.
    public static func isValidKey(_ k: String) -> Bool {
        let u = Array(k.unicodeScalars)
        guard (1...20).contains(u.count), u[0].value >= 0x61, u[0].value <= 0x7A else { return false }
        return u.dropFirst().allSatisfy { ($0.value >= 0x61 && $0.value <= 0x7A) || ($0.value >= 0x30 && $0.value <= 0x39) || $0 == "_" }
    }
}

public enum WorkflowPlatform: String, Sendable, Equatable { case android, ios }

public struct WorkflowInput: Equatable, Sendable {
    public var key: String
    public var label: String
    public init(key: String, label: String) { self.key = key; self.label = label }
}

public struct WorkflowStep: Equatable, Sendable {
    /// The app the step was recorded in: a declared app's id, or `home` for the Home Screen.
    public var app: String
    public var line: String
    public init(app: String, line: String) { self.app = app; self.line = line }
}

public struct Workflow: Equatable, Sendable {
    public var id: String
    public var name: String
    public var createdAt: Int
    /// A workflow that came from a file: it shows its steps before the first run and its typed text is always shown (it was not written by the person).
    public var imported: Bool
    public var platform: WorkflowPlatform
    public var inputs: [WorkflowInput]
    public var steps: [WorkflowStep]

    public init(id: String, name: String, createdAt: Int, imported: Bool = false, platform: WorkflowPlatform = .ios, inputs: [WorkflowInput] = [], steps: [WorkflowStep]) {
        self.id = id; self.name = name; self.createdAt = createdAt; self.imported = imported; self.platform = platform; self.inputs = inputs; self.steps = steps
    }
}

/// Why a workflow, a step or an input was refused. The message is what the person reads.
public enum WorkflowError: Error, Equatable, Sendable {
    case notJSON
    case tooBig
    case badFormat(String)
    case badName
    case badInput(String)
    case tooManySteps
    case noSteps
    case badStep(index: Int, why: String)
    case libraryFull
    case notFound
    case missingInput(String)
    case badInputValue(key: String, why: String)
    case unknownInput(String)
    case unnamedStep(index: Int, what: String)
    case notRecorded(String)

    public var message: String {
        switch self {
        case .notJSON: return "That is not a workflow file."
        case .tooBig: return "That file is too big to be a workflow."
        case .badFormat(let w): return "This workflow file is not valid: \(w)."
        case .badName: return "A workflow needs a name of 1 to \(WorkflowLimits.maxName) characters, with no control characters."
        case .badInput(let w): return "An input is not valid: \(w)."
        case .tooManySteps: return "A workflow has at most \(WorkflowLimits.maxSteps) steps."
        case .noSteps: return "A workflow needs at least one step."
        case .badStep(let i, let w): return "Step \(i + 1) is not valid: \(w)."
        case .libraryFull: return "You already have \(WorkflowLimits.maxStored) workflows. Delete one first."
        case .notFound: return "That workflow is not on this phone."
        case .missingInput(let k): return "Fill in \"\(k)\" first."
        case .badInputValue(let k, let w): return "The value for \"\(k)\" is not valid: \(w)."
        case .unknownInput(let k): return "{{\(k)}} is not an input of this workflow."
        case .unnamedStep(let i, let w): return "Step \(i + 1) (\(w)) has no visible name, so it cannot be repeated safely. Do that step another way and save again."
        case .notRecorded(let w): return w
        }
    }
}

/// Which text may appear in a workflow's names, labels, apps and lines: nothing a person cannot see or that changes how it is shown.
enum WorkflowText {
    static func isClean(_ s: String) -> Bool {
        for u in s.unicodeScalars {
            switch u.properties.generalCategory {
            case .control, .format, .lineSeparator, .paragraphSeparator, .surrogate, .privateUse, .unassigned: return false
            default: continue
            }
        }
        return true
    }

    static func isCleanLine(_ s: String, max: Int) -> Bool {
        !s.isEmpty && s.utf16.count <= max && isClean(s) && !s.trimmingCharacters(in: .whitespaces).isEmpty
    }
}
