package dev.updraft.core.commands

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Every verb of the line grammar. [word] is the spelling on the wire. The last three exist on native drivers only (4.13). */
enum class Verb(val word: String) {
    TAP("tap"), DOUBLE("double"), LONG("long"), DRAG("drag"), SCROLL("scroll"), TYPE("type"), PRESS("press"), FOCUS("focus"),
    OPEN("open"), WAIT("wait"), SAY("say"), NOTE("note"), DONE("done"), POINT("point"), BOX("box"), CIRCLE("circle"),
    ARROW("arrow"), STEP("step"), LABEL("label"), ANSWER("answer"), CLEAR("clear"), MOVE("move"),
    WAITFOR("waitfor"), EXPECT("expect"), LOOK("look"),
    /** Native only (docs/PHONE-COVERAGE-SPEC.md 5.1): one member of the closed catalogue of device actions, the person's own words only. */
    DEVICE("device"),

    /** Native only (docs/PHONE-COVERAGE-SPEC.md 5.6 to 5.9): work inside the app in front for the person's own words. `read` changes nothing; it speaks. */
    EDIT("edit"), READ("read"), ZOOM("zoom"), SCROLLTO("scrollto"), SET("set"),
    ;

    companion object {
        private val byWord: Map<String, Verb> = entries.associateBy { it.word }
        fun of(word: String): Verb? = byWord[word]
    }
}

/**
 * One row of the element table the model is shown (`#N`). The whole row is kept, as the JS parser does, so the gate can read
 * `app`, `risk`, `secure` and the like later without the parser knowing them.
 */
class Element(val json: JsonObject) {
    val id: Int get() = json["id"]!!.jsonPrimitive.int()
    val name: String get() = (json["name"] as? JsonPrimitive)?.contentOrNull ?: ""
    val role: String get() = (json["role"] as? JsonPrimitive)?.contentOrNull ?: ""
    val x: Double? get() = num("x")
    val y: Double? get() = num("y")
    val w: Double? get() = num("w")
    val h: Double? get() = num("h")

    private fun num(k: String): Double? = (json[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonPrimitive.int(): Int = intOrNull ?: error("element id is not an integer")

    override fun equals(other: Any?): Boolean = other is Element && other.json == json
    override fun hashCode(): Int = json.hashCode()
    override fun toString(): String = json.toString()

    companion object {
        fun of(
            id: Int, name: String, role: String, x: Int? = null, y: Int? = null, w: Int? = null, h: Int? = null,
            extra: Map<String, JsonElement> = emptyMap(),
        ): Element = Element(
            buildJsonObject {
                put("id", id)
                put("name", name)
                put("role", role)
                if (x != null) put("x", x)
                if (y != null) put("y", y)
                if (w != null) put("w", w)
                if (h != null) put("h", h)
                for ((k, v) in extra) put(k, v)
            },
        )
    }
}

/** The screen the model was shown, for the "outside the screen" check. */
data class Bounds(val width: Double, val height: Double)

/**
 * The arguments of a command. A field is null when the verb does not carry it. Numbers are doubles because JavaScript's are:
 * `scroll down 12.5` keeps its fraction, and a huge coordinate is not clamped to a Long.
 */
data class CommandArgs(
    val element: Element? = null,
    val x: Double? = null,
    val y: Double? = null,
    val x2: Double? = null,
    val y2: Double? = null,
    val dx: Double? = null,
    val dy: Double? = null,
    val w: Double? = null,
    val h: Double? = null,
    val r: Double? = null,
    val k: Double? = null,
    val ms: Double? = null,
    val text: String? = null,
    val name: String? = null,
    val key: String? = null,
    val label: String? = null,
    val keep: Boolean? = null,
    /** Native grammar: the visible name of the target in `tap "Name"`, `long "Name"`, `focus "Name"`. */
    val target: String? = null,
    /** Native grammar, `device ...`: the typed catalogue entry. Never built from text the grammar did not validate. */
    val device: dev.updraft.core.device.DeviceCall? = null,
    /** `edit ...`: the typed operation on the focused field. */
    val edit: EditOp? = null,
    /** `zoom in|out [X Y]`: the point is [x] and [y] when given. */
    val zoom: ZoomDir? = null,
    /** `scrollto top|bottom|"text"`. */
    val scrollTo: ScrollGoal? = null,
    /** `set #N 60`, `set "Name" 60`: a percentage of the slider's range, 0 to 100. */
    val value: Int? = null,
    /** `read screen|more`, `read #N`, `read "Name"` (the target is [element] or [target]). */
    val read: ReadWhat? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        element?.let { put("element", it.json) }
        x?.let { put("x", num(it)) }
        y?.let { put("y", num(it)) }
        x2?.let { put("x2", num(it)) }
        y2?.let { put("y2", num(it)) }
        dx?.let { put("dx", num(it)) }
        dy?.let { put("dy", num(it)) }
        w?.let { put("w", num(it)) }
        h?.let { put("h", num(it)) }
        r?.let { put("r", num(it)) }
        k?.let { put("k", num(it)) }
        ms?.let { put("ms", num(it)) }
        text?.let { put("text", it) }
        name?.let { put("name", it) }
        key?.let { put("key", it) }
        label?.let { put("label", it) }
        keep?.let { put("keep", it) }
        target?.let { put("target", it) }
        device?.let { put("device", it.line) }
        edit?.let { put("edit", it.line) }
        zoom?.let { put("zoom", it.word) }
        scrollTo?.let { put("scrollto", scrollGoalLine(it)) }
        value?.let { put("value", it) }
        read?.let { put("read", it.word) }
    }

    private fun num(d: Double): JsonElement = when {
        // The canonical form of the golden files writes JavaScript's -0 as {"$n":"-0"} (scripts/native/golden/canon.mjs).
        d == 0.0 && 1.0 / d < 0 -> buildJsonObject { put("\$n", "-0") }
        d == Math.rint(d) && Math.abs(d) < 1e15 -> JsonPrimitive(d.toLong())
        else -> JsonPrimitive(d)
    }
}

/** What `parseLine` returns for a line that is not prose. */
sealed interface ParsedLine {
    val raw: String
    val index: Int?
    fun withIndex(i: Int): ParsedLine
    fun toJson(): JsonObject
}

/** A well-formed command. */
data class Command(val verb: Verb, val args: CommandArgs, override val raw: String, override val index: Int? = null) : ParsedLine {
    override fun withIndex(i: Int): Command = copy(index = i)
    override fun toJson(): JsonObject = buildJsonObject {
        put("verb", verb.word)
        put("args", args.toJson())
        put("raw", raw)
        index?.let { put("index", it) }
    }
}

/** A line that starts with a verb but is malformed. It is data for the model's next turn, never executed. */
data class ParseError(val error: String, override val raw: String, override val index: Int? = null) : ParsedLine {
    override fun withIndex(i: Int): ParseError = copy(index = i)
    override fun toJson(): JsonObject = buildJsonObject {
        put("error", error)
        put("raw", raw)
        index?.let { put("index", it) }
    }
}
