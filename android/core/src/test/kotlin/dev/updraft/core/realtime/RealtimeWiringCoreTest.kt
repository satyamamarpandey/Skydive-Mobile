package dev.updraft.core.realtime

import dev.updraft.core.kill.KillSwitch
import dev.updraft.core.settings.Settings
import dev.updraft.core.settings.SettingsSanitizer
import dev.updraft.core.voice.StartTrigger
import dev.updraft.core.voice.VoiceStartRules
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What A14's app wiring needs from the core: the start trigger, the kill switch's realtime steps, the stored provider and consent, and how a lost network shows. */
class RealtimeWiringCoreTest {
    @Test fun talkLiveIsATouchWithTheScreenInFrontAndNothingElseMayStartIt() {
        assertTrue(VoiceStartRules.allowed(StartTrigger.TALK_LIVE, uiVisible = true))
        assertFalse(VoiceStartRules.allowed(StartTrigger.TALK_LIVE, uiVisible = false))
    }

    @Test fun stopRunsTheRealtimeStepAfterTheAgentAndBeforeSpeech() {
        val log = ArrayList<String>()
        KillSwitch(stopAgent = { log.add("agent") }, stopSpeech = { log.add("speech") }, stopRealtime = { log.add("realtime") }).stop()
        assertEquals(listOf("agent", "realtime", "speech"), log)
    }

    @Test fun pauseEndsALiveConversationToo() {
        val log = ArrayList<String>()
        KillSwitch(pauseAgent = { log.add("pause") }, pauseRealtime = { log.add("realtime") }).pause()
        assertEquals(listOf("pause", "realtime"), log)
    }

    @Test fun offAndRevokeReachTheRealtimeStopThroughStop() {
        var n = 0
        KillSwitch(stopRealtime = { n++ }).off()
        KillSwitch(stopRealtime = { n++ }).revoke()
        assertEquals(2, n)
    }

    @Test fun aRealtimeStepThatThrowsDoesNotStopTheRest() {
        val log = ArrayList<String>()
        KillSwitch(stopRealtime = { throw IllegalStateException("x") }, stopSpeech = { log.add("speech") }).stop()
        assertEquals(listOf("speech"), log)
    }

    @Test fun theRealtimeProviderIsStoredAndOnlyTwoValuesSurvive() {
        val ok = SettingsSanitizer.load("""{"schema":1,"realtimeProvider":"gemini"}""").settings
        assertEquals("gemini", ok.realtimeProvider)
        assertEquals(RealtimeProviderId.GEMINI, ok.realtime())
        assertEquals("", SettingsSanitizer.load("""{"schema":1,"realtimeProvider":"anthropic"}""").settings.realtimeProvider)
        assertEquals("", SettingsSanitizer.load("""{"schema":1,"realtimeProvider":42}""").settings.realtimeProvider)
        assertNotNull(Settings(realtimeProvider = "openai").toJson()["realtimeProvider"])
    }

    @Test fun realtimeConsentSurvivesOnlyForTheProvidersExactHost() {
        val text = """{"schema":1,"consented":{"realtime:openai":"api.openai.com","realtime:gemini":"example.com","realtime:nope":"api.openai.com","realtime:":"x"}}"""
        val s = SettingsSanitizer.load(text).settings
        assertEquals(mapOf("realtime:openai" to "api.openai.com"), s.consented)
        assertTrue(RealtimeConsent.isGiven(s.consented, RealtimeProviderId.OPENAI))
        assertFalse(RealtimeConsent.isGiven(s.consented, RealtimeProviderId.GEMINI))
    }

    @Test fun theStoredSettingsRoundTripWithTheRealtimeFields() {
        val s = Settings(realtimeProvider = "openai", consented = mapOf("realtime:openai" to "api.openai.com"))
        val back = SettingsSanitizer.load(SettingsSanitizer.encode(s)).settings
        assertEquals(s.realtimeProvider, back.realtimeProvider)
        assertEquals(s.consented, back.consented)
    }

    @Test fun aConnectionRefusedIsMarkedUnreachableAndAnAuthRefusalIsNot() = runBlocking {
        val mock = MockRealtime()
        mock.server.enqueue(MockResponse().setResponseCode(401))
        val auth = WsRealtimeSession.create(RealtimeConfig(RealtimeProviderId.OPENAI, key = "sk-test-12345678"), consentFor(RealtimeProviderId.OPENAI), mock.client, "x", true)
        auth.connect()
        val a = withTimeout(5_000) { auth.events.first() } as RealtimeEvent.Closed
        assertTrue(a.failed)
        assertFalse(a.unreachable)
        mock.server.shutdown()
        val gone = WsRealtimeSession.create(RealtimeConfig(RealtimeProviderId.OPENAI, key = "sk-test-12345678"), consentFor(RealtimeProviderId.OPENAI), mock.client, "x", true)
        gone.connect()
        val g = withTimeout(5_000) { gone.events.first() } as RealtimeEvent.Closed
        assertTrue(g.failed)
        assertTrue(g.unreachable)
        assertFalse(g.message.contains("sk-test-12345678"))
    }
}
