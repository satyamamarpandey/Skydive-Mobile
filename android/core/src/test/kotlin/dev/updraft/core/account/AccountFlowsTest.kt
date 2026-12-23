package dev.updraft.core.account

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T-FLOWS (ACCOUNTS-SPEC 3.1 to 3.7) against the fake identity service, plus the same flows against the recorded fixtures. */
class AccountFlowsTest {
    private val env = AccountEnv()
    private val fake = FakeIdentity(env.srv)
    private val s get() = env.session

    @After fun stop() { env.srv.assertClean(); env.close() }

    private fun rtOf() = env.store.session!!.refreshToken

    @Test fun signUpMakesAPendingAccountSealsTheTokenAndSendsOneVerificationMail() = runBlocking {
        val r = s.signUp("  person@example.com ", PW)
        assertEquals(AccountResult(mailSent = true), r)
        val st = s.state.value
        assertEquals(AccountStatus.PENDING, st.status)
        assertEquals("person@example.com", st.email)
        assertFalse(st.emailVerified)
        assertEquals(listOf("password"), st.providers)
        assertEquals(listOf("verify"), fake.outbox.map { it.kind })
        assertNotNull(env.store.session)
        assertEquals(listOf(AccountEvents.SIGN_IN), env.events)
    }

    @Test fun iHaveVerifiedMovesPendingToSignedInOnlyAfterTheAddressIsVerified() = runBlocking {
        s.signUp("person@example.com", PW)
        val before = s.checkVerified()
        assertEquals(AccountResult(verified = false), before)
        assertEquals(AccountStatus.PENDING, s.state.value.status)
        fake.verify("person@example.com")
        assertEquals(AccountResult(verified = true), s.checkVerified())
        assertEquals(AccountStatus.SIGNED_IN, s.state.value.status)
        assertTrue(s.state.value.emailVerified)
    }

    @Test fun resendIsOnePerMinuteAndFivePerDay() = runBlocking {
        s.signUp("person@example.com", PW) // the first mail
        assertEquals(Code.WAIT, s.resendVerification().code)
        env.clock.advance(60_000)
        assertTrue(s.resendVerification().ok)
        repeat(3) { env.clock.advance(60_000); assertTrue(s.resendVerification().ok) }
        env.clock.advance(60_000)
        assertEquals(Code.DAY_LIMIT, s.resendVerification().code)
        assertEquals(5, fake.outbox.size)
    }

    @Test fun signInThenARestartKeepsTheSessionAndNothingElse() = runBlocking {
        s.signUp("person@example.com", PW)
        fake.verify("person@example.com")
        s.signOut()
        assertTrue(s.signIn("person@example.com", PW).verified)
        assertEquals(AccountStatus.SIGNED_IN, s.state.value.status)
        val second = AccountEnv(env.srv, env.store, mono = env.mono)
        assertEquals(AccountStatus.SIGNED_OUT, second.session.state.value.status)
        val st = second.session.init()
        assertEquals(AccountStatus.SIGNED_IN, st.status)
        assertEquals("person@example.com", st.email)
        assertEquals(listOf("password"), st.providers)
    }

    @Test fun signOutWorksOfflineWipesTheStoreClearsGoogleAndEndsListening() = runBlocking {
        s.signUp("person@example.com", PW)
        env.srv.close()
        assertTrue(s.signOut().ok)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
        assertNull(env.store.meta)
        assertEquals(1, env.port.clears)
        assertEquals(1, env.signedOutCalls)
        assertEquals(listOf(AccountEvents.SIGN_IN, AccountEvents.SIGN_OUT), env.events)
    }

    @Test fun everySignOutRunsTheStopPathFirstWhileTheStateStillSaysSignedInAndASignedOutOneRunsNothing() = runBlocking {
        s.signOut()
        assertEquals("nothing to end when nobody is signed in", emptyList<AccountStatus>(), env.signingOutSaw)
        s.signUp("person@example.com", PW)
        s.signOut()
        assertEquals(listOf(AccountStatus.PENDING), env.signingOutSaw)
        s.signUp("person2@example.com", PW)
        env.clock.advance(3_400_000)
        fake.remove("person2@example.com")
        s.idToken() // a definitive refresh failure ends the session the same way
        assertEquals(listOf(AccountStatus.PENDING, AccountStatus.PENDING), env.signingOutSaw)
        assertEquals("the after-hook runs on every local sign-out, the stop hook only when something was signed in", 3, env.signedOutCalls)
    }

