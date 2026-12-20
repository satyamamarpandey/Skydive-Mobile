import XCTest
@testable import GuideCore
@testable import GateKit
@testable import ControllerKit

/// The workflow format of docs/NATIVE-APPS-SPEC.md 4.11 (phase I15): limits, canonical form, `{{inputs}}`, import and export, the library.
final class WorkflowFormatTests: XCTestCase {
    func wf(_ steps: [(String, String)], inputs: [(String, String)] = [], name: String = "Test", id: String = "wf-1", imported: Bool = false) -> Workflow {
        Workflow(id: id, name: name, createdAt: 1_700_000_000_000, imported: imported, platform: .ios, inputs: inputs.map { WorkflowInput(key: $0.0, label: $0.1) }, steps: steps.map { WorkflowStep(app: $0.0, line: $0.1) })
    }
    func ok(_ w: Workflow, file: StaticString = #filePath, line: UInt = #line) -> Workflow? {
        switch WorkflowCodec.validate(w) { case .success(let v): return v; case .failure(let e): XCTFail(e.message, file: file, line: line); return nil }
    }
    func bad(_ w: Workflow, file: StaticString = #filePath, line: UInt = #line) {
        if case .success = WorkflowCodec.validate(w) { XCTFail("should be refused: \(w.steps.map(\.line))", file: file, line: line) }
    }
    func line(_ l: String) -> Workflow { wf([("notes", l)], inputs: [("name", "Name")]) }

    func testACanonicalWorkflowRoundTripsAndWritesMembersInTheSpecOrder() throws {
        let w = try XCTUnwrap(ok(wf([("notes", "tap \"Search\""), ("notes", "type \"hi {{name}}\"")], inputs: [("name", "Name")])))
        let text = WorkflowCodec.encode(w)
        XCTAssertTrue(text.hasPrefix("{\"id\":\"wf-1\",\"v\":1,\"name\":\"Test\",\"createdAt\":1700000000000,\"imported\":false,\"platform\":\"ios\",\"inputs\":[{\"key\":\"name\",\"label\":\"Name\"}],\"steps\":[{\"app\":\"notes\",\"line\":"), text)
        guard case .success(let back) = WorkflowCodec.decodeStored(text) else { return XCTFail("decode") }
        XCTAssertEqual(back, w)
        XCTAssertEqual(WorkflowCodec.encode(back), text)
    }

    func testAtMostFortyStepsAndAtLeastOne() {
        XCTAssertNotNil(ok(wf(Array(repeating: ("notes", "tap \"A\""), count: 40))))
        bad(wf(Array(repeating: ("notes", "tap \"A\""), count: 41)))
        bad(wf([]))
    }

    func testAtMostFiveInputsWithValidUniqueKeys() {
        XCTAssertNotNil(ok(wf([("notes", "tap \"A\"")], inputs: (1...5).map { ("k\($0)", "L\($0)") })))
        bad(wf([("notes", "tap \"A\"")], inputs: (1...6).map { ("k\($0)", "L\($0)") }))
        for k in ["Name", "1a", "a-b", "", String(repeating: "a", count: 21), "é"] { bad(wf([("notes", "tap \"A\"")], inputs: [(k, "L")])) }
        XCTAssertNotNil(ok(wf([("notes", "tap \"A\"")], inputs: [("a_1", "L"), (String(repeating: "b", count: 20), "M")])))
        bad(wf([("notes", "tap \"A\"")], inputs: [("a", "L"), ("a", "M")]))
        bad(wf([("notes", "tap \"A\"")], inputs: [("a", String(repeating: "x", count: 41))]))
    }

    func testLinesAreAtMost300CharactersAndNamesAtMost40() {
        bad(wf([("notes", "type \"" + String(repeating: "a", count: 300) + "\"")]))
        XCTAssertNotNil(ok(wf([("notes", "type \"" + String(repeating: "a", count: 290) + "\"")])))
        bad(wf([("notes", "tap \"A\"")], name: String(repeating: "n", count: 41)))
        bad(wf([("notes", "tap \"A\"")], name: ""))
        bad(wf([("notes", "tap \"A\"")], name: "bad\u{0007}name"))
        bad(wf([("notes", "tap \"A\"")], name: "a\u{202E}b"))
    }

