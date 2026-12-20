package dev.updraft.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Start rules of the microphone service (spec 4.7, A10, A14), engine choice and language selection. */
class StartAndLanguageTest {
    @Test fun onlyTheSwitchTheAskMicAndThePillMicMayStartTheService() {
        val allowed = StartTrigger.entries.filter { VoiceStartRules.allowed(it, uiVisible = true) }
        assertEquals(setOf(StartTrigger.PANEL_SWITCH, StartTrigger.ASK_MIC, StartTrigger.PILL_MIC, StartTrigger.TALK_LIVE), allowed.toSet())
    }

    @Test fun noBackgroundTriggerMayStartItEvenWithTheUiVisible() {
        for (t in listOf(StartTrigger.BOOT, StartTrigger.PACKAGE_REPLACED, StartTrigger.EXTERNAL_INTENT, StartTrigger.SCHEDULE, StartTrigger.WAKE_WORD, StartTrigger.MODEL_OUTPUT, StartTrigger.WORKFLOW, StartTrigger.SYSTEM_RESTART, StartTrigger.NOTIFICATION_ACTION, StartTrigger.TILE)) {
            assertFalse(t.name, VoiceStartRules.allowed(t, true))
            assertFalse(t.name, VoiceStartRules.allowed(t, false))
        }
    }

    @Test fun theSwitchAndTheAskMicNeedUpdraftOnScreen() {
        assertFalse(VoiceStartRules.allowed(StartTrigger.PANEL_SWITCH, false))
        assertFalse(VoiceStartRules.allowed(StartTrigger.ASK_MIC, false))
        assertTrue(VoiceStartRules.allowed(StartTrigger.PILL_MIC, false)) // a touch on Updraft's own pill window
    }

    @Test fun aPermitIsGrantedOnlyForAllowedTriggersAndUsedOnce() {
        val c = Clock()
        val p = StartPermit(c)
        assertFalse(p.grant(StartTrigger.BOOT, true))
        assertFalse(p.consume())
        assertTrue(p.grant(StartTrigger.ASK_MIC, true))
        assertTrue(p.consume())
        assertFalse(p.consume())
    }

    @Test fun aPermitExpiresSoALateOrRepeatedStartFindsNone() {
        val c = Clock()
        val p = StartPermit(c)
        p.grant(StartTrigger.PANEL_SWITCH, true)
        c.now += StartPermit.TTL_MS + 1
        assertFalse(p.consume())
    }

    @Test fun aRefusedGrantDoesNotKeepAnEarlierPermitAlive() {
        val c = Clock()
        val p = StartPermit(c)
        p.grant(StartTrigger.ASK_MIC, true)
        p.grant(StartTrigger.TILE, true)
        assertTrue(p.consume()) // the first still stands, the refused one added nothing
        assertFalse(p.consume())
    }

    // ---------- engine choice ----------

    @Test fun theOnDeviceEngineIsTheDefaultWhenItHasTheLanguage() {
        val d = FakeEngine(); val n = FakeEngine(id = EngineId.PLATFORM_NETWORK, usesNetwork = true)
        assertEquals(d, (EngineChooser.choose(d, n, "en-US", networkOn = true) as EngineChoice.Use).engine)
    }

    @Test fun anEngineThatCannotTellIsTried() {
        val d = FakeEngine(available = Availability.UNKNOWN)
        assertTrue(EngineChooser.choose(d, null, "fr-FR", false) is EngineChoice.Use)
    }

    @Test fun withoutTheSwitchThereIsNoFallbackToTheNetwork() {
        val d = FakeEngine(available = Availability.NEEDS_DOWNLOAD); val n = FakeEngine(id = EngineId.PLATFORM_NETWORK, usesNetwork = true)
        val c = EngineChooser.choose(d, n, "fr-FR", networkOn = false) as EngineChoice.Unavailable
        assertEquals(Availability.NEEDS_DOWNLOAD, c.availability)
    }

    @Test fun withTheSwitchTheNetworkEngineIsTheFallback() {
        val d = FakeEngine(available = Availability.UNSUPPORTED); val n = FakeEngine(id = EngineId.PLATFORM_NETWORK, usesNetwork = true)
        assertEquals(n, (EngineChooser.choose(d, n, "fr-FR", true) as EngineChoice.Use).engine)
    }

    @Test fun aNetworkEngineThatLacksTheLanguageToo() {
        val d = FakeEngine(available = Availability.UNSUPPORTED); val n = FakeEngine(id = EngineId.PLATFORM_NETWORK, usesNetwork = true, available = Availability.UNSUPPORTED)
        assertTrue(EngineChooser.choose(d, n, "fr-FR", true) is EngineChoice.Unavailable)
    }

    // ---------- languages ----------

    @Test fun theSettingWinsThenTheAppLanguageThenTheDevice() {
        assertEquals("fr-CA", VoiceLanguage.tag("fr-CA", "de", listOf("ja-JP")))
        assertEquals("de-DE", VoiceLanguage.tag("", "de", listOf("ja-JP")))
        assertEquals("ja-JP", VoiceLanguage.tag("", "", listOf("ja-JP")))
        assertEquals("en-US", VoiceLanguage.tag("", "", emptyList()))
    }

    @Test fun anUnknownSpeechSettingIsIgnored() {
        assertEquals("de-DE", VoiceLanguage.tag("xx-YY", "de", emptyList()))
    }

    @Test fun everyOneOfTheFourteenAppLanguagesHasADefaultTagInTheList() {
        val ui = listOf("en", "es", "hi", "pt-BR", "id", "ar", "fr", "bn", "ru", "ja", "zh-Hans", "de", "tr", "ur")
        for (l in ui) assertTrue(l, VoiceLanguage.tag("", l, emptyList()) in SPEECH_LANGS)
        assertEquals(14, ui.toSet().size)
    }

    @Test fun grammarLanguagesAreMostSpecificFirstWithoutRepeats() {
        assertEquals(listOf("de-DE", "de", "ja-JP"), VoiceLanguage.grammarLangs("", "de", listOf("ja-JP")))
        assertEquals(listOf("en-US"), VoiceLanguage.grammarLangs("en-US", "", listOf("en-US")))
    }

    @Test fun theSettingsKeepTheStableRuleInItsRange() {
        assertEquals(STABLE_MIN_MS, VoiceLanguage.settings("", "en", emptyList(), false, 100).stableMs)
        assertEquals(STABLE_MAX_MS, VoiceLanguage.settings("", "en", emptyList(), false, 9000).stableMs)
    }
}
