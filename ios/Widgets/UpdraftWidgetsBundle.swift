import ActivityKit
import SwiftUI
import WidgetKit

@main
struct UpdraftWidgetsBundle: WidgetBundle {
    var body: some Widget {
        GuideLiveActivity()
    }
}

/// Phase I5 builds the real Lock Screen and Dynamic Island layouts and the Next / Repeat / Stop buttons.
struct GuideLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: GuideActivityAttributes.self) { context in
            Text(context.state.stepText)
                .padding()
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.center) {
                    Text(context.state.stepText)
                }
            } compactLeading: {
                Image(systemName: "questionmark.bubble")
            } compactTrailing: {
                Text("\(context.state.stepNumber)")
            } minimal: {
                Image(systemName: "questionmark.bubble")
            }
        }
    }
}
