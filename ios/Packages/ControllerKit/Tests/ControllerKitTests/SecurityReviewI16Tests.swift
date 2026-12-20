import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

// Regression tests of the security review of the iPhone controller (I10 to I16). Each test names the attack it closes. Every one of them
// fails on the code before the review (the report lists the proof); none needs more than the simulated phone and board.

/// A tracker that is locked on a drawing: it reports the same place whatever the board does, and says it is tracking.
private final class DecoySensor: PointerSensor {
    let spot: PixelPoint
    private var lastAt: Double?
    init(spot: PixelPoint) { self.spot = spot }
    func read(_ frame: ScreenFrame, predicted: PixelPoint?) -> PointerObservation? { lastAt = frame.atMs; return PointerObservation(position: spot, confidence: 0.95, seq: frame.seq) }
    var isTracking: Bool { true }
    func motionAllowed(nowMs: Double, homing: Bool) -> Bool { lastAt.map { nowMs - $0 <= 500 } ?? false }
    func reset() {}
}

/// The honest sensor, on a frame that also shows a second pointer-like shape next to the pointer.
private final class TwoShapesSensor: PointerSensor {
    let inner: OracleSensor
    init(phone: SimPhone) { inner = OracleSensor(phone: phone) }
    func read(_ frame: ScreenFrame, predicted: PixelPoint?) -> PointerObservation? { inner.read(frame, predicted: predicted) }
    var isTracking: Bool { inner.isTracking }
    func motionAllowed(nowMs: Double, homing: Bool) -> Bool { inner.motionAllowed(nowMs: nowMs, homing: homing) }
    func reset() { inner.reset() }
    func lookalikes(_ frame: ScreenFrame, near p: PixelPoint) -> Int { 2 }
}

/// Hands that only write down what they were given.
private final class CaptureHands: Hands, @unchecked Sendable {
    private let lock = NSLock()
    private var got: [Command] = []
    var commands: [Command] { lock.lock(); defer { lock.unlock() }; return got }
    var capabilities: Set<HandCap> { [.tap, .text, .keys, .scroll, .global, .launch] }
    func perform(_ action: GatedAction) async -> ActionResult { lock.lock(); got.append(action.command); lock.unlock(); return .done }
    func stop() {}
}

final class SecurityReviewI16Tests: XCTestCase {
    private func element(_ id: Int, _ t: SimText) -> Element { Element(id: id, role: "text", name: t.text, x: t.rect.x, y: t.rect.y, w: t.rect.w, h: t.rect.h) }
    private func hands(_ phone: SimPhone, _ board: SimBoard, sensor: PointerSensor) async throws -> HidBridgeHands {
        var planning = MovePlannerConfig(); planning.nudgeSeed = 7
        return HidBridgeHands(pointer: board, keyboard: nil, frames: phone, sensor: sensor, calibration: try await Cal.forOracle(), confirmation: ConfirmationFlag(), clock: phone.clock,
                              profile: .default, pasteboard: nil, clearance: PasteClearance(), fastPath: nil, observer: nil, screens: .shared, planning: planning, gestures: GestureConfig())
    }

    /// Declines the confirmation if one opens within a short while (so a test that expects none does not wait on a virtual clock).
    private func declineIfAsked(_ r: DriveRig) -> Task<Bool, Never> {
        let broker = r.broker
        return Task {
            for _ in 0..<1_500 {
                if broker.current != nil { broker.decline(); return true }
                try? await Task.sleep(nanoseconds: 200_000)
            }
            return false
        }
    }

    // MARK: (2) the click lands where the gate looked

