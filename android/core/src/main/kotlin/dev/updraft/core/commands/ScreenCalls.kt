package dev.updraft.core.commands

/**
 * The typed forms of the verbs that work inside the app in front (docs/PHONE-COVERAGE-SPEC.md 5.6 to 5.9): `edit`, `zoom`, `scrollto`, `set` and
 * `read`. Each is a closed set. There is no free text in `edit`, `zoom` or `set`, and none of them has a clipboard action: Updraft never reads or
 * writes the clipboard (invariant A8, C-6).
 */

/** What `edit` does to the focused field. The wire words are the ones after `edit` in a line. */
sealed interface EditOp {
    /** The canonical line: what the parser accepts, written one way. */
    val line: String

    /** What the pill and the step say. Fixed words only. */
    val plain: String

    data object SelectAll : EditOp { override val line = "edit select all"; override val plain = "Select all the text" }
    data object SelectNone : EditOp { override val line = "edit select none"; override val plain = "Clear the selection" }
    data object CursorStart : EditOp { override val line = "edit cursor start"; override val plain = "Move the cursor to the start" }
    data object CursorEnd : EditOp { override val line = "edit cursor end"; override val plain = "Move the cursor to the end" }

    /** Moves the cursor one [unit] to the [right] (false: to the left). */
    data class Cursor(val right: Boolean, val unit: Granularity) : EditOp {
        enum class Granularity(val word: String) { CHAR("char"), WORD("word"), LINE("line") }
        override val line: String get() = "edit cursor ${if (right) "right" else "left"} ${unit.word}"
        override val plain: String get() = "Move the cursor one ${unit.word} ${if (right) "right" else "left"}"
    }

    /** Empties the field: `ACTION_SET_TEXT` with empty text. */
    data object Clear : EditOp { override val line = "edit clear"; override val plain = "Clear the field" }

    /** Removes the last word of the field's own text. Not available when the field's text is hidden from Updraft. */
    data object DeleteWord : EditOp { override val line = "edit delete word"; override val plain = "Delete the last word" }

    /**
     * Removes the end of the field's own text: the last [chars] characters when a number is given (what a dictation session typed last: only its length
     * is ever kept), else the last sentence or line.
     */
    data class DeleteLast(val chars: Int? = null) : EditOp {
        override val line: String get() = "edit delete last" + if (chars != null) " $chars" else ""
        override val plain: String get() = "Delete the last part"
    }

    companion object {
        const val MAX_CHARS = MAX_TYPE_CHARS

        /** The words after `edit`, lower-cased, or null when they are not one of the closed forms. */
        fun parse(words: List<String>): EditOp? {
            val w = words
            return when (w.firstOrNull()) {
                "select" -> when (w.drop(1)) { listOf("all") -> SelectAll; listOf("none") -> SelectNone; else -> null }
                "cursor" -> when (w.drop(1)) {
                    listOf("start") -> CursorStart
                    listOf("end") -> CursorEnd
                    else -> {
                        val dir = w.getOrNull(1)
                        val unit = if (w.size == 2) Cursor.Granularity.CHAR else Cursor.Granularity.entries.firstOrNull { it.word == w.getOrNull(2) }
                        if (w.size > 3 || (dir != "left" && dir != "right") || unit == null) null else Cursor(dir == "right", unit)
                    }
                }
                "clear" -> if (w.size == 1) Clear else null
                "delete" -> when {
                    w.size == 2 && w[1] == "word" -> DeleteWord
                    w.size == 2 && w[1] == "last" -> DeleteLast()
                    w.size == 3 && w[1] == "last" -> w[2].takeIf { it.length in 1..4 && it.all { c -> c in '0'..'9' } }?.toInt()?.takeIf { it in 1..MAX_CHARS }?.let { DeleteLast(it) }
                    else -> null
                }
                else -> null
            }
        }
    }
}

/** Which way `zoom` moves the two fingers. */
enum class ZoomDir(val word: String) { IN("in"), OUT("out") }

/** Where `scrollto` goes. A text goal is the person's own words; it is matched against the names the model view shows. */
sealed interface ScrollGoal {
    data object Top : ScrollGoal
    data object Bottom : ScrollGoal
    data class Text(val text: String) : ScrollGoal
}

/** What `read` speaks: the screen in front, or the next part of it after "there is more". */
enum class ReadWhat(val word: String) { SCREEN("screen"), MORE("more") }

internal fun scrollGoalLine(g: ScrollGoal): String = when (g) {
    ScrollGoal.Top -> "scrollto top"
    ScrollGoal.Bottom -> "scrollto bottom"
    is ScrollGoal.Text -> "scrollto ${quote(g.text)}"
}
