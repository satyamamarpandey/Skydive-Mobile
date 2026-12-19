import XCTest
@testable import GuideCore

// Phase I4: pacing, caps, voice rules and the session state machine, with a fake clock, fake frames, a scripted model and a fake voice.
final class FrameGateTests: XCTestCase {
    func gate(_ p: Pacing = .onRequest, at t: Double = 0) -> FrameGate { var g = FrameGate(pacing: p); g.start(at: t); return g }

    func testOnRequestWaitsForTheUserAndForAFrame() {
        var g = gate()
        XCTAssertEqual(g.decide(at: 10), .wait(untilMs: FrameGate.maxDurationMs))
        g.frameArrived(seq: 1, epoch: 1, at: 10)
        XCTAssertEqual(g.decide(at: 5_000), .wait(untilMs: FrameGate.maxDurationMs), "a frame alone is never sent in on-request mode")
        g.userAsked()
        XCTAssertEqual(g.decide(at: 5_001), .send(seq: 1))
    }

    func testAnAskBeforeAnyFrameWaitsThenSendsTheFirstFrame() {
        var g = gate(); g.userAsked()
        guard case .wait = g.decide(at: 100) else { return XCTFail() }
        g.frameArrived(seq: 1, epoch: 1, at: 200)
        XCTAssertEqual(g.decide(at: 200), .send(seq: 1))
    }

    func testOnlyOneRequestAtATimeAndAnAskWaitsItsTurn() {
        var g = gate(); g.frameArrived(seq: 1, epoch: 1, at: 0); g.userAsked()
        g.sent(at: 10)
        g.userAsked(); g.frameArrived(seq: 2, epoch: 1, at: 20)
        guard case .wait = g.decide(at: 30) else { return XCTFail("busy") }
        g.completed()
        XCTAssertEqual(g.decide(at: 40), .send(seq: 2))
    }

    func testFollowMeSendsOnlyAfterTheScreenHasBeenStillFor600ms() {
        var g = gate(.followMe); g.frameArrived(seq: 1, epoch: 1, at: 1_000)
        XCTAssertEqual(g.decide(at: 1_599), .wait(untilMs: 1_600))
        XCTAssertEqual(g.decide(at: 1_600), .send(seq: 1))
    }

    func testAnotherChangeRestartsTheStillnessWait() {
        var g = gate(.followMe); g.frameArrived(seq: 1, epoch: 1, at: 1_000); g.frameArrived(seq: 2, epoch: 1, at: 1_500)
        XCTAssertEqual(g.decide(at: 1_600), .wait(untilMs: 2_100)); XCTAssertEqual(g.decide(at: 2_100), .send(seq: 2))
    }

    func testFollowMeNeverSendsMoreOftenThanEveryThreeSeconds() {
        var g = gate(.followMe); g.frameArrived(seq: 1, epoch: 1, at: 0); g.sent(at: 700); g.completed()
        g.frameArrived(seq: 2, epoch: 1, at: 800)
        XCTAssertEqual(g.decide(at: 1_400), .wait(untilMs: 3_700))
        XCTAssertEqual(g.decide(at: 3_700), .send(seq: 2))
    }

    func testFollowMeDoesNothingWhenTheScreenDidNotChange() {
        var g = gate(.followMe); g.frameArrived(seq: 1, epoch: 1, at: 0); g.sent(at: 700); g.completed()
        guard case .wait = g.decide(at: 60_000) else { return XCTFail() }
    }

    func testAnExplicitAskSkipsTheFollowMeWaits() {
        var g = gate(.followMe); g.frameArrived(seq: 1, epoch: 1, at: 0); g.sent(at: 700); g.completed()
        g.frameArrived(seq: 2, epoch: 1, at: 800); g.userAsked()
        XCTAssertEqual(g.decide(at: 801), .send(seq: 2))
    }

    func testSixtyFramesThenTheCap() {
        var g = gate(); g.frameArrived(seq: 1, epoch: 1, at: 0)
        for i in 0..<59 { g.userAsked(); XCTAssertEqual(g.decide(at: Double(i)), .send(seq: 1)); g.sent(at: Double(i)); g.completed() }
        g.userAsked(); XCTAssertEqual(g.framesLeft, 1); XCTAssertEqual(g.decide(at: 100), .send(seq: 1)); g.sent(at: 100); g.completed()
        g.userAsked(); XCTAssertEqual(g.framesLeft, 0)
        XCTAssertEqual(g.decide(at: 101), .capReached(.frames))
    }

