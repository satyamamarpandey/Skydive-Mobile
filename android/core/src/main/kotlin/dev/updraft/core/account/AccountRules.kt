package dev.updraft.core.account

import dev.updraft.core.data.SharedData
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** Why a typed email address or password was refused before anything was sent (3.1, 3.10). The caller maps each to a catalogue string. */
enum class RuleFailure { EMAIL_SHAPE, SHORT, LONG, DERIVED, COMMON }

/** `ok` or the first failure; [min] says how long a short password must be, [max] how long a long one may be. */
data class RuleResult(val failure: RuleFailure? = null, val min: Int = 0, val max: Int = 0) {
    val ok: Boolean get() = failure == null
}

/**
 * Local rules of the optional account feature (docs/ACCOUNTS-SPEC.md 3.1, 3.10): email shape and password rules. None of this is a security boundary
 * (anyone can call the REST API directly): it keeps honest mistakes from reaching the service and says plainly what is wrong.
 */
object AccountRules {
    const val MIN_PASSWORD: Int = 12
    const val MAX_PASSWORD: Int = 128
    private const val MAX_EMAIL_BYTES = 254

    /** The 200 most common long passwords of `shared/data/common-passwords.json`: lower-case, compared case-folded and byte for byte. No network. */
    val common: Set<String> by lazy {
        val o = Json.parseToJsonElement(SharedData.text("common-passwords.json")).jsonObject
        (o["passwords"] as JsonArray).map { (it as JsonPrimitive).content }.toSet()
    }

    private fun isControl(ch: Char): Boolean = ch.code in 0x00..0x1f || ch.code in 0x7f..0x9f || ch == '\u2028' || ch == '\u2029'

    /** Email shape (3.1): one @, at most 254 bytes, no control characters, no spaces, a dotted domain. Never says that an address exists. */
    fun checkEmail(email: String): RuleResult {
        val bad = RuleResult(RuleFailure.EMAIL_SHAPE)
        if (email.isEmpty() || email.toByteArray(Charsets.UTF_8).size > MAX_EMAIL_BYTES) return bad
        if (email.any { isControl(it) || it.isWhitespace() || Character.isSpaceChar(it) }) return bad
        val at = email.indexOf('@')
        if (at < 1 || at != email.lastIndexOf('@') || at == email.length - 1) return bad
        val domain = email.substring(at + 1)
        if (!domain.contains('.') || domain.startsWith('.') || domain.endsWith('.') || domain.contains("..")) return bad
        return RuleResult()
    }

    /** The floor a client enforces: 12, raised (never lowered) by the service's policy, capped at 128 so that it can be met. */
    fun effectiveMinLength(policyMin: Int): Int = minOf(MAX_PASSWORD, maxOf(MIN_PASSWORD, if (policyMin > 0) policyMin else 0))

    /**
     * Password rules (3.10). The bytes typed are the bytes sent: no normalisation, no trimming. Fails with SHORT (min says how long), LONG, DERIVED (the
     * address, its local part or "updraft", case-folded) or COMMON (the bundled list).
     */
    fun checkPassword(password: String, email: String = "", policyMin: Int = 0): RuleResult {
        val min = effectiveMinLength(policyMin)
        val len = password.codePointCount(0, password.length)
        if (len < min) return RuleResult(RuleFailure.SHORT, min = min)
        if (len > MAX_PASSWORD) return RuleResult(RuleFailure.LONG, max = MAX_PASSWORD)
        val folded = password.lowercase(Locale.ROOT)
        val addr = email.trim().lowercase(Locale.ROOT)
        val local = addr.substringBefore('@')
        if (folded == "updraft" || (addr.isNotEmpty() && folded == addr) || (local.isNotEmpty() && folded == local)) return RuleResult(RuleFailure.DERIVED)
        if (folded in common) return RuleResult(RuleFailure.COMMON)
        return RuleResult()
    }
}
