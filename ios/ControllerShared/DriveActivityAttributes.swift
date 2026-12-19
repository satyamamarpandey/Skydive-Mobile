import ActivityKit
import ControllerKit
import Foundation

/// The Live Activity of a drive session. The static attributes never change; the content state is `DriveActivityState` from ControllerKit
/// (already worded, under the 4 KB limit, tested on Linux). Shared by the controller app (which starts and updates it) and its widget
/// extension (which draws it). Not compiled locally; verified only by the macOS workflow.
struct DriveActivityAttributes: ActivityAttributes {
    typealias ContentState = DriveActivityState
    var task: String
}
