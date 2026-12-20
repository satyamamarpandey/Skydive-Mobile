import XCTest
@testable import GuideCore
@testable import GateKit
@preconcurrency import BridgeKit
@testable import ControllerKit

/// Frames that play a script: the first `newest()`, then one new frame per `next`.
final class ScriptedFrames: FrameProvider, @unchecked Sendable {
    private let lock = NSLock()
    private var frames: [ScreenFrame]
    private var i = 0
    let clock: SimClock
    init(_ f: [ScreenFrame], clock: SimClock) { frames = f; self.clock = clock }
    func newest() -> ScreenFrame? { lock.lock(); defer { lock.unlock() }; return frames[min(i, frames.count - 1)] }
    func next(after seq: Int, capturedAtOrAfterMs: Double, timeoutMs: Double) async -> ScreenFrame? {
        lock.lock(); defer { lock.unlock() }
        guard i + 1 < frames.count else { clock.advance(to: clock.now + timeoutMs); return nil }
        i += 1; clock.advance(to: clock.now + 200)
        return frames[i]
    }
    static func frame(_ seq: Int, _ texts: [String], luma: UInt8, clock: SimClock) -> ScreenFrame {
        let boxes = texts.enumerated().map { OcrBox(text: $1, rect: PixelRect(x: 20, y: 60 + Double($0) * 50, w: 120, h: 20)) }
        return ScreenFrame(luma: LumaFrame(width: 10, height: 10, pixels: [UInt8](repeating: luma, count: 100), seq: seq, atMs: clock.now + Double(seq) * 100),
                           table: OcrLayout.build(boxes, frameWidth: 200, frameHeight: 400))
    }
}

final class RecordingLauncher: ShortcutLaunching, @unchecked Sendable {
    private let lock = NSLock()
    private(set) var names: [String] = []
    var works = true
    func run(shortcutNamed name: String) async -> Bool { lock.lock(); names.append(name); lock.unlock(); return works }
}

final class RecordingFastPath: AppFastPath, @unchecked Sendable {
    private let lock = NSLock()
    private(set) var calls: [String] = []
    func open(appNamed name: String) async -> Bool { lock.lock(); calls.append(name); lock.unlock(); return true }
}

/// The fast path and the intents of phase I15 (docs/NATIVE-APPS-SPEC.md 9.3, 9.6, 8.4, A14).
final class FastPathTests: XCTestCase {
    func registry() -> DeclaredRegistry { DeclaredRegistry().declaring("Notes").0 }
    func store() -> ShortcutBindingStore { ShortcutBindingStore(store: InMemoryKeyValueStore()) }

    func testBindingsAcceptCleanNamesAndAtMost30() {
        let s = store()
        XCTAssertTrue(s.bind(appId: "notes", shortcut: "  Open Notes "))
        XCTAssertEqual(s.shortcut(for: "notes"), "Open Notes")
        for bad in ["", "   ", "a\nb", "a\u{202E}b", String(repeating: "x", count: 61)] { XCTAssertFalse(s.bind(appId: "notes", shortcut: bad), bad) }
        for i in 0..<29 { XCTAssertTrue(s.bind(appId: "app\(i)", shortcut: "S\(i)")) }
        XCTAssertFalse(s.bind(appId: "one-too-many", shortcut: "S"))
        XCTAssertTrue(s.bind(appId: "notes", shortcut: "Changed"), "changing an existing one is not adding")
        s.unbind(appId: "notes")
        XCTAssertNil(s.shortcut(for: "notes"))
    }

    func testTheShortcutUrlIsAlwaysOneFixedUrlWithOneQueryItem() throws {
        for name in ["Open Notes", "a&b=c", "x#frag", "100%", "é ü", "a/b?c", "https://evil.example"] {
            let u = try XCTUnwrap(ShortcutURL.run(name), name)
            let c = try XCTUnwrap(URLComponents(string: u))
            XCTAssertEqual(c.scheme, "shortcuts"); XCTAssertEqual(c.host, "run-shortcut"); XCTAssertEqual(c.path, "")
            XCTAssertNil(c.fragment)
            XCTAssertEqual(c.queryItems?.count, 1); XCTAssertEqual(c.queryItems?.first?.name, "name"); XCTAssertEqual(c.queryItems?.first?.value, name)
        }
        XCTAssertNil(ShortcutURL.run("bad\nname")); XCTAssertNil(ShortcutURL.run(""))
    }

    func fastPath(_ frames: [ScreenFrame], clock: SimClock, launcher: RecordingLauncher, bound: Bool = true, perf: PerfSink? = nil) -> ShortcutFastPath {
        let s = store()
        if bound { s.bind(appId: "notes", shortcut: "Open Notes") }
        return ShortcutFastPath(bindings: s, registry: { self.registry() }, launcher: launcher, frames: ScriptedFrames(frames, clock: clock), clock: clock, perf: perf)
    }

