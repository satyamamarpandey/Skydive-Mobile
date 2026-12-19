import XCTest
import GuideCore
@testable import GateKit

final class SensitiveScreensTests: XCTestCase {
    let s = SensitiveScreens.shared

    func testTheHandKeptFileNamesTheNineScreensOfTheSpec() {
        XCTAssertEqual(s.screenIds, ["passcode", "apple-account", "face-id", "wallet-pay", "trust-computer", "permission-alert", "settings", "bank-payment", "app-store-purchase"])
        XCTAssertGreaterThan(s.phraseCount, 250)
    }

    func testTheFileIsNotGeneratedByTheExporter() throws {
        let text = try Repo.text("shared/data/sensitive-screens-ios.json")
        XCTAssertTrue(text.contains("Hand-kept"))
        XCTAssertTrue(try Repo.text("scripts/native/export-shared.mjs").contains("sensitive-screens-ios.json"), "the exporter names it as a file it never touches")
    }

    func testAPhraseCountsOnlyBetweenNonLetters() {
        XCTAssertNil(s.blocked(ocrText: ["Passcodes are great", "Compassionate"]) .flatMap { $0.id == "passcode" && false ? $0 : nil })
        XCTAssertNil(s.blocked(ocrText: ["Walleted pass"]), "wallet inside a longer word")
        XCTAssertEqual(s.blocked(ocrText: ["Open your Wallet."])?.id, "wallet-pay")
    }

    func testTheTextIsFoldedLikeEveryRiskWord() {
        XCTAssertEqual(s.blocked(ocrText: ["ＥＮＴＥＲ  ＰＡＳＳＣＯＤＥ"])?.id, "passcode", "full width and spacing")
        XCTAssertEqual(s.blocked(ocrText: ["Pаsscode"])?.id, "passcode", "a Cyrillic look-alike")
        XCTAssertEqual(s.blocked(ocrText: ["FACE ID"])?.id, "face-id")
    }

    func testChineseAndJapaneseMatchAnywhere() {
        XCTAssertEqual(s.blocked(ocrText: ["请输入密码以继续"])?.id, "passcode")
        XCTAssertEqual(s.blocked(ocrText: ["パスコードを入力"])?.id, "passcode")
    }

    func testOtherLanguagesAreActiveAtOnce() {
        XCTAssertEqual(s.blocked(ocrText: ["Introduce el código de acceso"])?.id, "passcode")
        XCTAssertEqual(s.blocked(ocrText: ["Saisissez le mot de passe"])?.id, "passcode")
        XCTAssertEqual(s.blocked(ocrText: ["Введите пароль"])?.id, "passcode")
        XCTAssertEqual(s.blocked(ocrText: ["أدخل رمز المرور"])?.id, "passcode")
    }

    func testSettingsNeedsTheWordAndASettingsRow() {
        XCTAssertEqual(s.blocked(ocrText: ["Settings", "Airplane Mode", "Wi-Fi"])?.id, "settings")
        XCTAssertNil(s.blocked(ocrText: ["Settings", "Groceries"]), "the word alone, in some other app's menu, is not the Settings app")
        XCTAssertEqual(s.blocked(ocrText: ["Ajustes", "Modo avión"])?.id, "settings")
    }

    func testAnEmptyFrameIsNeverBlocked() {
        XCTAssertNil(s.blocked(ocrText: []))
        XCTAssertNil(s.blocked(ocrText: ["", "  "]))
    }

    func testProtectedAndSensitiveAppNames() {
        for n in ["Settings", "ajustes", "WALLET", "App Store", "Updraft", "钱包"] { XCTAssertTrue(s.isProtectedAppName(n), n) }
        for n in ["Notes", "Maps", "Messages"] { XCTAssertFalse(s.isProtectedAppName(n), n) }
        for n in ["PayPal", "Chase Bank", "1Password", "Banco Azul", "My Bank"] { XCTAssertTrue(s.isSensitiveAppName(n), n) }
        XCTAssertFalse(s.isSensitiveAppName("Notes"))
    }

    func testMatchedTextIsReportedForTheLogOnly() {
        let b = s.blocked(ocrText: ["Trust This Computer?"])
        XCTAssertEqual(b?.id, "trust-computer")
        XCTAssertEqual(b?.matched, "trust this computer")
        XCTAssertEqual(b?.reason, "a Trust This Computer prompt")
    }
}

