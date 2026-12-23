package dev.updraft.core.commands

import dev.updraft.core.text.jsTrim
import dev.updraft.core.text.jsTrimStart
import java.util.Locale

const val MAX_WAIT_MS: Int = 10_000
const val MAX_TYPE_CHARS: Int = 2_000
const val MAX_LABEL_CHARS: Int = 120
const val MAX_ANSWER_CHARS: Int = 4_000

/** `waitfor "text" MS` waits at most this long (docs/NATIVE-APPS-SPEC.md 4.11). */
const val MAX_WAITFOR_MS: Int = 30_000
const val DEFAULT_WAITFOR_MS: Int = 3_000

/** The verbs of `js/commands.js`. */
val VERBS: Set<Verb> = setOf(
    Verb.TAP, Verb.DOUBLE, Verb.LONG, Verb.DRAG, Verb.SCROLL, Verb.TYPE, Verb.PRESS, Verb.FOCUS, Verb.OPEN, Verb.WAIT,
    Verb.SAY, Verb.NOTE, Verb.DONE, Verb.POINT, Verb.BOX, Verb.CIRCLE, Verb.ARROW, Verb.STEP, Verb.LABEL, Verb.ANSWER,
    Verb.CLEAR, Verb.MOVE,
)

/** Verbs that read the screen and change nothing (native only, 4.13). Not in [GUIDE_VERBS]: Guide refuses them until listed. */
val OBSERVE_VERBS: Set<Verb> = setOf(Verb.WAITFOR, Verb.EXPECT, Verb.LOOK)

/**
 * Verbs that act on the phone itself and not on an app in front: native only, never in [GUIDE_VERBS], and run for the person's own words only
 * (docs/PHONE-COVERAGE-SPEC.md 5.1, C-2).
 */
val DEVICE_VERBS: Set<Verb> = setOf(Verb.DEVICE)

/**
 * Verbs that act inside the app in front, for the person's own words (docs/PHONE-COVERAGE-SPEC.md 5.6 to 5.8): native only, in [MUTATING], never in
 * [GUIDE_VERBS], and refused for a model and for a file (the stricter reading of G10: no prompt offers them, so no model line can need them).
 */
val SCREEN_VERBS: Set<Verb> = setOf(Verb.EDIT, Verb.ZOOM, Verb.SCROLLTO, Verb.SET)

/**
 * `read` speaks the screen in front aloud for the person (5.9). It changes nothing on the phone, so it is not in [MUTATING] and not in [OBSERVE_VERBS]
 * (it is not a comparison with the screen); native only, never in [GUIDE_VERBS], and refused for a model and for a file (`mode:read-user-only`).
 */
val READ_VERBS: Set<Verb> = setOf(Verb.READ)

/** Every verb the native grammar knows. */
val NATIVE_VERBS: Set<Verb> = VERBS + OBSERVE_VERBS + DEVICE_VERBS + SCREEN_VERBS + READ_VERBS

val VERB_ALIASES: Map<String, String> = mapOf(
    "click" to "tap", "touch" to "tap", "select" to "tap",
    "doubleclick" to "double", "double_click" to "double", "dblclick" to "double", "doubletap" to "double", "double_tap" to "double",
    "longpress" to "long", "long_press" to "long", "hold" to "long",
    "swipe" to "drag",
    "key" to "press", "keypress" to "press", "hotkey" to "press",
    "write" to "type", "input" to "type",
    "sleep" to "wait", "pause" to "wait",
    "finish" to "done", "complete" to "done",
    "highlight" to "box", "rect" to "box", "rectangle" to "box",
    "launch" to "open",
    "hover" to "move",
)

/**
 * Commands that change the outside world (used by the safety gate and modes). The native forms `tap "Name"`, `long "Name"`,
 * `focus "Name"` and `press recents|notifications|quicksettings` are spellings of these verbs, so they are in this set by
 * construction (4.13: "all new acting forms are in MUTATING").
 */
