package dev.updraft.core.realtime

import dev.updraft.core.driver.Frame
import dev.updraft.core.provider.ProviderException
import dev.updraft.core.provider.redact
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * One live conversation with a realtime provider (spec 4.9). Audio in is 16 kHz mono PCM16 (the hub's format); the session converts to what the
 * provider wants. Nothing here touches storage. Every message that leaves is built from [RealtimeProtocol]; every failure is redacted.
 */
interface RealtimeSession {
    val events: Flow<RealtimeEvent>

    /** Opens the connection. Never blocks; the first event is [RealtimeEvent.Ready] or [RealtimeEvent.Closed]. */
    fun connect()

    /** One frame of 16 kHz PCM16. Dropped until the provider is ready, and when the socket is backed up. */
    fun sendAudio(frame: ShortArray)
    fun sendContext(text: String)
    fun sendFrame(frame: Frame): Boolean
    fun sendToolResult(callId: String, name: String, output: String)

    /** Asks the provider to stop the response it is generating (barge-in by stop word, touch or Stop). */
    fun cancelResponse()
    fun close()
}

/** 16 kHz to 24 kHz by linear interpolation (3 output samples for 2 input), for providers that take 24 kHz. Same rate is a copy. */
internal object Pcm {
    fun resample(src: ShortArray, from: Int, to: Int): ShortArray {
        if (from == to) return src
        val n = (src.size.toLong() * to / from).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val pos = i.toDouble() * from / to
            val a = pos.toInt().coerceAtMost(src.size - 1)
            val b = (a + 1).coerceAtMost(src.size - 1)
            val f = pos - a
            out[i] = (src[a] * (1 - f) + src[b] * f).toInt().toShort()
        }
        return out
    }

    fun bytes(s: ShortArray): ByteArray {
        val b = ByteArray(s.size * 2)
        for (i in s.indices) { b[2 * i] = (s[i].toInt() and 0xff).toByte(); b[2 * i + 1] = (s[i].toInt() shr 8).toByte() }
        return b
    }
}

/**
 * The OkHttp implementation. The connection goes to the one host consent was given for ([RealtimeConsent]); [create] refuses without it. The
 * client is the TLS-only hosted client, so a `ws://` address cannot be reached at all.
 */
class WsRealtimeSession internal constructor(
    private val cfg: RealtimeConfig,
    private val endpoint: RealtimeEndpoint,
    private val protocol: RealtimeProtocol,
    private val client: OkHttpClient,
    private val instructions: String,
    private val withAct: Boolean,
) : RealtimeSession {
    private val channel = Channel<RealtimeEvent>(Channel.UNLIMITED)
    override val events: Flow<RealtimeEvent> = channel.receiveAsFlow()
    private val closed = AtomicBoolean(false)
    @Volatile private var ready = false
    @Volatile private var socket: WebSocket? = null

    private fun fail(m: String): String = redact(m, cfg.key)

    private fun finish(message: String, failed: Boolean, unreachable: Boolean = false) {
        if (closed.compareAndSet(false, true)) {
            ready = false
            channel.trySend(RealtimeEvent.Closed(fail(message), failed, unreachable))
            channel.close()
        }
    }

    override fun connect() {
        val b = Request.Builder().url(endpoint.url)
        when (protocol.spec.key) {
            KeyPlacement.AUTHORIZATION_BEARER -> b.header("Authorization", "Bearer ${cfg.key}")
            KeyPlacement.GOOGLE_API_KEY_HEADER -> b.header("x-goog-api-key", cfg.key)
        }
        socket = client.newWebSocket(b.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                for (m in protocol.opening(endpoint.model, instructions, withAct)) webSocket.send(m)
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                finish(if (code == 1000) "The conversation ended." else "${endpoint.host} closed the connection ($code).", code != 1000)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = finish("The conversation ended.", false)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                response?.close()
                finish(
                    when {
                        code == 401 || code == 403 -> "${endpoint.host} did not accept the key."
                        code != null -> "${endpoint.host} refused the connection ($code)."
                        t is javax.net.ssl.SSLException -> "The secure connection to ${endpoint.host} could not be made."
                        t is IOException -> "Could not reach ${endpoint.host}."
                        else -> "The connection to ${endpoint.host} failed."
                    },
                    true,
                    unreachable = code == null && (t is IOException || t is javax.net.ssl.SSLException),
                )
            }
        })
    }

    private fun handle(raw: String) {
        if (closed.get()) return
        for (e in protocol.parse(raw)) {
            when (e) {
                RealtimeEvent.Ready -> { ready = true; channel.trySend(e) }
                is RealtimeEvent.Closed -> finish(e.message, e.failed)
                else -> channel.trySend(e)
            }
        }
    }

    private fun send(m: String?): Boolean {
        val s = socket ?: return false
        return m != null && !closed.get() && s.send(m)
    }

    override fun sendAudio(frame: ShortArray) {
        val s = socket ?: return
        if (!ready || s.queueSize() > MAX_QUEUE_BYTES) return
        send(protocol.audio(Pcm.bytes(Pcm.resample(frame, 16_000, protocol.spec.inputRate))))
    }

    override fun sendContext(text: String) { if (ready) send(protocol.context(text)) }

    override fun sendFrame(frame: Frame): Boolean = ready && send(protocol.image(frame))

    override fun sendToolResult(callId: String, name: String, output: String) {
        if (ready) for (m in protocol.toolResult(callId, name, output)) send(m)
    }

    override fun cancelResponse() { if (ready) send(protocol.cancel()) }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            ready = false
            socket?.close(1000, null)
            channel.close()
        }
    }

    companion object {
        const val MAX_QUEUE_BYTES = 1_000_000L

        /** Refuses without consent for the exact host (a different host asks again) or with a key or model the rules refuse. */
        fun create(
            cfg: RealtimeConfig,
            consented: Map<String, String>,
            client: OkHttpClient,
            instructions: String,
            withAct: Boolean,
        ): WsRealtimeSession {
            val spec = RealtimeCatalog.spec(cfg.provider)
            if (!RealtimeConsent.isGiven(consented, cfg.provider)) throw ProviderException("You have not agreed to stream your voice and screen text to ${spec.host} yet.")
            val ep = try { RealtimeEndpoints.resolve(cfg) } catch (e: ProviderException) { throw ProviderException(redact(e.message, cfg.key)) }
            return WsRealtimeSession(cfg, ep, protocolFor(spec), client, instructions, withAct)
        }
    }
}

/** The hosted client with a socket's timeouts: no read timeout (a quiet moment is not a failure; the controller owns the idle limit) and a ping. */
object RealtimeHttp {
    fun client(tls: dev.updraft.core.provider.TlsOverride? = null): OkHttpClient =
        dev.updraft.core.provider.HostedHttp.client(tls).newBuilder()
            .readTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
            .pingInterval(20, java.util.concurrent.TimeUnit.SECONDS)
            .build()
}
