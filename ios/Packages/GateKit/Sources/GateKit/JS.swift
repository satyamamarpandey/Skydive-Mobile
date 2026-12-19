import Foundation
import GuideCore

// Small JavaScript-semantics helpers. GuideCore keeps its own internal; these are the ones GateKit needs.

enum JS {
    static let space = UnicodeClasses.set("JS_s")
    static let letter = UnicodeClasses.set("L")
    static let mark = UnicodeClasses.set("M")
    static let number = UnicodeClasses.set("N")
    static let decimalDigit = UnicodeClasses.set("Nd")
    static let format = UnicodeClasses.set("Cf")
    static let latin = UnicodeClasses.set("Script_Latin")
    static let greek = UnicodeClasses.set("Script_Greek")
    static let cyrillic = UnicodeClasses.set("Script_Cyrillic")
    static let han = UnicodeClasses.set("Script_Han")
    static let hiragana = UnicodeClasses.set("Script_Hiragana")
    static let katakana = UnicodeClasses.set("Script_Katakana")
    static let hangul = UnicodeClasses.set("Script_Hangul")

    static func isSpace(_ u: Unicode.Scalar) -> Bool { space.contains(u.value) }
    static func isLetterMarkNumber(_ u: Unicode.Scalar) -> Bool { letter.contains(u.value) || mark.contains(u.value) || number.contains(u.value) }
    static func isLetterNumber(_ u: Unicode.Scalar) -> Bool { letter.contains(u.value) || number.contains(u.value) }

    static func string(_ s: ArraySlice<Unicode.Scalar>) -> String {
        var v = String.UnicodeScalarView()
        v.append(contentsOf: s)
        return String(v)
    }
    static func string(_ s: [Unicode.Scalar]) -> String { string(s[...]) }

    /// `String.prototype.trim`.
    static func trim(_ s: String) -> String {
        let sc = Array(s.unicodeScalars)
        var a = 0
        var b = sc.count
        while a < b, isSpace(sc[a]) { a += 1 }
        while b > a, isSpace(sc[b - 1]) { b -= 1 }
        return string(sc[a..<b])
    }

    static func trim(_ s: [Unicode.Scalar]) -> [Unicode.Scalar] {
        var a = 0
        var b = s.count
        while a < b, isSpace(s[a]) { a += 1 }
        while b > a, isSpace(s[b - 1]) { b -= 1 }
        return Array(s[a..<b])
    }

    /// `String.prototype.toLowerCase()`: full, locale-free case mapping, with the Final_Sigma rule JavaScript applies.
    static func lowercase(_ s: String) -> String {
        guard s.unicodeScalars.contains(where: { $0.value == 0x03A3 }) else { return s.lowercased() }
        let sc = Array(s.unicodeScalars)
        var out = String.UnicodeScalarView()
        for (i, u) in sc.enumerated() {
            if u.value == 0x03A3 {
                var before = false
                var j = i - 1
                while j >= 0 {
                    let p = sc[j].properties
                    if p.isCaseIgnorable { j -= 1; continue }
                    before = p.isCased
                    break
                }
                var after = false
                var k = i + 1
                while k < sc.count {
                    let p = sc[k].properties
                    if p.isCaseIgnorable { k += 1; continue }
                    after = p.isCased
                    break
                }
                out.append(before && !after ? "\u{03C2}" : "\u{03C3}")
            } else {
                out.append(contentsOf: String(u).lowercased().unicodeScalars)
            }
        }
        return String(out)
    }

    /// Scalar-exact equality: Swift's `==` treats canonically equivalent strings as equal; JavaScript does not.
    static func same(_ a: String, _ b: String) -> Bool { a.utf8.elementsEqual(b.utf8) }

    /// `Math.round`: halves go toward positive infinity.
    static func round(_ x: Double) -> Double {
        if x.isNaN || x.isInfinite { return x }
        let f = x.rounded(.down)
        return x - f >= 0.5 ? f + 1 : f
    }

    /// `String(n)` for the numbers the gate prints (coordinates, milliseconds).
    static func num(_ n: Double?) -> String { n.map { jsNumberString($0) } ?? "undefined" }
}

extension String {
    var scalars: [Unicode.Scalar] { Array(unicodeScalars) }
}
