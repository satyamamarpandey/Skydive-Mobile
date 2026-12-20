package dev.updraft.core.realtime

import dev.updraft.core.provider.ProviderException
import java.util.Random
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** WebSocket fakes (MockWebServer) for both providers: what leaves the app and what comes back. */
class RealtimeSocketTest {
    private val mock = MockRealtime()
    private val got = LinkedBlockingQueue<String>()
    private var server: WebSocket? = null

    @After fun stop() { try { server?.close(1000, null) } catch (_: Throwable) { /* already gone */ }; try { mock.close() } catch (_: AssertionError) { /* a socket still draining */ } }

    private fun upgrade(onOpenSend: List<String> = emptyList(), onText: (WebSocket, String) -> Unit = { _, _ -> }) {
        mock.server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { server = webSocket; onOpenSend.forEach { webSocket.send(it) } }
            override fun onMessage(webSocket: WebSocket, text: String) { got.add(text); onText(webSocket, text) }
        }))
    }

    private fun session(p: RealtimeProviderId, key: String, withAct: Boolean = true) =
        WsRealtimeSession.create(RealtimeConfig(p, key = key), consentFor(p), mock.client, "be brief", withAct)

    private fun next(): String = got.poll(5, TimeUnit.SECONDS)!!

    @Test fun openAiConnectsWithABearerHeaderTheModelAndASessionUpdate() = runBlocking {
        upgrade(onText = { ws, t -> if (t.contains("session.update")) ws.send("""{"type":"session.updated"}""") })
        val s = session(RealtimeProviderId.OPENAI, "sk-test-12345678")
        s.connect()
        withTimeout(5_000) { assertEquals(RealtimeEvent.Ready, s.events.first()) }
        assertEquals("wss://api.openai.com/v1/realtime?model=gpt-realtime-2.1", mock.seen.single().replace("https://", "wss://"))
        val req = mock.server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("Bearer sk-test-12345678", req.getHeader("authorization"))
        assertTrue(next().contains("\"session.update\""))
        s.close()
    }

    @Test fun openAiAudioLeavesAsTwentyFourKilohertzAppends() = runBlocking {
        upgrade(onText = { ws, t -> if (t.contains("session.update")) ws.send("""{"type":"session.updated"}""") })
        val s = session(RealtimeProviderId.OPENAI, "sk-test-12345678")
        s.connect()
        withTimeout(5_000) { s.events.first() }
        next() // the session update
        s.sendAudio(ShortArray(1280) { 3 })
        val m = next()
        assertTrue(m.contains("input_audio_buffer.append"))
        val bytes = java.util.Base64.getDecoder().decode(kotlinx.serialization.json.Json.parseToJsonElement(m).let { (it as kotlinx.serialization.json.JsonObject)["audio"]!!.toString().trim('"') })
        assertEquals(3840, bytes.size)
        s.close()
    }

    @Test fun geminiConnectsWithTheKeyInAHeaderNotTheUrlAndSendsSetupFirst() = runBlocking {
        upgrade(onText = { ws, t -> if (t.contains("\"setup\"")) ws.send("""{"setupComplete":{}}""") })
        val s = session(RealtimeProviderId.GEMINI, "AIza-test-key-123456")
        s.connect()
        withTimeout(5_000) { assertEquals(RealtimeEvent.Ready, s.events.first()) }
        assertFalse(mock.seen.single().contains("AIza"))
        assertFalse(mock.seen.single().contains("key="))
        val req = mock.server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("AIza-test-key-123456", req.getHeader("x-goog-api-key"))
        assertTrue(next().startsWith("{\"setup\""))
        s.sendAudio(ShortArray(1280))
        assertTrue(next().contains("audio/pcm;rate=16000"))
        s.close()
    }

    @Test fun geminiBinaryFramesAreReadAsJson() = runBlocking {
        upgrade(onText = { ws, _ -> ws.send(okio.ByteString.of(*"""{"setupComplete":{}}""".toByteArray())) })
        val s = session(RealtimeProviderId.GEMINI, "AIza-test-key-123456")
        s.connect()
        withTimeout(5_000) { assertEquals(RealtimeEvent.Ready, s.events.first()) }
        s.close()
    }

    @Test fun aRejectedHandshakeSaysTheKeyWasNotAcceptedWithoutTheKey() = runBlocking {
        mock.server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"bad key sk-test-12345678"}"""))
        val s = session(RealtimeProviderId.OPENAI, "sk-test-12345678")
        s.connect()
        val last = withTimeout(5_000) { s.events.toList() }.last() as RealtimeEvent.Closed
        assertTrue(last.failed)
        assertTrue(last.message, last.message.contains("did not accept the key"))
        assertFalse(last.message.contains("sk-test"))
    }

    @Test fun aServerErrorThatEchoesTheKeyIsRedacted() = runBlocking {
        val key = "sk-test-echo-12345678"
        upgrade(onText = { ws, _ -> ws.send("""{"type":"error","error":{"message":"invalid key $key (Bearer $key)"}}""") })
        val s = session(RealtimeProviderId.OPENAI, key)
        s.connect()
        val last = withTimeout(5_000) { s.events.toList() }.last() as RealtimeEvent.Closed
        assertTrue(last.failed)
        assertFalse(last.message, last.message.contains(key))
        assertTrue(last.message.contains("[redacted]"))
    }

    @Test fun nothingIsSentBeforeTheProviderIsReady() {
        upgrade()
        val s = session(RealtimeProviderId.OPENAI, "sk-test-12345678")
        s.connect()
        next() // the session update is the only message
        s.sendAudio(ShortArray(1280)); s.sendContext("screen")
        assertNull(got.poll(300, TimeUnit.MILLISECONDS))
        s.close()
    }

    @Test fun withoutConsentForTheHostNoSocketIsOpened() {
        try {
            WsRealtimeSession.create(RealtimeConfig(RealtimeProviderId.OPENAI, key = "sk-test-12345678"), mapOf("openai" to "api.openai.com"), mock.client, "x", true)
            fail()
        } catch (e: ProviderException) {
            assertTrue(e.message!!.contains("api.openai.com"))
            assertFalse(e.message!!.contains("sk-test"))
        }
        assertTrue(mock.seen.isEmpty())
    }

    @Test fun cleartextCannotBeReachedByTheRealtimeClient() = runBlocking {
        val c = RealtimeHttp.client()
        val fail = java.util.concurrent.CompletableFuture<Throwable>()
        c.newWebSocket(okhttp3.Request.Builder().url("ws://localhost:9/x").build(), object : WebSocketListener() {
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { fail.complete(t) }
        })
        assertTrue(fail.get(5, TimeUnit.SECONDS).message!!.contains("Cleartext"))
    }

    @Test fun noMessageCarriesTheKeyInAnySpellingWhateverTheServerEchoes() = runBlocking {
        val rnd = Random(7)
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_.~+/="
        repeat(12) { i ->
            val key = (1..(12 + rnd.nextInt(30))).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
            val spelling = when (i % 4) {
                0 -> key
                1 -> java.net.URLEncoder.encode(key, Charsets.UTF_8)
                2 -> java.util.Base64.getEncoder().encodeToString(key.toByteArray()).trimEnd('=')
                else -> dev.updraft.core.text.jsonQuote(key).trim('"')
            }
            val p = if (i % 2 == 0) RealtimeProviderId.OPENAI else RealtimeProviderId.GEMINI
            val body = if (p == RealtimeProviderId.OPENAI) """{"type":"error","error":{"message":"bad $spelling"}}""" else """{"error":{"message":"bad $spelling"}}"""
            upgrade(onText = { ws, _ -> ws.send(body) })
            val s = session(p, key)
            s.connect()
            val all = withTimeout(5_000) { s.events.toList() }
            for (e in all) if (e is RealtimeEvent.Closed) assertFalse("$p $spelling -> ${e.message}", e.message.contains(spelling) || e.message.contains(key))
            assertTrue(all.last() is RealtimeEvent.Closed)
        }
    }
}
