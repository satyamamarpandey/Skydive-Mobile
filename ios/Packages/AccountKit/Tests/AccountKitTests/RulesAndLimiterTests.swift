import XCTest
@testable import AccountKit

final class RulesTests: XCTestCase {
    func testEmailShape() {
        for ok in ["a@b.co", "person@example.com", "first.last+tag@sub.example.org"] { XCTAssertNil(AccountRules.checkEmail(ok), ok) }
        XCTAssertEqual(AccountRules.checkEmail(""), .empty); XCTAssertEqual(AccountRules.checkEmail("   "), .empty)
        for bad in ["nobody", "a@b", "@b.co", "a@", "a@@b.co", "a@b@c.co", "a@b.co.", "a@.co"] { XCTAssertEqual(AccountRules.checkEmail(bad), .shape, bad) }
        XCTAssertEqual(AccountRules.checkEmail("a\u{0007}@b.co"), .controlCharacter); XCTAssertEqual(AccountRules.checkEmail("a\n@b.co"), .controlCharacter); XCTAssertEqual(AccountRules.checkEmail("a b@c.co"), .controlCharacter)
        XCTAssertEqual(AccountRules.checkEmail(String(repeating: "a", count: 250) + "@b.co"), .tooLong)
        XCTAssertNil(AccountRules.checkEmail("  person@example.com  "), "surrounding spaces are removed")
        XCTAssertEqual(AccountRules.normalizedEmail("  person@example.com "), "person@example.com")
    }

    func testPasswordFloorAndCeiling() {
        let none = Set<String>()
        XCTAssertEqual(AccountRules.checkPassword("eleven-char", email: nil, common: none), .tooShort(minimum: 12))
        XCTAssertNil(AccountRules.checkPassword("twelve-chars", email: nil, common: none))
        XCTAssertNil(AccountRules.checkPassword(String(repeating: "a", count: 128), email: nil, common: none))
        XCTAssertEqual(AccountRules.checkPassword(String(repeating: "a", count: 129), email: nil, common: none), .tooLong)
        // counted in characters (code points), not bytes
        XCTAssertNil(AccountRules.checkPassword(String(repeating: "é", count: 12), email: nil, common: none))
        XCTAssertEqual(AccountRules.checkPassword(String(repeating: "é", count: 11), email: nil, common: none), .tooShort(minimum: 12))
        // the bytes typed are the bytes sent: no trimming, no normalisation
        XCTAssertNil(AccountRules.checkPassword("            ", email: nil, common: none))
    }

    func testThePolicyCanRaiseTheMinimumNeverLowerIt() {
        let none = Set<String>()
        XCTAssertEqual(AccountRules.checkPassword("twelve-chars", email: nil, policyMinimum: 16, common: none), .tooShort(minimum: 16))
        XCTAssertNil(AccountRules.checkPassword("sixteen-chars-ok!", email: nil, policyMinimum: 16, common: none))
        XCTAssertEqual(AccountRules.checkPassword("short", email: nil, policyMinimum: 6, common: none), .tooShort(minimum: 12), "a policy of 6 cannot lower the floor")
    }

    func testPasswordsDerivedFromTheEmailOrTheNameAreRefused() {
        let none = Set<String>()
        XCTAssertEqual(AccountRules.checkPassword("Person@Example.com", email: "person@example.com", common: none), .sameAsEmail)
        XCTAssertEqual(AccountRules.checkPassword("long.local.part", email: "long.local.part@example.com", common: none), .sameAsEmail)
        XCTAssertEqual(AccountRules.checkPassword("LONG.LOCAL.PART", email: "long.local.part@example.com", common: none), .sameAsEmail)
        XCTAssertNil(AccountRules.checkPassword("long.local.part!", email: "long.local.part@example.com", common: none))
    }

    func testTheCommonListIsUsedCaseFolded() {
        XCTAssertEqual(AccountRules.checkPassword("123456789012", email: nil), .common)
        let pw = CommonPasswords.shared.first { $0.contains(where: \.isLetter) }!
        XCTAssertEqual(AccountRules.checkPassword(pw.uppercased(), email: nil), .common)
        XCTAssertNil(AccountRules.checkPassword("correct horse battery staple 1", email: "a@b.co"))
    }
}

