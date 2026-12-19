import Foundation

// The line-command grammar and the incremental parser (ported from js/commands.js). One command per line.
// The code works on arrays of Unicode scalars and never on Swift `Character`s, so grapheme rules cannot change
// where a token ends, and it never uses a regular expression: every pattern of the JavaScript is a small scanner.

public let maxWaitMs: Double = 10_000
public let maxTypeChars = 2_000
public let maxLabelChars = 120
public let maxAnswerChars = 4_000

public enum Verb: String, CaseIterable, Sendable {
    case tap, double, long, drag, scroll, type, press, focus, open, wait
    case say, note, done, point, box, circle, arrow, step, label, answer, clear, move

    /// Commands that change the outside world. Guide never lets these through.
    public var mutates: Bool {
        switch self {
        case .tap, .double, .long, .drag, .scroll, .type, .press, .focus, .open: return true
        default: return false
        }
    }

    /// Commands that only show something.
    public var isShow: Bool {
        switch self {
        case .point, .box, .circle, .arrow, .step, .label, .answer, .clear, .move: return true
        default: return false
        }
    }

    /// Everything Guide mode lets through. A verb added later is refused in Guide until it is listed here.
    public var allowedInGuide: Bool { isShow || self == .say || self == .note || self == .done || self == .wait }

    public static let aliases: [String: Verb] = [
        "click": .tap, "touch": .tap, "select": .tap,
        "doubleclick": .double, "double_click": .double, "dblclick": .double, "doubletap": .double, "double_tap": .double,
        "longpress": .long, "long_press": .long, "hold": .long,
        "swipe": .drag,
        "key": .press, "keypress": .press, "hotkey": .press,
        "write": .type, "input": .type,
        "sleep": .wait, "pause": .wait,
        "finish": .done, "complete": .done,
        "highlight": .box, "rect": .box, "rectangle": .box,
        "launch": .open,
        "hover": .move,
    ]
}

public let validKeys: Set<String> = ["enter", "back", "home", "backspace", "tab", "escape", "space", "up", "down", "left", "right"]
/// The global actions of the native grammar (docs/NATIVE-APPS-SPEC.md 4.13): `press recents`, `press notifications`, `press quicksettings`.
/// Parsed only with `ParseOptions.native`; with it off the parser is exactly `js/commands.js` (the golden files). A driver that cannot do
/// one of them refuses it. On the iPhone controller `recents` is the App Switcher; the other two have no keyboard shortcut and are refused.
public let nativeKeys: Set<String> = ["recents", "notifications", "quicksettings"]
private let keyAliases: [String: String] = [
    "return": "enter", "go": "enter", "submit": "enter", "search": "enter",
    "esc": "escape", "del": "backspace", "delete": "backspace",
    "arrowup": "up", "arrowdown": "down", "arrowleft": "left", "arrowright": "right",
]

/// One row of the element table the model is shown (`#3 button "Search" @ 280,96 64x40`).
public struct Element: Equatable, Sendable {
    public var id: Int
    public var role: String
    public var name: String
    public var x: Double
    public var y: Double
    public var w: Double
    public var h: Double
    public var value: String?
    public var checked: Bool?
    public var focused: Bool
    public var disabled: Bool
    public var hidden: Bool
    public var dialog: String?

    public init(id: Int, role: String, name: String, x: Double = .nan, y: Double = .nan, w: Double = .nan, h: Double = .nan,
                value: String? = nil, checked: Bool? = nil, focused: Bool = false, disabled: Bool = false, hidden: Bool = false, dialog: String? = nil) {
        self.id = id; self.role = role; self.name = name; self.x = x; self.y = y; self.w = w; self.h = h
        self.value = value; self.checked = checked; self.focused = focused; self.disabled = disabled; self.hidden = hidden; self.dialog = dialog
    }

