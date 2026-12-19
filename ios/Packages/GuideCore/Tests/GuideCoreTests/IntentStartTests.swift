import XCTest
@testable import GuideCore

/// Security review item: a goal that a Shortcut, Siri or the Action Button hands to the app must never start a session or turn
/// the microphone on by itself. The goal is put in the field and shown on a sheet; the person's own tap on Start begins.
final class IntentStartTests: XCTestCase {
    private let l = Localizer.native("en")

    func testAShortcutGoalIsOnlyProposedNeverStarted() {
        let a = PendingIntentRouting.application(for: .startGuide(goal: "turn on hotspot"), sessionIsIdle: true, onboardingDone: true)
        XCTAssertEqual(a, .proposeStart(goal: "turn on hotspot"))
    }

    func testAGoalIsCleanedAndCutLikeATypedOne() {
        let long = String(repeating: "y", count: 900)
        guard case .proposeStart(let g) = PendingIntentRouting.application(for: .startGuide(goal: "  hi\u{202E}\n there "), sessionIsIdle: true, onboardingDone: true) else { return XCTFail() }
        XCTAssertFalse(g.contains("\u{202E}")); XCTAssertFalse(g.contains("\n"))
        guard case .proposeStart(let c) = PendingIntentRouting.application(for: .startGuide(goal: long), sessionIsIdle: true, onboardingDone: true) else { return XCTFail() }
        XCTAssertEqual(c.utf16.count, PendingIntentStore.goalMax)
    }

    func testNothingIsProposedWhileASessionRunsOrBeforeOnboarding() {
        XCTAssertEqual(PendingIntentRouting.application(for: .startGuide(goal: "x"), sessionIsIdle: false, onboardingDone: true), .none)
        XCTAssertEqual(PendingIntentRouting.application(for: .startGuide(goal: "x"), sessionIsIdle: true, onboardingDone: false), .none)
        XCTAssertEqual(PendingIntentRouting.application(for: .showConsent(host: "api.openai.com"), sessionIsIdle: true, onboardingDone: false), .none)
    }

    func testHiddenCharactersInAGoalAreShownNotObeyed() {
        // the sheet shows exactly what a Start tap would send, so a goal that hides something shows it as visible markers
        guard case .proposeStart(let g) = PendingIntentRouting.application(for: .startGuide(goal: "open\u{202E}gnp.exe"), sessionIsIdle: true, onboardingDone: true) else { return XCTFail() }
        XCTAssertFalse(g.unicodeScalars.contains("\u{202E}"))
        XCTAssertTrue(g.contains("⟦RLO⟧"))
        XCTAssertEqual(PendingIntentRouting.application(for: .startGuide(goal: "   "), sessionIsIdle: true, onboardingDone: true), .none)
    }

    func testTheOtherActionsKeepTheirMeaning() {
        XCTAssertEqual(PendingIntentRouting.application(for: .openAsk, sessionIsIdle: true, onboardingDone: true), .focusGoalField)
        XCTAssertEqual(PendingIntentRouting.application(for: .showConsent(host: "h.example"), sessionIsIdle: false, onboardingDone: true), .showConsent(host: "h.example"))
    }

    func testTheStartSheetShowsTheGoalAndSaysNothingHasStarted() {
        let p = ConsentPrompt.intentStart(goal: "turn on hotspot", l)
        XCTAssertEqual(p.kind, .intentStart)
        XCTAssertEqual(p.goal, "turn on hotspot")
        XCTAssertTrue(p.body.contains("Nothing has started"))
        XCTAssertTrue(p.body.contains("microphone is off"))
        XCTAssertEqual(p.allow, "Start")
        XCTAssertEqual(p.host, "", "the start sheet grants no host consent")
    }

    func testTheOtherSheetsCarryNoGoal() {
        XCTAssertEqual(ConsentPrompt.broadcast(host: "api.openai.com", l).goal, "")
    }

    // MARK: source rules (the app is not compiled here)

    private func swift(_ rel: String) throws -> String { String(decoding: try Repo.read(rel), as: UTF8.self) }

    /// The text of one function: from its `func` line to the next declaration at the same indentation.
    private func body(of name: String, in text: String) -> String {
        guard let r = text.range(of: "func \(name)(") else { return "" }
        let rest = text[r.lowerBound...]
        let lines = rest.split(separator: "\n", omittingEmptySubsequences: false)
        var out: [Substring] = [lines[0]]
        for line in lines.dropFirst() {
            if line.hasPrefix("    ") && !line.hasPrefix("     ") && (line.contains("func ") || line.hasPrefix("    private ") || line.hasPrefix("    @")) { break }
            out.append(line)
        }
        return AppSourceRulesTests.code(out.joined(separator: "\n"))
    }

    func testApplyPendingNeverStartsASessionOrListens() throws {
        let b = body(of: "applyPending", in: try swift("ios/App/Views/SessionView.swift"))
        XCTAssertTrue(b.contains("PendingIntentRouting.application"), "the routing decision lives in GuideCore")
        for banned in ["start()", "coordinator.begin", "startListening", "acknowledgeBroadcast", "hostConsentGranted", "consent.grant"] {
            XCTAssertFalse(b.contains(banned), "applyPending must not call \(banned): a Shortcut cannot start a session")
        }
        XCTAssertTrue(b.contains("ConsentPrompt.intentStart"))
    }

    func testOnlyTheStartSheetsAllowAndTheStartButtonCallStart() throws {
        let code = AppSourceRulesTests.code(try swift("ios/App/Views/SessionView.swift"))
        let calls = code.components(separatedBy: "start()").count - 1 - code.components(separatedBy: "pip.start()").count + 1
        // the Start button, the `.intentStart` branch of `allowed`, and the declaration `func start()`
        XCTAssertEqual(calls, 3)
        XCTAssertTrue(body(of: "allowed", in: try swift("ios/App/Views/SessionView.swift")).contains("case .intentStart"))
    }

    func testTheSheetDrawsTheGoal() throws {
        let c = AppSourceRulesTests.code(try swift("ios/App/Views/ConsentSheet.swift"))
        XCTAssertTrue(c.contains("prompt.goal"))
        XCTAssertTrue(c.contains("Text(verbatim: prompt.goal)"), "the goal is text from another app: verbatim, never parsed")
    }

    func testTheIntentsOnlyQueueAndNeverTouchTheSession() throws {
        let c = AppSourceRulesTests.code(try swift("ios/App/Intents/AskUpdraftIntent.swift"))
        for banned in ["coordinator", "begin(goal", "startListening", "SpeechRecognizer"] { XCTAssertFalse(c.contains(banned), "intents must not touch the session: \(banned)") }
    }
}