/// T-RATE with a fake clock.
final class LimiterTests: XCTestCase {
    func make() -> (AttemptLimiter, InMemoryAccountKeyValue) { let kv = InMemoryAccountKeyValue(); return (AttemptLimiter(store: kv), kv) }

    func testBackoffIsOneTwoFourUpToSixty() {
        let (l, _) = make()
        var t = 1_000_000.0
        var waits: [Double] = []
        for _ in 0..<9 {
            l.recordFailure(nowMs: t)
            let w = l.waitBeforePasswordAttempt(nowMs: t)!
            waits.append(w)
            t += w          // wait it out, then fail again
        }
        XCTAssertEqual(waits, [1000, 2000, 4000, 8000, 16000, 32000, 60000, 60000, 60000])
        XCTAssertNil(l.waitBeforePasswordAttempt(nowMs: t))
    }

    func testASuccessOrFifteenQuietMinutesResets() {
        let (l, _) = make()
        l.recordFailure(nowMs: 0); l.recordFailure(nowMs: 1000); l.recordFailure(nowMs: 4000)
        XCTAssertEqual(l.waitBeforePasswordAttempt(nowMs: 4000), 4000)
        l.recordSuccess()
        XCTAssertNil(l.waitBeforePasswordAttempt(nowMs: 4000))
        l.recordFailure(nowMs: 10_000); l.recordFailure(nowMs: 12_000)
        XCTAssertNil(l.waitBeforePasswordAttempt(nowMs: 12_000 + 15 * 60_000 + 1), "forgotten after 15 minutes")
        l.recordFailure(nowMs: 2_000_000)
        XCTAssertEqual(l.waitBeforePasswordAttempt(nowMs: 2_000_000), 1000, "the count restarted")
    }

    func testTooManyAttemptsPausesFiveMinutes() {
        let (l, _) = make()
        l.recordTooManyAttempts(nowMs: 1000)
        XCTAssertEqual(l.waitBeforePasswordAttempt(nowMs: 1000), 300_000)
        XCTAssertEqual(l.waitBeforePasswordAttempt(nowMs: 150_000), 151_000)
        XCTAssertNil(l.waitBeforePasswordAttempt(nowMs: 301_001))
        XCTAssertNotNil(l.waitBeforeEmail(nowMs: 2000), "the pause covers email requests too")
    }

    func testEmailsOnePerMinuteAndFivePerDay() {
        let (l, _) = make()
        let day = 86_400_000.0 * 100
        XCTAssertNil(l.waitBeforeEmail(nowMs: day))
        l.recordEmailSent(nowMs: day)
        XCTAssertEqual(l.waitBeforeEmail(nowMs: day + 10_000), 50_000)
        var t = day
        for _ in 0..<4 { t += 60_000; XCTAssertNil(l.waitBeforeEmail(nowMs: t)); l.recordEmailSent(nowMs: t) }
        t += 60_000
        XCTAssertNotNil(l.waitBeforeEmail(nowMs: t), "five today: no sixth")
        XCTAssertEqual(l.waitBeforeEmail(nowMs: t), day + 86_400_000 - t)
        XCTAssertNil(l.waitBeforeEmail(nowMs: day + 86_400_000 + 1), "the next day starts again")
    }

    func testTheNumbersSurviveARestartAndHoldNoAccountData() {
        let (l, kv) = make()
        l.recordFailure(nowMs: 5000)
        let again = AttemptLimiter(store: kv)
        XCTAssertEqual(again.waitBeforePasswordAttempt(nowMs: 5000), 1000)
        let text = String(data: kv.data(forKey: AttemptLimiter.storageKey)!, encoding: .utf8)!
        XCTAssertFalse(text.contains("@")); XCTAssertEqual(Set(text.components(separatedBy: "\"").filter { $0.first?.isLetter == true }), ["failures", "lastFailureMs", "pausedUntilMs", "lastEmailMs", "emailDay", "emailCount"])
    }
}
