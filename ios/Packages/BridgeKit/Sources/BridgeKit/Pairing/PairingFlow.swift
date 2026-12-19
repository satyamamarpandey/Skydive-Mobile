// The pairing flow of section 9, without I/O. The board's button held 5 s opens a 60 s window and shows a state `PAIRING`; then:
//   1. read `info`: it must say PAIRING (otherwise a `pair` would only be refused as a strike, and tells the user nothing);
//   2. `pair`: counter 0, 32 random secret bytes, MAC keyed by that secret. Refused with E_PAIRING means someone else was first;
//   3. only now ask the user for the four digits the board blinks (an app MUST NOT ask before its own `pair` was accepted: the code
//      prompt exists only in the phase `awaitingCode`, and `submitCode` outside it sends nothing);
//   4. `pair_confirm`: counter 1, `01 | code LE16`, MAC keyed by the candidate. A wrong code erases everything on the board.
// The secret is written to the store just before `pair_confirm` leaves (so a store that fails stops the pairing with a cancel instead
// of leaving a paired board and no secret) and removed again when the board says no.

public enum PairingFailure: Equatable {
    case notInPairingMode          // the board's `info` does not say PAIRING
    case boardStopped
    case someoneElseFirst          // E_PAIRING on `pair`: hold the button again
    case wrongCode                 // E_PAIRING on `pair_confirm`: the board is unpaired; hold the button again
    case codeEntryTimedOut
    case cancelled
    case linkLost                  // before `pair_confirm` was sent: nothing was committed
    case outcomeUnknown            // the link went while `pair_confirm` was in flight: the board may or may not have committed
    case notBonded(UInt8)          // an ATT security error (0x05, 0x08, 0x0F): the link is not encrypted
    case refused(ProtoError)
    case secretNotStored
    case noRandomness
}

public enum PairingPhase: Equatable {
    case idle
    case sending
    /// The only phase in which the app shows a code entry. `timeoutMs` after `pair` was accepted the flow cancels by itself.
    case awaitingCode
    case confirming
    case paired
    case failed(PairingFailure)
}

public enum PairingEffect: Equatable {
    case write([UInt8])
    case notify(PairingPhase)
}

public enum CodeSubmission: Equatable { case sent, invalid, notExpected, storeFailed }

public final class PairingFlow {
    /// The board restarts the 60 s window once when it accepts `pair`; a few seconds are kept back for the round trips.
    public static let codeEntryTimeoutMs: UInt64 = 55_000

    private let codec: FrameCodec
    private let random: SecureRandomSource
    private let store: BoardSecretStore
    public private(set) var phase: PairingPhase = .idle
    private var candidate: [UInt8]?
    private var deadline: UInt64 = 0
    private var storedSecret = false
    private var cancelling: PairingFailure?
    private var counter: UInt32 = 0
    public private(set) var producedCounters: [UInt32] = []

    public init(hmac: HMACSHA256Provider, random: SecureRandomSource, store: BoardSecretStore) {
        self.codec = FrameCodec(hmac: hmac)
        self.random = random
        self.store = store
    }

    public func begin(info: BoardInfo, now: UInt64) -> [PairingEffect] {
        guard phase == .idle || isFailed else { return [] }
        phase = .idle; candidate = nil; storedSecret = false; cancelling = nil; counter = 0; producedCounters = []
        switch info.state {
        case .pairing?: break
        case .stopped?: return fail(.boardStopped)
        default: return fail(.notInPairingMode)
        }
        guard var secret = random.randomBytes(count: BridgeProtocol.secretLength), secret.count == BridgeProtocol.secretLength else { return fail(.noRandomness) }
        if secret.allSatisfy({ $0 == 0 }) {   // the board refuses an all-zero secret; draw again once, then give up
            guard let again = random.randomBytes(count: BridgeProtocol.secretLength), again.contains(where: { $0 != 0 }) else { return fail(.noRandomness) }
            secret = again
        }
        guard let frame = try? codec.encode(.pair, counter: 0, payload: secret, key: secret) else { return fail(.noRandomness) }
        candidate = secret
        producedCounters.append(0)
        phase = .sending
        return [.notify(.sending), .write(frame)]
    }

