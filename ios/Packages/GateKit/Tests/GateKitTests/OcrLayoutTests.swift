import XCTest
import GuideCore
@testable import GateKit

/// The OCR table on fixture boxes (docs/NATIVE-APPS-SPEC.md 9.2 and 12.4 I11). `Fixtures/ocr-tables.json` holds hand-written boxes in five
/// scripts, one of them right to left, with the table each must make. The expected rows were checked by hand against the rules in
/// `OcrLayout.swift`.
final class OcrTableGoldenTests: XCTestCase {
    static let fixture = try! Repo.json("ios/Packages/GateKit/Tests/GateKitTests/Fixtures/ocr-tables.json")

    static func boxes(_ c: JSONValue) -> [OcrBox] {
        c["boxes"]!.arrayValue!.map { OcrBox(text: $0["text"]!.stringValue!, rect: PixelRect(x: $0["x"]!.numberValue!, y: $0["y"]!.numberValue!, w: $0["w"]!.numberValue!, h: $0["h"]!.numberValue!), confidence: $0["c"]!.numberValue!) }
    }

    func fixtureCase(_ name: String) throws -> JSONValue {
        try XCTUnwrap(Self.fixture["cases"]?.arrayValue?.first { $0["name"]?.stringValue == name }, name)
    }

    func check(_ name: String, rows expectedCount: Int, file: StaticString = #filePath, line: UInt = #line) throws {
        let c = try fixtureCase(name)
        let f = c["frame"]!.arrayValue!
        let t = OcrLayout.build(Self.boxes(c), frameWidth: f[0].numberValue!, frameHeight: f[1].numberValue!)
        let want = c["expected"]!.arrayValue!
        XCTAssertEqual(want.count, expectedCount, file: file, line: line)
        XCTAssertEqual(t.rows.count, want.count, "\(name): row count", file: file, line: line)
        XCTAssertEqual(t.direction.rawValue, c["direction"]?.stringValue, "\(name): frame direction", file: file, line: line)
        for (r, w) in zip(t.rows, want) {
            XCTAssertEqual(Double(r.id), w["id"]?.numberValue, "\(name) #\(r.id)", file: file, line: line)
            XCTAssertEqual(r.name, w["name"]?.stringValue, "\(name) #\(r.id) name", file: file, line: line)
            XCTAssertEqual([r.rect.x, r.rect.y, r.rect.w, r.rect.h], ["x", "y", "w", "h"].map { w[$0]!.numberValue! }, "\(name) #\(r.id) box", file: file, line: line)
            XCTAssertEqual(Double(r.line), w["line"]?.numberValue, "\(name) #\(r.id) line", file: file, line: line)
            XCTAssertEqual(r.direction.rawValue, w["dir"]?.stringValue, "\(name) #\(r.id) direction", file: file, line: line)
            XCTAssertEqual("\(r.tappable)", w["tappable"]?.stringValue, "\(name) #\(r.id) tappable", file: file, line: line)
        }
    }

    func testFixtureFileHasFiveScriptsAndTheTabBar() {
        XCTAssertEqual(Self.fixture["cases"]?.arrayValue?.compactMap { $0["script"]?.stringValue }, ["Latin", "Cyrillic", "Devanagari", "Arabic", "Han and Kana", "Latin"])
    }

    func testLatinSettingsList() throws { try check("latin-settings-list", rows: 12) }
    func testCyrillicSettingsList() throws { try check("cyrillic-settings-list", rows: 7) }
    func testDevanagariSettingsList() throws { try check("devanagari-settings-list", rows: 6) }
    func testArabicSettingsListReadsRightToLeft() throws { try check("arabic-settings-list-rtl", rows: 8) }
    func testChineseAndJapaneseSettingsList() throws { try check("cjk-settings-list", rows: 8) }
    func testTabBar() throws { try check("latin-tab-bar", rows: 6) }

    func testTheArabicLabelComesBeforeItsValueAndTheChevronIsGone() throws {
        let c = try fixtureCase("arabic-settings-list-rtl")
        let t = OcrLayout.build(Self.boxes(c), frameWidth: 390, frameHeight: 844)
        XCTAssertEqual(t.rows.filter { $0.line == 2 }.map(\.name), ["الواي فاي", "المنزل"], "right to left: the label on the right comes first")
        XCTAssertFalse(t.texts.contains("‹"))
    }

