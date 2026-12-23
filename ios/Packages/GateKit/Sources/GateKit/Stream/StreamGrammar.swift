import Foundation
import GuideCore

// The word lists of the real-time voice layer (docs/REALTIME-VOICE-SPEC.md 4.1) and the token rules every test is made with (4.2).
// A port of `tokenize`, `compileStream`, `cleanTokens`, `dropFill` and `parseControl` of js/stream.js. Pure: no screen, no model, no
// `Surface`, `Hands`, `ActionExecutor` or `GateToken` (rule R1; the source scan in StreamFixturesTests checks it).

/// One piece of a transcript: a word, a Han or kana character, or a punctuation mark. `s` and `e` are UTF-16 offsets into the text.
struct StreamItem {
    var s: Int
    var e: Int
    /// The raw text of the item (UTF-16 units, so a prefix connective can be cut off a word by position).
    var t: [UInt16]
    /// `fold(t)`; for a mark, the mark itself.
    var f: String
    var mark = false
    /// A connective written onto the next word (Arabic "و").
    var conj = false
}

private let streamMarks: Set<UInt32> = [0x2C, 0x3B, 0x2E, 0x21, 0x3F, 0x3001, 0x3002, 0xFF0C, 0xFF1B, 0xFF01, 0xFF1F, 0x60C, 0x61B, 0x6D4, 0x964]

private func isStreamCJK(_ u: Unicode.Scalar) -> Bool {
    JS.han.contains(u.value) || JS.hiragana.contains(u.value) || JS.katakana.contains(u.value) || u.value == 0x30FC || u.value == 0x3005 || u.value == 0x3006
}

func utf16String(_ a: ArraySlice<UInt16>) -> String { String(decoding: a, as: UTF16.self) }
func utf16String(_ a: [UInt16]) -> String { String(decoding: a, as: UTF16.self) }

/// Tokens (4.2). Spaced text: maximal runs between white space and the marks; the marks are items of their own. Han and kana: one item per
/// code point (no word segmenter: its boundaries would differ between Node, the JVM and Foundation).
func streamTokenize(_ text: String) -> [StreamItem] {
    let units = Array(text.utf16)
    var items: [StreamItem] = []
    var cur = -1
    var i = 0
    func flush(_ end: Int) {
        if cur < 0 { return }
        let t = Array(units[cur..<end])
        let f = MatchText.fold(utf16String(t))
        if !f.isEmpty { items.append(StreamItem(s: cur, e: end, t: t, f: f)) }
        cur = -1
    }
    for ch in text.unicodeScalars {
        let n = ch.value > 0xFFFF ? 2 : 1
        if streamMarks.contains(ch.value) || ch.value == 0x0A || ch.value == 0x0D {
            flush(i)
            items.append(StreamItem(s: i, e: i + n, t: Array(units[i..<(i + n)]), f: String(ch), mark: true))
        } else if JS.isSpace(ch) {
            flush(i)
        } else if isStreamCJK(ch) {
            flush(i)
            let f = MatchText.fold(String(ch))
            if !f.isEmpty { items.append(StreamItem(s: i, e: i + n, t: Array(units[i..<(i + n)]), f: f)) }
        } else if cur < 0 {
            cur = i
        }
        i += n
    }
    flush(i)
    return items
}

/// A phrase of a grammar as an array of folded items, tokenised like the text.
func streamPhrase(_ str: String) -> [String] { streamTokenize(MatchText.fold(str)).filter { !$0.mark }.map { $0.f } }
func streamPhrases(_ list: [String]) -> [[String]] { list.map(streamPhrase).filter { !$0.isEmpty } }

func phraseAt(_ items: [StreamItem], _ i: Int, _ ph: [String]) -> Bool {
    if i < 0 || i + ph.count > items.count { return false }
    for k in 0..<ph.count where items[i + k].mark || items[i + k].f != ph[k] { return false }
    return true
}

func longestAt(_ items: [StreamItem], _ i: Int, _ list: [[String]]) -> Int {
    var best = 0
    for ph in list where ph.count > best && phraseAt(items, i, ph) { best = ph.count }
    return best
}

func endsWithPhrase(_ items: [StreamItem], _ end: Int, _ ph: [String]) -> Bool {
    let a = end - ph.count
    return a >= 0 && phraseAt(items, a, ph)
}

func containsPhrase(_ fs: [String], _ ph: [String]) -> Bool {
    if ph.count > fs.count { return false }
    var i = 0
    while i + ph.count <= fs.count {
        var ok = true
        var k = 0
        while k < ph.count && ok { ok = fs[i + k] == ph[k]; k += 1 }
        if ok { return true }
        i += 1
    }
    return false
}

private func isCleanKept(_ u: Unicode.Scalar) -> Bool {
    JS.letter.contains(u.value) || JS.decimalDigit.contains(u.value) || JS.mark.contains(u.value) || JS.format.contains(u.value)
        || JS.isSpace(u) || u == "'" || u.value == 0x2019
}

/// `fold(raw.replace(/[^\p{L}\p{Nd}\p{M}\p{Cf}\s'’]/gu, ' ').replace(/’/g, "'")).split(' ').filter(Boolean)`.
func streamCleanTokens(_ raw: String) -> [String] {
    var v = String.UnicodeScalarView()
    for u in raw.unicodeScalars {
        if !isCleanKept(u) { v.append(" ") } else if u.value == 0x2019 { v.append("'") } else { v.append(u) }
    }
    return MatchText.fold(String(v)).split(separator: " ", omittingEmptySubsequences: true).map(String.init)
}

