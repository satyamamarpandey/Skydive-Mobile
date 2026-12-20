import ActivityKit
import AppIntents
import ControllerKit
import GuideCore
import SwiftUI
import WidgetKit

@main
struct UpdraftControllerWidgetsBundle: WidgetBundle {
    var body: some Widget {
        DriveLiveActivity()
        ControllerControl()
    }
}

private func symbol(_ s: DriveActivityState.Status) -> String {
    switch s {
    case .thinking: return "ellipsis.bubble"
    case .working: return "hand.point.up.left"
    case .confirming: return "questionmark.circle"
    case .paused: return "pause.circle"
    case .stopped, .blocked, .error: return "stop.circle"
    case .done: return "checkmark.circle"
    }
}

/// The Lock Screen and Dynamic Island of a drive session. The confirmation number is drawn large; it is text on a screen and nothing speaks
/// it. The one button is Stop. Not compiled locally; verified only by the macOS workflow. (device): the layouts, and that the number is
/// readable from where the person holds the phone.
struct DriveLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: DriveActivityAttributes.self) { context in
            DriveLockScreenView(task: context.attributes.task, state: context.state, stale: context.isStale)
                .padding()
                .activityBackgroundTint(Color.black.opacity(0.35))
        } dynamicIsland: { context in
            let s = context.state
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) { Image(systemName: symbol(s.status)).font(.title2) }
                DynamicIslandExpandedRegion(.trailing) { if !s.code.isEmpty { Text(verbatim: s.code).font(.largeTitle.monospacedDigit().bold()) } }
                DynamicIslandExpandedRegion(.center) { Text(verbatim: s.headline).font(.headline) }
                // What is being asked is shown next to the number: a person who is in another app sees only the island, and a number without
                // its question is not a confirmation (security review of I14).
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 6) {
                        if !s.detail.isEmpty { Text(verbatim: s.detail).font(.footnote).lineLimit(5) }
                        if !s.howToAnswer.isEmpty { Text(verbatim: s.howToAnswer).font(.caption2).foregroundStyle(.secondary).lineLimit(2) }
                        DriveStopButton(state: s)
                    }
                }
            } compactLeading: {
                Image(systemName: symbol(s.status))
            } compactTrailing: {
                if !s.code.isEmpty { Text(verbatim: s.code).monospacedDigit() }
            } minimal: {
                Image(systemName: symbol(s.status))
            }
        }
    }
}

private struct DriveLockScreenView: View {
    let task: String
    let state: DriveActivityState
    let stale: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Image(systemName: symbol(state.status))
                Text(verbatim: state.modeText).font(.caption.bold())
                Text(verbatim: task).font(.subheadline).lineLimit(1)
            }
            Text(verbatim: stale ? state.staleText : state.headline).font(.headline)
            if !stale, !state.detail.isEmpty { Text(verbatim: state.detail).font(.callout).lineLimit(6) }
            if !stale, !state.code.isEmpty { Text(verbatim: state.code).font(.system(size: 48, weight: .bold, design: .rounded).monospacedDigit()) }
            if !stale, !state.howToAnswer.isEmpty { Text(verbatim: state.howToAnswer).font(.footnote).foregroundStyle(.secondary) }
            DriveStopButton(state: state)
        }
    }
}

private struct DriveStopButton: View {
    let state: DriveActivityState
    var body: some View {
        if !state.isFinal {
            Button(intent: StopDriveIntent()) {
                Text(verbatim: state.stopLabel).font(.footnote.bold()).padding(.horizontal, 12).padding(.vertical, 6).background(.thinMaterial, in: Capsule())
            }
            .buttonStyle(.plain)
        }
    }
}

/// On while the controller is enabled (the kill switch is off). Off engages the kill switch; on opens the app.
struct ControllerControl: ControlWidget {
    static let kind = "dev.updraft.controller.control"

    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: Self.kind, provider: ControllerControlProvider()) { isOn in
            ControlWidgetToggle(isOn: isOn, action: ToggleControllerControlIntent()) {
                Label { Text(verbatim: "Updraft controller") } icon: { Image(systemName: "hand.point.up.left") }
            } valueLabel: { on in
                Label { Text(verbatim: on ? "On" : "Off") } icon: { Image(systemName: on ? "checkmark.circle" : "stop.circle") }
            }
        }
        .displayName("Updraft Controller")
        .description("Turn the Updraft controller off at once. Turning it on opens Updraft.")
    }
}

struct ControllerControlProvider: ControlValueProvider {
    var previewValue: Bool { true }
    func currentValue() async throws -> Bool { !KillSwitch(store: UserDefaultsStore.shared() ?? InMemoryKeyValueStore()).isEngaged }
}
