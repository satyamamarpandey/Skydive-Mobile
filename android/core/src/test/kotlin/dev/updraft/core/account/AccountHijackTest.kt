package dev.updraft.core.account

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T-HIJACK: the cases A to G of ACCOUNTS-SPEC 3.6, scripted against the fake (each case is also a recorded fixture, see the contract test). */
class AccountHijackTest {
    private val env = AccountEnv()
    private val fake = FakeIdentity(env.srv)
    private val s get() = env.session

    @After fun stop() { env.srv.assertClean(); env.close() }

    private suspend fun victimSignsInWithGoogle(email: String, sub: String = "g-victim"): AccountResult {
        env.port.answers.add(FakePort.Answer(sub = sub, email = email))
        return s.google(GoogleIntent.SIGN_IN)
    }

    @Test fun caseA_thePrehijackedAccountShowsTheNoticeUntilAnsweredAndStartFreshMakesANewOne() = runBlocking {
        fake.createUser("victim@gmail.com", "attackers own passphrase 1", verified = false) // the attacker signed up with the victim's address
        val r = victimSignsInWithGoogle("victim@gmail.com")
        assertTrue(r.ok)
        assertTrue("the existing-account notice is up", r.existing)
        val st = s.state.value
        assertEquals(AccountStatus.SIGNED_IN, st.status)
        assertEquals(listOf("google.com"), st.providers) // the password was overwritten by the trusted provider
        assertNotNull(st.existing)
        assertEquals(listOf("google.com"), st.existing!!.used)
        assertNotNull("it names the creation date", st.existing.createdAt)
        // it is not a toast: it survives a restart and stays until the person answers
        val restarted = AccountEnv(env.srv, env.store, mono = env.mono).session.init()
        assertEquals(st.existing, restarted.existing)
        // Start fresh: re-authenticate, delete, sign in again: a new localId; every old refresh token dies with USER_NOT_FOUND
        val oldUid = env.store.session!!.uid
        val oldRt = env.store.session!!.refreshToken
        env.port.answers.add(FakePort.Answer(sub = "g-victim", email = "victim@gmail.com"))
        assertTrue(s.google(GoogleIntent.REAUTH).ok)
        assertTrue(s.deleteAccount().ok)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        val again = victimSignsInWithGoogle("victim@gmail.com")
        assertTrue(again.ok)
        assertTrue(again.isNew)
        assertFalse("a new account: no notice", again.existing)
        assertNotEquals(oldUid, env.store.session!!.uid)
        assertEquals("USER_NOT_FOUND", (env.srv.api.refresh(oldRt) as ApiResult.Fail).code)
    }

    @Test fun theNoticeStaysUntilItIsAnswered() = runBlocking {
        fake.createUser("victim@gmail.com", "attackers own passphrase 1", verified = false)
        victimSignsInWithGoogle("victim@gmail.com")
        assertNotNull(s.state.value.existing)
        s.dailyCheck(force = true)
        assertNotNull("a check does not clear it", s.state.value.existing)
        s.acknowledgeExisting()
        assertNull(s.state.value.existing)
        assertNull(AccountEnv(env.srv, env.store, mono = env.mono).session.init().existing)
    }

    @Test fun caseA2_theVictimVerifiedTheAttackersAccountSoBothMethodsStayAndTheNoticeSaysSo() = runBlocking {
        fake.createUser("victim@gmail.com", "attackers own passphrase 1", verified = false)
        fake.verify("victim@gmail.com") // the victim opened the unsolicited verification link
        val r = victimSignsInWithGoogle("victim@gmail.com")
        assertTrue(r.existing)
        assertEquals(setOf("password", "google.com"), s.state.value.providers.toSet())
        assertEquals("only Google was used on this device", listOf("google.com"), s.state.value.existing!!.used)
        // "Send me a reset link" goes to the account's own address, and a reset expires the attacker's sessions
        assertTrue(s.sendResetToOwnAddress().ok)
        assertEquals(listOf("reset" to "victim@gmail.com"), fake.outbox.map { it.kind to it.email })
        env.clock.advance(1000)
        fake.reset("victim@gmail.com", PW2)
        env.clock.advance(3_400_000)
        assertNull("our own token died with the reset too", s.idToken())
    }

