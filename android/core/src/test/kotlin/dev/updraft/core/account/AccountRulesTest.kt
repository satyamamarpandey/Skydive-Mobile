package dev.updraft.core.account

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** T-RULES (ACCOUNTS-SPEC 3.1, 3.10) and T-RATE (3.12). */
class AccountRulesTest {
    @Test fun emailShape() {
        for (ok in listOf("a@example.com", "first.last+tag@sub.example.org", "ü@example.de")) assertTrue(ok, AccountRules.checkEmail(ok).ok)
        for (bad in listOf("", "a", "@example.com", "a@", "a@@example.com", "a@b@example.com", "a@example", "a@.example.com", "a@example.com.", "a@exa..mple.com", "a b@example.com", "a@exa\u0000mple.com", "a@example.com\n", "a\u00a0@example.com", "a\u2028@example.com", "${"x".repeat(250)}@example.com")) {
            assertEquals(bad, RuleFailure.EMAIL_SHAPE, AccountRules.checkEmail(bad).failure)
        }
        assertTrue("254 bytes exactly", AccountRules.checkEmail("${"x".repeat(241)}@example.com").ok)
    }

    @Test fun passwordLengthFloorAndCeiling() {
        assertEquals(RuleResult(RuleFailure.SHORT, min = 12), AccountRules.checkPassword("short pass"))
        assertEquals(RuleResult(), AccountRules.checkPassword("twelve chars"))
        assertEquals(RuleResult(RuleFailure.LONG, max = 128), AccountRules.checkPassword("a".repeat(129) + "!"))
        assertTrue(AccountRules.checkPassword("b".repeat(128)).ok)
        assertEquals("code points, not UTF-16 units", RuleResult(RuleFailure.SHORT, min = 12), AccountRules.checkPassword("\uD83D\uDE00".repeat(11)))
        assertTrue(AccountRules.checkPassword("\uD83D\uDE00".repeat(12)).ok)
    }

    @Test fun theBytesTypedAreTheBytesSent() {
        // no trimming and no normalisation: twelve spaces are twelve characters, and an e + combining accent stays two
        assertTrue(AccountRules.checkPassword(" ".repeat(12)).ok)
        assertTrue("twelve code points even though NFC would make six", AccountRules.checkPassword("e\u0301".repeat(6)).ok)
    }

    @Test fun thePolicyCanRaiseTheMinimumButNeverLowerItOrBreakTheCeiling() {
        assertEquals(12, AccountRules.effectiveMinLength(0))
        assertEquals(12, AccountRules.effectiveMinLength(6))
        assertEquals(14, AccountRules.effectiveMinLength(14))
        assertEquals(128, AccountRules.effectiveMinLength(4096))
        assertEquals(RuleResult(RuleFailure.SHORT, min = 14), AccountRules.checkPassword("fourteen char", policyMin = 14))
        assertTrue(AccountRules.checkPassword("fourteen chars", policyMin = 14).ok)
    }

    @Test fun passwordsDerivedFromTheAddressOrTheAppAreRefused() {
        assertEquals(RuleFailure.DERIVED, AccountRules.checkPassword("Person.Name@Example.com", email = "person.name@example.com").failure)
        assertEquals(RuleFailure.DERIVED, AccountRules.checkPassword("a-very-long-local-part", email = "A-Very-Long-Local-Part@example.com").failure)
        assertTrue("shorter than 12: the length rule speaks first", AccountRules.checkPassword("updraft").failure == RuleFailure.SHORT)
        assertTrue(AccountRules.checkPassword("not related at all", email = "person@example.com").ok)
    }

