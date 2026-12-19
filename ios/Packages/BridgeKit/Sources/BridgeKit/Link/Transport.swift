// The seam between the pure package and CoreBluetooth. One central, one board, one connection. Every call and every delegate callback
// happens on the same serial queue (the app's transport guarantees it); nothing here is thread-safe on its own.

public protocol BridgeClock: AnyObject {
    var nowMs: UInt64 { get }
}

public enum TransportFailure: Equatable {
    case bluetoothOff
    case bluetoothUnauthorized
    case bluetoothUnsupported
    case boardNotFound            // the service or one of the three characteristics is missing
    case connectFailed
}

public protocol BridgeTransport: AnyObject {
    var delegate: BridgeTransportDelegate? { get set }
    /// Connect to the paired board (a saved peripheral identifier, else a scan for the service), then discover the service and its
    /// three characteristics. The call does not time out: a pending connect waits until the board is in range (and survives the app
    /// being suspended, with state restoration).
    func connect()
    /// Enable notifications on `event` (the board draws a fresh nonce at that moment).
    func enableEventNotifications()
    func readInfo()
    /// One frame, write with response. The answer is `transportWriteDidFinish`.
    func write(_ frame: [UInt8])
    func disconnect()
}

public protocol BridgeTransportDelegate: AnyObject {
    /// Connected and discovered. `maxWriteLength` is what a single write with response can carry (ATT MTU minus 3); a frame needs 180.
    func transportDidBecomeReady(maxWriteLength: Int)
    func transportDidEnableEvents()
    func transportDidRead(info: [UInt8])
    func transportDidReceive(event: [UInt8])
    func transportWriteDidFinish(_ result: WriteResult)
    func transportDidDisconnect()
    func transportDidFail(_ failure: TransportFailure)
}