    /// From the JSON shape the golden files and the app use. Missing coordinates are NaN, as `undefined` is in JavaScript.
    public init?(json: JSONValue) {
        guard case .object = json, let id = json["id"]?.numberValue else { return nil }
        func text(_ k: String) -> String? {
            switch json[k] {
            case .string(let s)?: return s
            case .number(let n)?: return jsNumberString(n)
            case .bool(let b)?: return b ? "true" : "false"
            default: return nil
            }
        }
        // JavaScript truthiness decides whether `value` and `dialog` produce a flag: 0, NaN, false and "" do not.
        func truthyText(_ k: String) -> String? {
            switch json[k] {
            case .number(let n)?: return n == 0 || n.isNaN ? nil : jsNumberString(n)
            case .bool(let b)?: return b ? "true" : nil
            default: return text(k)
            }
        }
        func flag(_ k: String) -> Bool {
            switch json[k] {
            case .bool(let b)?: return b
            case .number(let n)?: return n != 0 && !n.isNaN
            case .string(let s)?: return !s.isEmpty
            case .array?, .object?: return true
            default: return false
            }
        }
        self.init(id: Int(id), role: text("role") ?? "undefined", name: text("name") ?? "",
                  x: json["x"]?.numberValue ?? .nan, y: json["y"]?.numberValue ?? .nan, w: json["w"]?.numberValue ?? .nan, h: json["h"]?.numberValue ?? .nan,
                  value: truthyText("value"), checked: json["checked"]?.boolValue, focused: flag("focused"), disabled: flag("disabled"), hidden: flag("hidden"), dialog: truthyText("dialog"))
    }

    public var json: JSONValue {
        var m: [JSONMember] = [.init(key: "id", value: .number(Double(id))), .init(key: "role", value: .string(role)), .init(key: "name", value: .string(name))]
        for (k, v) in [("x", x), ("y", y), ("w", w), ("h", h)] where !v.isNaN { m.append(.init(key: k, value: .number(v))) }
        if let value { m.append(.init(key: "value", value: .string(value))) }
        if let checked { m.append(.init(key: "checked", value: .bool(checked))) }
        if focused { m.append(.init(key: "focused", value: .bool(true))) }
        if disabled { m.append(.init(key: "disabled", value: .bool(true))) }
        if hidden { m.append(.init(key: "hidden", value: .bool(true))) }
        if let dialog { m.append(.init(key: "dialog", value: .string(dialog))) }
        return .object(m)
    }
}

public struct Bounds: Equatable, Sendable {
    public var width: Double
    public var height: Double
    public init(width: Double, height: Double) { self.width = width; self.height = height }
}

public struct ParseOptions: Equatable, Sendable {
    /// The element table the model was shown this turn. `nil` means there was none.
    public var elements: [Element]?
    /// Rejects coordinates outside the screen.
    public var bounds: Bounds?
    /// The native grammar additions (docs/NATIVE-APPS-SPEC.md 4.13) that this port has: `press recents|notifications|quicksettings`.
    /// Off by default, and off means exactly the JavaScript grammar.
    public var native: Bool
    public init(elements: [Element]? = nil, bounds: Bounds? = nil, native: Bool = false) { self.elements = elements; self.bounds = bounds; self.native = native }
}

public struct CommandArgs: Equatable, Sendable {
    public var element: Element?
    public var x, y, x2, y2, w, h, r, dx, dy, k, ms: Double?
    public var text, name, key, label: String?
    public var keep: Bool?
    public init() {}

    public var json: JSONValue {
        var m: [JSONMember] = []
        func num(_ k: String, _ v: Double?) { if let v { m.append(.init(key: k, value: .number(v))) } }
        func str(_ k: String, _ v: String?) { if let v { m.append(.init(key: k, value: .string(v))) } }
        if let element { m.append(.init(key: "element", value: element.json)) }
        num("x", x); num("y", y); num("x2", x2); num("y2", y2); num("w", w); num("h", h); num("r", r)
        num("dx", dx); num("dy", dy); num("k", k); num("ms", ms)
        str("text", text); str("name", name); str("key", key); str("label", label)
        if let keep { m.append(.init(key: "keep", value: .bool(keep))) }
        return .object(m)
    }
}

public struct Command: Equatable, Sendable {
    public var verb: Verb
    public var args: CommandArgs
    public var raw: String
    /// The position among the lines of one reply (set by `LineParser`).
    public var index: Int?

    public var json: JSONValue {
        var m: [JSONMember] = [.init(key: "verb", value: .string(verb.rawValue)), .init(key: "args", value: args.json), .init(key: "raw", value: .string(raw))]
        if let index { m.append(.init(key: "index", value: .number(Double(index)))) }
        return .object(m)
    }
}

public struct CommandError: Equatable, Sendable {
    public var message: String
    public var raw: String
    public var index: Int?

