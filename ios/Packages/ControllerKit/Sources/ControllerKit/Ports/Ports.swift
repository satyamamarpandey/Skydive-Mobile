import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

// The seams of the controller's Hands (docs/NATIVE-APPS-SPEC.md 9.3). Everything the Hands touch in the world is one of these, so the
// planner, the click sequence and the typing ladder run on Linux against a simulated pointer: the clock, the frames (with their OCR
// table), the board, the pasteboard, and the two answers only the session knows (is a confirmation pending, did the user clear this text).
// The device implementations are thin and live in ios/Controller (test bundle only until phase I14).

// MARK: time

public protocol ControllerClock: AnyObject, Sendable {
    /// Milliseconds on a monotonic clock. Frame times (`ScreenFrame.atMs`) are on the same clock.
    var nowMs: Double { get }
    func sleep(ms: Double) async
}

/// The real clock: monotonic time and `Task.sleep`.
public final class SystemControllerClock: ControllerClock, @unchecked Sendable {
    public init() {}
    public var nowMs: Double { Double(DispatchTime.now().uptimeNanoseconds) / 1_000_000 }
    public func sleep(ms: Double) async {
        guard ms > 0 else { return }
        try? await Task.sleep(nanoseconds: UInt64(ms * 1_000_000))
    }
}

// MARK: frames

/// One broadcast frame as the Hands need it: its luminance (for the pointer), and the OCR table (for the text under the pointer).
public struct ScreenFrame: Sendable {
    public var luma: LumaFrame
    public var table: OcrTable
    public init(luma: LumaFrame, table: OcrTable) { self.luma = luma; self.table = table }
    public var seq: Int { luma.seq }
    /// When the frame was captured, on the controller clock.
    public var atMs: Double { luma.atMs }
}

public protocol FrameProvider: Sendable {
    /// The newest frame that has arrived, or nil when none has.
    func newest() -> ScreenFrame?
    /// The first frame with `seq` above `seq` that was captured at or after `capturedAtOrAfterMs`; nil when none arrives within `timeoutMs`.
    func next(after seq: Int, capturedAtOrAfterMs: Double, timeoutMs: Double) async -> ScreenFrame?
}

// MARK: the board

public enum PortStatus: Equatable, Sendable {
    /// Armed: motion may be sent.
    case ready
    /// The board is in HOLD (E_HOLD for every motion command).
    case hold
    /// A confirmation is pending on the board (E_HOLD for every motion command).
    case confirmationPending
    /// The board's stop button latched, or the session ended in a stop.
    case stopped
    /// No session: not paired, not connected, link lost, or not yet armed.
    case notReady
}

public enum SendResult: Equatable, Sendable {
    /// The board accepted the frame (the counter was consumed and the command is queued).
    case accepted
    /// The board refused an authentic command (`E_HOLD`, `E_BUSY`, `E_RANGE`, `E_SHIFT`, `E_CHAR`, `E_PROFILE`, `E_STOPPED` ...).
    case refused(ProtoError)
    /// The session dropped it before it was written (a stop, a session loss, a pending confirmation, a link loss).
    case dropped(DropReason)
    /// The session refused it without writing anything (not armed, in HOLD, a confirmation pending, bad content, queue full).
    case rejected(BridgeKit.CommandError)
}

public enum SettleResult: Equatable, Sendable {
    /// The board reported its queue empty: the command has been played.
    case idle
    /// The board's `E_TIMEOUT` event: it dropped the command and released everything.
    case boardTimeout
    /// The link or the session changed while waiting.
    case interrupted(PortStatus)
    /// No `queue_empty` within the allowed time.
    case timedOut
}

/// BridgeKit's link behind the smallest surface the Hands need. `BridgeLinkPort` is the real one; tests use a simulated board.
public protocol BridgePort: AnyObject, Sendable {
    var boardProfile: BoardProfile? { get }
    var status: PortStatus { get }
    /// Submits one command and returns when the board has accepted or refused it (not when it has been played).
    func send(_ command: BridgeCommand) async -> SendResult
    /// Waits for the board to report its queue empty.
    func settle(maxMs: Double) async -> SettleResult
    /// `release_all`, urgent, never throws and never waits. The Hands' `stop()` calls it from any thread.
    func releaseAllNow()
}

// MARK: what only the session knows

/// Whether the app's own confirmation is pending (A5, H6): nothing may be sent while it is.
public protocol ConfirmationState: Sendable {
    var isPending: Bool { get }
}

/// A flag the session sets while a confirmation is shown and clears when it is answered.
public final class ConfirmationFlag: ConfirmationState, @unchecked Sendable {
    private let lock = NSLock()
    private var pending = false
    public init() {}
    public var isPending: Bool { lock.lock(); defer { lock.unlock() }; return pending }
    public func set(_ v: Bool) { lock.lock(); pending = v; lock.unlock() }
}

/// What the session wants to hear about: the belief about the front app is the session's (`FrontAppBelief`), the Hands only report.
public protocol HandsObserver: AnyObject, Sendable {
    /// Updraft did something with the pointer or the keys (a full-screen change that follows is explained).
    func handsActed(atMs: Double)
    /// Updraft opened an app by its name and the top hit matched.
    func handsOpened(appNamed: String, atMs: Double)
}

/// The fast path of 9.3: an App Intent or a Shortcut the user bound to an app name. Tried before Spotlight.
public protocol AppFastPath: Sendable {
    /// True when the app was opened.
    func open(appNamed name: String) async -> Bool
}

// MARK: the pasteboard (rung 2 of the typing ladder; H5)

