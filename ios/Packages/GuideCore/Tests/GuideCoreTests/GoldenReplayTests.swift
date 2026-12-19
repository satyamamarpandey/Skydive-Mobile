import Foundation
import XCTest
@testable import GuideCore

/// Replays the recorded JavaScript calls (shared/golden/*.jsonl) through the Swift port: one test per function
/// (docs/NATIVE-APPS-SPEC.md 2.5). Cases that hold a lone surrogate cannot be built as a Swift `String`; they are
/// skipped and counted, and `testLoneSurrogateSkipsAreExactlyTheKnownOnes` pins how many there are.
final class GoldenCommandsTests: XCTestCase {
    static let cases = try! Golden.load("commands")

    func testParseLine() {
        var r = Replay()
        r.run(Self.cases, "parseLine") { c in
            let p = parseLine(str(c.args[0])!, parseOptions(c.args.count > 1 ? c.args[1] : nil))
            return (parsedJSON(p), normalizeElements(c.result!))
        }
        r.assertClean("parseLine", minimum: 2400)
    }

    func testParseAll() {
        var r = Replay()
        r.run(Self.cases, "parseAll") { c in
            let list = parseAll(str(c.args[0])!, parseOptions(c.args.count > 1 ? c.args[1] : nil))
            return (.array(list.map { $0.json }), normalizeElements(c.result!))
        }
        r.assertClean("parseAll", minimum: 230)
    }

    func testCleanLine() {
        var r = Replay()
        r.run(Self.cases, "cleanLine") { c in (.string(cleanLine(str(c.args[0])!)), c.result!) }
        r.assertClean("cleanLine", minimum: 45)
    }

    func testQuote() {
        var r = Replay()
        r.run(Self.cases, "quote") { c in (.string(quote(str(c.args[0])!)), c.result!) }
        r.assertClean("quote", minimum: 150)
    }

    func testTakeQuoted() {
        var r = Replay()
        r.run(Self.cases, "takeQuoted") { c in
            let t = takeQuoted(str(c.args[0])!)
            return (t.map { .array([.string($0.text), .string($0.remainder)]) } ?? .null, c.result!)
        }
        r.assertClean("takeQuoted", minimum: 35)
    }

    func testNormalizeKey() {
        var r = Replay()
        r.run(Self.cases, "normalizeKey") { c in (normalizeKey(str(c.args[0])).map { .string($0) } ?? .null, c.result!) }
        r.assertClean("normalizeKey", minimum: 15)
    }

    func testTargetPoint() {
        var r = Replay()
        r.run(Self.cases, "targetPoint") { c in
            let cmd = command(from: normalizeElements(c.args[0]))!
            let p = targetPoint(cmd)
            return (p.map { .obj(["x": .number($0.x), "y": .number($0.y)]) } ?? .null, c.result!)
        }
        r.assertClean("targetPoint", minimum: 3)
    }

    func testLineParserSessions() throws {
        var checked = 0
        var failures: [String] = []
        for c in Self.cases where c.session {
            if c.hasLoneSurrogate { continue }
            let p = LineParser(parseOptions(c.args.first))
            for call in c.calls {
                let got: [ParsedLine]
                switch call["f"]?.stringValue {
                case "feed": got = p.feed(call["a"]?.arrayValue?.first?.stringValue ?? "")
                case "flush": got = p.flush()
                default: XCTFail("unknown session call"); continue
                }
                if JSONValue.array(got.map { $0.json }).canonical() != normalizeElements(call["r"] ?? .null).canonical() {
                    failures.append("session #\(c.line) \(call["f"]?.stringValue ?? "?"): \(JSONValue.array(got.map { $0.json }).serialized().prefix(150)) vs \((call["r"] ?? .null).serialized().prefix(150))")
                }
            }
            let state = c.state
            if p.prose != (state?["prose"]?.arrayValue ?? []).compactMap({ $0.stringValue }) { failures.append("session #\(c.line): prose differs") }
            if p.count != Int(state?["count"]?.numberValue ?? -1) { failures.append("session #\(c.line): count differs") }
            if JSONValue.array(p.errors.map { $0.json }).canonical() != (state?["errors"] ?? .null).canonical() { failures.append("session #\(c.line): errors differ") }
            checked += 1
        }
        XCTAssertTrue(failures.isEmpty, failures.prefix(8).joined(separator: "\n"))
        XCTAssertGreaterThanOrEqual(checked, 60)
    }
}

