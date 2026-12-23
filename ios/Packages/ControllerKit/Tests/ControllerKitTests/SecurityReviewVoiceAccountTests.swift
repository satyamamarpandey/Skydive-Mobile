import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// Security review of the streaming voice and the account hold on the controller (docs/REALTIME-VOICE-SPEC.md R4, R5; docs/ACCOUNTS-SPEC.md 5, AC12).
/// The session and the driver run on the simulated phone and board; the controller app's own files cannot be compiled on Linux and are read as text.
final class SecurityReviewVoiceAccountTests: XCTestCase {
    func rig(matters: Bool = true, replies: [String] = []) async throws -> DriveRig {
        let r = try await DriveRig.make(replies: replies)
        if matters { r.settings = DeviceSettings(askLevel: .whenItMatters, whenItMattersUnlocked: true) }
        return r
    }

    func driver(_ r: DriveRig) -> ClauseDriver {
        ClauseDriver(session: r.session, mode: .drive, clock: r.clock, langs: ["en"], config: StreamConfig(stream: true, earlyOpen: true, stableMs: 350))
    }

    func acts(_ r: DriveRig) -> [BridgeCommand] {
        r.board.sent.filter { c in
            switch c { case .hold, .release, .releaseAll, .expectConfirm, .ping: return false; default: return true }
        }
    }

    func say(_ d: ClauseDriver, _ r: DriveRig, _ sentence: String, gen: Int, final: Bool = true) async {
        var said: [String] = []
        for w in sentence.split(separator: " ") {
            said.append(String(w))
            r.clock.advance(to: r.clock.now + 250)
            d.partial(said.joined(separator: " "), generation: gen)
            await d.settle()
        }
        if final { r.clock.advance(to: r.clock.now + 100); d.final(sentence, generation: gen, confidence: 0.9); await d.settle() }
    }

    // MARK: R4. A driver that starts while Updraft is still speaking takes nothing it hears for the person

    /// The person tapped "Stop listening" and then "Speak" while Updraft was still reading out an answer (the run that spoke it has ended, so nothing
    /// stopped the voice). The new stream knows nothing of the speech the old one was told about. What the microphone hears first is Updraft reading
    /// model-written text, which a screen can steer: it must neither run as a clause nor go to the model as the person's task.
    func testADriverStartedWhileUpdraftIsStillSpeakingRunsNothingAndAsksTheModelNothing() async throws {
        let r = try await rig()
        let d = driver(r)
        d.listen(generation: 1, speaking: true); await d.settle()
        await say(d, r, "scroll down", gen: 1, final: false)
        XCTAssertTrue(acts(r).isEmpty, "Updraft's own voice saying \"scroll down\" moved the screen")
        await say(d, r, "scroll down and send the message to everyone", gen: 1)
        XCTAssertTrue(acts(r).isEmpty, "nothing of a tainted recognition runs, at the final either")
        XCTAssertTrue(r.model.requests.isEmpty, "and its text is not handed to the model as the person's task")
        XCTAssertFalse(r.broker.isPending)
        XCTAssertTrue(r.audit.list().isEmpty)
    }

    func testOnceTheVoiceHasStoppedTheNextSentenceIsThePersonsAgain() async throws {
        let r = try await rig()
        let d = driver(r)
        d.listen(generation: 1, speaking: true); await d.settle()
        await say(d, r, "go back", gen: 1)                    // the tainted recognition ends with its own final
        XCTAssertTrue(acts(r).isEmpty)
        d.speaking(false); await d.settle()
        await say(d, r, "scroll down", gen: 2)
        XCTAssertFalse(acts(r).isEmpty, "the taint is lifted with the speech: the layer is not left deaf")
    }

    func testListeningStartedInSilenceIsNotTainted() async throws {
        let r = try await rig()
        let d = driver(r)
        d.listen(generation: 1); await d.settle()
        await say(d, r, "scroll down", gen: 1)
        XCTAssertFalse(acts(r).isEmpty)
    }

    // MARK: R5. Stop wins at once, also in the moment between the look at the screen and the model's first word

    /// The model whose stream never says a word, and that is stopped in the very call that opens the stream: the place a Stop lands when it arrives
    /// after the turn's stop check and before the session has a handle on the turn. The stream ends only when it is released or terminated.
    final class StalledModel: DriveModel, @unchecked Sendable {
        var onStream: (@Sendable () -> Void)?
        private let lock = NSLock()
        private var conts: [AsyncThrowingStream<String, Error>.Continuation] = []
        func stream(_ req: ModelRequest) -> AsyncThrowingStream<String, Error> {
            onStream?()
            return AsyncThrowingStream { c in self.lock.lock(); self.conts.append(c); self.lock.unlock() }
        }
        func release() { lock.lock(); let all = conts; conts = []; lock.unlock(); for c in all { c.finish() } }
    }

