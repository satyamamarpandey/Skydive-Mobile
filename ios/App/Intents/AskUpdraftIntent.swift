import AppIntents
import Foundation
import GuideCore

/// The App Intents and Shortcuts (docs/NATIVE-APPS-SPEC.md 8.4, phase I6). Every decision is in GuideCore (`IntentRouter`,
/// `IntentGate`, `ScreenshotIntentRunner`, `PendingIntentStore`; tested on Linux). These structs only translate AppIntents types.
///
/// The rules they keep: no intent changes settings, keys, provider or consent; an intent never sends a picture or a question to a
/// host the user has not allowed (it says what is missing and queues the consent sheet instead); what an intent hands to the app
/// is a short cleaned goal that expires after two minutes. The guide never taps or types in another app, so there is no intent
/// that does. Not compiled locally; verified only by the macOS workflow. Likeliest first-compile slips: the `@Parameter` and
/// `IntentFile` shapes, `ReturnsValue<String>`, and the `AppShortcut` phrase rules (each phrase must contain `\(.applicationName)`).

/// Why an intent stopped, as the Shortcuts app shows it.
struct IntentFailure: Error, CustomLocalizedStringResourceConvertible {
    let message: String
    var localizedStringResource: LocalizedStringResource { "\(message)" }
}

/// "Ask Updraft": opens the app so the person can say or type a question; with a question, starts a session with it.
struct AskUpdraftIntent: AppIntent {
    static let title: LocalizedStringResource = "Ask Updraft"
    static let description = IntentDescription("Opens Updraft and starts a guide session for your question.")
    static let openAppWhenRun = true

    @Parameter(title: "Question")
    var question: String?

    @MainActor
    func perform() async throws -> some IntentResult {
        let env = AppEnvironment.shared
        _ = IntentRouter(pending: env.pending).askUpdraft(question: question)
        env.pendingFromIntent = env.consumePending() // the app may already be in front, so no scene change will do it
        return .result()
    }
}

/// "Start guide": a session with a goal. The session asks for consent and shows the broadcast warning in the app.
struct StartGuideIntent: AppIntent {
    static let title: LocalizedStringResource = "Start guide"
    static let description = IntentDescription("Opens Updraft and starts a guide session for the goal you give.")
    static let openAppWhenRun = true

    @Parameter(title: "Goal")
    var goal: String

    @MainActor
    func perform() async throws -> some IntentResult {
        let env = AppEnvironment.shared
        if case .rejected = IntentRouter(pending: env.pending).startGuide(goal: goal) { throw IntentFailure(message: env.t("ios.intent.emptyGoal")) }
        env.pendingFromIntent = env.consumePending()
        return .result()
    }
}

/// "Explain screenshot": one Guide turn on one picture, returned as text. With the Shortcuts action "Take Screenshot" this gives
/// "screenshot, explain, speak" on the Action Button or Back Tap without a broadcast.
struct ExplainScreenshotIntent: AppIntent {
    static let title: LocalizedStringResource = "Explain screenshot"
    static let description = IntentDescription("Explains what to do on a screenshot, in words.")

    @Parameter(title: "Screenshot", supportedContentTypes: [.image])
    var image: IntentFile

    @Parameter(title: "Question")
    var question: String?

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<String> {
        let env = AppEnvironment.shared
        guard let frame = ImageLoading.frame(from: image.data) else { throw IntentFailure(message: env.t("ui.photo.notImage")) }
        switch await env.intentRunner.run(frame: frame, question: question) {
        case .text(let t): return .result(value: t)
        case .blocked(_, let message): throw IntentFailure(message: message)
        case .failed(let m): throw IntentFailure(message: m.isEmpty ? env.t("ios.intent.explainFailed") : m)
        }
    }
}

struct UpdraftShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: AskUpdraftIntent(),
                    phrases: ["Ask \(.applicationName)", "Open \(.applicationName)"],
                    shortTitle: "Ask Updraft", systemImageName: "questionmark.bubble")
        AppShortcut(intent: StartGuideIntent(),
                    phrases: ["Start a guide with \(.applicationName)", "Guide me with \(.applicationName)"],
                    shortTitle: "Start guide", systemImageName: "play.circle")
        AppShortcut(intent: StopGuideIntent(),
                    phrases: ["Stop \(.applicationName)", "Stop the guide in \(.applicationName)"],
                    shortTitle: "Stop guide", systemImageName: "stop.circle")
        AppShortcut(intent: ExplainScreenshotIntent(),
                    phrases: ["Explain a screenshot with \(.applicationName)"],
                    shortTitle: "Explain screenshot", systemImageName: "photo")
    }
}
