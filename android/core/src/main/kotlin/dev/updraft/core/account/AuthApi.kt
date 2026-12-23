package dev.updraft.core.account

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** What the service answered, or why there is no answer. */
sealed interface ApiResult {
    /** 2xx with a JSON object. The object holds tokens: [toString] hides it (AC6). */
    class Ok(val status: Int, val data: JsonObject) : ApiResult {
        override fun toString(): String = "Ok($status)"
    }

    /**
     * [kind]: NETWORK (no answer, timeout), SERVER (5xx), BAD (not JSON, too large, a redirect, wrong shape), REJECTED (4xx with [code]).
     * [code] is a short code of a fixed vocabulary; the server's message text is never kept (AC6, T4). [quota] is a yes/no read from the message.
     */
    data class Fail(val kind: Kind, val code: String, val status: Int = 0, val quota: Boolean = false) : ApiResult

    enum class Kind { NETWORK, SERVER, BAD, REJECTED }
}

/** What the REST client adds so that the key's application restriction accepts the request (6.4): `X-Android-Package` and `X-Android-Cert`. */
fun interface ClientIdentity {
    fun headers(): Map<String, String>

    companion object {
        val NONE: ClientIdentity = ClientIdentity { emptyMap() }
    }
}

/**
 * The REST client of the optional account feature (docs/ACCOUNTS-SPEC.md 2, 6.4, 10.1). No SDK. Rules, each with a test:
 *  - Hosts are compile-time constants ([AuthEndpoints], AC5). Nothing else is ever requested; a redirect is never followed.
 *  - The credential travels in the body; the API key is the only query parameter (`key=`), as documented (2.2, 6.4).
 *  - Its own [OkHttpClient]: no cache, no cookie jar, modern TLS only, no automatic retry, a 15 s limit per call, a 64 KiB response cap.
 *  - No request is retried here. A request that carries a password or a one-time value is never repeated without a new action of the person (3.12).
 *  - Nothing is logged, and no error carries the server's message text: a failure is a short code (AC6, T4).
 *
 * Every method returns an [ApiResult] and never throws (other than cancellation).
 */
