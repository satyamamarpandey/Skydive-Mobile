import BridgeKit
import CoreBluetooth
import Foundation

/// The thin CoreBluetooth central of the HID bridge client (docs/NATIVE-APPS-SPEC.md 10.3, phase I12): one board, the service
/// `377d6472-...`, three characteristics, write with response, notifications on `event`. Everything about the protocol is in
/// `BridgeKit` (tested on Linux with a fake peripheral); this file only turns CoreBluetooth callbacks into `BridgeTransportDelegate` calls.
///
/// All of it runs on the main queue (the central is created with `queue: nil`), the same context `BridgeLink` is used from.
///
/// State restoration: the central has a restore identifier, so iOS can relaunch the app in the background when the board connects or
/// disconnects (needs `UIBackgroundModes: bluetooth-central`, added to the Info.plist when the controller joins the app in phase I14).
/// A restored connection is never reused: the board's session belongs to the app instance that said `hello`, and this instance does not
/// know its counter, so the link is cancelled and made again (the board ends the old session on link loss).
///
/// Which peripheral is the board is decided by `BoardSelection` (BridgeKit, tested on Linux): while pairing the scan only fills a list
/// the person chooses from (no auto-pick), and afterwards only the remembered CBPeripheral identifier is ever connected (protocol 9 item 8).
///
/// Not compiled locally; verified only by the macOS workflow and, for the Bluetooth behaviour, on the owner's phone and board
/// (ios/VERIFY-ON-MAC.md, "BridgeKit"). Likeliest first-compile slips: the `CBATTErrorDomain` cast, `maximumWriteValueLength`.
final class CoreBluetoothBridgeTransport: NSObject, BridgeTransport, CBCentralManagerDelegate, CBPeripheralDelegate {
    static let restoreIdentifier = "dev.updraft.bridge.central"
    /// Where older builds kept the board's peripheral identifier; read once to migrate it into the Keychain, then removed.
    private static let peripheralDefaultsKey = "dev.updraft.bridge.peripheral"

    private static let serviceUUID = CBUUID(string: BridgeUUIDs.service)
    private static let commandUUID = CBUUID(string: BridgeUUIDs.command)
    private static let eventUUID = CBUUID(string: BridgeUUIDs.event)
    private static let infoUUID = CBUUID(string: BridgeUUIDs.info)

    weak var delegate: BridgeTransportDelegate?
    /// Called when Bluetooth becomes usable after having been off or unauthorised, so the owner of the link can start it again.
    var onBluetoothAvailable: (() -> Void)?
    /// The pairing list changed (a candidate was heard) or the scan window closed (`scanFinished`).
    var onCandidates: (([BoardCandidate], _ scanFinished: Bool) -> Void)?

    private let defaults: UserDefaults
    private let selection: BoardSelection
    private var heard: [String: CBPeripheral] = [:]
    private var scanToken = 0
    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var command: CBCharacteristic?
    private var event: CBCharacteristic?
    private var info: CBCharacteristic?
    private var wantConnection = false
    private var resettingRestoredLink = false
    private var scanning = false
    private var bluetoothWasUnavailable = false

    init(selection: BoardSelection, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.selection = selection
        if let legacy = defaults.string(forKey: Self.peripheralDefaultsKey) {
            selection.adoptLegacy(id: legacy)
            defaults.removeObject(forKey: Self.peripheralDefaultsKey)
        }
        super.init()
        central = CBCentralManager(delegate: self, queue: nil, options: [CBCentralManagerOptionRestoreIdentifierKey: Self.restoreIdentifier])
    }

    /// Forget which board this phone talks to (when the user forgets the board).
    func forgetBoard() {
        selection.forget()
        heard = [:]
        stopScan()
        if let p = peripheral, p.state != .disconnected { central.cancelPeripheralConnection(p) }
        peripheral = nil
    }

    // MARK: pairing selection

