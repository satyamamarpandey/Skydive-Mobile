import Foundation
import XCTest
@testable import GuideCore

/// Paths in the checkout. The golden files are read from `shared/golden` (they are not copied into the package).
enum Repo {
    static let root: URL = {
        var u = URL(fileURLWithPath: #filePath)
        for _ in 0..<6 { u.deleteLastPathComponent() } // file, GuideCoreTests, Tests, GuideCore, Packages, ios
        return u
    }()
    static let golden = root.appendingPathComponent("shared/golden")
    static let sharedData = root.appendingPathComponent("shared/data")
    static let packageRoot = root.appendingPathComponent("ios/Packages/GuideCore")
    static func read(_ rel: String) throws -> [UInt8] { Array(try Data(contentsOf: root.appendingPathComponent(rel))) }
}

/// One line of a `.jsonl` golden file.
struct GoldenCase {
    let module: String
    let function: String
    let hash: String
    let args: [JSONValue]
    /// `nil` when the call threw or the result was `undefined`.
    let result: JSONValue?
    let isUndefinedResult: Bool
    let session: Bool
    let calls: [JSONValue]
    let state: JSONValue?
    /// The line holds a lone surrogate, which a Swift `String` cannot represent. Such a case cannot be replayed.
    let hasLoneSurrogate: Bool
    let line: Int
}

enum Golden {
    static func load(_ module: String) throws -> [GoldenCase] {
        let bytes = Array(try Data(contentsOf: Repo.golden.appendingPathComponent("\(module).jsonl")))
        var out: [GoldenCase] = []
        var start = 0
        var line = 0
        while start < bytes.count {
            var end = start
            while end < bytes.count, bytes[end] != 0x0A { end += 1 }
            if end > start {
                line += 1
                let (v, lone) = try JSONParser.parse(Array(bytes[start..<end]))
                let r = v["r"]
                let undefined = r?["$u"] != nil && r?.members?.count == 1
                out.append(GoldenCase(module: v["m"]?.stringValue ?? "", function: v["f"]?.stringValue ?? "", hash: v["h"]?.stringValue ?? "",
                                      args: v["a"]?.arrayValue ?? [], result: undefined ? nil : r, isUndefinedResult: undefined,
                                      session: v["k"]?.stringValue == "session", calls: v["calls"]?.arrayValue ?? [], state: v["state"],
                                      hasLoneSurrogate: lone, line: line))
            }
            start = end + 1
        }
        return out
    }

