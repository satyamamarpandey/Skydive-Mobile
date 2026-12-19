import Foundation
@preconcurrency import BridgeKit

/// What `BridgeLinkPort` needs of BridgeKit's link. `BridgeLink` conforms below; a test can supply any other.
public protocol BridgeSubmitting: AnyObject {
    var linkState: LinkState { get }
    var boardInfo: BoardInfo? { get }
    /// nil while there is no session (not paired, not connected).
    var sessionPhase: SessionPhase? { get }
    var isConfirmationPending: Bool { get }
    @discardableResult func submit(_ command: BridgeCommand) throws -> CommandID
}

extension BridgeLink: BridgeSubmitting {
    public var linkState: LinkState { state }
    public var boardInfo: BoardInfo? { info }
    public var sessionPhase: SessionPhase? { session?.phase }
    public var isConfirmationPending: Bool { session?.isConfirmationPending ?? false }
}

/// BridgeKit's link as a `BridgePort`. The link is not thread-safe (every call and callback is on one queue). `send` and `releaseAllNow` hop
/// onto that queue through `onQueue`; `handle` must be called on it (the owner's `onEvent` already is).
///
/// The owner of the link forwards every `LinkEvent` to `handle`, since a link has one `onEvent`:
/// `link.onEvent = { port.handle($0); ... }`.
public final class BridgeLinkPort: BridgePort, @unchecked Sendable {
    private let link: BridgeSubmitting
    private let clock: ControllerClock
    private let queue: (@escaping () -> Void) -> Void
    private let lock = NSLock()
    private var waiting: [CommandID: CheckedContinuation<SendResult, Never>] = [:]
    private var early: [CommandID: SendResult] = [:]
    private var idleWaiters: [(id: Int, c: CheckedContinuation<SettleResult, Never>)] = []
    private var nextWaiter = 0
    private var queueEmptyPending = false
    private var timeoutPending = false
    private var cachedStatus: PortStatus = .notReady
    private var cachedProfile: BoardProfile?

    /// `onQueue` runs a closure on the link's queue (the app passes `DispatchQueue.main.async`; tests run it at once).
    public init(link: BridgeSubmitting, clock: ControllerClock, onQueue: @escaping (@escaping () -> Void) -> Void = { $0() }) {
        self.link = link; self.clock = clock; self.queue = onQueue
        refresh()
    }

    public var boardProfile: BoardProfile? { lock.lock(); defer { lock.unlock() }; return cachedProfile }
    public var status: PortStatus { lock.lock(); defer { lock.unlock() }; return cachedStatus }

    private func refresh() {
        let s: PortStatus
        switch link.sessionPhase {
        case .armed?: s = link.isConfirmationPending ? .confirmationPending : .ready
        case .hold?: s = .hold
        case .stopped?: s = .stopped
        default: s = link.linkState == .stopped ? .stopped : .notReady
        }
        lock.lock(); cachedStatus = s; cachedProfile = link.boardInfo?.profile; lock.unlock()
    }

    /// Forward every link event here. Resolves waiting sends and settles, and refreshes the status.
    public func handle(_ event: LinkEvent) {
        refresh()
        switch event {
        case let .session(notice):
            switch notice {
            case let .commandFinished(id, outcome):
                let r: SendResult
                switch outcome {
                case .accepted: r = .accepted
                case .refused(let e): r = .refused(e)
                case .dropped(let why): r = .dropped(why)
                }
                lock.lock()
                if let c = waiting.removeValue(forKey: id) { lock.unlock(); c.resume(returning: r) } else { early[id] = r; lock.unlock() }
            case .queueEmpty:
                lock.lock()
                let w = idleWaiters; idleWaiters = []
                if w.isEmpty { queueEmptyPending = true }
                lock.unlock()
                for x in w { x.c.resume(returning: .idle) }
            case .boardError(let e) where e == .timeout:
                lock.lock()
                let w = idleWaiters; idleWaiters = []
                if w.isEmpty { timeoutPending = true }
                lock.unlock()
                for x in w { x.c.resume(returning: .boardTimeout) }
            case .phase, .stopPressed, .confirmTimedOut, .confirmed, .boardError:
                interruptIfNotReady()
            }
        case .state:
            interruptIfNotReady()
        case .info:
            break
        }
    }

    private func interruptIfNotReady() {
        let s = status
        guard s != .ready else { return }
        lock.lock()
        let w = idleWaiters; idleWaiters = []
        lock.unlock()
        for x in w { x.c.resume(returning: .interrupted(s)) }
    }

    public func send(_ command: BridgeCommand) async -> SendResult {
        await withCheckedContinuation { (c: CheckedContinuation<SendResult, Never>) in
            queue { [self] in
                refresh()
                let id: CommandID
                do { id = try link.submit(command) } catch let e as BridgeKit.CommandError { c.resume(returning: .rejected(e)); return } catch { c.resume(returning: .rejected(.notArmed)); return }
                refresh()
                lock.lock()
                if command.isMotion { queueEmptyPending = false; timeoutPending = false }
                if let r = early.removeValue(forKey: id) { lock.unlock(); c.resume(returning: r); return }
                waiting[id] = c
                lock.unlock()
            }
        }
    }

    public func settle(maxMs: Double) async -> SettleResult {
        if let r = takePending() { return r }
        if status != .ready { return .interrupted(status) }
        let deadline = clock.nowMs + maxMs
        return await withTaskGroup(of: SettleResult?.self) { group in
            group.addTask { [self] in
                await withCheckedContinuation { (c: CheckedContinuation<SettleResult, Never>) in register(c) }
            }
            group.addTask { [clock] in
                while clock.nowMs < deadline, !Task.isCancelled { await clock.sleep(ms: min(50, max(1, deadline - clock.nowMs))) }
                return nil
            }
            var out: SettleResult = .timedOut
            for await r in group {
                if let r { out = r; break }
                // the timer finished first: release the waiting continuation so the other task can end
                self.expireWaiters()
            }
            group.cancelAll()
            return out
        }
    }

    private func takePending() -> SettleResult? {
        lock.lock(); defer { lock.unlock() }
        if timeoutPending { timeoutPending = false; return .boardTimeout }
        if queueEmptyPending { queueEmptyPending = false; return .idle }
        return nil
    }

    private func register(_ c: CheckedContinuation<SettleResult, Never>) {
        if let r = takePending() { c.resume(returning: r); return }
        lock.lock()
        nextWaiter += 1
        idleWaiters.append((nextWaiter, c))
        lock.unlock()
    }

    private func expireWaiters() {
        lock.lock(); let w = idleWaiters; idleWaiters = []; lock.unlock()
        for x in w { x.c.resume(returning: .timedOut) }
    }

    public func releaseAllNow() {
        queue { [link] in _ = try? link.submit(.releaseAll) }
    }
}
