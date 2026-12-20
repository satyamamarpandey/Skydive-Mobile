import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// The drive session: the preconditions of a run, the modes, the confirmation on the way, and every way a run stops (spec 9.4, 12.4 I14).
final class SessionTests: XCTestCase {
    func rig(_ replies: [String] = [], items: [SimText]? = nil, profile: HidProfile = .default) async throws -> DriveRig { try await DriveRig.make(items: items, replies: replies, profile: profile) }

    // MARK: before a run

    func goodReadiness() -> DriveReadiness {
        var r = DriveReadiness()
        r.selfTestPassed = true; r.disclosureAccepted = true; r.providerAllowed = true; r.broadcastLive = true; r.frameAgeMs = 300; r.link = .ready; r.sessionPhase = .armed
        r.boardProfile = .composite; r.calibrated = true
        return r
    }

    func testAFullyReadyDriveRunMayStart() { XCTAssertNil(DrivePreflight.check(mode: .drive, goodReadiness())) }

    func testEveryMissingPieceBlocksADriveRun() {
        let cases: [(String, (inout DriveReadiness) -> Void, DriveBlocker)] = [
            ("kill switch", { $0.killSwitchEngaged = true }, .killSwitch),
            ("self-test", { $0.selfTestPassed = false }, .selfTest),
            ("disclosure", { $0.disclosureAccepted = false }, .disclosure),
            ("provider not allowed", { $0.providerAllowed = false }, .providerNotAllowed),
            ("no broadcast", { $0.broadcastLive = false }, .noBroadcast),
            ("no frame", { $0.frameAgeMs = nil }, .staleFrames),
            ("old frame", { $0.frameAgeMs = 6_000 }, .staleFrames),
            ("no link", { $0.link = nil }, .notPaired),
            ("needs pairing", { $0.link = .needsPairing }, .notPaired),
            ("secret rejected", { $0.link = .secretRejected }, .notPaired),
            ("connecting", { $0.link = .connecting }, .notConnected),
            ("reconnecting", { $0.link = .reconnecting(attempt: 2) }, .notConnected),
            ("stopped link", { $0.link = .stopped }, .notArmed("its stop button was pressed; release it on the board, then arm it")),
            ("hold", { $0.sessionPhase = .hold }, .notArmed("it is holding")),
            ("session stopped", { $0.sessionPhase = .stopped }, .notArmed("its stop button was pressed")),
            ("no session", { $0.sessionPhase = nil }, .notArmed("the session has not started")),
            ("no mouse", { $0.boardProfile = .keyboardOnly }, .boardHasNoMouse),
            ("no calibration", { $0.calibrated = false }, .notCalibrated),
        ]
        for (name, change, expected) in cases {
            var r = goodReadiness(); change(&r)
            XCTAssertEqual(DrivePreflight.check(mode: .drive, r), expected, name)
        }
    }

    func testADryRunNeedsNoBoardButStillTheBroadcastTheSelfTestAndTheKillSwitchOff() {
        var r = goodReadiness(); r.link = nil; r.sessionPhase = nil; r.boardProfile = nil; r.calibrated = false
        XCTAssertNil(DrivePreflight.check(mode: .dryRun, r))
        r.broadcastLive = false
        XCTAssertEqual(DrivePreflight.check(mode: .dryRun, r), .noBroadcast)
        r = goodReadiness(); r.killSwitchEngaged = true
        XCTAssertEqual(DrivePreflight.check(mode: .dryRun, r), .killSwitch)
    }

    func testARunWithoutAPairedBoardDoesNotStartAndSendsNothing() async throws {
        let r = try await rig(["tap 60 70\n"])
        r.link = .needsPairing; r.phase = nil
        let res = await r.session.run(task: "pick wallpaper", mode: .drive)
        XCTAssertFalse(res.ok)
        XCTAssertEqual(res.blocked?.code, "start:not-paired")
        XCTAssertTrue(r.board.sent.isEmpty)
        XCTAssertTrue(r.model.requests.isEmpty, "the model is not even asked")
        XCTAssertEqual(r.audit.list().first?.code, "start:not-paired")
        XCTAssertFalse(r.session.isActive)
    }

