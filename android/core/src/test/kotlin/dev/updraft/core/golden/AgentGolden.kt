package dev.updraft.core.golden

import dev.updraft.core.commands.Element
import dev.updraft.core.driver.Screen
import dev.updraft.core.driver.ScreenKind
import dev.updraft.core.instant.InstantMatcher
import dev.updraft.core.instant.ScreenSize
import dev.updraft.core.instant.asciiDigits
import dev.updraft.core.instant.grammarOrder
import dev.updraft.core.prompt.Prompts
import dev.updraft.core.prompt.formatElements
import dev.updraft.core.prompt.omitElementTable
import dev.updraft.core.prompt.turnMessage
import dev.updraft.core.provider.redact
import dev.updraft.core.provider.speedHints
import dev.updraft.core.voice.VoiceInfo
import dev.updraft.core.voice.chunkText
import dev.updraft.core.voice.pickVoice
import dev.updraft.core.voice.speechTag
import dev.updraft.core.voice.validSpeechLang
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** The replay handlers of phase A4 (`instant`, `prompt`, `voice`) and the parts of `providers` that exist natively. */
object AgentGolden {
    val modules: Set<String> = setOf("instant", "prompt", "voice")

    /** `providers` is claimed function by function: the catalog, `egress` and `providerHost` of the PWA are not the native ones. */
    val partial: Map<String, Set<String>> = mapOf("providers" to setOf("redact", "speedHints"))

    private fun JsonElement?.isUndefined(): Boolean = this == null || (this is JsonObject && size == 1 && containsKey("\$u"))
    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonElement?.bool(): Boolean = (this as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonElement?.dbl(d: Double): Double = (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: d

    private fun stringList(e: JsonElement?): List<String> = (e as? JsonArray)?.mapNotNull { it.str() } ?: emptyList()

    fun screen(e: JsonElement?): Screen {
        val o = e as? JsonObject ?: JsonObject(emptyMap())
        return Screen(
            kind = ScreenKind.of(o["kind"].str()) ?: ScreenKind.PHONE,
            width = o["width"].dbl(0.0), height = o["height"].dbl(0.0),
            app = o["app"].str() ?: "", appId = o["appId"].str() ?: "",
            elements = (o["elements"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { j -> Element(j) } } ?: emptyList(),
            blocked = o["blocked"].bool(), redacted = o["redacted"].bool(),
        )
    }

    val handlers: Map<String, (JsonArray) -> JsonElement> = mapOf(
        "instant.asciiDigits" to { a -> JsonPrimitive(asciiDigits(a[0].str() ?: "")) },
        "instant.grammarOrder" to { a -> JsonArray(grammarOrder((a.getOrNull(0) as? JsonArray)?.mapNotNull { it.str() }).map { JsonPrimitive(it) }) },
        "prompt.formatElements" to { a ->
            val els = (a.getOrNull(0) as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { j -> Element(j) } }
            JsonPrimitive(formatElements(els))
        },
        "prompt.languageRule" to { a -> JsonPrimitive(Prompts.languageRule(a.getOrNull(0).str())) },
        "prompt.omitElementTable" to { a -> JsonPrimitive(omitElementTable(a[0].str() ?: "")) },
        "prompt.systemPrompt" to { a -> JsonPrimitive(Prompts.system(a.getOrNull(0).str())) },
        "prompt.turnMessage" to { a ->
            val o = a[0] as JsonObject
            JsonPrimitive(
                turnMessage(
                    task = o["task"].str() ?: "", screen = screen(o["screen"]), turn = (o["turn"] as? JsonPrimitive)?.intOrNull ?: 0,
                    results = stringList(o["results"]), notes = stringList(o["notes"]), language = o["language"].str() ?: "",
                    access = o["access"].str() ?: "", photoApp = o["photoApp"].str() ?: "",
                ),
            )
        },
        "voice.validSpeechLang" to { a -> JsonPrimitive(validSpeechLang(a.getOrNull(0).str())) },
        "voice.speechTag" to { a -> JsonPrimitive(speechTag(a.getOrNull(0).str(), a.getOrNull(1).str(), a.getOrNull(2).str() ?: "")) },
        "voice.pickVoice" to { a ->
            val raw = (a.getOrNull(0) as? JsonArray) ?: JsonArray(emptyList())
            val infos = raw.map { v ->
                val o = v as JsonObject
                VoiceInfo(o["name"].str() ?: "", o["lang"].str() ?: "", o["localService"].bool())
            }
            val picked = pickVoice(infos, a.getOrNull(1).str())
            if (picked == null) JsonNull else raw[infos.indexOfFirst { it === picked }]
        },
        "voice.chunkText" to { a ->
            val opts = a.getOrNull(2) as? JsonObject
            val max = (opts?.get("max") as? JsonPrimitive)?.intOrNull ?: 220
            val total = (opts?.get("total") as? JsonPrimitive)?.intOrNull ?: 1200
            JsonArray(chunkText(a.getOrNull(0).str(), a.getOrNull(1).str(), max, total).map { JsonPrimitive(it) })
        },
        "providers.redact" to { a -> JsonPrimitive(redact(a.getOrNull(0).str(), a.getOrNull(1).str())) },
        "providers.speedHints" to { a ->
            val h = speedHints(a.getOrNull(0).str() ?: "", a.getOrNull(1).str())
            JsonObject(h.mapValues { (_, v) -> v ?: buildJsonObject { put("\$u", 1) } })
        },
    )

    /** One recorded `InstantMatcher` session: constructor arguments plus the ordered calls with the clock pinned per call. */
    fun runInstantSession(calls: JsonArray): Pair<List<JsonElement>, JsonObject> {
        var clock = 0L
        val m = InstantMatcher { clock }
        val results = calls.map { c ->
            val o = c as JsonObject
            clock = (o["t"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong() ?: clock
            val a = o["a"] as JsonArray
            val sc = a.getOrNull(1) as? JsonObject
            val size = ScreenSize(sc?.get("width").dbl(360.0), sc?.get("height").dbl(640.0))
            val opts = a.getOrNull(2) as? JsonObject
            val langs = (opts?.get("langs") as? JsonArray)?.mapNotNull { it.str() }
            val phrase = a.getOrNull(0).str()
            val out = when (val f = o["f"].str()) {
                "match" -> m.match(phrase, size, langs)
                "matchEarly" -> m.matchEarly(phrase, size, langs, opts?.get("peek").bool())
                else -> error("unknown InstantMatcher call $f")
            }
            if (out == null) JsonNull else JsonPrimitive(out)
        }
        val ls = m.lastScroll
        val state = buildJsonObject { put("lastScroll", if (ls == null) JsonNull else buildJsonObject { put("at", ls.at); put("dy", ls.dy) }) }
        return results to state
    }
}
