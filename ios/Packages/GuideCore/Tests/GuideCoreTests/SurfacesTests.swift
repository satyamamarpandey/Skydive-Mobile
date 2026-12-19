import XCTest
@testable import GuideCore

// Phases I5 to I8: the Live Activity and its buttons, App Intents, the share extension and the Picture-in-Picture pointer.
// The ActivityKit, WidgetKit, AppIntents, Social and AVKit code around this logic is not compiled locally; verified only by the macOS workflow.

/// A key-value store that remembers every key written to it.
final class SpyKV: KeyValueStore, @unchecked Sendable {
    let inner = InMemoryKeyValueStore()
    private let lock = NSLock()
    private var log: [String] = []
    func data(forKey key: String) -> Data? { inner.data(forKey: key) }
    func set(_ data: Data?, forKey key: String) { lock.lock(); log.append(key); lock.unlock(); inner.set(data, forKey: key) }
    var written: [String] { lock.lock(); defer { lock.unlock() }; return log }
    func clearLog() { lock.lock(); log = []; lock.unlock() }
}

func snapshot(_ phase: SessionPhase, goal: String = "turn on hotspot", step: String = "", number: Int = 0, message: String = "", listening: Bool = false,
              host: String? = nil, ack: Bool = false, openToContinue: Bool = false) -> SessionSnapshot {
    var s = SessionSnapshot()
    s.phase = phase; s.goal = goal; s.stepText = step; s.stepNumber = number; s.message = message; s.isListening = listening
    s.needsHostConsent = host; s.needsAcknowledgement = ack; s.openToContinue = openToContinue
    return s
}

// MARK: - I5: the Live Activity

final class LiveActivityTests: XCTestCase {
    let en = Localizer.native("en")

    func testTheStateSurvivesJSONAndIsHashable() throws {
        let st = GuideActivityContent.make(snapshot(.waiting, step: "the Personal Hotspot row, near the top", number: 2), en)
        let data = try XCTUnwrap(GuideActivityContent.encode(goal: "turn on hotspot", state: st))
        XCTAssertEqual(GuideActivityContent.decode(data), st)
        XCTAssertEqual(Set([st, st]).count, 1)
        XCTAssertEqual(st.stepNumber, 2); XCTAssertEqual(st.nextLabel, "Next"); XCTAssertEqual(st.stopLabel, "Stop")
    }

    func testTheWorstCaseStaysUnderTheFourKilobyteLimitWithRoomToSpare() throws {
        let long = String(repeating: "😀漢", count: 400)               // four-byte and three-byte characters
        let st = GuideActivityContent.make(snapshot(.waiting, goal: long, step: long, number: 999, message: long), en)
        let goal = GuideActivityContent.goal(long)
        let bytes = GuideActivityContent.encodedBytes(goal: goal, state: st)
        XCTAssertLessThan(bytes, 4_096); XCTAssertLessThanOrEqual(bytes, GuideActivityLimits.maxEncodedBytes)
        XCTAssertNotNil(GuideActivityContent.encode(goal: goal, state: st))
        XCTAssertLessThanOrEqual(goal.utf16.count, GuideActivityLimits.goalMax); XCTAssertLessThanOrEqual(st.stepText.utf16.count, GuideActivityLimits.stepMax)
        XCTAssertEqual(st.stepNumber, 99, "a step number is capped at two digits")
    }

    func testTextIsCutOnACharacterBoundaryAndHiddenDirectionMarksAreMadeVisible() {
        let cut = GuideActivityContent.goal(String(repeating: "a", count: GuideActivityLimits.goalMax - 1) + "😀")
        XCTAssertTrue(cut.unicodeScalars.allSatisfy { $0.value != 0xFFFD }, "no half of a surrogate pair")
        let st = GuideActivityContent.make(snapshot(.waiting, step: "tap \u{202E}gnihtemos"), en)
        XCTAssertFalse(st.stepText.unicodeScalars.contains { $0.value == 0x202E }, "a right-to-left override must not reach the Lock Screen unseen")
    }

    func testEachPhaseHasItsOwnStatusAndWords() {
        XCTAssertEqual(GuideActivityContent.make(snapshot(.awaitingConsent, host: "api.openai.com"), en).statusText, "Open Updraft to allow api.openai.com")
        XCTAssertEqual(GuideActivityContent.make(snapshot(.awaitingConsent, ack: true), en).statusText, "Open Updraft to start")
        XCTAssertEqual(GuideActivityContent.make(snapshot(.awaitingBroadcast), en).status, .broadcast)
        let paused = GuideActivityContent.make(snapshot(.paused, openToContinue: true), en)
        XCTAssertEqual(paused.status, .paused); XCTAssertEqual(paused.statusText, "Open Updraft to continue")
        XCTAssertEqual(GuideActivityContent.make(snapshot(.waiting, listening: true), en).statusText, "Listening")
        XCTAssertEqual(GuideActivityContent.make(snapshot(.ended(.frameCap), message: "That was 60 screens."), en).statusText, "That was 60 screens.")
    }

