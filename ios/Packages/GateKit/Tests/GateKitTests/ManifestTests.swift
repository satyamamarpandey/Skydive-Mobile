import XCTest
import GuideCore
@testable import GateKit

/// `ported.json` names every function of the golden modules this package claims, and the replay tests cover exactly those
/// (docs/NATIVE-APPS-SPEC.md 2.5: a function in the manifest with no entry fails the build).
final class GoldenManifestTests: XCTestCase {
    static let replayed: [String: Set<String>] = [
        "textnorm": ["collapseSpaced", "displayText", "fold", "matchForms", "mixedScript", "showBidi", "skeleton", "squeezeCjk"],
        "safety": ["classify", "describe", "describeParts", "gate", "isRisky"],
        "permissions": ["accessSummary", "addRealApp", "allowAll", "appEnabled", "applyRecommended", "can", "canGuide", "canSpeak", "defaultPermissions", "enabledPracticeIds",
                        "maySpeak", "normalizePermissions", "reconcile", "removeRealApp", "revokeAll", "setAllowUnlisted", "setApp", "setCap", "setDevice", "setRealApp", "setRealCap", "viewScreen"],
        "apps": ["appName", "appOffers", "resolveApp", "slug"],
        "instant": ["InstantMatcher", "asciiDigits", "grammarOrder"],
    ]

    private func ported() throws -> JSONValue { try Repo.json("ios/Packages/GateKit/ported.json") }

    func testPortedJsonMatchesWhatIsReplayed() throws {
        var claimed: [String: Set<String>] = [:]
        for m in try ported()["modules"]?.members ?? [] { claimed[m.key] = Set((m.value.arrayValue ?? []).compactMap { $0.stringValue }) }
        XCTAssertEqual(claimed, Self.replayed, "ported.json and the replay tests disagree")
    }

    func testEveryManifestFunctionOfAClaimedModuleIsClaimed() throws {
        let manifest = try Golden.manifest()
        for (module, claimed) in Self.replayed {
            let listed = Set((manifest["modules"]?[module]?["functions"]?.members ?? []).map { $0.key })
            XCTAssertEqual(listed, claimed, "\(module): the manifest lists functions that ported.json does not (or the reverse)")
        }
    }

    func testTheCaseRunnerKnowsEveryClaimedStatelessFunction() {
        for (module, fns) in Self.replayed where module != "instant" {
            for f in fns { XCTAssertTrue(CaseRunner.functions.contains("\(module).\(f)"), "\(module).\(f) is claimed but the case runner does not run it") }
        }
        XCTAssertEqual(CaseRunner.functions.count, Set(CaseRunner.functions).count)
    }

    func testEveryCaseOfTheClaimedModulesIsReplayedExceptLoneSurrogates() throws {
        // A Swift String cannot hold half of a surrogate pair, so these recorded inputs (hostile strings) cannot be replayed.
        // The count is pinned: a new skip means the corpus changed and this needs a look.
        var skipped: [String: Int] = [:]
        for module in Self.replayed.keys.sorted() { skipped[module] = try Golden.load(module).filter { $0.hasLoneSurrogate }.count }
        XCTAssertEqual(skipped, ["textnorm": 24, "safety": 3, "permissions": 0, "apps": 0, "instant": 0])
    }

    func testTheCorpusIsAsBigAsTheSpecDemands() throws {
        let manifest = try Golden.manifest()
        let minimums = ["textnorm": 2500, "safety": 1500, "permissions": 250, "instant": 1200]
        for (m, min) in minimums {
            XCTAssertGreaterThanOrEqual(Int(manifest["modules"]?[m]?["cases"]?.numberValue ?? 0), min, m)
            XCTAssertGreaterThanOrEqual(try Golden.load(m).count, min, m)
        }
    }

    func testNoDivergenceIsAcceptedForTheFiveModules() throws {
        let rows = try Repo.text("shared/golden/DIVERGENCES.md").split(separator: "\n").filter { $0.hasPrefix("|") }.dropFirst(2)
        for row in rows {
            let cells = row.split(separator: "|", omittingEmptySubsequences: false).map { $0.trimmingCharacters(in: .whitespaces) }
            if cells.count > 2 { XCTAssertFalse(["commands", "textnorm", "safety", "permissions", "instant"].contains(cells[2]), "a divergence for \(cells[2]) is a build failure, not a row")  }
        }
    }

    func testEveryFunctionOfThePortIsClaimedAndNothingElse() throws {
        let modules = try ported()["modules"]?.members.map { $0.map(\.key) } ?? []
        XCTAssertEqual(Set(modules), Set(Self.replayed.keys))
        XCTAssertNotNil(try ported()["note"]?.stringValue)
    }
}
