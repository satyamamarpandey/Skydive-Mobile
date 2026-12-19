package dev.updraft.core.provider

import java.net.URLEncoder
import java.util.Base64

private const val WS = "\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff"

private val SECRET_PATTERNS: List<Regex> = listOf(
    Regex("sk-ant-[\\w-]{8,}"),
    Regex("sk-or-[\\w-]{8,}"),
    Regex("sk-[\\w-]{16,}"),
    Regex("AIza[\\w-]{20,}"),
    Regex("Bearer[$WS]+[\\w.~+/-]{12,}", RegexOption.IGNORE_CASE),
    Regex("(?:api[_-]?key|x-api-key|authorization)[\"'=:$WS]+[\\w.~+/-]{12,}", RegexOption.IGNORE_CASE),
)

private const val MARK = "[redacted]"

/** The spellings a server may echo a key in: as is, JSON-escaped, URL-encoded, base64 (Basic auth) and with the header word. */
private fun spellings(key: String): List<String> {
    val set = LinkedHashSet<String>()
    set.add(key)
    set.add(dev.updraft.core.text.jsonQuote(key).let { it.substring(1, it.length - 1) })
    set.add(URLEncoder.encode(key, Charsets.UTF_8))
    set.add(Base64.getEncoder().encodeToString(key.toByteArray(Charsets.UTF_8)).trimEnd('='))
    set.add(Base64.getUrlEncoder().withoutPadding().encodeToString(key.toByteArray(Charsets.UTF_8)))
    return set.filter { it.length >= 4 }.sortedByDescending { it.length }
}

/**
 * Removes the key (when long enough) and anything shaped like a credential from text. Keys must never reach a message (I13, A12).
 * Beyond the PWA's function: the key is also removed in its JSON-escaped, URL-encoded and base64 spellings, because a server that
 * echoes a rejected key may write it in any of them. A key shorter than [HostRules.MIN_KEY_CHARS] never reaches this code
 * (the configuration is refused), so the literal replacement is always safe.
 */
fun redact(text: String?, key: String? = null): String {
    var out = text ?: ""
    if (key != null && key.length >= HostRules.MIN_KEY_CHARS) {
        for (s in spellings(key)) out = out.replace(s, MARK)
    }
    for (re in SECRET_PATTERNS) out = re.replace(out, MARK)
    return out
}