    func testTenMinutesThenTheCapEvenWithNothingPending() {
        let g = gate(.onRequest, at: 1_000)
        guard case .wait = g.decide(at: 1_000 + FrameGate.maxDurationMs - 1) else { return XCTFail() }
        XCTAssertEqual(g.decide(at: 1_000 + FrameGate.maxDurationMs), .capReached(.time))
        XCTAssertEqual(g.timeLeftMs(at: 1_000 + 540_000), 60_000)
    }

    func testANewBroadcastEpochMakesSequenceOneNewAgain() {
        var g = gate(.followMe); g.frameArrived(seq: 1, epoch: 7, at: 0); g.sent(at: 700); g.completed()
        g.frameArrived(seq: 1, epoch: 8, at: 5_000)
        XCTAssertEqual(g.decide(at: 5_600), .send(seq: 1))
    }
}

final class VoiceRulesTests: XCTestCase {
    let en = Localizer.native("en")

    func testPhrasesMapToButtonsAndEverythingElseIsAQuestion() {
        XCTAssertEqual(VoiceIntent.match("Next!", en), .next)
        XCTAssertEqual(VoiceIntent.match("  what now? ", en), .next)
        XCTAssertEqual(VoiceIntent.match("next please", en), .next)
        XCTAssertEqual(VoiceIntent.match("Say that again", en), .repeatStep)
        XCTAssertEqual(VoiceIntent.match("stop", en), .stop)
        XCTAssertEqual(VoiceIntent.match("That’s all", en), .stop)
        XCTAssertEqual(VoiceIntent.match("tap the next to Wi-Fi", en), .question("tap the next to Wi-Fi"))
        XCTAssertEqual(VoiceIntent.match("where is the toggle", en), .question("where is the toggle"))
    }

    func testBargeInNeedsRealWordsNotAnEchoAndNotTheFirstQuarterSecond() {
        let said = "Open Settings, then tap Personal Hotspot."
        XCTAssertFalse(BargeInPolicy.shouldInterrupt(heard: "ok", whileSpeaking: said, speechAgeMs: 2_000))
        XCTAssertFalse(BargeInPolicy.shouldInterrupt(heard: "tap Personal Hotspot", whileSpeaking: said, speechAgeMs: 2_000))
        XCTAssertFalse(BargeInPolicy.shouldInterrupt(heard: "wait a second", whileSpeaking: said, speechAgeMs: 100))
        XCTAssertTrue(BargeInPolicy.shouldInterrupt(heard: "wait a second", whileSpeaking: said, speechAgeMs: 800))
    }

    func testSpeechInputDecisions() {
        XCTAssertEqual(SpeechInputPolicy.decide(available: false, onDeviceSupported: true, networkAllowed: true), .unavailable)
        XCTAssertEqual(SpeechInputPolicy.decide(available: true, onDeviceSupported: true, networkAllowed: false), .onDevice)
        XCTAssertEqual(SpeechInputPolicy.decide(available: true, onDeviceSupported: false, networkAllowed: false), .needsDisclosure)
        XCTAssertEqual(SpeechInputPolicy.decide(available: true, onDeviceSupported: false, networkAllowed: true), .network)
    }
}

// MARK: - fakes for the session

final class FakeFrames: FrameSource, @unchecked Sendable {
    private let lock = NSLock()
    private var current: (FrameState, Frame)?
    private(set) var deleted = 0
    private var seq = 0
    func put(w: Int = 390, h: Int = 844, epoch: Int = 1) { lock.lock(); seq += 1; current = (FrameState(seq: seq, w: w, h: h, t: 0, e: epoch), TestJPEG.frame(w: w, h: h)); lock.unlock() }
    func latest() -> (state: FrameState, frame: Frame)? { lock.lock(); defer { lock.unlock() }; return current.map { ($0.0, $0.1) } }
    func deleteAll() { lock.lock(); current = nil; deleted += 1; lock.unlock() }
    /// Tests set this to false to play an extension that was killed without cleaning up.
    var live = true
    func isLive(nowMs: Double) -> Bool { live }
}

