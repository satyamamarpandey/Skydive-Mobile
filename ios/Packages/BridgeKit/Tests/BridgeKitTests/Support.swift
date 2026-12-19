import Foundation
@testable import BridgeKit

/// The repository's shared files, found from this source file's location (the tests run inside a full checkout).
enum Repo {
    static let root: URL = {
        var u = URL(fileURLWithPath: #filePath)
        for _ in 0..<6 { u.deleteLastPathComponent() }   // BridgeKitTests, Tests, BridgeKit, Packages, ios, <root>
        return u
    }()
    static func json(_ rel: String) -> [String: Any] {
        let d = try! Data(contentsOf: root.appendingPathComponent(rel))
        return try! JSONSerialization.jsonObject(with: d) as! [String: Any]
    }
    static let vectors: [String: Any] = json("shared/spec/hid-bridge-vectors.json")
}

func hex(_ s: String) -> [UInt8] { Hex.decode(s)! }
func h(_ b: [UInt8]) -> String { Hex.encode(b) }

final class ManualClock: BridgeClock { var nowMs: UInt64 = 1_000 }

/// A provider that answers the CTR0 derivation with chosen bytes (to reach a first counter of 0xFFFFFFFF, which real hashes make
/// a one-in-four-billion event) and is the real HMAC for everything else.
struct ForcedCtr0HMAC: HMACSHA256Provider {
    let first4: [UInt8]
    func authenticate(key: [UInt8], message: [UInt8]) -> [UInt8] {
        if message.starts(with: BridgeProtocol.ctr0Label) { return first4 + [UInt8](repeating: 0, count: 28) }
        return PureHMACSHA256().authenticate(key: key, message: message)
    }
}

final class CountingRandom: SecureRandomSource {
    var next: [[UInt8]?]
    init(_ next: [[UInt8]?]) { self.next = next }
    func randomBytes(count: Int) -> [UInt8]? { next.isEmpty ? nil : next.removeFirst() }
}

let testSecret = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
let hmac = PureHMACSHA256()
let codec = FrameCodec(hmac: hmac)

/// The board, as a fake peripheral: a Swift model of firmware/hid-bridge/lib/proto/proto_core.c's rules for the frames this client
/// can send (authentication, counters, strikes, heartbeat, hold, confirmation, pairing), behind the transport interface, with a
/// discrete-event clock so latencies, timeouts and reconnects can be simulated. It is an independent check on the client: it
/// verifies every MAC and counter itself and records the verdict of every frame it receives.
final class FakeBoard: BridgeTransport {
    weak var delegate: BridgeTransportDelegate?
    let clock: ManualClock
    var latencyMs: UInt64 = 10
    var maxWriteLength = 182
    var inRange = true
    var failConnect: TransportFailure?
    var infoOverride: [UInt8]?

    // board state
    var secret: [UInt8]?
    var state: BoardState = .idle
    var profile: BoardProfile = .composite
    var pairingCode: UInt16 = 4207
    var candidate: [UInt8]?
    private(set) var pairingPendingSecret = false
    var session = false
    var lastCounter: UInt32 = 0
    var nonce: [UInt8]?
    private var nonceSeed: UInt32 = 0
    var strikes = 0
    var lastRxMs: UInt64 = 0
    var confirmPending: (id: UInt32, deadline: UInt64)?
    var confirmCoolUntil: UInt64 = 0
    var connected = false
    var subscribed = false
    var linkGeneration = 0
    var forceNextError: ProtoError?

    // what the test can look at
    /// `genuine` is the board's own verdict on the frame; `verdict` is what it answered (a test can force an error on an authentic frame).
    struct Seen { let frame: [UInt8]; let verdict: ProtoError?; let genuine: ProtoError?; let at: UInt64; let consecutiveStrikesAfter: Int }
    private(set) var seen: [Seen] = []
    private(set) var maxConsecutiveStrikes = 0
    private(set) var releaseAllCount = 0
    private(set) var linksDropped = 0
    private(set) var connectCount = 0
    private(set) var disconnectRequests = 0
    private(set) var secretCommits = 0
    private(set) var secretErases = 0
    private(set) var acceptedCommands: [Opcode] = []
    var acceptedFrames: [Seen] { seen.filter { $0.verdict == nil } }

