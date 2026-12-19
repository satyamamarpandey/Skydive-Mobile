// The constants, codes and small value types of shared/spec/hid-bridge-protocol.md (version 1, normative). Nothing here is a decision of
// this package: every number is the protocol's, and `VectorTests` compares the ones the vectors file carries.

public enum BridgeProtocol {
    public static let version: UInt8 = 1
    public static let headerLength = 6
    public static let macLength = 8
    public static let minFrame = 14
    public static let maxFrame = 180
    public static let maxPayload = 166
    public static let secretLength = 32
    public static let nonceLength = 16
    public static let infoLength = 14
    /// The ATT MTU a client needs to write a 180-byte frame (an iOS central negotiates 185).
    public static let minimumMTU = 183
    public static let heartbeatTimeoutMs = 1_500
    /// "At least every 500 ms while a run is active" (4.1). The session pings after 400 ms of silence so a coarse timer still makes it.
    public static let heartbeatMaxGapMs = 500
    public static let pairWindowMs = 60_000
    public static let confirmMaxMs = 24_000
    public static let confirmCooldownMs = 2_000
    public static let maxMoveCounts = 4_000
    public static let maxMoveDurationMs = 3_000
    public static let maxStep = 127
    public static let maxInterval = 50
    public static let defaultStep = 10
    public static let defaultInterval = 8
    public static let maxHoldMs = 2_000
    public static let defaultHoldMs = 20
    public static let maxWheel = 30
    public static let maxText = 64
    public static let maxBadFrames = 3
    public static let ctr0Label: [UInt8] = Array("UPDRAFT-CTR0".utf8)
    /// The counter value that is never used.
    public static let reservedCounter: UInt32 = 0xFFFF_FFFF
    /// The ATT error a refused write carries is `attErrorBase + code` (section 6).
    public static let attErrorBase: UInt8 = 0x80
}

public enum BridgeUUIDs {
    public static let service = "377d6472-c6bf-4e23-b9e1-6000a77c16b9"
    public static let command = "2adf854c-d166-420f-891a-8a78d42270b9"
    public static let event = "9261b75f-85e4-4b67-88d8-49c741c988d9"
    public static let info = "d13941a0-eec3-41da-83b9-cac970067180"
}

public enum Opcode: UInt8, CaseIterable {
    case hello = 0x01, ping = 0x02
    case move = 0x10, button = 0x11, wheel = 0x12, key = 0x13, text = 0x14, consumer = 0x15, home = 0x16
    case hold = 0x20, release = 0x21, releaseAll = 0x22, expectConfirm = 0x23
    case pair = 0x30, pairConfirm = 0x31
}

/// `proto_err_t` of section 7. `timeout` (19) exists only as an event.
public enum ProtoError: UInt8, CaseIterable, Error {
    case len = 1, version, noSecret, mac, counter, nonce, notArmed, opcode, payload, range, hold, stopped, busy, shift, char, profile
    case session, pairing, timeout

    /// "Bad" frames of section 3: they fail before the frame is known to be authentic and in order, and three in a row drop the link.
    /// (`pairing` counts too: any refused `pair` or `pair_confirm` frame is a strike.)
    public var isStrike: Bool {
        switch self {
        case .len, .version, .noSecret, .mac, .counter, .nonce, .notArmed, .pairing: return true
        default: return false
        }
    }
    /// The ATT error code the board puts on a refused write.
    public var attCode: UInt8 { BridgeProtocol.attErrorBase + rawValue }
    /// The protocol error an ATT error code carries; nil for any other ATT error (those mean something else: 0x05, 0x08 and 0x0F are
    /// "not paired or not encrypted").
    public init?(attCode: UInt8) {
        guard attCode > BridgeProtocol.attErrorBase, let e = ProtoError(rawValue: attCode - BridgeProtocol.attErrorBase) else { return nil }
        self = e
    }
}

public enum BoardState: UInt8 { case idle = 0, armed, hold, stopped, pairing }

public enum BoardProfile: UInt8, CaseIterable {
    case composite = 0, keyboardOnly, pointerOnly, bleHid, bleKeyboardOnly, blePointerOnly
    public var hasMouse: Bool { self == .composite || self == .pointerOnly || self == .bleHid || self == .blePointerOnly }
    public var hasKeyboard: Bool { self == .composite || self == .keyboardOnly || self == .bleHid || self == .bleKeyboardOnly }
    public var isBluetoothHID: Bool { rawValue >= 3 }
}