    public var json: JSONValue {
        var m: [JSONMember] = [.init(key: "error", value: .string(message)), .init(key: "raw", value: .string(raw))]
        if let index { m.append(.init(key: "index", value: .number(Double(index)))) }
        return .object(m)
    }
}

/// What one line is: a command, a line that starts with a verb but is malformed, or (not represented: `nil`) prose.
public enum ParsedLine: Equatable, Sendable {
    case command(Command)
    case error(CommandError)

    public var index: Int? {
        get { switch self { case .command(let c): return c.index; case .error(let e): return e.index } }
        set {
            switch self {
            case .command(var c): c.index = newValue; self = .command(c)
            case .error(var e): e.index = newValue; self = .error(e)
            }
        }
    }
    public var json: JSONValue { switch self { case .command(let c): return c.json; case .error(let e): return e.json } }
}

// MARK: - Small helpers shared by the parser

/// `Math.round`: halves go toward positive infinity.
func jsRound(_ x: Double) -> Double {
    if x.isNaN || x.isInfinite { return x }
    let f = x.rounded(.down)
    return x - f >= 0.5 ? f + 1 : f
}

private func isNumberToken(_ t: [Unicode.Scalar]) -> Bool {
    // ^-?\d+(?:\.\d+)?$
    var i = 0
    if i < t.count, t[i] == "-" { i += 1 }
    let d0 = i
    while i < t.count, isASCIIDigit(t[i]) { i += 1 }
    if i == d0 { return false }
    if i == t.count { return true }
    guard t[i] == "." else { return false }
    i += 1
    let d1 = i
    while i < t.count, isASCIIDigit(t[i]) { i += 1 }
    return i > d1 && i == t.count
}

private func number(_ t: [Unicode.Scalar]) -> Double { Double(scalarString(t)) ?? .nan }

private func splitOnSpace(_ s: [Unicode.Scalar]) -> [[Unicode.Scalar]] {
    // s.split(/\s+/) on a trimmed, non-empty string
    var out: [[Unicode.Scalar]] = []
    var cur: [Unicode.Scalar] = []
    for u in s {
        if isJSSpace(u) { if !cur.isEmpty { out.append(cur); cur = [] } } else { cur.append(u) }
    }
    if !cur.isEmpty { out.append(cur) }
    return out
}

private func trimScalars(_ s: ArraySlice<Unicode.Scalar>) -> [Unicode.Scalar] {
    var a = s.startIndex
    var b = s.endIndex
    while a < b, isJSSpace(s[a]) { a += 1 }
    while b > a, isJSSpace(s[b - 1]) { b -= 1 }
    return Array(s[a..<b])
}

private func isWordChar(_ u: Unicode.Scalar) -> Bool { isASCIILetter(u) || isASCIIDigit(u) || u == "_" }

// MARK: - Quoting

/// `"text"` with backslash, quote, newline and tab escaped.
public func quote(_ text: String) -> String {
    var out = "\""
    for u in text.unicodeScalars {
        switch u {
        case "\\": out += "\\\\"
        case "\"": out += "\\\""
        case "\n": out += "\\n"
        case "\t": out += "\\t"
        default: out.unicodeScalars.append(u)
        }
    }
    return out + "\""
}

private func unquoteBody(_ s: ArraySlice<Unicode.Scalar>) -> String {
    var out = String.UnicodeScalarView()
    var i = s.startIndex
    while i < s.endIndex {
        let c = s[i]
        if c == "\\", i + 1 < s.endIndex {
            i += 1
            let n = s[i]
            out.append(n == "n" ? "\n" : n == "t" ? "\t" : n)
        } else { out.append(c) }
        i += 1
    }
    return String(out)
}

/// Pulls the first quoted string out of `rest`: `(text, remainder)`, or `nil` when it does not start with a quote.
/// An unterminated quote takes the rest (models sometimes forget the closing quote).
public func takeQuoted(_ rest: String) -> (text: String, remainder: String)? {
    takeQuoted(Array(rest.unicodeScalars)[...]).map { ($0.0, $0.1) }
}

private func takeQuoted(_ rest: ArraySlice<Unicode.Scalar>) -> (String, String)? {
    var a = rest.startIndex
    while a < rest.endIndex, isJSSpace(rest[a]) { a += 1 }
    let s = rest[a...]
    guard let first = s.first, first == "\"" else { return nil }
    var i = s.startIndex + 1
    while i < s.endIndex {
        if s[i] == "\\" { i += 2; continue }
        if s[i] == "\"" {
            return (unquoteBody(s[(s.startIndex + 1)..<i]), scalarString(trimScalars(s[(i + 1)...])))
        }
        i += 1
    }
    return (unquoteBody(s[(s.startIndex + 1)...]), "")
}