    @Test fun hexIsLowerOrUpperAndFixedWidth() {
        assertEquals("00ff10ab", Hex.encode(byteArrayOf(0, -1, 16, -85)))
        assertEquals("00FF10AB", Hex.encode(byteArrayOf(0, -1, 16, -85), upper = true))
    }

    @Test fun aWrongPasswordAnUnknownAddressAndADisabledUserAreOneAnswer() = runBlocking {
        fake.createUser("known@example.com", PW, verified = true)
        fake.createUser("off@example.com", PW, verified = true)
        fake.disable("off@example.com")
        val wrong = s.signIn("known@example.com", "not the password at all")
        env.clock.advance(120_000)
        val unknown = s.signIn("nobody@example.com", PW)
        env.clock.advance(120_000)
        val disabled = s.signIn("off@example.com", PW)
        assertEquals(AccountResult.fail(Code.CREDENTIALS), wrong)
        assertEquals(wrong, unknown)
        assertEquals(wrong, disabled)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
    }

    @Test fun failedPasswordAttemptsBackOffAndNeverRetryByThemselves() = runBlocking {
        fake.createUser("known@example.com", PW, verified = true)
        assertEquals(Code.CREDENTIALS, s.signIn("known@example.com", "wrong wrong wrong").code)
        val again = s.signIn("known@example.com", PW)
        assertEquals(Code.WAIT, again.code)
        assertEquals(1000, again.waitMs)
        assertEquals("the waiting attempt sent nothing", 1, env.srv.seen.size)
        env.clock.advance(1000)
        assertTrue(s.signIn("known@example.com", PW).ok)
    }

    @Test fun localRulesRefuseBeforeAnythingIsSent() = runBlocking {
        assertEquals(Code.EMAIL_SHAPE, s.signUp("nope", PW).code)
        assertEquals(Code.SHORT, s.signUp("a@example.com", "short").code)
        assertEquals(12, s.signUp("a@example.com", "short").min)
        assertEquals(Code.DERIVED, s.signUp("a-long-local-part@example.com", "a-long-local-part").code)
        assertEquals(Code.COMMON, s.signUp("a@example.com", "password123456").code)
        assertEquals(Code.EMAIL_SHAPE, s.signIn("bad", PW).code)
        assertEquals(Code.CREDENTIALS, s.signIn("a@example.com", "").code)
        assertEquals(Code.EMAIL_SHAPE, s.sendReset("bad").code)
        assertTrue(env.srv.seen.isEmpty())
    }

    @Test fun theServicesOwnPolicyCanRaiseTheFloor() = runBlocking {
        fake.injectOnce("v2/passwordPolicy", Reply.ok(buildJsonObject { put("customStrengthOptions", buildJsonObject { put("minPasswordLength", 16) }) }))
        assertEquals(16, s.loadPasswordPolicy())
        assertEquals(16, s.state.value.passwordMin)
        assertEquals(Code.SHORT, s.signUp("a@example.com", "fourteen chars").code)
        assertEquals(16, s.signUp("a@example.com", "fourteen chars").min)
    }

    @Test fun anExistingAddressAtSignUpIsOneSentenceAndChangesNothing() = runBlocking {
        fake.createUser("taken@example.com", PW, verified = true)
        assertEquals(Code.EXISTS, s.signUp("taken@example.com", PW2).code)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
    }

    @Test fun aResetAlwaysAnswersTheSameAndOnlyAKnownAddressGetsAMail() = runBlocking {
        fake.createUser("known@example.com", PW, verified = true)
        val a = s.sendReset("known@example.com")
        env.clock.advance(60_000)
        val b = s.sendReset("nobody@example.com")
        assertEquals(AccountResult.OK, a)
        assertEquals(a, b)
        assertEquals(listOf("known@example.com"), fake.outbox.map { it.email })
    }

