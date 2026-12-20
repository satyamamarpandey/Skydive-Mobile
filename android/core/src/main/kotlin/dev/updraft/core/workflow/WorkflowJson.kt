package dev.updraft.core.workflow

/**
 * The small JSON of the workflow file, written to behave exactly like `JSONParser` and `JSONValue.serialized()` of GuideCore on iOS: strict syntax,
 * members kept in the order they were written, the last of two equal keys wins (in the place of the first), a `\uD800`-`\uDFFF` escape that is not
 * half of a pair becomes U+FFFD, and the writer is `JSON.stringify` (compact, `\b \f \n \r \t`, other C0 controls as `\u00xx`, everything else raw).
 * A parser of its own (and not kotlinx's) because the library merges equal keys without saying so and has no member order guarantee the format may rely on.
 */
internal sealed interface JVal {
    data object Null : JVal
    data class Bool(val v: Boolean) : JVal
    data class Num(val v: Double) : JVal
    data class Str(val v: String) : JVal
    data class Arr(val items: List<JVal>) : JVal
    data class Obj(val members: List<Pair<String, JVal>>) : JVal {
        operator fun get(key: String): JVal? = members.firstOrNull { it.first == key }?.second
    }

    val string: String? get() = (this as? Str)?.v
    val number: Double? get() = (this as? Num)?.v
    val bool: Boolean? get() = (this as? Bool)?.v
}

internal class JsonError(message: String) : Exception(message, null, false, false)

internal object WorkflowJson {
    fun parse(text: String): JVal = Parser(text).run()

    private const val HEX = "0123456789abcdef"
    private const val BACKSPACE = 8

