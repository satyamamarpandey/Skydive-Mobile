import AppIntents
import ControllerKit
import Foundation
import GuideCore

/// What a button outside the app can ask of the controller. Only these two, and both only stop: nothing here starts a run, allows a
/// confirmation or changes a setting (docs/NATIVE-APPS-SPEC.md 7.2 A14). Not compiled locally; verified only by the macOS workflow.
enum DriveControl: Equatable { case liveActivityStop, controlCenterOff }

@MainActor
final class ControllerHub {
    static let shared = ControllerHub()
    /// Set by the controller app at launch. In a process that has no session (the widget extension) it stays nil.
    var handler: ((DriveControl) -> Void)?

    func send(_ c: DriveControl) {
        if let handler { handler(c); return }
        // no session in this process: ending the broadcast is still possible, and the board's own heartbeat releases the pointer
        ControlDispatcher.stopWithoutSession(notifier: DarwinNotifier(), group: SharedIdentity.appGroup)
    }
}

/// The only button on the drive Live Activity. A button there could be pressed by the pointer, so there is no Allow.
struct StopDriveIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Stop"
    func perform() async throws -> some IntentResult { await ControllerHub.shared.send(.liveActivityStop); return .result() }
}

/// The Control Center control. Turning it off engages the kill switch and stops the run. Turning it on opens Updraft: only a touch inside
/// the app releases the kill switch.
struct ToggleControllerControlIntent: SetValueIntent {
    static let title: LocalizedStringResource = "Updraft controller"
    static let openAppWhenRun = true
    static let isDiscoverable = false

    @Parameter(title: "On")
    var value: Bool

    func perform() async throws -> some IntentResult {
        if !value { await ControllerHub.shared.send(.controlCenterOff) }
        return .result()
    }
}
