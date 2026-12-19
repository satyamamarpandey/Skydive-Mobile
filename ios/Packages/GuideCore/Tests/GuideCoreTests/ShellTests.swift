import XCTest
@testable import GuideCore

// Phase I2: the app shell's logic (native strings, settings, keys, consent, view models, explain, saved answers).
final class NativeStringsTests: XCTestCase {
    func testEveryLanguageDefinesEveryOverrideKey() {
        XCTAssertEqual(Set(NativeOverrides.byLanguage.keys), Set(I18n.supported))
        for tag in I18n.supported {
            XCTAssertEqual(Set(NativeOverrides.byLanguage[tag]!.keys), Set(NativeOverrides.keys), tag)
        }
    }

    func testNoOverrideIsDroppedByValidation() {
        for tag in I18n.supported { XCTAssertEqual(Localizer.native(tag).dropped.filter { NativeOverrides.keys.contains($0) }, [], tag) }
    }

    func testEnglishOverridesSayNothingAboutABrowserOrAWebPage() {
        let l = Localizer.native("en")
        for k in NativeOverrides.keys {
            let t = l.t(k, ["host": "h", "lang": "l"]).lowercased()
            XCTAssertFalse(t.contains("browser") || t.contains("web app") || t.contains("this page") || t.contains("chrome"), "\(k): \(t)")
        }
    }

    func testEveryLanguageReplacesThePWAText() {
        for tag in I18n.supported where tag != "en" {
            let pwa = I18n.loadLocale(tag), native = Localizer.native(tag)
            for k in NativeOverrides.keys { XCTAssertNotEqual(native.t(k, ["host": "h", "lang": "l"]), pwa.t(k, ["host": "h", "lang": "l"]), "\(tag) \(k)") }
        }
    }

    func testHostPlaceholderSurvivesInEveryLanguage() {
        for tag in I18n.supported {
            let t = Localizer.native(tag).t("egress.remote", ["host": "api.example.com"])
            XCTAssertEqual(t.components(separatedBy: "api.example.com").count - 1, 2, tag)
            XCTAssertFalse(t.contains("{host}"), tag)
        }
    }

    func testNewIosKeysFallBackToEnglishInOtherLanguages() {
        XCTAssertEqual(Localizer.native("ja").t("ios.session.stop"), NativeStrings.added["ios.session.stop"])
        XCTAssertEqual(Localizer.native("xx").tag, "en")
    }

    func testPwaGoldenCatalogIsUntouched() {
        XCTAssertTrue(I18n.english["egress.remote"].map { if case .text(let s) = $0 { return s.contains("browser") } else { return false } } ?? false)
    }

    func testLocationPhraseStringsComeFromTheCatalog() {
        let p = LocationPhrase.phrase(x: 200, y: 20, width: 400, height: 800, label: "Wi-Fi", strings: LocationPhrase.Strings(Localizer.native("en")))
        XCTAssertEqual(p, "Wi-Fi, near the top")
    }
}

final class SettingsKeysConsentTests: XCTestCase {
    func testSettingsAreSanitisedOnEveryLoad() {
        let env = Env()
        let raw = #"{"provider":"nano","language":"xx","speechLang":"zz","model":"  m  ","baseUrl":"","pacing":"followMe","voiceOn":false,"onboardingDone":true,"networkSpeechAllowed":false}"#
        env.kv.set(Data(raw.utf8), forKey: SettingsStore.storageKey)
        let s = env.settings.value
        XCTAssertEqual(s.provider, "demo"); XCTAssertEqual(s.language, ""); XCTAssertEqual(s.speechLang, ""); XCTAssertEqual(s.model, "m")
        XCTAssertEqual(s.pacing, .followMe); XCTAssertFalse(s.voiceOn)
    }

    func testCorruptSettingsGiveDefaultsAndAddressesAreChecked() {
        let env = Env()
        env.kv.set(Data("not json".utf8), forKey: SettingsStore.storageKey)
        XCTAssertEqual(env.settings.value, AppSettings())
        let st = env.settings
        st.update { $0.provider = "ollama"; $0.baseUrl = "https://evil.example/v1" }
        XCTAssertEqual(st.value.baseUrl, "")
        st.update { $0.baseUrl = "http://localhost:11434/v1" }
        XCTAssertEqual(st.value.baseUrl, "http://localhost:11434/v1")
        XCTAssertEqual(SettingsStore(store: env.kv).value.baseUrl, "http://localhost:11434/v1")
    }

