package dev.updraft.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 4.8: sentences in order, a voice for the language or text only, rate 0.5 to 2, barge-in, only `say` text and catalog strings. */
class SpeakerTest {
    private val clock = Clock()
    private val tts = FakeTts()
    private val perf = VoicePerf(clock = clock)
    private val changes = ArrayList<Boolean>()
    private var lang = "en-US"
    private var rate = 1.0
    private val speaker = Speaker(tts, { lang }, { rate }, clock, perf = perf, onSpeaking = { changes.add(it) })

    @Test fun sentencesAreQueuedInOrder() {
        val r = speaker.speak(SpokenText.catalog("First sentence. Second sentence. Third one."))
        assertTrue(r.spoken)
        assertEquals(3, r.chunks)
        assertEquals(listOf("First sentence.", "Second sentence.", "Third one."), tts.said.map { it.chunk })
        assertEquals(listOf(1L, 2L, 3L), tts.said.map { it.token })
    }

    @Test fun theVoiceIsTheOneForTheLanguage() {
        lang = "de-DE"
        speaker.speak(SpokenText.catalog("Hallo."))
        assertEquals("de-DE", tts.said.single().lang)
    }

    @Test fun noVoiceForTheLanguageMeansTextOnly() {
        lang = "ja-JP"
        val r = speaker.speak(SpokenText.catalog("Hello."))
        assertFalse(r.spoken)
        assertEquals("no-voice", r.reason)
        assertTrue(tts.said.isEmpty())
    }

    @Test fun theRateIsKeptBetweenHalfAndTwo() {
        rate = 9.0; speaker.speak(SpokenText.catalog("a.")); assertEquals(2.0, tts.said.last().rate, 0.0)
        rate = 0.1; speaker.speak(SpokenText.catalog("b.")); assertEquals(0.5, tts.said.last().rate, 0.0)
        rate = Double.NaN; speaker.speak(SpokenText.catalog("c.")); assertEquals(1.0, tts.said.last().rate, 0.0)
    }

    @Test fun sayTextIsCutAtSixHundredCharacters() {
        assertEquals(600, SpokenText.say("x".repeat(900)).text.length)
        assertEquals(600, SpokenText.SAY_MAX)
    }

    @Test fun sayTextIsNotSpokenWhenTheAppInFrontHasReadOff() {
        val r = speaker.speak(SpokenText.say("Your balance is 1,000"), readAllowed = false)
        assertFalse(r.spoken)
        assertEquals("read-off", r.reason)
        assertTrue(tts.said.isEmpty())
    }

    @Test fun aCatalogStringIsSpokenWhateverReadSays() {
        assertTrue(speaker.speak(SpokenText.catalog("Say confirm and the number."), readAllowed = false).spoken)
    }

    @Test fun sayTextIsSpokenWhenReadIsOn() {
        assertTrue(speaker.speak(SpokenText.say("Opened the calendar."), readAllowed = true).spoken)
    }

    @Test fun blankTextIsNotSpoken() {
        assertEquals("none", speaker.speak(SpokenText.catalog("   ")).reason)
    }

    @Test fun spokenTextHidesItsContentInToString() {
        assertEquals("SpokenText(5)", SpokenText.say("hello").toString())
    }

    @Test fun speakingIsTrueWhileQueuedAndForATailAfterTheLastChunk() {
        speaker.speak(SpokenText.catalog("One. Two."))
        assertTrue(speaker.speaking())
        tts.done(0)
        assertTrue(speaker.speaking())
        tts.done(1)
        assertTrue(speaker.speaking()) // the tail: the room still rings
        clock.now += Speaker.TAIL_MS - 1
        assertTrue(speaker.speaking())
        clock.now += 1
        assertFalse(speaker.speaking())
    }

    @Test fun theHubIsToldWhenSpeechStartsAndEnds() {
        speaker.speak(SpokenText.catalog("One."))
        assertEquals(listOf(true), changes)
        tts.done(0)
        assertEquals(listOf(true, false), changes)
    }

    @Test fun aBargeInStopsAtOnceWithNoTail() {
        speaker.speak(SpokenText.catalog("One. Two. Three."))
        speaker.cancel(BargeIn.STOP_WORD)
        assertEquals(1, tts.stops)
        assertFalse(speaker.speaking())
        assertEquals(BargeIn.STOP_WORD, speaker.lastBarge)
        assertEquals(1, speaker.bargeIns)
        assertEquals(listOf(true, false), changes)
    }

    @Test fun everyBargeInCauseStopsSpeech() {
        for (cause in BargeIn.entries) {
            speaker.speak(SpokenText.catalog("Speaking now."))
            speaker.cancel(cause)
            assertFalse(cause.name, speaker.speaking())
            assertEquals(cause, speaker.lastBarge)
        }
        assertEquals(setOf("WAKE_WORD", "MIC", "STOP_WORD", "TOUCH", "STOP", "NEW_TASK", "PAUSE"), BargeIn.entries.map { it.name }.toSet())
    }

    @Test fun aCancelWhenNothingSpeaksIsHarmlessAndNotCounted() {
        speaker.cancel(BargeIn.MIC)
        assertNull(speaker.lastBarge)
        assertEquals(0, speaker.bargeIns)
    }

    @Test fun aChunkThatFinishesAfterTheBargeInDoesNotRestartTheTail() {
        speaker.speak(SpokenText.catalog("One. Two."))
        speaker.cancel(BargeIn.TOUCH)
        tts.done(0); tts.done(1)
        assertFalse(speaker.speaking())
    }

    @Test fun speechAfterABargeInSpeaksAgain() {
        speaker.speak(SpokenText.catalog("One."))
        speaker.cancel(BargeIn.NEW_TASK)
        assertTrue(speaker.speak(SpokenText.catalog("Two.")).spoken)
        assertTrue(speaker.speaking())
    }

    @Test fun theTimeToFirstAudioIsRecordedWithoutContent() {
        speaker.speak(SpokenText.catalog("One."))
        clock.now += 180
        tts.start(0)
        val e = perf.list().single()
        assertEquals(VoiceStage.SPEAK_TO_FIRST_AUDIO, e.stage)
        assertEquals(180L, e.ms)
    }

    @Test fun currentTextIsClearedWhenSpeechEnds() {
        speaker.speak(SpokenText.catalog("Hello there."))
        assertEquals("Hello there.", speaker.current)
        tts.done(0)
        assertEquals("", speaker.current)
    }

    @Test fun aFailedChunkStillEndsSpeech() {
        speaker.speak(SpokenText.catalog("One."))
        tts.done(0, ok = false)
        clock.now += Speaker.TAIL_MS
        assertFalse(speaker.speaking())
    }
}
