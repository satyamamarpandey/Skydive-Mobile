package dev.updraft.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The voice code while a dictation is open: no early command, no early clause, a sentence whole, and stop still wins (5.6). */
class DictationVoiceTest {
    @Test fun aDictatedSentenceThatBeginsLikeAnEarlyCommandIsNotRunEarly() {
        val r = VoiceRig()
        r.targets.dictating = true
        r.listen(ListenOrigin.ASK_MIC)
        r.engine.partial("back")
        r.engine.partial("back to the office")
        r.engine.partial("back to the office and scroll down")
        assertTrue("no early command while dictating: ${r.targets.runs.size}", r.targets.runs.isEmpty())
        r.engine.final("back to the office and scroll down the list")
        assertEquals(listOf("back to the office and scroll down the list"), r.targets.runs.map { it.text })
    }

    @Test fun theSameWordsRunEarlyWhenNoDictationIsOpen() {
        val r = VoiceRig()
        r.listen(ListenOrigin.ASK_MIC)
        r.engine.partial("scroll down")
        assertEquals(listOf("scroll down"), r.targets.runs.map { it.text })
    }

    @Test fun listeningGoesOnAfterASegmentSoTheNextOneIsHeard() {
        val r = VoiceRig()
        r.targets.dictating = true
        r.listen(ListenOrigin.ASK_MIC)
        r.engine.final("see you at noon")
        assertTrue("still listening", r.controller.listening)
        assertTrue(r.engine.starts >= 2)
        r.engine.final("and bring the folder")
        assertEquals(listOf("see you at noon", "and bring the folder"), r.targets.runs.map { it.text })
    }

    @Test fun stopStillWinsWhileDictating() {
        val r = VoiceRig()
        r.targets.dictating = true
        r.listen(ListenOrigin.ASK_MIC)
        r.engine.partial("stop")
        assertEquals(1, r.targets.stops)
        assertTrue(r.targets.runs.isEmpty())
    }

    @Test fun anUtteranceThatOverlappedUpdraftsOwnSpeechIsDroppedWhileDictating() {
        val r = VoiceRig()
        r.targets.dictating = true
        r.listen(ListenOrigin.ASK_MIC)
        r.speak("Dictating. Say end dictation to stop.")
        r.engine.partial("hello")
        r.engine.final("hello there")
        assertTrue("the own-speech rule holds: ${r.targets.runs.map { it.text }}", r.targets.runs.isEmpty())
        assertEquals(1, r.controller.discarded.coerceAtMost(1))
    }
}
