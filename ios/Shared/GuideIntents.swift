import AppIntents
import Foundation
import GuideCore

/// The buttons on the Live Activity and the Control Center control. Compiled into the app and into the widget extension (the
/// widget needs the types to draw `Button(intent:)`), but `perform()` runs in the app's process: the system starts the app in
/// the background for a `LiveActivityIntent`. All decisions are in GuideCore (`ControlDispatcher`: "Next" reaches the session
/// only when the provider's host is allowed; "Stop" always works). No intent here can change settings, keys or consent.
/// Not compiled locally; verified only by the macOS workflow.
@MainActor
final class ControlHub {
    static let shared = ControlHub()
    /// Set by the app when it starts. In a process that has no session (the widget extension) it stays nil.
    var handler: ((ControlCommand) -> Void)?
    /// Opens the guide tab; set by the app.
    var openGuide: (() -> Void)?

    func openGuideTab() { openGuide?() }

    func send(_ command: ControlCommand) {
        if let handler { handler(command); return }
        // no session in this process: stopping is still possible, nothing else is
        if command == .stop { ControlDispatcher.stopWithoutSession(notifier: DarwinNotifier(), group: SharedIdentity.appGroup) }
    }
}

struct NextStepIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Next step"
    static let isDiscoverable = false
    func perform() async throws -> some IntentResult { await ControlHub.shared.send(.next); return .result() }
}

struct RepeatStepIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Repeat step"
    static let isDiscoverable = false
    func perform() async throws -> some IntentResult { await ControlHub.shared.send(.repeatStep); return .result() }
}

struct StopGuideIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Stop guide"
    func perform() async throws -> some IntentResult { await ControlHub.shared.send(.stop); return .result() }
}

/// The Control Center toggle. Turning it on opens the app on the guide tab (a goal and a broadcast need the person); turning it
/// off stops. It opens the app either way: a control that runs code in the app has to.
struct ToggleGuideControlIntent: SetValueIntent {
    static let title: LocalizedStringResource = "Updraft guide"
    static let openAppWhenRun = true
    static let isDiscoverable = false

    @Parameter(title: "On")
    var value: Bool

    func perform() async throws -> some IntentResult {
        let flag = SessionFlagStore(store: UserDefaultsStore.shared() ?? InMemoryKeyValueStore())
        switch ControlCenterLogic.request(turnOn: value, sessionActive: flag.isActive) {
        case .openApp:
            PendingIntentStore(store: UserDefaultsStore.shared() ?? InMemoryKeyValueStore()).post(.openAsk)
            await ControlHub.shared.openGuideTab()
        case .stop: await ControlHub.shared.send(.stop)
        case .nothing: break
        }
        return .result()
    }
}
