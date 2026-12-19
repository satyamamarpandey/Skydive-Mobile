import AppIntents

/// "Ask Updraft": opens the app so the person can say or type a question. The full intent set
/// (ExplainScreenshot, StartGuide, StopGuide, Next, Repeat) is phase I6. No intent changes settings, keys or consent.
struct AskUpdraftIntent: AppIntent {
    static let title: LocalizedStringResource = "Ask Updraft"
    static let openAppWhenRun = true

    @Parameter(title: "Question")
    var question: String?

    func perform() async throws -> some IntentResult {
        .result()
    }
}

struct UpdraftShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: AskUpdraftIntent(),
            phrases: ["Ask \(.applicationName)", "Open \(.applicationName)"],
            shortTitle: "Ask Updraft",
            systemImageName: "questionmark.bubble"
        )
    }
}
