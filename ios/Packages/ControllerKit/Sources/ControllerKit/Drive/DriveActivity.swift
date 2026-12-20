import Foundation
import GuideCore
import GateKit

// What the Live Activity of a drive session shows (docs/NATIVE-APPS-SPEC.md 9.4: "Confirmation on iPhone: shown on the Live Activity and
// spoken"; 12.4 I14: "confirmation on the Live Activity with number"), without ActivityKit. The widget draws only what is in
// `DriveActivityState`; every word is already prepared here. The number of a confirmation is shown on the screen and is not part of any text
// that is spoken (`DriveUI.speak` never gets it). The one button on the activity is **Stop**: a Live Activity button can be pressed by the
// pointer, so Allow is never offered there (6.4 rule 2, 9.4).

public struct DriveActivityState: Codable, Hashable, Sendable {
    public enum Status: String, Codable, Hashable, Sendable { case thinking, working, confirming, paused, stopped, done, blocked, error }

    public var status: Status
    /// One line: what the controller is doing, or what the person must do.
    public var headline: String
    /// What it is about to do, as the confirmation reads (`describe`), or the last step. Cut, never model text beyond `describe`.
    public var detail: String
    /// The two-digit number of a confirmation that the number may answer; empty otherwise (a pay or credentials confirmation shows none).
    public var code: String
    /// How to answer, in a sentence.
    public var howToAnswer: String
    public var stepNumber: Int
    public var modeText: String
    public var stopLabel: String
    /// Shown by the widget when the app stopped refreshing the activity.
    public var staleText: String

    public init(status: Status, headline: String, detail: String = "", code: String = "", howToAnswer: String = "", stepNumber: Int = 0, modeText: String = "", stopLabel: String = "Stop", staleText: String = "Open Updraft to continue") {
        self.status = status; self.headline = headline; self.detail = detail; self.code = code; self.howToAnswer = howToAnswer
        self.stepNumber = stepNumber; self.modeText = modeText; self.stopLabel = stopLabel; self.staleText = staleText
    }

    /// An activity is only worth showing while a run is going on or just ended.
    public var isFinal: Bool { switch status { case .stopped, .done, .blocked, .error: return true; default: return false } }
}

public enum DriveActivityContent {
    /// ActivityKit refuses static attributes plus state above 4,096 bytes. Stay under 3,000.
    public static let maxEncodedBytes = 3_000
    public static let detailMax = 160
    /// Room for a whole text to type (120 characters), its quotes and "written by the model".
    public static let typeDetailMax = 200
    public static let headlineMax = 80

    /// The state for a snapshot. `nil` while idle (no activity).
    public static func make(_ s: DriveSnapshot) -> DriveActivityState? {
        let mode = s.mode == .dryRun ? "Dry run" : "Drive"
        func cut(_ t: String, _ n: Int) -> String { UTF16Text.prefix(MatchText.displayText(t), n) }
        switch s.phase {
        case .idle: return nil
        case .thinking: return DriveActivityState(status: .thinking, headline: "Thinking", detail: cut(s.stepText, detailMax), stepNumber: s.step, modeText: mode)
        case .working: return DriveActivityState(status: .working, headline: "Working", detail: cut(s.stepText, detailMax), stepNumber: s.step, modeText: mode)
        case .awaitingConfirmation:
            guard let c = s.confirmation else { return DriveActivityState(status: .confirming, headline: "Waiting for you", stepNumber: s.step, modeText: mode) }
            var how: [String] = []
            let boardOnly = c.boardButtonOnly
            if boardOnly { how.append("Press the button on the board once. Nothing else can allow this.") }
            else {
                if c.channels.contains(.spokenNumber) { how.append("Say the number") }
                if c.channels.contains(.boardButton) { how.append("press the board's button once") }
                if c.channels.contains(.touch) { how.append("touch Allow in Updraft") }
            }
            let sentence = boardOnly ? how.joined() : (how.isEmpty ? "" : how.joined(separator: ", or ").prefix(1).uppercased() + how.joined(separator: ", or ").dropFirst() + ". Say no to cancel.")
            let why = c.modelWritten ? " The text was written by the model." : ""
            // A text to type is shown whole (the Actor refuses to ask for more than `DriveActor.maxShownTypeChars` characters the person did
            // not write): `describe` cuts it at 40, and allowing a text on its first 40 characters is not allowing the text.
            let what = c.preview.isEmpty || c.description.contains(c.preview) ? c.description : "Type \"\(c.preview)\""
            return DriveActivityState(status: .confirming, headline: boardOnly ? "Allow this? Board button only" : "Allow this?", detail: cut(what + why, typeDetailMax),
                                      code: boardOnly || !c.channels.contains(.spokenNumber) ? "" : c.code, howToAnswer: cut(sentence, 120), stepNumber: s.step, modeText: mode)
        case .paused(let why): return DriveActivityState(status: .paused, headline: "Paused", detail: cut(why, detailMax), howToAnswer: "Open Updraft and tap Resume, or Stop.", stepNumber: s.step, modeText: mode)
        case .done: return DriveActivityState(status: .done, headline: "Done", stepNumber: s.step, modeText: mode)
        case .stopped(let r): return DriveActivityState(status: .stopped, headline: "Stopped", detail: cut(r.message, detailMax), stepNumber: s.step, modeText: mode)
        case .blocked: return DriveActivityState(status: .blocked, headline: "Stopped for safety", detail: cut(s.stepText, detailMax), stepNumber: s.step, modeText: mode)
        case .error(let m): return DriveActivityState(status: .error, headline: "Stopped", detail: cut(m, detailMax), stepNumber: s.step, modeText: mode)
        }
    }

    public static func encodedSize(_ s: DriveActivityState) -> Int { (try? JSONEncoder().encode(s).count) ?? Int.max }
}
