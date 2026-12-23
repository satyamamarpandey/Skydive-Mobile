package dev.updraft.android.model

import dev.updraft.android.Rig
import dev.updraft.core.i18n.NativeStrings
import dev.updraft.core.settings.SettingsSanitizer
import java.security.MessageDigest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The prominent disclosure of docs/NATIVE-APPS-SPEC.md 7.7 and the restricted-settings help of 7.6. */
@OptIn(ExperimentalCoroutinesApi::class)
class DisclosureTest {
    private fun onboarded(rig: Rig) = rig.controller.apply {
        onboardingNext(); onboardingNext(); onboardingNext(); onboardingNext(); onboardingNext()
    }

    @Test fun theSystemScreenIsNeverOpenedBeforeTheDisclosureWasAgreedTo() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = onboarded(rig)
        assertEquals(Dest.Home, c.dest)
        c.requestControl()
        assertEquals(Dest.Disclosure, c.dest)
        assertEquals(0, rig.actions.accessibility)
        assertFalse(c.hasDisclosureConsent)
    }

    @Test fun agreeStoresTheVersionOpensTheSystemScreenOnceAndGoesBack() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = onboarded(rig)
        c.requestControl()
        val before = rig.published.size
        c.agreeDisclosure()
        assertEquals("the service is handed its world the moment the disclosure is agreed to", before + 1, rig.published.size)
        assertTrue(c.hasDisclosureConsent)
        assertEquals(1, rig.actions.accessibility)
        assertEquals(Dest.Home, c.dest)
        assertEquals(DISCLOSURE_VERSION, SettingsSanitizer.load(rig.settingsStore.text).settings.disclosureVersion)
        c.requestControl()
        assertEquals("with consent the system screen opens at once", 2, rig.actions.accessibility)
        assertEquals(Dest.Home, c.dest)
    }

    @Test fun notNowStoresNothingOpensNothingAndLeavesAWorkingApp() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = onboarded(rig)
        c.requestControl()
        c.declineDisclosure()
        assertFalse(c.hasDisclosureConsent)
        assertEquals(0, rig.actions.accessibility)
        assertEquals(Dest.Home, c.dest)
        c.navigate(Dest.Settings)
        c.setTheme("dark")
        assertEquals("dark", c.settings.theme)
        c.back()
        c.requestControl()
        assertEquals("the disclosure is shown again when control is asked for", Dest.Disclosure, c.dest)
    }

    @Test fun aConsentForAnOlderTextAsksAgain() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this, settingsStore = dev.updraft.android.MemoryTextStore("""{"schema":1,"onboarded":true,"disclosureVersion":${DISCLOSURE_VERSION - 1}}"""))
        val c = rig.controller
        assertFalse(c.hasDisclosureConsent)
        c.requestControl()
        assertEquals(Dest.Disclosure, c.dest)
        assertEquals(0, rig.actions.accessibility)
    }

    @Test fun inOnboardingBothButtonsMoveOnToTheProviderStep() = runTest(UnconfinedTestDispatcher()) {
        for (agree in listOf(true, false)) {
            val rig = Rig(scope = this)
            val c = rig.controller
            assertEquals(Dest.Onboarding(OnboardStep.WELCOME), c.dest)
            c.onboardingNext()
            assertEquals(Dest.Onboarding(OnboardStep.DISCLOSURE), c.dest)
            if (agree) c.agreeDisclosure() else c.declineDisclosure()
            assertEquals(Dest.Onboarding(OnboardStep.PROVIDER), c.dest)
            assertEquals(if (agree) 1 else 0, rig.actions.accessibility)
        }
    }

    @Test fun theWholeOnboardingEndsAtHomeAndIsRemembered() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.onboardingNext(); c.onboardingNext(); c.onboardingNext()
        assertEquals(Dest.Onboarding(OnboardStep.APPS), c.dest)
        c.closeApps()
        assertEquals("the last question: which mode to start in", Dest.Onboarding(OnboardStep.MODE), c.dest)
        assertFalse(SettingsSanitizer.load(rig.settingsStore.text).settings.onboarded)
        c.onboardingNext()
        assertEquals(Dest.Home, c.dest)
        assertTrue(SettingsSanitizer.load(rig.settingsStore.text).settings.onboarded)
        assertEquals(Dest.Home, Rig(scope = this, settingsStore = rig.settingsStore).controller.dest)
    }

    @Test fun enteringTheAppsStepStartsTheFirstScan() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.onboardingNext(); c.onboardingNext(); c.onboardingNext()
        assertEquals(1, rig.scanner.scans)
        assertEquals(6, c.registry.apps.size)
    }

    @Test fun theDisclosureVersionIsTiedToItsText() {
        // Change a word of the disclosure and this fails: bump DISCLOSURE_VERSION and the recorded hash together, so everybody is asked again.
        val en = NativeStrings.english
        val keys = listOf("n.disclosure.title", "n.disclosure.useHead", "n.disclosure.use", "n.disclosure.dataHead", "n.disclosure.data", "n.disclosure.whereHead", "n.disclosure.where", "n.disclosure.neverHead", "n.disclosure.never", "n.disclosure.neverAccounts")
        val text = keys.joinToString("\n") { (en.getValue(it) as dev.updraft.core.i18n.Entry.Text).value }
        val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("disclosure text changed: bump DISCLOSURE_VERSION and update this hash", RECORDED.getValue(DISCLOSURE_VERSION), hash)
    }

    @Test fun onlyABuildWithAccountsSaysWhatAnAccountKeeps() {
        val i = NativeStrings.create()
        val without = i.t(dev.updraft.android.ui.disclosureNeverKey(false))
        val with = i.t(dev.updraft.android.ui.disclosureNeverKey(true))
        assertTrue(without.startsWith("Nothing is collected by the developer."))
        assertFalse(without.lowercase().contains("account"))
        assertFalse(with.contains("Nothing is collected by the developer"))
        for (w in listOf("phone's content is never collected", "email address", "Google Firebase", "name and picture", "apps you have not permitted", "never about paying")) assertTrue(w, with.contains(w))
    }

    @Test fun theDisclosureNamesWhatTheSpecRequires() {
        val i = NativeStrings.create()
        val all = listOf("use", "data", "where", "never").joinToString(" ") { i.t("n.disclosure.$it") }.lowercase()
        for (w in listOf("accessibility api", "read", "tap, type and scroll", "model provider you choose", "no", "passwords", "collected by the developer", "apps you have not permitted")) {
            assertTrue(w, all.contains(w) || all.contains(w.replace("no", "nothing")))
        }
        assertEquals("Agree and continue", i.t("n.disclosure.agree"))
        assertEquals("Not now", i.t("n.disclosure.notNow"))
    }

    // ---------- 7.6: restricted settings ----------

    @Test fun comingBackWithoutTheServiceAfterAskingShowsTheRestrictedHelpAndNeverTriesToAutomateIt() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = onboarded(rig)
        c.requestControl(); c.agreeDisclosure()
        rig.status.accessibility = false
        c.onResume()
        assertTrue(c.restrictedHelp)
        c.openAppInfo()
        assertEquals(1, rig.actions.appInfo)
        c.dismissRestrictedHelp()
        assertFalse(c.restrictedHelp)
    }

    @Test fun whenTheServiceIsOnTheHelpGoesAway() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = onboarded(rig)
        c.requestControl(); c.agreeDisclosure()
        c.onResume()
        assertTrue(c.restrictedHelp)
        rig.status.accessibility = true
        c.onResume()
        assertFalse(c.restrictedHelp)
        assertTrue(c.accessibilityOn)
    }

    @Test fun withoutHavingAskedThereIsNoRestrictedHelp() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = onboarded(rig)
        c.onResume()
        assertFalse(c.restrictedHelp)
        assertNotEquals(null, c.strings)
    }

    private companion object {
        val RECORDED = mapOf(
            1 to "b1919dc1288d90a6b2c2cb15a25207f12c8c0fa4547e82cbe7e45906d8b9a7b7",
            // version 2 (phase C3): one sentence naming the controls of This phone (docs/PHONE-COVERAGE-SPEC.md 5.2 rule 4)
            2 to "1f84b845b0bf818d8da948f0164a91db5ddebe9dda214e29c16dbc0235314a71",
            // version 3 (phase AC9): every group of This phone in "use"; the hands-free exception in "never"; the account variant, hashed with the rest
            3 to "3d56b1a720dd0ca94c603afb4f4030925b7fc79310275ef2ac3341a6b60a695e",
        )
    }
}
