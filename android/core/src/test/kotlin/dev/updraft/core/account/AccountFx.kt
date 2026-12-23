package dev.updraft.core.account

import dev.updraft.core.provider.TestTls
import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

const val FAKE_PROJECT = "updraft-fake-1"
const val FAKE_KEY = "AIzaFakeKeyFakeKeyFakeKeyFakeKeyFakeKey"
const val FAKE_WEB_CLIENT = "100000000001-webclientfake1.apps.googleusercontent.com"
const val FAKE_START_MS = 1798016400000L
const val PW = "correct horse battery staple 1"
const val PW2 = "another long passphrase 2"

class FixtureClock(var ms: Long = FAKE_START_MS) : Clock {
    override fun now(): Long = ms
    fun advance(d: Long) { ms += d }
}

/** A monotonic clock for the latch that the test moves. */
class FakeMono(var ms: Long = 1_000_000) : () -> Long {
    override fun invoke(): Long = ms
    fun advance(d: Long) { ms += d }
}

/** The recorded flows of the fake identity service (shared/fixtures/accounts). */
object Fixtures {
    private val root: File = File(System.getProperty("updraft.repoRoot")!!, "shared/fixtures/accounts")
    val names: List<String> get() = root.listFiles()!!.filter { it.extension == "json" && it.name != "web-strings.json" }.map { it.nameWithoutExtension }.sorted()
    fun load(name: String): JsonObject = Json.parseToJsonElement(File(root, "$name.json").readText()).jsonObject
}

val JsonObject.steps: List<JsonObject> get() = this["steps"]!!.jsonArray.map { it.jsonObject }