/// The key a `press` names, or `nil`.
public func normalizeKey(_ k: String?, native: Bool = false) -> String? {
    let key = jsTrim(k ?? "").lowercased()
    let n = keyAliases[key] ?? key
    return validKeys.contains(n) || (native && nativeKeys.contains(n)) ? n : nil
}

// MARK: - cleanLine

private let smartDouble: Set<UInt32> = [0x201C, 0x201D, 0x201E, 0x201F, 0x2033, 0x00AB, 0x00BB, 0x2039, 0x203A, 0x300C, 0x300D, 0x300E, 0x300F, 0xFF02]
private let smartSingle: Set<UInt32> = [0x2018, 0x2019, 0x201A]
private let bulletChars: Set<UInt32> = [0x2D, 0x2A, 0x2022, 0xB7, 0x2013, 0x2014, 0x30FB, 0x3E]

private func isListDigit(_ u: Unicode.Scalar) -> Bool {
    isASCIIDigit(u) || (u.value >= 0x660 && u.value <= 0x669) || (u.value >= 0x6F0 && u.value <= 0x6F9) || (u.value >= 0x966 && u.value <= 0x96F)
}

/// Strips what models add around a command: bullets, numbering, backticks, fences, smart quotes, `verb(1, 2)` call
/// syntax and commas between numbers.
public func cleanLine(_ line: String) -> String {
    var mapped = String.UnicodeScalarView()
    for u in line.unicodeScalars {
        if smartDouble.contains(u.value) { mapped.append("\"") } else if smartSingle.contains(u.value) { mapped.append("'") } else { mapped.append(u) }
    }
    var s = Array(jsTrim(String(mapped)).unicodeScalars)
    if s.starts(with: ["`", "`", "`"]) || s.starts(with: ["~", "~", "~"]) { return "" }

    // ^(?:[-*•·–—・>]+\s*|[\d٠-٩۰-۹०-९]{1,3}[.)۔।]\s+)
    var i = 0
    while i < s.count, bulletChars.contains(s[i].value) { i += 1 }
    if i > 0 {
        while i < s.count, isJSSpace(s[i]) { i += 1 }
        s.removeFirst(i)
    } else {
        var d = 0
        while d < s.count, d < 3, isListDigit(s[d]) { d += 1 }
        // {1,3} is greedy but a shorter run cannot help: the next character would be a digit, not a terminator.
        if d >= 1, d < s.count, [0x2E, 0x29, 0x6D4, 0x964].contains(s[d].value) {
            var j = d + 1
            let w0 = j
            while j < s.count, isJSSpace(s[j]) { j += 1 }
            if j > w0 { s.removeFirst(j) }
        }
    }
    s = trimScalars(s[...])

    // ^`+|`+$
    var a = 0
    while a < s.count, s[a] == "`" { a += 1 }
    var b = s.count
    while b > a, s[b - 1] == "`" { b -= 1 }
    s = trimScalars(s[a..<b])

    // verb(1, 2) -> verb 1 2   (^([a-z_#]+)\s*\((.*)\)\s*$ with the i flag; `.` does not match line terminators)
    var p = 0
    while p < s.count, isASCIILetter(s[p]) || s[p] == "_" || s[p] == "#" { p += 1 }
    if p > 0 {
        var q = p
        while q < s.count, isJSSpace(s[q]) { q += 1 }
        if q < s.count, s[q] == "(" {
            var end = s.count
            while end > q + 1, isJSSpace(s[end - 1]) { end -= 1 }
            if end - 1 > q, s[end - 1] == ")" {
                let body = s[(q + 1)..<(end - 1)]
                if !body.contains(where: isLineTerminator) {
                    s = Array(s[0..<p]) + [" "] + Array(body)
                }
            }
        }
    }

    // commas between numbers outside quotes: (\d)\s*,\s*(?=-?\d) -> "$1 "
    let qpos = s.firstIndex(of: "\"") ?? s.count
    let head = Array(s[0..<qpos])
    let tail = Array(s[qpos...])
    var out: [Unicode.Scalar] = []
    var k = 0
    while k < head.count {
        if isASCIIDigit(head[k]) {
            var j = k + 1
            while j < head.count, isJSSpace(head[j]) { j += 1 }
            if j < head.count, head[j] == "," {
                j += 1
                while j < head.count, isJSSpace(head[j]) { j += 1 }
                var l = j
                if l < head.count, head[l] == "-" { l += 1 }
                if l < head.count, isASCIIDigit(head[l]) {
                    out.append(head[k]); out.append(" ")
                    k = j
                    continue
                }
            }
        }
        out.append(head[k])
        k += 1
    }
    return scalarString(trimScalars((out + tail)[...]))
}

