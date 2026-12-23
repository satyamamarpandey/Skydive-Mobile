import XCTest
@testable import AccountKit

final class StringsTests: XCTestCase {
    func testEveryErrorHasASentenceAndNoneEchoesAServerWord() {
        let all: [AuthError] = [.network, .credentials, .tooManyAttempts(waitMs: 1), .emailExists, .invalidEmail, .weakPassword, .operationNotAllowed, .needsFreshSignIn, .sessionEnded,
                                .alreadyLinked, .rejectedSignIn, .secondFactorUnsupported, .needsConfirmation, .cancelled, .notAllowedNow, .lastMethod, .unavailable, .other]
        XCTAssertEqual(Set(all.map(\.messageKey)).count, all.count, "one sentence per error")
        for e in all {
            let t = AccountStrings.errorText(e)
            XCTAssertFalse(t.isEmpty, "\(e)")
            XCTAssertNil(t.range(of: "[A-Z_]{6,}", options: .regularExpression), "\(e): the catalogue sentence shows no service code")
        }
    }

    func testPlaceholdersAreFilledAndNoneIsLeftOpen() {
        XCTAssertEqual(AccountStrings.text("account.signedInAs", ["email": "a@b.co"]), "Signed in as a@b.co")
        for (k, v) in AccountStrings.en { XCTAssertNil(v.range(of: "\\{[a-z]+\\}", options: .regularExpression) .flatMap { _ in ["account.signedInAs", "account.pending.body", "account.link.added", "account.link.removed", "account.notice.body", "account.password.advice"].contains(k) ? nil : k }, k) }
    }

    func testTheSectionOneSentenceIsThereInTheAboutText() {
        let about = AccountStrings.text("account.about")
        for part in ["only identifies you", "email address", "does not sync, back up or unlock anything", "stay on this device"] { XCTAssertTrue(about.contains(part), part) }
    }

    func testEveryAccountKeyUsedByTheAppExistsAndThereIsNoOtherUse() throws {
        var used = Set<String>()
        for dir in ["ios/App", "ios/ControllerApp"] {
            let e = FileManager.default.enumerator(at: Repo.root.appendingPathComponent(dir), includingPropertiesForKeys: nil)!
            for case let url as URL in e where url.pathExtension == "swift" {
                let text = try String(contentsOf: url, encoding: .utf8)
                let re = try NSRegularExpression(pattern: "\"(account\\.[A-Za-z0-9.]+)\"")
                for m in re.matches(in: text, range: NSRange(location: 0, length: (text as NSString).length)) { used.insert((text as NSString).substring(with: m.range(at: 1))) }
            }
        }
        for k in used { XCTAssertNotNil(AccountStrings.en[k], "unknown key \(k)") }
        let errKeys = Set(AccountStrings.en.keys.filter { $0.hasPrefix("account.err.") })
        XCTAssertEqual(errKeys.count, 18)
    }
}
