package dev.updraft.core.provider

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** The words the consent sheet and the key field show for a LAN server (docs/NATIVE-APPS-SPEC.md 4.10). */
object LanNotice {
    const val CONSENT = "This server is on your local network and the connection is not encrypted. Anyone on that network can read what Updraft sends."
    const val KEY_WARNING = "Sending a key to this server is not encrypted. Anyone on that network can read it. Only do this for a key that works nowhere else."
}

/** A typed `http://` address of a server on the local network, checked for shape only; [LanHttpClient] checks the addresses. */
class LanTarget private constructor(val host: String, val port: Int, val path: String, val literal: InetAddress?) {
    /** What consent is bound to. */
    val binding: String get() = (if (host.contains(':')) "[$host]" else host) + if (port == 80) "" else ":$port"

    companion object {
        private val IPV4 = Regex("^(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})$")
        private val LOCAL_NAME = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*\\.local$")
        private val IPV6_CHARS = Regex("^[0-9a-fA-F:.]+$")
        private val PATH = Regex("^(/[A-Za-z0-9._~%-]*)*$")

        /** The shape rules: `http` only, no user name, no query or fragment, host an IP literal or a `.local` name, a sane port. */
        fun parse(typed: String): LanTarget {
            val s = typed.trim()
            if (!s.startsWith("http://", ignoreCase = true)) throw ProviderException("A local network server address must start with http://")
            if (s.any { it.code < 0x21 || it.code > 0x7e }) throw ProviderException("That server address contains characters that are not allowed.")
            var rest = s.substring(7)
            val slash = rest.indexOf('/')
            val authority = if (slash >= 0) rest.substring(0, slash) else rest
            val path = (if (slash >= 0) rest.substring(slash) else "").trimEnd('/')
            if (authority.contains('@')) throw ProviderException("The address must not contain a user name or password.")
            if (path.contains('?') || path.contains('#') || authority.contains('?') || authority.contains('#')) throw ProviderException("The address must not contain a query or a fragment.")
            if (!PATH.matches(path)) throw ProviderException("That server address contains characters that are not allowed.")
            val host: String
            var portText: String? = null
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close < 0) throw ProviderException("That server address is not valid.")
                host = authority.substring(1, close)
                val after = authority.substring(close + 1)
                if (after.isNotEmpty()) { if (!after.startsWith(":")) throw ProviderException("That server address is not valid."); portText = after.substring(1) }
            } else {
                val colon = authority.lastIndexOf(':')
                if (colon >= 0) { host = authority.substring(0, colon); portText = authority.substring(colon + 1) } else host = authority
            }
            val port = if (portText == null) 80 else portText.takeIf { it.isNotEmpty() && it.length <= 5 && it.all { c -> c in '0'..'9' } }?.toInt()?.takeIf { it in 1..65535 }
                ?: throw ProviderException("That server address has an invalid port.")
            val lower = host.lowercase(Locale.ROOT)
            val literal: InetAddress? = when {
                IPV4.matches(host) && host.split('.').all { it.toInt() in 0..255 } -> InetAddress.getByName(host)
                host.contains(':') && IPV6_CHARS.matches(host) -> try { InetAddress.getByName(host) } catch (_: UnknownHostException) { throw ProviderException("That server address is not valid.") }
                LOCAL_NAME.matches(lower) && lower.length <= 253 -> null
                else -> throw ProviderException("Use the server's IP address or its .local name.")
            }
            return LanTarget(if (literal != null) host else lower, port, path, literal)
        }
    }
}

/** What the local network path accepts: loopback, RFC 1918, link-local and 100.64.0.0/10 (the spec's list, nothing wider). */
fun isLanAddress(a: InetAddress): Boolean = when (a) {
    is Inet4Address -> {
        val b = a.address.map { it.toInt() and 0xff }
        b[0] == 127 || b[0] == 10 || (b[0] == 172 && b[1] in 16..31) || (b[0] == 192 && b[1] == 168) ||
            (b[0] == 169 && b[1] == 254) || (b[0] == 100 && b[1] in 64..127)
    }
    is Inet6Address -> {
        val b = a.address.map { it.toInt() and 0xff }
        a.isLoopbackAddress || (b[0] == 0xfe && (b[1] and 0xc0) == 0x80)
    }
    else -> false
}

class LanResponse(val status: Int, val headers: Map<String, String>, val body: InputStream, private val socket: Socket) : AutoCloseable {
    override fun close() { try { socket.close() } catch (_: IOException) { /* already closed */ } }
}

private const val MAX_HEADER_BYTES = 8 * 1024
private const val MAX_LINE = 64 * 1024
private const val MAX_BODY = 32L * 1024 * 1024

/**
 * A minimal HTTP/1.1 client over a plain socket, used for LAN model servers and for nothing else (N14). The app's network
 * security config stays TLS-only. POST, `Connection: close`, identity or chunked bodies, an 8 KB header limit, a 64 KB line
 * limit and a 60 s idle timeout. Before connecting: the host is an IP literal or a `.local` name and every address it resolves to
 * is a local-network address. After connecting: the socket's remote address is checked again (DNS rebinding). No redirect is
 * followed. [resolver] and [connector] exist so tests can stand in the network.
 */
