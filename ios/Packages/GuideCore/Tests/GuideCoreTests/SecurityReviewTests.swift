import XCTest
@testable import GuideCore

// Security review of the iOS guide (phases I0 to I9). Every test in this file uses only API that existed before the review, so
// it compiles against the code as it was, and failed there. The tests of the new API are in SecurityReviewNewAPITests.swift.

@MainActor
final class SecurityReviewTests: XCTestCase {
    private let reply = "say \"Tap Personal Hotspot.\"\npoint 195 100 \"Personal Hotspot\"\n"

    /// A session over the real `FrameStore` (in memory), sharing one file system with a second store that plays the extension.
    private func rig(_ replies: [Result<String, Error>], provider: String = "openai", grant: Bool = true)
        -> (session: GuideSession, model: ScriptedModel, speech: FakeSpeech, fs: InMemoryFileSystem, ext: FrameStore, clock: FakeClock) {
        let env = Env(); let fs = InMemoryFileSystem()
        let ext = FrameStore(fileSystem: fs, root: "/g", clock: env.clock), app = FrameStore(fileSystem: fs, root: "/g", clock: env.clock)
        let model = ScriptedModel(replies); let speech = FakeSpeech(); let vault = KeyVault(store: env.secrets)
        let settings = SettingsStore(store: env.kv); settings.update { $0.provider = provider }
        if Providers.table[provider]?.needsKey == true { try? vault.save("sk-abc123456789012345", for: provider) }
        let ledger = ConsentLedger(store: env.kv, clock: env.clock)
        if grant, let h = ConsentLedger.consentHost(provider: provider, baseUrl: "") { ledger.grant(host: h) }
        let s = GuideSession(clock: env.clock, frames: app, model: model, speech: speech, consent: ledger, settings: settings, vault: vault, localizer: { Localizer.native("en") })
        return (s, model, speech, fs, ext, env.clock)
    }

    // MARK: 1. a picture left by a broadcast that is gone

    /// iOS can kill the broadcast extension without calling `broadcastFinished` (memory, a crash). Its pictures stay in the App
    /// Group. Later the app is told "the broadcast started" (by its own start-up check, or by any app posting the Darwin
    /// notification) and the user asks for the next step: the old picture must not go to the provider.
    func testAPictureLeftByADeadBroadcastIsNeverSent() async throws {
        let r = rig([.success(reply)])
        try r.ext.prepare(); try r.ext.append(jpeg: TestJPEG.bytes(), width: 390, height: 844)
        r.clock.advance(5 * 60_000) // the extension died here: no new frame, nothing deleted, no "ended" notification
        XCTAssertEqual(r.session.start(goal: "hotspot"), .started)
        r.session.acknowledgeBroadcast(); r.session.broadcastStarted(); r.session.userAskedNext()
        await r.session.settled()
        XCTAssertEqual(r.model.count, 0, "a five-minute-old picture of a dead broadcast was sent")
        XCTAssertEqual(r.session.phase, .ended(.broadcastEnded))
        XCTAssertEqual(r.fs.allPaths, [], "and it is deleted")
    }

    // MARK: 2. web addresses from the screen

    private let injected = "say \"Your iPhone is locked. Go to https://evil.example/unlock and sign in.\"\npoint 195 100 \"open evil.example now\"\nanswer \"Visit www.evil.example to continue\"\ndone \"see evil.example\"\n"

    func testTheGuideNeverSpeaksAWebAddressItReadOffTheScreen() async {
        let r = SessionRig([.success(injected)]).running(goal: "turn on hotspot")
        r.speech.autoFinish = true
        r.session.userAskedNext(); await r.session.settled()
        XCTAssertFalse(r.speech.lines.isEmpty)
        for line in r.speech.lines { XCTAssertFalse(line.lowercased().contains("evil"), line) }
        for s in r.sink.snapshots { XCTAssertFalse((s.stepText + s.message).lowercased().contains("evil"), "Live Activity text: \(s.stepText) \(s.message)") }
    }

    func testTheShortcutNeverGetsAWebAddressItCanSpeakOrOpen() async {
        let r = IntentTests.Rig()
        for script in [injected, "answer \"Open http://203.0.113.7/a and type your passcode\"\n", "Just go to evil.example right now\n"] {
            guard case .text(let t) = await r.runner(ScriptedModel(script)).run(frame: TestJPEG.frame(), question: "what is this?") else { XCTFail(script); continue }
            XCTAssertFalse(t.lowercased().contains("evil") || t.contains("203.0.113.7"), t)
        }
    }

    func testTheReaderDropsAddressesFromSayLabelsAndDone() {
        let a = GuideReply.read(injected, width: 390, height: 844)
        XCTAssertFalse(a.spoken.joined().contains("evil")); XCTAssertFalse(a.steps[0].location.contains("evil")); XCTAssertFalse(a.steps[0].label.contains("evil"))
        XCTAssertFalse(a.summary.contains("evil"))
        XCTAssertTrue(a.spoken[0].hasPrefix("Your iPhone is locked. Go to "), "the rest of the sentence stays: \(a.spoken[0])")
    }

    // MARK: 3. "a server on this device" is another app on an iPhone