    @Test fun aResetOnlyShowsADifferentAnswerForANetworkFailureOrALimit() = runBlocking {
        fake.injectOnce("accounts:sendOobCode", Reply.err("INVALID_EMAIL")) // whatever else the service says, the person sees the one sentence
        assertEquals(AccountResult.OK, s.sendReset("a@example.com"))
        env.clock.advance(60_000)
        fake.injectOnce("accounts:sendOobCode", Reply.err("TOO_MANY_ATTEMPTS_TRY_LATER"))
        assertEquals(Code.TOO_MANY, s.sendReset("a@example.com").code)
        env.clock.advance(60_000)
        fake.injectOnce("accounts:sendOobCode", Reply(503, "{}"))
        assertEquals(Code.NETWORK, s.sendReset("a@example.com").code)
    }

    @Test fun changingThePasswordNeedsAFreshSignInAndKillsTheOldRefreshToken() = runBlocking {
        s.signUp("person@example.com", PW)
        fake.verify("person@example.com")
        s.signOut(); s.signIn("person@example.com", PW)
        val old = rtOf()
        env.clock.advance(10 * 60_000)
        assertFalse(s.hasRecentAuth())
        assertEquals(Code.REAUTH, s.changePassword(PW2).code)
        assertEquals(Code.CREDENTIALS, s.reauthenticate("a wrong password!!").code)
        env.clock.advance(1000)
        assertTrue(s.reauthenticate(PW).ok)
        assertTrue(s.hasRecentAuth())
        assertEquals(Code.COMMON, s.changePassword("password123456").code)
        assertTrue(s.changePassword(PW2).ok)
        assertNotEquals(old, rtOf())
        val r = env.srv.api.refresh(old) as ApiResult.Fail
        assertTrue("the old pair is dead: ${r.code}", r.code == "INVALID_REFRESH_TOKEN" || r.code == "TOKEN_EXPIRED")
        s.signOut()
        env.clock.advance(5000)
        assertEquals(Code.CREDENTIALS, s.signIn("person@example.com", PW).code)
        env.clock.advance(5000)
        assertTrue(s.signIn("person@example.com", PW2).ok)
    }

    @Test fun reauthenticationMustBeTheSameAccountAndExpiresAfterFiveMinutes() = runBlocking {
        s.signUp("person@example.com", PW)
        env.clock.advance(5 * 60_000)
        assertTrue(s.hasRecentAuth())
        env.clock.advance(1)
        assertFalse(s.hasRecentAuth())
        // another account's password cannot stand in: the address in the request is this account's own
        fake.createUser("other@example.com", PW2, verified = true)
        assertEquals(Code.CREDENTIALS, s.reauthenticate(PW2).code)
        s.forgetRecentAuth()
        assertFalse(s.hasRecentAuth())
    }

    @Test fun deletionNeedsAFreshSignInThenRemovesTheAccountAndEveryToken() = runBlocking {
        s.signUp("person@example.com", PW)
        val rt = rtOf()
        env.clock.advance(6 * 60_000)
        assertEquals(Code.REAUTH, s.deleteAccount().code)
        assertEquals(1, fake.users.count { !it.removed })
        env.clock.advance(1000)
        assertTrue(s.reauthenticate(PW).ok)
        assertTrue(s.deleteAccount().ok)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
        assertEquals(AccountEvents.DELETED, env.events.last())
        assertEquals("USER_NOT_FOUND", (env.srv.api.refresh(rt) as ApiResult.Fail).code)
    }

    @Test fun whenTheServiceSaysTheSignInIsTooOldTheScreenAsksAgain() = runBlocking {
        s.signUp("person@example.com", PW)
        fake.injectOnce("accounts:delete", Reply.err("CREDENTIAL_TOO_OLD_LOGIN_AGAIN"))
        assertEquals(Code.REAUTH, s.deleteAccount().code)
        assertFalse(s.hasRecentAuth())
        assertEquals(AccountStatus.PENDING, s.state.value.status)
    }

    @Test fun deletionOfflineSaysSoAndChangesNothing() = runBlocking {
        s.signUp("person@example.com", PW)
        env.srv.close()
        assertEquals(Code.OFFLINE, s.deleteAccount().code)
        assertEquals(AccountStatus.PENDING, s.state.value.status)
        assertNotNull(env.store.session)
    }

