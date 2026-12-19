import Foundation
import XCTest
import GuideCore
@testable import GateKit

/// Paths in the checkout. The golden files are read from `shared/golden` (they are not copied into the package).
enum Repo {
    static let root: URL = {
        var u = URL(fileURLWithPath: #filePath)
        for _ in 0..<6 { u.deleteLastPathComponent() } // file, GateKitTests, Tests, GateKit, Packages, ios
        return u
    }()
    static let golden = root.appendingPathComponent("shared/golden")
    static let sharedData = root.appendingPathComponent("shared/data")
    static func read(_ rel: String) throws -> [UInt8] { Array(try Data(contentsOf: root.appendingPathComponent(rel))) }
    static func text(_ rel: String) throws -> String { String(decoding: try read(rel), as: UTF8.self) }
    static func json(_ rel: String) throws -> JSONValue { try JSONParser.parse(try read(rel)).value }
}

/// One line of a `.jsonl` golden file.
struct GoldenCase {
    let module: String
    let function: String
    let hash: String
    let args: [JSONValue]
    /// `nil` when the result was `undefined`.
    let result: JSONValue?
    let session: Bool
    let calls: [JSONValue]
    let state: JSONValue?
    /// The clock the exporter pinned for the case (functions that read it).
    let now: Double?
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
                                      args: v["a"]?.arrayValue ?? [], result: undefined ? nil : r, session: v["k"]?.stringValue == "session",
                                      calls: v["calls"]?.arrayValue ?? [], state: v["state"], now: v["now"]?.numberValue ?? v["now"]?.stringValue.flatMap(Double.init),
                                      hasLoneSurrogate: lone, line: line))
            }
            start = end + 1
        }
        return out
    }

    static func manifest() throws -> JSONValue { try Repo.json("shared/golden/manifest.json") }
}

func isUndefined(_ v: JSONValue?) -> Bool { v == nil || (v?.members?.count == 1 && v?["$u"] != nil) }
func str(_ v: JSONValue?) -> String? { isUndefined(v) ? nil : v?.stringValue }

/// Replays cases, collects the lines that differ, and checks that enough cases ran.
struct Replay {
    var replayed = 0
    var skippedLone = 0
    var failures: [String] = []

    mutating func run(_ cases: [GoldenCase], _ fn: String, _ body: (GoldenCase) throws -> (JSONValue, JSONValue)) {
        for c in cases where c.function == fn {
            if c.hasLoneSurrogate { skippedLone += 1; continue }
            do {
                let (got, want) = try body(c)
                replayed += 1
                if got.canonical() != want.canonical() { failures.append("#\(c.line) \(c.hash) \(String(describing: c.args.map { $0.serialized().prefix(160) })): expected \(want.serialized().prefix(300)) got \(got.serialized().prefix(300))") }
            } catch { failures.append("#\(c.line) \(c.hash) threw \(error)") }
        }
    }

    func assertClean(_ name: String, minimum: Int, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(failures.isEmpty, "\(name): \(failures.count) of \(replayed) cases differ:\n" + failures.prefix(8).joined(separator: "\n"), file: file, line: line)
        XCTAssertGreaterThanOrEqual(replayed, minimum, "\(name) replayed too few cases", file: file, line: line)
    }
}