    func testNextAndRepeatAreOfferedOnlyWhileTheSessionCanUseThem() {
        for (phase, want) in [(SessionPhase.waiting, true), (.thinking, true), (.speaking, true), (.awaitingConsent, false), (.awaitingBroadcast, false), (.paused, false), (.ended(.user), false)] {
            XCTAssertEqual(GuideActivityContent.make(snapshot(phase), en).canControl, want, "\(phase)")
        }
    }

    func testTheLabelsComeFromTheUsersLanguage() {
        let ar = Localizer.native("ar")
        let st = GuideActivityContent.make(snapshot(.waiting), ar)
        XCTAssertEqual(st.nextLabel, ModelText.clean(ar.t("ios.session.next"), max: 24))
        XCTAssertFalse(st.staleText.isEmpty)
    }

    func testTheActivityStartsOnceWhenASessionBeginsAndNeverWhenTheUserSwitchedActivitiesOff() {
        var life = ActivityLifecycle()
        XCTAssertEqual(life.apply(snapshot(.idle), localizer: en, enabled: true, nowMs: 0), .none)
        guard case .start(let goal, let st, let stale) = life.apply(snapshot(.awaitingConsent, ack: true), localizer: en, enabled: true, nowMs: 1_000) else { return XCTFail() }
        XCTAssertEqual(goal, "turn on hotspot"); XCTAssertEqual(st.status, .consent); XCTAssertEqual(stale, 1_000 + GuideActivityLimits.staleAfterMs)
        XCTAssertTrue(life.running)
        var off = ActivityLifecycle()
        XCTAssertEqual(off.apply(snapshot(.waiting), localizer: en, enabled: false, nowMs: 0), .none); XCTAssertFalse(off.running)
        var failed = ActivityLifecycle()
        _ = failed.apply(snapshot(.waiting), localizer: en, enabled: true, nowMs: 0); failed.startFailed()
        XCTAssertFalse(failed.running); XCTAssertEqual(failed.heartbeat(nowMs: 999_999), .none)
        guard case .start = failed.apply(snapshot(.waiting), localizer: en, enabled: true, nowMs: 5) else { return XCTFail("it may try again") }
    }

    func testIdenticalSnapshotsAreNotSentAgainAndChangesAre() {
        var life = ActivityLifecycle()
        _ = life.apply(snapshot(.waiting), localizer: en, enabled: true, nowMs: 0)
        XCTAssertEqual(life.apply(snapshot(.waiting), localizer: en, enabled: true, nowMs: 500), .none)
        guard case .update(let st, let stale) = life.apply(snapshot(.waiting, step: "the Wi-Fi row, near the top", number: 1), localizer: en, enabled: true, nowMs: 900) else { return XCTFail() }
        XCTAssertEqual(st.stepNumber, 1); XCTAssertEqual(stale, 900 + GuideActivityLimits.staleAfterMs)
    }

    func testTheEndShowsTheFinalWordsThenDismissesAndAnEndWithNothingRunningDoesNothing() {
        var life = ActivityLifecycle()
        XCTAssertEqual(life.apply(snapshot(.ended(.user)), localizer: en, enabled: true, nowMs: 0), .none)
        _ = life.apply(snapshot(.waiting), localizer: en, enabled: true, nowMs: 0)
        guard case .end(_, let secs) = life.apply(snapshot(.ended(.done), message: "Done."), localizer: en, enabled: true, nowMs: 5) else { return XCTFail() }
        XCTAssertEqual(secs, GuideActivityLimits.dismissAfterDoneSeconds); XCTAssertFalse(life.running)
        _ = life.apply(snapshot(.waiting), localizer: en, enabled: true, nowMs: 10)
        guard case .end(_, let errSecs) = life.apply(snapshot(.ended(.error("boom"))), localizer: en, enabled: true, nowMs: 20) else { return XCTFail() }
        XCTAssertEqual(errSecs, GuideActivityLimits.dismissAfterErrorSeconds)
    }

    func testTheHeartbeatPushesTheStaleDateOnlyWhileTheAppIsAlive() {
        var life = ActivityLifecycle()
        XCTAssertEqual(life.heartbeat(nowMs: 10_000), .none, "nothing running")
        _ = life.apply(snapshot(.waiting), localizer: en, enabled: true, nowMs: 0)
        XCTAssertEqual(life.heartbeat(nowMs: 30_000), .none, "too soon")
        guard case .update(_, let stale) = life.heartbeat(nowMs: 61_000) else { return XCTFail() }
        XCTAssertEqual(stale, 61_000 + GuideActivityLimits.staleAfterMs)
        XCTAssertEqual(life.heartbeat(nowMs: 62_000), .none)
        _ = life.apply(snapshot(.ended(.user)), localizer: en, enabled: true, nowMs: 70_000)
        XCTAssertEqual(life.heartbeat(nowMs: 200_000), .none, "ended")
    }
}

