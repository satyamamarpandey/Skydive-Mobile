package dev.updraft.core.instant

import dev.updraft.core.commands.normalizeKey
import dev.updraft.core.commands.quote
import dev.updraft.core.text.UnicodeSets
import dev.updraft.core.text.fold
import dev.updraft.core.text.isJsSpaceInternal
import java.util.Locale

const val REPEAT_WINDOW_MS: Long = 15_000
private const val NOTCH = 120
private const val PAGE_FRACTION = 0.85
private val EARLY = setOf("scroll", "page", "again", "clear")
private const val TRAILING_EXTRA = "\u0964\u06D4\u3002\u061F\uFF01\uFF1F.!?"
private const val TASKY_PUNCT = ",;:!?\u060C\u061B\u3001\uFF0C\uFF1B\uFF1A"

/** The pixel size of the screen the scroll commands are centred on. */
data class ScreenSize(val width: Double = 360.0, val height: Double = 640.0)

/** A scroll the matcher produced, for "again" (`lastScroll`). */
data class LastScroll(val dy: Long, val at: Long)

/** Result of one match: the kind of command and its text (`{kind, out}`). */
data class InstantMatch(val kind: String, val out: String)

/** Any decimal digit to its ASCII digit (Arabic-Indic, Devanagari, full-width ...). */
fun asciiDigits(s: String): String {
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        i += Character.charCount(cp)
        if (cp in UnicodeSets.decimalDigit) {
            var z = cp
            while ((z - 1) in UnicodeSets.decimalDigit) z--
            sb.append(((cp - z) % 10).toString())
        } else {
            sb.appendCodePoint(cp)
        }
    }
    return sb.toString()
}

/** `[speech language, UI language, 'en']` without repeats: the order grammars are tried in. */
fun grammarOrder(langs: List<String>?): List<String> {
    val out = ArrayList<String>()
    for (l in (langs ?: emptyList()) + "en") {
        val k = l.lowercase(Locale.ROOT).split('-')[0]
        if (k.isNotEmpty() && k !in out) out.add(k)
    }
    return out
}

private class Tok(val text: String, val index: Int)

private fun isSpace(c: Char) = isJsSpaceInternal(c.code)

private fun tokenize(s: String): List<Tok> {
    val out = ArrayList<Tok>()
    var i = 0
    while (i < s.length) {
        if (isSpace(s[i])) { i++; continue }
        var j = i
        while (j < s.length && !isSpace(s[j])) j++
        out.add(Tok(s.substring(i, j), i))
        i = j
    }
    return out
}

private fun phraseKey(p: String): List<String> = p.split(' ')

private fun startsWithPhrase(tokens: List<String>, i: Int, phrases: List<String>): Int {
    var best = 0
    for (ph in phrases) {
        val w = phraseKey(ph)
        if (w.size > best && w.indices.all { k -> tokens.getOrNull(i + k) == w[k] }) best = w.size
    }
    return best
}

private fun startsWithSuffix(tokens: List<String>, phrases: List<String>): Int {
    var best = 0
    for (ph in phrases) {
        val w = phraseKey(ph)
        if (w.size > best && w.size <= tokens.size && w.indices.all { k -> tokens[tokens.size - w.size + k] == w[k] }) best = w.size
    }
    return best
}

private fun isNameChar(cp: Int, extra: String): Boolean =
    cp in UnicodeSets.letter || cp in UnicodeSets.mark || cp in UnicodeSets.number || (cp < 128 && extra.indexOf(cp.toChar()) >= 0)

/** `/^[\p{L}\p{M}\p{N} .'&+-]{1,40}$/u` and its 30-character, space-free sibling. */
private fun nameOk(s: String, extra: String, max: Int): Boolean {
    var n = 0
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        i += Character.charCount(cp)
        if (!isNameChar(cp, extra)) return false
        n++
    }
    return n in 1..max
}

private const val NAME_EXTRA = " .'&+-"
private const val GOTO_EXTRA = "'&+-"

private fun isOpenQuote(c: Char) = c == '"' || c == '\'' || c == '\u00AB' || c == '\u201C'
private fun isCloseQuote(c: Char) = c == '"' || c == '\'' || c == '\u00BB' || c == '\u201D'
private fun isOpenQuoteCompact(c: Char) = isOpenQuote(c) || c == '\u300C' || c == '\u300E'
private fun isCloseQuoteCompact(c: Char) = isCloseQuote(c) || c == '\u300D' || c == '\u300F'

