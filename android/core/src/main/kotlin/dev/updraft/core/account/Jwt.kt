package dev.updraft.core.account

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Token parsing and claim checks (docs/ACCOUNTS-SPEC.md 4.3).
 *
 * No client verifies an RS256 signature locally, on purpose, and nothing here relies on one: Identity Toolkit verifies the tokens it accepts, and the
 * Firebase ID token is only ever sent back to Google. These checks bind a response to OUR request (project, nonce, audience) and catch configuration
 * mistakes. Because account state is never an input to a gate (AC1), a forged token that passed would change a label on a screen and nothing else.
 *
 * A token is split on dots (exactly three parts), decoded with a strict base64url decoder, parsed as JSON, at most 8 KiB. The clock skew allowance
 * of 300 s applies to `iat` and `auth_time` only: an `exp` in the past is never forgiven.
 */
object Jwt {
    const val MAX_BYTES: Int = 8 * 1024
    const val SKEW_SECONDS: Long = 300

    private fun isB64Url(s: String): Boolean = s.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }
    private val GOOGLE_ISS = setOf("https://accounts.google.com", "accounts.google.com")

    class Parsed(val header: JsonObject, val claims: JsonObject) {
        override fun toString(): String = "Parsed(redacted)"
    }

    sealed interface Check {
        class Ok(val claims: JsonObject) : Check {
            override fun toString(): String = "Ok"
        }

        data class Fail(val reason: String) : Check
    }

    /** Strict base64url (RFC 4648 section 5, no padding, no whitespace, no standard-alphabet characters), or null. */
    fun decodeBase64Url(s: String): ByteArray? {
        if (!isB64Url(s) || s.length % 4 == 1) return null
        return try { Base64.getUrlDecoder().decode(s) } catch (_: IllegalArgumentException) { null }
    }

    private fun jsonPart(s: String): JsonObject? {
        val bytes = decodeBase64Url(s)?.takeIf { it.isNotEmpty() } ?: return null
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) { return null }
        return try { Json.parseToJsonElement(text).jsonObject } catch (_: SerializationException) { null } catch (_: IllegalArgumentException) { null }
    }

    /** The header and the claims of a well-formed three-part token under 8 KiB, or null. */
    fun parse(token: String): Parsed? {
        if (token.isEmpty() || token.length > MAX_BYTES || token.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        val parts = token.split('.')
        if (parts.size != 3 || !isB64Url(parts[2])) return null
        val header = jsonPart(parts[0]) ?: return null
        val claims = jsonPart(parts[1]) ?: return null
        return Parsed(header, claims)
    }

    /** Equal strings, compared without stopping at the first difference. */
    fun constantTimeEqual(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.num(k: String): Double? = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

    /**
     * The Firebase ID token the service gave us: alg RS256; iss `https://securetoken.google.com/<projectId>`; aud `<projectId>`; sub non-empty, at most 128
     * characters and equal to the response's [localId]; exp in the future; iat and auth_time not in the future (300 s of skew).
     */
    fun checkFirebaseIdToken(token: String, projectId: String, localId: String, nowMs: Long): Check {
        val t = parse(token) ?: return Check.Fail("malformed")
        val c = t.claims
        if (t.header.str("alg") != "RS256") return Check.Fail("alg")
        if (c.str("iss") != "https://securetoken.google.com/$projectId") return Check.Fail("iss")
        if (c.str("aud") != projectId) return Check.Fail("aud")
        val sub = c.str("sub")
        if (sub == null || sub.isEmpty() || sub.length > 128 || sub != localId) return Check.Fail("sub")
        val nowSec = Math.floorDiv(nowMs, 1000L)
        val exp = c.num("exp")
        if (exp == null || exp <= nowSec) return Check.Fail("exp")
        val iat = c.num("iat")
        if (iat == null || iat > nowSec + SKEW_SECONDS) return Check.Fail("iat")
        val authTime = c.num("auth_time")
        if (authTime == null || authTime > nowSec + SKEW_SECONDS) return Check.Fail("auth_time")
        return Check.Ok(c)
    }

    /**
     * A Google ID token (Android, iOS): iss accounts.google.com; aud the configured client id; nonce equal to the one of this request (constant time);
     * exp in the future; `email_verified` present; and `azp`, when both it and [azp] are given, equal.
     */
    fun checkGoogleIdToken(token: String, audience: String, nonce: String, azp: String? = null, nowMs: Long): Check {
        val t = parse(token) ?: return Check.Fail("malformed")
        val c = t.claims
        if (t.header.str("alg") != "RS256") return Check.Fail("alg")
        if (c.str("iss") !in GOOGLE_ISS) return Check.Fail("iss")
        if (audience.isEmpty() || c.str("aud") != audience) return Check.Fail("aud")
        val tokenAzp = c.str("azp")
        if (azp != null && tokenAzp != null && tokenAzp != azp) return Check.Fail("azp")
        if (nonce.isEmpty() || !constantTimeEqual(c.str("nonce") ?: "", nonce)) return Check.Fail("nonce")
        val exp = c.num("exp")
        if (exp == null || exp <= Math.floorDiv(nowMs, 1000L)) return Check.Fail("exp")
        if (!c.containsKey("email_verified")) return Check.Fail("email_verified")
        return Check.Ok(c)
    }
}
