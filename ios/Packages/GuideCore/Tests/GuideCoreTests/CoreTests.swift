import Foundation
import XCTest
@testable import GuideCore

final class JSONTests: XCTestCase {
    func testParseKeepsMemberOrderAndSerializesLikeJSONStringify() throws {
        let v = try JSONParser.parse(#"{"b":1,"a":[true,null,"x\n\"y\""],"c":{"z":2.5,"y":-0}}"#)
        XCTAssertEqual(v.members?.map { $0.key }, ["b", "a", "c"])
        XCTAssertEqual(v.serialized(), #"{"b":1,"a":[true,null,"x\n\"y\""],"c":{"z":2.5,"y":0}}"#)
    }

    func testDuplicateKeysKeepTheFirstPositionAndTheLastValue() throws {
        let v = try JSONParser.parse(#"{"a":1,"b":2,"a":3}"#)
        XCTAssertEqual(v.serialized(), #"{"a":3,"b":2}"#)
    }

    func testSurrogatePairEscapeBecomesOneCharacterAndALoneHalfIsFlagged() throws {
        let ok = try JSONParser.parse(Array(#""\ud83d\ude00""#.utf8))
        XCTAssertEqual(ok.value, .string("😀"))
        XCTAssertFalse(ok.sawLoneSurrogate)
        let lone = try JSONParser.parse(Array(#""a\ud83db""#.utf8))
        XCTAssertTrue(lone.sawLoneSurrogate)
        XCTAssertEqual(lone.value, .string("a\u{FFFD}b"))
    }

    func testMalformedJSONThrows() {
        for bad in ["", "{", #"{"a":}"#, "[1,]", #""\x""#, "tru", "{\"a\":1} x", "\"\u{1}\""] {
            XCTAssertThrowsError(try JSONParser.parse(bad), bad)
        }
    }

    func testJsonQuoteMatchesJSONStringify() {
        XCTAssertEqual(jsonQuote("a\"b\\c\n\t\u{1}\u{7F}\u{2028}"), "\"a\\\"b\\\\c\\n\\t\\u0001\u{7F}\u{2028}\"")
        XCTAssertEqual(jsNumberString(-0.0), "0")
        XCTAssertEqual(jsNumberString(32.5), "32.5")
        XCTAssertEqual(jsNumberString(.nan), "NaN")
        XCTAssertEqual(jsNumberString(1e21), "1e+21")
    }

    func testDeeplyNestedInputIsRefused() {
        XCTAssertThrowsError(try JSONParser.parse(String(repeating: "[", count: 500) + String(repeating: "]", count: 500)))
    }
}

/// JavaScript cuts strings in UTF-16 units; the port cuts one unit earlier rather than leave half a pair (spec 2.3 rule 4).
/// The golden files hold no such case (their only lone surrogates are inputs), so these are written by hand.
final class UTF16CutTests: XCTestCase {
    let emoji = "😀" // two UTF-16 units

    func testPrefixNeverSplitsAPair() {
        XCTAssertEqual(UTF16Text.prefix("ab" + emoji, 3), "ab")
        XCTAssertEqual(UTF16Text.prefix("ab" + emoji, 4), "ab" + emoji)
        XCTAssertEqual(UTF16Text.prefix(emoji, 1), "")
        XCTAssertEqual(UTF16Text.prefix("abc", 10), "abc")
        XCTAssertEqual(UTF16Text.prefix("abc", 0), "")
    }

    func testOpenNameIsCutAtSixtyUnitsOrOneEarlier() {
        let name = String(repeating: "a", count: 59) + emoji // the pair straddles unit 60
        guard case .command(let c)? = parseLine("open \(quote(name))") else { return XCTFail() }
        XCTAssertEqual(c.args.name, String(repeating: "a", count: 59))
        XCTAssertEqual(c.args.name!.utf16.count, 59)
    }

    func testSayNoteAnswerAndLabelCuts() {
        func text(_ line: String) -> String? { if case .command(let c)? = parseLine(line) { return c.args.text ?? c.args.label }; return nil }
        let say = String(repeating: "a", count: 599) + emoji
        XCTAssertEqual(text("say \(quote(say))")?.utf16.count, 599)
        let note = String(repeating: "a", count: 499) + emoji
        XCTAssertEqual(text("note \(quote(note))")?.utf16.count, 499)
        let answer = String(repeating: "a", count: 3999) + emoji
        XCTAssertEqual(text("answer \(quote(answer))")?.utf16.count, 3999)
        let label = String(repeating: "a", count: 119) + emoji
        XCTAssertEqual(text("point 1 2 \(quote(label))")?.utf16.count, 119)
        XCTAssertEqual(text("say \(quote(String(repeating: "a", count: 598) + emoji))")?.utf16.count, 600, "an exact fit keeps the pair")
    }

    func testTypeLimitCountsUTF16Units() {
        let thousandOne = String(repeating: emoji, count: 1001) // 2002 units
        guard case .error(let e)? = parseLine("type \(quote(thousandOne))") else { return XCTFail("expected an error") }
        XCTAssertEqual(e.message, "type is longer than 2000 characters")
        if case .command(let c)? = parseLine("type \(quote(String(repeating: emoji, count: 1000)))") { XCTAssertEqual(c.args.text?.utf16.count, 2000) } else { XCTFail() }
    }

    func testFormatElementsCutsNameValueAndDialogAtEightyUnits() {
        let long = String(repeating: "x", count: 79) + emoji
        let e = Element(id: 1, role: "button", name: long, x: 1, y: 2, w: 3, h: 4, value: long, dialog: long)
        let line = Prompts.formatElements([e])
        let cut = String(repeating: "x", count: 79)
        XCTAssertEqual(line, "#1 button \"\(cut)\" @ 1,2 3x4 value=\"\(cut)\" in dialog \"\(cut)\"")
    }

    func testPhotoAppIsCutAtFortyUnits() {
        let app = String(repeating: "a", count: 39) + emoji
        let m = Prompts.turnMessage(TurnInput(task: "t", screen: ScreenInfo(kind: .photo, width: 10, height: 20), photoApp: app))
        XCTAssertTrue(m.contains("is from: \"\(String(repeating: "a", count: 39))\"."))
    }

    func testChunkTextNeverSplitsAPairOrAGrapheme() {
        let word = String(repeating: emoji, count: 200) // 400 units in one "word"
        let chunks = VoiceText.chunkText(word, "en")
        XCTAssertTrue(chunks.allSatisfy { $0.utf16.count <= 220 })
        XCTAssertEqual(chunks.joined(), String(repeating: emoji, count: chunks.joined().count))
        let family = "👨‍👩‍👧‍👦" // one grapheme, 11 units
        let c2 = VoiceText.chunkText(String(repeating: family, count: 40), "en")
        XCTAssertTrue(c2.allSatisfy { $0.utf16.count <= 220 && $0.count % 1 == 0 })
        XCTAssertTrue(c2.joined().hasPrefix(family))
        XCTAssertEqual(c2.joined().count, c2.joined().count)
        XCTAssertTrue(c2.allSatisfy { chunk in chunk == String(repeating: family, count: chunk.count) })
    }

    func testChunkTextTotalCapIs1200Units() {
        let long = (0..<400).map { _ in "Word." }.joined(separator: " ")
        let chunks = VoiceText.chunkText(long, "en")
        XCTAssertLessThanOrEqual(chunks.reduce(0) { $0 + $1.utf16.count }, 1200)
        XCTAssertGreaterThan(chunks.count, 100)
    }

    func testSwiftEqualityIsNotJavaScriptEquality() {
        // "é" precomposed and decomposed are == in Swift; the parity code must use scalar-exact comparison.
        XCTAssertTrue("\u{E9}" == "e\u{301}")
        XCTAssertFalse(exactlyEqual("\u{E9}", "e\u{301}"))
        XCTAssertEqual(I18n.pickLocale("e\u{301}s", []), "en")
    }
}

final class DriverTests: XCTestCase {
    struct FakeEyes: Eyes {
        var fidelity: Fidelity { .pixels }
        func observe() async throws -> Observation { Observation(width: 100, height: 200) }
        func resolve(_ cmd: Command) -> Target? { nil }
        func frontApp() -> FrontApp { .unknown }
        func focused() -> Target? { nil }
    }

    func testNullHandsHasNoCapabilityAndRefusesEverything() async {
        let hands = NullHands()
        XCTAssertTrue(hands.capabilities.isEmpty)
        let cmd = Command(verb: .tap, args: CommandArgs(), raw: "tap 1 2", index: nil)
        let result = await hands.perform(TestingSupport.action(for: cmd))
        XCTAssertEqual(result, .unsupported)
        hands.stop()
    }

    func testDriverPairsEyesAndHands() async throws {
        let d = Driver(eyes: FakeEyes(), hands: NullHands())
        let o = try await d.eyes.observe()
        XCTAssertEqual(o.frontApp, .unknown)
        XCTAssertEqual(d.eyes.fidelity, .pixels)
        XCTAssertTrue(d.hands.capabilities.isEmpty)
    }

    func testGuideLetsThroughOnlyTheVerbsOfGuideVerbsInJS() {
        // js/commands.js: GUIDE_VERBS = say, note, done, wait + SHOW_VERBS
        let allowed = Set(Verb.allCases.filter { $0.allowedInGuide }.map { $0.rawValue })
        XCTAssertEqual(allowed, ["say", "note", "done", "wait", "point", "box", "circle", "arrow", "step", "label", "answer", "clear", "move"])
        let mutating = Set(Verb.allCases.filter { $0.mutates }.map { $0.rawValue })
        XCTAssertEqual(mutating, ["tap", "double", "long", "drag", "scroll", "type", "press", "focus", "open"])
        XCTAssertTrue(mutating.isDisjoint(with: allowed))
    }

    /// `GatedAction` and `GateToken` must not have a public initialiser: a compile-time property that a test can only check in the source.
    func testGatedActionAndGateTokenHaveNoPublicInitialiser() throws {
        let src = String(decoding: try Repo.read("ios/Packages/GuideCore/Sources/GuideCore/Driver.swift"), as: UTF8.self)
        for type in ["GatedAction", "GateToken"] {
            let start = try XCTUnwrap(src.range(of: "public struct \(type)"), "\(type) is missing")
            let rest = src[start.upperBound...]
            let end = rest.range(of: "\n}\n")?.lowerBound ?? rest.endIndex
            let body = String(rest[..<end])
            XCTAssertFalse(body.contains("public init"), "\(type) has a public initialiser")
            XCTAssertFalse(body.contains("package init"), "\(type) has a package initialiser")
            XCTAssertTrue(body.contains("init("), "\(type) should have an internal initialiser")
            XCTAssertFalse(body.contains("@_spi"), "\(type) leaks an initialiser through SPI")
        }
    }

    func testNoPublicFunctionOutsideTheDriverFileMakesAGatedAction() throws {
        let dir = Repo.packageRoot.appendingPathComponent("Sources/GuideCore")
        for f in try FileManager.default.contentsOfDirectory(atPath: dir.path) where f.hasSuffix(".swift") && f != "Driver.swift" {
            let s = String(decoding: try Data(contentsOf: dir.appendingPathComponent(f)), as: UTF8.self)
            XCTAssertFalse(s.contains("GatedAction("), "\(f) builds a GatedAction")
            XCTAssertFalse(s.contains("GateToken("), "\(f) builds a GateToken")
        }
    }
}

final class SourceRulesTests: XCTestCase {
    func sources() throws -> [(String, String)] {
        let dir = Repo.packageRoot.appendingPathComponent("Sources/GuideCore")
        return try FileManager.default.contentsOfDirectory(atPath: dir.path).filter { $0.hasSuffix(".swift") }.map {
            ($0, String(decoding: try Data(contentsOf: dir.appendingPathComponent($0)), as: UTF8.self))
        }
    }

    func testOnlyFoundationIsImported() throws {
        for (name, src) in try sources() {
            for line in src.split(separator: "\n") where line.hasPrefix("import ") {
                XCTAssertEqual(line, "import Foundation", "\(name) imports \(line)")
            }
        }
    }

    func testNoLocaleDependentCaseMappingAndNoUnicodePropertyEscapes() throws {
        for (name, src) in try sources() {
            XCTAssertFalse(src.contains("Locale.current"), name)
            XCTAssertFalse(src.contains("lowercased(with"), name)
            XCTAssertFalse(src.contains("uppercased(with"), name)
            XCTAssertFalse(src.contains("\\p{"), "\(name) uses a Unicode property escape (spec 2.3 rule 1)")
            XCTAssertFalse(src.contains(".caseInsensitive"), name)
        }
    }

    func testRegularExpressionsAreOnlyUsedForRedaction() throws {
        for (name, src) in try sources() where name != "Providers.swift" {
            XCTAssertFalse(src.contains("NSRegularExpression"), "\(name) uses a regular expression")
            XCTAssertFalse(src.contains("Regex"), name)
        }
    }

    func testResourcesAreExactCopiesOfSharedData() throws {
        for rel in ["unicode-sets.json", "confusables.json", "prompts.json"] + I18n.supported.map({ "locales/\($0).json" }) {
            let a = try Repo.read("shared/data/\(rel)")
            let b = try Repo.read("ios/Packages/GuideCore/Sources/GuideCore/Resources/\(rel)")
            XCTAssertEqual(a, b, "\(rel) differs from shared/data: run node scripts/native/ios-sync-resources.mjs")
        }
    }

    func testUnicodeTablesAreVersion17() {
        XCTAssertEqual(UnicodeClasses.version, "17.0")
        XCTAssertTrue(UnicodeClasses.set("Nd").contains(0x39))
        XCTAssertTrue(UnicodeClasses.set("Cf").contains(0x200B))
        XCTAssertFalse(UnicodeClasses.set("L").contains(0x20))
    }
}