    func testAnInputMayAppearOnlyInsideTheQuotedTextOfType() {
        XCTAssertNotNil(ok(line("type \"hi {{name}}!\"")))
        for l in ["tap \"{{name}}\"", "open \"{{name}}\"", "waitfor \"{{name}}\" 100", "expect \"{{name}}\"", "press {{name}}", "type {{name}}", "type \"x\" {{name}}", "scroll down {{name}}"] { bad(line(l)) }
    }

    func testAnUndeclaredOrMalformedPlaceholderIsRefused() {
        bad(line("type \"hi {{other}}\""))
        bad(line("type \"hi {{Name}}\""))
        bad(line("type \"hi {{ name }}\""))
        bad(line("type \"hi {{name\""))
        bad(line("type \"hi {{}}\""))
    }

    func testSubstitutionIsOnePassAndOnTheParsedArgument() {
        let tricky = "\" \ntap 1 2\nopen \"Bank\" {{other}}"
        XCTAssertEqual(Placeholders.substitute("a {{name}} b {{other}}", ["name": tricky, "other": "X"]), "a \(tricky) b X")
        let step = StepLine.parse("type \"hello {{name}}\"")
        guard case .success(let l) = step else { return XCTFail() }
        let frame = ScreenFrame(luma: LumaFrame(width: 4, height: 4, pixels: [UInt8](repeating: 0, count: 16), seq: 1, atMs: 0), table: OcrTable(rows: [], frameWidth: 200, frameHeight: 400, truncated: false, direction: .ltr))
        guard case .success(let c) = DriveSession.makeCommand(l, values: ["name": tricky], frame: frame) else { return XCTFail() }
        XCTAssertEqual(c.verb, .type)
        XCTAssertEqual(c.args.text, "hello \(tricky)")
        XCTAssertNil(c.args.element)
    }

    func testInputValuesMustBeOneCleanLineOfAtMost300() {
        let w = wf([("notes", "type \"{{name}}\"")], inputs: [("name", "Name")])
        func check(_ v: String?) -> Result<[String: String], WorkflowError> { WorkflowCodec.checkValues(w, v.map { ["name": $0] } ?? [:]) }
        if case .failure = check("bob") { XCTFail() }
        for v in [nil, "", "   ", "a\nb", "a\u{0000}b", "a\u{200B}b", String(repeating: "x", count: 301)] { if case .success = check(v) { XCTFail("accepted \(String(describing: v))") } }
        if case .success = WorkflowCodec.checkValues(w, ["name": "x", "extra": "y"]) { XCTFail("an input the workflow does not have") }
    }

    func testOnlyTheStepVerbsOfASafeWorkflowAreAccepted() {
        for l in ["tap #3", "tap 10 20", "drag 1 2 3 4", "say \"hi\"", "done", "scroll 1 2 3 4", "press nothing", "look", "point #1", "note \"x\"", "hover", "move 1 2", "tap", "wait", "waitfor", "expect that it loads", "  ", "1234"] { bad(line(l)) }
        for l in ["tap \"A\"", "double \"A\"", "long \"A\"", "focus \"A\"", "click \"A\"", "open \"Notes\"", "launch Notes", "press home", "press recents", "press enter", "scroll down", "scroll up 200", "wait 500", "waitfor \"Done\" 1000", "expect \"Done\"", "type \"x\""] { XCTAssertNotNil(ok(line(l)), l) }
    }

    func testWaitsAreClampedAndWaitForDefaultsToThreeSeconds() {
        XCTAssertEqual(StepLine.parse("waitfor \"x\" 99999"), .success(.waitFor(text: "x", ms: 30_000)))
        XCTAssertEqual(StepLine.parse("waitfor \"x\""), .success(.waitFor(text: "x", ms: 3_000)))
        XCTAssertEqual(StepLine.parse("waitfor \"x\" 250"), .success(.waitFor(text: "x", ms: 250)))
        XCTAssertEqual(StepLine.parse("wait 99999"), .success(.wait(ms: 10_000)))
        if case .failure = StepLine.parse("waitfor \"x\" soon") {} else { XCTFail() }
    }

