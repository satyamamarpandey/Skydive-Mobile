import Foundation

/// The writing direction of a run of text, from its strong characters: Arabic, Hebrew and their presentation forms read right to left.
public enum ScriptDirection {
    static func isRTL(_ u: Unicode.Scalar) -> Bool {
        let c = u.value
        return (c >= 0x0590 && c <= 0x08FF) || (c >= 0xFB1D && c <= 0xFDFF) || (c >= 0xFE70 && c <= 0xFEFF) || (c >= 0x10800 && c <= 0x10FFF) || (c >= 0x1E800 && c <= 0x1EFFF)
    }

    /// `.rtl` when more of the letters are right-to-left than left-to-right; `nil` when the text has no letter at all.
    public static func direction(of text: String) -> TextDirection? {
        var rtl = 0, ltr = 0
        for u in text.unicodeScalars where JS.letter.contains(u.value) { if isRTL(u) { rtl += 1 } else { ltr += 1 } }
        if rtl == 0 && ltr == 0 { return nil }
        return rtl > ltr ? .rtl : .ltr
    }

    /// Han, Hiragana, Katakana, Hangul and the full-width marks around them: scripts written without spaces between words.
    static func isCJK(_ u: Unicode.Scalar) -> Bool {
        let c = u.value
        return JS.han.contains(c) || JS.hiragana.contains(c) || JS.katakana.contains(c) || JS.hangul.contains(c) || c == 0x30FC || c == 0x3005 || c == 0x3006 || (c >= 0x3000 && c <= 0x303F) || (c >= 0xFF00 && c <= 0xFFEF)
    }
}
