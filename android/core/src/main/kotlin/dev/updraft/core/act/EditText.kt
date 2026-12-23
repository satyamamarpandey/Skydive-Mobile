package dev.updraft.core.act

/**
 * The new text of a field after `edit delete word` or `edit delete last` (docs/PHONE-COVERAGE-SPEC.md 5.7). Pure: it reads the field's own text, which the
 * hands have, and writes the whole result back with `ACTION_SET_TEXT`; the clipboard is not involved (A8).
 */
object EditText {
    /** [text] without its last word and the white space before and after it. Empty text stays empty. */
    fun deleteWord(text: String): String {
        val t = text.trimEnd()
        if (t.isEmpty()) return ""
        val cut = t.lastIndexOfAny(charArrayOf(' ', '\t', '\n', '\u00a0')) + 1
        return t.substring(0, cut)
    }

    /** [text] without its last [chars] characters (a dictation segment: only its length was kept). Null when the field holds fewer than that. */
    fun deleteChars(text: String, chars: Int): String? = if (chars <= 0 || chars > text.length) null else text.substring(0, text.length - chars)

    /**
     * [text] without its last sentence or line: everything after the last full stop, question mark, exclamation mark or line break that is followed by
     * more text. A field with one sentence becomes empty.
     */
    fun deleteLastSentence(text: String): String {
        val t = text.trimEnd()
        if (t.isEmpty()) return ""
        // the end mark of the last sentence is the last character; look for the one before it
        var i = t.length - 2
        while (i >= 0) {
            val c = t[i]
            if (c == '\n' || ((c == '.' || c == '!' || c == '?' || c == '\u3002') && i + 1 < t.length && (t[i + 1].isWhitespace() || c == '\u3002'))) return t.substring(0, i + 1) + if (c == '\n') "" else " "
            i--
        }
        return ""
    }
}
