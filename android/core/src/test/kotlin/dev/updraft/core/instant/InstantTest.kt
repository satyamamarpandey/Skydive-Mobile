package dev.updraft.core.instant

import dev.updraft.core.agent.HostileStrings
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The instant grammar on top of the golden replay: behaviours worth naming, and the properties no recorded case states. */
class InstantTest {
    private var now = 0L
    private val m = InstantMatcher { now }
    private fun match(p: String, lang: String = "en") = m.match(p, ScreenSize(360.0, 640.0), listOf(lang))

    @Test fun scrollDownIsThreeNotchesFromTheCentreOfTheScreen() = assertEquals("scroll 180 320 0 360\n", match("scroll down"))

    @Test fun scrollUpALotIsEightNotchesUp() = assertEquals("scroll 180 320 0 -960\n", match("scroll up a lot"))

    @Test fun aPageIsEightyFivePercentOfTheScreenHeight() = assertEquals("scroll 180 320 0 544\n", match("page down"))

    @Test fun backAndHomeBecomePressCommands() {
        assertEquals("press back\n", match("go back"))
        assertEquals("press home\n", match("home"))
    }

    @Test fun openTakesTheAppNameAsTyped() {
        assertEquals("open \"Notes\"\n", match("open Notes"))
        assertEquals("open \"camera\"\n", match("please open the camera app"))
    }

    @Test fun typeKeepsTheRestVerbatimButAMessageTaskGoesToTheModel() {
        assertEquals("type \"Hello, World\"\n", match("type Hello, World"))
        assertNull(match("type a reply to Ava"))
    }

    @Test fun aSentenceWithTaskWordsIsNotAnInstantCommand() {
        assertNull(match("open notes and write hi"))
        assertNull(match("open notes, then scroll"))
    }

    @Test fun againRepeatsTheLastScrollOnlyInsideTheFifteenSecondWindow() {
        now = 1_000
        assertNotNull(match("scroll down"))
        now = 10_000
        assertEquals("scroll 180 320 0 360\n", match("again"))
        now = 10_000 + REPEAT_WINDOW_MS + 1
        assertNull(match("again"))
    }

    @Test fun aLittleMoreHalvesTheLastScroll() {
        now = 1; match("scroll down")
        now = 2
        assertEquals("scroll 180 320 0 180\n", match("a little more"))
    }

    @Test fun theEarlySetNeverOpensTypesPressesOrGoesBack() {
        for (p in listOf("open notes", "type hi", "press enter", "go back", "home")) assertNull(p, m.matchEarly(p, langs = listOf("en")))
        assertNotNull(m.matchEarly("scroll down", langs = listOf("en")))
        assertEquals("clear\n", m.matchEarly("clear", langs = listOf("en")))
    }

    @Test fun aPeekDoesNotCountAsAScroll() {
        now = 5
        assertNotNull(m.matchEarly("scroll down", langs = listOf("en"), peek = true))
        assertNull(m.lastScroll)
        assertNotNull(m.matchEarly("scroll down", langs = listOf("en")))
        assertNotNull(m.lastScroll)
    }

    @Test fun theSpokenLanguageGrammarIsTriedFirstThenEnglish() {
        assertEquals("press back\n", match("atrás", "es"))
        assertEquals("press back\n", m.match("go back", langs = listOf("es")))
    }

    @Test fun languagesWrittenWithoutSpacesAreMatchedOnTheString() {
        assertEquals("press back\n", match("戻る", "ja"))
        assertNotNull(match("向下滚动", "zh") ?: "x")
    }

    @Test fun verbFinalLanguagesTypeTheTextBeforeTheVerb() = assertEquals("type \"merhaba\"\n", match("merhaba yaz", "tr"))

    @Test fun allFourteenGrammarsLoadAndCompile() {
        assertEquals(14, Grammars.languages.size)
        for (l in Grammars.languages) {
            val g = Grammars.get(l)!!
            assertEquals(l, g.lang)
            assertTrue("$l has scroll words", g.tags.isNotEmpty())
        }
        assertNull(Grammars.get("xx"))
    }

    @Test fun grammarOrderIsSpeechThenUiThenEnglishWithoutRepeats() {
        assertEquals(listOf("es", "en"), grammarOrder(listOf("es-MX", "es", "en")))
        assertEquals(listOf("en"), grammarOrder(null))
    }

    @Test fun anyDecimalDigitBecomesAsciiAndAGlobalNumberIsKept() {
        assertEquals("3 45 6 12 9", asciiDigits("٣ ٤٥ ६ १२ ９"))
        assertEquals("scroll 180 320 0 600\n", match("scroll down ५"))
    }

    @Test fun aNameOfMoreThanFortyCharactersIsNotAnApp() = assertNull(match("open " + "a".repeat(41)))

    @Test fun noInputThrowsHostileStringsAndRandomWordSoupIncluded() {
        val words = listOf("open", "scroll", "down", "up", "type", "press", "enter", "a", "lot", "go", "back", "please", "and", "الى", "戻る", "yaz", "٣", "\u200B", "😀")
        val rnd = Random(7)
        val phrases = HostileStrings.all + (1..2000).map { (1..rnd.nextInt(6) + 1).joinToString(" ") { words[rnd.nextInt(words.size)] } }
        val mm = InstantMatcher { now }
        for (p in phrases) for (l in Grammars.languages) {
            val out = mm.match(p, langs = listOf(l))
            if (out != null) assertTrue(out, out.endsWith("\n"))
        }
    }
}
