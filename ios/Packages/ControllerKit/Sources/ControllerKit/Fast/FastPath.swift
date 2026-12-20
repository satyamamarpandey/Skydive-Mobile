import Foundation
import GuideCore
import GateKit

// The fast path (docs/NATIVE-APPS-SPEC.md 9.3, 9.6, 12.4 phase I15). Two separate things share the name, and neither lets anything start a run:
//
//  1. **The Hands' fast path for `open`**: a Shortcut the *person* bound to an app by hand (Setup: "Open Notes" runs the Shortcut called "Open Notes").
//     It is tried before Spotlight, and it is reached only from `HidBridgeHands.perform`, that is only after the model's or the person's `open`
//     went through the gate, the device gate and the Actor (`DriveActor`): a fast-path action is as gated as any other. A Shortcut that did not
//     visibly open the app is not believed: the screen must have changed, shown no blocked screen, and read as that app, or the Spotlight route
//     runs as if there had been no Shortcut.
//  2. **App Intents and Shortcuts that point at Updraft** (`PrefillInbox`, `CommonAction`): they only *prefill* the task field or pick a workflow, in
//     Updraft's own screen, and the person taps Run. Like the guide app's "Start guide": nothing here starts a run, a workflow or the microphone.

// MARK: bindings

/// Which Shortcut opens which app, chosen by the person in Setup (a touch in Updraft's own UI). Stored locally; never read by a run except to
/// look one name up for an app the person already declared.
public final class ShortcutBindingStore: @unchecked Sendable {
    public static let storageKey = "updraft.controller.shortcuts.v1"
    public static let maxBindings = 30
    public static let maxNameLength = 60
    private let store: KeyValueStore
    private let lock = NSLock()

    public init(store: KeyValueStore) { self.store = store }

    /// App id to the Shortcut's name.
    public var bindings: [String: String] {
        lock.lock(); defer { lock.unlock() }
        return read()
    }

    private func read() -> [String: String] {
        guard let d = store.data(forKey: Self.storageKey), let m = try? JSONDecoder().decode([String: String].self, from: d) else { return [:] }
        return m.filter { Self.isValid(name: $0.value) }
    }

    public func shortcut(for appId: String) -> String? { bindings[appId] }

    /// False when the name is not one a Shortcut can have (empty, long, control or hidden characters) or the list is full.
    @discardableResult
    public func bind(appId: String, shortcut: String) -> Bool {
        let name = shortcut.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.isValid(name: name), !appId.isEmpty, appId.utf16.count <= 60 else { return false }
        lock.lock(); defer { lock.unlock() }
        var m = read()
        guard m[appId] != nil || m.count < Self.maxBindings else { return false }
        m[appId] = name
        store.set(try? JSONEncoder().encode(m), forKey: Self.storageKey)
        return true
    }

    public func unbind(appId: String) {
        lock.lock(); defer { lock.unlock() }
        var m = read(); m[appId] = nil
        store.set(m.isEmpty ? nil : try? JSONEncoder().encode(m), forKey: Self.storageKey)
    }

    public func clear() { lock.lock(); store.set(nil, forKey: Self.storageKey); lock.unlock() }