    func testKeyNormalisation() throws {
        XCTAssertEqual(try KeyVault.normalize("  sk-abc123456789012345 \n"), "sk-abc123456789012345")
        XCTAssertThrowsError(try KeyVault.normalize("   "))
        XCTAssertThrowsError(try KeyVault.normalize("sk-abc def"))
        XCTAssertThrowsError(try KeyVault.normalize("sk-abc\ndef"))
        XCTAssertThrowsError(try KeyVault.normalize(String(repeating: "a", count: 513)))
    }

    func testKeyVaultRoundTripAndForget() throws {
        let env = Env(); let v = KeyVault(store: env.secrets)
        try v.save("sk-abc123456789012345", for: "openai")
        XCTAssertEqual(v.key(for: "openai"), "sk-abc123456789012345")
        XCTAssertFalse(v.hasKey(for: "anthropic"))
        XCTAssertEqual(env.secrets.accounts, ["provider.openai"])
        try v.forgetAll()
        XCTAssertEqual(env.secrets.accounts, [])
    }

    func testKeychainFailureNeverCarriesTheKey() {
        let env = Env(); let v = KeyVault(store: env.secrets)
        env.secrets.failure = SecretStoreError("errSecInteractionNotAllowed sk-abc123456789012345")
        XCTAssertThrowsError(try v.save("sk-abc123456789012345", for: "openai")) { XCTAssertFalse("\($0)".contains("sk-abc123456789012345")) }
    }

    /// Security review: on an iPhone "localhost" is whichever app listens on that port, so a local server is named and allowed like
    /// any other host (and asked again when the port changes). Only the demo, which sends nothing, needs no consent.
    func testOnlyTheDemoNeedsNoConsentAndALocalServerIsNamedWithItsPort() {
        XCTAssertNil(ConsentLedger.consentHost(provider: "demo", baseUrl: ""))
        XCTAssertEqual(ConsentLedger.consentHost(provider: "ollama", baseUrl: "http://localhost:11434/v1"), "localhost:11434")
        XCTAssertEqual(ConsentLedger.consentHost(provider: "custom", baseUrl: ""), "localhost:1234")
        XCTAssertEqual(ConsentLedger.consentHost(provider: "openai", baseUrl: ""), "api.openai.com")
        XCTAssertEqual(ConsentLedger.consentHost(provider: "gemini", baseUrl: ""), "generativelanguage.googleapis.com")
    }

    func testConsentIsPerHostAndPersists() {
        let env = Env(); let c = ConsentLedger(store: env.kv, clock: env.clock)
        XCTAssertFalse(c.mayContact(provider: "openai", baseUrl: ""))
        c.grant(host: "api.openai.com")
        XCTAssertTrue(c.mayContact(provider: "openai", baseUrl: ""))
        XCTAssertFalse(c.mayContact(provider: "anthropic", baseUrl: ""))
        XCTAssertTrue(ConsentLedger(store: env.kv).isGranted(host: "API.OPENAI.COM"))
        c.revoke(host: "api.openai.com")
        XCTAssertFalse(ConsentLedger(store: env.kv).isGranted(host: "api.openai.com"))
        XCTAssertTrue(c.mayContact(provider: "demo", baseUrl: ""))
    }

    func testAnOlderConsentVersionNoLongerCounts() {
        let env = Env()
        let old = [ConsentRecord(host: "api.openai.com", version: 0, grantedAtMs: 1)]
        env.kv.set(try? JSONEncoder().encode(old), forKey: ConsentLedger.storageKey)
        XCTAssertFalse(ConsentLedger(store: env.kv).isGranted(host: "api.openai.com"))
    }

    func testConsentPromptNamesTheHostAndIsNilOnceGranted() {
        let env = Env(); let c = ConsentLedger(store: env.kv)
        let p = ConsentPrompt.make(provider: "anthropic", baseUrl: "", ledger: c, Localizer.native("en"))
        XCTAssertEqual(p?.host, "api.anthropic.com")
        XCTAssertTrue(p?.title.contains("api.anthropic.com") == true)
        XCTAssertTrue(p?.body.contains("api.anthropic.com") == true)
        c.grant(host: "api.anthropic.com")
        XCTAssertNil(ConsentPrompt.make(provider: "anthropic", baseUrl: "", ledger: c, Localizer.native("en")))
        XCTAssertNil(ConsentPrompt.make(provider: "demo", baseUrl: "", ledger: c, Localizer.native("en")))
    }

    func testBroadcastConsentSaysEverythingIsVisible() {
        let p = ConsentPrompt.broadcast(host: "api.openai.com", Localizer.native("en"))
        XCTAssertTrue(p.body.contains("everything on your screen"))
        XCTAssertTrue(p.body.contains("api.openai.com"))
        XCTAssertTrue(p.body.contains("Focus"))
    }
}

