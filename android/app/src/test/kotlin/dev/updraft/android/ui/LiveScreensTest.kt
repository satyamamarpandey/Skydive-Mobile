package dev.updraft.android.ui

import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.android.model.Dest
import dev.updraft.android.realtime.FakeRealtimePort
import dev.updraft.android.ui.ComposeHarness.Companion.label
import dev.updraft.core.realtime.RealtimeConsent
import dev.updraft.core.realtime.RealtimeProviderId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A14 screens: "Talk live" on Home, the provider and the consent sheet in Live voice, and the entry in Settings. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = ComposeHarness.PHONE)
class LiveScreensTest {
    private fun rig(port: FakeRealtimePort? = FakeRealtimePort(), settings: String = """{"schema":1,"onboarded":true}"""): Rig =
        Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore(settings), realtime = port).also { it.controller.scan(silent = true) }

    private fun open(r: Rig, dest: Dest? = null): ComposeHarness {
        dest?.let { r.controller.navigate(it) }
        return ComposeHarness { UpdraftApp(r.controller) }
    }

    @Test fun withoutALivePortThereIsNoTalkLiveButtonAndNoSettingsEntry() {
        assertNull(open(rig(null)).find("Talk live"))
        assertTrue(open(rig(null), Dest.Settings).nodes().mapNotNull { it.label() }.none { it.contains("Live voice") })
    }

    @Test fun theHomeButtonIsOneTouchThatCallsTalk() {
        val port = FakeRealtimePort()
        val h = open(rig(port))
        assertNotNull(h.find("Talk live"))
        h.click("Talk live")
        assertEquals(1, port.talks)
    }

    @Test fun withoutConsentTheButtonOpensTheLiveVoiceScreenWithTheSheet() {
        val port = FakeRealtimePort(dev.updraft.android.model.TalkOutcome.NEEDS_CONSENT)
        val r = rig(port, """{"schema":1,"onboarded":true,"realtimeProvider":"openai"}""")
        val h = open(r)
        h.click("Talk live")
        assertEquals(Dest.Realtime, r.controller.dest)
        assertTrue(h.texts().contains(RealtimeConsent.copy(RealtimeProviderId.OPENAI)))
    }

    @Test fun theConsentSheetShowsTheExactCopyAndTheAgreeButtonGrantsOnlyTheRealtimeConsent() {
        val r = rig(settings = """{"schema":1,"onboarded":true,"realtimeProvider":"gemini"}""")
        val h = open(r, Dest.Realtime)
        assertTrue(h.texts().contains(RealtimeConsent.copy(RealtimeProviderId.GEMINI)))
        h.click("I understand, continue")
        assertTrue(r.controller.hasRealtimeConsent)
        assertEquals(listOf("realtime:gemini"), r.controller.settings.consented.keys.toList())
        assertNotNull(h.find("Withdraw consent"))
    }

    @Test fun thePickerOffersNoneAndTheTwoProvidersWithTheirHosts() {
        val r = rig()
        val h = open(r, Dest.Realtime)
        val labels = h.nodes().mapNotNull { it.label() }
        assertTrue(labels.any { it.startsWith("None") })
        assertTrue(labels.any { it.contains("OpenAI Realtime") && it.contains("api.openai.com") })
        assertTrue(labels.any { it.contains("Gemini Live") && it.contains("generativelanguage.googleapis.com") })
        h.click(labels.first { it.contains("OpenAI Realtime") })
        assertEquals("openai", r.controller.settings.realtimeProvider)
    }

    @Test fun whileLiveTheCardOffersEndInsteadOfTalk() {
        val port = FakeRealtimePort()
        val r = rig(port)
        val h = open(r)
        port.ui!!.live(true)
        h.idle()
        assertNull(h.find("Talk live"))
        h.click("End live conversation")
        assertEquals(1, port.ends)
    }

    @Test fun theSettingsScreenLinksToLiveVoice() {
        val r = rig()
        val h = open(r, Dest.Settings)
        h.click(h.nodes().mapNotNull { it.label() }.first { it.startsWith("Live voice") })
        assertEquals(Dest.Realtime, r.controller.dest)
    }
}
