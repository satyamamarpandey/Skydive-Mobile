import Foundation

// The buttons that act on a session from outside the app (docs/NATIVE-APPS-SPEC.md 8.2, 8.4, phase I5): Next, Repeat and Stop on
// the Live Activity, and the Control Center control. ActivityKit, WidgetKit and AppIntents code is a thin shell around this file.
//
// Rules, all tested:
//  - Next is the only command that can lead to a picture leaving the iPhone. It is passed on only when a session is running AND
//    this provider's host is allowed. Otherwise it does nothing and says why.
//  - Repeat sends nothing (it says the last words again). Stop always works, even with no session: it then ends the broadcast.
//  - Nothing here can write settings, keys or consent: it holds `ConsentReading` and a settings getter, nothing else.

public enum ControlCommand: String, Codable, Equatable, Sendable {
    case next, repeatStep, stop
}

/// What a running session offers the buttons.
@MainActor
public protocol GuideControlling: AnyObject {
    var isActive: Bool { get }
    func userAskedNext()
    func repeatStep()
    func stop()
}

extension GuideSession: GuideControlling {}

@MainActor
public final class ControlDispatcher {
    public enum Result: Equatable, Sendable {
        /// The session got the command.
        case forwarded
        /// No session is running: nothing to do (Next, Repeat).
        case noSession
        /// Next was held back: the host is not allowed. The activity tells the user to open Updraft.
        case needsConsent(host: String)
        /// Stop with no session in this process: the broadcast was asked to end and the app (if alive) was told.
        case stoppedWithoutSession
    }

    private weak var session: GuideControlling?
    private let settings: () -> AppSettings
    private let consent: ConsentReading
    private let notifier: Notifier
    private let group: String
    private let pending: PendingIntentStore?

    public init(session: GuideControlling?, settings: @escaping () -> AppSettings, consent: ConsentReading, notifier: Notifier, group: String, pending: PendingIntentStore? = nil) {
        self.session = session; self.settings = settings; self.consent = consent; self.notifier = notifier; self.group = group; self.pending = pending
    }

    public func attach(_ session: GuideControlling?) { self.session = session }

    /// Stop from a process that has no session (the widget extension, or an app that was relaunched for the button). Needs no
    /// settings, no consent and no key: ending a broadcast is always allowed.
    public nonisolated static func stopWithoutSession(notifier: Notifier, group: String) {
        notifier.post(DarwinNotice.stop(group: group))
        notifier.post(DarwinNotice.stopRequested(group: group))
    }

    @discardableResult
    public func handle(_ command: ControlCommand) -> Result {
        let active = session?.isActive == true
        switch command {
        case .stop:
            if active { session?.stop(); return .forwarded }
            // no session here (the app was killed, or this ran in another process): end the broadcast and tell the app if it is alive
            Self.stopWithoutSession(notifier: notifier, group: group)
            return .stoppedWithoutSession
        case .repeatStep:
            guard active else { return .noSession }
            session?.repeatStep(); return .forwarded
        case .next:
            guard active else { return .noSession }
            let s = settings()
            if let host = ConsentLedger.consentHost(provider: s.provider, baseUrl: s.baseUrl), !consent.isGranted(host: host) {
                pending?.post(.showConsent(host: host))
                return .needsConsent(host: host)
            }
            session?.userAskedNext(); return .forwarded
        }
    }
}

/// "A session is running", written by the app into the App Group so the Control Center control (another process) can show its
/// state. It expires: a flag left behind by a killed app stops counting after longer than any session can run.
public final class SessionFlagStore: @unchecked Sendable {
    public static let storageKey = "updraft.session.flag.v1"
    public static let ttlMs = FrameGate.maxDurationMs + 120_000
    private struct Flag: Codable { var active: Bool; var atMs: Double }
    private let store: KeyValueStore
    private let clock: SessionClock

    public init(store: KeyValueStore, clock: SessionClock = SystemSessionClock()) { self.store = store; self.clock = clock }

    public func set(active: Bool) {
        store.set(active ? try? JSONEncoder().encode(Flag(active: true, atMs: clock.nowMs)) : nil, forKey: Self.storageKey)
    }

    public var isActive: Bool {
        guard let d = store.data(forKey: Self.storageKey), let f = try? JSONDecoder().decode(Flag.self, from: d), f.active else { return false }
        let age = clock.nowMs - f.atMs
        return age >= -60_000 && age <= Self.ttlMs
    }
}

/// The Control Center toggle. Starting needs a goal and a broadcast, both of which need the app, so "on" opens the app and
/// "off" stops. A control cannot start a broadcast by itself (only the system picker or Control Center's own recording tile can).
public enum ControlCenterLogic {
    public enum Request: Equatable, Sendable {
        /// Open the app on the guide tab so the user can say what they want to do.
        case openApp
        case stop
        case nothing
    }

    public static func request(turnOn: Bool, sessionActive: Bool) -> Request {
        if turnOn { return sessionActive ? .nothing : .openApp }
        return .stop
    }

    /// The value the control shows.
    public static func value(flag: SessionFlagStore) -> Bool { flag.isActive }
}
