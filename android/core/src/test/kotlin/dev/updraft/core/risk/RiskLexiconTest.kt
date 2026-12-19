package dev.updraft.core.risk

import dev.updraft.core.data.SharedData
import dev.updraft.core.golden.Golden
import dev.updraft.core.text.fold
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RiskLexiconTest {
    private val lex = RiskLexicon.default

    @Test fun everyCategoryHasAllFourteenLanguages() {
        for (c in RiskCategory.entries) assertEquals(14, lex.words.getValue(c).size)
        assertEquals(setOf("ja", "zh"), lex.noSpace)
    }

    @Test fun everyNonEnglishWordIsItsOwnFold() {
        for ((c, perLang) in lex.words) for ((lang, lw) in perLang) {
            if (lang == "en") continue
            for (w in lw.words) assertEquals("$c.$lang: $w", w, fold(w))
        }
    }

    @Test fun onlyTheTwoEnglishCredentialFragmentsRemain() {
        val fragments = lex.words.flatMap { (c, per) -> per.flatMap { (l, lw) -> lw.fragments.map { "${c.id}.$l:$it" } } }
        assertEquals(
            listOf("credentials.en:sign(?:s|ing)?[\\s-]*in", "credentials.en:log(?:s|ging)?[\\s-]*in"),
            fragments,
        )
        assertEquals(2, FragmentMatchers.sources.size)
    }

    @Test fun anUnknownFragmentFailsTheLoad() {
        val risk = SharedData.text("risk-words.json").replace("sign(?:s|ing)?[\\\\s-]*in", "sign(?:s|ing)?[\\\\s-]*on")
        try {
            RiskLexicon.parse(risk, SharedData.text("back-words.json"))
            fail("an unregistered fragment must not load")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("not covered by a hand matcher"))
        }
    }

    @Test fun signInFragmentMatchesItsSpellings() {
        for (t in listOf("sign in", "Sign In", "signin", "sign-in", "signs in", "signing in", "sign   in", "sign - in", "please sign in now")) {
            assertEquals(t, RiskCategory.CREDENTIALS, lex.classify(t))
        }
    }

    @Test fun logInFragmentMatchesItsSpellings() {
        for (t in listOf("log in", "LOG IN", "log-in", "logs in", "logging in", "logging-in", "log\u00A0in", "Log In to your account")) {
            assertEquals(t, RiskCategory.CREDENTIALS, lex.classify(t))
        }
    }

    @Test fun fragmentsNeedAWordBoundaryOnBothSides() {
        for (t in listOf("design in", "resign in", "blog in", "catalog in", "signing", "sign ing", "login2", "sign inx", "signature")) {
            assertTrue(t, lex.classify(t) != RiskCategory.CREDENTIALS)
        }
        assertEquals(RiskCategory.CREDENTIALS, lex.classify("login"))
    }

    @Test fun fragmentEndTriesEveryWayTheRegexCouldBacktrack() {
        // "signing in": the "ing" suffix route succeeds; the no-suffix route ends at "signin" followed by "g" and fails
        assertEquals(RiskCategory.CREDENTIALS, lex.classify("signing in"))
        assertEquals(listOf(10, 6), FragmentMatchers.forSource("sign(?:s|ing)?[\\s-]*in").matchEnds("signing in", 0))
        assertEquals(listOf(6), FragmentMatchers.forSource("sign(?:s|ing)?[\\s-]*in").matchEnds("signin", 0))
    }

    @Test fun phrasesWithSpacesMatchAnyRunOfWhiteSpace() {
        assertEquals(RiskCategory.DELETE, lex.classify("factory   reset"))
        assertEquals(RiskCategory.DELETE, lex.classify("Empty the trash"))
    }

    @Test fun categoriesAreTestedInGateOrder() {
        assertEquals(RiskCategory.SEND, lex.classify("send payment"))
        assertEquals(RiskCategory.DELETE, lex.classify("delete password"))
    }

    @Test fun chineseAndJapaneseMatchInsideText() {
        assertEquals(RiskCategory.SEND, lex.classify("\u70B9\u51FB\u53D1\u9001\u6309\u94AE"))
        assertEquals(RiskCategory.PAY, lex.classify("\u8CFC\u5165\u3059\u308B"))
    }

    @Test fun otherLanguagesNeedBoundaries() {
        assertEquals(RiskCategory.DELETE, lex.classify("L\u00F6schen"))
        assertNull(lex.classify("Deleted items count"))
    }

    @Test fun spacedAndLookAlikeSpellingsAreCaught() {
        assertEquals(RiskCategory.SEND, lex.classify("s.e.n.d"))
        assertEquals(RiskCategory.SEND, lex.classify("S\u0435nd"))
        assertEquals(RiskCategory.PAY, lex.classify("p4y"))
    }

    @Test fun emptyAndNullAreNotRisky() {
        assertNull(lex.classify(null))
        assertNull(lex.classify(""))
        assertFalse(lex.isRisky("Settings"))
    }

    @Test fun noBackOutWordClassifiesAsRisky() {
        assertEquals(setOf("es", "pt", "fr", "de", "id", "tr", "hi", "ar", "ru", "zh", "ja", "bn", "ur"), lex.backWords.keys)
        for ((lang, words) in lex.backWords) for (w in words) {
            assertEquals("back.$lang: $w", w, fold(w))
            assertNull("$lang: $w", lex.classify(w))
        }
    }

    @Test fun classifyAgreesWithEveryRecordedSafetyCase() {
        var n = 0
        for (c in Golden.cases("safety")) {
            if (c.function != "classify") continue
            val text = (c.args[0] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
            val want = (c.result as? JsonPrimitive)?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
            assertEquals("${c.hash} $text", want, lex.classify(text)?.id)
            n++
        }
        assertTrue("expected the safety corpus to hold classify cases", n >= 500)
    }

    @Test fun classifyIsFastEnoughForTheGate() {
        val labels = listOf("Settings", "Send message", "Wi-Fi calling", "Delete account", "Sign in with Google", "Battery", "Search", "OK")
        repeat(200) { lex.classify(labels[it % labels.size]) } // warm up
        val t0 = System.nanoTime()
        repeat(2000) { lex.classify(labels[it % labels.size]) }
        val perCallMs = (System.nanoTime() - t0) / 2000 / 1e6
        assertTrue("classify took $perCallMs ms a call (budget: well under 2 ms on a build machine)", perCallMs < 2.0)
    }
}
