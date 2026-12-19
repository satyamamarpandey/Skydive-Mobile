import XCTest
@testable import GuideCore

// Security review of the iOS guide: tests of the API the review added (the "alive" heartbeat of the frame store, `LinkGuard`,
// `Providers.assertSameTarget`).

final class FrameLivenessTests: XCTestCase {
    private func stores() -> (ext: FrameStore, app: FrameStore, fs: InMemoryFileSystem, clock: FakeClock) {
        let fs = InMemoryFileSystem(), clock = FakeClock(1_000_000)
        return (FrameStore(fileSystem: fs, root: "/g", clock: clock), FrameStore(fileSystem: fs, root: "/g", clock: clock), fs, clock)
    }

    func testAFrameIsLiveWhenWrittenAndDeadWhenNobodyRefreshedIt() throws {
        let s = stores()
        XCTAssertFalse(s.app.isLive(nowMs: s.clock.nowMs), "no state, no broadcast")
        try s.ext.prepare(); try s.ext.append(jpeg: TestJPEG.bytes(), width: 10, height: 10)
        XCTAssertTrue(s.app.isLive(nowMs: s.clock.nowMs))
        s.clock.advance(FrameStore.aliveWindowMs); XCTAssertTrue(s.app.isLive(nowMs: s.clock.nowMs))
        s.clock.advance(1); XCTAssertFalse(s.app.isLive(nowMs: s.clock.nowMs))
    }

    func testTheHeartbeatKeepsAQuietBroadcastLiveForAsLongAsItRuns() throws {
        let s = stores()
        try s.ext.prepare(); try s.ext.append(jpeg: TestJPEG.bytes(), width: 10, height: 10)
        for _ in 0..<150 { s.clock.advance(2_000); s.ext.touch(); XCTAssertTrue(s.app.isLive(nowMs: s.clock.nowMs)) } // five minutes, same picture
        XCTAssertEqual(s.app.latestState()?.seq, 1); XCTAssertNotNil(s.app.latest(), "the picture is still the newest one")
        XCTAssertEqual(s.app.latestState()?.t, 1_000_000, "the time of the picture itself does not move")
    }

    func testTheHeartbeatWritesAtMostEveryTwoSecondsAndNeverAPicture() throws {
        let s = stores()
        try s.ext.prepare(); try s.ext.append(jpeg: TestJPEG.bytes(), width: 10, height: 10)
        let before = s.fs.writeLog.count
        for _ in 0..<600 { s.clock.advance(16); s.ext.touch() } // 60 buffers a second for about ten seconds
        let writes = Array(s.fs.writeLog.dropFirst(before))
        XCTAssertLessThanOrEqual(writes.count, 5); XCTAssertGreaterThanOrEqual(writes.count, 3)
        XCTAssertTrue(writes.allSatisfy { $0.hasSuffix("/state.json") })
    }

    func testAHeartbeatNeverBringsBackWhatWasDeleted() throws {
        let s = stores()
        s.ext.touch(); XCTAssertEqual(s.fs.allPaths, [], "nothing before the first frame")
        try s.ext.prepare(); try s.ext.append(jpeg: TestJPEG.bytes(), width: 10, height: 10)
        s.ext.deleteAll(); s.clock.advance(5_000); s.ext.touch()
        XCTAssertEqual(s.fs.allPaths, [], "a timer that fires after broadcastFinished writes nothing")
    }

    func testPurgeDeletesWhatADeadBroadcastLeftAndLeavesARunningOneAlone() throws {
        let s = stores()
        XCTAssertFalse(s.app.purgeIfDead(nowMs: s.clock.nowMs))
        try s.ext.prepare(); try s.ext.append(jpeg: TestJPEG.bytes(), width: 10, height: 10); try s.ext.writeCrop(jpeg: TestJPEG.bytes())
        XCTAssertFalse(s.app.purgeIfDead(nowMs: s.clock.nowMs)); XCTAssertEqual(s.fs.allPaths.count, 3)
        s.clock.advance(FrameStore.aliveWindowMs + 1)
        XCTAssertTrue(s.app.purgeIfDead(nowMs: s.clock.nowMs)); XCTAssertEqual(s.fs.allPaths, [])
    }

