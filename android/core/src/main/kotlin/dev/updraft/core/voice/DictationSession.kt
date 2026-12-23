package dev.updraft.core.voice

import dev.updraft.core.commands.MAX_TYPE_CHARS
import dev.updraft.core.text.fold
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The spoken punctuation of one language (`dictation` in `shared/data/device-grammar/<lang>.json`, docs/PHONE-COVERAGE-SPEC.md 5.6). Every phrase is stored
 * folded; the longest phrase that fits at a word wins ("full stop" before "stop").
 */
class DictationWords(raw: JsonObject?) {
    class Mark(val words: List<String>, val text: String)

    private fun strings(o: JsonObject?, key: String): List<String> = ((o?.get(key) as? JsonArray) ?: JsonArray(emptyList())).map { (it as JsonPrimitive).content }

    /** A mark that sticks to the word before it and is followed by a space: "comma" is ",", "question mark" is "?". */
    val marks: List<Mark> = ((raw?.get("marks") as? JsonObject) ?: JsonObject(emptyMap())).entries.flatMap { (mark, v) ->
        (v as JsonArray).map { Mark(fold((it as JsonPrimitive).content).split(' ').filter { w -> w.isNotEmpty() }, mark) }
    }.filter { it.words.isNotEmpty() }.sortedByDescending { it.words.size }
    val newLine: List<List<String>> = strings(raw, "newLine").map { fold(it).split(' ').filter { w -> w.isNotEmpty() } }.filter { it.isNotEmpty() }.sortedByDescending { it.size }
    val newParagraph: List<List<String>> = strings(raw, "newParagraph").map { fold(it).split(' ').filter { w -> w.isNotEmpty() } }.filter { it.isNotEmpty() }.sortedByDescending { it.size }
}

/**
 * Dictation (docs/PHONE-COVERAGE-SPEC.md 5.6): after "start dictation" what is said is typed, one `type` line per segment, until a stop word, "end dictation",
 * 20 seconds of silence, a change of the app in front or of the focused field, a phone call, the account's `ActionHold`, a refusal, or 5 minutes.
 *
 * It is state inside the agent and **makes no `Utterance`**: the segments arrive as `Utterance.spoken` from the voice code like any sentence, and the agent, seeing
 * the session open, turns one into a `type` line with the person's origin. The session keeps no text of what was said: only how long the last segment was typed
 * (so "delete that" can remove it) and whether it ended with a space. Nothing of a segment is stored, logged or audited (A15).
 */
class DictationSession(private val clock: () -> Long = System::currentTimeMillis) {
    enum class End { STOPPED, SILENCE, TOTAL, APP, FIELD, CALL, HELD, REFUSED }

    @Volatile var isOpen: Boolean = false
        private set

    private var openedAt = 0L
    @Volatile private var lastAt = 0L
    private var app = ""
    private var field = ""

    /** How many characters the last segment typed (0 when none, or after it was deleted). A length only. */
    @Volatile var lastLength: Int = 0
        private set
    private var endsWithSpace = false

    /** The field already holds text that does not end in white space: the first segment starts with a space so it does not run into it. */
    private var leadingSpace = false

    fun open(app: String, field: String, needsLeadingSpace: Boolean = false) {
        leadingSpace = needsLeadingSpace
        this.app = app
        this.field = field
        openedAt = clock()
        lastAt = openedAt
        lastLength = 0
        endsWithSpace = false
        isOpen = true
    }

    /** Ends the session; false when none was open. */
    fun end(): Boolean {
        leadingSpace = false
        val was = isOpen
        isOpen = false
        lastLength = 0
        endsWithSpace = false
        app = ""
        field = ""
        return was
    }

    /** The silence and the total time, which need no look at the screen: null while neither is over. Called by a clock. */
    fun due(): End? {
        if (!isOpen) return null
        val t = clock()
        return when {
            t - openedAt >= TOTAL_MS -> End.TOTAL
            t - lastAt >= SILENCE_MS -> End.SILENCE
            else -> null
        }
    }

    /** What the screen and the phone say now, at a new utterance: the reason to end, or null. */
    fun check(app: String, field: String, inCall: Boolean, held: Boolean): End? {
        if (!isOpen) return null
        due()?.let { return it }
        return when {
            held -> End.HELD
            inCall -> End.CALL
            app != this.app -> End.APP
            field != this.field -> End.FIELD
            else -> null
        }
    }

    /** A segment was typed: its length, and whether it ended with a space. */
    fun typed(length: Int, endedWithSpace: Boolean) {
        leadingSpace = false
        lastLength = length
        endsWithSpace = endedWithSpace
        lastAt = clock()
    }

    /** "Delete that" removed the last segment. */
    fun deleted() { lastLength = 0; lastAt = clock() }

    /** What a segment turns into: the text to type, and whether it must first take back the space the last segment ended with (a mark at the start). */
    class Segment(val text: String, val takesBackSpace: Boolean)

    /**
     * The text of a spoken [segment]: the words with their spoken punctuation made into marks. A mark sticks to the word before it and is followed by a
     * space; "new line" and "new paragraph" are line breaks. The text ends in a space (or a line break) so the next segment goes on from it. Null when there is
     * nothing to type. At most [MAX_TYPE_CHARS] characters.
     */
    fun segment(words: DictationWords, segment: String): Segment? {
        val toks = segment.trim().split(' ', '\t', '\n', '\r', '\u00a0').filter { it.isNotEmpty() }
        if (toks.isEmpty()) return null
        val f = toks.map { fold(it.trim(',', '.', ';', ':', '?', '!')) }
        val out = StringBuilder()
        var takesBack = false
        var i = 0
        fun trimSpace() { if (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1) }
        fun matches(p: List<String>): Boolean = i + p.size <= f.size && p.indices.all { f[i + it] == p[it] }
        while (i < toks.size) {
            val para = words.newParagraph.firstOrNull { matches(it) }
            if (para != null) { trimSpace(); out.append("\n\n"); i += para.size; continue }
            val line = words.newLine.firstOrNull { matches(it) }
            if (line != null) { trimSpace(); out.append("\n"); i += line.size; continue }
            val mark = words.marks.firstOrNull { matches(it.words) }
            if (mark != null) {
                if (out.isEmpty()) takesBack = endsWithSpace else trimSpace()
                out.append(mark.text).append(' ')
                i += mark.words.size
                continue
            }
            if (out.isNotEmpty() && out.last() != ' ' && out.last() != '\n') out.append(' ')
            out.append(toks[i])
            i++
        }
        if (out.isEmpty()) return null
        if (leadingSpace && !takesBack && out.first() != '\n') out.insert(0, ' ')
        if (out.last() != ' ' && out.last() != '\n') out.append(' ')
        return Segment(out.toString().take(MAX_TYPE_CHARS), takesBack)
    }

    companion object {
        const val SILENCE_MS = 20_000L
        const val TOTAL_MS = 5 * 60_000L
    }
}
