import XCTest
@testable import GuideCore

/// I-S3 (docs/REALTIME-VOICE-SPEC.md 12.4): the guide reads partial results. A caption of the words, "stop" on any partial, "next" and "repeat" on a
/// partial that stayed the same for 150 ms (once), nothing of it while the guide speaks, and the barge-in policy exactly as it was.
@MainActor
final class PartialVoiceTests: XCTestCase {
    private let reply = "say \"Open Settings, then tap Personal Hotspot.\"\npoint 195 100 \"Personal Hotspot\"\n"

    func testThePartialIsShownAsACaptionAndClearedOneAndAHalfSecondsAfterTheSentenceEnds() async {
        let r = SessionRig([.success(reply)]).running()
        r.session.heardPartial("turn on")
        XCTAssertEqual(r.session.snapshot.caption, "turn on")
        r.session.heardPartial("turn on wifi")
        XCTAssertEqual(r.session.snapshot.caption, "turn on wifi")
        r.session.heard(final: "turn on wifi"); await r.session.settled()
        XCTAssertEqual(r.session.snapshot.caption, "turn on wifi", "it stays for a moment")
        XCTAssertEqual(r.session.snapshot.nextTickMs, r.env.clock.nowMs + GuideSession.captionClearMs)
        r.env.clock.advance(1_499); r.session.tick()
        XCTAssertEqual(r.session.snapshot.caption, "turn on wifi")
        r.env.clock.advance(1); r.session.tick()
        XCTAssertEqual(r.session.snapshot.caption, "")
    }

    func testStopOnAnyPartialEndsTheSessionAtOnceEvenWhileTheGuideSpeaks() async {
        let r = SessionRig([.success(reply)]).running()
        r.session.heardPartial("stop")
        XCTAssertEqual(r.session.phase, .ended(.user))
        let s = SessionRig([.success(reply)]).running()
        s.session.userAskedNext(); await s.session.settled()
        XCTAssertEqual(s.session.phase, .speaking)
        s.session.heardPartial("stop please")
        XCTAssertEqual(s.session.phase, .ended(.user), "R5: stop wins in every state")
    }

    func testNextOnAPartialActsOnlyAfterItStayedTheSameFor150Ms() async {
        let r = SessionRig([.success(reply)]).running()
        r.session.heardPartial("next")
        XCTAssertEqual(r.model.count, 0, "not at once: a word that is the start of a longer sentence")
        XCTAssertEqual(r.session.snapshot.nextTickMs, r.env.clock.nowMs + GuideSession.partialHoldMs, "the session asks to be woken when the hold is up")
        r.env.clock.advance(149); r.session.tick(); await r.session.settled()
        XCTAssertEqual(r.model.count, 0)
        r.env.clock.advance(1); r.session.tick(); await r.session.settled()
        XCTAssertEqual(r.model.count, 1, "the next picture was asked for from the partial, before the final")
    }

    func testAPartialThatChangesBeforeTheHoldIsUpDoesNothing() async {
        let r = SessionRig([.success(reply)]).running()
        r.session.heardPartial("next")
        r.env.clock.advance(100)
        r.session.heardPartial("next to the wifi what")
        r.env.clock.advance(200); r.session.tick(); await r.session.settled()
        XCTAssertEqual(r.model.count, 0)
    }

    func testTheFinalThatRepeatsAnEarlyNextIsDroppedButADifferentOneIsNot() async {
        let r = SessionRig([.success(reply), .success("say \"Now toggle it.\"\n")]).running()
        r.session.heardPartial("next")
        r.env.clock.advance(150); r.session.tick(); await r.session.settled()
        XCTAssertEqual(r.model.count, 1)
        r.frames.put()
        r.session.heard(final: "next"); await r.session.settled()
        XCTAssertEqual(r.model.count, 1, "V4: what a partial already did is not done again by its own final")
        // a new sentence is a new thing (the guide is speaking by now: the barge-in rules apply to it as ever)
        r.env.clock.advance(1_000)
        r.session.heard(final: "next"); await r.session.settled()
        XCTAssertEqual(r.model.count, 2)
    }

    func testRepeatOnAPartialRepeatsTheLastStepOnce() async {
        let r = SessionRig([.success("say \"Tap the toggle.\"\n")]).running()
        r.speech.autoFinish = true
        r.session.userAskedNext(); await r.session.settled()
        r.session.recognitionRestarted()
        r.session.heardPartial("say that again")
        r.env.clock.advance(150); r.session.tick()
        r.env.clock.advance(150); r.session.tick()
        XCTAssertEqual(r.speech.lines, ["Tap the toggle.", "Tap the toggle."])
    }

    func testNothingOfItActsWhileTheGuideSpeaksOrHasSpokenInThisRecognition() async {
        let r = SessionRig([.success(reply)]).running()
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertEqual(r.session.phase, .speaking)
        r.env.clock.advance(1_000)
        r.session.heardPartial("next")
        r.env.clock.advance(500); r.session.tick(); await r.session.settled()
        XCTAssertEqual(r.model.count, 1, "R4: the recogniser may only be hearing the guide")
        XCTAssertEqual(r.session.snapshot.caption, "", "no caption of the guide's own voice")
        // the guide finishes; this recognition is still tainted until the app starts a new one
        r.speech.onFinished?()
        r.session.heardPartial("next")
        r.env.clock.advance(500); r.session.tick(); await r.session.settled()
        XCTAssertEqual(r.model.count, 1)
        r.session.recognitionRestarted()
        r.frames.put()
        r.session.heardPartial("next")
        r.env.clock.advance(150); r.session.tick(); await r.session.settled()
        XCTAssertEqual(r.model.count, 2, "a clean recognition acts again")
    }

    func testBargeInIsExactlyWhatItWas() async {
        let r = SessionRig([.success(reply)]).running()
        r.session.userAskedNext(); await r.session.settled()
        r.env.clock.advance(1_000)
        r.session.heardPartial("tap Personal Hotspot")      // an echo of the guide: no cut
        XCTAssertEqual(r.speech.stops, 0); XCTAssertEqual(r.session.phase, .speaking)
        r.session.heardPartial("hold on a second")          // new words: cut
        XCTAssertEqual(r.speech.stops, 1); XCTAssertEqual(r.session.phase, .waiting)
    }

    func testThePartialPathNeverMakesACommandOrASpokenAnswerOfItsOwn() {
        // the session only ever calls what it called before: next, repeat, stop and the barge-in. A source scan of the new code.
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Sources/GuideCore/Session/GuideSession.swift")
        let src = (try? String(contentsOf: url, encoding: .utf8)) ?? ""
        let start = src.range(of: "public func heardPartial")!.lowerBound
        let end = src.range(of: "/// A partial recognition result while the guide is speaking")!.lowerBound
        let body = String(src[start..<end])
        for bad in ["model.", "frames.", "enqueue(", "sendTurn", "vault", "consent"] { XCTAssertFalse(body.contains(bad), "the partial path mentions \(bad)") }
    }
}
