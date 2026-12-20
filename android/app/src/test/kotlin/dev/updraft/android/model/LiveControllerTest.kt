package dev.updraft.android.model

import dev.updraft.android.FakeVoicePort
import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.android.realtime.FakeLiveUi
import dev.updraft.android.realtime.FakeRealtimePort
import dev.updraft.core.provider.ProviderId
import dev.updraft.core.realtime.EndReason
import dev.updraft.core.realtime.RealtimeConsent
import dev.updraft.core.realtime.RealtimeProviderId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A14 in the screens' controller: the provider, the separate consent, the button and what each refusal opens. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveControllerTest {
    private fun rig(scope: kotlinx.coroutines.CoroutineScope, port: FakeRealtimePort? = FakeRealtimePort()) =
        Rig(scope = scope, realtime = port, settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}""")).also { it.controller.scan(silent = true) }

    @Test fun withoutARealtimePortThereIsNoLiveFeature() = runTest(UnconfinedTestDispatcher()) {
        val r = rig(this, null)
        assertFalse(r.controller.liveAvailable)
        r.controller.talkLive()
        assertFalse(r.controller.liveOn)
    }

    @Test fun theProviderIsAChoiceOfTheTwoAndNothingElse() = runTest(UnconfinedTestDispatcher()) {
        val r = rig(this)
        assertEquals("", r.controller.settings.realtimeProvider)
        r.controller.setRealtimeProvider("openai"); assertEquals("openai", r.controller.settings.realtimeProvider)
        r.controller.setRealtimeProvider("anthropic"); assertEquals("a name that is no realtime provider means none", "", r.controller.settings.realtimeProvider)
        r.controller.setRealtimeProvider("gemini"); assertEquals("gemini", r.controller.settings.realtimeProvider)
    }

    @Test fun everyChangeOfSettingsIsToldToTheLiveHostSoItCanEnd() = runTest(UnconfinedTestDispatcher()) {
        val port = FakeRealtimePort()
        val r = rig(this, port)
        r.controller.setRealtimeProvider("openai")
        r.controller.grantRealtimeConsent()
        r.controller.revokeRealtimeConsent()
        assertEquals(listOf("openai", "openai", "openai"), port.changes.takeLast(3).map { it.realtimeProvider })
        assertEquals(listOf(true, false), port.changes.takeLast(2).map { it.consented.containsKey("realtime:openai") })
    }

    @Test fun theConsentSheetSaysTheHostAndIsItsOwnConsent() = runTest(UnconfinedTestDispatcher()) {
        val r = rig(this)
        assertNull(r.controller.realtimeConsentCopy())
        r.controller.setRealtimeProvider("gemini")
        assertEquals(RealtimeConsent.copy(RealtimeProviderId.GEMINI), r.controller.realtimeConsentCopy())
        assertTrue(r.controller.realtimeConsentCopy()!!.contains("generativelanguage.googleapis.com"))
        assertFalse(r.controller.hasRealtimeConsent)
        r.controller.grantRealtimeConsent()
        assertTrue(r.controller.hasRealtimeConsent)
        assertEquals("generativelanguage.googleapis.com", r.controller.settings.consented["realtime:gemini"])
        assertFalse("the text provider's consent is not given by it", r.controller.settings.consented.containsKey("gemini"))
    }

    @Test fun theConsentSurvivesARestartOnlyForTheExactHost() = runTest(UnconfinedTestDispatcher()) {
        val store = MemoryTextStore("""{"schema":1,"onboarded":true,"realtimeProvider":"openai","consented":{"realtime:openai":"api.openai.com","realtime:gemini":"evil.example"}}""")
        val r = Rig(scope = this, settingsStore = store, realtime = FakeRealtimePort())
        assertEquals("openai", r.controller.settings.realtimeProvider)
        assertTrue(r.controller.settings.consented.containsKey("realtime:openai"))
        assertFalse(r.controller.settings.consented.containsKey("realtime:gemini"))
    }

    @Test fun theButtonIsATapThatCallsTalkAndARefusalOpensTheSetupScreen() = runTest(UnconfinedTestDispatcher()) {
        val port = FakeRealtimePort(TalkOutcome.NEEDS_CONSENT)
        val r = rig(this, port)
        r.controller.talkLive()
        assertEquals(1, port.talks)
        assertEquals(Dest.Realtime, r.controller.dest)
    }

    @Test fun aMissingMicrophonePermissionAsksTheSystemAndAStartedOneOpensNothing() = runTest(UnconfinedTestDispatcher()) {
        val port = FakeRealtimePort(TalkOutcome.NEEDS_PERMISSION)
        val r = rig(this, port)
        r.controller.talkLive()
        assertEquals(1, r.actions.microphone)
        port.outcome = TalkOutcome.STARTED
        r.controller.talkLive()
        assertEquals(Dest.Home, r.controller.dest)
    }

    @Test fun theLiveStateAndTheEndReasonComeFromTheHostAndAreShownAsOneLine() = runTest(UnconfinedTestDispatcher()) {
        val port = FakeRealtimePort()
        val r = rig(this, port)
        port.ui!!.live(true)
        assertTrue(r.controller.liveOn)
        port.ui!!.live(false)
        port.ui!!.ended(EndReason.SCREEN_OFF, "")
        assertFalse(r.controller.liveOn)
        assertTrue(r.controller.liveNote.contains("screen"))
        r.controller.endLive()
        assertEquals(1, port.ends)
    }

    @Test fun everyEndReasonHasALineOfItsOwn() = runTest(UnconfinedTestDispatcher()) {
        val port = FakeRealtimePort()
        val r = rig(this, port)
        for (e in EndReason.entries) {
            port.ui!!.ended(e, "")
            assertTrue("$e", r.controller.liveNote.startsWith("Live voice ended"))
        }
    }

    @Test fun theKeyComesFromTheTextProvidersKeyOfTheSameNameAndForgettingKeysEndsTheConversation() = runTest(UnconfinedTestDispatcher()) {
        val port = FakeRealtimePort()
        val r = rig(this, port)
        r.controller.setRealtimeProvider("openai"); r.controller.grantRealtimeConsent()
        r.controller.setKey(ProviderId.OPENAI, "sk-live-0123456789")
        assertEquals("sk-live-0123456789", port.keys!!(RealtimeProviderId.OPENAI))
        assertEquals("", port.keys!!(RealtimeProviderId.GEMINI))
        r.controller.forgetKeys()
        assertEquals("", port.keys!!(RealtimeProviderId.OPENAI))
        assertFalse("consent goes with the keys, and the host is told", port.changes.last().consented.containsKey("realtime:openai"))
    }

    @Test fun anAskMicWhileLiveIsBusyNotAnError() = runTest(UnconfinedTestDispatcher()) {
        val voice = FakeVoicePort(next = MicOutcome.LIVE_BUSY)
        val r = Rig(scope = this, voice = voice, realtime = FakeRealtimePort(), settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}"""))
        r.controller.toggleMic()
        assertTrue(r.controller.announcement.contains("busy"))
    }
}