    static func isValid(name: String) -> Bool {
        !name.isEmpty && name.utf16.count <= maxNameLength && WorkflowText.isClean(name) && name == name.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

/// The only URL the fast path ever asks the system to open: `shortcuts://run-shortcut?name=...`. The scheme, the host and the one query item are
/// fixed; the name is percent-encoded so it cannot add another item, a fragment or a second URL.
public enum ShortcutURL {
    public static func run(_ name: String) -> String? {
        guard ShortcutBindingStore.isValid(name: name) else { return nil }
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        guard let q = name.addingPercentEncoding(withAllowedCharacters: allowed) else { return nil }
        return "shortcuts://run-shortcut?name=\(q)"
    }
}

public protocol ShortcutLaunching: Sendable {
    /// Asks the system to run a Shortcut by name. True when the request was handed over (not that the Shortcut worked: the screen says that).
    func run(shortcutNamed name: String) async -> Bool
}

// MARK: the Hands' fast path

public final class ShortcutFastPath: AppFastPath, @unchecked Sendable {
    public static let verifyWaitMs = 1_500.0
    /// At least this share of the screen must change (an app opening changes all of it; a banner or a keyboard does not).
    public static let minChange = 0.3
    private let bindings: ShortcutBindingStore
    private let registry: @Sendable () -> DeclaredRegistry
    private let launcher: ShortcutLaunching
    private let frames: FrameProvider
    private let clock: ControllerClock
    private let screens: SensitiveScreens
    private let perf: PerfSink?

    public init(bindings: ShortcutBindingStore, registry: @escaping @Sendable () -> DeclaredRegistry, launcher: ShortcutLaunching, frames: FrameProvider,
                clock: ControllerClock, screens: SensitiveScreens = .shared, perf: PerfSink? = nil) {
        self.bindings = bindings; self.registry = registry; self.launcher = launcher; self.frames = frames; self.clock = clock; self.screens = screens; self.perf = perf
    }

    public func open(appNamed name: String) async -> Bool {
        let reg = registry()
        // Only an app the person declared, and only one they bound a Shortcut to: anything else is for Spotlight, which checks what it opens.
        guard case .app(let id)? = reg.resolveApp(name), let app = reg.app(id), let shortcut = bindings.shortcut(for: id), ShortcutURL.run(shortcut) != nil else { return false }
        guard let before = frames.newest(), screens.blocked(ocrText: before.table.texts) == nil else { return false }
        let timer = PerfTimer(clock)
        let launchedAt = clock.nowMs
        guard await launcher.run(shortcutNamed: shortcut) else { timer.finish(.fastPath, ok: false, into: perf); return false }
        var minSeq = before.seq
        var notBefore = launchedAt
        let deadline = launchedAt + Self.verifyWaitMs
        while clock.nowMs < deadline {
            guard let f = await frames.next(after: minSeq, capturedAtOrAfterMs: notBefore, timeoutMs: max(1, deadline - clock.nowMs)) else { break }
            minSeq = f.seq; notBefore = f.atMs
            if screens.blocked(ocrText: f.table.texts) != nil { timer.finish(.fastPath, ok: false, into: perf); return false }
            guard FrameDiff.changedFraction(before.luma, f.luma) >= Self.minChange else { continue }
            if Self.reads(as: app, f.table) { timer.finish(.fastPath, ok: true, into: perf); return true }
        }
        timer.finish(.fastPath, ok: false, into: perf)
        return false
    }

    /// The app's name, or one of its known headers, is on screen.
    static func reads(as app: DeclaredApp, _ t: OcrTable) -> Bool {
        let want = app.headers.map { MatchText.fold($0) }.filter { !$0.isEmpty }
        return t.rows.contains { r in let n = MatchText.fold(r.name); return want.contains { n.contains($0) } }
    }
}

// MARK: Shortcuts and App Intents that only prefill

/// What the common-action intents can ask for. Each is a phrase the person's own instant matcher knows (`InstantMatcher`), so a run started from
/// it needs no model and takes the same path as the person saying it.
public enum CommonAction: String, CaseIterable, Sendable {
    case goHome, goBack, scrollDown, scrollUp

    /// The task text put in the field.
    public var phrase: String {
        switch self {
        case .goHome: return "go home"
        case .goBack: return "go back"
        case .scrollDown: return "scroll down"
        case .scrollUp: return "scroll up"
        }
    }

    /// The verb (and key) the phrase must come to; a test checks it against the matcher. The App Switcher has no instant phrase, so it is not
    /// offered here: it stays a model-planned `press recents` (spec question in the ControllerKit README).
    public var verb: String { self == .goHome || self == .goBack ? "press" : "scroll" }
    public var key: String? { self == .goHome ? "home" : self == .goBack ? "back" : nil }
}

public struct PrefillRequest: Equatable, Sendable {
    public enum Kind: Equatable, Sendable {
        /// Text for the task field.
        case task(String)
        /// A workflow to show with its inputs, to be run by a tap.
        case workflow(id: String)
    }
    public let kind: Kind
    public let postedAtMs: Double
}

/// A Shortcut, Siri or an App Intent asked Updraft to get ready. This is all they can do: put a short text in the task field or pick a workflow, and
/// open the app. The request has no way to start anything: it carries no mode, no confirmation, no permission and no origin, it expires after five
/// minutes, and it is read once. A run starts only from the person's tap on Run in Updraft's own screen or from their voice (A14).
public final class PrefillInbox: @unchecked Sendable {
    public static let ttlMs = 300_000.0
    public static let maxTaskChars = 300
    private let lock = NSLock()
    private var request: PrefillRequest?

    public init() {}

    /// Cleans the text the way the field would: one line, no control or hidden characters, at most 300. False when nothing is left.
    @discardableResult
    public func post(task: String, nowMs: Double) -> Bool {
        let clean = Self.clean(task)
        guard !clean.isEmpty else { return false }
        set(PrefillRequest(kind: .task(clean), postedAtMs: nowMs))
        return true
    }

    @discardableResult
    public func post(open appName: String, nowMs: Double) -> Bool { post(task: "open \(appName)", nowMs: nowMs) }

    public func post(_ action: CommonAction, nowMs: Double) { set(PrefillRequest(kind: .task(action.phrase), postedAtMs: nowMs)) }

    @discardableResult
    public func post(workflowId id: String, nowMs: Double) -> Bool {
        guard WorkflowCodec.isValidId(id) else { return false }
        set(PrefillRequest(kind: .workflow(id: id), postedAtMs: nowMs))
        return true
    }

    private func set(_ r: PrefillRequest) { lock.lock(); request = r; lock.unlock() }

    /// The request, once. Nil when there is none or it has expired.
    public func take(nowMs: Double) -> PrefillRequest? {
        lock.lock(); defer { lock.unlock() }
        defer { request = nil }
        guard let r = request, nowMs - r.postedAtMs <= Self.ttlMs, nowMs >= r.postedAtMs else { return nil }
        return r
    }

    public func discard() { lock.lock(); request = nil; lock.unlock() }

    static func clean(_ s: String) -> String {
        var out = String.UnicodeScalarView()
        var lastSpace = true
        for u in s.unicodeScalars {
            switch u.properties.generalCategory {
            case .control, .lineSeparator, .paragraphSeparator, .spaceSeparator:
                if !lastSpace { out.append(" "); lastSpace = true }
            case .format, .surrogate, .privateUse, .unassigned: continue
            default: out.append(u); lastSpace = false
            }
        }
        var t = String(out)
        while t.hasSuffix(" ") { t.removeLast() }
        return UTF16Text.prefix(t, maxTaskChars).trimmingCharacters(in: .whitespaces)
    }
}
