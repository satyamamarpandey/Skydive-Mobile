import Foundation

// The vocabulary of ClauseStream (docs/REALTIME-VOICE-SPEC.md 3, 11.2): what goes in (timed recogniser and runner events), what comes out
// (timed events a driver turns into the calls that already exist), the config and the fake-able world. Plain data: nothing here can act.

/// The listening states of spec section 8.
public enum StreamState: String, Sendable, Equatable {
    case off = "OFF", listening = "LISTENING", hearing = "HEARING", acting = "ACTING", thinking = "THINKING", confirm = "CONFIRM", speaking = "SPEAKING"
}

/// `full` has a tail task for the model; `play` has none (V9).
public enum StreamFlavor: String, Sendable { case full, play }

public enum StreamPhase: String, Sendable, Equatable { case partial, final }

/// The id of a run that ended: a clause (its position in the utterance plus one) or the model's run of a tail.
public enum StreamRunID: Equatable, Sendable { case clause(Int), tail }

public struct StreamConfig: Sendable, Equatable {
    /// With the setting off the layer is exactly today's path: one clause, the whole transcript.
    public var stream: Bool
    /// Owner decision 1: on by default; a setting turns it off.
    public var earlyOpen: Bool
    /// End of utterance (`StableText`), clamped to 250 ... 600 ms; 0 means the default 350.
    public var stableMs: Double

    public init(stream: Bool = true, earlyOpen: Bool = true, stableMs: Double = 350) {
        self.stream = stream
        self.earlyOpen = earlyOpen
        self.stableMs = stableMs
    }
}

/// An app of the registry as the layer sees it: tier B needs exactly one app of that name, permitted and not sensitive.
public struct StreamApp: Sendable, Equatable {
    public var names: [String]
    public var permitted: Bool
    public var sensitive: Bool

    public init(names: [String], permitted: Bool = true, sensitive: Bool = false) {
        self.names = names
        self.permitted = permitted
        self.sensitive = sensitive
    }
}

/// What the platform's `NumberCommands` gives for a folded span (show/hide numbers, click N); `inv` is the line that undoes it.
public struct StreamNumberHit: Sendable, Equatable {
    public var kind: String
    public var line: String
    public var inv: String?

    public init(kind: String, line: String, inv: String? = nil) {
        self.kind = kind
        self.line = line
        self.inv = inv
    }
}

/// What `DeviceMatcher` gives for a folded span (R13): never early; a phrase with a text slot takes the rest of the utterance.
public struct StreamDeviceHit: Sendable, Equatable {
    public var line: String
    public var slot: Bool

    public init(line: String, slot: Bool = false) {
        self.line = line
        self.slot = slot
    }
}

/// Platform hooks and the registry. `numbers` and `device` get `fold(span)`; the layer reads no screen content.
public struct StreamWorld {
    public var screenWidth: Double
    public var screenHeight: Double
    public var apps: [StreamApp]
    public var numbers: ((String) -> StreamNumberHit?)?
    public var device: ((String) -> StreamDeviceHit?)?

    public init(screenWidth: Double = 360, screenHeight: Double = 800, apps: [StreamApp] = [],
                numbers: ((String) -> StreamNumberHit?)? = nil, device: ((String) -> StreamDeviceHit?)? = nil) {
        self.screenWidth = screenWidth
        self.screenHeight = screenHeight
        self.apps = apps
        self.numbers = numbers
        self.device = device
    }
}

/// A timed input. `rec` names the recognition a result belongs to (default: the current one); a retired id is dropped (R10).
public enum StreamInput: Sendable, Equatable {
    case listen
    case stopListening
    case touch
    case tick
    case partial(String, finalPrefix: String? = nil, unstableFrom: Int? = nil, rec: Int? = nil)
    case final(String, conf: Double? = nil, rec: Int? = nil)
    /// R12: a run could not start (`why`: service, confirm, latch, call). `confirm` also shows the state CONFIRM.
    case hold(on: Bool, why: String? = nil)
    /// Updraft speaks: R4 taint.
    case speaking(Bool)
    /// The app in front changed (undo only works in the app it ran in).
    case screen(app: String)
    /// The runner finished a clause (or the model's run of the tail).
    case done(StreamRunID, ok: Bool)
    /// The gate said confirm or refuse for a streamed clause: it did not run and waits for the final.
    case deferred(Int)
}

public enum StreamEvent: Equatable, Sendable {
    case state(StreamState)
    /// Start this clause through the existing door: `text` is the raw span the person said (R11), `line` the command the matcher produced.
    case commit(id: Int, text: String, kind: String, line: String, phase: StreamPhase)
    case deferred(Int)
    case done(StreamRunID, ok: Bool)
    case cancel(ids: [Int], why: String)
    case revisedAfterRun(Int)
    /// `why`: tainted, orphan, busy, stale, held.
    case drop(why: String)
    case control(StreamControl)
    case final(text: String, via: String?, lowConfidence: Bool)
    /// The first clause that is not local starts the tail task: the whole final transcript and the lines already run.
    case tail(task: String, prelude: [String])
    case notUnderstood(text: String, done: [String], refer: Bool)
}

public struct TimedStreamEvent: Equatable, Sendable {
    public let t: Double
    public let event: StreamEvent

    public init(t: Double, event: StreamEvent) {
        self.t = t
        self.event = event
    }
}

/// The kinds that may run before the final, by tier (5.1). `open` is tier B and needs `earlyOpen`.
public enum StreamAllowlist {
    public static let now: Set<String> = ["scroll", "page", "again", "clear", "undo"]
    public static let hold: Set<String> = ["back", "home", "numbers"]
    public static let open = "open"
    public static let all: Set<String> = now.union(hold).union([open])
}

/// The constants of spec 10.1.
public enum StreamConstants {
    public static let tickMs = 50.0
    public static let holdMs = 150.0
    public static let stableMs = 350.0
    public static let stableMinMs = 250.0
    public static let stableMaxMs = 600.0
    public static let closeHoldMs = 100.0
    public static let openHoldMs = 250.0
    public static let seenMin = 2
    public static let confMin = 0.5
    public static let maxClauses = 6
    public static let maxUtteranceChars = 300
    public static let undoWindowMs = 15_000.0
    public static let preludeMax = 6
    public static let preludeChars = 120
}
