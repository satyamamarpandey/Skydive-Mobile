import Foundation
import GuideCore

public let repeatWindowMs: Double = 15_000
private let notch: Int64 = 120
private let pageFraction = 0.85
private let earlyKinds: Set<String> = ["scroll", "page", "again", "clear"]

/// The pixel size of the screen the scroll commands are centred on.
public struct ScreenSize: Equatable, Sendable {
    public var width: Double
    public var height: Double
    public init(width: Double = 360, height: Double = 640) { self.width = width; self.height = height }
}

/// A scroll the matcher produced, for "again" (`lastScroll`).
public struct LastScroll: Equatable, Sendable {
    public var dy: Int64
    public var at: Double
}

/// Any decimal digit to its ASCII digit (Arabic-Indic, Devanagari, full-width ...).
public func asciiDigits(_ s: String) -> String {
    var out = String.UnicodeScalarView()
    for u in s.unicodeScalars {
        if JS.decimalDigit.contains(u.value) {
            var z = u.value
            while z > 0, JS.decimalDigit.contains(z - 1) { z -= 1 }
            out.append(Unicode.Scalar(0x30 + (u.value - z) % 10)!)
        } else { out.append(u) }
    }
    return String(out)
}

/// `[speech language, UI language, 'en']` without repeats: the order grammars are tried in.
public func grammarOrder(_ langs: [String]?) -> [String] {
    var out: [String] = []
    for l in (langs ?? []) + ["en"] {
        let k = String(JS.lowercase(l).split(separator: "-", omittingEmptySubsequences: false).first ?? "")
        if !k.isEmpty && !out.contains(k) { out.append(k) }
    }
    return out
}

private struct Tok { let text: [Unicode.Scalar]; let index: Int }
private typealias Scalars = [Unicode.Scalar]

private func tokenize(_ s: Scalars) -> [Tok] {
    var out: [Tok] = []
    var i = 0
    while i < s.count {
        if JS.isSpace(s[i]) { i += 1; continue }
        var j = i
        while j < s.count, !JS.isSpace(s[j]) { j += 1 }
        out.append(Tok(text: Array(s[i..<j]), index: i))
        i = j
    }
    return out
}

private func phraseWords(_ p: String) -> [String] { p.split(separator: " ", omittingEmptySubsequences: false).map(String.init) }

/// Longest phrase at token `i` from a set of phrases, in tokens (0 when none).
private func startsWithPhrase(_ tokens: [String], _ i: Int, _ phrases: [String]) -> Int {
    var best = 0
    for ph in phrases {
        let w = phraseWords(ph)
        if w.count > best, i + w.count <= tokens.count, w.indices.allSatisfy({ JS.same(tokens[i + $0], w[$0]) }) { best = w.count }
    }
    return best
}

/// Length in tokens of the longest phrase that ends the token list, or 0.
private func startsWithSuffix(_ tokens: [String], _ phrases: [String]) -> Int {
    var best = 0
    for ph in phrases {
        let w = phraseWords(ph)
        if w.count > best, w.count <= tokens.count, w.indices.allSatisfy({ JS.same(tokens[tokens.count - w.count + $0], w[$0]) }) { best = w.count }
    }
    return best
}

/// `/^[\p{L}\p{M}\p{N} .'&+-]{1,40}$/u` (`extra` lists the ASCII characters besides letters, marks and numbers) and its 30-character sibling.
private func nameOK(_ s: Scalars, extra: String, max: Int) -> Bool {
    if s.isEmpty || s.count > max { return false }
    let e = Set(extra.unicodeScalars)
    return s.allSatisfy { JS.isLetterMarkNumber($0) || e.contains($0) }
}

private func isOpenQuote(_ u: UInt16) -> Bool { u == 0x22 || u == 0x27 || u == 0xAB || u == 0x201C }
private func isCloseQuote(_ u: UInt16) -> Bool { u == 0x22 || u == 0x27 || u == 0xBB || u == 0x201D }
private func isOpenQuoteCompact(_ u: UInt16) -> Bool { isOpenQuote(u) || u == 0x300C || u == 0x300E }
private func isCloseQuoteCompact(_ u: UInt16) -> Bool { isCloseQuote(u) || u == 0x300D || u == 0x300F }

