package dev.updraft.core.provider

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RequestsAndSseTest {
    private val key = "sk-test-12345678"

    private fun wire(cfg: ProviderConfig, req: ModelRequest = REQ) = Requests.build(cfg, HostRules.resolve(cfg), req)

    @Test fun anOpenAiBodyHasTheSystemPromptFirstAndNoReasoningFieldsForAPlainModel() {
        val w = wire(ProviderConfig(ProviderId.OPENAI, "gpt-4o-mini", key))
        assertEquals("https://api.openai.com/v1/chat/completions", w.url)
        assertEquals(setOf("model", "messages", "stream", "temperature", "max_completion_tokens"), w.body.keys)
        assertTrue(w.hints.isEmpty())
    }

    @Test fun theSpeedHintTableIsThePwasTable() {
        assertEquals(mapOf("thinking" to buildJsonObject { put("type", "disabled") }), speedHints("anthropic", "claude-haiku-5-5"))
        assertEquals(mapOf("output_config" to buildJsonObject { put("effort", "low") }), speedHints("anthropic", "claude-sonnet-5-5"))
        assertEquals(setOf("reasoning_effort", "temperature"), speedHints("openai", "gpt-5-mini").keys)
        assertNull(speedHints("openai", "gpt-5-mini")["temperature"])
        assertEquals(mapOf("reasoning_effort" to JsonPrimitive("low")).keys + "temperature", speedHints("openai", "o3-mini").keys)
        assertTrue(speedHints("openai", "gpt-4o-mini").isEmpty())
        for (p in listOf("openrouter", "deepseek", "vercel", "azure", "custom-https", "lan")) assertTrue(speedHints(p, "gpt-5-mini").isEmpty())
    }

    @Test fun hintsMergeOneLevelAndANullRemovesAField() {
        val body = buildJsonObject { put("temperature", 0.2); put("generationConfig", buildJsonObject { put("maxOutputTokens", 800) }) }
        val merged = withHints(body, mapOf("temperature" to null, "generationConfig" to buildJsonObject { put("thinkingConfig", buildJsonObject { put("thinkingBudget", 0) }) }))
        assertFalse(merged.containsKey("temperature"))
        assertEquals(setOf("maxOutputTokens", "thinkingConfig"), (merged["generationConfig"] as JsonObject).keys)
        assertTrue(withHints(body, null) === body)
    }

    @Test fun aKeyIsRequiredWhereAProviderNeedsOne() {
        try { wire(ProviderConfig(ProviderId.OPENAI)); fail() } catch (e: ProviderException) { assertTrue(e.message!!.startsWith("OpenAI needs an API key")) }
        try { wire(ProviderConfig(ProviderId.AZURE, "", key, azureResource = "my-res")); fail() } catch (e: ProviderException) { assertEquals("Enter the deployment name first.", e.message) }
        try { wire(ProviderConfig(ProviderId.CUSTOM_HTTPS, "", baseUrl = "https://x.test")); fail() } catch (e: ProviderException) { assertEquals("Choose a model first.", e.message) }
    }

    @Test fun aServerWithoutAKeyGetsNoAuthorizationHeader() {
        val w = wire(ProviderConfig(ProviderId.CUSTOM_HTTPS, "m", baseUrl = "https://x.test/v1"))
        assertFalse(w.headers.containsKey("authorization"))
    }

    @Test fun maxTokensDefaultsToEightHundredWhenNoneIsGiven() {
        val w = wire(ProviderConfig(ProviderId.DEEPSEEK, key = key), ModelRequest("s", listOf(Message("user", "u")), null, 0))
        assertEquals(JsonPrimitive(800), w.body["max_tokens"])
    }

    // ---- server-sent events ----

    @Test fun anEventIsItsDataLinesJoinedAndABlankLineEndsIt() {
        assertEquals(listOf("a", "b\nc", "d"), SseParser.parse("data: a\n\ndata: b\ndata: c\n\ndata:d\n\n"))
    }

    @Test fun carriageReturnsCommentsAndOtherFieldsAreIgnored() {
        assertEquals(listOf("x"), SseParser.parse(": keep-alive\r\nevent: message\r\ndata: x\r\n\r\n"))
        assertEquals(emptyList<String>(), SseParser.parse("event: ping\n\n"))
    }

    @Test fun aStreamThatEndsWithoutABlankLineStillYieldsItsLastEvent() {
        assertEquals(listOf("one", "tail"), SseParser.parse("data: one\n\ndata:   tail  "))
    }

    @Test fun openAiEventsDeltaDoneAndError() {
        assertEquals(StreamEvent.Text("hi"), StreamParser.parse(Family.OPENAI_COMPAT, """{"choices":[{"delta":{"content":"hi"}}]}"""))
        assertEquals(StreamEvent.Done, StreamParser.parse(Family.OPENAI_COMPAT, "[DONE]"))
        assertEquals(StreamEvent.Failure("bad"), StreamParser.parse(Family.OPENAI_COMPAT, """{"error":{"message":"bad"}}"""))
        assertEquals(StreamEvent.Ignore, StreamParser.parse(Family.OPENAI_COMPAT, """{"choices":[{"delta":{}}]}"""))
        assertEquals(StreamEvent.Ignore, StreamParser.parse(Family.OPENAI_COMPAT, "not json"))
    }

    @Test fun anthropicAndGeminiEvents() {
        assertEquals(StreamEvent.Text("x"), StreamParser.parse(Family.ANTHROPIC, """{"type":"content_block_delta","delta":{"text":"x"}}"""))
        assertEquals(StreamEvent.Failure("boom"), StreamParser.parse(Family.ANTHROPIC, """{"type":"error","error":{"message":"boom"}}"""))
        assertEquals(StreamEvent.Ignore, StreamParser.parse(Family.ANTHROPIC, """{"type":"message_stop"}"""))
        assertEquals(StreamEvent.Text("ab"), StreamParser.parse(Family.GEMINI, """{"candidates":[{"content":{"parts":[{"text":"a"},{"text":"b"}]}}]}"""))
        assertEquals(StreamEvent.Ignore, StreamParser.parse(Family.GEMINI, """{"candidates":[]}"""))
    }

    @Test fun errorDetailReadsTheMessageOrTheFirstTwoHundredCharacters() {
        assertEquals("m", errorDetail("""{"error":{"message":"m"}}"""))
        assertEquals("top", errorDetail("""{"message":"top"}"""))
        assertEquals(200, errorDetail("x".repeat(500)).length)
        assertTrue(errorDetail("""{"a":1}""").startsWith("{"))
    }

}