private fun b64u(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

/** Unsigned but well-formed RS256-header JWTs with correct claims (the clients verify no signature, 4.3). */
object Mint {
    fun jwt(claims: JsonObject, alg: String = "RS256"): String {
        val header = buildJsonObject { put("alg", alg); put("kid", "fake-kid-1"); put("typ", "JWT") }
        return b64u(header.toString().toByteArray()) + "." + b64u(claims.toString().toByteArray()) + "." + b64u("sig".toByteArray())
    }

    fun firebase(localId: String, email: String, verified: Boolean, nowSec: Long, authTime: Long = nowSec, ttl: Long = 3600, project: String = FAKE_PROJECT, mutate: (MutableMap<String, JsonElement>) -> Unit = {}): String {
        val m = linkedMapOf<String, JsonElement>(
            "iss" to JsonPrimitive("https://securetoken.google.com/$project"), "aud" to JsonPrimitive(project), "auth_time" to JsonPrimitive(authTime),
            "user_id" to JsonPrimitive(localId), "sub" to JsonPrimitive(localId), "iat" to JsonPrimitive(nowSec), "exp" to JsonPrimitive(nowSec + ttl),
            "email" to JsonPrimitive(email), "email_verified" to JsonPrimitive(verified),
        )
        mutate(m)
        return jwt(JsonObject(m))
    }

    fun google(sub: String, email: String, nonce: String?, nowSec: Long, aud: String = FAKE_WEB_CLIENT, ttl: Long = 3600, mutate: (MutableMap<String, JsonElement>) -> Unit = {}): String {
        val m = linkedMapOf<String, JsonElement>(
            "iss" to JsonPrimitive("https://accounts.google.com"), "aud" to JsonPrimitive(aud), "sub" to JsonPrimitive(sub), "email" to JsonPrimitive(email),
            "email_verified" to JsonPrimitive(true), "iat" to JsonPrimitive(nowSec), "exp" to JsonPrimitive(nowSec + ttl),
        )
        if (nonce != null) m["nonce"] = JsonPrimitive(nonce)
        mutate(m)
        return jwt(JsonObject(m))
    }

    fun claims(token: String): JsonObject = Jwt.parse(token)!!.claims
}

/** What the scripted server saw. [json] is the body for a JSON request, [form] for a form one. */
class SeenRequest(val host: String, val method: String, val path: String, val query: String, val headers: Map<String, String>, val json: JsonObject?, val form: Map<String, String>?) {
    val key: String? get() = query.split('&').firstOrNull { it.startsWith("key=") }?.removePrefix("key=")
    fun op(): String = path.substringAfterLast('/')
}

class Reply(val status: Int, val body: String, val drop: Boolean = false) {
    companion object {
        /** The connection is cut in the middle of the answer. */
        fun drop() = Reply(0, "", drop = true)
        fun ok(o: JsonObject) = Reply(200, o.toString())
        fun err(code: String, status: Int = 400) = Reply(status, """{"error":{"code":$status,"message":"$code","errors":[{"message":"$code","domain":"global","reason":"invalid"}]}}""")
    }
}

/**
 * A TLS MockWebServer standing in for the two API hosts. The production client (with its host guard) is used unchanged; a last interceptor sends the request
 * to the server and tells it which host was asked for. It asserts on every request, like the node fake (13.1): host in the allowlist, POST with JSON (or GET
 * for the policy, a form for the refresh), the key only as `key=`, no token or password in the URL, a body under 64 KiB, no field the service does not know.
 */
class ScriptedServer(val clock: FixtureClock = FixtureClock(), val apiKey: String = FAKE_KEY, locale: String = "en", identity: ClientIdentity = ClientIdentity.NONE) : AutoCloseable {
    class Rule(val path: String, val once: Boolean, val match: (SeenRequest) -> Boolean, val respond: (SeenRequest) -> Reply) { @Volatile var used = false }

    val server = MockWebServer().also { it.useHttps(TestTls.serverContext.socketFactory, false) }
    val seen = CopyOnWriteArrayList<SeenRequest>()
    val problems = CopyOnWriteArrayList<String>()
    private val rules = CopyOnWriteArrayList<Rule>()
    @Volatile var defaultReply: ((SeenRequest) -> Reply)? = null

    /** Runs when a request arrives, before it is answered (a screen that closes while the answer is on its way). */
    @Volatile var onRequest: (SeenRequest) -> Unit = {}

    private val redirect = Interceptor { chain ->
        val r = chain.request()
        val to = r.url.newBuilder().scheme("https").host("localhost").port(server.port).build()
        chain.proceed(r.newBuilder().url(to).header("x-test-host", r.url.host).build())
    }
    val http: OkHttpClient = AuthApi.newHttpClient().newBuilder().sslSocketFactory(TestTls.clientContext.socketFactory, TestTls.trust).addInterceptor(redirect).build()
    val api = AuthApi(apiKey, identity, { locale }, http)

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val seenReq = parse(request)
                seen.add(seenReq)
                audit(seenReq, request)
                onRequest(seenReq)
                val rule = rules.firstOrNull { (!it.once || !it.used) && seenReq.path.endsWith(it.path) && it.match(seenReq) }
                val reply = when {
                    rule != null -> { rule.used = true; rule.respond(seenReq) }
                    defaultReply != null -> defaultReply!!(seenReq)
                    else -> { problems.add("no answer for ${seenReq.method} ${seenReq.path}"); Reply(599, "{}") }
                }
                if (reply.drop) return MockResponse().setBody("x".repeat(200)).setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                return MockResponse().setResponseCode(reply.status).setHeader("content-type", "application/json").setBody(reply.body)
            }
        }
        server.start()
    }

    private fun parse(r: RecordedRequest): SeenRequest {
        val url = r.requestUrl!!
        val text = r.body.readUtf8()
        val ct = r.getHeader("content-type").orEmpty()
        val json = if (ct.startsWith("application/json") && text.isNotEmpty()) Json.parseToJsonElement(text).jsonObject else null
        val form = if (ct.startsWith("application/x-www-form-urlencoded")) text.split('&').filter { it.isNotEmpty() }.associate { kv -> java.net.URLDecoder.decode(kv.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8") } else null
        val headers = r.headers.names().associateWith { n -> r.headers[n].orEmpty() }.mapKeys { it.key.lowercase() }
        return SeenRequest(r.getHeader("x-test-host").orEmpty(), r.method.orEmpty(), url.encodedPath, url.encodedQuery.orEmpty(), headers, json, form)
    }

    private val allowed = mapOf(
        "accounts:signUp" to setOf("email", "password", "returnSecureToken", "idToken"),
        "accounts:signInWithPassword" to setOf("email", "password", "returnSecureToken"),
        "accounts:signInWithIdp" to setOf("requestUri", "postBody", "returnSecureToken", "returnIdpCredential", "idToken"),
        "accounts:lookup" to setOf("idToken"),
        "accounts:sendOobCode" to setOf("requestType", "idToken", "email"),
        "accounts:update" to setOf("idToken", "password", "returnSecureToken", "deleteProvider", "deleteAttribute"),
        "accounts:delete" to setOf("idToken"),
    )

    private fun audit(s: SeenRequest, raw: RecordedRequest) {
        val where = "${s.method} ${s.host}${s.path}"
        if (s.host !in AuthEndpoints.PRODUCTION) problems.add("$where: host outside the allowlist")
        if (raw.requestUrl!!.scheme != "https") problems.add("$where: not https")
        if (s.query != "key=${s.key}" || s.key != apiKey) problems.add("$where: the query is not exactly key=<the API key>")
        if (Regex("[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]*").containsMatchIn(s.path)) problems.add("$where: a JWT-shaped value in the URL")
        if (raw.bodySize > 64 * 1024) problems.add("$where: body over 64 KiB")
        if (s.method == "POST" && s.json == null && s.form == null) problems.add("$where: a POST that is neither JSON nor a form")
        if (s.method == "GET" && raw.bodySize != 0L) problems.add("$where: a GET with a body")
        allowed[s.op()]?.let { ok -> s.json?.keys?.filter { it !in ok }?.forEach { problems.add("$where: unknown body field $it") } }
        if (s.json?.containsKey("identifier") == true || s.op() == "accounts:createAuthUri") problems.add("$where: a lookup of sign-in methods (3.9)")
        if (s.op() == "accounts:sendOobCode" && s.headers["x-firebase-locale"] == null) problems.add("$where: no X-Firebase-Locale")
        if (s.headers.containsKey("cookie") || s.headers.containsKey("authorization")) problems.add("$where: a cookie or an authorization header")
        if (s.host == AuthEndpoints.TOKEN_HOST && s.form?.keys?.toSet() != setOf("grant_type", "refresh_token")) problems.add("$where: a refresh with other fields")
    }

    fun on(path: String, once: Boolean = false, match: (SeenRequest) -> Boolean = { true }, respond: (SeenRequest) -> Reply): Rule = Rule(path, once, match, respond).also { rules.add(it) }

    /** A request step of a fixture, as the service answered it. Consumed in order among requests that are equal after masking the Google token. */
    fun recorded(fixture: JsonObject) {
        for (st in fixture.steps) {
            if (st["type"]!!.jsonPrimitive.content != "request") continue
            val req = st["request"]!!.jsonObject
            val url = java.net.URI(req["url"]!!.jsonPrimitive.content)
            val want = normalise(req["body"], req["bodyFormat"]!!.jsonPrimitive.content)
            val res = st["response"]!!.jsonObject
            val reply = Reply(res["status"]!!.jsonPrimitive.content.toInt(), res["body"].toString())
            on(url.path, once = true, match = { s -> normalise(s.json ?: s.form?.let { f -> JsonObject(f.mapValues { JsonPrimitive(it.value) }) }, if (s.json != null) "json" else if (s.form != null) "form" else "none") == want }) { reply }
        }
    }

    private fun normalise(body: JsonElement?, format: String): JsonElement? = when {
        body == null || body is JsonNull || format == "none" -> null
        format == "form" && body is JsonPrimitive -> JsonObject(body.content.split('&').associate { kv -> java.net.URLDecoder.decode(kv.substringBefore('='), "UTF-8") to JsonPrimitive(java.net.URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8")) as JsonElement })
        body is JsonObject -> JsonObject(body.mapValues { (k, v) -> if (k == "postBody" && v is JsonPrimitive && v.content.startsWith("id_token=")) JsonPrimitive(v.content.replace(Regex("^id_token=[^&]*"), "id_token=*")) else v })
        else -> body
    }

    override fun close() { try { server.shutdown() } catch (_: java.io.IOException) { /* already down */ } }

    fun assertClean() { org.junit.Assert.assertEquals("the scripted server flagged requests", emptyList<String>(), problems.toList()) }
}

/** A Google credential port the tests drive. */
class FakePort(private val clock: FixtureClock) : GoogleCredentialPort {
    class Answer(val sub: String = "g-1", val email: String = "new.user@gmail.com", val mutate: (MutableMap<String, JsonElement>) -> Unit = {}, val nonceOverride: String? = null, val result: GoogleCredentialResult? = null)

    val answers = ArrayDeque<Answer>()
    val nonces = mutableListOf<String>()
    var clears = 0
    var duringRequest: () -> Unit = {}
    val tokens = mutableListOf<String>()

    override suspend fun request(nonce: String): GoogleCredentialResult {
        nonces.add(nonce)
        duringRequest()
        val a = answers.removeFirstOrNull() ?: return GoogleCredentialResult.Failed
        a.result?.let { return it }
        val t = Mint.google(a.sub, a.email, a.nonceOverride ?: nonce, clock.now() / 1000, mutate = a.mutate)
        tokens.add(t)
        return GoogleCredentialResult.Token(t)
    }

    override suspend fun clear() { clears++ }
}

/** One session on a scripted server, with a screen holding the latch unless [screenOpen] is false. */
class AccountEnv(
    val srv: ScriptedServer = ScriptedServer(),
    val store: MemoryTokenStore = MemoryTokenStore(),
    google: Boolean = true,
    screenOpen: Boolean = true,
    val mono: FakeMono = FakeMono(),
    val limiterStorage: MemoryLimiterStorage = MemoryLimiterStorage(),
    runActive: () -> Boolean = { false },
) : AutoCloseable {
    val clock get() = srv.clock
    val port = FakePort(srv.clock)
    val latch = AuthLatch(mono)
    val limiter = AttemptLimiter(srv.clock, limiterStorage)
    val events = mutableListOf<String>()
    var signedOutCalls = 0

    /** The state the session still showed when each sign-out began: the app's Stop path runs there, before the wall can show (7.1). */
    val signingOutSaw = mutableListOf<AccountStatus>()
    private var statusNow: () -> AccountStatus = { AccountStatus.SIGNED_OUT }
    val config = AccountConfig.fromFields(FAKE_PROJECT, FAKE_KEY, if (google) FAKE_WEB_CLIENT else "", false, "off")!!
    private var n = 0
    val session = AccountSession(
        config, srv.api, store, latch, limiter, srv.clock, port,
        randomBytes = { size -> ByteArray(size) { (it + (++n)).toByte() } },
        isRunActive = runActive, onEvent = { events.add(it) }, onSigningOut = { signingOutSaw.add(statusNow()) }, onSignedOut = { signedOutCalls++ },
        io = Dispatchers.Unconfined, sleep = { clock.advance(it) },
    )
    init { statusNow = { session.state.value.status } }
    var screen: AuthLatch.Handle? = if (screenOpen) latch.acquire("screen") else null

    fun closeScreen() { screen?.release(); screen = null }
    fun openScreen() { if (screen == null) screen = latch.acquire("screen") }

    override fun close() { srv.close() }
}
