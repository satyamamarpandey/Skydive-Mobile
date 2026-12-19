import Foundation
import GuideCore
import GateKit

// The activity log of the controller (docs/NATIVE-APPS-SPEC.md 7.2 A12, A15; `audit/Audit.kt` of the Android core). One line per command that
// reached the gate. It never holds typed text (only how long it was), a screen's text beyond the 40 characters of a target's name, a model
// reply or a number of a confirmation. It is local, it is never put in a prompt, and it never leaves the phone.

/// The newest entries the log keeps.
public let maxAuditEntries = 300

public struct AuditEntry: Codable, Equatable, Sendable {
    public var t: Double
    /// `cmd` for a command, `run` for a run that did not start or ended, `stop` for a stop.
    public var kind = "cmd"
    /// Always `iphone-ocr`: the fidelity the line was judged at.
    public var surface = "iphone-ocr"
    public var app = ""
    public var verb = ""
    public var risk = ""
    /// `ran`, `failed`, `planned`, `refused`, `declined`, `timeout`, `cancelled`, `contained`, `stopped`.
    public var outcome = "ran"
    public var confirmed = false
    public var code = ""
    public var desc = ""

    public init(t: Double, kind: String = "cmd", app: String = "", verb: String = "", risk: String = "", outcome: String = "ran", confirmed: Bool = false, code: String = "", desc: String = "") {
        self.t = t; self.kind = kind; self.app = app; self.verb = verb; self.risk = risk; self.outcome = outcome; self.confirmed = confirmed; self.code = code; self.desc = desc
    }
}

public protocol AuditStore: AnyObject, Sendable {
    func read() -> [AuditEntry]
    func write(_ entries: [AuditEntry])
    func clear()
}

public final class MemoryAuditStore: AuditStore, @unchecked Sendable {
    private let lock = NSLock()
    private var entries: [AuditEntry] = []
    public init() {}
    public func read() -> [AuditEntry] { lock.lock(); defer { lock.unlock() }; return entries }
    public func write(_ e: [AuditEntry]) { lock.lock(); entries = e; lock.unlock() }
    public func clear() { lock.lock(); entries = []; lock.unlock() }
}

/// The log in the app's key-value store (the App Group's defaults in the app): JSON, local.
public final class KeyValueAuditStore: AuditStore, @unchecked Sendable {
    public static let storageKey = "updraft.controller.audit.v1"
    private let store: KeyValueStore
    public init(store: KeyValueStore) { self.store = store }
    public func read() -> [AuditEntry] { store.data(forKey: Self.storageKey).flatMap { try? JSONDecoder().decode([AuditEntry].self, from: $0) } ?? [] }
    public func write(_ entries: [AuditEntry]) { store.set(try? JSONEncoder().encode(entries), forKey: Self.storageKey) }
    public func clear() { store.set(nil, forKey: Self.storageKey) }
}

/// Append, list newest first, clear. Never throws and never blocks a run: a log failure is silent.
public final class AuditLog: @unchecked Sendable {
    private let store: AuditStore
    private let max: Int
    private let lock = NSLock()

    public init(store: AuditStore, max: Int = maxAuditEntries) { self.store = store; self.max = max }

    @discardableResult
    public func record(_ e: AuditEntry) -> AuditEntry {
        lock.lock(); defer { lock.unlock() }
        store.write(Array((store.read() + [e]).suffix(max)))
        return e
    }

    /// Newest first.
    public func list(app: String? = nil, limit: Int = 50) -> [AuditEntry] {
        lock.lock(); defer { lock.unlock() }
        let all = store.read().reversed()
        return Array((app.map { a in all.filter { $0.app == a } } ?? Array(all)).prefix(limit))
    }

    public func clear() { lock.lock(); store.clear(); lock.unlock() }
}

/// One line for the log (`auditDescribe`): typed text is never stored (its length is), `say`, `note` and `answer` text is dropped.
public func auditDescribe(_ cmd: Command, target: GateElement?) -> String {
    let a = cmd.args
    let what: String = target.map { "\($0.role ?? "text") \"\(UTF16Text.prefix(MatchText.displayText($0.name), 40))\"" } ?? ""
    func at() -> String { "at \(a.x.map(jsNumberString) ?? "?"), \(a.y.map(jsNumberString) ?? "?")" }
    switch cmd.verb {
    case .tap: return target != nil ? "Tap \(what)" : "Tap \(at())"
    case .double: return target != nil ? "Double-tap \(what)" : "Double-tap \(at())"
    case .long: return target != nil ? "Long-press \(what)" : "Long-press \(at())"
    case .press: return a.element != nil ? "Press \(what)" : "Press \(a.key ?? "?")"
    case .type: return "Type \((a.text ?? "").utf16.count) characters" + (target != nil ? " into \(what)" : "")
    case .focus: return "Focus \(what)"
    case .scroll: return "Scroll"
    case .drag: return "Swipe"
    case .open: return "Open \(UTF16Text.prefix(a.name ?? "", 40))"
    case .say: return "Say"
    case .note: return "Note"
    case .answer: return "Answer"
    case .done: return "Done"
    default: return cmd.verb.rawValue.prefix(1).uppercased() + cmd.verb.rawValue.dropFirst()
    }
}
