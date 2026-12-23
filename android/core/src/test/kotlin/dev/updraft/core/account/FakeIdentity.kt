package dev.updraft.core.account

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A compact stateful stand-in for Identity Toolkit and Secure Token, on top of [ScriptedServer]: users with providers, `emailVerified`, `validSince`,
 * refresh rotation, the trusted and untrusted rules of 3.6 (Google is trusted for gmail.com addresses only), `needConfirmation`, an outbox that stands
 * in for the hosted page (`verify`, `reset`), per-method error injection and a pending second factor. The response shapes are the ones of the recorded
 * fixtures (`FixtureContractTest` ties them together).
 */
class FakeIdentity(private val srv: ScriptedServer) {
    class User(val localId: String, var email: String, var verified: Boolean, var password: String?, val createdAt: Long) {
        val providers = LinkedHashMap<String, String>() // providerId -> raw id
        var disabled = false
        var removed = false
        var validSince = 0L
        var totp = false
    }

    class Mail(val kind: String, val email: String)

    val users = mutableListOf<User>()
    val outbox = mutableListOf<Mail>()
    private class Rt(val localId: String, val issuedSec: Long, val authTime: Long)
    private val refreshTokens = HashMap<String, Rt>()
    private var counter = 0
    private val inject = HashMap<String, ArrayDeque<Reply>>()
    var signUpCount = 0

    private val now: Long get() = srv.clock.now() / 1000

    fun injectOnce(path: String, reply: Reply) { inject.getOrPut(path) { ArrayDeque() }.addLast(reply) }

    // ---- the world: what happens outside the app ----
    fun verify(email: String) { find(email)?.verified = true }
    fun reset(email: String, newPassword: String) { find(email)?.let { it.password = newPassword; it.verified = true; it.validSince = now } }
    fun disable(email: String, on: Boolean = true) { find(email)?.disabled = on }
    fun remove(email: String) { find(email)?.removed = true }
    fun enableTotp(email: String) { find(email)?.totp = true }
    fun createUser(email: String, password: String, verified: Boolean = false): User = newUser(email, verified, password).also { it.providers["password"] = email }
    fun linkProviderDirect(email: String, providerId: String, rawId: String) { find(email)?.providers?.put(providerId, rawId) }
    fun find(email: String): User? = users.firstOrNull { !it.removed && it.email.equals(email, ignoreCase = true) }
    fun byId(localId: String): User? = users.firstOrNull { it.localId == localId && !it.removed }

    private fun newUser(email: String, verified: Boolean, password: String?): User = User("uid-${++counter}-" + "x".repeat(10), email, verified, password, now * 1000).also { users.add(it) }

    private fun tokens(u: User, extra: Map<String, JsonElement> = emptyMap(), authTime: Long = now): JsonObject {
        val rt = "rt-${++counter}"
        refreshTokens[rt] = Rt(u.localId, now, authTime)
        val id = Mint.firebase(u.localId, u.email, u.verified, now, authTime)
        return JsonObject(buildMap {
            put("localId", JsonPrimitive(u.localId)); put("email", JsonPrimitive(u.email)); put("idToken", JsonPrimitive(id)); put("refreshToken", JsonPrimitive(rt)); put("expiresIn", JsonPrimitive("3600"))
            putAll(extra)
        })
    }

    private fun userOf(idToken: String?): Pair<User?, Reply?> {
        val c = idToken?.let { Jwt.parse(it)?.claims } ?: return null to Reply.err("INVALID_ID_TOKEN")
        val u = users.firstOrNull { it.localId == c["sub"]?.jsonPrimitive?.content }
        if (u == null || u.removed) return null to Reply.err("USER_NOT_FOUND")
        if (u.disabled) return null to Reply.err("USER_DISABLED")
        if ((c["iat"]!!.jsonPrimitive.content.toLong()) < u.validSince) return null to Reply.err("INVALID_ID_TOKEN")
        return u to null
    }

    private fun info(u: User) = buildJsonArray {
        for ((p, raw) in u.providers) add(buildJsonObject { put("providerId", p); put("federatedId", raw); put("rawId", raw); put("email", u.email) })
    }