    func testEveryLineIsWrittenInOneCanonicalForm() throws {
        let w = try XCTUnwrap(ok(wf([("notes", "Click \"Search\""), ("notes", "launch Notes"), ("home", "press   HOME"), ("notes", "waitfor \"x\" 99999"), ("notes", "scroll down")])))
        XCTAssertEqual(w.steps.map(\.line), ["tap \"Search\"", "open \"Notes\"", "press home", "waitfor \"x\" 30000", "scroll down 300"])
        for s in w.steps { XCTAssertEqual(StepLine.parse(s.line).map(\.canonical), .success(s.line)) }
    }

    func testImportMarksImportedMakesANewIdAndRewritesTheLines() throws {
        let file = """
        { "id": "wf-victim", "v": 1, "name": " Hello ", "createdAt": 5, "imported": false, "platform": "ios",
          "inputs": [], "steps": [ { "app": "notes", "line": "launch Notes" } ] }
        """
        guard case .success(let w) = WorkflowCodec.decodeImport(file, newId: "fresh-1", nowMs: 9) else { return XCTFail() }
        XCTAssertEqual(w.id, "fresh-1"); XCTAssertTrue(w.imported); XCTAssertEqual(w.name, "Hello"); XCTAssertEqual(w.steps[0].line, "open \"Notes\"")
        XCTAssertEqual(w.createdAt, 5)
    }

    func testImportRefusesUnknownMembersBigFilesAndWrongShapes() {
        let base = "{\"v\":1,\"name\":\"A\",\"platform\":\"ios\",\"inputs\":[],\"steps\":[{\"app\":\"notes\",\"line\":\"tap \\\"A\\\"\"}]"
        func imp(_ t: String) -> Result<Workflow, WorkflowError> { WorkflowCodec.decodeImport(t, newId: "x1", nowMs: 0) }
        if case .failure = imp(base + "}") { XCTFail("the base file must be fine") }
        let swapped: [String] = [
            base + ",\"run\":true}", "[]", "nope",
            "{\"v\":2" + String(base.dropFirst(6)) + "}",
            base.replacingOccurrences(of: "\"ios\"", with: "\"web\"") + "}",
            base.replacingOccurrences(of: "\"app\":\"notes\"", with: "\"app\":\"notes\",\"allow\":true") + "}",
            base.replacingOccurrences(of: "\"inputs\":[]", with: "\"inputs\":[{\"key\":\"a\"}]") + "}",
        ]
        for t in swapped {
            if case .success = imp(t) { XCTFail("accepted: \(t)") }
        }
        if case .failure(let e) = imp(String(repeating: " ", count: 100_001)) { XCTAssertEqual(e, .tooBig) } else { XCTFail() }
    }

    func testAnImportedAndroidWorkflowStaysAndroidAndNamesItsPackages() throws {
        let file = "{\"v\":1,\"name\":\"A\",\"createdAt\":1,\"platform\":\"android\",\"inputs\":[],\"steps\":[{\"app\":\"com.example.notes\",\"line\":\"tap \\\"A\\\"\"}]}"
        guard case .success(let w) = WorkflowCodec.decodeImport(file, newId: "x1", nowMs: 0) else { return XCTFail() }
        XCTAssertEqual(w.platform, .android); XCTAssertEqual(w.steps[0].app, "com.example.notes")
    }

    func testTheLibraryKeepsAtMostThirtyWorkflows() {
        let lib = WorkflowLibrary(files: MemoryWorkflowFiles(), newId: { UUID().uuidString.lowercased() })
        for i in 0..<30 { if case .failure(let e) = lib.add(name: "W\(i)", inputs: [], steps: [WorkflowStep(app: "notes", line: "tap \"A\"")]) { XCTFail(e.message) } }
        XCTAssertEqual(lib.list().count, 30)
        XCTAssertEqual(lib.add(name: "one more", inputs: [], steps: [WorkflowStep(app: "notes", line: "tap \"A\"")]), .failure(.libraryFull))
        XCTAssertEqual(lib.importFile("{}"), .failure(.libraryFull))
    }