// MARK: - I5: the buttons and the control

@MainActor
final class FakeControlled: GuideControlling {
    var isActive = true
    var log: [String] = []
    func userAskedNext() { log.append("next") }
    func repeatStep() { log.append("repeat") }
    func stop() { log.append("stop") }
}

@MainActor
final class ControlButtonTests: XCTestCase {
    @MainActor struct Rig {
        let kv = SpyKV(); let clock = FakeClock(1_000)
        let consent: ConsentLedger; let settings: SettingsStore; let notifier = RecordingNotifier()
        let session = FakeControlled(); let pending: PendingIntentStore; let dispatcher: ControlDispatcher
        init(provider: String = "openai", granted: Bool = false, noSession: Bool = false) {
            consent = ConsentLedger(store: kv, clock: clock); settings = SettingsStore(store: kv)
            settings.update { $0.provider = provider; $0.onboardingDone = true }
            if granted, let h = ConsentLedger.consentHost(provider: provider, baseUrl: "") { consent.grant(host: h) }
            pending = PendingIntentStore(store: kv, clock: clock)
            let s = settings, sess = session
            dispatcher = ControlDispatcher(session: noSession ? nil : sess, settings: { s.value }, consent: consent, notifier: notifier, group: "g", pending: pending)
            kv.clearLog()
        }
    }

    func testNextReachesTheSessionOnlyWhenTheHostIsAllowed() {
        let r = Rig(granted: true)
        XCTAssertEqual(r.dispatcher.handle(.next), .forwarded); XCTAssertEqual(r.session.log, ["next"])
        let blocked = Rig(granted: false)
        XCTAssertEqual(blocked.dispatcher.handle(.next), .needsConsent(host: "api.openai.com"))
        XCTAssertEqual(blocked.session.log, [], "no picture is requested without consent")
        XCTAssertEqual(blocked.pending.take(), .showConsent(host: "api.openai.com"), "the app will open the consent sheet")
    }

    func testTheDemoProviderNeedsNoConsentSoNextWorks() {
        let r = Rig(provider: "demo")
        XCTAssertEqual(r.dispatcher.handle(.next), .forwarded)
    }

    func testRepeatSendsNothingAndStopAlwaysWorks() {
        let r = Rig(granted: false)
        XCTAssertEqual(r.dispatcher.handle(.repeatStep), .forwarded); XCTAssertEqual(r.dispatcher.handle(.stop), .forwarded)
        XCTAssertEqual(r.session.log, ["repeat", "stop"])
    }

    func testWithNoSessionNextAndRepeatDoNothingButStopEndsTheBroadcastAndTellsTheApp() {
        let r = Rig(granted: true, noSession: true)
        XCTAssertEqual(r.dispatcher.handle(.next), .noSession); XCTAssertEqual(r.dispatcher.handle(.repeatStep), .noSession)
        XCTAssertEqual(r.dispatcher.handle(.stop), .stoppedWithoutSession)
        XCTAssertEqual(r.notifier.posted, ["g.stop", "g.stopRequested"])
        let ended = Rig(granted: true); ended.session.isActive = false
        XCTAssertEqual(ended.dispatcher.handle(.next), .noSession, "a finished session is not a session")
    }

    func testTheButtonsNeverChangeSettingsKeysOrConsent() {
        let r = Rig(granted: false)
        for c in [ControlCommand.next, .repeatStep, .stop] { _ = r.dispatcher.handle(c) }
        XCTAssertFalse(r.kv.written.contains(SettingsStore.storageKey)); XCTAssertFalse(r.kv.written.contains(ConsentLedger.storageKey))
        XCTAssertEqual(Set(r.kv.written), [PendingIntentStore.storageKey])
    }

    func testARealSessionRefusesToSendWithoutConsentEvenIfTheButtonIsPressed() async {
        let r = SessionRig([.success("say \"x\"\n")], hostConsent: false)
        _ = r.session.start(goal: "hotspot"); r.session.acknowledgeBroadcast(); r.frames.put(); r.session.broadcastStarted()
        let d = ControlDispatcher(session: r.session, settings: { SettingsStore(store: r.env.kv).value }, consent: ConsentLedger(store: r.env.kv, clock: r.env.clock), notifier: RecordingNotifier(), group: "g")
        XCTAssertEqual(d.handle(.next), .needsConsent(host: "api.openai.com"))
        await r.session.settled()
        XCTAssertEqual(r.model.count, 0)
    }

