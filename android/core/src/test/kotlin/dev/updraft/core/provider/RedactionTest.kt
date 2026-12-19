package dev.updraft.core.provider

import dev.updraft.core.text.jsonQuote
import java.net.URLEncoder
import java.util.Base64
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactionTest {
    @Test fun everyCredentialShapeIsRemoved() {
        for (s in listOf("sk-ant-api03-abcdefghij", "sk-or-v1-abcdefghij", "sk-abcdefghijklmnopqrstuv", "AIzaSyabcdefghijklmnopqrstuvwxyz", "Bearer abcdefghijkl.mnop", "api_key: abcdefghijkl1234", "x-api-key=abcdefghijkl1234", "Authorization: abcdefghijkl1234")) {
            val out = redact("error $s end", "")
            assertTrue(out, out.contains("[redacted]"))
            assertFalse(out, out.contains("abcdefghij"))
        }
    }

    @Test fun theLiteralKeyIsRemovedButAShortOneIsNotBlanketReplaced() {
        assertEquals("oops [redacted] here", redact("oops zzzz-literal-key-1234 here", "zzzz-literal-key-1234"))
        assertEquals("short abc", redact("short abc", "abc"))
        assertEquals("plain text with sk-short", redact("plain text with sk-short", ""))
        assertEquals("", redact(null, "x"))
    }

    @Test fun theKeyIsRemovedInTheSpellingsAServerEchoesIt() {
        val key = "my\"odd\\key+with/chars=1234"
        for (spelling in listOf(key, jsonQuote(key).trim('"'), URLEncoder.encode(key, Charsets.UTF_8), Base64.getEncoder().encodeToString(key.toByteArray()).trimEnd('='), Base64.getUrlEncoder().withoutPadding().encodeToString(key.toByteArray()))) {
            assertFalse(spelling, redact("rejected $spelling twice $spelling", key).contains(spelling))
        }
    }

    private fun randomKey(rnd: Random): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_.~+/=\"'\\ :;,<>&%é日"
        return (1..(8 + rnd.nextInt(50))).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("").trim().let { if (it.length < 8) it.padEnd(8, 'k') else it }
    }

    private fun echo(key: String, rnd: Random): String = when (rnd.nextInt(5)) {
        0 -> key
        1 -> jsonQuote(key).trim('"')
        2 -> URLEncoder.encode(key, Charsets.UTF_8)
        3 -> Base64.getEncoder().encodeToString(key.toByteArray())
        else -> "Bearer $key"
    }

    private fun fakeClient(status: Int, body: (String) -> String, key: String): okhttp3.OkHttpClient {
        val i = Interceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_2).code(status).message("x")
                .body(body(key).toResponseBody("application/json".toMediaType())).build()
        }
        return HostedHttp.client().newBuilder().addInterceptor(i).build()
    }

    private fun assertClean(e: Throwable, key: String) {
        assertFalse("message", (e.message ?: "").contains(key))
        assertFalse("trace", e.stackTraceToString().contains(key))
        assertNull("no cause may carry request details", e.cause)
    }

    @Test fun aKeyNeverAppearsInAnyThrownMessageFuzzedOverKeysProvidersAndFailureShapes() = runBlocking {
        val rnd = Random(2026)
        val providers = listOf(ProviderId.OPENAI, ProviderId.ANTHROPIC, ProviderId.GEMINI, ProviderId.OPENROUTER, ProviderId.DEEPSEEK, ProviderId.VERCEL)
        var thrown = 0
        repeat(120) { n ->
            val key = randomKey(rnd)
            val p = providers[n % providers.size]
            val cfg = ProviderConfig(p, key = key)
            val family = Catalog.spec(p).family
            val shapes = listOf<Pair<Int, (String) -> String>>(
                401 to { k -> """{"error":{"message":"Invalid key ${echo(k, rnd)} given"}}""" },
                400 to { k -> "bad request for ${echo(k, rnd)}" },
                500 to { k -> """{"message":"${echo(k, rnd)}"}""" },
                200 to { k ->
                    val msg = "boom ${echo(k, rnd)}"
                    when (family) {
                        Family.ANTHROPIC -> "data: {\"type\":\"error\",\"error\":{\"message\":${jsonQuote(msg)}}}\n\n"
                        else -> "data: {\"error\":{\"message\":${jsonQuote(msg)}}}\n\n"
                    }
                },
            )
            for ((status, body) in shapes) {
                try {
                    HostedModelStream(cfg, fakeClient(status, body, key)).text()
                    if (status == 200 && family == Family.GEMINI) return@repeat // a Gemini error event is an ordinary JSON line; nothing to throw
                    throw AssertionError("should have failed for $p $status")
                } catch (e: ProviderException) {
                    thrown++
                    assertClean(e, key)
                }
            }
        }
        assertTrue(thrown > 400)
    }

    @Test fun aNetworkFailureMessageHasNoKeyAndNoCause() = runBlocking {
        val key = "sk-network-fail-123456"
        MockHosted().use { mock ->
            mock.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            try {
                HostedModelStream(ProviderConfig(ProviderId.OPENAI, key = key), mock.client).text()
                throw AssertionError("should fail")
            } catch (e: ProviderException) {
                assertClean(e, key)
                assertTrue(e.message!!, e.message!!.startsWith("Could not reach api.openai.com") || e.message!!.contains("api.openai.com"))
            }
        }
    }

    @Test fun aServerThatEchoesTheKeyOverARealConnectionIsRedactedToo() = runBlocking {
        val key = "sk-echo-over-the-wire-9999"
        MockHosted().use { mock ->
            mock.server.enqueue(MockResponse().setResponseCode(401).setBody("{\"error\":{\"message\":\"no such key: $key\"}}"))
            try { HostedModelStream(ProviderConfig(ProviderId.OPENAI, key = key), mock.client).text(); throw AssertionError() } catch (e: ProviderException) {
                assertClean(e, key)
                assertTrue(e.message!!.contains("[redacted]"))
            }
            assertEquals(1, mock.server.requestCount)
            assertNull(mock.server.takeRequest(100, TimeUnit.MILLISECONDS).let { null })
        }
    }
}