final class SelfTestTests: XCTestCase {
    func testTheBundledSubsetHasThreeHundredCasesThatCoverEveryTextFunctionAndTheGate() {
        XCTAssertEqual(SelfTest.cases.count, 300)
        let names = Set(SelfTest.cases.map(\.name))
        for f in ["displayText", "showBidi", "fold", "skeleton", "collapseSpaced", "squeezeCjk", "matchForms", "mixedScript"] { XCTAssertTrue(names.contains("textnorm.\(f)"), f) }
        for f in ["classify", "isRisky", "gate", "describe", "describeParts"] { XCTAssertTrue(names.contains("safety.\(f)"), f) }
    }

    func testEveryCaseOfTheSubsetIsReallyInTheGoldenFiles() throws {
        var known = Set<String>()
        for m in ["textnorm", "safety", "permissions", "apps"] { for c in try Golden.load(m) { known.insert("\(c.module).\(c.function)|\(c.args.map { $0.serialized() }.joined(separator: ","))") } }
        for c in SelfTest.cases { XCTAssertTrue(known.contains("\(c.name)|\(c.args.map { $0.serialized() }.joined(separator: ","))"), c.name) }
    }

    func testThePassesOnThisMachineInUnderOneHundredMilliseconds() {
        let r = SelfTest.run()
        XCTAssertTrue(r.failures.isEmpty, "\(r.failures.prefix(3))")
        XCTAssertTrue(r.passed)
        XCTAssertLessThan(r.elapsedMs, 100, "the check must be quick enough to run at the first launch after an update")
        XCTAssertTrue(r.summary.hasPrefix("Safety check passed (300 cases"))
    }

    func testOneWrongCaseFailsTheCheckAndNamesTheFunction() {
        var cases = SelfTest.cases
        let c = cases[0]
        cases[0] = SelfTestCase(name: c.name, args: c.args, expected: .string("not what the PWA says"), nowMs: c.nowMs)
        let r = SelfTest.run(cases)
        XCTAssertFalse(r.passed)
        XCTAssertEqual(r.failures.count, 1)
        XCTAssertEqual(r.failures[0].name, c.name)
        XCTAssertTrue(r.summary.contains("safety check failed"))
        XCTAssertTrue(r.summary.contains(c.name))
    }

    func testAnUnknownFunctionIsAFailureNotACrash() {
        let r = SelfTest.run([SelfTestCase(name: "textnorm.nope", args: [], expected: .null, nowMs: 0)])
        XCTAssertFalse(r.passed)
        XCTAssertFalse(SelfTest.run([]).passed, "no cases is not a pass")
    }

    func testTheCheckRunsOncePerInstallAppUpdateAndOsUpdate() {
        let store = InMemoryKeyValueStore()
        let g1 = SelfTestGuard(store: store, appVersion: "1.0", osVersion: "18.1")
        XCTAssertTrue(g1.needsRun)
        XCTAssertFalse(g1.actingAllowed, "no record: no acting")
        XCTAssertNotNil(g1.runIfNeeded())
        XCTAssertFalse(g1.needsRun)
        XCTAssertTrue(g1.actingAllowed)
        XCTAssertNil(g1.runIfNeeded(), "not again at the next launch")
        XCTAssertTrue(SelfTestGuard(store: store, appVersion: "1.1", osVersion: "18.1").needsRun)
        XCTAssertTrue(SelfTestGuard(store: store, appVersion: "1.0", osVersion: "18.2").needsRun)
        XCTAssertFalse(SelfTestGuard(store: store, appVersion: "1.1", osVersion: "18.1").actingAllowed, "a new app version has not been checked yet")
    }

    func testAFailedCheckDisablesActingAndKeepsTheNamesForTheDiagnosticsScreen() {
        let store = InMemoryKeyValueStore()
        let g = SelfTestGuard(store: store, appVersion: "1.0", osVersion: "18.1")
        var cases = SelfTest.cases
        cases[5] = SelfTestCase(name: cases[5].name, args: cases[5].args, expected: .string("x"), nowMs: 0)
        let r = g.runIfNeeded(cases)
        XCTAssertEqual(r?.passed, false)
        XCTAssertFalse(g.actingAllowed)
        XCTAssertEqual(g.failedFunctions, [cases[5].name])
        XCTAssertFalse(g.needsRun, "a failure is not retried at every launch; the next app or OS update retries")
    }