class LanHttpClient(
    private val resolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val connector: (InetAddress, Int, Int) -> Socket = { addr, port, timeout -> Socket().also { it.connect(InetSocketAddress(addr, port), timeout) } },
    private val idleTimeoutMs: Int = 60_000,
    private val connectTimeoutMs: Int = 5_000,
) {
    fun post(url: String, headers: Map<String, String>, body: ByteArray): LanResponse {
        val target = LanTarget.parse(url)
        val addresses = target.literal?.let { listOf(it) } ?: try {
            resolver(target.host)
        } catch (_: UnknownHostException) {
            throw ProviderException("Could not find ${target.host} on the network.")
        }
        if (addresses.isEmpty()) throw ProviderException("Could not find ${target.host} on the network.")
        if (!addresses.all { isLanAddress(it) }) throw ProviderException("${target.host} is not on your local network, so Updraft will not connect.")
        val chosen = addresses.first()
        val head = requestHead(target, headers, body.size) // validated before anything is sent or connected
        val socket = try {
            connector(chosen, target.port, connectTimeoutMs)
        } catch (e: IOException) {
            throw ProviderException(if (e is InterruptedIOException) "${target.binding} did not answer in time." else "Could not reach ${target.binding}.")
        }
        try {
            // DNS rebinding: whatever the name said, the peer must be a local address, and the one we chose.
            val remote = (socket.remoteSocketAddress as? InetSocketAddress)?.address
            if (remote == null || !isLanAddress(remote) || remote != chosen) throw ProviderException("The connection did not go to your local network, so it was closed.")
            socket.soTimeout = idleTimeoutMs
            val out = socket.getOutputStream()
            out.write(head.toByteArray(Charsets.ISO_8859_1))
            out.write(body)
            out.flush()
            return readResponse(socket)
        } catch (e: ProviderException) {
            socket.close()
            throw e
        } catch (e: IOException) {
            socket.close()
            throw ProviderException(if (e is InterruptedIOException) "${target.binding} did not answer in time." else "Could not talk to ${target.binding}.")
        }
    }

    private val tokenChars = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$")

    private fun requestHead(t: LanTarget, headers: Map<String, String>, length: Int): String {
        val hostHeader = if (t.port == 80) (if (t.host.contains(':')) "[${t.host}]" else t.host) else t.binding
        val b = StringBuilder()
        b.append("POST ").append(t.path.ifEmpty { "/" }).append(" HTTP/1.1\r\n")
        b.append("Host: ").append(hostHeader).append("\r\n")
        b.append("Connection: close\r\n")
        b.append("Content-Length: ").append(length).append("\r\n")
        for ((k, v) in headers) {
            if (!tokenChars.matches(k) || k.equals("host", true) || k.equals("content-length", true) || k.equals("connection", true) || k.equals("transfer-encoding", true)) throw ProviderException("A request header is not allowed.")
            if (v.any { it == '\r' || it == '\n' || it.code == 0 || it.code > 0xff }) throw ProviderException("A request header is not allowed.")
            b.append(k).append(": ").append(v).append("\r\n")
        }
        return b.append("\r\n").toString()
    }

    private fun readResponse(socket: Socket): LanResponse {
        val raw = java.io.BufferedInputStream(socket.getInputStream(), 8192)
        val head = ByteArrayOutputStream()
        var matched = 0
        val pattern = byteArrayOf(13, 10, 13, 10)
        while (matched < 4) {
            val c = raw.read()
            if (c < 0) throw ProviderException("The server closed the connection without answering.")
            head.write(c)
            if (head.size() > MAX_HEADER_BYTES) throw ProviderException("The server's answer has headers that are too large.")
            matched = if (c == pattern[matched].toInt()) matched + 1 else if (c == 13) 1 else 0
        }
        val lines = head.toString(Charsets.ISO_8859_1).split("\r\n").filter { it.isNotEmpty() }
        val status = Regex("^HTTP/1\\.[01] (\\d{3})(?: .*)?$").matchEntire(lines.firstOrNull() ?: "")?.groupValues?.get(1)?.toInt()
            ?: throw ProviderException("The server did not answer with HTTP.")
        val hdrs = LinkedHashMap<String, String>()
        for (l in lines.drop(1)) {
            val i = l.indexOf(':')
            if (i <= 0) throw ProviderException("The server's answer is malformed.")
            hdrs[l.substring(0, i).trim().lowercase(Locale.ROOT)] = l.substring(i + 1).trim()
        }
        val te = hdrs["transfer-encoding"]?.lowercase(Locale.ROOT)
        val len = hdrs["content-length"]?.toLongOrNull()
        val body: InputStream = when {
            te != null && te != "identity" -> if (te == "chunked") ChunkedStream(raw) else throw ProviderException("The server used an encoding Updraft does not support.")
            len != null && len >= 0 -> BoundedStream(raw, len)
            hdrs.containsKey("content-length") -> throw ProviderException("The server's answer is malformed.")
            else -> raw
        }
        return LanResponse(status, hdrs, CappedStream(body, MAX_BODY), socket)
    }

    /** Reads one line of at most [MAX_LINE] bytes ending in LF (CR dropped); null at the end of the stream. */
    internal class Lines(private val input: InputStream) {
        fun next(): String? {
            val b = ByteArrayOutputStream()
            while (true) {
                val c = input.read()
                if (c < 0) return if (b.size() == 0) null else b.toString(Charsets.UTF_8).removeSuffix("\r")
                if (c == '\n'.code) return b.toString(Charsets.UTF_8).removeSuffix("\r")
                b.write(c)
                if (b.size() > MAX_LINE) throw ProviderException("The server sent a line that is too long.")
            }
        }
    }

    private class BoundedStream(private val src: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            if (left <= 0) return -1
            val c = src.read()
            if (c >= 0) left--
            return c
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = src.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
    }

    private class ChunkedStream(src: InputStream) : InputStream() {
        private val input = src
        private val lines = Lines(src)
        private var left = 0L
        private var done = false

        private fun nextChunk(): Boolean {
            if (done) return false
            val sizeLine = lines.next() ?: throw IOException("The chunked body ended early.")
            val hex = sizeLine.substringBefore(';').trim()
            val size = hex.takeIf { it.isNotEmpty() && it.length <= 12 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }?.toLong(16)
                ?: throw ProviderException("The server's answer is malformed.")
            if (size == 0L) {
                // trailers: skip to the blank line
                while (true) { val t = lines.next() ?: break; if (t.isEmpty()) break }
                done = true
                return false
            }
            left = size
            return true
        }

        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n <= 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 0L && !nextChunk()) return -1
            val n = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw IOException("The chunked body ended early.")
            left -= n
            if (left == 0L) { // the CRLF that ends the chunk
                val a = input.read(); val c = input.read()
                if (a != 13 || c != 10) throw ProviderException("The server's answer is malformed.")
            }
            return n
        }
    }

    private class CappedStream(private val src: InputStream, private val cap: Long) : InputStream() {
        private var total = 0L
        override fun read(): Int {
            val c = src.read()
            if (c >= 0 && ++total > cap) throw ProviderException("The server's answer is too large.")
            return c
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = src.read(b, off, len)
            if (n > 0) { total += n; if (total > cap) throw ProviderException("The server's answer is too large.") }
            return n
        }
    }
}