final class ShellViewModelTests: XCTestCase {
    func testOnboardingNeedsAUsableProviderBeforeLeavingTheProviderStep() {
        let env = Env(); let st = env.settings; let v = KeyVault(store: env.secrets)
        let m = OnboardingModel(settings: st, vault: v)
        m.next(); m.next(); XCTAssertEqual(m.step, .provider)
        st.update { $0.provider = "openai" }
        XCTAssertFalse(m.canContinue); m.next(); XCTAssertEqual(m.step, .provider)
        try? v.save("sk-abc123456789012345", for: "openai")
        XCTAssertTrue(m.canContinue); m.next(); XCTAssertEqual(m.step, .ready)
        m.back(); XCTAssertEqual(m.step, .provider)
    }

    func testOnboardingFinishOnlyFromTheLastStep() {
        let env = Env(); let st = env.settings
        let m = OnboardingModel(settings: st, vault: KeyVault(store: env.secrets))
        m.finish(); XCTAssertFalse(st.value.onboardingDone)
        for _ in 0..<3 { m.next() }
        m.finish(); XCTAssertTrue(st.value.onboardingDone); XCTAssertTrue(m.finished)
    }

    func testProviderModelKeyFlowClearsTheDraftAndNeverShowsTheKey() {
        let env = Env(); let m = ProviderSettingsModel(settings: env.settings, vault: KeyVault(store: env.secrets))
        m.select("openai"); XCTAssertNil(m.config()); XCTAssertTrue(m.needsKey)
        m.keyDraft = "   "; m.saveKey(); XCTAssertEqual(m.notice, .keyEmpty); XCTAssertEqual(m.keyDraft, "")
        m.keyDraft = "sk-abc123456789012345"; m.saveKey()
        XCTAssertEqual(m.notice, .keySaved); XCTAssertEqual(m.keyDraft, ""); XCTAssertTrue(m.keySaved)
        XCTAssertEqual(m.config()?.key, "sk-abc123456789012345")
        XCTAssertFalse(m.noticeText(Localizer.native("en")).contains("sk-abc"))
        m.forgetKey(); XCTAssertFalse(m.keySaved); XCTAssertNil(m.config())
    }

    func testProviderModelRefusesUnofferedProvidersAndOffAddressServers() {
        let env = Env(); let m = ProviderSettingsModel(settings: env.settings, vault: KeyVault(store: env.secrets))
        m.select("nano"); XCTAssertEqual(m.current.provider, "demo")
        m.select("custom"); XCTAssertTrue(m.takesAddress)
        m.setBaseUrl("https://evil.example"); XCTAssertEqual(m.notice, .baseUrlInvalid); XCTAssertEqual(m.current.baseUrl, "")
        m.setBaseUrl("http://127.0.0.1:1234/v1"); XCTAssertEqual(m.notice, .none); XCTAssertEqual(m.config()?.baseUrl, "http://127.0.0.1:1234/v1")
    }

    func testLanguageModelPicksFromTheDeviceAndKnowsRightToLeft() {
        let env = Env(); let lm = LanguageModel(settings: env.settings, deviceLanguages: ["ar-EG", "en-US"])
        XCTAssertEqual(lm.effectiveTag, "ar"); XCTAssertTrue(lm.isRightToLeft)
        lm.select("ur"); XCTAssertTrue(lm.isRightToLeft); XCTAssertEqual(lm.localizer.tag, "ur")
        lm.select("zz"); XCTAssertEqual(lm.selection, "ur")
        lm.select("de"); XCTAssertFalse(lm.isRightToLeft)
        lm.select(""); XCTAssertEqual(lm.effectiveTag, "ar")
        XCTAssertEqual(lm.choices.count, 14)
    }
}

final class ReplyAndExplainTests: XCTestCase {
    let guideReply = """
    say "Open Settings, then tap Personal Hotspot."
    point 195 100 "Personal Hotspot"
    step 2 195 600 "Toggle"
    answer "1. Open Settings\\n2. Tap Personal Hotspot"
    done "ok"

    """

    func testReplyBecomesWordsAndPlaces() {
        let a = GuideReply.read(guideReply, width: 390, height: 844)
        XCTAssertEqual(a.spoken, ["Open Settings, then tap Personal Hotspot."])
        XCTAssertEqual(a.steps.count, 2)
        XCTAssertEqual(a.steps[0].location, "Personal Hotspot, near the top")
        XCTAssertEqual(a.steps[1].number, 2)
        XCTAssertTrue(a.written.contains("2. Tap Personal Hotspot"))
        XCTAssertTrue(a.finished)
    }

