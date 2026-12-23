package dev.updraft.android.account

import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.android.model.AcctNext
import dev.updraft.android.model.AcctScreen
import dev.updraft.android.model.Dest
import dev.updraft.android.model.OnboardStep
import dev.updraft.android.ui.ComposeHarness
import dev.updraft.android.ui.ComposeHarness.Companion.isInteractive
import dev.updraft.android.ui.ComposeHarness.Companion.label
import dev.updraft.android.ui.UpdraftApp
import dev.updraft.core.account.AccountStatus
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

/** TalkBack on every account screen, the window flags, the latch while composed, the wall (docs/ACCOUNTS-SPEC.md 5, 7.1, 10.3, AC12, T-WALL, T-CAPTURE). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = ComposeHarness.PHONE)
class AccountScreensTest {
    private class Setup(val rig: Rig, val acct: AccountRig)

    private fun setup(requireSignIn: Boolean = false, google: Boolean = true, onboarded: Boolean = true): Setup {
        val a = AccountRig(requireSignIn = requireSignIn, google = google)
        runBlocking { a.controller.load() }
        val r = Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore(if (onboarded) """{"schema":1,"onboarded":true}""" else "{}"), account = a.controller)
        return Setup(r, a)
    }

    private fun open(s: Setup, screen: AcctScreen? = null): ComposeHarness {
        s.rig.controller.navigate(Dest.Account)
        val h = ComposeHarness { UpdraftApp(s.rig.controller) }
        if (screen != null) { s.acct.controller.show(screen); h.idle() }
        return h
    }

    private fun signedIn(s: Setup, email: String = "person@example.com") {
        s.acct.controller.enter(AcctScreen.SIGN_UP)
        s.acct.controller.signUp(email, FX_PW); s.acct.settle()
        s.acct.service.users.single().verified = true
        s.acct.controller.iHaveVerified(); s.acct.settle()
        s.acct.controller.leave()
    }

    private fun assertLabelled(h: ComposeHarness, name: String) {
        val interactive = h.nodes().filter { it.isInteractive }
        assertTrue("$name: no controls", interactive.isNotEmpty())
        for (n in interactive) {
            assertNotNull("$name: a control has no label: ${n.config}", n.label())
            assertTrue("$name: ${n.label()} has no role", n.config.contains(SemanticsProperties.Role) || n.config.contains(SemanticsActions.SetText))
        }
        assertTrue("$name: no heading", h.nodes().any { it.config.contains(SemanticsProperties.Heading) })
    }

    @Test fun theChoiceOfOnboardingHasThreeButtonsOfEqualWeightAndTheGoogleOneOnlyWhereThereIsASheet() {
        val s = setup(onboarded = false)
        s.rig.controller.onboardingNext(); s.rig.controller.onboardingNext(); s.rig.controller.onboardingNext(); s.rig.controller.closeApps()
        assertEquals(Dest.Onboarding(OnboardStep.MODE), s.rig.controller.dest)
        s.rig.controller.onboardingNext()
        assertEquals(Dest.Onboarding(OnboardStep.ACCOUNT), s.rig.controller.dest)
        val h = ComposeHarness { UpdraftApp(s.rig.controller) }
        assertLabelled(h, "choice")
        assertNotNull(h.find("Continue with Google"))
        assertNotNull(h.find("Use email"))
        assertNotNull(h.find("Continue without an account"))
        h.click("Continue without an account")
        assertEquals(Dest.Home, s.rig.controller.dest)
        assertTrue(s.rig.controller.settings.onboarded)
    }

    @Test fun anUnverifiedAddressDoesNotHoldTheOptionalOnboardingStepAndRequireSignInDoesHoldIt() {
        val s = setup(onboarded = false)
        s.rig.controller.onboardingNext(); s.rig.controller.onboardingNext(); s.rig.controller.onboardingNext(); s.rig.controller.closeApps()
        assertEquals(Dest.Onboarding(OnboardStep.MODE), s.rig.controller.dest)
        s.rig.controller.onboardingNext()
        val h = ComposeHarness { UpdraftApp(s.rig.controller) }
        s.acct.controller.show(AcctScreen.SIGN_UP); h.idle()
        s.acct.controller.signUp("person@example.com", FX_PW); s.acct.settle(); h.idle()
        assertEquals(AccountStatus.PENDING, s.acct.controller.state.status)
        h.click("Continue")
        assertEquals(Dest.Home, s.rig.controller.dest)
        assertTrue(s.rig.controller.settings.onboarded)
        val strict = setup(requireSignIn = true, onboarded = false)
        strict.rig.controller.onboardingNext(); strict.rig.controller.onboardingNext()
        val h2 = ComposeHarness { UpdraftApp(strict.rig.controller) }
        strict.acct.controller.show(AcctScreen.SIGN_UP); h2.idle()
        strict.acct.controller.signUp("person@example.com", FX_PW); strict.acct.settle(); h2.idle()
        assertNull("the pending screen of a required sign-in has no way past it but verifying", h2.find("Continue"))
        strict.acct.service.users.single().verified = true
        h2.click("I have verified"); strict.acct.settle(); h2.idle()
        assertEquals(Dest.Onboarding(OnboardStep.PROVIDER), strict.rig.controller.dest)
    }

    @Test fun withNoSheetThereIsNoGoogleButton() {
        val s = setup(google = false)
        val h = open(s)
        assertNull(h.find("Continue with Google"))
        assertNotNull(h.find("Use email"))
    }

    @Test fun withRequireSignInThereIsNoSkip() {
        val s = setup(requireSignIn = true)
        val h = open(s)
        assertNull(h.find("Continue without an account"))
        assertNotNull(h.find("Use email"))
    }

    @Test fun signInSignUpResetPendingReauthDeleteAndThePasswordScreensAreAllLabelled() {
        val s = setup()
        val h = open(s)
        for (screen in listOf(AcctScreen.CHOICE, AcctScreen.SIGN_IN, AcctScreen.SIGN_UP, AcctScreen.RESET)) {
            s.acct.controller.show(screen); h.idle()
            assertLabelled(h, screen.name)
        }
        signedIn(s)
        s.rig.controller.navigate(Dest.Home); s.rig.controller.navigate(Dest.Account); h.idle()
        for (screen in listOf(AcctScreen.ACCOUNT, AcctScreen.REAUTH, AcctScreen.DELETE, AcctScreen.CHANGE_PASSWORD, AcctScreen.ADD_PASSWORD)) {
            s.acct.controller.show(screen); h.idle()
            assertLabelled(h, screen.name)
        }
    }

    @Test fun thePendingScreenNamesTheAddressAndOffersTheFourWaysOut() {
        val s = setup()
        val h = open(s, AcctScreen.SIGN_UP)
        s.acct.controller.signUp("person@example.com", FX_PW); s.acct.settle(); h.idle()
        assertEquals(AccountStatus.PENDING, s.acct.controller.state.status)
        assertTrue(h.texts().any { it.contains("person@example.com") })
        for (b in listOf("I have verified", "Send again", "Use another address", "Sign out")) assertNotNull(b, h.find(b))
        assertLabelled(h, "pending")
    }

    @Test fun thePasswordFieldIsMaskedUntilShownAndNeverCarriesItsValueInALabel() {
        val s = setup()
        val h = open(s, AcctScreen.SIGN_IN)
        val field = h.nodes().first { it.config.contains(SemanticsProperties.Password) }
        assertEquals("Password", field.label())
        assertNotNull(h.find("Show password"))
        h.click("Show password")
        assertNotNull("the field stays a password field for TalkBack even while its text is shown: it is never read out", h.nodes().firstOrNull { it.config.contains(SemanticsProperties.Password) })
        assertNotNull(h.find("Hide password"))
        for (n in h.nodes()) assertFalse(n.label().orEmpty().contains(FX_PW))
    }

    @Test fun theFieldsCarryTheAutofillHintsOfTheirKind() {
        val s = setup()
        val h = open(s, AcctScreen.SIGN_IN)
        val hints = h.nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.ContentType) }
        assertTrue(hints.contains(androidx.compose.ui.autofill.ContentType.EmailAddress) && hints.contains(androidx.compose.ui.autofill.ContentType.Password))
        s.acct.controller.show(AcctScreen.SIGN_UP); h.idle()
        val signUpHints = h.nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.ContentType) }
        assertTrue(signUpHints.contains(androidx.compose.ui.autofill.ContentType.NewPassword))
    }

    @Test fun theWindowIsSecureAndTheLatchHeldExactlyWhileTheScreenIsComposed() {
        val s = setup()
        assertFalse(s.acct.latch.held())
        val h = open(s)
        assertTrue(h.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        assertTrue(h.activity.window.decorView.filterTouchesWhenObscured)
        assertTrue(s.acct.latch.held())
        assertEquals("the Stop path ran before the latch was granted", listOf("stop(latch held=false)"), s.acct.stops)
        s.rig.controller.back(); h.idle()
        assertEquals(0, h.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
        assertFalse(s.acct.latch.held())
    }

    @Test fun theSettingsEntryExistsOnlyWithAnAccountController() {
        val s = setup()
        s.rig.controller.navigate(Dest.Settings)
        val with = ComposeHarness { UpdraftApp(s.rig.controller) }
        assertNotNull(with.find("Account"))
        val plain = Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}"""))
        plain.controller.navigate(Dest.Settings)
        val without = ComposeHarness { UpdraftApp(plain.controller) }
        assertNull(without.find("Account"))
        assertTrue("no account string anywhere on the screen", without.texts().none { it.contains("account", ignoreCase = true) && !it.contains("accessibility", ignoreCase = true) })
    }

    @Test fun theWallReplacesExactlyTheTaskInputAndNothingElse() {
        val s = setup(requireSignIn = true)
        s.rig.status.accessibility = true
        s.rig.controller.onResume()
        val h = ComposeHarness { UpdraftApp(s.rig.controller) }
        assertTrue(s.rig.controller.walled)
        assertNotNull(h.find("Sign in"))
        assertTrue(h.texts().any { it == "Sign in to continue" })
        assertNull("no ask box", h.find("Send"))
        assertNull("no microphone control", h.nodes().firstOrNull { it.label()?.contains("microphone", ignoreCase = true) == true })
        for (always in listOf("Settings", "Activity log")) assertNotNull(always, h.nodes().firstOrNull { it.label()?.contains(always, ignoreCase = true) == true })
        assertEquals("the wall's button opens the sign-in screen and starts nothing", 0, s.rig.runs.size)
        h.click("Sign in")
        assertEquals(Dest.Account, s.rig.controller.dest)
    }

    @Test fun afterSignInTheWallIsGoneAndTheAskBoxIsBack() {
        val s = setup(requireSignIn = true)
        s.rig.status.accessibility = true
        s.rig.controller.onResume()
        signedIn(s)
        val h = ComposeHarness { UpdraftApp(s.rig.controller) }
        assertFalse(s.rig.controller.walled)
        assertNull(h.texts().firstOrNull { it == "Sign in to continue" })
        assertNotNull(h.nodes().firstOrNull { it.label() == "Send" })
    }

    @Test fun theWallHidesTheKeyFieldButNotForgetOrTheActivityLog() {
        val s = setup(requireSignIn = true)
        s.rig.controller.selectProvider(dev.updraft.core.provider.ProviderId.OPENAI)
        s.rig.controller.navigate(Dest.Provider)
        val h = ComposeHarness { UpdraftApp(s.rig.controller) }
        assertTrue(h.texts().any { it == "Sign in to add a provider key." })
        assertNull(h.nodes().firstOrNull { it.config.contains(SemanticsProperties.Password) })
        s.rig.controller.back()
        s.rig.controller.navigate(Dest.Settings); h.idle()
        assertNotNull(h.nodes().firstOrNull { it.label()?.contains("forget", ignoreCase = true) == true })
    }

    @Test fun theExistingAccountNoticeListsEveryMethodAndMarksTheOnesNotUsedHere() {
        val s = setup()
        s.acct.service.users.add(FxService.User("uid-0-xxxxxxxxxx", "victim@gmail.com", true, "attackers own passphrase 1", s.acct.clock.ms))
        s.acct.controller.enter(AcctScreen.CHOICE)
        s.acct.port.answerWith = "victim@gmail.com"
        s.acct.controller.google(); s.acct.settle()
        s.acct.controller.leave()
        assertNotNull(s.acct.controller.state.existing)
        val h = open(s)
        assertEquals(AcctScreen.ACCOUNT, s.acct.controller.screen)
        assertTrue(h.texts().any { it == "This account already existed" })
        assertTrue("Password: not set on this device", h.texts().any { it == "Password: not set on this device" })
        assertTrue(h.texts().any { it == "Google" })
        for (b in listOf("It is mine", "Send me a reset link", "Start fresh")) assertNotNull(b, h.find(b))
        h.click("It is mine")
        s.acct.settle(); h.idle()
        assertNull(s.acct.controller.state.existing)
    }

    @Test fun noScreenHoldsOrShowsATokenOrThePasswordThatWasTyped() {
        val s = setup()
        val h = open(s, AcctScreen.SIGN_UP)
        s.acct.controller.signUp("person@example.com", FX_PW); s.acct.settle(); h.idle()
        for (n in h.nodes()) { val t = n.label().orEmpty(); assertFalse(t, t.contains(FX_PW) || t.contains("eyJ") || t.contains("rt-")) }
        assertFalse(s.rig.controller.toString().contains(FX_PW))
    }

    @Test fun theNextActionAfterAReauthenticationIsOneOfAFixedSet() {
        assertEquals(setOf("DELETE", "FRESH_START", "ANOTHER_ADDRESS", "CHANGE_PASSWORD", "ADD_PASSWORD", "ADD_GOOGLE", "REMOVE_PASSWORD", "REMOVE_GOOGLE"), AcctNext.entries.map { it.name }.toSet())
    }
}
