import Foundation
import GuideCore

// The on-device self-test (docs/NATIVE-APPS-SPEC.md 2.5). The JVM and Node prove parity for their own Unicode and Foundation; a phone's
// text tables are its own. So the app carries a subset of the golden corpus (`selftest.json`, 300 cases that cover every text function and
// the gate), runs it once per install, per app update and per OS update, in well under 100 ms, and refuses to act when one case differs.
// The full corpus runs in `swift test` on the Mac runner and, as an on-device test, on the owner's phone.

public struct SelfTestCase: Equatable, Sendable {
    public let name: String
    public let args: [JSONValue]
    public let expected: JSONValue
    public let nowMs: Double
}

public struct SelfTestFailure: Equatable, Sendable {
    public let index: Int
    public let name: String
    public let expected: String
    public let got: String
}

public struct SelfTestReport: Equatable, Sendable {
    public let total: Int
    public let failures: [SelfTestFailure]
    public let elapsedMs: Double
    public var passed: Bool { failures.isEmpty && total > 0 }
    /// The line the diagnostics screen shows.
    public var summary: String {
        passed ? "Safety check passed (\(total) cases, \(Int(elapsedMs)) ms)."
            : "Updraft's safety check failed on this device: \(failures.count) of \(total) cases differ" + (failures.first.map { " (first: \($0.name))" } ?? "") + "."
    }
}

public enum SelfTest {
    /// Where acting is refused when the check fails (code `perm:policy`).
    public static let failureMessage = "Updraft's safety check failed on this device"

    public static let cases: [SelfTestCase] = {
        let root = GateResources.require("selftest.json")
        return (root["cases"]?.arrayValue ?? []).map { c in
            SelfTestCase(name: c["f"]?.stringValue ?? "", args: c["a"]?.arrayValue ?? [], expected: c["r"] ?? .null, nowMs: c["now"]?.numberValue ?? 0)
        }
    }()

    /// A digest of the case list: a change of the corpus makes the check run again.
    public static var corpusDigest: String {
        var h: UInt64 = 0xcbf29ce484222325
        for c in cases { for b in c.name.utf8 { h ^= UInt64(b); h = h &* 0x100000001b3 }; for b in c.expected.serialized().utf8 { h ^= UInt64(b); h = h &* 0x100000001b3 } }
        return String(h, radix: 16)
    }

    /// Runs the cases and compares canonical JSON. `clock` reads milliseconds (a fake in tests).
    public static func run(_ cases: [SelfTestCase] = SelfTest.cases, clock: () -> Double = { Date().timeIntervalSince1970 * 1000 }) -> SelfTestReport {
        let start = clock()
        var failures: [SelfTestFailure] = []
        for (i, c) in cases.enumerated() {
            let got: JSONValue
            do { got = try CaseRunner.call(c.name, args: c.args, nowMs: c.nowMs) } catch { got = .string("threw \(error)") }
            if got.canonical() != c.expected.canonical() { failures.append(SelfTestFailure(index: i, name: c.name, expected: String(c.expected.serialized().prefix(120)), got: String(got.serialized().prefix(120)))) }
        }
        return SelfTestReport(total: cases.count, failures: failures, elapsedMs: clock() - start)
    }
}

/// What the check last found on this install, so it runs once per install, per app update and per OS update, and not on every launch.
public struct SelfTestRecord: Codable, Equatable, Sendable {
    public var appVersion: String
    public var osVersion: String
    public var corpus: String
    public var passed: Bool
    public var failed: [String]
}

public final class SelfTestGuard: @unchecked Sendable {
    public static let storageKey = "updraft.gatekit.selftest.v1"
    private let store: KeyValueStore
    private let appVersion: String
    private let osVersion: String

    public init(store: KeyValueStore, appVersion: String, osVersion: String) { self.store = store; self.appVersion = appVersion; self.osVersion = osVersion }

    private var record: SelfTestRecord? {
        store.data(forKey: Self.storageKey).flatMap { try? JSONDecoder().decode(SelfTestRecord.self, from: $0) }
    }

    /// True for a new install, a new app version, a new OS version or a changed corpus.
    public var needsRun: Bool {
        guard let r = record else { return true }
        return r.appVersion != appVersion || r.osVersion != osVersion || r.corpus != SelfTest.corpusDigest
    }

    /// Acting is allowed only when the check ran for this exact app, OS and corpus, and passed.
    public var actingAllowed: Bool {
        guard let r = record else { return false }
        return r.passed && r.appVersion == appVersion && r.osVersion == osVersion && r.corpus == SelfTest.corpusDigest
    }

    /// The names of the functions whose cases differed, for the diagnostics screen.
    public var failedFunctions: [String] { record?.failed ?? [] }

    @discardableResult
    public func runIfNeeded(_ cases: [SelfTestCase] = SelfTest.cases, clock: () -> Double = { Date().timeIntervalSince1970 * 1000 }) -> SelfTestReport? {
        guard needsRun else { return nil }
        let report = SelfTest.run(cases, clock: clock)
        let rec = SelfTestRecord(appVersion: appVersion, osVersion: osVersion, corpus: SelfTest.corpusDigest, passed: report.passed, failed: Array(Set(report.failures.map(\.name))).sorted())
        if let d = try? JSONEncoder().encode(rec) { store.set(d, forKey: Self.storageKey) }
        return report
    }
}
