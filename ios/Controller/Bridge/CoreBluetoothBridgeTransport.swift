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
/// Not compiled locally; verified only by the macOS workflow and, for the Bluetooth behaviour, on the owner's phone and board
/// (ios/VERIFY-ON-MAC.md, "BridgeKit"). Likeliest first-compile slips: the `CBATTErrorDomain` cast, `maximumWriteValueLength`.
final class CoreBluetoothBridgeTransport: NSObject, BridgeTransport, CBCentralManagerDelegate, CBPeripheralDelegate {
    static let restoreIdentifier = "dev.updraft.bridge.central"
    /// The peripheral identifier of the paired board (an opaque UUID that is local to this phone; not a secret).
    private static let peripheralDefaultsKey = "dev.updraft.bridge.peripheral"

    private static let serviceUUID = CBUUID(string: BridgeUUIDs.service)
    private static let commandUUID = CBUUID(string: BridgeUUIDs.command)
    private static let eventUUID = CBUUID(string: BridgeUUIDs.event)
    private static let infoUUID = CBUUID(string: BridgeUUIDs.info)

    weak var delegate: BridgeTransportDelegate?
    /// Called when Bluetooth becomes usable after having been off or unauthorised, so the owner of the link can start it again.
    var onBluetoothAvailable: (() -> Void)?

    private let defaults: UserDefaults
    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var command: CBCharacteristic?
    private var event: CBCharacteristic?
    private var info: CBCharacteristic?
    private var wantConnection = false
    private var resettingRestoredLink = false
    private var scanning = false
    private var bluetoothWasUnavailable = false

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        super.init()
        central = CBCentralManager(delegate: self, queue: nil, options: [CBCentralManagerOptionRestoreIdentifierKey: Self.restoreIdentifier])
    }

    /// Forget which board this phone talks to (before pairing a new one, and when the user forgets the board).
    func forgetBoard() {
        defaults.removeObject(forKey: Self.peripheralDefaultsKey)
        if let p = peripheral, p.state != .disconnected { central.cancelPeripheralConnection(p) }
        peripheral = nil
    }

    // MARK: BridgeTransport

    func connect() {
        wantConnection = true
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
        if peripheral == nil, let saved = defaults.string(forKey: Self.peripheralDefaultsKey), let id = UUID(uuidString: saved) {
            peripheral = central.retrievePeripherals(withIdentifiers: [id]).first
        }
        guard let p = peripheral else { startScan(); return }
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
        if let restored = (dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral])?.first {
            peripheral = restored
            restored.delegate = self
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover discovered: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber) {
        stopScan()
        peripheral = discovered
        discovered.delegate = self
        central.connect(discovered)
    }

    func centralManager(_ central: CBCentralManager, didConnect connected: CBPeripheral) {
        defaults.set(connected.identifier.uuidString, forKey: Self.peripheralDefaultsKey)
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
