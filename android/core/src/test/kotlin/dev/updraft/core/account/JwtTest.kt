package dev.updraft.core.account

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T-TOKEN (ACCOUNTS-SPEC 4.3): one failing case per check. */
class JwtTest {
    private val now = FAKE_START_MS
    private val sec = now / 1000
    private fun fb(mutate: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit = {}) = Mint.firebase("uid-1", "a@example.com", true, sec, mutate = mutate)
    private fun checkFb(t: String, localId: String = "uid-1", project: String = FAKE_PROJECT, at: Long = now) = Jwt.checkFirebaseIdToken(t, project, localId, at)
    private fun failFb(t: String, reason: String, localId: String = "uid-1", project: String = FAKE_PROJECT, at: Long = now) = assertEquals(Jwt.Check.Fail(reason), checkFb(t, localId, project, at))
    private fun g(nonce: String? = "n-1", mutate: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit = {}) = Mint.google("sub-1", "x@gmail.com", nonce, sec, mutate = mutate)
    private fun checkG(t: String, nonce: String = "n-1", aud: String = FAKE_WEB_CLIENT, azp: String? = null, at: Long = now) = Jwt.checkGoogleIdToken(t, aud, nonce, azp, at)

    @Test fun aGoodFirebaseTokenPasses() { assertTrue(checkFb(fb()) is Jwt.Check.Ok) }

    @Test fun firebaseTokenChecksFailOneByOne() {
        failFb(Mint.jwt(Mint.claims(fb()), alg = "none"), "alg")
        failFb(Mint.jwt(Mint.claims(fb()), alg = "HS256"), "alg")
        failFb(fb { it["iss"] = JsonPrimitive("https://securetoken.google.com/other-project") }, "iss")
        failFb(fb { it["iss"] = JsonPrimitive("https://accounts.google.com") }, "iss")
        failFb(fb { it["aud"] = JsonPrimitive("other-project") }, "aud")
        failFb(fb { it["sub"] = JsonPrimitive("") }, "sub")
        failFb(fb { it["sub"] = JsonPrimitive("x".repeat(129)) }, "sub")
        failFb(fb(), "sub", localId = "uid-2")
        failFb(fb(), "iss", project = "another-project-1") // aud and iss both name the project: the issuer is checked first
        failFb(fb { it["exp"] = JsonPrimitive(sec - 1) }, "exp")
        failFb(fb { it.remove("exp") }, "exp")
        failFb(fb { it["exp"] = JsonPrimitive("9999999999") }, "exp") // a string is not a number
        failFb(fb { it["iat"] = JsonPrimitive(sec + 301) }, "iat")
        failFb(fb { it["auth_time"] = JsonPrimitive(sec + 301) }, "auth_time")
        assertTrue("300 s of skew on iat", checkFb(fb { it["iat"] = JsonPrimitive(sec + 300) }) is Jwt.Check.Ok)
        failFb(fb(), "exp", at = now + 3_601_000) // expired one hour later: exp is never forgiven
    }

    @Test fun anExpiredTokenIsNotForgivenBySkew() { failFb(fb { it["exp"] = JsonPrimitive(sec - 200) }, "exp") }

    @Test fun malformedTokensAreRejectedByTheParser() {
        val good = fb()
        val parts = good.split('.')
        for (bad in listOf("", "a.b", "${good}.extra", "a.b.c.d", good.replace('.', ' '), "${parts[0]}.${parts[1]}.sig+/=", "${parts[0]}.!!!.${parts[2]}", "${parts[0]}.${parts[1]}A.${parts[2]}", "${parts[0]}..${parts[2]}", "e30.e30.e30".replace("e30", "AAAA"), "${parts[0]}.W10.${parts[2]}")) {
            assertNull(bad, Jwt.parse(bad))
        }
        assertNotNull(Jwt.parse(good))
    }

    @Test fun aTokenOverEightKibIsRefused() {
        val big = Mint.jwt(kotlinx.serialization.json.JsonObject(Mint.claims(fb()) + ("pad" to JsonPrimitive("a".repeat(9000)))))
        assertNull(Jwt.parse(big))
        assertEquals(Jwt.Check.Fail("malformed"), checkFb(big))
    }

    @Test fun base64UrlIsStrict() {
        assertNull(Jwt.decodeBase64Url("ab+/"))
        assertNull(Jwt.decodeBase64Url("ab=="))
        assertNull(Jwt.decodeBase64Url("a"))
        assertNull(Jwt.decodeBase64Url("a b"))
        assertTrue(Jwt.decodeBase64Url("aGVsbG8")!!.decodeToString() == "hello")
        assertNull(Jwt.parse(Mint.jwt(Mint.claims(fb())).replace(Regex("^[^.]+"), "/w")))
    }

    @Test fun aGoodGoogleTokenPasses() { assertTrue(checkG(g()) is Jwt.Check.Ok) }

    @Test fun googleTokenChecksFailOneByOne() {
        assertEquals(Jwt.Check.Fail("alg"), checkG(Mint.jwt(Mint.claims(g()), alg = "none")))
        assertEquals(Jwt.Check.Fail("iss"), checkG(g { it["iss"] = JsonPrimitive("https://evil.example") }))
        assertEquals(Jwt.Check.Fail("iss"), checkG(g { it["iss"] = JsonPrimitive("https://accounts.google.com.evil.example") }))
        assertTrue(checkG(g { it["iss"] = JsonPrimitive("accounts.google.com") }) is Jwt.Check.Ok)
        assertEquals(Jwt.Check.Fail("aud"), checkG(g(), aud = "100000000009-other.apps.googleusercontent.com"))
        assertEquals(Jwt.Check.Fail("aud"), checkG(g(), aud = ""))
        assertEquals(Jwt.Check.Fail("nonce"), checkG(g(nonce = "other")))
        assertEquals(Jwt.Check.Fail("nonce"), checkG(g(nonce = null)))
        assertEquals(Jwt.Check.Fail("nonce"), checkG(g(nonce = ""), nonce = ""))
        assertEquals(Jwt.Check.Fail("nonce"), checkG(g(), nonce = ""))
        assertEquals(Jwt.Check.Fail("exp"), checkG(g { it["exp"] = JsonPrimitive(sec - 1) }))
        assertEquals(Jwt.Check.Fail("email_verified"), checkG(g { it.remove("email_verified") }))
        assertEquals(Jwt.Check.Fail("azp"), checkG(g { it["azp"] = JsonPrimitive("someone-else") }, azp = "me"))
        assertTrue(checkG(g { it["azp"] = JsonPrimitive("me") }, azp = "me") is Jwt.Check.Ok)
        assertEquals(Jwt.Check.Fail("malformed"), checkG("a.b.c"))
    }

    @Test fun theNonceIsComparedInConstantTimeAndExactly() {
        assertTrue(Jwt.constantTimeEqual("abc", "abc"))
        assertTrue(!Jwt.constantTimeEqual("abc", "abd"))
        assertTrue(!Jwt.constantTimeEqual("abc", "abcd"))
        assertTrue(!Jwt.constantTimeEqual("", "a"))
    }
}
