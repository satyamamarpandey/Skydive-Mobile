import Foundation
import GuideCore

/// The match forms of js/textnorm.js (phase I10): `fold`, `skeleton`, `collapseSpaced`, `squeezeCjk`, `matchForms` and
/// `mixedScript`. `displayText` and `showBidi` are GuideCore's (re-exported here so one namespace holds all eight).
/// No regular expression and no platform Unicode property is used: classes come from `unicode-sets.json` (Node, Unicode 17),
/// case mapping is locale-free, and every scan steps by code point like a `u`-flag JavaScript regex.
public enum MatchText {
    public static func displayText(_ s: String?) -> String { TextNorm.displayText(s) }
    public static func showBidi(_ s: String?) -> String { TextNorm.showBidi(s) }

    private static let signs: Set<UInt32> = [0x30, 0x31, 0x33, 0x34, 0x35, 0x37, 0x40, 0x24] // 0 1 3 4 5 7 @ $

    private static let arabicMap: [UInt32: UInt32] = [
        0x0623: 0x0627, 0x0625: 0x0627, 0x0622: 0x0627, 0x0671: 0x0627, 0x0649: 0x064A, 0x06CC: 0x064A, 0x0629: 0x0647,
        0x06C1: 0x0647, 0x06BE: 0x0647, 0x06D5: 0x0647, 0x06C3: 0x0647, 0x06A9: 0x0643,
    ]

    private static func isArabicMark(_ c: UInt32) -> Bool {
        (c >= 0x0610 && c <= 0x061A) || c == 0x0640 || (c >= 0x064B && c <= 0x065F) || c == 0x0670 || (c >= 0x06D6 && c <= 0x06DC)
            || (c >= 0x06DF && c <= 0x06E4) || c == 0x06E7 || c == 0x06E8 || (c >= 0x06EA && c <= 0x06ED) || (c >= 0x08D3 && c <= 0x08E1) || (c >= 0x08E3 && c <= 0x08FF)
    }

    private static func isDevanagariMark(_ c: UInt32) -> Bool { c == 0x093C || (c >= 0x0951 && c <= 0x0954) }

    private static func isCasedScript(_ c: UInt32) -> Bool { JS.latin.contains(c) || JS.greek.contains(c) || JS.cyrillic.contains(c) }

    /// Match form A: case, accents and Arabic marks removed.
    public static func fold(_ s: String?) -> String {
        var t = JS.lowercase(TextNorm.displayText(s))
        if t.unicodeScalars.contains(where: { $0.value == 0xDF || $0.value == 0x131 || $0.value == 0x17F }) {
            var v = String.UnicodeScalarView()
            for u in t.unicodeScalars {
                switch u.value {
                case 0xDF: v.append("s"); v.append("s")
                case 0x131: v.append("i")
                case 0x17F: v.append("s")
                default: v.append(u)
                }
            }
            t = String(v)
        }
        let nfd = t.decomposedStringWithCanonicalMapping
        // Remove combining marks that follow a Latin, Greek or Cyrillic letter. Other scripts keep theirs.
        var kept: [Unicode.Scalar] = []
        var lastBase = false
        for u in nfd.unicodeScalars {
            if JS.mark.contains(u.value) {
                if lastBase { continue }
                kept.append(u)
                continue
            }
            lastBase = isCasedScript(u.value) || signs.contains(u.value) // a mark on a look-alike digit hides nothing either
            kept.append(u)
        }
        var out = String.UnicodeScalarView()
        for u in kept {
            let c = u.value
            if isArabicMark(c) || isDevanagariMark(c) { continue }
            if let m = arabicMap[c] { out.append(Unicode.Scalar(m)!) } else if c == 0x0901 { out.append("\u{0902}") } else { out.append(u) }
        }
        return String(out).precomposedStringWithCanonicalMapping
    }

    /// The look-alike table of confusables.json: source scalar to its ASCII letter(s), and the first Cyrillic source for a target.
    private static let confusables: (toAscii: [UInt32: String], toCyrillic: [String: UInt32]) = {
        var toAscii: [UInt32: String] = [:]
        var toCyr: [String: UInt32] = [:]
        let pairs = (try? Resources.json("confusables.json"))?["pairs"]?.arrayValue ?? []
        for p in pairs {
            guard let a = p.arrayValue, a.count == 2, let k = a[0].stringValue?.unicodeScalars.first, let v = a[1].stringValue else { continue }
            toAscii[k.value] = v
            if JS.cyrillic.contains(k.value), toCyr[v] == nil { toCyr[v] = k.value }
        }
        precondition(!toAscii.isEmpty, "confusables.json is missing from the GuideCore bundle")
        return (toAscii, toCyr)
    }()

    public static var confusableCount: Int { confusables.toAscii.count }

    private static func splitOnSpace(_ s: [Unicode.Scalar]) -> [[Unicode.Scalar]] {
        var out: [[Unicode.Scalar]] = [[]]
        for u in s { if u == " " { out.append([]) } else { out[out.count - 1].append(u) } }
        return out
    }

    private static func joinWithSpace(_ parts: [[Unicode.Scalar]]) -> [Unicode.Scalar] {
        var out: [Unicode.Scalar] = []
        for (i, p) in parts.enumerated() { if i > 0 { out.append(" ") }; out.append(contentsOf: p) }
        return out
    }

