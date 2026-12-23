package dev.updraft.core.account

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The REST client of the account feature: hosts, the key, redirects, the size cap, no server text, no retry (ACCOUNTS-SPEC 2, 6.4, AC5, AC6). */
class AuthApiTest {
    private val srv = ScriptedServer(identity = ClientIdentity { mapOf("X-Android-Package" to "dev.updraft.android", "X-Android-Cert" to "AABBCCDDEEFF00112233445566778899AABBCCDD") }, locale = "de")

    @After fun stop() = srv.close()

    @Test fun everyMethodGoesToOneOfTheTwoFixedHostsWithTheKeyAsTheOnlyQuery() = runBlocking {
        srv.defaultReply = { Reply(200, "{}") }
        val api = srv.api
        api.signUp("a@example.com", PW); api.signInWithPassword("a@example.com", PW); api.addPassword("t", "a@example.com", PW)
        api.signInWithGoogle("g", null); api.lookup("t"); api.sendVerifyEmail("t"); api.sendPasswordReset("a@example.com"); api.changePassword("t", PW)
        api.unlink("t", listOf("google.com")); api.dropProfile("t"); api.deleteAccount("t"); api.passwordPolicy(); api.refresh("rt")
        assertEquals(13, srv.seen.size)
        assertEquals(setOf("identitytoolkit.googleapis.com", "securetoken.googleapis.com"), srv.seen.map { it.host }.toSet())
        for (s in srv.seen) assertEquals("key=$FAKE_KEY", s.query)
        assertEquals(listOf("securetoken.googleapis.com"), srv.seen.filter { it.path.endsWith("v1/token") }.map { it.host })
        assertEquals("GET", srv.seen.single { it.path.endsWith("passwordPolicy") }.method)
        srv.assertClean()
    }

    @Test fun thePlatformHeadersOfTheKeyRestrictionAreSentAndTheLocaleOnlyOnTheMails() = runBlocking {
        srv.defaultReply = { Reply(200, "{}") }
        srv.api.lookup("t"); srv.api.sendVerifyEmail("t"); srv.api.sendPasswordReset("a@example.com")
        for (s in srv.seen) {
            assertEquals("dev.updraft.android", s.headers["x-android-package"])
            assertEquals("AABBCCDDEEFF00112233445566778899AABBCCDD", s.headers["x-android-cert"])
        }
        assertEquals(null, srv.seen[0].headers["x-firebase-locale"])
        assertEquals("de", srv.seen[1].headers["x-firebase-locale"])
        assertEquals("de", srv.seen[2].headers["x-firebase-locale"])
    }

    @Test fun aLocaleThatIsNotATagFallsBackToEnglish() = runBlocking {
        val api = AuthApi(FAKE_KEY, locale = { "de\r\nX-Evil: 1" }, http = srv.http)
        srv.defaultReply = { Reply(200, "{}") }
        api.sendVerifyEmail("t")
        assertEquals("en", srv.seen.single().headers["x-firebase-locale"])
    }