    func testADamagedOrRenamedFileIsNeverAWorkflow() throws {
        let files = MemoryWorkflowFiles()
        let lib = WorkflowLibrary(files: files, newId: { "good-1" })
        guard case .success(let w) = lib.add(name: "A", inputs: [], steps: [WorkflowStep(app: "notes", line: "tap \"A\"")]) else { return XCTFail() }
        XCTAssertEqual(lib.list().count, 1)
        let text = try XCTUnwrap(files.read(w.id))
        files.write("evil-1", text)                                                   // a file whose name is not its id
        files.write("good-1", text.replacingOccurrences(of: "tap \\\"A\\\"", with: "tap #3"))   // a step edited into something the format refuses
        XCTAssertEqual(lib.list().count, 0)
    }

    func testEditingKeepsTheImportedMarkAndExportThenImportKeepsTheSteps() throws {
        var n = 0
        let lib = WorkflowLibrary(files: MemoryWorkflowFiles(), newId: { n += 1; return "id-\(n)" })
        let file = "{\"v\":1,\"name\":\"A\",\"createdAt\":1,\"platform\":\"ios\",\"inputs\":[],\"steps\":[{\"app\":\"notes\",\"line\":\"tap \\\"A\\\"\"}]}"
        guard case .success(let imp) = lib.importFile(file) else { return XCTFail() }
        XCTAssertTrue(imp.imported)
        var edited = imp; edited.imported = false; edited.name = "B"
        guard case .success(let u) = lib.update(edited) else { return XCTFail() }
        XCTAssertTrue(u.imported, "an edit does not make an imported workflow the person's own")
        guard case .success(let again) = lib.importFile(try XCTUnwrap(lib.export(u.id))) else { return XCTFail() }
        XCTAssertEqual(again.steps, u.steps); XCTAssertNotEqual(again.id, u.id)
    }

    func testRecorderRefusesStepsThatCannotBeRepeatedSafely() throws {
        func ran(_ l: String, app: String = "notes", name: String = "") -> RanStep { RanStep(app: app, command: makeCommand(l, elements: [Element(id: 1, role: "text", name: name, x: 0, y: 0, w: 10, h: 10)]), targetName: name) }
        if case .failure(let e) = WorkflowRecorder.steps(from: [ran("tap #1", name: "Save")], task: "save", inputs: []) { XCTFail(e.message) }
        XCTAssertEqual(WorkflowRecorder.steps(from: [ran("tap #1", name: "")], task: "", inputs: []), .failure(.unnamedStep(index: 0, what: "tap")))
        if case .success = WorkflowRecorder.steps(from: [ran("drag 1 2 3 4")], task: "", inputs: []) { XCTFail("drag") }
        if case .success = WorkflowRecorder.steps(from: [RanStep(app: "notes", command: makeCommand("type \"a {{b}}\""), targetName: "")], task: "", inputs: []) { XCTFail("literal {{") }
    }

    func testOnlyTheWordsThePersonSaidCanBecomeAnInput() throws {
        let typed = RanStep(app: "notes", command: makeCommand("type \"hello bob\""), targetName: "")
        guard case .success(let s) = WorkflowRecorder.steps(from: [typed], task: "write hello bob in notes", inputs: [RecordedInput(key: "who", label: "Who", value: "bob")]) else { return XCTFail() }
        XCTAssertEqual(s[0].line, "type \"hello {{who}}\"")
        if case .success = WorkflowRecorder.steps(from: [typed], task: "write hello in notes", inputs: [RecordedInput(key: "who", label: "Who", value: "bob")]) { XCTFail("not in the person's words") }
        if case .success = WorkflowRecorder.steps(from: [typed], task: "bob", inputs: [RecordedInput(key: "who", label: "Who", value: "alice")]) { XCTFail("never typed") }
    }
}