    private var queue: [(at: UInt64, seq: Int, run: () -> Void)] = []
    private var seq = 0

    init(clock: ManualClock, secret: [UInt8]? = testSecret) { self.clock = clock; self.secret = secret }

    // MARK: scheduler

    private func later(_ ms: UInt64, _ f: @escaping () -> Void) { seq += 1; queue.append((clock.nowMs + ms, seq, f)) }

    /// Advances the clock in 5 ms steps; every step runs what is due, the board's timers, and `each` (the app's tick, every 50 ms).
    func run(ms: UInt64, every: UInt64 = 50, each: () -> Void = {}) {
        let end = clock.nowMs + ms
        while clock.nowMs < end {
            clock.nowMs += 5
            while let i = queue.indices.filter({ queue[$0].at <= clock.nowMs }).min(by: { (queue[$0].at, queue[$0].seq) < (queue[$1].at, queue[$1].seq) }) {
                let e = queue.remove(at: i); e.run()
            }
            boardTimers()
            if clock.nowMs % every == 0 { each() }
        }
    }

    // MARK: transport (the app's side)

    func connect() {
        connectCount += 1
        connectTimes.append(clock.nowMs)
        performConnect()
    }

    private func performConnect() {
        let gen = linkGeneration
        later(latencyMs * 2) { [self] in
            guard !connected, gen == linkGeneration else { return }
            guard inRange else { reconnectPending = true; return }       // a pending connect waits for the board, like CoreBluetooth's
            if failNextConnects > 0 { failNextConnects -= 1; delegate?.transportDidDisconnect(); return }
            if let f = failConnect { delegate?.transportDidFail(f); return }
            connected = true; subscribed = false; strikes = 0
            linkUp()
            delegate?.transportDidBecomeReady(maxWriteLength: maxWriteLength)
        }
    }

    func enableEventNotifications() {
        let gen = linkGeneration
        later(latencyMs) { [self] in
            guard connected, gen == linkGeneration else { return }
            subscribed = true
            issueNonceIfNoSession()
            delegate?.transportDidEnableEvents()
        }
    }

    func readInfo() {
        let gen = linkGeneration
        later(latencyMs) { [self] in
            guard connected, gen == linkGeneration else { return }
            delegate?.transportDidRead(info: infoOverride ?? infoBytes())
        }
    }

    func write(_ frame: [UInt8]) {
        let gen = linkGeneration
        later(latencyMs / 2) { [self] in
            guard connected, gen == linkGeneration else { return }
            let verdict = rx(frame)
            let res: WriteResult = verdict == nil ? .success : .attError(verdict!.attCode)
            let drop = strikes >= BridgeProtocol.maxBadFrames
            later(latencyMs / 2) { [self] in
                guard gen == linkGeneration || drop else { return }   // a dropped link still answers the write that caused it
                delegate?.transportWriteDidFinish(res)
            }
            if drop { dropLink() }
        }
    }

    func disconnect() {
        disconnectRequests += 1
        let gen = linkGeneration
        later(latencyMs) { [self] in
            guard connected, gen == linkGeneration else { return }
            linkDown(); delegate?.transportDidDisconnect()
        }
    }

    // MARK: the physical world

    func infoBytes() -> [UInt8] { [1, 0, 3, 0, profile.rawValue, state.rawValue] + [1, 2, 3, 4, 5, 6, 7, 8] }

