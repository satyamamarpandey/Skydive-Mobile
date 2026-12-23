import Foundation

/// Everything the Broadcast Upload Extension decides, without ReplayKit: when to look, whether the screen changed, when to
/// encode, and in which order to write and notify. `SampleHandler` only turns a `CMSampleBuffer` into the three closures.
public final class BroadcastSampler: @unchecked Sendable {
    public enum Outcome: Equatable, Sendable {
        case tooSoon
        case unchanged
        case noHash
        case encodeFailed
        case wrote(FrameState)
        case writeFailed(String)
        /// An account screen is open: the buffer was dropped before anything was read from it (AC12).
        case held
    }

    private let store: FrameStore
    private let notifier: Notifier
    private let group: String
    private let clock: SessionClock
    private var sampler: FrameSampler
    private let maxEdge: Int
    private let lock = NSLock()
    public private(set) var counts = (wrote: 0, unchanged: 0, tooSoon: 0, failed: 0)
    /// Buffers dropped unread because an account screen was open.
    public private(set) var heldCount = 0
    private var holdCheckedAtMs = -Double.infinity
    private var holdOn = false
    /// The marker is read at most this often: buffers arrive many times a second.
    static let holdCheckEveryMs = 250.0

    /// `maxEdge` is the longest side of a written frame (1,024; the controller's pacing, spec 9.2, uses 720).
    public init(store: FrameStore, notifier: Notifier, group: String, clock: SessionClock, sampler: FrameSampler = FrameSampler(), maxEdge: Int = ScalePlan.maxEdge) {
        self.store = store; self.notifier = notifier; self.group = group; self.clock = clock; self.sampler = sampler; self.maxEdge = maxEdge
    }

    public func start() throws {
        try store.prepare()
        notifier.post(DarwinNotice.started(group: group))
    }

    /// One video buffer that needs no turning (tests and callers that have no orientation).
    public func handle(width: Int, height: Int, hash: () -> LumaHash?, encode: (_ width: Int, _ height: Int) -> [UInt8]?) -> Outcome {
        handle(width: width, height: height, orientation: .up, hash: hash, encode: { encode($0.width, $0.height) })
    }

    /// One video buffer. `hash` and `encode` are called only when needed, so a buffer that is dropped costs almost nothing:
    /// the rate check runs first, then the hash, then (only if the screen changed) the turn, scale and JPEG. The hash is taken
    /// from the buffer as it is (a turned screen changes the same cells), but the size written to `state.json` and the picture
    /// are the upright ones, so a landscape app reaches the model the right way up.
    public func handle(width: Int, height: Int, orientation: FrameOrientation, hash: () -> LumaHash?, encode: (_ plan: OrientationPlan.Plan) -> [UInt8]?) -> Outcome {
        lock.lock(); defer { lock.unlock() }
        // An account screen is open (ACCOUNTS-SPEC AC12): the buffer is dropped before anything is read from it. No hash is kept, nothing is
        // encoded, nothing is written, and the "still running" time is not refreshed either: this broadcast has been asked to finish.
        if isHeld() { heldCount += 1; return .held }
        store.touch() // "still running", whether or not this buffer is looked at (rate-limited inside)
        guard sampler.shouldLook(at: clock.nowMs) else { counts.tooSoon += 1; return .tooSoon }
        guard let h = hash() else { counts.failed += 1; return .noHash }
        guard sampler.consider(h) == .send else { counts.unchanged += 1; return .unchanged }
        guard let plan = OrientationPlan.make(sourceWidth: width, sourceHeight: height, orientation: orientation, maxEdge: maxEdge) else { counts.failed += 1; sampler.reset(); return .encodeFailed }
        guard let jpeg = encode(plan) else { counts.failed += 1; sampler.reset(); return .encodeFailed }
        do {
            let state = try store.append(jpeg: jpeg, width: plan.width, height: plan.height)
            notifier.post(DarwinNotice.frame(group: group))
            counts.wrote += 1
            return .wrote(state)
        } catch {
            counts.failed += 1; sampler.reset()
            return .writeFailed("\(error)")
        }
    }

    /// Called by the extension's own timer, because ReplayKit may deliver no buffer at all while the screen does not change:
    /// keeps `state.json` marked alive so the app can tell a quiet broadcast from an extension that was killed.
    public func heartbeat() { lock.lock(); defer { lock.unlock() }; if !isHeld() { store.touch() } }

    /// Called with the lock held. At most one file read per 250 ms.
    private func isHeld() -> Bool {
        let now = clock.nowMs
        if now - holdCheckedAtMs >= Self.holdCheckEveryMs || now < holdCheckedAtMs { holdCheckedAtMs = now; holdOn = store.holdIsOn(nowMs: now) }
        return holdOn
    }

    /// The broadcast ended: delete every file, then tell the app.
    public func finish() {
        store.deleteAll()
        notifier.post(DarwinNotice.ended(group: group))
    }
}

public enum EyesError: Error, Equatable, Sendable { case noFrame }

/// `Eyes` for the guide: the newest frame the extension wrote. Fidelity is pixels: there are no elements, only a picture.
public struct BroadcastEyes: Eyes {
    private let store: FrameStore
    public init(store: FrameStore) { self.store = store }

    public var fidelity: Fidelity { .pixels }

    public func observe() async throws -> Observation {
        guard let (_, frame) = store.latest() else { throw EyesError.noFrame }
        return Observation(elements: [], width: frame.width, height: frame.height, frontApp: .unknown, frame: frame)
    }

    public func resolve(_ cmd: Command) -> Target? { nil }
    public func frontApp() -> FrontApp { .unknown }
    public func focused() -> Target? { nil }
}
