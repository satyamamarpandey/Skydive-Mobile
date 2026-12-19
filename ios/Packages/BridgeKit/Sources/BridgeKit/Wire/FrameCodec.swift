// Section 2 of the protocol: `ver | opcode | counter(4, LE) | payload(0...166) | mac(8)`, mac = HMAC-SHA-256(secret, bytes before it)[0..<8].
// This is the only place a frame is built. It refuses what the board would call bad: a payload that does not fit, a key that is not
// 32 bytes, and the counter 0xFFFFFFFF (never used, section 3 item 5). A frame with a wrong MAC or counter therefore cannot come out
// of the package: the session asks for the counter and the key from one place and has no other way to write to the transport.

public struct RawFrame: Equatable {
    public let opcode: UInt8
    public let counter: UInt32
    public let payload: [UInt8]
}

public enum FrameBuildError: Error, Equatable { case payloadTooLong(Int), badKeyLength(Int), reservedCounter }

public struct FrameCodec {
    public let hmac: HMACSHA256Provider
    public init(hmac: HMACSHA256Provider) { self.hmac = hmac }

    public func mac(of body: [UInt8], key: [UInt8]) -> [UInt8] { Array(hmac.authenticate(key: key, message: body).prefix(BridgeProtocol.macLength)) }

    public func encode(_ opcode: Opcode, counter: UInt32, payload: [UInt8], key: [UInt8]) throws -> [UInt8] {
        guard payload.count <= BridgeProtocol.maxPayload else { throw FrameBuildError.payloadTooLong(payload.count) }
        guard key.count == BridgeProtocol.secretLength else { throw FrameBuildError.badKeyLength(key.count) }
        guard counter != BridgeProtocol.reservedCounter else { throw FrameBuildError.reservedCounter }
        var body: [UInt8] = [BridgeProtocol.version, opcode.rawValue]
        body += putLE32(counter)
        body += payload
        return body + mac(of: body, key: key)
    }

    /// Header only, no authentication (what the board's `proto_frame_parse` does): `.len` or `.version` otherwise.
    public func parse(_ frame: [UInt8]) -> Result<RawFrame, ProtoError> {
        guard frame.count >= BridgeProtocol.minFrame, frame.count <= BridgeProtocol.maxFrame else { return .failure(.len) }
        guard frame[0] == BridgeProtocol.version else { return .failure(.version) }
        return .success(RawFrame(opcode: frame[1], counter: le32(frame, 2), payload: Array(frame[6..<(frame.count - BridgeProtocol.macLength)])))
    }

    /// True when the trailing 8 bytes are the MAC of the rest under `key`; compared in constant time.
    public func verifies(_ frame: [UInt8], key: [UInt8]) -> Bool {
        guard frame.count >= BridgeProtocol.minFrame, frame.count <= BridgeProtocol.maxFrame else { return false }
        let split = frame.count - BridgeProtocol.macLength
        return constantTimeEqual(mac(of: Array(frame[0..<split]), key: key), Array(frame[split...]))
    }

    /// The first counter of a session (section 3 item 2): LE32(HMAC(secret, "UPDRAFT-CTR0" || nonce)[0..<4]).
    public func firstCounter(secret: [UInt8], nonce: [UInt8]) -> UInt32 {
        le32(hmac.authenticate(key: secret, message: BridgeProtocol.ctr0Label + nonce), 0)
    }
}
