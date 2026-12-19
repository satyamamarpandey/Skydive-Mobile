import ActivityKit
import Foundation
import GuideCore

/// The Live Activity of a guide session. The static attributes never change; the content state is `GuideActivityState` from
/// GuideCore (already in the user's language, encoded under the 4 KB limit, tested on Linux). Shared by the app (which starts
/// and updates the activity) and the widget extension (which draws it).
/// Not compiled locally; verified only by the macOS workflow.
struct GuideActivityAttributes: ActivityAttributes {
    typealias ContentState = GuideActivityState

    /// The goal the user gave, cut to `GuideActivityLimits.goalMax`.
    var goal: String
}
