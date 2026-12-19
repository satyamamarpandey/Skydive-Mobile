import Foundation

/// A dictionary that keeps insertion order, as a JavaScript object does (the order shows in the 60-app limit and in output).
public struct OrderedMap<Value: Equatable & Sendable>: Equatable, Sendable {
    public private(set) var keys: [String] = []
    private var storage: [String: Value] = [:]

    public init() {}
    public init(_ pairs: [(String, Value)]) { for (k, v) in pairs { self[k] = v } }

    public subscript(key: String) -> Value? {
        get { storage[key] }
        set {
            if let v = newValue {
                if storage[key] == nil { keys.append(key) }
                storage[key] = v
            } else if storage[key] != nil {
                storage[key] = nil
                keys.removeAll { $0 == key }
            }
        }
    }

    public var count: Int { keys.count }
    public var isEmpty: Bool { keys.isEmpty }
    public var pairs: [(key: String, value: Value)] { keys.map { ($0, storage[$0]!) } }
    public func contains(_ key: String) -> Bool { storage[key] != nil }
}
