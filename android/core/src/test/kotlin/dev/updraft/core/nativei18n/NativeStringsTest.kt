package dev.updraft.core.nativei18n

import dev.updraft.core.data.SharedData
import dev.updraft.core.i18n.Catalogs
import dev.updraft.core.i18n.Entry
import dev.updraft.core.i18n.I18n
import dev.updraft.core.i18n.NativeStrings
import dev.updraft.core.policy.SensitiveRules
import dev.updraft.core.settings.Settings
import dev.updraft.core.settings.SettingsSanitizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The strings that exist only in the native apps (shared/data/native-locales) and the settings fields A6 added. */
class NativeStringsTest {
    private val nativeEn = Json.parseToJsonElement(SharedData.text("native-locales/en.json")).jsonObject

    @Test fun nativeEnglishIsCompleteAndValidatedAgainstItself() {
        val parsed = Catalogs.parse(nativeEn)
        assertEquals(nativeEn.size, parsed.size)
        assertTrue(parsed.size > 100)
        for ((k, v) in parsed) assertTrue("$k must be in the n. namespace", k.startsWith("n."))
        for ((k, v) in parsed) if (v is Entry.Text) assertTrue("$k is empty", v.value.isNotEmpty())
    }

    @Test fun nativeKeysNeverShadowASharedKey() {
        for (k in nativeEn.keys) assertFalse("$k exists in the shared catalog", I18n.englishCatalog.containsKey(k))
    }

    @Test fun theEnglishCatalogOfTheAppHoldsBothSets() {
        val i = NativeStrings.create()
        assertEquals("Agree and continue", i.t("n.disclosure.agree"))
        assertEquals("Settings", i.t("settings.title"))
        assertEquals("1 app allowed", i.t("n.home.apps", mapOf("count" to 1)))
        assertEquals("3 apps allowed", i.t("n.home.apps", mapOf("count" to 3)))
    }

    @Test fun anotherLanguageKeepsNativeKeysInEnglishAndUsesTheSharedTranslation() {
        val i = NativeStrings.create()
        assertEquals("ar", i.setLocale("ar"))
        assertTrue(i.isRtl)
        assertNotEquals("Settings", i.t("settings.title"))
        assertEquals("Agree and continue", i.t("n.disclosure.agree"))
    }

    @Test fun everyShippedLanguageResolvesEveryNativeKey() {
        for (tag in Catalogs.SUPPORTED) {
            val i = NativeStrings.create()
            assertEquals(tag, i.setLocale(tag))
            for (k in nativeEn.keys) assertNotEquals("$tag/$k", k, i.t(k, mapOf("count" to 2)))
        }
    }

    @Test fun rightToLeftIsArabicAndUrduOnly() {
        val rtl = Catalogs.SUPPORTED.filter { tag -> NativeStrings.create().also { it.setLocale(tag) }.isRtl }
        assertEquals(listOf("ar", "ur"), rtl)
    }

    @Test fun placeholdersOfNativeKeysAreFilledAndNothingElseIsLeftOpen() {
        val i = NativeStrings.create()
        assertEquals("Model: OpenAI", i.t("n.home.provider", mapOf("provider" to "OpenAI")))
        assertTrue(i.t("n.egress.remote", mapOf("host" to "api.example.com")).contains("api.example.com"))
        for ((k, v) in Catalogs.parse(nativeEn)) {
            val text = if (v is Entry.Text) v.value else (v as Entry.Plural).forms.getValue("other")
            val open = Regex("""\{[A-Za-z0-9_]+\}""").findAll(text).map { it.value }.toList()
            // every placeholder is a known name
            assertTrue("$k: $open", open.all { it in setOf("{provider}", "{mode}", "{count}", "{name}", "{host}", "{model}", "{number}", "{what}", "{minutes}", "{duration}", "{phrase}", "{seconds}", "{label}", "{license}", "{mb}", "{done}", "{total}", "{passed}") })
        }
    }

    @Test fun reviewedFollowsTheCatalogMetaAndEnglishIsAlwaysReviewed() {
        assertTrue(NativeStrings.reviewed("en"))
        for (tag in Catalogs.SUPPORTED - "en") {
            val meta = I18n.loadShipped(tag)!!["_meta"]!!.jsonObject["reviewed"].toString() == "true"
            assertEquals(tag, meta, NativeStrings.reviewed(tag))
        }
    }

    @Test fun anUnknownNativeLocaleFileFallsBackToTheSharedCatalog() {
        val loaded = NativeStrings.load("fr")!!
        assertTrue(loaded.containsKey("settings.title"))
    }

    // ---------- the sensitive-packages data ----------

    @Test fun sensitivePackagesFileHasTheThreeSectionsAndLowercaseNames() {
        val root = Json.parseToJsonElement(SharedData.text("sensitive-packages.json")).jsonObject
        for (sec in listOf("protected", "sensitive", "recommended")) assertTrue(sec, root.containsKey(sec))
        val r = SensitiveRules.load()
        assertTrue(r.isProtected("com.android.vpndialogs"))
        assertTrue(r.isProtected("COM.ANDROID.PACKAGEINSTALLER"))
        assertTrue(r.isSensitive("com.android.settings"))
        assertFalse(r.isSensitive("com.example.music"))
        assertTrue(r.matchesRecommendedName("com.google.android.deskclock"))
    }

    // ---------- settings fields added in A6 ----------

    @Test fun requireUnlockAndTheDisclosureVersionSurviveARoundTripAndGarbageIsDropped() {
        val s = Settings(requireUnlock = true, disclosureVersion = 3)
        val back = SettingsSanitizer.load(SettingsSanitizer.encode(s)!!).settings
        assertTrue(back.requireUnlock)
        assertEquals(3, back.disclosureVersion)
        val junk = buildJsonObject { put("requireUnlock", "yes"); put("disclosureVersion", -4); put("schema", 1) }
        val d = SettingsSanitizer.sanitize(junk)
        assertFalse(d.requireUnlock)
        assertEquals(0, d.disclosureVersion)
        assertEquals(0, SettingsSanitizer.sanitize(buildJsonObject { put("disclosureVersion", JsonPrimitive(2.5)) }).disclosureVersion)
    }
}