/// `s.replace(/^["'«“]|["'»”]$/g, '')`: one opening and one closing quote mark go.
private func stripQuotes(_ s: Scalars, compact: Bool = false) -> Scalars {
    func open(_ u: Unicode.Scalar) -> Bool { u.value < 0x10000 && (compact ? isOpenQuoteCompact(UInt16(u.value)) : isOpenQuote(UInt16(u.value))) }
    func close(_ u: Unicode.Scalar) -> Bool { u.value < 0x10000 && (compact ? isCloseQuoteCompact(UInt16(u.value)) : isCloseQuote(UInt16(u.value))) }
    var a = 0, b = s.count
    if b > 0, open(s[0]) { a = 1 }
    if b > a, close(s[b - 1]) { b -= 1 }
    return Array(s[a..<b])
}

private let taskyPunct: Set<UInt32> = [0x2C, 0x3B, 0x3A, 0x21, 0x3F, 0x60C, 0x61B, 0x3001, 0xFF0C, 0xFF1B, 0xFF1A]
private let trailingSet: Set<UInt32> = [0x2E, 0x21, 0x3F, 0x964, 0x6D4, 0x3002, 0x61F, 0xFF01, 0xFF1F]

private struct ScrollRead { let page: Bool; let sign: Int64; let notches: Int64 }

/// Instant commands: a small grammar matched before any model call (`InstantMatcher` of js/instant.js). A match is ordinary command
/// lines that go through the same gate and mode as model output. `now` is the clock for "again" (pinned in tests).
public final class InstantMatcher {
    public internal(set) var lastScroll: LastScroll?
    private let now: () -> Double

    public init(now: @escaping () -> Double = { Date().timeIntervalSince1970 * 1000 }) { self.now = now }

    /// Puts the memory of the last scroll back. A driver that matched a streamed clause which then did not run (the gate said confirm, so it
    /// waits for the end of the sentence) calls it, so that "again" never repeats a scroll that did not happen.
    public func restore(lastScroll previous: LastScroll?) { lastScroll = previous }

    /// Returns command text (one command per line) or nil. `langs`: language tags, most specific first.
    public func match(_ phrase: String?, screen: ScreenSize = ScreenSize(), langs: [String]? = nil) -> String? { run(phrase, screen, langs, false)?.out }

    /// Like `match`, but only for scroll, page, again/more and clear: nothing that opens, types, presses or goes back.
    public func matchEarly(_ phrase: String?, screen: ScreenSize = ScreenSize(), langs: [String]? = nil, peek: Bool = false) -> String? {
        let keep = lastScroll
        let r = run(phrase, screen, langs, true)
        if peek { lastScroll = keep } // a peek must not count as a scroll
        if let r, earlyKinds.contains(r.kind) { return r.out }
        return nil
    }

    /// What `run` found (internal: the clause stream of the real-time voice layer peeks with it, as js/stream.js does).
    struct Match { let kind: String; let out: String }

    func run(_ phrase: String?, _ screen: ScreenSize, _ langs: [String]?, _ earlyOnly: Bool) -> Match? {
        let raw = JS.trim(phrase ?? "")
        if raw.isEmpty { return nil }
        for lang in grammarOrder(langs) {
            guard let g = Grammars.get(lang) else { continue }
            if let r = g.nospace ? matchCompact(g, raw, screen, earlyOnly) : matchWith(g, raw, screen, earlyOnly) { return r }
        }
        return nil
    }

    private func trimTrailing(_ s: Scalars) -> Scalars {
        var b = s.count
        while b > 0, JS.isSpace(s[b - 1]) || trailingSet.contains(s[b - 1].value) { b -= 1 }
        return Array(s[0..<b])
    }

    private func stripSemi(_ w: String) -> String {
        var sc = Array(w.unicodeScalars)
        while let l = sc.last, l == "," || l == ";" || l == ":" { sc.removeLast() }
        return JS.string(sc)
    }

    private func screenCenter(_ screen: ScreenSize) -> (Int64, Int64) { (Int64(JS.round(screen.width / 2)), Int64(JS.round(screen.height / 2))) }

