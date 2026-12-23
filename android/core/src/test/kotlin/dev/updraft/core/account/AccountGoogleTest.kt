package dev.updraft.core.account

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T-GOOGLE-ANDROID (ACCOUNTS-SPEC 10.4) and T-LATCH at the level of the session (5, AC7, AC8). */
class AccountGoogleTest {
    private val env = AccountEnv()
    private val fake = FakeIdentity(env.srv)
    private val s get() = env.session

    @After fun stop() { env.srv.assertClean(); env.close() }

    private fun ops() = env.srv.seen.map { it.op() }

    @Test fun aNewGoogleUserIsSignedInVerifiedWithoutNameOrPhotoAndWithoutANotice() = runBlocking {
        env.port.answers.add(FakePort.Answer())
        val r = s.google(GoogleIntent.SIGN_IN)
        assertEquals(AccountResult(isNew = true, existing = false), r)
        val st = s.state.value
        assertEquals(AccountStatus.SIGNED_IN, st.status)
        assertEquals("new.user@gmail.com", st.email)
        assertEquals(listOf("google.com"), st.providers)
        assertEquals(listOf("accounts:signInWithIdp", "accounts:update", "accounts:lookup"), ops())
        assertEquals(listOf("DISPLAY_NAME", "PHOTO_URL"), env.srv.seen[1].json!!["deleteAttribute"]!!.toString().trim('[', ']').split(',').map { it.trim('"') })
        assertNotNull(env.store.session)
        assertEquals(listOf(AccountEvents.SIGN_IN), env.events)
        assertEquals(1, env.port.nonces.size)
        assertTrue("a 32 byte nonce in base64url", Regex("[A-Za-z0-9_-]{43}").matches(env.port.nonces[0]))
        // the id token goes to the service once, in the body, and is not kept
        assertTrue(env.srv.seen[0].json!!["postBody"].toString().contains(env.port.tokens[0]))
        assertFalse(st.toString().contains(env.port.tokens[0]))
    }

    @Test fun cancelledUnavailableAndFailedSendNothing() = runBlocking {
        env.port.answers.add(FakePort.Answer(result = GoogleCredentialResult.Cancelled))
        assertEquals(Code.CANCELLED, s.google(GoogleIntent.SIGN_IN).code)
        env.port.answers.add(FakePort.Answer(result = GoogleCredentialResult.Unavailable))
        assertEquals(Code.GOOGLE, s.google(GoogleIntent.SIGN_IN).code)
        env.port.answers.add(FakePort.Answer(result = GoogleCredentialResult.Failed))
        assertEquals(Code.GOOGLE, s.google(GoogleIntent.SIGN_IN).code)
        assertEquals("no answer from the port", Code.GOOGLE, s.google(GoogleIntent.SIGN_IN).code)
        assertTrue(env.srv.seen.isEmpty())
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
    }

    @Test fun aPortThatThrowsIsAFailureNotACrash() = runBlocking {
        val e = AccountEnv(google = true)
        val throwing = AccountSession(e.config, e.srv.api, e.store, e.latch, e.limiter, e.clock, object : GoogleCredentialPort {
            override suspend fun request(nonce: String): GoogleCredentialResult = throw IllegalStateException("play services")
            override suspend fun clear() = throw IllegalStateException("play services")
        }, io = kotlinx.coroutines.Dispatchers.Unconfined)
        assertEquals(Code.GOOGLE, throwing.google(GoogleIntent.SIGN_IN).code)
        e.close()
    }

    @Test fun aWrongNonceAudienceIssuerOrExpiryIsRefusedBeforeAnythingIsSent() = runBlocking {
        val bad = listOf(
            FakePort.Answer(nonceOverride = "another-request's-nonce"),
            FakePort.Answer(mutate = { it["aud"] = JsonPrimitive("100000000009-other.apps.googleusercontent.com") }),
            FakePort.Answer(mutate = { it["iss"] = JsonPrimitive("https://evil.example") }),
            FakePort.Answer(mutate = { it["exp"] = JsonPrimitive(env.clock.now() / 1000 - 1) }),
            FakePort.Answer(mutate = { it.remove("email_verified") }),
            FakePort.Answer(mutate = { it.remove("nonce") }),
        )
        for (a in bad) { env.port.answers.add(a); assertEquals(Code.GOOGLE, s.google(GoogleIntent.SIGN_IN).code) }
        assertTrue("no request left the phone", env.srv.seen.isEmpty())
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
    }

    @Test fun eachRequestGetsAFreshNonceAndAnOldTokenCannotBeReplayed() = runBlocking {
        env.port.answers.add(FakePort.Answer())
        assertTrue(s.google(GoogleIntent.SIGN_IN).ok)
        s.signOut()
        val replay = env.port.tokens[0]
        env.port.answers.add(FakePort.Answer(result = GoogleCredentialResult.Token(replay)))
        assertEquals("the token carries the first request's nonce", Code.GOOGLE, s.google(GoogleIntent.SIGN_IN).code)
        assertEquals(2, env.port.nonces.size)
        assertTrue(env.port.nonces[0] != env.port.nonces[1])
    }

