package dev.updraft.android.service

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * docs/PHONE-COVERAGE-SPEC.md 5.4 G9 and 5.11: every hand-off and clock action is announced aloud. It is the one thing that tells the person that a voice,
 * perhaps a television's, just opened a dialer or set an alarm, so it must not wait for the "speak replies" switch or for `read` on the app in front
 * (after a hand-off that app is the one that was just opened, and it is usually not switched on).
 */
class SecurityReviewAnnounceTest {
    private class Heard(val shown: ArrayList<String> = ArrayList(), val catalog: ArrayList<String> = ArrayList(), val say: ArrayList<String> = ArrayList())

    private fun ui(h: Heard): RunUi {
        val events = RunEvents()
        events.add(object : RunListener { override fun say(text: String) { h.shown.add(text) } })
        return RunUi(events, speakCatalog = { h.catalog.add(it) }) { h.say.add(it) }
    }

    @Test fun anAnnouncementIsShownAndSpokenThroughTheDoorOfAPersonWhoSpoke() {
        val h = Heard()
        ui(h).announce("Opening the dialer with 555 0100")
        assertEquals("shown in the answer card", listOf("Opening the dialer with 555 0100"), h.shown)
        assertEquals("spoken for a person who spoke", listOf("Opening the dialer with 555 0100"), h.catalog)
        assertTrue("not left to the door that needs speak replies and `read` on the app in front", h.say.isEmpty())
    }

    @Test fun aPlainSayOfARunIsStillOnlyOfferedToTheSpeakRepliesDoor() {
        val h = Heard()
        ui(h).say("The article is about tides.")
        assertEquals(listOf("The article is about tides."), h.shown)
        assertEquals(listOf("The article is about tides."), h.say)
        assertTrue("text a model or a screen may have supplied never takes the announcement's door", h.catalog.isEmpty())
    }

    @Test fun theHostSpeaksThatDoorForASpokenRequestWithoutTheSwitchAndWithoutRead() {
        val host = File("src/main/kotlin/dev/updraft/android/service/ServiceHost.kt").readText().lines().joinToString("\n") { it.substringBefore("//") }
        assertTrue(host.contains("speakCatalog = { text -> if (spokenBack()) container.announce(text) }"))
        assertTrue(host.contains("private fun spokenBack(): Boolean = lastSource == dev.updraft.core.agent.UtteranceSource.VOICE || container.settings().speakReplies"))
        val say = host.substringAfter("speakSay = { text ->").substringBefore("\n")
        assertTrue("the say door keeps both of its conditions", say.contains("speakReplies") && say.contains("readAllowed()"))
        val core = File("../core/src/main/kotlin/dev/updraft/core/agent/Agent.kt").readText()
        assertFalse("the loop never says a device action's announcement like a reply", core.contains("ui.say(if (enabled) handOff.announce"))
        assertFalse(core.contains("clockCall.announce?.let { ui.say(it) }"))
    }
}
