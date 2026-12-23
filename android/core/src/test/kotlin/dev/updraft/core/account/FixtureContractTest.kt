package dev.updraft.core.account

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared fixtures (shared/fixtures/accounts) are the contract between the fake identity service of the web tests and every client. Here every request
 * step the Android client can make is performed by [AuthApi] against a server that answers with the recorded response, and what leaves the client is
 * compared with the recorded request (method, path, key, body fields, the locale header), then the client's reading of the answer with the recorded one.
 * Steps for platforms or methods Android does not use (Apple, the web broker, Google's token endpoint, second factor, revocation) are counted and skipped.
 */
class FixtureContractTest {
    private class Step(val url: java.net.URI, val method: String, val headers: Map<String, String>, val format: String, val body: JsonElement?, val status: Int, val response: JsonObject)

    private fun steps(name: String): List<Step> = Fixtures.load(name).steps.filter { it["type"]!!.jsonPrimitive.content == "request" }.map {
        val q = it["request"]!!.jsonObject
        val r = it["response"]!!.jsonObject
        Step(
            java.net.URI(q["url"]!!.jsonPrimitive.content), q["method"]!!.jsonPrimitive.content, q["headers"]!!.jsonObject.mapValues { e -> e.value.jsonPrimitive.content },
            q["bodyFormat"]!!.jsonPrimitive.content, q["body"], r["status"]!!.jsonPrimitive.content.toInt(), r["body"]!!.jsonObject,
        )
    }

    private fun str(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.content

    /** The AuthApi call a recorded step stands for, or null when Android never makes it. */
    private suspend fun perform(api: AuthApi, s: Step): ApiResult? {
        val op = s.url.path.substringAfterLast('/')
        val b = s.body as? JsonObject
        return when {
            s.url.host == "securetoken.googleapis.com" -> {
                val form = (s.body as JsonPrimitive).content.split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                api.refresh(form.getValue("refresh_token"))
            }
            s.url.host != "identitytoolkit.googleapis.com" -> null
            op == "passwordPolicy" -> api.passwordPolicy()
            b == null -> null
            op == "accounts:signUp" -> if (b.containsKey("idToken")) api.addPassword(str(b, "idToken"), str(b, "email"), str(b, "password")) else api.signUp(str(b, "email"), str(b, "password"))
            op == "accounts:signInWithPassword" -> api.signInWithPassword(str(b, "email"), str(b, "password"))
            op == "accounts:signInWithIdp" -> {
                val post = b["postBody"]?.jsonPrimitive?.content.orEmpty()
                if (b.containsKey("sessionId") || !post.endsWith("&providerId=google.com")) null
                else api.signInWithGoogle(post.removePrefix("id_token=").removeSuffix("&providerId=google.com"), b["idToken"]?.jsonPrimitive?.content)
            }
            op == "accounts:lookup" -> api.lookup(str(b, "idToken"))
            op == "accounts:sendOobCode" -> if (str(b, "requestType") == "VERIFY_EMAIL") api.sendVerifyEmail(str(b, "idToken")) else api.sendPasswordReset(str(b, "email"))
            op == "accounts:update" -> when {
                b.containsKey("password") -> api.changePassword(str(b, "idToken"), str(b, "password"))
                b.containsKey("deleteProvider") -> api.unlink(str(b, "idToken"), b["deleteProvider"]!!.jsonArray.map { it.jsonPrimitive.content })
                b.containsKey("deleteAttribute") -> api.dropProfile(str(b, "idToken"))
                else -> null
            }
            op == "accounts:delete" -> api.deleteAccount(str(b, "idToken"))
            else -> null
        }
    }

    @Test fun everyRequestAndAnswerOfEveryFixtureRoundTripsThroughTheClient() {
        var performed = 0
        var skipped = 0
        val ops = mutableSetOf<String>()
        for (name in Fixtures.names) {
            for (s in steps(name)) {
                val locale = s.headers["x-firebase-locale"] ?: "en"
                ScriptedServer(locale = locale).use { srv ->
                    srv.defaultReply = { Reply(s.status, s.response.toString()) }
                    val result = runBlocking { perform(srv.api, s) }
                    if (result == null) { skipped++; return@use }
                    performed++
                    ops.add(s.url.path.substringAfterLast('/'))
                    val seen = srv.seen.single()
                    val where = "$name ${s.url.path}"
                    assertEquals(where, s.method, seen.method)
                    assertEquals(where, s.url.path, seen.path)
                    assertEquals(where, s.url.query, seen.query)
                    assertEquals(where, s.url.host, seen.host)
                    if (s.headers["x-firebase-locale"] != null) assertEquals(where, s.headers["x-firebase-locale"], seen.headers["x-firebase-locale"])
                    when (s.format) {
                        "json" -> assertEquals(where, s.body, seen.json)
                        "form" -> assertEquals(where, (s.body as JsonPrimitive).content.split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }, seen.form)
                        else -> assertTrue(where, seen.json == null && seen.form == null)
                    }
                    srv.assertClean()
                    if (s.status in 200..299) assertEquals(where, s.response, (result as ApiResult.Ok).data)
                    else {
                        val f = result as ApiResult.Fail
                        assertEquals(where, if (s.status >= 500) ApiResult.Kind.SERVER else ApiResult.Kind.REJECTED, f.kind)
                        if (s.status >= 500) return@use
                        assertEquals(where, AuthApi.errorCode(s.response["error"]!!.jsonObject["message"]!!.jsonPrimitive.content), f.code)
                    }
                }
            }
        }
        assertTrue("performed $performed steps", performed > 60)
        assertTrue("skipped $skipped steps", skipped in 1..60)
        assertEquals(
            setOf("accounts:signUp", "accounts:signInWithPassword", "accounts:signInWithIdp", "accounts:lookup", "accounts:sendOobCode", "accounts:update", "accounts:delete", "passwordPolicy", "token"),
            ops,
        )
    }
}