val MUTATING: Set<Verb> = setOf(Verb.TAP, Verb.DOUBLE, Verb.LONG, Verb.DRAG, Verb.SCROLL, Verb.TYPE, Verb.PRESS, Verb.FOCUS, Verb.OPEN) + DEVICE_VERBS + SCREEN_VERBS

/** Commands that only show something on the overlay. */
val SHOW_VERBS: Set<Verb> = setOf(Verb.POINT, Verb.BOX, Verb.CIRCLE, Verb.ARROW, Verb.STEP, Verb.LABEL, Verb.ANSWER, Verb.CLEAR, Verb.MOVE)

/** Everything Guide mode lets through. A verb added later is refused in Guide until it is listed here. */
val GUIDE_VERBS: Set<Verb> = setOf(Verb.SAY, Verb.NOTE, Verb.DONE, Verb.WAIT) + SHOW_VERBS

val KEYS: Set<String> = setOf("enter", "back", "home", "backspace", "tab", "escape", "space", "up", "down", "left", "right")

/** Global actions of the native grammar (4.13). A driver without the capability refuses them. */
val NATIVE_KEYS: Set<String> = setOf("recents", "notifications", "quicksettings")

private val KEY_ALIASES: Map<String, String> = mapOf(
    "return" to "enter", "go" to "enter", "submit" to "enter", "search" to "enter",
    "esc" to "escape", "del" to "backspace", "delete" to "backspace",
    "arrowup" to "up", "arrowdown" to "down", "arrowleft" to "left", "arrowright" to "right",
)

/** The key named by `k`, or null. [native] also accepts the global actions. */
fun normalizeKey(k: String?, native: Boolean = false): String? {
    val key = (k ?: "").jsTrim().lowercase(Locale.ROOT)
    val n = KEY_ALIASES[key] ?: key
    return if (n in KEYS || (native && n in NATIVE_KEYS)) n else null
}

/** A string in the grammar's quoting: backslash, quote, line feed and tab escaped. */
fun quote(text: String): String {
    val sb = StringBuilder(text.length + 2).append('"')
    for (c in text) {
        when (c) {
            '\\' -> sb.append("\\\\")
            '"' -> sb.append("\\\"")
            '\n' -> sb.append("\\n")
            '\t' -> sb.append("\\t")
            else -> sb.append(c)
        }
    }
    return sb.append('"').toString()
}

private fun unquoteBody(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\\' && i + 1 < s.length) {
            val n = s[++i]
            out.append(
                when (n) {
                    'n' -> '\n'
                    't' -> '\t'
                    else -> n
                },
            )
        } else {
            out.append(c)
        }
        i++
    }
    return out.toString()
}

/** Pulls the first quoted string out of [rest]: (text, remainder), or null. An unterminated quote takes the rest. */
fun takeQuoted(rest: String): Pair<String, String>? {
    val s = rest.jsTrimStart()
    if (!s.startsWith("\"")) return null
    var i = 1
    while (i < s.length) {
        if (s[i] == '\\') {
            i += 2
            continue
        }
        if (s[i] == '"') return unquoteBody(s.substring(1, i)) to s.substring(i + 1).jsTrim()
        i++
    }
    return unquoteBody(s.substring(1)) to ""
}

private val QUOTE_CHARS: Set<Char> = setOf(
    '\u201c', '\u201d', '\u201e', '\u201f', '\u2033', '\u00ab', '\u00bb', '\u2039', '\u203a', '\u300c', '\u300d', '\u300e', '\u300f', '\uff02',
)
private val APOSTROPHES: Set<Char> = setOf('\u2018', '\u2019', '\u201a')
private val BULLETS: Set<Char> = setOf('-', '*', '\u2022', '\u00b7', '\u2013', '\u2014', '\u30fb', '>')

