import XCTest
@testable import GuideCore

/// Security review of the iOS account layer and the streaming voice (docs/ACCOUNTS-SPEC.md 4.2, AC9, AC12; docs/REALTIME-VOICE-SPEC.md R4).
/// The counting rule runs here; the app files that cannot be compiled on Linux are read as text, like `AppSourceRulesTests`.
final class SecurityReviewVoiceAccountTests: XCTestCase {
    func source(_ rel: String) throws -> String {
        AppSourceRulesTests.code(try String(contentsOf: Repo.root.appendingPathComponent(rel), encoding: .utf8))
    }

    // MARK: R4, own speech: "finished" is said once, after the last word of everything queued

    func testASecondSentenceQueuedBehindTheFirstDoesNotEndTheSpeechEarly() {
        var t = SpeechTally()
        t.queued(1)                                   // say: "Opening Messages."
        t.queued(3)                                   // say: a longer answer, three chunks, before the first has ended
        XCTAssertTrue(t.isSpeaking)
        XCTAssertFalse(t.finishedOne(), "the first sentence ended; three chunks are still to be spoken")
        XCTAssertFalse(t.finishedOne())
        XCTAssertFalse(t.finishedOne())
        XCTAssertTrue(t.isSpeaking, "the last chunk is being spoken: the microphone still hears Updraft")
        XCTAssertTrue(t.finishedOne(), "only now has the voice stopped")
        XCTAssertFalse(t.isSpeaking)
        XCTAssertFalse(t.finishedOne(), "a stray callback after the end says nothing")
    }

    func testAShortSentenceBehindALongOneDoesNotEndTheSpeechEarlyEither() {
        var t = SpeechTally()
        t.queued(3); t.queued(1)
        XCTAssertFalse(t.finishedOne(), "with the newest call's count alone this would be the end, three chunks early")
        XCTAssertFalse(t.finishedOne()); XCTAssertFalse(t.finishedOne())
        XCTAssertTrue(t.finishedOne())
    }

    func testAStopEndsTheCountWithoutAFinish() {
        var t = SpeechTally()
        t.queued(2); t.stopped()
        XCTAssertFalse(t.isSpeaking)
        XCTAssertFalse(t.finishedOne(), "a cut-off sentence never reports that it finished")
        t.queued(1)
        XCTAssertTrue(t.finishedOne(), "and the next sentence counts from zero")
        t.queued(-4); XCTAssertFalse(t.isSpeaking)
    }

    func testTheSpeechOutputCountsWithTheTallyAndNeverPerCall() throws {
        let c = try source("ios/App/Platform/SpeechSynthesizerOutput.swift")
        XCTAssertTrue(c.contains("SpeechTally()"))
        XCTAssertTrue(c.contains("tally.queued(chunks.count)"))
        XCTAssertTrue(c.contains("if tally.finishedOne() { onFinished?() }"), "onFinished only after the last chunk of everything queued")
        XCTAssertFalse(c.contains("remaining = chunks.count"), "the count of the newest call alone ends the speech early")
        XCTAssertEqual(c.components(separatedBy: "onFinished?()").count - 1, 1, "one place says the voice has stopped")
    }

    // MARK: 4.2, the sealed session is never in the group an extension reads

    func testNoAccountExistsUnlessItsKeychainGroupIsNamedAndPrivate() throws {
        let c = try source("ios/App/Platform/AccountEnvironment.swift")
        let guardLine = "guard config.sealsPrivately(sharedGroup: SharedIdentity.keychainGroup) else { return nil }"
        guard let g = c.range(of: guardLine), let s = c.range(of: "AccountKeychainStore(privateGroup:") else { return XCTFail("the account is made without the private-group check") }
        XCTAssertLessThan(g.lowerBound, s.lowerBound, "the check comes before the store is made")
        // the share extension still reads only the shared group, and carries no account code
        let share = AppSourceRulesTests.swiftFiles("ios/Share").map { AppSourceRulesTests.code($0.text) }.joined()
        XCTAssertFalse(share.contains("dev.updraft.account")); XCTAssertFalse(share.contains("AccountKeychainStore"))
    }

    // MARK: AC12, the marker the broadcast reads is fresh the moment the app is in front again

    func testComingToTheFrontWithAnAccountScreenOpenSaysTheHoldAgainAtOnce() throws {
        let c = try source("ios/App/Platform/AccountEnvironment.swift")
        guard let f = c.range(of: "func appBecameActive()") else { return XCTFail("appBecameActive is gone") }
        let body = String(c[f.upperBound...].prefix(400))
        guard let again = body.range(of: "if latch.isHeld { for f in heldChanged { f(true) } }") else { return XCTFail("the hold is not written again when the app comes back") }
        if let restore = body.range(of: "session.restore()") { XCTAssertLessThan(again.lowerBound, restore.lowerBound, "before anything else") }
    }

    // MARK: AC9, both apps tell the account about the background

    func testBothAppsTellTheAccountWhenTheyLeaveAndReturn() throws {
        for file in ["ios/App/UpdraftApp.swift", "ios/ControllerApp/UpdraftControllerApp.swift"] {
            let c = try source(file)
            XCTAssertTrue(c.contains("@Environment(\\.scenePhase)"), file)
            XCTAssertTrue(c.contains("account?.appEnteredBackground()"), "\(file): a re-authentication must not carry over into the background (AC9)")
            XCTAssertTrue(c.contains("account?.appBecameActive()"), "\(file): the daily check and the Keychain retry need the foreground (3.7)")
            XCTAssertNotNil(c.range(of: #"phase == \.background \{[^}]*appEnteredBackground\(\)"#, options: .regularExpression), file)
        }
    }
}
