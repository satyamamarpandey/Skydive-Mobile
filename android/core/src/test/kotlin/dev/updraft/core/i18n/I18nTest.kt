package dev.updraft.core.i18n

import dev.updraft.core.data.SharedData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class I18nTest {
    private val en = I18n.englishCatalog

    private fun shipped(tag: String): JsonObject = Json.parseToJsonElement(SharedData.text("locales/$tag.json")).jsonObject

    @Test fun englishIsLoadedFromTheBuildAndKnowsTheKeysOfThePwa() {
        assertTrue(en.size > 600)
        assertEquals(Entry.Text("Tap {role} \"{name}\""), en["desc.tap.el"])
        assertTrue(en["ui.steps.count"] is Entry.Plural)
    }

    @Test fun everyShippedCatalogPassesTheValidatorWithNothingDropped() {
        for (tag in Catalogs.SUPPORTED) {
            val v = Catalogs.validate(shipped(tag), en)
            assertEquals("$tag dropped ${v.dropped.take(5)}", emptyList<String>(), v.dropped)
            assertEquals(tag, en.size, v.catalog.size)
        }
    }

    @Test fun theSupportedListHasAFileForEveryTag() {
        for (tag in Catalogs.SUPPORTED) assertNotEquals(tag, 0, shipped(tag).size)
        assertEquals(14, Catalogs.SUPPORTED.size)
    }

    @Test fun tFillsPlaceholdersAndKeepsUnknownOnes() {
        val i = I18n()
        assertEquals("Tap button \"Save\"", i.t("desc.tap.el", mapOf("role" to "button", "name" to "Save")))
        assertEquals("Tap {role} \"Save\"", i.t("desc.tap.el", mapOf("name" to "Save")))
        assertEquals("Tap at 3, 4.5", i.t("desc.tap.xy", mapOf("x" to 3.0, "y" to 4.5)))
        assertEquals("Tap at undefined, 1", i.t("desc.tap.xy", mapOf("x" to null, "y" to 1)))
    }

    @Test fun anUnknownKeyIsReturnedAsItself() {
        val i = I18n()
        assertEquals("no.such.key", i.t("no.such.key"))
        assertFalse(i.has("no.such.key"))
        assertTrue(i.has("ui.skip"))
    }

    @Test fun anotherLanguageIsMergedOverEnglishAndEveryKeyStillResolves() {
        val i = I18n()
        assertEquals("es", i.setLocale("es"))
        assertNotEquals("Skip to the ask box", i.t("ui.skip"))
        for (key in en.keys) assertNotEquals("$key does not resolve", key, i.t(key))
    }

    @Test fun anUnsupportedTagFallsBackToEnglish() {
        val i = I18n()
        i.setLocale("es")
        assertEquals("en", i.setLocale("xx"))
        assertEquals("Skip to the ask box", i.t("ui.skip"))
    }

    @Test fun aLoaderThatFailsLeavesEnglish() {
        val i = I18n(loader = { throw IllegalStateException("no file") })
        assertEquals("en", i.setLocale("de"))
        assertEquals("Skip to the ask box", i.t("ui.skip"))
        val none = I18n(loader = { null })
        assertEquals("en", none.setLocale("de"))
    }

    @Test fun aCatalogWithABadStringKeepsTheEnglishOneForThatKey() {
        val bad = buildJsonObject { put("ui.skip", "Salta\u0000"); put("ui.install", "Instalar"); put("zzz", "unknown") }
        val i = I18n(loader = { bad })
        i.setLocale("es")
        assertEquals("Skip to the ask box", i.t("ui.skip"))
        assertEquals("Instalar", i.t("ui.install"))
        assertEquals("zzz", i.t("zzz"))
    }

    @Test fun rightToLeftLanguagesAreMarked() {
        val i = I18n()
        for (tag in listOf("ar", "ur")) {
            i.setLocale(tag)
            assertTrue(tag, i.isRtl)
        }
        i.setLocale("ja")
        assertFalse(i.isRtl)
        assertTrue(Catalogs.isRtl("ar-SA"))
        assertTrue(Catalogs.isRtl("he"))
        assertFalse("the PWA compares the tag as written", Catalogs.isRtl("AR"))
    }

    @Test fun reviewedIsReadFromTheMeta() {
        val i = I18n(loader = { buildJsonObject { put("_meta", buildJsonObject { put("reviewed", true) }) } })
        i.setLocale("fr")
        assertTrue(i.reviewed)
        val j = I18n()
        j.setLocale("fr")
        assertFalse(j.reviewed)
    }

    // ---------- plural ----------

    private fun select(tag: String, vararg n: Int): List<String> = n.map { Plural.select(tag, it.toDouble()) }

    @Test fun pluralEnglishGermanTurkish() {
        for (tag in listOf("en", "de", "tr")) assertEquals(tag, listOf("other", "one", "other"), select(tag, 0, 1, 2))
    }

    @Test fun pluralFrenchAndPortugueseCountZeroAsOne() {
        assertEquals(listOf("one", "one", "other"), select("fr", 0, 1, 2))
        assertEquals(listOf("one", "one", "other"), select("pt-BR", 0, 1, 2))
        assertEquals("many", Plural.select("fr", 1_000_000.0))
        assertEquals("many", Plural.select("es", 2_000_000.0))
    }

    @Test fun pluralHindiAndBengaliCountZeroAsOne() {
        assertEquals(listOf("one", "one", "other"), select("hi", 0, 1, 2))
        assertEquals(listOf("one", "one", "other"), select("bn", 0, 1, 2))
    }

    @Test fun pluralRussian() {
        assertEquals(
            listOf("many", "one", "few", "few", "few", "many", "many", "many", "many", "one", "few", "many"),
            select("ru", 0, 1, 2, 3, 4, 5, 11, 12, 20, 21, 22, 25),
        )
    }

    @Test fun pluralArabic() {
        assertEquals(listOf("zero", "one", "two", "few", "few", "many", "many", "other", "other"), select("ar", 0, 1, 2, 3, 10, 11, 99, 100, 102))
    }

    @Test fun pluralChineseJapaneseIndonesianHaveOnlyOther() {
        for (tag in listOf("zh-Hans", "ja", "id")) assertEquals(tag, listOf("other", "other"), select(tag, 1, 2))
    }

    @Test fun aFractionIsNeverOneInEnglishAndNotANumberIsOther() {
        assertEquals("other", Plural.select("en", 1.5))
        assertEquals("other", Plural.select("en", Double.NaN))
        assertEquals("other", Plural.select("ar", Double.POSITIVE_INFINITY))
    }

    @Test fun tPicksThePluralFormOfTheCurrentLanguage() {
        val i = I18n()
        val one = i.t("ui.steps.count", mapOf("count" to 1))
        val many = i.t("ui.steps.count", mapOf("count" to 3))
        assertNotEquals(one, many)
        assertTrue(one.contains("1"))
        assertTrue(many.contains("3"))
        i.setLocale("ru")
        assertTrue(i.t("ui.steps.count", mapOf("count" to 5)).contains("5"))
        i.setLocale("ja")
        assertEquals(i.t("ui.steps.count", mapOf("count" to 1)).replace("1", "2"), i.t("ui.steps.count", mapOf("count" to 2)))
    }

    @Test fun aMissingCountCountsAsZero() {
        val i = I18n()
        assertEquals(i.t("ui.steps.count", mapOf("count" to 0)), i.t("ui.steps.count", emptyMap()).replace("{count}", "0"))
    }

    // ---------- isolation of text from the screen ----------

    @Test fun tPartsHandsBackIsolatedValuesSoThePageCanWrapThem() {
        val i = I18n()
        val parts = i.tParts("desc.tap.el", mapOf("role" to "button", "name" to Iso("Save\u202e")))
        assertEquals(listOf(TextPart.Plain("Tap button \""), TextPart.Isolated("Save\u202e"), TextPart.Plain("\"")), parts)
        assertEquals("Tap button \"Save\u202e\"", i.t("desc.tap.el", mapOf("role" to "button", "name" to Iso("Save\u202e"))))
        assertEquals(listOf<TextPart>(TextPart.Plain("nope")), i.tParts("nope"))
    }

    // ---------- validateCatalog ----------

    private val ref = Catalogs.parse(
        buildJsonObject {
            put("a.b", "Hello {name}")
            put("a.c", "Plain")
            put("a.n", buildJsonObject { put("one", "{count} file"); put("other", "{count} files") })
        },
    )

    private fun validate(vararg pairs: Pair<String, kotlinx.serialization.json.JsonElement>): Validated =
        Catalogs.validate(buildJsonObject { for ((k, v) in pairs) put(k, v) }, ref)

    @Test fun validateKeepsAGoodTranslationAndDropsEveryKindOfBadOne() {
        val v = validate(
            "a.b" to JsonPrimitive("Hola {name}"),
            "a.c" to JsonPrimitive("x\u0001y"),
            "a.n" to buildJsonObject { put("one", "{count} archivo"); put("other", "{count} archivos") },
            "extra" to JsonPrimitive("not in English"),
        )
        assertEquals(setOf("a.b", "a.n"), v.catalog.keys)
        assertEquals(listOf("a.c", "extra"), v.dropped)
    }

    @Test fun validateRequiresTheSamePlaceholders() {
        assertEquals(listOf("a.b"), validate("a.b" to JsonPrimitive("Hola {other}")).dropped)
        assertEquals(listOf("a.b"), validate("a.b" to JsonPrimitive("Hola")).dropped)
        assertEquals("a placeholder used twice is a different set", listOf("a.b"), validate("a.b" to JsonPrimitive("{name}, hola {name}")).dropped)
    }

    @Test fun validateRequiresThePluralShape() {
        assertEquals(listOf("a.n"), validate("a.n" to JsonPrimitive("{count} files")).dropped)
        assertEquals(listOf("a.n"), validate("a.n" to buildJsonObject { put("one", "{count} file") }).dropped)
        assertEquals(listOf("a.n"), validate("a.n" to buildJsonObject { put("other", "{n} files") }).dropped)
        assertEquals(listOf("a.n"), validate("a.n" to buildJsonObject { put("other", "{count} x"); put("lots", "{count} y") }).dropped)
        assertEquals(listOf("a.c"), validate("a.c" to buildJsonObject { put("other", "x") }).dropped)
    }

    @Test fun validateRejectsLongHiddenAndDirectionalText() {
        assertEquals(listOf("a.c"), validate("a.c" to JsonPrimitive("x".repeat(601))).dropped)
        assertEquals(listOf("a.c"), validate("a.c" to JsonPrimitive("")).dropped)
        assertEquals(listOf("a.c"), validate("a.c" to JsonPrimitive("a\u202eb")).dropped)
        assertEquals(listOf("a.c"), validate("a.c" to JsonPrimitive("a\u200bb")).dropped)
        assertEquals(listOf("a.c"), validate("a.c" to JsonPrimitive("a\u2066b")).dropped)
        assertEquals("a direction mark is ordinary in right-to-left text", emptyList<String>(), validate("a.c" to JsonPrimitive("a\u200fb")).dropped)
        assertEquals(emptyList<String>(), validate("a.c" to JsonPrimitive("x".repeat(600))).dropped)
    }

    @Test fun validateIgnoresMetaAndRejectsNonObjects() {
        assertEquals(emptyList<String>(), validate("_meta" to buildJsonObject { put("reviewed", true) }).dropped)
        for (raw in listOf(JsonPrimitive("x"), JsonArray(emptyList()), kotlinx.serialization.json.JsonNull)) {
            val v = Catalogs.validate(raw, ref)
            assertEquals(listOf("(not an object)"), v.dropped)
            assertTrue(v.catalog.isEmpty())
        }
    }

    @Test fun placeholdersAreFoundOnlyWhenWellFormed() {
        assertEquals("count,name", Catalogs.placeholders("{name} {count}"))
        assertEquals("", Catalogs.placeholders("{} { x} {x-y} {x"))
        assertEquals("a_1", Catalogs.placeholders("{a_1}"))
    }

    // ---------- pickLocale ----------

    @Test fun pickLocaleUsesTheSettingFirstThenTheDeviceLanguages() {
        assertEquals("es", Catalogs.pickLocale("es", listOf("en-US")))
        assertEquals("pt-BR", Catalogs.pickLocale(null, listOf("pt-BR")))
        assertEquals("pt-BR", Catalogs.pickLocale(null, listOf("pt-PT")))
        assertEquals("zh-Hans", Catalogs.pickLocale("", listOf("zh-CN")))
        assertEquals("ja", Catalogs.pickLocale("xx", listOf("ja-JP", "en")))
        assertEquals("en", Catalogs.pickLocale(null, listOf("fil", "sw")))
        assertEquals("en", Catalogs.pickLocale(null))
        assertEquals("de", Catalogs.pickLocale("EN", listOf("DE-at")))
    }
}
