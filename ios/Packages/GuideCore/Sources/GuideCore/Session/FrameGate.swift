import Foundation

/// Decides when the session may send a screen picture to the model (docs/NATIVE-APPS-SPEC.md 8.3). Pure: time and frames
/// are passed in, so the tests drive it with a fake clock.
///
/// - *On request*: a picture is sent when the user asks (says "next", taps Next), using the newest one.
/// - *Follow me*: a picture is sent when the screen has been still for 600 ms after a change, and at least 3 s after the last send.
/// - Both: at most 60 pictures and 10 minutes per session, and never two requests at once.
public struct FrameGate: Equatable, Sendable {
    public static let stableMs = 600.0
    public static let minGapMs = 3_000.0
    public static let maxFrames = 60
    public static let maxDurationMs = 10.0 * 60 * 1000

    public enum Cap: Equatable, Sendable { case frames, time }

    public enum Verdict: Equatable, Sendable {
        /// Send the picture with this sequence number now.
        case send(seq: Int)
        /// Nothing to do yet; look again at this time (nil: nothing is scheduled, an event will wake the gate).
        case wait(untilMs: Double?)
        /// A cap was reached: the session must end.
        case capReached(Cap)
    }

    public var pacing: Pacing
    public private(set) var startedAtMs: Double?
    public private(set) var framesSent = 0
    public private(set) var busy = false
    public private(set) var askPending = false
    private var latestSeq: Int?
    private var latestEpoch: Int?
    private var lastChangeMs: Double?
    private var lastSentMs: Double?
    private var lastSentSeq: Int?
    private var lastSentEpoch: Int?

    public init(pacing: Pacing = .onRequest) { self.pacing = pacing }

    public var framesLeft: Int { Swift.max(0, Self.maxFrames - framesSent) }

    public mutating func start(at nowMs: Double) {
        self = FrameGate(pacing: pacing)
        startedAtMs = nowMs
    }

    /// The extension wrote a new picture (the screen changed).
    public mutating func frameArrived(seq: Int, epoch: Int, at nowMs: Double) {
        if latestEpoch != epoch { lastSentSeq = nil }
        latestSeq = seq; latestEpoch = epoch; lastChangeMs = nowMs
    }

    /// The user asked for the next step.
    public mutating func userAsked() { askPending = true }

    /// The request finished (answer read, failed or cancelled).
    public mutating func completed() { busy = false }

    /// Records a send. Call it when the verdict was `.send` and the request starts.
    public mutating func sent(at nowMs: Double) {
        framesSent += 1; busy = true; askPending = false; lastSentMs = nowMs
        lastSentSeq = latestSeq; lastSentEpoch = latestEpoch
    }

    public func timeLeftMs(at nowMs: Double) -> Double {
        guard let s = startedAtMs else { return Self.maxDurationMs }
        return Swift.max(0, Self.maxDurationMs - (nowMs - s))
    }

    public func decide(at nowMs: Double) -> Verdict {
        guard let start = startedAtMs else { return .wait(untilMs: nil) }
        let capAt = start + Self.maxDurationMs
        if nowMs >= capAt { return .capReached(.time) }
        if busy { return .wait(untilMs: capAt) }
        let wantsFrame = askPending || (pacing == .followMe && hasUnsentChange)
        if wantsFrame && framesSent >= Self.maxFrames { return .capReached(.frames) }
        guard let seq = latestSeq else { return .wait(untilMs: capAt) }
        if askPending { return .send(seq: seq) }
        guard pacing == .followMe, hasUnsentChange, let changed = lastChangeMs else { return .wait(untilMs: capAt) }
        let stableAt = changed + Self.stableMs
        let gapAt = (lastSentMs ?? -Double.infinity) + Self.minGapMs
        let at = Swift.max(stableAt, gapAt)
        if nowMs >= at { return .send(seq: seq) }
        return .wait(untilMs: Swift.min(at, capAt))
    }

    private var hasUnsentChange: Bool {
        guard let seq = latestSeq else { return false }
        return lastSentSeq != seq || lastSentEpoch != latestEpoch
    }
}