    func testTheControlCenterFlagExpiresSoAKilledAppDoesNotLeaveItOn() {
        let kv = InMemoryKeyValueStore(); let clock = FakeClock(0)
        let flag = SessionFlagStore(store: kv, clock: clock)
        XCTAssertFalse(flag.isActive)
        flag.set(active: true); XCTAssertTrue(flag.isActive)
        clock.advance(SessionFlagStore.ttlMs - 1); XCTAssertTrue(flag.isActive)
        clock.advance(2); XCTAssertFalse(flag.isActive)
        flag.set(active: true); flag.set(active: false); XCTAssertFalse(flag.isActive)
    }

    func testTheControlCenterToggleOpensTheAppToStartAndStopsToStop() {
        XCTAssertEqual(ControlCenterLogic.request(turnOn: true, sessionActive: false), .openApp)
        XCTAssertEqual(ControlCenterLogic.request(turnOn: true, sessionActive: true), .nothing)
        XCTAssertEqual(ControlCenterLogic.request(turnOn: false, sessionActive: true), .stop)
        XCTAssertEqual(ControlCenterLogic.request(turnOn: false, sessionActive: false), .stop, "a stop is never refused")
    }
}

// MARK: - I6: App Intents

final class IntentTests: XCTestCase {
    struct Rig {
        let kv = SpyKV(); let clock = FakeClock(5_000); let secrets = InMemorySecretStore()
        let consent: ConsentLedger; let settings: SettingsStore; let vault: KeyVault; let pending: PendingIntentStore
        init(provider: String = "openai", granted: Bool = true, key: Bool = true, onboarded: Bool = true) {
            consent = ConsentLedger(store: kv, clock: clock); settings = SettingsStore(store: kv); vault = KeyVault(store: secrets)
            settings.update { $0.provider = provider; $0.onboardingDone = onboarded }
            if key && provider != "demo" { try? vault.save("sk-abc123456789012345", for: provider) }
            if granted, let h = ConsentLedger.consentHost(provider: provider, baseUrl: "") { consent.grant(host: h) }
            pending = PendingIntentStore(store: kv, clock: clock)
            kv.clearLog()
        }
        func runner(_ model: ModelClient) -> ScreenshotIntentRunner {
            let s = settings
            return ScreenshotIntentRunner(settings: { s.value }, vault: vault, consent: consent, client: model, pending: pending, localizer: { Localizer.native("en") })
        }
        var gate: IntentGate { let s = settings; return IntentGate(settings: { s.value }, vault: vault, consent: consent) }
    }

    func testAskUpdraftQueuesTheCleanedQuestionAndNothingElse() {
        let r = Rig()
        XCTAssertEqual(IntentRouter(pending: r.pending).askUpdraft(question: "  how do I turn on hotspot?\n "), .queued(.startGuide(goal: "how do I turn on hotspot?")))
        XCTAssertEqual(r.pending.take(), .startGuide(goal: "how do I turn on hotspot?"))
        XCTAssertNil(r.pending.take(), "a pending action is read once")
    }

    func testAskUpdraftWithNoQuestionJustOpensTheGuideTab() {
        let r = Rig()
        XCTAssertEqual(IntentRouter(pending: r.pending).askUpdraft(question: nil), .queued(.openAsk))
        XCTAssertEqual(IntentRouter(pending: r.pending).askUpdraft(question: "   "), .queued(.openAsk))
    }

    func testStartGuideNeedsAGoalAndCutsALongOneToThePermittedLength() {
        let r = Rig(); let router = IntentRouter(pending: r.pending)
        XCTAssertEqual(router.startGuide(goal: "  "), .rejected(.emptyGoal)); XCTAssertNil(r.pending.take())
        guard case .queued(.startGuide(let g)) = router.startGuide(goal: String(repeating: "x", count: 900)) else { return XCTFail() }
        XCTAssertEqual(g.utf16.count, PendingIntentStore.goalMax)
    }

    func testAPendingActionExpiresAndAnUnreadableOneIsIgnored() {
        let r = Rig()
        r.pending.post(.openAsk); r.clock.advance(PendingIntentStore.ttlMs + 1); XCTAssertNil(r.pending.take())
        r.pending.post(.showConsent(host: "api.openai.com")); r.clock.advance(1_000); XCTAssertEqual(r.pending.take(), .showConsent(host: "api.openai.com"))
        r.kv.set(Data("not json".utf8), forKey: PendingIntentStore.storageKey); XCTAssertNil(r.pending.take())
        r.pending.post(.showConsent(host: "  ")); XCTAssertNil(r.pending.take(), "an empty host is not stored")
    }

    func testTheGateNamesWhatIsMissingInOrder() {
        XCTAssertEqual(Rig(onboarded: false).gate.clearance(), .needsOnboarding)
        XCTAssertEqual(Rig(key: false).gate.clearance(), .needsKey(provider: "openai"))
        XCTAssertEqual(Rig(granted: false).gate.clearance(), .needsConsent(host: "api.openai.com"))
        XCTAssertEqual(Rig().gate.clearance(), .clear)
        XCTAssertEqual(Rig(provider: "demo", granted: false, key: false).gate.clearance(), .clear)
        XCTAssertEqual(IntentGate.message(.needsConsent(host: "api.openai.com"), Localizer.native("en")), "Open Updraft and allow api.openai.com first. Nothing was sent.")
    }

