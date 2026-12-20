// Which Bluetooth peripheral is "the board" (protocol section 9 item 8: a relay or impostor board can advertise the same service UUID).
// Pure Swift, no CoreBluetooth: the thin transport (ios/Controller/Bridge/CoreBluetoothBridgeTransport.swift) feeds it what the radio
// heard and does what it answers. Rules, with no protocol change:
//   * Pairing: collect candidates for a short scan window, show them, never pick one by itself (not even a single one), connect only to
//     the one the person taps.
//   * After pairing: that peripheral's identifier is remembered next to the secret (private Keychain group) and the app connects only to
//     it. Another peripheral advertising the same UUID is ignored.
//   * Forgetting the board clears the identity.

/// A peripheral heard during the pairing scan. `id` is the CBPeripheral identifier (an opaque UUID local to this phone), upper case.
public struct BoardCandidate: Equatable, Sendable {
    public let id: String
    public let name: String?
    public let rssi: Int

    public init(id: String, name: String?, rssi: Int) {
        self.id = BoardSelection.normalize(id); self.name = name; self.rssi = rssi
    }

    public var signal: SignalBucket { SignalBucket(rssi: rssi) }

    /// The last 4 hex digits of the identifier: what lets the person tell two identical boards apart (and recognise one across scans).
    public var shortID: String { BoardSelection.shortID(id) }

    /// "Updraft Bridge, strong signal, ID 3F2A". The advertised name is untrusted text: control characters are dropped and it is cut to 24.
    public var label: String {
        "\(BoardSelection.displayName(name)), \(signal.words) signal, ID \(shortID)"
    }
}

public enum SignalBucket: String, Equatable, Sendable {
    case weak, fair, good, strong
    public init(rssi: Int) {
        // 127 is CoreBluetooth's "not available"; anything above 0 dBm is not a real reading either.
        if rssi >= 0 { self = .weak } else if rssi >= -55 { self = .strong } else if rssi >= -70 { self = .good }
        else if rssi >= -85 { self = .fair } else { self = .weak }
    }
    public var words: String { rawValue }
}

/// Where the remembered board's peripheral identifier lives. The app's implementation is the private Keychain group, next to the secret.
public protocol BoardIdentityStore: AnyObject {
    func loadPeripheralID() throws -> String?
    func savePeripheralID(_ id: String) throws
    func deletePeripheralID() throws
}

public final class InMemoryIdentityStore: BoardIdentityStore {
    public private(set) var id: String?
    public var failSaves = false
    public init(id: String? = nil) { self.id = id }
    public struct StoreError: Error, Equatable {}
    public func loadPeripheralID() throws -> String? { id }
    public func savePeripheralID(_ v: String) throws { if failSaves { throw StoreError() }; id = v }
    public func deletePeripheralID() throws { id = nil }
}

public enum DiscoveryDecision: Equatable {
    case connect        // the remembered board (or the one the person tapped, once connecting is allowed)
    case collect        // shown in the pairing list
    case ignore
}

public final class BoardSelection {
    public static let scanWindowMs: UInt64 = 5_000
    public static let maxCandidates = 8

    public enum Mode: Equatable { case idle, scanning, selected, remembered }

    private let store: BoardIdentityStore
    public private(set) var mode: Mode = .idle
    public private(set) var candidates: [BoardCandidate] = []
    /// The identifier the person tapped during this pairing attempt; not remembered until `commitPairing()`.
    public private(set) var selectedID: String?
    private var windowEndsAt: UInt64 = 0

    public init(store: BoardIdentityStore) { self.store = store }

    // MARK: identity

    /// The remembered board, or nil when none is paired (or the store failed: then nothing is trusted).
    public var rememberedID: String? { ((try? store.loadPeripheralID()) ?? nil).map(Self.normalize) }

    /// Start of every connection that is not pairing: only the remembered identifier may be used.
    public func beginNormalConnect() { mode = rememberedID == nil ? .idle : .remembered; selectedID = nil; candidates = [] }

    /// The identifier the transport may connect to right now, or nil (it must not connect, and must not scan to find "a" board).
    public var connectTarget: String? {
        switch mode {
        case .selected: return selectedID
        case .remembered: return rememberedID
        default: return nil
        }
    }

    public func forget() {
        try? store.deletePeripheralID()
        mode = .idle; candidates = []; selectedID = nil
    }