    /// A page draws a disc on its "OK" while the real pointer (hidden after a few idle seconds, so the tracker searches the whole frame and
    /// finds the drawing) is somewhere else. The planner saw "the pointer" on the target with no move and clicked: the click went wherever
    /// the real pointer was.
    func testADrawingOfThePointerOnTheTargetDoesNotGetAClick() async throws {
        let items = sampleItems()
        let phone = SimPhone(cfg: SimConfig(), items: items)
        let board = SimBoard(phone: phone)
        let target = items[1]                                   // "Bluetooth"
        let h = try await hands(phone, board, sensor: DecoySensor(spot: target.rect.center))
        XCTAssertFalse(target.rect.contains(phone.pointer(at: phone.clock.now)), "the real pointer starts somewhere else")
        let result = await h.perform(gated("tap #1", elements: [element(1, target)]))
        XCTAssertNotEqual(result, .done)
        XCTAssertTrue(phone.clicks.isEmpty, "clicked at \(phone.clicks.map(\.at)) while the gate judged \(target.rect)")
        XCTAssertTrue(result.failureText?.contains("did not move when the board moved it") ?? false, "\(result)")
    }

    func testTheRealPointerAlreadyOnTheTargetIsNudgedSeenToFollowAndThenClicks() async throws {
        let items = sampleItems()
        let phone = SimPhone(cfg: SimConfig(), items: items)
        let board = SimBoard(phone: phone)
        let h = try await hands(phone, board, sensor: OracleSensor(phone: phone))
        let first = await h.perform(gated("tap #1", elements: [element(1, items[1])]))
        let second = await h.perform(gated("tap #1", elements: [element(1, items[1])]))
        XCTAssertEqual(first, .done); XCTAssertEqual(second, .done)
        XCTAssertEqual(phone.clicks.count, 2)
        XCTAssertTrue(phone.clicks.allSatisfy { items[1].rect.contains($0.at) })
    }

    /// The real pointer is near the target and a drawn one sits exactly on it: "the pointer is inside the box" is then true of the drawing.
    func testASecondPointerLikeShapeAtTheTargetStopsTheClick() async throws {
        let items = sampleItems()
        let phone = SimPhone(cfg: SimConfig(), items: items)
        let board = SimBoard(phone: phone)
        let h = try await hands(phone, board, sensor: TwoShapesSensor(phone: phone))
        let result = await h.perform(gated("tap #1", elements: [element(1, items[1])]))
        XCTAssertTrue(result.failureText?.contains("more than one pointer-like shape") ?? false, "\(result)")
        XCTAssertTrue(phone.clicks.isEmpty)
    }

    /// `tap X Y`: the Actor judged the row under the point on its frame; the Hands looked the point up again on theirs. The action now
    /// carries the judged row, so the Hands click that text at that place or nothing.
    func testAClickAtAPointIsHandedToTheHandsAsTheRowThatWasJudged() async throws {
        let r = try await DriveRig.make()
        let capture = CaptureHands()
        let reg = r.registry
        let perms = r.permissions
        let env = DriveEnvironment(frames: r.phone, clock: r.clock, registry: { reg }, permissions: { perms },
                                   settings: { DeviceSettings(askLevel: .whenItMatters, whenItMattersUnlocked: true) }, selfTestPassed: { true }, front: { .believed("notes") })
        let broker = ConfirmationBroker(clock: r.clock)
        let actor = DriveActor(hands: capture, freezer: nil, broker: broker, env: env, clearance: PasteClearance())
        let row = r.table.rows.first { $0.name == "Bluetooth" }!
        let rep = await actor.process(makeCommand("tap \(Int(row.rect.midX)) \(Int(row.rect.midY))"), task: "x", mode: .drive, origin: .user)
        XCTAssertEqual(rep.outcome, .ran, rep.detail)
        XCTAssertEqual(capture.commands.first?.args.element?.name, "Bluetooth")
        // a bare spot is bound too: the text in its 24 px box (none) must still be what is there when the Hands look
        let yes = Task {      // a spot with no text near it always asks: the board's button answers
            for _ in 0..<20_000 { if let p = broker.current { DriveRig.boardButton(broker, p); return }; try? await Task.sleep(nanoseconds: 200_000) }
        }
        let bare = await actor.process(makeCommand("tap 180 380"), task: "x", mode: .drive, origin: .user)
        await yes.value
        XCTAssertEqual(bare.outcome, .ran, bare.detail)
        XCTAssertEqual(capture.commands.last?.args.element?.name, "")
        XCTAssertEqual(capture.commands.last?.args.element?.w, 24)
    }

    // MARK: (1) Updraft's own screen