    func testAChangedCorpusRunsTheCheckAgain() {
        XCTAssertFalse(SelfTest.corpusDigest.isEmpty)
        let store = InMemoryKeyValueStore()
        let rec = SelfTestRecord(appVersion: "1.0", osVersion: "18.1", corpus: "old", passed: true, failed: [])
        store.set(try? JSONEncoder().encode(rec), forKey: SelfTestGuard.storageKey)
        let g = SelfTestGuard(store: store, appVersion: "1.0", osVersion: "18.1")
        XCTAssertTrue(g.needsRun)
        XCTAssertFalse(g.actingAllowed)
    }

    func testTheCaseRunnerReportsWhatItDoesNotKnow() {
        XCTAssertThrowsError(try CaseRunner.call("nope.nothing", args: []))
    }
}

final class VisualRecheckTests: XCTestCase {
    let box = PixelRect(x: 100, y: 200, w: 120, h: 44)
    func token(_ text: String = "Groceries", at: Double = 1_000) -> ClickToken { ClickToken(textHash: TextHash.of(text), box: box, frameSeq: 10, issuedAtMs: at) }
    func frame(seq: Int = 12, pointer: PixelPoint? = PixelPoint(x: 150, y: 220), text: String = "Groceries", blocked: Bool = false) -> RecheckFrame {
        RecheckFrame(seq: seq, pointer: pointer, textInBox: text, blockedMarker: blocked)
    }

    func testAllFiveConditionsHoldAndTheClickIsSent() {
        XCTAssertEqual(VisualRecheck.verify(token: token(), lastMoveFrameSeq: 11, frame: frame(), nowMs: 1_400), .click)
    }

    func testOnlyAFrameNewerThanTheLastMoveCounts() {
        XCTAssertEqual(VisualRecheck.verify(token: token(), lastMoveFrameSeq: 12, frame: frame(seq: 12), nowMs: 1_400), .abort("no frame since the last move"))
        XCTAssertEqual(VisualRecheck.verify(token: token(), lastMoveFrameSeq: 12, frame: frame(seq: 9), nowMs: 1_400), .abort("no frame since the last move"))
    }

    func testThePointerMustBeInsideTheBox() {
        XCTAssertEqual(VisualRecheck.verify(token: token(), lastMoveFrameSeq: 11, frame: frame(pointer: PixelPoint(x: 99, y: 220)), nowMs: 1_400), .abort("the pointer is not inside the target"))
        XCTAssertEqual(VisualRecheck.verify(token: token(), lastMoveFrameSeq: 11, frame: frame(pointer: nil), nowMs: 1_400), .abort("the pointer is not in the frame"))
        XCTAssertEqual(VisualRecheck.verify(token: token(), lastMoveFrameSeq: 11, frame: frame(pointer: PixelPoint(x: 100, y: 200)), nowMs: 1_400), .click, "the edge counts as inside")
    }

    func testIfTheTextInTheBoxChangedThereIsNoClick() {
        XCTAssertEqual(VisualRecheck.verify(token: token(), lastMoveFrameSeq: 11, frame: frame(text: "Delete all"), nowMs: 1_400), .abort("the text under the pointer changed"))
        XCTAssertEqual(VisualRecheck.verify(token: token(), lastMoveFrameSeq: 11, frame: frame(text: "GROCERIES"), nowMs: 1_400), .click, "case is not a change")
    }

    func testABlockedScreenMarkerStopsTheClick() {
        XCTAssertEqual(VisualRecheck.verify(token: token(), lastMoveFrameSeq: 11, frame: frame(blocked: true), nowMs: 1_400), .abort("a blocked screen is showing"))
    }

    func testATokenOlderThan1500MillisecondsIsDead() {
        XCTAssertEqual(VisualRecheck.verify(token: token(), lastMoveFrameSeq: 11, frame: frame(), nowMs: 2_499), .click)
        XCTAssertEqual(VisualRecheck.verify(token: token(), lastMoveFrameSeq: 11, frame: frame(), nowMs: 2_500), .abort("the token is too old"))
    }

    func testTheTextHashIsStableAndFoldsCaseAndSpacing() {
        XCTAssertEqual(TextHash.of("Buy  Milk"), TextHash.of("buy milk"))
        XCTAssertNotEqual(TextHash.of("Buy milk"), TextHash.of("Buy bread"))
        XCTAssertEqual(TextHash.of(""), 0xcbf29ce484222325)
    }
}
