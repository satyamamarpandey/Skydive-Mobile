import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

final class ActPromptTests: XCTestCase {
    func frame(_ texts: [String]) -> ScreenFrame {
        let boxes = texts.enumerated().map { OcrBox(text: $1, rect: PixelRect(x: 20, y: 40 + Double($0) * 50, w: 120, h: 20)) }
        return ScreenFrame(luma: LumaFrame(width: 4, height: 4, pixels: [UInt8](repeating: 200, count: 16), seq: 1, atMs: 1), table: OcrLayout.build(boxes, frameWidth: 200, frameHeight: 400))
    }
    let reg = DeclaredRegistry().declaring("Notes").0

    func testTheSystemPromptIsTheActPromptPlusWhatIsDifferentOnAnOcrSurface() {
        let s = ActPrompt.system(mode: .drive)
        XCTAssertTrue(s.hasPrefix(Prompts.system(.act)))
        for needle in ["OCR", "press recents", "Every action asks the user first", "password", "open \"App\""] { XCTAssertTrue(s.contains(needle), needle) }
        XCTAssertFalse(s.contains("dry run"))
        XCTAssertTrue(ActPrompt.system(mode: .dryRun).contains("This is a dry run"))
    }

    func testTheTurnMessageHasTheOcrTableTheAccessLineAndTheFrontApp() {
        let m = ActPrompt.turn(task: "pick it", frame: frame(["Wallpaper", "Battery"]), front: .believed(reg.apps[0].id), registry: reg, permissions: nil, turn: 0, results: [], notes: [], language: "", blocked: false)
        XCTAssertTrue(m.contains("Task: pick it"))
        XCTAssertTrue(m.contains("#1 text \"Wallpaper\""))
        XCTAssertTrue(m.contains("app in front: Notes"))
        XCTAssertTrue(m.contains("Apps you may use: none."), "no permissions at all reads as none")
    }

    func testAnUnknownFrontAppIsSaidSoAndOnlyOpenAndHomeAreOffered() {
        let m = ActPrompt.turn(task: "x", frame: frame(["Home"]), front: .unknown, registry: reg, permissions: nil, turn: 1, results: ["tap 1 2: ok"], notes: [], language: "fr", blocked: false)
        XCTAssertTrue(m.contains("cannot be verified"))
        XCTAssertTrue(m.contains("- tap 1 2: ok"))
        XCTAssertTrue(m.contains("French"))
    }

    func testABlockedScreenGivesTheModelNoText() {
        let m = ActPrompt.turn(task: "x", frame: frame(["Enter Passcode", "My Secret"]), front: .believed("a"), registry: reg, permissions: nil, turn: 0, results: [], notes: [], language: "", blocked: true)
        XCTAssertFalse(m.contains("Passcode")); XCTAssertFalse(m.contains("Secret")); XCTAssertFalse(m.contains("Element table"))
        XCTAssertTrue(m.contains("NOT PERMITTED"))
    }
}

final class BoardEventsTests: XCTestCase {
    func testTheBoardsStopButtonInEveryFormIsAStop() {
        XCTAssertEqual(BoardEvent.map(.session(.stopPressed)), [.stopPressed])
        XCTAssertEqual(BoardEvent.map(.session(.phase(.stopped))), [.stopPressed])
        XCTAssertEqual(BoardEvent.map(.state(.stopped)), [.stopPressed])
    }

    func testALostLinkOrSessionIsLinkLossButHoldIsNot() {
        for s in [LinkState.off, .reconnecting(attempt: 1), .connecting, .settingUp, .secretRejected, .unavailable(.bluetoothOff)] { XCTAssertEqual(BoardEvent.map(.state(s)), [.linkLost], "\(s)") }
        for p in [BridgeKit.SessionPhase.disconnected, .awaitingChallenge, .arming] { XCTAssertEqual(BoardEvent.map(.session(.phase(p))), [.linkLost], "\(p)") }
        XCTAssertEqual(BoardEvent.map(.session(.phase(.hold))), [])
        XCTAssertEqual(BoardEvent.map(.state(.ready)), [.armed])
    }