// MARK: - parseLine

private func label(_ text: String?) -> String { text.map { UTF16Text.prefix($0, maxLabelChars) } ?? "" }

private func hasWord(_ s: String, _ word: String) -> Bool {
    // /\bkeep\b/.test(s)
    let h = Array(s.unicodeScalars)
    let w = Array(word.unicodeScalars)
    guard h.count >= w.count else { return false }
    for i in 0...(h.count - w.count) where Array(h[i..<i + w.count]) == w {
        let before = i == 0 || !isWordChar(h[i - 1])
        let after = i + w.count == h.count || !isWordChar(h[i + w.count])
        if before && after { return true }
    }
    return false
}

private enum Ref { case none, error(String), element(Element) }

private func elementRef(_ tok: [Unicode.Scalar]?, _ elements: [Element]?) -> Ref {
    // ^#(\d{1,5})$
    guard let tok, tok.count >= 2, tok.count <= 6, tok[0] == "#", tok[1...].allSatisfy(isASCIIDigit) else { return .none }
    let id = Int(scalarString(Array(tok[1...])))!
    guard let elements else { return .error("element #\(id): no element table this turn") }
    guard let el = elements.first(where: { $0.id == id }) else { return .error("element #\(id) is not in the table") }
    return .element(el)
}

private func numsOf(_ tokens: [[Unicode.Scalar]], _ n: Int) -> [Double]? {
    if tokens.count < n { return nil }
    var out: [Double] = []
    for i in 0..<n {
        guard isNumberToken(tokens[i]) else { return nil }
        out.append(jsRound(number(tokens[i])))
    }
    return out
}

/// `verb` then the rest, for `^([a-z_]+)\b\s*(.*)$` with the `i` and `s` flags.
private func splitVerb(_ s: [Unicode.Scalar]) -> (verb: String, rest: [Unicode.Scalar])? {
    var i = 0
    while i < s.count, isASCIILetter(s[i]) || s[i] == "_" { i += 1 }
    if i == 0 { return nil }
    if i < s.count, isWordChar(s[i]) { return nil } // no word boundary after the run (a digit follows)
    var j = i
    while j < s.count, isJSSpace(s[j]) { j += 1 }
    return (scalarString(s[0..<i]).lowercased(), Array(s[j...]))
}

private func jn(_ n: Double) -> String { jsNumberString(n) }