    func testActingVerbsAreRefusedAndNeverBecomeText() {
        let a = GuideReply.read("tap 10 10\ntype \"hunter2\"\nopen \"Wallet\"\nsay \"hi\"\n", width: 390, height: 844)
        XCTAssertEqual(a.refusedLines, 3)
        XCTAssertEqual(a.spoken, ["hi"])
        XCTAssertFalse(a.plainText.contains("hunter2") || a.plainText.contains("Wallet"))
    }

    func testModelTextStaysLiteralAndHiddenCharactersAreShown() {
        let a = GuideReply.read("say \"[tap here](https://evil.example) **bold** \\u202Edcba\"\n", width: 390, height: 844)
        // literal brackets, never a link; and the address itself is not spoken (security review: LinkGuard)
        XCTAssertTrue(a.spoken[0].contains("[tap here](a web address)"), a.spoken[0])
        XCTAssertFalse(a.spoken[0].contains("evil.example"))
        XCTAssertTrue(a.spoken[0].contains("**bold**"))
        XCTAssertFalse(a.spoken[0].unicodeScalars.contains { $0.value == 0x202E })
    }

    func testOutOfScreenPointIsMalformedNotAMark() {
        let a = GuideReply.read("point 900 900 \"x\"\nsay \"ok\"\n", width: 390, height: 844)
        XCTAssertEqual(a.malformedLines, 1); XCTAssertTrue(a.steps.isEmpty)
    }

    func testProseOnlyReplyIsKeptAsTheAnswer() {
        let a = GuideReply.read("Just open Settings and look for Personal Hotspot.", width: 390, height: 844)
        XCTAssertEqual(a.written, "Just open Settings and look for Personal Hotspot.")
    }

    @MainActor func makeExplain(_ env: Env, client: ModelClient, provider: String = "demo", key: String? = nil) -> ExplainModel {
        env.settings.update { $0.provider = provider }
        if let key { try? KeyVault(store: env.secrets).save(key, for: provider) }
        return ExplainModel(settings: SettingsStore(store: env.kv), vault: KeyVault(store: env.secrets), consent: ConsentLedger(store: env.kv, clock: env.clock),
                            client: RoutingModelClient(real: client), saved: SavedAnswerStore(store: env.kv, clock: env.clock), localizer: { Localizer.native("en") })
    }

    @MainActor func testExplainWithTheDemoNeedsNoKeyOrConsentAndPointsInsideTheScreen() async {
        let env = Env(); let m = makeExplain(env, client: ScriptedModel(""))
        m.setImage(TestJPEG.frame()); XCTAssertEqual(m.state, .ready)
        await m.ask()
        XCTAssertEqual(m.state, .answered)
        XCTAssertGreaterThanOrEqual(m.answer?.steps.count ?? 0, 2)
        for s in m.answer?.steps ?? [] { let u = s.marker.anchorUnit; XCTAssertTrue((0...1).contains(u.x) && (0...1).contains(u.y)) }
    }

    @MainActor func testExplainAsksForAKeyThenForConsentThenSends() async {
        let env = Env(); let model = ScriptedModel(guideReply)
        let m = makeExplain(env, client: model, provider: "openai")
        m.setImage(TestJPEG.frame()); await m.ask()
        XCTAssertEqual(m.state, .needsKey(provider: "openai")); XCTAssertEqual(model.count, 0)
        try? KeyVault(store: env.secrets).save("sk-abc123456789012345", for: "openai")
        await m.ask()
        XCTAssertEqual(m.state, .needsConsent(host: "api.openai.com")); XCTAssertEqual(model.count, 0)
        XCTAssertTrue(m.statusText().contains("api.openai.com"))
        await m.allowHostAndAsk("api.openai.com")
        XCTAssertEqual(m.state, .answered); XCTAssertEqual(model.count, 1)
        XCTAssertNotNil(model.requests[0].image)
        XCTAssertTrue(model.requests[0].messages[0].content.contains("What should I do on this screen?"))
    }

    @MainActor func testExplainFailureIsRedactedAndRecoverable() async {
        let env = Env(); let key = "sk-abc123456789012345"
        let m = makeExplain(env, client: ScriptedModel([.failure(ModelFailure("api.openai.com answered 401: bad key \(key)"))]), provider: "openai", key: key)
        ConsentLedger(store: env.kv).grant(host: "api.openai.com")
        let m2 = makeExplain(env, client: ScriptedModel([.failure(ModelFailure("api.openai.com answered 401: bad key \(key)"))]), provider: "openai", key: key)
        m2.setImage(TestJPEG.frame()); await m2.ask()
        guard case .failed(.model(let msg)) = m2.state else { return XCTFail("\(m2.state)") }
        XCTAssertFalse(msg.contains(key)); XCTAssertFalse(m2.statusText().contains(key))
        _ = m
    }

