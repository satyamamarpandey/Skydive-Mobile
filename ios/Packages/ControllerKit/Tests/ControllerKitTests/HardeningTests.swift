import XCTest
import Foundation
@testable import ControllerKit

/// Phase I16 (docs/NATIVE-APPS-SPEC.md 12.4): the controller's submission pack and test documents say what is true, and every invariant H1 to H6 has a
/// test that exists. These read files of the repository (they need a full checkout, like the golden tests).
final class HardeningTests: XCTestCase {
    static let repo = SourceRulesTests.root
    func read(_ rel: String) throws -> String { try String(contentsOf: Self.repo.appendingPathComponent(rel), encoding: .utf8) }

    // MARK: the invariants table

    struct Row { let invariant: String; let file: String; let test: String }
    func rows() throws -> [Row] {
        let t = try read("ios/submission/CONTROLLER-INVARIANTS.md")
        var h = ""; var out: [Row] = []
        for line in t.split(separator: "\n") {
            if line.hasPrefix("## H") { h = String(line.dropFirst(3)) }
            else if line.hasPrefix("- `"), let end = line.dropFirst(3).firstIndex(of: "`") {
                let ref = String(line.dropFirst(3)[..<end]).components(separatedBy: "::")
                if ref.count == 2 { out.append(Row(invariant: h, file: ref[0], test: ref[1])) }
            }
        }
        return out
    }

    func testEveryInvariantH1ToH6HasAtLeastOneTestInTheTable() throws {
        let r = try rows()
        for h in ["H1", "H2", "H3", "H4", "H5", "H6"] { XCTAssertGreaterThanOrEqual(r.filter { $0.invariant == h }.count, 2, h) }
        XCTAssertEqual(Set(r.map(\.invariant)), ["H1", "H2", "H3", "H4", "H5", "H6"])
    }

    func testEveryTestNamedInTheTableExistsInItsFile() throws {
        for row in try rows() {
            let text = try read(row.file)
            let swift = row.file.hasSuffix(".swift")
            let declared = swift ? text.contains("func \(row.test)(") : text.contains("static void \(row.test)(void)")
            XCTAssertTrue(declared, "\(row.file) has no test \(row.test)")
            if !swift { XCTAssertTrue(text.contains("RUN_TEST(\(row.test))"), "\(row.test) is declared but never run") }
        }
    }

    func testTheTableCoversBothTheAppAndTheFirmware() throws {
        let r = try rows()
        for h in ["H1", "H2", "H3"] {
            XCTAssertTrue(r.contains { $0.invariant == h && $0.file.hasPrefix("firmware/") }, "\(h) has no firmware test")
            XCTAssertTrue(r.contains { $0.invariant == h && $0.file.hasPrefix("ios/") }, "\(h) has no app test")
        }
    }

    func testTheTableIsLinkedFromTheControllerReadme() throws {
        XCTAssertTrue(try read("ios/Packages/ControllerKit/README.md").contains("CONTROLLER-INVARIANTS.md"))
    }

    // MARK: H4 as the repository states it

    func testTheBoardHasOneApplicationSlotAndNoOverTheAirPartition() throws {
        let csv = try read("firmware/hid-bridge/partitions.csv").split(separator: "\n").filter { !$0.hasPrefix("#") }
        XCTAssertEqual(csv.filter { $0.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.dropFirst().first == "app" }.count, 1)
        for l in csv { XCTAssertFalse(l.lowercased().contains("ota"), String(l)) }
        let cfg = try read("firmware/hid-bridge/sdkconfig.defaults")
        XCTAssertTrue(cfg.contains("no OTA"), "the partition choice is written down")
    }

    func testTheProtocolHasNoOpcodeThatStoresSchedulesOrRepeatsInput() throws {
        let spec = try read("shared/spec/hid-bridge-protocol.md")
        guard let a = spec.range(of: "## 4. Opcodes"), let b = spec.range(of: "Any other opcode in an authentic frame") else { return XCTFail("the opcode table moved") }
        let table = String(spec[a.upperBound..<b.lowerBound])
        let names = table.split(separator: "\n").compactMap { l -> String? in let c = l.split(separator: "|").map { $0.trimmingCharacters(in: .whitespaces) }; return c.count > 2 && c[0].hasPrefix("`0x") ? c[1].replacingOccurrences(of: "`", with: "") : nil }
        XCTAssertEqual(names.count, 15)
        for n in names { for bad in ["macro", "store", "save", "schedule", "repeat", "loop", "ota", "update", "wifi", "record", "play"] { XCTAssertFalse(n.contains(bad), n) } }
    }

