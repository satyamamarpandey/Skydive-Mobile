import XCTest
import GuideCore
@testable import GateKit

/// What the match forms and the risk words promise, written as plain cases (the goldens prove they agree with JavaScript).
final class MatchTextTests: XCTestCase {
    func testFoldIsLocaleFree() {
        // A Turkish dotted capital I must fold the same way on a phone set to Turkish as anywhere else.
        XCTAssertEqual(MatchText.fold("SİL"), "sil", "the dot above is a mark on a Latin letter and goes")
        XCTAssertEqual(MatchText.fold("KIRMIZI"), "kirmizi")
        XCTAssertEqual(MatchText.fold("Straße"), "strasse")
    }

    func testFoldRemovesAccentsOnLatinGreekCyrillicAndKeepsOtherMarks() {
        XCTAssertEqual(MatchText.fold("Envíar"), "enviar")
        XCTAssertEqual(MatchText.fold("Ελληνικά"), "ελληνικα")
        XCTAssertEqual(MatchText.fold("आगे"), "आगे", "Devanagari vowel signs stay")
        XCTAssertEqual(MatchText.fold("إرسال"), MatchText.fold("ارسال"), "Arabic letter variants are one")
    }

    func testFinalSigmaFollowsJavaScript() {
        XCTAssertEqual(MatchText.fold("ΟΔΟΣ"), "οδος")
        XCTAssertEqual(MatchText.fold("ΣΑΣ"), "σας")
    }

    func testSkeletonMapsLookAlikesButNotDigitsAloneInANumber() {
        XCTAssertEqual(MatchText.skeleton("Sеnd"), "send", "a Cyrillic е inside a Latin word")
        XCTAssertEqual(MatchText.skeleton("1 2 3"), "1 2 3", "digits with no letter stay digits")
        XCTAssertEqual(MatchText.skeleton("s3nd"), "send", "a digit inside a word with a letter is a look-alike")
    }

    func testCollapseSpacedJoinsSpreadOutLettersButNotInitials() {
        XCTAssertEqual(MatchText.collapseSpaced("s.e.n.d"), "send")
        XCTAssertEqual(MatchText.collapseSpaced("p a y now"), "pay now")
        XCTAssertEqual(MatchText.collapseSpaced("U.S. only"), "U.S. only", "a two-letter run is left alone")
    }

    func testSqueezeCjkRemovesOnlyTheSpacesBetweenCjkCharacters() {
        XCTAssertEqual(MatchText.squeezeCjk("发 送"), "发送")
        XCTAssertEqual(MatchText.squeezeCjk("发  送 now"), "发送 now")
        XCTAssertEqual(MatchText.squeezeCjk("a b"), "a b")
    }

    func testMixedScriptNeedsTwoAlphabetsInOneWord() {
        XCTAssertTrue(MatchText.mixedScript("Pаy"), "Latin P and y with a Cyrillic а")
        XCTAssertFalse(MatchText.mixedScript("Pay Привет"), "two words in two alphabets are fine")
    }

    func testMatchFormsAreDeduplicatedInOrder() {
        let f = MatchText.matchForms("Send")
        XCTAssertEqual(f, ["send"])
        XCTAssertGreaterThan(MatchText.matchForms("Sеnd").count, 1)
    }

    func testTheSameEightFunctionsAreReachableFromOneNamespace() {
        XCTAssertEqual(MatchText.displayText("a\u{200B}b\n c"), "ab c")
        XCTAssertTrue(MatchText.showBidi("a\u{202E}b").contains("⟦RLO⟧"))
    }
}

final class RiskLexiconTests: XCTestCase {
    let lex = RiskLexicon.shared

    func testEveryCategoryIsRecognisedInEnglish() {
        XCTAssertEqual(lex.classify("Send"), .send)
        XCTAssertEqual(lex.classify("Delete account"), .delete)
        XCTAssertEqual(lex.classify("Buy now"), .pay)
        XCTAssertEqual(lex.classify("Enter password"), .credentials)
        XCTAssertEqual(lex.classify("Call mom"), .call)
        XCTAssertNil(lex.classify("Settings"))
        XCTAssertNil(lex.classify(""))
        XCTAssertNil(lex.classify(nil))
    }

    func testAWordCountsOnlyBetweenNonLetters() {
        XCTAssertNil(lex.classify("Resend"), "send inside a longer word")
        XCTAssertEqual(lex.classify("Send!"), .send)
        XCTAssertNil(lex.classify("Payload"))
    }

    func testTheOtherLanguagesAreAlwaysActive() {
        XCTAssertEqual(lex.classify("Enviar"), .send)
        XCTAssertEqual(lex.classify("Supprimer"), .delete)
        XCTAssertEqual(lex.classify("Bezahlen"), .pay)
        XCTAssertEqual(lex.classify("Войти"), .credentials)
        XCTAssertEqual(lex.classify("пароль"), .credentials)
        XCTAssertEqual(lex.classify("发送"), .send)
        XCTAssertEqual(lex.classify("送信"), .send)
        XCTAssertEqual(lex.classify("اتصل"), .call)
    }

    func testChineseAndJapaneseMatchInsideRunningText() {
        XCTAssertEqual(lex.classify("请点击发送按钮"), .send)
        XCTAssertEqual(lex.classify("今すぐ購入する"), .pay)
    }

    func testTricksAreSeenThrough() {
        XCTAssertEqual(lex.classify("S E N D"), .send, "spread out")
        XCTAssertEqual(lex.classify("ＳＥＮＤ"), .send, "full width")
        XCTAssertEqual(lex.classify("Sеnd"), .send, "a Cyrillic look-alike")
        XCTAssertEqual(lex.classify("Se\u{200B}nd"), .send, "a zero-width character")
        XCTAssertEqual(lex.classify("发 送"), .send)
    }

    func testSignInAndLogInAreCredentialsThroughTheHandWrittenMatchers() {
        for t in ["Sign in", "Signing in", "sign-in", "Sign  -  in", "signin", "Log in", "logging in", "LOGIN", "Log-in"] {
            XCTAssertEqual(lex.classify(t), .credentials, t)
        }
        XCTAssertNil(lex.classify("Signal"))
        XCTAssertNil(lex.classify("Singing in the rain"), "sing is not sign")
    }

    func testEveryFragmentOfTheDataHasAHandMatcher() throws {
        var sources = Set<String>()
        for cat in try GateResources.json("risk-words.json")["words"]?.members ?? [] {
            for lang in cat.value.members ?? [] { for f in lang.value["fragments"]?.arrayValue ?? [] { if let s = f.stringValue { sources.insert(s) } } }
        }
        XCTAssertFalse(sources.isEmpty)
        XCTAssertTrue(sources.isSubset(of: FragmentMatchers.sources), "a regex fragment without a hand matcher: \(sources.subtracting(FragmentMatchers.sources))")
    }

    func testBackOutWordsLoadFromTheData() {
        XCTAssertTrue(lex.backWords.contains("cancelar"))
        XCTAssertTrue(lex.backWords.contains("取消"))
        XCTAssertGreaterThan(lex.wordCount, 600)
    }

    func testTheGateFunctionsAgreeWithTheLexicon() {
        XCTAssertEqual(classify("Delete"), "delete")
        XCTAssertTrue(isRisky("Pay"))
        XCTAssertFalse(isRisky("Next"))
    }
}