    static func manifest() throws -> JSONValue { try JSONParser.parse(try Repo.read("shared/golden/manifest.json")).value }
}

/// `undefined` in a golden argument.
func isUndefined(_ v: JSONValue?) -> Bool { v == nil || (v?.members?.count == 1 && v?["$u"] != nil) }

func str(_ v: JSONValue?) -> String? { v?.stringValue }

func elements(_ v: JSONValue?) -> [Element]? {
    guard let a = v?.arrayValue else { return nil }
    return a.compactMap { Element(json: $0) }
}

func parseOptions(_ v: JSONValue?) -> ParseOptions {
    var o = ParseOptions()
    if let e = v?["elements"] { o.elements = elements(e) }
    if let b = v?["bounds"], let w = b["width"]?.numberValue, let h = b["height"]?.numberValue { o.bounds = Bounds(width: w, height: h) }
    return o
}

/// The expected value with every embedded element rewritten the way `Element.json` writes it (a JS element may carry
/// `focused: false`; the port omits false flags).
func normalizeElements(_ v: JSONValue) -> JSONValue {
    switch v {
    case .object(let m) where m.count == 1 && m[0].key == "$n": // the recorder writes -0 and NaN as {"$n": "..."}
        return m[0].value.stringValue == "-0" ? .number(-0.0) : v
    case .array(let a): return .array(a.map(normalizeElements))
    case .object(let m):
        return .object(m.map { mem in
            if mem.key == "element", let e = Element(json: mem.value) { return JSONMember(key: "element", value: e.json) }
            return JSONMember(key: mem.key, value: normalizeElements(mem.value))
        })
    default: return v
    }
}

func parsedJSON(_ p: ParsedLine?) -> JSONValue { p?.json ?? .null }

func command(from json: JSONValue) -> Command? {
    guard let vname = json["verb"]?.stringValue, let verb = Verb(rawValue: vname), let a = json["args"] else { return nil }
    var args = CommandArgs()
    if let e = a["element"] { args.element = Element(json: e) }
    args.x = a["x"]?.numberValue; args.y = a["y"]?.numberValue; args.x2 = a["x2"]?.numberValue; args.y2 = a["y2"]?.numberValue
    args.w = a["w"]?.numberValue; args.h = a["h"]?.numberValue; args.r = a["r"]?.numberValue
    args.dx = a["dx"]?.numberValue; args.dy = a["dy"]?.numberValue; args.k = a["k"]?.numberValue; args.ms = a["ms"]?.numberValue
    args.text = a["text"]?.stringValue; args.name = a["name"]?.stringValue; args.key = a["key"]?.stringValue; args.label = a["label"]?.stringValue
    args.keep = a["keep"]?.boolValue
    return Command(verb: verb, args: args, raw: json["raw"]?.stringValue ?? "", index: json["index"]?.numberValue.map { Int($0) })
}

func turnInput(_ v: JSONValue) -> TurnInput {
    func strings(_ k: String) -> [String] {
        (v[k]?.arrayValue ?? []).map { e in
            switch e { case .string(let s): return s; case .number(let n): return jsNumberString(n); case .null: return ""; default: return "" }
        }
    }
    let s = v["screen"]
    let kind: ScreenInfo.Kind = s?["kind"]?.stringValue == "photo" ? .photo : .phone
    let screen = ScreenInfo(kind: kind, width: s?["width"]?.numberValue ?? .nan, height: s?["height"]?.numberValue ?? .nan, app: s?["app"]?.stringValue ?? "",
                            blocked: s?["blocked"]?.boolValue ?? false, redacted: s?["redacted"]?.boolValue ?? false, elements: elements(s?["elements"]))
    return TurnInput(task: v["task"]?.stringValue ?? "", screen: screen, turn: Int(v["turn"]?.numberValue ?? 0), results: strings("results"), notes: strings("notes"),
                     language: v["language"]?.stringValue ?? "", access: v["access"]?.stringValue ?? "", photoApp: v["photoApp"]?.stringValue ?? "")
}

/// Replays cases through `body`, collecting mismatches; fails with the first few.
struct Replay {
    var replayed = 0
    var skippedLone = 0
    var failures: [String] = []

    mutating func run(_ cases: [GoldenCase], _ fn: String, file: StaticString = #filePath, line: UInt = #line, _ body: (GoldenCase) throws -> (actual: JSONValue, expected: JSONValue)?) {
        for c in cases where c.function == fn && !c.session {
            if c.hasLoneSurrogate { skippedLone += 1; continue }
            do {
                guard let (actual, expected) = try body(c) else { continue }
                replayed += 1
                if actual.canonical() != expected.canonical() {
                    failures.append("\(fn) #\(c.line) h=\(c.hash): got \(actual.serialized().prefix(160)) want \(expected.serialized().prefix(160)) args \(JSONValue.array(c.args).serialized().prefix(160))")
                }
            } catch { failures.append("\(fn) #\(c.line): threw \(error)") }
        }
    }

    func assertClean(_ name: String, minimum: Int, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(failures.isEmpty, "\(name): \(failures.count) of \(replayed + failures.count) cases differ:\n" + failures.prefix(8).joined(separator: "\n"), file: file, line: line)
        XCTAssertGreaterThanOrEqual(replayed, minimum, "\(name) replayed too few cases", file: file, line: line)
    }
}