final class GoldenTextTests: XCTestCase {
    static let cases = try! Golden.load("textnorm")

    func testDisplayText() {
        var r = Replay()
        r.run(Self.cases, "displayText") { c in (.string(TextNorm.displayText(str(c.args[0]))), c.result!) }
        r.assertClean("displayText", minimum: 320)
    }

    func testShowBidi() {
        var r = Replay()
        r.run(Self.cases, "showBidi") { c in (.string(TextNorm.showBidi(str(c.args[0]))), c.result!) }
        r.assertClean("showBidi", minimum: 235)
    }
}

final class GoldenPromptTests: XCTestCase {
    static let cases = try! Golden.load("prompt")

    func testFormatElements() {
        var r = Replay()
        r.run(Self.cases, "formatElements") { c in (.string(Prompts.formatElements(elements(c.args[0]))), c.result!) }
        r.assertClean("formatElements", minimum: 225)
    }

    func testTurnMessage() {
        var r = Replay()
        r.run(Self.cases, "turnMessage") { c in (.string(Prompts.turnMessage(turnInput(c.args[0]))), c.result!) }
        r.assertClean("turnMessage", minimum: 255)
    }

    func testLanguageRule() {
        var r = Replay()
        // The names of the 14 app languages are fixed in the port and must match exactly. For any other code the name comes
        // from the platform's CLDR data (Node's ICU wrote the golden file), so only the shape of the sentence is compared:
        // same decision (a rule or none), same canonical tag, same fixed words.
        let fixed: Set<String> = ["en", "es", "hi", "pt", "id", "ar", "fr", "bn", "ru", "ja", "zh", "de", "tr", "ur", "und"]
        r.run(Self.cases, "languageRule") { c in
            let got = Prompts.languageRule(str(c.args[0]))
            let want = c.result!.stringValue!
            let base = want.components(separatedBy: " (").last.map { String($0.split(separator: "-").first ?? "").replacingOccurrences(of: ")", with: "") } ?? ""
            if want.isEmpty || fixed.contains(base.prefix(3).lowercased()) || fixed.contains(String(base.prefix(2)).lowercased()) { return (.string(got), .string(want)) }
            let tail = ". Command words stay in English. Write say, answer, done and label text in that language."
            let tag = want.components(separatedBy: " (").last!.components(separatedBy: ")").first!
            let shaped = got.hasPrefix("The user's language is ") && got.hasSuffix("(\(tag))\(tail)")
            return (.bool(shaped), .bool(true))
        }
        r.assertClean("languageRule", minimum: 35)
    }

    func testOmitElementTable() {
        var r = Replay()
        r.run(Self.cases, "omitElementTable") { c in (.string(Prompts.omitElementTable(str(c.args[0])!)), c.result!) }
        r.assertClean("omitElementTable", minimum: 4)
    }

    func testSystemPrompt() {
        var r = Replay()
        r.run(Self.cases, "systemPrompt") { c in (.string(Prompts.system(str(c.args.first) == "guide" ? .guide : .act)), c.result!) }
        r.assertClean("systemPrompt", minimum: 5)
    }
}

final class GoldenI18nTests: XCTestCase {
    static let cases = try! Golden.load("i18n")

    func testIsRtl() {
        var r = Replay()
        r.run(Self.cases, "isRtl") { c in (.bool(I18n.isRtl(str(c.args[0])!)), c.result!) }
        r.assertClean("isRtl", minimum: 9)
    }

