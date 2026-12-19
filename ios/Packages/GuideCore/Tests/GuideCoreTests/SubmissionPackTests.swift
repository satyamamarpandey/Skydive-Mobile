import XCTest
@testable import GuideCore

/// Phase I9: the submission pack in `ios/submission` and the iOS section of `docs/DEVICE-TEST-CHECKLIST.md` say what the app does.
/// They read the files as text, so they run on Linux and on the Mac. A page that drifts from the app fails here.
final class SubmissionPackTests: XCTestCase {
    static func page(_ name: String) throws -> String { try String(contentsOf: Repo.root.appendingPathComponent("ios/submission/\(name)"), encoding: .utf8) }
    static func plist(_ rel: String) throws -> [String: Any] {
        let d = try Data(contentsOf: Repo.root.appendingPathComponent(rel))
        return try XCTUnwrap(PropertyListSerialization.propertyList(from: d, format: nil) as? [String: Any])
    }

    func testEveryPageExistsAndHasRealContent() throws {
        for (name, min) in [("README.md", 300), ("REVIEW-NOTES.md", 3_000), ("PRIVACY-LABELS.md", 2_000), ("CONSENT-COPY.md", 3_000), ("TESTFLIGHT-CHECKLIST.md", 2_000), ("LISTING.md", 800), ("ACTION-BUTTON-RECIPE.md", 1_000)] {
            let t = try Self.page(name)
            XCTAssertGreaterThan(t.count, min, name)
            XCTAssertTrue(t.hasPrefix("# "), "\(name) starts with a title")
            XCTAssertFalse(t.contains("TODO") || t.contains("FIXME") || t.contains("lorem"), name)
        }
    }

    func testTheConsentCopyQuotesTheAppExactly() throws {
        let copy = try Self.page("CONSENT-COPY.md")
        let en = NativeStrings.english
        func text(_ k: String) -> String? { if case .text(let s)? = en[k] { return s }; return nil }
        let keys = ["ios.onboarding.welcome.body", "ios.onboarding.privacy.title", "ios.onboarding.privacy.body", "ios.consent.title", "ios.consent.body", "ios.consent.bodyLocalServer", "ios.consent.allow", "ios.consent.decline",
                    "ios.consent.broadcast.title", "ios.consent.broadcast.body", "ios.consent.broadcast.bodyLocal", "ios.consent.broadcast.start", "ios.session.focusTip",
                    "ios.speech.disclosure.title", "ios.speech.disclosure.body", "ios.speech.allow", "ios.speech.decline", "ios.settings.pip", "ios.settings.pip.note",
                    "ios.intent.needsOnboarding", "ios.intent.needsConsent", "ios.share.needsOnboarding", "ios.share.noteConsent", "egress.remote", "voicenotice.body", "settings.rememberOn"]
        for k in keys {
            let want = try XCTUnwrap(text(k), k)
            XCTAssertTrue(copy.contains(want), "CONSENT-COPY.md is out of date for \(k)")
        }
        let info = try Self.plist("ios/Config/App.Info.plist")
        for k in ["NSMicrophoneUsageDescription", "NSSpeechRecognitionUsageDescription"] { XCTAssertTrue(copy.contains(try XCTUnwrap(info[k] as? String)), k) }
    }

    func testTheConsentTextSaysTheThingsTheReviewNotesPromise() {
        let l = Localizer.native("en")
        let body = l.t("ios.consent.broadcast.body", ["host": "api.openai.com"])
        for needle in ["everything on your screen", "notifications", "api.openai.com", "Focus", "stop at any time"] { XCTAssertTrue(body.contains(needle), needle) }
        XCTAssertTrue(l.t("ios.consent.broadcast.bodyLocal").contains("nothing leaves your iPhone"))
        XCTAssertTrue(l.t("ios.onboarding.privacy.body").contains("Nothing is sent to the developer"))
        XCTAssertTrue(l.t("ios.settings.pip.note").contains("Off by default"))
    }

    func testTheReviewNotesAnswerEveryRiskTheSpecNames() throws {
        let t = try Self.page("REVIEW-NOTES.md")
        for g in ["2.5.1", "2.5.14", "5.1", "5.1.1", "5.1.2", "2.5.4", "3.1", "4.2"] { XCTAssertTrue(t.contains(g), "guideline \(g)") }
        for n in ["Demo", "no key", "NSAllowsLocalNetworking", "off by default", "Keychain", "ThisDeviceOnly", "60 pictures", "10 minutes", "real iPhone", "red status-bar indicator", "Control Center", "Shortcuts", "share"] {
            XCTAssertTrue(t.contains(n), n)
        }
        XCTAssertTrue(t.contains("never taps, types, scrolls or opens anything"))
    }

