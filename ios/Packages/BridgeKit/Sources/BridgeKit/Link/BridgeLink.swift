// The link controller: the reconnect state machine and the glue between a transport, the session and the pairing flow.
// Pure Swift with an injected clock and an injected transport, tested with a fake peripheral and a manual clock.
//
//   off -> connecting -> settingUp (subscribe to events, read info, wait for the nonce) -> ready (hello answered; heartbeat runs)
//   ready -> (link lost | strike | write timeout | counter exhausted) -> reconnecting (backoff) -> connecting ...
//   ready -> stopped (the board's button): nothing is sent until the user releases the board and `rearm()` is called
//   hello refused as E_MAC / E_NOSECRET -> secretRejected: no retry loop (each try would be a strike); pair again
//
// Unsupported protocol versions, a link whose MTU cannot carry a frame and a missing secret are terminal until the user acts.

public enum LinkState: Equatable {
    case off
    case needsPairing                 // no secret in the store
    case connecting
    case settingUp
    case ready                        // armed or hold
    case stopped
    case reconnecting(attempt: Int)
    case secretRejected               // the board does not hold this app's secret
    case boardInPairingMode           // the board is in PAIRING and this app is not pairing
    case unsupportedBoard(UInt8)
    case linkTooNarrow(Int)
    case unavailable(TransportFailure)
    case pairing(PairingPhase)
}

public enum LinkEvent: Equatable {
    case state(LinkState)
    case session(SessionNotice)
    case info(BoardInfo)
}

public final class BridgeLink: BridgeTransportDelegate {
    public static let backoffMs: [UInt64] = [0, 250, 500, 1_000, 2_000, 5_000]

    private let transport: BridgeTransport
    private let clock: BridgeClock
    private let store: BoardSecretStore
    private let hmac: HMACSHA256Provider
    private let random: SecureRandomSource
    private let config: SessionConfig

    public private(set) var state: LinkState = .off
    public private(set) var info: BoardInfo?
    public private(set) var session: BridgeSession?
    public private(set) var pairing: PairingFlow?
    public var onEvent: ((LinkEvent) -> Void)?

    private var wantRunning = false
    private var attempts = 0
    private var reconnectAt: UInt64?
    private var linkUp = false
    private var terminal = false          // a state that must not reconnect by itself
    private var pairingMode = false
    private var pairingDone = false
    private var infoRequested = false

    public init(transport: BridgeTransport, clock: BridgeClock, store: BoardSecretStore, hmac: HMACSHA256Provider,
                random: SecureRandomSource, config: SessionConfig = SessionConfig()) {
        self.transport = transport; self.clock = clock; self.store = store; self.hmac = hmac; self.random = random; self.config = config
        transport.delegate = self
    }

    /// True while a timer should call `tick()` (every 50 ms or so): connected, or waiting to reconnect.
    public var wantsTicks: Bool { linkUp || reconnectAt != nil || pairingMode }

    // MARK: user actions

    public func start() {
        wantRunning = true; pairingMode = false; terminal = false; attempts = 0
        guard let secret = (try? store.loadSecret()) ?? nil, secret.count == BridgeProtocol.secretLength else {
            setState(.needsPairing); return
        }
        session = BridgeSession(secret: secret, hmac: hmac, config: config)
        connectNow()
    }

    public func stop() {
        wantRunning = false; reconnectAt = nil; terminal = false
        if linkUp { transport.disconnect() }
        session = nil; pairing = nil; pairingMode = false
        setState(.off)
    }

    /// Start pairing: connect, check that the board is in its pairing window, send `pair`. The code is asked for after `.awaitingCode`.
    public func beginPairing() {
        wantRunning = true; pairingMode = true; pairingDone = false; terminal = false; attempts = 0; reconnectAt = nil
        session = nil
        pairing = PairingFlow(hmac: hmac, random: random, store: store)
        setState(.pairing(.idle))
        if linkUp { transport.disconnect() }   // start from a clean link
        else { connectNow() }
    }

    public func submitPairingCode(_ digits: String) -> CodeSubmission {
        guard let p = pairing else { return .notExpected }
        let (r, fx) = p.submitCode(digits, now: clock.nowMs)
        applyPairing(fx)
        return r
    }

    public func cancelPairing() {
        guard let p = pairing else { return }
        applyPairing(p.cancel(now: clock.nowMs))
    }

    @discardableResult
    public func submit(_ command: BridgeCommand) throws -> CommandID {
        guard let s = session else { throw CommandError.notArmed }
        let (id, fx) = try s.submit(command, now: clock.nowMs)
        apply(fx)
        return id
    }

    /// After a stop: the board has been released by its double press and the user wants it armed again.
    public func rearm() { if let s = session { apply(s.rearm(now: clock.nowMs)) } }

    public func tick() {
        let now = clock.nowMs
        if let at = reconnectAt, now >= at, wantRunning { reconnectAt = nil; connectNow() }
        if let s = session { apply(s.tick(now: now)) }
        if let p = pairing { applyPairing(p.tick(now: now)) }
    }