    func testPickLocale() {
        var r = Replay()
        r.run(Self.cases, "pickLocale") { c in
            let nav = c.args.count > 1 ? (c.args[1].arrayValue ?? []).compactMap { $0.stringValue } : []
            return (.string(I18n.pickLocale(str(c.args[0]), nav)), c.result!)
        }
        r.assertClean("pickLocale", minimum: 37)
    }

    func testValidateCatalog() {
        var r = Replay()
        r.run(Self.cases, "validateCatalog") { c in
            let ref = c.args.count > 1 ? I18n.parseReference(c.args[1]) : I18n.english
            let (cat, dropped) = I18n.validateCatalog(c.args[0], against: ref)
            var members: [JSONMember] = []
            for (k, v) in cat {
                switch v {
                case .text(let s): members.append(.init(key: k, value: .string(s)))
                case .plural(let f): members.append(.init(key: k, value: .object(f.map { .init(key: $0.key, value: .string($0.value)) })))
                }
            }
            // The golden file writes objects with sorted keys, so the order in which the JavaScript saw the dropped keys is lost: compare as a set.
            let want = c.result!
            let wantDropped = JSONValue.array((want["dropped"]?.arrayValue ?? []).compactMap { $0.stringValue }.sorted().map { .string($0) })
            return (.obj(["catalog": .object(members), "dropped": .array(dropped.sorted().map { .string($0) })]), .obj(["catalog": want["catalog"] ?? .null, "dropped": wantDropped]))
        }
        r.assertClean("validateCatalog", minimum: 30)
    }
}

final class GoldenVoiceTests: XCTestCase {
    static let cases = try! Golden.load("voice")

    func testChunkText() {
        var r = Replay()
        r.run(Self.cases, "chunkText") { c in (.array(VoiceText.chunkText(str(c.args[0]), str(c.args[1]) ?? "").map { .string($0) }), c.result!) }
        r.assertClean("chunkText", minimum: 230)
    }

    func testSpeechTag() {
        var r = Replay()
        r.run(Self.cases, "speechTag") { c in
            (.string(VoiceText.speechTag(str(c.args[0]), str(c.args[1]) ?? "", c.args.count > 2 ? (str(c.args[2]) ?? "") : "")), c.result!)
        }
        r.assertClean("speechTag", minimum: 120)
    }

    func testValidSpeechLang() {
        var r = Replay()
        r.run(Self.cases, "validSpeechLang") { c in (.string(VoiceText.validSpeechLang(str(c.args[0]))), c.result!) }
        r.assertClean("validSpeechLang", minimum: 35)
    }
}

final class GoldenProvidersTests: XCTestCase {
    static let cases = try! Golden.load("providers")

    func testEgress() {
        var r = Replay()
        r.run(Self.cases, "egress") { c in
            let camera = c.args.count > 2 ? (c.args[2]["camera"]?.boolValue ?? false) : false
            return (.string(Providers.egress(str(c.args[0])!, str(c.args[1])!, camera: camera)), c.result!)
        }
        r.assertClean("egress", minimum: 36)
    }

    func testIsLocalUrl() {
        var r = Replay()
        r.run(Self.cases, "isLocalUrl") { c in (.bool(Providers.isLocalUrl(str(c.args[0])!)), c.result!) }
        r.assertClean("isLocalUrl", minimum: 14)
    }

    func testProviderHost() {
        var r = Replay()
        r.run(Self.cases, "providerHost") { c in (.string(Providers.providerHost(str(c.args[0])!, str(c.args[1])!)), c.result!) }
        r.assertClean("providerHost", minimum: 112)
    }

    func testProviderLabel() {
        var r = Replay()
        r.run(Self.cases, "providerLabel") { c in (.string(Providers.label(str(c.args[0])!)), c.result!) }
        r.assertClean("providerLabel", minimum: 9)
    }