final class FakeSpeech: SpeechOutput {
    var onFinished: (() -> Void)?
    var spoken: [[String]] = []
    var languages: [String] = []
    var stops = 0
    var autoFinish = false
    func speak(_ chunks: [String], language: String) { spoken.append(chunks); languages.append(language); if autoFinish { onFinished?() } }
    func stop() { stops += 1 }
    func finish() { onFinished?() }
    var lines: [String] { spoken.map { $0.joined(separator: " ") } }
}

final class RecordingSink: SessionSink {
    var snapshots: [SessionSnapshot] = []
    func sessionChanged(_ s: SessionSnapshot) { snapshots.append(s) }
}

@MainActor
struct SessionRig {
    let env = Env()
    let frames = FakeFrames()
    let speech = FakeSpeech()
    let sink = RecordingSink()
    let model: ScriptedModel
    let session: GuideSession
    let vault: KeyVault

    init(_ replies: [Result<String, Error>] = [], provider: String = "openai", pacing: Pacing = .onRequest, voice: Bool = true, hostConsent: Bool = true) {
        model = ScriptedModel(replies)
        vault = KeyVault(store: env.secrets)
        let settings = SettingsStore(store: env.kv)
        settings.update { $0.provider = provider; $0.pacing = pacing; $0.voiceOn = voice }
        if provider != "demo" { try? vault.save("sk-abc123456789012345", for: provider) }
        let ledger = ConsentLedger(store: env.kv, clock: env.clock)
        if hostConsent, let h = ConsentLedger.consentHost(provider: provider, baseUrl: "") { ledger.grant(host: h) }
        session = GuideSession(clock: env.clock, frames: frames, model: model, speech: speech, consent: ledger, settings: settings, vault: vault, localizer: { Localizer.native("en") })
        session.sink = sink
    }

    /// A session that is started, acknowledged and broadcasting with one frame on the screen.
    func running(goal: String = "turn on hotspot") -> Self {
        XCTAssertEqual(session.start(goal: goal), .started)
        session.acknowledgeBroadcast(); frames.put(); session.broadcastStarted()
        return self
    }
}

private let hotspotReply = "say \"Open Settings, then tap Personal Hotspot.\"\npoint 195 100 \"Personal Hotspot\"\nstep 2 195 600 \"Toggle\"\nanswer \"1. Open Settings\"\n"

@MainActor
final class GuideSessionTests: XCTestCase {
    func testStartRefusesAnEmptyGoalAndAMissingKey() {
        let r = SessionRig()
        XCTAssertEqual(r.session.start(goal: "   "), .badGoal)
        let noKey = SessionRig(); try? noKey.vault.forget(provider: "openai")
        XCTAssertEqual(noKey.session.start(goal: "x"), .needsKey(provider: "openai"))
        XCTAssertEqual(r.session.start(goal: "x"), .started); XCTAssertEqual(r.session.start(goal: "y"), .alreadyRunning)
    }

    func testNothingIsSentUntilTheUserAcknowledgedTheBroadcastWarning() async {
        let r = SessionRig([.success(hotspotReply)])
        _ = r.session.start(goal: "hotspot"); r.frames.put(); r.session.broadcastStarted(); r.session.userAskedNext()
        XCTAssertEqual(r.session.phase, .awaitingConsent); XCTAssertTrue(r.session.snapshot.needsAcknowledgement)
        XCTAssertEqual(r.model.count, 0)
        r.session.acknowledgeBroadcast(); await r.session.settled()
        XCTAssertEqual(r.model.count, 1, "the earlier ask is honoured once consent is complete")
    }

    func testNothingIsSentToAHostTheUserDidNotAllow() async {
        let r = SessionRig([.success(hotspotReply)], hostConsent: false)
        _ = r.session.start(goal: "hotspot"); r.session.acknowledgeBroadcast(); r.frames.put(); r.session.broadcastStarted(); r.session.userAskedNext()
        XCTAssertEqual(r.session.snapshot.needsHostConsent, "api.openai.com"); XCTAssertEqual(r.model.count, 0)
    }

    func testDemoProviderNeedsNoHostConsent() {
        let r = SessionRig(provider: "demo", hostConsent: false)
        _ = r.session.start(goal: "x"); XCTAssertNil(r.session.snapshot.needsHostConsent)
    }

