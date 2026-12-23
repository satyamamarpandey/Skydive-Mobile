package dev.updraft.core.commands

import dev.updraft.core.text.jsSplitWords
import dev.updraft.core.text.jsTrim
import java.util.Locale

/**
 * What the parser needs from the turn: the element table the model was shown, the screen size, and whether the native
 * grammar additions (docs/NATIVE-APPS-SPEC.md 4.13) are on. [native] false is exactly `js/commands.js`.
 */
data class ParseOptions(
    val elements: List<Element>? = null,
    val bounds: Bounds? = null,
    val native: Boolean = false,
)

private fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'

/** `/^-?\d+(?:\.\d+)?$/` */
internal fun isNumber(t: String?): Boolean {
    if (t == null) return false
    var i = 0
    if (i < t.length && t[i] == '-') i++
    val intStart = i
    while (i < t.length && isAsciiDigit(t[i])) i++
    if (i == intStart) return false
    if (i == t.length) return true
    if (t[i] != '.') return false
    i++
    val fracStart = i
    while (i < t.length && isAsciiDigit(t[i])) i++
    return i > fracStart && i == t.length
}

/** `Math.round(Number(t))` for the first [n] tokens, or null. */
private fun nums(tokens: List<String>, n: Int): List<Double>? {
    if (tokens.size < n) return null
    val out = ArrayList<Double>(n)
    for (i in 0 until n) {
        if (!isNumber(tokens[i])) return null
        out.add(jsRound(tokens[i].toDouble()))
    }
    return out
}

/** `Math.round`: halves go toward positive infinity. Kept in double so a huge value is not clamped. */
private fun jsRound(d: Double): Double {
    val r = Math.floor(d + 0.5)
    // JavaScript keeps the sign of zero: Math.round(-0.3) and Math.round(-0) are -0.
    return if (r == 0.0 && (d < 0 || 1.0 / d < 0)) -0.0 else r
}

private class Split(val tokens: List<String>, val text: String?, val after: String)

private fun splitArgs(rest: String): Split {
    val q = rest.indexOf('"')
    val head = (if (q < 0) rest else rest.substring(0, q)).jsTrim()
    val quoted = if (q < 0) null else takeQuoted(rest.substring(q))
    return Split(head.jsSplitWords(), quoted?.first, quoted?.second ?: "")
}

private sealed interface Ref {
    data class Found(val element: Element) : Ref
    data class Bad(val error: String) : Ref
}

/** `#N` (1 to 5 digits), or null when [tok] is not an element reference. */
private fun elementRef(tok: String?, elements: List<Element>?): Ref? {
    if (tok == null || tok.length < 2 || tok.length > 6 || tok[0] != '#') return null
    for (i in 1 until tok.length) if (!isAsciiDigit(tok[i])) return null
    val id = tok.substring(1).toInt()
    if (elements == null) return Ref.Bad("element #$id: no element table this turn")
    val el = elements.firstOrNull { it.id == id } ?: return Ref.Bad("element #$id is not in the table")
    return Ref.Found(el)
}

private fun label(text: String?): String = if (text == null) "" else text.take(MAX_LABEL_CHARS)

