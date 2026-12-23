package dev.updraft.core.device

import dev.updraft.core.text.displayText
import java.util.Locale

/**
 * The validators of the typed slots of a device line (docs/PHONE-COVERAGE-SPEC.md 5.3, rule 1 of the hand-offs). They run when the line is parsed,
 * before any token exists, so a value that is not what its slot says never reaches an intent. Each returns the normalised value or null; none
 * throws and none guesses.
 */
object Slots {
    const val MAX_TEXT = 200
    const val MAX_NAME = 60
    const val MAX_HOST = 80
    const val MAX_ADDRESS = 120

    /** Free text: what [displayText] makes of it (no control, format or odd space characters), 1 to [max] characters, not blank. Too long is refused, never cut. */
    fun text(raw: String?, max: Int = MAX_TEXT): String? {
        val t = displayText(raw ?: "")
        return t.takeIf { it.isNotEmpty() && it.length <= max }
    }

    /**
     * The words of a web search. The documentation of `ACTION_WEB_SEARCH` says that a query that starts with `http` or `https` opens that site instead of
     * searching, which would be a way round the question a spoken web address asks (rule 8 of 5.3): such a query, or one that carries `://`, is refused.
     */
    fun query(raw: String?): String? {
        val t = text(raw) ?: return null
        val l = t.lowercase(Locale.ROOT)
        if (l.startsWith("http") || l.contains("://")) return null
        return t
    }

    /**
     * True when [text] reads as a web address although it has no scheme: one word that starts with `www.`, or whose part before any path, query, port or user
     * part is a dotted name with a letters-only ending of at least two letters ("evil.example", "evil.example/login"). A browser that is handed such words as a
     * search may open the site instead of searching for it, which would be the spoken web address of rule 8 by another road: a spoken `device search` for them
     * asks first, exactly as `device web` does ([HandOff.Search.spokenConfirms]). Words with a space in them are a search and nothing else.
     */
    fun readsAsAddress(text: String): Boolean {
        val t = text.trim().lowercase(Locale.ROOT)
        if (t.isEmpty() || t.any { it.isWhitespace() }) return false
        if (t.startsWith("www.") && t.length > 4) return true
        val name = t.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').substringBefore(':')
        val labels = name.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() }) return false
        if (!labels.all { l -> l.all { it.isLetterOrDigit() || it == '-' } && !l.startsWith('-') && !l.endsWith('-') }) return false
        val last = labels.last()
        return last.length >= 2 && last.all { it.isLetter() }
    }

    /**
     * A number to put in a dialer or a message: ASCII digits and single spaces, at most one `+` and only first, 3 to 20 characters, at least three
     * digits. `*` and `#` are refused (carrier codes), so are letters and every other mark.
     */
    fun digits(raw: String?): String? {
        val t = (raw ?: "").trim().split(' ').filter { it.isNotEmpty() }.joinToString(" ")
        if (t.length !in 3..20) return null
        for ((i, c) in t.withIndex()) {
            val ok = c in '0'..'9' || c == ' ' || (c == '+' && i == 0)
            if (!ok) return null
        }
        if (t.startsWith("+ ")) return null
        if (t.count { it in '0'..'9' } < 3) return null
        return t
    }

    /**
     * A host name for `device web`: ASCII only, `a` to `z`, digits, dots and hyphens after lower-casing; at least two labels of 1 to 63 characters, none
     * starting or ending with a hyphen, none starting with `xn--` (no look-alike names by voice); a letters-only last label of at least two letters; at
     * most [MAX_HOST] characters; no path, no port, no user part. Returned lower-cased.
     */
    fun host(raw: String?): String? {
        val h = (raw ?: "").lowercase(Locale.ROOT)
        if (h.isEmpty() || h.length > MAX_HOST) return null
        if (h.any { !(it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-') }) return null
        val labels = h.split('.')
        if (labels.size < 2) return null
        for (l in labels) {
            if (l.isEmpty() || l.length > 63 || l.startsWith("-") || l.endsWith("-") || l.startsWith("xn--")) return null
        }
        val tld = labels.last()
        if (tld.length < 2 || tld.any { it !in 'a'..'z' }) return null
        return h
    }

    /** An email address for `device email`: one `@`, a local part of 1 to 64 of `a-z0-9._+-` (no leading, trailing or doubled dot) and a host that passes [host]. */
    fun address(raw: String?): String? {
        val a = (raw ?: "").lowercase(Locale.ROOT)
        if (a.isEmpty() || a.length > MAX_ADDRESS || a.count { it == '@' } != 1) return null
        val local = a.substringBefore('@')
        val host = host(a.substringAfter('@')) ?: return null
        if (local.isEmpty() || local.length > 64) return null
        if (local.any { !(it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '_' || it == '+' || it == '-') }) return null
        if (local.startsWith(".") || local.endsWith(".") || local.contains("..")) return null
        return "$local@$host"
    }

    /** A person's name for a new contact: letters, marks, digits and `. ' - &` with spaces, 1 to [MAX_NAME] characters. */
    fun name(raw: String?): String? {
        val t = text(raw, MAX_NAME) ?: return null
        var i = 0
        while (i < t.length) {
            val cp = t.codePointAt(i)
            i += Character.charCount(cp)
            val ok = Character.isLetter(cp) || Character.getType(cp) == Character.NON_SPACING_MARK.toInt() || Character.getType(cp) == Character.COMBINING_SPACING_MARK.toInt() ||
                Character.isDigit(cp) || cp == ' '.code || cp == '.'.code || cp == '\''.code || cp == '-'.code || cp == '&'.code
            if (!ok) return null
        }
        return t
    }
}