    func testOnRequestSendsOnlyWhenAskedAndSpeaksTheAnswerThenThePlace() async {
        let r = SessionRig([.success(hotspotReply)]).running()
        r.frames.put(); r.session.frameArrived()
        XCTAssertEqual(r.model.count, 0); XCTAssertEqual(r.session.phase, .waiting)
        r.session.userAskedNext()
        XCTAssertEqual(r.session.phase, .thinking)
        await r.session.settled()
        XCTAssertEqual(r.model.count, 1)
        XCTAssertEqual(r.speech.lines, ["Open Settings, then tap Personal Hotspot."])
        XCTAssertEqual(r.session.phase, .speaking)
        r.speech.finish()
        XCTAssertEqual(r.speech.lines.last, "Personal Hotspot, near the top")
        XCTAssertEqual(r.session.snapshot.stepText, "Personal Hotspot, near the top"); XCTAssertEqual(r.session.snapshot.stepNumber, 1)
        r.speech.finish(); XCTAssertEqual(r.session.phase, .waiting); XCTAssertEqual(r.session.snapshot.framesSent, 1)
    }

    func testTheRequestCarriesTheGoalThePictureAndWhatWasAlreadySaid() async {
        let r = SessionRig([.success(hotspotReply), .success("say \"ok\"\n")]).running(goal: "turn on hotspot")
        r.speech.autoFinish = true
        r.session.userAskedNext(); await r.session.settled()
        r.session.userSaid("it is greyed out"); await r.session.settled()
        let first = r.model.requests[0], second = r.model.requests[1]
        XCTAssertNotNil(first.image); XCTAssertTrue(first.messages[0].content.contains("Task: turn on hotspot"))
        XCTAssertTrue(first.messages[0].content.contains("Screen: 390x844"))
        XCTAssertTrue(second.messages[0].content.contains("Task (unchanged): turn on hotspot"))
        XCTAssertTrue(second.messages[0].content.contains("You already told the user: Open Settings, then tap Personal Hotspot."))
        XCTAssertTrue(second.messages[0].content.contains("The user now says: it is greyed out"))
        XCTAssertEqual(first.system, Prompts.system(.guide))
    }

    func testTheFirstSentenceIsSpokenWhileTheRestIsStillStreaming() async {
        let r = SessionRig([.success(hotspotReply)]).running()
        r.session.userAskedNext()
        XCTAssertTrue(r.speech.spoken.isEmpty)
        await r.session.settled()
        XCTAssertEqual(r.speech.spoken.count, 1)
    }

    func testActingVerbsFromTheModelDoNothing() async {
        let r = SessionRig([.success("tap 10 10\ntype \"hunter2\"\nopen \"Wallet\"\nsay \"Look at the top.\"\n")]).running()
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertEqual(r.speech.lines, ["Look at the top."])
        XCTAssertTrue(NullHands().capabilities.isEmpty)
        XCTAssertFalse(r.session.snapshot.message.contains("hunter2"))
    }

    func testDoneEndsTheSessionAfterTheLastWordsAndDeletesTheFrames() async {
        let r = SessionRig([.success("say \"All set.\"\ndone \"hotspot on\"\n")]).running()
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertEqual(r.session.phase, .speaking)
        r.speech.finish()
        XCTAssertEqual(r.session.phase, .ended(.done)); XCTAssertEqual(r.frames.deleted, 1); XCTAssertNil(r.session.replay)
        XCTAssertFalse(r.session.snapshot.audioNeeded)
    }

    func testDoneWithVoiceOffEndsAtOnce() async {
        let r = SessionRig([.success("say \"All set.\"\ndone \"x\"\n")], voice: false).running()
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertEqual(r.session.phase, .ended(.done)); XCTAssertTrue(r.speech.spoken.isEmpty)
    }

    func testStopCancelsTheRequestSilencesTheVoiceAndIgnoresLaterEvents() async {
        let r = SessionRig([.success(hotspotReply)]).running()
        r.session.userAskedNext(); r.session.stop()
        await r.session.settled()
        XCTAssertEqual(r.session.phase, .ended(.user)); XCTAssertEqual(r.frames.deleted, 1)
        r.session.userAskedNext(); r.session.frameArrived(); r.session.broadcastStarted()
        XCTAssertEqual(r.session.phase, .ended(.user)); XCTAssertTrue(r.speech.spoken.isEmpty)
    }

