package dev.updraft.core.realtime

import dev.updraft.core.driver.Frame
import dev.updraft.core.provider.TestTls
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer

class FakeSession : RealtimeSession {
    private val ch = Channel<RealtimeEvent>(Channel.UNLIMITED)
    override val events: Flow<RealtimeEvent> = ch.receiveAsFlow()
    var connects = 0
    var closes = 0
    val audio = ArrayList<Int>()
    val contexts = ArrayList<String>()
    val frames = ArrayList<Frame>()
    val results = ArrayList<Triple<String, String, String>>()
    var cancels = 0
    override fun connect() { connects++ }
    override fun sendAudio(frame: ShortArray) { audio.add(frame.size) }
    override fun sendContext(text: String) { contexts.add(text) }
    override fun sendFrame(frame: Frame): Boolean { frames.add(frame); return true }
    override fun sendToolResult(callId: String, name: String, output: String) { results.add(Triple(callId, name, output)) }
    override fun cancelResponse() { cancels++ }
    override fun close() { closes++ }
    fun emit(e: RealtimeEvent) { ch.trySend(e) }
}

class FakePlayer : RealtimePlayer {
    val played = ArrayList<ByteArray>()
    var flushes = 0
    var isPlaying = false
    private var cb: (() -> Unit)? = null
    override fun play(pcm: ByteArray) { played.add(pcm); isPlaying = true }
    override fun flush() { flushes++; isPlaying = false }
    override fun playing() = isPlaying
    override fun onDrained(cb: (() -> Unit)?) { this.cb = cb }
    fun drain() { isPlaying = false; cb?.invoke() }
}

/** A TLS MockWebServer for sockets, and a client whose handshakes are redirected to it. `seen` is the URL the app asked for. */
class MockRealtime : AutoCloseable {
    val server = MockWebServer().also { it.useHttps(TestTls.serverContext.socketFactory, false); it.start() }
    val seen = ArrayList<String>()
    private val redirect = Interceptor { chain ->
        val r = chain.request()
        seen.add(r.url.toString())
        chain.proceed(r.newBuilder().url(r.url.newBuilder().scheme("https").host("localhost").port(server.port).build()).build())
    }
    val client: OkHttpClient = RealtimeHttp.client(TestTls.override).newBuilder().addInterceptor(redirect).build()
    override fun close() { server.shutdown() }
}

fun consentFor(p: RealtimeProviderId): Map<String, String> = mapOf(RealtimeConsent.key(p) to RealtimeConsent.hostOf(p))