/** `s.replace(/^["'«“]|["'»”]$/g, '')`. */
private fun stripQuotes(s: String, open: (Char) -> Boolean = ::isOpenQuote, close: (Char) -> Boolean = ::isCloseQuote): String {
    var a = 0
    var b = s.length
    if (b > 0 && open(s[0])) a = 1
    if (b > a && close(s[b - 1])) b--
    return s.substring(a, b)
}

private fun jsRound(d: Double): Long = Math.floor(d + 0.5).toLong()

private fun String.jsTrimmed(): String {
    var a = 0
    var b = length
    while (a < b && isSpace(this[a])) a++
    while (b > a && isSpace(this[b - 1])) b--
    return substring(a, b)
}

/** The strict scroll grammar's reading of a phrase. */
private class ScrollRead(val page: Boolean, val sign: Int, val notches: Int)

/**
 * Instant commands: a small grammar matched before any model call (`InstantMatcher` of js/instant.js). A match is ordinary
 * command lines that go through the same gate and mode as model output. [now] is the clock for "again" (pinned in tests).
 */
class InstantMatcher(private val now: () -> Long = System::currentTimeMillis) {
    var lastScroll: LastScroll? = null
        private set

    /** Returns command text (one command per line) or null. [langs]: language tags, most specific first. */
    fun match(phrase: String?, screen: ScreenSize = ScreenSize(), langs: List<String>? = null): String? = run(phrase, screen, langs, false)?.out

    /** Like [match], but only for scroll, page, again/more and clear: nothing that opens, types, presses or goes back. */
    fun matchEarly(phrase: String?, screen: ScreenSize = ScreenSize(), langs: List<String>? = null, peek: Boolean = false): String? {
        val keep = lastScroll
        val r = run(phrase, screen, langs, true)
        if (peek) lastScroll = keep // a peek must not count as a scroll
        return if (r != null && r.kind in EARLY) r.out else null
    }

    /**
     * The kind of command a phrase would be ("scroll", "page", "again", "clear", "back", "home", "open", ...) without counting a scroll, or null.
     * The voice code (A10) decides on partial results with it: nothing is run here, and the matcher's memory of the last scroll is not changed.
     */
    fun peekKind(phrase: String?, screen: ScreenSize = ScreenSize(), langs: List<String>? = null): String? {
        val keep = lastScroll
        val r = run(phrase, screen, langs, false)
        lastScroll = keep
        return r?.kind
    }

    /**
     * A peek with a memory of the last scroll that the caller owns (the clause stream threads one through the clauses of an utterance as if each
     * had run): the match, and the memory after it. The matcher's own memory is not changed.
     */
    fun peekWith(phrase: String?, screen: ScreenSize, langs: List<String>?, memory: LastScroll?): Pair<InstantMatch?, LastScroll?> {
        val keep = lastScroll
        lastScroll = memory
        val r = run(phrase, screen, langs, false)
        val after = lastScroll
        lastScroll = keep
        return r to after
    }

    private fun run(phrase: String?, screen: ScreenSize, langs: List<String>?, earlyOnly: Boolean): InstantMatch? {
        val raw = (phrase ?: "").jsTrimmed()
        if (raw.isEmpty()) return null
        for (lang in grammarOrder(langs)) {
            val g = Grammars.get(lang) ?: continue
            val r = if (g.nospace) matchCompact(g, raw, screen, earlyOnly) else matchWith(g, raw, screen, earlyOnly)
            if (r != null) return r
        }
        return null
    }

    private fun trimTrailing(s: String): String {
        var b = s.length
        while (b > 0 && (isSpace(s[b - 1]) || TRAILING_EXTRA.indexOf(s[b - 1]) >= 0)) b--
        return s.substring(0, b)
    }

    private fun stripSemi(w: String): String {
        var b = w.length
        while (b > 0 && (w[b - 1] == ',' || w[b - 1] == ';' || w[b - 1] == ':')) b--
        return w.substring(0, b)
    }

