package dev.updraft.core.provider

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** One MockWebServer test per provider: the request that leaves the app and the stream that comes back. */
class HostedProvidersTest {
    private val mock = MockHosted()

    @After fun stop() = mock.close()

    private fun body(): JsonObject = Json.parseToJsonElement(mock.server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject

    private fun stream(cfg: ProviderConfig) = HostedModelStream(cfg, mock.client)

    @Test fun openAiPostsChatCompletionsWithABearerKeyAndStreams() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseOpenAi("tap ", "#1\n")).addHeader("content-type", "text/event-stream"))
        val out = stream(ProviderConfig(ProviderId.OPENAI, key = "sk-test-12345678")).text()
        assertEquals("tap #1\n", out)
        assertEquals("https://api.openai.com/v1/chat/completions", mock.seen.single())
        val r = mock.server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("Bearer sk-test-12345678", r.getHeader("authorization"))
        assertEquals("POST", r.method)
        val b = Json.parseToJsonElement(r.body.readUtf8()).jsonObject
        assertEquals("gpt-6-luna", b["model"]!!.jsonPrimitive.content)
        assertEquals(800, b["max_completion_tokens"]!!.jsonPrimitive.content.toInt())
        assertFalse(b.containsKey("max_tokens"))
        assertEquals("system", b["messages"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
    }

    @Test fun deepSeekUsesItsBaseWithoutAV1SegmentAndMaxTokens() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseOpenAi("ok")))
        stream(ProviderConfig(ProviderId.DEEPSEEK, key = "sk-test-12345678")).text()
        assertEquals("https://api.deepseek.com/chat/completions", mock.seen.single())
        val b = body()
        assertEquals("deepseek-flash", b["model"]!!.jsonPrimitive.content)
        assertTrue(b.containsKey("max_tokens"))
    }

    @Test fun openRouterSendsItsTitleHeaderAndTheProviderSlash() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseOpenAi("ok")))
        stream(ProviderConfig(ProviderId.OPENROUTER, key = "sk-or-test-12345678")).text()
        assertEquals("https://openrouter.ai/api/v1/chat/completions", mock.seen.single())
        val r = mock.server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("Updraft", r.getHeader("x-title"))
        assertEquals("anthropic/claude-haiku-5.5", Json.parseToJsonElement(r.body.readUtf8()).jsonObject["model"]!!.jsonPrimitive.content)
    }

    @Test fun vercelAiGatewayIsOpenAiCompatibleAtItsBase() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseOpenAi("ok")))
        stream(ProviderConfig(ProviderId.VERCEL, key = "vck-test-12345678")).text()
        assertEquals("https://ai-gateway.vercel.sh/v1/chat/completions", mock.seen.single())
        assertEquals("Bearer vck-test-12345678", mock.server.takeRequest(5, TimeUnit.SECONDS)!!.getHeader("authorization"))
    }

    @Test fun azureBuildsTheHostFromTheResourceNameAndUsesTheApiKeyHeader() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseOpenAi("ok")))
        stream(ProviderConfig(ProviderId.AZURE, model = "my-deployment", key = "azure-key-12345678", azureResource = "my-res")).text()
        assertEquals("https://my-res.openai.azure.com/openai/v1/chat/completions", mock.seen.single())
        val r = mock.server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("azure-key-12345678", r.getHeader("api-key"))
        assertNull(r.getHeader("authorization"))
        assertEquals("my-deployment", Json.parseToJsonElement(r.body.readUtf8()).jsonObject["model"]!!.jsonPrimitive.content)
    }

    @Test fun azureOnTheServicesHostFamily() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseOpenAi("ok")))
        stream(ProviderConfig(ProviderId.AZURE, model = "d", key = "azure-key-12345678", azureResource = "foundry-1", azureHost = AzureHost.SERVICES)).text()
        assertEquals("https://foundry-1.services.ai.azure.com/openai/v1/chat/completions", mock.seen.single())
    }

    @Test fun customHttpsGoesToTheTypedAddress() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseOpenAi("hi")))
        val out = stream(ProviderConfig(ProviderId.CUSTOM_HTTPS, model = "my-model", baseUrl = "https://llm.example.org:8443/api/v1/")).text()
        assertEquals("hi", out)
        assertEquals("https://llm.example.org:8443/api/v1/chat/completions", mock.seen.single())
        assertNull("no key typed, none sent", mock.server.takeRequest(5, TimeUnit.SECONDS)!!.getHeader("authorization"))
    }

    @Test fun anthropicSendsItsHeadersAndACachedSystemPrompt() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseAnthropic("tap #2\n")))
        val out = stream(ProviderConfig(ProviderId.ANTHROPIC, key = "sk-ant-test-12345678")).text()
        assertEquals("tap #2\n", out)
        assertEquals("https://api.anthropic.com/v1/messages", mock.seen.single())
        val r = mock.server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("sk-ant-test-12345678", r.getHeader("x-api-key"))
        assertEquals("2023-06-01", r.getHeader("anthropic-version"))
        assertNull(r.getHeader("anthropic-dangerous-direct-browser-access"))
        val b = Json.parseToJsonElement(r.body.readUtf8()).jsonObject
        assertEquals("claude-haiku-5-5", b["model"]!!.jsonPrimitive.content)
        assertEquals("ephemeral", b["system"]!!.jsonArray[0].jsonObject["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("disabled", b["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test fun geminiPutsTheModelInThePathAndTheKeyInAHeader() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseGemini("point ", "#3\n")))
        val out = stream(ProviderConfig(ProviderId.GEMINI, key = "AIzaTestKey1234567890abcdef")).text()
        assertEquals("point #3\n", out)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:streamGenerateContent?alt=sse", mock.seen.single())
        val r = mock.server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("AIzaTestKey1234567890abcdef", r.getHeader("x-goog-api-key"))
        assertFalse("the key is never in the URL", r.requestUrl.toString().contains("AIza"))
        val b = Json.parseToJsonElement(r.body.readUtf8()).jsonObject
        assertEquals("system prompt", b["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test fun anImageGoesOnTheLastUserMessageOnlyInEachFamily() = runBlocking {
        val req = ModelRequest("s", listOf(Message("user", "first"), Message("assistant", "ok"), Message("user", "last")), FRAME)
        mock.server.enqueue(MockResponse().setBody(sseOpenAi("x")))
        stream(ProviderConfig(ProviderId.OPENAI, key = "sk-test-12345678")).text(req)
        val o = body()["messages"]!!.jsonArray
        assertTrue(o[1].jsonObject["content"]!!.toString().startsWith("\"first"))
        assertEquals("image_url", o[3].jsonObject["content"]!!.jsonArray[1].jsonObject["type"]!!.jsonPrimitive.content)
        mock.server.enqueue(MockResponse().setBody(sseAnthropic("x")))
        stream(ProviderConfig(ProviderId.ANTHROPIC, key = "sk-ant-test-12345678")).text(req)
        val a = body()["messages"]!!.jsonArray
        assertEquals("image", a[2].jsonObject["content"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("QUJD", a[2].jsonObject["content"]!!.jsonArray[0].jsonObject["source"]!!.jsonObject["data"]!!.jsonPrimitive.content)
        mock.server.enqueue(MockResponse().setBody(sseGemini("x")))
        stream(ProviderConfig(ProviderId.GEMINI, key = "AIzaTestKey1234567890abcdef")).text(req)
        val g = body()["contents"]!!.jsonArray
        assertEquals("model", g[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("image/png", g[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["inline_data"]!!.jsonObject["mime_type"]!!.jsonPrimitive.content)
    }

    @Test fun aFailedAnswerNamesTheHostAndTheStatusAndPointsAtTheKeyOnA401() = runBlocking {
        mock.server.enqueue(MockResponse().setResponseCode(401).setBody("{\"error\":{\"message\":\"Incorrect API key provided\"}}"))
        try {
            stream(ProviderConfig(ProviderId.OPENAI, key = "sk-test-12345678")).text()
            fail()
        } catch (e: ProviderException) {
            assertEquals("api.openai.com answered 401: Incorrect API key provided. Check the key in Settings.", e.message)
            assertNull(e.cause)
        }
    }

    @Test fun aRateLimitSaysSo() = runBlocking {
        mock.server.enqueue(MockResponse().setResponseCode(429).setBody("slow down"))
        try { stream(ProviderConfig(ProviderId.DEEPSEEK, key = "sk-test-12345678")).text(); fail() } catch (e: ProviderException) {
            assertTrue(e.message!!, e.message!!.endsWith("Rate limited; try again shortly."))
        }
    }

    @Test fun aHintRejectedWith400IsRetriedOnceWithoutItAndRememberedForTheSession() = runBlocking {
        mock.server.enqueue(MockResponse().setResponseCode(400).setBody("{\"error\":{\"message\":\"unknown field\"}}"))
        mock.server.enqueue(MockResponse().setBody(sseAnthropic("ok")))
        mock.server.enqueue(MockResponse().setBody(sseAnthropic("again")))
        val hints = HintMemory()
        val s = HostedModelStream(ProviderConfig(ProviderId.ANTHROPIC, key = "sk-ant-test-12345678"), mock.client, hints)
        assertEquals("ok", s.text())
        assertTrue(body().containsKey("thinking"))
        assertFalse(body().containsKey("thinking"))
        assertEquals("again", s.text())
        assertFalse("the next call sends none", body().containsKey("thinking"))
    }

    @Test fun anErrorAfterChunksIsNotRetriedAndKeepsWhatCameBefore() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseAnthropic("part") + "data: {\"type\":\"error\",\"error\":{\"message\":\"HTTP 400 mid-stream\"}}\n\n"))
        val got = ArrayList<String>()
        try {
            stream(ProviderConfig(ProviderId.ANTHROPIC, key = "sk-ant-test-12345678")).stream(REQ).collect { got.add(it) }
            fail()
        } catch (e: ProviderException) {
            assertTrue(e.message!!.contains("mid-stream"))
        }
        assertEquals(listOf("part"), got)
        assertEquals(1, mock.server.requestCount)
    }

    @Test fun aServerThatNeverAnswersEndsWithATimeoutMessageNotAHang() = runBlocking {
        val client = mock.client.newBuilder().readTimeout(300, TimeUnit.MILLISECONDS).build()
        mock.server.enqueue(MockResponse().setBodyDelay(5, TimeUnit.SECONDS).setBody(sseOpenAi("late")))
        try { HostedModelStream(ProviderConfig(ProviderId.OPENAI, key = "sk-test-12345678"), client).text(); fail() } catch (e: ProviderException) {
            assertEquals("api.openai.com did not answer in time.", e.message)
        }
    }

    @Test fun theFirstChunkArrivesBeforeTheStreamEnds() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseOpenAi("one", "two")))
        assertEquals("one", stream(ProviderConfig(ProviderId.OPENAI, key = "sk-test-12345678")).stream(REQ).first())
    }

    @Test fun aCancelledCollectorDoesNotLeaveTheCallOpen() = runBlocking {
        mock.server.enqueue(MockResponse().setBody(sseOpenAi("one", "two", "three")))
        stream(ProviderConfig(ProviderId.OPENAI, key = "sk-test-12345678")).stream(REQ).first()
        assertEquals(1, mock.server.requestCount)
        assertEquals(0, mock.client.dispatcher.runningCallsCount().let { Thread.sleep(50); mock.client.dispatcher.runningCallsCount() })
    }

}
