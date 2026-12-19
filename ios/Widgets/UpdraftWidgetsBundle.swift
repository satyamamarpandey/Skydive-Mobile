import ActivityKit
import AppIntents
import GuideCore
import SwiftUI
import WidgetKit

@main
struct UpdraftWidgetsBundle: WidgetBundle {
    var body: some Widget {
        GuideLiveActivity()
        GuideControl()
    }
}

/// What the guide is doing, as a picture. (The words are in `GuideActivityState`, already in the user's language.)
private func symbol(_ s: GuideActivityState.Status) -> String {
    switch s {
    case .consent: return "hand.raised"
    case .broadcast: return "record.circle"
    case .waiting: return "questionmark.bubble"
    case .thinking: return "ellipsis.bubble"
    case .speaking: return "speaker.wave.2"
    case .paused: return "pause.circle"
    case .ended: return "checkmark.circle"
    }
}

/// The Lock Screen and Dynamic Island layouts of a guide session (docs/NATIVE-APPS-SPEC.md 8.3, phase I5). Every word is a
/// `Text(verbatim:)` of a string the app prepared; the buttons are the `LiveActivityIntent`s of `Shared/GuideIntents.swift`.
/// Tapping the activity opens the app, where the replay with the marks is. Not compiled locally; verified only by the macOS workflow.
struct GuideLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: GuideActivityAttributes.self) { context in
            LockScreenView(goal: context.attributes.goal, state: context.state, stale: context.isStale)
                .padding()
                .activityBackgroundTint(Color.black.opacity(0.35))
        } dynamicIsland: { context in
            let state = context.state, stale = context.isStale
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) { Image(systemName: symbol(state.status)).font(.title2) }
                DynamicIslandExpandedRegion(.trailing) {
                    if state.stepNumber > 0 { Text(verbatim: String(state.stepNumber)).font(.title2.bold()) }
                }
                DynamicIslandExpandedRegion(.center) {
                    Text(verbatim: stale ? state.staleText : (state.stepText.isEmpty ? state.statusText : state.stepText)).font(.callout).lineLimit(3)
                }
                DynamicIslandExpandedRegion(.bottom) { Buttons(state: state, stale: stale) }
            } compactLeading: {
                Image(systemName: symbol(state.status))
            } compactTrailing: {
                if state.stepNumber > 0 { Text(verbatim: String(state.stepNumber)) }
            } minimal: {
                Image(systemName: symbol(state.status))
            }
        }
    }
}

private struct LockScreenView: View {
    let goal: String
    let state: GuideActivityState
    let stale: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Image(systemName: symbol(state.status))
                Text(verbatim: goal).font(.headline).lineLimit(1)
            }
            Text(verbatim: stale ? state.staleText : state.statusText).font(.subheadline).foregroundStyle(.secondary)
            if !state.stepText.isEmpty && !stale { Text(verbatim: state.stepText).font(.title3.bold()).lineLimit(3) }
            Buttons(state: state, stale: stale)
        }
    }
}

/// Next and Repeat while the session can use them; Stop always (until the session has ended).
private struct Buttons: View {
    let state: GuideActivityState
    let stale: Bool

    var body: some View {
        HStack(spacing: 8) {
            if state.canControl && !stale {
                Button(intent: NextStepIntent()) { pill(state.nextLabel) }
                Button(intent: RepeatStepIntent()) { pill(state.repeatLabel) }
            }
            if state.status != .ended { Button(intent: StopGuideIntent()) { pill(state.stopLabel) } }
        }
        .buttonStyle(.plain)
    }

    private func pill(_ title: String) -> some View {
        Text(verbatim: title).font(.footnote.bold()).padding(.horizontal, 12).padding(.vertical, 6).background(.thinMaterial, in: Capsule())
    }
}

/// The Control Center control: on while a session runs. Turning it on opens the app on the guide tab (a goal and a broadcast
/// need the person); turning it off stops. (docs/NATIVE-APPS-SPEC.md 8.2)
struct GuideControl: ControlWidget {
    static let kind = "dev.updraft.guide.control"

    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: Self.kind, provider: GuideControlProvider()) { isOn in
            ControlWidgetToggle(isOn: isOn, action: ToggleGuideControlIntent()) {
                Label { Text(verbatim: WidgetText.string("ios.control.title")) } icon: { Image(systemName: "questionmark.bubble") }
            } valueLabel: { on in
                Label { Text(verbatim: WidgetText.string(on ? "ios.control.on" : "ios.control.off")) } icon: { Image(systemName: on ? "stop.circle" : "play.circle") }
            }
        }
        .displayName("Updraft Guide")
        .description("Start or stop an Updraft guide session.")
    }
}

struct GuideControlProvider: ControlValueProvider {
    var previewValue: Bool { false }
    func currentValue() async throws -> Bool { SessionFlagStore(store: UserDefaultsStore.shared() ?? InMemoryKeyValueStore()).isActive }
}

/// The user's language for the widget's own words (the control). The Live Activity needs none: its state is already translated.
enum WidgetText {
    static func string(_ key: String) -> String {
        let settings = SettingsStore(store: UserDefaultsStore.shared() ?? InMemoryKeyValueStore())
        return settings.localizer(deviceLanguages: Locale.preferredLanguages).t(key)
    }
}