/**
 * Streams one reply from a server on the local network over [LanHttpClient]. No key is sent unless [ProviderConfig.lanSendKey] is
 * set. Failures carry no cause and no key.
 */
class LanModelStream(
    private val cfg: ProviderConfig,
    private val http: LanHttpClient,
    private val hints: HintMemory = HintMemory(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ModelStream {
    private fun fail(message: String) = ProviderException(redact(message, cfg.key))

    override fun stream(req: ModelRequest): Flow<String> = pieces(io) {
        var current: LanResponse? = null
        val watcher = launch { try { awaitCancellation() } finally { current?.close() } }
        val response: LanResponse
        val host: String
        try {
            val endpoint = HostRules.resolve(cfg)
            host = endpoint.host
            val wire = Requests.build(cfg, endpoint, req)
            val use = wire.hints.isNotEmpty() && !hints.isRejected(wire.hintKey)
            fun send(body: kotlinx.serialization.json.JsonObject) = http.post(wire.url, wire.headers, body.toString().toByteArray(Charsets.UTF_8))
            var r = send(withHints(wire.body, if (use) wire.hints else null))
            if (use && r.status == 400) { hints.reject(wire.hintKey); r.close(); r = send(wire.body) }
            response = r
            current = r
            if (r.status !in 200..299) {
                val text = try { r.body.readNBytes(4096).toString(Charsets.UTF_8) } catch (_: Exception) { "" }
                r.close()
                // A redirect is reported, never followed (its Location is not read).
                throw ProviderException(failureMessage(host, r.status, if (r.status in 300..399) "" else text, cfg.key))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderException) {
            throw fail(e.message ?: "")
        } catch (e: Throwable) {
            throw fail(networkMessage(e, cfg))
        }
        try {
            val sse = SseParser()
            val lines = LanHttpClient.Lines(response.body)
            while (true) {
                val line = try { lines.next() } catch (e: CancellationException) { throw e } catch (e: ProviderException) { throw fail(e.message ?: "") } catch (e: Throwable) { throw fail(networkMessage(e, cfg, host)) }
                val payload = if (line == null) sse.finish() else sse.feedLine(line)
                if (payload != null) {
                    when (val ev = StreamParser.parse(Family.OPENAI_COMPAT, payload)) {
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
            watcher.cancel()
        }
    }
}
