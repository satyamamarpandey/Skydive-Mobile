import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

/// `open "App"` (spec 9.3): the fast path first (an App Intent or a Shortcut bound to the name); else Cmd-Space, the name typed (lower-case
/// letters and digits, which need no Shift), a check by OCR that the top hit's label equals the app name, and Return. A top hit that is not
/// the app ends the action without pressing Return.
final class AppOpener {
    static let spotlightWaitMs = 1_500.0
    static let resultsWaitMs = 2_500.0
    /// The words of Spotlight's own interface that are never a result.
    static let interfaceWords: Set<String> = ["top hit", "siri suggestions", "suggestions", "applications", "apps", "search", "cancel", "clear", "siri knowledge", "spotlight"]

    let sender: Sender
    let planner: MovePlanner
    let frames: FrameProvider
    let clock: ControllerClock
    let screens: SensitiveScreens
    let fastPath: AppFastPath?
    var profile: HidProfile

    init(sender: Sender, planner: MovePlanner, frames: FrameProvider, clock: ControllerClock, screens: SensitiveScreens, fastPath: AppFastPath?, profile: HidProfile) {
        self.sender = sender; self.planner = planner; self.frames = frames; self.clock = clock; self.screens = screens; self.fastPath = fastPath; self.profile = profile
    }

    /// What is typed into Spotlight: the name, lower-case, letters and digits and single spaces only. Nil when the name has anything else.
    static func query(for name: String) -> String? {
        var out = ""
        var lastSpace = true
        for u in name.lowercased().unicodeScalars {
            if (u.value >= 0x61 && u.value <= 0x7A) || (u.value >= 0x30 && u.value <= 0x39) { out.unicodeScalars.append(u); lastSpace = false }
            else if u == " " || u == "\u{00A0}" { if !lastSpace { out += " "; lastSpace = true } }
            else { return nil }
        }
        while out.hasSuffix(" ") { out.removeLast() }
        return out.isEmpty ? nil : out
    }

    /// The first result row below the search field that is not one of Spotlight's own words. The field is the topmost row that reads exactly
    /// what was typed (it is lower-case; a result's label has its own capitals).
    static func topHit(in table: OcrTable, query: String) -> OcrRow? {
        let ordered = table.rows.sorted { ($0.line, $0.rect.x) < ($1.line, $1.rect.x) }
        let field = ordered.first { $0.name.trimmingCharacters(in: .whitespaces) == query }
        return ordered.first { r in
            if let f = field, r.rect.y < f.rect.maxY - 2 { return false }
            if r.name.trimmingCharacters(in: .whitespaces) == query { return false }
            return !interfaceWords.contains(MatchText.fold(r.name))
        }
    }

    private enum Verdict: Equatable { case none, match, mismatch(String) }

    private func verdict(_ f: ScreenFrame, query: String, name: String) -> Verdict {
        guard let hit = Self.topHit(in: f.table, query: query) else { return .none }
        return MatchText.fold(hit.name) == MatchText.fold(name) ? .match : .mismatch(hit.name)
    }

    /// Nil on success. `viaFastPath` tells the caller which route opened the app.
    func open(name: String, scope: ActionScope) async -> (failure: ControllerFailure?, viaFastPath: Bool) {
        if let fp = fastPath, await fp.open(appNamed: name) { return (nil, true) }
        if scope.isCancelled { return (.cancelled, false) }
        guard let q = Self.query(for: name) else {
            return (.notSupported("the name \"\(name)\" has characters that are not lower-case letters or digits, so it cannot be typed into Spotlight"), false)
        }
        guard let start = await planner.freshFrame(minSeq: -1, notBeforeMs: clock.nowMs - planner.config.maxFrameAgeMs) else { return (.noFreshFrame, false) }
        if screens.blocked(ocrText: start.table.texts) != nil { return (.screenChanged("a blocked screen is showing"), false) }

        for step in Keys.steps(for: .spotlight, profile: profile) {
            if let f = await sender.play(step, scope: scope, settleMaxMs: 600) { return (f, false) }
        }
        guard let shown = await frames.next(after: start.seq, capturedAtOrAfterMs: clock.nowMs + planner.config.frameLatencyMs, timeoutMs: Self.spotlightWaitMs),
              FrameDiff.changed(start, shown, minFraction: 0.01) else { return (.noEffect("Spotlight did not open"), false) }
        if screens.blocked(ocrText: shown.table.texts) != nil { return (.screenChanged("a blocked screen is showing"), false) }

        if let f = await sender.play(.text(q), scope: scope, settleMaxMs: Double(q.count * 20) + 1_000) { await dismiss(scope); return (f, false) }

        // The top hit must read as the app, on two frames in a row (the results draw in steps).
        var minSeq = shown.seq
        var notBefore = clock.nowMs + planner.config.frameLatencyMs
        let deadline = clock.nowMs + Self.resultsWaitMs
        var last: Verdict?
        while clock.nowMs < deadline {
            if scope.isCancelled { return (.cancelled, false) }
            guard let f = await frames.next(after: minSeq, capturedAtOrAfterMs: notBefore, timeoutMs: max(1, deadline - clock.nowMs)) else { break }
            minSeq = f.seq; notBefore = f.atMs
            if screens.blocked(ocrText: f.table.texts) != nil { await dismiss(scope); return (.screenChanged("a blocked screen is showing"), false) }
            let v = verdict(f, query: q, name: name)
            defer { last = v }
            guard v == last else { continue }
            switch v {
            case .none: continue
            case .match:
                if let fail = await sender.play(Keys.tap(Keys.enter), scope: scope, settleMaxMs: 600) { return (fail, false) }
                planner.noteMotionFinished()
                return (nil, false)
            case .mismatch(let other):
                await dismiss(scope)
                return (.screenChanged("the top hit in Spotlight is \"\(other)\", not \"\(name)\""), false)
            }
        }
        await dismiss(scope)
        return (.screenChanged("Spotlight showed no top hit for \"\(name)\""), false)
    }

    /// Escape, best effort: the failure that matters is the one already being returned.
    private func dismiss(_ scope: ActionScope) async {
        _ = await sender.play(Keys.tap(Keys.escape), scope: scope, settleMaxMs: 400)
    }
}
