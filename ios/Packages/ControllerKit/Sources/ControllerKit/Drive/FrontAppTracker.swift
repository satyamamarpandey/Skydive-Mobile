import Foundation
import GuideCore
import GateKit

/// The belief about which app is in front (docs/NATIVE-APPS-SPEC.md 9.4), wrapped so that the Actor, the Hands' observer and the frame
/// pipeline can share it. It is `GateKit.FrontAppBelief` and nothing else: Updraft opened an app itself, no frame since showed the Home
/// Screen, the App Switcher or an unexplained full-screen change, and the app's name or a known header was seen. Anything else is Unknown.
public final class FrontAppTracker: HandsObserver, @unchecked Sendable {
    private let lock = NSLock()
    private let belief: FrontAppBelief
    private let registry: @Sendable () -> DeclaredRegistry
    private var lastFrame: ScreenFrame?
    private var unexplained = false
    private var ownInFront = false

    /// Told (once per break) when the belief ended because the screen changed without an Updraft action: the person touched the phone, or
    /// something else took the screen. The session pauses on it (9.4: "Any touch on the screen during a run that the tracker sees as an
    /// unexpected screen change pauses the run").
    public var onUnexpectedChange: (@Sendable () -> Void)?

    public init(registry: @escaping @Sendable () -> DeclaredRegistry, screens: SensitiveScreens = .shared) {
        self.registry = registry
        self.belief = FrontAppBelief(screens: screens)
    }

    public var frontApp: FrontApp { lock.lock(); defer { lock.unlock() }; return ownInFront ? .unknown : belief.frontApp }

    /// The one thing about the front app that iOS does tell an app: whether it is the app itself. While Updraft's own screen is in front
    /// (or under Spotlight, Control Center or an alert: anything but the background) no other app is believed to be, whatever the screen
    /// reads; its frames prove nothing about another app (Updraft's own steps list says "Open Notes"); and when Updraft comes to the front
    /// during a belief, the belief ends. So the controller never acts in its own screens under another app's permissions: there, as with
    /// any unknown app, only `open` and `press home` run (spec 7.2 A3 "Updraft's own windows are protected", AT7).
    public func setOwnAppInFront(_ inFront: Bool) {
        lock.lock(); defer { lock.unlock() }
        if inFront, !ownInFront, belief.opened != nil { belief.ownAppShown() }
        ownInFront = inFront
    }
    public var isOwnAppInFront: Bool { lock.lock(); defer { lock.unlock() }; return ownInFront }
    public var brokenBy: String? { lock.lock(); defer { lock.unlock() }; return belief.brokenBy }

    public func reset() { lock.lock(); belief.reset(); lastFrame = nil; unexplained = false; lock.unlock() }

    // MARK: HandsObserver

    public func handsActed(atMs: Double) { lock.lock(); belief.updraftActed(atMs: atMs); lock.unlock() }

    public func handsOpened(appNamed name: String, atMs: Double) {
        lock.lock(); defer { lock.unlock() }
        // Only an app the person declared is ever believed in. A name that is not in the list leaves the belief Unknown.
        if case .app(let id)? = registry().resolveApp(name), let app = registry().app(id) { belief.updraftOpened(app, atMs: atMs) }
    }

    // MARK: frames

    /// Feeds one frame (every frame the broadcast delivers, in order).
    @discardableResult
    public func observe(_ frame: ScreenFrame) -> FrontApp {
        lock.lock()
        if ownInFront { lastFrame = frame; lock.unlock(); return .unknown }
        let had = belief.opened != nil
        let big = lastFrame.map { FrameDiff.changedFraction($0.luma, frame.luma) >= 0.5 } ?? false
        lastFrame = frame
        let r = belief.observe(FrameEvidence(table: frame.table, fullScreenChange: big, atMs: frame.atMs))
        let broke = had && belief.opened == nil && (belief.brokenBy ?? "").hasPrefix("the screen changed without")
        let callback = onUnexpectedChange
        lock.unlock()
        if broke { callback?() }
        return r
    }
}