    private fun matchWith(g: Grammar, raw: String, screen: ScreenSize, earlyOnly: Boolean): InstantMatch? {
        var orig = trimTrailing(asciiDigits(raw).replace('\u2018', '\'').replace('\u2019', '\'').replace('\u02BC', '\'')).jsTrimmed()
        if (orig.isEmpty()) return null
        var toks = tokenize(orig)
        var folded = toks.map { fold(it.text) }
        fun strip(front: Boolean) {
            while (true) {
                var n = 0
                val cmp = folded.map { stripSemi(it) }
                if (front) {
                    n = startsWithPhrase(cmp, 0, g.polite)
                    if (n == 0 && cmp.isNotEmpty() && cmp[0] in g.politeNamed && folded.size > 2) n = 2 // "hey jarvis, ..."
                } else {
                    for (ph in g.politeEnd) {
                        val w = phraseKey(ph)
                        if (w.size > n && w.size < folded.size && w.indices.all { k -> folded[folded.size - w.size + k] == w[k] }) n = w.size
                    }
                }
                if (n == 0 || n >= folded.size) return
                if (front) { toks = toks.drop(n); folded = folded.drop(n) } else { toks = toks.dropLast(n); folded = folded.dropLast(n) }
            }
        }
        strip(true)
        strip(false)
        if (toks.isEmpty()) return null
        val last = toks.last()
        orig = orig.substring(toks[0].index, last.index + last.text.length)
        val base = toks[0].index
        val rel = toks.map { Tok(it.text, it.index - base) }
        val p = folded.joinToString(" ")
        if (p.isEmpty()) return null
        val cx = jsRound(screen.width / 2)
        val cy = jsRound(screen.height / 2)

        // "type ..." keeps everything after the verb verbatim (from the original phrase), tasky or not.
        if (!earlyOnly) {
            val n = startsWithPhrase(folded, 0, g.type)
            if (n > 0 && n < rel.size) {
                val restFold = folded.drop(n).joinToString(" ")
                val task = g.typeTask.any { ph -> restFold == ph || restFold.startsWith("$ph ") }
                if (!task) return InstantMatch("type", "type ${quote(stripQuotes(orig.substring(rel[n].index)))}\n")
            }
        }

        // Verb-final languages (Turkish, Bengali, Urdu): the text comes first and the verb last ("merhaba yaz").
        if (!earlyOnly && g.typeFinal.isNotEmpty()) {
            val nf = startsWithSuffix(folded, g.typeFinal)
            if (nf > 0 && nf < folded.size) {
                val textToks = folded.subList(0, folded.size - nf)
                val textFold = textToks.joinToString(" ")
                val task = g.typeTask.any { ph -> textFold == ph || textFold.endsWith(" $ph") } || textToks.any { it in g.tasky || it in g.openFinal }
                val lastTok = rel[folded.size - nf - 1]
                if (!task) return InstantMatch("type", "type ${quote(stripQuotes(orig.substring(0, lastTok.index + lastTok.text.length)))}\n")
            }
        }

        if (p in g.again || p in g.more) {
            val last0 = lastScroll
            if (last0 == null || now() - last0.at > REPEAT_WINDOW_MS) return null
            val dy = if (p in g.more) jsRound(last0.dy / 2.0) else last0.dy
            return InstantMatch("again", scroll(cx, cy, dy))
        }

        if (!earlyOnly && g.goto.isNotEmpty()) {
            val n = startsWithPhrase(folded, 0, g.goto)
            if (n > 0) {
                var i = n
                if (folded.getOrNull(i) in g.articles && folded.size > i + 1) i++
                var end = folded.size
                if (end - 1 > i && folded[end - 1] in g.appWord) end--
                if (end - i == 1 && nameOk(rel[i].text, GOTO_EXTRA, 30) && folded[i] !in g.gotoNot) {
                    return InstantMatch("open", "open ${quote(rel[i].text)}\n")
                }
            }
        }

        // Whole-phrase commands and the strict scroll grammar come before the "is this a task?" test.
        if (p in g.clear) return InstantMatch("clear", "clear\n")
        val sc = scrollOf(g, folded)
        if (sc != null) {
            val dy = if (sc.page) sc.sign * jsRound(screen.height * PAGE_FRACTION) else sc.sign.toLong() * sc.notches * NOTCH
            return InstantMatch(if (sc.page) "page" else "scroll", scroll(cx, cy, dy))
        }
        if (earlyOnly) return null
        if (p in g.back) return InstantMatch("back", "press back\n")
        if (p in g.home) return InstantMatch("home", "press home\n")

        var n = startsWithPhrase(folded, 0, g.press)
        var keyWord: String? = if (n > 0 && folded.size == n + 1) folded[n] else null
        if (keyWord == null) {
            for (ph in g.pressFinal) {
                val w = phraseKey(ph)
                if (folded.size == w.size + 1 && w.indices.all { k -> folded[1 + k] == w[k] }) { keyWord = folded[0]; break }
            }
        }
        if (keyWord != null) {
            val key = g.keys[keyWord] ?: if (g.lang == "en") normalizeKey(keyWord) else null
            if (key != null) return InstantMatch("press", "press ${normalizeKey(key) ?: key}\n")
        }

        if (folded.any { it in g.tasky } || orig.any { TASKY_PUNCT.indexOf(it) >= 0 }) return null

        // open <app>, with the verb first (most languages) or last (Hindi).
        var from = 0
        var to = folded.size
        n = startsWithPhrase(folded, 0, g.open)
        if (n > 0) {
            from = n
        } else {
            for (ph in g.openFinal) {
                val w = phraseKey(ph)
                if (w.size < folded.size && w.indices.all { k -> folded[folded.size - w.size + k] == w[k] }) { to = folded.size - w.size; break }
            }
            if (to == folded.size) return null
        }
        if (from < to && folded[from] in g.articles && to - from > 1) from++
        if (to - from > 1 && folded[to - 1] in g.appWord) to--
        if (to - from < 1) return null
        val name = orig.substring(rel[from].index, rel[to - 1].index + rel[to - 1].text.length).jsTrimmed()
        if (!nameOk(name, NAME_EXTRA, 40)) return null
        return InstantMatch("open", "open ${quote(name)}\n")
    }

