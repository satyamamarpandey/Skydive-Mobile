import Foundation

/// RFC 4648 section 5 without padding. The decoder is strict (4.3): only the 64 URL-safe characters, no padding, no whitespace, a length that can
/// occur, and the unused trailing bits are zero, so one byte string has exactly one spelling.
public enum Base64URL {
    private static let alphabet = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".utf8)
    private static let reverse: [UInt8] = {
        var r = [UInt8](repeating: 0xFF, count: 256)
        for (i, c) in alphabet.enumerated() { r[Int(c)] = UInt8(i) }
        return r
    }()

    public static func encode(_ bytes: [UInt8]) -> String {
        var out: [UInt8] = []
        out.reserveCapacity((bytes.count * 4 + 2) / 3)
        var i = 0
        while i + 2 < bytes.count {
            let n = (UInt32(bytes[i]) << 16) | (UInt32(bytes[i + 1]) << 8) | UInt32(bytes[i + 2])
            out.append(alphabet[Int(n >> 18) & 63]); out.append(alphabet[Int(n >> 12) & 63]); out.append(alphabet[Int(n >> 6) & 63]); out.append(alphabet[Int(n) & 63])
            i += 3
        }
        let rest = bytes.count - i
        if rest == 1 {
            let n = UInt32(bytes[i]) << 16
            out.append(alphabet[Int(n >> 18) & 63]); out.append(alphabet[Int(n >> 12) & 63])
        } else if rest == 2 {
            let n = (UInt32(bytes[i]) << 16) | (UInt32(bytes[i + 1]) << 8)
            out.append(alphabet[Int(n >> 18) & 63]); out.append(alphabet[Int(n >> 12) & 63]); out.append(alphabet[Int(n >> 6) & 63])
        }
        return String(decoding: out, as: UTF8.self)
    }

    public static func encode(_ data: Data) -> String { encode([UInt8](data)) }

    /// nil for anything that is not canonical unpadded base64url.
    public static func decode(_ text: String) -> [UInt8]? {
        let chars = Array(text.utf8)
        if chars.count % 4 == 1 { return nil }
        var values: [UInt8] = []
        values.reserveCapacity(chars.count)
        for c in chars {
            let v = reverse[Int(c)]
            if v == 0xFF { return nil }
            values.append(v)
        }
        var out: [UInt8] = []
        out.reserveCapacity(chars.count * 3 / 4)
        var i = 0
        while i + 3 < values.count {
            let n = (UInt32(values[i]) << 18) | (UInt32(values[i + 1]) << 12) | (UInt32(values[i + 2]) << 6) | UInt32(values[i + 3])
            out.append(UInt8(n >> 16 & 255)); out.append(UInt8(n >> 8 & 255)); out.append(UInt8(n & 255))
            i += 4
        }
        let rest = values.count - i
        if rest == 2 {
            let n = (UInt32(values[i]) << 18) | (UInt32(values[i + 1]) << 12)
            if n & 0xFFFF != 0 { return nil }          // the four unused bits must be zero
            out.append(UInt8(n >> 16 & 255))
        } else if rest == 3 {
            let n = (UInt32(values[i]) << 18) | (UInt32(values[i + 1]) << 12) | (UInt32(values[i + 2]) << 6)
            if n & 0xFF != 0 { return nil }            // the two unused bits must be zero
            out.append(UInt8(n >> 16 & 255)); out.append(UInt8(n >> 8 & 255))
        }
        return out
    }
}

/// Compares two strings without stopping at the first difference (nonce, state).
public func constantTimeEquals(_ a: String, _ b: String) -> Bool {
    let x = Array(a.utf8), y = Array(b.utf8)
    var diff = UInt8(truncatingIfNeeded: x.count ^ y.count)
    for i in 0..<max(x.count, y.count) {
        diff |= (i < x.count ? x[i] : 0) ^ (i < y.count ? y[i] : 0)
    }
    return diff == 0 && x.count == y.count
}
