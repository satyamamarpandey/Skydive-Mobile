import Foundation

// Reading a model reply in the Guide grammar into things the app can show and say. Everything the model writes is
// untrusted text: it is normalised (`displayText`), hidden characters are made visible (`showBidi`), it is cut to a
// fixed length, and it is handed to the views as a plain `String` that they draw with `Text(verbatim:)`. Nothing here
// builds Markdown, an `AttributedString`, a link or a URL, and no verb that acts is ever let through.

public enum ModelText {
    /// The text a person sees or hears for a piece of model output.
    public static func clean(_ s: String?, max: Int) -> String {
        UTF16Text.prefix(jsTrim(TextNorm.displayText(TextNorm.showBidi(s))), max)
    }
    public static let sayMax = 300
    public static let labelMax = 60
    public static let answerMax = maxAnswerChars
}

/// A mark on the screen picture, in pixels of the picture it was written for.
public struct Marker: Equatable, Sendable, Codable {
    public enum Kind: String, Equatable, Sendable, Codable { case point, box, circle, arrow, step }
    public var kind: Kind
    public var x: Double
    public var y: Double
    public var w: Double = 0
    public var h: Double = 0
    public var r: Double = 0
    public var x2: Double = 0
    public var y2: Double = 0
    /// The number of a `step`, else 0.
    public var number: Int = 0
    public var label: String = ""
    public var imageWidth: Double
    public var imageHeight: Double

    /// Where to draw the mark's anchor, as fractions (0 to 1) of the picture.
    public var anchorUnit: (x: Double, y: Double) {
        guard imageWidth > 0, imageHeight > 0 else { return (0.5, 0.5) }
        let p: (Double, Double)
        switch kind {
        case .box: p = (x + w / 2, y + h / 2)
        case .arrow: p = (x2, y2)
        default: p = (x, y)
        }
        return (Swift.min(1, Swift.max(0, p.0 / imageWidth)), Swift.min(1, Swift.max(0, p.1 / imageHeight)))
    }
}

/// One thing the guide points at: a mark, the words for where it is, and its label.
public struct GuideStep: Equatable, Sendable, Codable {
    /// 1 to 99 for a `step` command; 0 for a plain point or box.
    public var number: Int
    public var label: String
    public var location: String
    public var marker: Marker
}

public enum ReplyEvent: Equatable, Sendable {
    case say(String)
    case step(GuideStep)
    case answer(String)
    case done(String)
    case clear
    /// A verb the guide never performs (tap, type, open ...). Its text is not shown. The verb name is for the log.
    case refused(String)
    /// A line that started with a verb but did not parse. The message comes from the grammar and is fixed text.
    case malformed(String)
}

/// Feeds a streamed reply through `LineParser` and returns events as lines complete.
public final class GuideReplyReader {
    private let parser: LineParser
    private let width: Double
    private let height: Double
    private let strings: LocationPhrase.Strings
    private var autoNumber = 0
    private let userWords: [String]
    private let linkWord: String

    /// `userWords` are the user's own goal or question: a web address is spoken only when its host is in them (`LinkGuard`).
    /// The default is the strictest: no address from the model is ever spoken.
    public init(width: Double, height: Double, strings: LocationPhrase.Strings = .english, userWords: [String] = [], linkWord: String = LinkGuard.defaultWord) {
        self.width = width; self.height = height; self.strings = strings; self.userWords = userWords; self.linkWord = linkWord
        self.parser = LineParser(ParseOptions(elements: nil, bounds: Bounds(width: width, height: height)))
    }

    /// Prose lines the model wrote instead of commands (shown as the answer when it wrote no `answer` itself).
    public var prose: [String] { parser.prose }

    public func feed(_ chunk: String) -> [ReplyEvent] { parser.feed(chunk).compactMap(event) }
    public func finish() -> [ReplyEvent] { parser.flush().compactMap(event) }

    private func event(_ line: ParsedLine) -> ReplyEvent? {
        switch line {
        case .error(let e): return .malformed(UTF16Text.prefix(e.message, 80))
        case .command(let c):
            guard c.verb.allowedInGuide else { return .refused(c.verb.rawValue) }
            switch c.verb {
            // what is spoken or shown on the Lock Screen never carries a web address the user did not name (the written answer,
            // shown only inside the app as plain text that cannot be tapped, keeps the model's words)
            case .say: return .say(spoken(c.args.text, max: ModelText.sayMax))
            case .done: return .done(spoken(c.args.text, max: ModelText.sayMax))
            case .answer: return .answer(UTF16Text.prefix(jsTrim(TextNorm.displayText(TextNorm.showBidi(c.args.text))), ModelText.answerMax))
            case .clear: return .clear
            case .point, .box, .circle, .arrow, .step: return step(c)
            default: return nil // note, wait, label, move: no effect in the guide
            }
        }
    }