    /**
     * Languages written without spaces: polite words, prefixes and suffixes are found on the string itself. Anything with a
     * "task" word inside, or a clause mark, goes to the model.
     */
    private fun matchCompact(g: Grammar, raw: String, screen: ScreenSize, earlyOnly: Boolean): InstantMatch? {
        var orig = trimTrailing(asciiDigits(raw)).jsTrimmed()
        if (orig.isEmpty()) return null
        var f = fold(orig)
        val aligned = f.length == orig.length
        for (guard in 0 until 4) {
            var n = 0
            var m = 0
            for (ph in g.polite) if (f.startsWith(ph) && ph.length > n) n = ph.length
            for (ph in g.politeEnd) if (f.endsWith(ph) && ph.length > m) m = ph.length
            if ((n == 0 && m == 0) || n + m >= f.length) break
            f = f.substring(n, f.length - m).jsTrimmed()
            if (aligned) orig = orig.substring(n, orig.length - m).jsTrimmed()
        }
        val body = if (aligned) orig else f
        val compact = buildString { for (c in f) if (!isSpace(c)) append(c) }
        if (compact.isEmpty()) return null
        val cx = jsRound(screen.width / 2)
        val cy = jsRound(screen.height / 2)
        fun longest(list: List<String>, test: (String) -> Boolean): String? = list.filter(test).sortedByDescending { it.length }.firstOrNull()
        fun isTask(rest: String) = g.typeTask.any { ph -> rest == ph || rest.startsWith(ph) }

        if (!earlyOnly) {
            val pre = longest(g.type) { ph -> f.startsWith(ph) && f.length > ph.length }
            if (pre != null) {
                val rest = body.substring(pre.length).jsTrimmed()
                if (rest.isNotEmpty() && !isTask(f.substring(pre.length).jsTrimmed())) {
                    return InstantMatch("type", "type ${quote(stripQuotes(rest, ::isOpenQuoteCompact, ::isCloseQuoteCompact))}\n")
                }
            }
            val suf = longest(g.typeFinal) { ph -> f.endsWith(ph) && f.length > ph.length }
            if (suf != null) {
                val rest = body.substring(0, body.length - suf.length).jsTrimmed()
                val restFold = fold(rest)
                if (rest.isNotEmpty() && !g.typeTask.any { ph -> restFold == ph || restFold.endsWith(ph) }) {
                    return InstantMatch("type", "type ${quote(stripQuotes(rest, ::isOpenQuoteCompact, ::isCloseQuoteCompact))}\n")
                }
            }
        }
        if (compact in g.again || compact in g.more) {
            val last0 = lastScroll
            if (last0 == null || now() - last0.at > REPEAT_WINDOW_MS) return null
            return InstantMatch("again", scroll(cx, cy, if (compact in g.more) jsRound(last0.dy / 2.0) else last0.dy))
        }
        if (compact in g.clear) return InstantMatch("clear", "clear\n")
        // scroll: the whole string cut into known words, longest first
        val tags = g.tags
        val maxLen = maxOf(1, tags.keys.maxOfOrNull { it.length } ?: 1)
        val toks = ArrayList<String>()
        var i = 0
        var ok = true
        while (i < compact.length) {
            var hit: String? = null
            var w = minOf(maxLen, compact.length - i)
            while (w >= 1) {
                val part = compact.substring(i, i + w)
                if (tags.containsKey(part)) { hit = part; break }
                w--
            }
            if (hit == null) {
                var d = 0
                while (d < 3 && i + d < compact.length && compact[i + d] in '0'..'9') d++
                if (d > 0) hit = compact.substring(i, i + d) else { ok = false; break }
            }
            toks.add(hit)
            i += hit.length
        }
        if (ok && toks.isNotEmpty()) {
            val sc = scrollOf(g, toks)
            if (sc != null) {
                val dy = if (sc.page) sc.sign * jsRound(screen.height * PAGE_FRACTION) else sc.sign.toLong() * sc.notches * NOTCH
                return InstantMatch(if (sc.page) "page" else "scroll", scroll(cx, cy, dy))
            }
        }
        if (earlyOnly) return null
        if (compact in g.back) return InstantMatch("back", "press back\n")
        if (compact in g.home) return InstantMatch("home", "press home\n")
        fun key(w: String): String? = g.keys[w]
        val pp = longest(g.press) { ph -> compact.startsWith(ph) && key(compact.substring(ph.length)) != null }
        if (pp != null) {
            val k = key(compact.substring(pp.length))!!
            return InstantMatch("press", "press ${normalizeKey(k) ?: k}\n")
        }
        val pf = longest(g.pressFinal) { ph -> compact.endsWith(ph) && key(compact.substring(0, compact.length - ph.length)) != null }
        if (pf != null) {
            val k = key(compact.substring(0, compact.length - pf.length))!!
            return InstantMatch("press", "press ${normalizeKey(k) ?: k}\n")
        }
        if (g.taskySub.any { compact.contains(it) } || orig.any { TASKY_PUNCT.indexOf(it) >= 0 }) return null
        var name: String? = null
        val op = longest(g.open) { ph -> f.startsWith(ph) && f.length > ph.length }
        if (op != null) {
            name = body.substring(op.length).jsTrimmed()
        } else {
            val of = longest(g.openFinal) { ph -> f.endsWith(ph) && f.length > ph.length }
            if (of != null) name = body.substring(0, body.length - of.length).jsTrimmed()
        }
        if (name == null) return null
        for (w in g.appWord) {
            if (name!!.length > w.length && fold(name).endsWith(w)) { name = name.substring(0, name.length - w.length).jsTrimmed(); break }
        }
        return if (name.isNotEmpty() && nameOk(name, NAME_EXTRA, 40)) InstantMatch("open", "open ${quote(name)}\n") else null
    }

