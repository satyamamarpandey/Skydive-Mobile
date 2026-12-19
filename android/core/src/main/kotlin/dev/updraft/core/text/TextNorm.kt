package dev.updraft.core.text

import java.text.Normalizer
import java.util.Locale

/*
 * Port of js/textnorm.js. No regular expression and no platform Unicode property is used: classes come from
 * UnicodeSets (exported by Node), case mapping is locale-free (Locale.ROOT), normalisation is java.text.Normalizer.
 */

private val SIGNS: Set<Int> = setOf('0', '1', '3', '4', '5', '7', '@', '$').map { it.code }.toSet()

private val ARABIC_MAP: Map<Int, Int> = mapOf(
    'أ' to 'ا', 'إ' to 'ا', 'آ' to 'ا', 'ٱ' to 'ا', 'ى' to 'ي', 'ی' to 'ي', 'ة' to 'ه', 'ہ' to 'ه', 'ھ' to 'ه', 'ە' to 'ه',
    'ۃ' to 'ه', 'ک' to 'ك',
).entries.associate { it.key.code to it.value.code }

private fun isArabicMark(c: Int): Boolean =
    c in 0x0610..0x061A || c == 0x0640 || c in 0x064B..0x065F || c == 0x0670 || c in 0x06D6..0x06DC ||
        c in 0x06DF..0x06E4 || c == 0x06E7 || c == 0x06E8 || c in 0x06EA..0x06ED || c in 0x08D3..0x08E1 || c in 0x08E3..0x08FF

private fun isDevanagariMark(c: Int): Boolean = c == 0x093C || c in 0x0951..0x0954

private fun isCasedScript(cp: Int): Boolean =
    cp in UnicodeSets.latin || cp in UnicodeSets.greek || cp in UnicodeSets.cyrillic



/** NFKC, line breaks and tabs to spaces, no format or control characters, single spaces. */
fun displayText(s: String?): String {
    val n = Normalizer.normalize(s ?: "", Normalizer.Form.NFKC)
    val sb = StringBuilder(n.length)
    var pendingSpace = false
    n.forEachCodePoint { _, cp ->
        val lineOrTab = cp == 0x0D || cp == 0x0A || cp == 0x09
        when {
            lineOrTab -> pendingSpace = sb.isNotEmpty()
            cp in UnicodeSets.format || cp in UnicodeSets.control -> Unit
            isJsSpace(cp) -> pendingSpace = sb.isNotEmpty()
            else -> {
                if (pendingSpace) sb.append(' ')
                pendingSpace = false
                sb.appendCodePoint(cp)
            }
        }
    }
    return sb.toString()
}

/** Match form A: case, accents and Arabic marks removed. */
fun fold(s: String?): String {
    val lowered = displayText(s).lowercase(Locale.ROOT)
        .replace("ß", "ss").replace("ı", "i").replace("ſ", "s")
    val t = Normalizer.normalize(lowered, Normalizer.Form.NFD)
    val out = StringBuilder(t.length)
    var lastBase = false
    t.forEachCodePoint { _, cp ->
        if (cp in UnicodeSets.mark) {
            // Marks that follow a Latin, Greek or Cyrillic letter go. Other scripts keep theirs.
            if (!lastBase) out.appendCodePoint(cp)
        } else {
            lastBase = isCasedScript(cp) || cp in SIGNS // a mark on a look-alike digit hides nothing either
            out.appendCodePoint(cp)
        }
    }
    val b = StringBuilder(out.length)
    out.toString().forEachCodePoint { _, cp ->
        if (isArabicMark(cp) || isDevanagariMark(cp)) return@forEachCodePoint
        val mapped = ARABIC_MAP[cp]
        when {
            mapped != null -> b.appendCodePoint(mapped)
            cp == 0x0901 -> b.appendCodePoint(0x0902)
            else -> b.appendCodePoint(cp)
        }
    }
    return Normalizer.normalize(b.toString(), Normalizer.Form.NFC)
}

