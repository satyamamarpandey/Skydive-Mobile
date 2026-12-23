package dev.updraft.core.gate

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.Verb
import dev.updraft.core.i18n.I18n
import dev.updraft.core.i18n.Iso
import dev.updraft.core.text.displayText
import dev.updraft.core.text.jsNum
import dev.updraft.core.text.jsString
import java.util.Locale
import kotlinx.serialization.json.JsonNull

/**
 * A piece of the description of a command: fixed words ([Text]) or anything that came from the screen or the model
 * ([Name]). The interface puts each [Name] in an isolating span so bidi controls cannot reorder the sentence.
 */
sealed interface Part {
    val value: String

    data class Text(override val value: String) : Part

    data class Name(override val value: String) : Part
}

private const val NAME_MAX = 80

private fun cut(t: String, n: Int): String = if (t.length > n) t.take(n - 1) + "\u2026" else t

private fun name(x: String?, max: Int = NAME_MAX): Part = Part.Name(cut(displayText((x ?: "").replace("\n", "\u23ce")), max))

private fun text(s: String): Part = Part.Text(s)

/** `${el.role}`: what a template literal prints for the role of a row, which is `undefined` when the row has none. */
private fun roleText(el: Element): String = el.json["role"].let { if (it == null) "undefined" else if (it is JsonNull) "null" else it.jsString() ?: "" }

private fun nameOf(el: Element): String? = el.json["name"].jsString()

/**
 * The description of a command as parts (`describeParts` of js/safety.js). [target] is the live element a coordinate command
 * lands on. The native forms `tap "Name"`, `long "Name"` and `focus "Name"` that the Actor has not resolved yet read as
 * `Tap "Name"`; `waitfor`, `expect` and `look` have their own words.
 */
fun describeParts(cmd: Command, target: Element? = null): List<Part> {
    val a = cmd.args
    val el: Element? = a.element ?: if (cmd.verb == Verb.TAP || cmd.verb == Verb.DOUBLE || cmd.verb == Verb.LONG) target else null
    val what: List<Part> = if (el != null) listOf(text("${roleText(el)} \""), name(nameOf(el)), text("\"")) else emptyList()
    val tgt = a.element ?: target
    val named = a.target != null && el == null && a.x == null
    fun byName(prefix: String): List<Part> = listOf(text("$prefix \""), name(a.target), text("\""))
    return when (cmd.verb) {
        Verb.TAP -> if (el != null) listOf(text("Tap ")) + what else if (named) byName("Tap") else listOf(text("Tap at ${jsNum(a.x)}, ${jsNum(a.y)}"))
        Verb.DOUBLE -> if (el != null) listOf(text("Double-tap ")) + what else listOf(text("Double-tap at ${jsNum(a.x)}, ${jsNum(a.y)}"))
        Verb.LONG -> if (el != null) listOf(text("Long-press ")) + what else if (named) byName("Long-press") else listOf(text("Long-press at ${jsNum(a.x)}, ${jsNum(a.y)}"))
        Verb.PRESS -> if (a.element != null) listOf(text("Press ")) + what else listOf(text("Press ${a.key ?: "undefined"}"))
        Verb.TYPE ->
            if (tgt != null) listOf(text("Type \""), name(a.text, 40), text("\" into ${roleText(tgt)} \""), name(nameOf(tgt)), text("\""))
            else listOf(text("Type \""), name(a.text, 40), text("\""))
        Verb.FOCUS -> if (named) byName("Focus") else listOf(text("Focus ")) + what
        Verb.SCROLL -> listOf(text("Scroll ${scrollWord(a.dx, a.dy)}"))
        Verb.DRAG -> listOf(text("Swipe ${jsNum(a.x)},${jsNum(a.y)} \u2192 ${jsNum(a.x2)},${jsNum(a.y2)}"))
        Verb.OPEN -> listOf(text("Open "), name(a.name))
        Verb.WAIT -> listOf(text("Wait ${jsNum(a.ms)} ms"))
        Verb.SAY -> listOf(text("Say \""), name(a.text), text("\""))
        Verb.NOTE -> listOf(text("Note \""), name(a.text), text("\""))
        Verb.DONE -> if (!a.text.isNullOrEmpty()) listOf(text("Done: "), name(a.text)) else listOf(text("Done"))
        Verb.POINT ->
            listOf(text("Point ${if (a.element != null) "at " else "at ${jsNum(a.x)}, ${jsNum(a.y)}"}")) +
                (if (a.element != null) what else emptyList()) +
                (if (!a.label.isNullOrEmpty()) listOf(text(" \""), name(a.label), text("\"")) else emptyList())
        Verb.ANSWER -> listOf(text("Answer"))
        Verb.CLEAR -> listOf(text("Clear drawings"))
        Verb.WAITFOR -> listOf(text("Wait for \""), name(a.text), text("\" (up to ${jsNum(a.ms)} ms)"))
        Verb.EXPECT -> listOf(text("Expect \""), name(a.text), text("\""))
        Verb.LOOK -> listOf(text("Look at the screen"))
        Verb.DEVICE -> listOf(text(a.device?.plain ?: "Device action"))
        Verb.EDIT -> listOf(text(a.edit?.plain ?: "Edit the text"))
        Verb.ZOOM -> listOf(text(if (a.zoom == dev.updraft.core.commands.ZoomDir.OUT) "Zoom out" else "Zoom in"))
        Verb.SCROLLTO -> when (val g = a.scrollTo) {
            dev.updraft.core.commands.ScrollGoal.Top -> listOf(text("Scroll to the top"))
            dev.updraft.core.commands.ScrollGoal.Bottom -> listOf(text("Scroll to the bottom"))
            is dev.updraft.core.commands.ScrollGoal.Text -> listOf(text("Scroll to \""), name(g.text, 40), text("\""))
            null -> listOf(text("Scroll"))
        }
        Verb.SET ->
            (if (a.target != null) listOf(text("Set \""), name(a.target), text("\"")) else listOf(text("Set ")) + what) + listOf(text(" to ${a.value ?: 0} percent"))
        Verb.READ ->
            if (a.read == dev.updraft.core.commands.ReadWhat.MORE) listOf(text("Read on"))
            else if (a.target != null) listOf(text("Read \""), name(a.target), text("\""))
            else if (el != null) listOf(text("Read ")) + what
            else listOf(text("Read the screen aloud"))
        else ->
            listOf(text(cmd.verb.word.take(1).uppercase(Locale.ROOT) + cmd.verb.word.drop(1) + if (a.element != null) " " else "")) +
                (if (a.element != null) what else emptyList()) +
                (if (!a.label.isNullOrEmpty()) listOf(text(" \""), name(a.label), text("\"")) else emptyList())
    }
}

