package dev.updraft.core.provider

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource

/** Test-only: a TLS setup that trusts a test server's certificate. Production never passes one (system trust anchors only). */
class TlsOverride(val socketFactory: SSLSocketFactory, val trustManager: X509TrustManager)

/**
 * The one OkHttp client for hosted providers (docs/NATIVE-APPS-SPEC.md 4.10): modern TLS only (so a cleartext connection cannot
 * be made at all), no redirect is followed, no certificate pinning (BYO-key endpoints rotate), and an interceptor that refuses any
 * URL that is not https before it reaches the network. Connections to one host are reused (HTTP/2 where the server offers it).
 */
object HostedHttp {
    class HttpsOnly : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            if (!chain.request().url.isHttps) throw IOException("Cleartext requests are not allowed.")
            return chain.proceed(chain.request())
        }
    }

    fun client(tls: TlsOverride? = null): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(HttpsOnly())
        if (tls != null) b.sslSocketFactory(tls.socketFactory, tls.trustManager)
        return b.build()
    }
}

/** provider:model pairs whose speed hints a server rejected (HTTP 400) in this session. One per app run, not global. */
class HintMemory {
    private val rejected = HashSet<String>()

    @Synchronized fun isRejected(key: String) = key in rejected

    @Synchronized fun reject(key: String) { rejected.add(key) }
}

/** One piece of a reply, or the reason it stopped. Errors travel as data so that they reach the collector after every chunk before them. */
internal sealed interface Piece {
    data class Text(val text: String) : Piece
    data class Fail(val error: ProviderException) : Piece
}

/**
 * A reply stream whose producer never fails: whatever it throws is delivered, in order, after the chunks that came before it, and
 * is thrown in the collector's own coroutine. (A failing `channelFlow` producer would cancel the collector in the middle of a
 * command and could drop chunks that were already sent.)
 */
internal fun pieces(io: CoroutineDispatcher, block: suspend ProducerScope<Piece>.() -> Unit): Flow<String> =
    channelFlow {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderException) {
            send(Piece.Fail(e))
        } catch (e: Throwable) {
            send(Piece.Fail(ProviderException("The request failed.")))
        }
    }.flowOn(io).map { p ->
        when (p) {
            is Piece.Text -> p.text
            is Piece.Fail -> throw ProviderException(p.error.message ?: "The request failed.")
        }
    }

internal const val MAX_LINE_BYTES = 1_048_576L
private const val MAX_ERROR_BYTES = 4096L

/** The next line (without its terminator), null at the end of the stream; a line over [MAX_LINE_BYTES] is an error. */
internal fun nextLine(source: BufferedSource): String? {
    val nl = source.indexOf('\n'.code.toByte(), 0, MAX_LINE_BYTES + 1)
    if (nl >= 0) {
        val line = source.readUtf8(nl)
        source.skip(1)
        return line.removeSuffix("\r")
    }
    if (source.exhausted()) return null
    if (source.buffer.size > MAX_LINE_BYTES) throw ProviderException("The server sent a line that is too long.")
    return source.readUtf8().removeSuffix("\r").ifEmpty { null }
}

/**
 * Streams one reply from a hosted provider over HTTPS. Every failure becomes a [ProviderException] whose message was passed
 * through [redact] and has no cause, so no thrown message and no stack trace carries the key (A12, I13).
 */
