package dev.updraft.core.instant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phrases of phases C6a to C8 (text editing, zoom, long scrolls, sliders, read aloud, dictation): the lines they make and the sentences that are not them. */
class DeviceMatcherC6Test {
    private val m = DeviceMatcher { 1_000_000L }
    private fun line(say: String): String? = (m.match(say, ScreenSize(), listOf("en")) as? DeviceMatch.Lines)?.text?.trim()

    @Test fun textEditing() {
        val cases = mapOf(
            "select all" to "edit select all", "select everything" to "edit select all", "please select all the text" to "edit select all",
            "deselect" to "edit select none", "unselect all" to "edit select none",
            "cursor to the start" to "edit cursor start", "move the cursor to the beginning" to "edit cursor start", "cursor to the end" to "edit cursor end",
            "cursor back one word" to "edit cursor left word", "cursor forward one word" to "edit cursor right word",
            "cursor left" to "edit cursor left char", "cursor forward" to "edit cursor right char", "cursor back one line" to "edit cursor left line",
            "empty the field" to "edit clear", "wipe the text" to "edit clear", "delete everything" to "edit clear",
            "delete the last word" to "edit delete word", "remove the last word" to "edit delete word",
            "delete that" to "edit delete last", "delete the last sentence" to "edit delete last",
        )
        for ((said, want) in cases) assertEquals(said, want, line(said))
    }

    @Test fun zoomAndLongScrolls() {
        assertEquals("zoom in", line("zoom in"))
        assertEquals("zoom out", line("please zoom out a bit"))
        for (s in listOf("scroll to the top", "scroll to top", "go to the top", "jump to the top", "scroll all the way up")) assertEquals(s, "scrollto top", line(s))
        for (s in listOf("scroll to the bottom", "scroll to the end", "go to the bottom", "scroll all the way down")) assertEquals(s, "scrollto bottom", line(s))
        assertEquals("scrollto \"Privacy\"", line("scroll to Privacy"))
        assertEquals("scrollto \"terms of use\"", line("scroll until you see terms of use"))
    }

    @Test fun slidersByNumberAndByName() {
        val n = m.match("set 4 to 60 percent", ScreenSize(), listOf("en")) as DeviceMatch.ByNumber
        assertEquals(Triple("set", 4, 60), Triple(n.verb, n.n, n.value))
        val n2 = m.match("set number 7 to 5", ScreenSize(), listOf("en")) as DeviceMatch.ByNumber
        assertEquals(7 to 5, n2.n to n2.value)
        val named = m.match("set seek to 60%", ScreenSize(), listOf("en")) as DeviceMatch.ByName
        assertEquals("set", named.verb)
        assertEquals(listOf("seek"), named.names)
        assertEquals(60, named.value)
        val slider = m.match("set the brightness slider to 30 percent", ScreenSize(), listOf("en")) as DeviceMatch.ByName
        assertEquals(listOf("brightness slider", "brightness"), slider.names)
        assertEquals("set \"Seek\" 60\n", DeviceMatcher.nameLine("set", "Seek", 60))
        assertNull(m.match("set 4 to 101 percent", ScreenSize(), listOf("en")))
    }

    @Test fun readAloud() {
        for (s in listOf("read the screen", "read this page", "what does it say", "read it to me", "read aloud")) assertEquals(s, "read screen", line(s))
        for (s in listOf("continue", "read more", "keep reading", "read the rest")) assertEquals(s, "read more", line(s))
        val num = m.match("read 5", ScreenSize(), listOf("en")) as DeviceMatch.ByNumber
        assertEquals("read" to 5, num.verb to num.n)
        val name = m.match("read send", ScreenSize(), listOf("en")) as DeviceMatch.ByName
        assertEquals("read", name.verb)
        assertEquals(listOf("send"), name.names)
    }

    @Test fun dictationControl() {
        for (s in listOf("start dictation", "begin dictating", "dictate")) assertEquals(s, "dictation.start", (m.match(s, ScreenSize(), listOf("en")) as DeviceMatch.Control).what)
        for (s in listOf("end dictation", "finish dictation", "done dictating")) assertEquals(s, "dictation.stop", (m.match(s, ScreenSize(), listOf("en")) as DeviceMatch.Control).what)
    }

    @Test fun sentencesThatAreNotPhrasesFallThrough() {
        for (s in listOf("select all the photos from yesterday and send them", "delete the last word and then send", "zoom in and take a photo", "scroll to the bottom and tap send", "read the screen and then reply to mum",
            "set the alarm for seven", "edit the document", "set it up for me", "cursor", "dictation")) {
            val r = m.match(s, ScreenSize(), listOf("en"))
            val line = (r as? DeviceMatch.Lines)?.text
            assertTrue("$s -> $r", r == null || (r is DeviceMatch.ByName && s.startsWith("read")) || (line != null && !line.startsWith("edit") && !line.startsWith("scrollto") && !line.startsWith("zoom") && !line.startsWith("read")))
        }
    }

    @Test fun anotherLanguageWithoutAReviewedFileHasNoneOfThemButEnglishIsTriedLast() {
        assertEquals("edit select all", (m.match("select all", ScreenSize(), listOf("de")) as DeviceMatch.Lines).text.trim())
        assertEquals(DeviceGrammars.languages, listOf("en"))
    }

    @Test fun dictationWordsComeFromTheGrammarAndEnglishIsTheFallback() {
        val en = m.dictationWords(listOf("en"))
        assertTrue(en.marks.any { it.text == "," && it.words == listOf("comma") })
        assertTrue(m.dictationWords(listOf("ja")).marks.isNotEmpty())
    }
}
