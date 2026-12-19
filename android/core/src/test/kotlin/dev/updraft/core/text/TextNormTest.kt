package dev.updraft.core.text

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextNormTest {
    @Test fun displayTextAppliesNfkcAndCollapsesWhiteSpace() {
        assertEquals("Send 1", displayText("  Ｓend\t\n\r  １  "))
    }

    @Test fun displayTextDropsFormatAndControlCharacters() {
        assertEquals("Send", displayText("S\u200Be\u202En\u0007d\uFEFF"))
    }

    @Test fun displayTextOfNullIsEmpty() {
        assertEquals("", displayText(null))
    }

    @Test fun displayTextTurnsLineBreaksIntoOneSpace() {
        assertEquals("a b", displayText("a\r\n\r\n\tb"))
    }

    @Test fun foldRemovesAccentsAndCase() {
        assertEquals("envoye", fold("Envoyé"))
        assertEquals("strasse", fold("STRAßE"))
    }

    @Test fun foldKeepsDevanagariVowelSignsButDropsNukta() {
        assertEquals("\u0915\u093F", fold("\u0915\u093F"))
        assertEquals("\u0915", fold("\u0915\u093C"))
    }

    @Test fun foldMapsArabicLetterVariantsAndDropsHarakat() {
        assertEquals("\u0627\u0631\u0633\u0644", fold("\u0623\u064E\u0631\u0652\u0633\u0650\u0644\u0652"))
    }

    @Test fun foldIsLocaleFreeUnderTurkishDefault() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("sil", fold("S\u0130L"))
            assertEquals("isi", fold("ISI"))
            assertEquals("title", fold("TITLE"))
            assertEquals("i", fold("\u0131"))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test fun skeletonMapsCyrillicLookAlikesToAscii() {
        assertEquals("send", skeleton("S\u0435nd"))
        assertEquals("pay", skeleton("\u0440ay"))
    }

    @Test fun skeletonMapsDigitsOnlyInsideAWordWithALetter() {
        assertEquals("pay", skeleton("p4y"))
        assertEquals("404", skeleton("404"))
    }

    @Test fun collapseSpacedJoinsSpreadLetters() {
        assertEquals("send", collapseSpaced("s.e.n.d"))
        assertEquals("pay now", collapseSpaced("p a y now"))
    }

    @Test fun collapseSpacedLeavesTwoLetterRunsAlone() {
        assertEquals("U.S.", collapseSpaced("U.S."))
    }

    @Test fun collapseSpacedBacksOffWhenALetterFollows() {
        // "s e n d" is joined, but "s e n dx" ends in a longer word, so only the first run that fits is joined
        assertEquals("sen dx", collapseSpaced("s e n dx"))
    }

    @Test fun squeezeCjkRemovesSpacesBetweenCjkCharactersOnly() {
        assertEquals("\u53D1\u9001", squeezeCjk("\u53D1 \u9001"))
        assertEquals("send \u53D1", squeezeCjk("send \u53D1"))
    }

    @Test fun matchFormsAreDeduplicatedAndStartWithFold() {
        val forms = matchForms("Send")
        assertEquals(listOf("send"), forms)
        assertEquals("s\u0435nd".let { fold(it) }, matchForms("S\u0435nd").first())
    }

    @Test fun matchFormsIncludeTheCyrillicSpelling() {
        // Latin look-alikes inside a Cyrillic word are mapped back to Cyrillic
        assertTrue(matchForms("\u0423\u0434a\u043B\u0438\u0442\u044C").contains("\u0443\u0434\u0430\u043B\u0438\u0442\u044C"))
    }

    @Test fun mixedScriptFlagsLatinPlusCyrillicInOneWord() {
        assertTrue(mixedScript("p\u0430y"))
        assertFalse(mixedScript("pay \u043E\u043F\u043B\u0430\u0442\u0430"))
        assertFalse(mixedScript(""))
    }

    @Test fun showBidiNamesTheOverride() {
        assertEquals("a\u27E6RLO\u27E7b", showBidi("a\u202Eb"))
    }

    @Test fun showBidiShowsTheHiddenLetterOfATagCharacter() {
        assertEquals("\u27E6TAG x\u27E7", showBidi(String(Character.toChars(0xE0078))))
    }

    @Test fun showBidiKeepsAJoinerBetweenLetters() {
        assertEquals("\u0915\u094D\u200D\u0937", showBidi("\u0915\u094D\u200D\u0937"))
        assertEquals("a\u27E6ZWJ\u27E7 ", showBidi("a\u200D "))
    }

    @Test fun showBidiNamesBlankLookAlikesByCodePoint() {
        assertEquals("\u27E6U+3164\u27E7", showBidi("\u3164"))
        assertEquals("\u27E6U+0001\u27E7", showBidi("\u0001"))
    }

    @Test fun unicodeSetsAnswerFromTheExportedRanges() {
        assertTrue('a'.code in UnicodeSets.letter)
        assertFalse('1'.code in UnicodeSets.letter)
        assertTrue('1'.code in UnicodeSets.number)
        assertTrue(0x200B in UnicodeSets.format)
        assertTrue(0x00A0 in UnicodeSets.jsSpace)
        assertFalse(0x200B in UnicodeSets.jsSpace)
        assertTrue(0x0435 in UnicodeSets.cyrillic)
    }

    @Test fun codeSetBinarySearchHandlesEdges() {
        val s = CodeSet.of(5..7, 20..20, 100..200)
        assertFalse(4 in s)
        assertTrue(5 in s && 7 in s && 20 in s && 100 in s && 200 in s)
        assertFalse(8 in s || 19 in s || 21 in s || 201 in s)
        assertEquals(3, s.rangeCount)
    }

    @Test fun confusablesLoadsEveryPairOfTheExport() {
        assertEquals(49, Confusables.size)
        assertEquals("a", Confusables.ascii(0x0430))
        assertEquals(0x0435, Confusables.cyrillic("e"))
    }
}
