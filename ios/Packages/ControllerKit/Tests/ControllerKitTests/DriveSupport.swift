import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// Two-digit numbers in a fixed order.
final class FixedCodes: ConfirmationCodes, @unchecked Sendable {
    private let lock = NSLock()
    private var list: [Int]
    private var i = 0
    init(_ l: [Int] = [97, 83, 91, 79, 99, 89]) { list = l }
    func next(avoiding: Int?) -> Int { lock.lock(); defer { lock.unlock() }; let v = list[i % list.count]; i += 1; return v }
}

final class ScriptedModel: DriveModel, @unchecked Sendable {
    private let lock = NSLock()
    private var replies: [String]
    private(set) var requests: [ModelRequest] = []
    init(_ r: [String]) { replies = r }
    func stream(_ req: ModelRequest) -> AsyncThrowingStream<String, Error> {
        lock.lock(); requests.append(req); let r = replies.isEmpty ? "done \"nothing more\"\n" : replies.removeFirst(); lock.unlock()
        return AsyncThrowingStream { c in
            var rest = Substring(r)
            while !rest.isEmpty { let n = min(17, rest.count); c.yield(String(rest.prefix(n))); rest = rest.dropFirst(n) }
            c.finish()
        }
    }
}

final class RecordingUI: DriveUI, @unchecked Sendable {
    private let lock = NSLock()
    private(set) var snapshots: [DriveSnapshot] = []
    private(set) var steps: [DriveStep] = []
    private(set) var spoken: [String] = []
    private(set) var answers: [String] = []
    func snapshotChanged(_ s: DriveSnapshot) { lock.lock(); snapshots.append(s); lock.unlock() }
    func step(_ s: DriveStep) { lock.lock(); steps.append(s); lock.unlock() }
    func speak(_ t: String) { lock.lock(); spoken.append(t); lock.unlock() }
    func answer(_ t: String) { lock.lock(); answers.append(t); lock.unlock() }
}

/// Phone, board, hands, actor and session, wired the way the app wires them (the broker is the Hands' `ConfirmationState`).
final class DriveRig: @unchecked Sendable {
    let phone: SimPhone
    let board: SimBoard
    let broker: ConfirmationBroker
    let codes = FixedCodes()
    let hands: HidBridgeHands
    let tracker: FrontAppTracker
    let actor: DriveActor
    let session: DriveSession
    let audit = AuditLog(store: MemoryAuditStore())
    let ui = RecordingUI()
    let model: ScriptedModel
    let store = InMemoryKeyValueStore()
    let kill: KillSwitch
    let clearance = PasteClearance()
    let pasteboard: SimPasteboard
    let registry: DeclaredRegistry
    private(set) var sensor: OracleSensor!
    let appId: String
    let lock = NSLock()
    var clock: SimClock { phone.clock }

    // what the closures read; tests change them
    var front: FrontApp = .believed("notes")
    var settings = DeviceSettings()
    var selfTest = true
    var permissions: Permissions?
    var link: LinkState? = .ready
    var phase: BridgeKit.SessionPhase? = .armed
    var calibrated = true
    var disclosure = true
    var providerAllowed = true
    var broadcastLive = true
    var hid: HidProfile

