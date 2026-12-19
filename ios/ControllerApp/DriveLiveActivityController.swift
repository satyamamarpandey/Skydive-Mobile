import ActivityKit
import ControllerKit
import Foundation

/// Runs the Live Activity of a drive session. What it shows is `DriveActivityContent.make` (ControllerKit, tested on Linux); this class only
/// calls ActivityKit. Not compiled locally; verified only by the macOS workflow. (device): the Lock Screen and Dynamic Island layouts, and that
/// the activity updates fast enough for a 24 s confirmation.
@MainActor
final class DriveLiveActivityController {
    private var activity: Activity<DriveActivityAttributes>?

    init() { Task { for a in Activity<DriveActivityAttributes>.activities { await a.end(nil, dismissalPolicy: .immediate) } } }

    func apply(_ snapshot: DriveSnapshot) {
        guard let state = DriveActivityContent.make(snapshot) else { end(nil); return }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        if state.isFinal { end(state); return }
        if let a = activity {
            Task { await a.update(ActivityContent(state: state, staleDate: Date().addingTimeInterval(150))) }
        } else {
            activity = try? Activity.request(attributes: DriveActivityAttributes(task: String(snapshot.task.prefix(80))),
                                             content: ActivityContent(state: state, staleDate: Date().addingTimeInterval(150)), pushType: nil)
        }
    }

    private func end(_ final: DriveActivityState?) {
        let a = activity; activity = nil
        Task { await a?.end(final.map { ActivityContent(state: $0, staleDate: nil) }, dismissalPolicy: .after(Date().addingTimeInterval(20))) }
    }
}