    func testChineseCharactersMeetWithoutASpaceAndLatinWordsWithOne() throws {
        let t = OcrLayout.build(OcrTableGoldenTests.boxes(try fixtureCase("cjk-settings-list")), frameWidth: 390, frameHeight: 844)
        XCTAssertEqual(t.rows[1].name, "无线局域网")
        let l = OcrLayout.build(OcrTableGoldenTests.boxes(try fixtureCase("latin-settings-list")), frameWidth: 390, frameHeight: 844)
        XCTAssertEqual(l.rows.first { $0.name.hasPrefix("Network") }?.name, "Network Name")
    }
}

final class OcrLayoutTests: XCTestCase {
    func box(_ t: String, _ x: Double, _ y: Double, _ w: Double, _ h: Double = 22, c: Double = 0.9) -> OcrBox { OcrBox(text: t, rect: PixelRect(x: x, y: y, w: w, h: h), confidence: c) }
    func build(_ b: [OcrBox], w: Double = 390, h: Double = 844) -> OcrTable { OcrLayout.build(b, frameWidth: w, frameHeight: h) }

    func testNoBoxesNoRows() {
        let t = build([])
        XCTAssertTrue(t.rows.isEmpty); XCTAssertFalse(t.truncated); XCTAssertEqual(t.elements.count, 0)
    }

    func testWeakEmptyAndTinyBoxesAreDropped() {
        let t = build([box("ok", 20, 100, 40), box("weak", 20, 140, 40, c: 0.2), box("  \u{200B} ", 20, 180, 40), box("tiny", 20, 220, 3, 3), box("flat", 20, 260, 40, 0)])
        XCTAssertEqual(t.rows.map(\.name), ["ok"])
        // Security review of I10 to I16: what was read and did not become a row is still text on the screen for the blocked-screen rule.
        XCTAssertEqual(t.unlisted, ["weak", "tiny", "flat"])
        XCTAssertEqual(t.texts, ["ok", "weak", "tiny", "flat"])
    }

    func testTextGoesThroughDisplayTextSoNothingHiddenReachesTheModel() {
        let t = build([box("Se\u{202E}nd\u{200B}\n now", 20, 100, 120)])
        XCTAssertEqual(t.texts, ["Send now"])
    }

    func testANameIsCutAtEightyUtf16UnitsWithoutSplittingAPair() {
        let t = build([box(String(repeating: "a", count: 79) + "😀😀", 20, 100, 300)])
        XCTAssertEqual(t.rows[0].name.utf16.count, 79)
        XCTAssertEqual(OcrLayout.Options().maxNameChars, 80)
    }

    func testTheTableIsCappedAt120RowsAnd8000Characters() {
        var many: [OcrBox] = []
        for i in 0..<150 { many.append(box("row\(i)", 20, 50 + Double(i) * 5.5, 40, 5)) }
        let t = OcrLayout.build(many, frameWidth: 390, frameHeight: 1000)
        XCTAssertEqual(t.rows.count, 120); XCTAssertTrue(t.truncated)
        let long = (0..<30).map { box(String(repeating: "x", count: 80), 20, 50 + Double($0) * 30, 300) }
        let u = build(long, h: 1200)
        XCTAssertEqual(u.rows.count, 30, "30 x 80 characters fit in 8,000")
        let huge = (0..<110).map { box(String(repeating: "y", count: 80), 20, 20 + Double($0) * 10, 300, 6) }
        let v = OcrLayout.build(huge, frameWidth: 390, frameHeight: 1200)
        XCTAssertTrue(v.truncated)
        XCTAssertLessThanOrEqual(v.rows.reduce(0) { $0 + $1.name.utf16.count }, 8_000)
        XCTAssertEqual(v.rows.count, 100, "100 x 80 characters is exactly 8,000")
    }

    func testBoxesOnOneLineAreOneLineEvenWhenTheirHeightsDiffer() {
        let t = build([box("Big", 20, 100, 60, 40), box("small", 100, 112, 50, 16)])
        XCTAssertEqual(Set(t.rows.map(\.line)).count, 1)
    }

