import Foundation

/// A saved answer keeps the words only: never the screenshot, never a frame (docs/NATIVE-APPS-SPEC.md 8.5).
public struct SavedAnswer: Codable, Equatable, Sendable, Identifiable {
    public var id: String
    public var createdAtMs: Double
    public var question: String
    public var text: String
    /// The "where" phrases of the steps, in order.
    public var steps: [String]
}

public final class SavedAnswerStore: @unchecked Sendable {
    public static let storageKey = "updraft.saved.v1"
    public static let maxCount = 50
    private let store: KeyValueStore
    private let clock: SessionClock
    private let lock = NSLock()
    private var items: [SavedAnswer]

    public init(store: KeyValueStore, clock: SessionClock = SystemSessionClock()) {
        self.store = store; self.clock = clock
        if let d = store.data(forKey: Self.storageKey), let list = try? JSONDecoder().decode([SavedAnswer].self, from: d) { items = Array(list.prefix(Self.maxCount)) } else { items = [] }
    }

    /// Newest first.
    public var all: [SavedAnswer] { lock.lock(); defer { lock.unlock() }; return items }

    @discardableResult
    public func add(question: String, answer: GuideAnswer) -> SavedAnswer? {
        let text = answer.plainText
        if text.isEmpty { return nil }
        let entry = SavedAnswer(id: UUID().uuidString, createdAtMs: clock.nowMs, question: ModelText.clean(question, max: 200),
                                text: UTF16Text.prefix(text, ModelText.answerMax), steps: answer.steps.map(\.location))
        lock.lock(); defer { lock.unlock() }
        items.insert(entry, at: 0)
        if items.count > Self.maxCount { items.removeLast(items.count - Self.maxCount) }
        save()
        return entry
    }

    public func delete(id: String) { lock.lock(); defer { lock.unlock() }; items.removeAll { $0.id == id }; save() }
    public func deleteAll() { lock.lock(); defer { lock.unlock() }; items = []; save() }

    private func save() { store.set(items.isEmpty ? nil : try? JSONEncoder().encode(items), forKey: Self.storageKey) }
}
