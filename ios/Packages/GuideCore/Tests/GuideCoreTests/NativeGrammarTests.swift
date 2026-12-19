import XCTest
@_spi(Actor) @testable import GuideCore

/// Phase I14: the native grammar additions behind `ParseOptions.native` (docs/NATIVE-APPS-SPEC.md 4.13), the clock of the gate token, and the
/// controller's frame pacing. With `native` off the parser is exactly the JavaScript one (the golden replay in GoldenReplayTests proves it).
final class NativeGrammarTests: XCTestCase {
    let native = ParseOptions(native: true)

    func command(_ line: String, _ o: ParseOptions) -> Command? { if case .command(let c)? = parseLine(line, o) { return c }; return nil }
    func error(_ line: String, _ o: ParseOptions) -> String? { if case .error(let e)? = parseLine(line, o) { return e.message }; return nil }

    func testRecentsNotificationsAndQuickSettingsAreKeysOnNativeOnly() {
        for k in ["recents", "notifications", "quicksettings"] {
            XCTAssertEqual(command("press \(k)", native)?.args.key, k)
            XCTAssertEqual(error("press \(k)", ParseOptions()), "press: unknown key \(k)", "off means exactly the JavaScript grammar")
        }
    }

    func testTheOptionIsOffByDefaultAndTheKeySetsAreDisjoint() {
        XCTAssertFalse(ParseOptions().native)
        XCTAssertTrue(nativeKeys.isDisjoint(with: validKeys))
        XCTAssertEqual(nativeKeys, ["recents", "notifications", "quicksettings"])
    }

    func testEveryOtherLineParsesTheSameWithNativeOnAndOff() {
        let lines = ["tap 10 20", "press enter", "press home", "press back", "type \"hi\"", "scroll 10 10 0 100", "open \"Notes\"", "wait 500", "say \"hello\"", "done \"ok\"",
                     "press nonsense", "press", "drag 1 2 3 4", "point 5 6 \"x\"", "double 3 4", "long 3 4", "tap #3", "prose that is not a command"]
        let table = [Element(id: 3, role: "text", name: "Send", x: 0, y: 0, w: 10, h: 10)]
        for l in lines {
            let a = parseLine(l, ParseOptions(elements: table, bounds: Bounds(width: 360, height: 720)))
            let b = parseLine(l, ParseOptions(elements: table, bounds: Bounds(width: 360, height: 720), native: true))
            XCTAssertEqual(a, b, l)
        }
    }

    func testNativeKeysTakeTheSameAliasesAndAreCaseInsensitive() {
        XCTAssertEqual(normalizeKey("Recents", native: true), "recents")
        XCTAssertEqual(normalizeKey("  QuickSettings ", native: true), "quicksettings")
        XCTAssertNil(normalizeKey("recents"))
        XCTAssertEqual(normalizeKey("return", native: true), "enter")
        XCTAssertNil(normalizeKey("quick", native: true))
    }

    func testRecentsStillMutatesSoTheGateJudgesIt() {
        XCTAssertTrue(command("press recents", native)?.verb.mutates == true)
    }

    func testTheLineParserCarriesTheOption() {
        let p = LineParser(native)
        let out = p.feed("press recents\npress home\n")
        XCTAssertEqual(out.count, 2)
        XCTAssertTrue(p.errors.isEmpty)
    }

    func testAGateTokenCarriesTheMomentTheGateIssuedItAndNothingElse() {
        let cmd = command("press home", native)!
        let a = ActorSupport.gated(cmd, id: 7, issuedAtMs: 12_345)
        XCTAssertEqual(a.token.issuedAtMs, 12_345)
        XCTAssertEqual(a.token.id, 7)
        XCTAssertEqual(a.command, cmd)
        XCTAssertEqual(TestingSupport.action(for: cmd).token.issuedAtMs, 0, "an issuer that does not say leaves it unset")
    }

    func testTheControllersFramesAreWrittenAtTheLongEdgeItAsked() throws {
        let fs = InMemoryFileSystem(), clock = FakeClock(0), notifier = RecordingNotifier()
        let store = FrameStore(fileSystem: fs, root: "/g", clock: clock)
        let s = BroadcastSampler(store: store, notifier: notifier, group: "g", clock: clock, sampler: FrameSampler(minIntervalMs: 200), maxEdge: 720)
        try s.start()
        var asked: (Int, Int)?
        let h = LumaHash(cells: [UInt8](repeating: 10, count: 1024))!
        let o = s.handle(width: 1170, height: 2532, hash: { h }, encode: { w, h in asked = (w, h); return TestJPEG.bytes() })
        guard case .wrote(let st) = o else { return XCTFail("\(o)") }
        XCTAssertEqual(asked?.1, 720)
        XCTAssertEqual(st.h, 720)
        clock.advance(150)
        let h2 = LumaHash(cells: [UInt8](repeating: 200, count: 1024))!
        XCTAssertEqual(s.handle(width: 1170, height: 2532, hash: { h2 }, encode: { _, _ in TestJPEG.bytes() }), .tooSoon)
        clock.advance(100)
        if case .wrote = s.handle(width: 1170, height: 2532, hash: { h2 }, encode: { _, _ in TestJPEG.bytes() }) {} else { XCTFail("five frames a second") }
    }
}