    func frame(_ texts: [String], shade: UInt8, seq: Int, at: Double) -> ScreenFrame {
        let boxes = texts.enumerated().map { OcrBox(text: $1, rect: PixelRect(x: 20, y: 100 + Double($0) * 60, w: 140, h: 24)) }
        return ScreenFrame(luma: LumaFrame(width: 8, height: 8, pixels: [UInt8](repeating: shade, count: 64), seq: seq, atMs: at), table: OcrLayout.build(boxes, frameWidth: 200, frameHeight: 400))
    }

    /// `open "Notes"` did not leave Updraft (Spotlight closed, the app did not launch). Updraft's own steps list reads "ok: Open Notes", which
    /// was enough to believe Notes was in front: the pointer then acted in Updraft's own screens with the permissions of Notes.
    func testUpdraftsOwnScreenIsNeverBelievedToBeAnotherApp() {
        let t = FrontAppTracker(registry: { DeclaredRegistry().declaring("Notes").0 })
        t.setOwnAppInFront(true)
        t.handsOpened(appNamed: "Notes", atMs: 1_000)
        t.observe(frame(["Drive", "ok: Open Notes", "Run"], shade: 200, seq: 1, at: 1_300))
        t.observe(frame(["Drive", "ok: Open Notes", "Run"], shade: 200, seq: 2, at: 1_500))
        XCTAssertEqual(t.frontApp, .unknown, "Updraft itself is in front")
        // Notes did come to the front after all: its own screen is what makes the belief
        t.setOwnAppInFront(false)
        XCTAssertEqual(t.frontApp, .unknown, "nothing Updraft's screen showed counts")
        t.observe(frame(["Drive", "ok: Open Notes", "Run"], shade: 200, seq: 3, at: 1_700))
        XCTAssertEqual(t.frontApp, .believed("notes"), "the same text in another app is the declared header, as before")
    }

    func testComingBackToUpdraftEndsTheBeliefAndItDoesNotReturnByItself() {
        let t = FrontAppTracker(registry: { DeclaredRegistry().declaring("Notes").0 })
        t.handsOpened(appNamed: "Notes", atMs: 1_000)
        t.observe(frame(["Notes", "Meeting ideas"], shade: 200, seq: 1, at: 1_300))
        XCTAssertEqual(t.frontApp, .believed("notes"))
        t.setOwnAppInFront(true)                      // a Shortcut, an intent or the person brought Updraft to the front
        XCTAssertEqual(t.frontApp, .unknown)
        t.observe(frame(["Setup", "Notes", "Allow payments and sign-ins with the board button"], shade: 200, seq: 2, at: 1_500))
        XCTAssertEqual(t.frontApp, .unknown)
        t.setOwnAppInFront(false)
        t.observe(frame(["Notes", "Meeting ideas"], shade: 200, seq: 3, at: 1_700))
        XCTAssertEqual(t.frontApp, .unknown, "only a new open starts a belief")
    }

    // MARK: (3) the confirmation

