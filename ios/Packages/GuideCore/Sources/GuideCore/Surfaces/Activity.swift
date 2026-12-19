import Foundation

// The Live Activity (docs/NATIVE-APPS-SPEC.md 8.2, 8.3, phase I5), without ActivityKit: what the Lock Screen and the Dynamic
// Island show, how it is encoded (an activity's data may not pass 4 KB), and when it starts, updates, goes stale and ends.
// The app owns the activity and feeds it from `SessionSnapshot`; the widget extension only draws what `GuideActivityState`
// holds. Every word in the state is already in the user's language, so the widget needs no catalog.

/// What the widget draws. `Codable` and `Hashable` because ActivityKit requires both; everything is plain text and numbers.
public struct GuideActivityState: Codable, Hashable, Sendable {
    public enum Status: String, Codable, Hashable, Sendable {
        /// Waiting for the user's yes (a host, or the broadcast warning).
        case consent
        /// Waiting for the user to start the broadcast.
        case broadcast
        case waiting, thinking, speaking
        /// The app is suspended or its audio was taken: nothing is sent until it is open again.
        case paused
        case ended
    }

    public var status: Status
    /// One line under the title: what the guide is doing, or what the user must do.
    public var statusText: String
    /// "the Personal Hotspot row, near the top". Empty before the first pointer.
    public var stepText: String
    public var stepNumber: Int
    public var isListening: Bool
    public var framesLeft: Int
    /// Next and Repeat are shown only while the session can use them.
    public var canControl: Bool
    public var nextLabel: String
    public var repeatLabel: String
    public var stopLabel: String
    /// Shown when the activity went stale (the app stopped refreshing it): "Open Updraft to continue".
    public var staleText: String

    public init(status: Status, statusText: String, stepText: String = "", stepNumber: Int = 0, isListening: Bool = false, framesLeft: Int = FrameGate.maxFrames,
                canControl: Bool = false, nextLabel: String, repeatLabel: String, stopLabel: String, staleText: String) {
        self.status = status; self.statusText = statusText; self.stepText = stepText; self.stepNumber = stepNumber; self.isListening = isListening
        self.framesLeft = framesLeft; self.canControl = canControl; self.nextLabel = nextLabel; self.repeatLabel = repeatLabel
        self.stopLabel = stopLabel; self.staleText = staleText
    }
}

public enum GuideActivityLimits {
    /// ActivityKit refuses static attributes plus content state above 4,096 bytes. Stay well under it.
    public static let maxEncodedBytes = 3_000
    public static let goalMax = 80
    public static let stepMax = 120
    public static let statusMax = 80
    public static let labelMax = 24
    /// An activity the app has not refreshed for this long is shown as stale ("Open Updraft to continue").
    public static let staleAfterMs = 150_000.0
    /// The app refreshes a running activity this often, so it goes stale only when the app is gone.
    public static let heartbeatMs = 60_000.0
    /// How long the final state stays on the Lock Screen, in seconds.
    public static let dismissAfterDoneSeconds = 8
    public static let dismissAfterErrorSeconds = 30
}

public enum GuideActivityContent {
    /// The state for a snapshot, in the language of `l`. Model text (the step) and the goal are cleaned and cut like every other
    /// text from the model; nothing here is Markdown or a link.
    public static func make(_ s: SessionSnapshot, _ l: Localizer) -> GuideActivityState {
        let status: GuideActivityState.Status
        var text: String
        switch s.phase {
        case .idle: status = .waiting; text = l.t("ios.session.state.idle")
        case .awaitingConsent:
            status = .consent
            if let host = s.needsHostConsent { text = l.t("ios.activity.needsHost", ["host": host]) } else { text = l.t("ios.activity.needsStart") }
        case .awaitingBroadcast: status = .broadcast; text = l.t("ios.session.state.readyToBroadcast")
        case .waiting: status = .waiting; text = l.t("ios.session.state.waiting")
        case .thinking: status = .thinking; text = l.t("ios.session.state.thinking")
        case .speaking: status = .speaking; text = l.t("ios.session.state.speaking")
        case .paused: status = .paused; text = s.openToContinue ? l.t("ios.session.openToContinue") : l.t("ios.session.state.paused")
        case .ended: status = .ended; text = s.message.isEmpty ? l.t("ios.session.state.ended") : s.message
        }
        if s.isListening, status == .waiting { text = l.t("ios.activity.listening") }
        let control = status == .waiting || status == .thinking || status == .speaking
        return GuideActivityState(
            status: status, statusText: ModelText.clean(text, max: GuideActivityLimits.statusMax),
            stepText: ModelText.clean(s.stepText, max: GuideActivityLimits.stepMax), stepNumber: min(max(0, s.stepNumber), 99),
            isListening: s.isListening, framesLeft: min(max(0, s.framesLeft), FrameGate.maxFrames), canControl: control,
            nextLabel: ModelText.clean(l.t("ios.session.next"), max: GuideActivityLimits.labelMax),
            repeatLabel: ModelText.clean(l.t("ios.session.repeat"), max: GuideActivityLimits.labelMax),
            stopLabel: ModelText.clean(l.t("ios.session.stop"), max: GuideActivityLimits.labelMax),
            staleText: ModelText.clean(l.t("ios.session.openToContinue"), max: GuideActivityLimits.statusMax))
    }