    func testTheConfirmationEventsCarryTheRequestId() {
        XCTAssertEqual(BoardEvent.map(.session(.confirmed(requestId: 9))), [.confirmed(requestId: 9)])
        XCTAssertEqual(BoardEvent.map(.session(.confirmTimedOut)), [.confirmTimedOut])
        XCTAssertEqual(BoardEvent.map(.session(.queueEmpty)), [])
    }
}

final class FrontAppTrackerTests: XCTestCase {
    func frame(_ texts: [String], shade: UInt8, seq: Int, at: Double) -> ScreenFrame {
        let boxes = texts.enumerated().map { OcrBox(text: $1, rect: PixelRect(x: 20, y: 100 + Double($0) * 60, w: 140, h: 24)) }
        return ScreenFrame(luma: LumaFrame(width: 8, height: 8, pixels: [UInt8](repeating: shade, count: 64), seq: seq, atMs: at), table: OcrLayout.build(boxes, frameWidth: 200, frameHeight: 400))
    }
    func tracker() -> FrontAppTracker { FrontAppTracker(registry: { DeclaredRegistry().declaring("Notes").0 }) }

    func testAnAppIsBelievedOnlyAfterUpdraftOpenedItAndItsNameWasSeen() {
        let t = tracker()
        XCTAssertEqual(t.frontApp, .unknown)
        t.handsOpened(appNamed: "Notes", atMs: 1_000)
        XCTAssertEqual(t.frontApp, .unknown, "opened, but not seen yet")
        t.observe(frame(["Notes", "Meeting ideas"], shade: 200, seq: 1, at: 1_300))
        XCTAssertEqual(t.frontApp, .believed("notes"))
    }

    func testAnAppThePersonDidNotDeclareIsNeverBelieved() {
        let t = tracker()
        t.handsOpened(appNamed: "Brokerage", atMs: 1_000)
        t.observe(frame(["Brokerage", "Balance"], shade: 200, seq: 1, at: 1_300))
        XCTAssertEqual(t.frontApp, .unknown)
    }

    func testAScreenThatChangesByItselfEndsTheBeliefAndFiresTheCallbackOnce() {
        let t = tracker()
        let fired = TrackerCount()
        t.onUnexpectedChange = { fired.bump() }
        t.handsOpened(appNamed: "Notes", atMs: 1_000)
        t.observe(frame(["Notes", "A"], shade: 200, seq: 1, at: 1_300))
        t.handsActed(atMs: 1_400)
        t.observe(frame(["Inbox", "B"], shade: 40, seq: 2, at: 1_800))    // changed after an action: explained, but the header is not there
        XCTAssertEqual(t.frontApp, .unknown, "the header has to be seen again after a change an action made")
        t.observe(frame(["Notes", "B"], shade: 40, seq: 3, at: 2_100))
        XCTAssertEqual(t.frontApp, .believed("notes"))
        t.observe(frame(["Mail", "Inbox"], shade: 220, seq: 4, at: 9_000))   // no action: the person, or something else
        XCTAssertEqual(t.frontApp, .unknown)
        XCTAssertEqual(fired.count, 1)
        t.observe(frame(["Mail", "Inbox"], shade: 10, seq: 5, at: 9_300))
        XCTAssertEqual(fired.count, 1, "once per break")
    }

    func testTheHomeScreenEndsTheBelief() {
        let t = tracker()
        t.handsOpened(appNamed: "Notes", atMs: 0)
        t.observe(frame(["Notes", "x"], shade: 200, seq: 1, at: 100))
        XCTAssertEqual(t.frontApp, .believed("notes"))
        let icons = (0..<12).map { "App \($0)" }
        let boxes = icons.enumerated().map { OcrBox(text: $1, rect: PixelRect(x: 10 + Double($0 % 3) * 60, y: 60 + Double($0 / 3) * 70, w: 50, h: 12)) }
        t.observe(ScreenFrame(luma: LumaFrame(width: 8, height: 8, pixels: [UInt8](repeating: 200, count: 64), seq: 2, atMs: 200), table: OcrLayout.build(boxes, frameWidth: 200, frameHeight: 400)))
        XCTAssertEqual(t.frontApp, .unknown)
    }

