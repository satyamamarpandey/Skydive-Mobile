import BridgeKit

/// What the board screen says about each state of the link and of the pairing, in plain words. Pure (no CoreBluetooth), so the app
/// tests can check that every case has a sentence. English only until the controller's strings are localised (phase I14).
enum BridgeStatusText {
    static func text(for state: LinkState) -> String {
        switch state {
        case .off: return "Not connected."
        case .needsPairing: return "No board is paired with this phone yet."
        case .connecting: return "Looking for the board."
        case .settingUp: return "Connected. Setting up."
        case .ready: return "Connected and armed."
        case .stopped: return "The board's stop button was pressed. Double-press the button on the board to release it, then tap Arm again."
        case let .reconnecting(attempt): return "Connection lost. Trying again (attempt \(attempt))."
        case .secretRejected: return "The board does not recognise this phone. Pair again: hold the board's button for 5 seconds, then tap Pair."
        case .boardInPairingMode: return "The board is waiting to be paired. Tap Pair, or wait a minute for it to give up."
        case let .unsupportedBoard(version): return "This board speaks protocol version \(version), which this app does not know. Update the app or the board."
        case let .linkTooNarrow(bytes): return "The Bluetooth link is too narrow for the board's commands (\(bytes) bytes per write; 180 are needed)."
        case let .unavailable(why): return text(for: why)
        case let .pairing(phase): return text(for: phase)
        }
    }

    static func text(for failure: TransportFailure) -> String {
        switch failure {
        case .bluetoothOff: return "Bluetooth is off. Turn it on in Settings."
        case .bluetoothUnauthorized: return "Updraft is not allowed to use Bluetooth. Allow it in Settings, Privacy, Bluetooth."
        case .bluetoothUnsupported: return "This device cannot use Bluetooth Low Energy."
        case .boardNotFound: return "The device does not look like an Updraft board."
        case .connectFailed: return "Could not connect to the board."
        }
    }

    static func text(for phase: PairingPhase) -> String {
        switch phase {
        case .idle: return "Starting to pair."
        case .sending: return "Pairing. Do not press anything on the board."
        case .awaitingCode: return "Look at the light on the board. It blinks four digits: one group of blinks per digit, a long blink for a zero. Type them below."
        case .confirming: return "Checking the code."
        case .paired: return "Paired."
        case let .failed(f): return text(for: f)
        }
    }

    static func text(for f: PairingFailure) -> String {
        switch f {
        case .notInPairingMode: return "The board is not in pairing mode. Hold its button for 5 seconds, then tap Pair."
        case .boardStopped: return "The board is stopped. Double-press its button, then hold it for 5 seconds and tap Pair."
        case .someoneElseFirst: return "Another app or device got to the board first. Do not type anything. Hold the board's button for 5 seconds and try again."
        case .wrongCode: return "That was not the code. The board is unpaired. Hold its button for 5 seconds and try again."
        case .codeEntryTimedOut: return "Too slow. Hold the board's button for 5 seconds and try again."
        case .cancelled: return "Pairing cancelled. The board is unpaired."
        case .linkLost: return "The connection was lost before pairing finished. Hold the board's button for 5 seconds and try again."
        case .outcomeUnknown: return "The connection was lost at the last step. Tap Arm. If the board does not accept this phone, hold its button for 5 seconds and pair again."
        case .notBonded: return "The Bluetooth link is not encrypted. Make sure you accepted the pairing request, then try again."
        case let .refused(e): return "The board refused the pairing (\(e))."
        case .secretNotStored: return "This phone could not save the pairing key, so the pairing was cancelled."
        case .noRandomness: return "This phone could not make a random key. Try again."
        }
    }
}
