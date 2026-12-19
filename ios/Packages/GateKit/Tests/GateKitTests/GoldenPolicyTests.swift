import XCTest
import GuideCore
@testable import GateKit

/// Replays the recorded calls of `safety`, `permissions` and `apps` through the Swift port (the same `CaseRunner` the on-device self-test
/// uses). 100%, no divergence.
enum PolicyGolden {
    static func call(_ c: GoldenCase) throws -> JSONValue { try CaseRunner.call("\(c.module).\(c.function)", args: c.args, nowMs: c.now ?? 0) }
}

final class GoldenSafetyTests: XCTestCase {
    static let cases = try! Golden.load("safety")
    private func run(_ fn: String, minimum: Int) { var r = Replay(); r.run(Self.cases, fn) { c in (try PolicyGolden.call(c), c.result ?? .null) }; r.assertClean(fn, minimum: minimum) }
    func testClassify() { run("classify", minimum: 2650) }
    func testIsRisky() { run("isRisky", minimum: 50) }
    func testGate() { run("gate", minimum: 740) }
    func testDescribe() { run("describe", minimum: 100) }
    func testDescribeParts() { run("describeParts", minimum: 60) }
}

final class GoldenPermissionsTests: XCTestCase {
    static let cases = try! Golden.load("permissions")
    private func run(_ fn: String, minimum: Int) { var r = Replay(); r.run(Self.cases, fn) { c in (try PolicyGolden.call(c), c.result ?? .null) }; r.assertClean(fn, minimum: minimum) }
    func testPermissionFunctions() {
        let fns = Set(Self.cases.map(\.function))
        XCTAssertEqual(fns.count, 22)
        for fn in fns.sorted() { run(fn, minimum: 1) }
    }
    func testCan() { run("can", minimum: 285) }
    func testViewScreen() { run("viewScreen", minimum: 5) }
    func testAddRealApp() { run("addRealApp", minimum: 60) }
}

final class GoldenAppsTests: XCTestCase {
    static let cases = try! Golden.load("apps")
    private func run(_ fn: String, minimum: Int) { var r = Replay(); r.run(Self.cases, fn) { c in (try PolicyGolden.call(c), c.result ?? .null) }; r.assertClean(fn, minimum: minimum) }
    func testAppName() { run("appName", minimum: 7) }
    func testAppOffers() { run("appOffers", minimum: 60) }
    func testResolveApp() { run("resolveApp", minimum: 290) }
    func testSlug() { run("slug", minimum: 37) }
}