    final class TrackerCount: @unchecked Sendable { private(set) var count = 0; func bump() { count += 1 } }
}

final class AuditTests: XCTestCase {
    func testTheLogKeepsTheNewestEntriesAndListsNewestFirst() {
        let log = AuditLog(store: MemoryAuditStore(), max: 5)
        for i in 0..<8 { log.record(AuditEntry(t: Double(i), app: i % 2 == 0 ? "a" : "b", outcome: "ran")) }
        XCTAssertEqual(log.list().map(\.t), [7, 6, 5, 4, 3])
        XCTAssertEqual(log.list(app: "a").map(\.t), [6, 4])
        XCTAssertEqual(log.list(limit: 2).count, 2)
        log.clear()
        XCTAssertTrue(log.list().isEmpty)
        XCTAssertEqual(maxAuditEntries, 300)
    }

    func testTheLogRoundTripsThroughTheKeyValueStoreAndIsNotShared() {
        let kv = InMemoryKeyValueStore()
        AuditLog(store: KeyValueAuditStore(store: kv)).record(AuditEntry(t: 1, verb: "tap", outcome: "declined", confirmed: false, code: "declined", desc: "Tap text \"Send\""))
        let again = AuditLog(store: KeyValueAuditStore(store: kv)).list()
        XCTAssertEqual(again.first?.outcome, "declined")
        XCTAssertEqual(again.first?.surface, "iphone-ocr")
        XCTAssertEqual(kv.keys, [KeyValueAuditStore.storageKey])
    }

    func testTheDescriptionNeverHoldsTypedTextOrSpokenText() {
        func d(_ line: String) -> String { auditDescribe(makeCommand(line), target: nil) }
        XCTAssertEqual(d("type \"hunter2 is my password\""), "Type 22 characters")
        XCTAssertEqual(d("say \"my pin is 1234\""), "Say")
        XCTAssertEqual(d("answer \"secret\""), "Answer")
        XCTAssertEqual(d("note \"remember\""), "Note")
        XCTAssertEqual(d("tap 10 20"), "Tap at 10, 20")
        XCTAssertEqual(d("press recents"), "Press recents")
        XCTAssertEqual(d("open \"Notes\""), "Open Notes")
        let t = GateElement(id: 1, role: "text", name: String(repeating: "x", count: 100))
        XCTAssertEqual(auditDescribe(makeCommand("tap 1 1"), target: t), "Tap text \"\(String(repeating: "x", count: 40))\"")
    }
}

/// Source rules of the drive layer (spec 3.2, 6.6 rule 1, A1, H5).
final class DriveSourceRulesTests: XCTestCase {
    static let files = SourceRulesTests.files(SourceRulesTests.sources)

    func testOnlyTheActorImportsTheSPIThatMakesAGatedAction() {
        let users = Self.files.filter { SourceRulesTests.code($0.text).contains("@_spi(Actor)") || SourceRulesTests.code($0.text).contains("ActorSupport") }
        XCTAssertEqual(users.map { URL(fileURLWithPath: $0.path).lastPathComponent }, ["DriveActor.swift"])
    }

    func testOnlyTheActorCallsPerformOnTheHands() {
        var calls: [String] = []
        for f in Self.files {
            for line in SourceRulesTests.code(f.text).split(separator: "\n") where line.contains("hands.perform(") || line.contains(".perform(action") { calls.append(URL(fileURLWithPath: f.path).lastPathComponent) }
        }
        XCTAssertEqual(calls, ["DriveActor.swift"])
    }

