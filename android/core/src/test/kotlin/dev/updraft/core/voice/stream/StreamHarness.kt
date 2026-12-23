package dev.updraft.core.voice.stream

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** The harness of the real-time voice fixtures (shared/fixtures/voice/README.md), the Kotlin twin of scripts/native/lib/stream-harness.mjs. */
object StreamHarness {
    val dir = File(System.getProperty("updraft.repoRoot") ?: "..", "shared/fixtures/voice")
    val langFiles = listOf("ar", "bn", "de", "en", "es", "fr", "hi", "id", "ja", "pt", "ru", "tr", "ur", "zh")

    fun read(name: String): JsonObject = Json.parseToJsonElement(File(dir, name).readText(Charsets.UTF_8)).jsonObject

    class World(val json: JsonObject) {
        val durations: Map<String, Long> = json["durations"]!!.jsonObject.mapValues { it.value.jsonPrimitive.long }
        val screen = json["screen"]!!.jsonObject
        val apps: List<StreamApp> = json["apps"]!!.jsonArray.map { a ->
            val o = a.jsonObject
            StreamApp(o["names"]!!.jsonArray.map { it.jsonPrimitive.content }, o["permitted"]!!.jsonPrimitive.boolean, o["sensitive"]!!.jsonPrimitive.boolean)
        }

        /** The fakes of the two native matchers (NumberCommands, DeviceMatcher), on the folded span. */
        fun hooks(): Pair<(String) -> NumberHit?, (String) -> DeviceHit?> {
            val n = json["numbers"]!!.jsonObject
            fun s(k: String) = n[k]!!.jsonPrimitive.content
            val fold: (String?) -> String = { x -> dev.updraft.core.text.fold(x) }
            val numbers: (String) -> NumberHit? = { f ->
                when {
                    f == fold(s("show")) -> NumberHit("numbers", s("showLine"), s("hideLine"))
                    f == fold(s("hide")) -> NumberHit("numbers", s("hideLine"), s("showLine"))
                    else -> Regex("^${Regex.escape(fold(s("click")))} (\\d{1,3})$").matchEntire(f)?.let { NumberHit("click", s("clickLine").replace("{n}", it.groupValues[1])) }
                }
            }
            val devs = json["device"]!!.jsonArray.map { it.jsonObject }
            val device: (String) -> DeviceHit? = { f ->
                var hit: DeviceHit? = null
                for (d in devs) {
                    val p = fold(d["phrase"]!!.jsonPrimitive.content)
                    val slot = d["slot"]!!.jsonPrimitive.boolean
                    if (!slot && f == p) { hit = DeviceHit(d["line"]!!.jsonPrimitive.content, false); break }
                    if (slot && f.startsWith("$p ")) { hit = DeviceHit(d["line"]!!.jsonPrimitive.content, true); break }
                }
                hit
            }
            return numbers to device
        }
    }

    fun config(c: JsonObject): StreamConfig {
        val o = c["config"]!!.jsonObject
        return StreamConfig(o["stream"]!!.jsonPrimitive.boolean, o["earlyOpen"]!!.jsonPrimitive.boolean, o["stableMs"]!!.jsonPrimitive.long)
    }

    fun build(c: JsonObject, w: World, caps: Set<String>? = null): ClauseStream {
        val (numbers, device) = w.hooks()
        val langs = c["langs"]!!.jsonArray.map { it.jsonPrimitive.content }
        val flavor = if (c["flavor"]!!.jsonPrimitive.content == "play") StreamFlavor.PLAY else StreamFlavor.FULL
        val sw = StreamWorld(w.screen["width"]!!.jsonPrimitive.double, w.screen["height"]!!.jsonPrimitive.double, w.apps, numbers, device)
        return ClauseStream(langs, flavor, config(c), sw, caps)
    }

    fun input(o: JsonObject): StreamInput {
        val t = o["t"]!!.jsonPrimitive.long
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
        fun int(k: String) = (o[k] as? JsonPrimitive)?.intOrNull
        return when (val k = o["k"]!!.jsonPrimitive.content) {
            "listen" -> StreamInput.Listen(t)
            "stopListening" -> StreamInput.StopListening(t)
            "partial" -> StreamInput.Partial(t, str("text")!!, int("rec"), str("finalPrefix"), int("unstableFrom"))
            "final" -> StreamInput.Final(t, str("text")!!, (o["conf"] as? JsonPrimitive)?.doubleOrNull, int("rec"))
            "hold" -> StreamInput.Hold(t, o["on"]!!.jsonPrimitive.boolean, str("why"))
            "speaking" -> StreamInput.Speaking(t, o["on"]!!.jsonPrimitive.boolean)
            "touch" -> StreamInput.Touch(t)
            "screen" -> StreamInput.Screen(t, str("app") ?: "")
            else -> error("unknown input kind $k")
        }
    }