/// Parses one line. Returns a command, an error for a line that starts with a verb but is malformed, or `nil` for prose.
public func parseLine(_ line: String, _ opts: ParseOptions = ParseOptions()) -> ParsedLine? {
    let raw = cleanLine(line)
    if raw.isEmpty { return nil }
    guard var (verbName, rest) = splitVerb(Array(raw.unicodeScalars)) else { return nil }
    var isLong = false
    if verbName == "ink" {
        guard let again = splitVerb(rest) else { return nil }
        verbName = again.verb
        rest = again.rest
    }
    if verbName == "rightclick" || verbName == "right_click" { isLong = true }
    var verb: Verb
    if isLong { verb = .long } else if let a = Verb.aliases[verbName] { verb = a } else if let v = Verb(rawValue: verbName) { verb = v } else { return nil }
    if isLong { verb = .long }

    // splitArgs: everything up to the first quote split on spaces; the quoted text after it.
    let qIndex = rest.firstIndex(of: "\"")
    let headScalars = trimScalars((qIndex.map { rest[0..<$0] } ?? rest[...]))
    let quoted = qIndex.flatMap { takeQuoted(rest[$0...]) }
    let tokens = headScalars.isEmpty ? [] : splitOnSpace(headScalars)
    let text: String? = quoted?.0
    let after: String = quoted?.1 ?? ""

    let bounds = opts.bounds
    func inBounds(_ pts: [Double]) -> Bool {
        guard let b = bounds else { return true }
        var i = 0
        while i + 1 < pts.count {
            let x = pts[i], y = pts[i + 1]
            if x < 0 || y < 0 || x > b.width || y > b.height { return false }
            i += 2
        }
        return true
    }
    func cmd(_ build: (inout CommandArgs) -> Void) -> ParsedLine {
        var a = CommandArgs()
        build(&a)
        return .command(Command(verb: verb, args: a, raw: raw, index: nil))
    }
    func err(_ m: String) -> ParsedLine { .error(CommandError(message: m, raw: raw, index: nil)) }

    let ref = elementRef(tokens.first, opts.elements)
    if case .error(let m) = ref { return err(m) }
    var refElement: Element?
    if case .element(let e) = ref { refElement = e }
    let v = verb.rawValue

    switch verb {
    case .tap, .double, .long, .move:
        if let e = refElement { return cmd { $0.element = e } }
        guard let p = numsOf(tokens, 2) else { return err("\(v) needs X Y or #N") }
        if !inBounds(p) { return err("\(v) \(jn(p[0])) \(jn(p[1])) is outside the screen") }
        return cmd { $0.x = p[0]; $0.y = p[1] }

    case .drag:
        guard let p = numsOf(tokens, 4) else { return err("drag needs X1 Y1 X2 Y2") }
        if !inBounds(p) { return err("drag is outside the screen") }
        return cmd { $0.x = p[0]; $0.y = p[1]; $0.x2 = p[2]; $0.y2 = p[3] }

    case .scroll:
        let dir = tokens.first.map { scalarString($0).lowercased() } ?? ""
        if dir == "down" || dir == "up" {
            var px = 300.0
            if tokens.count > 1, isNumberToken(tokens[1]) { px = abs(number(tokens[1])) }
            let cx = bounds.map { jsRound($0.width / 2) } ?? 0
            let cy = bounds.map { jsRound($0.height / 2) } ?? 0
            return cmd { $0.x = cx; $0.y = cy; $0.dx = 0; $0.dy = dir == "down" ? px : -px }
        }
        guard let p = numsOf(tokens, 4) else { return err("scroll needs X Y DX DY") }
        if !inBounds([p[0], p[1]]) { return err("scroll is outside the screen") }
        return cmd { $0.x = p[0]; $0.y = p[1]; $0.dx = p[2]; $0.dy = p[3] }

    case .type:
        guard let text else { return err("type needs \"text\"") }
        if text.utf16.count > maxTypeChars { return err("type is longer than \(maxTypeChars) characters") }
        if let e = refElement { return cmd { $0.element = e; $0.text = text } }
        return cmd { $0.text = text }

    case .press:
        if let e = refElement { return cmd { $0.element = e } }
        let first = tokens.first.map(scalarString)
        guard let key = normalizeKey(first, native: opts.native) else { return err(jsTrim("press: unknown key \(first ?? "")")) }
        return cmd { $0.key = key }

    case .focus:
        guard let e = refElement else { return err("focus needs #N") }
        return cmd { $0.element = e }

    case .open:
        let name = text ?? tokens.map(scalarString).joined(separator: " ")
        if jsTrim(name).isEmpty { return err("open needs \"App\"") }
        return cmd { $0.name = UTF16Text.prefix(jsTrim(name), 60) }

    case .wait:
        guard let p = numsOf(tokens, 1) else { return err("wait needs MS") }
        return cmd { $0.ms = max(0, min(maxWaitMs, p[0])) }

    case .say, .note, .done:
        let t = text ?? jsTrim(scalarString(rest))
        if verb != .done && t.isEmpty { return err("\(v) needs \"text\"") }
        return cmd { $0.text = UTF16Text.prefix(t, verb == .note ? 500 : 600) }

    case .answer:
        let t = text ?? jsTrim(scalarString(rest))
        if t.isEmpty { return err("answer needs \"text\"") }
        return cmd { $0.text = UTF16Text.prefix(t, maxAnswerChars) }

    case .clear:
        return cmd { _ in }

    case .point, .label:
        if let e = refElement { return cmd { $0.element = e; $0.label = label(text) } }
        guard let p = numsOf(tokens, 2) else { return err("\(v) needs X Y or #N") }
        if !inBounds(p) { return err("\(v) is outside the screen") }
        if verb == .label && (text ?? "").isEmpty { return err("label needs \"text\"") }
        return cmd { $0.x = p[0]; $0.y = p[1]; $0.label = label(text) }

    case .box:
        let keep = hasWord(after, "keep")
        if let e = refElement { return cmd { $0.element = e; $0.label = label(text); $0.keep = keep } }
        guard let p = numsOf(tokens, 4) else { return err("box needs X Y W H or #N") }
        if p[2] <= 0 || p[3] <= 0 { return err("box needs a positive size") }
        if !inBounds([p[0], p[1], p[0] + p[2], p[1] + p[3]]) { return err("box is outside the screen") }
        return cmd { $0.x = p[0]; $0.y = p[1]; $0.w = p[2]; $0.h = p[3]; $0.label = label(text); $0.keep = keep }

    case .circle:
        if let e = refElement { return cmd { $0.element = e; $0.label = label(text) } }
        guard let p = numsOf(tokens, 3) else { return err("circle needs X Y R or #N") }
        if !inBounds([p[0], p[1]]) { return err("circle is outside the screen") }
        return cmd { $0.x = p[0]; $0.y = p[1]; $0.r = max(4, p[2]); $0.label = label(text) }

    case .arrow:
        if let e = refElement { return cmd { $0.element = e; $0.label = label(text) } }
        guard let p = numsOf(tokens, 4) else { return err("arrow needs X1 Y1 X2 Y2 or #N") }
        if !inBounds(p) { return err("arrow is outside the screen") }
        return cmd { $0.x = p[0]; $0.y = p[1]; $0.x2 = p[2]; $0.y2 = p[3]; $0.label = label(text) }

    case .step:
        guard let k = numsOf(tokens, 1), k[0] >= 1, k[0] <= 99 else { return err("step needs K (1-99)") }
        let r2 = elementRef(tokens.count > 1 ? tokens[1] : nil, opts.elements)
        if case .error(let m) = r2 { return err(m) }
        if case .element(let e) = r2 { return cmd { $0.k = k[0]; $0.element = e; $0.label = label(text) } }
        guard let p = numsOf(Array(tokens.dropFirst()), 2) else { return err("step needs K X Y or K #N") }
        if !inBounds(p) { return err("step is outside the screen") }
        return cmd { $0.k = k[0]; $0.x = p[0]; $0.y = p[1]; $0.label = label(text) }
    }
}