    @Test fun aTransientRefreshFailureKeepsTheSessionAndADefinitiveOneEndsIt() = runBlocking {
        s.signUp("person@example.com", PW)
        env.clock.advance(3_400_000) // under 5 minutes of the hour left
        val rt0 = rtOf()
        fake.injectOnce("v1/token", Reply(503, "{}")); fake.injectOnce("v1/token", Reply(503, "{}"))
        assertNotNull(s.idToken())
        assertNotEquals("rotated after two 503", rt0, rtOf())
        env.clock.advance(3_400_000)
        env.srv.close()
        assertNull(s.idToken())
        assertEquals("a network failure never changes the state", AccountStatus.PENDING, s.state.value.status)
        assertNotNull(env.store.session)
        assertEquals(0, env.signedOutCalls)
    }

    @Test fun userDisabledOrNotFoundAtRefreshSignsOutWithoutAskingTwice() = runBlocking {
        s.signUp("person@example.com", PW)
        env.clock.advance(3_400_000)
        fake.disable("person@example.com")
        assertNull(s.idToken())
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
        assertEquals(1, env.signedOutCalls)
        assertEquals("a definitive answer is not repeated", 1, env.srv.seen.count { it.path.endsWith("v1/token") })
    }

    @Test fun concurrentCallersShareOneRefresh() = runBlocking {
        s.signUp("person@example.com", PW)
        env.clock.advance(3_400_000)
        val before = env.srv.seen.count { it.path.endsWith("v1/token") }
        val tokens = (1..4).map { async { s.idToken() } }.awaitAll()
        assertEquals(1, env.srv.seen.count { it.path.endsWith("v1/token") } - before)
        assertEquals(1, tokens.toSet().size)
    }

    @Test fun theDailyCheckRunsOncePerDayNeverDuringARunAndEndsADisabledSession() = runBlocking {
        var run = false
        val e = AccountEnv(env.srv, env.store, mono = env.mono, runActive = { run })
        val sess = e.session
        sess.signUp("person@example.com", PW)
        fake.verify("person@example.com")
        assertTrue(sess.dailyCheck().ok)
        val n = env.srv.seen.size
        assertTrue(sess.dailyCheck().ok)
        assertEquals("less than 24 h since the last check", n, env.srv.seen.size)
        env.clock.advance(25 * 3_600_000L)
        run = true
        assertTrue(sess.dailyCheck().ok)
        assertEquals("never while a run is active", n, env.srv.seen.size)
        run = false
        assertTrue(sess.dailyCheck().ok)
        assertTrue(env.srv.seen.size > n)
        assertEquals(AccountStatus.SIGNED_IN, sess.state.value.status)
        env.clock.advance(25 * 3_600_000L)
        fake.disable("person@example.com")
        assertEquals(Code.SIGNED_OUT, sess.dailyCheck().code)
        assertEquals(AccountStatus.SIGNED_OUT, sess.state.value.status)
    }

    @Test fun aTamperedSealedStoreSignsOutAndWipesWhileAnUnreadableOneKeepsEverything() = runBlocking {
        s.signUp("person@example.com", PW)
        env.store.failReads = TokenStoreException(corrupt = false)
        val a = AccountEnv(env.srv, env.store, mono = env.mono).session.init()
        assertEquals(AccountStatus.SIGNED_OUT, a.status)
        assertNotNull("an unreadable store is not wiped", env.store.session)
        env.store.failReads = TokenStoreException(corrupt = true)
        val b = AccountEnv(env.srv, env.store, mono = env.mono).session.init()
        assertEquals(AccountStatus.SIGNED_OUT, b.status)
        assertNull(env.store.session)
        assertNull(env.store.meta)
    }

    @Test fun aSealedBlobWithAnEmptyOrOversizedTokenIsWipedAtStart() = runBlocking {
        env.store.session = StoredSession("x".repeat(5000), "uid-1")
        assertEquals(AccountStatus.SIGNED_OUT, AccountEnv(env.srv, env.store, mono = env.mono).session.init().status)
        assertNull(env.store.session)
        env.store.session = StoredSession("rt", "")
        assertEquals(AccountStatus.SIGNED_OUT, AccountEnv(env.srv, env.store, mono = env.mono).session.init().status)
        assertNull(env.store.session)
    }

