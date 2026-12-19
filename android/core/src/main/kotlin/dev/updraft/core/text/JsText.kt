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
