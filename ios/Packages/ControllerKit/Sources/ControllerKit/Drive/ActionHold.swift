import Foundation

/// "An account screen is open": one yes or no, and nothing else (docs/ACCOUNTS-SPEC.md 5, AC1, AC8). It carries no account state, no address and no
/// reason beyond its name, and it can only refuse: while it is held the Actor does nothing, a run cannot start, a clause heard by the voice layer waits,
/// and no confirmation can be answered "allow". The app sets it from the account latch; the safety layer never imports account code.
///
/// It is the iPhone twin of the `ActionHold` of the Android core (A5): the first check of the Actor, before the gate, exactly like a pending confirmation.
public final class ActionHold: @unchecked Sendable {
    /// The sentence a refused command and a refused run give (the same on every platform).
    public static let refusal = "blocked: sign-in open"
    public static let code = "hold:account"

    private let lock = NSLock()
    private var held = false

    public init() {}

    public var isHeld: Bool { lock.lock(); defer { lock.unlock() }; return held }
    public func set(_ on: Bool) { lock.lock(); held = on; lock.unlock() }
}
