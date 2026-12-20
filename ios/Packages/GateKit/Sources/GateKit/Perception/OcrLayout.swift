import Foundation
import GuideCore

/// From text boxes to the element table (docs/NATIVE-APPS-SPEC.md 9.2): clean, group into lines, merge neighbours into rows, order for
/// reading in the line's own direction, mark what is probably tappable, number. Pure: the Vision call that makes the boxes is in the app.
///
/// The rules, each with a test on fixture boxes in five scripts (Latin, Cyrillic, Devanagari, Arabic, Chinese and Japanese):
///  1. A box needs text, a confidence of at least `minConfidence` and a visible size. Text goes through `displayText`; a name is cut to 80 UTF-16 units.
///  2. Boxes whose vertical extents overlap by at least half of the smaller one are one line.
///  3. A line reads left to right or right to left by the majority of its letters; a line with no letters takes the direction of the frame.
///  4. Neighbours in reading order whose gap is at most 0.75 of the taller box are one row (a word space is about 0.3). A wider gap is a
///     new row: a list's label and its value stay two rows. Two CJK characters meet with no space between them.
///  5. A row that is only a chevron is not a row: it marks the row on its line as tappable. Other rows with no letter or number are dropped,
///     except a few button glyphs (`+`, `×`, `✓` ...).
///  6. The table holds at most 120 rows and 8,000 characters of names (spec 6.7); the rest is dropped and `truncated` says so.
public enum OcrLayout {
    public struct Options: Equatable, Sendable {
        public var minConfidence = 0.3
        public var minBoxSize = 4.0
        /// Merge neighbours whose gap is at most this fraction of the taller box.
        public var mergeGap = 0.75
        public var maxRows = 120
        public var maxNameChars = 80
        public var maxTotalChars = 8_000
        public init() {}
    }

    /// The distance within which a box counts as "near" a target (spec 9.4: 24 px).
    public static let nearbyRadius = 24.0

    static let chevrons: Set<UInt32> = [0x203A, 0x2039, 0x3E, 0x3C, 0x3009, 0x3008, 0x276F, 0x276E, 0xBB, 0xAB, 0x25B8, 0x25C2, 0x2192, 0x2190, 0xFF1E, 0xFF1C, 0x276D, 0x276C, 0x1F892]
    static let buttonGlyphs: Set<UInt32> = [0x2B, 0xD7, 0x2715, 0x2713, 0x2714, 0x2212, 0x2022, 0x22EF, 0x2026, 0x2699, 0x2630]