    /** `JSON.stringify` for well-formed text. */
    fun quote(s: String): String {
        val out = StringBuilder(s.length + 2).append('"')
        for (c in s) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c.code == BACKSPACE -> out.append('\\').append('b')
                c == '\u000C' -> out.append("\\f")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' -> out.append("\\u00").append(HEX[c.code shr 4]).append(HEX[c.code and 15])
                else -> out.append(c)
            }
        }
        return out.append('"').toString()
    }

    fun write(v: JVal): String = StringBuilder().also { write(v, it) }.toString()

    private fun write(v: JVal, out: StringBuilder) {
        when (v) {
            JVal.Null -> out.append("null")
            is JVal.Bool -> out.append(if (v.v) "true" else "false")
            is JVal.Num -> out.append(number(v.v))
            is JVal.Str -> out.append(quote(v.v))
            is JVal.Arr -> {
                out.append('[')
                v.items.forEachIndexed { i, x -> if (i > 0) out.append(','); write(x, out) }
                out.append(']')
            }
            is JVal.Obj -> {
                out.append('{')
                v.members.forEachIndexed { i, (k, x) -> if (i > 0) out.append(','); out.append(quote(k)).append(':'); write(x, out) }
                out.append('}')
            }
        }
    }

    /** The only numbers the format writes are integers (`v`, `createdAt`). */
    private fun number(n: Double): String = if (n == Math.rint(n) && Math.abs(n) < 1e15) n.toLong().toString() else n.toString()

    private class Parser(private val s: String) {
        private var i = 0
        private var depth = 0

        fun run(): JVal {
            skipWs()
            val v = value()
            skipWs()
            if (i != s.length) throw JsonError("trailing characters at $i")
            return v
        }

        private fun skipWs() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        private fun value(): JVal {
            if (i >= s.length) throw JsonError("unexpected end")
            depth++
            try {
                if (depth > 200) throw JsonError("nested too deeply")
                return when (s[i]) {
                    '{' -> obj()
                    '[' -> arr()
                    '"' -> JVal.Str(string())
                    't' -> { lit("true"); JVal.Bool(true) }
                    'f' -> { lit("false"); JVal.Bool(false) }
                    'n' -> { lit("null"); JVal.Null }
                    else -> JVal.Num(number())
                }
            } finally {
                depth--
            }
        }

        private fun obj(): JVal {
            i++
            val out = ArrayList<Pair<String, JVal>>()
            skipWs()
            if (i < s.length && s[i] == '}') { i++; return JVal.Obj(out) }
            while (true) {
                skipWs()
                if (i >= s.length || s[i] != '"') throw JsonError("expected a key at $i")
                val k = string()
                skipWs()
                if (i >= s.length || s[i] != ':') throw JsonError("expected : at $i")
                i++
                skipWs()
                val v = value()
                // JavaScript keeps the last of two equal keys, in the position of the first.
                val at = out.indexOfFirst { it.first == k }
                if (at >= 0) out[at] = k to v else out.add(k to v)
                skipWs()
                if (i >= s.length) throw JsonError("unexpected end")
                if (s[i] == ',') { i++; continue }
                if (s[i] == '}') { i++; return JVal.Obj(out) }
                throw JsonError("expected , or } at $i")
            }
        }

        private fun arr(): JVal {
            i++
            val out = ArrayList<JVal>()
            skipWs()
            if (i < s.length && s[i] == ']') { i++; return JVal.Arr(out) }
            while (true) {
                skipWs()
                out.add(value())
                skipWs()
                if (i >= s.length) throw JsonError("unexpected end")
                if (s[i] == ',') { i++; continue }
                if (s[i] == ']') { i++; return JVal.Arr(out) }
                throw JsonError("expected , or ] at $i")
            }
        }

        private fun lit(word: String) {
            if (!s.startsWith(word, i)) throw JsonError("bad literal at $i")
            i += word.length
        }

        private fun number(): Double {
            val start = i
            if (i < s.length && s[i] == '-') i++
            while (i < s.length && (s[i] in '0'..'9' || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
            val token = s.substring(start, i)
            if (start == i || !isDecimal(token)) throw JsonError("bad number at $start")
            return token.toDoubleOrNull() ?: throw JsonError("bad number at $start")
        }

        private fun hex4(): Int {
            if (i + 4 > s.length) throw JsonError("bad \\u escape")
            var v = 0
            repeat(4) {
                val d = Character.digit(s[i], 16)
                if (d < 0 || s[i].code > 0x7F) throw JsonError("bad \\u escape")
                v = v shl 4 or d
                i++
            }
            return v
        }

        private fun string(): String {
            i++
            val units = StringBuilder()
            while (true) {
                if (i >= s.length) throw JsonError("unterminated string")
                val c = s[i]
                if (c == '"') { i++; break }
                if (c < ' ') throw JsonError("control character in string")
                if (c != '\\') { units.append(c); i++; continue }
                i++
                if (i >= s.length) throw JsonError("unterminated escape")
                val e = s[i]
                i++
                when (e) {
                    '"' -> units.append('"')
                    '\\' -> units.append('\\')
                    '/' -> units.append('/')
                    'b' -> units.append(BACKSPACE.toChar())
                    'f' -> units.append('\u000C')
                    'n' -> units.append('\n')
                    'r' -> units.append('\r')
                    't' -> units.append('\t')
                    'u' -> units.append(hex4().toChar())
                    else -> throw JsonError("bad escape")
                }
            }
            return repairSurrogates(units)
        }

        /** A Swift `String` cannot hold a lone surrogate: the parser of the other platform writes U+FFFD in its place, so this one does too. */
        private fun repairSurrogates(u: CharSequence): String {
            val out = StringBuilder(u.length)
            var k = 0
            while (k < u.length) {
                val c = u[k]
                if (Character.isHighSurrogate(c) && k + 1 < u.length && Character.isLowSurrogate(u[k + 1])) {
                    out.append(c).append(u[k + 1]); k += 2
                } else if (Character.isSurrogate(c)) {
                    out.append('\uFFFD'); k++
                } else {
                    out.append(c); k++
                }
            }
            return out.toString()
        }
    }

    /**
     * A plain decimal number as Swift's `Double(String)` reads one: optional sign, digits with an optional fraction (`5`, `5.`, `5.25`, `.5`), optional
     * exponent. No hexadecimal, no `inf`, no `nan`, no suffix: those spellings are not numbers of this format.
     */
    fun isDecimal(t: String): Boolean {
        var i = 0
        if (i < t.length && (t[i] == '+' || t[i] == '-')) i++
        val intStart = i
        while (i < t.length && t[i] in '0'..'9') i++
        val intDigits = i - intStart
        var fracDigits = 0
        if (i < t.length && t[i] == '.') {
            i++
            val f = i
            while (i < t.length && t[i] in '0'..'9') i++
            fracDigits = i - f
        }
        if (intDigits == 0 && fracDigits == 0) return false
        if (i < t.length && (t[i] == 'e' || t[i] == 'E')) {
            i++
            if (i < t.length && (t[i] == '+' || t[i] == '-')) i++
            val e = i
            while (i < t.length && t[i] in '0'..'9') i++
            if (i == e) return false
        }
        return i == t.length
    }
}
