package dev.updraft.core.settings

import dev.updraft.core.gate.Mode
import dev.updraft.core.provider.AzureHost
import dev.updraft.core.provider.ProviderId
import java.util.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTest {
    private fun obj(s: String): JsonElement = Json.parseToJsonElement(s)

    @Test fun defaultsAreTheSafeOnes() {
        val s = Settings()
        assertEquals(ProviderId.DEMO, s.provider)
        assertEquals(Mode.DRY_RUN, s.mode)
        assertEquals(AskLevel.WHEN_IT_MATTERS, s.askLevel)
        assertTrue(s.screenToModel)
        assertFalse(s.networkRecognizer || s.lanSendKey || s.rememberKeys)
        assertTrue(s.hasConsent())
    }

    @Test fun aSavedFileReadsBackIdentically() {
        val s = Settings(
            provider = ProviderId.AZURE, models = mapOf("azure" to "gpt-deploy"), azure = AzureSettings("my-res", AzureHost.SERVICES), mode = Mode.GUIDE,
            askLevel = AskLevel.EVERY_ACTION, uiLocale = "es", speechLang = "es-MX", theme = "dark", speechRate = 1.3, stableMs = 400, speakReplies = true,
            consented = mapOf("azure" to "my-res.services.ai.azure.com"),
        )
        val text = SettingsSanitizer.encode(s)!!
        assertEquals(s, SettingsSanitizer.load(text).settings)
    }

    @Test fun anUnreadableFileIsTheDefaultsAndANewerOneIsLeftAlone() {
        assertEquals(Settings(), SettingsSanitizer.load("{not json").settings)
        assertEquals(Settings(), SettingsSanitizer.load(null).settings)
        val newer = SettingsSanitizer.load("""{"schema": 2, "provider": "openai"}""")
        assertTrue(newer.newer)
        assertEquals(Settings(), newer.settings)
        assertNull("never overwrite what a newer app wrote", SettingsSanitizer.encode(Settings(), """{"schema": 2}"""))
        assertNotNull(SettingsSanitizer.encode(Settings(), """{"schema": 1}"""))
    }

    @Test fun noKeyIsEverReadOrWritten() {
        val raw = """{"schema":1,"provider":"openai","keys":{"openai":"sk-SECRETSECRET1234"},"keysEnc":{"v":1,"iv":"AAAA","ct":"BBBB"},"apiKey":"sk-SECRETSECRET1234"}"""
        val s = SettingsSanitizer.sanitize(obj(raw))
        assertFalse(SettingsSanitizer.encode(s)!!.contains("SECRETSECRET"))
        assertFalse(s.toString().contains("SECRETSECRET"))
    }

    @Test fun anUnknownProviderIsTheDemoAndOnlyKnownStringModelsSurvive() {
        assertEquals(ProviderId.DEMO, SettingsSanitizer.sanitize(obj("""{"provider":"evil"}""")).provider)
        val s = SettingsSanitizer.sanitize(obj("""{"models":{"openai":"gpt-6-luna","evil":"x","anthropic":5,"gemini":"bad model name!"}}"""))
        assertEquals(mapOf("openai" to "gpt-6-luna"), s.models)
    }

    @Test fun aTypedAddressIsKeptOnlyInTheShapeItsProviderAllows() {
        val s = SettingsSanitizer.sanitize(
            obj("""{"baseUrls":{"custom-https":"http://x.test/v1","lan":"http://example.com:1234/v1","openai":"https://evil.test"}}"""),
        )
        assertTrue(s.baseUrls.isEmpty())
        val ok = SettingsSanitizer.sanitize(obj("""{"baseUrls":{"custom-https":"https://llm.example.org/v1/","lan":"http://192.168.1.20:1234/v1"}}"""))
        assertEquals("https://llm.example.org/v1", ok.baseUrls["custom-https"])
        assertEquals("http://192.168.1.20:1234/v1", ok.baseUrls["lan"])
    }

    @Test fun consentIsBoundToTheHostItWasGivenFor() {
        val json = """{"provider":"custom-https","baseUrls":{"custom-https":"https://llm.example.org/v1"},"consented":{"custom-https":"llm.example.org"}}"""
        val s = SettingsSanitizer.sanitize(obj(json))
        assertTrue(s.hasConsent())
        // the same consent with another host in the address is no consent
        val moved = SettingsSanitizer.sanitize(obj(json.replace("llm.example.org/v1\"}", "other.example.org/v1\"}")))
        assertEquals("other.example.org", moved.consentHost())
        assertFalse(moved.hasConsent())
        assertTrue(moved.consented.isEmpty())
    }

    @Test fun consentForAFixedProviderIsItsFixedHostAndNothingElse() {
        assertTrue(SettingsSanitizer.sanitize(obj("""{"provider":"openai","consented":{"openai":"api.openai.com"}}""")).hasConsent())
        val wrong = SettingsSanitizer.sanitize(obj("""{"provider":"openai","consented":{"openai":"evil.test"}}"""))
        assertFalse(wrong.hasConsent())
        assertTrue(wrong.consented.isEmpty())
        assertFalse("the old PWA boolean is not a host", SettingsSanitizer.sanitize(obj("""{"provider":"openai","consented":{"openai":true}}""")).hasConsent())
    }

    @Test fun anAzureResourceIsValidatedAndChangingItDropsConsent() {
        val s = SettingsSanitizer.sanitize(obj("""{"provider":"azure","azure":{"resource":"my-res","host":"openai"},"consented":{"azure":"my-res.openai.azure.com"}}"""))
        assertTrue(s.hasConsent())
        val bad = SettingsSanitizer.sanitize(obj("""{"provider":"azure","azure":{"resource":"Bad_Name.evil.com"},"consented":{"azure":"bad_name.evil.com"}}"""))
        assertEquals("", bad.azure.resource)
        assertFalse(bad.hasConsent())
    }

    @Test fun theAskLevelFailsClosedOnGarbageAndHandsFreeIsNotAStoredSetting() {
        assertEquals(AskLevel.WHEN_IT_MATTERS, SettingsSanitizer.sanitize(obj("{}")).askLevel)
        for (v in listOf("\"handsfree\"", "\"never\"", "5", "null", "{}")) {
            assertEquals(v, AskLevel.EVERY_ACTION, SettingsSanitizer.sanitize(obj("""{"askLevel":$v}""")).askLevel)
        }
        assertEquals(AskLevel.WHEN_IT_MATTERS, SettingsSanitizer.sanitize(obj("""{"askLevel":"matters"}""")).askLevel)
    }

    @Test fun thePlayFlavorCannotStoreDrive() {
        assertEquals(Mode.DRIVE, SettingsSanitizer.sanitize(obj("""{"mode":"drive"}""")).mode)
        assertEquals(Mode.DRY_RUN, SettingsSanitizer.sanitize(obj("""{"mode":"drive"}"""), allowDrive = false).mode)
        assertEquals(Mode.DRY_RUN, SettingsSanitizer.sanitize(obj("""{"mode":"banana"}""")).mode)
    }

    @Test fun numbersAreClampedAndTagsComeFromTheFixedLists() {
        val s = SettingsSanitizer.sanitize(obj("""{"speechRate":9,"stableMs":1,"speechLang":"xx","uiLocale":"klingon","theme":"neon"}"""))
        assertEquals(2.0, s.speechRate, 0.0)
        assertEquals(250, s.stableMs)
        assertEquals("", s.speechLang)
        assertEquals("", s.uiLocale)
        assertEquals("auto", s.theme)
        assertEquals(1.3, SettingsSanitizer.sanitize(obj("""{"speechRate":1.26}""")).speechRate, 0.0)
    }

    @Test fun switchesMustBeExactlyTrueToBeOn() {
        val s = SettingsSanitizer.sanitize(obj("""{"networkRecognizer":"true","lanSendKey":1,"rememberKeys":"yes","speakReplies":true,"screenToModel":false}"""))
        assertFalse(s.networkRecognizer || s.lanSendKey || s.rememberKeys)
        assertTrue(s.speakReplies)
        assertFalse(s.screenToModel)
    }

    @Test fun fiveHundredRandomBlobsSanitiseWithoutThrowingAndSanitiseTheSameWayTwice() {
        val rnd = Random(5)
        val keys = listOf("provider", "models", "baseUrls", "azure", "consented", "mode", "askLevel", "uiLocale", "speechLang", "theme", "speechRate", "stableMs", "notices", "schema", "keys")
        val values = listOf<JsonElement>(
            JsonPrimitive("openai"), JsonPrimitive("custom-https"), JsonPrimitive(7), JsonPrimitive(true), JsonPrimitive("https://a.test"), JsonPrimitive("drive"),
            JsonPrimitive("es"), JsonArray(listOf(JsonPrimitive("keys-remembered"), JsonPrimitive(3))), buildJsonObject { put("openai", "api.openai.com") },
            buildJsonObject { put("custom-https", "https://a.test/v1") }, buildJsonObject { put("resource", "abc") }, JsonPrimitive(-3.5), JsonPrimitive(""),
        )
        repeat(500) {
            val o = JsonObject((1..rnd.nextInt(10)).associate { keys[rnd.nextInt(keys.size)] to values[rnd.nextInt(values.size)] })
            val once = SettingsSanitizer.sanitize(o)
            val twice = SettingsSanitizer.sanitize(once.toJson())
            assertEquals(once, twice)
        }
    }
}
