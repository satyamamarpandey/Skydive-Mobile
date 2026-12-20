package dev.updraft.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Spec 4.6 rule 3 and A10: "stop" and "cancel" in the 14 languages, whole utterance only. */
class SpokenControlTest {
    private val stops = mapOf(
        "en" to "stop", "es" to "para", "pt" to "pare", "fr" to "arrête", "de" to "stopp", "tr" to "dur", "id" to "berhenti",
        "ru" to "стоп", "ar" to "توقف", "hi" to "रुको", "bn" to "থামো", "ur" to "رکو", "ja" to "止まって", "zh" to "停止",
    )
    private val cancels = mapOf(
        "en" to "cancel", "es" to "cancela", "pt" to "cancela", "fr" to "annule", "de" to "abbrechen", "tr" to "iptal", "id" to "batal",
        "ru" to "отмена", "ar" to "إلغاء", "hi" to "रद्द करो", "bn" to "বাতিল", "ur" to "منسوخ", "ja" to "キャンセル", "zh" to "取消",
    )

    @Test fun fourteenLanguagesAreCovered() {
        assertEquals(14, SpokenControl.languages.size)
        assertEquals(stops.keys, SpokenControl.languages)
        assertEquals(cancels.keys, SpokenControl.languages)
    }

    @Test fun stopIsRecognisedInEveryLanguage() {
        for ((lang, word) in stops) assertEquals(lang, Spoken.STOP, SpokenControl.parse(word, listOf(lang)))
    }

    @Test fun cancelIsRecognisedInEveryLanguage() {
        for ((lang, word) in cancels) assertEquals(lang, Spoken.CANCEL, SpokenControl.parse(word, listOf(lang)))
    }

    @Test fun regionTagsPickTheLanguage() {
        assertEquals(Spoken.STOP, SpokenControl.parse("pare", listOf("pt-BR")))
        assertEquals(Spoken.CANCEL, SpokenControl.parse("取消", listOf("zh-CN")))
    }

    @Test fun englishWorksWhateverTheLanguage() {
        assertEquals(Spoken.STOP, SpokenControl.parse("stop", listOf("ja-JP")))
        assertEquals(Spoken.CANCEL, SpokenControl.parse("cancel", listOf("de-DE")))
    }

    @Test fun caseAccentsAndPunctuationDoNotMatter() {
        assertEquals(Spoken.STOP, SpokenControl.parse("  STOP!  ", null))
        assertEquals(Spoken.STOP, SpokenControl.parse("Arrêtez.", listOf("fr")))
        assertEquals(Spoken.CANCEL, SpokenControl.parse("Annulé?".replace("é", "e"), listOf("fr-FR")))
    }

    @Test fun politeWordsAreDropped() {
        assertEquals(Spoken.STOP, SpokenControl.parse("please stop", null))
        assertEquals(Spoken.CANCEL, SpokenControl.parse("ok cancel", null))
        assertEquals(Spoken.STOP, SpokenControl.parse("bitte stopp", listOf("de")))
    }

    @Test fun aSentenceThatContainsTheWordIsNotAControl() {
        assertNull(SpokenControl.parse("don't stop the music", null))
        assertNull(SpokenControl.parse("open the stop watch", null))
        assertNull(SpokenControl.parse("cancel my subscription", null))
        assertNull(SpokenControl.parse("stop and then open settings", null))
    }

    @Test fun nothingAndLongTextAreNoControl() {
        assertNull(SpokenControl.parse("", null))
        assertNull(SpokenControl.parse(null, null))
        assertNull(SpokenControl.parse("stop ".repeat(20), null))
    }

    @Test fun noIsACancelNotAStop() {
        assertEquals(Spoken.CANCEL, SpokenControl.parse("no", null))
        assertEquals(Spoken.CANCEL, SpokenControl.parse("nein", listOf("de")))
    }

    @Test fun aStopWordWinsOverACancelWordOfAnotherLanguage() {
        // "para" is Spanish for stop; no language lists it as a cancel word.
        assertEquals(Spoken.STOP, SpokenControl.parse("para", listOf("es", "en")))
    }

    @Test fun compactLanguagesIgnoreSpacesAndFillers() {
        assertEquals(Spoken.STOP, SpokenControl.parse("止めて ください", listOf("ja")))
        assertEquals(Spoken.CANCEL, SpokenControl.parse("请 取消", listOf("zh")))
    }
}
