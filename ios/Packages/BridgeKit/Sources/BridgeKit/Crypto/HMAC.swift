// HMAC-SHA-256 (RFC 2104) behind a protocol, so the app can use CryptoKit and the tests a plain implementation, and so a test can
// substitute a fake to reach states that real hashes make improbable (a first counter of 0xFFFFFFFF).

public protocol HMACSHA256Provider {
    /// The full 32-byte HMAC-SHA-256 of `message` under `key` (any key length).
    func authenticate(key: [UInt8], message: [UInt8]) -> [UInt8]
}

public struct PureHMACSHA256: HMACSHA256Provider {
    public init() {}
    public func authenticate(key: [UInt8], message: [UInt8]) -> [UInt8] {
        var k = key.count > 64 ? SHA256Digest.hash(key) : key
        k += [UInt8](repeating: 0, count: 64 - k.count)
        let inner = SHA256Digest.hash(k.map { $0 ^ 0x36 } + message)
        return SHA256Digest.hash(k.map { $0 ^ 0x5c } + inner)
    }
}

#if canImport(CryptoKit)
import CryptoKit
/// The provider the app uses on a device (Apple's vetted implementation). Not compiled on Linux; the cross-check test runs on the
/// macOS workflow and compares it with `PureHMACSHA256` on the vectors.
public struct CryptoKitHMACSHA256: HMACSHA256Provider {
    public init() {}
    public func authenticate(key: [UInt8], message: [UInt8]) -> [UInt8] {
        Array(HMAC<SHA256>.authenticationCode(for: message, using: SymmetricKey(data: key)))
    }
}
#endif

/// Constant time over `a.count` when the lengths are equal; false at once when they differ (lengths are public).
public func constantTimeEqual(_ a: [UInt8], _ b: [UInt8]) -> Bool {
    guard a.count == b.count else { return false }
    var diff: UInt8 = 0
    for i in 0..<a.count { diff |= a[i] ^ b[i] }
    return diff == 0
}
