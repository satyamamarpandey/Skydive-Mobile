import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// Running a workflow (docs/NATIVE-APPS-SPEC.md 4.11, phase I15): through the gates and the Actor, OCR-verified, stopped by the app that is in front.
final class WorkflowRunTests: XCTestCase {
    func rig(items: [SimText]? = nil, replies: [String] = [], quiet: Bool = true, perf: PerfSink? = nil) async throws -> DriveRig {
        let r = try await DriveRig.make(items: items, replies: replies, perf: perf)
        if quiet { r.settings = DeviceSettings(askLevel: .whenItMatters, whenItMattersUnlocked: true) }
        return r
    }
    func flow(_ steps: [String], app: String = "notes", inputs: [(String, String)] = [], imported: Bool = false) -> Workflow {
        Workflow(id: "wf-1", name: "Flow", createdAt: 1, imported: imported, platform: .ios, inputs: inputs.map { WorkflowInput(key: $0.0, label: $0.1) }, steps: steps.map { WorkflowStep(app: app, line: $0) })
    }
    func run(_ r: DriveRig, _ w: Workflow, _ inputs: [String: String] = [:], mode: DriveMode = .drive, start: WorkflowStart = WorkflowStart(.appTouch)) async -> DriveResult {
        await r.session.runWorkflow(w, inputs: inputs, start: start, mode: mode)
    }
    /// Answers every confirmation with the board's button until told to stop.
    func autoAnswer(_ r: DriveRig) -> (stop: @Sendable () -> Void, asked: @Sendable () -> Int) {
        final class Box: @unchecked Sendable { var stop = false; var seen = Set<UInt32>(); var n: Int { seen.count }; let l = NSLock() }
        let b = Box(); let broker = r.broker
        Task {
            while true {
                b.l.lock(); let s = b.stop; b.l.unlock(); if s { return }
                // a confirmation stays "current" for a moment after it was answered: count each one once
                if let p = broker.current { b.l.lock(); b.seen.insert(p.boardRequestId ?? 0); b.l.unlock(); DriveRig.boardButton(broker, p) }
                try? await Task.sleep(nanoseconds: 300_000)
            }
        }
        return ({ b.l.lock(); b.stop = true; b.l.unlock() }, { b.l.lock(); defer { b.l.unlock() }; return b.n })
    }

    func testAWorkflowRunsLineByLineThroughTheActorAndTheHands() async throws {
        let r = try await rig()
        let res = await run(r, flow(["tap \"Wallpaper\"", "expect \"Bluetooth\"", "tap \"Bluetooth\""]))
        XCTAssertTrue(res.ok, res.summary)
        XCTAssertEqual(r.phone.clicks.count, 2)
        XCTAssertEqual(r.audit.list().filter { $0.verb == "tap" }.map(\.outcome), ["ran", "ran"])
        XCTAssertEqual(r.session.ranSteps.map(\.targetName), ["Wallpaper", "Bluetooth"])
        XCTAssertEqual(res.summary, "Workflow done.")
    }

    func testEveryAskingStepAsksEveryTimeAndNoApprovalIsStored() async throws {
        let r = try await rig(quiet: false)
        for _ in 0..<2 {
            let t = r.answer(DriveRig.boardButton)
            let res = await run(r, flow(["tap \"Wallpaper\""]))
            await t.value
            XCTAssertTrue(res.ok, res.summary)
        }
        XCTAssertEqual(r.audit.list().filter { $0.verb == "tap" && $0.confirmed }.count, 2, "each run asked on its own")
    }

    func testTheThreeConfirmationsPerRunLimitApplies() async throws {
        let r = try await rig(quiet: false)
        let a = autoAnswer(r)
        let res = await run(r, flow(Array(repeating: "tap \"Wallpaper\"", count: 5)))
        a.stop()
        XCTAssertFalse(res.ok)
        XCTAssertEqual(res.blocked?.code, "limit:confirm")
        XCTAssertEqual(r.phone.clicks.count, 3)
        XCTAssertEqual(a.asked(), 3)
    }

