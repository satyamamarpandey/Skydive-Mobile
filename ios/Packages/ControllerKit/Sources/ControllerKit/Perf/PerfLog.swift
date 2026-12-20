import Foundation
import GuideCore

// The performance log of the controller (docs/NATIVE-APPS-SPEC.md 9.6, 7.2 A11 and A15). It times the five stages the spec gives targets for, so the
// owner's hardware tests (9.7 item 8) and the person can see where the time goes. It is **local only**: the log is a list of entries kept in the app's
// own store; nothing here reads the network, and there is no way to send it anywhere. An entry has **three fields**, all numbers, booleans or one of
// five fixed words: the stage, the milliseconds and whether the step worked. It has no text, no app name, no screen content, no speech, no time of day.

/// The stages of 9.6, in the order of its table.
public enum PerfStage: String, Codable, CaseIterable, Sendable {
    /// App Intent, Shortcut or keyboard shortcut.
    case fastPath
    /// A tracked move and click on a visible text target, no model.
    case trackedClick
    /// The extra time when tracking was lost and the pointer had to be found again.
    case homing
    /// From the end of speech to the first action, with a cloud model and the OCR table.
    case speechToFirstAction
    /// One workflow step, no model, OCR-verified.
    case workflowStep

    /// The target of 9.6 (the upper end where it gives a range).
    public var budgetMs: Int {
        switch self {
        case .fastPath: return 300
        case .trackedClick: return 800
        case .homing: return 400
        case .speechToFirstAction: return 2_500
        case .workflowStep: return 1_000
        }
    }
}

public struct PerfEntry: Codable, Equatable, Sendable {
    public let stage: PerfStage
    public let ms: Int
    public let ok: Bool
    public init(stage: PerfStage, ms: Int, ok: Bool) { self.stage = stage; self.ms = ms; self.ok = ok }
    public var overBudget: Bool { ms > stage.budgetMs }
}

/// Where timings go. Implemented by `PerfLog`; the Hands and the session hold one optionally.
public protocol PerfSink: AnyObject, Sendable {
    func record(_ stage: PerfStage, ms: Double, ok: Bool)
}

public protocol PerfStore: AnyObject, Sendable {
    func read() -> [PerfEntry]
    func write(_ entries: [PerfEntry])
    func clear()
}

public final class MemoryPerfStore: PerfStore, @unchecked Sendable {
    private let lock = NSLock()
    private var entries: [PerfEntry] = []
    public init() {}
    public func read() -> [PerfEntry] { lock.lock(); defer { lock.unlock() }; return entries }
    public func write(_ e: [PerfEntry]) { lock.lock(); entries = e; lock.unlock() }
    public func clear() { lock.lock(); entries = []; lock.unlock() }
}

/// The log in the app's key-value store: JSON, local.
public final class KeyValuePerfStore: PerfStore, @unchecked Sendable {
    public static let storageKey = "updraft.controller.perf.v1"
    private let store: KeyValueStore
    public init(store: KeyValueStore) { self.store = store }
    public func read() -> [PerfEntry] { store.data(forKey: Self.storageKey).flatMap { try? JSONDecoder().decode([PerfEntry].self, from: $0) } ?? [] }
    public func write(_ entries: [PerfEntry]) { store.set(try? JSONEncoder().encode(entries), forKey: Self.storageKey) }
    public func clear() { store.set(nil, forKey: Self.storageKey) }
}

/// What the Setup screen shows for one stage.
public struct PerfSummary: Equatable, Sendable {
    public var stage: PerfStage
    public var count: Int
    public var medianMs: Int
    public var p90Ms: Int
    public var worstMs: Int
    public var overBudget: Int
    public var failed: Int
}

public final class PerfLog: PerfSink, @unchecked Sendable {
    /// The newest entries kept.
    public static let maxEntries = 200
    /// A step longer than this is a stall, not a measurement.
    public static let maxMs = 600_000
    private let store: PerfStore
    private let lock = NSLock()
    private var enabled: Bool

    public init(store: PerfStore, enabled: Bool = true) { self.store = store; self.enabled = enabled }

    public var isEnabled: Bool { lock.lock(); defer { lock.unlock() }; return enabled }
    public func setEnabled(_ on: Bool) { lock.lock(); enabled = on; lock.unlock() }

    public func record(_ stage: PerfStage, ms: Double, ok: Bool) {
        guard ms.isFinite else { return }
        lock.lock(); defer { lock.unlock() }
        guard enabled else { return }
        let e = PerfEntry(stage: stage, ms: Int(min(Double(Self.maxMs), max(0, ms.rounded()))), ok: ok)
        store.write(Array((store.read() + [e]).suffix(Self.maxEntries)))
    }

    /// Oldest first.
    public func entries(_ stage: PerfStage? = nil) -> [PerfEntry] {
        lock.lock(); defer { lock.unlock() }
        let all = store.read()
        return stage.map { s in all.filter { $0.stage == s } } ?? all
    }

    public func clear() { lock.lock(); store.clear(); lock.unlock() }

    /// One row per stage that has entries. Only successful steps count for the times: a step that failed took however long it took to fail.
    public func summary() -> [PerfSummary] {
        let all = entries()
        return PerfStage.allCases.compactMap { s in
            let mine = all.filter { $0.stage == s }
            guard !mine.isEmpty else { return nil }
            let ok = mine.filter(\.ok).map(\.ms).sorted()
            func pct(_ p: Double) -> Int { ok.isEmpty ? 0 : ok[min(ok.count - 1, Int((Double(ok.count - 1) * p).rounded(.up)))] }
            return PerfSummary(stage: s, count: mine.count, medianMs: pct(0.5), p90Ms: pct(0.9), worstMs: ok.last ?? 0, overBudget: mine.filter(\.overBudget).count, failed: mine.filter { !$0.ok }.count)
        }
    }
}

/// Times one stage on the controller clock.
public struct PerfTimer: Sendable {
    let clock: ControllerClock
    let startMs: Double
    public init(_ clock: ControllerClock) { self.clock = clock; startMs = clock.nowMs }
    public var elapsedMs: Double { max(0, clock.nowMs - startMs) }
    public func finish(_ stage: PerfStage, ok: Bool, into sink: PerfSink?) { sink?.record(stage, ms: elapsedMs, ok: ok) }
}