    func testANarrowGapMakesOneRowAndAWideGapMakesTwo() {
        let near = build([box("Network", 20, 100, 60), box("Name", 85, 100, 40)])
        XCTAssertEqual(near.texts, ["Network Name"])
        let far = build([box("Wi-Fi", 20, 100, 60), box("Home", 230, 100, 60)])
        XCTAssertEqual(far.texts, ["Wi-Fi", "Home"])
        XCTAssertEqual(far.rows.map(\.line), [0, 0])
        // the boundary: 0.75 of the taller box
        XCTAssertEqual(build([box("a", 20, 100, 20), box("b", 56.5, 100, 20)]).texts, ["a b"])
        XCTAssertEqual(build([box("a", 20, 100, 20), box("b", 56.6, 100, 20)]).texts, ["a", "b"])
    }

    func testRowsAreOrderedTopToBottomThenInTheLinesDirection() {
        let t = build([box("two", 200, 200, 40), box("one", 20, 100, 40), box("three", 20, 300, 40)])
        XCTAssertEqual(t.texts, ["one", "two", "three"])
        XCTAssertEqual(t.rows.map(\.id), [1, 2, 3])
        let rtl = build([box("שלום", 20, 100, 60), box("עולם", 300, 100, 60)])
        XCTAssertEqual(rtl.texts, ["עולם", "שלום"], "Hebrew reads from the right")
    }

    func testALineWithNoLettersTakesTheDirectionOfTheFrame() {
        let t = build([box("مرحبا", 280, 100, 80), box("12", 200, 200, 30), box("34", 140, 200, 30)])
        XCTAssertEqual(t.direction, .rtl)
        XCTAssertEqual(t.rows.filter { $0.line == 1 }.map(\.name), ["12", "34"], "two number boxes on an Arabic screen, 12 is on the right: far gap, two rows")
        XCTAssertEqual(t.rows[1].direction, .rtl)
    }

    func testAChevronIsNotARowButMarksItsLineAndDoesNotWidenTheRow() {
        let t = build([box("Bluetooth", 20, 100, 80), box("On", 300, 100, 24), box("›", 352, 100, 12)])
        XCTAssertEqual(t.texts, ["Bluetooth", "On"])
        XCTAssertEqual(t.rows[1].rect.maxX, 324)
        XCTAssertEqual(t.rows[0].tappable, .likely)
        XCTAssertEqual(t.rows[1].tappable, .unlikely, "the value is not the thing to tap")
    }

    func testATrailingChevronGluedToTheTextIsTakenOffTheName() {
        let t = build([box("Privacy ›", 20, 100, 120)])
        XCTAssertEqual(t.texts, ["Privacy"])
        XCTAssertEqual(t.rows[0].tappable, .likely)
        let rtl = build([box("‹ الخصوصية", 200, 100, 120)])
        XCTAssertEqual(rtl.texts, ["الخصوصية"])
    }

    func testSymbolOnlyBoxesAreDroppedExceptButtonGlyphs() {
        let t = build([box("•••", 20, 100, 40), box("+", 100, 100, 20), box("×", 160, 100, 20), box("Add", 20, 200, 40)])
        XCTAssertEqual(t.texts, ["+", "×", "Add"])
    }

    func testVisionBoxesAreFlippedFromTheBottomLeftOrigin() {
        let b = OcrBox.fromVision(text: "x", confidence: 0.8, x: 0.1, y: 0.8, width: 0.5, height: 0.05, frameWidth: 400, frameHeight: 800)
        XCTAssertEqual(b.rect.x, 40, accuracy: 1e-9); XCTAssertEqual(b.rect.y, 120, accuracy: 1e-9); XCTAssertEqual(b.rect.w, 200, accuracy: 1e-9); XCTAssertEqual(b.rect.h, 40, accuracy: 1e-9)
        let top = OcrBox.fromVision(text: "x", confidence: 1, x: 0, y: 0.95, width: 1, height: 0.05, frameWidth: 100, frameHeight: 200)
        XCTAssertEqual(top.rect.y, 0, accuracy: 1e-9)
    }

