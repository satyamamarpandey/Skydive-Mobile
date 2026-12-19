package dev.updraft.core.answer

import dev.updraft.core.text.isJsSpaceInternal

/** The three kinds of run the PWA's answer subset knows. The UI shows all of them as plain characters (no styling, no links). */
enum class RunKind { TEXT, BOLD, CODE }

data class Run(val kind: RunKind, val text: String)

/**
 * What an answer from a model can become: a heading, a paragraph, a numbered list or a bulleted list (js/markdown.js
 * `parseMarkdown`). Nothing else can come out: no link, no image, no HTML, no attribute. Each block exposes only [lines], plain
 * strings that the UI puts in a `Text` and nowhere else (docs/NATIVE-APPS-SPEC.md 7.2, I5).
 */
sealed interface Block {
    /** The plain text lines of the block, markers removed. A list has one line per item, with its own marker. */
    val lines: List<String>

    data class Heading(val runs: List<Run>) : Block {
        override val lines: List<String> get() = listOf(plain(runs))
    }

    data class Paragraph(val runs: List<Run>) : Block {
        override val lines: List<String> get() = listOf(plain(runs))
    }

    data class Ordered(val items: List<List<Run>>) : Block {
        override val lines: List<String> get() = items.mapIndexed { i, r -> "${i + 1}. ${plain(r)}" }
    }

    data class Bullets(val items: List<List<Run>>) : Block {
        override val lines: List<String> get() = items.map { "\u2022 ${plain(it)}" }
    }
}

private fun plain(runs: List<Run>): String = runs.joinToString("") { it.text }

/** The block parser of the answer card. Hand-written (no regex), behaviour of `parseMarkdown` of js/markdown.js. */
object AnswerBlocks {
    /** `.` of a JavaScript regex does not match these. */
    private fun terminator(c: Char): Boolean = c == '\r' || c == '\u2028' || c == '\u2029'

    private fun noTerminator(s: String): Boolean = s.none { terminator(it) }

    private fun isSpace(c: Char): Boolean = isJsSpaceInternal(c.code)

    private fun isBlank(s: String): Boolean = s.all { isSpace(it) }

    /** `**bold**` and `` `code` `` inside one line; everything else is text. A marker that never closes is text. */
    fun inlines(s: String): List<Run> {
        val out = ArrayList<Run>()
        val text = StringBuilder()
        fun flush() {
            if (text.isNotEmpty()) {
                out.add(Run(RunKind.TEXT, text.toString()))
                text.setLength(0)
            }
        }
        var i = 0
        while (i < s.length) {
            if (s.startsWith("**", i)) {
                val j = closing(s, "**", i + 3)
                if (j >= 0 && noTerminator(s.substring(i + 2, j))) {
                    flush()
                    out.add(Run(RunKind.BOLD, s.substring(i + 2, j)))
                    i = j + 2
                    continue
                }
            }
            if (s[i] == '`') {
                val j = closing(s, "`", i + 2)
                if (j >= 0 && noTerminator(s.substring(i + 1, j))) {
                    flush()
                    out.add(Run(RunKind.CODE, s.substring(i + 1, j)))
                    i = j + 1
                    continue
                }
            }
            text.append(s[i])
            i++
        }
        flush()
        return out
    }

    private fun closing(s: String, mark: String, from: Int): Int = if (from > s.length) -1 else s.indexOf(mark, from)

    /** The text after the marker and at least one space, if the rest of the line is one JavaScript `.*`; else null. */
    private fun afterSpaces(line: String, from: Int): String? {
        var i = from
        while (i < line.length && isSpace(line[i])) i++
        if (i == from) return null
        val rest = line.substring(i)
        return if (noTerminator(rest)) rest else null
    }

    private fun headingText(line: String): String? {
        var n = 0
        while (n < line.length && line[n] == '#') n++
        return if (n in 1..3) afterSpaces(line, n) else null
    }

    private fun orderedText(line: String): String? {
        var i = 0
        while (i < line.length && isSpace(line[i])) i++
        val d = i
        while (i < line.length && line[i] in '0'..'9') i++
        if (i == d || i >= line.length || (line[i] != '.' && line[i] != ')')) return null
        return afterSpaces(line, i + 1)
    }

    private fun bulletText(line: String): String? {
        var i = 0
        while (i < line.length && isSpace(line[i])) i++
        if (i >= line.length || (line[i] != '-' && line[i] != '*' && line[i] != '\u2022')) return null
        return afterSpaces(line, i + 1)
    }

    fun parse(md: String?): List<Block> {
        val blocks = ArrayList<Block>()
        var ordered: MutableList<List<Run>>? = null
        var bullets: MutableList<List<Run>>? = null
        fun close() {
            ordered = null
            bullets = null
        }
        for (line in (md ?: "").split('\n')) {
            val h = headingText(line)
            val o = if (h == null) orderedText(line) else null
            val b = if (h == null && o == null) bulletText(line) else null
            when {
                h != null -> { close(); blocks.add(Block.Heading(inlines(h))) }
                o != null -> {
                    if (ordered == null) {
                        val items = ArrayList<List<Run>>()
                        ordered = items
                        bullets = null
                        blocks.add(Block.Ordered(items))
                    }
                    ordered!!.add(inlines(o))
                }
                b != null -> {
                    if (bullets == null) {
                        val items = ArrayList<List<Run>>()
                        bullets = items
                        ordered = null
                        blocks.add(Block.Bullets(items))
                    }
                    bullets!!.add(inlines(b))
                }
                isBlank(line) -> close()
                else -> { close(); blocks.add(Block.Paragraph(inlines(line))) }
            }
        }
        return blocks
    }
}