    func testThePrivacyPageMatchesTheManifestAndThePlist() throws {
        let t = try Self.page("PRIVACY-LABELS.md")
        let manifest = try Self.plist("ios/Shared/PrivacyInfo.xcprivacy")
        XCTAssertEqual(manifest["NSPrivacyTracking"] as? Bool, false)
        XCTAssertEqual((manifest["NSPrivacyCollectedDataTypes"] as? [Any])?.count, 0)
        let apis = try XCTUnwrap(manifest["NSPrivacyAccessedAPITypes"] as? [[String: Any]])
        XCTAssertEqual(apis.compactMap { $0["NSPrivacyAccessedAPIType"] as? String }, ["NSPrivacyAccessedAPICategoryUserDefaults"])
        XCTAssertEqual(apis.first?["NSPrivacyAccessedAPITypeReasons"] as? [String], ["1C8F.1"])
        for n in ["Data Not Collected", "1C8F.1", "ITSAppUsesNonExemptEncryption", "U1", "NSPrivacyTracking", "Privacy policy"] { XCTAssertTrue(t.contains(n), n) }
        let info = try Self.plist("ios/Config/App.Info.plist")
        XCTAssertEqual(info["ITSAppUsesNonExemptEncryption"] as? Bool, false)
    }

    func testTheGuideAppIsSubmittableOnItsOwn() throws {
        let info = try Self.plist("ios/Config/App.Info.plist")
        for k in info.keys { XCTAssertFalse(k.lowercased().contains("bluetooth"), k) }
        XCTAssertEqual(info["UIBackgroundModes"] as? [String], ["audio"])
        XCTAssertEqual(info["NSSupportsLiveActivities"] as? Bool, true)
        let ats = try XCTUnwrap(info["NSAppTransportSecurity"] as? [String: Any])
        XCTAssertEqual(Array(ats.keys), ["NSAllowsLocalNetworking"])
        // GateKit, BridgeKit and ControllerKit exist (phases I10 to I13) but only the test bundle links them: no shipped target depends on them or imports them
        let yml = try String(contentsOf: Repo.root.appendingPathComponent("ios/project.yml"), encoding: .utf8)
        for target in ["Updraft", "UpdraftBroadcast", "UpdraftShare", "UpdraftWidgets"] {
            let block = yml.components(separatedBy: "\n  \(target):\n").dropFirst().first.map { $0.components(separatedBy: "\n\n").first ?? $0 } ?? ""
            XCTAssertFalse(block.contains("GateKit") || block.contains("BridgeKit") || block.contains("ControllerKit") || block.contains("path: Controller"), target)
        }
        // the controller's hands do not exist in this build: the only Hands in the app sources are NullHands
        for f in AppSourceRulesTests.swiftFiles("ios/App") + AppSourceRulesTests.swiftFiles("ios/Share") + AppSourceRulesTests.swiftFiles("ios/Widgets") + AppSourceRulesTests.swiftFiles("ios/Broadcast") {
            let c = AppSourceRulesTests.code(f.text)
            XCTAssertFalse(c.contains("CoreBluetooth") || c.contains("HidBridge") || c.contains(": Hands") || c.contains("import GateKit") || c.contains("import BridgeKit") || c.contains("import ControllerKit") || c.contains("import Vision"), f.path)
        }
    }

    func testTheDeviceChecklistHasTheIOSSectionWithConsecutiveRows() throws {
        let t = try String(contentsOf: Repo.root.appendingPathComponent("docs/DEVICE-TEST-CHECKLIST.md"), encoding: .utf8)
        XCTAssertTrue(t.contains("## iOS guide app"))
        let re = try NSRegularExpression(pattern: #"^\| G(\d+) \|"#, options: .anchorsMatchLines)
        let ns = t as NSString
        let rows = re.matches(in: t, range: NSRange(location: 0, length: ns.length)).compactMap { Int(ns.substring(with: $0.range(at: 1))) }
        XCTAssertEqual(rows, Array(1...22))
        for n in ["red status-bar indicator", "memory", "Landscape", "Background audio", "Live Activity", "Control Center", "Shortcuts", "Action Button", "Share extension", "Picture in Picture", "localhost", "Arabic"] { XCTAssertTrue(t.contains(n), n) }
    }

    func testTheRecipeNamesTheActionsThatExist() throws {
        let recipe = try Self.page("ACTION-BUTTON-RECIPE.md")
        let intents = AppSourceRulesTests.swiftFiles("ios/App/Intents").map { $0.text }.joined(separator: "\n")
        for title in ["Ask Updraft", "Start guide", "Explain screenshot"] {
            XCTAssertTrue(intents.contains("static let title: LocalizedStringResource = \"\(title)\""), title)
            XCTAssertTrue(recipe.contains(title), title)
        }
        XCTAssertTrue(recipe.contains("Take Screenshot") && recipe.contains("Speak Text") && recipe.contains("Back Tap"))
    }

    func testTheTestFlightChecklistListsTheOwnerItemsAndTheAppleSetup() throws {
        let t = try Self.page("TESTFLIGHT-CHECKLIST.md")
        for n in ["Team ID", "App Group", "Keychain Sharing", "CURRENT_PROJECT_VERSION", "Archive", "Beta App Review", "Export Compliance", "ios-validate.mjs", "Owner items gathered", "icon", "privacy policy"] {
            XCTAssertTrue(t.lowercased().contains(n.lowercased()), n)
        }
    }
}
