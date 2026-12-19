package dev.updraft.core.voice

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTest {
    @Test fun aTranscriptThatStopsChangingIsStableAfterTheWindow() {
        val s = StableText()
        assertNull(s.onResult("", "scroll", false, 0))
        assertNull(s.poll(349))
        assertEquals("scroll", s.poll(350))
        assertNull("only once", s.poll(1000))
    }

    @Test fun aChangeRestartsTheWindow() {
        val s = StableText()
        s.onResult("", "scroll", false, 0)
        s.onResult("", "scroll down", false, 300)
        assertNull(s.poll(600))
        assertEquals("scroll down", s.poll(650))
    }

    @Test fun aFinalResultWithNothingInterimIsStableAtOnce() {
        val s = StableText()
        assertEquals("go back", s.onResult("go back", "", true, 0))
        assertNull(s.poll(10_000))
    }

    @Test fun anEmptyTranscriptDisarmsTheTimer() {
        val s = StableText()
        s.onResult("", "hi", false, 0)
        s.onResult("", "", false, 10)
        assertNull(s.poll(1000))
    }

    @Test fun theWindowIsAdjustableWithinTwoFiftyAndSixHundred() {
        assertEquals(250, StableText(100).stableMs)
        assertEquals(600, StableText(5000).stableMs)
        assertEquals(350, StableText().stableMs)
    }

    @Test fun chunksAreSentencesOfAtMostTwoHundredTwentyCharacters() {
        assertEquals(listOf("One.", "Two!", "Three?"), chunkText("One. Two! Three?", "en"))
        assertEquals(emptyList<String>(), chunkText("   ", "en"))
        val long = "palabra ".repeat(80) + "fin."
        val parts = chunkText(long, "es")
        assertTrue(parts.size >= 3 && parts.all { it.length <= CHUNK_MAX })
    }

    @Test fun neverCutsInsideASurrogatePairOrAGraphemeAndKeepsTheTotalCap() {
        for (fixture in listOf("😀".repeat(300), "a".repeat(219) + "😀😀", "👨‍👩‍👧‍👦".repeat(100))) {
            val cs = chunkText(fixture, "hi")
            assertTrue(cs.all { it.length <= CHUNK_MAX })
            assertTrue(cs.joinToString("").length <= SPEAK_MAX)
            for (c in cs) assertFalse(Character.isHighSurrogate(c.last()) || Character.isLowSurrogate(c.first()))
        }
    }

    @Test fun aSplitterFromTheAppReplacesTheJdkOne() {
        val cs = chunkText("a b c", "en", splitter = SentenceSplitter { text, _ -> text.split(' ') })
        assertEquals(listOf("a", "b", "c"), cs)
    }

    @Test fun voicePickingPrefersTheExactTagThenALocalVoiceAndSkipsNoveltyVoices() {
        val voices = listOf(
            VoiceInfo("Eloquence Shelley", "en-US", true), VoiceInfo("Remote es", "es-ES", false), VoiceInfo("Local es-MX", "es_MX", true), VoiceInfo("Local es-ES", "es-ES", true),
        )
        assertEquals("Local es-ES", pickVoice(voices, "es-ES")!!.name)
        assertEquals("Local es-MX", pickVoice(voices, "es-MX")!!.name)
        assertEquals("Local es-MX", pickVoice(voices, "es")!!.name)
        assertNull("the only English voice is a novelty voice", pickVoice(voices, "en-US"))
        assertNull(pickVoice(voices, ""))
    }

    @Test fun speechTagsComeFromTheFixedListOrTheAppLanguage() {
        assertEquals("pt-BR", speechTag("pt-BR", "es"))
        assertEquals("es-ES", speechTag("en_US", "es"))
        assertEquals("zh-CN", speechTag("", "zh-Hans"))
        assertEquals("en-US", speechTag("xx", "yy"))
        assertEquals("de-DE", speechTag("junk", "xx", "de-DE"))
        assertEquals("", validSpeechLang("<script>"))
    }

    @Test fun speechFallsBackToTheRootLocaleUnderATurkishDefault() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(listOf("IIII."), chunkText("IIII.", "en"))
            assertEquals("Local", pickVoice(listOf(VoiceInfo("Local", "EN-US", true)), "en-us")!!.name)
        } finally {
            Locale.setDefault(saved)
        }
    }
}
