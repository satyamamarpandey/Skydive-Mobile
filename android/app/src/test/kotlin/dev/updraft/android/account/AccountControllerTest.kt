package dev.updraft.android.account

import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.android.model.AcctNext
import dev.updraft.android.model.AcctScreen
import dev.updraft.android.model.Dest
import dev.updraft.android.model.OnboardStep
import dev.updraft.core.account.AccountResult
import dev.updraft.core.account.AccountStatus
import dev.updraft.core.account.Code
import dev.updraft.core.account.GoogleIntent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The model of the account screens (docs/ACCOUNTS-SPEC.md 5, 7, 10.1) over a stand-in service: the latch, the Stop path, the wall, the flows behind the buttons. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountControllerTest {
    private fun loaded(rig: AccountRig) { runBlocking { rig.controller.load() } }

    @Test fun enteringStopsTheWholeAgentBeforeTheLatchIsGrantedAndLeavingGivesItBack() {
        val r = AccountRig(); loaded(r)
        assertFalse(r.latch.held())
        r.controller.enter()
        assertEquals("the Stop path saw the latch not yet held", listOf("stop(latch held=false)"), r.stops)
        assertTrue(r.latch.held())
        assertTrue(r.controller.latchHeld)
        r.controller.enter() // composed twice (a recomposition, a rotation): no second stop, no second handle
        assertEquals(1, r.stops.size)
        r.controller.leave()
        assertFalse(r.latch.held())
        assertFalse(r.controller.latchHeld)
    }

    @Test fun leavingForgetsTheRecentSignInSoTheNextSensitiveStepAsksAgain() {
        val r = AccountRig(); loaded(r)
        r.controller.enter(AcctScreen.SIGN_UP)
        r.controller.signUp("person@example.com", FX_PW); r.settle()
        assertTrue(r.session.hasRecentAuth())
        r.controller.leave()
        assertFalse(r.session.hasRecentAuth())
    }

    @Test fun signUpMakesTheScreenPendingAndSignInWithAPendingAccountStaysThere() {
        val r = AccountRig(); loaded(r)
        r.controller.enter(AcctScreen.SIGN_UP)
        r.controller.signUp("person@example.com", FX_PW); r.settle()
        assertEquals(AcctScreen.PENDING, r.controller.screen)
        assertEquals(AccountStatus.PENDING, r.controller.state.status)
        assertNull(r.controller.message)
        r.service.users.single().verified = true
        r.controller.iHaveVerified(); r.settle()
        assertEquals(AcctScreen.ACCOUNT, r.controller.screen)
        assertEquals(AccountStatus.SIGNED_IN, r.controller.state.status)
        r.controller.leave()
    }

    @Test fun anUnverifiedAddressSaysSoAndAFailureShowsOneCatalogueLineNeverAServerWord() {
        val r = AccountRig(); loaded(r)
        r.controller.enter(AcctScreen.SIGN_UP)
        r.controller.signUp("person@example.com", FX_PW); r.settle()
        r.controller.iHaveVerified(); r.settle()
        assertEquals("account.pending.notYet", r.controller.message?.key)
        r.controller.signOut(); r.settle()
        r.clock.advance(2000)
        r.controller.show(AcctScreen.SIGN_IN)
        r.controller.signIn("person@example.com", "not the right password at all"); r.settle()
        assertEquals("account.err.credentials", r.controller.message?.key)
        assertEquals(emptyMap<String, Any?>(), r.controller.message?.params)
        assertEquals(AcctScreen.SIGN_IN, r.controller.screen)
        r.controller.leave()
    }

    @Test fun everyCodeMapsToACatalogueKeyThatExists() {
        val r = AccountRig(); loaded(r)
        val keys = Code.entries.map { r.controller.messageFor(AccountResult(it, waitMs = 61_000, min = 12)).key }
        val strings = dev.updraft.core.i18n.NativeStrings.create()
        for (k in keys) assertTrue("$k is not in the catalogue", strings.has(k))
        assertEquals("account.minLength", r.controller.messageFor(AccountResult(Code.SHORT, min = 12)).key)
        assertEquals(mapOf("count" to 12), r.controller.messageFor(AccountResult(Code.SHORT, min = 12)).params)
        assertEquals(mapOf("count" to 2), r.controller.messageFor(AccountResult(Code.TOO_MANY, waitMs = 61_000)).params)
        assertEquals("account.pending.wait", r.controller.messageFor(AccountResult(Code.WAIT, waitMs = 30_000), resend = true).key)
        assertEquals("account.err.tooMany", r.controller.messageFor(AccountResult(Code.WAIT, waitMs = 30_000)).key)
        assertEquals("a wrong password, an unknown address and a disabled user are one line", r.controller.messageFor(AccountResult(Code.CREDENTIALS)).key, "account.err.credentials")
    }

    @Test fun theWallFollowsRequireSignInAndOnlyAVerifiedSignedInAccountLiftsIt() {
        val off = AccountRig(requireSignIn = false); loaded(off)
        assertFalse(off.controller.wallActive)
        val r = AccountRig(requireSignIn = true, start = false)
        assertFalse("not before the stored state is read: it never waits, and never flashes at a signed-in person", r.controller.wallActive)
        r.controller.start() // reads the stored state and follows the session from here on
        assertTrue(r.controller.wallActive)
        r.controller.enter(AcctScreen.SIGN_UP)
        r.controller.signUp("person@example.com", FX_PW); r.settle()
        assertTrue("a pending account does not count (3.1)", r.controller.wallActive)
        r.service.users.single().verified = true
        r.controller.iHaveVerified(); r.settle()
        assertFalse(r.controller.wallActive)
        r.controller.leave()
    }

    @Test fun signingOutRunsTheStopPathWhileStillSignedInAndThenTheWallIsUp() {
        val r = AccountRig(requireSignIn = true); loaded(r)
        r.controller.enter(AcctScreen.SIGN_UP)
        r.controller.signUp("person@example.com", FX_PW); r.settle()
        r.service.users.single().verified = true
        r.controller.iHaveVerified(); r.settle()
        r.stops.clear()
        r.controller.signOut(); r.settle()
        assertEquals(1, r.stops.count { it.startsWith("stop(signing out") })
        assertTrue(r.controller.wallActive)
        assertEquals("the wall's own choice has no skip", AcctScreen.CHOICE, r.controller.screen)
        assertEquals(1, r.port.clears)
        r.controller.leave()
    }

    @Test fun skippingIsRememberedAndNotOfferedAgainAndNeverWorksWithRequireSignIn() {
        val r = AccountRig(); loaded(r)
        assertTrue(r.controller.choiceOffered)
        r.controller.skip(); r.settle()
        assertTrue(r.store.skip)
        assertFalse(r.controller.choiceOffered)
        val wall = AccountRig(requireSignIn = true); loaded(wall)
        wall.controller.skip()
        assertFalse(wall.store.skip)
        assertFalse(wall.controller.choiceSkipped)
    }

    @Test fun deletionAsksForAFreshSignInThenDeletesAndSignsOut() {
        val r = AccountRig(); loaded(r)
        r.controller.enter(AcctScreen.SIGN_UP)
        r.controller.signUp("person@example.com", FX_PW); r.settle()
        r.service.users.single().verified = true
        r.controller.iHaveVerified(); r.settle()
        r.clock.advance(6 * 60_000)
        r.controller.requireFresh(AcctNext.DELETE)
        assertEquals(AcctScreen.REAUTH, r.controller.screen)
        r.controller.reauthPassword("wrong wrong wrong wrong"); r.settle()
        assertEquals(AcctScreen.REAUTH, r.controller.screen)
        r.clock.advance(5000)
        r.controller.reauthPassword(FX_PW); r.settle()
        assertEquals(AcctScreen.DELETE, r.controller.screen)
        r.controller.confirmDelete(); r.settle()
        assertEquals(AccountStatus.SIGNED_OUT, r.controller.state.status)
        assertTrue(r.service.users.single().removed)
        assertEquals("account.delete.done", r.controller.info?.key)
        assertEquals(AcctScreen.SIGN_IN, r.controller.screen)
        assertNull(r.store.session)
        r.controller.leave()
    }

    @Test fun aFreshSignInThatIsStillGoodSkipsTheQuestion() {
        val r = AccountRig(); loaded(r)
        r.controller.enter(AcctScreen.SIGN_UP)
        r.controller.signUp("person@example.com", FX_PW); r.settle()
        r.controller.requireFresh(AcctNext.CHANGE_PASSWORD)
        assertEquals(AcctScreen.CHANGE_PASSWORD, r.controller.screen)
        r.controller.leave()
    }

    @Test fun theLastMethodCannotBeRemovedAndNothingIsAsked() {
        val r = AccountRig(); loaded(r)
        r.controller.enter(AcctScreen.SIGN_UP)
        r.controller.signUp("person@example.com", FX_PW); r.settle()
        r.controller.remove("password")
        assertEquals("account.err.lastMethod", r.controller.message?.key)
        assertEquals(AcctScreen.PENDING, r.controller.screen)
        r.controller.leave()
    }

    @Test fun googleThatTheSheetCancelsIsOneLineAndNoState() {
        val r = AccountRig(); loaded(r)
        r.controller.enter(AcctScreen.CHOICE)
        r.controller.google(GoogleIntent.SIGN_IN); r.settle()
        assertEquals(1, r.port.calls)
        assertEquals("account.err.cancelled", r.controller.message?.key)
        assertEquals(AccountStatus.SIGNED_OUT, r.controller.state.status)
        r.controller.leave()
    }

    @Test fun nothingIsSentWithoutAScreenHoldingTheLatch() {
        val r = AccountRig(); loaded(r)
        r.controller.signIn("person@example.com", FX_PW); r.settle()
        assertEquals("account.err.generic", r.controller.message?.key)
        assertTrue(r.service.seen.isEmpty())
    }

    @Test fun theDailyCheckRunsOnlyWhenSignedInAndOnlyAfterTheStateWasRead() {
        val r = AccountRig()
        r.controller.onForeground()
        assertTrue(r.service.seen.isEmpty())
        loaded(r)
        r.controller.onForeground(); r.settle()
        assertTrue("signed out: nothing to check", r.service.seen.isEmpty())
    }

    // ----- the shell: onboarding steps and the wall around the run controls -----

    private fun shell(requireSignIn: Boolean, onboarded: Boolean = false): Pair<Rig, AccountRig> {
        val a = AccountRig(requireSignIn = requireSignIn); loaded(a)
        val rig = Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore(if (onboarded) """{"schema":1,"onboarded":true}""" else "{}"), account = a.controller)
        return rig to a
    }

    @Test fun optionalSignInIsTheLastStepOfOnboardingAndSkippingFinishesIt() {
        val (r, a) = shell(requireSignIn = false)
        val c = r.controller
        c.onboardingNext(); c.onboardingNext(); c.onboardingNext()
        assertEquals(Dest.Onboarding(OnboardStep.APPS), c.dest)
        c.closeApps()
        // The question of which mode to start in (0.1.1) comes first; the optional account choice is still the last step.
        assertEquals(Dest.Onboarding(OnboardStep.MODE), c.dest)
        c.onboardingNext()
        assertEquals(Dest.Onboarding(OnboardStep.ACCOUNT), c.dest)
        assertFalse(c.settings.onboarded)
        a.controller.skip()
        c.onboardingNext()
        assertEquals(Dest.Home, c.dest)
        assertTrue(c.settings.onboarded)
    }

    @Test fun withNoAccountConfiguredOnboardingIsExactlyToday() {
        val r = Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore("{}"))
        val c = r.controller
        assertNull(c.account)
        assertFalse(c.walled)
        c.onboardingNext(); c.onboardingNext(); c.onboardingNext()
        assertEquals(Dest.Onboarding(OnboardStep.APPS), c.dest)
        c.closeApps()
        assertEquals("the onboarding of 0.1.1: the mode question, then Home, with no account step", Dest.Onboarding(OnboardStep.MODE), c.dest)
        c.onboardingNext()
        assertEquals(Dest.Home, c.dest)
    }

    @Test fun requireSignInPutsTheSignInStepBeforeTheProviderStepSoTheWallDoesNotHideTheKeyField() {
        val (r, _) = shell(requireSignIn = true)
        val c = r.controller
        c.onboardingNext(); c.onboardingNext()
        assertEquals(Dest.Onboarding(OnboardStep.ACCOUNT), c.dest)
        c.onboardingNext()
        assertEquals(Dest.Onboarding(OnboardStep.PROVIDER), c.dest)
    }

    @Test fun wallOnTheShellFollowsTheAccountAndNothingElse() {
        val (r, a) = shell(requireSignIn = true, onboarded = true)
        assertTrue(r.controller.walled)
        assertEquals("the permissions and settings did not move", Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}""")).controller.settings, r.controller.settings)
        a.controller.enter(AcctScreen.SIGN_UP)
        a.controller.signUp("person@example.com", FX_PW); a.settle()
        a.service.users.single().verified = true
        a.controller.iHaveVerified(); a.settle()
        assertFalse(r.controller.walled)
        a.controller.leave()
    }

    @Test fun signingInAndOutChangesNoSettingNoPermissionAndNoAskLevel() {
        val (r, a) = shell(requireSignIn = false, onboarded = true)
        val before = Triple(r.controller.settings, r.controller.permissions, r.settingsStore.read())
        a.controller.enter(AcctScreen.SIGN_UP)
        a.controller.signUp("person@example.com", FX_PW); a.settle()
        a.controller.signOut(); a.settle()
        a.controller.leave()
        assertEquals(before.first, r.controller.settings)
        assertEquals(before.second, r.controller.permissions)
        assertEquals("the stored settings are byte for byte the same", before.third, r.settingsStore.read())
        assertNotNull(a.events)
    }
}
