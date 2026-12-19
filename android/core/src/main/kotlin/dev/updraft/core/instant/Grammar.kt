package dev.updraft.core.instant

import dev.updraft.core.data.SharedData
import dev.updraft.core.text.fold
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject

/** The raw phrase lists of one language (`shared/data/instant-grammar/<lang>.json`, exported from `js/instant-grammar`). */
class RawGrammar(val json: JsonObject) {
    val lang: String get() = (json["lang"] as JsonPrimitive).content
    fun list(key: String): List<String> = ((json[key] as? JsonArray) ?: JsonArray(emptyList())).map { (it as JsonPrimitive).content }
    val nospace: Boolean get() = (json["nospace"] as? JsonPrimitive)?.booleanOrNull == true
    val scroll: JsonObject get() = (json["scroll"] as? JsonObject) ?: JsonObject(emptyMap())
    val keys: JsonObject get() = (json["keys"] as? JsonObject) ?: JsonObject(emptyMap())
    val numberWords: JsonObject get() = (json["numberWords"] as? JsonObject) ?: JsonObject(emptyMap())
}

private fun JsonObject.strings(key: String): List<String> = ((this[key] as? JsonArray) ?: JsonArray(emptyList())).map { (it as JsonPrimitive).content }

/** One grammar with every phrase folded and the lookup tables built (`compileGrammar` of js/instant.js). */
class Grammar(private val g: RawGrammar) {
    private fun folded(list: List<String>): List<String> = list.map { fold(it) }.filter { it.isNotEmpty() }
    private fun f(key: String) = folded(g.list(key))

    val lang: String = g.lang
    val polite: List<String> = f("polite")
    val politeEnd: List<String> = folded(if (g.json.containsKey("politeEnd")) g.list("politeEnd") else g.list("polite"))
    val politeNamed: List<String> = f("politeNamed")
    val tasky: Set<String> = f("tasky").toSet()
    val back: Set<String> = f("back").toSet()
    val home: Set<String> = f("home").toSet()
    val open: List<String> = f("open")
    val openFinal: List<String> = f("openFinal")
    val articles: Set<String> = f("articles").toSet()
    val appWord: Set<String> = f("appWord").toSet()
    val goto: List<String> = f("goto")
    val gotoNot: Set<String> = f("gotoNot").toSet()
    val type: List<String> = f("type")
    val typeTask: List<String> = f("typeTask")
    val typeFinal: List<String> = f("typeFinal")
    val nospace: Boolean = g.nospace
    val taskySub: List<String> = f("tasky")
    val press: List<String> = f("press")
    val pressFinal: List<String> = f("pressFinal")
    val again: Set<String> = f("again").toSet()
    val more: Set<String> = f("more").toSet()
    val clear: Set<String> = f("clear").toSet()
    val keys: Map<String, String>
    val tags: Map<String, String>
    val maxPhraseWords: Int

    init {
        val k = LinkedHashMap<String, String>()
        for ((key, words) in g.keys) for (w in folded((words as JsonArray).map { (it as JsonPrimitive).content })) k[w] = key
        keys = k
        val sc = g.scroll
        val t = LinkedHashMap<String, String>()
        fun add(tag: String, list: List<String>) { for (ph in folded(list)) t[ph] = tag }
        val verbs = sc.strings("verbs")
        add("V", verbs)
        add("PV", sc.strings("pageVerbs").filter { it !in verbs })
        add("U", sc.strings("up"))
        add("D", sc.strings("down"))
        add("UV", sc.strings("upVerbs"))
        add("DV", sc.strings("downVerbs"))
        add("LITTLE", sc.strings("little"))
        add("LOT", sc.strings("lot"))
        add("MORE", sc.strings("more"))
        add("PAGE", sc.strings("page"))
        add("DET", sc.strings("determiners"))
        add("FILL", sc.strings("fillers"))
        for ((n, words) in g.numberWords) for (w in folded((words as JsonArray).map { (it as JsonPrimitive).content })) t[w] = "N$n"
        tags = t
        maxPhraseWords = maxOf(1, t.keys.maxOfOrNull { it.split(' ').size } ?: 1)
    }
}

/** The shipped grammars, loaded from the generated data. English is always there; the others load on demand in the PWA, here all 14 are small. */
object Grammars {
    val languages: List<String> = listOf("en", "es", "hi", "pt", "id", "ar", "fr", "bn", "ru", "ja", "zh", "de", "tr", "ur")

    private val cache = HashMap<String, Grammar>()

    @Synchronized
    fun get(lang: String): Grammar? {
        cache[lang]?.let { return it }
        if (lang !in languages) return null
        val raw = Json.parseToJsonElement(SharedData.text("instant-grammar/$lang.json")).jsonObject
        return Grammar(RawGrammar(raw)).also { cache[lang] = it }
    }
}
