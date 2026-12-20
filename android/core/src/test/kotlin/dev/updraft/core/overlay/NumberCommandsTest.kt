package dev.updraft.core.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Show numbers", "hide numbers", "click N" and "confirm N" in the 14 languages of the grammar (spec 4.5, 6.4 rule 5). */
class NumberCommandsTest {
    private fun p(text: String, lang: String? = null) = NumberCommands.parse(text, lang?.let { listOf(it) })

    private data class Case(val lang: String, val show: String, val hide: String, val click: String, val confirm: String)

    private val cases = listOf(
        Case("en", "show numbers", "hide numbers", "click 2", "confirm 47"),
        Case("es", "muestra los números", "oculta los números", "haz clic 2", "confirma 47"),
        Case("pt", "mostrar números", "ocultar números", "clique 2", "confirmar 47"),
        Case("fr", "affiche les numéros", "masque les numéros", "clique 2", "confirme 47"),
        Case("de", "zeige Nummern", "Nummern ausblenden", "klicke 2", "bestätige 47"),
        Case("tr", "numaraları göster", "numaraları gizle", "tıkla 2", "onayla 47"),
        Case("id", "tampilkan nomor", "sembunyikan nomor", "klik 2", "konfirmasi 47"),
        Case("ru", "покажи номера", "скрой номера", "нажми 2", "подтверди 47"),
        Case("ar", "اظهر الارقام", "اخف الارقام", "اضغط 2", "اكد 47"),
        Case("hi", "नंबर दिखाओ", "नंबर छुपाओ", "क्लिक करो 2", "कन्फर्म करो 47"),
        Case("bn", "নম্বর দেখাও", "নম্বর লুকাও", "ক্লিক করো 2", "কনফার্ম করো 47"),
        Case("ur", "نمبر دکھاؤ", "نمبر چھپاؤ", "کلک کریں 2", "تصدیق کریں 47"),
        Case("ja", "番号を表示", "番号を非表示", "タップ2", "確認47"),
        Case("zh", "显示编号", "隐藏编号", "点击2", "确认47"),
    )

    @Test fun everyShippedLanguageHasAVocabulary() = assertEquals(setOf("en", "es", "pt", "fr", "de", "tr", "id", "ru", "ar", "hi", "bn", "ur", "ja", "zh"), NumberCommands.languages)

    @Test fun showNumbersInEveryLanguage() { for (c in cases) assertEquals(c.lang, NumberCommand.ShowNumbers, p(c.show, c.lang)) }

    @Test fun hideNumbersInEveryLanguage() { for (c in cases) assertEquals(c.lang, NumberCommand.HideNumbers, p(c.hide, c.lang)) }

    @Test fun clickNInEveryLanguage() { for (c in cases) assertEquals(c.lang, NumberCommand.Click(2), p(c.click, c.lang)) }

    @Test fun confirmNInEveryLanguage() { for (c in cases) assertEquals(c.lang, NumberCommand.Confirm(47), p(c.confirm, c.lang)) }

    @Test fun englishWorksWhateverTheSpeechLanguageIs() = assertEquals(NumberCommand.Click(5), p("click 5", "ja"))

    @Test fun aFillerWordBetweenTheVerbAndTheNumberIsFine() {
        assertEquals(NumberCommand.Click(12), p("click on 12"))
        assertEquals(NumberCommand.Click(3), p("tap number 3"))
        assertEquals(NumberCommand.Click(8), p("Click on number 8, please."))
        assertEquals(NumberCommand.ShowNumbers, p("show the numbers"))
    }

    @Test fun theNumberMayComeFirstInALanguageThatPutsTheVerbLast() {
        assertEquals(NumberCommand.Click(2), p("2 पर क्लिक करो", "hi"))
        assertEquals(NumberCommand.Click(2), p("2番をタップ", "ja"))
        assertEquals(NumberCommand.Click(7), p("点击7号", "zh"))
    }

    @Test fun digitsOfOtherScriptsAreUnderstood() {
        assertEquals(NumberCommand.Click(24), p("اضغط ٢٤", "ar"))
        assertEquals(NumberCommand.Confirm(47), p("कन्फर्म करो ४७", "hi"))
        assertEquals(NumberCommand.Click(35), p("クリック３５", "ja"))
    }

    @Test fun spelledOutEnglishNumbersToTenAreUnderstood() {
        assertEquals(NumberCommand.Click(4), p("click four"))
        assertEquals(NumberCommand.Confirm(10), p("confirm ten"))
    }

    @Test fun caseAccentsAndPunctuationDoNotMatter() {
        assertEquals(NumberCommand.Click(2), p("CLICK 2!"))
        assertEquals(NumberCommand.Click(2), p("Clique, 2.", "fr"))
        assertEquals(NumberCommand.Confirm(47), p("BESTÄTIGE 47", "de"))
    }

    @Test fun moreThanThreeDigitsAndZeroAreNotNumbers() {
        assertNull(p("click 1234"))
        assertNull(p("click 0"))
        assertNull(p("confirm 000"))
    }

    @Test fun anythingElseInTheUtteranceMakesItNotACommand() {
        for (s in listOf("click 2 and send it", "please click the 2nd one", "click", "2", "click 2 3", "show numbers now please for me", "tell me about number 2", "hide", "", "   ")) {
            assertNull(s, p(s))
        }
    }

    @Test fun aSentenceThatMerelyContainsTheWordsIsNotACommand() {
        assertNull(p("I would click 2 if I were you"))
        assertNull(p("the confirm 47 button is red"))
    }

    @Test fun veryLongTextIsNotParsed() = assertNull(p("click ".repeat(40) + "2"))

    @Test fun otherLanguagesWordsAreNotTriedUnlessAsked() {
        assertNull(p("clique 2"))
        assertEquals(NumberCommand.Click(2), p("clique 2", "fr"))
        assertEquals(NumberCommand.Click(2), p("clique 2", "pt"))
    }

    @Test fun theTurkishDottedAndDotlessIAreHandled() {
        assertEquals(NumberCommand.Click(3), p("TIKLA 3", "tr"))
        assertEquals(NumberCommand.Click(3), p("tıkla 3", "tr"))
    }

    @Test fun aCommandThatIsOnlyANumberOrOnlyAVerbIsNotOne() {
        assertNull(p("47"))
        assertNull(p("confirm"))
        assertTrue(p("click 1") is NumberCommand.Click)
    }
}