    @Test fun caseB_anAttackerCannotAddAPasswordToAGoogleAccount() = runBlocking {
        victimSignsInWithGoogle("victim@gmail.com")
        s.signOut()
        env.clock.advance(1000)
        assertEquals(Code.EXISTS, s.signUp("victim@gmail.com", PW).code)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
    }

    @Test fun caseC_anUntrustedAddressNeverLinksAndKeepsNothing() = runBlocking {
        fake.createUser("boss@corp.example", PW, verified = true)
        assertEquals(Code.NEED_CONFIRMATION, victimSignsInWithGoogle("boss@corp.example", "g-attacker").code)
        assertEquals(AccountStatus.SIGNED_OUT, s.state.value.status)
        assertNull(env.store.session)
        assertNull(s.state.value.existing)
    }

    @Test fun caseD_aVerifiedPasswordAccountThatThisInstallHeldGetsBothMethodsWithoutANotice() = runBlocking {
        s.signUp("same@gmail.com", PW)
        fake.verify("same@gmail.com")
        s.checkVerified()
        s.signOut()
        env.clock.advance(1000)
        val r = victimSignsInWithGoogle("same@gmail.com", "g-same")
        assertTrue(r.ok)
        assertFalse("this install held the account before: no notice", r.existing)
        assertEquals(setOf("password", "google.com"), s.state.value.providers.toSet())
    }

    @Test fun caseD2_aVerifiedPasswordAccountThisInstallNeverHeldGetsTheNotice() = runBlocking {
        fake.createUser("same@gmail.com", PW, verified = true)
        val r = victimSignsInWithGoogle("same@gmail.com", "g-same")
        assertTrue(r.existing)
        assertEquals(setOf("password", "google.com"), s.state.value.providers.toSet())
    }

    @Test fun caseE_aResultThatAnswersAnotherRequestIsDropped() = runBlocking {
        // login CSRF: a token minted for someone else's nonce
        env.port.answers.add(FakePort.Answer(nonceOverride = "attackers-nonce-attackers-nonce-attackers"))
        assertEquals(Code.GOOGLE, s.google(GoogleIntent.SIGN_IN).code)
        assertTrue(env.srv.seen.isEmpty())
    }

    @Test fun caseF_aStolenSessionCannotChangeThePasswordLinkOrDeleteWithoutAFreshSignIn() = runBlocking {
        s.signUp("person@example.com", PW)
        fake.verify("person@example.com")
        s.checkVerified()
        // a session restored from the sealed store has no recent sign-in
        val stolen = AccountEnv(env.srv, env.store, mono = env.mono)
        stolen.session.init()
        assertFalse(stolen.session.hasRecentAuth())
        assertEquals(Code.REAUTH, stolen.session.changePassword(PW2).code)
        assertEquals(Code.REAUTH, stolen.session.deleteAccount().code)
        stolen.port.answers.add(FakePort.Answer(sub = "attacker", email = "attacker@gmail.com"))
        assertEquals(Code.REAUTH, stolen.session.google(GoogleIntent.LINK).code)
        assertTrue(stolen.port.nonces.isEmpty())
        assertEquals(listOf("password"), fake.find("person@example.com")!!.providers.keys.toList())
    }

    @Test fun caseG_aMethodPlantedBeforeTheVictimArrivedIsListedInTheNotice() = runBlocking {
        fake.createUser("g@gmail.com", "attackers own passphrase 1", verified = true)
        fake.linkProviderDirect("g@gmail.com", "apple.com", "attacker-apple-sub") // planted by calling the API directly
        val r = victimSignsInWithGoogle("g@gmail.com", "victim-google-sub")
        assertTrue(r.existing)
        assertEquals(setOf("password", "apple.com", "google.com"), s.state.value.providers.toSet())
        assertEquals("only Google was used on this device", listOf("google.com"), s.state.value.existing!!.used)
    }
}