    func testARunWithABoardThatIsNotArmedDoesNotStart() async throws {
        for (phase, link) in [(BridgeKit.SessionPhase.hold, LinkState.ready), (.stopped, .stopped), (.disconnected, .reconnecting(attempt: 1))] {
            let r = try await rig(["tap 60 70\n"])
            r.phase = phase; r.link = link
            let res = await r.session.run(task: "x", mode: .drive)
            XCTAssertTrue(res.blocked?.code.hasPrefix("start:not-") == true, "\(phase) \(String(describing: res.blocked))")
            XCTAssertTrue(r.board.sent.isEmpty)
        }
    }

    func testARunWithoutALiveBroadcastDoesNotStartInEitherMode() async throws {
        for mode in [DriveMode.drive, .dryRun] {
            let r = try await rig(["tap 60 70\n"])
            r.broadcastLive = false
            let res = await r.session.run(task: "x", mode: mode)
            XCTAssertEqual(res.blocked?.code, "start:no-broadcast", "\(mode)")
            XCTAssertTrue(r.model.requests.isEmpty)
        }
    }

    func testAFailedSelfTestOrAnEngagedKillSwitchKeepsARunFromStartingUntilTheSwitchIsReleased() async throws {
        let r = try await rig(["done \"ok\"\n", "done \"ok\"\n"])
        r.selfTest = false
        var res = await r.session.run(task: "x", mode: .dryRun)
        XCTAssertEqual(res.blocked?.code, "start:self-test")
        r.selfTest = true
        r.kill.engage()
        res = await r.session.run(task: "x", mode: .dryRun)
        XCTAssertEqual(res.blocked?.code, "start:kill-switch")
        r.kill.release()
        res = await r.session.run(task: "x", mode: .dryRun)
        XCTAssertTrue(res.ok, res.summary)
    }

    // MARK: modes

    func testADryRunPlansTheStepsAndTheBoardNeverMoves() async throws {
        let r = try await rig(["tap 60 70\nsay \"I would tap Wallpaper\"\n"])
        r.link = nil; r.phase = nil
        let res = await r.session.run(task: "pick wallpaper", mode: .dryRun)
        XCTAssertTrue(res.ok, res.summary)
        XCTAssertEqual(res.summary, "dry run: planned 2 steps, changed nothing")
        XCTAssertTrue(r.board.sent.isEmpty)
        XCTAssertEqual(r.audit.list().first { $0.verb == "tap" }?.outcome, "planned")
        XCTAssertEqual(r.ui.spoken, ["I would tap Wallpaper"])
        XCTAssertTrue(r.model.requests[0].system.contains("This is a dry run"))
    }

    func testADriveRunAsksThenActsAndTellsTheModelWhatHappened() async throws {
        let r = try await rig(["tap 60 70\n"])
        let t = r.answer(DriveRig.boardButton)
        let res = await r.session.run(task: "pick wallpaper", mode: .drive)
        await t.value
        XCTAssertTrue(res.ok, res.summary)
        XCTAssertEqual(res.summary, "nothing more")
        XCTAssertEqual(r.phone.clicks.count, 1)
        let e = r.audit.list().first { $0.verb == "tap" }
        XCTAssertEqual(e?.outcome, "ran"); XCTAssertEqual(e?.confirmed, true)
        XCTAssertEqual(r.model.requests.count, 2)
        XCTAssertTrue(r.model.requests[1].messages.last!.content.contains("tap 60 70: ok"))
        XCTAssertTrue(r.model.requests[0].system.contains("OCR"))
        XCTAssertEqual(r.session.snapshot.phase, .done)
    }