    func testSpeakingNewWordsCutsTheGuideOffButAnEchoDoesNot() async {
        let r = SessionRig([.success(hotspotReply)]).running()
        r.session.userAskedNext(); await r.session.settled()
        r.env.clock.advance(1_000)
        r.session.heardWhileSpeaking("tap Personal Hotspot")
        XCTAssertEqual(r.speech.stops, 0); XCTAssertEqual(r.session.phase, .speaking)
        r.session.heardWhileSpeaking("hold on a second")
        XCTAssertEqual(r.speech.stops, 1); XCTAssertEqual(r.session.phase, .waiting)
    }

    func testSayingNextWhileTheGuideTalksInterruptsAndSendsTheNextPicture() async {
        let r = SessionRig([.success(hotspotReply), .success("say \"Now toggle it.\"\n")]).running()
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertEqual(r.session.phase, .speaking)
        r.frames.put(); r.session.userSaid("next")
        XCTAssertEqual(r.speech.stops, 1); await r.session.settled()
        XCTAssertEqual(r.model.count, 2); XCTAssertEqual(r.speech.lines.last, "Now toggle it.")
    }

    func testAPhraseHeardWhileTheGuideTalksIsDroppedUnlessItIsRealSpeech() async {
        let r = SessionRig([.success(hotspotReply), .success("say \"Done.\"\n")]).running()
        r.session.userAskedNext(); await r.session.settled()
        r.env.clock.advance(1_000)
        r.session.heard(final: "tap Personal Hotspot")          // the recogniser heard the guide itself
        XCTAssertEqual(r.model.count, 1); XCTAssertEqual(r.session.phase, .speaking)
        r.session.heard(final: "next")                          // a real interruption
        XCTAssertEqual(r.speech.stops, 1); await r.session.settled(); XCTAssertEqual(r.model.count, 2)
    }

    func testSpokenStopAndRepeat() async {
        let r = SessionRig([.success("say \"Tap the toggle.\"\n")]).running()
        r.speech.autoFinish = true
        r.session.userAskedNext(); await r.session.settled()
        r.session.userSaid("say that again")
        XCTAssertEqual(r.speech.lines, ["Tap the toggle.", "Tap the toggle."])
        r.session.userSaid("stop"); XCTAssertEqual(r.session.phase, .ended(.user))
    }

    func testSixtyPicturesThenTheSessionStopsAndSaysSo() async {
        let r = SessionRig((0..<60).map { _ in .success("say \"ok\"\n") }).running()
        r.speech.autoFinish = true
        for _ in 0..<60 { r.session.userAskedNext(); await r.session.settled() }
        XCTAssertEqual(r.model.count, 60); XCTAssertEqual(r.session.snapshot.framesLeft, 0)
        r.session.userAskedNext()
        XCTAssertEqual(r.session.phase, .ended(.frameCap)); XCTAssertEqual(r.model.count, 60)
        XCTAssertTrue(r.session.snapshot.message.contains("60"))
        XCTAssertTrue(r.speech.lines.last?.contains("60 screens") == true)
    }

    func testTenMinutesThenTheSessionStops() async {
        let r = SessionRig([.success("say \"ok\"\n")]).running()
        r.env.clock.advance(599_000); r.session.tick(); XCTAssertEqual(r.session.phase, .waiting)
        XCTAssertEqual(r.session.snapshot.nextTickMs, 1_000 + FrameGate.maxDurationMs, "the session asks to be woken for the cap")
        r.env.clock.advance(1_000); r.session.tick()
        XCTAssertEqual(r.session.phase, .ended(.timeCap)); XCTAssertTrue(r.session.snapshot.message.contains("10 minutes"))
    }

    func testTheBroadcastEndingEndsTheSessionAndDeletesFrames() {
        let r = SessionRig().running()
        r.session.broadcastEnded()
        XCTAssertEqual(r.session.phase, .ended(.broadcastEnded)); XCTAssertEqual(r.frames.deleted, 1)
        XCTAssertTrue(r.speech.spoken.isEmpty, "nothing is spoken for a broadcast that is already gone")
    }

    func testAFailedRequestKeepsTheSessionAliveAndHidesTheKey() async {
        let key = "sk-abc123456789012345"
        let r = SessionRig([.failure(ModelFailure("api.openai.com answered 500 \(key)"))]).running()
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertEqual(r.session.phase, .waiting); XCTAssertFalse(r.session.snapshot.message.contains(key))
        XCTAssertTrue(r.session.snapshot.message.contains("api.openai.com"))
    }

