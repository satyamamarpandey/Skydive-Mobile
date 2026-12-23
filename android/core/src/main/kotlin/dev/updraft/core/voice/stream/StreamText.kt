package dev.updraft.core.voice.stream

import dev.updraft.core.text.UnicodeSets
import dev.updraft.core.text.fold
import dev.updraft.core.text.isJsSpaceInternal

/*
 * Tokens and phrases of ClauseStream (docs/REALTIME-VOICE-SPEC.md 4.2). A port of the top of js/stream.js: spaced text is cut into the
 * maximal runs between white space and the marks below, Han and kana are one item per code point (no word segmenter: its boundaries would
 * differ between Node, the JVM and Foundation). `s` and `e` are UTF-16 offsets into the text.
 */

/** One token (or one mark) of a transcript. [f] is the folded form; a mark's [f] is the mark itself. */
internal class Item(val s: Int, val e: Int, val t: String, val f: String, val mark: Boolean = false, val conj: Boolean = false)

private val MARKS: Set<Int> = setOf(
    ',', ';', '.', '!', '?', '\u3001', '\u3002', '\uFF0C', '\uFF1B', '\uFF01', '\uFF1F', '\u060C', '\u061B', '\u06D4', '\u0964',
).map { it.code }.toSet()

private fun isCjk(cp: Int): Boolean =
    cp in UnicodeSets.han || cp in UnicodeSets.hiragana || cp in UnicodeSets.katakana || cp == 0x30FC || cp == 0x3005 || cp == 0x3006

internal fun tokenize(text: String): List<Item> {
    val items = ArrayList<Item>()
    var cur = -1
    var i = 0
    fun flush(end: Int) {
        if (cur < 0) return
        val t = text.substring(cur, end)
        val f = fold(t)
        if (f.isNotEmpty()) items.add(Item(cur, end, t, f))
        cur = -1
    }
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val n = Character.charCount(cp)
        val ch = text.substring(i, i + n)
        when {
            cp in MARKS || cp == 0x0A || cp == 0x0D -> { flush(i); items.add(Item(i, i + n, ch, ch, mark = true)) }
            isJsSpaceInternal(cp) -> flush(i)
            isCjk(cp) -> {
                flush(i)
                val f = fold(ch)
                if (f.isNotEmpty()) items.add(Item(i, i + n, ch, f))
            }
            cur < 0 -> cur = i
        }
        i += n
    }
    flush(i)
    return items
}

/** A phrase of a grammar as a list of folded tokens, tokenised like the text. */
internal fun phraseOf(str: String): List<String> = tokenize(fold(str)).filter { !it.mark }.map { it.f }

internal fun phrases(list: List<String>?): List<List<String>> = (list ?: emptyList()).map { phraseOf(it) }.filter { it.isNotEmpty() }

internal fun phraseAt(items: List<Item>, i: Int, ph: List<String>): Boolean {
    if (i < 0 || i + ph.size > items.size) return false
    for (k in ph.indices) if (items[i + k].mark || items[i + k].f != ph[k]) return false
    return true
}

internal fun longestAt(items: List<Item>, i: Int, list: List<List<String>>): Int {
    var best = 0
    for (ph in list) if (ph.size > best && phraseAt(items, i, ph)) best = ph.size
    return best
}

/** items[end - ph.length, end) equals [ph]. */
internal fun endsWithPhrase(items: List<Item>, end: Int, ph: List<String>): Boolean {
    val a = end - ph.size
    return a >= 0 && phraseAt(items, a, ph)
}

/** [fs] contains [ph] as a run of consecutive folded strings. */
internal fun containsPhrase(fs: List<String>, ph: List<String>): Boolean {
    var i = 0
    while (i + ph.size <= fs.size) {
        var ok = true
        var k = 0
        while (k < ph.size && ok) { ok = fs[i + k] == ph[k]; k++ }
        if (ok) return true
        i++
    }
    return false
}

private fun isKeptByCleaner(cp: Int): Boolean =
    cp in UnicodeSets.letter || cp in UnicodeSets.decimalDigit || cp in UnicodeSets.mark || cp in UnicodeSets.format ||
        isJsSpaceInternal(cp) || cp == '\''.code || cp == 0x2019

/** `fold(raw.replace(/[^\p{L}\p{Nd}\p{M}\p{Cf}\s'’]/gu, ' ').replace(/’/g, "'")).split(' ').filter(Boolean)`. */
internal fun cleanTokens(raw: String): List<String> {
    val sb = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        val cp = raw.codePointAt(i)
        i += Character.charCount(cp)
        when {
            cp == 0x2019 -> sb.append('\'')
            isKeptByCleaner(cp) -> sb.appendCodePoint(cp)
            else -> sb.append(' ')
        }
    }
    return fold(sb.toString()).split(' ').filter { it.isNotEmpty() }
}

/** Removes the polite words of a language ([fills], longest first) from [tokens]. */
internal fun dropFill(tokens: List<String>, fills: List<List<String>>): List<String> {
    val sorted = fills.sortedByDescending { it.size } // stable, as Array.prototype.sort is
    val out = ArrayList<String>()
    var i = 0
    while (i < tokens.size) {
        val hit = sorted.firstOrNull { f -> i + f.size <= tokens.size && f.indices.all { k -> tokens[i + k] == f[k] } }
        if (hit != null) i += hit.size else { out.add(tokens[i]); i++ }
    }
    return out
}