    func testExplainScreenshotWithoutConsentSendsNothingAndQueuesTheConsentSheet() async {
        let r = Rig(granted: false); let model = ScriptedModel("say \"x\"\n")
        let out = await r.runner(model).run(frame: TestJPEG.frame(), question: "what is this?")
        guard case .blocked(.needsConsent(let host), let message) = out else { return XCTFail("\(out)") }
        XCTAssertEqual(host, "api.openai.com"); XCTAssertTrue(message.contains("api.openai.com"))
        XCTAssertEqual(model.count, 0, "no picture left the iPhone")
        XCTAssertEqual(r.pending.take(), .showConsent(host: "api.openai.com"))
    }

    func testExplainScreenshotWithoutAKeyOrOnboardingSendsNothing() async {
        let noKey = Rig(key: false); let m1 = ScriptedModel("x")
        guard case .blocked(.needsKey, _) = await noKey.runner(m1).run(frame: TestJPEG.frame(), question: nil) else { return XCTFail() }
        let fresh = Rig(onboarded: false); let m2 = ScriptedModel("x")
        guard case .blocked(.needsOnboarding, _) = await fresh.runner(m2).run(frame: TestJPEG.frame(), question: nil) else { return XCTFail() }
        XCTAssertEqual(m1.count + m2.count, 0)
    }

    func testExplainScreenshotReturnsPlainTextForTheShortcutToSpeak() async {
        let r = Rig(); let model = ScriptedModel("say \"Open Settings.\"\npoint 195 100 \"Personal Hotspot\"\nstep 1 195 100 \"Hotspot\"\nanswer \"1. Open Settings\\n2. Tap Personal Hotspot [x](https://evil.example)\"\ndone \"ok\"\n")
        let out = await r.runner(model).run(frame: TestJPEG.frame(), question: "hotspot?")
        guard case .text(let t) = out else { return XCTFail("\(out)") }
        XCTAssertTrue(t.contains("Open Settings")); XCTAssertLessThanOrEqual(t.utf16.count, ScreenshotIntentRunner.maxAnswerChars)
        XCTAssertEqual(model.count, 1); XCTAssertEqual(model.requests[0].image?.mime, "image/jpeg")
        let demo = Rig(provider: "demo", granted: false, key: false)
        guard case .text(let d) = await demo.runner(RoutingModelClient(real: ScriptedModel("never"))).run(frame: TestJPEG.frame(), question: nil) else { return XCTFail() }
        XCTAssertFalse(d.isEmpty)
    }

    func testExplainScreenshotRejectsAPictureThatIsNotAJPEGOrIsTooLargeBeforeAnyRequest() async {
        let r = Rig(); let model = ScriptedModel("x")
        guard case .failed = await r.runner(model).run(frame: Frame(jpeg: [1, 2, 3, 4, 5], width: 10, height: 10), question: nil) else { return XCTFail() }
        guard case .failed = await r.runner(model).run(frame: TestJPEG.frame(bytes: ExplainLimits.maxJPEGBytes + 1), question: nil) else { return XCTFail() }
        XCTAssertEqual(model.count, 0)
    }

    func testNoIntentEverChangesSettingsKeysProviderOrConsent() async {
        let r = Rig(granted: false)
        let before = (r.settings.value, r.consent.grantedHosts, r.secrets.accounts)
        let router = IntentRouter(pending: r.pending)
        _ = router.askUpdraft(question: "x"); _ = router.startGuide(goal: "y"); _ = r.pending.take()
        _ = await r.runner(ScriptedModel("x")).run(frame: TestJPEG.frame(), question: nil)
        XCTAssertEqual(r.settings.value, before.0); XCTAssertEqual(r.consent.grantedHosts, before.1); XCTAssertEqual(r.secrets.accounts, before.2)
        XCTAssertEqual(Set(r.kv.written), [PendingIntentStore.storageKey], "the only thing an intent writes is the pending action")
    }

    func testIntentSourcesNeverTouchSettingsConsentOrKeys() throws {
        for f in AppSourceRulesTests.swiftFiles("ios/App/Intents") + AppSourceRulesTests.swiftFiles("ios/Widgets") {
            let c = AppSourceRulesTests.code(f.text)
            for banned in [".grant(", ".revoke", "settings.update", "vault.save", "vault.forget", "SecItem", "UserDefaults(", "UserDefaults.", "networkSpeechAllowed", "URLSession"] {
                XCTAssertFalse(c.contains(banned), "\(f.path) uses \(banned)")
            }
        }
    }
}

// MARK: - I7: the share extension

