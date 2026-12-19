import Foundation
import GuideCore

/// The kill switch of the controller (docs/NATIVE-APPS-SPEC.md 7.2 A9, 4.6): everything stops within one command, and it needs no network
/// and no model. On the iPhone it is a persistent "controller off" flag. Engaging it stops the run in progress and keeps every later run from
/// starting (`DrivePreflight`) until the person turns the controller on again **in Updraft itself**: no intent, Live Activity button,
/// Control Center control, share or shortcut can turn it back on (A14). It is read by the Actor before every command.
public final class KillSwitch: @unchecked Sendable {
    public static let storageKey = "updraft.controller.kill.v1"
    private let store: KeyValueStore
    private let lock = NSLock()
    private var listeners: [@Sendable () -> Void] = []

    public init(store: KeyValueStore) { self.store = store }

    public var isEngaged: Bool { store.data(forKey: Self.storageKey) != nil }

    /// Registers what must happen at once when the switch is engaged (the session's `stop(.killSwitch)`).
    public func onEngage(_ f: @escaping @Sendable () -> Void) { lock.lock(); listeners.append(f); lock.unlock() }

    public func engage() {
        store.set(Data("1".utf8), forKey: Self.storageKey)
        lock.lock(); let l = listeners; lock.unlock()
        for f in l { f() }
    }

    /// Only the controller settings screen calls this (a touch in Updraft's own UI).
    public func release() { store.set(nil, forKey: Self.storageKey) }
}