    init(items: [SimText]? = nil, replies: [String] = [], cal: Calibration, cfg: SimConfig = SimConfig(), profile: HidProfile = .default, fastPath: AppFastPath? = nil, perf: PerfSink? = nil) {
        hid = profile
        let phone = SimPhone(cfg: cfg, items: items ?? sampleItems())
        self.phone = phone
        let board = SimBoard(phone: phone); self.board = board
        let broker = ConfirmationBroker(clock: phone.clock, codes: codes); self.broker = broker
        let (reg, res) = DeclaredRegistry().declaring("Notes")
        guard case .added(let app) = res else { fatalError("declare") }
        registry = reg; appId = app.id
        permissions = DeclaredPolicy(registry: reg).setApp(Permissions(), app.id, enabled: true)
        let spy = SpyFrames(phone)
        let tracker = FrontAppTracker(registry: { reg })
        self.tracker = tracker
        let pb = SimPasteboard(phone: phone); pasteboard = pb
        let sensor = OracleSensor(phone: phone)
        self.sensor = sensor
        let hands = HidBridgeHands(pointer: board, keyboard: nil, frames: spy, sensor: sensor, calibration: cal, confirmation: broker, clock: phone.clock, profile: profile,
                                   pasteboard: pb, clearance: clearance, fastPath: fastPath, observer: tracker, screens: .shared, planning: MovePlannerConfig(), gestures: GestureConfig())
        self.hands = hands
        hands.perf = perf
        model = ScriptedModel(replies)
        kill = KillSwitch(store: store)
        // closures read the rig through a box so they can be created before `self` is complete
        let box = Box()
        let env = DriveEnvironment(frames: spy, clock: phone.clock, registry: { reg }, permissions: { box.rig?.permissions }, settings: { box.rig?.settings ?? DeviceSettings() },
                                   selfTestPassed: { box.rig?.selfTest ?? false }, hidProfile: { box.rig?.hid ?? .default }, keyboardBoard: { .composite }, pasteboardAvailable: { true },
                                   touchDistinguishable: { false }, front: { box.rig?.front ?? .unknown })
        actor = DriveActor(hands: hands, freezer: hands, broker: broker, env: env, clearance: clearance)
        session = DriveSession(actor: actor, env: env, model: model, broker: broker, tracker: tracker, audit: audit, readiness: {
            guard let r = box.rig else { return DriveReadiness() }
            var d = DriveReadiness()
            d.killSwitchEngaged = r.kill.isEngaged; d.selfTestPassed = r.selfTest; d.disclosureAccepted = r.disclosure; d.providerAllowed = r.providerAllowed; d.broadcastLive = r.broadcastLive
            d.frameAgeMs = r.phone.newest().map { r.clock.nowMs - $0.atMs }
            d.link = r.link; d.sessionPhase = r.phase; d.boardProfile = r.board.boardProfile; d.calibrated = r.calibrated
            return d
        }, kill: kill, ui: ui)
        session.perf = perf
        box.rig = self
        // the board freezes when told to hold, as the real one does
        board.onSend = { [unowned board] _, c in
            if case .hold = c { board.status = .hold }
            if case .release = c { board.status = .ready }
        }
    }

    final class Box: @unchecked Sendable { weak var rig: DriveRig? }

    var table: OcrTable { phone.newest()!.table }
    func element(_ name: String) -> Element { table.rows.first { $0.name == name }!.element }
    func command(_ line: String, elements: [Element]? = nil) -> Command { makeCommand(line, elements: elements) }

    /// Answers the confirmation that is (or soon will be) pending, from another task, the way a person or the board's button would.
    @discardableResult
    func answer(_ how: @escaping @Sendable (ConfirmationBroker, ConfirmationBroker.Pending) -> Void) -> Task<Void, Never> {
        let broker = self.broker
        return Task {
            for _ in 0..<20_000 {
                if let p = broker.current { how(broker, p); return }
                try? await Task.sleep(nanoseconds: 200_000)
            }
        }
    }

    /// The text of the second row changes on the screen, and time passes so that a newer frame shows it.
    func changeScreen() {
        var items = phone.base; items[1].text = "Delete All"
        phone.schedule(.setItems(items), at: clock.now + 10)
        clock.advance(to: clock.now + 700)
    }

    static func boardButton(_ b: ConfirmationBroker, _ p: ConfirmationBroker.Pending) { b.boardConfirmed(requestId: p.boardRequestId ?? 0) }
    static func sayNumber(_ b: ConfirmationBroker, _ p: ConfirmationBroker.Pending) { b.heard("confirm \(p.code)", duringSpeech: false) }

    static func make(items: [SimText]? = nil, replies: [String] = [], cfg: SimConfig = SimConfig(), profile: HidProfile = .default, fastPath: AppFastPath? = nil, perf: PerfSink? = nil) async throws -> DriveRig {
        DriveRig(items: items, replies: replies, cal: try await Cal.forOracle(), cfg: cfg, profile: profile, fastPath: fastPath, perf: perf)
    }
}

/// A screen with words the gate cares about, each on its own band.
func riskItems() -> [SimText] {
    [SimText(text: "Wallpaper", rect: PixelRect(x: 20, y: 40, w: 120, h: 20)),
     SimText(text: "Checkout", rect: PixelRect(x: 20, y: 90, w: 90, h: 20)),
     SimText(text: "Login", rect: PixelRect(x: 20, y: 140, w: 60, h: 20)),
     SimText(text: "Send", rect: PixelRect(x: 20, y: 190, w: 50, h: 20)),
     SimText(text: "Battery", rect: PixelRect(x: 20, y: 240, w: 70, h: 20))]
}

extension ActionResult {
    var failureText: String? { if case .failed(let s) = self { return s }; return nil }
}