    func testAStateFromBeforeTheHeartbeatStillDecodesAndCountsFromItsFrameTime() throws {
        let s = stores()
        try s.fs.write(Data(#"{"seq":1,"w":10,"h":10,"t":1000000,"e":7}"#.utf8), to: "/g/state.json")
        XCTAssertEqual(s.app.latestState()?.e, 7); XCTAssertTrue(s.app.isLive(nowMs: 1_000_500)); XCTAssertFalse(s.app.isLive(nowMs: 1_020_000))
    }

    func testEveryBufferTheSamplerSeesAndItsTimerBothCountAsAlive() throws {
        let s = stores(); let n = RecordingNotifier()
        let sampler = BroadcastSampler(store: s.ext, notifier: n, group: "g", clock: s.clock)
        try sampler.start()
        let h = LumaHash(cells: [UInt8](repeating: 9, count: LumaHash.side * LumaHash.side))
        guard case .wrote = sampler.handle(width: 100, height: 200, hash: { h }, encode: { _, _ in TestJPEG.bytes() }) else { return XCTFail() }
        for _ in 0..<20 { s.clock.advance(1_000); _ = sampler.handle(width: 100, height: 200, hash: { h }, encode: { _, _ in XCTFail("unchanged"); return nil }) }
        XCTAssertTrue(s.app.isLive(nowMs: s.clock.nowMs), "an unchanged screen keeps the state fresh")
        for _ in 0..<20 { s.clock.advance(2_000); sampler.heartbeat() }
        XCTAssertTrue(s.app.isLive(nowMs: s.clock.nowMs), "so does the timer when no buffer arrives at all")
        sampler.finish(); s.clock.advance(3_000); sampler.heartbeat()
        XCTAssertEqual(s.fs.allPaths, [])
    }
}

@MainActor
final class LiveSessionTests: XCTestCase {
    func testASessionOnAQuietButLivingBroadcastStillSendsWhenAsked() async throws {
        let r = SessionRig([.success("say \"ok\"\n")]).running()
        r.env.clock.advance(4 * 60_000); r.frames.live = true
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertEqual(r.model.count, 1)
    }

    func testASessionEndsInsteadOfSendingWhenTheExtensionStoppedAnswering() async {
        let r = SessionRig([.success("say \"ok\"\n")]).running()
        r.frames.live = false
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertEqual(r.model.count, 0); XCTAssertEqual(r.session.phase, .ended(.broadcastEnded)); XCTAssertEqual(r.frames.deleted, 1)
    }

    func testFollowMeAlsoStopsAtADeadBroadcast() async {
        let r = SessionRig([.success("say \"ok\"\n")], pacing: .followMe).running()
        r.frames.live = false
        r.env.clock.advance(FrameGate.stableMs + 1); r.session.tick(); await r.session.settled()
        XCTAssertEqual(r.model.count, 0); XCTAssertEqual(r.session.phase, .ended(.broadcastEnded))
    }
}

final class LinkGuardTests: XCTestCase {
    func n(_ s: String, _ own: [String] = []) -> String { LinkGuard.neutralize(s, userWords: own, word: "a web address") }

    func testEveryCommonWayOfWritingAnAddressIsReplaced() {
        for (text, gone) in [("Go to https://evil.example/login now", "evil"), ("open HTTP://EVIL.EXAMPLE", "EVIL"), ("visit www.evil.example today", "evil"),
                             ("type evil-site.com in Safari", "evil-site"), ("go to login.apple.com.evil.ru/x?y=1", "evil"), ("mail it to help@evil.io", "evil.io"),
                             ("open 203.0.113.7:8080/a", "203.0"), ("use shortcuts://run-shortcut?name=x", "run-shortcut"), ("tap tel:+19005550100", "9005550100"),
                             ("sitio evil.com.", "evil"), ("go to evil.example", "evil"), ("open EVIL.COM", "EVIL"), ("get evil.zip/run", "evil"), ("try evil.app:8443", "evil"), ("xn--80ak6aa92e.xn--p1ai", "xn--"), ("افتح evil.com الآن", "evil"), ("打开evil.cn/登录", "evil.cn"), ("ｅｖｉｌ．ｃｏｍ".precomposedStringWithCompatibilityMapping, "evil")] {
            let out = n(text)
            XCTAssertFalse(out.contains(gone), "\(text) -> \(out)"); XCTAssertTrue(out.contains("a web address"), out)
        }
        XCTAssertEqual(n("Go to https://evil.example/a, then sign in."), "Go to a web address, then sign in.")
        XCTAssertEqual(n("See evil.com."), "See a web address.")
    }

    func testOrdinaryGuidanceIsLeftAlone() {
        for text in ["Tap Wi-Fi, then tap Join.", "Open Settings. Then tap General.", "It is e.g. the second row.", "You have iOS 17.2 installed.", "Use the 3.5 mm adapter.",
                     "Tap Personal Hotspot, near the top.", "Scroll down... then tap Done.", "The price is 4.99 and the time is 10:30.", "Tap “Allow” / “Don’t Allow”.",
                     "Open report.pdf in Files.", "Tap Mail.app, then clip.mov.", "Mr. Smith is e.g. Dr. Who.", "Tap OK.Then tap Done.",
                     "Toca Ajustes y luego Wi-Fi.", "点按“设置”。然后点按“通用”。", "اضغط على الإعدادات ثم Wi-Fi.", "Version 1.2.3 is installed."] {
            XCTAssertEqual(n(text), text)
        }
    }

    func testAnAddressTheUserNamedThemselvesIsKeptButNotALookAlike() {
        let own = ["how do I open example.org in Safari?"]
        XCTAssertEqual(n("Type example.org in the address bar.", own), "Type example.org in the address bar.")
        XCTAssertEqual(n("Open https://www.example.org/start", own), "Open https://www.example.org/start")
        for fake in ["example.org.evil.ru", "notexample.org", "example.org@evil.ru", "https://evil.ru/example.org", "evil.ru?example.org"] {
            XCTAssertFalse(n("Open \(fake) now", own).contains("evil") || n("Open \(fake) now", own).contains("notexample"), fake)
        }
        XCTAssertFalse(n("Open evil.com", ["turn on hotspot. com"]).contains("evil"))
        XCTAssertFalse(n("Open evil.com", ["go to notevil.com", "evil.com.example.org"]).contains("evil.com"), "the user's words must name that exact host")
    }

    func testTheReplacementCannotBeTurnedBackIntoAnAddressAndTextStaysShort() {
        let a = GuideReply.read("say \"" + String(repeating: "x.com ", count: 80) + "\"\n", width: 100, height: 100)
        XCTAssertLessThanOrEqual(a.spoken[0].utf16.count, ModelText.sayMax); XCTAssertFalse(a.spoken[0].contains("x.com"))
        let labelled = GuideReply.read("point 5 5 \"" + String(repeating: "a", count: 50) + " evil.com\"\n", width: 100, height: 100)
        XCTAssertLessThanOrEqual(labelled.steps[0].label.utf16.count, ModelText.labelMax); XCTAssertFalse(labelled.steps[0].label.contains("evil."))
    }

    func testTheWrittenAnswerInsideTheAppKeepsTheModelsWordsAndTheSpokenWordIsInTheCatalog() {
        let a = GuideReply.read("say \"hi\"\nanswer \"The page shows evil.example\"\n", width: 100, height: 100)
        XCTAssertTrue(a.written.contains("evil.example"), "shown only as plain text inside the app; never spoken, never on the Lock Screen")
        XCTAssertEqual(Localizer.native("en").t("ios.guide.linkWord"), "a web address")
    }
}

final class RequestTargetTests: XCTestCase {
    func testEveryOfferedProviderStillBuildsARequestToItsOwnHost() throws {
        let req = ModelRequest(system: "s", messages: [ChatMessage(role: "user", content: "q")], image: nil, maxTokens: 10)
        for id in Providers.offered where id != "demo" {
            let spec = try ProviderEncoder.build(ProviderConfig(provider: id, model: "m", key: "sk-abc123456789012345", baseUrl: ""), req)
            XCTAssertEqual(URL(string: spec.url)?.host, ParsedURL(Providers.table[id]!.base!)?.hostname, id)
        }
    }

    func testUserInfoAnotherPortOrAnotherHostNeverAgree() {
        XCTAssertNoThrow(try Providers.assertSameTarget("http://localhost:1234/v1/chat/completions", as: "http://localhost:1234/v1"))
        XCTAssertNoThrow(try Providers.assertSameTarget("https://api.openai.com/v1/chat/completions", as: "https://api.openai.com/v1"))
        XCTAssertNoThrow(try Providers.assertSameTarget("http://localhost:80/v1/x", as: "http://localhost:80/v1"))
        for (url, base) in [("http://localhost:1235/v1/x", "http://localhost:1234/v1"), ("http://evil.example/v1/x", "http://localhost/v1"), ("https://localhost/v1/x", "http://localhost/v1"),
                            ("http://u@localhost/v1/x", "http://u@localhost/v1"), ("http://localhost /v1/x", "http://localhost /v1"), ("http://localhost\\x/v1", "http://localhost\\x")] {
            XCTAssertThrowsError(try Providers.assertSameTarget(url, as: base), url)
        }
    }

    func testTheConsentSheetForALocalServerSaysAnotherAppReceivesThePictures() {
        let env = Env(); let ledger = ConsentLedger(store: env.kv, clock: env.clock); let l = Localizer.native("en")
        let p = ConsentPrompt.make(provider: "custom", baseUrl: "http://127.0.0.1:8080/v1", ledger: ledger, l)
        XCTAssertEqual(p?.host, "127.0.0.1:8080")
        XCTAssertTrue(p?.body.contains("Whichever app is listening") == true && p?.body.contains("127.0.0.1:8080") == true)
        ledger.grant(host: "127.0.0.1:8080")
        XCTAssertTrue(ledger.mayContact(provider: "custom", baseUrl: "http://127.0.0.1:8080/v1"))
        XCTAssertFalse(ledger.mayContact(provider: "custom", baseUrl: "http://127.0.0.1:9090/v1"), "another port is another app: ask again")
        XCTAssertFalse(ConsentPrompt.broadcast(host: "localhost:1234", l).body.contains("nothing leaves"))
    }
}