func streamDropFill(_ tokens: [String], _ fills: [[String]]) -> [String] {
    let sorted = fills.enumerated().sorted { $0.element.count != $1.element.count ? $0.element.count > $1.element.count : $0.offset < $1.offset }.map { $0.element }
    var out: [String] = []
    var i = 0
    while i < tokens.count {
        if let hit = sorted.first(where: { f in i + f.count <= tokens.count && f.indices.allSatisfy { tokens[i + $0] == f[$0] } }) { i += hit.count } else { out.append(tokens[i]); i += 1 }
    }
    return out
}

struct StreamFrame {
    let kind: String
    let first: [String]
    let last: [String]
}

struct StreamControlWords {
    let stop: [[String]]
    let cancel: [[String]]
    let fill: [[String]]
    let compact: Bool
}

/// One stream grammar, compiled with the instant grammar of the same language (`compileStream` of js/stream.js).
public struct StreamGrammar: Sendable {
    public let lang: String
    let order: String
    let nospace: Bool
    let seq: [[String]]
    let and: [[String]]
    let prefixConj: [String]
    let converb: [[String]]
    let starters: Set<String>
    let instantWords: Set<String>
    let neg: [[String]]
    let retract: [[String]]
    let refer: [[String]]
    let undo: [[String]]
    let amountTail: [[String]]
    let frames: [StreamFrame]
    let frameFill: Set<String>
    let finals: [[String]]
    let politeEnd: [[String]]
    let articles: Set<String>
    let tasky: Set<String>
    let typeFinal: [[String]]
    let control: StreamControlWords

    init(json sg: JSONValue, instant inst: Grammar) {
        func strings(_ v: JSONValue?) -> [String] { (v?.arrayValue ?? []).compactMap { $0.stringValue } }
        func first(_ list: [String]) -> [String] { list.compactMap { streamPhrase($0).first } }
        let verbPhrases = inst.tags.filter { ["V", "PV", "UV", "DV"].contains($0.value) }.map { $0.key }
        var iw: [String] = []
        for l in [inst.open, inst.goto, inst.type, inst.press, verbPhrases, Array(inst.back), Array(inst.home), Array(inst.clear), Array(inst.again), Array(inst.more)] { iw += first(l) }
        lang = sg["lang"]?.stringValue ?? ""
        order = sg["order"]?.stringValue == "ov" ? "ov" : "vo"
        nospace = inst.nospace
        seq = streamPhrases(strings(sg["seq"]))
        and = streamPhrases(strings(sg["and"]))
        prefixConj = strings(sg["prefixConj"]).map { MatchText.fold($0) }.filter { !$0.isEmpty }
        converb = streamPhrases(strings(sg["converb"]))
        starters = Set(first(strings(sg["starters"])))
        instantWords = Set(iw)
        neg = streamPhrases(strings(sg["neg"]))
        retract = streamPhrases(strings(sg["retract"]))
        refer = streamPhrases(strings(sg["refer"]))
        undo = streamPhrases(strings(sg["undo"]))
        amountTail = streamPhrases(strings(sg["amountTail"]))
        frames = (sg["frames"]?.arrayValue ?? []).map { f in
            let parts = strings(f["parts"])
            return StreamFrame(kind: f["kind"]?.stringValue ?? "", first: streamPhrase(parts.first ?? ""), last: streamPhrase(parts.count > 1 ? parts[1] : ""))
        }
        frameFill = Set(strings(sg["frameFill"]).map { MatchText.fold($0) })
        finals = streamPhrases(inst.openFinal + inst.pressFinal + verbPhrases + Array(inst.back) + Array(inst.home) + Array(inst.clear) + Array(inst.again))
        politeEnd = streamPhrases(inst.politeEnd)
        articles = inst.articles
        tasky = inst.tasky
        typeFinal = inst.typeFinal.map { let p = streamPhrase($0); return p.isEmpty ? [$0] : p }
        let c = sg["control"]
        control = StreamControlWords(stop: strings(c?["stop"]).map(streamCleanTokens), cancel: strings(c?["cancel"]).map(streamCleanTokens),
                                     fill: strings(c?["fill"]).map(streamCleanTokens).filter { !$0.isEmpty }, compact: c?["compact"]?.boolValue == true)
    }
}

/// The 14 stream grammars, loaded from the generated data (`Resources/stream-grammar`) on first use.
public enum StreamGrammars {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var cache: [String: StreamGrammar] = [:]

    public static func get(_ lang: String) -> StreamGrammar? {
        guard let inst = Grammars.get(lang) else { return nil }
        lock.lock(); defer { lock.unlock() }
        if let g = cache[lang] { return g }
        guard let json = try? GateResources.json("stream-grammar/\(lang).json") else { return nil }
        let g = StreamGrammar(json: json, instant: inst)
        cache[lang] = g
        return g
    }
}

/// "stop" or "cancel" for a whole text of at most 40 characters, in any active language; a stop word wins over a cancel word (`parseControl`).
public enum StreamControl: String, Sendable { case stop, cancel }

func streamParseControl(_ text: String, _ active: [StreamGrammar]) -> StreamControl? {
    let raw = JS.trim(text)
    if raw.isEmpty || raw.utf16.count > 40 { return nil }
    let toks = streamCleanTokens(raw)
    if toks.isEmpty { return nil }
    var cancel = false
    for g in active {
        let w = g.control
        func same(_ a: [String], _ b: [String]) -> Bool { w.compact ? a.joined() == b.joined() : a.joined(separator: " ") == b.joined(separator: " ") }
        let bare = streamDropFill(toks, w.fill)
        if w.stop.contains(where: { same($0, toks) || same($0, bare) }) { return .stop }
        if w.cancel.contains(where: { same($0, toks) || same($0, bare) }) { cancel = true }
    }
    return cancel ? .cancel : nil
}