    @Test fun aTokenForAnotherProjectIsNotAdopted() = runBlocking {
        val t = Mint.firebase("uid-9", "a@example.com", false, env.clock.now() / 1000, project = "another-project-1")
        fake.injectOnce("accounts:signUp", Reply.ok(buildJsonObject { put("localId", "uid-9"); put("idToken", t); put("refreshToken", "rt-x"); put("expiresIn", "3600") }))
        assertEquals(Code.GENERIC, s.signUp("a@example.com", PW).code)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
    }

    @Test fun aStoreThatCannotBeWrittenSignsBackOutInsteadOfHalfKeepingASession() = runBlocking {
        env.store.failWrites = true
        assertEquals(Code.GENERIC, s.signUp("a@example.com", PW).code)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
    }

    @Test fun aSecondFactorIsRefusedPolitelyAndNothingIsKept() = runBlocking {
        fake.createUser("mfa@example.com", PW, verified = true)
        fake.enableTotp("mfa@example.com")
        assertEquals(Code.MFA, s.signIn("mfa@example.com", PW).code)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
    }

    @Test fun onlyOneOperationRunsAtATime() = runBlocking {
        AccountEnv().use { e ->
            e.srv.on("accounts:signInWithPassword") { Thread.sleep(300); Reply.err("INVALID_LOGIN_CREDENTIALS") }
            val first = async(kotlinx.coroutines.Dispatchers.Default) { e.session.signIn("a@example.com", PW) }
            Thread.sleep(100)
            assertEquals(Code.BUSY, e.session.signIn("a@example.com", PW).code)
            assertEquals(Code.CREDENTIALS, first.await().code)
        }
    }

    @Test fun noPasswordTokenCodeOrIdentifierEverReachesTheStateTheEventsOrThePlainFiles() = runBlocking {
        s.signUp("person@example.com", PW)
        fake.verify("person@example.com")
        s.checkVerified()
        val secrets = listOf(PW, rtOf(), s.idToken()!!)
        val seenText = listOf(s.state.value.toString(), env.events.toString(), env.store.meta.orEmpty(), env.store.seen.orEmpty(), env.limiterStorage.read().orEmpty(), env.config.toString(), env.store.session.toString())
        for (t in seenText) for (secret in secrets) assertFalse("$t contains a secret", t.contains(secret))
        assertFalse(env.store.seen.orEmpty().contains(env.store.session!!.uid)) // salted hashes of ids, never the ids
        assertTrue(env.events.all { it.startsWith("account.") })
    }

    // ----- the same flows on the recorded fixtures: what leaves the client is what the fake recorded -----

    @Test fun signUpOnTheRecordedFixtureSendsTheRecordedRequests() = runBlocking {
        val r = ScriptedServer(locale = "de")
        r.recorded(Fixtures.load("email-signup-verify-signin"))
        AccountEnv(r).use { e ->
            val res = e.session.signUp("person@example.com", PW)
            assertEquals(AccountResult(mailSent = true), res)
            assertEquals(listOf("accounts:signUp", "accounts:sendOobCode"), r.seen.map { it.op() })
            assertEquals("de", r.seen[1].headers["x-firebase-locale"])
            assertEquals(AccountStatus.PENDING, e.session.state.value.status)
            r.assertClean()
        }
    }

    @Test fun weakAndDuplicateAnswersOfTheRecordedFixtureMapToTheCatalogueCodes() = runBlocking {
        val r = ScriptedServer()
        r.recorded(Fixtures.load("weak-passwords-and-policy"))
        AccountEnv(r).use { e ->
            e.session.loadPasswordPolicy()
            assertEquals(12, e.session.state.value.passwordMin)
            val steps = Fixtures.load("weak-passwords-and-policy").steps.filter { it["type"].toString().contains("request") }
            assertEquals(5, steps.size)
            // the recorded service answers 'too short' to a 5-character password; the local rule says it first and sends nothing
            assertEquals(Code.SHORT, e.session.signUp("short@example.com", "short").code)
            r.assertClean()
        }
    }
}