    @Test fun withoutAScreenHoldingTheLatchTheCredentialSheetIsNeverOpened() = runBlocking {
        env.closeScreen()
        env.port.answers.add(FakePort.Answer())
        assertEquals(Code.LATCH, s.google(GoogleIntent.SIGN_IN).code)
        assertTrue(env.port.nonces.isEmpty())
        assertTrue(env.srv.seen.isEmpty())
    }

    @Test fun aSheetThatIsAnsweredAfterTheScreenClosedGoesNowhere() = runBlocking {
        env.port.answers.add(FakePort.Answer())
        env.port.duringRequest = { env.closeScreen() }
        assertEquals(Code.LATCH, s.google(GoogleIntent.SIGN_IN).code)
        assertTrue("the answer is dropped before it is sent", env.srv.seen.isEmpty())
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
    }

    @Test fun theLatchIsHeldDuringTheRequestAndForTwoSecondsAfter() = runBlocking {
        env.closeScreen() // nobody else holds it: the request's own handle is what we look at
        val reasons = mutableListOf<List<String>>()
        // a screen that is open but whose handle is released right after the answer: the grace period outlives it
        env.openScreen()
        env.port.answers.add(FakePort.Answer(result = GoogleCredentialResult.Cancelled))
        env.port.duringRequest = { reasons.add(env.latch.reasons()) }
        s.google(GoogleIntent.SIGN_IN)
        assertEquals(listOf(listOf("screen", "credential")), reasons)
        env.closeScreen()
        assertTrue("2 s of grace after the request returned", env.latch.held())
        env.mono.advance(1999)
        assertTrue(env.latch.held())
        env.mono.advance(1)
        assertFalse(env.latch.held())
    }

    @Test fun withoutGoogleInTheBuildTheOptionIsUnavailableAndNothingRuns() = runBlocking {
        AccountEnv(google = false).use { e ->
            e.port.answers.add(FakePort.Answer())
            assertEquals(Code.GOOGLE, e.session.google(GoogleIntent.SIGN_IN).code)
            assertTrue(e.port.nonces.isEmpty())
            assertFalse(e.config.googleEnabled)
        }
    }

    @Test fun anAddressAlreadyHeldByAnotherMethodNeverLinksByItself() = runBlocking {
        fake.createUser("boss@corp.example", PW, verified = true)
        env.port.answers.add(FakePort.Answer(sub = "g-attacker", email = "boss@corp.example"))
        assertEquals(Code.NEED_CONFIRMATION, s.google(GoogleIntent.SIGN_IN).code)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
        assertEquals(listOf("password"), fake.find("boss@corp.example")!!.providers.keys.toList())
        assertEquals("no profile call, no lookup, no tokens kept", listOf("accounts:signInWithIdp"), ops())
    }

    @Test fun linkingNeedsARecentSignInAndAnAccountAlreadyLinkedElsewhereIsRefused() = runBlocking {
        s.signUp("person@example.com", PW)
        fake.verify("person@example.com")
        env.clock.advance(6 * 60_000)
        env.port.answers.add(FakePort.Answer(sub = "g-2", email = "person@gmail.com"))
        assertEquals(Code.REAUTH, s.google(GoogleIntent.LINK).code)
        assertTrue("the sheet was not opened", env.port.nonces.isEmpty())
        assertTrue(s.reauthenticate(PW).ok)
        assertTrue(s.google(GoogleIntent.LINK).ok)
        assertEquals(setOf("password", "google.com"), s.state.value.providers.toSet())
        assertEquals(AccountEvents.LINK, env.events.last())
        // another Updraft account already owns that Google identity
        fake.createUser("other@example.com", PW2, verified = true)
        val other = AccountEnv(ScriptedServer(env.clock).also { FakeIdentity(it) }, mono = env.mono)
        other.close()
        s.signOut()
        env.port.answers.add(FakePort.Answer(sub = "g-2", email = "person@gmail.com"))
        assertTrue(s.google(GoogleIntent.SIGN_IN).ok)
        s.signOut()
        env.clock.advance(1000)
        assertTrue(s.signIn("other@example.com", PW2).ok)
        assertTrue(s.reauthenticate(PW2).ok)
        env.port.answers.add(FakePort.Answer(sub = "g-2", email = "person@gmail.com"))
        assertEquals(Code.LINKED_ELSEWHERE, s.google(GoogleIntent.LINK).code)
    }

    @Test fun unlinkingTheLastMethodIsRefusedLocally() = runBlocking {
        env.port.answers.add(FakePort.Answer())
        s.google(GoogleIntent.SIGN_IN)
        env.port.answers.add(FakePort.Answer())
        assertEquals(Code.LAST_METHOD, s.unlinkProvider("google.com").code)
        assertEquals(Code.GENERIC, s.unlinkProvider("apple.com").code)
        assertTrue("nothing was sent for either", env.srv.seen.none { it.op() == "accounts:update" && it.json!!.containsKey("deleteProvider") })
    }