    /** Tags every token; null unless the phrase is exactly a scroll or page command. */
    private fun scrollOf(g: Grammar, tokens: List<String>): ScrollRead? {
        val tags = g.tags
        if (tags.isEmpty()) return null
        val seq = ArrayList<String>()
        var i = 0
        while (i < tokens.size) {
            var hit: Pair<String, Int>? = null
            var w = minOf(g.maxPhraseWords, tokens.size - i)
            while (w >= 1) {
                val tag = tags[tokens.subList(i, i + w).joinToString(" ")]
                if (tag != null) { hit = tag to w; break }
                w--
            }
            if (hit == null) {
                val t = tokens[i]
                if (t.length in 1..3 && t.all { it in '0'..'9' }) hit = "N${minOf(30, maxOf(1, t.toInt()))}" to 1 else return null
            }
            seq.add(hit.first)
            i += hit.second
        }
        fun count(f: (String) -> Boolean) = seq.count(f)
        val nums = seq.filter { it.length > 1 && it[0] == 'N' && it.drop(1).all { c -> c in '0'..'9' } }
        val up = count { it == "U" || it == "UV" }
        val down = count { it == "D" || it == "DV" }
        if (up + down != 1) return null
        val sign = if (down > 0) 1 else -1
        if ("PAGE" in seq) {
            val verbs = count { it == "V" || it == "PV" || it == "UV" || it == "DV" }
            if (count { it == "PAGE" } != 1 || verbs > 1 || count { it == "DET" } > 1 || nums.isNotEmpty() || count { it == "LITTLE" || it == "LOT" || it == "MORE" } > 0) return null
            return ScrollRead(true, sign, 0)
        }
        // a scroll verb (or a verb that carries the direction) is required
        val v = count { it == "V" || it == "UV" || it == "DV" }
        if (v == 0) return null
        if (v > 1 || nums.size > 1) return null
        val amounts = count { it == "LITTLE" || it == "LOT" || it == "MORE" }
        if (amounts > 1 || (amounts > 0 && nums.isNotEmpty()) || count { it == "DET" } > 0) return null
        var notches = 3
        if (nums.isNotEmpty()) notches = nums[0].substring(1).toInt()
        else if ("LOT" in seq) notches = 8
        else if ("LITTLE" in seq) notches = 1
        else if ("MORE" in seq) notches = 3
        return ScrollRead(false, sign, minOf(30, maxOf(1, notches)))
    }

    private fun scroll(x: Long, y: Long, dy: Long): String {
        lastScroll = LastScroll(dy, now())
        return "scroll $x $y 0 $dy\n"
    }
}
