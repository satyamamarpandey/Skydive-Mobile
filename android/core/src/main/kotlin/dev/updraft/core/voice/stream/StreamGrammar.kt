package dev.updraft.core.voice.stream

import dev.updraft.core.data.SharedData
import dev.updraft.core.instant.Grammar
import dev.updraft.core.instant.Grammars
import dev.updraft.core.text.fold
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject

/** A two-part verb ("mach X auf"): the kind of command, the word that starts it and the word that ends it. */
internal class Frame(val kind: String, val first: List<String>, val last: List<String>)

/** The stop, cancel and polite words of a language as clean token lists (the same lists as `SpokenControl`). */
internal class ControlWords(val stop: List<List<String>>, val cancel: List<List<String>>, val fill: List<List<String>>, val compact: Boolean)

/**
 * The word lists of one language (`shared/data/stream-grammar/<lang>.json`) compiled with the instant grammar of the same language
 * (`compileStream` of js/stream.js). Data only: no code reads a screen or acts. The lists are starting data without native review
 * (docs/REALTIME-VOICE-SPEC.md 4.1); a missing word makes a text stay one clause and take today's path.
 */
internal class StreamGrammar(private val sg: JsonObject, val inst: Grammar) {
    private fun strings(key: String): List<String> = ((sg[key] as? JsonArray) ?: JsonArray(emptyList())).map { (it as JsonPrimitive).content }

    private fun first(list: Collection<String>): List<String> = list.mapNotNull { phraseOf(it).firstOrNull() }

    val lang: String = (sg["lang"] as JsonPrimitive).content
    val order: String = if ((sg["order"] as? JsonPrimitive)?.content == "ov") "ov" else "vo"
    val nospace: Boolean = inst.nospace
    val seq: List<List<String>> = phrases(strings("seq"))
    val and: List<List<String>> = phrases(strings("and"))
    val prefixConj: List<String> = strings("prefixConj").map { fold(it) }.filter { it.isNotEmpty() }
    val converb: List<List<String>> = phrases(strings("converb"))
    val starters: Set<String> = first(strings("starters")).toSet()
    val neg: List<List<String>> = phrases(strings("neg"))
    val retract: List<List<String>> = phrases(strings("retract"))
    val refer: List<List<String>> = phrases(strings("refer"))
    val undo: List<List<String>> = phrases(strings("undo"))
    val amountTail: List<List<String>> = phrases(strings("amountTail"))
    val frames: List<Frame>
    val frameFill: Set<String> = strings("frameFill").map { fold(it) }.toSet()
    val instantWords: Set<String>
    val finals: List<List<String>>
    val politeEnd: List<List<String>> = phrases(inst.politeEnd)
    val articles: Set<String> = inst.articles
    val appWord: Set<String> = inst.appWord
    val tasky: Set<String> = inst.tasky
    val control: ControlWords

    init {
        val verbPhrases = inst.tags.filter { it.value in VERB_TAGS }.keys.toList()
        instantWords = (
            first(inst.open) + first(inst.goto) + first(inst.type) + first(inst.press) + first(verbPhrases) +
                first(inst.back) + first(inst.home) + first(inst.clear) + first(inst.again) + first(inst.more)
            ).toSet()
        // clause-final verb phrases of verb-last languages (4.4): open, press, scroll verbs, back, home (type is never cut)
        finals = phrases(inst.openFinal + inst.pressFinal + verbPhrases + inst.back + inst.home + inst.clear + inst.again)
        frames = ((sg["frames"] as? JsonArray) ?: JsonArray(emptyList())).map {
            val o = it.jsonObject
            val parts = (o["parts"] as JsonArray).map { p -> (p as JsonPrimitive).content }
            Frame((o["kind"] as JsonPrimitive).content, phraseOf(parts[0]), phraseOf(parts[1]))
        }
        val ctl = (sg["control"] as? JsonObject) ?: JsonObject(emptyMap())
        fun words(k: String): List<List<String>> = ((ctl[k] as? JsonArray) ?: JsonArray(emptyList())).map { cleanTokens((it as JsonPrimitive).content) }
        control = ControlWords(words("stop"), words("cancel"), words("fill").filter { it.isNotEmpty() }, (ctl["compact"] as? JsonPrimitive)?.booleanOrNull == true)
    }

    companion object {
        private val VERB_TAGS = setOf("V", "PV", "UV", "DV")
    }
}

/** The 14 stream grammars, loaded on demand from the generated data. A language without one has no streaming (one clause: today's path). */
internal object StreamGrammars {
    private val cache = HashMap<String, StreamGrammar?>()

    @Synchronized
    fun get(lang: String): StreamGrammar? {
        if (cache.containsKey(lang)) return cache[lang]
        val g = load(lang)
        cache[lang] = g
        return g
    }

    private fun load(lang: String): StreamGrammar? {
        if (lang !in Grammars.languages) return null
        val inst = Grammars.get(lang) ?: return null
        val text = try { SharedData.text("stream-grammar/$lang.json") } catch (_: IllegalStateException) { return null }
        return StreamGrammar(Json.parseToJsonElement(text).jsonObject, inst)
    }
}
