import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// I-S2 (docs/REALTIME-VOICE-SPEC.md 12.4): the clause door and the driver, on the simulated phone and board (`DriveRig`; the board's `sent` list is what
/// the Hands put on the wire). R2, R3: a clause heard before the end of the sentence moves nothing unless the gate says plainly `run`; there is never a
/// confirmation from a partial; a blocked screen, a pending confirmation and a run that is not ours stop everything; stop and cancel win at once.
final class ClauseDriverTests: XCTestCase {
    func rig(_ replies: [String] = [], items: [SimText]? = nil, matters: Bool = false) async throws -> DriveRig {
        let r = try await DriveRig.make(items: items, replies: replies)
        if matters { r.settings = DeviceSettings(askLevel: .whenItMatters, whenItMattersUnlocked: true) }
        return r
    }

    func driver(_ r: DriveRig, earlyOpen: Bool = true) -> ClauseDriver {
        ClauseDriver(session: r.session, mode: .drive, clock: r.clock, langs: ["en"], config: StreamConfig(stream: true, earlyOpen: earlyOpen, stableMs: 350))
    }

    /// What the Hands did: the commands that are not the freeze and thaw around a confirmation.
    func acts(_ r: DriveRig) -> [BridgeCommand] {
        r.board.sent.filter { c in
            switch c { case .hold, .release, .releaseAll, .expectConfirm, .ping: return false; default: return true }
        }
    }

    /// Says a sentence the way a recogniser reports it: one partial per word, then the final, every 250 ms.
    func say(_ d: ClauseDriver, _ r: DriveRig, _ sentence: String, gen: Int = 1, final: Bool = true) async {
        var said: [String] = []
        for w in sentence.split(separator: " ") {
            said.append(String(w))
            r.clock.advance(to: r.clock.now + 250)
            d.partial(said.joined(separator: " "), generation: gen)
            await d.settle()
        }
        if final { r.clock.advance(to: r.clock.now + 100); d.final(sentence, generation: gen, confidence: 0.9); await d.settle() }
    }

    // MARK: the default ask level: every action asks, so nothing can run from a partial

    func testWithTheDefaultAskLevelAScrollHeardEarlyWaitsAndMovesNothingAndOpensNoConfirmation() async throws {
        let r = try await rig()
        let d = driver(r)
        d.listen(generation: 1); await d.settle()
        await say(d, r, "scroll down", final: false)
        XCTAssertTrue(r.board.sent.isEmpty, "no bridge command from a partial that the gate would confirm")
        XCTAssertFalse(r.broker.isPending, "never a confirmation from a partial (R2)")
        XCTAssertTrue(r.audit.list().isEmpty, "a clause that waits records nothing: no refusal, no run")
        XCTAssertEqual(r.session.snapshot.confirmation, nil)
    }

    func testTheSameClauseRunsAtTheFinalWithTheNormalConfirmation() async throws {
        let r = try await rig()
        let d = driver(r)
        d.listen(generation: 1); await d.settle()
        await say(d, r, "scroll down", final: false)
        XCTAssertTrue(r.board.sent.isEmpty)
        let t = r.answer(DriveRig.boardButton)
        r.clock.advance(to: r.clock.now + 100)
        d.final("scroll down", generation: 1, confidence: 0.9)
        await d.settle(); await t.value
        XCTAssertFalse(r.board.sent.isEmpty, "at the final the scroll runs, after the person allowed it")
        XCTAssertEqual(r.audit.list().filter { $0.verb == "scroll" && $0.confirmed }.count, 1)
        XCTAssertTrue(r.model.requests.isEmpty, "no model for a local clause")
    }

    // MARK: When it matters (the owner has unlocked it): a plain `run` verdict may run early

    func testWithWhenItMattersAScrollRunsBeforeTheEndOfTheSentenceAndNeverTwice() async throws {
        let r = try await rig(matters: true)
        let d = driver(r)
        d.onRecognitionEnded = { }
        d.listen(generation: 1); await d.settle()
        await say(d, r, "scroll down", final: false)
        await d.settle()
        let early = r.board.sent.count
        XCTAssertGreaterThan(early, 0, "the scroll ran from the partial")
        XCTAssertFalse(r.broker.isPending)
        r.clock.advance(to: r.clock.now + 100)
        d.final("scroll down", generation: 1, confidence: 0.9)
        await d.settle()
        XCTAssertEqual(r.board.sent.count, early, "the final does not run it a second time (V4)")
        XCTAssertEqual(r.audit.list().filter { $0.verb == "scroll" }.count, 1)
    }