    fun json(e: StreamEvent): JsonObject = buildJsonObject {
        put("t", e.t)
        when (e) {
            is StreamEvent.State -> { put("e", "state"); put("s", e.s) }
            is StreamEvent.Commit -> { put("e", "commit"); put("id", e.id); put("text", e.text); put("kind", e.kind); put("line", e.line); put("phase", e.phase) }
            is StreamEvent.Deferred -> { put("e", "deferred"); put("id", e.id) }
            is StreamEvent.Done -> { put("e", "done"); put("id", e.id); put("ok", e.ok) }
            is StreamEvent.TailDone -> { put("e", "done"); put("id", "tail"); put("ok", e.ok) }
            is StreamEvent.Cancel -> { put("e", "cancel"); put("ids", buildJsonArray { e.ids.forEach { add(JsonPrimitive(it)) } }); put("why", e.why) }
            is StreamEvent.RevisedAfterRun -> { put("e", "revisedAfterRun"); put("id", e.id) }
            is StreamEvent.Drop -> { put("e", "drop"); put("why", e.why) }
            is StreamEvent.Control -> { put("e", "control"); put("c", e.c) }
            is StreamEvent.Final -> { put("e", "final"); put("text", e.text); e.via?.let { put("via", it) }; if (e.lowConfidence) put("lowConfidence", true) }
            is StreamEvent.Tail -> { put("e", "tail"); put("task", e.task); put("prelude", buildJsonArray { e.prelude.forEach { add(JsonPrimitive(it)) } }) }
            is StreamEvent.NotUnderstood -> {
                put("e", "notUnderstood"); put("text", e.text)
                put("done", buildJsonArray { e.done.forEach { add(JsonPrimitive(it)) } })
                if (e.refer) put("refer", true)
            }
        }
    }

    private class Item(val t: Long, val o: Int, val i: Int, val ev: StreamInput, val tick: Boolean = false, val inputIndex: Int = -1)

    class Result(val out: List<StreamEvent>, val needs: List<String>)

    /**
     * Runs a case: the clock is the trace's, a tick every 50 ms from the first event to [tickTail] ms after the last (feedback of the fake world
     * first, then the inputs in their order, then the tick at equal times).
     */
    fun run(c: JsonObject, w: World, tickTail: Long = 1000, caps: Set<String>? = null, inputs: List<JsonObject>? = null, onFeed: ((StreamInput, ClauseStream, Int) -> Unit)? = null): Result {
        val cs = build(c, w, caps)
        val dur = HashMap(w.durations)
        (c["world"] as? JsonObject)?.get("durations")?.jsonObject?.forEach { dur[it.key] = it.value.jsonPrimitive.long }
        val verdicts = (c["world"] as? JsonObject)?.get("verdicts")?.jsonObject?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
        val tailMs = ((c["world"] as? JsonObject)?.get("tailMs") as? JsonPrimitive)?.long
        val ins = (inputs ?: c["in"]!!.jsonArray.map { it.jsonObject }).mapIndexed { i, o -> Item(o["t"]!!.jsonPrimitive.long, 1, i, input(o), inputIndex = i) }.toMutableList()
        val t0 = ins.firstOrNull()?.t ?: 0
        val tEnd = (ins.maxOfOrNull { it.t } ?: 0) + tickTail
        val feedback = ArrayList<Item>()
        var seq = 0
        var nextTick = t0
        val out = ArrayList<StreamEvent>()
        fun better(a: Item, b: Item?) = b == null || a.t < b.t || (a.t == b.t && (a.o < b.o || (a.o == b.o && a.i < b.i)))
        while (true) {
            var best: Item? = null
            for (f in feedback) if (better(f, best)) best = f
            for (x in ins) if (better(x, best)) best = x
            if (nextTick <= tEnd) { val tk = Item(nextTick, 2, 0, StreamInput.Tick(nextTick), tick = true); if (better(tk, best)) best = tk }
            val x = best ?: break
            if (x.tick) nextTick += 50 else if (x.o == 0) feedback.remove(x) else ins.remove(x)
            onFeed?.invoke(x.ev, cs, if (x.o == 1) x.inputIndex else -1)
            for (e in cs.feed(x.ev)) {
                out.add(e)
                if (e is StreamEvent.Commit) {
                    val v = verdicts[e.id.toString()]
                    val d = dur[e.kind] ?: dur["default"]!!
                    if ((v == "confirm" || v == "refuse") && e.phase == "partial") feedback.add(Item(e.t, 0, seq++, StreamInput.Deferred(e.t, e.id)))
                    else if (v == "refuse") feedback.add(Item(e.t, 0, seq++, StreamInput.Done(e.t, e.id, false)))
                    else feedback.add(Item(e.t + d, 0, seq++, StreamInput.Done(e.t + d, e.id, v != "fail")))
                }
                if (e is StreamEvent.Tail && tailMs != null) feedback.add(Item(e.t + tailMs, 0, seq++, StreamInput.TailDone(e.t + tailMs, true)))
            }
        }
        return Result(out, cs.kindsSeen.toList())
    }

    fun cases(file: String): List<JsonObject> = read("$file.json")["cases"]!!.jsonArray.map { it.jsonObject }

    fun allCases(): List<JsonObject> = (langFiles + "core").flatMap { cases(it) }

    @Suppress("unused")
    fun elementsOf(a: JsonElement): JsonArray = a.jsonArray

    @Suppress("unused")
    fun flag(o: JsonObject, k: String): Boolean = (o[k] as? JsonPrimitive)?.booleanOrNull == true

    @Suppress("unused")
    fun intOf(o: JsonObject, k: String): Int = o[k]!!.jsonPrimitive.int
}