    func testAnotherAppInFrontStopsTheRunBeforeAnythingMoves() async throws {
        let r = try await rig()
        r.front = .believed("maps")
        let res = await run(r, flow(["tap \"Wallpaper\""]))
        XCTAssertFalse(res.ok)
        XCTAssertEqual(res.blocked?.code, "workflow:app")
        XCTAssertTrue(res.blocked?.reason.contains("This step was recorded in Notes") ?? false, res.summary)
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testAnUnknownFrontAppStopsAStepButNotAnOpenOrHome() async throws {
        let r = try await rig()
        r.front = .unknown
        let res = await run(r, flow(["tap \"Wallpaper\""]))
        XCTAssertEqual(res.blocked?.code, "workflow:app")
        let home = await run(r, flow(["press home"], app: "home"))
        XCTAssertNil(home.blocked, home.summary)
    }

    func testAnExpectThatFailsEndsTheRunAndLaterStepsDoNotRun() async throws {
        let r = try await rig()
        let res = await run(r, flow(["expect \"Nowhere\"", "tap \"Wallpaper\""]))
        XCTAssertFalse(res.ok)
        XCTAssertTrue(res.summary.contains("is not on the screen"), res.summary)
        XCTAssertTrue(r.phone.clicks.isEmpty)
    }

    func testWaitForSeesTextThatAppearsLaterAndTimesOutWhenItNeverDoes() async throws {
        let r = try await rig()
        r.phone.schedule(.setItems(r.phone.base + [SimText(text: "Finished", rect: PixelRect(x: 20, y: 300, w: 80, h: 20))]), at: r.clock.now + 1_200)
        let res = await run(r, flow(["waitfor \"Finished\" 5000", "tap \"Finished\""]))
        XCTAssertTrue(res.ok, res.summary)
        XCTAssertEqual(r.phone.clicks.count, 1)
        let t0 = r.clock.now
        let late = await run(r, flow(["waitfor \"Never\" 800"]))
        XCTAssertFalse(late.ok)
        XCTAssertTrue(late.summary.contains("did not appear"), late.summary)
        XCTAssertLessThan(r.clock.now - t0, 2_000)
    }

    func testAWaitForNeverWaitsLongerThanThirtySeconds() async throws {
        let r = try await rig()
        let t0 = r.clock.now
        let res = await run(r, flow(["waitfor \"Never\" 999999"]))
        XCTAssertFalse(res.ok)
        XCTAssertLessThan(r.clock.now - t0, 31_500)
        XCTAssertGreaterThan(r.clock.now - t0, 29_000)
    }

    func testANameThatMatchesTwoPlacesOrNoneTapsNothing() async throws {
        let items = [SimText(text: "Save", rect: PixelRect(x: 20, y: 60, w: 60, h: 20)), SimText(text: "Save", rect: PixelRect(x: 20, y: 160, w: 60, h: 20))]
        let r = try await rig(items: items)
        let two = await run(r, flow(["tap \"Save\""]))
        XCTAssertFalse(two.ok); XCTAssertTrue(two.summary.contains("does not guess"), two.summary)
        let none = await run(r, flow(["tap \"Delete\""]))
        XCTAssertFalse(none.ok); XCTAssertTrue(none.summary.contains("no \"Delete\""), none.summary)
        XCTAssertTrue(r.phone.clicks.isEmpty)
    }

    func testANameIsFoundWhereItIsNowNotWhereItWasRecorded() async throws {
        let r = try await rig(items: [SimText(text: "Wallpaper", rect: PixelRect(x: 20, y: 300, w: 120, h: 20))])
        let res = await run(r, flow(["tap \"wallpaper\""]))
        XCTAssertTrue(res.ok, res.summary)
        let at = try XCTUnwrap(r.phone.clicks.first).at
        XCTAssertEqual(at.y, 310, accuracy: 12)
    }

    func testAnInputFillsTheTypedTextAndCannotAddAVerbOrATarget() async throws {
        let r = try await rig(replies: [])
        let evil = "\"; open \"Bank\" ; tap 5 5"
        let res = await run(r, flow(["type \"hello {{who}}\""], inputs: [("who", "Who")]), ["who": evil], mode: .dryRun)
        XCTAssertTrue(res.ok, res.summary)
        XCTAssertEqual(r.audit.list().filter { $0.kind == "cmd" }.map(\.verb), ["type"], "one command, whatever the value says")
        XCTAssertTrue(r.board.sent.isEmpty)
        let nl = await run(r, flow(["type \"hi {{who}}\""], inputs: [("who", "Who")]), ["who": "a\ntap 1 1"])
        XCTAssertFalse(nl.ok)
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testATypedStepTypesTheFilledInTextAfterAsking() async throws {
        let r = try await rig(quiet: false)
        let t = r.answer(DriveRig.boardButton)
        let res = await run(r, flow(["type \"hello {{who}}\""], inputs: [("who", "Who")]), ["who": "bob"])
        await t.value
        XCTAssertTrue(res.ok, res.summary)
        XCTAssertEqual(r.phone.typed, "hello bob")
    }

    func testAnImportedWorkflowRunsAsTheModelsWordsSoItsTextIsFlagged() async throws {
        for imported in [true, false] {
            let r = try await rig(quiet: false)
            var flagged: Bool?
            let t = r.answer { b, p in flagged = p.display.modelWritten; DriveRig.boardButton(b, p) }
            _ = await run(r, flow(["type \"abc\""], imported: imported))
            await t.value
            XCTAssertEqual(flagged, imported, "imported: \(imported)")
        }
    }

    func testStoppingWhileAConfirmationIsUpEndsTheWorkflowAtOnce() async throws {
        let r = try await rig(quiet: false)
        let t = r.answer { _, _ in r.session.stop(.appStop) }
        let res = await run(r, flow(["tap \"Wallpaper\"", "tap \"Bluetooth\""]))
        await t.value
        XCTAssertEqual(res.stopped, .appStop)
        XCTAssertTrue(r.phone.clicks.isEmpty)
    }

    func testNothingStartsWithoutTheBoardAndTheBroadcast() async throws {
        let r = try await rig()
        r.link = .needsPairing; r.phase = nil
        let res = await run(r, flow(["tap \"Wallpaper\""]))
        XCTAssertEqual(res.blocked?.code, "start:not-paired")
        XCTAssertTrue(r.board.sent.isEmpty)
    }

    func testABlockedScreenEndsTheRunAndNothingIsSent() async throws {
        let items = [SimText(text: "Enter Passcode", rect: PixelRect(x: 20, y: 40, w: 150, h: 20)), SimText(text: "Cancel", rect: PixelRect(x: 20, y: 90, w: 60, h: 20))]
        let r = try await rig(items: items)
        let res = await run(r, flow(["tap \"Cancel\""]))
        XCTAssertFalse(res.ok)
        XCTAssertTrue(r.phone.clicks.isEmpty)
        XCTAssertNotNil(res.blocked)
    }

    func testWhatJustRanCanBeSavedAndReplayed() async throws {
        let r = try await rig(replies: ["tap 60 70\ntap 999 999\n"])
        let first = await r.session.run(task: "pick wallpaper", mode: .drive)
        XCTAssertTrue(first.ok, first.summary)
        XCTAssertEqual(r.session.ranSteps.count, 1, "the line that did not parse is not a step")
        let lib = WorkflowLibrary(files: MemoryWorkflowFiles())
        guard case .success(let w) = WorkflowRecorder.save(name: "Wallpaper", ran: r.session.ranSteps, task: "pick wallpaper", inputs: [], into: lib) else { return XCTFail() }
        XCTAssertEqual(w.steps, [WorkflowStep(app: "notes", line: "tap \"Wallpaper\"")])
        XCTAssertFalse(w.imported)
        let again = await run(r, w)
        XCTAssertTrue(again.ok, again.summary)
        XCTAssertEqual(r.phone.clicks.count, 2)
    }

    func testPlansRefusalsAndDryRunsAreNeverRecorded() async throws {
        let r = try await rig(items: riskItems(), replies: ["tap 60 70\n"])
        _ = await r.session.run(task: "look", mode: .dryRun)
        XCTAssertTrue(r.session.ranSteps.isEmpty, "a dry run moves nothing")
        let r2 = try await rig(items: riskItems(), replies: ["tap 40 100\n"])   // Checkout: a payment word is refused
        let res = await r2.session.run(task: "buy", mode: .drive)
        XCTAssertFalse(res.ok)
        XCTAssertTrue(r2.session.ranSteps.isEmpty)
    }

    func testOnlyTheVoiceOrATapStartsAWorkflowAndTheVoiceNeedsTheWholeName() {
        XCTAssertEqual(WorkflowStart.Source.allCases.map(\.rawValue).sorted(), ["appTouch", "voice"])
        let a = Workflow(id: "a-1", name: "Morning Routine", createdAt: 1, steps: [WorkflowStep(app: "notes", line: "tap \"A\"")])
        let b = Workflow(id: "b-1", name: "Night", createdAt: 1, steps: [WorkflowStep(app: "notes", line: "tap \"A\"")])
        XCTAssertEqual(WorkflowVoice.match("Run the morning routine", in: [a, b]), "a-1")
        XCTAssertEqual(WorkflowVoice.match("start workflow night", in: [a, b]), "b-1")
        XCTAssertNil(WorkflowVoice.match("morning routine", in: [a, b]), "a name without a verb is only a sentence")
        XCTAssertNil(WorkflowVoice.match("run morning", in: [a, b]))
        XCTAssertNil(WorkflowVoice.match("run night", in: [b, Workflow(id: "c-1", name: "night", createdAt: 1, steps: b.steps)]), "two of that name: ask on screen")
    }

    func testAWorkflowStepIsTimedWithoutItsTextAndNotWhenThePersonHadToAnswer() async throws {
        let log = PerfLog(store: MemoryPerfStore())
        let r = try await rig(perf: log)
        _ = await run(r, flow(["tap \"Wallpaper\"", "tap \"Bluetooth\""]))
        XCTAssertEqual(log.entries(.workflowStep).count, 2)
        let r2 = try await rig(quiet: false, perf: log)
        let t = r2.answer(DriveRig.boardButton)
        _ = await run(r2, flow(["tap \"Wallpaper\""]))
        await t.value
        XCTAssertEqual(log.entries(.workflowStep).count, 2, "a step that waited for the person is not a measurement")
    }
}
