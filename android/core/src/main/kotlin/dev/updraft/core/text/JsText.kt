package dev.updraft.core.text

/** JavaScript string behaviour that differs from Kotlin's: white space is the set of `\s`, case mapping is locale-free. */
internal fun isJsSpace(cp: Int): Boolean = cp in UnicodeSets.jsSpace

internal fun String.jsTrimStart(): String {
    var i = 0
    while (i < length && isJsSpace(this[i].code)) i++
    return substring(i)
}

internal fun String.jsTrimEnd(): String {
    var j = length
    while (j > 0 && isJsSpace(this[j - 1].code)) j--
    return substring(0, j)
}

internal fun String.jsTrim(): String = jsTrimStart().jsTrimEnd()

/** `s.trim().split(/\s+/)` for a non-empty trimmed string, and `[]` for an empty one. */
internal fun String.jsSplitWords(): List<String> {
    val t = jsTrim()
    if (t.isEmpty()) return emptyList()
    val out = ArrayList<String>()
    var i = 0
    while (i < t.length) {
        var j = i
        while (j < t.length && !isJsSpace(t[j].code)) j++
        out.add(t.substring(i, j))
        while (j < t.length && isJsSpace(t[j].code)) j++
        i = j
    }
    return out
}

/** Code points of a string, as JavaScript's `for...of` yields them (a lone surrogate is one element). */
internal inline fun String.forEachCodePoint(action: (offset: Int, cp: Int) -> Unit) {
    var i = 0
    while (i < length) {
        val cp = codePointAt(i)
        action(i, cp)
        i += Character.charCount(cp)
    }
}

internal fun StringBuilder.appendCp(cp: Int): StringBuilder = appendCodePoint(cp)

/** [isJsSpace] for other packages of the core. */
fun isJsSpaceInternal(cp: Int): Boolean = isJsSpace(cp)

/** `JSON.stringify(s)` for a string: quotes, the short escapes, `\u00xx` for other controls and `\udxxx` for a lone surrogate. */
fun jsonQuote(s: String): String {
    val sb = StringBuilder(s.length + 2).append('"')
    var i = 0
    while (i < s.length) {
        val c = s[i]
        when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\u0008' -> sb.append('\\').append('b')
            c == '\u000C' -> sb.append("\\f")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' -> sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { sb.append(c).append(s[i + 1]); i++ }
            Character.isSurrogate(c) -> sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> sb.append(c)
        }
        i++
    }
    return sb.append('"').toString()
}