    // MARK: transport callbacks

    public func transportDidBecomeReady(maxWriteLength: Int) {
        linkUp = true
        guard maxWriteLength >= BridgeProtocol.maxFrame else {
            terminal = true
            setState(.linkTooNarrow(maxWriteLength))
            transport.disconnect()
            return
        }
        infoRequested = false
        info = nil
        if pairingMode {
            transport.readInfo()      // the first encrypted access: iOS bonds here
            transport.enableEventNotifications()
            return
        }
        setState(.settingUp)
        if let s = session { apply(s.linkDidConnect(now: clock.nowMs)) }
        transport.enableEventNotifications()    // subscribe first: the nonce is re-notified now, and the latest one is the one to use
    }

    public func transportDidEnableEvents() {
        if let s = session, !pairingMode {
            apply(s.eventsDidEnable(now: clock.nowMs))
            if !infoRequested { infoRequested = true; transport.readInfo() }
        }
    }

    public func transportDidRead(info bytes: [UInt8]) {
        let parsed: BoardInfo
        do { parsed = try BoardInfo(parsing: bytes) } catch {
            terminal = true
            if case let BoardInfo.ParseError.unsupportedVersion(v) = error { setState(.unsupportedBoard(v)) } else { setState(.unsupportedBoard(0)) }
            transport.disconnect()
            return
        }
        info = parsed
        onEvent?(.info(parsed))
        if pairingMode {
            if let p = pairing, p.phase == .idle { applyPairing(p.begin(info: parsed, now: clock.nowMs)) }
            return
        }
        if parsed.state == .pairing { setState(.boardInPairingMode) }
        if let s = session { apply(s.didRead(info: parsed, now: clock.nowMs)) }
    }

    public func transportDidReceive(event: [UInt8]) {
        if let s = session, !pairingMode { apply(s.receive(event: event, now: clock.nowMs)) }
    }

    public func transportWriteDidFinish(_ result: WriteResult) {
        if pairingMode, let p = pairing { applyPairing(p.writeDidFinish(result, now: clock.nowMs)); return }
        if let s = session { apply(s.writeDidFinish(result, now: clock.nowMs)) }
    }

    public func transportDidDisconnect() {
        linkUp = false
        let now = clock.nowMs
        if let s = session { apply(s.linkDidDisconnect(now: now)) }
        if let p = pairing { applyPairing(p.linkDidDisconnect(now: now)) }
        guard wantRunning else { setState(.off); return }
        if pairingMode {
            // A finished or failed pairing stays on screen; a pairing that was only being restarted connects again.
            if case .pairing(.paired) = state { finishPairing() }
            else if case .pairing(.idle) = state { connectNow() }
            return
        }
        if terminal { return }
        scheduleReconnect()
    }

    public func transportDidFail(_ failure: TransportFailure) {
        linkUp = false
        terminal = true
        setState(.unavailable(failure))
    }

    // MARK: internals

    private func connectNow() {
        reconnectAt = nil
        if case .reconnecting = state {} else if !pairingMode { setState(.connecting) }
        transport.connect()
    }

    private func scheduleReconnect() {
        let i = min(attempts, Self.backoffMs.count - 1)
        reconnectAt = clock.nowMs + Self.backoffMs[i]
        attempts += 1
        setState(.reconnecting(attempt: attempts))
    }

    private func finishPairing() {
        // The secret is in the store; connect normally. (The board's nonce comes with the subscription of the new link.)
        pairingMode = false; pairing = nil
        start()
    }

    private func apply(_ effects: [SessionEffect]) {
        for e in effects {
            switch e {
            case let .write(f): transport.write(f)
            case let .disconnect(reason):
                switch reason {
                case .secretRejected: terminal = true; setState(.secretRejected)
                default:
                    if !terminal { setState(.reconnecting(attempt: attempts + 1)) }
                }
                transport.disconnect()
            case let .notify(n):
                switch n {
                case let .phase(p):
                    switch p {
                    case .armed, .hold: attempts = 0; setState(.ready)
                    case .stopped: setState(.stopped)
                    case .awaitingChallenge, .arming:
                        if state != .boardInPairingMode, state != .stopped { setState(.settingUp) }
                    case .disconnected: break
                    }
                default: break
                }
                onEvent?(.session(n))
            }
        }
    }

    private func applyPairing(_ effects: [PairingEffect]) {
        for e in effects {
            switch e {
            case let .write(f): transport.write(f)
            case let .notify(p):
                setState(.pairing(p))
                switch p {
                case .failed: if linkUp { transport.disconnect() }
                case .paired: if linkUp { transport.disconnect() }   // reconnect normally with the new secret
                default: break
                }
            }
        }
    }

    private func setState(_ s: LinkState) {
        guard s != state else { return }
        state = s
        onEvent?(.state(s))
    }
}