    // MARK: the documents

    func testTheSetupGuideCoversTheBoardAndAssistiveTouchStepByStep() throws {
        let g = try read("ios/submission/CONTROLLER-SETUP-GUIDE.md")
        for needed in ["Settings > Accessibility > Touch > AssistiveTouch", "Pointer Control", "Auto-Hide Pointer", "Hold the board's button for 5 seconds", "four-digit code", "Calibrate the pointer", "Dry run", "double-press", "Stopping", "solid red", "Part 1", "Part 2", "Part 3", "Part 4"] {
            XCTAssertTrue(g.contains(needed), needed)
        }
        XCTAssertGreaterThanOrEqual(g.components(separatedBy: "\n1. ").count - 1, 3, "numbered steps")
        XCTAssertTrue(g.lowercased().contains("written but not finished"), "the guide says it has not been done on a real board")
    }

    func testTheReviewNotesCarryThePreSubmissionQuestionAndStayHonest() throws {
        let n = try read("ios/submission/CONTROLLER-REVIEW.md")
        for needed in ["2.4.4", "2.5.1", "2.5.9", "only public APIs", "Question:", "separate, later submission", "stands alone", "Dry run", "loaner accessory", "9.7 item 9"] { XCTAssertTrue(n.contains(needed), needed) }
        for forbidden in ["jailbreak", "bypass", "without the user's knowledge", "hidden"] { XCTAssertFalse(n.lowercased().contains(forbidden), forbidden) }
    }

    func testTheDeviceChecklistHasControllerAndBoardSectionsThatCoverEveryHardwareTest() throws {
        let d = try read("docs/DEVICE-TEST-CHECKLIST.md")
        XCTAssertTrue(d.contains("## iPhone controller (native, phases I12 to I16)"))
        XCTAssertTrue(d.contains("## HID bridge board (firmware, phases F1 to F3 and I16)"))
        for id in (1...24).map({ "C\($0)" }) { XCTAssertTrue(d.contains("| \(id) |"), id) }
        for id in (1...14).map({ "B\($0)" }) { XCTAssertTrue(d.contains("| \(id) |"), id) }
        // the nine tests of 9.7 each name a row
        for n in 1...9 { XCTAssertTrue(d.contains("9.7 item \(n)"), "9.7 item \(n)") }
    }

    func testThePentestScopeNamesTheBluetoothLinkAndTheBoard() throws {
        let p = try read("docs/PENTEST-SCOPE.md")
        XCTAssertTrue(p.contains("## Addendum: the iPhone controller, the Bluetooth link and the board"))
        for needed in ["H1", "H2", "H3", "H4", "H5", "H6", "E_STOPPED", "pairing window", "four-digit", "relay", "AssistiveTouch", "shortcuts://", "WorkflowStart", "partitions.csv", "Out of scope"] { XCTAssertTrue(p.contains(needed), needed) }
    }

    func testTheGuideAppStaysSubmittableAlone() throws {
        let yml = try read("ios/project.yml")
        var target = ""
        for line in yml.split(separator: "\n", omittingEmptySubsequences: false) {
            if line.hasPrefix("  "), !line.hasPrefix("    "), line.hasSuffix(":") { target = String(line.dropFirst(2).dropLast()) }
            if ["Updraft", "UpdraftBroadcast", "UpdraftShare", "UpdraftWidgets"].contains(target) {
                XCTAssertFalse(line.contains("ControllerKit") || line.contains("BridgeKit") || line.contains("GateKit"), "\(target): \(line)")
                XCTAssertFalse(line.contains("path: Controller"), "\(target): \(line)")
            }
        }
        let guide = try read("ios/submission/README.md")
        XCTAssertTrue(guide.contains("on its own"))
        XCTAssertTrue(guide.contains("CONTROLLER-REVIEW.md"), "the guide's pack points to where the controller's pages are, and says they are separate")
    }

    func testTheControllerSourcesStillMarkTheirPhasesAsWrittenButNotFinished() throws {
        let readme = try read("ios/Packages/ControllerKit/README.md")
        for p in ["I12", "I13", "I14", "I15", "I16"] { XCTAssertTrue(readme.contains(p), p) }
        XCTAssertTrue(readme.contains("written but not finished: completion waits for the owner's 9.7 hardware go/no-go"))
        let spec = try read("docs/NATIVE-APPS-SPEC.md")
        XCTAssertTrue(spec.contains("I12 to I15 are written but not finished"))
    }
}