    func testAShortcutThatOpenedTheAppIsBelievedOnlyWhenTheScreenChangedAndReadsAsTheApp() async {
        let clock = SimClock(); clock.now = 1_000
        let l = RecordingLauncher(); let log = PerfLog(store: MemoryPerfStore())
        let fp = fastPath([ScriptedFrames.frame(1, ["Home"], luma: 20, clock: clock), ScriptedFrames.frame(2, ["Notes", "All iCloud"], luma: 200, clock: clock)], clock: clock, launcher: l, perf: log)
        let opened = await fp.open(appNamed: "notes")
        XCTAssertTrue(opened)
        XCTAssertEqual(l.names, ["Open Notes"])
        XCTAssertEqual(log.entries(.fastPath).map(\.ok), [true])
    }

    func testAShortcutThatDidNothingOrOpenedSomethingElseFallsBackToSpotlight() async {
        for (name, second) in [("unchanged", ScriptedFrames.frame(2, ["Home"], luma: 20, clock: SimClock())), ("other app", ScriptedFrames.frame(2, ["Maps"], luma: 200, clock: SimClock()))] {
            let clock = SimClock(); clock.now = 1_000
            let l = RecordingLauncher(); let log = PerfLog(store: MemoryPerfStore())
            let fp = fastPath([ScriptedFrames.frame(1, ["Home"], luma: 20, clock: clock), second], clock: clock, launcher: l, perf: log)
            let opened = await fp.open(appNamed: "Notes")
            XCTAssertFalse(opened, name)
            XCTAssertEqual(log.entries(.fastPath).map(\.ok), [false], name)
        }
    }

    func testNoShortcutIsRunForAnUnboundOrUndeclaredAppOrOnABlockedScreen() async {
        let clock = SimClock()
        let home = ScriptedFrames.frame(1, ["Home"], luma: 20, clock: clock)
        let l = RecordingLauncher()
        let unbound = await fastPath([home], clock: clock, launcher: l, bound: false).open(appNamed: "Notes")
        let undeclared = await fastPath([home], clock: clock, launcher: l).open(appNamed: "Bank")
        let blocked = await fastPath([ScriptedFrames.frame(1, ["Enter Passcode"], luma: 20, clock: clock)], clock: clock, launcher: l).open(appNamed: "Notes")
        XCTAssertFalse(unbound); XCTAssertFalse(undeclared); XCTAssertFalse(blocked)
        XCTAssertTrue(l.names.isEmpty)
    }

    func testAFastPathOpenStillGoesThroughTheGateTheConfirmationAndTheActor() async throws {
        let fp = RecordingFastPath()
        let r = try await DriveRig.make(replies: ["open Notes\n"], fastPath: fp)
        let t = r.answer { b, p in XCTAssertTrue(fp.calls.isEmpty, "nothing opened while the person was still being asked"); DriveRig.boardButton(b, p) }
        let res = await r.session.run(task: "open notes", mode: .drive)
        await t.value
        XCTAssertTrue(res.ok, res.summary)
        XCTAssertEqual(fp.calls.map { $0.lowercased() }, ["notes"])
        XCTAssertEqual(r.audit.list().first { $0.verb == "open" }?.confirmed, true)
    }

    func testADeclinedUndeclaredOrBlockedOpenNeverReachesTheFastPath() async throws {
        let declined = RecordingFastPath()
        let r = try await DriveRig.make(replies: ["open Notes\n"], fastPath: declined)
        let t = r.answer { b, _ in b.decline() }
        _ = await r.session.run(task: "open notes", mode: .drive)
        await t.value
        XCTAssertTrue(declined.calls.isEmpty)

        let undeclared = RecordingFastPath()
        let r2 = try await DriveRig.make(replies: ["open Bank\n"], fastPath: undeclared)
        let res = await r2.session.run(task: "open bank", mode: .drive)
        XCTAssertFalse(res.ok)
        XCTAssertTrue(undeclared.calls.isEmpty)

        let blocked = RecordingFastPath()
        let r3 = try await DriveRig.make(items: [SimText(text: "Enter Passcode", rect: PixelRect(x: 20, y: 40, w: 150, h: 20))], replies: ["open Notes\n"], fastPath: blocked)
        _ = await r3.session.run(task: "open notes", mode: .drive)
        XCTAssertTrue(blocked.calls.isEmpty)
    }

    func testTheKillSwitchStopsAFastPathRunBeforeItOpensAnything() async throws {
        let fp = RecordingFastPath()
        let r = try await DriveRig.make(replies: ["open Notes\n"], fastPath: fp)
        r.kill.engage()
        let res = await r.session.run(task: "open notes", mode: .drive)
        XCTAssertFalse(res.ok)
        XCTAssertTrue(fp.calls.isEmpty)
    }

    func testEveryCommonActionPhraseIsOneTheInstantMatcherKnows() {
        let m = InstantMatcher(now: { 0 })
        for a in CommonAction.allCases {
            let line = m.match(a.phrase, screen: ScreenSize(width: 200, height: 400), langs: ["en"])?.trimmingCharacters(in: .whitespacesAndNewlines)
            guard let line, case .command(let c)? = parseLine(line, ParseOptions(elements: nil, bounds: Bounds(width: 200, height: 400), native: true)) else { XCTFail(a.phrase); continue }
            XCTAssertEqual(c.verb.rawValue, a.verb, a.phrase)
            if a.verb == "press" { XCTAssertEqual(c.args.key, a.key, a.phrase) }
            if a.rawValue == "scrollDown" { XCTAssertGreaterThan(c.args.dy ?? 0, 0) }
            if a.rawValue == "scrollUp" { XCTAssertLessThan(c.args.dy ?? 0, 0) }
        }
    }

