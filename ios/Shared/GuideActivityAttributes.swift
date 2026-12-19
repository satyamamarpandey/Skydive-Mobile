import ActivityKit
import Foundation

/// The Live Activity of a guide session. Static attributes never change; the content state is what updates.
/// Phase I5 fills in the layouts and the Next / Repeat / Stop intents.
struct GuideActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        /// The step the guide is on, in words ("Open Settings, then tap Personal Hotspot").
        var stepText: String
        var stepNumber: Int
        var isListening: Bool
    }

    var goal: String
}