private fun isNumberingDigit(c: Char): Boolean = c in '0'..'9' || c in '\u0660'..'\u0669' || c in '\u06f0'..'\u06f9' || c in '\u0966'..'\u096f'
private fun isNumberingStop(c: Char): Boolean = c == '.' || c == ')' || c == '\u06d4' || c == '\u0964'
private fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'
private fun isJsWs(c: Char): Boolean = dev.updraft.core.text.isJsSpace(c.code)
private fun isLineTerminator(c: Char): Boolean = c == '\n' || c == '\r' || c == '\u2028' || c == '\u2029'

private fun stripListMarker(s: String): String {
    // Alternative 1: one or more bullet characters, then white space. Alternative 2: 1 to 3 digits, a stop, then white space (at least one).
    if (s.isNotEmpty() && s[0] in BULLETS) {
        var i = 0
        while (i < s.length && s[i] in BULLETS) i++
        while (i < s.length && isJsWs(s[i])) i++
        return s.substring(i)
    }
    var d = 0
    while (d < s.length && d < 3 && isNumberingDigit(s[d])) d++
    if (d in 1..3 && d < s.length && isNumberingStop(s[d]) && d + 1 < s.length && isJsWs(s[d + 1])) {
        var i = d + 1
        while (i < s.length && isJsWs(s[i])) i++
        return s.substring(i)
    }
    return s
}

private fun stripBackticks(s: String): String {
    var a = 0
    while (a < s.length && s[a] == '`') a++
    var b = s.length
    while (b > a && s[b - 1] == '`') b--
    return s.substring(a, b)
}

/** `verb(1, 2)` becomes `verb 1 2`. The verb may hold letters, `_` and `#`. */
private fun unwrapCall(s: String): String {
    var i = 0
    while (i < s.length && (s[i] in 'a'..'z' || s[i] in 'A'..'Z' || s[i] == '_' || s[i] == '#')) i++
    if (i == 0) return s
    var j = i
    while (j < s.length && isJsWs(s[j])) j++
    if (j >= s.length || s[j] != '(') return s
    var end = s.length
    while (end > j + 1 && isJsWs(s[end - 1])) end--
    if (end - 1 <= j || s[end - 1] != ')') return s
    val inner = s.substring(j + 1, end - 1)
    if (inner.any { isLineTerminator(it) }) return s
    return s.substring(0, i) + " " + inner
}

/** `1, 2` to `1 2` (a comma between digits, a following number may be negative). */
private fun dropNumberCommas(head: String): String {
    val out = StringBuilder(head.length)
    var i = 0
    while (i < head.length) {
        val c = head[i]
        if (isAsciiDigit(c)) {
            var j = i + 1
            while (j < head.length && isJsWs(head[j])) j++
            if (j < head.length && head[j] == ',') {
                var k = j + 1
                while (k < head.length && isJsWs(head[k])) k++
                var look = k
                if (look < head.length && head[look] == '-') look++
                if (look < head.length && isAsciiDigit(head[look])) {
                    out.append(c).append(' ')
                    i = k
                    continue
                }
            }
        }
        out.append(c)
        i++
    }
    return out.toString()
}

/**
 * Strips what models add around a command: bullets, numbering, backticks, fences, smart quotes, `verb(1, 2)` call
 * syntax and commas between numbers.
 */
fun cleanLine(line: String): String {
    val sb = StringBuilder(line.length)
    for (c in line) sb.append(if (c in QUOTE_CHARS) '"' else if (c in APOSTROPHES) '\'' else c)
    var s = sb.toString().jsTrim()
    if (s.startsWith("```") || s.startsWith("~~~")) return ""
    s = stripListMarker(s).jsTrim()
    s = stripBackticks(s).jsTrim()
    s = unwrapCall(s)
    val q = s.indexOf('"')
    val head = if (q < 0) s else s.substring(0, q)
    val tail = if (q < 0) "" else s.substring(q)
    return (dropNumberCommas(head) + tail).jsTrim()
}
