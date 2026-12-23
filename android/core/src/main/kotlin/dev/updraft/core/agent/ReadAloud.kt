package dev.updraft.core.agent

import dev.updraft.core.commands.Element
import dev.updraft.core.driver.Screen
import dev.updraft.core.overlay.LabelSession
import dev.updraft.core.text.isTruthy

/**
 * What `read screen` speaks (docs/PHONE-COVERAGE-SPEC.md 5.9), and how it is cut into parts. Pure: it reads the **model view** of the screen (so a row
 * whose name `read` hides has none) and never decides whether reading is allowed; the gate did.
 *
 * What is read is the screen's own text: the rows that are text or that the labeller marked as content (`sens`: message bubbles, event rows, article
 * paragraphs), in reading order, never a hidden row and never a field's hint. Controls such as "Send" are not read out; `read "Send"` says one.
 */
object ReadAloud {
    /** At most this many characters are spoken in one go; then "there is more". */
    const val MAX_CHARS = 1200

    /** The rows of [view] to speak, top to bottom and left to right. */
    fun rows(view: Screen): List<Element> {
        if (view.blocked || view.redacted) return emptyList()
        val rows = view.elements.filter { e ->
            !e.json["hidden"].isTruthy() && e.name.isNotBlank() && (e.role == "text" || e.json["sens"].isTruthy()) && (e.w ?: 0.0) > 0.0 && (e.h ?: 0.0) > 0.0 && e.x != null && e.y != null
        }
        return LabelSession.readingOrder(rows)
    }

    /** One piece of speech: the name of a row, ending in a mark so the speaker's sentence splitter breaks there. */
    fun piece(e: Element): String {
        val t = e.name.trim()
        return if (t.isEmpty() || t.last() in ".!?:;\u3002\u0964") t else "$t."
    }

    /** A part of the reading: [text] to speak now, [next] the index of the first piece not spoken, [more] whether any is left. */
    class Page(val text: String, val next: Int, val more: Boolean)

    /** The part of [pieces] that starts at [from] and holds at most [MAX_CHARS] characters (at least one piece, cut if it alone is longer). */
    fun page(pieces: List<String>, from: Int): Page {
        val sb = StringBuilder()
        var i = from.coerceAtLeast(0)
        while (i < pieces.size) {
            val p = pieces[i]
            val room = MAX_CHARS - sb.length - (if (sb.isEmpty()) 0 else 1)
            if (sb.isNotEmpty() && p.length > room) break
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(if (p.length > MAX_CHARS) p.take(MAX_CHARS) else p)
            i++
        }
        return Page(sb.toString(), i, i < pieces.size)
    }

    /** A number that changes when any piece does: the "more" of one reading is valid only for the screen it was made from. */
    fun fingerprint(pieces: List<String>): Int = pieces.hashCode()
}
