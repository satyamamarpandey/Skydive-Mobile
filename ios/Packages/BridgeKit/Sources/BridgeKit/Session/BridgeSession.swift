// The session of section 3 as a state machine with no I/O: every input is a method call with the current time, every output is an
// effect the caller carries out (write this frame, disconnect, tell the app). It owns the secret, the counter and the MAC:
// a frame leaves only through `nextFrame`, which derives the counter (hello: C0 from the nonce; later: last + 1, strictly, with
// the value 0xFFFFFFFF never used) and signs it in the same step, and the counter advances only when the board's answer says it
// consumed it. Consequences, each tested:
//   * one write is outstanding at a time (write with response keeps order, and an error then tells exactly which counter was refused);
//   * a refused write is a strike (length, version, secret, MAC, counter, nonce, not armed, pairing) or a refusal for content;
//     after a strike the link is dropped and rebuilt, so this client never sends the board a second bad frame in a row;
//   * events are never trusted for more than a fail-safe: a `stopped`, an `idle` or a nonce downgrades the session, `armed` never upgrades it,
//     and a `confirm` counts only for the request id this client issued;
//   * the heartbeat is a `ping` after `heartbeatIntervalMs` of silence (400 ms; the spec's limit is 500 ms, the board's timeout 1,500 ms).

public struct SessionConfig: Equatable {
    public var heartbeatIntervalMs: Int = 400
    public var writeTimeoutMs: Int = 3_000
    /// A build property of the board (spec 9.7 item 1 decides it). Off: text and keys that need Shift are refused here.
    public var allowShift = false
    public var maxQueuedCommands = 32
    /// After a session ended on the board (heartbeat timeout, link-level reset) send `hello` again by itself when a fresh nonce arrives.
    /// Never after a stop: that needs `rearm`.
    public var autoRearmAfterSessionLoss = true
    public init() {}
}

public typealias CommandID = UInt64

public enum SessionPhase: Equatable {
    case disconnected
    /// The link is up; the session waits for the nonce (after subscribing to events) and the board's `info`.
    case awaitingChallenge
    case arming
    case armed
    case hold
    /// The stop button was pressed (or the board reports STOPPED). Nothing is sent until `rearm`.
    case stopped
}

public enum DropReason: Equatable { case sessionEnded, stopped, linkLost, confirmationPending, held, notAccepted }
public enum CommandOutcome: Equatable {
    case accepted
    case refused(ProtoError)
    case dropped(DropReason)
}

public enum DisconnectReason: Equatable {
    /// The board refused a frame as a strike (not the secret's fault): the link is rebuilt.
    case strike(ProtoError)
    /// The hello was refused as `E_MAC` or `E_NOSECRET`: the board does not hold the secret this app holds. Pair again.
    case secretRejected(ProtoError)
    case writeTimeout
    case counterExhausted
    case reservedFirstCounter
    case unexpectedAnswer(UInt8)
    case helloRefused(ProtoError)
    case writeFailed
}

public enum SessionNotice: Equatable {
    case phase(SessionPhase)
    case commandFinished(CommandID, CommandOutcome)
    case confirmed(requestId: UInt32)
    case confirmTimedOut
    case boardError(ProtoError?)
    case queueEmpty
    case stopPressed
}

public enum SessionEffect: Equatable {
    case write([UInt8])
    case disconnect(DisconnectReason)
    case notify(SessionNotice)
}

public enum WriteResult: Equatable {
    case success
    /// The ATT error code of the refused write.
    case attError(UInt8)
    /// The write did not complete (the link is going away).
    case failed
}

public final class BridgeSession {
    private struct Queued { let id: CommandID; let command: BridgeCommand; let payload: [UInt8] }
    private enum Kind { case hello(UInt32), ping, command(CommandID, BridgeCommand) }
    private struct InFlight { let kind: Kind; let counter: UInt32; let sentAt: UInt64; var abandoned = false }
    private struct PendingConfirm { let id: UInt32; let clearAt: UInt64 }

    public let config: SessionConfig
    private let codec: FrameCodec
    private let secret: [UInt8]
    public private(set) var phase: SessionPhase = .disconnected
    public private(set) var info: BoardInfo?
    /// What this client believes the board's state is (from `info` and `state` events). Only used to decide whether a hello is worth sending.
    private var boardState: BoardState?
    private var listening = false
    private var nonce: [UInt8]?
    private var lastCounter: UInt32?
    private var inFlight: InFlight?
    private var queue: [Queued] = []
    private var nextId: CommandID = 1
    private var lastSentAt: UInt64 = 0
    private var pendingConfirm: PendingConfirm?
    /// Whether a nonce may start a hello now: true on a fresh link and after a session loss (when configured), false after a stop or
    /// when the board was found STOPPED, until `rearm`.
    private var helloAllowed = false
    private var helloAttempted = false

