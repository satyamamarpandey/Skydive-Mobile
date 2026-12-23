package dev.updraft.core.commands

import dev.updraft.core.act.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The verbs `edit`, `zoom`, `scrollto`, `set` and `read` (docs/PHONE-COVERAGE-SPEC.md 5.6 to 5.9) in the line grammar. */
class ScreenCallsParseTest {
    private val table = listOf(Element.of(1, "Seek", "slider", 60, 1400, 960, 100), Element.of(2, "Message", "textfield", 160, 2080, 640, 120))
    private val opts = ParseOptions(table, Bounds(1080.0, 2400.0), native = true)

    private fun cmd(line: String): Command = parseLine(line, opts) as Command

    @Test fun editWordsAreAClosedSetAndEveryLineRoundTrips() {
        val lines = listOf(
            "edit select all", "edit select none", "edit cursor start", "edit cursor end", "edit cursor left", "edit cursor right", "edit cursor left word",
            "edit cursor right line", "edit clear", "edit delete word", "edit delete last", "edit delete last 12",
        )
        for (l in lines) {
            val op = cmd(l).args.edit
            assertTrue(l, op != null)
            // the canonical line is the words the parser accepts, with a bare cursor move spelled as one character
            assertEquals(l, parseLine(op!!.line, opts)?.let { (it as Command).args.edit }, op)
        }
    }

    @Test fun anEditThatIsNotOneOfThemIsAnErrorAndAnEditSentenceIsProse() {
        for (l in listOf("edit select everything", "edit cursor up", "edit delete", "edit delete last 0", "edit delete last 99999", "edit clear all", "edit cursor left sideways")) {
            assertTrue(l, parseLine(l, opts) is ParseError)
        }
        for (l in listOf("edit the document", "Edit this for me")) assertNull(l, parseLine(l, opts))
    }

    @Test fun zoomTakesInOrOutAndAPointInsideTheScreen() {
        assertEquals(ZoomDir.IN, cmd("zoom in").args.zoom)
        assertEquals(ZoomDir.OUT, cmd("zoom out").args.zoom)
        val at = cmd("zoom in 300 900").args
        assertEquals(300.0, at.x!!, 0.0)
        assertTrue(parseLine("zoom in 5000 900", opts) is ParseError)
        assertTrue(parseLine("zoom in 300", opts) is ParseError)
        assertTrue(parseLine("zoom in \"x\"", opts) is ParseError)
        assertNull(parseLine("zoom the picture", opts))
    }

    @Test fun scrolltoTakesTopBottomOrQuotedWords() {
        assertEquals(ScrollGoal.Top, cmd("scrollto top").args.scrollTo)
        assertEquals(ScrollGoal.Bottom, cmd("scrollto bottom").args.scrollTo)
        assertEquals(ScrollGoal.Text("Privacy"), cmd("scrollto \"Privacy\"").args.scrollTo)
        assertTrue(parseLine("scrollto top 3", opts) is ParseError)
        assertTrue(parseLine("scrollto \"\"", opts) is ParseError)
        assertNull(parseLine("scrollto the end", opts))
        assertEquals("scrollto \"a \\\"b\\\"\"", scrollGoalLine(ScrollGoal.Text("a \"b\"")))
    }

    @Test fun setTakesARowAndAPercentage() {
        assertEquals(60, cmd("set #1 60").args.value)
        assertEquals(1, cmd("set #1 60").args.element!!.id)
        val named = cmd("set \"Seek\" 5").args
        assertEquals("Seek", named.target)
        assertEquals(5, named.value)
        for (l in listOf("set #1 101", "set #1", "set #1 60 70", "set \"Seek\"", "set \"Seek\" -3", "set \"Seek\" 60 percent", "set #9 50")) assertTrue(l, parseLine(l, opts) is ParseError)
        assertNull(parseLine("set the alarm for seven", opts))
    }

    @Test fun readTakesTheScreenMoreARowOrAName() {
        assertEquals(ReadWhat.SCREEN, cmd("read screen").args.read)
        assertEquals(ReadWhat.MORE, cmd("read more").args.read)
        assertEquals(2, cmd("read #2").args.element!!.id)
        assertEquals("Send", cmd("read \"Send\"").args.target)
        assertTrue(parseLine("read #2 now", opts) is ParseError)
        assertNull(parseLine("read the manual", opts))
        assertNull(parseLine("read screen now", opts))
    }

    @Test fun noneOfThemExistsWithoutTheNativeFlagAndNoneIsInGuide() {
        val pwa = ParseOptions(table, Bounds(1080.0, 2400.0), native = false)
        for (l in listOf("edit select all", "zoom in", "scrollto top", "set #1 5", "read screen")) assertNull(l, parseLine(l, pwa))
        for (v in listOf(Verb.EDIT, Verb.ZOOM, Verb.SCROLLTO, Verb.SET, Verb.READ)) {
            assertTrue(v.word, v in NATIVE_VERBS)
            assertFalse(v.word, v in VERBS)
            assertFalse(v.word, v in GUIDE_VERBS)
        }
        assertTrue(listOf(Verb.EDIT, Verb.ZOOM, Verb.SCROLLTO, Verb.SET).all { it in MUTATING })
        assertFalse(Verb.READ in MUTATING)
    }

    @Test fun theTextOfTheNewVerbsIsNeverWrittenToTheAuditLine() {
        assertEquals("Scroll to a place", dev.updraft.core.audit.auditDescribe("scrollto", cmd("scrollto \"Secret\"").args))
        assertEquals("Read aloud", dev.updraft.core.audit.auditDescribe("read", cmd("read \"Secret\"").args))
        assertEquals("Edit text", dev.updraft.core.audit.auditDescribe("edit", cmd("edit delete last 5").args))
    }

    // ---- the text of edit delete ----

    @Test fun theNewTextAfterADeletion() {
        assertEquals("one two ", EditText.deleteWord("one two three"))
        assertEquals("", EditText.deleteWord("one"))
        assertEquals("one ", EditText.deleteWord("one two  "))
        assertEquals("", EditText.deleteWord(""))
        assertEquals("abc", EditText.deleteChars("abcdef", 3))
        assertNull(EditText.deleteChars("ab", 3))
        assertNull(EditText.deleteChars("ab", 0))
        assertEquals("Hello there. ", EditText.deleteLastSentence("Hello there. How are you?"))
        assertEquals("", EditText.deleteLastSentence("Just this"))
        assertEquals("line one\n", EditText.deleteLastSentence("line one\nline two"))
    }
}
