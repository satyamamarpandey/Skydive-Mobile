package dev.updraft.core.act

import dev.updraft.core.agent.signature
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.Verb
import dev.updraft.core.screen.ReaderSnapshot
import dev.updraft.core.screen.Rect
import dev.updraft.core.screen.ScreenReader
import dev.updraft.core.text.isTruthy

/**
 * What the Actor saw when it resolved a command: the window and package in front, the bounds of the row and the signature of the focused
 * field (docs/NATIVE-APPS-SPEC.md 6.6 rule 2: the token names package, window, signature and bounds). The token itself holds the signature of
 * the row; the rest is kept here, because `GateToken` is issued by the planner loop, which cannot see windows. Hands compares both against
 * a table read again immediately before acting.
 */
class Resolution(
    val cmd: Command,
    val pkg: String?,
    val windowId: Int,
    val appId: String,
    val rect: Rect?,
    val targetFull: String,
    val focusedFull: String,
    val focusedRect: Rect?,
    val atMs: Long,
    /** The window the target row is in: the active window's, or that of a pop-up of the same app (phase C6b). Null when the command names no row. */
    val rowWindowId: Int? = null,
)

/** The newest [Resolution]. One slot, single use: a command that was not resolved just before it runs does not run. */
class ResolutionBook {
    @Volatile private var current: Resolution? = null

    fun put(r: Resolution) { current = r }

    /** The resolution of exactly this command object (identity), or null; it is cleared either way. */
    @Synchronized fun take(cmd: Command): Resolution? {
        val r = current
        current = null
        return if (r != null && r.cmd === cmd) r else null
    }

    fun clear() { current = null }
}

/** Which row a command lands on. The same function serves the Actor's `resolve` and the check right before acting. */
object Targets {
    private val ACTIONABLE_ROLES = setOf("button", "link", "textfield", "switch", "checkbox", "radio", "slider", "tab", "web")

    /** `#N`, `"Name"`, or (for a tap, double tap and long press at a point) the actionable row under the point; null when there is none. */
    fun resolve(reader: ScreenReader, snap: ReaderSnapshot, cmd: Command): Element? {
        val a = cmd.args
        if (a.element != null || a.target != null) return reader.resolveIn(snap, cmd)
        val x = a.x
        val y = a.y
        if (x != null && y != null && (cmd.verb == Verb.TAP || cmd.verb == Verb.DOUBLE || cmd.verb == Verb.LONG)) return rowAt(snap.screen.elements, x, y)
        return null
    }

    fun rowAt(rows: List<Element>, x: Double, y: Double): Element? =
        rows.filter { it.role in ACTIONABLE_ROLES && !it.json["hidden"].isTruthy() && contains(it, x, y) }
            .minByOrNull { (it.w ?: 0.0) * (it.h ?: 0.0) }

    fun contains(e: Element, x: Double, y: Double): Boolean {
        val ex = e.x ?: return false
        val ey = e.y ?: return false
        return x >= ex && x < ex + (e.w ?: 0.0) && y >= ey && y < ey + (e.h ?: 0.0)
    }

    fun rectOf(e: Element?): Rect? {
        if (e == null) return null
        val x = e.x ?: return null
        val y = e.y ?: return null
        return Rect(x.toInt(), y.toInt(), (x + (e.w ?: 0.0)).toInt(), (y + (e.h ?: 0.0)).toInt())
    }

    fun sig(e: Element?): String = signature(e)

    /**
     * The signature of the row as the Actor keeps it beside the token. Since the security review of A8 the token's own signature carries the
     * id name too (`app|role|name|risk|opens|idName`), so the two are the same text; both are still compared.
     */
    fun full(e: Element?): String = signature(e)
}
