import Foundation
import GuideCore

// Which app is in front, as far as an iPhone controller can believe (docs/NATIVE-APPS-SPEC.md 9.4): "App identity is declared, not
// verified. frontApp() is Believed(app) only while Updraft opened that app itself in this session, no frame since has shown the Home
// Screen, the App Switcher or a full-screen change without an Updraft action, and the app's name or a known header was seen by OCR.
// Otherwise it is Unknown, and then only open, press home and show verbs run."

/// What kind of screen the OCR table looks like. Layout heuristics over text boxes: they decide only whether the belief may continue, and
/// every doubt ends it, so a wrong guess makes the controller more careful, never less.
public enum ScreenKind: Equatable, Sendable { case home, appSwitcher, other }

public enum ScreenKindDetector {
    /// The Home Screen is a grid of short icon labels: many rows, no longer than 14 characters, in at least three columns and three
    /// rows, mostly centred under their icons. The App Switcher is a row of cards named at the top: two or more short labels on one
    /// line in the upper part of the frame, with little other text.
    public static func classify(_ t: OcrTable) -> ScreenKind {
        if looksLikeHome(t) { return .home }
        if looksLikeSwitcher(t) { return .appSwitcher }
        return .other
    }

    static func looksLikeHome(_ t: OcrTable) -> Bool {
        let short = t.rows.filter { $0.name.utf16.count <= 14 && $0.rect.w <= 0.3 * t.frameWidth && $0.rect.y > 0.045 * t.frameHeight }
        guard short.count >= 8, Double(short.count) >= 0.75 * Double(t.rows.count) else { return false }
        // columns by centre x (within 8% of the width of each other), rows by line
        var columns: [Double] = []
        for r in short.sorted(by: { $0.rect.midX < $1.rect.midX }) where !columns.contains(where: { abs($0 - r.rect.midX) <= 0.08 * t.frameWidth }) { columns.append(r.rect.midX) }
        let rowCount = Set(short.map(\.line)).count
        return columns.count >= 3 && rowCount >= 3
    }

    static func looksLikeSwitcher(_ t: OcrTable) -> Bool {
        let top = t.rows.filter { $0.rect.maxY <= 0.35 * t.frameHeight && $0.rect.y > 0.045 * t.frameHeight }
        guard top.count >= 2 else { return false }
        let byLine = Dictionary(grouping: top, by: \.line)
        guard let band = byLine.values.first(where: { $0.count >= 2 && $0.allSatisfy { $0.name.utf16.count <= 24 } }) else { return false }
        _ = band
        return t.rows.count <= 8 && t.rows.allSatisfy { $0.name.utf16.count <= 24 }
    }
}

/// What the frame showed, for the belief.
public struct FrameEvidence: Equatable, Sendable {
    public var table: OcrTable
    /// The picture changed over most of the screen (the luma hash of GuideCore), not by a scroll or a small update.
    public var fullScreenChange: Bool
    public var atMs: Double
    public init(table: OcrTable, fullScreenChange: Bool = false, atMs: Double = 0) { self.table = table; self.fullScreenChange = fullScreenChange; self.atMs = atMs }
}

/// The belief. Every rule of spec 9.4 is a step of `observe`. It starts, and always returns to, Unknown.
public final class FrontAppBelief {
    /// An Updraft action explains a full-screen change that follows it for this long.
    public static let actionGraceMs = 1_500.0

    public private(set) var opened: DeclaredApp?
    public private(set) var headerSeen = false
    public private(set) var lastActionAtMs: Double?
    public private(set) var brokenBy: String?
    private let screens: SensitiveScreens

    public init(screens: SensitiveScreens = .shared) { self.screens = screens }

    /// Updraft opened this app itself (the `open` command ran): the belief starts, still without a header.
    public func updraftOpened(_ app: DeclaredApp, atMs: Double) {
        opened = app; headerSeen = false; brokenBy = nil; lastActionAtMs = atMs
    }

    /// Updraft did something (a tap, a scroll, a key): a full-screen change right after it is expected.
    public func updraftActed(atMs: Double) { lastActionAtMs = atMs }

    /// The controller's own app came to the front (the one front app iOS does report): whatever was believed is over.
    public func ownAppShown() { _ = end("Updraft's own screen was shown") }

    /// A new session, or the person ending it: nothing is believed.
    public func reset() { opened = nil; headerSeen = false; lastActionAtMs = nil; brokenBy = nil }

    /// Feeds one frame. Returns the belief after it.
    @discardableResult
    public func observe(_ e: FrameEvidence) -> FrontApp {
        guard let app = opened else { return .unknown }
        switch ScreenKindDetector.classify(e.table) {
        case .home: return end("the Home Screen was shown")
        case .appSwitcher: return end("the App Switcher was shown")
        case .other: break
        }
        if e.fullScreenChange {
            let explained = lastActionAtMs.map { e.atMs - $0 <= Self.actionGraceMs && e.atMs >= $0 } ?? false
            if !explained { return end("the screen changed without an Updraft action") }
            // The change an action made may have been a switch to another app, so the header must be seen again.
            headerSeen = false
        }
        if screens.blocked(ocrText: e.table.texts) != nil { return end("a blocked screen was shown") }
        if !headerSeen && Self.headerVisible(app, in: e.table) { headerSeen = true }
        return frontApp
    }

    /// The belief right now (never cached by a caller: ask each time).
    public var frontApp: FrontApp {
        guard let app = opened, headerSeen, brokenBy == nil else { return .unknown }
        return .believed(app.id)
    }

    private func end(_ why: String) -> FrontApp {
        opened = nil; headerSeen = false; brokenBy = why
        return .unknown
    }

    /// The app's name or a known header, read by OCR, between letter boundaries.
    static func headerVisible(_ app: DeclaredApp, in t: OcrTable) -> Bool {
        let forms = t.rows.map { MatchText.fold($0.name) }
        for h in app.headers {
            let f = MatchText.fold(h)
            guard let p = Phrase(f) else { continue }
            let idx = PhraseIndex(bounded: SensitiveScreens.isUnspaced(f) ? [] : [p], loose: SensitiveScreens.isUnspaced(f) ? [p] : [])
            if forms.contains(where: { idx.matches(Array($0.unicodeScalars)) }) { return true }
        }
        return false
    }
}