    private func matchWith(_ g: Grammar, _ raw: String, _ screen: ScreenSize, _ earlyOnly: Bool) -> Match? {
        var orig: Scalars = trimTrailing(asciiDigits(raw).unicodeScalars.map { $0.value == 0x2018 || $0.value == 0x2019 || $0.value == 0x2BC ? "'" : $0 })
        orig = JS.trim(orig)
        if orig.isEmpty { return nil }
        var toks = tokenize(orig)
        var folded = toks.map { MatchText.fold(JS.string($0.text)) }
        func strip(front: Bool) {
            while true {
                var n = 0
                let cmp = folded.map(stripSemi)
                if front {
                    n = startsWithPhrase(cmp, 0, g.polite)
                    if n == 0, let c0 = cmp.first, g.politeNamed.contains(where: { JS.same($0, c0) }), folded.count > 2 { n = 2 } // "hey jarvis, ..."
                } else {
                    for ph in g.politeEnd {
                        let w = phraseWords(ph)
                        if w.count > n, w.count < folded.count, w.indices.allSatisfy({ JS.same(folded[folded.count - w.count + $0], w[$0]) }) { n = w.count }
                    }
                }
                if n == 0 || n >= folded.count { return }
                if front { toks = Array(toks.dropFirst(n)); folded = Array(folded.dropFirst(n)) } else { toks = Array(toks.dropLast(n)); folded = Array(folded.dropLast(n)) }
            }
        }
        strip(front: true)
        strip(front: false)
        if toks.isEmpty { return nil }
        let last = toks[toks.count - 1]
        orig = Array(orig[toks[0].index..<(last.index + last.text.count)])
        let base = toks[0].index
        let rel = toks.map { Tok(text: $0.text, index: $0.index - base) }
        let p = folded.joined(separator: " ")
        if p.isEmpty { return nil }
        let (cx, cy) = screenCenter(screen)

        // "type ..." keeps everything after the verb verbatim (from the original phrase), tasky or not.
        if !earlyOnly {
            let n = startsWithPhrase(folded, 0, g.type)
            if n > 0, n < rel.count {
                let restFold = folded.dropFirst(n).joined(separator: " ")
                let task = g.typeTask.contains { ph in JS.same(restFold, ph) || restFold.hasPrefixScalars(ph + " ") }
                if !task { return Match(kind: "type", out: "type \(quote(JS.string(stripQuotes(Array(orig[rel[n].index...])))))\n") }
            }
        }

        // Verb-final languages (Turkish, Bengali, Urdu): the text comes first and the verb last ("merhaba yaz").
        if !earlyOnly && !g.typeFinal.isEmpty {
            let nf = startsWithSuffix(folded, g.typeFinal)
            if nf > 0, nf < folded.count {
                let textToks = Array(folded[0..<(folded.count - nf)])
                let textFold = textToks.joined(separator: " ")
                // A clause word ("ve", "और") or an open-verb inside the text means a task for the model, not plain text to type.
                let task = g.typeTask.contains { ph in JS.same(textFold, ph) || textFold.hasSuffixScalars(" " + ph) } || textToks.contains { g.tasky.contains($0) || g.openFinal.contains($0) }
                let lastTok = rel[folded.count - nf - 1]
                if !task { return Match(kind: "type", out: "type \(quote(JS.string(stripQuotes(Array(orig[0..<(lastTok.index + lastTok.text.count)])))))\n") }
            }
        }

        if g.again.contains(p) || g.more.contains(p) {
            guard let l = lastScroll, now() - l.at <= repeatWindowMs else { return nil }
            let dy = g.more.contains(p) ? Int64(JS.round(Double(l.dy) / 2)) : l.dy
            return Match(kind: "again", out: scroll(cx, cy, dy))
        }

        if !earlyOnly && !g.goto.isEmpty {
            let n = startsWithPhrase(folded, 0, g.goto)
            if n > 0 {
                var i = n
                if i < folded.count, g.articles.contains(folded[i]), folded.count > i + 1 { i += 1 }
                var end = folded.count
                if end - 1 > i, g.appWord.contains(folded[end - 1]) { end -= 1 }
                if end - i == 1, i < rel.count, nameOK(rel[i].text, extra: "'&+-", max: 30), !g.gotoNot.contains(folded[i]) {
                    return Match(kind: "open", out: "open \(quote(JS.string(rel[i].text)))\n")
                }
            }
        }

        // Whole-phrase commands and the strict scroll grammar come before the "is this a task?" test:
        // their own words (a preposition in "rola para baixo") must not turn them into tasks.
        if g.clear.contains(p) { return Match(kind: "clear", out: "clear\n") }
        if let sc = scrollOf(g, folded) {
            let dy = sc.page ? sc.sign * Int64(JS.round(screen.height * pageFraction)) : sc.sign * sc.notches * notch
            return Match(kind: sc.page ? "page" : "scroll", out: scroll(cx, cy, dy))
        }
        if earlyOnly { return nil }
        if g.back.contains(p) { return Match(kind: "back", out: "press back\n") }
        if g.home.contains(p) { return Match(kind: "home", out: "press home\n") }

        var n = startsWithPhrase(folded, 0, g.press)
        var keyWord: String? = n > 0 && folded.count == n + 1 ? folded[n] : nil
        if keyWord == nil {
            for ph in g.pressFinal {
                let w = phraseWords(ph)
                if folded.count == w.count + 1, w.indices.allSatisfy({ JS.same(folded[1 + $0], w[$0]) }) { keyWord = folded[0]; break }
            }
        }
        if let kw = keyWord {
            let key = g.keys[kw] ?? (g.lang == "en" ? normalizeKey(kw) : nil)
            if let key { return Match(kind: "press", out: "press \(normalizeKey(key) ?? key)\n") }
        }

        if folded.contains(where: { g.tasky.contains($0) }) || orig.contains(where: { taskyPunct.contains($0.value) }) { return nil }

        // open <app>, with the verb first (most languages) or last (Hindi).
        var from = 0
        var to = folded.count
        n = startsWithPhrase(folded, 0, g.open)
        if n > 0 { from = n } else {
            for ph in g.openFinal {
                let w = phraseWords(ph)
                if w.count < folded.count, w.indices.allSatisfy({ JS.same(folded[folded.count - w.count + $0], w[$0]) }) { to = folded.count - w.count; break }
            }
            if to == folded.count { return nil }
        }
        if from < to, g.articles.contains(folded[from]), to - from > 1 { from += 1 }
        if to - from > 1, g.appWord.contains(folded[to - 1]) { to -= 1 }
        if to - from < 1 { return nil }
        let name = JS.trim(Array(orig[rel[from].index..<(rel[to - 1].index + rel[to - 1].text.count)]))
        if !nameOK(name, extra: " .'&+-", max: 40) { return nil }
        return Match(kind: "open", out: "open \(quote(JS.string(name)))\n")
    }

