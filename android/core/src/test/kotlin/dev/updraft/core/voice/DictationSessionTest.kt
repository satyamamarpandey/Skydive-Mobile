package dev.updraft.core.voice

import dev.updraft.core.instant.DeviceMatcher
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The dictation session (docs/PHONE-COVERAGE-SPEC.md 5.6, phase C6c): what a spoken segment becomes, and when the session ends. */
class DictationSessionTest {
    private val clock = Clock()
    private val words = DeviceMatcher().dictationWords(listOf("en"))
    private fun session() = DictationSession(clock).also { it.open("com.example.chat", "field") }

    @Test fun aSegmentEndsInASpaceSoTheNextOneGoesOn() {
        assertEquals("see you at noon ", session().segment(words, "see you at noon")!!.text)
    }

    @Test fun spokenPunctuationBecomesMarksThatStickToTheWordBefore() {
        val s = session()
        assertEquals("hello priya, the figures look right. ", s.segment(words, "hello priya comma the figures look right full stop")!!.text)
        assertEquals("why? ", s.segment(words, "why question mark")!!.text)
        assertEquals("wow! ", s.segment(words, "wow exclamation mark")!!.text)
        assertEquals("a: b; c. ", s.segment(words, "a colon b semicolon c period")!!.text)
    }

    @Test fun newLineAndNewParagraphAreLineBreaks() {
        val s = session()
        assertEquals("dear sam\nthanks ", s.segment(words, "dear sam new line thanks")!!.text)
        assertEquals("one\n\ntwo ", s.segment(words, "one new paragraph two")!!.text)
        assertEquals("one\n", s.segment(words, "one new line")!!.text)
    }

    @Test fun aMarkAtTheStartTakesBackTheSpaceTheLastSegmentEndedWith() {
        val s = session()
        s.typed(10, endedWithSpace = true)
        val seg = s.segment(words, "full stop")!!
        assertEquals(". ", seg.text)
        assertTrue(seg.takesBackSpace)
        s.typed(2, endedWithSpace = true)
        assertFalse(s.segment(words, "and then").let { it!!.takesBackSpace })
    }

    @Test fun aFieldThatAlreadyHoldsTextIsNotRunIntoByTheFirstSegmentOnly() {
        val s = DictationSession(clock)
        s.open("a", "f", needsLeadingSpace = true)
        assertEquals(" more words ", s.segment(words, "more words")!!.text)
        s.typed(12, true)
        assertEquals("next ", s.segment(words, "next")!!.text)
        val empty = DictationSession(clock)
        empty.open("a", "f")
        assertEquals("first ", empty.segment(words, "first")!!.text)
    }

    @Test fun nothingSaidIsNothingToType() {
        assertNull(session().segment(words, "   "))
        assertNull(session().segment(words, ""))
    }

    @Test fun aSegmentIsCutAtTheLongestTypedText() {
        val seg = session().segment(words, "word ".repeat(1000))!!
        assertEquals(dev.updraft.core.commands.MAX_TYPE_CHARS, seg.text.length)
    }

    @Test fun silenceEndsItAfterTwentySecondsAndFiveMinutesInAll() {
        val s = session()
        assertNull(s.due())
        clock.now += DictationSession.SILENCE_MS - 1
        assertNull(s.due())
        clock.now += 1
        assertEquals(DictationSession.End.SILENCE, s.due())
        // talking keeps it going, but never past five minutes
        val t = session()
        var n = 0
        while (n < 100 && t.due() == null) { clock.now += 15_000; t.typed(5, true); n++ }
        assertEquals(DictationSession.End.TOTAL, t.due())
        assertTrue(clock.now - 1_000 >= DictationSession.TOTAL_MS - 15_000)
    }

    @Test fun aNewAppFieldCallOrHoldEndsIt() {
        val s = session()
        assertNull(s.check("com.example.chat", "field", inCall = false, held = false))
        assertEquals(DictationSession.End.APP, s.check("com.example.mail", "field", false, false))
        assertEquals(DictationSession.End.FIELD, s.check("com.example.chat", "other", false, false))
        assertEquals(DictationSession.End.CALL, s.check("com.example.chat", "field", true, false))
        assertEquals(DictationSession.End.HELD, s.check("com.example.chat", "field", false, true))
    }

    @Test fun endingForgetsEverythingAndSaysWhetherOneWasOpen() {
        val s = session()
        s.typed(7, true)
        assertTrue(s.end())
        assertFalse(s.isOpen)
        assertEquals(0, s.lastLength)
        assertFalse(s.end())
        assertNull(s.check("x", "y", false, false))
    }

    @Test fun theSessionKeepsNoTextAndMakesNoUtterance() {
        val src = File("src/main/kotlin/dev/updraft/core/voice/DictationSession.kt").readText()
        val code = src.lines().filter { !it.trim().startsWith("*") && !it.trim().startsWith("/*") && !it.trim().startsWith("//") }.joinToString("\n")
        assertFalse(code.contains("Utterance"))
        assertFalse(code.contains("Log.") || code.contains("println") || code.contains("audit", ignoreCase = true))
        // the only things it remembers are numbers and flags: no field of type String holds a segment
        val state = code.lines().map { it.trim() }.filter { it.startsWith("private var ") || it.startsWith("@Volatile ") }
        val strings = state.filter { it.contains(": String") || it.contains("= \"\"") }.map { it.substringAfter("var ").substringBefore(":").substringBefore(" ") }.toSet()
        assertEquals(setOf("app", "field"), strings) // only the identity of the app and the field: no text of a segment is ever a field
    }
}
