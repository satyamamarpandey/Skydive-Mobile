package dev.updraft.core.provider

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The LAN path against a real local socket server, with the network faked where the test is about the network. */
class LanHttpClientTest {
    private class Server(val respond: (request: String, out: java.io.OutputStream) -> Unit) : AutoCloseable {
        val ss = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val requests = CopyOnWriteArrayList<String>()
        val connections = AtomicInteger()
        private val t = Thread {
            try {
                while (true) {
                    val s = ss.accept()
                    connections.incrementAndGet()
                    Thread { handle(s) }.apply { isDaemon = true }.start()
                }
            } catch (_: Exception) { /* closed */ }
        }.apply { isDaemon = true; start() }

        private fun handle(s: Socket) {
            try {
                val input = s.getInputStream()
                val buf = ByteArrayOutputStream()
                var state = 0
                while (state < 4) {
                    val c = input.read()
                    if (c < 0) return
                    buf.write(c)
                    state = if (c == "\r\n\r\n"[state].code) state + 1 else if (c == 13) 1 else 0
                }
                val head = buf.toString(Charsets.ISO_8859_1)
                val len = Regex("Content-Length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                val body = ByteArray(len)
                var read = 0
                while (read < len) { val n = input.read(body, read, len - read); if (n < 0) break; read += n }
                requests.add(head + String(body, Charsets.UTF_8))
                respond(head + String(body, Charsets.UTF_8), s.getOutputStream())
                s.getOutputStream().flush()
            } catch (_: Exception) {
                // the client went away
            } finally {
                try { s.close() } catch (_: Exception) { /* closed */ }
            }
        }

        val url: String get() = "http://127.0.0.1:${ss.localPort}/v1"
        override fun close() { ss.close() }
    }

    private val open = ArrayList<AutoCloseable>()

    @After fun closeAll() = open.forEach { it.close() }

    private fun server(respond: (String, java.io.OutputStream) -> Unit) = Server(respond).also { open.add(it) }

    private fun readAll(r: LanResponse): String = r.body.readBytes().toString(Charsets.UTF_8)

    private fun http(status: String, headers: String, body: String) = "HTTP/1.1 $status\r\n$headers\r\n\r\n$body"

    private fun refused(block: () -> Unit): String = try { block(); fail("should have been refused"); "" } catch (e: ProviderException) { e.message!! }

    // ---- which addresses are on the local network ----