    func testBoxesPartlyOutsideTheFrameAreClipped() {
        let t = build([box("edge", 370, 100, 60)], w: 390)
        XCTAssertEqual(t.rows[0].rect, PixelRect(x: 370, y: 100, w: 20, h: 22))
    }

    func testRowsBecomeTheElementsOfTheTablePrintedByThePrompt() {
        let t = build([box("Wi-Fi", 20.4, 140.6, 60.2)])
        XCTAssertEqual(t.elements, [Element(id: 1, role: "text", name: "Wi-Fi", x: 20, y: 141, w: 60, h: 22)])
        XCTAssertEqual(Prompts.formatElements(t.elements), "#1 text \"Wi-Fi\" @ 20,141 60x22")
        XCTAssertEqual(t.rows[0].gateElement.role, "text")
    }

    func testNearbyTextIsTheLineAndTheBoxesWithin24Pixels() {
        let t = build([box("Delete", 20, 100, 60), box("Account", 90, 100, 70), box("Are you sure?", 20, 140, 120), box("Far away", 20, 400, 80)])
        let id = t.rows.first { $0.name.hasPrefix("Delete") }!.id
        let near = t.nearbyText(forRow: id)
        XCTAssertEqual(t.rows[0].name, "Delete Account", "10 px apart: one row")
        XCTAssertTrue(near.contains("Delete Account"), near)
        XCTAssertTrue(near.contains("Are you sure?"), "the box 18 px below is within 24 px")
        XCTAssertFalse(near.contains("Far away"))
        XCTAssertEqual(t.nearbyText(forRow: 99), "")
    }

    func testAPointFindsTheRowUnderItOrTheNearestWithin24Pixels() {
        let t = build([box("Send", 100, 100, 60), box("Cancel", 100, 300, 60)])
        XCTAssertEqual(t.rowAt(PixelPoint(x: 120, y: 110))?.name, "Send")
        XCTAssertEqual(t.rowAt(PixelPoint(x: 120, y: 135))?.name, "Send", "13 px under the box")
        XCTAssertNil(t.rowAt(PixelPoint(x: 120, y: 200)))
        XCTAssertEqual(t.nearbyText(at: PixelPoint(x: 120, y: 305)), "Cancel")
        XCTAssertEqual(t.nearbyText(at: PixelPoint(x: 5, y: 5)), "")
    }

    func testANamedRowMustBeUnique() {
        let t = build([box("Wi-Fi", 20, 100, 60), box("Wi-Fi", 20, 200, 60), box("Bluetooth", 20, 300, 80), box("Personal Hotspot", 20, 400, 150)])
        XCTAssertNil(t.row(named: "wi-fi"), "two rows with that name: the planner must choose by number")
        XCTAssertEqual(t.row(named: "BLUETOOTH")?.id, 3)
        XCTAssertEqual(t.row(named: "hotspot")?.name, "Personal Hotspot")
        XCTAssertNil(t.row(named: "nothing"))
        XCTAssertNil(t.row(named: ""))
    }
}

final class TappabilityTests: XCTestCase {
    func box(_ t: String, _ x: Double, _ y: Double, _ w: Double, _ h: Double = 22) -> OcrBox { OcrBox(text: t, rect: PixelRect(x: x, y: y, w: w, h: h), confidence: 0.9) }
    func hint(_ boxes: [OcrBox], _ name: String) -> Tappable { let t = OcrLayout.build(boxes, frameWidth: 390, frameHeight: 844); return t.rows.first { $0.name == name }!.tappable }

    func testTheStatusBarAndProseAndNumbersAreNotTappable() {
        XCTAssertEqual(hint([box("9:41", 170, 14, 50, 20)], "9:41"), .unlikely)
        XCTAssertEqual(hint([box("This is a long sentence about what the setting does for you.", 20, 300, 350)], "This is a long sentence about what the setting does for you."), .unlikely)
        XCTAssertEqual(hint([box("Total", 20, 300, 60), box("42", 300, 300, 30)], "42"), .unlikely)
    }

