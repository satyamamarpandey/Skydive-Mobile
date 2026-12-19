package dev.updraft.core.golden

import dev.updraft.core.commands.Bounds
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.CommandArgs
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.LineParser
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.Verb
import dev.updraft.core.commands.cleanLine
import dev.updraft.core.commands.normalizeKey
import dev.updraft.core.commands.parseAll
import dev.updraft.core.commands.parseLine
import dev.updraft.core.commands.quote
import dev.updraft.core.commands.takeQuoted
import dev.updraft.core.commands.targetPoint
import dev.updraft.core.text.collapseSpaced
import dev.updraft.core.text.displayText
import dev.updraft.core.text.fold
import dev.updraft.core.text.matchForms
import dev.updraft.core.text.mixedScript
import dev.updraft.core.text.showBidi
import dev.updraft.core.text.skeleton
import dev.updraft.core.text.squeezeCjk
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Dispatch by module and function. Later phases add their modules here; a function listed in the manifest for a module
 * that [claimed] names and missing below fails the build (docs/NATIVE-APPS-SPEC.md 2.5).
 */
object GoldenRegistry {
    /** Modules this port replays so far. */
    val claimed: Set<String> = setOf("commands", "textnorm") + PolicyGolden.modules + AgentGolden.modules

    private fun str(a: JsonArray, i: Int): String? = (a.getOrNull(i) as? JsonPrimitive)?.contentOrNull

    private val handlers: Map<String, (JsonArray) -> JsonElement> = mapOf(
        "textnorm.displayText" to { a -> JsonPrimitive(displayText(str(a, 0))) },
        "textnorm.fold" to { a -> JsonPrimitive(fold(str(a, 0))) },
        "textnorm.skeleton" to { a -> JsonPrimitive(skeleton(str(a, 0))) },
        "textnorm.collapseSpaced" to { a -> JsonPrimitive(collapseSpaced(str(a, 0))) },
        "textnorm.squeezeCjk" to { a -> JsonPrimitive(squeezeCjk(str(a, 0))) },
        "textnorm.matchForms" to { a -> JsonArray(matchForms(str(a, 0)).map { JsonPrimitive(it) }) },
        "textnorm.mixedScript" to { a -> JsonPrimitive(mixedScript(str(a, 0))) },
        "textnorm.showBidi" to { a -> JsonPrimitive(showBidi(str(a, 0))) },
        "commands.cleanLine" to { a -> JsonPrimitive(cleanLine(str(a, 0)!!)) },
        "commands.quote" to { a -> JsonPrimitive(quote(str(a, 0)!!)) },
        "commands.takeQuoted" to { a ->
            val r = takeQuoted(str(a, 0)!!)
            if (r == null) JsonNull else JsonArray(listOf(JsonPrimitive(r.first), JsonPrimitive(r.second)))
        },
        "commands.normalizeKey" to { a ->
            val k = normalizeKey(str(a, 0))
            if (k == null) JsonNull else JsonPrimitive(k)
        },
        "commands.parseLine" to { a ->
            parseLine(str(a, 0)!!, options(a.getOrNull(1)))?.toJson() ?: JsonNull
        },
        "commands.parseAll" to { a -> JsonArray(parseAll(str(a, 0)!!, options(a.getOrNull(1))).map { it.toJson() }) },
        "commands.targetPoint" to { a ->
            val p = targetPoint(decodeCommand(a[0].jsonObject))
            if (p == null) JsonNull else buildJsonObject { put("x", p.first); put("y", p.second) }
        },
    )

    val functions: Set<String> get() = handlers.keys + PolicyGolden.handlers.keys + AgentGolden.handlers.keys

    fun has(module: String, function: String): Boolean =
        "$module.$function" in handlers || "$module.$function" in PolicyGolden.handlers || "$module.$function" in AgentGolden.handlers ||
            (module == "commands" && function == "LineParser") || (module == "instant" && function == "InstantMatcher")

    /** [now] is the clock the exporter pinned for the case (the `now` field of the line), for the functions that read it. */
    fun call(module: String, function: String, args: JsonArray, now: Long? = null): JsonElement {
        val key = "$module.$function"
        handlers[key]?.let { return it.invoke(args) }
        AgentGolden.handlers[key]?.let { return it.invoke(args) }
        return PolicyGolden.handlers.getValue(key)(args, now)
    }

    /** Replays a recorded `LineParser` session; returns (list of call results, final state). */
    fun runSession(a: JsonArray, calls: JsonArray, native: Boolean = false): Pair<List<JsonElement>, JsonObject> {
        val p = LineParser(options(a.getOrNull(0)).copy(native = native))
        val results = calls.map { c ->
            val o = c.jsonObject
            val out = when (o["f"]!!.jsonPrimitive.content) {
                "feed" -> p.feed(o["a"]!!.jsonArray[0].jsonPrimitive.content)
                "flush" -> p.flush()
                else -> error("unknown LineParser call ${o["f"]}")
            }
            JsonArray(out.map { it.toJson() })
        }
        val state = buildJsonObject {
            put("prose", JsonArray(p.prose.map { JsonPrimitive(it) }))
            put("errors", JsonArray(p.errors.map { it.toJson() }))
            put("count", p.count)
        }
        return results to state
    }

    fun options(o: JsonElement?): ParseOptions {
        val obj = o as? JsonObject ?: return ParseOptions()
        val elements = (obj["elements"] as? JsonArray)?.map { Element(it.jsonObject) }
        val b = obj["bounds"] as? JsonObject
        val bounds = b?.let { Bounds(it["width"]!!.jsonPrimitive.doubleOrNull!!, it["height"]!!.jsonPrimitive.doubleOrNull!!) }
        return ParseOptions(elements, bounds)
    }

    private fun d(o: JsonObject, k: String): Double? = (o[k] as? JsonPrimitive)?.doubleOrNull

    fun decodeCommand(o: JsonObject): Command {
        val a = o["args"]!!.jsonObject
        val args = CommandArgs(
            element = (a["element"] as? JsonObject)?.let { Element(it) },
            x = d(a, "x"), y = d(a, "y"), x2 = d(a, "x2"), y2 = d(a, "y2"), dx = d(a, "dx"), dy = d(a, "dy"),
            w = d(a, "w"), h = d(a, "h"), r = d(a, "r"), k = d(a, "k"), ms = d(a, "ms"),
            text = (a["text"] as? JsonPrimitive)?.contentOrNull, name = (a["name"] as? JsonPrimitive)?.contentOrNull,
            key = (a["key"] as? JsonPrimitive)?.contentOrNull, label = (a["label"] as? JsonPrimitive)?.contentOrNull,
            keep = (a["keep"] as? JsonPrimitive)?.booleanOrNull,
        )
        return Command(Verb.of(o["verb"]!!.jsonPrimitive.content)!!, args, o["raw"]!!.jsonPrimitive.content)
    }
}