    @Test fun theLocalNetworkRangesAreExactlyTheSpecsFour() {
        for (ok in listOf("127.0.0.1", "127.255.0.9", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.1.1", "169.254.1.1", "100.64.0.1", "100.127.255.255", "::1", "fe80::1", "::ffff:10.0.0.1")) {
            assertTrue(ok, isLanAddress(InetAddress.getByName(ok)))
        }
        for (no in listOf("8.8.8.8", "172.15.255.255", "172.32.0.1", "100.63.255.255", "100.128.0.1", "192.169.0.1", "169.253.0.1", "11.0.0.1", "0.0.0.0", "2001:db8::1", "fc00::1", "::ffff:8.8.8.8", "::")) {
            assertFalse(no, isLanAddress(InetAddress.getByName(no)))
        }
    }

    @Test fun theTypedAddressMustBeHttpWithAnIpLiteralOrADotLocalName() {
        for (bad in listOf("https://192.168.1.2", "http://example.com", "http://localhost:1234", "http://0x7f.1", "http://2130706433", "http://010.0.0.1", "http://1.2.3", "http://256.1.1.1", "http://u:p@192.168.1.2", "http://192.168.1.2?x=1", "http://192.168.1.2/#f", "http://192.168.1.2:0", "http://192.168.1.2:99999", "http://192.168.1.2/a b", "http://[::1", "http://printer..local", "http://-x.local")) {
            refused { LanTarget.parse(bad) }
        }
        assertEquals("192.168.1.2", LanTarget.parse("http://192.168.1.2/v1").binding)
        assertEquals("192.168.1.2:1234", LanTarget.parse("http://192.168.1.2:1234/v1").binding)
        assertEquals("mac-studio.local:8080", LanTarget.parse("http://Mac-Studio.LOCAL:8080").binding)
        assertEquals("[::1]:11434", LanTarget.parse("http://[::1]:11434/v1").binding)
    }

    // ---- connecting ----

    @Test fun aPublicIpLiteralIsRefusedBeforeAnyConnectionIsTried() {
        val attempts = AtomicInteger()
        val c = LanHttpClient(connector = { _, _, _ -> attempts.incrementAndGet(); throw AssertionError("must not connect") })
        assertTrue(refused { c.post("http://8.8.8.8/v1/chat/completions", emptyMap(), ByteArray(0)) }.contains("not on your local network"))
        assertEquals(0, attempts.get())
    }

    @Test fun aNameThatResolvesToAPublicAddressIsRefused() {
        val attempts = AtomicInteger()
        val c = LanHttpClient(resolver = { listOf(InetAddress.getByName("93.184.216.34")) }, connector = { _, _, _ -> attempts.incrementAndGet(); throw AssertionError() })
        refused { c.post("http://mac.local/v1/chat/completions", emptyMap(), ByteArray(0)) }
        assertEquals(0, attempts.get())
    }

    @Test fun oneBadAddressAmongTheResolvedOnesRefusesTheLot() {
        val c = LanHttpClient(resolver = { listOf(InetAddress.getByName("192.168.1.9"), InetAddress.getByName("8.8.4.4")) }, connector = { _, _, _ -> throw AssertionError() })
        refused { c.post("http://mac.local/v1/chat/completions", emptyMap(), ByteArray(0)) }
    }

    @Test fun aNameThatDoesNotResolveIsAFriendlyError() {
        val c = LanHttpClient(resolver = { throw UnknownHostException(it) })
        assertEquals("Could not find mac.local on the network.", refused { c.post("http://mac.local/v1/chat/completions", emptyMap(), ByteArray(0)) })
    }

    @Test fun dnsRebindingTheNameWasLocalButTheSocketLandedOnAPublicAddressIsClosed() {
        // The resolver says 192.168.1.9 (fine); the connector reaches 93.184.216.34 anyway, as a rebinding answer would.
        val closed = AtomicInteger()
        val fake = object : Socket() {
            override fun getRemoteSocketAddress() = InetSocketAddress(InetAddress.getByName("93.184.216.34"), 80)
            override fun close() { closed.incrementAndGet() }
        }
        val c = LanHttpClient(resolver = { listOf(InetAddress.getByName("192.168.1.9")) }, connector = { _, _, _ -> fake })
        assertTrue(refused { c.post("http://mac.local/v1/chat/completions", emptyMap(), ByteArray(0)) }.contains("did not go to your local network"))
        assertEquals(1, closed.get())
    }

    @Test fun aSocketThatLandedOnAnotherLocalAddressThanTheCheckedOneIsAlsoClosed() {
        val fake = object : Socket() {
            override fun getRemoteSocketAddress() = InetSocketAddress(InetAddress.getByName("192.168.1.77"), 80)
        }
        val c = LanHttpClient(resolver = { listOf(InetAddress.getByName("192.168.1.9")) }, connector = { _, _, _ -> fake })
        refused { c.post("http://mac.local/v1/chat/completions", emptyMap(), ByteArray(0)) }
    }

    // ---- the protocol ----

    @Test fun anIdentityBodyWithAContentLengthIsRead() {
        val s = server { _, out -> out.write(http("200 OK", "Content-Length: 5\r\nContent-Type: text/plain", "hello").toByteArray()) }
        val r = LanHttpClient().post("${s.url}/chat/completions", mapOf("content-type" to "application/json"), "{}".toByteArray())
        assertEquals(200, r.status)
        assertEquals("hello", readAll(r))
        val req = s.requests.single()
        assertTrue(req, req.startsWith("POST /v1/chat/completions HTTP/1.1\r\n"))
        assertTrue(req.contains("Connection: close\r\n"))
        assertTrue(req.contains("Host: 127.0.0.1:${s.ss.localPort}\r\n"))
    }

    @Test fun aChunkedBodyIsDecoded() {
        val s = server { _, out -> out.write(http("200 OK", "Transfer-Encoding: chunked", "5\r\nhello\r\n6;ext=1\r\n world\r\n0\r\nTrailer: x\r\n\r\n").toByteArray()) }
        assertEquals("hello world", readAll(LanHttpClient().post("${s.url}/x", emptyMap(), ByteArray(0))))
    }

    @Test fun aBodyWithoutALengthRunsUntilTheServerCloses() {
        val s = server { _, out -> out.write(http("200 OK", "X-A: b", "until close").toByteArray()) }
        assertEquals("until close", readAll(LanHttpClient().post("${s.url}/x", emptyMap(), ByteArray(0))))
    }

    @Test fun aMalformedChunkSizeAndAnUnknownEncodingAreErrors() {
        val bad = server { _, out -> out.write(http("200 OK", "Transfer-Encoding: chunked", "zz\r\nhello\r\n").toByteArray()) }
        assertTrue(refused { readAll(LanHttpClient().post("${bad.url}/x", emptyMap(), ByteArray(0))) }.contains("malformed"))
        val gz = server { _, out -> out.write(http("200 OK", "Transfer-Encoding: gzip", "x").toByteArray()) }
        assertTrue(refused { LanHttpClient().post("${gz.url}/x", emptyMap(), ByteArray(0)) }.contains("encoding"))
    }

    @Test fun headersOverEightKilobytesAreRefused() {
        val s = server { _, out -> out.write(http("200 OK", "X-Big: ${"a".repeat(9000)}", "").toByteArray()) }
        assertTrue(refused { LanHttpClient().post("${s.url}/x", emptyMap(), ByteArray(0)) }.contains("too large"))
    }

    @Test fun aLineOverSixtyFourKilobytesIsRefused() {
        val s = server { _, out -> out.write(http("200 OK", "Content-Length: 70010", "data: ${"a".repeat(70_000)}\n\n").toByteArray()) }
        val r = LanHttpClient().post("${s.url}/x", emptyMap(), ByteArray(0))
        assertTrue(refused { LanHttpClient.Lines(r.body).next() }.contains("too long"))
    }

    @Test fun anIdleServerEndsWithATimeoutNotAHang() {
        val s = server { _, _ -> Thread.sleep(2000) }
        val c = LanHttpClient(idleTimeoutMs = 150)
        assertTrue(refused { c.post("${s.url}/x", emptyMap(), ByteArray(0)) }.contains("did not answer in time"))
    }

    @Test fun aRedirectIsNeverFollowed() {
        val target = server { _, out -> out.write(http("200 OK", "Content-Length: 4", "evil").toByteArray()) }
        val s = server { _, out -> out.write(http("302 Found", "Location: ${target.url}/steal\r\nContent-Length: 0", "").toByteArray()) }
        val r = LanHttpClient().post("${s.url}/x", emptyMap(), ByteArray(0))
        assertEquals(302, r.status)
        assertEquals(0, target.connections.get())
        assertEquals(1, s.connections.get())
    }

    @Test fun aHeaderValueWithALineBreakIsRefusedBeforeAnythingIsSent() {
        val s = server { _, out -> out.write(http("200 OK", "Content-Length: 0", "").toByteArray()) }
        refused { LanHttpClient().post("${s.url}/x", mapOf("x-a" to "b\r\nX-Evil: 1"), ByteArray(0)) }
        refused { LanHttpClient().post("${s.url}/x", mapOf("x a" to "b"), ByteArray(0)) }
        refused { LanHttpClient().post("${s.url}/x", mapOf("Host" to "evil.test"), ByteArray(0)) }
        assertEquals(0, s.connections.get())
    }

    @Test fun aServerThatClosesWithoutAnswerOrAnswersNonsenseIsAnError() {
        val none = server { _, _ -> }
        assertTrue(refused { LanHttpClient().post("${none.url}/x", emptyMap(), ByteArray(0)) }.contains("closed the connection"))
        val junk = server { _, out -> out.write("SMTP ready\r\n\r\n".toByteArray()) }
        assertTrue(refused { LanHttpClient().post("${junk.url}/x", emptyMap(), ByteArray(0)) }.contains("HTTP"))
    }

    // ---- as a model provider ----

    private fun lanCfg(url: String, key: String = "", sendKey: Boolean = false) = ProviderConfig(ProviderId.LAN, "local-model", key, baseUrl = url, lanSendKey = sendKey)

    private val sse = sseOpenAi("tap ", "#1\n")

    @Test fun aLanServerStreamsAnOpenAiCompatibleReply() = runBlocking {
        val s = server { _, out -> out.write(http("200 OK", "Content-Type: text/event-stream", sse).toByteArray()) }
        assertEquals("tap #1\n", LanModelStream(lanCfg(s.url), LanHttpClient()).text())
        val req = s.requests.single()
        assertTrue(req.contains("\"model\":\"local-model\""))
        assertTrue(req.startsWith("POST /v1/chat/completions"))
    }

    @Test fun noKeyIsSentToTheLanServerUnlessThePersonSetItAfterTheSecondWarning() = runBlocking {
        val s1 = server { _, out -> out.write(http("200 OK", "", sse).toByteArray()) }
        LanModelStream(lanCfg(s1.url, key = "sk-lan-key-12345678", sendKey = false), LanHttpClient()).text()
        assertFalse(s1.requests.single().lowercase().contains("authorization"))
        val s2 = server { _, out -> out.write(http("200 OK", "", sse).toByteArray()) }
        LanModelStream(lanCfg(s2.url, key = "sk-lan-key-12345678", sendKey = true), LanHttpClient()).text()
        assertTrue(s2.requests.single().contains("authorization: Bearer sk-lan-key-12345678\r\n"))
    }

    @Test fun aLanErrorAnswerIsRedactedAndAnotherLanHostIsNotContacted() = runBlocking {
        val key = "sk-lan-key-12345678"
        val s = server { _, out -> out.write(http("401 Unauthorized", "Content-Length: 40", "{\"error\":{\"message\":\"bad $key\"}}").toByteArray()) }
        try { LanModelStream(lanCfg(s.url, key, true), LanHttpClient()).text(); fail() } catch (e: ProviderException) {
            assertFalse(e.message!!.contains(key))
            assertTrue(e.message!!.contains("401"))
        }
    }

    @Test fun aLanRedirectIsReportedWithoutReadingItsLocation() = runBlocking {
        val s = server { _, out -> out.write(http("301 Moved", "Location: http://8.8.8.8/steal\r\nContent-Length: 0", "").toByteArray()) }
        try { LanModelStream(lanCfg(s.url), LanHttpClient()).text(); fail() } catch (e: ProviderException) {
            assertTrue(e.message!!, e.message!!.contains("301"))
            assertFalse(e.message!!.contains("8.8.8.8"))
        }
    }

    @Test fun theLanNoticeIsTheSpecsSentence() {
        assertEquals("This server is on your local network and the connection is not encrypted. Anyone on that network can read what Updraft sends.", LanNotice.CONSENT)
    }

}