    func testRedact() {
        var r = Replay()
        r.run(Self.cases, "redact") { c in (.string(Providers.redact(str(c.args[0]), str(c.args[1]))), c.result!) }
        r.assertClean("redact", minimum: 22)
    }

    func testSafeHost() {
        var r = Replay()
        r.run(Self.cases, "safeHost") { c in (.string(Providers.safeHost(str(c.args[0])!)), c.result!) }
        r.assertClean("safeHost", minimum: 14)
    }

    func testSpeedHints() {
        var r = Replay()
        r.run(Self.cases, "speedHints") { c in
            let hints = Providers.speedHints(str(c.args[0])!, str(c.args[1])!)
            let json: JSONValue = .object(hints.map { .init(key: $0.key, value: $0.value ?? .obj(["$u": .number(1)])) })
            return (json, c.result!)
        }
        r.assertClean("speedHints", minimum: 60)
    }
}

/// Every function the golden manifest lists for a module GuideCore claims is either replayed here or named as not claimed.
final class GoldenManifestTests: XCTestCase {
    static let replayed: [String: Set<String>] = [
        "commands": ["LineParser", "cleanLine", "normalizeKey", "parseAll", "parseLine", "quote", "takeQuoted", "targetPoint"],
        "textnorm": ["displayText", "showBidi"],
        "prompt": ["formatElements", "languageRule", "omitElementTable", "systemPrompt", "turnMessage"],
        "i18n": ["isRtl", "pickLocale", "validateCatalog"],
        "voice": ["chunkText", "speechTag", "validSpeechLang"],
        "providers": ["egress", "isLocalUrl", "providerHost", "providerLabel", "redact", "safeHost", "speedHints"],
    ]

    func testPortedJsonMatchesWhatIsReplayed() throws {
        let ported = try JSONParser.parse(try Repo.read("ios/Packages/GuideCore/ported.json")).value
        var claimed: [String: Set<String>] = [:]
        for m in ported["modules"]?.members ?? [] { claimed[m.key] = Set((m.value.arrayValue ?? []).compactMap { $0.stringValue }) }
        XCTAssertEqual(claimed, Self.replayed, "ported.json and the replay tests disagree")
    }

    func testEveryManifestFunctionOfAClaimedModuleIsClaimedOrNamedNotClaimed() throws {
        let manifest = try Golden.manifest()
        let ported = try JSONParser.parse(try Repo.read("ios/Packages/GuideCore/ported.json")).value
        for (module, claimed) in Self.replayed {
            let listed = Set((manifest["modules"]?[module]?["functions"]?.members ?? []).map { $0.key })
            let not = Set((ported["notClaimed"]?[module]?.arrayValue ?? []).compactMap { $0.stringValue })
            XCTAssertEqual(listed, claimed.union(not), "\(module): the manifest lists functions that are neither replayed nor named in notClaimed (or the reverse)")
            // the replay saw every case of each claimed function except those with a lone surrogate
            let cases = try Golden.load(module)
            let byFn = Dictionary(grouping: cases.filter { claimed.contains($0.function) }, by: { $0.function })
            for fn in claimed {
                XCTAssertEqual(byFn[fn]?.count, Int(manifest["modules"]?[module]?["functions"]?[fn]?.numberValue ?? -1), "\(module).\(fn) case count")
            }
        }
    }

    func testLoneSurrogateSkipsAreExactlyTheKnownOnes() throws {
        // A Swift String cannot hold half of a surrogate pair, so these recorded inputs (hostile strings) cannot be replayed.
        // The count is pinned: a new skip means the corpus changed and this needs a look.
        var skipped: [String: Int] = [:]
        for module in Self.replayed.keys {
            skipped[module] = try Golden.load(module).filter { $0.hasLoneSurrogate }.count
        }
        XCTAssertEqual(skipped, ["commands": 6, "textnorm": 24, "prompt": 3, "i18n": 0, "voice": 3, "providers": 0])
    }
}
