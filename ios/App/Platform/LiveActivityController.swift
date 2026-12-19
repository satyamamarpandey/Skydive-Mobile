import ActivityKit
import Foundation
import GuideCore

/// Runs the Live Activity of a guide session. The decisions (when to start, update, refresh and end; what the state holds) are
/// `ActivityLifecycle` and `GuideActivityContent` in GuideCore; this class only calls ActivityKit with what they say.
/// Not compiled locally; verified only by the macOS workflow. (device): check the Lock Screen and Dynamic Island layouts, the
/// three buttons, and that the activity shows "Open Updraft to continue" about two and a half minutes after the app is killed.
@MainActor
final class LiveActivityController {
    private var life = ActivityLifecycle()
    private var activity: Activity<GuideActivityAttributes>?
    private var heartbeat: Task<Void, Never>?
    private let clock: SessionClock

    init(clock: SessionClock) {
        self.clock = clock
        // a session never survives the app, so an activity left by an earlier run is ended at once
        Task { for a in Activity<GuideActivityAttributes>.activities { await a.end(nil, dismissalPolicy: .immediate) } }
    }

    func apply(_ snapshot: SessionSnapshot, localizer: Localizer) {
        let enabled = ActivityAuthorizationInfo().areActivitiesEnabled
        run(life.apply(snapshot, localizer: localizer, enabled: enabled, nowMs: clock.nowMs))
    }

    private func run(_ action: ActivityLifecycle.Action) {
        switch action {
        case .none:
            break
        case .start(let goal, let state, let staleAtMs):
            do {
                activity = try Activity.request(attributes: GuideActivityAttributes(goal: goal),
                                                content: ActivityContent(state: state, staleDate: date(staleAtMs)), pushType: nil)
                startHeartbeat()
            } catch {
                life.startFailed()
            }
        case .update(let state, let staleAtMs):
            let a = activity
            Task { await a?.update(ActivityContent(state: state, staleDate: date(staleAtMs))) }
        case .end(let state, let seconds):
            let a = activity
            activity = nil; heartbeat?.cancel(); heartbeat = nil
            Task { await a?.end(ActivityContent(state: state, staleDate: nil), dismissalPolicy: .after(Date().addingTimeInterval(Double(seconds)))) }
        }
    }

    private func startHeartbeat() {
        heartbeat?.cancel()
        heartbeat = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(GuideActivityLimits.heartbeatMs / 1000))
                guard !Task.isCancelled, let self else { return }
                self.run(self.life.heartbeat(nowMs: self.clock.nowMs))
            }
        }
    }

    private func date(_ ms: Double) -> Date { Date(timeIntervalSince1970: ms / 1000) }
}
