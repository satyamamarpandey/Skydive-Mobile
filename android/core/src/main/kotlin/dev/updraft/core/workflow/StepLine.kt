package dev.updraft.core.workflow

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.ParseError
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.VERB_ALIASES
import dev.updraft.core.commands.Verb
import dev.updraft.core.commands.cleanLine
import dev.updraft.core.commands.parseLine
import dev.updraft.core.commands.quote
import dev.updraft.core.commands.takeQuoted
import java.util.Locale

// The one command line of a workflow step (docs/NATIVE-APPS-SPEC.md 4.11, 4.13). The grammar of a step is the native grammar's cut down to what can
// be repeated safely and what the iPhone controller can repeat too, so that one file runs on both phones (the cross-platform subset):
//
//   tap "Name"  double "Name"  long "Name"  focus "Name"     a visible name, resolved on the live screen when the step runs
//   type "text"          the one place `{{key}}` may appear (4.11)
//   open "App"           press KEY (including home, recents, notifications, quicksettings)           scroll up|down [PIXELS]
//   wait MS              waitfor "text" MS                                  expect "text"
//
// No `#N` (element numbers belong to one screen reading), no coordinates, no `drag`, and none of the verbs that only speak or draw. Android could
// run more (the native grammar has `#N` and points), but a workflow it saves must be a file the other platform can read, so Android refuses them
// too. A line that is not one of these is refused when the workflow is saved or imported, not when it runs.

sealed interface StepLine {
    data class WaitFor(val text: String, val ms: Int) : StepLine
    data class Expect(val text: String) : StepLine
    data class Wait(val ms: Int) : StepLine
    data class ByName(val verb: Verb, val name: String) : StepLine

    /** `type`, `open`, `press` (a key) and `scroll`; parsed by [parseLine] with the native grammar. */
    data class Cmd(val command: Command) : StepLine

    /** The line in canonical form: what [parse] accepts, written one way. */
    val canonical: String
        get() = when (this) {
            is WaitFor -> "waitfor ${quote(text)} $ms"
            is Expect -> "expect ${quote(text)}"
            is Wait -> "wait $ms"
            is ByName -> "${verb.word} ${quote(name)}"
            is Cmd -> when (command.verb) {
                Verb.TYPE -> "type ${quote(command.args.text ?: "")}"
                Verb.OPEN -> "open ${quote(command.args.name ?: "")}"
                Verb.PRESS -> "press ${command.args.key ?: ""}"
                Verb.SCROLL -> {
                    val dy = command.args.dy ?: 0.0
                    "scroll ${if (dy < 0) "up" else "down"} ${Math.abs(dy).toLong()}"
                }
                else -> command.raw
            }
        }

    /** The verb, for the audit log and the step list. */
    val verbName: String
        get() = when (this) {
            is WaitFor -> "waitfor"
            is Expect -> "expect"
            is Wait -> "wait"
            is ByName -> verb.word
            is Cmd -> command.verb.word
        }

    /** An observation (it reads the screen, never acts): `wait`, `waitfor` and `expect`. */
    val isObservation: Boolean get() = this is WaitFor || this is Expect || this is Wait

    /** The step is allowed in whichever app is in front: the one that opens an app or leaves it. */
    val leavesTheApp: Boolean
        get() = this is Cmd && (command.verb == Verb.OPEN || (command.verb == Verb.PRESS && (command.args.key == "home" || command.args.key == "recents")))

