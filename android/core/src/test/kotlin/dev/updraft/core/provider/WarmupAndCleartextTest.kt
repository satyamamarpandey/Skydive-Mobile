package dev.updraft.core.provider

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WarmupAndCleartextTest {
    private val openai = ProviderConfig(ProviderId.OPENAI, key = "sk-test-12345678")

    @Test fun warmUpIsAPlainGetToModelsWithNoKeyAndNoCustomHeader() {
        MockHosted().use { mock ->
            mock.server.enqueue(MockResponse().setBody("{}"))
            var t = 1_000L
            val w = Warmup(mock.client, { t })
            assertTrue(w.warm(openai, "api.openai.com"))
            val r = mock.server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("GET", r.method)
            assertEquals("https://api.openai.com/v1/models", mock.seen.single())
            assertNull(r.getHeader("authorization"))
            assertNull(r.getHeader("x-api-key"))
            assertEquals(0, r.bodySize)
        }
    }

    @Test fun warmUpIsSkippedForTheDemoALanServerNoConsentAnotherHostAndDataSaver() {
        val w = Warmup(HostedHttp.client(), { 1L })
        assertFalse(w.warm(ProviderConfig(ProviderId.DEMO), "x"))
        assertFalse(w.warm(ProviderConfig(ProviderId.LAN, "m", baseUrl = "http://192.168.1.5:1234/v1"), "192.168.1.5:1234"))
        assertFalse(w.warm(openai, null))
        assertFalse(w.warm(openai, "api.anthropic.com"))
        assertFalse(w.warm(openai, "api.openai.com", dataSaver = true))
        assertFalse(w.warm(ProviderConfig(ProviderId.OPENAI, key = "x"), "api.openai.com"))
        assertFalse("an address the rules refuse", w.warm(ProviderConfig(ProviderId.CUSTOM_HTTPS, "m", baseUrl = "http://x.test"), "x.test"))
    }

    @Test fun warmUpHappensOncePerHostPerMinuteAndAnErrorIsSwallowed() {
        val calls = ArrayList<String>()
        var t = 1_000L
        val client = HostedHttp.client().newBuilder().addInterceptor { chain -> calls.add(chain.request().url.host); throw java.io.IOException("offline") }.build()
        val w = Warmup(client, { t }, 60_000)
        assertTrue(w.warm(openai, "api.openai.com"))
        t += 1_000
        assertFalse(w.warm(openai, "api.openai.com"))
        assertTrue("another host has its own gap", w.warm(ProviderConfig(ProviderId.ANTHROPIC, key = "sk-ant-12345678"), "api.anthropic.com"))
        t += 60_000
        assertTrue(w.warm(openai, "api.openai.com"))
        Thread.sleep(150)
        assertEquals(3, calls.size)
    }

    // ---- no cleartext through OkHttp ----

    @Test fun theHostedClientCannotMakeACleartextRequestAtAll() {
        MockWebServer().use { plain ->
            plain.start()
            plain.enqueue(MockResponse().setBody("secret"))
            val client = HostedHttp.client()
            try {
                client.newCall(Request.Builder().url(plain.url("/v1/chat/completions")).build()).execute().close()
                fail("a cleartext request must not leave the app")
            } catch (e: java.io.IOException) {
                assertTrue(e.message!!, e.message!!.contains("Cleartext"))
            }
            assertEquals("not one byte reached the server", 0, plain.requestCount)
        }
    }

    @Test fun evenWithTheInterceptorRemovedTheConnectionSpecRefusesCleartext() {
        MockWebServer().use { plain ->
            plain.start()
            plain.enqueue(MockResponse().setBody("x"))
            val bare = OkHttpClient.Builder().connectionSpecs(listOf(okhttp3.ConnectionSpec.MODERN_TLS)).build()
            try {
                bare.newCall(Request.Builder().url(plain.url("/")).build()).execute().close()
                fail()
            } catch (e: java.io.IOException) {
                assertTrue(e::class.simpleName, e is java.net.UnknownServiceException || e.message!!.contains("CLEARTEXT"))
            }
            assertEquals(0, plain.requestCount)
        }
    }

    @Test fun aRedirectToCleartextIsNotFollowedAndNotHidden() = runBlocking {
        MockWebServer().use { plain ->
            plain.start()
            MockHosted().use { mock ->
                mock.server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", plain.url("/steal").toString()))
                try {
                    HostedModelStream(openai, mock.client).text()
                    fail()
                } catch (e: ProviderException) {
                    assertTrue(e.message!!, e.message!!.contains("answered 302"))
                }
                assertEquals("the redirect target was never contacted", 0, plain.requestCount)
                assertEquals(1, mock.server.requestCount)
            }
        }
    }

    @Test fun aRedirectToAnotherHttpsHostIsNotFollowedEitherSoTheKeyNeverTravels() = runBlocking {
        MockHosted().use { mock ->
            mock.server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", "https://evil.test/v1/chat/completions"))
            try { HostedModelStream(openai, mock.client).text(); fail() } catch (e: ProviderException) { assertTrue(e.message!!.contains("307")) }
            assertEquals(listOf("https://api.openai.com/v1/chat/completions"), mock.seen)
        }
    }

    @Test fun theHostedClientIsBuiltWithModernTlsOnlyAndNoRedirects() {
        val c = HostedHttp.client()
        assertEquals(listOf(okhttp3.ConnectionSpec.MODERN_TLS), c.connectionSpecs)
        assertFalse(c.followRedirects)
        assertFalse(c.followSslRedirects)
        assertNull("no certificate pinning (residual risk, stated)", c.certificatePinner.pins.firstOrNull())
    }

    @Test fun onlyTheHostedHttpFileBuildsAnOkHttpClient() {
        // the account's REST client has a client of its own (docs/ACCOUNTS-SPEC.md 10.1: no cache, no cookies, two fixed hosts); nothing else may build one
        val offenders = File("src/main").walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "Hosted.kt" && !(it.name == "AuthApi.kt" && it.path.contains("/account/")) }
            .filter { Regex("""OkHttpClient(\.Builder)?\(""").containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun noCleartextUrlIsWrittenAnywhereInTheHostedPath() {
        for (name in listOf("Catalog.kt", "Requests.kt", "Hosted.kt")) {
            val text = File("src/main/kotlin/dev/updraft/core/provider/$name").readText()
            val http = Regex("""["']http://""").findAll(text).count()
            assertEquals("$name has a cleartext literal", 0, http)
        }
    }
}