    init {
        fun on(path: String, h: (SeenRequest) -> Reply) = srv.on(path) { s ->
            inject[path]?.removeFirstOrNull() ?: h(s)
        }
        on("accounts:signUp") { s ->
            val b = s.json!!
            val email = b["email"]!!.jsonPrimitive.content
            val pw = b["password"]!!.jsonPrimitive.content
            if (!email.contains('@') || !email.substringAfter('@').contains('.')) return@on Reply.err("INVALID_EMAIL")
            if (pw.length < 12) return@on Reply.err("PASSWORD_DOES_NOT_MEET_REQUIREMENTS : Missing password requirements: [Password must contain at least 12 characters]")
            val idToken = b["idToken"]?.jsonPrimitive?.content
            if (idToken != null) {
                val (u, bad) = userOf(idToken)
                if (bad != null) return@on bad
                if (u!!.password != null || find(email)?.localId != u.localId) return@on Reply.err("EMAIL_EXISTS")
                u.password = pw
                u.providers["password"] = email
                return@on Reply.ok(tokens(u, mapOf("kind" to JsonPrimitive("identitytoolkit#SignupNewUserResponse"))))
            }
            if (find(email) != null) return@on Reply.err("EMAIL_EXISTS")
            signUpCount++
            val u = newUser(email, false, pw)
            u.providers["password"] = email
            Reply.ok(tokens(u))
        }
        on("accounts:signInWithPassword") { s ->
            val b = s.json!!
            val u = find(b["email"]!!.jsonPrimitive.content)
            if (u == null || u.password == null || u.password != b["password"]!!.jsonPrimitive.content) return@on Reply.err("INVALID_LOGIN_CREDENTIALS")
            if (u.disabled) return@on Reply.err("USER_DISABLED")
            if (u.totp) return@on Reply.ok(buildJsonObject { put("mfaPendingCredential", "pending-1"); put("mfaInfo", buildJsonArray { }) })
            Reply.ok(tokens(u))
        }
        on("accounts:signInWithIdp") { s ->
            val b = s.json!!
            val post = b["postBody"]!!.jsonPrimitive.content
            if (!post.endsWith("&providerId=google.com")) return@on Reply.err("INVALID_PROVIDER_ID")
            val gTok = post.removePrefix("id_token=").removeSuffix("&providerId=google.com")
            val c = Jwt.parse(gTok)?.claims ?: return@on Reply.err("INVALID_IDP_RESPONSE")
            if (c["aud"]?.jsonPrimitive?.content != FAKE_WEB_CLIENT || c["exp"]!!.jsonPrimitive.content.toLong() <= now) return@on Reply.err("INVALID_IDP_RESPONSE")
            val sub = c["sub"]!!.jsonPrimitive.content
            val email = c["email"]!!.jsonPrimitive.content
            val trusted = email.endsWith("@gmail.com") || email.endsWith("@googlemail.com")
            val linkTo = b["idToken"]?.jsonPrimitive?.content
            val holder = users.firstOrNull { !it.removed && it.providers["google.com"] == sub }
            if (linkTo != null) {
                val (u, bad) = userOf(linkTo)
                if (bad != null) return@on bad
                if (holder != null && holder.localId != u!!.localId) return@on Reply.err("FEDERATED_USER_ID_ALREADY_LINKED")
                u!!.providers["google.com"] = sub
                return@on Reply.ok(tokens(u, mapOf("isNewUser" to JsonPrimitive(false), "providerId" to JsonPrimitive("google.com"), "federatedId" to JsonPrimitive(sub))))
            }
            val extras = { isNew: Boolean -> mapOf("isNewUser" to JsonPrimitive(isNew), "providerId" to JsonPrimitive("google.com"), "federatedId" to JsonPrimitive(sub), "emailVerified" to JsonPrimitive(true), "displayName" to JsonPrimitive("Some Name"), "photoUrl" to JsonPrimitive("https://example.com/p.png"), "rawUserInfo" to JsonPrimitive("{}"), "oauthIdToken" to JsonPrimitive("o-id"), "oauthAccessToken" to JsonPrimitive("o-access")) }
            if (holder != null) return@on if (holder.disabled) Reply.err("USER_DISABLED") else Reply.ok(tokens(holder, extras(false)))
            val same = find(email)
            if (same != null) {
                if (!trusted) return@on Reply.ok(buildJsonObject { put("needConfirmation", true); put("email", email); put("providerId", "google.com"); put("errorMessage", "NEED_CONFIRMATION") })
                // a trusted provider overwrites an untrusted method (R15): an unverified password is removed; a verified one stays (case D)
                if (!same.verified) { same.password = null; same.providers.remove("password") }
                same.verified = true
                same.providers["google.com"] = sub
                return@on Reply.ok(tokens(same, extras(false)))
            }
            val u = newUser(email, true, null)
            u.providers["google.com"] = sub
            Reply.ok(tokens(u, extras(true)))
        }
        on("accounts:lookup") { s ->
            val (u, bad) = userOf(s.json!!["idToken"]?.jsonPrimitive?.content)
            if (bad != null) return@on bad
            Reply.ok(buildJsonObject {
                put("users", buildJsonArray { add(buildJsonObject { put("localId", u!!.localId); put("email", u.email); put("emailVerified", u.verified); put("providerUserInfo", info(u)); put("createdAt", u.createdAt.toString()); put("validSince", u.validSince.toString()); if (u.disabled) put("disabled", true) }) })
            })
        }
        on("accounts:sendOobCode") { s ->
            val b = s.json!!
            when (b["requestType"]!!.jsonPrimitive.content) {
                "VERIFY_EMAIL" -> { val (u, bad) = userOf(b["idToken"]?.jsonPrimitive?.content); if (bad != null) return@on bad; outbox.add(Mail("verify", u!!.email)) }
                else -> find(b["email"]!!.jsonPrimitive.content)?.let { outbox.add(Mail("reset", it.email)) } // always 200 (enumeration protection)
            }
            Reply.ok(buildJsonObject { put("email", b["email"]?.jsonPrimitive?.content ?: "") })
        }
        on("accounts:update") { s ->
            val b = s.json!!
            val (u, bad) = userOf(b["idToken"]?.jsonPrimitive?.content)
            if (bad != null) return@on bad
            if (b.containsKey("password")) {
                u!!.password = b["password"]!!.jsonPrimitive.content
                u.validSince = now
                return@on Reply.ok(tokens(u))
            }
            (b["deleteProvider"] as? JsonArray)?.forEach { u!!.providers.remove(it.jsonPrimitive.content); if (it.jsonPrimitive.content == "password") u.password = null }
            Reply.ok(buildJsonObject { put("localId", u!!.localId); put("email", u.email); put("providerUserInfo", info(u)) })
        }
        on("accounts:delete") { s ->
            val idToken = s.json!!["idToken"]?.jsonPrimitive?.content
            val (u, bad) = userOf(idToken)
            if (bad != null) return@on bad
            val authTime = Jwt.parse(idToken!!)!!.claims["auth_time"]!!.jsonPrimitive.content.toLong()
            if (now - authTime > 300) return@on Reply.err("CREDENTIAL_TOO_OLD_LOGIN_AGAIN")
            u!!.removed = true
            Reply.ok(buildJsonObject { put("kind", "identitytoolkit#DeleteAccountResponse") })
        }
        on("v2/passwordPolicy") { Reply.ok(buildJsonObject { put("customStrengthOptions", buildJsonObject { put("minPasswordLength", 12) }) }) }
        on("v1/token") { s ->
            val rtv = s.form!!["refresh_token"]!!
            val e = refreshTokens[rtv] ?: return@on Reply.err("INVALID_REFRESH_TOKEN")
            val u = users.firstOrNull { it.localId == e.localId }
            if (u == null || u.removed) return@on Reply.err("USER_NOT_FOUND")
            if (u.disabled) return@on Reply.err("USER_DISABLED")
            if (e.issuedSec < u.validSince) return@on Reply.err("TOKEN_EXPIRED")
            refreshTokens.remove(rtv)
            val t = tokens(u, authTime = e.authTime)
            Reply.ok(buildJsonObject {
                put("user_id", u.localId); put("id_token", t["idToken"]!!.jsonPrimitive.content); put("refresh_token", t["refreshToken"]!!.jsonPrimitive.content); put("expires_in", "3600")
            })
        }
    }
}