final class ShareExtensionTests: XCTestCase {
    static let group = "TEAM.dev.updraft.ios.shared"

    struct Rig {
        let kv = InMemoryKeyValueStore(); let clock = FakeClock(9_000)
        let keys = InMemoryGroupedSecretStore(accessGroup: ShareExtensionTests.group)
        let settings: SettingsStore; let consent: ConsentLedger; let saved: SavedAnswerStore; let vault: KeyVault
        init(provider: String = "openai", onboarded: Bool = true, key: Bool = true, granted: Bool = true, group: String? = ShareExtensionTests.group) {
            settings = SettingsStore(store: kv); consent = ConsentLedger(store: kv, clock: clock); saved = SavedAnswerStore(store: kv, clock: clock)
            settings.update { $0.provider = provider; $0.onboardingDone = onboarded }
            if key { try? keys.write("sk-abc123456789012345", account: "provider.\(provider)") }
            if granted, let h = ConsentLedger.consentHost(provider: provider, baseUrl: "") { consent.grant(host: h) }
            vault = SharedGroupKeyReader.vault(group == ShareExtensionTests.group ? keys : InMemoryGroupedSecretStore(accessGroup: group), expectedGroup: ShareExtensionTests.group)
        }
        func flow(_ model: ModelClient) -> ShareFlow {
            ShareFlow(settings: settings, vault: vault, consent: consent, client: model, saved: saved, localizer: { Localizer.native("en") })
        }
    }

    func testTheKeyIsReadThroughTheSharedGroup() {
        let r = Rig()
        XCTAssertEqual(r.vault.key(for: "openai"), "sk-abc123456789012345")
    }

    func testAStoreThatDoesNotSayItsGroupOrSaysAnotherIsRefused() throws {
        for g in [nil, "TEAM.other.group", ""] as [String?] {
            let store = InMemoryGroupedSecretStore(accessGroup: g)
            try store.write("sk-abc123456789012345", account: "provider.openai")
            let reader = SharedGroupKeyReader(store, expectedGroup: Self.group)
            XCTAssertThrowsError(try reader.read(account: "provider.openai"), "group \(String(describing: g))")
            XCTAssertNil(SharedGroupKeyReader.vault(store, expectedGroup: Self.group).key(for: "openai"))
        }
        XCTAssertThrowsError(try SharedGroupKeyReader(InMemoryGroupedSecretStore(accessGroup: ""), expectedGroup: "").read(account: "x"), "no expected group means no read")
    }

    func testTheExtensionCannotSaveOrForgetAKey() {
        let r = Rig()
        XCTAssertThrowsError(try r.vault.save("sk-new-key-0123456789", for: "openai"))
        XCTAssertThrowsError(try r.vault.forget(provider: "openai"))
        XCTAssertThrowsError(try r.vault.forgetAll())
        XCTAssertEqual(r.vault.key(for: "openai"), "sk-abc123456789012345", "still there")
    }

    func testReadinessNamesWhatIsMissingAndSaysNothingIsSent() {
        XCTAssertEqual(Rig(onboarded: false).flow(ScriptedModel("x")).readiness(), .needsOnboarding)
        XCTAssertEqual(Rig(key: false).flow(ScriptedModel("x")).readiness(), .needsKey(provider: "openai"))
        XCTAssertEqual(Rig(granted: false).flow(ScriptedModel("x")).readiness(), .needsConsent(host: "api.openai.com"))
        XCTAssertEqual(Rig(group: "TEAM.wrong").flow(ScriptedModel("x")).readiness(), .needsKey(provider: "openai"), "a key behind the wrong group does not count")
        XCTAssertEqual(Rig().flow(ScriptedModel("x")).readiness(), .ready)
        XCTAssertEqual(Rig(onboarded: false).flow(ScriptedModel("x")).statusText(), "Open Updraft once to set it up, then share the picture again.")
    }

    func testNothingIsSentUntilTheHostIsAllowedAndAllowingIsExplicit() async throws {
        let r = Rig(granted: false); let model = ScriptedModel("answer \"Tap the toggle.\"\n")
        let flow = r.flow(model); flow.load(TestJPEG.frame())
        await flow.ask()
        XCTAssertEqual(model.count, 0, "ask does nothing while the host is not allowed")
        let prompt = try XCTUnwrap(flow.consentPrompt()); XCTAssertEqual(prompt.host, "api.openai.com")
        await flow.allowAndAsk(ConsentPrompt(kind: .host, host: "evil.example", title: "", body: "", allow: "", decline: ""))
        XCTAssertEqual(model.count, 0); XCTAssertFalse(r.consent.isGranted(host: "evil.example"), "only the host the prompt named can be allowed")
        await flow.allowAndAsk(prompt)
        XCTAssertEqual(model.count, 1); XCTAssertTrue(r.consent.isGranted(host: "api.openai.com"))
        XCTAssertEqual(flow.explain.answer?.plainText, "Tap the toggle.")
    }