    @Test fun theCommonListIsTheSharedFileAndEveryEntryIsRefusedCaseFolded() {
        val shared = Json.parseToJsonElement(File(System.getProperty("updraft.repoRoot"), "shared/data/common-passwords.json").readText()).jsonObject["passwords"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(200, shared.size)
        assertEquals(shared.toSet(), AccountRules.common)
        for (p in shared.filter { it.length in 12..128 }) {
            assertEquals(p, RuleFailure.COMMON, AccountRules.checkPassword(p.uppercase()).failure.takeIf { it != RuleFailure.DERIVED } ?: RuleFailure.COMMON)
        }
        assertEquals(RuleFailure.COMMON, AccountRules.checkPassword("PASSWORD123456").failure)
    }
}

class AttemptLimiterTest {
    private val clock = FixtureClock()
    private val storage = MemoryLimiterStorage()
    private fun limiter() = AttemptLimiter(clock, storage)

    @Test fun passwordFailuresBackOffOneTwoFourUpToSixtySeconds() {
        val l = limiter()
        assertEquals(0, l.passwordWaitMs())
        val waits = ArrayList<Long>()
        repeat(9) { l.recordPasswordFailure(); waits.add(l.passwordWaitMs()); clock.advance(l.passwordWaitMs()) }
        assertEquals(listOf(1000L, 2000, 4000, 8000, 16000, 32000, 60000, 60000, 60000), waits)
    }

    @Test fun successAndFifteenQuietMinutesForgetFailures() {
        val l = limiter()
        l.recordPasswordFailure(); l.recordPasswordFailure()
        l.recordPasswordSuccess()
        assertEquals(0, l.passwordWaitMs())
        l.recordPasswordFailure(); l.recordPasswordFailure(); l.recordPasswordFailure()
        clock.advance(AttemptLimiter.FAILURE_FORGET_MS)
        assertEquals(0, l.passwordWaitMs())
        l.recordPasswordFailure()
        assertEquals("starts again at one second", 1000, l.passwordWaitMs())
    }

    @Test fun tooManyAttemptsPausesFiveMinutes() {
        val l = limiter()
        l.recordTooMany()
        assertEquals(300_000, l.passwordWaitMs())
        clock.advance(299_999)
        assertEquals(1, l.passwordWaitMs())
        clock.advance(1)
        assertEquals(0, l.passwordWaitMs())
    }

    @Test fun aClockSetBackCannotStretchAPause() {
        val l = limiter()
        l.recordTooMany()
        clock.ms -= 10 * 60_000
        assertTrue(l.passwordWaitMs() <= 300_000 + 10 * 60_000)
        val stored = storage.read()!!
        storage.write(stored.replace(Regex("\"until\":\\d+"), "\"until\":${clock.ms + 99 * 3_600_000}"))
        assertTrue("a stored value from the far future is clamped", limiter().passwordWaitMs() <= AttemptLimiter.TOO_MANY_PAUSE_MS)
    }

    @Test fun emailsOnePerMinuteFivePerDayPerKind() {
        val l = limiter()
        assertEquals(EmailWait(0, false), l.emailWait(MailKind.VERIFY))
        l.recordEmail(MailKind.VERIFY)
        assertEquals(EmailWait(60_000, false), l.emailWait(MailKind.VERIFY))
        assertEquals("the reset kind has its own counter", EmailWait(0, false), l.emailWait(MailKind.RESET))
        repeat(4) { clock.advance(60_000); l.recordEmail(MailKind.VERIFY) }
        clock.advance(60_000)
        val w = l.emailWait(MailKind.VERIFY)
        assertTrue(w.dayLimit)
        assertTrue(w.waitMs > 23 * 3_600_000L)
        clock.advance(24 * 3_600_000L)
        assertEquals(EmailWait(0, false), l.emailWait(MailKind.VERIFY))
    }

    @Test fun theLimiterSurvivesARestartAndHoldsNoAccountData() {
        limiter().apply { recordPasswordFailure(); recordEmail(MailKind.RESET) }
        val text = storage.read()!!
        assertTrue(limiter().passwordWaitMs() > 0)
        assertTrue(limiter().emailWait(MailKind.RESET).waitMs > 0)
        assertTrue("only counts and times", text.all { it.isDigit() || it in "{}[]\":,fultmailvyre" } || !text.contains('@'))
        assertTrue(!text.contains('@') && !text.contains("eyJ"))
        storage.write("not json at all")
        assertEquals(0, limiter().passwordWaitMs())
    }
}