    /// The counters of every frame this session has produced, in order (for the tests and the diagnostics screen; no secret in it).
    public private(set) var producedCounters: [UInt32] = []

    public init(secret: [UInt8], hmac: HMACSHA256Provider, config: SessionConfig = SessionConfig()) {
        precondition(secret.count == BridgeProtocol.secretLength, "the pairing secret is 32 bytes")
        self.secret = secret
        self.codec = FrameCodec(hmac: hmac)
        self.config = config
    }

    public var isConfirmationPending: Bool { pendingConfirm != nil }
    public var queuedCommandCount: Int { queue.count }
    public var hasWriteInFlight: Bool { inFlight != nil }

    // MARK: link events

    /// A new link: nothing from an earlier one survives (the board's session ended with the link).
    public func linkDidConnect(now: UInt64) -> [SessionEffect] {
        var out = dropEverything(.linkLost)
        listening = false; nonce = nil; lastCounter = nil; inFlight = nil; info = nil; boardState = nil; pendingConfirm = nil; helloAttempted = false; helloAllowed = true
        out += setPhase(.awaitingChallenge)
        return out
    }

    public func linkDidDisconnect(now: UInt64) -> [SessionEffect] {
        var out = dropEverything(.linkLost)
        listening = false; nonce = nil; lastCounter = nil; pendingConfirm = nil; helloAttempted = false
        out += setPhase(.disconnected)
        return out
    }

    /// The client enabled notifications on `event` (the board draws a fresh nonce at that moment). Nonces before this are not used.
    public func eventsDidEnable(now: UInt64) -> [SessionEffect] {
        listening = true
        return []
    }

    public func didRead(info: BoardInfo, now: UInt64) -> [SessionEffect] {
        self.info = info
        boardState = info.state
        // A board that is already STOPPED needs its double press whatever nonce it sends; show that at once.
        if info.state == .stopped, phase == .awaitingChallenge { helloAllowed = false; return setPhase(.stopped) }
        return tryHello(now: now)
    }

    /// Call after the user has seen a stop and wants the board armed again (the board must have been released by its double press).
    public func rearm(now: UInt64) -> [SessionEffect] {
        guard phase == .stopped || phase == .awaitingChallenge else { return [] }
        helloAllowed = true
        return tryHello(now: now)
    }

    // MARK: events

    public func receive(event bytes: [UInt8], now: UInt64) -> [SessionEffect] {
        guard let ev = BoardEvent(parsing: bytes) else { return [] }
        switch ev {
        case let .nonce(n):
            guard listening else { return [] }
            switch phase {
            case .armed, .hold:
                // The board draws a nonce only when a session ends (or at subscribe). Take it as the end of ours: fail-safe.
                var out = dropEverything(.sessionEnded)
                lastCounter = nil; pendingConfirm = nil; helloAttempted = false; helloAllowed = config.autoRearmAfterSessionLoss
                nonce = n
                out += setPhase(.awaitingChallenge)
                out += tryHello(now: now)
                return out
            case .arming:
                nonce = n   // remembered; the hello in flight answers or fails on its own
                return []
            case .awaitingChallenge, .stopped:
                nonce = n
                return tryHello(now: now)
            case .disconnected:
                return []
            }
        case .stopped:
            return enterStopped(now: now)
        case let .state(s):
            // Leaving PAIRING or STOPPED for IDLE: the board draws a new nonce right after; one held from before is stale.
            if s == .idle, boardState == .pairing || boardState == .stopped { nonce = nil }
            boardState = s
            switch s {
            case .stopped?: return enterStopped(now: now)
            case .hold? where phase == .armed:
                return setPhase(.hold)   // a downgrade is always safe
            case .idle?, .pairing?, nil:
                if phase == .armed || phase == .hold {
                    var out = dropEverything(.sessionEnded)
                    lastCounter = nil; pendingConfirm = nil; helloAttempted = false; helloAllowed = config.autoRearmAfterSessionLoss
                    out += setPhase(.awaitingChallenge)
                    out += tryHello(now: now)
                    return out
                }
                return s == .idle ? tryHello(now: now) : []
            default: return []     // `armed` never arms anything
            }
        case let .confirm(id):
            guard let p = pendingConfirm, p.id == id else { return [] }   // never accept a consent we did not ask for
            pendingConfirm = nil
            return [.notify(.confirmed(requestId: id))]
        case .confirmTimeout:
            guard pendingConfirm != nil else { return [] }
            pendingConfirm = nil
            return [.notify(.confirmTimedOut)]
        case .queueEmpty:
            return [.notify(.queueEmpty)]
        case let .error(e):
            return [.notify(.boardError(e))]
        }
    }

