import Foundation

/// The AuthLatch of ACCOUNTS-SPEC section 5: one per process, a counter held while a sign-in, sign-up, reset, account, deletion or second-factor
/// screen is composed and while a Google or Apple credential request is in flight (plus 2 s after it returns, so a late tap cannot land on the result).
///
/// While it is held nothing acts (AC8): the controller's drive session is stopped and refuses every command, a guide session is ended and its broadcast
/// asked to finish, frames that still arrive are discarded unread (AC12), the microphone is closed, and a result of a sign-in step is accepted only now (AC7).
/// It carries no account state: observers learn yes or no and nothing else.
public final class AuthLatch: @unchecked Sendable {
    public static let graceMs = 2_000.0

    public struct Hold: Hashable, Sendable { fileprivate let id: Int; public let reason: String }

    private let clock: @Sendable () -> Double
    private let lock = NSLock()
    private var holds: [Int: String] = [:]
    private var next = 1
    private var graceUntilMs = 0.0
    private var observers: [(@Sendable (Bool) -> Void)] = []
    private var lastNotified = false

    public init(nowMs: @escaping @Sendable () -> Double) { clock = nowMs }

    /// Held now: a screen or a credential request is open, or the 2 s after a request are not over.
    public var isHeld: Bool { lock.lock(); defer { lock.unlock() }; return !holds.isEmpty || clock() < graceUntilMs }
    public var holdCount: Int { lock.lock(); defer { lock.unlock() }; return holds.count }
    /// When the grace after the last release ends (0 when none runs): the app schedules one `reevaluate()` for then.
    public var graceEndsAtMs: Double { lock.lock(); defer { lock.unlock() }; return graceUntilMs }

    /// Observers are told the new yes or no whenever it changes. They run on the caller's thread.
    public func observe(_ f: @escaping @Sendable (Bool) -> Void) { lock.lock(); observers.append(f); lock.unlock() }

    @discardableResult
    public func acquire(_ reason: String) -> Hold {
        lock.lock()
        let h = Hold(id: next, reason: reason); next += 1
        holds[h.id] = reason
        lock.unlock()
        notifyIfChanged()
        return h
    }

    /// The screen is gone, or the request was cancelled before any result: held no longer.
    public func release(_ hold: Hold) {
        lock.lock(); holds[hold.id] = nil; lock.unlock()
        notifyIfChanged()
    }

    /// A credential request returned: the latch stays held 2 s more.
    public func releaseAfterGrace(_ hold: Hold) {
        lock.lock(); holds[hold.id] = nil; graceUntilMs = max(graceUntilMs, clock() + Self.graceMs); lock.unlock()
        notifyIfChanged()
    }

    /// Call when the grace may have ended (a timer): tells the observers if the answer changed.
    public func reevaluate() { notifyIfChanged() }

    private func notifyIfChanged() {
        lock.lock()
        let now = !holds.isEmpty || clock() < graceUntilMs
        let changed = now != lastNotified
        lastNotified = now
        let list = observers
        lock.unlock()
        if changed { for f in list { f(now) } }
    }
}