    /// Open the pairing scan window: forgets the old board, lists what advertises the service, connects to nothing.
    func beginPairingScan() {
        if let p = peripheral, p.state != .disconnected { central.cancelPeripheralConnection(p) }
        peripheral = nil; heard = [:]
        selection.beginPairingScan(nowMs: nowMs)
        publishCandidates(finished: false)
        scanToken += 1
        let token = scanToken
        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(Int(BoardSelection.scanWindowMs))) { [weak self] in
            guard let self, token == self.scanToken, self.selection.mode == .scanning else { return }
            self.stopScan()
            self.publishCandidates(finished: true)
        }
        if central.state == .poweredOn { startScan() }
    }

    /// The person tapped a candidate; the next `connect()` goes to that peripheral only.
    func select(candidateID: String) -> Bool {
        guard selection.select(id: candidateID), let p = heard[BoardSelection.normalize(candidateID)] else { return false }
        scanToken += 1
        stopScan()
        peripheral = p
        p.delegate = self
        return true
    }

    private var nowMs: UInt64 { DispatchTime.now().uptimeNanoseconds / 1_000_000 }

    private func publishCandidates(finished: Bool) { onCandidates?(selection.candidates, finished) }

    // MARK: BridgeTransport

    func connect() {
        wantConnection = true
        if selection.mode != .selected { selection.beginNormalConnect() }
        command = nil; event = nil; info = nil
        switch central.state {
        case .poweredOn: startConnecting()
        case .unknown, .resetting: break                    // `centralManagerDidUpdateState` continues
        case .poweredOff: bluetoothWasUnavailable = true; delegate?.transportDidFail(.bluetoothOff)
        case .unauthorized: bluetoothWasUnavailable = true; delegate?.transportDidFail(.bluetoothUnauthorized)
        case .unsupported: delegate?.transportDidFail(.bluetoothUnsupported)
        @unknown default: delegate?.transportDidFail(.bluetoothUnsupported)
        }
    }

    func enableEventNotifications() {
        guard let p = peripheral, let e = event else { return }
        p.setNotifyValue(true, for: e)
    }

    func readInfo() {
        guard let p = peripheral, let i = info else { return }
        p.readValue(for: i)
    }

    func write(_ frame: [UInt8]) {
        guard let p = peripheral, let c = command else { delegate?.transportWriteDidFinish(.failed); return }
        p.writeValue(Data(frame), for: c, type: .withResponse)
    }

    func disconnect() {
        wantConnection = false
        stopScan()
        if let p = peripheral, p.state != .disconnected { central.cancelPeripheralConnection(p) }
        else { delegate?.transportDidDisconnect() }
    }

    // MARK: connecting

    private func startConnecting() {
        // Only the chosen or remembered identifier is ever used; with none, nothing is connected and no scan picks "a" board.
        guard let target = selection.connectTarget, let id = UUID(uuidString: target) else { delegate?.transportDidFail(.boardNotFound); return }
        if peripheral?.identifier != id { peripheral = central.retrievePeripherals(withIdentifiers: [id]).first }
        guard let p = peripheral else { startScan(); return }       // not known to iOS yet: scan, but didDiscover accepts only `target`
        p.delegate = self
        switch p.state {
        case .connected, .connecting:
            // An old link (typically one iOS restored): end it and make a new one, so the board starts a new session.
            resettingRestoredLink = true
            central.cancelPeripheralConnection(p)
        default:
            central.connect(p)      // does not time out: waits until the board is in range
        }
    }

    private func startScan() {
        guard !scanning else { return }
        scanning = true
        central.scanForPeripherals(withServices: [Self.serviceUUID], options: nil)
    }

    private func stopScan() {
        guard scanning else { return }
        scanning = false
        central.stopScan()
    }

    // MARK: CBCentralManagerDelegate

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            if bluetoothWasUnavailable { bluetoothWasUnavailable = false; onBluetoothAvailable?() }
            else if wantConnection { startConnecting() }
        case .poweredOff:
            bluetoothWasUnavailable = true
            if wantConnection { delegate?.transportDidFail(.bluetoothOff) }
        case .unauthorized:
            bluetoothWasUnavailable = true
            if wantConnection { delegate?.transportDidFail(.bluetoothUnauthorized) }
        case .unsupported:
            if wantConnection { delegate?.transportDidFail(.bluetoothUnsupported) }
        default:
            break
        }
    }

    func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
        let remembered = selection.rememberedID
        if let restored = (dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral])?.first(where: { $0.identifier.uuidString.uppercased() == remembered }) {
            peripheral = restored
            restored.delegate = self
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover discovered: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let name = (advertisementData[CBAdvertisementDataLocalNameKey] as? String) ?? discovered.name
        switch selection.discovered(id: discovered.identifier.uuidString, name: name, rssi: RSSI.intValue, nowMs: nowMs) {
        case .collect:
            heard[BoardSelection.normalize(discovered.identifier.uuidString)] = discovered
            publishCandidates(finished: false)
        case .connect:
            stopScan()
            peripheral = discovered
            discovered.delegate = self
            central.connect(discovered)
        case .ignore:
            break
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect connected: CBPeripheral) {
        guard connected.identifier.uuidString.uppercased() == selection.connectTarget else { central.cancelPeripheralConnection(connected); return }
        connected.discoverServices([Self.serviceUUID])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect failed: CBPeripheral, error: Error?) {
        delegate?.transportDidDisconnect()      // counted as a failed attempt: the link controller backs off and tries again
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral gone: CBPeripheral, error: Error?) {
        command = nil; event = nil; info = nil
        if resettingRestoredLink {
            resettingRestoredLink = false
            if wantConnection { central.connect(gone) }
            return
        }
        delegate?.transportDidDisconnect()
    }

    // MARK: CBPeripheralDelegate

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard error == nil, let service = peripheral.services?.first(where: { $0.uuid == Self.serviceUUID }) else {
            delegate?.transportDidFail(.boardNotFound); return
        }
        peripheral.discoverCharacteristics([Self.commandUUID, Self.eventUUID, Self.infoUUID], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        for c in service.characteristics ?? [] {
            if c.uuid == Self.commandUUID { command = c } else if c.uuid == Self.eventUUID { event = c } else if c.uuid == Self.infoUUID { info = c }
        }
        guard error == nil, command != nil, event != nil, info != nil else { delegate?.transportDidFail(.boardNotFound); return }
        delegate?.transportDidBecomeReady(maxWriteLength: peripheral.maximumWriteValueLength(for: .withResponse))
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        guard characteristic.uuid == Self.eventUUID else { return }
        if error == nil, characteristic.isNotifying { delegate?.transportDidEnableEvents() }
        else { central.cancelPeripheralConnection(peripheral) }     // the board refused (not bonded): the link controller reconnects
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard error == nil, let value = characteristic.value else {
            if characteristic.uuid == Self.infoUUID { central.cancelPeripheralConnection(peripheral) }
            return
        }
        if characteristic.uuid == Self.eventUUID { delegate?.transportDidReceive(event: [UInt8](value)) }
        else if characteristic.uuid == Self.infoUUID { delegate?.transportDidRead(info: [UInt8](value)) }
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        guard characteristic.uuid == Self.commandUUID else { return }
        guard let error else { delegate?.transportWriteDidFinish(.success); return }
        let ns = error as NSError
        if ns.domain == CBATTErrorDomain, ns.code >= 0, ns.code <= 0xFF { delegate?.transportWriteDidFinish(.attError(UInt8(ns.code))) }
        else { delegate?.transportWriteDidFinish(.failed) }
    }
}
