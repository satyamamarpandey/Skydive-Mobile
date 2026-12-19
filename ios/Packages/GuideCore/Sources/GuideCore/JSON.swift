import Foundation

/// A JSON value that keeps the order of object members (JavaScript's `Object.keys` order) and tells booleans from
/// numbers. Used for provider request bodies, catalogs and the golden replay. Foundation's `JSONSerialization`
/// is not used: it loses member order and (on Linux) gives `NSNumber` for booleans.
public enum JSONValue: Equatable, Sendable {
    case null
    case bool(Bool)
    case number(Double)
    case string(String)
    case array([JSONValue])
    case object([JSONMember])

    public static func obj(_ pairs: KeyValuePairs<String, JSONValue>) -> JSONValue {
        .object(pairs.map { JSONMember(key: $0.key, value: $0.value) })
    }

    public subscript(key: String) -> JSONValue? {
        guard case .object(let members) = self else { return nil }
        return members.first(where: { $0.key == key })?.value
    }

    public var stringValue: String? { if case .string(let s) = self { return s }; return nil }
    public var arrayValue: [JSONValue]? { if case .array(let a) = self { return a }; return nil }
    public var members: [JSONMember]? { if case .object(let m) = self { return m }; return nil }
    public var numberValue: Double? { if case .number(let n) = self { return n }; return nil }
    public var boolValue: Bool? { if case .bool(let b) = self { return b }; return nil }
    public var isNull: Bool { if case .null = self { return true }; return false }
}

public struct JSONMember: Equatable, Sendable {
    public var key: String
    public var value: JSONValue
    public init(key: String, value: JSONValue) { self.key = key; self.value = value }
}

public struct JSONError: Error, Equatable, CustomStringConvertible {
    public let description: String
    init(_ d: String) { description = d }
}

/// Strict JSON parser over UTF-8. A `\uD800`-`\uDFFF` escape that is not half of a valid pair cannot be a Swift
/// `String`; it becomes U+FFFD and `sawLoneSurrogate` is set so a caller can tell.
public struct JSONParser {
    public private(set) var sawLoneSurrogate = false
    private let b: [UInt8]
    private var i = 0
    private var depth = 0

    public static func parse(_ data: [UInt8]) throws -> (value: JSONValue, sawLoneSurrogate: Bool) {
        var p = JSONParser(b: data)
        p.skipWS()
        let v = try p.value()
        p.skipWS()
        if p.i != p.b.count { throw JSONError("trailing characters at \(p.i)") }
        return (v, p.sawLoneSurrogate)
    }

    public static func parse(_ text: String) throws -> JSONValue { try parse(Array(text.utf8)).value }
    public static func parse(data: Data) throws -> JSONValue { try parse(Array(data)).value }

    private init(b: [UInt8]) { self.b = b }

    private mutating func skipWS() {
        while i < b.count, b[i] == 0x20 || b[i] == 0x0A || b[i] == 0x0D || b[i] == 0x09 { i += 1 }
    }

    private mutating func value() throws -> JSONValue {
        guard i < b.count else { throw JSONError("unexpected end") }
        depth += 1
        defer { depth -= 1 }
        if depth > 200 { throw JSONError("nested too deeply") }
        switch b[i] {
        case UInt8(ascii: "{"):
            i += 1
            var out: [JSONMember] = []
            skipWS()
            if i < b.count, b[i] == UInt8(ascii: "}") { i += 1; return .object(out) }
            while true {
                skipWS()
                guard i < b.count, b[i] == UInt8(ascii: "\"") else { throw JSONError("expected a key at \(i)") }
                let k = try string()
                skipWS()
                guard i < b.count, b[i] == UInt8(ascii: ":") else { throw JSONError("expected : at \(i)") }
                i += 1
                skipWS()
                let v = try value()
                // JavaScript keeps the last of two equal keys, in the position of the first.
                if let at = out.firstIndex(where: { $0.key == k }) { out[at].value = v } else { out.append(JSONMember(key: k, value: v)) }
                skipWS()
                guard i < b.count else { throw JSONError("unexpected end") }
                if b[i] == UInt8(ascii: ",") { i += 1; continue }
                if b[i] == UInt8(ascii: "}") { i += 1; return .object(out) }
                throw JSONError("expected , or } at \(i)")
            }
        case UInt8(ascii: "["):
            i += 1
            var out: [JSONValue] = []
            skipWS()
            if i < b.count, b[i] == UInt8(ascii: "]") { i += 1; return .array(out) }
            while true {
                skipWS()
                out.append(try value())
                skipWS()
                guard i < b.count else { throw JSONError("unexpected end") }
                if b[i] == UInt8(ascii: ",") { i += 1; continue }
                if b[i] == UInt8(ascii: "]") { i += 1; return .array(out) }
                throw JSONError("expected , or ] at \(i)")
            }
        case UInt8(ascii: "\""):
            return .string(try string())
        case UInt8(ascii: "t"): try lit("true"); return .bool(true)
        case UInt8(ascii: "f"): try lit("false"); return .bool(false)
        case UInt8(ascii: "n"): try lit("null"); return .null
        default:
            return .number(try number())
        }
    }

    private mutating func lit(_ s: String) throws {
        let u = Array(s.utf8)
        guard i + u.count <= b.count, Array(b[i..<i + u.count]) == u else { throw JSONError("bad literal at \(i)") }
        i += u.count
    }

    private mutating func number() throws -> Double {
        let start = i
        if i < b.count, b[i] == UInt8(ascii: "-") { i += 1 }
        while i < b.count, (b[i] >= 0x30 && b[i] <= 0x39) || b[i] == UInt8(ascii: ".") || b[i] == UInt8(ascii: "e") || b[i] == UInt8(ascii: "E") || b[i] == UInt8(ascii: "+") || b[i] == UInt8(ascii: "-") { i += 1 }
        guard let s = String(bytes: b[start..<i], encoding: .utf8), let d = Double(s), start < i else { throw JSONError("bad number at \(start)") }
        return d
    }

