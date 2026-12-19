import Foundation

/// A folded phrase as parts split at white-space runs; a space in a phrase matches a run of white space
/// (`escapeRe` of js/safety.js). Matching is by hand: no regular expression.
struct Phrase: Sendable {
    let parts: [[Unicode.Scalar]]

    init?(_ w: String) {
        var parts: [[Unicode.Scalar]] = []
        var cur: [Unicode.Scalar] = []
        let sc = Array(w.unicodeScalars)
        var i = 0
        while i < sc.count {
            if JS.isSpace(sc[i]) {
                if cur.isEmpty { return nil } // starts with white space
                parts.append(cur); cur = []
                while i < sc.count, JS.isSpace(sc[i]) { i += 1 }
                if i >= sc.count { return nil } // ends with white space
            } else { cur.append(sc[i]); i += 1 }
        }
        if cur.isEmpty { return nil }
        parts.append(cur)
        self.parts = parts
    }

    var first: Unicode.Scalar { parts[0][0] }

    /// The end index when the phrase matches at `at`, else -1.
    func matchEnd(_ s: [Unicode.Scalar], at: Int) -> Int {
        var i = at
        for (n, part) in parts.enumerated() {
            if n > 0 {
                let start = i
                while i < s.count, JS.isSpace(s[i]) { i += 1 }
                if i == start { return -1 }
            }
            if i + part.count > s.count { return -1 }
            for (k, u) in part.enumerated() where s[i + k] != u { return -1 }
            i += part.count
        }
        return i
    }
}

/// `(?<![\p{L}\p{M}\p{N}])` and `(?![\p{L}\p{M}\p{N}])` at an index of a scalar array.
enum Boundary {
    static func leftOK(_ s: [Unicode.Scalar], _ i: Int) -> Bool { i == 0 || !JS.isLetterMarkNumber(s[i - 1]) }
    static func rightOK(_ s: [Unicode.Scalar], _ end: Int) -> Bool { end >= s.count || !JS.isLetterMarkNumber(s[end]) }
}

/// A set of phrases looked up by their first scalar, matched with letter boundaries (or loosely, as substrings).
struct PhraseIndex: Sendable {
    private let byFirst: [UInt32: [Phrase]]
    private let loose: [Phrase]
    private let fragments: [FragmentMatcher]
    let isEmpty: Bool

    init(bounded: [Phrase], loose: [Phrase] = [], fragments: [FragmentMatcher] = []) {
        var m: [UInt32: [Phrase]] = [:]
        for p in bounded { m[p.first.value, default: []].append(p) }
        byFirst = m
        self.loose = loose
        self.fragments = fragments
        isEmpty = bounded.isEmpty && loose.isEmpty && fragments.isEmpty
    }

    /// True when `form` holds a phrase with a letter boundary on both sides, or a loose phrase anywhere.
    func matches(_ form: [Unicode.Scalar]) -> Bool { firstMatch(form) != nil }

    /// The first phrase that matches, as text (for a reason), or nil.
    func firstMatch(_ form: [Unicode.Scalar]) -> String? {
        var i = 0
        while i < form.count {
            if Boundary.leftOK(form, i) {
                if let list = byFirst[form[i].value] {
                    for p in list {
                        let end = p.matchEnd(form, at: i)
                        if end >= 0, Boundary.rightOK(form, end) { return JS.string(form[i..<end]) }
                    }
                }
                for f in fragments {
                    for end in f.matchEnds(form, at: i) where Boundary.rightOK(form, end) { return JS.string(form[i..<end]) }
                }
            }
            i += 1
        }
        for p in loose {
            var from = 0
            while from < form.count {
                guard let at = Self.find(p.parts[0], in: form, from: from) else { break }
                let end = p.matchEnd(form, at: at)
                if end >= 0 { return JS.string(form[at..<end]) }
                from = at + 1
            }
        }
        return nil
    }

    private static func find(_ needle: [Unicode.Scalar], in hay: [Unicode.Scalar], from: Int) -> Int? {
        guard !needle.isEmpty, hay.count >= needle.count else { return nil }
        var i = from
        let last = hay.count - needle.count
        while i <= last {
            if hay[i] == needle[0] {
                var ok = true
                var k = 1
                while k < needle.count { if hay[i + k] != needle[k] { ok = false; break }; k += 1 }
                if ok { return i }
            }
            i += 1
        }
        return nil
    }
}
