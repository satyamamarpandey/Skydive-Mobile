import Foundation

// The optional Picture-in-Picture pointer (docs/NATIVE-APPS-SPEC.md 8.6, phase I8). While a session runs, a small floating
// window shows the newest annotated picture and the words for where to look. It is behind a setting that is off until the user
// turns it on (the first submission ships it off; ship it on only if App Review accepts it). AVKit code is a thin shell around
// this file: it draws what `PipPlan` says and stops when `PipPolicy` says so.

public enum PipPolicy {
    public enum Verdict: Equatable, Sendable {
        case show
        /// The setting is off. The default.
        case offBySetting
        case notSupported
        case noSession
        case noPicture
    }

    /// Whether the window may be up right now. Everything must hold: the user turned it on, the device supports it, a session
    /// is running (not ended), and there is a marked picture to show.
    public static func verdict(settings: AppSettings, snapshot: SessionSnapshot, hasReplay: Bool, supported: Bool) -> Verdict {
        if !settings.pipPointer { return .offBySetting }
        if !supported { return .notSupported }
        switch snapshot.phase {
        case .idle, .ended, .awaitingConsent, .awaitingBroadcast: return .noSession
        default: break
        }
        return hasReplay ? .show : .noPicture
    }

    /// The window must close (not just stay idle) when the setting goes off or the session ends.
    public static func mustClose(settings: AppSettings, snapshot: SessionSnapshot) -> Bool {
        if !settings.pipPointer { return true }
        if case .ended = snapshot.phase { return true }
        return snapshot.phase == .idle
    }
}

/// What to draw in the window.
public struct PipPlan: Equatable, Sendable {
    public struct Mark: Equatable, Sendable {
        public var kind: Marker.Kind
        /// Centre of the mark in output pixels.
        public var x: Double
        public var y: Double
        public var number: Int
        /// Output pixels; 0 for a point.
        public var w: Double
        public var h: Double
    }

    public var width: Int
    public var height: Int
    public var marks: [Mark]
    /// "the Personal Hotspot row, near the top": drawn under the picture and used as the window's accessibility text.
    public var caption: String
    /// Changes when something visible changes; the app redraws only then, so the window costs nothing while the guide waits.
    public var signature: Int

    /// The window is small: at most 360 px on the long side, which keeps the frame buffers it needs under 0.5 MB.
    public static let maxEdge = 360

    public static func make(_ replay: ReplayItem, caption: String) -> PipPlan? {
        let f = replay.frame
        guard f.width > 0, f.height > 0 else { return nil }
        let out = ScalePlan.fit(width: f.width, height: f.height, maxEdge: maxEdge)
        guard out.width > 0, out.height > 0 else { return nil }
        let sx = Double(out.width) / Double(f.width), sy = Double(out.height) / Double(f.height)
        var marks: [Mark] = []
        for st in replay.steps.prefix(8) {
            let m = st.marker
            let cx = m.kind == .box ? m.x + m.w / 2 : (m.kind == .arrow ? m.x2 : m.x)
            let cy = m.kind == .box ? m.y + m.h / 2 : (m.kind == .arrow ? m.y2 : m.y)
            marks.append(Mark(kind: m.kind, x: min(max(0, cx * sx), Double(out.width)), y: min(max(0, cy * sy), Double(out.height)),
                              number: m.number, w: m.kind == .box ? m.w * sx : 0, h: m.kind == .box ? m.h * sy : 0))
        }
        let cap = ModelText.clean(caption, max: GuideActivityLimits.stepMax)
        var h = Hasher()
        h.combine(f.jpeg.count); h.combine(f.jpeg.prefix(32).map { Int($0) }); h.combine(out.width); h.combine(cap)
        for m in marks { h.combine(m.kind.rawValue); h.combine(Int(m.x.rounded())); h.combine(Int(m.y.rounded())); h.combine(m.number) }
        return PipPlan(width: out.width, height: out.height, marks: marks, caption: cap, signature: h.finalize())
    }
}

/// Redraws only when the plan changed.
public struct PipRedrawGate: Sendable {
    private var last: Int?
    public init() {}
    public mutating func shouldDraw(_ plan: PipPlan) -> Bool {
        if last == plan.signature { return false }
        last = plan.signature; return true
    }
    public mutating func reset() { last = nil }
}