    func testTheConfirmationNumberIsNeverSpokenSentToTheModelOrWrittenToTheLog() async throws {
        let r = try await rig(["tap 60 70\n"])
        var shown = ""
        let t = r.answer { b, p in shown = p.display.code; DriveRig.sayNumber(b, p) }
        _ = await r.session.run(task: "pick wallpaper", mode: .drive)
        await t.value
        XCTAssertEqual(shown, "97")
        XCTAssertTrue(r.ui.snapshots.contains { $0.confirmation?.code == "97" }, "the number is on the screen")
        XCTAssertFalse(r.ui.spoken.joined().contains("97"))
        for q in r.model.requests { XCTAssertFalse(q.system.contains("97")); XCTAssertFalse(q.messages.map(\.content).joined().contains("97")) }
        let log = String(decoding: try JSONEncoder().encode(r.audit.list()), as: UTF8.self)
        XCTAssertFalse(log.contains("97"))
    }

    func testWhatIsHeardWhileUpdraftSpeaksNeverConfirmsButTheSameWordsAfterwardsDo() async throws {
        let r = try await rig(["tap 60 70\n"])
        let t = r.answer { b, p in
            r.session.heard("confirm \(p.code)", whileSpeaking: true)
            XCTAssertTrue(b.isPending)
            // Security review of I14: the recogniser repeats the words of an utterance in every later report of it, so the same text again
            // is still the words heard while Updraft spoke. Said again as a new utterance, they count.
            r.session.heard("confirm \(p.code)", whileSpeaking: false)
            XCTAssertTrue(b.isPending, "the same utterance, reported again after the speech ended, is not an answer")
            r.session.utteranceEnded()
            r.session.heard("confirm \(p.code)", whileSpeaking: false)
        }
        let res = await r.session.run(task: "x", mode: .drive)
        await t.value
        XCTAssertTrue(res.ok); XCTAssertEqual(r.phone.clicks.count, 1)
    }

    func testThreeWrongNumbersCancelTheStepAndTheRun() async throws {
        let r = try await rig(["tap 60 70\n"])
        let t = r.answer { b, _ in for n in [11, 12, 13] { r.session.heard("confirm \(n)", whileSpeaking: false) } }
        let res = await r.session.run(task: "x", mode: .drive)
        await t.value
        XCTAssertFalse(res.ok)
        XCTAssertEqual(res.summary, "cancelled: you declined a step")
        XCTAssertTrue(r.phone.clicks.isEmpty)
        // the confirmation is read aloud first (spec 9.4, security review of I14), then the answer to three wrong numbers
        XCTAssertEqual(r.ui.spoken.count, 2)
        XCTAssertTrue(r.ui.spoken.first?.hasPrefix("Allow this?") ?? false)
        XCTAssertEqual(r.ui.spoken.last, "Okay, I did not do that.")
    }

    func testNobodyAnsweringEndsTheRunAsCancelledNeverAsAllowed() async throws {
        let r = try await rig(["tap 60 70\n"])
        let t = r.answer { _, _ in r.clock.advance(to: r.clock.now + 24_500); r.session.tick() }
        let res = await r.session.run(task: "x", mode: .drive)
        await t.value
        XCTAssertFalse(res.ok)
        XCTAssertEqual(res.summary, "cancelled: nobody answered in time")
        XCTAssertTrue(r.phone.clicks.isEmpty)
        XCTAssertEqual(r.audit.list().first { $0.verb == "tap" }?.outcome, "timeout")
    }

    func testAPermissionRefusalEndsTheWholeRunNotJustTheStep() async throws {
        let r = try await rig(["tap 60 70\ntap 60 70\n"])
        r.front = .unknown
        let res = await r.session.run(task: "x", mode: .drive)
        XCTAssertFalse(res.ok)
        XCTAssertEqual(res.blocked?.code, "perm:policy")
        XCTAssertEqual(r.audit.list().filter { $0.verb == "tap" }.count, 1, "the second line never reached the gate")
        XCTAssertTrue(r.board.sent.isEmpty)
        XCTAssertEqual(r.session.snapshot.phase, .blocked)
    }

    func testAnInstantCommandIsThePersonsOwnWordsAndStillAsks() async throws {
        let r = try await rig([])
        let t = r.answer(DriveRig.boardButton)
        let res = await r.session.run(task: "go home", mode: .drive)
        await t.value
        XCTAssertTrue(res.instant)
        XCTAssertTrue(res.ok, res.summary)
        XCTAssertTrue(r.model.requests.isEmpty, "no model for an instant command")
        XCTAssertTrue(r.board.sent.contains(.key(modifiers: Keys.leftGUI, usage: Keys.h, action: .tap)))
        XCTAssertEqual(r.audit.list().first { $0.verb == "press" }?.confirmed, true)
    }

