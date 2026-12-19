import Foundation

/// Where something is on the screen, in words, from its coordinates on a 3 x 3 grid (docs/NATIVE-APPS-SPEC.md 8.3):
/// "the Personal Hotspot row, near the top". iOS has no overlay over another app, so this is how the guide points.
public enum LocationPhrase {
    public enum Cell: Int, CaseIterable, Sendable {
        case topLeft, top, topRight, left, middle, right, bottomLeft, bottom, bottomRight
        public var column: Int { rawValue % 3 }
        public var row: Int { rawValue / 3 }
    }

    /// The wording. The defaults are English; the app supplies a translated set.
    public struct Strings: Equatable, Sendable {
        public var cell: [Cell: String]
        public var withNoun: String   // "the {label} {noun}, {place}"
        public var withLabel: String  // "{label}, {place}"
        public var placeOnly: String  // "That spot is {place}"

        public static let english = Strings(
            cell: [.topLeft: "at the top left", .top: "near the top", .topRight: "at the top right",
                   .left: "on the left", .middle: "in the middle of the screen", .right: "on the right",
                   .bottomLeft: "at the bottom left", .bottom: "near the bottom", .bottomRight: "at the bottom right"],
            withNoun: "the {label} {noun}, {place}", withLabel: "{label}, {place}", placeOnly: "That spot is {place}")
    }

    /// The grid cell of a point. A point outside the screen is clamped to the nearest cell; a screen with no size is the middle.
    public static func cell(x: Double, y: Double, width: Double, height: Double) -> Cell {
        guard width > 0, height > 0, x.isFinite, y.isFinite else { return .middle }
        func idx(_ v: Double, _ size: Double) -> Int { Swift.min(2, Swift.max(0, Int((v / size * 3).rounded(.down)))) }
        return Cell(rawValue: idx(y, height) * 3 + idx(x, width))!
    }

    /// The text a person can read or hear. `label` and `noun` come from the model or the screen: they are cleaned like any
    /// other untrusted text (normalised, hidden characters made visible, cut to 60 characters) and never interpreted.
    public static func phrase(x: Double, y: Double, width: Double, height: Double, label: String? = nil, noun: String? = nil, strings: Strings = .english) -> String {
        let place = strings.cell[cell(x: x, y: y, width: width, height: height)] ?? ""
        // hidden characters are made visible first: displayText alone would drop them silently
        func clean(_ s: String?) -> String { UTF16Text.prefix(TextNorm.displayText(TextNorm.showBidi(s)), 60) }
        let l = clean(label), n = clean(noun)
        func fill(_ t: String, _ pairs: [String: String]) -> String {
            var out = t
            for (k, v) in pairs { out = Providers.replaceAll(out, "{\(k)}", v) }
            return out
        }
        if l.isEmpty { return fill(strings.placeOnly, ["place": place]) }
        if n.isEmpty { return fill(strings.withLabel, ["label": l, "place": place]) }
        return fill(strings.withNoun, ["label": l, "noun": n, "place": place])
    }

    /// The phrase for a `point`, `box`, `circle`, `arrow` or `step` command, using the centre of its target.
    public static func phrase(for cmd: Command, width: Double, height: Double, strings: Strings = .english) -> String? {
        guard cmd.verb.isShow || cmd.verb == .say, let p = targetPoint(cmd) else { return nil }
        let noun = cmd.args.element?.role
        return phrase(x: p.x, y: p.y, width: width, height: height, label: (cmd.args.label?.isEmpty == false ? cmd.args.label : nil) ?? cmd.args.element?.name, noun: noun.flatMap { Self.nounFor(role: $0) }, strings: strings)
    }

    /// A word for an element role, for the sentence. Unknown roles give none.
    static func nounFor(role: String) -> String? {
        ["button": "button", "row": "row", "textfield": "field", "switch": "switch", "link": "link", "tab": "tab", "checkbox": "checkbox", "heading": "heading"][role]
    }
}