    func testNothingOutsideTheAllowlistIsStartedFromAPartialEvenWhenTheGateWouldRunIt() async throws {
        let r = try await rig(matters: true)
        let d = driver(r)
        d.listen(generation: 1); await d.settle()
        await say(d, r, "type hello world", final: false)
        await say(d, r, "tap wallpaper and press enter", final: false)
        XCTAssertTrue(r.board.sent.isEmpty, "type, tap and press wait for the final transcript (R3)")
        XCTAssertTrue(r.model.requests.isEmpty)
    }

    func testTheDoorItselfRefusesAStreamedClauseThatIsNotOnTheAllowlist() async throws {
        let r = try await rig(matters: true)
        for text in ["type hello", "press enter", "tap wallpaper"] {
            let s = await r.session.runClause(text, streamed: true, firstOfUtterance: true)
            XCTAssertEqual(s, .deferred, text)
        }
        XCTAssertTrue(r.board.sent.isEmpty)
        XCTAssertTrue(r.audit.list().isEmpty)
    }

    func testAnOpenBeforeTheFinalNeedsADeclaredEnabledNonSensitiveApp() async throws {
        let r = try await rig(matters: true)
        // "Messages" is not in the list of apps: Spotlight would open anything installed, so the door does not
        let s = await r.session.runClause("open Messages", streamed: true, firstOfUtterance: true)
        XCTAssertEqual(s, .deferred)
        r.permissions = DeclaredPolicy(registry: r.registry).setApp(Permissions(), r.appId, enabled: false)
        let s2 = await r.session.runClause("open Notes", streamed: true, firstOfUtterance: true)
        XCTAssertEqual(s2, .deferred, "an app the person has not enabled")
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testEarlyOpenOffMeansAnOpenWaitsForTheFinal() async throws {
        let r = try await rig(matters: true)
        let d = driver(r, earlyOpen: false)
        d.listen(generation: 1); await d.settle()
        await say(d, r, "open notes and scroll down", final: false)
        XCTAssertTrue(r.board.sent.isEmpty, "with earlyOpen off the open is a barrier and the scroll behind it waits too")
    }

    // MARK: a blocked screen, a pending confirmation, a run that is not ours

    func testOnABlockedScreenNothingIsSentFromAPartial() async throws {
        let r = try await rig(items: [SimText(text: "Enter Passcode", rect: PixelRect(x: 20, y: 40, w: 150, h: 20))], matters: true)
        let d = driver(r)
        d.listen(generation: 1); await d.settle()
        await say(d, r, "scroll down", final: false)
        XCTAssertTrue(r.board.sent.isEmpty)
        XCTAssertTrue(r.audit.list().isEmpty, "nothing is recorded for a clause that waits")
    }

    func testWhileAConfirmationIsPendingNothingCommitsAndTheFinalIsNotRun() async throws {
        let r = try await rig(matters: true)
        let d = driver(r)
        d.listen(generation: 1); await d.settle()
        _ = r.broker.open(ConfirmationRequest(description: "Tap Wallpaper", reasons: [], channels: [.boardButton]))
        await say(d, r, "scroll down")
        XCTAssertTrue(r.board.sent.isEmpty, "R12: no commit and no run while a confirmation is up")
        XCTAssertTrue(r.model.requests.isEmpty)
        r.broker.cancel()
    }

    func testARunThatIsNotTheDriversHoldsEveryCommit() async throws {
        let r = try await rig(["done \"x\"\n"], matters: true)
        let d = driver(r)
        d.listen(generation: 1); await d.settle()
        // a typed task is running and is waiting for the person to answer
        r.settings = DeviceSettings()
        let a = r.answer { _, _ in /* leave it pending */ }
        let run = Task { await r.session.run(task: "tap 60 70", mode: .drive) }
        for _ in 0..<2_000 where !r.broker.isPending { try? await Task.sleep(nanoseconds: 200_000) }
        let before = r.board.sent.count
        await say(d, r, "scroll down", final: false)
        XCTAssertEqual(r.board.sent.count, before, "nothing from the sentence while the other run is going")
        r.session.stop(.appStop)
        _ = await run.value
        a.cancel()
    }

    // MARK: stop and cancel

    func testStopInTheLastClauseEndsARunThatIsGoing() async throws {
        let r = try await rig(["tap 60 70\n"])
        let run = Task { await r.session.run(task: "tap wallpaper", mode: .drive) }
        for _ in 0..<5_000 where !r.broker.isPending { try? await Task.sleep(nanoseconds: 200_000) }
        XCTAssertTrue(r.broker.isPending, "\(r.session.snapshot.phase) \(r.audit.list())")
        // not a whole-text stop word and not a word of StopWords' "any word" list in a way that matters: the last clause says it
        r.session.heard("scroll down, stop", whileSpeaking: false)
        let res = await run.value
        XCTAssertEqual(res.stopped, .spokenStop)
        XCTAssertTrue(acts(r).isEmpty, "the confirmation froze the board; nothing was done")
    }

    func testACancelWordAnswersAConfirmationNoAndElseStopsTheRun() async throws {
        let r = try await rig(["tap 60 70\n"])
        let run = Task { await r.session.run(task: "tap wallpaper", mode: .drive) }
        for _ in 0..<5_000 where !r.broker.isPending { try? await Task.sleep(nanoseconds: 200_000) }
        r.session.heard("cancel", whileSpeaking: false)
        let res = await run.value
        XCTAssertNil(res.stopped, "a cancel word with a confirmation up is a no, not a stop")
        XCTAssertTrue(res.summary.contains("cancelled") || !res.ok, res.summary)
        XCTAssertTrue(acts(r).isEmpty)
        // no confirmation up: it stops the run
        let r2 = try await rig(["wait 3000\ndone \"x\"\n"])
        let run2 = Task { await r2.session.run(task: "x", mode: .dryRun) }
        for _ in 0..<5_000 where !r2.session.isActive { try? await Task.sleep(nanoseconds: 200_000) }
        r2.session.heard("no", whileSpeaking: false)
        let res2 = await run2.value
        XCTAssertEqual(res2.stopped, .spokenStop)
    }

    func testStopAsTheLastClauseIsNotReadWhileUpdraftSpeaksButTheWholeWordStillIs() async throws {
        let r = try await rig(["wait 3000\ndone \"x\"\n"])
        let run = Task { await r.session.run(task: "x", mode: .dryRun) }
        for _ in 0..<5_000 where !r.session.isActive { try? await Task.sleep(nanoseconds: 200_000) }
        XCTAssertNil(SpokenControls.parse("scroll down, cancel", langs: ["en"], lastClause: false))
        XCTAssertEqual(SpokenControls.parse("cancel", langs: ["en"], lastClause: false), .cancel)
        XCTAssertEqual(SpokenControls.parse("scroll down, cancel", langs: ["en"]), .cancel)
        XCTAssertNil(SpokenControls.parse("cancel the order and scroll down", langs: ["en"]))
        r.session.heard("stop", whileSpeaking: true)
        let res = await run.value
        XCTAssertEqual(res.stopped, .spokenStop)
    }

    func testAStopWordInTheSentenceStopsTheDriversOwnClausesAndTheRecognitionIsRestarted() async throws {
        let r = try await rig(matters: true)
        let d = driver(r)
        let restarts = Counter()
        d.onRecognitionEnded = { restarts.bump() }
        d.listen(generation: 1); await d.settle()
        await say(d, r, "scroll down then stop", final: false)
        XCTAssertGreaterThan(restarts.n, 0, "R10: the recognition that heard a stop is ended and a new one starts")
    }

    // MARK: R10 at the engine boundary

    func testALateFinalOfARecognitionThatEndedStartsNothing() async throws {
        let r = try await rig(matters: true)
        let d = driver(r)
        let restarts = Counter()
        d.onRecognitionEnded = { restarts.bump() }
        d.listen(generation: 1); await d.settle()
        await say(d, r, "scroll down", final: false)
        // 350 ms of silence: StableText ends the utterance and the engine's recognition is cancelled
        r.clock.advance(to: r.clock.now + 400)
        d.tick(); await d.settle()
        XCTAssertEqual(restarts.n, 1)
        let before = r.board.sent.count
        let audits = r.audit.list().count
        // the engine's own final for the cancelled recognition arrives late
        d.final("scroll down", generation: 1, confidence: 0.9); await d.settle()
        d.partial("scroll down", generation: 1); await d.settle()
        XCTAssertEqual(r.board.sent.count, before, "a late final of a retired recognition starts nothing (R10)")
        XCTAssertEqual(r.audit.list().count, audits)
    }

    // MARK: the tail

    func testTheTailIsOneModelRunForTheWholeSentenceAndKnowsWhatAlreadyRan() async throws {
        let r = try await rig(["done \"ok\"\n"], matters: true)
        let d = driver(r)
        d.listen(generation: 1); await d.settle()
        await say(d, r, "scroll down then write a poem about spring")
        await d.settle()
        XCTAssertEqual(r.model.requests.count, 1)
        let prompt = r.model.requests[0].messages.map { $0.content }.joined(separator: "\n")
        XCTAssertTrue(prompt.contains("Already done for this request: scroll"), prompt)
        XCTAssertTrue(prompt.contains("write a poem about spring"))
    }

    func testThePreludeIsCappedAndCleaned() {
        let long = (0..<9).map { "scroll 1 2 0 \($0)" + String(repeating: "x", count: 200) }
        let c = DriveSession.cleanPrelude(long + ["press \u{202E}home"])
        XCTAssertEqual(c.count, 6)
        XCTAssertTrue(c.allSatisfy { $0.utf16.count <= 120 })
        XCTAssertFalse(c.joined().contains("\u{202E}"))
    }

    // MARK: confirmations of one sentence

    func testTheClausesOfOneSentenceShareTheThreeConfirmationsAndANewSentenceStartsOver() async throws {
        let r = try await rig()
        for firstOfUtterance in [true, false, false] {
            let t = r.answer(DriveRig.boardButton)
            let s = await r.session.runClause("go home", streamed: false, firstOfUtterance: firstOfUtterance)
            await t.value
            XCTAssertEqual(s, .ran)
        }
        XCTAssertEqual(r.actor.confirmationsAsked, 3, "three clauses, one count")
        let t = r.answer(DriveRig.boardButton)
        _ = await r.session.runClause("go home", streamed: false, firstOfUtterance: true)
        await t.value
        XCTAssertEqual(r.actor.confirmationsAsked, 1, "a new sentence is a new task")
    }

    // MARK: the memory of "again" is not changed by a clause that did not run

    func testAgainDoesNotRepeatAScrollThatWaitedForTheFinal() async throws {
        let r = try await rig()   // every action asks, so the streamed scroll waits
        let s = await r.session.runClause("scroll down", streamed: true, firstOfUtterance: true)
        XCTAssertEqual(s, .deferred)
        XCTAssertNil(r.session.instant.lastScroll, "the matcher's memory was put back")
    }

    // MARK: languages without a reviewed list (K2)

    func testALanguageWhoseListsAreNotReviewedIsNeverCutOrRunEarly() async throws {
        let r = try await rig(matters: true)
        XCTAssertTrue(driver(r).streams, "English is reviewed")
        for l in ["es", "ja", "hi", "ar", "de", "tr", "zh-Hans", "pt-BR"] {
            let d = ClauseDriver(session: r.session, mode: .drive, clock: r.clock, langs: [l, "en"], config: StreamConfig())
            XCTAssertFalse(d.streams, l)
        }
        let es = ClauseDriver(session: r.session, mode: .drive, clock: r.clock, langs: ["es-ES", "es"], config: StreamConfig())
        es.listen(generation: 1); await es.settle()
        await say(es, r, "desplazate hacia abajo", final: false)
        XCTAssertTrue(r.board.sent.isEmpty, "nothing runs from a partial in a language whose negation list nobody has read")
        let off = ClauseDriver(session: r.session, mode: .drive, clock: r.clock, langs: ["en"], config: StreamConfig(stream: false))
        XCTAssertFalse(off.streams, "the setting turns it off")
        // not streaming: not even a plain "scroll down" runs from a partial, and at the final it runs as before
        off.listen(generation: 1); await off.settle()
        await say(off, r, "scroll down", final: false)
        XCTAssertTrue(r.board.sent.isEmpty, "a sentence is one task at the end")
        off.final("scroll down", generation: 1, confidence: 0.9); await off.settle()
        XCTAssertFalse(r.board.sent.isEmpty, "and it runs at the end")
        XCTAssertEqual(r.audit.list().filter { $0.verb == "scroll" }.count, 1)
    }

    // MARK: settings

    func testASettingsRecordFromBeforeTheStreamSettingsKeepsItsApps() throws {
        let old = #"{"apps":[{"name":"Notes","headers":["Notes"],"sensitive":false}],"permissions":"","allowPayWithBoardButton":false,"shiftVerified":false,"pasteboardVerified":false,"touchDistinguishable":false,"disclosureAccepted":true}"#
        let s = try JSONDecoder().decode(ControllerSettings.self, from: Data(old.utf8))
        XCTAssertEqual(s.apps.map { $0.name }, ["Notes"])
        XCTAssertTrue(s.disclosureAccepted)
        XCTAssertTrue(s.streamVoice)
        XCTAssertTrue(s.earlyOpen, "owner decision: on unless the person turns it off")
    }

    // MARK: the source

    func testTheDriverMakesNoUtteranceNoCommandLineAndNoGatedAction() throws {
        let dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Sources/ControllerKit/Voice")
        for f in try FileManager.default.contentsOfDirectory(atPath: dir.path) where f.hasSuffix(".swift") {
            var src = try String(contentsOf: dir.appendingPathComponent(f), encoding: .utf8)
            src = src.replacingOccurrences(of: "(?m)//.*$", with: "", options: .regularExpression)
            for bad in ["GatedAction", "GateToken", "Hands", "hands.perform", "ActorSupport", "LineParser", "InstantMatcher", "@_spi"] { XCTAssertFalse(src.contains(bad), "\(f) mentions \(bad)") }
        }
    }
}

final class Counter: @unchecked Sendable {
    private let lock = NSLock()
    private var v = 0
    func bump() { lock.lock(); v += 1; lock.unlock() }
    var n: Int { lock.lock(); defer { lock.unlock() }; return v }
}
