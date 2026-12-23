package dev.updraft.android.account

import dev.updraft.android.model.AccountController
import dev.updraft.core.account.AccountConfig
import dev.updraft.core.account.AccountSession
import dev.updraft.core.account.AttemptLimiter
import dev.updraft.core.account.AuthApi
import dev.updraft.core.account.AuthLatch
import dev.updraft.core.account.Clock
import dev.updraft.core.account.GoogleCredentialPort
import dev.updraft.core.account.GoogleCredentialResult
import dev.updraft.core.account.MemoryTokenStore
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

const val FX_PROJECT = "updraft-fake-1"
const val FX_KEY = "AIzaFakeKeyFakeKeyFakeKeyFakeKeyFakeKey"
const val FX_CLIENT = "100000000001-webclientfake1.apps.googleusercontent.com"
const val FX_PW = "correct horse battery staple 1"

class FxClock(var ms: Long = 1798016400000L) : Clock {
    override fun now(): Long = ms
    fun advance(d: Long) { ms += d }
}

/** A small stateful stand-in for the sign-in service behind an OkHttp interceptor (no socket): enough for the screens' flows. */
class FxService(private val clock: FxClock) {
    class User(val localId: String, val email: String, var verified: Boolean, var password: String, val createdAt: Long) { var removed = false; val providers = mutableListOf("password") }

    val users = mutableListOf<User>()
    val seen = mutableListOf<String>()
    var down = false

    /** While set, every request waits for it (a service that never answers). */
    @Volatile var hang: java.util.concurrent.CountDownLatch? = null
    private var n = 0

    private fun b64u(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
    private fun jwt(c: JsonObject) = b64u("""{"alg":"RS256","typ":"JWT"}""") + "." + b64u(c.toString()) + "." + b64u("sig")

    private fun idToken(u: User): String {
        val now = clock.now() / 1000
        return jwt(buildJsonObject {
            put("iss", "https://securetoken.google.com/$FX_PROJECT"); put("aud", FX_PROJECT); put("auth_time", now); put("sub", u.localId); put("user_id", u.localId)
            put("iat", now); put("exp", now + 3600); put("email", u.email); put("email_verified", u.verified)
        })
    }

    private fun tokens(u: User) = buildJsonObject { put("localId", u.localId); put("email", u.email); put("idToken", idToken(u)); put("refreshToken", "rt-${++n}"); put("expiresIn", "3600") }

    private fun user(idToken: String): User? {
        val sub = Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(idToken.split('.')[1]))).jsonObject["sub"]!!.jsonPrimitive.content
        return users.firstOrNull { it.localId == sub && !it.removed }
    }

    private fun err(code: String) = 400 to """{"error":{"code":400,"message":"$code"}}"""

    val interceptor = Interceptor { chain ->
        val req = chain.request()
        seen.add(req.url.host + req.url.encodedPath)
        if (down) throw java.io.IOException("down")
        hang?.await(20, java.util.concurrent.TimeUnit.SECONDS)
        val buf = okio.Buffer()
        req.body?.writeTo(buf)
        val text = buf.readUtf8()
        val body = if (text.startsWith("{")) Json.parseToJsonElement(text).jsonObject else JsonObject(emptyMap())
        val op = req.url.encodedPath.substringAfterLast('/')
        val (code, out) = handle(op, body, text)
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x").body(out.toResponseBody("application/json".toMediaType())).build()
    }

    private fun handle(op: String, b: JsonObject, raw: String): Pair<Int, String> = when (op) {
        "accounts:signUp" -> {
            val email = b["email"]!!.jsonPrimitive.content
            if (users.any { !it.removed && it.email.equals(email, true) }) err("EMAIL_EXISTS")
            else User("uid-${++n}-xxxxxxxxxx", email, false, b["password"]!!.jsonPrimitive.content, clock.ms).also { users.add(it) }.let { 200 to tokens(it).toString() }
        }
        "accounts:signInWithPassword" -> {
            val u = users.firstOrNull { !it.removed && it.email.equals(b["email"]!!.jsonPrimitive.content, true) }
            if (u == null || u.password != b["password"]!!.jsonPrimitive.content) err("INVALID_LOGIN_CREDENTIALS") else 200 to tokens(u).toString()
        }
        "accounts:lookup" -> user(b["idToken"]!!.jsonPrimitive.content)?.let { u ->
            200 to buildJsonObject {
                put("users", kotlinx.serialization.json.buildJsonArray {
                    add(buildJsonObject {
                        put("localId", u.localId); put("email", u.email); put("emailVerified", u.verified); put("createdAt", u.createdAt.toString())
                        put("providerUserInfo", kotlinx.serialization.json.buildJsonArray { for (p in u.providers) add(buildJsonObject { put("providerId", p) }) })
                    })
                })
            }.toString()
        } ?: err("USER_NOT_FOUND")
        "accounts:signInWithIdp" -> {
            // Google: an existing account with that address (trusted for gmail.com) takes the method and answers isNewUser=false
            val post = b["postBody"]!!.jsonPrimitive.content
            val g = Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(post.removePrefix("id_token=").substringBefore('&').split('.')[1]))).jsonObject
            val email = g["email"]!!.jsonPrimitive.content
            val u = users.firstOrNull { !it.removed && it.email.equals(email, true) } ?: User("uid-${++n}-xxxxxxxxxx", email, true, "", clock.ms).also { it.providers.clear(); users.add(it) }
            val isNew = u.providers.isEmpty()
            u.verified = true
            if ("google.com" !in u.providers) u.providers.add("google.com")
            200 to JsonObject(tokens(u) + mapOf("isNewUser" to JsonPrimitive(isNew))).toString()
        }
        "accounts:sendOobCode" -> 200 to "{}"
        "accounts:delete" -> user(b["idToken"]!!.jsonPrimitive.content)?.let { it.removed = true; 200 to "{}" } ?: err("USER_NOT_FOUND")
        "accounts:update" -> user(b["idToken"]!!.jsonPrimitive.content)?.let { u -> u.password = b["password"]!!.jsonPrimitive.content; 200 to tokens(u).toString() } ?: err("USER_NOT_FOUND")
        "token" -> {
            val u = users.firstOrNull { !it.removed }
            if (u == null) err("USER_NOT_FOUND") else 200 to buildJsonObject { put("user_id", u.localId); put("id_token", idToken(u)); put("refresh_token", "rt-${++n}"); put("expires_in", "3600") }.toString()
        }
        "passwordPolicy" -> 200 to """{"customStrengthOptions":{"minPasswordLength":12}}"""
        else -> err("UNKNOWN_METHOD")
    }
}