    /// The static part of the activity: the goal the user gave, cut short.
    public static func goal(_ raw: String) -> String { ModelText.clean(raw, max: GuideActivityLimits.goalMax) }

    /// The JSON ActivityKit stores: both parts, with sorted keys so the size is stable. Nil when it would not fit.
    public static func encode(goal: String, state: GuideActivityState) -> Data? {
        let e = JSONEncoder(); e.outputFormatting = [.sortedKeys]
        guard let s = try? e.encode(state), let g = try? e.encode(["goal": goal]) else { return nil }
        return s.count + g.count <= GuideActivityLimits.maxEncodedBytes ? s : nil
    }

    public static func decode(_ data: Data) -> GuideActivityState? { try? JSONDecoder().decode(GuideActivityState.self, from: data) }

    /// Encoded size of the state and the goal together.
    public static func encodedBytes(goal: String, state: GuideActivityState) -> Int {
        let e = JSONEncoder(); e.outputFormatting = [.sortedKeys]
        return ((try? e.encode(state))?.count ?? 0) + ((try? e.encode(["goal": goal]))?.count ?? 0)
    }
}

/// Decides, snapshot by snapshot, what the app must tell ActivityKit. The app runs the action; this struct holds the memory.
public struct ActivityLifecycle: Sendable {
    public enum Action: Equatable, Sendable {
        case none
        case start(goal: String, state: GuideActivityState, staleAtMs: Double)
        case update(state: GuideActivityState, staleAtMs: Double)
        case end(state: GuideActivityState, dismissAfterSeconds: Int)
    }

    public private(set) var running = false
    private var last: GuideActivityState?
    private var lastRefreshMs = 0.0

    public init() {}

    /// `enabled` is `ActivityAuthorizationInfo().areActivitiesEnabled`: the user can switch Live Activities off for the app.
    public mutating func apply(_ snapshot: SessionSnapshot, localizer l: Localizer, enabled: Bool, nowMs: Double) -> Action {
        let state = GuideActivityContent.make(snapshot, l)
        if case .ended(let reason) = snapshot.phase {
            guard running else { return .none }
            running = false; last = nil
            var seconds = GuideActivityLimits.dismissAfterDoneSeconds
            if case .error = reason { seconds = GuideActivityLimits.dismissAfterErrorSeconds }
            return .end(state: state, dismissAfterSeconds: seconds)
        }
        if snapshot.phase == .idle { return .none }
        let stale = nowMs + GuideActivityLimits.staleAfterMs
        if !running {
            guard enabled else { return .none }
            running = true; last = state; lastRefreshMs = nowMs
            return .start(goal: GuideActivityContent.goal(snapshot.goal), state: state, staleAtMs: stale)
        }
        guard state != last else { return .none }
        last = state; lastRefreshMs = nowMs
        return .update(state: state, staleAtMs: stale)
    }

    /// ActivityKit refused to start the activity (too many, or the user switched them off a moment ago): forget it, so the next
    /// snapshot may try again and nothing is "updated" that does not exist.
    public mutating func startFailed() { running = false; last = nil }

    /// Call about once a minute while the app is alive: pushes the stale date forward. If the app is killed the calls stop and
    /// the activity shows "Open Updraft to continue" by itself.
    public mutating func heartbeat(nowMs: Double) -> Action {
        guard running, let state = last, nowMs - lastRefreshMs >= GuideActivityLimits.heartbeatMs else { return .none }
        lastRefreshMs = nowMs
        return .update(state: state, staleAtMs: nowMs + GuideActivityLimits.staleAfterMs)
    }
}
