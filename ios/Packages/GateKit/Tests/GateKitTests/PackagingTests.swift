import XCTest
import GuideCore
@testable import GateKit

/// Rules about what may import what. They read the sources as text, so they run on Linux and on the Mac.
final class PackagingTests: XCTestCase {
    func swiftFiles(_ rel: String) -> [(path: String, text: String)] {
        let base = Repo.root.appendingPathComponent(rel)
        guard let e = FileManager.default.enumerator(at: base, includingPropertiesForKeys: nil) else { return [] }
        return e.compactMap { $0 as? URL }.filter { $0.pathExtension == "swift" }.compactMap { u in (try? String(contentsOf: u, encoding: .utf8)).map { (u.path, $0) } }
    }
    func imports(_ t: String) -> Set<String> {
        Set(t.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }.filter { $0.hasPrefix("import ") }.map { String($0.dropFirst(7)).trimmingCharacters(in: .whitespaces) })
    }

    func testGateKitImportsFoundationAndGuideCoreOnly() {
        let files = swiftFiles("ios/Packages/GateKit/Sources")
        XCTAssertGreaterThan(files.count, 25)
        for f in files { XCTAssertTrue(imports(f.text).isSubset(of: ["Foundation", "GuideCore"]), "\(f.path): \(imports(f.text))") }
    }

    func testNoVisionInAnyExtensionOrInTheGuideApp() {
        for dir in ["Broadcast", "Share", "Widgets", "Shared", "App"] {
            for f in swiftFiles("ios/\(dir)") {
                XCTAssertFalse(imports(f.text).contains("Vision"), "\(f.path) imports Vision: only ios/Controller may (spec 9.2: never in the broadcast extension)")
                XCTAssertFalse(imports(f.text).contains("GateKit"), "\(f.path) imports GateKit: the guide app does not link the controller")
                XCTAssertFalse(imports(f.text).contains("CoreBluetooth"), f.path)
            }
        }
    }

    func testVisionIsImportedByTheControllerFolderAlone() {
        let withVision = swiftFiles("ios").filter { imports($0.text).contains("Vision") }.map { $0.path.replacingOccurrences(of: Repo.root.path + "/", with: "") }
        XCTAssertEqual(withVision, ["ios/Controller/VisionOcrReader.swift"])
    }

    func testTheControllerFolderIsInTheTestBundleOnlyAndGateKitIsLinkedThereOnly() throws {
        let yml = try Repo.text("ios/project.yml")
        let sections = yml.components(separatedBy: "\n  Updraft")
        XCTAssertTrue(yml.contains("  GateKit:\n    path: Packages/GateKit"))
        for s in sections.dropFirst() {
            let name = s.prefix { $0 != ":" }
            let controller = s.contains("path: Controller"), gate = s.contains("package: GateKit")
            if name == "Tests" { XCTAssertTrue(controller && gate, "the test bundle compiles Controller and links GateKit") }
            else if name.hasPrefix("Controller") { /* phase I14: the separate controller app and its extensions; ios-validate check 6 holds the line */ }
            else { XCTAssertFalse(controller, "Updraft\(name) compiles Controller"); XCTAssertFalse(gate, "Updraft\(name) links GateKit") }
        }
    }

    func testTheWorkflowRunsBothPackages() throws {
        let wf = try Repo.text(".github/workflows/ios.yml")
        XCTAssertTrue(wf.contains("working-directory: ios/Packages/GuideCore"))
        XCTAssertTrue(wf.contains("working-directory: ios/Packages/GateKit"))
    }

    func testTheGoNoGoReportTemplateHasAllNineTestsEachWithAPassRule() throws {
        let doc = try Repo.text("docs/IPHONE-GO-NO-GO-REPORT.md")
        let rows = doc.split(separator: "\n").filter { $0.hasPrefix("| ") && $0.dropFirst(2).first?.isNumber == true }
        XCTAssertEqual(rows.count, 9)
        for (i, r) in rows.enumerated() {
            let cells = r.split(separator: "|", omittingEmptySubsequences: false).map { $0.trimmingCharacters(in: .whitespaces) }
            XCTAssertEqual(cells[1], "\(i + 1)")
            XCTAssertGreaterThan(cells[5].count, 20, "test \(i + 1) needs a pass rule")
        }
        XCTAssertTrue(doc.contains("Test 2 or test 4 fails: the controller is not shipped"))
    }

    func testTheSelfTestIsCheckedWithTheSameCodeAsTheGoldens() {
        XCTAssertEqual(Set(SelfTest.cases.map(\.name)).isSubset(of: Set(CaseRunner.functions)), true)
    }
}