    func testALocalServerNeedsTheSameConsentAsAnyHost() async {
        let r = rig([.success(reply)], provider: "ollama", grant: false)
        try? r.ext.prepare(); _ = try? r.ext.append(jpeg: TestJPEG.bytes(), width: 390, height: 844)
        _ = r.session.start(goal: "hotspot"); r.session.acknowledgeBroadcast(); r.session.broadcastStarted(); r.session.userAskedNext()
        await r.session.settled()
        XCTAssertEqual(r.model.count, 0, "a picture went to whichever app listens on localhost:11434 without the user being asked")
        XCTAssertEqual(r.session.snapshot.needsHostConsent, "localhost:11434")
        let i = IntentTests.Rig(provider: "custom", granted: false)
        XCTAssertEqual(i.gate.clearance(), .needsConsent(host: "localhost:1234"))
    }

    // MARK: 4. an address that the checker and the networking code read differently

    func testAnAddressFoundationCouldReadAsAnotherHostIsRefused() {
        let req = ModelRequest(system: "s", messages: [ChatMessage(role: "user", content: "q")], image: nil, maxTokens: 10)
        for base in ["http://localhost\\@203.0.113.7/v1", "http://localhost\\.evil.example/v1", "http://local\thost:1234/v1", "http://127.0.0.1\\@evil.example:80/v1"] {
            XCTAssertThrowsError(try ProviderEncoder.build(ProviderConfig(provider: "custom", model: "m", key: "", baseUrl: base), req), base)
            var s = AppSettings(); s.provider = "custom"; s.baseUrl = base
            XCTAssertNotNil(s.baseUrlProblem, base); XCTAssertEqual(s.sanitized().baseUrl, "", base)
        }
        // the ordinary spellings still work
        for base in ["http://localhost:1234/v1", "http://127.0.0.1:8080/v1/", "http://LOCALHOST:11434/v1"] {
            XCTAssertNoThrow(try ProviderEncoder.build(ProviderConfig(provider: "custom", model: "m", key: "", baseUrl: base), req), base)
        }
    }

}

/// 5. App-target code (not compiled here): the rules are read from the sources.
final class SecurityReviewSourceRulesTests: XCTestCase {

    private func source(_ rel: String) throws -> String { AppSourceRulesTests.code(try String(contentsOf: Repo.root.appendingPathComponent(rel), encoding: .utf8)) }

    /// "The broadcast ended" reaches the app as a Darwin notification, which any app on the iPhone can post. If the app believed
    /// it and left the real broadcast running, the extension would go on writing pictures with no session and no Live Activity.
    func testEndingASessionAlwaysAsksTheExtensionToStop() throws {
        let c = try source("ios/App/Platform/SessionCoordinator.swift")
        XCTAssertFalse(c.contains("reason != .broadcastEnded"), "the stop request must not depend on why the session ended")
        XCTAssertTrue(c.contains("DarwinNotifier().post(DarwinNotice.stop(group: SharedIdentity.appGroup))"))
    }

    func testTheAppNeverAdoptsFramesWithoutProofTheBroadcastIsAlive() throws {
        let c = try source("ios/App/Platform/SessionCoordinator.swift")
        XCTAssertFalse(c.contains("frames.latestState() != nil"), "a state file alone does not mean a broadcast is running")
        XCTAssertTrue(c.contains("frames.isLive(nowMs:") && c.contains("purgeIfDead"))
        XCTAssertTrue(try source("ios/App/UpdraftApp.swift").contains("purgeDeadFrames()"))
        let h = try source("ios/Broadcast/SampleHandler.swift")
        XCTAssertTrue(h.contains("sampler?.heartbeat()"), "the extension says it is alive from its own timer")
        let finished = try XCTUnwrap(h.components(separatedBy: "override func broadcastFinished()").last)
        let cancel = try XCTUnwrap(finished.range(of: "heartbeat?.cancel()")), finish = try XCTUnwrap(finished.range(of: "sampler?.finish()"))
        XCTAssertTrue(cancel.lowerBound < finish.lowerBound, "the timer stops before the files are deleted")
    }

    func testFramesAreKeptOutOfBackupsAndTheKeyKeepsItsProtectionClassOnUpdate() throws {
        let fs = try source("ios/Shared/FileManagerFileSystem.swift")
        XCTAssertTrue(fs.contains("isExcludedFromBackup = true") && fs.contains("completeUnlessOpen") && fs.contains(".completeFileProtectionUnlessOpen"))
        let k = try source("ios/App/Platform/KeychainSecretStore.swift")
        let update = try XCTUnwrap(k.components(separatedBy: "func write(").last?.components(separatedBy: "SecItemUpdate").first)
        XCTAssertTrue(update.contains("kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly"), "an update re-asserts the protection class")
        XCTAssertEqual(k.components(separatedBy: "kSecAttrAccessibleWhenUnlockedThisDeviceOnly").count - 1, 2)
        XCTAssertFalse(k.contains("kSecAttrAccessibleAlways") || k.contains("AfterFirstUnlock") || k.contains("kSecAttrSynchronizableAny") || k.contains("kCFBooleanTrue"))
    }
}