    func testTheDriveSourcesNeverTouchThePasteboardTheNetworkOrTheLogger() {
        for f in Self.files where f.path.contains("/Drive/") {
            let c = SourceRulesTests.code(f.text)
            for banned in ["print(", "NSLog(", "os_log", "Logger(", "dump(", "URLSession", "UIPasteboard", "NSPasteboard", ".write(PasteboardItem", "UserDefaults"] { XCTAssertFalse(c.contains(banned), "\(f.path) uses \(banned)") }
        }
    }

    func testTheClearanceIsGrantedInExactlyOnePlace() {
        var grants: [String] = []
        for f in Self.files { for line in SourceRulesTests.code(f.text).split(separator: "\n") where line.contains("clearance.grant(") { grants.append(URL(fileURLWithPath: f.path).lastPathComponent) } }
        XCTAssertEqual(grants, ["DriveActor.swift"])
    }

    func testTheConfirmationCodeIsNeverPassedToSpeechOrAPrompt() {
        for f in Self.files where f.path.contains("/Drive/") && !f.path.hasSuffix("Confirmation.swift") && !f.path.hasSuffix("DriveTypes.swift") {
            let c = SourceRulesTests.code(f.text)
            XCTAssertFalse(c.contains(".code)") && c.contains("speak("), "\(f.path)")
            XCTAssertFalse(c.contains("pending.code") || c.contains("display.code"), "\(f.path) reads the number")
        }
    }
}

/// The Hands' two safety commands around a confirmation, through BridgeKit's link seam (spec 9.4: "the app sends the board `hold`").
final class FreezeTests: XCTestCase {
    func hands(_ link: FakeLink) async throws -> HidBridgeHands {
        let phone = SimPhone(items: sampleItems())
        let port = BridgeLinkPort(link: link, clock: phone.clock)
        link.port = port
        link.boardInfo = boardInfo(profile: 1)
        return HidBridgeHands(pointer: port, keyboard: nil, frames: phone, sensor: OracleSensor(phone: phone), calibration: try await Cal.forOracle(), confirmation: ConfirmationFlag(),
                              clock: phone.clock, profile: .default, pasteboard: nil, clearance: PasteClearance(), fastPath: nil, observer: nil, screens: .shared,
                              planning: MovePlannerConfig(), gestures: GestureConfig())
    }

    func testAConfirmationHoldsTheBoardAndAsksForTheButtonThenReleasesIt() async throws {
        let link = FakeLink()
        let h = try await hands(link)
        let f1 = await h.freezeForConfirmation(boardRequest: (id: 5, timeoutMs: 24_000))
        XCTAssertNil(f1)
        XCTAssertEqual(link.submitted, [.releaseAll, .hold, .expectConfirm(requestId: 5, timeoutMs: 24_000)], "everything is released, then the board holds, then the button is asked for")
        let f2 = await h.thawAfterConfirmation()
        XCTAssertNil(f2)
        XCTAssertEqual(link.submitted.last, .release)
    }

    func testWithoutTheBoardButtonOnlyHoldIsSent() async throws {
        let link = FakeLink()
        let h = try await hands(link)
        _ = await h.freezeForConfirmation(boardRequest: nil)
        XCTAssertEqual(link.submitted, [.releaseAll, .hold])
    }

    func testABoardThatRefusesTheHoldIsReportedSoNoConfirmationIsShownAsSafe() async throws {
        let link = FakeLink()
        link.throwing = .stopped
        let h = try await hands(link)
        let f = await h.freezeForConfirmation(boardRequest: (id: 1, timeoutMs: 24_000))
        XCTAssertEqual(f, .boardStopped)
    }

    func testTheStatusShowsHoldWhileTheBoardHolds() async throws {
        let link = FakeLink()
        let h = try await hands(link)
        link.sessionPhase = .hold
        (h.sender.pointer as! BridgeLinkPort).handle(.session(.phase(.hold)))
        let r = await h.perform(gated("tap 60 70"))
        XCTAssertEqual(r, .failed(ControllerFailure.held.message))
        XCTAssertFalse(link.submitted.contains { $0.isMotion })
    }
}