    // MARK: commands

    /// Queues a command. Throws, and consumes nothing, when the command is invalid for the board or for the session's state.
    @discardableResult
    public func submit(_ command: BridgeCommand, now: UInt64) throws -> (id: CommandID, effects: [SessionEffect]) {
        switch phase {
        case .armed, .hold: break
        case .stopped: throw CommandError.stopped
        default: throw CommandError.notArmed
        }
        if case .ping = command { throw CommandError.payload("the session sends its own heartbeat") }
        let payload = try command.payload(allowShift: config.allowShift)
        if command.isMotion {
            if phase == .hold { throw CommandError.held }
            if pendingConfirm != nil { throw CommandError.confirmationPending }
        }
        let profile = info?.profile
        if command.needsMouse, !(profile?.hasMouse ?? false) { throw CommandError.profile }
        if command.needsKeyboard, !(profile?.hasKeyboard ?? false) { throw CommandError.profile }
        guard queue.count < config.maxQueuedCommands else { throw CommandError.queueFull }
        let id = nextId; nextId += 1
        let item = Queued(id: id, command: command, payload: payload)
        if command.isUrgent { queue.insert(item, at: 0) } else { queue.append(item) }
        return (id, pump(now: now))
    }

    /// Flushes what is queued but not yet written (what a planner does when it changes its mind). Does not touch the board.
    public func cancelQueued(now: UInt64) -> [SessionEffect] { dropQueue(.notAccepted) }

    // MARK: writes and time

    public func writeDidFinish(_ result: WriteResult, now: UInt64) -> [SessionEffect] {
        guard let f = inFlight else { return [] }
        inFlight = nil
        var out: [SessionEffect] = []
        if f.abandoned {
            // The session this frame belonged to is over (a stop, a session loss); nothing it says changes anything now,
            // except that a failed write means the link is going.
            if result == .failed { return failSession(.writeFailed, now: now) }
            return tryHello(now: now) + pump(now: now)
        }
        switch result {
        case .failed:
            out += finish(f, .dropped(.linkLost))
            return out + failSession(.writeFailed, now: now)
        case .success:
            lastCounter = f.counter
            switch f.kind {
            case .hello:
                out += setPhase(.armed)
            case .ping:
                break
            case let .command(id, cmd):
                switch cmd {
                case .hold: out += setPhase(.hold)
                case .release: if phase == .hold { out += setPhase(.armed) }
                case let .expectConfirm(rid, t): pendingConfirm = PendingConfirm(id: rid, clearAt: now + UInt64(t) + 1_000)
                default: break
                }
                out.append(.notify(.commandFinished(id, .accepted)))
            }
            return out + pump(now: now)
        case let .attError(code):
            guard let e = ProtoError(attCode: code) else {
                // Not ours: 0x05, 0x08, 0x0F (not paired or not encrypted), or anything else. The link is rebuilt.
                out += finish(f, .dropped(.notAccepted))
                return out + failSession(.unexpectedAnswer(code), now: now)
            }
            if e == .stopped {   // refused before the counter is looked at: not consumed, and the session is over
                out += finish(f, .refused(e))
                return out + enterStopped(now: now)
            }
            if case .hello = f.kind {
                // The hello is refused: the secret is wrong (MAC, NOSECRET), or the board is not where we thought.
                if e == .mac || e == .noSecret { return out + failSession(.secretRejected(e), now: now) }
                return out + failSession(.helloRefused(e), now: now)
            }
            if e.isStrike {
                out += finish(f, .refused(e))
                return out + failSession(.strike(e), now: now)
            }
            lastCounter = f.counter   // an authentic in-order frame consumes its counter even when the command is refused
            out += finish(f, .refused(e))
            return out + pump(now: now)
        }
    }

    public func tick(now: UInt64) -> [SessionEffect] {
        var out: [SessionEffect] = []
        if let f = inFlight, now >= f.sentAt, now - f.sentAt > UInt64(config.writeTimeoutMs) {
            inFlight = nil
            out += finish(f, .dropped(.linkLost))
            return out + failSession(.writeTimeout, now: now)
        }
        if let p = pendingConfirm, now >= p.clearAt { pendingConfirm = nil; out.append(.notify(.confirmTimedOut)) }
        return out + pump(now: now)
    }

