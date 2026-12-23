import Foundation
import GateKit

// What the controller shows while a sentence is being said (docs/REALTIME-VOICE-SPEC.md 8, 8.1): the live text, each clause with its state, and
// one short note. It is shown in Updraft's own screen only. It is never written to a log, a file or a notification (R8), and it is cleared
// 1.5 s after the sentence ends. Plain data: the app turns it into views.

public struct CaptionClause: Equatable, Sendable {
    public enum Status: Equatable, Sendable { case running, done, failed, waiting }
    public var id: Int
    public var text: String
    public var status: Status
    public init(id: Int, text: String, status: Status) { self.id = id; self.text = text; self.status = status }
}

public enum CaptionNote: Equatable, Sendable {
    /// "I may have misheard": the recogniser's confidence was low.
    case misheard
    /// Something ran and then the recogniser changed its mind about the words: what ran is named, nothing was undone or run twice.
    case revisedAfterRun(String)
    /// An utterance while a run was going: dropped, said so.
    case busy
    /// The sentence was not run because a run could not start (a confirmation was up, or the controller is not ready).
    case held(String)
    /// The part that no command covers.
    case notUnderstood(String)
    /// A clause failed: the rest of the sentence was not run.
    case failed(String)

    /// The sentence the controller shows (English, like the rest of the controller until it is localised).
    public var text: String {
        switch self {
        case .misheard: return "I may have misheard."
        case .revisedAfterRun(let t): return "Done before the text changed: \(t)"
        case .busy: return "Busy. Say stop to interrupt."
        case .held(let why): return why.isEmpty ? "Not run: wait for the current step." : "Not run: \(why)"
        case .notUnderstood(let t): return "I can't do this part here: \(t)"
        case .failed(let t): return "That part did not work: \(t). The rest was not run."
        }
    }
}

public struct StreamCaption: Equatable, Sendable {
    public var state: StreamState = .off
    /// What the person is saying right now, as the recogniser reports it.
    public var text = ""
    public var clauses: [CaptionClause] = []
    /// The words that had not run were cancelled (stop, cancel, a touch, a failed clause).
    public var struck = false
    public var note: CaptionNote?
    public init() {}

    /// The line under the live text: "Listening", "Hearing", "Working", ... (section 8).
    public var stateText: String {
        switch state {
        case .off: return ""
        case .listening: return "Listening"
        case .hearing: return "Hearing"
        case .acting: return "Working"
        case .thinking: return "Working on it"
        case .confirm: return "Waiting for you"
        case .speaking: return "Speaking"
        }
    }
}