    func testACentredShortLabelWithRoomAroundItLooksLikeAButton() {
        XCTAssertEqual(hint([box("Continue", 160, 600, 70)], "Continue"), .possible)
        XCTAssertEqual(hint([box("Continue", 160, 600, 70), box("Some text just above it", 20, 570, 340)], "Continue"), .unlikely, "text right next to it makes it a caption")
    }

    func testANavigationTitleIsNotAButton() {
        XCTAssertEqual(hint([box("Settings", 150, 62, 90, 34)], "Settings"), .unlikely)
    }

    func testCornerActionsOfTheNavigationBar() {
        XCTAssertEqual(hint([box("Cancel", 16, 60, 56), box("Title", 150, 60, 90)], "Cancel"), .possible)
        XCTAssertEqual(hint([box("Done", 320, 60, 50), box("Title", 150, 60, 90)], "Done"), .possible)
    }

    func testATabBarIsLikely() {
        let tabs = [box("Home", 20, 790, 50, 18), box("Search", 120, 790, 60, 18), box("Library", 230, 790, 60, 18)]
        for n in ["Home", "Search", "Library"] { XCTAssertEqual(hint(tabs, n), .likely, n) }
    }

    func testAListSharingALeadingEdgeIsPossible() {
        let list = [box("Alpha", 20, 100, 50), box("Beta", 20, 160, 50), box("Gamma", 20, 220, 60)]
        for n in ["Alpha", "Beta", "Gamma"] { XCTAssertEqual(hint(list, n), .possible, n) }
    }

    func testTheOrderOfTheHintsAllowsTakingTheStrongest() {
        XCTAssertTrue(Tappable.likely > Tappable.possible && Tappable.possible > Tappable.unlikely)
        XCTAssertEqual(max(Tappable.unlikely, .likely), .likely)
    }
}

final class OcrLanguagesTests: XCTestCase {
    let device = ["en-US", "fr-FR", "de-DE", "es-ES", "pt-BR", "zh-Hans", "zh-Hant", "ja-JP", "ru-RU", "ar-SA", "tr-TR", "id-ID"]

    func testThePersonsLanguageComesFirstThenEnglish() {
        XCTAssertEqual(OcrLanguages.plan(appLanguage: "fr", supported: device).codes, ["fr-FR", "en-US"])
        XCTAssertEqual(OcrLanguages.plan(appLanguage: "zh-Hans", supported: device).codes, ["zh-Hans", "en-US"])
        XCTAssertEqual(OcrLanguages.plan(appLanguage: "en", supported: device).codes, ["en-US"])
    }

    func testALanguageTheDeviceCannotReadFallsBackToEnglishAndSaysSo() {
        let hi = OcrLanguages.plan(appLanguage: "hi", supported: device)
        XCTAssertEqual(hi.codes, ["en-US"])
        XCTAssertFalse(hi.usesAutomaticDetection)
        let none = OcrLanguages.plan(appLanguage: "hi", supported: ["th-TH"])
        XCTAssertEqual(none.codes, [])
        XCTAssertTrue(none.usesAutomaticDetection)
    }

    func testCaseDoesNotMatterAndEveryAppLanguageHasAnEntry() {
        XCTAssertEqual(OcrLanguages.plan(appLanguage: "de", supported: ["EN-us", "DE-de"]).codes, ["DE-de", "EN-us"])
        XCTAssertEqual(Set(OcrLanguages.preferred.keys), Set(I18n.supported))
        XCTAssertEqual(OcrLanguages.plan(appLanguage: "pt", supported: device).codes, ["en-US"], "an untagged pt is not in the table: English")
    }

    func testDirectionOfText() {
        XCTAssertEqual(ScriptDirection.direction(of: "مرحبا بالعالم"), .rtl)
        XCTAssertEqual(ScriptDirection.direction(of: "שלום"), .rtl)
        XCTAssertEqual(ScriptDirection.direction(of: "Hello مرحبا World"), .ltr, "two Latin words outvote one Arabic")
        XCTAssertNil(ScriptDirection.direction(of: "123 !?"))
        XCTAssertTrue(ScriptDirection.isCJK("语"))
        XCTAssertFalse(ScriptDirection.isCJK("a"))
    }
}