class HostedModelStream(
    private val cfg: ProviderConfig,
    private val client: OkHttpClient,
    private val hints: HintMemory = HintMemory(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ModelStream {

    private fun fail(message: String): ProviderException = ProviderException(redact(message, cfg.key))

    override fun stream(req: ModelRequest): Flow<String> = pieces(io) {
        var current: Call? = null
        // Cancelling the collector must stop a blocked read: the watcher cancels the call from its own coroutine.
        val watcher = launch { try { awaitCancellation() } finally { current?.cancel() } }
        val family = Catalog.spec(cfg.provider).family
        val call: Call
        val response: Response
        val source: BufferedSource
        val host: String
        try {
            val endpoint = HostRules.resolve(cfg)
            host = endpoint.host
            val wire = Requests.build(cfg, endpoint, req)
            val use = wire.hints.isNotEmpty() && !hints.isRejected(wire.hintKey)
            var c = newCall(wire, withHints(wire.body, if (use) wire.hints else null))
            current = c
            var r = c.execute()
            if (use && r.code == 400) {
                hints.reject(wire.hintKey)
                r.close()
                c = newCall(wire, wire.body)
                current = c
                r = c.execute()
            }
            call = c
            response = r
            if (!r.isSuccessful) {
                val text = r.body.source().let { s -> s.request(MAX_ERROR_BYTES); s.buffer.readUtf8(minOf(s.buffer.size, MAX_ERROR_BYTES)) }
                val code = r.code
                r.close()
                throw ProviderException(failureMessage(host, code, text, cfg.key))
            }
            source = r.body.source()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderException) {
            throw fail(e.message ?: "")
        } catch (e: Throwable) {
            throw fail(networkMessage(e, cfg))
        }
        try {
            val sse = SseParser()
            while (true) {
                val line = try { nextLine(source) } catch (e: CancellationException) { throw e } catch (e: ProviderException) { throw fail(e.message ?: "") } catch (e: Throwable) { throw fail(networkMessage(e, cfg, host)) }
                val payload = if (line == null) sse.finish() else sse.feedLine(line)
                if (payload != null) {
                    when (val ev = StreamParser.parse(family, payload)) {
                        is StreamEvent.Text -> send(Piece.Text(ev.text))
                        is StreamEvent.Failure -> throw fail(ev.message)
                        StreamEvent.Done -> return@pieces
                        StreamEvent.Ignore -> Unit
                    }
                }
                if (line == null) break
            }
        } finally {
            response.close()
            call.cancel()
            watcher.cancel()
        }
    }

    private fun newCall(wire: WireRequest, body: JsonObject): Call {
        val b = Request.Builder().url(wire.url)
        for ((k, v) in wire.headers) b.header(k, v)
        b.post(body.toString().toRequestBody("application/json".toMediaType()))
        return client.newCall(b.build())
    }
}

internal fun networkMessage(e: Throwable, cfg: ProviderConfig, host: String? = null): String {
    val where = host ?: runCatching { HostRules.resolve(cfg).host }.getOrDefault("the server")
    return when (e) {
        is InterruptedIOException -> "$where did not answer in time."
        is javax.net.ssl.SSLException -> "The secure connection to $where could not be made."
        is IOException -> "Could not reach $where."
        else -> "The request to $where failed."
    }
}

/**
 * Connection warm-up (P1-8): when listening starts, open the connection to the hosted provider so the real request skips the DNS,
 * TCP and TLS round trips. The request carries no key and no custom header. At most once a minute per host; never for the
 * demo or a LAN server, without consent for that exact host, or on a metered "data saver" connection.
 */
class Warmup(private val client: OkHttpClient, private val now: () -> Long = System::currentTimeMillis, private val minGapMs: Long = 60_000) {
    private val last = HashMap<String, Long>()

    @Synchronized
    fun warm(cfg: ProviderConfig, consentedHost: String?, dataSaver: Boolean = false): Boolean {
        if (cfg.provider == ProviderId.DEMO || cfg.provider == ProviderId.LAN) return false
        val ep = try { HostRules.resolve(cfg) } catch (_: ProviderException) { return false }
        if (consentedHost == null || consentedHost != ep.host || dataSaver) return false
        val t = now()
        val prev = last[ep.host]
        if (prev != null && t - prev < minGapMs) return false
        last[ep.host] = t
        try {
            val request = Request.Builder().url("${ep.base}/models").get().build()
            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {}
                override fun onResponse(call: Call, response: Response) { response.close() }
            })
        } catch (_: Exception) {
            // a warm-up never fails the caller
        }
        return true
    }
}

/** Consent binding (I7): the person agrees to one host per provider; a different host asks again. */
object Consent {
    /** The host string consent is bound to for this configuration, or null when the configuration has no valid address. */
    fun hostOf(cfg: ProviderConfig): String? = if (cfg.provider == ProviderId.DEMO) null else try { HostRules.resolve(cfg).host } catch (_: ProviderException) { null }

    fun isGiven(consented: Map<String, String>, cfg: ProviderConfig): Boolean {
        val host = hostOf(cfg) ?: return cfg.provider == ProviderId.DEMO
        return consented[cfg.provider.id] == host
    }
}

/** What a provider path may be asked to do, with consent checked first. */
object ModelStreams {
    fun create(cfg: ProviderConfig, consented: Map<String, String>, hosted: OkHttpClient, lan: LanHttpClient, hints: HintMemory = HintMemory()): ModelStream {
        if (cfg.provider != ProviderId.DEMO && !Consent.isGiven(consented, cfg)) throw ProviderException("You have not agreed to send requests to this server yet.")
        return when (cfg.provider) {
            ProviderId.DEMO -> throw ProviderException("The demo provider is scripted by the app, not by the network.")
            ProviderId.LAN -> LanModelStream(cfg, lan, hints)
            else -> HostedModelStream(cfg, hosted, hints)
        }
    }
}