private fun scrollWord(dx: Double?, dy: Double?): String = when {
    dy != null && dy > 0 -> "down"
    dy != null && dy < 0 -> "up"
    dx != null && dx > 0 -> "right"
    else -> "left"
}

/** The human-readable line for the confirmation pill and the steps list (`describe` of js/safety.js). */
fun describe(cmd: Command, target: Element? = null): String = describeParts(cmd, target).joinToString("") { it.value }

/** A localisation key and its parameters: `t(key, params)` in the interface (`describeI18n` of js/safety.js). */
data class Described(val key: String, val params: Map<String, Any?>)

/**
 * The same description as a key and parameters. Text from the screen or the model is wrapped in [Iso] so the interface can
 * isolate it. [i18n] only translates the role words; the sentence itself is looked up later by the caller.
 */
fun describeI18n(cmd: Command, i18n: I18n, target: Element? = null): Described {
    val a = cmd.args
    val el: Element? = a.element ?: if (cmd.verb == Verb.TAP || cmd.verb == Verb.DOUBLE || cmd.verb == Verb.LONG) target else null
    fun role(r: String?): String = i18n.t("role.${if (r in setOf("button", "textfield", "switch", "row", "text", "heading", "app")) r else "element"}")
    fun nm(x: String?, max: Int = NAME_MAX): Iso = Iso(cut(displayText((x ?: "").replace("\n", "\u23ce")), max))
    fun roleOf(e: Element): String = role(e.json["role"].jsString())
    fun withEl(key: String): Described = Described(key, mapOf("role" to roleOf(el!!), "name" to nm(nameOf(el))))
    val tgt = a.element ?: target
    return when (cmd.verb) {
        Verb.TAP, Verb.DOUBLE, Verb.LONG ->
            if (el != null) withEl("desc.${cmd.verb.word}.el") else Described("desc.${cmd.verb.word}.xy", mapOf("x" to a.x, "y" to a.y))
        Verb.PRESS -> if (a.element != null) withEl("desc.press.el") else Described("desc.press.key", mapOf("key" to a.key))
        Verb.TYPE ->
            if (tgt != null) Described("desc.type.into", mapOf("text" to nm(a.text, 40), "role" to roleOf(tgt), "name" to nm(nameOf(tgt))))
            else Described("desc.type.plain", mapOf("text" to nm(a.text, 40)))
        Verb.FOCUS -> if (el != null) withEl("desc.focus") else Described("desc.other", mapOf("verb" to "Focus"))
        Verb.SCROLL -> Described("desc.scroll.${scrollWord(a.dx, a.dy)}", emptyMap())
        Verb.DRAG -> Described("desc.drag", mapOf("x" to a.x, "y" to a.y, "x2" to a.x2, "y2" to a.y2))
        Verb.OPEN -> Described("desc.open", mapOf("name" to nm(a.name)))
        Verb.WAIT -> Described("desc.wait", mapOf("ms" to a.ms))
        Verb.SAY -> Described("desc.say", mapOf("text" to nm(a.text)))
        Verb.NOTE -> Described("desc.note", mapOf("text" to nm(a.text)))
        Verb.DONE -> if (!a.text.isNullOrEmpty()) Described("desc.done.with", mapOf("text" to nm(a.text))) else Described("desc.done", emptyMap())
        Verb.POINT -> {
            val pe = a.element ?: el
            if (pe != null) Described("desc.point.el", mapOf("role" to roleOf(pe), "name" to nm(nameOf(pe)))) else Described("desc.point.xy", mapOf("x" to a.x, "y" to a.y))
        }
        Verb.ANSWER -> Described("desc.answer", emptyMap())
        Verb.CLEAR -> Described("desc.clear", emptyMap())
        else -> Described("desc.other", mapOf("verb" to describe(cmd, target)))
    }
}