    /// H6: the person allowed "Tap Continue" with the number. While they decided, a payment word appeared next to the same button, so the
    /// step now needs the board's button. The number they said is not that.
    func testAnAnswerByNumberDoesNotCarryOverToAStepThatNowNeedsTheBoardButton() async throws {
        let before = [SimText(text: "Wallpaper", rect: PixelRect(x: 20, y: 40, w: 120, h: 20)), SimText(text: "Continue", rect: PixelRect(x: 20, y: 90, w: 90, h: 20))]
        let after = before + [SimText(text: "Checkout", rect: PixelRect(x: 20, y: 114, w: 90, h: 20))]
        let r = try await DriveRig.make(items: before)
        r.permissions = DeclaredPolicy(registry: r.registry).setCap(r.permissions!, r.appId, .pay, true)
        r.settings.allowPayWithBoardButton = true
        let cmd = r.command("tap #1", elements: [r.element("Continue").withId(1)])
        let t = r.answer { b, p in
            XCTAssertTrue(p.request.channels.contains(.spokenNumber), "an ordinary tap when it was asked")
            r.phone.schedule(.setItems(after), at: r.clock.now + 10)
            r.clock.advance(to: r.clock.now + 700)
            DriveRig.sayNumber(b, p)
        }
        let rep = await r.actor.process(cmd, task: "x", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(rep.outcome, .changed, rep.detail)
        XCTAssertTrue(r.phone.clicks.isEmpty, "a payment step was clicked on a spoken number")
        XCTAssertTrue(r.board.motionSent.isEmpty)
    }

    /// The Live Activity is where the person reads a confirmation during a run, and `describe` cuts a text at 40 characters. A model could
    /// write 2,000: the person allowed the first line and the rest was typed with it.
    func testTextThePersonDidNotWriteIsTypedOnlyWhenTheConfirmationShowsAllOfIt() async throws {
        let r = try await DriveRig.make()
        let long = "see you at five " + String(repeating: "x", count: 300)
        let asked = declineIfAsked(r)
        let rep = await r.actor.process(r.command("type \"\(long)\""), task: "write something nice", mode: .drive, origin: .model)
        let wasAsked = await asked.value
        XCTAssertFalse(wasAsked, "nothing is asked that cannot be shown")
        XCTAssertEqual(rep.outcome, .refused(terminal: false))
        XCTAssertEqual(rep.code, "limit:type-length")
        XCTAssertTrue(r.board.sent.isEmpty)
        XCTAssertEqual(r.phone.typed, "")

        // 120 characters are shown whole, on the Live Activity too
        let ok = String(repeating: "ab ", count: 40)
        XCTAssertEqual(ok.utf16.count, DriveActor.maxShownTypeChars)
        let shown = Shown()
        r.actor.beginRun()
        let t = r.answer { b, p in shown.set(p.display); b.decline() }
        _ = await r.actor.process(r.command("type \"\(ok)\""), task: "write something nice", mode: .drive, origin: .model)
        await t.value
        XCTAssertEqual(shown.display?.preview, ok)
        var snap = DriveSnapshot(); snap.phase = .awaitingConfirmation; snap.confirmation = shown.display
        let state = DriveActivityContent.make(snap)!
        XCTAssertTrue(state.detail.contains(MatchText.displayText(ok).trimmingCharacters(in: .whitespaces)), state.detail)
        XCTAssertLessThanOrEqual(DriveActivityContent.encodedSize(state), DriveActivityContent.maxEncodedBytes)

        // the person's own words are theirs, however long
        r.actor.beginRun()
        let own = declineIfAsked(r)
        let mine = await r.actor.process(r.command("type \"\(long)\""), task: "type \(long)", mode: .drive, origin: .user)
        let ownAsked = await own.value
        XCTAssertTrue(ownAsked)
        XCTAssertEqual(mine.outcome, .declined)
    }

    final class Shown: @unchecked Sendable {
        private let lock = NSLock()
        private var d: ConfirmationDisplay?
        var display: ConfirmationDisplay? { lock.lock(); defer { lock.unlock() }; return d }
        func set(_ v: ConfirmationDisplay) { lock.lock(); d = v; lock.unlock() }
    }

    /// Spec 9.4: "shown on the Live Activity and spoken". It was only shown, and during a run the Dynamic Island shows the number alone.
    func testTheConfirmationIsReadAloudWithoutItsNumber() async throws {
        let r = try await DriveRig.make(replies: ["tap 60 70\n"])
        let t = r.answer(DriveRig.boardButton)
        let res = await r.session.run(task: "x", mode: .drive)
        await t.value
        XCTAssertTrue(res.ok, res.summary)
        let said = r.ui.spoken.first ?? ""
        XCTAssertTrue(said.contains("Tap text \"Wallpaper\""), said)
        XCTAssertTrue(said.contains("Say the number on the screen"), said)
        XCTAssertFalse(r.ui.spoken.joined().contains("97"), "the number is never spoken")
    }

    /// Updraft reads "Tap text Gate 47" aloud and its own microphone hears it. The code is never a number the confirmation says, and
    /// hearing such a number is neither an answer nor one of the three wrong numbers.
    func testTheCodeIsNeverANumberTheConfirmationItselfSays() async {
        let clock = SimClock()
        let b = ConfirmationBroker(clock: clock, codes: FixedCodes([47, 55, 62]))
        let p = b.open(ConfirmationRequest(description: "Type \"call 555 0147\" into text \"Gate 47\"", reasons: [], channels: [.spokenNumber, .boardButton], preview: "call 555 0147"))!
        XCTAssertEqual(p.code, 62, "47 and 55 can be heard in what is read aloud")
        b.heard("type call five five five zero one four seven into text gate 47", duringSpeech: false)
        XCTAssertTrue(b.isPending)
        XCTAssertEqual(b.current?.wrongNumbers, 0)
        b.utteranceEnded()
        b.heard("62", duringSpeech: false)
        b.decline()
        let a = await b.wait()
        XCTAssertEqual(a, .allowed(.spokenNumber))
    }

    /// A recogniser reports one utterance as a growing text. Words heard before the confirmation opened, or while Updraft spoke, came back
    /// in the next report and counted as the person's answer.
    func testWordsHeardBeforeTheConfirmationOrDuringSpeechDoNotCountWhenTheUtteranceGoesOn() async {
        let request = ConfirmationRequest(description: "Tap text \"Send\"", reasons: [], channels: [.spokenNumber, .boardButton])
        func broker(_ code: Int) -> ConfirmationBroker { ConfirmationBroker(clock: SimClock(), codes: FixedCodes([code])) }

        // a number said before anything was asked is not the answer when the same utterance goes on (`decline` only counts if nothing answered yet)
        var b = broker(47)
        b.heard("remind me at 47 past", duringSpeech: false)
        b.open(request)
        b.heard("remind me at 47 past the hour", duringSpeech: false)
        XCTAssertEqual(b.current?.wrongNumbers, 0)
        b.decline()
        var a = await b.wait()
        XCTAssertEqual(a, .declined("you said no"), "the number said before the question allowed it")

        // said after the question, in the same utterance, it is
        b = broker(47)
        b.heard("remind me at 47 past", duringSpeech: false)
        b.open(request)
        b.heard("remind me at 47 past the hour 47", duringSpeech: false)
        b.decline()      // only counts if the number did not (so a regression fails here instead of waiting for ever)
        a = await b.wait()
        XCTAssertEqual(a, .allowed(.spokenNumber))

        // heard while Updraft spoke (a video), then reported again after the speech: still not an answer
        b = broker(62)
        b.open(request)
        b.heard("sixty two", duringSpeech: true)
        b.heard("sixty two", duringSpeech: false)
        b.decline()
        a = await b.wait()
        XCTAssertEqual(a, .declined("you said no"), "words heard during Updraft's own speech allowed it")

        // a new utterance counts
        b = broker(62)
        b.open(request)
        b.heard("sixty two", duringSpeech: true)
        b.utteranceEnded()
        b.heard("sixty two", duringSpeech: false)
        b.decline()
        a = await b.wait()
        XCTAssertEqual(a, .allowed(.spokenNumber))
    }

    // MARK: what the model is shown

    /// With an unknown app in front the screen can be anything on the phone (Updraft's own settings, a chat, a bank the word list does not
    /// know). Its text went to the model provider all the same; and `read` off for an app changed nothing.
    func testTheModelIsShownAScreenOnlyOfADeclaredAppThatMayBeRead() async throws {
        func firstPrompt(_ change: (DriveRig) -> Void) async throws -> String {
            let r = try await DriveRig.make(replies: ["done \"x\"\n"])
            change(r)
            _ = await r.session.run(task: "look around", mode: .drive)
            return r.model.requests.first?.messages.last?.content ?? ""
        }
        let unknown = try await firstPrompt { $0.front = .unknown }
        XCTAssertFalse(unknown.contains("Wallpaper"), unknown)
        XCTAssertTrue(unknown.contains("NOT PERMITTED"))
        let unread = try await firstPrompt { $0.permissions = DeclaredPolicy(registry: $0.registry).setCap($0.permissions!, $0.appId, .read, false) }
        XCTAssertFalse(unread.contains("Wallpaper"), unread)
        let read = try await firstPrompt { _ in }
        XCTAssertTrue(read.contains("Wallpaper"), "a declared app with read on is shown as before")
    }
}
