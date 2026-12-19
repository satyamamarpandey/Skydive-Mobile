import XCTest
@testable import GuideCore

/// Rules about the Swift sources of the app and the extension that cannot be compiled here. They read the files as text, so
/// they run on Linux and on the Mac. They are a net for slips (a `Text("...")` that parses Markdown, a network call in the
/// broadcast extension), not a proof.
final class AppSourceRulesTests: XCTestCase {
    static func swiftFiles(_ rel: String) -> [(path: String, text: String)] {
        let base = Repo.root.appendingPathComponent(rel)
        guard let e = FileManager.default.enumerator(at: base, includingPropertiesForKeys: nil) else { return [] }
        var out: [(String, String)] = []
        for case let url as URL in e where url.pathExtension == "swift" {
            if let t = try? String(contentsOf: url, encoding: .utf8) { out.append((url.path.replacingOccurrences(of: Repo.root.path + "/", with: ""), t)) }
        }
        return out.sorted { $0.0 < $1.0 }
    }

    /// Text that is not a comment: lines starting with `//` are dropped (the rules are about code).
    static func code(_ s: String) -> String { s.split(separator: "\n", omittingEmptySubsequences: false).filter { !$0.trimmingCharacters(in: .whitespaces).hasPrefix("//") }.joined(separator: "\n") }

    func matches(_ pattern: String, in text: String) -> [String] {
        let re = try! NSRegularExpression(pattern: pattern)
        let ns = text as NSString
        return re.matches(in: text, range: NSRange(location: 0, length: ns.length)).map { ns.substring(with: $0.range) }
    }

    var uiFiles: [(path: String, text: String)] { Self.swiftFiles("ios/App").filter { !$0.path.contains("/Intents/") } }

    func testTheSourcesAreFoundAtAll() {
        XCTAssertGreaterThan(uiFiles.count, 12)
        XCTAssertFalse(Self.swiftFiles("ios/Broadcast").isEmpty)
    }

    func testEveryTextIsVerbatimSoNothingIsParsedAsMarkdown() {
        for f in uiFiles {
            let c = Self.code(f.text)
            XCTAssertEqual(matches(#"\bText\((?!verbatim:)"#, in: c), [], "\(f.path): Text( without verbatim:")
            XCTAssertEqual(matches(#"\b(Label|Button|Toggle|Section|Picker|NavigationLink|Menu|ProgressView|DisclosureGroup|ShareLink|TextField|SecureField|LabeledContent|Link)\("#, in: c).filter { $0.hasPrefix("Link") }, [], "\(f.path): Link")
            XCTAssertEqual(matches(#"\b(Label|Button|Toggle|Section|Picker|NavigationLink|Menu|DisclosureGroup|LabeledContent|TextField|SecureField)\(""#, in: c), [], "\(f.path): a string literal title is a LocalizedStringKey")
        }
    }

    func testNoAttributedStringMarkdownLinksOrURLOpening() {
        let banned = ["AttributedString", "NSAttributedString", "LocalizedStringKey", "markdown", "Markdown", "openURL", "UIApplication.shared.open", "dataDetector", "UITextView", "WKWebView", "SFSafariViewController", "Text(.init"]
        for f in uiFiles { let c = Self.code(f.text); for b in banned { XCTAssertFalse(c.contains(b), "\(f.path) uses \(b)") } }
    }

    func testEveryCatalogKeyUsedInTheSourcesExists() {
        let en = NativeStrings.english
        var seen = Set<String>()
        for f in uiFiles + Self.swiftFiles("ios/Packages/GuideCore/Sources/GuideCore/Shell") + Self.swiftFiles("ios/Packages/GuideCore/Sources/GuideCore/Session") {
            for m in matches(#"\bl?\.?t\("([A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+)""#, in: Self.code(f.text)) {
                let key = String(m.split(separator: "\"")[1]); seen.insert(key)
                XCTAssertNotNil(en[key], "\(f.path): unknown catalog key \(key)")
            }
        }
        XCTAssertGreaterThan(seen.count, 40)
        for step in ["welcome", "privacy", "provider", "ready"] { for part in ["title", "body"] { XCTAssertNotNil(en["ios.onboarding.\(step).\(part)"], step) } }
    }

    func testTheBroadcastExtensionHasNoModelSpeechOCRNetworkOrKeys() {
        let banned = ["import Speech", "import AVFoundation", "import Vision", "import CoreML", "import Network", "import Security", "URLSession", "UserDefaults", "SecItem", "AVSpeech", "VNRecognize"]
        let files = Self.swiftFiles("ios/Broadcast") + ["FileManagerFileSystem", "DarwinNotifier", "JPEGEncoder"].flatMap { n in Self.swiftFiles("ios/Shared").filter { $0.path.hasSuffix("/\(n).swift") } }
        XCTAssertEqual(files.count, 4)
        for f in files { let c = Self.code(f.text); for b in banned { XCTAssertFalse(c.contains(b), "\(f.path) uses \(b)") } }
        // it only looks at video, and drops audio at once
        let handler = Self.code(Self.swiftFiles("ios/Broadcast").first!.text)
        XCTAssertTrue(handler.contains("sampleBufferType == .video"))
    }

    func testKeysAreOnlyEverTouchedByTheKeychainClassAndNetworkOnlyByTheTransport() {
        for f in uiFiles + Self.swiftFiles("ios/Shared") {
            let c = Self.code(f.text)
            if !f.path.hasSuffix("KeychainSecretStore.swift") { XCTAssertFalse(c.contains("SecItem"), "\(f.path) touches the Keychain") }
            if !f.path.hasSuffix("URLSessionTransport.swift") { XCTAssertTrue(matches(#"\bURLSession\b"#, in: c).isEmpty, "\(f.path) opens a connection") }
            if !f.path.hasSuffix("UserDefaultsStore.swift") { XCTAssertTrue(matches(#"\bUserDefaults\b"#, in: c).isEmpty, "\(f.path) uses UserDefaults directly") }
        }
    }

    func testTheSessionNeverImportsAnAppleFrameworkOrReachesForHands() {
        for dir in ["Session", "Shell", "Broadcast"] {
            for f in Self.swiftFiles("ios/Packages/GuideCore/Sources/GuideCore/\(dir)") {
                let c = Self.code(f.text)
                for line in c.split(separator: "\n") where line.hasPrefix("import ") { XCTAssertEqual(String(line), "import Foundation", f.path) }
                XCTAssertFalse(c.contains("GatedAction"), "\(f.path) must not make or run a gated action")
                XCTAssertFalse(c.contains("hands.perform"), f.path)
            }
        }
    }
}