    public func writeDidFinish(_ result: WriteResult, now: UInt64) -> [PairingEffect] {
        switch phase {
        case .sending:
            switch result {
            case .success:
                counter = 1
                deadline = now + Self.codeEntryTimeoutMs
                phase = .awaitingCode
                return [.notify(.awaitingCode)]
            case let .attError(code): return failForAttError(code, whenPairing: .someoneElseFirst)
            case .failed: return fail(.linkLost)
            }
        case .confirming:
            switch result {
            case .success:
                phase = .paired
                candidate = nil
                return [.notify(.paired)]
            case let .attError(code):
                removeStoredSecret()
                return failForAttError(code, whenPairing: .wrongCode)
            case .failed:
                // The write may have reached the board. The secret stays in the store: if the board committed, it is the right one.
                candidate = nil
                return fail(.outcomeUnknown)
            }
        case .awaitingCode where cancelling != nil:
            let why = cancelling ?? .cancelled
            cancelling = nil
            return fail(why)
        default:
            return []
        }
    }

    /// The four digits as typed. Anything but exactly four ASCII digits is `.invalid` and sends nothing.
    public func submitCode(_ digits: String, now: UInt64) -> (CodeSubmission, [PairingEffect]) {
        guard phase == .awaitingCode, cancelling == nil, let secret = candidate else { return (.notExpected, []) }
        let u = Array(digits.utf8)
        guard u.count == BridgeProtocol_codeDigits, u.allSatisfy({ $0 >= 0x30 && $0 <= 0x39 }) else { return (.invalid, []) }
        guard now < deadline else { return (.notExpected, cancel(now: now, as: .codeEntryTimedOut)) }
        let code = u.reduce(0) { $0 * 10 + Int($1 - 0x30) }
        do { try store.saveSecret(secret); storedSecret = true } catch {
            return (.storeFailed, cancel(now: now, as: .secretNotStored))
        }
        guard let frame = try? codec.encode(.pairConfirm, counter: counter, payload: [1] + putLE16(UInt16(code)), key: secret) else { return (.invalid, []) }
        producedCounters.append(counter)
        phase = .confirming
        return (.sent, [.notify(.confirming), .write(frame)])
    }

    public func cancel(now: UInt64) -> [PairingEffect] { cancel(now: now, as: .cancelled) }

    public func tick(now: UInt64) -> [PairingEffect] {
        if phase == .awaitingCode, cancelling == nil, now >= deadline { return cancel(now: now, as: .codeEntryTimedOut) }
        return []
    }

    public func linkDidDisconnect(now: UInt64) -> [PairingEffect] {
        switch phase {
        case .sending, .awaitingCode: return fail(.linkLost)
        case .confirming: candidate = nil; return fail(.outcomeUnknown)
        default: return []
        }
    }

    // MARK: internals

    private var isFailed: Bool { if case .failed = phase { return true }; return false }

    private func cancel(now: UInt64, as why: PairingFailure) -> [PairingEffect] {
        switch phase {
        case .awaitingCode:
            guard let secret = candidate, let frame = try? codec.encode(.pairConfirm, counter: counter, payload: [0], key: secret) else { return fail(why) }
            cancelling = why
            producedCounters.append(counter)
            removeStoredSecret()
            return [.write(frame)]    // the failure is reported when the board has answered (or the link has gone)
        case .sending:
            return fail(why)          // a write is outstanding: it is answered and ignored; nothing more is sent
        case .confirming:
            return []                 // `pair_confirm` is on its way and cannot be taken back; the board's answer decides
        default:
            return []
        }
    }

    private func failForAttError(_ code: UInt8, whenPairing: PairingFailure) -> [PairingEffect] {
        guard let e = ProtoError(attCode: code) else { return fail(.notBonded(code)) }
        switch e {
        case .pairing: return fail(whenPairing)
        case .stopped: return fail(.boardStopped)
        default: return fail(.refused(e))
        }
    }

    private func fail(_ why: PairingFailure) -> [PairingEffect] {
        candidate = nil
        phase = .failed(why)
        return [.notify(.failed(why))]
    }

    private func removeStoredSecret() {
        if storedSecret { try? store.deleteSecret(); storedSecret = false }
    }
}

private let BridgeProtocol_codeDigits = 4
