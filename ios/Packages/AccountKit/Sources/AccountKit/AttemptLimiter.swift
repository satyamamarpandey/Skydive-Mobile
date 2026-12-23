import Foundation

/// Where the limiter keeps its numbers: outside the vault, no account data in it (3.12). The app backs it with the App Group defaults; tests with memory.
public protocol AccountKeyValue: AnyObject, Sendable {
    func data(forKey key: String) -> Data?
    func set(_ data: Data?, forKey key: String)
}

public final class InMemoryAccountKeyValue: AccountKeyValue, @unchecked Sendable {
    private let lock = NSLock()
    private var items: [String: Data] = [:]
    public init() {}
    public func data(forKey key: String) -> Data? { lock.lock(); defer { lock.unlock() }; return items[key] }
    public func set(_ data: Data?, forKey key: String) { lock.lock(); items[key] = data; lock.unlock() }
}

/// Courtesy back-off on the client (3.12): anybody can call the REST API directly, so this is about people, not about attackers. One per install.
///  - after each failed password attempt wait 1, 2, 4, ... up to 60 s; reset by a success or after 15 minutes with no failure;
///  - a verification or reset email: one per 60 s and five per day;
///  - after `TOO_MANY_ATTEMPTS_TRY_LATER` a pause of 5 minutes.
/// The numbers are plain counters and times: no address, no token, nothing about an account.
public final class AttemptLimiter: @unchecked Sendable {
    public static let storageKey = "updraft.account.limiter.v1"
    public static let tooManyPauseMs = 5.0 * 60 * 1000
    public static let maxBackoffMs = 60_000.0
    public static let failureMemoryMs = 15.0 * 60 * 1000
    public static let emailGapMs = 60_000.0
    public static let emailsPerDay = 5

    private struct State: Codable {
        var failures = 0
        var lastFailureMs = 0.0
        var pausedUntilMs = 0.0
        var lastEmailMs = 0.0
        var emailDay = -1
        var emailCount = 0
    }

    private let store: AccountKeyValue
    private let lock = NSLock()

    public init(store: AccountKeyValue) { self.store = store }

    private func load() -> State { store.data(forKey: Self.storageKey).flatMap { try? JSONDecoder().decode(State.self, from: $0) } ?? State() }
    private func save(_ s: State) { store.set(try? JSONEncoder().encode(s), forKey: Self.storageKey) }

    /// nil: a password attempt may go now. Otherwise the milliseconds to wait.
    public func waitBeforePasswordAttempt(nowMs: Double) -> Double? {
        lock.lock(); defer { lock.unlock() }
        var s = load()
        if s.failures > 0, nowMs - s.lastFailureMs > Self.failureMemoryMs { s.failures = 0; save(s) }
        var until = s.pausedUntilMs
        if s.failures > 0 { until = max(until, s.lastFailureMs + Self.backoffMs(failures: s.failures)) }
        return until > nowMs ? until - nowMs : nil
    }

    public static func backoffMs(failures n: Int) -> Double { min(maxBackoffMs, 1000 * pow(2, Double(max(0, min(n, 20)) - 1))) }

    public func recordFailure(nowMs: Double) {
        lock.lock(); defer { lock.unlock() }
        var s = load()
        if s.failures > 0, nowMs - s.lastFailureMs > Self.failureMemoryMs { s.failures = 0 }
        s.failures += 1; s.lastFailureMs = nowMs
        save(s)
    }

    public func recordSuccess() {
        lock.lock(); defer { lock.unlock() }
        var s = load(); s.failures = 0; s.pausedUntilMs = 0; save(s)
    }

    /// The service said `TOO_MANY_ATTEMPTS_TRY_LATER`.
    public func recordTooManyAttempts(nowMs: Double) {
        lock.lock(); defer { lock.unlock() }
        var s = load(); s.pausedUntilMs = nowMs + Self.tooManyPauseMs; save(s)
    }

    public func waitBeforeEmail(nowMs: Double) -> Double? {
        lock.lock(); defer { lock.unlock() }
        let s = load()
        if s.pausedUntilMs > nowMs { return s.pausedUntilMs - nowMs }
        let gapEnds = s.lastEmailMs + Self.emailGapMs
        if s.lastEmailMs > 0, gapEnds > nowMs { return gapEnds - nowMs }
        let day = Int(nowMs / 86_400_000)
        if s.emailDay == day, s.emailCount >= Self.emailsPerDay { return Double(day + 1) * 86_400_000 - nowMs }
        return nil
    }

    public func recordEmailSent(nowMs: Double) {
        lock.lock(); defer { lock.unlock() }
        var s = load()
        let day = Int(nowMs / 86_400_000)
        if s.emailDay != day { s.emailDay = day; s.emailCount = 0 }
        s.emailCount += 1; s.lastEmailMs = nowMs
        save(s)
    }
}
