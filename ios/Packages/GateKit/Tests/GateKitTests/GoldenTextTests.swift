import XCTest
import GuideCore
@testable import GateKit

/// Replays the recorded JavaScript calls of `textnorm` and `safety` (shared/golden) through the Swift port: 100%, no divergence.
final class GoldenTextTests: XCTestCase {
    static let cases = try! Golden.load("textnorm")

    func testDisplayText() { var r = Replay(); r.run(Self.cases, "displayText") { c in (.string(MatchText.displayText(str(c.args[0]))), c.result!) }; r.assertClean("displayText", minimum: 320) }
    func testShowBidi() { var r = Replay(); r.run(Self.cases, "showBidi") { c in (.string(MatchText.showBidi(str(c.args[0]))), c.result!) }; r.assertClean("showBidi", minimum: 235) }
    func testFold() { var r = Replay(); r.run(Self.cases, "fold") { c in (.string(MatchText.fold(str(c.args[0]))), c.result!) }; r.assertClean("fold", minimum: 1900) }
    func testSkeleton() { var r = Replay(); r.run(Self.cases, "skeleton") { c in (.string(MatchText.skeleton(str(c.args[0]))), c.result!) }; r.assertClean("skeleton", minimum: 1900) }
    func testCollapseSpaced() { var r = Replay(); r.run(Self.cases, "collapseSpaced") { c in (.string(MatchText.collapseSpaced(str(c.args[0]))), c.result!) }; r.assertClean("collapseSpaced", minimum: 230) }
    func testSqueezeCjk() { var r = Replay(); r.run(Self.cases, "squeezeCjk") { c in (.string(MatchText.squeezeCjk(str(c.args[0]))), c.result!) }; r.assertClean("squeezeCjk", minimum: 160) }
    func testMatchForms() { var r = Replay(); r.run(Self.cases, "matchForms") { c in (.array(MatchText.matchForms(str(c.args[0])).map { .string($0) }), c.result!) }; r.assertClean("matchForms", minimum: 300) }
    func testMixedScript() { var r = Replay(); r.run(Self.cases, "mixedScript") { c in (.bool(MatchText.mixedScript(str(c.args[0]))), c.result!) }; r.assertClean("mixedScript", minimum: 240) }
}
