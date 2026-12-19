package dev.updraft.core.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HostRulesTest {
    private fun refused(cfg: ProviderConfig): String = try { HostRules.resolve(cfg); fail("should have been refused"); "" } catch (e: ProviderException) { e.message!! }

    @Test fun theSixFixedBasesAreExactlyThePinnedHttpsAddresses() {
        val expected = mapOf(
            ProviderId.OPENAI to "https://api.openai.com/v1", ProviderId.ANTHROPIC to "https://api.anthropic.com/v1",
            ProviderId.GEMINI to "https://generativelanguage.googleapis.com/v1beta", ProviderId.OPENROUTER to "https://openrouter.ai/api/v1",
            ProviderId.DEEPSEEK to "https://api.deepseek.com", ProviderId.VERCEL to "https://ai-gateway.vercel.sh/v1",
        )
        assertEquals(expected.keys.toSet(), Catalog.fixedBase.toSet())
        for ((p, base) in expected) assertEquals(base, HostRules.resolve(ProviderConfig(p, key = "k".repeat(10))).base)
        assertEquals("2026-12-19", Catalog.PINNED_ON)
    }

    @Test fun everyDefaultModelIsAValidIdAndHostedOnesAreNotEmpty() {
        for (s in Catalog.all) {
            if (s.defaultModel.isNotEmpty()) assertTrue("${s.id} ${s.defaultModel}", HostRules.validModel(s.id, s.defaultModel))
        }
        for (p in Catalog.fixedBase) assertTrue(Catalog.spec(p).defaultModel.isNotEmpty())
    }

    @Test fun aFixedProviderCannotBePointedAnywhereElse() {
        for (p in Catalog.fixedBase) {
            assertTrue(refused(ProviderConfig(p, key = "k".repeat(10), baseUrl = "https://evil.test/v1")).contains("cannot be changed"))
        }
        // the fixed base typed back, with or without a slash, is the same address
        assertEquals("api.openai.com", HostRules.resolve(ProviderConfig(ProviderId.OPENAI, key = "k".repeat(10), baseUrl = "https://api.openai.com/v1/")).host)
    }

    @Test fun azureNamesAreValidatedBeforeAnAddressIsBuilt() {
        for (bad in listOf("", "a", "A-B", "my_res", "my.res", "res/evil", "-lead", "trail-", "x".repeat(65), "a b", "res:443", "res@evil.com", "ré")) {
            assertFalse(bad, HostRules.validAzureResource(bad))
            refused(ProviderConfig(ProviderId.AZURE, "d", "k".repeat(10), azureResource = bad))
        }
        for (ok in listOf("ab", "my-res-1", "x".repeat(64))) assertTrue(ok, HostRules.validAzureResource(ok))
        assertEquals("my-res.openai.azure.com", HostRules.resolve(ProviderConfig(ProviderId.AZURE, "d", "k".repeat(10), azureResource = "my-res")).host)
        assertEquals("my-res.services.ai.azure.com", HostRules.resolve(ProviderConfig(ProviderId.AZURE, "d", "k".repeat(10), azureResource = "my-res", azureHost = AzureHost.SERVICES)).host)
    }

    @Test fun azureTakesNoTypedAddressAndAValidDeploymentName() {
        assertTrue(refused(ProviderConfig(ProviderId.AZURE, "d", "k".repeat(10), baseUrl = "https://evil.test", azureResource = "my-res")).contains("cannot be typed"))
        assertTrue(HostRules.validModel(ProviderId.AZURE, "gpt-4.1_nano"))
        assertFalse(HostRules.validModel(ProviderId.AZURE, "a/b"))
        assertFalse(HostRules.validModel(ProviderId.AZURE, ""))
    }

    @Test fun customHttpsNeedsHttpsAndNoUserInfoQueryOrFragment() {
        for (bad in listOf("http://x.test/v1", "ftp://x.test", "https://user:pw@x.test/v1", "https://x.test/v1?key=1", "https://x.test/v1#a", "not a url", "https://", "//x.test")) {
            refused(ProviderConfig(ProviderId.CUSTOM_HTTPS, "m", baseUrl = bad))
        }
        val e = HostRules.resolve(ProviderConfig(ProviderId.CUSTOM_HTTPS, "m", baseUrl = "https://llm.example.org:8443/v1/"))
        assertEquals("llm.example.org:8443", e.host)
        assertEquals("https://llm.example.org:8443/v1", e.base)
        assertEquals("llm.example.org", HostRules.resolve(ProviderConfig(ProviderId.CUSTOM_HTTPS, "m", baseUrl = "https://llm.example.org")).host)
    }

    @Test fun aKeyThatIsTooShortToBeRedactedIsRefusedBeforeAnyRequest() {
        assertTrue(refused(ProviderConfig(ProviderId.OPENAI, key = "short")).contains("too short"))
    }

    @Test fun aConfigurationNeverPrintsItsKey() {
        val c = ProviderConfig(ProviderId.OPENAI, key = "sk-SECRET-123456789")
        assertFalse(c.toString().contains("SECRET"))
    }

    @Test fun modelNamesAreBoundedAndPlain() {
        assertTrue(HostRules.validModel(ProviderId.OPENROUTER, "anthropic/claude-haiku-5.5"))
        assertFalse(HostRules.validModel(ProviderId.OPENAI, "gpt 6"))
        assertFalse(HostRules.validModel(ProviderId.OPENAI, "x".repeat(129)))
        assertFalse(HostRules.validModel(ProviderId.GEMINI, "m?alt=json"))
    }

    @Test fun consentIsBoundToTheResolvedHost() {
        val c = ProviderConfig(ProviderId.OPENAI, key = "k".repeat(10))
        assertTrue(Consent.isGiven(mapOf("openai" to "api.openai.com"), c))
        assertFalse(Consent.isGiven(mapOf("openai" to "api.anthropic.com"), c))
        assertFalse(Consent.isGiven(emptyMap(), c))
        val custom = ProviderConfig(ProviderId.CUSTOM_HTTPS, "m", baseUrl = "https://a.example.org/v1")
        assertTrue(Consent.isGiven(mapOf("custom-https" to "a.example.org"), custom))
        assertFalse("a different host asks again", Consent.isGiven(mapOf("custom-https" to "a.example.org"), ProviderConfig(ProviderId.CUSTOM_HTTPS, "m", baseUrl = "https://b.example.org/v1")))
        assertTrue(Consent.isGiven(emptyMap(), ProviderConfig(ProviderId.DEMO)))
    }

    @Test fun aStreamCannotBeMadeWithoutConsent() {
        try {
            ModelStreams.create(ProviderConfig(ProviderId.OPENAI, key = "k".repeat(10)), emptyMap(), HostedHttp.client(), LanHttpClient())
            fail()
        } catch (e: ProviderException) {
            assertTrue(e.message!!.contains("not agreed"))
        }
        ModelStreams.create(ProviderConfig(ProviderId.OPENAI, key = "k".repeat(10)), mapOf("openai" to "api.openai.com"), HostedHttp.client(), LanHttpClient())
    }
}
