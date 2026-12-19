import Foundation

/// Sentence boundaries by the rules of Unicode UAX #29 (SB3 to SB11), the rules `Intl.Segmenter` uses for
/// `granularity: "sentence"`. Foundation's sentence enumeration is not available on every platform, so the rules are
/// written out here and use only `Unicode.Scalar.Properties` from the standard library.
enum SentenceBreaker {
    private enum SB { case cr, lf, sep, extend, format, sp, lower, upper, oletter, numeric, aterm, sterm, close, scontinue, other }

    private static let sContinue: Set<UInt32> = [0x2C, 0x2D, 0x3A, 0x3B, 0x55D, 0x60C, 0x60D, 0x7F8, 0x1802, 0x1808, 0x2013, 0x2014, 0xFE10, 0xFE11, 0xFE13,
                                                 0xFE31, 0xFE32, 0xFE50, 0xFE51, 0xFE55, 0xFE58, 0xFE63, 0xFF0C, 0xFF0D, 0xFF1A, 0xFF1B, 0xFF64]
    private static let aTerm: Set<UInt32> = [0x2E, 0x2024, 0xFE52, 0xFF0E]

    private static func property(_ u: Unicode.Scalar) -> SB {
        let v = u.value
        if v == 0x0D { return .cr }
        if v == 0x0A { return .lf }
        if v == 0x85 || v == 0x2028 || v == 0x2029 { return .sep }
        let p = u.properties
        if v == 0x200D || p.isGraphemeExtend || p.isEmojiModifier { return .extend }
        switch p.generalCategory {
        case .spacingMark, .nonspacingMark, .enclosingMark: return .extend
        case .format: return v == 0x200C ? .extend : .format
        default: break
        }
        if p.isWhitespace { return .sp }
        if aTerm.contains(v) { return .aterm }
        if sContinue.contains(v) { return .scontinue }
        if p.isSentenceTerminal { return .sterm }
        if p.isLowercase { return .lower }
        if p.isUppercase || p.generalCategory == .titlecaseLetter { return .upper }
        if p.generalCategory == .decimalNumber { return .numeric }
        if p.isAlphabetic { return .oletter }
        switch p.generalCategory {
        case .openPunctuation, .closePunctuation, .initialPunctuation, .finalPunctuation: return .close
        default: break
        }
        if p.isQuotationMark { return .close }
        return .other
    }

    /// The sentences of `text`, each including its trailing white space (as `Intl.Segmenter` gives them).
    static func sentences(_ text: String) -> [String] {
        let scalars = Array(text.unicodeScalars)
        let n = scalars.count
        if n == 0 { return [] }
        // SB5: Extend and Format characters take the property of the character before them (unless it is a paragraph separator).
        var kind = scalars.map(property)
        if n > 1 {
            for i in 1..<n where kind[i] == .extend || kind[i] == .format {
                if ![SB.sep, .cr, .lf].contains(kind[i - 1]) { kind[i] = kind[i - 1] }
            }
        }
        func isParaSep(_ k: SB) -> Bool { k == .sep || k == .cr || k == .lf }
        func isSATerm(_ k: SB) -> Bool { k == .sterm || k == .aterm }

        var cuts: [Int] = [] // a boundary before scalar index i
        var i = 0
        while i < n {
            // find the end of this sentence starting at some position: scan for a break opportunity after index i
            let k = kind[i]
            if isParaSep(k) {
                // SB3: CR x LF; SB4: break after ParaSep
                if k == .cr, i + 1 < n, kind[i + 1] == .lf { i += 1 }
                // attach following Extend/Format characters (they carry the previous property, so they are part of this index run)
                var j = i + 1
                while j < n, scalarsAreAttached(scalars[j]) { j += 1 }
                if j < n { cuts.append(j) }
                i = j
                continue
            }
            if isSATerm(k) {
                // SATerm Close* Sp* ParaSep?
                var j = i + 1
                // skip attached marks
                while j < n, scalarsAreAttached(scalars[j]) { j += 1 }
                let atermHere = k == .aterm
                // SB6: ATerm x Numeric
                if atermHere, j < n, kind[j] == .numeric { i = j; continue }
                // SB7: (Upper|Lower) ATerm x Upper
                if atermHere, i > 0, j < n, kind[j] == .upper, kind[i - 1] == .upper || kind[i - 1] == .lower { i = j; continue }
                var c = j
                while c < n, kind[c] == .close { c += 1 }
                var s = c
                while s < n, kind[s] == .sp { s += 1 }
                // SB8: ATerm Close* Sp* x (not (OLetter|Upper|Lower|ParaSep|SATerm))* Lower
                if atermHere {
                    var t = s
                    while t < n, !(kind[t] == .oletter || kind[t] == .upper || kind[t] == .lower || isParaSep(kind[t]) || isSATerm(kind[t])) { t += 1 }
                    if t < n, kind[t] == .lower { i = s; continue }
                }
                // SB8a: SATerm Close* Sp* x (SContinue | SATerm)
                if s < n, kind[s] == .scontinue || isSATerm(kind[s]) { i = s; continue }
                // SB9: SATerm Close* x (Close | Sp | ParaSep) -- the Close/Sp/ParaSep belong to this sentence
                // SB10: SATerm Close* Sp* x (Sp | ParaSep)
                // SB11: SATerm Close* Sp* ParaSep? break
                var end = s
                if end < n, isParaSep(kind[end]) {
                    if kind[end] == .cr, end + 1 < n, kind[end + 1] == .lf { end += 1 }
                    end += 1
                    while end < n, scalarsAreAttached(scalars[end]) { end += 1 }
                }
                if end < n { cuts.append(end) }
                i = max(end, j)
                continue
            }
            i += 1
        }
        var out: [String] = []
        var from = 0
        for c in cuts where c > from { out.append(scalarString(scalars[from..<c])); from = c }
        if from < n { out.append(scalarString(scalars[from..<n])) }
        return out
    }

    private static func scalarsAreAttached(_ u: Unicode.Scalar) -> Bool {
        let k = property(u)
        return k == .extend || k == .format
    }
}
