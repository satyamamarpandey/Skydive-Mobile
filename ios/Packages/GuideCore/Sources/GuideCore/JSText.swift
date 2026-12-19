import Foundation

/// The code-point classes JavaScript's text code uses, from `unicode-sets.json` (computed by Node, Unicode 17).
/// Swift's own property tables are never used for them (docs/NATIVE-APPS-SPEC.md 2.3 rule 1).
public struct RangeSet: Sendable {
    let lo: [UInt32]
    let hi: [UInt32]

    init(_ pairs: [[UInt32]]) {
        lo = pairs.map { $0[0] }
        hi = pairs.map { $0[1] }
    }

    /// Binary search over the sorted, disjoint ranges.
    public func contains(_ cp: UInt32) -> Bool {
        var a = 0
        var b = lo.count - 1
        while a <= b {
            let m = (a + b) >> 1
            if cp < lo[m] { b = m - 1 } else if cp > hi[m] { a = m + 1 } else { return true }
        }
        return false
    }

    public func contains(_ u: Unicode.Scalar) -> Bool { contains(u.value) }
}

public enum UnicodeClasses {
    /// Letters, marks, format characters, controls and so on, by the names used in `unicode-sets.json`.
    public static func set(_ name: String) -> RangeSet {
        guard let s = all[name] else { preconditionFailure("unicode class \(name) is not in unicode-sets.json") }
        return s
    }

    public static let version: String = {
        (try? Resources.json("unicode-sets.json")["unicode"]?.stringValue) ?? "?"
    }()

    static let all: [String: RangeSet] = {
        guard let classes = (try? Resources.json("unicode-sets.json"))?["classes"]?.members else {
            preconditionFailure("unicode-sets.json is missing from the GuideCore bundle")
        }
        var out: [String: RangeSet] = [:]
        for m in classes {
            let pairs = (m.value.arrayValue ?? []).map { ($0.arrayValue ?? []).map { UInt32($0.numberValue ?? 0) } }
            out[m.key] = RangeSet(pairs)
        }
        return out
    }()

    static let L = set("L")
    static let M = set("M")
    static let Cc = set("Cc")
    static let Cf = set("Cf")
    static let Co = set("Co")
    static let Zl = set("Zl")
    static let Zp = set("Zp")
    static let pictographic = set("Extended_Pictographic")
    /// What `\s` matches in JavaScript (also what `trim()` removes).
    static let jsSpace = set("JS_s")
}

/// Loading of the files in `Resources/` (copied from shared/data by scripts/native/ios-sync-resources.mjs).
public enum Resources {
    public static func data(_ relativePath: String) throws -> [UInt8] {
        let parts = relativePath.split(separator: "/").map(String.init)
        guard let name = parts.last else { throw JSONError("empty resource path") }
        let dir = (["Resources"] + parts.dropLast()).joined(separator: "/")
        let base = (name as NSString).deletingPathExtension
        let ext = (name as NSString).pathExtension
        guard let url = Bundle.module.url(forResource: base, withExtension: ext, subdirectory: dir) else {
            throw JSONError("resource \(relativePath) not found")
        }
        return Array(try Data(contentsOf: url))
    }

    public static func json(_ relativePath: String) throws -> JSONValue {
        try JSONParser.parse(try data(relativePath)).value
    }
}

/// UTF-16 helpers. JavaScript counts and cuts strings in UTF-16 units; the ports must give the same lengths and
/// must never leave half a surrogate pair (a Swift `String` cannot hold one), so a cut that would split a pair
/// is made one unit earlier (docs/NATIVE-APPS-SPEC.md 2.3 rule 4).
public enum UTF16Text {
    public static func length(_ s: String) -> Int { s.utf16.count }

    /// `s.slice(0, n)`, without splitting a surrogate pair.
    public static func prefix(_ s: String, _ n: Int) -> String {
        let u = Array(s.utf16)
        return String(decoding: prefixUnits(u, n), as: UTF16.self)
    }

    static func prefixUnits(_ u: [UInt16], _ n: Int) -> [UInt16] {
        if n >= u.count { return u }
        if n <= 0 { return [] }
        var end = n
        if u[end - 1] >= 0xD800 && u[end - 1] <= 0xDBFF { end -= 1 } // the cut falls between the halves of a pair
        return Array(u[0..<end])
    }

    /// The scalar values of a string's UTF-16 form, for code that steps by code point like a `u`-flag regex.
    static func scalars(_ s: String) -> [Unicode.Scalar] { Array(s.unicodeScalars) }
}

/// `String.prototype.trim` (white space and line terminators per ECMAScript).
func jsTrim(_ s: String) -> String {
    let sc = Array(s.unicodeScalars)
    var a = 0
    var b = sc.count
    while a < b, UnicodeClasses.jsSpace.contains(sc[a]) { a += 1 }
    while b > a, UnicodeClasses.jsSpace.contains(sc[b - 1]) { b -= 1 }
    var out = String.UnicodeScalarView()
    out.append(contentsOf: sc[a..<b])
    return String(out)
}

func isJSSpace(_ u: Unicode.Scalar) -> Bool { UnicodeClasses.jsSpace.contains(u) }
func isASCIIDigit(_ u: Unicode.Scalar) -> Bool { u.value >= 0x30 && u.value <= 0x39 }
func isASCIILetter(_ u: Unicode.Scalar) -> Bool { (u.value >= 0x41 && u.value <= 0x5A) || (u.value >= 0x61 && u.value <= 0x7A) }
func isLineTerminator(_ u: Unicode.Scalar) -> Bool { u.value == 0x0A || u.value == 0x0D || u.value == 0x2028 || u.value == 0x2029 }

func scalarString(_ sc: ArraySlice<Unicode.Scalar>) -> String {
    var v = String.UnicodeScalarView()
    v.append(contentsOf: sc)
    return String(v)
}
func scalarString(_ sc: [Unicode.Scalar]) -> String { scalarString(sc[...]) }

/// Scalar-exact equality (Swift's `==` treats canonically equivalent strings as equal; JavaScript does not).
func exactlyEqual(_ a: String, _ b: String) -> Bool { a.utf8.elementsEqual(b.utf8) }