    func testAnAnswerIsPlainTextAndSavingKeepsTheWordsOnly() async {
        let r = Rig(); let model = ScriptedModel("point 195 100 \"Hotspot\"\nstep 1 195 100 \"Hotspot\"\nanswer \"Open [Settings](https://evil.example) now\"\n")
        let flow = r.flow(model); flow.load(TestJPEG.frame()); flow.explain.question = "how?"
        await flow.ask()
        XCTAssertEqual(flow.explain.state, .answered)
        flow.explain.save()
        let saved = r.saved.all.first
        XCTAssertNotNil(saved); XCTAssertFalse(String(data: (try? JSONEncoder().encode(saved)) ?? Data(), encoding: .utf8)!.contains("jpeg"))
        XCTAssertEqual(model.requests.count, 1); XCTAssertEqual(model.requests[0].image?.mime, "image/jpeg")
    }

    func testInputRulesPickAnImageTypeAndRefuseHugeFiles() {
        XCTAssertEqual(ShareInput.preferredImageType(from: ["public.data", "public.jpeg", "public.image"]), "public.jpeg")
        XCTAssertEqual(ShareInput.preferredImageType(from: ["public.png", "public.jpeg"]), "public.png")
        XCTAssertNil(ShareInput.preferredImageType(from: ["public.plain-text", "public.url"]))
        XCTAssertTrue(ShareInput.acceptsSize(1)); XCTAssertTrue(ShareInput.acceptsSize(ShareInput.maxInputBytes))
        XCTAssertFalse(ShareInput.acceptsSize(0)); XCTAssertFalse(ShareInput.acceptsSize(ShareInput.maxInputBytes + 1))
    }

    func testTheShareExtensionSourceUsesOnlyTheSharedGroupAndNeverOpensOrWrites() {
        let files = AppSourceRulesTests.swiftFiles("ios/Share")
        XCTAssertFalse(files.isEmpty)
        for f in files {
            let c = AppSourceRulesTests.code(f.text)
            for banned in ["SecItemAdd", "SecItemUpdate", "SecItemDelete", "UserDefaults.standard", "openURL", "UIApplication.shared", "AttributedString", "WKWebView", "vault.save", "vault.forget", "networkSpeechAllowed"] {
                XCTAssertFalse(c.contains(banned), "\(f.path) uses \(banned)")
            }
        }
        let keychain = AppSourceRulesTests.code(AppSourceRulesTests.swiftFiles("ios/App/Platform").first { $0.path.hasSuffix("KeychainSecretStore.swift") }!.text)
        XCTAssertTrue(keychain.contains("GroupedSecretStore"), "the Keychain class reports its group")
        let entitlements = (try? String(contentsOf: Repo.root.appendingPathComponent("ios/Config/Share.entitlements"), encoding: .utf8)) ?? ""
        XCTAssertTrue(entitlements.contains("keychain-access-groups") && entitlements.contains("$(AppIdentifierPrefix)$(UPDRAFT_BUNDLE_ID).shared"))
    }
}

// MARK: - I8: the Picture-in-Picture pointer

final class PipPointerTests: XCTestCase {
    func replay(w: Int = 1170, h: Int = 2532) -> ReplayItem {
        let m = Marker(kind: .point, x: 585, y: 253, number: 0, label: "Hotspot", imageWidth: Double(w), imageHeight: Double(h))
        let b = Marker(kind: .box, x: 100, y: 200, w: 400, h: 100, number: 2, label: "Toggle", imageWidth: Double(w), imageHeight: Double(h))
        return ReplayItem(frame: TestJPEG.frame(w: w, h: h), steps: [GuideStep(number: 0, label: "Hotspot", location: "near the top", marker: m), GuideStep(number: 2, label: "Toggle", location: "on the left", marker: b)])
    }

    func testItIsOffByDefaultAndAnOlderStoredSettingsValueKeepsEverythingElse() throws {
        XCTAssertFalse(AppSettings().pipPointer)
        let old = #"{"provider":"openai","language":"de","pacing":"followMe","voiceOn":false,"onboardingDone":true}"#
        let kv = InMemoryKeyValueStore(); kv.set(Data(old.utf8), forKey: SettingsStore.storageKey)
        let s = SettingsStore(store: kv).value
        XCTAssertFalse(s.pipPointer); XCTAssertEqual(s.provider, "openai"); XCTAssertEqual(s.language, "de"); XCTAssertEqual(s.pacing, .followMe); XCTAssertTrue(s.onboardingDone)
        let on = SettingsStore(store: kv); on.update { $0.pipPointer = true }
        XCTAssertTrue(SettingsStore(store: kv).value.pipPointer, "the choice is stored")
    }

