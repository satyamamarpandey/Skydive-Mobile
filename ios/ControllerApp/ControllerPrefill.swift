import ControllerKit
import Foundation

/// Where App Intents and Shortcuts leave a request for Updraft's own screen (phase I15, spec 8.4 and A14). The Drive screen reads it when it appears
/// and puts the text in its field or selects the workflow; the person taps Run. Nothing here starts a run, a workflow or the microphone, and the
/// intents have no reference to the drive session. Not compiled locally; verified only by the macOS workflow.
@MainActor
final class ControllerPrefill: ObservableObject {
    static let shared = ControllerPrefill()
    private let inbox = PrefillInbox()
    @Published private(set) var revision = 0
    private let clock = SystemControllerClock()

    func post(task: String) { if inbox.post(task: task, nowMs: clock.nowMs) { revision += 1 } }
    func post(open appName: String) { if inbox.post(open: appName, nowMs: clock.nowMs) { revision += 1 } }
    func post(action: CommonAction) { inbox.post(action, nowMs: clock.nowMs); revision += 1 }
    func post(workflowId: String) { if inbox.post(workflowId: workflowId, nowMs: clock.nowMs) { revision += 1 } }

    /// The request, once.
    func take() -> PrefillRequest? { inbox.take(nowMs: clock.nowMs) }
}
