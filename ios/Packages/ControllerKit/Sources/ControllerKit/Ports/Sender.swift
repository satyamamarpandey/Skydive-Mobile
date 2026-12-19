import Foundation
@preconcurrency import BridgeKit

/// Cancellation of one action: `stop()` sets it, every step of every action looks at it before it sends and after it waits.
final class ActionScope: @unchecked Sendable {
    private let lock = NSLock()
    private var flag = false
    /// When the gate issued the token of this action, on the controller clock (nil: not said, the click token then starts at the move).
    let issuedAtMs: Double?
    init(issuedAtMs: Double? = nil) { self.issuedAtMs = issuedAtMs }
    func cancel() { lock.lock(); flag = true; lock.unlock() }
    var isCancelled: Bool { lock.lock(); defer { lock.unlock() }; return flag }
}

/// The one place a command is handed to a board. Every motion, button, key and text command of every action goes through `play`, which
/// checks, in this order and before each one: the action was not stopped, the app's own confirmation is not pending (A5, H6), the board is
/// not in HOLD or waiting for a confirmation, it is not stopped, and a session exists. Then it sends, and it waits for the board to finish
/// playing. Any refusal, drop or timeout ends the action: the caller gets the failure and nothing else is sent.
///
/// The safety commands (`release_all`, `hold`, `release`) are the exception to the "nothing while pending" rule, since they are what a
/// pending confirmation needs; they still stop at a cancelled action only where that makes sense (`releaseEverything` ignores it).
final class Sender: @unchecked Sendable {
    let pointer: BridgePort
    let keyboard: BridgePort?
    let confirmation: ConfirmationState
    private let lock = NSLock()
    private var sentCount = 0

    init(pointer: BridgePort, keyboard: BridgePort?, confirmation: ConfirmationState) {
        self.pointer = pointer; self.keyboard = keyboard; self.confirmation = confirmation
    }

    private func bump() { lock.lock(); sentCount += 1; lock.unlock() }

    var commandsSent: Int { lock.lock(); defer { lock.unlock() }; return sentCount }

    /// Keys, text and consumer usages go to the keyboard board when there is a second one; everything else to the pointer board.
    func port(for command: BridgeCommand) -> BridgePort {
        if command.needsKeyboard, let k = keyboard { return k }
        return pointer
    }

    /// The reason nothing may be sent right now, or nil.
    func blocker(for command: BridgeCommand, scope: ActionScope) -> ControllerFailure? {
        if scope.isCancelled { return .cancelled }
        guard command.isMotion else { return nil }
        if confirmation.isPending { return .confirmationPending }
        // Both boards, when there are two: a hold or a pending confirmation on either one stops everything.
        for p in [pointer] + (keyboard.map { [$0] } ?? []) {
            switch p.status {
            case .ready: continue
            case .hold: return .held
            case .confirmationPending: return .confirmationPending
            case .stopped: return .boardStopped
            case .notReady: return .linkLost
            }
        }
        return nil
    }

    /// Sends `command`; with `settleMaxMs` set, also waits for the board to play it. Nil on success.
    func play(_ command: BridgeCommand, scope: ActionScope, settleMaxMs: Double? = nil) async -> ControllerFailure? {
        if let b = blocker(for: command, scope: scope) { return b }
        let port = port(for: command)
        bump()
        switch await port.send(command) {
        case .accepted: break
        case .refused(let e): return Sender.failure(refused: e)
        case .dropped(let why): return Sender.failure(dropped: why)
        case .rejected(let e): return Sender.failure(rejected: e)
        }
        guard let ms = settleMaxMs else { return scope.isCancelled ? .cancelled : nil }
        switch await port.settle(maxMs: ms) {
        case .idle: break
        case .boardTimeout: return .boardTimeout
        case .interrupted(let s): return Sender.failure(status: s)
        case .timedOut: return .linkLost
        }
        return scope.isCancelled ? .cancelled : nil
    }

    /// The safety commands (`hold`, `release`, `expect_confirm`), which the boards accept while a confirmation is pending, to every board
    /// (`onlyPointer`: the board that has the button). Not cancellable by an action's scope: a stop must still be able to hold and release.
    /// Returns the first failure; every board is tried.
    func playSafety(_ command: BridgeCommand, onlyPointer: Bool = false) async -> ControllerFailure? {
        precondition(!command.isMotion, "motion never goes this way")
        var first: ControllerFailure?
        for p in onlyPointer ? [pointer] : [pointer] + (keyboard.map { [$0] } ?? []) {
            bump()
            switch await p.send(command) {
            case .accepted: break
            case .refused(let e): first = first ?? Sender.failure(refused: e)
            case .dropped(let why): first = first ?? Sender.failure(dropped: why)
            case .rejected(let e): first = first ?? Sender.failure(rejected: e)
            }
        }
        return first
    }

    /// Releases every button and key on every board, whatever else is going on. Used on every exit of an action that may have a button
    /// down, and by `stop()`.
    func releaseEverything() {
        pointer.releaseAllNow()
        keyboard?.releaseAllNow()
    }

    static func failure(refused e: ProtoError) -> ControllerFailure {
        switch e {
        case .hold: return .held
        case .stopped: return .boardStopped
        case .timeout: return .boardTimeout
        default: return .refused(e)
        }
    }

    static func failure(dropped why: DropReason) -> ControllerFailure {
        switch why {
        case .stopped: return .boardStopped
        case .held: return .held
        case .confirmationPending: return .confirmationPending
        case .linkLost, .sessionEnded: return .linkLost
        case .notAccepted: return .linkLost
        }
    }

    static func failure(rejected e: BridgeKit.CommandError) -> ControllerFailure {
        switch e {
        case .confirmationPending: return .confirmationPending
        case .held: return .held
        case .stopped: return .boardStopped
        case .notArmed: return .linkLost
        default: return .rejected(e)
        }
    }

    static func failure(status s: PortStatus) -> ControllerFailure {
        switch s {
        case .ready: return .linkLost
        case .hold: return .held
        case .confirmationPending: return .confirmationPending
        case .stopped: return .boardStopped
        case .notReady: return .linkLost
        }
    }
}
