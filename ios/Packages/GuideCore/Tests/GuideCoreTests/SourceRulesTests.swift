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

    /// The files that draw something: the app (not the intents, which have no views), the share extension and the widgets.
    var uiFiles: [(path: String, text: String)] { Self.swiftFiles("ios/App").filter { !$0.path.contains("/Intents/") } + Self.swiftFiles("ios/Share") + Self.swiftFiles("ios/Widgets") }

    func testTheSourcesAreFoundAtAll() {
        XCTAssertGreaterThan(uiFiles.count, 14)
        XCTAssertFalse(Self.swiftFiles("ios/Share").isEmpty); XCTAssertFalse(Self.swiftFiles("ios/Widgets").isEmpty); XCTAssertFalse(Self.swiftFiles("ios/App/Intents").isEmpty)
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
        for f in uiFiles + Self.swiftFiles("ios/Packages/GuideCore/Sources/GuideCore/Shell") + Self.swiftFiles("ios/Packages/GuideCore/Sources/GuideCore/Session") + Self.swiftFiles("ios/Packages/GuideCore/Sources/GuideCore/Surfaces") + Self.swiftFiles("ios/App/Intents") + Self.swiftFiles("ios/Shared") {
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
            // two doors only: the model providers' (URLSessionTransport) and the optional account's, to its three fixed hosts (URLSessionAuthTransport, ACCOUNTS-SPEC AC5)
            if !f.path.hasSuffix("URLSessionTransport.swift") && !f.path.hasSuffix("URLSessionAuthTransport.swift") { XCTAssertTrue(matches(#"\bURLSession\b"#, in: c).isEmpty, "\(f.path) opens a connection") }
            if !f.path.hasSuffix("UserDefaultsStore.swift") { XCTAssertTrue(matches(#"\bUserDefaults\b"#, in: c).isEmpty, "\(f.path) uses UserDefaults directly") }
        }
    }

    func testTheSessionNeverImportsAnAppleFrameworkOrReachesForHands() {
        for dir in ["Session", "Shell", "Broadcast", "Surfaces"] {
            for f in Self.swiftFiles("ios/Packages/GuideCore/Sources/GuideCore/\(dir)") {
                let c = Self.code(f.text)
                for line in c.split(separator: "\n") where line.hasPrefix("import ") { XCTAssertEqual(String(line), "import Foundation", f.path) }
                XCTAssertFalse(c.contains("GatedAction"), "\(f.path) must not make or run a gated action")
                XCTAssertFalse(c.contains("hands.perform"), f.path)
            }
        }
    }

    // MARK: phase I9 hardening: what the bundles declare must match what the code does

    func testThePrivacyManifestDeclaresOnlyTheRequiredReasonAPIsTheCodeUses() throws {
        let manifest = try String(contentsOf: Repo.root.appendingPathComponent("ios/Shared/PrivacyInfo.xcprivacy"), encoding: .utf8)
        let allSources = Self.swiftFiles("ios/App") + Self.swiftFiles("ios/Shared") + Self.swiftFiles("ios/Broadcast") + Self.swiftFiles("ios/Share") + Self.swiftFiles("ios/Widgets")
        let all = allSources.map { Self.code($0.text) }.joined(separator: "\n")
        let timestampAPIs = ["modificationDate", "creationDate", "attributesOfItem", "getattrlist", "NSFileModificationDate", "NSFileCreationDate", ".fileModificationDateKey",
                             ".creationDateKey", ".contentModificationDateKey", ".contentAccessDateKey", "fstat(", "lstat(", " stat("]
        let usesTimestamps = timestampAPIs.contains { all.contains($0) }
        XCTAssertFalse(usesTimestamps, "if a source reads file times, declare NSPrivacyAccessedAPICategoryFileTimestamp and say so in the review notes")
        XCTAssertEqual(manifest.contains("NSPrivacyAccessedAPICategoryFileTimestamp"), usesTimestamps)
        // boot time, disk space and active keyboards are not used either
        for api in ["systemUptime", "mach_absolute_time", "volumeAvailableCapacity", "systemFreeSize", "activeInputModes"] { XCTAssertFalse(all.contains(api), api) }
        // UserDefaults only through the App Group suite, so only reason 1C8F.1 applies
        XCTAssertTrue(manifest.contains("NSPrivacyAccessedAPICategoryUserDefaults") && manifest.contains("1C8F.1") && !manifest.contains("CA92.1"))
        XCTAssertFalse(all.contains("UserDefaults.standard"))
        XCTAssertFalse(all.replacingOccurrences(of: "UserDefaults(suiteName: group)", with: "").contains("UserDefaults(suiteName"), "only the App Group suite is opened")
        XCTAssertTrue(manifest.contains("<key>NSPrivacyTracking</key>\n\t<false/>") && manifest.contains("<key>NSPrivacyCollectedDataTypes</key>\n\t<array/>"))
    }

    func testPlainHTTPIsAllowedOnlyForLocalNetworkingBecauseTheLocalProvidersNeedIt() throws {
        let info = try String(contentsOf: Repo.root.appendingPathComponent("ios/Config/App.Info.plist"), encoding: .utf8)
        XCTAssertTrue(info.contains("<key>NSAllowsLocalNetworking</key>\n\t\t<true/>"))
        for bad in ["NSAllowsArbitraryLoads", "NSExceptionDomains", "NSAllowsArbitraryLoadsInWebContent", "NSAllowsArbitraryLoadsForMedia"] { XCTAssertFalse(info.contains(bad), bad) }
        for id in Providers.offered { // every offered provider that is plain http is a server on this device
            guard let p = Providers.table[id], let base = p.base else { continue }
            if base.hasPrefix("http://") { XCTAssertTrue(p.local && Providers.isLocalUrl(base), id) } else { XCTAssertTrue(base.hasPrefix("https://"), id) }
        }
        XCTAssertTrue(Providers.offered.contains("ollama") && Providers.offered.contains("custom"))
    }

    func testEveryAppIntentIsListedAsAShortcutOrIsDeliberatelyHidden() {
        let intents = Self.swiftFiles("ios/App/Intents") + Self.swiftFiles("ios/Shared").filter { $0.path.hasSuffix("GuideIntents.swift") }
        let all = intents.map { Self.code($0.text) }.joined(separator: "\n")
        let declared = Set(matches(#"struct (\w+Intent): (?:AppIntent|LiveActivityIntent|SetValueIntent)"#, in: all).map { $0.replacingOccurrences(of: "struct ", with: "").components(separatedBy: ":")[0] })
        XCTAssertEqual(declared, ["AskUpdraftIntent", "StartGuideIntent", "ExplainScreenshotIntent", "NextStepIntent", "RepeatStepIntent", "StopGuideIntent", "ToggleGuideControlIntent"])
        for name in ["AskUpdraftIntent", "StartGuideIntent", "StopGuideIntent", "ExplainScreenshotIntent"] { XCTAssertTrue(all.contains("AppShortcut(intent: \(name)()"), name) }
        for hidden in ["NextStepIntent", "RepeatStepIntent", "ToggleGuideControlIntent"] { XCTAssertTrue(all.contains("struct \(hidden)"), hidden) }
        // an intent that opens the app is the only kind that may start a session; none writes settings or a key (checked by IntentTests)
        XCTAssertEqual(matches(#"openAppWhenRun = true"#, in: all).count, 3, "Ask, Start guide and the Control Center toggle open the app; nothing else does")
    }

    func testTheTargetsAreWiredTheWayTheSpecSays() throws {
        let project = try String(contentsOf: Repo.root.appendingPathComponent("ios/project.yml"), encoding: .utf8)
        // the widget extension needs GuideCore (the control's words and the intents), the share extension needs the Keychain class
        let widgets = project.components(separatedBy: "  UpdraftWidgets:")[1].components(separatedBy: "  UpdraftTests:")[0]
        XCTAssertTrue(widgets.contains("package: GuideCore") && widgets.contains("Shared/GuideIntents.swift"))
        let share = project.components(separatedBy: "  UpdraftShare:")[1].components(separatedBy: "  UpdraftWidgets:")[0]
        XCTAssertTrue(share.contains("KeychainSecretStore.swift") && share.contains("UserDefaultsStore.swift") && share.contains("URLSessionTransport.swift"))
        // Bluetooth is named nowhere in the project outside comments (BridgeKit is a package the test bundle links; the comments explain why)
        let noComments = project.components(separatedBy: "\n").filter { !$0.trimmingCharacters(in: .whitespaces).hasPrefix("#") }.joined(separator: "\n")
        XCTAssertFalse(noComments.lowercased().contains("bluetooth"), "the guide app has no Bluetooth (spec 8.2: from I14)")
    }
}