class FxPort(private val clock: FxClock) : GoogleCredentialPort {
    var calls = 0
    var clears = 0

    /** The address the next sheet signs in with; null: the person closes the sheet. */
    var answerWith: String? = null
    override suspend fun request(nonce: String): GoogleCredentialResult {
        calls++
        val email = answerWith ?: return GoogleCredentialResult.Cancelled
        val now = clock.now() / 1000
        val c = buildJsonObject { put("iss", "https://accounts.google.com"); put("aud", FX_CLIENT); put("sub", "g-1"); put("email", email); put("email_verified", true); put("iat", now); put("exp", now + 3600); put("nonce", nonce) }
        val enc = { t: String -> Base64.getUrlEncoder().withoutPadding().encodeToString(t.toByteArray()) }
        return GoogleCredentialResult.Token(enc("""{"alg":"RS256"}""") + "." + enc(c.toString()) + "." + enc("sig"))
    }
    override suspend fun clear() { clears++ }
}

/** A whole account stack over the stand-in service: session, latch, controller. [stops] lists what the Stop path saw, in order. */
class AccountRig(scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined), requireSignIn: Boolean = false, google: Boolean = true, start: Boolean = true) {
    val clock = FxClock()
    val service = FxService(clock)
    val http: OkHttpClient = OkHttpClient.Builder().addInterceptor(service.interceptor).build()
    val config = AccountConfig.fromFields(FX_PROJECT, FX_KEY, if (google) FX_CLIENT else "", requireSignIn, "off")!!
    val store = MemoryTokenStore()
    val latch = AuthLatch()
    val port = FxPort(clock)
    val stops = mutableListOf<String>()
    val events = mutableListOf<String>()
    val controller: AccountController
    val session = AccountSession(
        config, AuthApi(FX_KEY, http = http), store, latch, AttemptLimiter(clock), clock, port, isRunActive = { false }, onEvent = { events.add(it) },
        onSigningOut = { stops.add("stop(signing out; latch held=${latch.held()})") }, io = Dispatchers.Unconfined, sleep = {},
    )

    init {
        controller = AccountController(config, session, latch, scope, stopEverything = { stops.add("stop(latch held=${latch.held()})") }, googleOffered = google)
        if (start) controller.start()
    }

    /** Waits for the controller's operations (they finish on the HTTP thread pool). */
    fun settle() {
        val until = System.nanoTime() + 5_000_000_000L
        Thread.sleep(20)
        while (controller.busy && System.nanoTime() < until) Thread.sleep(5)
        Thread.sleep(20)
    }
}