    // MARK: internals

    private func tryHello(now: UInt64) -> [SessionEffect] {
        guard listening, inFlight == nil, !helloAttempted, let n = nonce, info != nil else { return [] }
        guard helloAllowed, phase == .awaitingChallenge || phase == .stopped else { return [] }
        guard boardState == .idle else {
            // STOPPED needs the board's double press, PAIRING needs the pairing flow; neither is cured by a hello.
            return boardState == .stopped ? setPhaseIfNeeded(.stopped) : []
        }
        let c0 = codec.firstCounter(secret: secret, nonce: n)
        guard c0 != BridgeProtocol.reservedCounter else { return failSession(.reservedFirstCounter, now: now) }
        guard let frame = try? codec.encode(.hello, counter: c0, payload: n, key: secret) else { return [] }
        helloAttempted = true
        nonce = nil
        helloAllowed = false
        inFlight = InFlight(kind: .hello(c0), counter: c0, sentAt: now)
        lastSentAt = now
        producedCounters.append(c0)
        return setPhase(.arming) + [.write(frame)]
    }

    private func setPhaseIfNeeded(_ p: SessionPhase) -> [SessionEffect] { phase == p ? [] : setPhase(p) }

    private func pump(now: UInt64) -> [SessionEffect] {
        guard inFlight == nil, phase == .armed || phase == .hold, let last = lastCounter else { return [] }
        let next = last &+ 1
        if next == BridgeProtocol.reservedCounter {
            // The last value is never used: end this session and start a new one.
            return dropEverything(.sessionEnded) + [.disconnect(.counterExhausted)]
        }
        var out: [SessionEffect] = []
        // A command that became unsendable while it waited is dropped, not sent.
        while let head = queue.first {
            if head.command.isMotion, phase == .hold || pendingConfirm != nil {
                queue.removeFirst()
                out.append(.notify(.commandFinished(head.id, .dropped(phase == .hold ? .held : .confirmationPending))))
                continue
            }
            queue.removeFirst()
            guard let frame = try? codec.encode(head.command.opcode, counter: next, payload: head.payload, key: secret) else {
                out.append(.notify(.commandFinished(head.id, .dropped(.notAccepted))))
                continue
            }
            inFlight = InFlight(kind: .command(head.id, head.command), counter: next, sentAt: now)
            lastSentAt = now
            producedCounters.append(next)
            return out + [.write(frame)]
        }
        if now >= lastSentAt, now - lastSentAt >= UInt64(config.heartbeatIntervalMs),
           let frame = try? codec.encode(.ping, counter: next, payload: [], key: secret) {
            inFlight = InFlight(kind: .ping, counter: next, sentAt: now)
            lastSentAt = now
            producedCounters.append(next)
            out.append(.write(frame))
        }
        return out
    }

    private func finish(_ f: InFlight, _ outcome: CommandOutcome) -> [SessionEffect] {
        if f.abandoned { return [] }
        if case let .command(id, _) = f.kind { return [.notify(.commandFinished(id, outcome))] }
        return []
    }

    /// The link is going to be dropped and rebuilt: nothing more is sent on it.
    private func failSession(_ reason: DisconnectReason, now: UInt64) -> [SessionEffect] {
        var out = dropEverything(.notAccepted)
        pendingConfirm = nil
        out += setPhase(.disconnected)
        out.append(.disconnect(reason))
        return out
    }

    private func enterStopped(now: UInt64) -> [SessionEffect] {
        guard phase != .stopped else { return [] }
        var out = dropEverything(.stopped)
        pendingConfirm = nil
        nonce = nil
        helloAllowed = false
        helloAttempted = false
        boardState = .stopped
        out += setPhase(.stopped)
        out.append(.notify(.stopPressed))
        return out
    }

    private func dropQueue(_ why: DropReason) -> [SessionEffect] {
        let q = queue; queue = []
        return q.map { .notify(.commandFinished($0.id, .dropped(why))) }
    }

    /// Everything waiting is dropped; a frame already written is marked abandoned (its answer will be read and ignored).
    private func dropEverything(_ why: DropReason) -> [SessionEffect] {
        var out = dropQueue(why)
        if var f = inFlight, !f.abandoned {
            if case let .command(id, _) = f.kind { out.append(.notify(.commandFinished(id, .dropped(why)))) }
            f.abandoned = true
            inFlight = f
        }
        return out
    }

    private func setPhase(_ p: SessionPhase) -> [SessionEffect] {
        guard p != phase else { return [] }
        phase = p
        return [.notify(.phase(p))]
    }
}