/** Match form B: look-alikes mapped to ASCII. Digits and signs only inside a token that has a letter. */
fun skeleton(s: String?): String =
    fold(s).split(' ').joinToString(" ") { tok ->
        var hasLetter = false
        tok.forEachCodePoint { _, cp -> if (cp in UnicodeSets.letter) hasLetter = true }
        val o = StringBuilder(tok.length)
        tok.forEachCodePoint { _, cp ->
            if (cp in SIGNS && !hasLetter) o.appendCodePoint(cp) else o.append(Confusables.ascii(cp) ?: String(Character.toChars(cp)))
        }
        o.toString()
    }

private fun isCollapseSeparator(cp: Int): Boolean = when (cp) {
    '.'.code, '-'.code, '_'.code, 0x00B7, 0x2022, '*'.code, '|'.code, '/'.code -> true
    else -> isJsSpace(cp)
}

/** Joins letters spread out with separators. Two-letter runs such as "U.S." are left alone. */
fun collapseSpaced(s: String?): String {
    val str = s ?: ""
    val cps = str.codePoints().toArray()
    val out = StringBuilder(str.length)
    var i = 0
    while (i < cps.size) {
        if (cps[i] in UnicodeSets.letter && (i == 0 || !UnicodeSets.isLetterNumber(cps[i - 1]))) {
            // (?:L SEP){2,} L, greedy, then the look-ahead; fewer pairs when the last letter is followed by a letter or number.
            var pairs = 0
            while (i + 2 * pairs + 1 < cps.size && cps[i + 2 * pairs] in UnicodeSets.letter && isCollapseSeparator(cps[i + 2 * pairs + 1])) pairs++
            var matched = -1
            var n = pairs
            while (n >= 2) {
                val last = i + 2 * n
                if (last < cps.size && cps[last] in UnicodeSets.letter && (last + 1 >= cps.size || !UnicodeSets.isLetterNumber(cps[last + 1]))) {
                    matched = n
                    break
                }
                n--
            }
            if (matched >= 2) {
                for (k in 0..matched) out.appendCodePoint(cps[i + 2 * k])
                i += 2 * matched + 1
                continue
            }
        }
        out.appendCodePoint(cps[i])
        i++
    }
    return out.toString()
}

private fun isCjk(cp: Int): Boolean =
    cp in UnicodeSets.han || cp in UnicodeSets.hiragana || cp in UnicodeSets.katakana || cp in UnicodeSets.hangul ||
        cp == 0x30FC || cp == 0x3005 || cp == 0x3006

/** Removes spaces between CJK characters. */
fun squeezeCjk(s: String?): String {
    val str = s ?: ""
    val cps = str.codePoints().toArray()
    val out = StringBuilder(str.length)
    var i = 0
    while (i < cps.size) {
        if (isJsSpace(cps[i])) {
            var j = i
            while (j < cps.size && isJsSpace(cps[j])) j++
            val drop = i > 0 && isCjk(cps[i - 1]) && j < cps.size && isCjk(cps[j])
            if (!drop) for (k in i until j) out.appendCodePoint(cps[k])
            i = j
        } else {
            out.appendCodePoint(cps[i])
            i++
        }
    }
    return out.toString()
}

private fun cyrillicForm(folded: String): String =
    folded.split(' ').joinToString(" ") { tok ->
        var hasCyrillic = false
        tok.forEachCodePoint { _, cp -> if (cp in UnicodeSets.cyrillic) hasCyrillic = true }
        if (!hasCyrillic) {
            tok
        } else {
            val o = StringBuilder(tok.length)
            tok.forEachCodePoint { _, cp ->
                val mapped = Confusables.cyrillic(String(Character.toChars(cp)))
                o.appendCodePoint(mapped ?: cp)
            }
            o.toString()
        }
    }

/** Every form a name is tested in (deduplicated, in this order). */
fun matchForms(s: String?): List<String> {
    val a = fold(s)
    val b = skeleton(s)
    return LinkedHashSet(listOf(a, b, collapseSpaced(a), collapseSpaced(b), cyrillicForm(a), squeezeCjk(a))).toList()
}