    // MARK: languages written without spaces (P3-10)

    private typealias Units = [UInt16]
    private func u(_ s: String) -> Units { Array(s.utf16) }
    private func str(_ a: Units) -> String { String(decoding: a, as: UTF16.self) }
    private func unitSpace(_ x: UInt16) -> Bool { JS.space.contains(UInt32(x)) }
    private func trimU(_ a: Units) -> Units {
        var s = 0, e = a.count
        while s < e, unitSpace(a[s]) { s += 1 }
        while e > s, unitSpace(a[e - 1]) { e -= 1 }
        return Array(a[s..<e])
    }
    private func startsU(_ a: Units, _ p: Units) -> Bool { a.count >= p.count && Array(a[0..<p.count]) == p }
    private func endsU(_ a: Units, _ p: Units) -> Bool { a.count >= p.count && Array(a[(a.count - p.count)...]) == p }

    /// Polite words, prefixes (open, type, press) and suffixes are found on the string itself. Anything with a "task" word inside, or a
    /// clause mark, goes to the model.
    private func matchCompact(_ g: Grammar, _ raw: String, _ screen: ScreenSize, _ earlyOnly: Bool) -> Match? {
        var origS = trimTrailing(Array(asciiDigits(raw).unicodeScalars))
        origS = JS.trim(origS)
        if origS.isEmpty { return nil }
        var orig = u(JS.string(origS))
        var f = u(MatchText.fold(JS.string(origS)))
        let aligned = f.count == orig.count
        for _ in 0..<4 {
            var n = 0, m = 0
            for ph in g.polite.map(u) where startsU(f, ph) && ph.count > n { n = ph.count }
            for ph in g.politeEnd.map(u) where endsU(f, ph) && ph.count > m { m = ph.count }
            if (n == 0 && m == 0) || n + m >= f.count { break }
            f = trimU(Array(f[n..<(f.count - m)]))
            if aligned, n + m <= orig.count { orig = trimU(Array(orig[n..<(orig.count - m)])) }
        }
        let body = aligned ? orig : f
        let compact = f.filter { !unitSpace($0) }
        if compact.isEmpty { return nil }
        let compactS = str(compact)
        let (cx, cy) = screenCenter(screen)
        func longest(_ list: [String], _ test: (Units) -> Bool) -> Units? {
            // `list.filter(test).sort((a, b) => b.length - a.length)[0]`: the longest, the first of equals (sort is stable)
            var best: Units?
            for ph in list { let p = u(ph); if test(p), best == nil || p.count > best!.count { best = p } }
            return best
        }
        func isTask(_ rest: Units) -> Bool { g.typeTask.contains { ph in let p = u(ph); return rest == p || startsU(rest, p) } }
        func unquote(_ a: Units) -> String { JS.string(stripQuotes(Array(str(a).unicodeScalars), compact: true)) }

        if !earlyOnly {
            if let pre = longest(g.type, { startsU(f, $0) && f.count > $0.count }) {
                let rest = trimU(Array(body[min(pre.count, body.count)...]))
                if !rest.isEmpty, !isTask(trimU(Array(f[pre.count...]))) { return Match(kind: "type", out: "type \(quote(unquote(rest)))\n") }
            }
            if let suf = longest(g.typeFinal, { endsU(f, $0) && f.count > $0.count }) {
                let rest = trimU(Array(body[0..<max(0, body.count - suf.count)]))
                let restFold = u(MatchText.fold(str(rest)))
                if !rest.isEmpty, !g.typeTask.contains(where: { ph in let p = u(ph); return restFold == p || endsU(restFold, p) }) {
                    return Match(kind: "type", out: "type \(quote(unquote(rest)))\n")
                }
            }
        }
        if g.again.contains(compactS) || g.more.contains(compactS) {
            guard let l = lastScroll, now() - l.at <= repeatWindowMs else { return nil }
            return Match(kind: "again", out: scroll(cx, cy, g.more.contains(compactS) ? Int64(JS.round(Double(l.dy) / 2)) : l.dy))
        }
        if g.clear.contains(compactS) { return Match(kind: "clear", out: "clear\n") }
        // scroll: the whole string cut into known words, longest first
        var toks: [String] = []
        var i = 0
        var ok = true
        while i < compact.count {
            var hit: String?
            var w = min(g.maxUnits, compact.count - i)
            while w >= 1 {
                let part = str(Array(compact[i..<(i + w)]))
                if g.tags[part] != nil { hit = part; break }
                w -= 1
            }
            if hit == nil {
                var d = 0
                while d < 3, i + d < compact.count, compact[i + d] >= 0x30, compact[i + d] <= 0x39 { d += 1 }
                if d > 0 { hit = str(Array(compact[i..<(i + d)])) } else { ok = false; break }
            }
            toks.append(hit!)
            i += hit!.utf16.count
        }
        if ok, !toks.isEmpty, let sc = scrollOf(g, toks) {
            let dy = sc.page ? sc.sign * Int64(JS.round(screen.height * pageFraction)) : sc.sign * sc.notches * notch
            return Match(kind: sc.page ? "page" : "scroll", out: scroll(cx, cy, dy))
        }
        if earlyOnly { return nil }
        if g.back.contains(compactS) { return Match(kind: "back", out: "press back\n") }
        if g.home.contains(compactS) { return Match(kind: "home", out: "press home\n") }
        func key(_ w: Units) -> String? { g.keys[str(w)] }
        if let pp = longest(g.press, { startsU(compact, $0) && key(Array(compact[$0.count...])) != nil }), let k = key(Array(compact[pp.count...])) {
            return Match(kind: "press", out: "press \(normalizeKey(k) ?? k)\n")
        }
        if let pf = longest(g.pressFinal, { endsU(compact, $0) && key(Array(compact[0..<(compact.count - $0.count)])) != nil }), let k = key(Array(compact[0..<(compact.count - pf.count)])) {
            return Match(kind: "press", out: "press \(normalizeKey(k) ?? k)\n")
        }
        if g.taskyList.contains(where: { compactS.containsScalars($0) }) || origS.contains(where: { taskyPunct.contains($0.value) }) { return nil }
        var name: Units?
        if let op = longest(g.open, { startsU(f, $0) && f.count > $0.count }) {
            name = trimU(Array(body[min(op.count, body.count)...]))
        } else if let of = longest(g.openFinal, { endsU(f, $0) && f.count > $0.count }) {
            name = trimU(Array(body[0..<max(0, body.count - of.count)]))
        }
        guard var nm = name else { return nil }
        for w in g.appWord {
            let wu = u(w)
            if nm.count > wu.count, endsU(u(MatchText.fold(str(nm))), wu) { nm = trimU(Array(nm[0..<(nm.count - wu.count)])); break }
        }
        let ns = Array(str(nm).unicodeScalars)
        return !nm.isEmpty && nameOK(ns, extra: " .'&+-", max: 40) ? Match(kind: "open", out: "open \(quote(str(nm)))\n") : nil
    }