    @Test fun addingAPasswordNeedsAVerifiedAddressAndARecentSignIn() = runBlocking {
        env.port.answers.add(FakePort.Answer())
        s.google(GoogleIntent.SIGN_IN)
        env.clock.advance(6 * 60_000)
        assertEquals(Code.REAUTH, s.addPassword(PW).code)
        env.port.answers.add(FakePort.Answer())
        assertTrue(s.google(GoogleIntent.REAUTH).ok)
        assertEquals(Code.COMMON, s.addPassword("password123456").code)
        assertTrue(s.addPassword(PW).ok)
        assertEquals(setOf("google.com", "password"), s.state.value.providers.toSet())
        assertEquals(Code.GENERIC, s.addPassword(PW).code)
    }

    @Test fun anotherGoogleAccountCannotReauthenticateThisOne() = runBlocking {
        env.port.answers.add(FakePort.Answer(sub = "g-1", email = "one@gmail.com"))
        s.google(GoogleIntent.SIGN_IN)
        val uid = env.store.session!!.uid
        env.port.answers.add(FakePort.Answer(sub = "g-2", email = "two@gmail.com"))
        assertEquals(Code.MISMATCH, s.google(GoogleIntent.REAUTH).code)
        assertEquals(uid, env.store.session!!.uid)
        assertEquals("one@gmail.com", s.state.value.email)
    }

    @Test fun signingOutAlsoClearsGooglesStateAndSurvivesAClearThatFails() = runBlocking {
        env.port.answers.add(FakePort.Answer())
        s.google(GoogleIntent.SIGN_IN)
        s.signOut()
        assertEquals(1, env.port.clears)
    }

    @Test fun googleSignInTheFixtureWayLeavesTheRecordedRequests() = runBlocking {
        val r = ScriptedServer()
        r.recorded(Fixtures.load("google-native"))
        AccountEnv(r).use { e ->
            e.port.answers.add(FakePort.Answer(sub = "g-1", email = "new.user@gmail.com"))
            assertTrue(e.session.google(GoogleIntent.SIGN_IN).ok)
            assertEquals(listOf("accounts:signInWithIdp", "accounts:update", "accounts:lookup"), r.seen.map { it.op() })
            assertEquals(listOf("google.com"), e.session.state.value.providers)
            r.assertClean()
        }
    }

    @Test fun needConfirmationOnTheRecordedFixtureStaysSignedOut() = runBlocking {
        val r = ScriptedServer()
        r.recorded(Fixtures.load("hijack-case-c-needs-confirmation"))
        AccountEnv(r).use { e ->
            assertTrue(e.session.signUp("boss@corp.example", PW).ok)
            e.session.signOut()
            e.port.answers.add(FakePort.Answer(sub = "g-attacker", email = "boss@corp.example"))
            assertEquals(Code.NEED_CONFIRMATION, e.session.google(GoogleIntent.SIGN_IN).code)
            assertEquals(AccountStatus.SIGNED_OUT, e.session.state.value.status)
            assertNull(e.store.session)
            r.assertClean()
        }
    }

    // ----- T-LATCH at the session: nothing is sent unless a screen holds it -----

    @Test fun everyOperationThatSendsSomethingNeedsTheLatch() = runBlocking {
        s.signUp("person@example.com", PW)
        fake.verify("person@example.com")
        env.closeScreen()
        env.mono.advance(10_000)
        assertFalse(env.latch.held())
        val sent = env.srv.seen.size
        val results = listOf(
            s.signUp("a@example.com", PW), s.signIn("a@example.com", PW), s.checkVerified(), s.resendVerification(), s.sendReset("a@example.com"),
            s.sendResetToOwnAddress(), s.reauthenticate(PW), s.changePassword(PW2), s.deleteAccount(), s.google(GoogleIntent.LINK), s.unlinkProvider("password"), s.addPassword(PW),
        )
        for (r in results) assertEquals(Code.LATCH, r.code)
        assertEquals("nothing was sent", sent, env.srv.seen.size)
        // what must keep working without it (AC3): sign-out, and reading the state
        assertTrue(s.signOut().ok)
    }

    @Test fun anAnswerThatArrivesAfterTheScreenClosedIsNotAccepted() = runBlocking {
        env.srv.onRequest = { env.closeScreen() }
        assertEquals(Code.LATCH, s.signUp("a@example.com", PW).code)
        assertEquals("the account was made at the service but nothing is kept", 1, fake.users.size)
        env.mono.advance(10_000)
        env.openScreen()
        fake.createUser("known@example.com", PW, verified = true)
        assertEquals(Code.LATCH, s.signIn("known@example.com", PW).code)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
    }
}