/** True if any word mixes letters of at least two of Latin, Cyrillic and Greek. */
fun mixedScript(s: String?): Boolean {
    var latin = false
    var cyrillic = false
    var greek = false
    var inRun = false
    fun runMixed(): Boolean = (if (latin) 1 else 0) + (if (cyrillic) 1 else 0) + (if (greek) 1 else 0) >= 2
    var result = false
    displayText(s).forEachCodePoint { _, cp ->
        if (cp in UnicodeSets.letter) {
            inRun = true
            if (cp in UnicodeSets.latin) latin = true
            if (cp in UnicodeSets.cyrillic) cyrillic = true
            if (cp in UnicodeSets.greek) greek = true
        } else if (inRun) {
            if (runMixed()) result = true
            inRun = false; latin = false; cyrillic = false; greek = false
        }
    }
    return result || (inRun && runMixed())
}

private val HIDDEN_NAMES: Map<Int, String> = mapOf(
    0x202A to "LRE", 0x202B to "RLE", 0x202C to "PDF", 0x202D to "LRO", 0x202E to "RLO",
    0x2066 to "LRI", 0x2067 to "RLI", 0x2068 to "FSI", 0x2069 to "PDI", 0x200E to "LRM", 0x200F to "RLM", 0x061C to "ALM",
    0x200B to "ZWSP", 0x200C to "ZWNJ", 0x200D to "ZWJ", 0x2060 to "WJ", 0xFEFF to "BOM", 0x00AD to "SHY", 0x2028 to "LS", 0x2029 to "PS",
)

private fun isHidden(cp: Int): Boolean =
    cp in UnicodeSets.format || cp in UnicodeSets.privateUse || cp in UnicodeSets.lineSeparator || cp in UnicodeSets.paragraphSeparator ||
        cp in 0x0000..0x0008 || cp in 0x000B..0x001F || cp in 0x007F..0x009F || cp in 0xFE00..0xFE0D || cp in 0xE0100..0xE01EF ||
        cp == 0x115F || cp == 0x1160 || cp == 0x3164 || cp == 0xFFA0 || cp == 0x2800

private fun joinsBefore(cp: Int): Boolean =
    cp in UnicodeSets.letter || cp in UnicodeSets.mark || cp in UnicodeSets.extendedPictographic || cp == 0xFE0F || cp in 0x1F3FB..0x1F3FF

private fun joinsAfter(cp: Int): Boolean =
    cp in UnicodeSets.letter || cp in UnicodeSets.mark || cp in UnicodeSets.extendedPictographic

/** The code point that ends `str.slice(max(0, at - 2), at)`: a surrogate pair counts as one, as under the `u` flag. */
private fun lastCodePointOfTwoUnits(str: String, at: Int): Int? {
    if (at <= 0) return null
    val from = maxOf(0, at - 2)
    val last = str[at - 1]
    if (Character.isLowSurrogate(last) && at - 2 >= from && Character.isHighSurrogate(str[at - 2])) return Character.toCodePoint(str[at - 2], last)
    return last.code
}

private fun firstCodePointOfTwoUnits(str: String, from: Int): Int? {
    if (from >= str.length) return null
    val first = str[from]
    if (Character.isHighSurrogate(first) && from + 1 < str.length && from + 1 < from + 2 && Character.isLowSurrogate(str[from + 1])) {
        return Character.toCodePoint(first, str[from + 1])
    }
    return first.code
}

/**
 * Characters that cannot be seen, written as visible marker names such as RLO in white brackets: a preview must show
 * them, not obey or hide them. A zero-width joiner or non-joiner between two letters or emoji is ordinary spelling.
 */
fun showBidi(s: String?): String {
    val str = s ?: ""
    val out = StringBuilder(str.length)
    str.forEachCodePoint { at, cp ->
        if (!isHidden(cp)) {
            out.appendCodePoint(cp)
            return@forEachCodePoint
        }
        if (cp == 0x200C || cp == 0x200D) {
            val before = lastCodePointOfTwoUnits(str, at)
            val after = firstCodePointOfTwoUnits(str, at + 1)
            if (before != null && after != null && joinsBefore(before) && joinsAfter(after)) {
                out.appendCodePoint(cp)
                return@forEachCodePoint
            }
        }
        if (cp in 0xE0020..0xE007E) {
            out.append('\u27E6').append("TAG ").append((cp - 0xE0000).toChar()).append('\u27E7')
        } else {
            out.append('\u27E6')
            out.append(HIDDEN_NAMES[cp] ?: "U+" + Integer.toHexString(cp).uppercase(Locale.ROOT).padStart(4, '0'))
            out.append('\u27E7')
        }
    }
    return out.toString()
}