    func testAStopThatLandsJustBeforeTheModelStreamIsHeldStillEndsTheRunAtOnce() async throws {
        let r = try await rig(matters: false)
        let stalled = StalledModel()
        let session = DriveSession(actor: r.actor, env: r.env, model: stalled, broker: r.broker, tracker: r.tracker, audit: r.audit,
                                   readiness: { var d = DriveReadiness(); d.selfTestPassed = true; d.disclosureAccepted = true; d.providerAllowed = true; d.broadcastLive = true; d.frameAgeMs = 100; return d })
        stalled.onStream = { [weak session] in session?.stop(.appStop) }
        let done = Ended()
        let run = Task { () -> DriveResult in let res = await session.run(task: "tell me what is on this screen", mode: .dryRun); done.set(); return res }
        for _ in 0..<15_000 where !done.value { try? await Task.sleep(nanoseconds: 200_000) }     // three seconds of real time at most
        let endedByItself = done.value
        stalled.release()                                                                          // so a failing run does not hang the suite
        let res = await run.value
        XCTAssertTrue(endedByItself, "Stop was pressed and the run went on waiting for a model that says nothing")
        XCTAssertEqual(res.stopped, .appStop)
        XCTAssertFalse(session.isActive)
    }

    final class Ended: @unchecked Sendable {
        private let lock = NSLock()
        private var v = false
        var value: Bool { lock.lock(); defer { lock.unlock() }; return v }
        func set() { lock.lock(); v = true; lock.unlock() }
    }

    // MARK: the controller app's wiring, read as text

    func app(_ rel: String) throws -> String {
        SourceRulesTests.code(try String(contentsOf: SourceRulesTests.root.appendingPathComponent("ios/\(rel)"), encoding: .utf8))
    }

    func testTheAppTellsANewDriverThatUpdraftIsSpeaking() throws {
        let c = try app("ControllerApp/DriveCoordinator.swift")
        XCTAssertTrue(c.contains("driver.listen(generation: recognizer.generation, speaking: own)"), "a driver made while the speaker talks must start tainted (R4)")
        XCTAssertFalse(c.contains("driver.listen(generation: recognizer.generation)"), "no listen without the speaking state")
        XCTAssertTrue(c.contains("if speaker.isSpeaking { return true }"), "what the synthesiser itself says counts, not only what was counted")
        let out = try app("App/Platform/SpeechSynthesizerOutput.swift")
        XCTAssertTrue(out.contains("var isSpeaking: Bool { synthesizer.isSpeaking || tally.isSpeaking }"))
    }

    func testTheMicrophoneOfTheVoiceLayerDoesNotOpenWhileAnAccountScreenIsOpen() throws {
        let c = try app("ControllerApp/DriveCoordinator.swift")
        guard let f = c.range(of: "func listenForCommand(mode: DriveMode) {") else { return XCTFail("listenForCommand is gone") }
        let first = String(c[f.upperBound...].prefix(200))
        XCTAssertTrue(first.contains("!actionHold.isHeld"), "ACCOUNTS-SPEC 5 item 3: while the latch is held the microphone session is closed, and realtime voice does not start")
    }

    func testAFrameThatWasBeingReadWhenTheAccountScreenOpenedIsNotKept() throws {
        let c = try app("ControllerApp/BroadcastFrameProvider.swift")
        guard let made = c.range(of: "let f = ScreenFrame(luma: luma, table: table)"), let kept = c.range(of: "newestFrame = f"), let told = c.range(of: "onFrame?(f)") else { return XCTFail("ingest changed shape") }
        let between = String(c[made.upperBound..<kept.lowerBound])
        XCTAssertTrue(between.contains("if discarding { lock.unlock(); return }"), "AC12: the frame is dropped if the hold began while it was being recognised")
        XCTAssertLessThan(kept.lowerBound, told.lowerBound)
        XCTAssertEqual(c.components(separatedBy: "newestFrame = f").count - 1, 1, "one place keeps a frame")
    }

    func testTheDailyAccountCheckWaitsForADriveRunToo() throws {
        let c = try app("ControllerApp/DriveCoordinator.swift")
        XCTAssertTrue(c.contains("account.runActive = {"), "ACCOUNTS-SPEC 3.7: the daily check is skipped while a run is active; the controller's runs count")
        XCTAssertTrue(c.contains("self?.runTask != nil"))
    }
}
