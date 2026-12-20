import AppIntents
import ControllerKit
import Foundation

// App Intents and Shortcuts of the controller (phase I15, docs/NATIVE-APPS-SPEC.md 8.4, 9.6, 12.4, A14). Every one of them only **prefills**: it
// opens Updraft, puts a short text in the Drive screen's field (or selects a workflow) and stops. The person taps Run there. None of them starts a
// run, a workflow or the microphone, turns the controller on, answers a confirmation or changes a setting; the one exception is Stop, which only
// stops. A source scan (`FastPathTests`) fails if any file in this folder mentions the drive session, a workflow start or a confirmation.
// Not compiled locally; verified only by the macOS workflow.

struct PrepareControllerTaskIntent: AppIntent {
    static let title: LocalizedStringResource = "Prepare a task in Updraft Controller"
    static let description = IntentDescription("Opens Updraft Controller with the task typed in. Nothing happens until you tap Run there.")
    static let openAppWhenRun = true

    @Parameter(title: "Task")
    var task: String

    @MainActor
    func perform() async throws -> some IntentResult {
        ControllerPrefill.shared.post(task: task)
        return .result()
    }
}

struct PrepareOpenAppIntent: AppIntent {
    static let title: LocalizedStringResource = "Prepare to open an app with Updraft Controller"
    static let description = IntentDescription("Opens Updraft Controller with \"open <app>\" typed in. Nothing happens until you tap Run there.")
    static let openAppWhenRun = true

    @Parameter(title: "App name")
    var appName: String

    @MainActor
    func perform() async throws -> some IntentResult {
        ControllerPrefill.shared.post(open: appName)
        return .result()
    }
}

enum CommonActionChoice: String, AppEnum {
    case goHome, goBack, scrollDown, scrollUp
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Action"
    static let caseDisplayRepresentations: [CommonActionChoice: DisplayRepresentation] = [
        .goHome: "Go home", .goBack: "Go back", .scrollDown: "Scroll down", .scrollUp: "Scroll up",
    ]
    var action: CommonAction { CommonAction(rawValue: rawValue) ?? .goHome }
}

struct PrepareCommonActionIntent: AppIntent {
    static let title: LocalizedStringResource = "Prepare a common action in Updraft Controller"
    static let description = IntentDescription("Opens Updraft Controller with the action typed in. Nothing happens until you tap Run there.")
    static let openAppWhenRun = true

    @Parameter(title: "Action")
    var action: CommonActionChoice

    @MainActor
    func perform() async throws -> some IntentResult {
        ControllerPrefill.shared.post(action: action.action)
        return .result()
    }
}

struct WorkflowEntity: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Workflow"
    static let defaultQuery = WorkflowEntityQuery()
    var id: String
    var name: String
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }
}

struct WorkflowEntityQuery: EntityQuery {
    private func all() -> [WorkflowEntity] { WorkflowLibrary(files: FileWorkflowFiles.shared).list().map { WorkflowEntity(id: $0.id, name: $0.name) } }
    func entities(for identifiers: [String]) async throws -> [WorkflowEntity] { all().filter { identifiers.contains($0.id) } }
    func suggestedEntities() async throws -> [WorkflowEntity] { all() }
}

struct PrepareWorkflowIntent: AppIntent {
    static let title: LocalizedStringResource = "Prepare a workflow in Updraft Controller"
    static let description = IntentDescription("Opens Updraft Controller with the workflow selected. You fill in its inputs and tap Run there.")
    static let openAppWhenRun = true

    @Parameter(title: "Workflow")
    var workflow: WorkflowEntity

    @MainActor
    func perform() async throws -> some IntentResult {
        ControllerPrefill.shared.post(workflowId: workflow.id)
        return .result()
    }
}

/// Stopping is the one thing a Shortcut may do without a tap: it only ends a run and the broadcast.
struct StopControllerRunIntent: AppIntent {
    static let title: LocalizedStringResource = "Stop Updraft Controller"
    static let openAppWhenRun = false

    func perform() async throws -> some IntentResult {
        await ControllerHub.shared.send(.liveActivityStop)
        return .result()
    }
}

struct ControllerShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: PrepareControllerTaskIntent(), phrases: ["Prepare a task in \(.applicationName)"], shortTitle: "Prepare a task", systemImageName: "text.cursor")
        AppShortcut(intent: PrepareOpenAppIntent(), phrases: ["Prepare to open an app with \(.applicationName)"], shortTitle: "Prepare to open an app", systemImageName: "app")
        AppShortcut(intent: PrepareCommonActionIntent(), phrases: ["Prepare an action in \(.applicationName)"], shortTitle: "Prepare an action", systemImageName: "hand.tap")
        AppShortcut(intent: PrepareWorkflowIntent(), phrases: ["Prepare a workflow in \(.applicationName)"], shortTitle: "Prepare a workflow", systemImageName: "list.number")
        AppShortcut(intent: StopControllerRunIntent(), phrases: ["Stop \(.applicationName)"], shortTitle: "Stop", systemImageName: "stop.circle")
    }
}
