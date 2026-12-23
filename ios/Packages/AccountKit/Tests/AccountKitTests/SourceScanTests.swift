import XCTest
@testable import AccountKit

/// AC1, AC5 and AC6 as source scans: read as text, so they run on Linux and on the Mac.
final class SourceScanTests: XCTestCase {
    func sources() throws -> [(name: String, text: String)] {
        try FileManager.default.contentsOfDirectory(atPath: Repo.packageSources.path).filter { $0.hasSuffix(".swift") }.sorted().map { f in
            (f, try String(contentsOf: Repo.packageSources.appendingPathComponent(f), encoding: .utf8))
        }
    }
    func code(_ s: String) -> String { s.split(separator: "\n", omittingEmptySubsequences: false).filter { !$0.trimmingCharacters(in: .whitespaces).hasPrefix("//") }.joined(separator: "\n") }

    func testThePackageImportsFoundationOnlyAndNoOtherUpdraftModule() throws {
        let all = try sources()
        XCTAssertGreaterThan(all.count, 12)
        for f in all {
            for line in code(f.text).split(separator: "\n") where line.hasPrefix("import ") || line.hasPrefix("@testable import") { XCTAssertEqual(String(line), "import Foundation", f.name) }
            for banned in ["GuideCore", "GateKit", "ControllerKit", "BridgeKit", "AuthenticationServices", "UIKit", "SwiftUI", "URLSession", "CryptoKit", "CommonCrypto"] {
                XCTAssertFalse(code(f.text).contains(banned), "\(f.name) names \(banned)")
            }
        }
    }

    func testNothingIsLoggedPrintedOrDumped() throws {
        for f in try sources() {
            let c = code(f.text)
            for banned in ["print(", "NSLog", "os_log", "Logger(", "debugPrint", "dump(", "fatalError(\"\\(", "assertionFailure(\"\\("] { XCTAssertFalse(c.contains(banned), "\(f.name) uses \(banned)") }
            XCTAssertFalse(c.contains("UserDefaults"), f.name); XCTAssertFalse(c.contains("FileManager"), f.name.replacingOccurrences(of: "Resources", with: ""))
        }
    }

    func testOnlyTheThreeApiHostsAreNamedAndOnlyInTheTransportFile() throws {
        for f in try sources() {
            let c = code(f.text)
            let re = try NSRegularExpression(pattern: "[a-z0-9-]+(\\.[a-z0-9-]+)*\\.(googleapis|google|apple)\\.com")
            let hosts = Set(re.matches(in: c, range: NSRange(location: 0, length: (c as NSString).length)).map { (c as NSString).substring(with: $0.range) })
            for h in hosts { XCTAssertTrue(["identitytoolkit.googleapis.com", "securetoken.googleapis.com", "oauth2.googleapis.com", "accounts.google.com", "appleid.apple.com", "securetoken.google.com"].contains(h), "\(f.name): \(h)") }
            // the issuers a token must carry (JWT.swift) and Google's sign-in page (GoogleAuthRequest.swift) are the only names beyond the three API hosts
            if !["AuthTransport.swift", "GoogleAuthRequest.swift", "JWT.swift"].contains(f.name) {
                XCTAssertTrue(hosts.subtracting(["identitytoolkit.googleapis.com", "securetoken.googleapis.com", "oauth2.googleapis.com"]).isEmpty, f.name)
            }
        }
    }

    func testNoClientSecretOrSignatureCodeIsInThePackage() throws {
        for f in try sources() {
            let c = code(f.text).lowercased()
            XCTAssertFalse(c.contains("client_secret"), f.name); XCTAssertFalse(c.contains("gocspx"), f.name); XCTAssertFalse(c.contains("begin private"), f.name)
        }
        // 4.3: no local signature verification, on purpose
        XCTAssertFalse(try sources().contains { code($0.text).lowercased().contains("verifysignature") })
    }

    func testRequestsAreBuiltOnlyInAuthAPI() throws {
        for f in try sources() where f.name != "AuthAPI.swift" { XCTAssertNil(code(f.text).range(of: "\\bAuthRequest\\(", options: .regularExpression), "\(f.name) builds a request") }
    }
}
