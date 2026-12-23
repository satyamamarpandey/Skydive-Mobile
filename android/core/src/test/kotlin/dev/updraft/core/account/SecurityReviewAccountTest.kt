package dev.updraft.core.account

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Security review of the account session (docs/ACCOUNTS-SPEC.md 3.4, 3.7, 4.1, 7.1).
 *
 * 1. A sign-out is final. An answer of the service that was asked for before the sign-out (a refresh of the daily check or of "I have verified", a
 *    password change) arrives after it: it must be dropped. Before the fix it was taken as a new session: the person was signed back in with a fresh
 *    refresh token sealed on the phone, and the wall of `requireSignIn` was down again, without any touch.
 * 2. The same answer must not sign out an account that was signed in meanwhile.
 * 3. The existing-account notice (the answer to pre-hijacking, 3.6) is part of the first sealed record of a Google sign-in: a process that ends while
 *    the requests after it are still on their way cannot lose it for good.
 */
class SecurityReviewAccountTest {
    private val env = AccountEnv()
    private val fake = FakeIdentity(env.srv)
    private val s get() = env.session

    @After fun stop() { env.srv.onRequest = {}; env.srv.assertClean(); env.close() }

    private suspend fun signedIn(email: String = "person@example.com") {
        fake.createUser(email, PW, verified = true)
        assertTrue(s.signIn(email, PW).ok)
        assertEquals(AccountStatus.SIGNED_IN, s.state.value.status)
    }

    /** The person signs out while the request to [host]/[op] is on its way: the service still answers it. */
    private fun signOutWhen(op: String) {
        var done = false
        env.srv.onRequest = { r -> if (!done && r.op() == op) { done = true; runBlocking { s.signOut() } } }
    }

    private fun assertSignedOutForGood() {
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertEquals("", s.state.value.email)
        assertNull("no refresh token is sealed after a sign-out", env.store.session)
        assertNull(env.store.meta)
        assertNull("and none is in memory", runBlocking { s.idToken() })
        // a restart finds nothing either
        assertEquals(AccountStatus.SIGNED_OUT, runBlocking { AccountEnv(env.srv, env.store, mono = env.mono).session.init() }.status)
    }

    @Test fun aRefreshOfTheDailyCheckAnsweredAfterASignOutDoesNotSignThePersonBackIn() = runBlocking {
        signedIn()
        env.clock.advance(AccountSession.DAILY_CHECK_MS + 1)
        signOutWhen("token")
        assertFalse(s.dailyCheck().ok)
        assertTrue("the refresh was sent and answered", env.srv.seen.any { it.op() == "token" })
        assertSignedOutForGood()
        assertEquals("one sign-out, and no sign-in after it", listOf(AccountEvents.SIGN_IN, AccountEvents.SIGN_OUT), env.events)
    }

    @Test fun signOutOnThePendingScreenWhileIHaveVerifiedIsOnItsWayStaysSignedOut() = runBlocking {
        assertTrue(s.signUp("person@example.com", PW).ok)
        assertEquals(AccountStatus.PENDING, s.state.value.status)
        fake.verify("person@example.com")
        signOutWhen("token")
        val r = s.checkVerified()
        assertFalse(r.ok)
        assertFalse(r.verified)
        assertSignedOutForGood()
    }

    @Test fun aPasswordChangeAnsweredAfterASignOutIsNotTakenAsANewSession() = runBlocking {
        signedIn()
        assertTrue(s.reauthenticate(PW).ok)
        signOutWhen("accounts:update")
        assertFalse(s.changePassword(PW2).ok)
        assertSignedOutForGood()
    }

    @Test fun aLookupAnsweredAfterASignOutChangesNothing() = runBlocking {
        signedIn()
        env.clock.advance(AccountSession.DAILY_CHECK_MS + 1)
        signOutWhen("accounts:lookup")
        assertFalse(s.dailyCheck().ok)
        assertSignedOutForGood()
    }

    @Test fun anAnswerForTheOldAccountDoesNotSignOutTheOneThatSignedInMeanwhile() = runBlocking {
        signedIn("first@example.com")
        fake.createUser("second@example.com", PW2, verified = true)
        env.clock.advance(AccountSession.DAILY_CHECK_MS + 1)
        // While the old account's refresh is on its way the person signs out and signs in with another account; the service then says the old token is dead.
        var done = false
        env.srv.onRequest = { r ->
            if (!done && r.op() == "token") {
                done = true
                runBlocking { s.signOut(); assertTrue(s.signIn("second@example.com", PW2).ok) }
                fake.injectOnce("v1/token", Reply.err("TOKEN_EXPIRED"))
            }
        }
        s.dailyCheck()
        val st = s.state.value
        assertEquals("the newer session is untouched", AccountStatus.SIGNED_IN, st.status)
        assertEquals("second@example.com", st.email)
        assertEquals(fake.find("second@example.com")!!.localId, env.store.session!!.uid)
    }

    @Test fun theExistingAccountNoticeIsSealedWithTheSignInAndSurvivesAProcessThatEndsBeforeTheLookupAnswers() = runBlocking {
        fake.createUser("victim@gmail.com", "attackers own passphrase 1", verified = false) // case A of 3.6: the attacker signed up first
        // What a restart would find if the process ended while the first request after the sign-in was on its way.
        var metaThen: String? = null
        var seenThen: String? = null
        env.srv.onRequest = { r -> if (r.op() == "accounts:update" && metaThen == null) { metaThen = env.store.meta; seenThen = env.store.seen } }
        env.port.answers.add(FakePort.Answer(sub = "g-victim", email = "victim@gmail.com"))
        val r = s.google(GoogleIntent.SIGN_IN)
        assertTrue(r.ok)
        assertTrue(r.existing)
        assertNotNull("the request after the sign-in was seen", metaThen)
        assertNotNull("the id is already remembered as seen: a later sign-in would show no notice", seenThen)
        val crashed = MemoryTokenStore().also { it.session = env.store.session; it.meta = metaThen; it.seen = seenThen }
        val restarted = AccountEnv(env.srv, crashed, mono = env.mono).session.init()
        assertEquals(AccountStatus.SIGNED_IN, restarted.status)
        assertNotNull("the notice is there after the restart", restarted.existing)
        assertEquals(listOf("google.com"), restarted.existing!!.used)
        // and the finished flow still names the creation date
        assertNotNull(s.state.value.existing!!.createdAt)
    }
}
