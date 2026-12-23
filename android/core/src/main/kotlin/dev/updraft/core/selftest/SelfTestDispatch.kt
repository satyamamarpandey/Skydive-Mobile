package dev.updraft.core.selftest

import dev.updraft.core.commands.Bounds
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.CommandArgs
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.ParseError
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.ParsedLine
import dev.updraft.core.commands.Verb
import dev.updraft.core.commands.cleanLine
import dev.updraft.core.commands.normalizeKey
import dev.updraft.core.commands.parseAll
import dev.updraft.core.commands.parseLine
import dev.updraft.core.commands.quote
import dev.updraft.core.commands.takeQuoted
import dev.updraft.core.commands.targetPoint
import dev.updraft.core.gate.GateContext
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.SafetyGate
import dev.updraft.core.gate.TargetRef
import dev.updraft.core.gate.classify
import dev.updraft.core.gate.isRisky
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.PracticeRegistry
import dev.updraft.core.policy.Surface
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
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * The functions the on-device self-test replays (docs/NATIVE-APPS-SPEC.md 2.5): every text function, the command parser and the ported gate. It is
 * the same code the build's golden replay drives, reached through the same decoding of a recorded call, so a case that passes here passed there.
 * A function this table does not know fails the case (a self-test that skips what it cannot run would pass on a broken phone).
 */
object SelfTestDispatch {
    val modules: Set<String> = setOf("textnorm", "commands", "safety")

    private val gate: SafetyGate by lazy { SafetyGate(PracticeRegistry.default) }

    private fun str(a: JsonArray, i: Int): String? = (a.getOrNull(i) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun undefined(e: JsonElement?): Boolean = e == null || (e is JsonObject && e.size == 1 && e.containsKey("\$u"))

    /** JavaScript truthiness of what the PWA passed. */
    private fun truthy(e: JsonElement?): Boolean = when {
        undefined(e) || e == null || e is JsonNull -> false
        e is JsonPrimitive -> if (e.isString) e.content.isNotEmpty() else e.booleanOrNull ?: (e.doubleOrNull?.let { it != 0.0 } ?: true)
        else -> true
    }

    private fun d(o: JsonObject, k: String): Double? = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

    private fun s(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun args(a: JsonObject): CommandArgs = CommandArgs(
        element = (a["element"] as? JsonObject)?.let { Element(it) },
        x = d(a, "x"), y = d(a, "y"), x2 = d(a, "x2"), y2 = d(a, "y2"), dx = d(a, "dx"), dy = d(a, "dy"),
        w = d(a, "w"), h = d(a, "h"), r = d(a, "r"), k = d(a, "k"), ms = d(a, "ms"),
        text = s(a, "text"), name = s(a, "name"), key = s(a, "key"), label = s(a, "label"),
        keep = (a["keep"] as? JsonPrimitive)?.booleanOrNull, target = s(a, "target"),
    )

    private fun options(o: JsonElement?): ParseOptions {
        val obj = o as? JsonObject ?: return ParseOptions()
        val elements = (obj["elements"] as? JsonArray)?.map { Element(it.jsonObject) }
        val b = obj["bounds"] as? JsonObject
        val bounds = b?.let { Bounds(d(it, "width")!!, d(it, "height")!!) }
        return ParseOptions(elements, bounds)
    }

    private fun command(e: JsonElement?): ParsedLine? {
        val o = e as? JsonObject ?: return null
        if (undefined(o)) return null
        val raw = s(o, "raw") ?: ""
        if (truthy(o["error"])) return ParseError(s(o, "error") ?: "", raw)
        val verb = Verb.of(s(o, "verb") ?: "") ?: error("unknown verb")
        return Command(verb, args(o["args"] as? JsonObject ?: JsonObject(emptyMap())), raw)
    }

    private fun element(e: JsonElement?): Element? = (e as? JsonObject)?.takeIf { !undefined(it) }?.let { Element(it) }

    private fun context(e: JsonElement?): GateContext {
        val c = e as? JsonObject ?: JsonObject(emptyMap())
        val mode = when (val m = s(c, "mode")) {
            null, "" -> Mode.DRY_RUN
            else -> Mode.of(m) ?: Mode.DRIVE
        }
        val t = c["target"]
        val target = when {
            undefined(t) -> TargetRef.Derive
            t is JsonNull -> TargetRef.Given(null)
            else -> TargetRef.Given(element(t))
        }
        return GateContext(
            mode = mode,
            policy = c["policy"]?.takeIf { !undefined(it) }?.let { Permissions.fromJson(it) },
            app = s(c, "app") ?: "",
            target = target,
            focused = element(c["focused"]),
            surface = Surface.of(s(c, "surface")),
        )
    }

    private fun orNull(v: String?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)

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
        "commands.normalizeKey" to { a -> orNull(normalizeKey(str(a, 0))) },
        "commands.parseLine" to { a -> parseLine(str(a, 0)!!, options(a.getOrNull(1)))?.toJson() ?: JsonNull },
        "commands.parseAll" to { a -> JsonArray(parseAll(str(a, 0)!!, options(a.getOrNull(1))).map { it.toJson() }) },
        "commands.targetPoint" to { a ->
            val p = targetPoint(command(a[0]) as Command)
            if (p == null) JsonNull else buildJsonObject { put("x", p.first); put("y", p.second) }
        },
        "safety.classify" to { a -> orNull(classify(str(a, 0))) },
        "safety.isRisky" to { a -> JsonPrimitive(isRisky(str(a, 0))) },
        "safety.gate" to { a -> gate.gate(command(a[0]), context(a.getOrNull(1))).toJson() },
    )

    /** The functions this table can run, as `module.function`. */
    val functions: Set<String> get() = handlers.keys

    fun has(module: String, function: String): Boolean = "$module.$function" in handlers

    /** Runs one recorded call. An unknown function throws: the caller counts it as a failed case. */
    fun call(module: String, function: String, args: JsonArray): JsonElement =
        (handlers["$module.$function"] ?: error("no handler for $module.$function"))(args)

    /** Canonical comparison: object key order and 2 versus 2.0 do not matter. */
    fun same(a: JsonElement?, b: JsonElement?): Boolean {
        val x = a ?: JsonNull
        val y = b ?: JsonNull
        return when {
            x is JsonObject && y is JsonObject -> x.keys == y.keys && x.keys.all { same(x[it], y[it]) }
            x is JsonArray && y is JsonArray -> x.size == y.size && x.indices.all { same(x[it], y[it]) }
            x is JsonPrimitive && y is JsonPrimitive -> primitiveSame(x, y)
            else -> false
        }
    }

    private fun primitiveSame(x: JsonPrimitive, y: JsonPrimitive): Boolean {
        if (x is JsonNull || y is JsonNull) return x is JsonNull && y is JsonNull
        if (x.isString || y.isString) return x.isString && y.isString && x.content == y.content
        val bx = x.content.toBigDecimalOrNull()
        val by = y.content.toBigDecimalOrNull()
        if (bx != null && by != null) return bx.compareTo(by) == 0
        return x.content == y.content
    }

}