    @MainActor func testExplainRejectsNonJpegAndHugePictures() {
        let env = Env(); let m = makeExplain(env, client: ScriptedModel(""))
        m.setImage(Frame(jpeg: [1, 2, 3, 4], width: 10, height: 10)); XCTAssertEqual(m.state, .failed(.notImage))
        m.setImage(TestJPEG.frame(bytes: ExplainLimits.maxJPEGBytes + 1)); XCTAssertEqual(m.state, .failed(.tooBig))
        XCTAssertNil(m.image)
        m.setImage(nil); XCTAssertEqual(m.state, .idle)
    }

    @MainActor func testExplainEmptyReplyIsAFailureNotABlankScreen() async {
        let env = Env(); ConsentLedger(store: env.kv).grant(host: "api.openai.com")
        let m = makeExplain(env, client: ScriptedModel("   \n"), provider: "openai", key: "sk-abc123456789012345")
        m.setImage(TestJPEG.frame()); await m.ask()
        XCTAssertEqual(m.state, .failed(.noAnswer))
    }

    @MainActor func testSavingKeepsWordsNotPictures() async {
        let env = Env(); let m = makeExplain(env, client: ScriptedModel(""))
        m.question = "hotspot"; m.setImage(TestJPEG.frame()); await m.ask(); m.save(); m.save()
        let store = SavedAnswerStore(store: env.kv)
        XCTAssertEqual(store.all.count, 1)
        XCTAssertEqual(store.all[0].question, "hotspot")
        let raw = String(decoding: env.kv.data(forKey: SavedAnswerStore.storageKey) ?? Data(), as: UTF8.self)
        XCTAssertFalse(raw.contains("jpeg") || raw.contains("base64"))
    }

    func testSavedAnswersAreCappedNewestFirstAndDeletable() {
        let env = Env(); let s = SavedAnswerStore(store: env.kv, clock: env.clock)
        var a = GuideAnswer(); a.written = "text"
        for i in 0..<55 { env.clock.advance(1); s.add(question: "q\(i)", answer: a) }
        XCTAssertEqual(s.all.count, SavedAnswerStore.maxCount); XCTAssertEqual(s.all[0].question, "q54")
        let id = s.all[3].id; s.delete(id: id); XCTAssertEqual(s.all.count, 49)
        XCTAssertNil(s.add(question: "x", answer: GuideAnswer()))
        s.deleteAll(); XCTAssertNil(env.kv.data(forKey: SavedAnswerStore.storageKey))
    }

    func testProviderClientStreamsOpenAIAndRetriesWithoutHintsOnce() async throws {
        let sse = "data: {\"choices\":[{\"delta\":{\"content\":\"say \\\"hi\\\"\\n\"}}]}\n\ndata: [DONE]\n\n"
        let t = FakeTransport([.status(400, "{\"error\":{\"message\":\"unknown field\"}}"), .body(Array(sse.utf8))])
        let c = ProviderModelClient(transport: t)
        var out = ""
        for try await piece in c.stream(ProviderConfig(provider: "openai", model: "gpt-5-mini", key: "sk-abc123456789012345"), ModelRequest(system: "s", messages: [ChatMessage(role: "user", content: "hi")])) { out += piece }
        XCTAssertEqual(out, "say \"hi\"\n")
        XCTAssertEqual(t.requests.count, 2)
        XCTAssertNotEqual(t.requests[0].body, t.requests[0].bodyWithoutHints)
        XCTAssertEqual(t.requests[1].body, t.requests[0].bodyWithoutHints)
    }

    func testProviderClientErrorNamesHostAndHidesTheKey() async {
        let key = "sk-abc123456789012345"
        let t = FakeTransport([.status(401, "{\"error\":{\"message\":\"bad key \(key)\"}}")])
        do {
            for try await _ in ProviderModelClient(transport: t).stream(ProviderConfig(provider: "openai", key: key), ModelRequest(system: "s", messages: [ChatMessage(role: "user", content: "hi")])) {}
            XCTFail("should throw")
        } catch {
            let m = "\(error)"
            XCTAssertTrue(m.contains("api.openai.com") && m.contains("401")); XCTAssertFalse(m.contains(key))
        }
    }
}