    func goOutOfRange() { inRange = false; if connected { linkDown(); delegate?.transportDidDisconnect() } }
    func comeBackInRange() { inRange = true; if reconnectPending { reconnectPending = false; performConnect() } }
    var reconnectPending = false
    var failNextConnects = 0
    private(set) var connectTimes: [UInt64] = []

    func pressStop() { guard state != .stopped else { return }; if confirmPending != nil, state == .armed || state == .hold { answerConfirm(); return }; stop() }
    func doublePress() { if state == .stopped { state = .idle; session = false; nonce = nil; emit(0x01, [state.rawValue]); issueNonce() } else { pressStop() } }
    func pressForConfirm() { pressStop() }
    func hold5s() {
        session = false; nonce = nil; secret = nil; candidate = nil; pairingPendingSecret = false
        setState(.pairing)
    }

    private func stop() {
        confirmPending = nil; candidate = nil
        let was = state
        state = .stopped; releaseAllCount += 1
        emit(0x01, [state.rawValue]); emit(0x02, [])
        if was == .pairing { secretErases += 1 }
    }

    private func answerConfirm() {
        guard let c = confirmPending else { return }
        confirmPending = nil; confirmCoolUntil = clock.nowMs + UInt64(BridgeProtocol.confirmCooldownMs)
        emit(0x03, putLE32(c.id))
    }

    private func setState(_ s: BoardState) { if s != state { state = s; emit(0x01, [s.rawValue]) } }

    private func linkUp() {
        strikes = 0
        if state != .pairing { endSession(notify: false) }
    }
    private func linkDown() {
        connected = false; subscribed = false; linkGeneration += 1
        candidate = nil
        if state == .pairing { pairingPendingSecret = false }
        endSession(notify: false)
        reconnectPending = false
    }
    private func dropLink() {
        linksDropped += 1
        endSession(notify: false)
        let gen = linkGeneration
        linkDown()
        later(latencyMs) { [self] in _ = gen; delegate?.transportDidDisconnect() }
    }

    private func endSession(notify: Bool) {
        let active = state == .armed || state == .hold
        if active { releaseAllCount += 1 }
        session = false; confirmPending = nil; nonce = nil
        if notify { issueNonce() }
        if active { setState(.idle) }
    }

    private func issueNonceIfNoSession() { if !session { issueNonce() } }
    private func issueNonce() {
        nonceSeed += 1
        let n = Array(SHA256Digest.hash(Array("nonce".utf8) + putLE32(nonceSeed)).prefix(16))
        nonce = n
        emit(0x06, n)
    }

    private func emit(_ code: UInt8, _ data: [UInt8]) {
        guard connected, subscribed else { return }
        let gen = linkGeneration
        later(latencyMs) { [self] in
            guard connected, gen == linkGeneration else { return }
            delegate?.transportDidReceive(event: [1, code] + data)
        }
    }

    private func boardTimers() {
        if session, state == .armed || state == .hold, clock.nowMs - lastRxMs > UInt64(BridgeProtocol.heartbeatTimeoutMs) {
            endSession(notify: true)
        }
        if let c = confirmPending, clock.nowMs >= c.deadline { confirmPending = nil; emit(0x07, []) }
    }

    // MARK: protocol

    private func isStrike(_ e: ProtoError) -> Bool { e.isStrike }

    func rx(_ f: [UInt8]) -> ProtoError? {
        let genuine = rxInner(f)
        var v = genuine
        if let forced = forceNextError, v == nil { v = forced; forceNextError = nil }
        if let e = v, isStrike(e) { strikes += 1 } else if v == nil { strikes = 0 }
        maxConsecutiveStrikes = max(maxConsecutiveStrikes, strikes)
        seen.append(Seen(frame: f, verdict: v, genuine: genuine, at: clock.nowMs, consecutiveStrikesAfter: strikes))
        if v == nil, let op = f.count > 1 ? Opcode(rawValue: f[1]) : nil { acceptedCommands.append(op) }
        return v
    }

