import XCTest
@testable import GuideCore
@testable import GateKit
@testable import ControllerKit

/// The shared cross-platform workflow fixtures (shared/fixtures/workflows, docs/NATIVE-APPS-SPEC.md 4.11), read in place from the checkout.
/// The Android codec runs the same files (WorkflowFixturesTest); both must write byte-identical canonical JSON and refuse the same files.
final class WorkflowFixturesTests: XCTestCase {
    static let dir: URL = {
        var u = URL(fileURLWithPath: #filePath)
        for _ in 0..<6 { u.deleteLastPathComponent() } // file, ControllerKitTests, Tests, ControllerKit, Packages, ios
        return u.appendingPathComponent("shared/fixtures/workflows")
    }()

    /// Cases where the Swift codec and the fixture disagree and the fixture is the one at fault, as "file#index". Pinned: the list cannot grow
    /// without this test failing, and a listed case that starts to match fails too (remove it). See the report of the phase that added this.
    static let knownDivergences: Set<String> = []
    static let pinnedDivergenceCount = 0

    var diverged: [String] = []

    func cases(_ file: String) throws -> [JSONValue] {
        let bytes = Array(try Data(contentsOf: Self.dir.appendingPathComponent(file)))
        let v = try JSONParser.parse(bytes).value
        let c = try XCTUnwrap(v["cases"]?.arrayValue, file)
        XCTAssertFalse(c.isEmpty)
        return c
    }

    /// Records a mismatch: a known divergence is counted, any other is a failure.
    func check(_ ok: Bool, _ id: String, _ detail: @autoclosure () -> String, file: StaticString = #filePath, line: UInt = #line) {
        if ok { if Self.knownDivergences.contains(id) { XCTFail("\(id) is listed as a divergence but now matches", file: file, line: line) }; return }
        if Self.knownDivergences.contains(id) { diverged.append(id) } else { XCTFail("\(id): \(detail())", file: file, line: line) }
    }

    func workflow(_ v: JSONValue) -> Workflow {
        Workflow(id: v["id"]?.stringValue ?? "", name: v["name"]?.stringValue ?? "", createdAt: Int(v["createdAt"]?.numberValue ?? 0),
                 imported: v["imported"]?.boolValue ?? false, platform: WorkflowPlatform(rawValue: v["platform"]?.stringValue ?? "") ?? .ios,
                 inputs: (v["inputs"]?.arrayValue ?? []).map { WorkflowInput(key: $0["key"]?.stringValue ?? "", label: $0["label"]?.stringValue ?? "") },
                 steps: (v["steps"]?.arrayValue ?? []).map { WorkflowStep(app: $0["app"]?.stringValue ?? "", line: $0["line"]?.stringValue ?? "") })
    }

    /// `canonical` text and `refused` must be exclusive and one must be there.
    func expectation(_ c: JSONValue, _ id: String) -> (canonical: String?, refused: Bool) {
        let canonical = c["canonical"]?.stringValue
        let refused = c["refused"]?.boolValue ?? false
        XCTAssertTrue((canonical != nil) != refused, "\(id): needs exactly one of canonical, refused")
        return (canonical, refused)
    }

    func testLines() throws {
        let cs = try cases("lines.json"); var n = 0
        for (i, c) in cs.enumerated() {
            let id = "lines#\(i)"; n += 1
            let line = try XCTUnwrap(c["line"]?.stringValue, id)
            let w = Workflow(id: "wf-1", name: "Test", createdAt: 1_700_000_000_000, platform: .ios, inputs: [WorkflowInput(key: "name", label: "Name")], steps: [WorkflowStep(app: "notes", line: line)])
            let (canonical, refused) = expectation(c, id)
            switch WorkflowCodec.validate(w) {
            case .failure(let e): check(refused, id, "refused (\(e.message)) but expected \(canonical ?? "?") for \(line.debugDescription)")
            case .success(let v):
                let got = v.steps.first?.line
                check(!refused && got == canonical, id, "got \(got.debugDescription), expected \(canonical?.debugDescription ?? "refusal") for \(line.debugDescription)")
                // the canonical form is a fixed point
                if let canonical, got == canonical {
                    var again = w; again.steps = [WorkflowStep(app: "notes", line: canonical)]
                    if case .success(let a) = WorkflowCodec.validate(again) { XCTAssertEqual(a.steps.first?.line, canonical, "\(id): not a fixed point") } else { XCTFail("\(id): canonical form refused") }
                }
            }
        }
        XCTAssertEqual(n, cs.count)
    }

    func testWorkflows() throws {
        for (i, c) in try cases("workflows.json").enumerated() {
            let id = "workflows#\(i)"
            let w = workflow(try XCTUnwrap(c["workflow"], id))
            let (canonical, refused) = expectation(c, id)
            switch WorkflowCodec.validate(w) {
            case .failure(let e): check(refused, id, "refused (\(e.message)) but expected a file")
            case .success(let v):
                let text = WorkflowCodec.encode(v)
                check(!refused && text == canonical, id, "got \(text), expected \(canonical ?? "refusal")")
                if text == canonical, case .success(let back) = WorkflowCodec.decodeStored(text) {
                    XCTAssertEqual(back, v, "\(id): decodeStored")
                    XCTAssertEqual(WorkflowCodec.encode(back), text, "\(id): re-encode")
                } else if text == canonical { XCTFail("\(id): decodeStored refused its own file") }
            }
        }
    }

    func testImports() throws {
        for (i, c) in try cases("imports.json").enumerated() {
            let id = "imports#\(i)"
            var input = try XCTUnwrap(c["input"]?.stringValue, id)
            if let pad = c["padTo"]?.numberValue {
                let missing = Int(pad) - input.utf8.count
                XCTAssertGreaterThanOrEqual(missing, 0, id)
                input += String(repeating: " ", count: max(0, missing))
            }
            let newId = try XCTUnwrap(c["newId"]?.stringValue, id), now = Int(try XCTUnwrap(c["nowMs"]?.numberValue, id))
            let (canonical, refused) = expectation(c, id)
            switch WorkflowCodec.decodeImport(input, newId: newId, nowMs: now) {
            case .failure(let e): check(refused, id, "refused (\(e.message)) but expected a file")
            case .success(let w):
                let text = WorkflowCodec.encode(w)
                check(!refused && text == canonical && w.imported && w.id == newId, id, "got \(text), expected \(canonical ?? "refusal")")
            }
        }
    }

    func testValues() throws {
        let w = Workflow(id: "wf-1", name: "Test", createdAt: 1_700_000_000_000, platform: .ios, inputs: [WorkflowInput(key: "name", label: "Name")], steps: [WorkflowStep(app: "notes", line: "type \"{{name}}\"")])
        for (i, c) in try cases("values.json").enumerated() {
            let id = "values#\(i)"
            let vals = Dictionary(uniqueKeysWithValues: (try XCTUnwrap(c["values"]?.members, id)).map { ($0.key, $0.value.stringValue ?? "") })
            let refused = c["refused"]?.boolValue ?? false
            let expected = c["result"]?.members.map { Dictionary(uniqueKeysWithValues: $0.map { ($0.key, $0.value.stringValue ?? "") }) }
            XCTAssertTrue((expected != nil) != refused, id)
            switch WorkflowCodec.checkValues(w, vals) {
            case .failure(let e): check(refused, id, "refused (\(e.message)) but expected \(expected ?? [:])")
            case .success(let r): check(!refused && r == expected, id, "got \(r), expected \(expected.map { "\($0)" } ?? "refusal")")
            }
        }
    }

    func testSubstitute() throws {
        for (i, c) in try cases("substitute.json").enumerated() {
            let id = "substitute#\(i)"
            let vals = Dictionary(uniqueKeysWithValues: (try XCTUnwrap(c["values"]?.members, id)).map { ($0.key, $0.value.stringValue ?? "") })
            let got = Placeholders.substitute(try XCTUnwrap(c["template"]?.stringValue, id), vals)
            let expected = try XCTUnwrap(c["expected"]?.stringValue, id)
            check(got == expected, id, "got \(got.debugDescription), expected \(expected.debugDescription)")
        }
    }

    /// Runs last (alphabetical): the divergences seen across the files are exactly the pinned ones.
    func testZZPinnedDivergences() throws {
        try testLines(); try testWorkflows(); try testImports(); try testValues(); try testSubstitute()
        XCTAssertEqual(Set(diverged), Self.knownDivergences)
        XCTAssertEqual(Self.knownDivergences.count, Self.pinnedDivergenceCount)
    }
}