    /// Carries over an identifier an older build kept outside the Keychain, only when no identity is stored yet.
    public func adoptLegacy(id: String) {
        guard rememberedID == nil, UUIDText.isValid(id) else { return }
        try? store.savePeripheralID(Self.normalize(id))
    }

    // MARK: pairing

    /// Forgets any remembered board, empties the list and opens the scan window.
    public func beginPairingScan(nowMs: UInt64) {
        try? store.deletePeripheralID()
        mode = .scanning; candidates = []; selectedID = nil
        windowEndsAt = nowMs &+ Self.scanWindowMs
    }

    public func isScanWindowOpen(nowMs: UInt64) -> Bool { mode == .scanning && nowMs < windowEndsAt }

    /// What to do with a peripheral that advertised the command service.
    @discardableResult
    public func discovered(id: String, name: String?, rssi: Int, nowMs: UInt64) -> DiscoveryDecision {
        guard UUIDText.isValid(id) else { return .ignore }
        let nid = Self.normalize(id)
        switch mode {
        case .scanning:
            guard nowMs < windowEndsAt else { return .ignore }
            let c = BoardCandidate(id: nid, name: name, rssi: rssi)
            if let i = candidates.firstIndex(where: { $0.id == nid }) { candidates[i] = c }
            else if candidates.count < Self.maxCandidates { candidates.append(c) }
            else { return .ignore }
            candidates.sort { $0.rssi != $1.rssi ? $0.rssi > $1.rssi : $0.id < $1.id }
            return .collect
        case .selected: return nid == selectedID ? .connect : .ignore
        case .remembered: return nid == rememberedID ? .connect : .ignore
        case .idle: return .ignore
        }
    }

    /// Never picks anything: pairing always waits for a tap, with one candidate as with several.
    public var autoPick: BoardCandidate? { nil }

    /// The person tapped `id`. Only an identifier in the list can be chosen.
    @discardableResult
    public func select(id: String) -> Bool {
        let nid = Self.normalize(id)
        guard mode == .scanning, candidates.contains(where: { $0.id == nid }) else { return false }
        selectedID = nid; mode = .selected
        return true
    }

    /// The pairing secret has been saved (the flow is confirming or done): remember the peripheral next to it.
    @discardableResult
    public func commitPairing() -> Bool {
        guard mode == .selected, let id = selectedID else { return false }
        do { try store.savePeripheralID(id) } catch { return false }
        mode = .remembered; candidates = []
        return true
    }

    /// Pairing ended without a commit (cancelled, refused, wrong code): nothing is remembered.
    public func abandonPairing() {
        guard mode == .scanning || mode == .selected else { return }
        mode = .idle; candidates = []; selectedID = nil
    }

    /// Wire the link's state into the identity: commit when the secret is saved, drop on failure or cancel. `secretIsSaved` is asked
    /// on `.failed` because a link lost during `pair_confirm` keeps the secret (the board may have committed), and then the identity too.
    public func handle(linkState: LinkState, secretIsSaved: () -> Bool) {
        guard case let .pairing(phase) = linkState else { return }
        switch phase {
        case .confirming, .paired: commitPairing()
        case .failed: if secretIsSaved() { commitPairing() } else { abandonPairing() }
        default: break
        }
    }

    // MARK: text helpers

    public static func normalize(_ id: String) -> String { id.uppercased() }

    public static func shortID(_ id: String) -> String {
        let hexDigits = id.uppercased().filter { $0.isHexDigit }
        return String(hexDigits.suffix(4))
    }

    public static func displayName(_ name: String?) -> String {
        let cleaned = (name ?? "").unicodeScalars.filter { $0.value >= 0x20 && $0.value != 0x7F && !($0.value >= 0x80 && $0.value < 0xA0) }
        let s = String(String.UnicodeScalarView(cleaned)).trimmingSpaces()
        return s.isEmpty ? "Unnamed board" : String(s.prefix(24))
    }
}

enum UUIDText {
    /// 8-4-4-4-12 hex digits.
    static func isValid(_ s: String) -> Bool {
        let parts = s.split(separator: "-", omittingEmptySubsequences: false)
        let lens = [8, 4, 4, 4, 12]
        guard parts.count == 5 else { return false }
        for (p, n) in zip(parts, lens) where p.count != n || !p.allSatisfy({ $0.isHexDigit }) { return false }
        return true
    }
}

private extension String {
    func trimmingSpaces() -> String {
        var s = Substring(self)
        while s.first == " " { s.removeFirst() }
        while s.last == " " { s.removeLast() }
        return String(s)
    }
}