/// The centre of a command's target, from coordinates or its element.
public func targetPoint(_ cmd: Command) -> (x: Double, y: Double)? {
    let a = cmd.args
    if let e = a.element { return (e.x + e.w / 2, e.y + e.h / 2) }
    if let w = a.w, let x = a.x, let y = a.y, let h = a.h { return (x + w / 2, y + h / 2) }
    if let x = a.x, let y = a.y { return (x, y) }
    return nil
}

/// Incremental parser: feed streamed chunks, get back each complete line's command as soon as its newline arrives.
public final class LineParser {
    public let opts: ParseOptions
    private var buf = String.UnicodeScalarView()
    public private(set) var prose: [String] = []
    public private(set) var errors: [CommandError] = []
    public private(set) var count = 0

    public init(_ opts: ParseOptions = ParseOptions()) { self.opts = opts }

    public func feed(_ chunk: String) -> [ParsedLine] {
        buf.append(contentsOf: chunk.unicodeScalars)
        var out: [ParsedLine] = []
        while let nl = buf.firstIndex(of: "\n") {
            let line = String(buf[buf.startIndex..<nl])
            buf = String.UnicodeScalarView(buf[buf.index(after: nl)...])
            one(line, &out)
        }
        return out
    }

    public func flush() -> [ParsedLine] {
        var out: [ParsedLine] = []
        let rest = String(buf)
        if !jsTrim(rest).isEmpty { one(rest, &out) }
        buf = String.UnicodeScalarView()
        return out
    }

    private func one(_ line: String, _ out: inout [ParsedLine]) {
        if jsTrim(line).isEmpty { return }
        guard var c = parseLine(line, opts) else {
            prose.append(jsTrim(line))
            return
        }
        c.index = count
        count += 1
        if case .error(let e) = c { errors.append(e) }
        out.append(c)
    }
}

/// Parses a whole reply at once (tests, instant commands).
public func parseAll(_ text: String, _ opts: ParseOptions = ParseOptions()) -> [ParsedLine] {
    let p = LineParser(opts)
    return p.feed(text) + p.flush()
}