    func testThreeFailuresInARowEndTheSession() async {
        let f: Result<String, Error> = .failure(ModelFailure("boom"))
        let r = SessionRig([f, f, f]).running()
        for _ in 0..<3 { r.session.userAskedNext(); await r.session.settled() }
        guard case .ended(.error) = r.session.phase else { return XCTFail("\(r.session.phase)") }
    }

    func testAnEmptyReplyIsSaidOutLoudNotSilence() async {
        let r = SessionRig([.success("")]).running()
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertTrue(r.speech.lines.first?.contains("could not see an answer") == true)
    }

    func testAnAudioInterruptionPausesAndResumeSendsTheWaitingAsk() async {
        let r = SessionRig([.success(hotspotReply)]).running()
        r.session.audioInterrupted(began: true)
        XCTAssertEqual(r.session.phase, .paused); XCTAssertTrue(r.session.snapshot.openToContinue)
        r.session.userAskedNext(); XCTAssertEqual(r.model.count, 0)
        r.session.audioInterrupted(began: false); await r.session.settled()
        XCTAssertEqual(r.model.count, 1); XCTAssertFalse(r.session.snapshot.openToContinue)
    }

    func testASuspendedAppSendsNothing() {
        let r = SessionRig([.success(hotspotReply)]).running()
        r.session.setSuspended(true); r.session.userAskedNext()
        XCTAssertEqual(r.model.count, 0); XCTAssertTrue(r.session.snapshot.openToContinue)
    }

    func testFollowMeSendsByItselfOnceTheScreenSettlesButNotWhileTheGuideTalks() async {
        let r = SessionRig([.success("say \"Tap it.\"\n"), .success("say \"Next.\"\n")], pacing: .followMe).running()
        r.env.clock.advance(599); r.session.tick(); XCTAssertEqual(r.model.count, 0)
        r.env.clock.advance(1); r.session.tick(); XCTAssertEqual(r.session.phase, .thinking)
        await r.session.settled(); XCTAssertEqual(r.model.count, 1)
        XCTAssertEqual(r.session.phase, .speaking)
        r.frames.put(); r.session.frameArrived(); r.env.clock.advance(5_000); r.session.tick()
        XCTAssertEqual(r.model.count, 1, "no new picture while the guide is still talking")
        r.speech.finish(); await r.session.settled()
        XCTAssertEqual(r.model.count, 2)
    }

    func testTheReplayKeepsTheAnnotatedPictureOnlyInMemoryAndOnlyWhileRunning() async {
        let r = SessionRig([.success(hotspotReply)]).running()
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertEqual(r.session.replay?.steps.count, 2); XCTAssertEqual(r.session.replay?.frame.width, 390)
        r.session.stop(); XCTAssertNil(r.session.replay)
    }

    func testSnapshotsReachTheSinkAndAudioIsNeededOnlyWhileRunning() async {
        let r = SessionRig([.success(hotspotReply)]).running()
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertFalse(r.sink.snapshots.isEmpty); XCTAssertTrue(r.sink.snapshots.last!.audioNeeded)
        XCTAssertEqual(r.sink.snapshots.last?.goal, "turn on hotspot")
        r.session.stop(); XCTAssertFalse(r.sink.snapshots.last!.audioNeeded)
    }

    func testANewSessionStartsCleanAfterTheOldOneEnded() async {
        let r = SessionRig([.success(hotspotReply)]).running()
        r.session.userAskedNext(); r.session.stop(); await r.session.settled()
        XCTAssertEqual(r.session.start(goal: "again"), .started)
        XCTAssertEqual(r.session.snapshot.framesSent, 0); XCTAssertEqual(r.session.phase, .awaitingConsent)
    }

    func testSpeechUsesTheLanguageTagAndChunks() async {
        let r = SessionRig([.success("say \"\(String(repeating: "word ", count: 80))\"\n")]).running()
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertEqual(r.speech.languages, ["en-US"])
        XCTAssertGreaterThan(r.speech.spoken[0].count, 1); XCTAssertTrue(r.speech.spoken[0].allSatisfy { $0.utf16.count <= VoiceText.chunkMax })
    }
}