    private func rxInner(_ f: [UInt8]) -> ProtoError? {
        guard f.count >= 14, f.count <= 180 else { return .len }
        guard f[0] == 1 else { return .version }
        let op = f[1]; let counter = le32(f, 2); let pl = Array(f[6..<(f.count - 8)])
        if op == Opcode.pair.rawValue || op == Opcode.pairConfirm.rawValue { return handlePair(op, counter, pl, f) }
        guard let secret, state != .pairing else { return .noSecret }
        guard codec.verifies(f, key: secret) else { return .mac }
        if state == .stopped { return .stopped }
        if !session {
            guard op == Opcode.hello.rawValue else { return .notArmed }
            guard let n = nonce else { return .nonce }
            guard counter == codec.firstCounter(secret: secret, nonce: n), counter != 0xFFFF_FFFF else { return .counter }
            guard pl == n else { return .nonce }
            nonce = nil; session = true; lastCounter = counter; lastRxMs = clock.nowMs; strikes = 0
            setState(.armed)
            return nil
        }
        guard counter == lastCounter &+ 1 else { return .counter }
        if counter == 0xFFFF_FFFF { endSession(notify: true); return .counter }
        lastCounter = counter; lastRxMs = clock.nowMs; strikes = 0
        guard let o = Opcode(rawValue: op) else { return .opcode }
        switch o {
        case .hello: return .session
        case .ping: return pl.isEmpty ? nil : .payload
        case .hold: releaseAllCount += 1; setState(.hold); return nil
        case .release: setState(.armed); return nil
        case .releaseAll: releaseAllCount += 1; return nil
        case .expectConfirm:
            guard pl.count == 6 else { return .payload }
            let t = Int(pl[4]) | Int(pl[5]) << 8
            guard t >= 1, t <= 24_000 else { return .range }
            if confirmPending != nil || clock.nowMs < confirmCoolUntil { return .busy }
            releaseAllCount += 1
            confirmPending = (le32(pl, 0), clock.nowMs + UInt64(t)); return nil
        case .move, .button, .wheel, .key, .text, .consumer, .home:
            if state == .hold || confirmPending != nil { return .hold }
            let need = [Opcode.move: 6, .button: 4, .wheel: 2, .key: 3, .consumer: 2, .home: 0]
            if let n = need[o], pl.count != n { return .payload }
            if o == .text, pl.isEmpty || pl.count > 64 { return .payload }
            if o == .move || o == .home { if !profile.hasMouse { return .profile } } else if !profile.hasKeyboard && o != .button && o != .wheel { return .profile }
            return nil
        case .pair, .pairConfirm: return .opcode
        }
    }

    private func handlePair(_ op: UInt8, _ counter: UInt32, _ pl: [UInt8], _ f: [UInt8]) -> ProtoError? {
        guard state == .pairing else { return .pairing }
        if op == Opcode.pair.rawValue {
            guard !pairingPendingSecret else { return .pairing }
            guard pl.count == 32 else { return .payload }
            guard codec.verifies(f, key: pl), counter == 0 else { return .mac }
            guard pl.contains(where: { $0 != 0 }) else { return .payload }
            candidate = pl; pairingPendingSecret = true
            return nil
        }
        guard let c = candidate else { return .pairing }
        guard codec.verifies(f, key: c), counter == 1 else { return .mac }
        if pl == [0] { candidate = nil; pairingPendingSecret = false; secretErases += 1; setState(.idle); return nil }
        guard pl.count == 3, pl[0] == 1 else { return .payload }
        let code = UInt16(pl[1]) | UInt16(pl[2]) << 8
        if code == pairingCode {
            secret = c; candidate = nil; pairingPendingSecret = false; secretCommits += 1; setState(.idle); return nil
        }
        candidate = nil; pairingPendingSecret = false; secretErases += 1; setState(.idle)
        strikes = BridgeProtocol.maxBadFrames   // a wrong code ends the window and drops the link
        return .pairing
    }
}