/// The 14 bytes of the `info` characteristic (section 10).
public struct BoardInfo: Equatable {
    public let protocolVersion: UInt8
    public let firmware: (major: UInt8, minor: UInt8, patch: UInt8)
    /// nil when the number is not one this client knows: "treat the board as having no usable output rather than guess".
    public let profile: BoardProfile?
    public let profileNumber: UInt8
    /// nil for a state number this client does not know.
    public let state: BoardState?
    public let buildHash: [UInt8]

    public enum ParseError: Error, Equatable { case length(Int), unsupportedVersion(UInt8) }

    public init(parsing bytes: [UInt8]) throws {
        guard bytes.count == BridgeProtocol.infoLength else { throw ParseError.length(bytes.count) }
        guard bytes[0] == BridgeProtocol.version else { throw ParseError.unsupportedVersion(bytes[0]) }
        protocolVersion = bytes[0]
        firmware = (bytes[1], bytes[2], bytes[3])
        profileNumber = bytes[4]
        profile = BoardProfile(rawValue: bytes[4])
        state = BoardState(rawValue: bytes[5])
        buildHash = Array(bytes[6..<14])
    }
    public static func == (l: BoardInfo, r: BoardInfo) -> Bool {
        l.protocolVersion == r.protocolVersion && l.firmware == r.firmware && l.profileNumber == r.profileNumber && l.state == r.state && l.buildHash == r.buildHash
    }
    public var firmwareString: String { "\(firmware.major).\(firmware.minor).\(firmware.patch)" }
    public var buildHashHex: String { buildHash.map { Hex.byte($0) }.joined() }
}

/// An `event` notification (section 8). Events are not authenticated: nothing may be granted because of one.
public enum BoardEvent: Equatable {
    case state(BoardState?)            // nil: a state number this client does not know (treated as a loss of the session)
    case stopped
    case confirm(requestId: UInt32)
    case queueEmpty
    case error(ProtoError?)
    case nonce([UInt8])
    case confirmTimeout

    /// nil for a malformed or unknown event (it is ignored, never guessed at).
    public init?(parsing b: [UInt8]) {
        guard b.count >= 2, b[0] == BridgeProtocol.version else { return nil }
        let data = Array(b[2...])
        switch b[1] {
        case 0x01: guard data.count == 1 else { return nil }; self = .state(BoardState(rawValue: data[0]))
        case 0x02: guard data.isEmpty else { return nil }; self = .stopped
        case 0x03: guard data.count == 4 else { return nil }; self = .confirm(requestId: le32(data, 0))
        case 0x04: guard data.isEmpty else { return nil }; self = .queueEmpty
        case 0x05: guard data.count == 1 else { return nil }; self = .error(ProtoError(rawValue: data[0]))
        case 0x06: guard data.count == BridgeProtocol.nonceLength else { return nil }; self = .nonce(data)
        case 0x07: guard data.isEmpty else { return nil }; self = .confirmTimeout
        default: return nil
        }
    }
}

public enum Hex {
    public static func byte(_ b: UInt8) -> String {
        let d = Array("0123456789abcdef")
        return String([d[Int(b >> 4)], d[Int(b & 15)]])
    }
    public static func encode(_ bytes: [UInt8]) -> String { bytes.map(byte).joined() }
    public static func decode(_ s: String) -> [UInt8]? {
        let u = Array(s.utf8)
        guard u.count % 2 == 0 else { return nil }
        func nib(_ c: UInt8) -> UInt8? {
            switch c { case 48...57: return c - 48; case 97...102: return c - 87; case 65...70: return c - 55; default: return nil }
        }
        var out: [UInt8] = []
        var i = 0
        while i < u.count {
            guard let a = nib(u[i]), let b = nib(u[i + 1]) else { return nil }
            out.append(a << 4 | b); i += 2
        }
        return out
    }
}

@inline(__always) func le32(_ b: [UInt8], _ o: Int) -> UInt32 {
    UInt32(b[o]) | UInt32(b[o + 1]) << 8 | UInt32(b[o + 2]) << 16 | UInt32(b[o + 3]) << 24
}
@inline(__always) func putLE32(_ v: UInt32) -> [UInt8] { [UInt8(v & 0xff), UInt8((v >> 8) & 0xff), UInt8((v >> 16) & 0xff), UInt8(v >> 24)] }
@inline(__always) func putLE16(_ v: UInt16) -> [UInt8] { [UInt8(v & 0xff), UInt8(v >> 8)] }
