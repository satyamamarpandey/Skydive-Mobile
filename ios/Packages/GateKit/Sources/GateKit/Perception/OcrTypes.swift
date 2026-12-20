import Foundation
import GuideCore

// The OCR element table of the iPhone controller (docs/NATIVE-APPS-SPEC.md 9.2). Vision reads the pixels (in the app, never in the
// broadcast extension); everything after that, from boxes to rows, is here, pure and tested on fixture boxes.

/// One text box as the recogniser returns it, in frame pixels (y down, origin at the top left).
public struct OcrBox: Equatable, Sendable {
    public var text: String
    public var rect: PixelRect
    /// 0 to 1.
    public var confidence: Double
    public init(text: String, rect: PixelRect, confidence: Double = 1) { self.text = text; self.rect = rect; self.confidence = confidence }

    /// From Vision's `VNRecognizedTextObservation.boundingBox`: normalised, origin at the **bottom** left. The only place that flips y.
    public static func fromVision(text: String, confidence: Double, x: Double, y: Double, width: Double, height: Double, frameWidth: Double, frameHeight: Double) -> OcrBox {
        OcrBox(text: text, rect: PixelRect(x: x * frameWidth, y: (1 - y - height) * frameHeight, w: width * frameWidth, h: height * frameHeight), confidence: confidence)
    }
}

public enum TextDirection: String, Sendable { case ltr, rtl }

/// How likely it is that tapping a row does something, from layout alone (no roles exist on an OCR surface). A hint for the model's
/// choice and for the planner; the gate never relies on it.
public enum Tappable: Int, Comparable, Sendable {
    case unlikely = 0, possible, likely
    public static func < (a: Tappable, b: Tappable) -> Bool { a.rawValue < b.rawValue }
}

/// A row of the OCR table: one run of text on one line.
public struct OcrRow: Equatable, Sendable {
    public var id: Int
    public var name: String
    public var rect: PixelRect
    /// The line (a band of the screen) the row sits on, counted from the top, from 0.
    public var line: Int
    public var direction: TextDirection
    public var tappable: Tappable
    /// The weakest confidence of the boxes that make the row.
    public var confidence: Double

    /// The row as the element table prints it: `#id text "name" @ x,y wxh`. Fidelity `OCR` has no roles, so every row is `text`.
    public var element: Element {
        Element(id: id, role: "text", name: name, x: rect.x.rounded(), y: rect.y.rounded(), w: rect.w.rounded(), h: rect.h.rounded())
    }

    /// The row as the gate reads a target.
    public var gateElement: GateElement { GateElement(id: id, role: "text", name: name, x: rect.x.rounded(), y: rect.y.rounded(), w: rect.w.rounded(), h: rect.h.rounded()) }
}

/// The table of one frame.
public struct OcrTable: Equatable, Sendable {
    public var rows: [OcrRow]
    public var frameWidth: Double
    public var frameHeight: Double
    /// Rows or characters were dropped to stay inside the caps (120 rows, 8,000 characters; spec 6.7).
    public var truncated: Bool
    /// The direction most of the frame's text runs in.
    public var direction: TextDirection
    /// Text the recogniser read that is **not** in `rows`: rows dropped by the caps, the uncut form of a name that was cut, and boxes that
    /// were too faint or too small to become a row. The model and the planner never see it; the blocked-screen rule does (`texts`), so a
    /// screen crowded with text cannot push a passcode, payment or permission marker out of what is checked (security review of I10 to I16).
    public var unlisted: [String] = []

    public var elements: [Element] { rows.map(\.element) }
    public func row(_ id: Int) -> OcrRow? { rows.first { $0.id == id } }

    /// Every text of the frame, for the blocked-screen rule (spec 9.4): the rows, and what the caps and the cleaning left out of them.
    /// Never the input of a prompt: the model gets `elements`.
    public var texts: [String] { rows.map(\.name) + unlisted }

    /// The text a target is judged by (spec 9.4: "classify runs on the OCR text inside the target box and its line"): its own text, the
    /// rest of its line, and any row within `radius` pixels of its box, in reading order, each once.
    public func nearbyText(forRow id: Int, radius: Double = OcrLayout.nearbyRadius) -> String {
        guard let r = row(id) else { return "" }
        var parts: [String] = []
        for o in rows where o.id == r.id || o.line == r.line || o.rect.distance(to: r.rect) <= radius { parts.append(o.name) }
        return parts.joined(separator: " ")
    }

    /// The text a click at a point is judged by: the row under it (or the nearest within `radius`), like `nearbyText(forRow:)`.
    public func nearbyText(at p: PixelPoint, radius: Double = OcrLayout.nearbyRadius) -> String {
        guard let r = rowAt(p, radius: radius) else { return "" }
        return nearbyText(forRow: r.id, radius: radius)
    }

    /// The row whose box holds the point, else the nearest box within `radius`, else nil.
    public func rowAt(_ p: PixelPoint, radius: Double = OcrLayout.nearbyRadius) -> OcrRow? {
        if let r = rows.filter({ $0.rect.contains(p) }).min(by: { $0.rect.w * $0.rect.h < $1.rect.w * $1.rect.h }) { return r }
        let near = rows.map { ($0, $0.rect.distance(to: PixelRect(x: p.x, y: p.y, w: 0, h: 0))) }.filter { $0.1 <= radius }.min { $0.1 < $1.1 }
        return near?.0
    }

    /// The row a command named by text lands on: the best match for `name`, folded; nil when none or when two rows tie.
    public func row(named name: String) -> OcrRow? {
        let want = MatchText.fold(name)
        if want.isEmpty { return nil }
        let exact = rows.filter { JS.same(MatchText.fold($0.name), want) }
        if exact.count == 1 { return exact[0] }
        if exact.count > 1 { return nil }
        let part = rows.filter { MatchText.fold($0.name).containsScalars(want) }
        return part.count == 1 ? part[0] : nil
    }
}
