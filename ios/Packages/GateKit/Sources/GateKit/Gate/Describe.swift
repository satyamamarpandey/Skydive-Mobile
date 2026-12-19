import Foundation
import GuideCore

/// A piece of the description of a command: fixed words (`text`) or anything that came from the screen or the model (`name`). The
/// interface puts each `name` in an isolating span so bidi controls cannot reorder the sentence.
public enum Part: Equatable, Sendable {
    case text(String)
    case name(String)
    public var value: String { switch self { case .text(let s), .name(let s): return s } }
    public var json: JSONValue {
        switch self { case .text(let s): return .obj(["text": .string(s)]); case .name(let s): return .obj(["name": .string(s)]) }
    }
}

private let nameMax = 80

/// `cut` of js/safety.js: more than `n` UTF-16 units become `n - 1` and an ellipsis (never splitting a surrogate pair).
private func cut(_ t: String, _ n: Int) -> String { t.utf16.count > n ? UTF16Text.prefix(t, n - 1) + "\u{2026}" : t }

private func nameOf(_ x: String?, _ max: Int = nameMax) -> Part {
    .name(cut(MatchText.displayText((x ?? "").replacingOccurrences(of: "\n", with: "\u{23CE}")), max))
}

private func scrollWord(_ a: GateArgs) -> String {
    if let dy = a.dy, dy > 0 { return "down" }
    if let dy = a.dy, dy < 0 { return "up" }
    if let dx = a.dx, dx > 0 { return "right" }
    return "left"
}

/// The description of a command as parts (`describeParts` of js/safety.js). `target` is the live element a coordinate command lands on.
public func describeParts(_ cmd: GateCommand, target: GateElement? = nil) -> [Part] {
    let a = cmd.args
    let el: GateElement? = a.element ?? ([.tap, .double, .long].contains(cmd.verb) ? target : nil)
    func what(_ e: GateElement) -> [Part] { [.text("\(e.role ?? "undefined") \""), nameOf(e.name), .text("\"")] }
    let whatParts: [Part] = el.map(what) ?? []
    let tgt = a.element ?? target
    switch cmd.verb {
    case .tap: return el != nil ? [.text("Tap ")] + whatParts : [.text("Tap at \(JS.num(a.x)), \(JS.num(a.y))")]
    case .double: return el != nil ? [.text("Double-tap ")] + whatParts : [.text("Double-tap at \(JS.num(a.x)), \(JS.num(a.y))")]
    case .long: return el != nil ? [.text("Long-press ")] + whatParts : [.text("Long-press at \(JS.num(a.x)), \(JS.num(a.y))")]
    case .press: return a.element != nil ? [.text("Press ")] + whatParts : [.text("Press \(a.key ?? "undefined")")]
    case .type:
        if let t = tgt { return [.text("Type \""), nameOf(a.text, 40), .text("\" into \(t.role ?? "undefined") \""), nameOf(t.name), .text("\"")] }
        return [.text("Type \""), nameOf(a.text, 40), .text("\"")]
    case .focus: return [.text("Focus ")] + whatParts
    case .scroll: return [.text("Scroll \(scrollWord(a))")]
    case .drag: return [.text("Swipe \(JS.num(a.x)),\(JS.num(a.y)) \u{2192} \(JS.num(a.x2)),\(JS.num(a.y2))")]
    case .open: return [.text("Open "), nameOf(a.name)]
    case .wait: return [.text("Wait \(JS.num(a.ms)) ms")]
    case .say: return [.text("Say \""), nameOf(a.text), .text("\"")]
    case .note: return [.text("Note \""), nameOf(a.text), .text("\"")]
    case .done: return !(a.text ?? "").isEmpty ? [.text("Done: "), nameOf(a.text)] : [.text("Done")]
    case .point:
        var out: [Part] = [.text("Point \(a.element != nil ? "at " : "at \(JS.num(a.x)), \(JS.num(a.y))")")]
        if a.element != nil { out += whatParts }
        if let l = a.label, !l.isEmpty { out += [.text(" \""), nameOf(l), .text("\"")] }
        return out
    case .answer: return [.text("Answer")]
    case .clear: return [.text("Clear drawings")]
    default:
        let w = cmd.verb.rawValue
        var out: [Part] = [.text(String(w.prefix(1)).uppercased() + w.dropFirst() + (a.element != nil ? " " : ""))]
        if a.element != nil { out += whatParts }
        if let l = a.label, !l.isEmpty { out += [.text(" \""), nameOf(l), .text("\"")] }
        return out
    }
}

/// The human-readable line for the confirmation pill and the steps list (`describe` of js/safety.js).
public func describe(_ cmd: GateCommand, target: GateElement? = nil) -> String { describeParts(cmd, target: target).map(\.value).joined() }