    func testAPrefillHoldsOnlyCleanTextOnceForFiveMinutes() {
        let box = PrefillInbox()
        XCTAssertTrue(box.post(task: "  open\n Notes\u{202E}  and\tgo ", nowMs: 1_000))
        XCTAssertEqual(box.take(nowMs: 2_000)?.kind, PrefillRequest.Kind.task("open Notes and go"))
        XCTAssertNil(box.take(nowMs: 2_100), "read once")
        box.post(task: "x", nowMs: 0)
        XCTAssertNil(box.take(nowMs: PrefillInbox.ttlMs + 1), "expired")
        XCTAssertFalse(box.post(task: " \n\u{200B} ", nowMs: 0))
        box.post(task: String(repeating: "a", count: 900), nowMs: 0)
        if case .task(let t)? = box.take(nowMs: 1)?.kind { XCTAssertEqual(t.utf16.count, 300) } else { XCTFail() }
    }

    func testAPrefillCanPickAWorkflowOnlyByAValidId() {
        let box = PrefillInbox()
        XCTAssertFalse(box.post(workflowId: "../../x", nowMs: 0))
        XCTAssertFalse(box.post(workflowId: "", nowMs: 0))
        XCTAssertTrue(box.post(workflowId: "abc-123", nowMs: 0))
        XCTAssertEqual(box.take(nowMs: 1)?.kind, PrefillRequest.Kind.workflow(id: "abc-123"))
    }

    // MARK: nothing outside the app's own screens starts a run (A14)

    static let root = SourceRulesTests.root.appendingPathComponent("ios")
    func swiftFiles(_ dirs: [String]) -> [SourceRulesTests.File] { dirs.flatMap { SourceRulesTests.files(Self.root.appendingPathComponent($0)) } }

    func testIntentsShortcutsWidgetsAndTheBroadcastCannotStartARunOrAWorkflow() {
        let files = swiftFiles(["ControllerApp/Intents", "ControllerShared", "ControllerWidgets", "ControllerBroadcast"])
        XCTAssertGreaterThanOrEqual(files.count, 4)
        for f in files {
            let c = SourceRulesTests.code(f.text)
            for banned in ["WorkflowStart", "runWorkflow", "startWorkflow", "drive.start(", ".start(task", "session.run(", "DriveSession", "DriveActor", "HidBridgeHands", "ConfirmationBroker", "boardConfirmed", "touch(allow", "ControllerSettingsStore", "kill.release", "revokeAll"] {
                XCTAssertFalse(c.contains(banned), "\(f.path) mentions \(banned)")
            }
        }
    }

    func testEveryPrefillIntentOpensTheAppAndOnlyPostsToThePrefillInbox() {
        let files = swiftFiles(["ControllerApp/Intents"])
        let intents = files.flatMap { f in SourceRulesTests.code(f.text).components(separatedBy: "struct ").dropFirst().map { (f.path, $0) } }.filter { $0.1.contains(": AppIntent") }
        XCTAssertGreaterThanOrEqual(intents.count, 4)
        for (path, body) in intents {
            if body.contains("StopControllerRunIntent") { continue }   // a stop needs no app and starts nothing
            XCTAssertTrue(body.contains("openAppWhenRun = true"), "\(path): an intent that prefills opens the app, where a tap starts anything")
            XCTAssertTrue(body.contains("ControllerPrefill.shared.post"), path)
        }
    }

    func testOnlyTheAppsOwnScreensAndTheVoiceHandlerCreateAWorkflowStart() {
        for f in swiftFiles(["ControllerApp", "Controller", "App", "Shared"]) {
            let c = SourceRulesTests.code(f.text)
            if c.contains("WorkflowStart(") {
                XCTAssertTrue(f.path.hasSuffix("DriveCoordinator.swift") || f.path.contains("/Views/"), "\(f.path) starts a workflow")
            }
        }
        let pkg = SourceRulesTests.files(SourceRulesTests.sources)
        for f in pkg where !f.path.hasSuffix("WorkflowRun.swift") { XCTAssertFalse(SourceRulesTests.code(f.text).contains("WorkflowStart("), f.path) }
    }

    func testFastPathAndPrefillSourcesHaveNoWayToStartAnything() {
        let f = SourceRulesTests.files(SourceRulesTests.sources.appendingPathComponent("Fast")).map { SourceRulesTests.code($0.text) }.joined()
        for banned in ["DriveSession", "runWorkflow", "WorkflowStart", ".run(task", "ConfirmationBroker", "GatedAction", "KillSwitch"] { XCTAssertFalse(f.contains(banned), banned) }
    }
}