    /// Tags every token; nil unless the phrase is exactly a scroll or page command.
    private func scrollOf(_ g: Grammar, _ tokens: [String]) -> ScrollRead? {
        if g.tags.isEmpty { return nil }
        var seq: [String] = []
        var i = 0
        while i < tokens.count {
            var hit: (tag: String, w: Int)?
            var w = min(g.maxWords, tokens.count - i)
            while w >= 1 {
                if let tag = g.tags[tokens[i..<(i + w)].joined(separator: " ")] { hit = (tag, w); break }
                w -= 1
            }
            if hit == nil {
                let t = tokens[i].unicodeScalars
                if (1...3).contains(t.count), t.allSatisfy({ $0.value >= 0x30 && $0.value <= 0x39 }) { hit = ("N\(min(30, max(1, Int(tokens[i])!)))", 1) } else { return nil }
            }
            seq.append(hit!.tag)
            i += hit!.w
        }
        func count(_ f: (String) -> Bool) -> Int { seq.filter(f).count }
        let nums = seq.filter { $0.count > 1 && $0.hasPrefix("N") && $0.dropFirst().allSatisfy { $0.isASCII && $0.isNumber } }
        let up = count { $0 == "U" || $0 == "UV" }
        let down = count { $0 == "D" || $0 == "DV" }
        if up + down != 1 { return nil }
        let sign: Int64 = down > 0 ? 1 : -1
        if seq.contains("PAGE") {
            let verbs = count { $0 == "V" || $0 == "PV" || $0 == "UV" || $0 == "DV" }
            if count({ $0 == "PAGE" }) != 1 || verbs > 1 || count({ $0 == "DET" }) > 1 || !nums.isEmpty || count({ $0 == "LITTLE" || $0 == "LOT" || $0 == "MORE" }) > 0 { return nil }
            return ScrollRead(page: true, sign: sign, notches: 0)
        }
        // a scroll verb (or a verb that carries the direction) is required
        let v = count { $0 == "V" || $0 == "UV" || $0 == "DV" }
        if v == 0 || v > 1 || nums.count > 1 { return nil }
        let amounts = count { $0 == "LITTLE" || $0 == "LOT" || $0 == "MORE" }
        if amounts > 1 || (amounts > 0 && !nums.isEmpty) || count({ $0 == "DET" }) > 0 { return nil }
        var notches: Int64 = 3
        if let n = nums.first { notches = Int64(n.dropFirst())! } else if seq.contains("LOT") { notches = 8 } else if seq.contains("LITTLE") { notches = 1 } else if seq.contains("MORE") { notches = 3 }
        return ScrollRead(page: false, sign: sign, notches: min(30, max(1, notches)))
    }

    private func scroll(_ x: Int64, _ y: Int64, _ dy: Int64) -> String {
        lastScroll = LastScroll(dy: dy, at: now())
        return "scroll \(x) \(y) 0 \(dy)\n"
    }
}

extension String {
    /// Scalar-exact suffix test (`endsWith`).
    func hasSuffixScalars(_ p: String) -> Bool {
        let h = Array(unicodeScalars), n = Array(p.unicodeScalars)
        return h.count >= n.count && Array(h[(h.count - n.count)...]) == n
    }
}