private fun isWordChar(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'

/** `/\bkeep\b/.test(s)` (ASCII word boundaries). */
private fun hasWordKeep(s: String): Boolean {
    var from = 0
    while (true) {
        val i = s.indexOf("keep", from)
        if (i < 0) return false
        val before = i == 0 || !isWordChar(s[i - 1])
        val after = i + 4 >= s.length || !isWordChar(s[i + 4])
        if (before && after) return true
        from = i + 1
    }
}

/** Splits `^([a-z_]+)\b\s*(.*)$` (flags i, s): the verb word and the rest, or null. */
private fun verbAndRest(s: String): Pair<String, String>? {
    var i = 0
    while (i < s.length && (s[i] in 'a'..'z' || s[i] in 'A'..'Z' || s[i] == '_')) i++
    if (i == 0) return null
    if (i < s.length && isWordChar(s[i])) return null // no word boundary: the word goes on with a digit
    var j = i
    while (j < s.length && dev.updraft.core.text.isJsSpace(s[j].code)) j++
    return s.substring(0, i) to s.substring(j)
}

private fun err(raw: String, message: String): ParsedLine = ParseError(message, raw)

/**
 * Parses one line. Returns a [Command], a [ParseError] for a line that starts with a verb but is malformed, or null for
 * prose. Port of `parseLine` in js/commands.js; with [ParseOptions.native] the additions of 4.13 are on.
 */
fun parseLine(line: String, opts: ParseOptions = ParseOptions()): ParsedLine? {
    val raw = cleanLine(line)
    if (raw.isEmpty()) return null
    val first = verbAndRest(raw) ?: return null
    var verbWord = first.first.lowercase(Locale.ROOT)
    var rest = first.second
    var rightClick = false
    if (verbWord == "ink") {
        val second = verbAndRest(rest) ?: return null
        verbWord = second.first.lowercase(Locale.ROOT)
        rest = second.second
    }
    if (verbWord == "rightclick" || verbWord == "right_click") rightClick = true
    verbWord = VERB_ALIASES[verbWord] ?: verbWord
    if (rightClick) verbWord = "long"
    val verb = Verb.of(verbWord) ?: return null
    if (verb !in (if (opts.native) NATIVE_VERBS else VERBS)) return null

    val native = opts.native
    val elements = opts.elements
    val bounds = opts.bounds
    val (tokens, text, after) = splitArgs(rest).let { Triple(it.tokens, it.text, it.after) }

    fun inBounds(vararg pts: Double): Boolean {
        if (bounds == null) return true
        var i = 0
        while (i < pts.size) {
            val x = pts[i]
            val y = pts[i + 1]
            if (x < 0 || y < 0 || x > bounds.width || y > bounds.height) return false
            i += 2
        }
        return true
    }
    fun cmd(args: CommandArgs): ParsedLine = Command(verb, args, raw)

    val ref = elementRef(tokens.firstOrNull(), elements)
    if (ref is Ref.Bad) return err(raw, ref.error)
    val element = (ref as? Ref.Found)?.element

    return when (verb) {
        Verb.TAP, Verb.DOUBLE, Verb.LONG, Verb.MOVE -> {
            if (element != null) return cmd(CommandArgs(element = element))
            val p = nums(tokens, 2)
            if (p == null) {
                if (native && verb != Verb.DOUBLE && verb != Verb.MOVE && tokens.isEmpty() && text != null && text.jsTrim().isNotEmpty()) {
                    return cmd(CommandArgs(target = text.jsTrim().take(MAX_LABEL_CHARS)))
                }
                return err(raw, "${verb.word} needs X Y or #N")
            }
            if (!inBounds(p[0], p[1])) return err(raw, "${verb.word} ${p.joinToString(" ") { fmt(it) }} is outside the screen")
            cmd(CommandArgs(x = p[0], y = p[1]))
        }
        Verb.DRAG -> {
            val p = nums(tokens, 4) ?: return err(raw, "drag needs X1 Y1 X2 Y2")
            if (!inBounds(p[0], p[1], p[2], p[3])) return err(raw, "drag is outside the screen")
            cmd(CommandArgs(x = p[0], y = p[1], x2 = p[2], y2 = p[3]))
        }
        Verb.SCROLL -> {
            val dir = (tokens.firstOrNull() ?: "").lowercase(Locale.ROOT)
            if (dir == "down" || dir == "up") {
                val px = if (isNumber(tokens.getOrNull(1))) Math.abs(tokens[1].toDouble()) else 300.0
                val cx = if (bounds != null) jsRound(bounds.width / 2) else 0.0
                val cy = if (bounds != null) jsRound(bounds.height / 2) else 0.0
                return cmd(CommandArgs(x = cx, y = cy, dx = 0.0, dy = if (dir == "down") px else -px))
            }
            val p = nums(tokens, 4) ?: return err(raw, "scroll needs X Y DX DY")
            if (!inBounds(p[0], p[1])) return err(raw, "scroll is outside the screen")
            cmd(CommandArgs(x = p[0], y = p[1], dx = p[2], dy = p[3]))
        }
        Verb.TYPE -> {
            if (text == null) return err(raw, "type needs \"text\"")
            if (text.length > MAX_TYPE_CHARS) return err(raw, "type is longer than $MAX_TYPE_CHARS characters")
            if (element != null) cmd(CommandArgs(element = element, text = text)) else cmd(CommandArgs(text = text))
        }
        Verb.PRESS -> {
            if (element != null) return cmd(CommandArgs(element = element))
            val key = normalizeKey(tokens.firstOrNull(), native) ?: return err(raw, "press: unknown key ${tokens.firstOrNull() ?: ""}".jsTrim())
            cmd(CommandArgs(key = key))
        }
        Verb.FOCUS -> {
            if (element == null) {
                if (native && tokens.isEmpty() && text != null && text.jsTrim().isNotEmpty()) {
                    return cmd(CommandArgs(target = text.jsTrim().take(MAX_LABEL_CHARS)))
                }
                return err(raw, "focus needs #N")
            }
            cmd(CommandArgs(element = element))
        }
        Verb.OPEN -> {
            val name = text ?: tokens.joinToString(" ")
            if (name.jsTrim().isEmpty()) return err(raw, "open needs \"App\"")
            cmd(CommandArgs(name = name.jsTrim().take(60)))
        }
        Verb.WAIT -> {
            val p = nums(tokens, 1) ?: return err(raw, "wait needs MS")
            cmd(CommandArgs(ms = Math.max(0.0, Math.min(MAX_WAIT_MS.toDouble(), p[0]))))
        }
        Verb.SAY, Verb.NOTE, Verb.DONE -> {
            val t = text ?: rest.jsTrim()
            if (verb != Verb.DONE && t.isEmpty()) return err(raw, "${verb.word} needs \"text\"")
            cmd(CommandArgs(text = t.take(if (verb == Verb.NOTE) 500 else 600)))
        }
        Verb.ANSWER -> {
            val t = text ?: rest.jsTrim()
            if (t.isEmpty()) return err(raw, "answer needs \"text\"")
            cmd(CommandArgs(text = t.take(MAX_ANSWER_CHARS)))
        }
        Verb.CLEAR -> cmd(CommandArgs())
        Verb.POINT, Verb.LABEL -> {
            if (element != null) return cmd(CommandArgs(element = element, label = label(text)))
            val p = nums(tokens, 2) ?: return err(raw, "${verb.word} needs X Y or #N")
            if (!inBounds(p[0], p[1])) return err(raw, "${verb.word} is outside the screen")
            if (verb == Verb.LABEL && text.isNullOrEmpty()) return err(raw, "label needs \"text\"")
            cmd(CommandArgs(x = p[0], y = p[1], label = label(text)))
        }
        Verb.BOX -> {
            if (element != null) return cmd(CommandArgs(element = element, label = label(text), keep = hasWordKeep(after)))
            val p = nums(tokens, 4) ?: return err(raw, "box needs X Y W H or #N")
            if (p[2] <= 0 || p[3] <= 0) return err(raw, "box needs a positive size")
            if (!inBounds(p[0], p[1], p[0] + p[2], p[1] + p[3])) return err(raw, "box is outside the screen")
            cmd(CommandArgs(x = p[0], y = p[1], w = p[2], h = p[3], label = label(text), keep = hasWordKeep(after)))
        }
        Verb.CIRCLE -> {
            if (element != null) return cmd(CommandArgs(element = element, label = label(text)))
            val p = nums(tokens, 3) ?: return err(raw, "circle needs X Y R or #N")
            if (!inBounds(p[0], p[1])) return err(raw, "circle is outside the screen")
            cmd(CommandArgs(x = p[0], y = p[1], r = Math.max(4.0, p[2]), label = label(text)))
        }
        Verb.ARROW -> {
            if (element != null) return cmd(CommandArgs(element = element, label = label(text)))
            val p = nums(tokens, 4) ?: return err(raw, "arrow needs X1 Y1 X2 Y2 or #N")
            if (!inBounds(p[0], p[1], p[2], p[3])) return err(raw, "arrow is outside the screen")
            cmd(CommandArgs(x = p[0], y = p[1], x2 = p[2], y2 = p[3], label = label(text)))
        }
        Verb.STEP -> {
            val k = nums(tokens, 1)
            if (k == null || k[0] < 1 || k[0] > 99) return err(raw, "step needs K (1-99)")
            val r2 = elementRef(tokens.getOrNull(1), elements)
            if (r2 is Ref.Bad) return err(raw, r2.error)
            if (r2 is Ref.Found) return cmd(CommandArgs(k = k[0], element = r2.element, label = label(text)))
            val p = nums(tokens.drop(1), 2) ?: return err(raw, "step needs K X Y or K #N")
            if (!inBounds(p[0], p[1])) return err(raw, "step is outside the screen")
            cmd(CommandArgs(k = k[0], x = p[0], y = p[1], label = label(text)))
        }
        Verb.WAITFOR -> parseWaitFor(raw, verb, tokens, text, after)
        Verb.EXPECT -> {
            val t = text?.jsTrim()
            when {
                // "expect that the page loads" is prose; only a quoted text (or a bare `expect`) is this command.
                text == null && rest.isNotEmpty() -> null
                t.isNullOrEmpty() -> err(raw, "expect needs \"text\"")
                else -> cmd(CommandArgs(text = t.take(MAX_LABEL_CHARS)))
            }
        }
        Verb.DEVICE -> {
            // The words before the first quote, then the quoted strings one after another: `device sms "555 0100" "running late"`. Words between or
            // after the quotes are an error, not ignored.
            val quoted = ArrayList<String>()
            if (text != null) quoted.add(text)
            var left = after
            while (left.isNotEmpty() && quoted.size <= dev.updraft.core.device.DeviceCall.MAX_QUOTED) {
                val q = takeQuoted(left) ?: return err(raw, "device: words after the quoted text")
                quoted.add(q.first)
                left = q.second
            }
            when (val d = dev.updraft.core.device.DeviceCall.parse(tokens, quoted)) {
                is dev.updraft.core.device.DeviceCall.Companion.Parsed.Bad -> err(raw, d.why)
                is dev.updraft.core.device.DeviceCall.Companion.Parsed.Ok -> cmd(CommandArgs(device = d.call))
            }
        }
        // "look at the settings" is prose; only the bare word is the command.
        Verb.LOOK -> if (rest.isEmpty()) cmd(CommandArgs()) else null
        // The verbs of the app in front (5.6 to 5.9). A line that is not one of their closed forms is prose unless it starts like one: a model's
        // "Set the timer" or "Read the page" is a sentence, not a malformed command.
        Verb.EDIT -> {
            val w = tokens.map { it.lowercase(Locale.ROOT) }
            val op = if (text == null && after.isEmpty()) EditOp.parse(w) else null
            when {
                op != null -> cmd(CommandArgs(edit = op))
                w.firstOrNull() in setOf("select", "cursor", "clear", "delete") -> err(raw, "edit: not one of the edit actions")
                else -> null
            }
        }
        Verb.ZOOM -> {
            val dir = ZoomDir.entries.firstOrNull { it.word == tokens.firstOrNull()?.lowercase(Locale.ROOT) } ?: return null
            if (text != null || after.isNotEmpty()) return err(raw, "zoom takes in or out and, if wanted, X Y")
            if (tokens.size == 1) return cmd(CommandArgs(zoom = dir))
            val p = nums(tokens.drop(1), 2)
            if (p == null || tokens.size != 3) return err(raw, "zoom ${dir.word} takes X Y")
            if (!inBounds(p[0], p[1])) return err(raw, "zoom is outside the screen")
            cmd(CommandArgs(zoom = dir, x = p[0], y = p[1]))
        }
        Verb.SCROLLTO -> {
            val w = tokens.firstOrNull()?.lowercase(Locale.ROOT)
            when {
                text != null -> {
                    val t = text.jsTrim()
                    if (tokens.isNotEmpty() || after.isNotEmpty() || t.isEmpty()) err(raw, "scrollto takes top, bottom or \"text\"")
                    else cmd(CommandArgs(scrollTo = ScrollGoal.Text(t.take(MAX_LABEL_CHARS))))
                }
                (w == "top" || w == "bottom") && tokens.size == 1 -> cmd(CommandArgs(scrollTo = if (w == "top") ScrollGoal.Top else ScrollGoal.Bottom))
                w == "top" || w == "bottom" -> err(raw, "scrollto $w takes nothing more")
                else -> null
            }
        }
        Verb.SET -> {
            // `set #4 60` or `set "Name" 60`: a percentage of the slider's range.
            val numTok = if (element != null) tokens.getOrNull(1) else after.jsSplitWords().firstOrNull()
            val named = element == null && tokens.isEmpty() && text != null && text.jsTrim().isNotEmpty()
            if (element == null && !named) return null
            val more = if (element != null) tokens.size > 2 || text != null || after.isNotEmpty() else after.jsSplitWords().size != 1
            val pct = if (numTok != null && numTok.length in 1..3 && numTok.all { isAsciiDigit(it) }) numTok.toInt() else null
            if (pct == null || pct > 100 || more) return err(raw, "set needs #N or \"Name\" and a value from 0 to 100")
            if (element != null) cmd(CommandArgs(element = element, value = pct)) else cmd(CommandArgs(target = text!!.jsTrim().take(MAX_LABEL_CHARS), value = pct))
        }
        Verb.READ -> {
            val w = tokens.firstOrNull()?.lowercase(Locale.ROOT)
            when {
                element != null -> if (tokens.size == 1 && text == null && after.isEmpty()) cmd(CommandArgs(element = element, read = ReadWhat.SCREEN)) else err(raw, "read #N takes nothing more")
                text != null -> if (tokens.isEmpty() && after.isEmpty() && text.jsTrim().isNotEmpty()) cmd(CommandArgs(target = text.jsTrim().take(MAX_LABEL_CHARS), read = ReadWhat.SCREEN)) else err(raw, "read \"Name\" takes nothing more")
                (w == "screen" || w == "more") && tokens.size == 1 -> cmd(CommandArgs(read = ReadWhat.entries.first { it.word == w }))
                else -> null
            }
        }
    }
}

private fun parseWaitFor(raw: String, verb: Verb, tokens: List<String>, text: String?, after: String): ParsedLine {
    val t = text?.jsTrim()
    if (t.isNullOrEmpty()) return err(raw, "waitfor needs \"text\" MS")
    val msTok = tokens.firstOrNull() ?: after.jsSplitWords().firstOrNull()
    val ms = when {
        msTok == null -> DEFAULT_WAITFOR_MS.toDouble()
        isNumber(msTok) -> jsRound(msTok.toDouble())
        else -> return err(raw, "waitfor needs \"text\" MS")
    }
    return Command(verb, CommandArgs(text = t.take(MAX_LABEL_CHARS), ms = Math.max(0.0, Math.min(MAX_WAITFOR_MS.toDouble(), ms))), raw)
}

/** `${p.join(' ')}` for numbers that are whole: JavaScript prints 12 and not 12.0. */
private fun fmt(d: Double): String = if (d == Math.rint(d) && Math.abs(d) < 1e21) java.math.BigDecimal(d).toPlainString() else d.toString()

/** Center of a command's target, from its element or its coordinates; null when it has none. */
fun targetPoint(cmd: Command): Pair<Double, Double>? {
    val a = cmd.args
    val e = a.element
    if (e != null) {
        val x = e.x
        val y = e.y
        val w = e.w
        val h = e.h
        return if (x != null && w != null && y != null && h != null) (x + w / 2) to (y + h / 2) else null
    }
    if (a.w != null) return (a.x!! + a.w / 2) to (a.y!! + a.h!! / 2)
    if (a.x != null) return a.x to a.y!!
    return null
}

/** Parses a whole reply at once (tests, instant commands). */
fun parseAll(text: String, opts: ParseOptions = ParseOptions()): List<ParsedLine> {
    val p = LineParser(opts)
    return p.feed(text) + p.flush()
}

/**
 * Incremental parser: feed streamed chunks, get back each complete line's command as soon as its newline arrives.
 * Prose lines are kept in [prose], malformed command lines in [errors].
 */
class LineParser(private val opts: ParseOptions = ParseOptions()) {
    private val buf = StringBuilder()
    private val proseLines = ArrayList<String>()
    private val errorLines = ArrayList<ParseError>()
    var count: Int = 0
        private set

    val prose: List<String> get() = proseLines
    val errors: List<ParseError> get() = errorLines

    fun feed(chunk: String): List<ParsedLine> {
        buf.append(chunk)
        val out = ArrayList<ParsedLine>()
        while (true) {
            val nl = buf.indexOf("\n")
            if (nl < 0) break
            val line = buf.substring(0, nl)
            buf.delete(0, nl + 1)
            one(line, out)
        }
        return out
    }

    fun flush(): List<ParsedLine> {
        val out = ArrayList<ParsedLine>()
        if (buf.toString().jsTrim().isNotEmpty()) one(buf.toString(), out)
        buf.setLength(0)
        return out
    }

    private fun one(line: String, out: MutableList<ParsedLine>) {
        if (line.jsTrim().isEmpty()) return
        val c = parseLine(line, opts)
        if (c == null) {
            proseLines.add(line.jsTrim())
            return
        }
        val indexed = c.withIndex(count++)
        if (indexed is ParseError) errorLines.add(indexed)
        out.add(indexed)
    }
}