    public static func build(_ boxes: [OcrBox], frameWidth: Double, frameHeight: Double, options: Options = Options()) -> OcrTable {
        let frame = PixelRect(x: 0, y: 0, w: frameWidth, h: frameHeight)
        // 1. clean
        struct Item { var text: String; var rect: PixelRect; var conf: Double }
        var items: [Item] = []
        var unlisted: [String] = []
        for b in boxes {
            let t = TextNorm.displayText(b.text)
            if t.isEmpty { continue }
            // A box that is too faint, too small or has no usable position is no row, but its text was on the screen: the blocked-screen
            // rule still reads it (`OcrTable.unlisted`). A doubtful reading can only add a block.
            guard b.confidence >= options.minConfidence, b.rect.w.isFinite, b.rect.h.isFinite, b.rect.x.isFinite, b.rect.y.isFinite else { unlisted.append(t); continue }
            let clipped = PixelRect(x: max(0, b.rect.x), y: max(0, b.rect.y), w: min(b.rect.maxX, frame.maxX) - max(0, b.rect.x), h: min(b.rect.maxY, frame.maxY) - max(0, b.rect.y))
            if clipped.w < options.minBoxSize || clipped.h < options.minBoxSize { unlisted.append(t); continue }
            items.append(Item(text: t, rect: clipped, conf: b.confidence))
        }
        let frameDirection: TextDirection = {
            var rtl = 0, ltr = 0
            for i in items { for u in i.text.unicodeScalars where JS.letter.contains(u.value) { if ScriptDirection.isRTL(u) { rtl += 1 } else { ltr += 1 } } }
            return rtl > ltr ? .rtl : .ltr
        }()

        // 2. lines
        items.sort { ($0.rect.midY, $0.rect.x) < ($1.rect.midY, $1.rect.x) }
        var lines: [[Item]] = []
        var lineRects: [PixelRect] = []
        for it in items {
            if let k = lines.indices.last(where: { k in
                let l = lineRects[k]
                let overlap = it.rect.verticalOverlap(l)
                return overlap >= 0.5 * min(it.rect.h, l.h)
            }) {
                lines[k].append(it); lineRects[k] = lineRects[k].union(it.rect)
            } else { lines.append([it]); lineRects.append(it.rect) }
        }
        let order = lines.indices.sorted { lineRects[$0].y < lineRects[$1].y }

        // 3 and 4. direction, reading order, merge
        var rows: [OcrRow] = []
        var chevronOnLine: [Int: Bool] = [:]
        var lineNo = -1
        for k in order {
            // A chevron is not text: it says the row on its line goes somewhere, and must not widen that row's box.
            let isChevron: (Item) -> Bool = { $0.text.unicodeScalars.allSatisfy { chevrons.contains($0.value) || JS.isSpace($0) } }
            let line = lines[k].filter { !isChevron($0) }
            if line.isEmpty { continue }
            lineNo += 1
            if lines[k].contains(where: isChevron) { chevronOnLine[lineNo] = true }
            let letters = line.reduce(into: (rtl: 0, ltr: 0)) { acc, i in for u in i.text.unicodeScalars where JS.letter.contains(u.value) { if ScriptDirection.isRTL(u) { acc.rtl += 1 } else { acc.ltr += 1 } } }
            let dir: TextDirection = letters.rtl == letters.ltr ? frameDirection : (letters.rtl > letters.ltr ? .rtl : .ltr)
            let sorted = dir == .ltr ? line.sorted { $0.rect.x < $1.rect.x } : line.sorted { $0.rect.maxX > $1.rect.maxX }
            var groups: [[Item]] = []
            for it in sorted {
                if var last = groups.last, let prev = last.last {
                    let gap = dir == .ltr ? it.rect.x - prev.rect.maxX : prev.rect.x - it.rect.maxX
                    if gap <= options.mergeGap * max(it.rect.h, prev.rect.h) { last.append(it); groups[groups.count - 1] = last; continue }
                }
                groups.append([it])
            }
            for g in groups {
                var text = g[0].text
                var rect = g[0].rect
                var conf = g[0].conf
                for it in g.dropFirst() {
                    let a = text.unicodeScalars.last, b = it.text.unicodeScalars.first
                    text += (a.map(ScriptDirection.isCJK) == true && b.map(ScriptDirection.isCJK) == true) ? "" : " "
                    text += it.text
                    rect = rect.union(it.rect)
                    conf = min(conf, it.conf)
                }
                rows.append(OcrRow(id: 0, name: text, rect: rect, line: lineNo, direction: ScriptDirection.direction(of: text) ?? dir, tappable: .unlikely, confidence: conf))
            }
        }

        // 5. chevrons and symbol-only rows
        var kept: [OcrRow] = []
        for r in rows {
            let scalars = Array(r.name.unicodeScalars)
            let hasLetterOrNumber = scalars.contains { JS.letter.contains($0.value) || JS.number.contains($0.value) }
            if !hasLetterOrNumber {
                if scalars.allSatisfy({ chevrons.contains($0.value) || JS.isSpace($0) }) { chevronOnLine[r.line] = true; continue }
                if scalars.count <= 2 && scalars.contains(where: { buttonGlyphs.contains($0.value) }) { kept.append(r); continue }
                continue
            }
            kept.append(r)
        }
        // a trailing chevron glued to the text ("Wi-Fi ›") is dropped from the name and marks the row
        var named: [OcrRow] = []
        var trailing: Set<Int> = []
        for var r in kept {
            var sc = Array(r.name.unicodeScalars)
            var had = false
            while let l = sc.last, chevrons.contains(l.value) || JS.isSpace(l) { if chevrons.contains(l.value) { had = true }; sc.removeLast() }
            if r.direction == .rtl { while let f = sc.first, chevrons.contains(f.value) || JS.isSpace(f) { if chevrons.contains(f.value) { had = true }; sc.removeFirst() } }
            if had && !sc.isEmpty { r.name = JS.string(JS.trim(sc)); trailing.insert(r.line) }
            named.append(r)
        }
        // name cap, row cap, character cap, ids
        var out: [OcrRow] = []
        var chars = 0
        var truncated = false
        for var r in named {
            let full = r.name
            r.name = UTF16Text.prefix(r.name, options.maxNameChars)
            if r.name.isEmpty { continue }
            // The caps are for the model's table. What they leave out stays readable for the blocked-screen rule: every row after the cap,
            // and the whole of a name that was cut.
            if truncated || out.count >= options.maxRows || chars + r.name.utf16.count > options.maxTotalChars { truncated = true; unlisted.append(full); continue }
            if r.name != full { unlisted.append(full) }
            chars += r.name.utf16.count
            r.id = out.count + 1
            out.append(r)
        }
        // 7. tappable hints
        var table = OcrTable(rows: out, frameWidth: frameWidth, frameHeight: frameHeight, truncated: truncated, direction: frameDirection, unlisted: unlisted)
        for i in table.rows.indices {
            var t = Tappability.hint(table.rows[i], in: table)
            if chevronOnLine[table.rows[i].line] == true || trailing.contains(table.rows[i].line) {
                // the chevron belongs to the row it follows: the last row in reading order that is not itself after another gap
                t = max(t, Tappability.chevronBelongsTo(table.rows[i], in: table) ? .likely : t)
            }
            table.rows[i].tappable = t
        }
        return table
    }
}

