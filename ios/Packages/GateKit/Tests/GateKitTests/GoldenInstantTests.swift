import XCTest
import GuideCore
@testable import GateKit

/// Replays `instant.jsonl`: the recorded sessions of `InstantMatcher` (constructor, then the ordered calls with a pinned clock) and the two
/// pure functions. 100%, no divergence.
final class GoldenInstantTests: XCTestCase {
    static let cases = try! Golden.load("instant")

    func testSessions() throws {
        var checked = 0, calls = 0
        var failures: [String] = []
        for c in Self.cases where c.session {
            var clock = 0.0
            let m = InstantMatcher(now: { clock })
            for call in c.calls {
                clock = call["t"]?.numberValue ?? 0
                let a = call["a"]?.arrayValue ?? []
                let phrase = str(a.first)
                let size = ScreenSize(width: a.count > 1 ? a[1]["width"]?.numberValue ?? 360 : 360, height: a.count > 1 ? a[1]["height"]?.numberValue ?? 640 : 640)
                let opts = a.count > 2 ? a[2] : nil
                let langs = opts?["langs"]?.arrayValue?.compactMap { $0.stringValue }
                let got: String?
                switch call["f"]?.stringValue {
                case "match": got = m.match(phrase, screen: size, langs: langs)
                case "matchEarly": got = m.matchEarly(phrase, screen: size, langs: langs, peek: opts?["peek"]?.boolValue == true)
                default: XCTFail("unknown call"); continue
                }
                let want = call["r"]
                let wantText = want?.stringValue
                if got != wantText || (want != nil && !(want!.isNull) && want?.stringValue == nil) {
                    failures.append("#\(c.line) \(c.hash) \(call["f"]?.stringValue ?? "") \(a.first?.serialized() ?? "") \(opts?.serialized() ?? ""): expected \(want?.serialized() ?? "?") got \(got.map { jsonQuote($0) } ?? "null")")
                }
                calls += 1
            }
            let want = c.state?["lastScroll"]
            let got: JSONValue = m.lastScroll.map { .obj(["dy": .number(Double($0.dy)), "at": .number($0.at)]) } ?? .null
            if got.canonical() != (want ?? .null).canonical() { failures.append("#\(c.line) \(c.hash) state: expected \(want?.serialized() ?? "null") got \(got.serialized())") }
            checked += 1
        }
        XCTAssertTrue(failures.isEmpty, "\(failures.count) of \(calls) calls differ:\n" + failures.prefix(10).joined(separator: "\n"))
        XCTAssertGreaterThanOrEqual(checked, 4000)
        XCTAssertGreaterThanOrEqual(calls, 4300)
    }

    func testAsciiDigits() { var r = Replay(); r.run(Self.cases, "asciiDigits") { c in (.string(asciiDigits(str(c.args[0]) ?? "")), c.result!) }; r.assertClean("asciiDigits", minimum: 1) }

    func testGrammarOrder() {
        var r = Replay()
        r.run(Self.cases, "grammarOrder") { c in (.array(grammarOrder(c.args.first?.arrayValue?.compactMap { $0.stringValue }).map { .string($0) }), c.result!) }
        r.assertClean("grammarOrder", minimum: 3)
    }
}