class AuthApi(
    private val apiKey: String,
    private val identity: ClientIdentity = ClientIdentity.NONE,
    private val locale: () -> String = { "en" },
    private val http: OkHttpClient = newHttpClient(),
) {
    init { require(apiKey.isNotEmpty()) { "an API key is needed" } }

    // ----- the methods of 2.2 -----

    suspend fun signUp(email: String, password: String): ApiResult =
        toolkit("accounts:signUp", buildJsonObject { put("email", email); put("password", password); put("returnSecureToken", true) })

    suspend fun signInWithPassword(email: String, password: String): ApiResult =
        toolkit("accounts:signInWithPassword", buildJsonObject { put("email", email); put("password", password); put("returnSecureToken", true) })

    /** Gives a Google-only account a password. Only for a verified address (3.5): the caller checks. */
    suspend fun addPassword(idToken: String, email: String, password: String): ApiResult =
        toolkit("accounts:signUp", buildJsonObject { put("idToken", idToken); put("email", email); put("password", password); put("returnSecureToken", true) })

    /** Android and iOS (2.2): the Google ID token goes in `postBody`; `requestUri` is `http://localhost` as documented. [linkIdToken] links to the signed-in account. */
    suspend fun signInWithGoogle(googleIdToken: String, linkIdToken: String? = null): ApiResult =
        toolkit("accounts:signInWithIdp", buildJsonObject {
            put("requestUri", "http://localhost")
            put("postBody", "id_token=$googleIdToken&providerId=google.com")
            put("returnSecureToken", true)
            put("returnIdpCredential", false)
            if (linkIdToken != null) put("idToken", linkIdToken)
        })

    suspend fun lookup(idToken: String): ApiResult = toolkit("accounts:lookup", buildJsonObject { put("idToken", idToken) })

    suspend fun sendVerifyEmail(idToken: String): ApiResult =
        toolkit("accounts:sendOobCode", buildJsonObject { put("requestType", "VERIFY_EMAIL"); put("idToken", idToken) }, localeHeader())

    suspend fun sendPasswordReset(email: String): ApiResult =
        toolkit("accounts:sendOobCode", buildJsonObject { put("requestType", "PASSWORD_RESET"); put("email", email) }, localeHeader())

    suspend fun changePassword(idToken: String, password: String): ApiResult =
        toolkit("accounts:update", buildJsonObject { put("idToken", idToken); put("password", password); put("returnSecureToken", true) })

    suspend fun unlink(idToken: String, providerIds: List<String>): ApiResult =
        toolkit("accounts:update", buildJsonObject { put("idToken", idToken); put("deleteProvider", JsonArray(providerIds.map { JsonPrimitive(it) })) })

    /** After every federated sign-in: data minimisation (12.9). */
    suspend fun dropProfile(idToken: String): ApiResult =
        toolkit("accounts:update", buildJsonObject { put("idToken", idToken); put("deleteAttribute", JsonArray(listOf(JsonPrimitive("DISPLAY_NAME"), JsonPrimitive("PHOTO_URL")))) })

    suspend fun deleteAccount(idToken: String): ApiResult = toolkit("accounts:delete", buildJsonObject { put("idToken", idToken) })

    suspend fun passwordPolicy(): ApiResult = call(AuthEndpoints.TOOLKIT_HOST, "v2/passwordPolicy", null, emptyMap())

    suspend fun refresh(refreshToken: String): ApiResult =
        call(AuthEndpoints.TOKEN_HOST, "v1/token", FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refreshToken).build(), emptyMap())

    // ----- plumbing -----

    private fun localeHeader(): Map<String, String> {
        val l = locale()
        return mapOf("X-Firebase-Locale" to if (LOCALE.matches(l)) l else "en")
    }

    private suspend fun toolkit(method: String, body: JsonObject, headers: Map<String, String> = emptyMap()): ApiResult =
        call(AuthEndpoints.TOOLKIT_HOST, "v1/$method", body.toString().toRequestBody(JSON), headers)

    private suspend fun call(host: String, path: String, body: RequestBody?, headers: Map<String, String>): ApiResult {
        val url: HttpUrl = HttpUrl.Builder().scheme("https").host(host).addPathSegments(path).addQueryParameter("key", apiKey).build()
        val b = Request.Builder().url(url)
        if (body == null) b.get() else b.post(body)
        try {
            for ((k, v) in identity.headers()) b.header(k, v)
            for ((k, v) in headers) b.header(k, v)
        } catch (_: IllegalArgumentException) {
            return ApiResult.Fail(ApiResult.Kind.BAD, "BAD_HEADER")
        }
        return execute(b.build())
    }

    private suspend fun execute(request: Request): ApiResult = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resume(ApiResult.Fail(ApiResult.Kind.NETWORK, if (e is InterruptedIOException) "TIMEOUT" else "NETWORK"))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { read(it) }
                } catch (e: IOException) {
                    ApiResult.Fail(ApiResult.Kind.NETWORK, if (e is InterruptedIOException) "TIMEOUT" else "NETWORK")
                }
                if (cont.isActive) cont.resume(result)
            }
        })
    }

    private fun read(res: Response): ApiResult {
        val status = res.code
        // A redirect is never followed (AC5); the answer of a redirect is not an answer.
        if (status in 300..399) return ApiResult.Fail(ApiResult.Kind.BAD, "REDIRECT", status)
        val body = res.body
        if (body.contentLength() > MAX_RESPONSE_BYTES) return ApiResult.Fail(ApiResult.Kind.BAD, "RESPONSE_TOO_LARGE", status)
        val source = body.source()
        source.request(MAX_RESPONSE_BYTES + 1L)
        if (source.buffer.size > MAX_RESPONSE_BYTES) return ApiResult.Fail(ApiResult.Kind.BAD, "RESPONSE_TOO_LARGE", status)
        val text = source.buffer.readUtf8()
        if (status >= 500) return ApiResult.Fail(ApiResult.Kind.SERVER, "SERVER_ERROR", status)
        var data: JsonElement? = null
        if (text.isNotEmpty()) {
            data = try { Json.parseToJsonElement(text) } catch (_: SerializationException) { return ApiResult.Fail(ApiResult.Kind.BAD, "BAD_RESPONSE", status) }
        }
        if (status in 200..299) {
            val obj = (data as? JsonObject) ?: return ApiResult.Fail(ApiResult.Kind.BAD, "BAD_RESPONSE", status)
            return ApiResult.Ok(status, obj)
        }
        val message = ((data as? JsonObject)?.get("error") as? JsonObject)?.get("message")?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        var code = errorCode(message)
        if (status == 403 && code == "UNKNOWN" && message != null && message.startsWith("Requests from ")) code = "KEY_RESTRICTED"
        // `quota` is a yes/no read from the message; the message itself is never kept or shown (AC6).
        return ApiResult.Fail(ApiResult.Kind.REJECTED, code, status, quota = message != null && message.contains("quota", ignoreCase = true))
    }

    companion object {
        const val MAX_RESPONSE_BYTES: Int = 64 * 1024
        const val TIMEOUT_SECONDS: Long = 15
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val CODE = Regex("^[A-Z][A-Z0-9_]{2,63}$")
        private val LOCALE = Regex("^[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8}){0,3}$")

        /** "WEAK_PASSWORD : Password should be at least 6 characters" gives "WEAK_PASSWORD". Anything unexpected gives "UNKNOWN". */
        fun errorCode(message: String?): String {
            if (message == null) return "UNKNOWN"
            val head = message.substringBefore(':').trim()
            return if (CODE.matches(head)) head else "UNKNOWN"
        }

        /** Refuses anything that is not https to one of the two hosts, before it reaches the network (AC5). */
        class HostGuard : Interceptor {
            override fun intercept(chain: Interceptor.Chain): Response {
                val u = chain.request().url
                if (!u.isHttps || u.host !in AuthEndpoints.PRODUCTION || u.port != 443 || u.username.isNotEmpty() || u.password.isNotEmpty()) throw IOException("not an account host")
                return chain.proceed(chain.request())
            }
        }

        /** Its own client: no cache, no cookies, modern TLS only, no redirects, no automatic retry, 15 s. Never shared with the provider clients. */
        fun newHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .cache(null)
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .addInterceptor(HostGuard())
            .build()
    }
}
