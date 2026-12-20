import BridgeKit
import Combine
import Foundation

/// The app-side owner of the board connection (docs/NATIVE-APPS-SPEC.md 9.1, phase I12): builds the BridgeKit link from the CoreBluetooth
/// transport, the Keychain store and CryptoKit's HMAC; drives its timer; publishes what the board screen shows. Main actor only.
/// Compiled in the test bundle and in the controller app (`UpdraftController`, phase I14); the guide app does not have it.
@MainActor
final class BridgeController: ObservableObject {
    @Published private(set) var linkState: LinkState = .off
    @Published private(set) var info: BoardInfo?
    @Published private(set) var lastNotice: SessionNotice?
    /// Set by `submitCode`; the view shows it next to the entry field.
    @Published private(set) var codeProblem: String?
    /// The boards heard during the pairing scan; the person picks one. Empty outside the selection step.
    @Published private(set) var candidates: [BoardCandidate] = []
    @Published private(set) var scanFinished = false
    @Published private(set) var choosingBoard = false

    /// The link, for `BridgeLinkPort` (which submits commands on the main queue). Nothing else may call it.
    let link: BridgeLink
    /// Every link event, after the board screen's own handling: the controller forwards it to `BridgeLinkPort.handle` and the drive session.
    var onLinkEvent: ((LinkEvent) -> Void)?
    private let transport: CoreBluetoothBridgeTransport
    private let store: KeychainBoardSecretStore
    private let selection: BoardSelection
    private var timer: Timer?

    private final class MonotonicClock: BridgeClock {
        var nowMs: UInt64 { DispatchTime.now().uptimeNanoseconds / 1_000_000 }
    }

    init(sharedKeychainGroup: String) {
        let store = KeychainBoardSecretStore(sharedGroup: sharedKeychainGroup)
        let selection = BoardSelection(store: store)
        let transport = CoreBluetoothBridgeTransport(selection: selection)
        self.selection = selection
        self.transport = transport
        self.store = store
        self.link = BridgeLink(transport: transport, clock: MonotonicClock(), store: store, hmac: CryptoKitHMACSHA256(), random: SystemRandomSource())
        link.onEvent = { [weak self] event in
            // BridgeLink is called from the main queue, so this runs there already.
            MainActor.assumeIsolated { self?.handle(event) }
        }
        transport.onCandidates = { [weak self] list, finished in
            MainActor.assumeIsolated { self?.candidates = list; self?.scanFinished = finished }
        }
        transport.onBluetoothAvailable = { [weak self] in MainActor.assumeIsolated { self?.start() } }
    }

    func start() { link.start(); updateTimer() }
    func stop() { link.stop(); updateTimer() }
    func arm() { link.rearm() }

    /// Step 1 of pairing: scan for a few seconds and show what was heard. Nothing is connected until `chooseBoard`.
    func beginPairing() {
        link.stop()
        codeProblem = nil
        choosingBoard = true
        transport.beginPairingScan()
    }

    /// Step 2: the person tapped this board. Only now does the link connect, and only to it.
    func chooseBoard(_ candidate: BoardCandidate) {
        guard transport.select(candidateID: candidate.id) else { return }
        choosingBoard = false
        candidates = []
        link.beginPairing()
        updateTimer()
    }

    func cancelBoardChoice() {
        selection.abandonPairing()
        choosingBoard = false
        candidates = []
        link.start()
        updateTimer()
    }

    func submitCode(_ digits: String) {
        switch link.submitPairingCode(digits) {
        case .sent: codeProblem = nil
        case .invalid: codeProblem = "Type exactly four digits."
        case .notExpected: codeProblem = "The board is not ready for a code."
        case .storeFailed: codeProblem = "This phone could not save the pairing key."
        }
    }

    func cancelPairing() { link.cancelPairing() }

    /// Forget the board: delete the secret here (the board forgets it when its button is held 5 s) and the saved peripheral.
    func forgetBoard() {
        link.stop()
        try? store.deleteSecret()
        transport.forgetBoard()           // also clears the remembered peripheral identifier
        info = nil
        link.start()          // reports `needsPairing`
        updateTimer()
    }

    private func handle(_ event: LinkEvent) {
        defer { onLinkEvent?(event) }
        switch event {
        case let .state(s):
            linkState = s
            selection.handle(linkState: s, secretIsSaved: { ((try? store.loadSecret()) ?? nil) != nil })
            updateTimer()
        case let .info(i): info = i
        case let .session(n): lastNotice = n
        }
    }

    /// 50 ms ticks only while there is something to time (a heartbeat, a reconnect, a pairing window).
    private func updateTimer() {
        if link.wantsTicks, timer == nil {
            timer = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self] _ in
                MainActor.assumeIsolated { self?.link.tick() }
            }
        } else if !link.wantsTicks {
            timer?.invalidate(); timer = nil
        }
    }
}