    companion object {
        fun parse(line: String): WorkflowResult<StepLine> {
            fun bad(m: String): WorkflowResult<StepLine> = WorkflowResult.Failed(WorkflowError.NotRecorded(m))
            if (!WorkflowText.isCleanLine(line, WorkflowLimits.MAX_LINE)) return bad("the line is empty, longer than ${WorkflowLimits.MAX_LINE} characters, or has characters that cannot be seen")
            val raw = cleanLine(line)
            var i = 0
            while (i < raw.length && (raw[i] in 'a'..'z' || raw[i] in 'A'..'Z' || raw[i] == '_')) i++
            if (i == 0) return bad("a step starts with a verb")
            if (i < raw.length && raw[i] in '0'..'9') return bad("a step starts with a verb")
            val word = raw.substring(0, i).lowercase(Locale.ROOT)
            val rest = WorkflowText.trimSpaces(raw.substring(i))
            val isType = (VERB_ALIASES[word] ?: word) == "type"

            // `{{key}}` is for the quoted text of `type` and nowhere else: not in another verb, not in the part of the line outside the quotes.
            if (raw.contains("{{")) {
                val msg = "{{input}} can only be used inside the quoted text of type"
                if (!isType) return bad(msg)
                val q = takeQuoted(rest)
                if (q == null || rest.startsWith("{{") || q.second.contains("{{")) return bad(msg)
                val quoteAt = rest.indexOf('"')
                val head = if (quoteAt >= 0) rest.substring(0, quoteAt) else rest
                if (head.contains("{{")) return bad(msg)
            }

            when (word) {
                "waitfor" -> {
                    val q = takeQuoted(rest) ?: return bad("waitfor needs \"text\" MS")
                    val text = WorkflowText.trimAll(q.first)
                    if (text.isEmpty() || text.length > WorkflowLimits.MAX_TEXT || !WorkflowText.isClean(text)) {
                        return bad("waitfor needs a visible text of at most ${WorkflowLimits.MAX_TEXT} characters")
                    }
                    var ms = WorkflowLimits.DEFAULT_WAITFOR_MS
                    if (q.second.isNotEmpty()) {
                        val n = decimal(q.second) ?: return bad("waitfor needs \"text\" MS")
                        if (!n.isFinite() || n < 0 || n >= 1e9) return bad("waitfor needs \"text\" MS")
                        ms = Math.floor(n + 0.5).toInt()
                    }
                    return WorkflowResult.Ok(WaitFor(text, ms.coerceIn(0, WorkflowLimits.MAX_WAITFOR_MS)))
                }
                "expect" -> {
                    val q = takeQuoted(rest)
                    if (q == null || q.second.isNotEmpty()) return bad("expect needs \"text\"")
                    val text = WorkflowText.trimAll(q.first)
                    if (text.isEmpty() || text.length > WorkflowLimits.MAX_TEXT || !WorkflowText.isClean(text)) {
                        return bad("expect needs a visible text of at most ${WorkflowLimits.MAX_TEXT} characters")
                    }
                    return WorkflowResult.Ok(Expect(text))
                }
            }

            val verb = VERB_ALIASES[word]?.let { Verb.of(it) } ?: Verb.of(word)
                ?: return bad("\"${word.take(20)}\" is not a verb Updraft knows")
            when (verb) {
                Verb.TAP, Verb.DOUBLE, Verb.LONG, Verb.FOCUS -> {
                    val q = if (rest.startsWith("\"")) takeQuoted(rest) else null
                    if (q == null || q.second.isNotEmpty()) {
                        return bad("${verb.word} needs the visible name in quotes, like ${verb.word} \"Search\" (numbers and positions are not saved)")
                    }
                    val name = WorkflowText.trimAll(q.first)
                    if (name.isEmpty() || name.length > WorkflowLimits.MAX_TEXT || !WorkflowText.isClean(name)) return bad("the name is empty or too long")
                    return WorkflowResult.Ok(ByName(verb, name))
                }
                Verb.WAIT, Verb.TYPE, Verb.OPEN, Verb.PRESS, Verb.SCROLL -> {
                    val parsed = parseLine(raw, ParseOptions(elements = null, bounds = null, native = true))
                    if (parsed is ParseError) return bad(parsed.error)
                    val c = parsed as? Command ?: return bad("not a command")
                    when (verb) {
                        Verb.WAIT -> return WorkflowResult.Ok(Wait((c.args.ms ?: 0.0).toInt()))
                        Verb.TYPE -> {
                            val t = c.args.text
                            if (c.args.element != null || t == null) return bad("type needs \"text\"")
                            if (!WorkflowText.isClean(t.replace("\n", "").replace("\t", ""))) return bad("the text has characters that cannot be seen")
                            Placeholders.problem(t)?.let { return bad(it) }
                            return WorkflowResult.Ok(Cmd(c))
                        }
                        Verb.OPEN -> {
                            val n = c.args.name
                            if (n.isNullOrEmpty() || !WorkflowText.isClean(n) || n.length > 60) return bad("open needs \"App\"")
                            return WorkflowResult.Ok(Cmd(c))
                        }
                        Verb.PRESS -> {
                            if (c.args.element != null || c.args.key == null) return bad("press needs a key")
                            return WorkflowResult.Ok(Cmd(c))
                        }
                        else -> {
                            val dir = rest.split(' ').firstOrNull { it.isNotEmpty() }?.lowercase(Locale.ROOT) ?: ""
                            if (dir != "up" && dir != "down") return bad("scroll up or scroll down (positions are not saved)")
                            val magnitude = Math.abs(c.args.dy ?: 300.0).coerceIn(1.0, 4_000.0)
                            val signed = if (dir == "up") -magnitude else magnitude
                            return WorkflowResult.Ok(Cmd(c.copy(args = c.args.copy(dy = signed))))
                        }
                    }
                }
                else -> return bad("${verb.word} cannot be a workflow step")
            }
        }

        /** Swift's `Double(String)` for a plain decimal number; the hexadecimal, `inf` and `nan` spellings that Swift also accepts are not numbers here. */
        private fun decimal(s: String): Double? = if (WorkflowJson.isDecimal(s)) s.toDoubleOrNull() else null
    }
}

/** `{{key}}`: a placeholder in the text of a `type` step. */
object Placeholders {
    /** The keys named in [text], in order; null when a `{{` is not a well-formed `{{key}}` (the whole text is then refused). */
    fun keys(text: String): List<String>? {
        val out = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            if (text[i] == '{' && i + 1 < text.length && text[i + 1] == '{') {
                var j = i + 2
                val key = StringBuilder()
                while (j < text.length && text[j] != '}' && key.length <= 21) { key.append(text[j]); j++ }
                if (!(j + 1 < text.length && text[j] == '}' && text[j + 1] == '}' && WorkflowLimits.isValidKey(key.toString()))) return null
                out.add(key.toString())
                i = j + 2
            } else {
                i++
            }
        }
        return out
    }

    fun problem(text: String): String? = if (keys(text) == null) "a {{ in the text is not {{key}} with a key of lower-case letters, digits and _" else null

    /**
     * One pass over [template]: each `{{key}}` becomes the value, and what was put in is never read again. The values are not parsed as anything:
     * this runs on the argument of an already parsed `type` command, so a value cannot add a verb, a target or a quote.
     */
    fun substitute(template: String, values: Map<String, String>): String {
        val out = StringBuilder(template.length)
        var i = 0
        while (i < template.length) {
            if (template[i] == '{' && i + 1 < template.length && template[i + 1] == '{') {
                var j = i + 2
                val key = StringBuilder()
                while (j < template.length && template[j] != '}') { key.append(template[j]); j++ }
                if (j + 1 < template.length && template[j] == '}' && template[j + 1] == '}') {
                    val v = values[key.toString()]
                    if (v != null) { out.append(v); i = j + 2; continue }
                }
            }
            out.append(template[i]); i++
        }
        return out.toString()
    }
}