/// What may be written: always a local-only item that expires after 10 seconds. There is no other way to make one.
public struct PasteboardItem: Equatable, Sendable {
    public static let expirySeconds = 10.0
    public let text: String
    public var localOnly: Bool { true }
    public var expiresAfterSeconds: Double { Self.expirySeconds }
    public init(text: String) { self.text = text }
}

public protocol PasteboardWriting: Sendable {
    /// False when the system refused (for instance the app is in the background, a device item of 9.7).
    func write(_ item: PasteboardItem) -> Bool
    /// Removes what `write` put there. Safe to call when nothing is there.
    func clear()
}

/// H5: "never uses the pasteboard for text the model wrote unless the user confirmed that text". The session grants a text after the
/// user confirmed it (the gate always asks for pasted text) or when it came from the user's own words; each grant is good for one paste,
/// for a short time. Without a grant the Hands do not touch the pasteboard.
public final class PasteClearance: @unchecked Sendable {
    public static let ttlMs = 60_000.0
    private let lock = NSLock()
    private var grants: [UInt64: Double] = [:]
    public init() {}

    public func grant(text: String, nowMs: Double) {
        lock.lock(); defer { lock.unlock() }
        prune(nowMs)
        grants[Self.key(text)] = nowMs + Self.ttlMs
    }

    /// True once per grant.
    public func consume(text: String, nowMs: Double) -> Bool {
        lock.lock(); defer { lock.unlock() }
        prune(nowMs)
        return grants.removeValue(forKey: Self.key(text)) != nil
    }

    public func revokeAll() { lock.lock(); grants.removeAll(); lock.unlock() }
    public var count: Int { lock.lock(); defer { lock.unlock() }; return grants.count }

    private func prune(_ now: Double) { grants = grants.filter { $0.value > now } }
    private static func key(_ text: String) -> UInt64 {
        var h: UInt64 = 0xcbf29ce484222325
        for b in text.utf8 { h ^= UInt64(b); h = h &* 0x100000001b3 }
        return h
    }
}

// MARK: HidProfile

/// What the owner's hardware tests (9.7 items 1 and 6) found about this setup. Both default to "not verified", which keeps the ladder at
/// rung 1 and rung 4 until the owner turns them on: the safe state is the one that types less.
public struct HidProfile: Equatable, Codable, Sendable {
    /// The keyboard that types is a keyboard-only profile (1 or 4) and the test showed it types Shift correctly (rung 3). The board's own
    /// `allow_shift` build property must also be on, or the board refuses the text with `E_SHIFT` and the ladder moves on.
    public var shiftVerified = false
    /// A local-only pasteboard item written by Updraft in the background was pasted by Cmd-V (rung 2).
    public var pasteboardVerified = false
    /// Which key reports mean Home on this phone. Fn-H (Full Keyboard Access) cannot be sent: `key` carries the USB modifier bitmap, which
    /// has no Fn. Cmd-H and the consumer-page Home are the two it can.
    public var homeKey: HomeKey = .commandH
    public enum HomeKey: String, Codable, Sendable { case commandH, consumerHome }

    public init(shiftVerified: Bool = false, pasteboardVerified: Bool = false, homeKey: HomeKey = .commandH) {
        self.shiftVerified = shiftVerified; self.pasteboardVerified = pasteboardVerified; self.homeKey = homeKey
    }

    public static let `default` = HidProfile()

    /// Rung 3 is available only for a keyboard with no mouse role (research: a composite device has Shift stripped on iPhone).
    func typesShift(keyboardBoard: BoardProfile?) -> Bool {
        guard shiftVerified, let b = keyboardBoard else { return false }
        return b.hasKeyboard && !b.hasMouse
    }
}

// MARK: failures

/// Why an action stopped. Every one of them ends the action cleanly: nothing more is sent, buttons and keys are released, and the
/// message goes to the planner as the result.
public enum ControllerFailure: Error, Equatable, Sendable {
    case noFreshFrame
    case trackingLost
    case notConverged(distancePx: Double)
    /// The screen is not what the gate judged (text changed, blocked screen, the token is too old, the pointer is off the target).
    case screenChanged(String)
    case confirmationPending
    case held
    case boardStopped
    case linkLost
    case cancelled
    case refused(ProtoError)
    case rejected(BridgeKit.CommandError)
    case boardTimeout
    case busy
    case notSupported(String)
    /// The ladder reached rung 4: the person has to type or dictate.
    case needsUser(String)
    case noEffect(String)

    public var message: String {
        switch self {
        case .noFreshFrame: return "no fresh frame of the screen, so nothing was moved"
        case .trackingLost: return "the pointer was lost and could not be found again"
        case .notConverged(let d): return "the pointer did not reach the target (\(Int(d.rounded())) px away after the corrections)"
        case .screenChanged(let why): return "the screen changed: \(why)"
        case .confirmationPending: return "a confirmation is pending, so nothing was sent"
        case .held: return "the board is holding (E_HOLD), so nothing was sent"
        case .boardStopped: return "the board is stopped: press its button twice to release it"
        case .linkLost: return "the link to the board was lost"
        case .cancelled: return "stopped"
        case .refused(let e): return "the board refused the command (\(e))"
        case .rejected(let e): return "the command was not sent (\(e))"
        case .boardTimeout: return "the board dropped the command (E_TIMEOUT)"
        case .busy: return "the Hands are already running an action"
        case .notSupported(let w): return "not supported: \(w)"
        case .needsUser(let w): return "needs you: \(w)"
        case .noEffect(let w): return "no effect: \(w)"
        }
    }
}