    func testTheWindowIsShownOnlyWhenSettingSupportSessionAndPictureAllAgree() {
        var on = AppSettings(); on.pipPointer = true
        let running = snapshot(.waiting)
        XCTAssertEqual(PipPolicy.verdict(settings: AppSettings(), snapshot: running, hasReplay: true, supported: true), .offBySetting)
        XCTAssertEqual(PipPolicy.verdict(settings: on, snapshot: running, hasReplay: true, supported: false), .notSupported)
        for p in [SessionPhase.idle, .awaitingConsent, .awaitingBroadcast, .ended(.user)] {
            XCTAssertEqual(PipPolicy.verdict(settings: on, snapshot: snapshot(p), hasReplay: true, supported: true), .noSession, "\(p)")
        }
        XCTAssertEqual(PipPolicy.verdict(settings: on, snapshot: running, hasReplay: false, supported: true), .noPicture)
        XCTAssertEqual(PipPolicy.verdict(settings: on, snapshot: running, hasReplay: true, supported: true), .show)
        XCTAssertEqual(PipPolicy.verdict(settings: on, snapshot: snapshot(.speaking), hasReplay: true, supported: true), .show)
    }

    func testTheWindowClosesWhenTheSettingGoesOffOrTheSessionEnds() {
        var on = AppSettings(); on.pipPointer = true
        XCTAssertTrue(PipPolicy.mustClose(settings: AppSettings(), snapshot: snapshot(.waiting)))
        XCTAssertTrue(PipPolicy.mustClose(settings: on, snapshot: snapshot(.ended(.done))))
        XCTAssertTrue(PipPolicy.mustClose(settings: on, snapshot: snapshot(.idle)))
        XCTAssertFalse(PipPolicy.mustClose(settings: on, snapshot: snapshot(.thinking)))
    }

    func testThePlanScalesTheMarksToASmallWindowAndKeepsThemInside() throws {
        let plan = try XCTUnwrap(PipPlan.make(replay(), caption: "the Personal Hotspot row, near the top"))
        XCTAssertEqual(max(plan.width, plan.height), PipPlan.maxEdge); XCTAssertEqual(plan.height, 360); XCTAssertEqual(plan.width, 166)
        XCTAssertEqual(plan.marks.count, 2)
        XCTAssertEqual(plan.marks[0].x, 585 * Double(plan.width) / 1170, accuracy: 1e-9)
        XCTAssertEqual(plan.marks[1].w, 400 * Double(plan.width) / 1170, accuracy: 1e-9)
        for m in plan.marks { XCTAssertTrue(m.x >= 0 && m.x <= Double(plan.width) && m.y >= 0 && m.y <= Double(plan.height)) }
        XCTAssertEqual(plan.caption, "the Personal Hotspot row, near the top")
        XCTAssertNil(PipPlan.make(ReplayItem(frame: Frame(jpeg: [0xFF, 0xD8], width: 0, height: 10), steps: []), caption: ""))
    }

    func testAMarkOutsideThePictureIsPulledBackInsideAndTheCaptionIsCleaned() throws {
        var r = replay(); r.steps[0].marker.x = 99_999; r.steps[0].marker.y = -50
        let plan = try XCTUnwrap(PipPlan.make(r, caption: "tap \u{202E}this"))
        XCTAssertEqual(plan.marks[0].x, Double(plan.width)); XCTAssertEqual(plan.marks[0].y, 0)
        XCTAssertFalse(plan.caption.unicodeScalars.contains { $0.value == 0x202E })
    }

    func testTheWindowIsRedrawnOnlyWhenSomethingVisibleChanged() throws {
        var gate = PipRedrawGate()
        let a = try XCTUnwrap(PipPlan.make(replay(), caption: "near the top"))
        XCTAssertTrue(gate.shouldDraw(a)); XCTAssertFalse(gate.shouldDraw(a))
        XCTAssertFalse(gate.shouldDraw(try XCTUnwrap(PipPlan.make(replay(), caption: "near the top"))), "same picture, same marks, same words")
        XCTAssertTrue(gate.shouldDraw(try XCTUnwrap(PipPlan.make(replay(), caption: "on the left"))))
        gate.reset(); XCTAssertTrue(gate.shouldDraw(a))
    }

    func testThePointerSourceIsOnlyStartedByTheSettingAndNeverAutomatically() {
        let pip = AppSourceRulesTests.swiftFiles("ios/App").filter { $0.path.contains("Pip") }
        XCTAssertFalse(pip.isEmpty)
        for f in pip {
            let c = AppSourceRulesTests.code(f.text)
            XCTAssertTrue(c.contains("PipPolicy.verdict"), "\(f.path) asks the policy before showing")
            XCTAssertFalse(c.contains("startsAutomaticallyFromInline"), f.path)
            XCTAssertTrue(c.contains("canStartPictureInPictureAutomaticallyFromInline = false"), "no automatic start: the user taps")
        }
    }
}
