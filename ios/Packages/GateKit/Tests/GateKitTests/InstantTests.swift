import XCTest
import GuideCore
@testable import GateKit

/// The instant matcher as a user meets it (the goldens replay 4,300 recorded calls).
final class InstantMatcherTests: XCTestCase {
    var clock = 0.0
    func matcher() -> InstantMatcher { InstantMatcher(now: { self.clock }) }

    func testScrollBecomesAScrollCommandAtTheCentreOfTheScreen() {
        XCTAssertEqual(matcher().match("scroll down"), "scroll 180 320 0 360\n")
        XCTAssertEqual(matcher().match("scroll up a bit"), "scroll 180 320 0 -120\n")
        XCTAssertEqual(matcher().match("scroll down 5", screen: ScreenSize(width: 400, height: 800)), "scroll 200 400 0 600\n")
    }

    func testAgainRepeatsTheLastScrollWithinFifteenSeconds() {
        let m = matcher()
        clock = 1_000
        XCTAssertEqual(m.match("scroll down"), "scroll 180 320 0 360\n")
        clock = 1_000 + repeatWindowMs
        XCTAssertEqual(m.match("again"), "scroll 180 320 0 360\n")
        clock += repeatWindowMs + 1
        XCTAssertNil(m.match("again"), "too late: the model decides")
        XCTAssertNil(matcher().match("again"), "nothing to repeat")
    }

    func testALittleMoreIsHalfTheLastScroll() {
        let m = matcher()
        _ = m.match("scroll down")
        XCTAssertEqual(m.match("a little more"), "scroll 180 320 0 180\n")
    }

    func testPeekingDoesNotCountAsAScroll() {
        let m = matcher()
        XCTAssertEqual(m.matchEarly("scroll down", peek: true), "scroll 180 320 0 360\n")
        XCTAssertNil(m.lastScroll)
        XCTAssertNotNil(m.matchEarly("scroll down"))
        XCTAssertNotNil(m.lastScroll)
    }

    func testEarlyMatchingNeverOpensTypesOrPresses() {
        let m = matcher()
        for p in ["open Notes", "type hello", "press enter", "go back", "go home"] { XCTAssertNil(m.matchEarly(p), p) }
        XCTAssertEqual(m.matchEarly("clear"), "clear\n")
    }

    func testPageUpAndDownUseAFractionOfTheScreen() {
        XCTAssertEqual(matcher().match("page down"), "scroll 180 320 0 544\n")
        XCTAssertEqual(matcher().match("page up"), "scroll 180 320 0 -544\n")
    }

    func testOpenTypePressBackHome() {
        let m = matcher()
        XCTAssertEqual(m.match("open Notes"), "open \"Notes\"\n")
        XCTAssertEqual(m.match("please open the Notes app"), "open \"Notes\"\n")
        XCTAssertEqual(m.match("type hello world"), "type \"hello world\"\n")
        XCTAssertEqual(m.match("press enter"), "press enter\n")
        XCTAssertEqual(m.match("go back"), "press back\n")
        XCTAssertEqual(m.match("home screen"), "press home\n")
    }

    func testATaskGoesToTheModelNotToTheMatcher() {
        XCTAssertNil(matcher().match("open Notes and write a list"))
        XCTAssertNil(matcher().match("turn on the hotspot"))
        XCTAssertNil(matcher().match("type a reply to Ana"))
    }

    func testTheOtherLanguagesAreTriedAfterTheSpeechLanguage() {
        let m = matcher()
        XCTAssertEqual(m.match("abre Notas", langs: ["es"]), "open \"Notas\"\n")
        XCTAssertEqual(m.match("ouvre Notes", langs: ["fr-FR"]), "open \"Notes\"\n")
        XCTAssertEqual(m.match("向下滚动", langs: ["zh-Hans"]), "scroll 180 320 0 360\n")
        XCTAssertEqual(m.match("scroll down", langs: ["de"]), "scroll 180 320 0 360\n", "English is always the last grammar")
    }

    func testAnyDecimalDigitCountsAsADigit() {
        XCTAssertEqual(asciiDigits("٣ ٤٥ ६ १२ ９"), "3 45 6 12 9")
        XCTAssertEqual(matcher().match("scroll down ٢"), "scroll 180 320 0 240\n")
    }

    func testGrammarOrderIsSpeechThenInterfaceThenEnglish() {
        XCTAssertEqual(grammarOrder(["hi-IN", "en-US"]), ["hi", "en"])
        XCTAssertEqual(grammarOrder(["PT-br", "es", "pt"]), ["pt", "es", "en"])
        XCTAssertEqual(grammarOrder(nil), ["en"])
    }

    func testAllFourteenGrammarsLoadAndEnglishScrollsAreUnchanged() {
        XCTAssertEqual(Grammars.languages.count, 14)
        for l in Grammars.languages { XCTAssertNotNil(Grammars.get(l), l) }
        XCTAssertNil(Grammars.get("xx"))
        XCTAssertEqual(Grammars.get("en")?.tags["scroll"], "V")
    }

    func testTheMatcherNeverReturnsAnythingTheGateCouldNotParse() {
        let m = matcher()
        for p in ["scroll down", "open Notes", "type hi", "press tab", "go back", "clear", "page up"] {
            let out = m.match(p)!
            let parsed = parseAll(out)
            XCTAssertFalse(parsed.isEmpty, p)
            for line in parsed { if case .error = line { XCTFail("\(p) -> \(out)") } }
        }
    }
}
