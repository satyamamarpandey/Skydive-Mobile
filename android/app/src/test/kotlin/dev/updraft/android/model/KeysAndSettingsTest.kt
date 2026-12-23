package dev.updraft.android.model

import dev.updraft.android.MemoryTextStore
import dev.updraft.android.MemoryVault
import dev.updraft.android.Rig
import dev.updraft.android.data.Backing
import dev.updraft.android.data.KeyVault
import dev.updraft.android.data.VaultException
import dev.updraft.android.data.VaultLockedException
import dev.updraft.core.gate.Mode
import dev.updraft.core.provider.AzureHost
import dev.updraft.core.provider.ProviderId
import dev.updraft.core.settings.AskLevel
import dev.updraft.core.settings.SettingsSanitizer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Provider, key and settings screens: where a key may live (7.4), consent bound to a host, the settings file, the flavors. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeysAndSettingsTest {
    private val sentinel = "sk-test-SENTINEL-0123456789"

    private fun vault(rig: Rig, locked: Boolean = false) = rig.vaults.getValue(locked) as MemoryVault

    // ---------- keys ----------

    @Test fun byDefaultAKeyLivesInMemoryOnlyAndTheVaultIsNeverWritten() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.setKey(ProviderId.OPENAI, sentinel)
        assertEquals(sentinel, c.keyFor(ProviderId.OPENAI))
        assertNull(vault(rig).data)
        assertFalse(rig.settingsStore.text.orEmpty().contains(sentinel))
    }

    @Test fun rememberSealsTheKeysInTheVaultAndNeverInTheSettingsFile() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.setKey(ProviderId.OPENAI, sentinel)
        c.setRememberKeys(true)
        assertEquals(mapOf("openai" to sentinel), vault(rig).data)
        assertTrue(c.settings.rememberKeys)
        c.setKey(ProviderId.ANTHROPIC, "sk-ant-XYZ-0123456789")
        assertEquals(2, vault(rig).data!!.size)
        for (text in listOf(rig.settingsStore.text.orEmpty(), rig.deviceStore.text.orEmpty())) assertFalse(text.contains(sentinel) || text.contains("sk-ant"))
        c.setRememberKeys(false)
        assertNull(vault(rig).data)
    }

    @Test fun aSavedKeyIsReadBackWhenTheAppStartsAgain() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        rig.controller.setKey(ProviderId.OPENAI, sentinel)
        rig.controller.setRememberKeys(true)
        val again = Rig(scope = this, settingsStore = rig.settingsStore, vaults = rig.vaults).controller
        assertEquals(sentinel, again.keyFor(ProviderId.OPENAI))
    }

    @Test fun forgetKeysRemovesBothVaultsTheMemoryTheLockAndTheConsent() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.selectProvider(ProviderId.OPENAI)
        c.grantConsent()
        c.setKey(ProviderId.OPENAI, sentinel)
        c.setRememberKeys(true)
        c.forgetKeys()
        assertEquals("", c.keyFor(ProviderId.OPENAI))
        assertNull(vault(rig).data)
        assertTrue(vault(rig).wipes >= 1 && vault(rig, true).wipes >= 1)
        assertFalse(c.settings.rememberKeys || c.settings.requireUnlock)
        assertEquals(emptyMap<String, String>(), c.settings.consented)
        assertEquals("Keys removed from this device.", c.announcement)
    }

    @Test fun ifTheVaultCannotWriteTheKeyStaysInMemoryAndThePersonIsTold() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        vault(rig).failSave = true
        val c = rig.controller
        c.setKey(ProviderId.OPENAI, sentinel)
        c.setRememberKeys(true)
        assertFalse(c.settings.rememberKeys)
        assertTrue("vault-unavailable" in c.settings.notices)
        assertEquals(sentinel, c.keyFor(ProviderId.OPENAI))
    }

    private class FailingVault(private val locked: Boolean) : KeyVault {
        var wiped = false
        override val backing = Backing.TEE
        override fun exists() = true
        override fun load(): Map<String, String> = if (locked) throw VaultLockedException() else throw VaultException("tampered")
        override fun save(secrets: Map<String, String>) = Unit
        override fun wipe() { wiped = true }
    }

    @Test fun aTamperedVaultAtStartIsRemovedWithANoticeAndNeverUsed() = runTest(UnconfinedTestDispatcher()) {
        val bad = FailingVault(locked = false)
        val rig = Rig(scope = this, settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true,"rememberKeys":true}"""), vaults = mapOf(false to bad, true to MemoryVault()))
        val c = rig.controller
        assertTrue(bad.wiped)
        assertFalse(c.settings.rememberKeys)
        assertTrue("vault-unavailable" in c.settings.notices)
        assertEquals("", c.keyFor(ProviderId.OPENAI))
    }

    @Test fun aLockedVaultAtStartWaitsForTheCredentialAndOpensAfterIt() = runTest(UnconfinedTestDispatcher()) {
        val real = MemoryVault().also { it.data = mapOf("openai" to sentinel) }
        var locked = true
        val gateVault = object : KeyVault by real {
            override fun load(): Map<String, String> = if (locked) throw VaultLockedException() else real.load()
        }
        val rig = Rig(scope = this, settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true,"rememberKeys":true,"requireUnlock":true}"""), vaults = mapOf(false to MemoryVault(), true to gateVault))
        val c = rig.controller
        assertTrue(c.keysLocked)
        assertEquals("", c.keyFor(ProviderId.OPENAI))
        rig.credential.answer = false
        assertFalse(c.unlockKeys())
        assertTrue(c.keysLocked)
        rig.credential.answer = true
        locked = false
        assertTrue(c.unlockKeys())
        assertFalse(c.keysLocked)
        assertEquals(sentinel, c.keyFor(ProviderId.OPENAI))
    }

    @Test fun theKeyLockNeedsTheCredentialAndMovesTheKeysToTheOtherVault() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.setKey(ProviderId.OPENAI, sentinel)
        c.setRememberKeys(true)
        rig.credential.answer = false
        assertFalse(c.setRequireUnlock(true))
        assertFalse(c.settings.requireUnlock)
        assertEquals(mapOf("openai" to sentinel), vault(rig).data)
        rig.credential.answer = true
        assertTrue(c.setRequireUnlock(true))
        assertTrue(c.settings.requireUnlock)
        assertEquals(mapOf("openai" to sentinel), vault(rig, true).data)
        assertNull(vault(rig).data)
        assertTrue(c.setRequireUnlock(false))
        assertEquals(mapOf("openai" to sentinel), vault(rig).data)
        assertNull(vault(rig, true).data)
    }

    @Test fun diagnosticsNeverHoldAKeyOrAnAppName() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.scan(silent = true)
        c.setKey(ProviderId.OPENAI, sentinel)
        c.setRememberKeys(true)
        c.setApp("com.example.music", true)
        val d = c.diagnostics("0.1.0", "full").joinToString("\n") { "${it.first}=${it.second}" }
        assertFalse(d.contains(sentinel) || d.contains("sk-") || d.contains("Music") || d.contains("music"))
        assertTrue(d.contains("keysInMemory=1") && d.contains("appsEnabled=1") && d.contains("vault=tee"))
    }

    // ---------- consent and addresses ----------

    @Test fun consentIsBoundToTheHostAndNothingIsSentBeforeIt() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        assertTrue("the demo needs no consent", c.settings.hasConsent())
        c.selectProvider(ProviderId.OPENAI)
        assertFalse(c.settings.hasConsent())
        assertEquals("api.openai.com", c.consentHost())
        c.grantConsent()
        assertTrue(c.settings.hasConsent())
        c.selectProvider(ProviderId.ANTHROPIC)
        assertFalse("consent for one host is not consent for another", c.settings.hasConsent())
        c.revokeConsent()
        c.selectProvider(ProviderId.OPENAI)
        assertTrue(c.settings.hasConsent())
    }

    @Test fun changingAnAddressDropsTheConsentGivenForTheOldOne() = runTest(UnconfinedTestDispatcher()) {
        val c = Rig(scope = this).controller
        c.selectProvider(ProviderId.CUSTOM_HTTPS)
        assertTrue(c.setBaseUrl(ProviderId.CUSTOM_HTTPS, "https://llm.example.org/v1"))
        c.grantConsent()
        assertTrue(c.settings.hasConsent())
        assertTrue(c.setBaseUrl(ProviderId.CUSTOM_HTTPS, "https://other.example.org/v1"))
        assertFalse(c.settings.hasConsent())
    }

    @Test fun onlyAllowedAddressesAreStored() = runTest(UnconfinedTestDispatcher()) {
        val c = Rig(scope = this).controller
        assertFalse(c.setBaseUrl(ProviderId.CUSTOM_HTTPS, "http://llm.example.org"))
        assertFalse(c.setBaseUrl(ProviderId.CUSTOM_HTTPS, "https://user:pw@llm.example.org"))
        assertFalse(c.setBaseUrl(ProviderId.OPENAI, "https://api.openai.com/v1"))
        assertFalse(c.setBaseUrl(ProviderId.LAN, "http://example.com:1234"))
        assertTrue(c.setBaseUrl(ProviderId.LAN, "http://192.168.1.20:1234"))
        assertEquals("http://192.168.1.20:1234", c.settings.baseUrls["lan"])
        assertTrue(c.baseUrlAllowed(ProviderId.LAN, ""))
        assertFalse(c.baseUrlAllowed(ProviderId.LAN, "ftp://x"))
    }

    @Test fun aModelNameIsCheckedAndAzureResourceToo() = runTest(UnconfinedTestDispatcher()) {
        val c = Rig(scope = this).controller
        c.setModel(ProviderId.OPENAI, "gpt-6-luna")
        c.setModel(ProviderId.OPENAI, "bad model name!")
        assertEquals("gpt-6-luna", c.settings.models["openai"])
        c.setModel(ProviderId.OPENAI, "")
        assertNull(c.settings.models["openai"])
        assertFalse(c.setAzure("Bad_Name", AzureHost.OPENAI))
        assertTrue(c.setAzure("my-res", AzureHost.SERVICES))
        assertEquals("my-res", c.settings.azure.resource)
    }

    // ---------- settings ----------

    @Test fun defaultsAreTheSafeOnes() = runTest(UnconfinedTestDispatcher()) {
        val s = Rig(scope = this).controller.settings
        assertEquals(Mode.DRY_RUN, s.mode)
        assertEquals(AskLevel.WHEN_IT_MATTERS, s.askLevel)
        assertEquals("auto", s.theme)
        assertEquals(ProviderId.DEMO, s.provider)
        assertFalse(s.networkRecognizer || s.rememberKeys || s.lanSendKey)
    }

    @Test fun everyChoiceIsSavedAtOnceAndReadBackByANewController() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val c = rig.controller
        c.setMode(Mode.GUIDE); c.setAskLevel(AskLevel.EVERY_ACTION); c.setTheme("contrast"); c.setSpeakReplies(true); c.setNetworkRecognizer(true)
        c.setSpeechLang("de-DE"); c.setScreenToModel(false); c.selectProvider(ProviderId.GEMINI)
        val s = Rig(scope = this, settingsStore = rig.settingsStore).controller.settings
        assertEquals(Mode.GUIDE, s.mode)
        assertEquals(AskLevel.EVERY_ACTION, s.askLevel)
        assertEquals("contrast", s.theme)
        assertTrue(s.speakReplies && s.networkRecognizer && !s.screenToModel)
        assertEquals("de-DE", s.speechLang)
        assertEquals(ProviderId.GEMINI, s.provider)
    }

    @Test fun anUnknownThemeLanguageOrSpeechTagIsIgnored() = runTest(UnconfinedTestDispatcher()) {
        val c = Rig(scope = this).controller
        c.setTheme("neon"); c.setUiLocale("xx"); c.setSpeechLang("klingon")
        assertEquals("auto", c.settings.theme)
        assertEquals("", c.settings.uiLocale)
        assertEquals("", c.settings.speechLang)
    }

    @Test fun aGarbageAskLevelInTheFileFailsClosedToEveryAction() = runTest(UnconfinedTestDispatcher()) {
        val c = Rig(scope = this, settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true,"askLevel":"never"}""")).controller
        assertEquals(AskLevel.EVERY_ACTION, c.settings.askLevel)
    }

    @Test fun aFileWrittenByANewerAppIsNeverOverwritten() = runTest(UnconfinedTestDispatcher()) {
        val newer = """{"schema":99,"future":true}"""
        val rig = Rig(scope = this, settingsStore = MemoryTextStore(newer))
        rig.controller.setTheme("dark")
        assertEquals(newer, rig.settingsStore.text)
        assertEquals("dark", rig.controller.settings.theme)
    }

    @Test fun thePlayFlavorsDriveIsTheActingModeAndAnOldInstallsDryRunMovesToItOnce() = runTest(UnconfinedTestDispatcher()) {
        val play = Rig(scope = this, modelPlannedDrive = false, settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true,"mode":"drive"}""")).controller
        assertEquals(listOf(Mode.DRIVE, Mode.DRY_RUN, Mode.GUIDE), play.availableModes)
        assertEquals(Mode.DRIVE, play.settings.mode)
        assertEquals("Do what I say", play.modeLabel(Mode.DRIVE))
        play.setMode(Mode.DRY_RUN)
        assertEquals(Mode.DRY_RUN, play.settings.mode)

        val oldStore = MemoryTextStore("""{"schema":1,"onboarded":true,"mode":"dry-run"}""")
        val old = Rig(scope = this, modelPlannedDrive = false, settingsStore = oldStore).controller
        assertEquals("the one default there was moves to the acting mode", Mode.DRIVE, old.settings.mode)
        assertTrue("and it is written at once", oldStore.text.orEmpty().contains("\"modeRev\":1") && oldStore.text.orEmpty().contains("\"drive\""))
        old.setMode(Mode.DRY_RUN)
        assertEquals("a later choice is kept", Mode.DRY_RUN, Rig(scope = this, modelPlannedDrive = false, settingsStore = oldStore).controller.settings.mode)

        val full = Rig(scope = this, modelPlannedDrive = true).controller
        assertEquals(listOf(Mode.DRY_RUN, Mode.DRIVE, Mode.GUIDE), full.availableModes)
        assertEquals("the full flavor keeps Dry-run as its default", Mode.DRY_RUN, full.settings.mode)
        assertEquals("Drive", full.modeLabel(Mode.DRIVE))
        full.setMode(Mode.DRIVE)
        assertEquals(Mode.DRIVE, full.settings.mode)
    }

    @Test fun theLanguageSwitchesTheStringsAndTheDirectionAtOnce() = runTest(UnconfinedTestDispatcher()) {
        val c = Rig(scope = this).controller
        assertEquals("Settings", c.t("settings.title"))
        assertFalse(c.rtl)
        c.setUiLocale("ar")
        assertTrue(c.rtl)
        assertEquals("ar", c.localeTag)
        assertTrue(c.t("settings.title") != "Settings")
        c.setUiLocale("ur")
        assertTrue(c.rtl)
        c.setUiLocale("")
        assertFalse(c.rtl)
    }

    @Test fun automaticFollowsTheDeviceLanguage() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        val env = Env(
            rig.env.ownPackage, true, rig.settingsStore, rig.deviceStore, rig.audit, rig.env.vaultFor, rig.scanner, rig.credential, rig.status, rig.actions,
            rig.env.rules, deviceLanguages = { listOf("fr-CA", "en") },
        )
        val c = AppController(env, this)
        assertEquals("fr", c.localeTag)
        assertNotNull(c.strings)
    }

    @Test fun backWalksTheStackAndOnboardingCannotBeLeftWithBack() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this, settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}"""))
        val c = rig.controller
        assertFalse(c.back())
        c.navigate(Dest.Settings); c.navigate(Dest.Language)
        assertTrue(c.back()); assertEquals(Dest.Settings, c.dest)
        assertTrue(c.back()); assertEquals(Dest.Home, c.dest)
        assertFalse(c.back())
        val fresh = Rig(scope = this).controller
        assertFalse(fresh.back())
        assertTrue(fresh.dest is Dest.Onboarding)
        assertEquals(Mode.DRY_RUN, SettingsSanitizer.load(rig.settingsStore.text).settings.mode)
    }
}