/// Layout rules for "this probably does something when tapped" (spec 9.2: "simple layout rules"). The result is a hint.
public enum Tappability {
    /// The last row of a line that carried a chevron, in the line's reading order, is the one the chevron follows.
    static func chevronBelongsTo(_ r: OcrRow, in t: OcrTable) -> Bool {
        let same = t.rows.filter { $0.line == r.line }
        guard let first = same.first else { return false }
        // The chevron sits at the trailing edge, so the row it follows is the row at the leading edge: the first in reading order.
        return first.id == r.id
    }

    static func wordCount(_ s: String) -> Int { s.split(whereSeparator: { $0.unicodeScalars.allSatisfy(JS.isSpace) }).count }

    public static func hint(_ r: OcrRow, in t: OcrTable) -> Tappable {
        let w = t.frameWidth, h = t.frameHeight
        let len = r.name.utf16.count
        let words = wordCount(r.name)
        let cjk = r.name.unicodeScalars.contains(where: ScriptDirection.isCJK)
        // not tappable: the status bar, long prose, sentences, bare numbers
        if r.rect.maxY <= 0.045 * h { return .unlikely }
        if len >= 64 || words >= 8 { return .unlikely }
        if words > 3 && r.name.unicodeScalars.last.map({ [".", "?", "!", "。", "؟", "।"].contains(String($0)) }) == true { return .unlikely }
        if !r.name.unicodeScalars.contains(where: { JS.letter.contains($0.value) }) { return .unlikely }
        let others = t.rows.filter { $0.id != r.id }
        // a tab bar: at the bottom, three or more rows on one line
        let sameLine = others.filter { $0.line == r.line }
        if r.rect.y >= 0.86 * h && sameLine.count >= 2 && len <= 20 { return .likely }
        // a button-like label: short, centred, with room above and below
        let shortLabel = words <= 3 && (cjk ? len <= 8 : len <= 24)
        let centred = abs(r.rect.midX - w / 2) <= 0.08 * w
        // a title in the navigation bar is centred too, and is not a button
        if centred && r.rect.maxY <= 0.14 * h { return .unlikely }
        let isolated = !others.contains { o in o.line != r.line && abs(o.rect.midY - r.rect.midY) < 1.6 * max(o.rect.h, r.rect.h) } && sameLine.isEmpty
        if shortLabel && centred && isolated { return .possible }
        // a corner action: "Cancel" / "Done" at the top edges
        let inCorner = r.rect.y <= 0.14 * h && (r.rect.x <= 0.12 * w || r.rect.maxX >= 0.88 * w) && len <= 14
        if shortLabel && inCorner { return .possible }
        // a list: the same leading edge as two other rows
        let leading: (OcrRow) -> Double = { r.direction == .rtl ? $0.rect.maxX : $0.rect.x }
        let aligned = others.filter { $0.line != r.line && abs(leading($0) - leading(r)) <= 6 && $0.direction == r.direction }
        if aligned.count >= 2 && len <= 40 && shortLabel { return .possible }
        return .unlikely
    }
}