    private mutating func hex4() throws -> UInt16 {
        guard i + 4 <= b.count else { throw JSONError("bad \\u escape") }
        var v: UInt16 = 0
        for _ in 0..<4 {
            let c = b[i]
            let d: UInt16
            switch c {
            case 0x30...0x39: d = UInt16(c - 0x30)
            case 0x41...0x46: d = UInt16(c - 0x41 + 10)
            case 0x61...0x66: d = UInt16(c - 0x61 + 10)
            default: throw JSONError("bad \\u escape")
            }
            v = v << 4 | d
            i += 1
        }
        return v
    }

    private mutating func string() throws -> String {
        i += 1 // opening quote
        var units: [UInt16] = []
        var run: [UInt8] = []
        func flush(_ run: inout [UInt8], _ units: inout [UInt16]) {
            if !run.isEmpty { units.append(contentsOf: Array(String(decoding: run, as: UTF8.self).utf16)); run.removeAll(keepingCapacity: true) }
        }
        while true {
            guard i < b.count else { throw JSONError("unterminated string") }
            let c = b[i]
            if c == UInt8(ascii: "\"") { i += 1; break }
            if c < 0x20 { throw JSONError("control character in string") }
            if c != UInt8(ascii: "\\") { run.append(c); i += 1; continue }
            flush(&run, &units)
            i += 1
            guard i < b.count else { throw JSONError("unterminated escape") }
            let e = b[i]
            i += 1
            switch e {
            case UInt8(ascii: "\""): units.append(0x22)
            case UInt8(ascii: "\\"): units.append(0x5C)
            case UInt8(ascii: "/"): units.append(0x2F)
            case UInt8(ascii: "b"): units.append(0x08)
            case UInt8(ascii: "f"): units.append(0x0C)
            case UInt8(ascii: "n"): units.append(0x0A)
            case UInt8(ascii: "r"): units.append(0x0D)
            case UInt8(ascii: "t"): units.append(0x09)
            case UInt8(ascii: "u"): units.append(try hex4())
            default: throw JSONError("bad escape")
            }
        }
        flush(&run, &units)
        // Repair lone surrogates (a Swift String cannot hold them) and say so.
        var out: [UInt16] = []
        var k = 0
        while k < units.count {
            let u = units[k]
            if u >= 0xD800 && u <= 0xDBFF, k + 1 < units.count, units[k + 1] >= 0xDC00 && units[k + 1] <= 0xDFFF {
                out.append(u); out.append(units[k + 1]); k += 2
            } else if u >= 0xD800 && u <= 0xDFFF {
                sawLoneSurrogate = true
                out.append(0xFFFD); k += 1
            } else { out.append(u); k += 1 }
        }
        return String(decoding: out, as: UTF16.self)
    }
}

extension JSONValue {
    /// Compact JSON as `JSON.stringify` writes it: members in order, no spaces, integral numbers without a decimal point.
    public func serialized() -> String {
        var out = ""
        write(&out)
        return out
    }

    private func write(_ out: inout String) {
        switch self {
        case .null: out += "null"
        case .bool(let b): out += b ? "true" : "false"
        case .number(let n): out += jsNumberString(n)
        case .string(let s): out += jsonQuote(s)
        case .array(let a):
            out += "["
            for (k, v) in a.enumerated() { if k > 0 { out += "," }; v.write(&out) }
            out += "]"
        case .object(let m):
            out += "{"
            for (k, v) in m.enumerated() { if k > 0 { out += "," }; out += jsonQuote(v.key); out += ":"; v.value.write(&out) }
            out += "}"
        }
    }

    /// A copy with members sorted by key at every level (for comparing two values regardless of order).
    public func canonical() -> JSONValue {
        switch self {
        case .array(let a): return .array(a.map { $0.canonical() })
        case .object(let m): return .object(m.sorted { Array($0.key.utf16).lexicographicallyPrecedes(Array($1.key.utf16)) }.map { JSONMember(key: $0.key, value: $0.value.canonical()) })
        default: return self
        }
    }
}

/// `JSON.stringify(string)` for well-formed text: quotes, backslash, \b \f \n \r \t, other C0 controls as \u00xx.
/// U+2028 and U+2029 are written as they are, as `JSON.stringify` does.
public func jsonQuote(_ s: String) -> String {
    var out = "\""
    for u in s.unicodeScalars {
        switch u.value {
        case 0x22: out += "\\\""
        case 0x5C: out += "\\\\"
        case 0x08: out += "\\b"
        case 0x0C: out += "\\f"
        case 0x0A: out += "\\n"
        case 0x0D: out += "\\r"
        case 0x09: out += "\\t"
        case 0..<0x20: out += "\\u" + String(repeating: "0", count: 4 - String(u.value, radix: 16).count) + String(u.value, radix: 16)
        default: out.unicodeScalars.append(u)
        }
    }
    return out + "\""
}

/// A number as JavaScript's `String(n)` writes the cases that matter here.
public func jsNumberString(_ n: Double) -> String {
    if n.isNaN { return "NaN" }
    if n.isInfinite { return n < 0 ? "-Infinity" : "Infinity" }
    if n == 0 { return "0" }
    if n == n.rounded(), abs(n) < 1e15 { return String(Int64(n)) }
    if n == n.rounded(), abs(n) < 1e21 { return String(format: "%.0f", n) }
    var s = "\(n)"
    if s.hasSuffix(".0") { s.removeLast(2) }
    return s
}