    @Test fun theGoogleBodyIsThePostBodyOfSection22AndNeverTheIdentifierLookup() = runBlocking {
        srv.defaultReply = { Reply(200, "{}") }
        srv.api.signInWithGoogle("TOKEN", "LINK")
        val b = srv.seen.single().json!!
        assertEquals("http://localhost", (b["requestUri"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("id_token=TOKEN&providerId=google.com", (b["postBody"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("LINK", (b["idToken"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertFalse(b.containsKey("identifier") || b.containsKey("sessionId"))
    }

    @Test fun theHostGuardRefusesEveryOtherHostSchemeAndPort() {
        val prod = AuthApi.newHttpClient()
        for (u in listOf("http://identitytoolkit.googleapis.com/v1/x", "https://evil.example/v1/x", "https://identitytoolkit.googleapis.com:8443/v1/x", "https://accounts.google.com/o/oauth2/auth", "https://user:pw@identitytoolkit.googleapis.com/v1/x", "https://identitytoolkit.googleapis.com.evil.example/v1/x")) {
            try { prod.newCall(Request.Builder().url(u).build()).execute().close(); fail(u) } catch (_: IOException) { /* refused before the network */ }
        }
    }

    @Test fun aRedirectIsNeverFollowed() = runBlocking {
        srv.on("accounts:lookup") { Reply(302, "{}") }
        val r = srv.api.lookup("t")
        assertEquals(ApiResult.Fail(ApiResult.Kind.BAD, "REDIRECT", 302), r)
        assertEquals(1, srv.seen.size)
    }

    @Test fun aResponseOverSixtyFourKibIsRefusedAndOneUnderItIsRead() = runBlocking {
        srv.on("accounts:lookup", match = { it.json!!["idToken"].toString().contains("big") }) { Reply(200, """{"x":"${"a".repeat(65 * 1024)}"}""") }
        srv.on("accounts:lookup", match = { it.json!!["idToken"].toString().contains("fits") }) { Reply(200, """{"x":"${"a".repeat(60 * 1024)}"}""") }
        assertEquals(ApiResult.Fail(ApiResult.Kind.BAD, "RESPONSE_TOO_LARGE", 200), srv.api.lookup("big"))
        assertTrue(srv.api.lookup("fits") is ApiResult.Ok)
    }

    @Test fun aFailureIsAShortCodeAndNeverTheServersText() = runBlocking {
        srv.on("accounts:signUp") { Reply(400, """{"error":{"code":400,"message":"WEAK_PASSWORD : Password should be at least 6 characters; your password is hunter2"}}""") }
        val r = srv.api.signUp("a@example.com", PW) as ApiResult.Fail
        assertEquals("WEAK_PASSWORD", r.code)
        assertFalse(r.toString().contains("hunter2") || r.toString().contains("Password should"))
        srv.on("accounts:lookup") { Reply(400, """{"error":{"message":"some words that are not a code"}}""") }
        assertEquals("UNKNOWN", (srv.api.lookup("t") as ApiResult.Fail).code)
        srv.on("accounts:delete") { Reply(400, """{"error":{"message":"QUOTA_EXCEEDED : quota of the day"}}""") }
        assertTrue((srv.api.deleteAccount("t") as ApiResult.Fail).quota)
        srv.on("accounts:sendOobCode") { Reply(403, """{"error":{"message":"Requests from this Android client application dev.x are blocked."}}""") }
        assertEquals("KEY_RESTRICTED", (srv.api.sendVerifyEmail("t") as ApiResult.Fail).code)
    }

    @Test fun aSuccessHidesItsTokensFromToString() = runBlocking {
        srv.on("accounts:lookup") { Reply(200, """{"idToken":"SECRET-TOKEN-VALUE"}""") }
        val r = srv.api.lookup("t")
        assertFalse(r.toString().contains("SECRET"))
    }

    @Test fun serverErrorsNonJsonAndEmptyBodiesAreClassified() = runBlocking {
        srv.on("accounts:lookup", once = true) { Reply(503, "oops") }
        srv.on("accounts:lookup", once = true) { Reply(200, "<html>") }
        srv.on("accounts:lookup", once = true) { Reply(200, "") }
        srv.on("accounts:lookup", once = true) { Reply(200, "[1,2]") }
        assertEquals(ApiResult.Kind.SERVER, (srv.api.lookup("t") as ApiResult.Fail).kind)
        assertEquals("BAD_RESPONSE", (srv.api.lookup("t") as ApiResult.Fail).code)
        assertEquals("BAD_RESPONSE", (srv.api.lookup("t") as ApiResult.Fail).code)
        assertEquals("BAD_RESPONSE", (srv.api.lookup("t") as ApiResult.Fail).code)
    }

    @Test fun aDroppedConnectionIsOneNetworkFailureAndIsNeverRetried() = runBlocking {
        srv.defaultReply = { Reply.drop() }
        val r = srv.api.signInWithPassword("a@example.com", PW) as ApiResult.Fail
        assertEquals(r.toString(), ApiResult.Kind.NETWORK, r.kind)
        assertEquals("no automatic retry of a request that carries a password", 1, srv.server.requestCount)
    }

    @Test fun noCookieIsKept() = runBlocking {
        srv.on("accounts:lookup", once = true) { Reply(200, "{}") }
        srv.on("accounts:lookup") { Reply(200, "{}") }
        srv.api.lookup("a"); srv.api.lookup("b")
        assertTrue(srv.seen.none { it.headers.containsKey("cookie") })
        assertNotNull(srv.http.cookieJar)
        assertEquals(okhttp3.CookieJar.NO_COOKIES, srv.http.cookieJar)
        assertEquals(null, srv.http.cache)
    }

    @Test fun theClientIsTheOneOfSection101() {
        val c = AuthApi.newHttpClient()
        assertFalse(c.followRedirects || c.followSslRedirects || c.retryOnConnectionFailure)
        assertEquals(listOf(okhttp3.ConnectionSpec.MODERN_TLS), c.connectionSpecs)
        assertEquals(TimeUnit.SECONDS.toMillis(15), c.callTimeoutMillis.toLong())
        assertEquals(setOf("identitytoolkit.googleapis.com", "securetoken.googleapis.com"), AuthEndpoints.PRODUCTION)
    }

    @Test fun theRefreshIsAFormAndSendsNothingElse() = runBlocking {
        srv.defaultReply = { Reply(200, "{}") }
        srv.api.refresh("rt+/=weird")
        val s = srv.seen.single()
        assertEquals(mapOf("grant_type" to "refresh_token", "refresh_token" to "rt+/=weird"), s.form)
        srv.assertClean()
    }
}