    private func spoken(_ s: String?, max: Int) -> String {
        UTF16Text.prefix(LinkGuard.neutralize(ModelText.clean(s, max: max), userWords: userWords, word: linkWord), max)
    }

    private func step(_ c: Command) -> ReplyEvent? {
        let a = c.args
        var kind: Marker.Kind
        switch c.verb { case .box: kind = .box; case .circle: kind = .circle; case .arrow: kind = .arrow; case .step: kind = .step; default: kind = .point }
        var m: Marker
        if let e = a.element {
            m = Marker(kind: kind, x: e.x, y: e.y, w: e.w, h: e.h, imageWidth: width, imageHeight: height)
        } else {
            m = Marker(kind: kind, x: a.x ?? 0, y: a.y ?? 0, w: a.w ?? 0, h: a.h ?? 0, r: a.r ?? 0, x2: a.x2 ?? 0, y2: a.y2 ?? 0, imageWidth: width, imageHeight: height)
        }
        if c.verb == .step { m.number = Int(a.k ?? 0) }
        let label = spoken(a.label, max: ModelText.labelMax)
        m.label = label
        guard m.x.isFinite, m.y.isFinite else { return nil }
        let (ax, ay): (Double, Double)
        switch kind { case .box: (ax, ay) = (m.x + m.w / 2, m.y + m.h / 2); case .arrow: (ax, ay) = (m.x2, m.y2); default: (ax, ay) = (m.x, m.y) }
        let place = LocationPhrase.phrase(x: ax, y: ay, width: width, height: height, label: label.isEmpty ? nil : label, noun: nil, strings: strings)
        autoNumber += 1
        return .step(GuideStep(number: m.number, label: label, location: place, marker: m))
    }
}

/// The finished result of one reply: what to say, where to look, and the written answer.
public struct GuideAnswer: Equatable, Sendable {
    public var spoken: [String] = []
    public var steps: [GuideStep] = []
    public var written: String = ""
    public var summary: String = ""
    public var refusedLines = 0
    public var malformedLines = 0
    public var finished = false

    public init() {}

    public mutating func apply(_ e: ReplyEvent) {
        switch e {
        case .say(let t): if !t.isEmpty { spoken.append(t) }
        case .step(let s): if steps.count < 30 { steps.append(s) }
        case .answer(let t): written = t
        case .done(let t): summary = t; finished = true
        case .clear: steps = []
        case .refused: refusedLines += 1
        case .malformed: malformedLines += 1
        }
    }

    /// True when the reply gave the user nothing to read or hear.
    public var isEmpty: Bool { spoken.isEmpty && steps.isEmpty && written.isEmpty }

    /// The words of the answer for a list or for saving: the written answer, else the spoken sentences and the steps.
    public var plainText: String {
        if !written.isEmpty { return written }
        var lines = spoken
        for s in steps { lines.append(s.number > 0 ? "\(s.number). \(s.location)" : s.location) }
        return lines.joined(separator: "\n")
    }
}

/// Reads a whole reply (a convenience for the explain screen and for tests).
public enum GuideReply {
    public static func read(_ text: String, width: Double, height: Double, strings: LocationPhrase.Strings = .english) -> GuideAnswer {
        let r = GuideReplyReader(width: width, height: height, strings: strings)
        var a = GuideAnswer()
        for e in r.feed(text) + r.finish() { a.apply(e) }
        if a.isEmpty, !r.prose.isEmpty { a.written = UTF16Text.prefix(ModelText.clean(r.prose.joined(separator: "\n"), max: ModelText.answerMax), ModelText.answerMax) }
        return a
    }
}

extension LocationPhrase.Strings {
    /// The wording of `ios.where.*` in the language of `l`.
    public init(_ l: Localizer) {
        func g(_ k: String) -> String { l.t("ios.where.\(k)") }
        self.init(cell: [.topLeft: g("topLeft"), .top: g("top"), .topRight: g("topRight"), .left: g("left"), .middle: g("middle"),
                         .right: g("right"), .bottomLeft: g("bottomLeft"), .bottom: g("bottom"), .bottomRight: g("bottomRight")],
                  withNoun: g("withNoun"), withLabel: g("withLabel"), placeOnly: g("placeOnly"))
    }
}
