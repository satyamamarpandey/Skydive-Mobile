package dev.updraft.core.realtime

import dev.updraft.core.driver.Frame
import dev.updraft.core.provider.ProviderException
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RealtimeProtocolTest {
    private val openai = protocolFor(RealtimeCatalog.spec(RealtimeProviderId.OPENAI))
    private val gemini = protocolFor(RealtimeCatalog.spec(RealtimeProviderId.GEMINI))
    private fun obj(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun b64(vararg b: Int) = Base64.getEncoder().encodeToString(ByteArray(b.size) { b[it].toByte() })

    @Test fun theCatalogIsPinnedWithADateAndFixedHosts() {
        assertEquals("2026-12-20", RealtimeCatalog.PINNED_ON)
        assertEquals("api.openai.com", RealtimeCatalog.spec(RealtimeProviderId.OPENAI).host)
        assertEquals("generativelanguage.googleapis.com", RealtimeCatalog.spec(RealtimeProviderId.GEMINI).host)
        assertEquals("gpt-realtime-2.1", RealtimeCatalog.spec(RealtimeProviderId.OPENAI).defaultModel)
        assertEquals("gemini-live-1", RealtimeCatalog.spec(RealtimeProviderId.GEMINI).defaultModel)
        assertTrue(RealtimeCatalog.all.all { it.urlBase.startsWith("wss://") })
    }

    @Test fun consentIsBoundToTheHostAndSeparateFromTextConsent() {
        val p = RealtimeProviderId.OPENAI
        assertFalse(RealtimeConsent.isGiven(mapOf("openai" to "api.openai.com"), p)) // text consent grants no audio
        assertTrue(RealtimeConsent.isGiven(consentFor(p), p))
        assertFalse(RealtimeConsent.isGiven(mapOf(RealtimeConsent.key(p) to "evil.example.com"), p))
        assertFalse(RealtimeConsent.isGiven(consentFor(RealtimeProviderId.GEMINI), p))
    }

    @Test fun theConsentCopyNamesTheHostAndSaysAudioAndScreenTextStream() {
        for (p in RealtimeProviderId.entries) {
            val c = RealtimeConsent.copy(p)
            assertTrue(c, c.contains(RealtimeConsent.hostOf(p)))
            assertTrue(c, c.contains("microphone audio") && c.contains("text of what is on your screen") && c.contains("live"))
        }
    }

    @Test fun anEndpointNeedsAUsableKeyAndModelAndCarriesTheModelOnlyForOpenAi() {
        try { RealtimeEndpoints.resolve(RealtimeConfig(RealtimeProviderId.OPENAI, key = "short")); fail() } catch (_: ProviderException) {}
        try { RealtimeEndpoints.resolve(RealtimeConfig(RealtimeProviderId.OPENAI, model = "bad model!", key = "sk-test-12345678")); fail() } catch (_: ProviderException) {}
        assertEquals("wss://api.openai.com/v1/realtime?model=gpt-realtime-2.1", RealtimeEndpoints.resolve(RealtimeConfig(RealtimeProviderId.OPENAI, key = "sk-test-12345678")).url)
        assertFalse(RealtimeEndpoints.resolve(RealtimeConfig(RealtimeProviderId.GEMINI, key = "AIza-test-12345678")).url.contains("?"))
        assertEquals("RealtimeConfig(openai)", RealtimeConfig(RealtimeProviderId.OPENAI, key = "sk-secret-12345678").toString())
    }

    @Test fun openAiDeclaresActOnlyWhenAllowed() {
        val full = obj(openai.opening("m", "hi", true).single())["session"]!!.jsonObject
        val tool = full["tools"]!!.jsonArray.single().jsonObject
        assertEquals("act", tool["name"]!!.jsonPrimitive.content)
        assertEquals("function", tool["type"]!!.jsonPrimitive.content)
        val play = obj(openai.opening("m", "hi", false).single())["session"]!!.jsonObject
        assertFalse(play.containsKey("tools"))
        assertFalse(openai.opening("m", "hi", false).single().contains("\"act\""))
    }

    @Test fun geminiDeclaresActOnlyWhenAllowed() {
        val full = obj(gemini.opening("gemini-live-1", "hi", true).single())["setup"]!!.jsonObject
        assertEquals("models/gemini-live-1", full["model"]!!.jsonPrimitive.content)
        assertEquals("act", full["tools"]!!.jsonArray.single().jsonObject["functionDeclarations"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content)
        assertFalse(obj(gemini.opening("gemini-live-1", "hi", false).single())["setup"]!!.jsonObject.containsKey("tools"))
    }

    @Test fun openAiEventsAreReducedToWhatTheAppActsOn() {
        assertEquals(RealtimeEvent.Ready, openai.parse("""{"type":"session.updated"}""").single())
        assertArrayEq(byteArrayOf(1, 2), (openai.parse("""{"type":"response.output_audio.delta","delta":"${b64(1, 2)}"}""").single() as RealtimeEvent.AudioOut).pcm)
        assertEquals(RealtimeEvent.Interrupted, openai.parse("""{"type":"input_audio_buffer.speech_started"}""").single())
        assertEquals("hello", (openai.parse("""{"type":"conversation.item.input_audio_transcription.completed","transcript":"hello"}""").single() as RealtimeEvent.UserSaid).text)
        val call = openai.parse("""{"type":"response.function_call_arguments.done","call_id":"c1","name":"act","arguments":"{\"lines\":\"tap #1\"}"}""").single() as RealtimeEvent.ToolCall
        assertEquals(Triple("c1", "act", "tap #1"), Triple(call.callId, call.name, call.lines))
        assertEquals(RealtimeEvent.TurnDone, openai.parse("""{"type":"response.done"}""").single())
        val err = openai.parse("""{"type":"error","error":{"message":"nope"}}""").single() as RealtimeEvent.Closed
        assertTrue(err.failed)
        assertTrue(openai.parse("not json").isEmpty())
        assertTrue(openai.parse("""{"type":"something.new"}""").isEmpty())
    }

    @Test fun geminiEventsAreReducedToWhatTheAppActsOn() {
        assertEquals(RealtimeEvent.Ready, gemini.parse("""{"setupComplete":{}}""").single())
        val ev = gemini.parse("""{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"data":"${b64(5, 6)}"}}]},"interrupted":true,"inputTranscription":{"text":"hi"},"turnComplete":true}}""")
        assertTrue(ev.any { it is RealtimeEvent.AudioOut })
        assertTrue(ev.contains(RealtimeEvent.Interrupted) && ev.contains(RealtimeEvent.TurnDone))
        assertEquals("hi", ev.filterIsInstance<RealtimeEvent.UserSaid>().single().text)
        val call = gemini.parse("""{"toolCall":{"functionCalls":[{"id":"f1","name":"act","args":{"lines":"press back"}}]}}""").single() as RealtimeEvent.ToolCall
        assertEquals(Triple("f1", "act", "press back"), Triple(call.callId, call.name, call.lines))
        assertEquals(RealtimeEvent.GoAway, gemini.parse("""{"goAway":{"timeLeft":"5s"}}""").single())
    }

    @Test fun toolArgumentsThatAreNotOneStringGiveNoLines() {
        for (a in listOf("""{"lines":5}""", """{"lines":["tap #1"]}""", """{}""", "not json", "[]")) {
            val raw = """{"type":"response.function_call_arguments.done","call_id":"c","name":"act","arguments":${kotlinx.serialization.json.JsonPrimitive(a)}}"""
            assertNull(a, (openai.parse(raw).single() as RealtimeEvent.ToolCall).lines)
        }
        assertNull((gemini.parse("""{"toolCall":{"functionCalls":[{"id":"f","name":"act","args":{"lines":{"x":1}}}]}}""").single() as RealtimeEvent.ToolCall).lines)
    }

    @Test fun outgoingAudioContextImageAndToolResultsHaveTheDocumentedShapes() {
        val pcm = ByteArray(4) { 1 }
        assertEquals("input_audio_buffer.append", obj(openai.audio(pcm))["type"]!!.jsonPrimitive.content)
        assertEquals("audio/pcm;rate=16000", obj(gemini.audio(pcm))["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content)
        val f = Frame("data:image/jpeg;base64,QUJD", "image/jpeg")
        assertEquals("input_image", obj(openai.image(f)!!)["item"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("QUJD", obj(gemini.image(f)!!)["realtimeInput"]!!.jsonObject["video"]!!.jsonObject["data"]!!.jsonPrimitive.content)
        val o = openai.toolResult("c1", "act", "ok")
        assertEquals(listOf("conversation.item.create", "response.create"), o.map { obj(it)["type"]!!.jsonPrimitive.content })
        assertEquals("c1", obj(o[0])["item"]!!.jsonObject["call_id"]!!.jsonPrimitive.content)
        val g = obj(gemini.toolResult("f1", "act", "ok").single())["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray.single().jsonObject
        assertEquals("f1", g["id"]!!.jsonPrimitive.content)
        assertTrue(openai.context("screen").contains("input_text") && gemini.context("screen").contains("\"turnComplete\":false"))
    }

    @Test fun sixteenKilohertzBecomesTwentyFourWithThreeSamplesForTwo() {
        val src = ShortArray(1280) { (it % 100).toShort() }
        assertEquals(1920, Pcm.resample(src, 16_000, 24_000).size)
        assertTrue(Pcm.resample(src, 16_000, 16_000) === src)
        assertEquals(3840, Pcm.bytes(Pcm.resample(src, 16_000, 24_000)).size)
    }

    private fun assertArrayEq(a: ByteArray, b: ByteArray) = assertTrue(a.contentEquals(b))
}
