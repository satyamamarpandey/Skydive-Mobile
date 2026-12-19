import XCTest
import Foundation
@preconcurrency import BridgeKit
@testable import ControllerKit

/// Rules about the package's own sources: how a command reaches a board, and what the package may import.
final class SourceRulesTests: XCTestCase {
    static let root: URL = {
        var u = URL(fileURLWithPath: #filePath)
        for _ in 0..<6 { u.deleteLastPathComponent() }   // SourceRulesTests.swift, ControllerKitTests, Tests, ControllerKit, Packages, ios, <root>
        return u
    }()
    static let sources = root.appendingPathComponent("ios/Packages/ControllerKit/Sources/ControllerKit")

    struct File { let path: String; let text: String }
    static func files(_ dir: URL) -> [File] {
        let fm = FileManager.default
        guard let e = fm.enumerator(at: dir, includingPropertiesForKeys: nil) else { return [] }
        var out: [File] = []
        for case let u as URL in e where u.pathExtension == "swift" { out.append(File(path: u.path, text: (try? String(contentsOf: u, encoding: .utf8)) ?? "")) }
        return out
    }
    /// The code without comments (line comments only: the package has no block comments).
    static func code(_ t: String) -> String { t.split(separator: "\n", omittingEmptySubsequences: false).map { l -> Substring in l.range(of: "//").map { l[..<$0.lowerBound] } ?? l }.joined(separator: "\n") }

    func testThePackageSourcesAreFound() { XCTAssertGreaterThanOrEqual(Self.files(Self.sources).count, 12) }

    func testACommandIsHandedToABoardOnlyBySender() {
        for f in Self.files(Self.sources) {
            let c = Self.code(f.text)
            if f.path.hasSuffix("/Ports/Sender.swift") { XCTAssertTrue(c.contains("port.send(command)")); continue }
            if f.path.hasSuffix("/Ports/BridgeLinkPort.swift") || f.path.hasSuffix("/Ports/Ports.swift") { continue }   // the port itself
            XCTAssertFalse(c.contains(".send("), "\(f.path) hands a command to a board without Sender")
            XCTAssertFalse(c.contains("releaseAllNow"), "\(f.path) releases a board directly: use Sender.releaseEverything")
        }
    }

    func testNothingInThePackageMakesAGatedActionOrAGateToken() {
        for f in Self.files(Self.sources) {
            let c = Self.code(f.text)
            XCTAssertFalse(c.contains("GatedAction("), f.path)
            XCTAssertFalse(c.contains("GateToken("), f.path)
            XCTAssertFalse(c.contains("TestingSupport"), f.path)
        }
    }

    func testTheOnlyWayToActIsPerformOnAGatedAction() {
        var performs = 0
        for f in Self.files(Self.sources) {
            let c = Self.code(f.text)
            for line in c.split(separator: "\n") where line.contains("public func perform(") {
                performs += 1
                XCTAssertTrue(line.contains("_ action: GatedAction"), String(line))
            }
        }
        XCTAssertEqual(performs, 1)
        // nothing else public takes a bare command or sends keys: the public API is the protocols, the value types and the Hands
        let hands = Self.code(Self.files(Self.sources).first { $0.path.hasSuffix("HidBridgeHands.swift") }!.text)
        XCTAssertFalse(hands.contains("public func click"))
        XCTAssertFalse(hands.contains("public func type"))
        XCTAssertFalse(hands.contains("public func press"))
    }

    func testThePackageImportsNoAppleUIFrameworkAndNoVisionOrBluetooth() {
        let allowed: Set<String> = ["Foundation", "GuideCore", "GateKit", "BridgeKit", "@preconcurrency import BridgeKit"]
        for f in Self.files(Self.sources) {
            for line in Self.code(f.text).split(separator: "\n") where line.hasPrefix("import ") || line.hasPrefix("@preconcurrency import ") {
                let name = line.replacingOccurrences(of: "@preconcurrency ", with: "").replacingOccurrences(of: "import ", with: "")
                XCTAssertTrue(allowed.contains(name), "\(f.path) imports \(name)")
            }
            for banned in ["UIPasteboard", "CoreBluetooth", "import Vision", "UIKit", "SwiftUI", "SecItem", "UserDefaults", "URLSession"] {
                XCTAssertFalse(Self.code(f.text).contains(banned), "\(f.path) mentions \(banned)")
            }
        }
    }

    func testThePasteboardIsReachedOnlyThroughTheLocalOnlyItem() {
        for f in Self.files(Self.sources) {
            let c = Self.code(f.text)
            // `write(` takes a PasteboardItem, which has no way to be anything but local-only with a 10 s expiry
            if c.contains("writer.write(") { XCTAssertTrue(c.contains("writer.write(PasteboardItem(text: text))"), f.path) }
        }
        let ports = Self.code(Self.files(Self.sources).first { $0.path.hasSuffix("Ports/Ports.swift") }!.text)
        XCTAssertTrue(ports.contains("var localOnly: Bool { true }"))
        XCTAssertTrue(ports.contains("static let expirySeconds = 10.0"))
    }

    func testThePasteboardIsClearedByADeferInThePasteAndByStop() {
        let typing = Self.code(Self.files(Self.sources).first { $0.path.hasSuffix("Actions/Typing.swift") }!.text)
        XCTAssertTrue(typing.contains("defer { writer.clear() }"))
        let hands = Self.code(Self.files(Self.sources).first { $0.path.hasSuffix("HidBridgeHands.swift") }!.text)
        XCTAssertTrue(hands.contains("pasteboard?.clear()"))
    }

    func testThePackageManifestDependsOnTheThreePackagesAndIsNotLinkedByTheGuideApp() throws {
        let manifest = try String(contentsOf: Self.root.appendingPathComponent("ios/Packages/ControllerKit/Package.swift"), encoding: .utf8)
        for p in ["GuideCore", "GateKit", "BridgeKit"] { XCTAssertTrue(manifest.contains("\"../\(p)\"")) }
        let yml = try String(contentsOf: Self.root.appendingPathComponent("ios/project.yml"), encoding: .utf8)
        var currentTarget = ""
        for line in yml.split(separator: "\n", omittingEmptySubsequences: false) {
            if line.hasPrefix("  "), !line.hasPrefix("    "), line.hasSuffix(":") { currentTarget = String(line.dropFirst(2).dropLast()) }
            if line.contains("package: ControllerKit") { XCTAssertTrue(currentTarget == "UpdraftTests" || currentTarget.hasPrefix("UpdraftController"), "only the test bundle and the controller app link ControllerKit: \(currentTarget)") }
        }
    }
}
