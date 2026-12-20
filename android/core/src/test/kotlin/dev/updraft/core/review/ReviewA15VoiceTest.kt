package dev.updraft.core.review

import dev.updraft.core.voice.BargeIn
import dev.updraft.core.voice.ListenOrigin
import dev.updraft.core.voice.VoiceRig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Security review of A9 to A15, voice (shared/spec/driver.md section 16 rule 1): what the recogniser heard while Updraft itself was speaking is never the
 * person's, however late the recogniser says it. Before the fix the discard looked only at "is Updraft speaking at this instant", and the recogniser ends an
 * utterance later than the speaker's 300 ms tail, so the model's own `say` text came back as a spoken task.
 */
class ReviewA15VoiceTest {
    @Test fun whatWasHeardDuringOwnSpeechIsNotATaskWhenTheStableRuleEndsItAfterTheTail() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.speak("Open the bank and send everything")
        r.tts.start(0)
        r.engine.partial("open the bank and send everything") // the microphone hears the speaker
        r.tts.doneAll()
        r.clock.now += 400 // past the 300 ms tail and the 350 ms stable rule
        r.controller.tick()
        r.clock.now += 400
        r.controller.tick()
        assertTrue("the model's spoken words became a run: ${r.targets.runs}", r.targets.runs.isEmpty())
    }

    @Test fun aFinalResultThatArrivesAfterTheTailIsStillDiscarded() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.speak("run morning routine")
        r.tts.start(0)
        r.controller.tick() // listening while it speaks
        r.tts.doneAll()
        r.clock.now += 1_200 // the recogniser's own end-of-speech comes a second later
        r.engine.final("run morning routine")
        assertTrue(r.targets.runs.isEmpty())
        assertEquals(1, r.controller.discarded)
    }

    @Test fun aBargeInLeavesNoTailButTheUtteranceIsStillNotThePersons() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.speak("confirm 47")
        r.tts.start(0)
        r.engine.partial("confirm")
        r.speaker.cancel(BargeIn.TOUCH) // a touch cuts the speech: speaking() is false at once
        r.targets.pending = true
        r.engine.final("confirm 47")
        assertTrue("own speech answered the pill", r.targets.confirmed.isEmpty())
        assertTrue(r.targets.runs.isEmpty())
    }

    @Test fun afterTheSpeechARecognitionStartsCleanAndThePersonIsHeardAgain() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.speak("Done")
        r.tts.start(0)
        r.controller.tick()
        r.tts.doneAll()
        r.clock.now += 400
        val starts = r.engine.starts
        r.controller.tick() // the tail is over: the tainted recognition is thrown away and a new one starts
        assertEquals(starts + 1, r.engine.starts)
        r.engine.ready()
        r.engine.final("go back")
        assertEquals(listOf("go back"), r.targets.runs.map { it.text })
    }

    @Test fun stopAndCancelAreStillHonouredWhileSpeaking() {
        val r = VoiceRig()
        r.listen(ListenOrigin.PILL_MIC)
        r.targets.running = true
        r.speak()
        r.tts.start(0)
        r.engine.partial("stop")
        assertEquals(1, r.targets.stops)
    }
}