    func testTypedTextIsNeverWrittenToTheLogOnlyItsLength() async throws {
        let r = try await rig(["type \"hello secret\"\n"])
        let t = r.answer(DriveRig.boardButton)
        _ = await r.session.run(task: "type hello secret", mode: .drive)
        await t.value
        let e = r.audit.list().first { $0.verb == "type" }
        XCTAssertEqual(e?.desc, "Type 12 characters")
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(r.audit.list()), as: UTF8.self).contains("secret"))
    }

    func testABlockedScreenAppearingAfterAnActionEndsTheRunAndNothingMoreIsSent() async throws {
        let r = try await rig(["tap 60 70\n", "tap 60 70\n"])
        r.board.onSend = { [unowned r] _, c in
            if case .hold = c { r.board.status = .hold }
            if case .release = c { r.board.status = .ready }
            if case .button(.left, .click, _) = c {
                r.phone.schedule(.setItems([SimText(text: "Enter Passcode", rect: PixelRect(x: 20, y: 40, w: 150, h: 20))]), at: r.clock.now + 30)
            }
        }
        let t = r.answer(DriveRig.boardButton)
        let res = await r.session.run(task: "x", mode: .drive)
        await t.value
        XCTAssertFalse(res.ok)
        XCTAssertEqual(res.blocked?.code, "perm:protected")
        XCTAssertEqual(r.phone.clicks.count, 1)
        XCTAssertEqual(r.model.requests.count, 1, "the model is not shown the protected screen, and is not asked again")
        XCTAssertTrue(r.audit.list().contains { $0.outcome == "contained" })
    }

    func testAProtectedScreenIsNeverDescribedToTheModel() async throws {
        let r = try await rig(["done \"x\"\n"], items: [SimText(text: "Enter Passcode", rect: PixelRect(x: 20, y: 40, w: 150, h: 20)), SimText(text: "Secret Thing", rect: PixelRect(x: 20, y: 90, w: 100, h: 20))])
        _ = await r.session.run(task: "x", mode: .dryRun)
        let sent = r.model.requests.flatMap { $0.messages.map(\.content) }.joined()
        XCTAssertFalse(sent.contains("Secret Thing"))
        XCTAssertFalse(sent.contains("Enter Passcode"))
        XCTAssertTrue(sent.contains("NOT PERMITTED"))
        XCTAssertNil(r.model.requests[0].image, "no picture goes to the model")
    }

    func testPausingCancelsTheConfirmationAndOnlyResumeContinuesWithAFreshScreen() async throws {
        let r = try await rig(["tap 60 70\n", "done \"after resume\"\n"])
        let t = r.answer { _, _ in r.session.pause("touch") }
        let run = Task { await r.session.run(task: "x", mode: .drive) }
        await t.value
        for _ in 0..<5_000 where r.session.snapshot.phase != .paused("touch") || r.broker.isPending || r.actor.state != .idle { try? await Task.sleep(nanoseconds: 200_000) }
        XCTAssertEqual(r.session.snapshot.phase, .paused("touch"))
        XCTAssertFalse(r.broker.isPending)
        XCTAssertTrue(r.phone.clicks.isEmpty)
        try? await Task.sleep(nanoseconds: 30_000_000)
        XCTAssertTrue(r.session.isActive, "never resumes by itself")
        XCTAssertEqual(r.model.requests.count, 1)
        XCTAssertTrue(r.session.resume())
        let res = await run.value
        XCTAssertEqual(res.summary, "after resume")
        XCTAssertEqual(r.model.requests.count, 2)
        XCTAssertTrue(r.model.requests[1].messages.last!.content.contains("not run"))
    }

    // MARK: every stop path

    func stopDuringConfirmation(_ reason: StopReason, file: StaticString = #filePath, line: UInt = #line, _ trigger: @escaping @Sendable (DriveRig) -> Void) async throws {
        let r = try await rig(["tap 60 70\ntap 60 70\n"])
        let t = r.answer { _, _ in trigger(r) }
        let res = await r.session.run(task: "x", mode: .drive)
        await t.value
        XCTAssertEqual(res.stopped, reason, file: file, line: line)
        XCTAssertFalse(res.ok, file: file, line: line)
        XCTAssertTrue(r.phone.clicks.isEmpty, "nothing was clicked", file: file, line: line)
        XCTAssertTrue(r.board.motionSent.isEmpty, file: file, line: line)
        XCTAssertGreaterThanOrEqual(r.board.releaseAllCount, 1, "every button and key released", file: file, line: line)
        XCTAssertFalse(r.broker.isPending, file: file, line: line)
        XCTAssertFalse(r.session.isActive, file: file, line: line)
        XCTAssertEqual(r.audit.list().first?.code, reason.auditCode, file: file, line: line)
        XCTAssertEqual(r.session.snapshot.phase, .stopped(reason), file: file, line: line)
    }

    func testStopFromTheApp() async throws { try await stopDuringConfirmation(.appStop) { $0.session.stop(.appStop) } }
    func testStopFromTheLiveActivity() async throws { try await stopDuringConfirmation(.liveActivityStop) { $0.session.stop(.liveActivityStop) } }
    func testStopFromControlCenter() async throws { try await stopDuringConfirmation(.controlCenter) { $0.session.stop(.controlCenter) } }
    func testStopFromTheBoardButton() async throws { try await stopDuringConfirmation(.boardButton) { $0.session.boardEvent(.stopPressed) } }
    func testStopWhenTheLinkIsLost() async throws { try await stopDuringConfirmation(.linkLoss) { $0.session.boardEvent(.linkLost) } }
    func testStopWhenTheBroadcastEnds() async throws { try await stopDuringConfirmation(.broadcastEnded) { $0.session.broadcastEnded() } }
    func testStopWhenTheSelfTestFails() async throws { try await stopDuringConfirmation(.selfTestFailed) { $0.session.selfTestFailed() } }
    func testStopByTheKillSwitch() async throws { try await stopDuringConfirmation(.killSwitch) { $0.kill.engage() } }
    func testStopByVoiceAlsoWhileUpdraftIsSpeaking() async throws { try await stopDuringConfirmation(.spokenStop) { $0.session.heard("stop", whileSpeaking: true) } }

    func testTheFirstStopReasonWins() async throws {
        let r = try await rig(["tap 60 70\n"])
        let t = r.answer { _, _ in r.session.stop(.boardButton); r.session.stop(.appStop) }
        let res = await r.session.run(task: "x", mode: .drive)
        await t.value
        XCTAssertEqual(res.stopped, .boardButton)
    }

    func testStopWorksWhilePaused() async throws {
        let r = try await rig(["tap 60 70\n"])
        let t = r.answer { _, _ in r.session.pause("touch") }
        let run = Task { await r.session.run(task: "x", mode: .drive) }
        await t.value
        for _ in 0..<2_000 where r.session.snapshot.phase != .paused("touch") { try? await Task.sleep(nanoseconds: 200_000) }
        r.session.stop(.appStop)
        let res = await run.value
        XCTAssertEqual(res.stopped, .appStop)
    }

    func testALinkLossDuringADryRunIsNotAStopBecauseNothingNeedsTheBoard() async throws {
        let r = try await rig(["tap 60 70\n"])
        let t = Task { for _ in 0..<50 { r.session.boardEvent(.linkLost); try? await Task.sleep(nanoseconds: 100_000) } }
        let res = await r.session.run(task: "x", mode: .dryRun)
        await t.value
        XCTAssertNil(res.stopped)
    }

    func testStopEventsWithNoRunAreIgnoredAndLeaveNothingForTheNextRun() async throws {
        let r = try await rig(["done \"fine\"\n"])
        r.session.boardEvent(.stopPressed); r.session.stop(.appStop); r.session.broadcastEnded()
        XCTAssertNil(r.session.currentStopReason)
        let res = await r.session.run(task: "x", mode: .dryRun)
        XCTAssertTrue(res.ok, res.summary)
        XCTAssertGreaterThanOrEqual(r.board.releaseAllCount, 1, "the hands were still told to release, which is harmless")
    }

    func testAStopWhileTheModelIsStillStreamingEndsTheRunAtOnce() async throws {
        let r = try await rig([])
        let slow = SlowModel()
        let session = DriveSession(actor: r.actor, env: r.env, model: slow, broker: r.broker, tracker: r.tracker, audit: r.audit, readiness: { var d = DriveReadiness(); d.selfTestPassed = true; d.disclosureAccepted = true; d.providerAllowed = true; d.broadcastLive = true; d.frameAgeMs = 100; return d })
        let run = Task { await session.run(task: "x", mode: .dryRun) }
        for _ in 0..<5_000 where !slow.started { try? await Task.sleep(nanoseconds: 200_000) }
        XCTAssertTrue(slow.started)
        session.stop(.appStop)
        let res = await run.value
        XCTAssertEqual(res.stopped, .appStop)
    }

    final class SlowModel: DriveModel, @unchecked Sendable {
        private(set) var started = false
        func stream(_ req: ModelRequest) -> AsyncThrowingStream<String, Error> {
            AsyncThrowingStream { c in
                self.started = true
                let t = Task { while !Task.isCancelled { try? await Task.sleep(nanoseconds: 1_000_000) }; c.finish(throwing: CancellationError()) }
                c.onTermination = { _ in t.cancel() }
            }
        }
    }

    // MARK: the buttons

    @MainActor
    func testTheLiveActivityStopReachesTheSessionThroughTheControlDispatcher() async throws {
        let r = try await rig(["tap 60 70\n"])
        let adapter = DriveControlAdapter(session: r.session, reason: .liveActivityStop)
        let notifier = RecordingNotifier()
        let dispatcher = ControlDispatcher(session: adapter, settings: { AppSettings() }, consent: ConsentLedger(store: InMemoryKeyValueStore()), notifier: notifier, group: "g")
        let t = r.answer { _, _ in
            Task { @MainActor in XCTAssertEqual(dispatcher.handle(.stop), .forwarded) }
        }
        let res = await r.session.run(task: "x", mode: .drive)
        await t.value
        XCTAssertEqual(res.stopped, .liveActivityStop)
        XCTAssertEqual(dispatcher.handle(.stop), .stoppedWithoutSession, "with no run, Stop still ends the broadcast")
        XCTAssertTrue(notifier.posted.contains(DarwinNotice.stop(group: "g")))
        adapter.userAskedNext(); adapter.repeatStep()
    }

    func testTheKillSwitchPersistsAndOnlyItsOwnReleaseClearsIt() {
        let store = InMemoryKeyValueStore()
        let k = KillSwitch(store: store)
        XCTAssertFalse(k.isEngaged)
        let fired = Flag()
        k.onEngage { fired.set() }
        k.engage()
        XCTAssertTrue(fired.value)
        XCTAssertTrue(KillSwitch(store: store).isEngaged, "survives a relaunch")
        k.release()
        XCTAssertFalse(KillSwitch(store: store).isEngaged)
    }

    final class Flag: @unchecked Sendable { private(set) var value = false; func set() { value = true } }

    func testStopWordsInEveryShippedLanguageAndNoFalseOnes() {
        for w in ["stop", "Stop!", "stopp", "para", "pare", "arrête", "berhenti", "стоп", "रुको", "قف", "止まれ", "停止", "dur", "halt"] {
            XCTAssertTrue(StopWords.matches(w), w)
        }
        for w in ["go on", "open notes", "", "tap the stopwatch"] { XCTAssertFalse(StopWords.matches(w), w) }
    }
}

extension DriveRig {
    var env: DriveEnvironment {
        DriveEnvironment(frames: phone, clock: phone.clock, registry: { self.registry }, permissions: { self.permissions }, settings: { self.settings }, selfTestPassed: { self.selfTest },
                         hidProfile: { self.hid }, keyboardBoard: { .composite }, pasteboardAvailable: { true }, touchDistinguishable: { false }, front: { self.front })
    }
}
