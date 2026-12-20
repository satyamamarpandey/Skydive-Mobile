import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// The performance log of docs/NATIVE-APPS-SPEC.md 9.6 (phase I15): the five stages, three fields, local only.
final class PerfTests: XCTestCase {
    func testTheStagesAndBudgetsAreTheTableOf9_6() {
        XCTAssertEqual(PerfStage.allCases.map(\.rawValue), ["fastPath", "trackedClick", "homing", "speechToFirstAction", "workflowStep"])
        XCTAssertEqual(PerfStage.allCases.map(\.budgetMs), [300, 800, 400, 2_500, 1_000])
    }

    func testAnEntryHasExactlyThreeFieldsAndNoText() throws {
        let data = try JSONEncoder().encode(PerfEntry(stage: .trackedClick, ms: 640, ok: true))
        let obj = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        XCTAssertEqual(Set(obj.keys), ["stage", "ms", "ok"])
        XCTAssertTrue(obj["stage"] is String && obj["ms"] is Int && obj["ok"] is Bool)
        XCTAssertEqual(obj["stage"] as? String, "trackedClick")
    }

    func testTimesAreClampedAndNonNumbersAreDropped() {
        let log = PerfLog(store: MemoryPerfStore())
        log.record(.fastPath, ms: -5, ok: true); log.record(.fastPath, ms: 1e12, ok: true); log.record(.fastPath, ms: .nan, ok: true); log.record(.fastPath, ms: .infinity, ok: true)
        XCTAssertEqual(log.entries().map(\.ms), [0, PerfLog.maxMs])
    }

    func testOnlyTheNewest200EntriesAreKept() {
        let log = PerfLog(store: MemoryPerfStore())
        for i in 0..<250 { log.record(.workflowStep, ms: Double(i), ok: true) }
        XCTAssertEqual(log.entries().count, 200)
        XCTAssertEqual(log.entries().first?.ms, 50)
    }

    func testAnOffSwitchRecordsNothing() {
        let log = PerfLog(store: MemoryPerfStore(), enabled: false)
        log.record(.fastPath, ms: 10, ok: true)
        XCTAssertTrue(log.entries().isEmpty)
        log.setEnabled(true); log.record(.fastPath, ms: 10, ok: true)
        XCTAssertEqual(log.entries().count, 1)
        log.clear(); XCTAssertTrue(log.entries().isEmpty)
    }

    func testTheSummaryCountsFailuresAndOverBudgetAndTimesOnlySuccesses() {
        let log = PerfLog(store: MemoryPerfStore())
        for ms in [100, 200, 300, 400, 900] { log.record(.trackedClick, ms: Double(ms), ok: true) }
        log.record(.trackedClick, ms: 5_000, ok: false)
        let s = log.summary()
        XCTAssertEqual(s.count, 1)
        XCTAssertEqual(s[0], PerfSummary(stage: .trackedClick, count: 6, medianMs: 300, p90Ms: 900, worstMs: 900, overBudget: 2, failed: 1))
    }

    func testTheLogSurvivesARestartInTheKeyValueStore() {
        let kv = InMemoryKeyValueStore()
        PerfLog(store: KeyValuePerfStore(store: kv)).record(.homing, ms: 410, ok: true)
        XCTAssertEqual(PerfLog(store: KeyValuePerfStore(store: kv)).entries(), [PerfEntry(stage: .homing, ms: 410, ok: true)])
    }

    func testATrackedClickAndAKeyboardShortcutAreTimedByTheHands() async throws {
        let log = PerfLog(store: MemoryPerfStore())
        let r = try await DriveRig.make(perf: log)
        r.settings = DeviceSettings(askLevel: .whenItMatters, whenItMattersUnlocked: true)
        _ = await r.hands.perform(gated("tap 60 70"))
        _ = await r.hands.perform(gated("press back"))
        XCTAssertEqual(log.entries().map(\.stage), [.trackedClick, .fastPath])
        XCTAssertTrue(log.entries().allSatisfy(\.ok))
    }

    func testAHomingIsTimedWhenThePointerWasLost() async throws {
        let log = PerfLog(store: MemoryPerfStore())
        let r = try await DriveRig.make(perf: log)
        r.sensor.forcedMisses = 1
        _ = await r.hands.perform(gated("tap 60 70"))
        XCTAssertFalse(log.entries(.homing).isEmpty)
    }

    func testEndOfSpeechToFirstActionIsTimedOncePerRequest() async throws {
        let log = PerfLog(store: MemoryPerfStore())
        let r = try await DriveRig.make(replies: ["tap 60 70\ntap 60 120\n"], perf: log)
        r.settings = DeviceSettings(askLevel: .whenItMatters, whenItMattersUnlocked: true)
        r.session.noteSpeechEnded()
        _ = await r.session.run(task: "pick", mode: .drive)
        XCTAssertEqual(log.entries(.speechToFirstAction).count, 1)
        XCTAssertTrue(r.session.ranSteps.count >= 1)
    }

    func testNothingFromTheScreenOrTheTaskReachesTheLog() async throws {
        let kv = InMemoryKeyValueStore()
        let log = PerfLog(store: KeyValuePerfStore(store: kv))
        let r = try await DriveRig.make(items: [SimText(text: "SecretWord", rect: PixelRect(x: 20, y: 60, w: 120, h: 20))], perf: log)
        r.settings = DeviceSettings(askLevel: .whenItMatters, whenItMattersUnlocked: true)
        let w = Workflow(id: "w-1", name: "Hidden Name", createdAt: 1, steps: [WorkflowStep(app: "notes", line: "tap \"SecretWord\"")])
        _ = await r.session.runWorkflow(w, inputs: [:], start: WorkflowStart(.appTouch))
        let raw = String(decoding: try XCTUnwrap(kv.data(forKey: KeyValuePerfStore.storageKey)), as: UTF8.self)
        XCTAssertFalse(raw.contains("SecretWord")); XCTAssertFalse(raw.contains("Hidden")); XCTAssertFalse(raw.contains("notes"))
        XCTAssertFalse(raw.isEmpty)
    }

    func testThePerfSourcesCannotReachTheNetworkOrCarryText() {
        let files = SourceRulesTests.files(SourceRulesTests.sources.appendingPathComponent("Perf"))
        XCTAssertFalse(files.isEmpty)
        for f in files {
            let c = SourceRulesTests.code(f.text)
            for banned in ["URLSession", "URLRequest", "import Network", "FileHandle", "NSPasteboard", "UIPasteboard", "print(", "NSLog", "os_log", "Logger"] { XCTAssertFalse(c.contains(banned), "\(f.path) mentions \(banned)") }
        }
        let entry = SourceRulesTests.code(files.first { $0.path.hasSuffix("PerfLog.swift") }!.text)
        XCTAssertTrue(entry.contains("public let stage: PerfStage"))
        XCTAssertTrue(entry.contains("public let ms: Int"))
        XCTAssertTrue(entry.contains("public let ok: Bool"))
    }
}
