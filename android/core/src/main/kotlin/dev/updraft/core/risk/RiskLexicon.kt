package dev.updraft.core.risk

import dev.updraft.core.data.SharedData
import dev.updraft.core.text.UnicodeSets
import dev.updraft.core.text.isJsSpaceInternal
import dev.updraft.core.text.matchForms
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The five kinds of risk, in the order the gate tests them (`ORDER` in js/safety.js). */
enum class RiskCategory(val id: String) {
    SEND("send"), DELETE("delete"), PAY("pay"), CREDENTIALS("credentials"), CALL("call"),
    ;

    companion object {
        fun of(id: String): RiskCategory = entries.first { it.id == id }
    }
}

/** One language's entry for one category: folded literal phrases and regex fragments that could not be expanded. */
data class LangWords(val words: List<String>, val fragments: List<String>)

/**
 * The risk words of every shipped language, loaded from `shared/data/risk-words.json` and `back-words.json`. Matching is the
 * rule of js/safety.js: a phrase is found when it is not preceded or followed by a letter, mark or number; a space in a phrase
 * matches a run of white space; Chinese and Japanese phrases match anywhere inside the text. Every form of
 * [matchForms] is tried. No regular expression runs here: the two English fragments the exporter could not expand are
 * matched by hand ([FragmentMatchers]) and an unknown fragment fails the load, so a new one cannot be skipped silently.
 */
class RiskLexicon private constructor(
    val words: Map<RiskCategory, Map<String, LangWords>>,
    val noSpace: Set<String>,
    val backWords: Map<String, List<String>>,
) {
    /** A phrase as parts split at white space runs; `null` stands for one run of white space. */
    private class Phrase(val parts: List<String>) {
        fun matchEnd(s: String, at: Int): Int {
            var i = at
            for ((n, part) in parts.withIndex()) {
                if (n > 0) {
                    val start = i
                    while (i < s.length && isJsSpaceInternal(s[i].code)) i++
                    if (i == start) return -1
                }
                if (!s.regionMatches(i, part, 0, part.length)) return -1
                i += part.length
            }
            return i
        }
    }

    private class Index(phrases: List<Phrase>, val fragments: List<FragmentMatcher>) {
        val byFirst: Map<Char, List<Phrase>> = phrases.groupBy { it.parts.first()[0] }
        val firsts: Set<Char> = byFirst.keys
    }

    private val bounded: Map<RiskCategory, Index>
    private val loose: Map<RiskCategory, List<Phrase>>

    init {
        val b = LinkedHashMap<RiskCategory, Index>()
        val l = LinkedHashMap<RiskCategory, List<Phrase>>()
        for (c in RiskCategory.entries) {
            val spaced = ArrayList<Phrase>()
            val unspaced = ArrayList<Phrase>()
            val fragments = ArrayList<FragmentMatcher>()
            for ((lang, lw) in words.getValue(c)) {
                for (w in lw.words) (if (lang in noSpace) unspaced else spaced).add(phraseOf(w))
                for (f in lw.fragments) fragments.add(FragmentMatchers.forSource(f))
            }
            b[c] = Index(spaced, fragments)
            l[c] = unspaced
        }
        bounded = b
        loose = l
    }

    /** True if [form] (already folded or skeleton-mapped) holds a risk word of [category]. */
    fun matches(category: RiskCategory, form: String): Boolean {
        val idx = bounded.getValue(category)
        var i = 0
        while (i < form.length) {
            val cp = form.codePointAt(i)
            val width = Character.charCount(cp)
            if (leftOk(form, i)) {
                val list = idx.byFirst[form[i]]
                if (list != null) for (p in list) {
                    val end = p.matchEnd(form, i)
                    if (end >= 0 && rightOk(form, end)) return true
                }
                for (f in idx.fragments) {
                    for (end in f.matchEnds(form, i)) if (rightOk(form, end)) return true
                }
            }
            i += width
        }
        for (p in loose.getValue(category)) {
            var from = 0
            while (from <= form.length) {
                val at = form.indexOf(p.parts[0], from)
                if (at < 0) break
                if (p.matchEnd(form, at) >= 0) return true
                from = at + 1
            }
        }
        return false
    }

    /** The category of risk a text names, in any shipped language, or null (`classify` in js/safety.js). */
    fun classify(text: String?): RiskCategory? {
        if (text.isNullOrEmpty()) return null
        for (form in matchForms(text)) {
            if (form.isEmpty()) continue
            for (c in RiskCategory.entries) if (matches(c, form)) return c
        }
        return null
    }

    fun isRisky(text: String?): Boolean = classify(text) != null

    /** Every back-out word of every language but English, folded (English is code in safety.js). */
    val allBackWords: Set<String> by lazy { backWords.values.flatten().toSet() }

    companion object {
        private fun phraseOf(w: String): Phrase {
            val parts = ArrayList<String>()
            var i = 0
            var cur = StringBuilder()
            while (i < w.length) {
                if (isJsSpaceInternal(w[i].code)) {
                    if (cur.isEmpty() && parts.isEmpty()) throw IllegalArgumentException("risk phrase starts with white space: '$w'")
                    parts.add(cur.toString())
                    cur = StringBuilder()
                    while (i < w.length && isJsSpaceInternal(w[i].code)) i++
                    if (i >= w.length) throw IllegalArgumentException("risk phrase ends with white space: '$w'")
                } else {
                    cur.append(w[i])
                    i++
                }
            }
            parts.add(cur.toString())
            require(parts.all { it.isNotEmpty() }) { "empty part in risk phrase '$w'" }
            return Phrase(parts)
        }

        private fun leftOk(s: String, i: Int): Boolean {
            if (i == 0) return true
            return !UnicodeSets.isLetterMarkNumber(s.codePointBefore(i))
        }

        private fun rightOk(s: String, end: Int): Boolean {
            if (end >= s.length) return true
            return !UnicodeSets.isLetterMarkNumber(s.codePointAt(end))
        }

        fun parse(riskJson: String, backJson: String): RiskLexicon {
            val root = Json.parseToJsonElement(riskJson).jsonObject
            val noSpace = root["noSpace"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
            val words = LinkedHashMap<RiskCategory, Map<String, LangWords>>()
            val wordsObj = root["words"]!!.jsonObject
            for (c in root["categories"]!!.jsonArray.map { it.jsonPrimitive.content }) {
                val perLang = LinkedHashMap<String, LangWords>()
                for ((lang, v) in wordsObj[c]!!.jsonObject) {
                    val o: JsonObject = v.jsonObject
                    perLang[lang] = LangWords(
                        o["words"]!!.jsonArray.map { it.jsonPrimitive.content },
                        o["fragments"]!!.jsonArray.map { it.jsonPrimitive.content },
                    )
                }
                words[RiskCategory.of(c)] = perLang
            }
            check(words.keys.toList() == RiskCategory.entries) { "risk-words.json categories differ from the gate's order" }
            val back = LinkedHashMap<String, List<String>>()
            for ((lang, v) in Json.parseToJsonElement(backJson).jsonObject["words"]!!.jsonObject) {
                back[lang] = v.jsonArray.map { it.jsonPrimitive.content }
            }
            return RiskLexicon(words, noSpace, back)
        }

        /** The lexicon of the build's `shared/data`, loaded once. */
        val default: RiskLexicon by lazy { parse(SharedData.text("risk-words.json"), SharedData.text("back-words.json")) }
    }
}