    /// Match form B: look-alikes mapped to ASCII. Digits and signs only inside a token that has a letter.
    public static func skeleton(_ s: String?) -> String {
        let parts = splitOnSpace(Array(fold(s).unicodeScalars)).map { tok -> [Unicode.Scalar] in
            let hasLetter = tok.contains { JS.letter.contains($0.value) }
            var o: [Unicode.Scalar] = []
            for u in tok {
                if signs.contains(u.value) && !hasLetter { o.append(u) } else if let m = confusables.toAscii[u.value] { o.append(contentsOf: m.unicodeScalars) } else { o.append(u) }
            }
            return o
        }
        return JS.string(joinWithSpace(parts))
    }

    private static func isCollapseSeparator(_ u: Unicode.Scalar) -> Bool {
        switch u.value {
        case 0x2E, 0x2D, 0x5F, 0xB7, 0x2022, 0x2A, 0x7C, 0x2F: return true
        default: return JS.isSpace(u)
        }
    }

    /// Joins letters spread out with separators ("s.e.n.d" is "send"). Two-letter runs such as "U.S." are left alone.
    public static func collapseSpaced(_ s: String?) -> String {
        let cps = Array((s ?? "").unicodeScalars)
        var out: [Unicode.Scalar] = []
        out.reserveCapacity(cps.count)
        var i = 0
        while i < cps.count {
            if JS.letter.contains(cps[i].value), i == 0 || !JS.isLetterNumber(cps[i - 1]) {
                // (?:L SEP){2,} L, greedy, then the look-ahead; fewer pairs when the last letter is followed by a letter or number.
                var pairs = 0
                while i + 2 * pairs + 1 < cps.count, JS.letter.contains(cps[i + 2 * pairs].value), isCollapseSeparator(cps[i + 2 * pairs + 1]) { pairs += 1 }
                var matched = -1
                var n = pairs
                while n >= 2 {
                    let last = i + 2 * n
                    if last < cps.count, JS.letter.contains(cps[last].value), last + 1 >= cps.count || !JS.isLetterNumber(cps[last + 1]) { matched = n; break }
                    n -= 1
                }
                if matched >= 2 {
                    for k in 0...matched { out.append(cps[i + 2 * k]) }
                    i += 2 * matched + 1
                    continue
                }
            }
            out.append(cps[i])
            i += 1
        }
        return JS.string(out)
    }

    private static func isCjk(_ u: Unicode.Scalar) -> Bool {
        let c = u.value
        return JS.han.contains(c) || JS.hiragana.contains(c) || JS.katakana.contains(c) || JS.hangul.contains(c) || c == 0x30FC || c == 0x3005 || c == 0x3006
    }

    /// Removes spaces between CJK characters ("发 送" is "发送").
    public static func squeezeCjk(_ s: String?) -> String {
        let cps = Array((s ?? "").unicodeScalars)
        var out: [Unicode.Scalar] = []
        var i = 0
        while i < cps.count {
            if JS.isSpace(cps[i]) {
                var j = i
                while j < cps.count, JS.isSpace(cps[j]) { j += 1 }
                let drop = i > 0 && isCjk(cps[i - 1]) && j < cps.count && isCjk(cps[j])
                if !drop { out.append(contentsOf: cps[i..<j]) }
                i = j
            } else {
                out.append(cps[i])
                i += 1
            }
        }
        return JS.string(out)
    }

    /// The other direction: Latin look-alikes inside a word that has Cyrillic letters.
    private static func cyrillicForm(_ folded: String) -> String {
        let parts = splitOnSpace(Array(folded.unicodeScalars)).map { tok -> [Unicode.Scalar] in
            guard tok.contains(where: { JS.cyrillic.contains($0.value) }) else { return tok }
            return tok.map { u in confusables.toCyrillic[String(u)].flatMap { Unicode.Scalar($0) } ?? u }
        }
        return JS.string(joinWithSpace(parts))
    }

    /// Every form a name is tested in (deduplicated, in this order).
    public static func matchForms(_ s: String?) -> [String] {
        let a = fold(s)
        let b = skeleton(s)
        var out: [String] = []
        for f in [a, b, collapseSpaced(a), collapseSpaced(b), cyrillicForm(a), squeezeCjk(a)] where !out.contains(where: { JS.same($0, f) }) { out.append(f) }
        return out
    }

    /// True if any word mixes letters of at least two of Latin, Cyrillic and Greek.
    public static func mixedScript(_ s: String?) -> Bool {
        var latin = false, cyr = false, grk = false, inRun = false
        func mixed() -> Bool { (latin ? 1 : 0) + (cyr ? 1 : 0) + (grk ? 1 : 0) >= 2 }
        for u in TextNorm.displayText(s).unicodeScalars {
            if JS.letter.contains(u.value) {
                inRun = true
                if JS.latin.contains(u.value) { latin = true }
                if JS.cyrillic.contains(u.value) { cyr = true }
                if JS.greek.contains(u.value) { grk = true }
            } else if inRun {
                if mixed() { return true }
                inRun = false; latin = false; cyr = false; grk = false
            }
        }
        return inRun && mixed()
    }
}
