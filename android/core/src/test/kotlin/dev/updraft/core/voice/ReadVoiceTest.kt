package dev.updraft.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screen read aloud and the speaker (docs/PHONE-COVERAGE-SPEC.md 5.9, phase C8). */
class ReadVoiceTest {
    @Test fun screenTextIsSpokenOnlyWhenReadIsAllowedAndIsCutAt1200Characters() {
        val r = VoiceRig()
        val off = r.speaker.speak(SpokenText.screen("The balance is 1,000."), readAllowed = false)
        assertFalse(off.spoken)
        assertEquals("read-off", off.reason)
        assertTrue(r.tts.said.isEmpty())
        val on = r.speaker.speak(SpokenText.screen("The balance is 1,000."), readAllowed = true)
        assertTrue(on.spoken)
        assertEquals(1200, SpokenText.SCREEN_MAX)
        assertEquals(1200, SpokenText.screen("x".repeat(3000)).text.length)
        assertEquals("SpokenText(5)", SpokenText.screen("hello").toString())
    }

    @Test fun whatTheMicrophoneHearsWhileTheScreenIsReadIsDiscardedAndOnlyStopGetsThrough() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.speaker.speak(SpokenText.screen("Council approves new tram line. The council voted on Tuesday night."))
        r.engine.partial("approves new tram")
        r.engine.final("scroll down approves new tram line")
        assertTrue("nothing started from the page talking: ${r.targets.runs.map { it.text }}", r.targets.runs.isEmpty())
        assertTrue(r.controller.discarded >= 1)
        // the person can still stop it
        r.engine.partial("stop")
        assertEquals(1, r.targets.stops)
    }
}
