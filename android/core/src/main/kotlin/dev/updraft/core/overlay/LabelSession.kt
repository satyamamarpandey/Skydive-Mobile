package dev.updraft.core.overlay

import dev.updraft.core.agent.signature
import dev.updraft.core.commands.Element
import dev.updraft.core.driver.Screen
import dev.updraft.core.text.isTruthy

/** One number badge: [n] is what the person says, [rowId] the row of the snapshot it was drawn for, the rest is where it sits and what it names. */
data class Badge(val n: Int, val rowId: Int, val signature: String, val x: Int, val y: Int, val w: Int, val h: Int) {
    val centerX: Int get() = x + w / 2
    val centerY: Int get() = y + h / 2
}

/** What "click N" found when it looked at the table of now. */
sealed interface LabelResolution {
    /** The row is still there. [line] is the command: `tap #id` with the id of the table of now. It still goes through the gate. */
    data class Row(val line: String, val rowId: Int) : LabelResolution

    /** The screen changed: [renumbered] is the session for the table of now (null when nothing on it can be numbered). */
    data class Stale(val renumbered: LabelSession?) : LabelResolution

    /** No such badge in this session. */
    data class Unknown(val n: Int) : LabelResolution
}

/**
 * "Show numbers" (docs/NATIVE-APPS-SPEC.md 4.5): a badge on every actionable row of one snapshot, numbered 1 to K in reading order. The
 * session remembers the snapshot's rows by their signature and place. "Click N" looks the badge up and finds that row again in the table
 * of now; if it moved or is gone, the session is renumbered instead and nothing is tapped.
 *
 * The session never acts. Its answer is a command line for the planner loop (`tap #id`), which runs it as the person's own words
 * through the same gate, `deviceGate`, confirmation and token as any other command.
 */
class LabelSession private constructor(val badges: List<Badge>, val appId: String) {
    fun badge(n: Int): Badge? = badges.firstOrNull { it.n == n }

    val size: Int get() = badges.size

    /** Finds badge [n] again in [now], the table the planner loop has at this moment. */
    fun resolve(n: Int, now: Screen): LabelResolution {
        val b = badge(n) ?: return LabelResolution.Unknown(n)
        if (now.appId != appId || now.blocked || now.credential && now.elements.isEmpty()) return LabelResolution.Stale(of(now, rtl))
        val same = now.elements.filter { e -> actionable(e) && signature(e) == b.signature && near(e, b) }
        // Two rows that look the same in the same place cannot be told apart: do not guess.
        val hit = same.singleOrNull() ?: return LabelResolution.Stale(of(now, rtl))
        return LabelResolution.Row("tap #${hit.id}", hit.id)
    }

    private var rtl = false

    companion object {
        /** More than this many badges are not drawn: the person has to say two digits at most. */
        const val MAX_BADGES = 99
        private const val LINE_BAND = 12.0
        private const val SLACK = 4.0
        private val ROLES = setOf("button", "link", "textfield", "switch", "checkbox", "radio", "slider", "tab", "web")

        /**
         * A row a badge may be drawn on: actionable, enabled and not under another window. A row whose name the model may not read is numbered
         * too: the person sees the screen, and a control they choose by number follows the ask level (driver.md 11.1); the badge shows the number,
         * never the hidden name.
         */
        fun actionable(e: Element): Boolean =
            e.role in ROLES && !e.json["covered"].isTruthy() && !e.json["disabled"].isTruthy() &&
                (e.w ?: 0.0) > 0.0 && (e.h ?: 0.0) > 0.0 && e.x != null && e.y != null

        private fun near(e: Element, b: Badge): Boolean =
            Math.abs((e.x ?: -1e9) - b.x) <= SLACK && Math.abs((e.y ?: -1e9) - b.y) <= SLACK &&
                Math.abs((e.w ?: -1e9) - b.w) <= SLACK && Math.abs((e.h ?: -1e9) - b.h) <= SLACK

        /**
         * The session for [screen], or null when there is nothing to number: the app in front is not read (no rows), or no row is actionable.
         * [rtl] only changes the reading order inside a line (right to left); the coordinates are always left-to-right screen pixels.
         */
        fun of(screen: Screen, rtl: Boolean = false, only: Set<Int>? = null): LabelSession? {
            if (screen.blocked || screen.elements.isEmpty()) return null
            val rows = screen.elements.filter { actionable(it) && (only == null || it.id in only) }
            if (rows.isEmpty()) return null
            val ordered = readingOrder(rows, rtl).take(MAX_BADGES)
            val badges = ordered.mapIndexed { i, e ->
                Badge(i + 1, e.id, signature(e), e.x!!.toInt(), e.y!!.toInt(), e.w!!.toInt(), e.h!!.toInt())
            }
            return LabelSession(badges, screen.appId).also { it.rtl = rtl }
        }

        /** Top to bottom; rows whose tops are within one line band of the first of their line are one line, left to right (right to left in [rtl]). */
        fun readingOrder(rows: List<Element>, rtl: Boolean = false): List<Element> {
            val byTop = rows.sortedWith(compareBy({ it.y }, { it.x }, { it.id }))
            val out = ArrayList<Element>()
            var i = 0
            while (i < byTop.size) {
                val top = byTop[i].y!!
                var j = i
                while (j < byTop.size && byTop[j].y!! - top <= LINE_BAND) j++
                val line = byTop.subList(i, j).sortedWith(if (rtl) compareByDescending<Element> { it.x }.thenBy { it.id } else compareBy<Element> { it.x }.thenBy { it.id })
                out.addAll(line)
                i = j
            }
            return out
        }
    }
}
