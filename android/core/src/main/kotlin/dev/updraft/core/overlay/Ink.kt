package dev.updraft.core.overlay

import dev.updraft.core.agent.Overlay
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Verb
import dev.updraft.core.commands.targetPoint
import dev.updraft.core.text.displayText
import kotlinx.coroutines.delay

/** One mark on the ink layer. Coordinates are left-to-right screen pixels, also in a right-to-left language (4.5). */
sealed interface Ink {
    val label: String

    data class Point(val x: Double, val y: Double, override val label: String) : Ink
    data class Box(val x: Double, val y: Double, val w: Double, val h: Double, override val label: String, val keep: Boolean) : Ink
    data class Circle(val x: Double, val y: Double, val r: Double, override val label: String) : Ink
    data class Arrow(val x1: Double, val y1: Double, val x2: Double, val y2: Double, override val label: String) : Ink
    data class Step(val k: Int, val x: Double, val y: Double, override val label: String) : Ink
    data class Text(val x: Double, val y: Double, override val label: String) : Ink
}

/** The companion that flies to where the agent acts. [label] is what it says next to itself ("would tap"). */
data class PointerState(val x: Double, val y: Double, val label: String, val visible: Boolean = true)

/** Everything the ink layer draws, as one value. The view renders it and keeps nothing else. */
data class InkFrame(
    val marks: List<Ink> = emptyList(),
    val pointer: PointerState? = null,
    /** `listening`, `thinking`, `working`, `paused`, `done`, `error` as the agent names them, and the short [stateLabel]. */
    val state: String = "idle",
    val stateLabel: String = "",
    /** Counts up on every pulse (a tap): the view plays one ring per change. */
    val pulses: Int = 0,
    val badges: List<Badge> = emptyList(),
)

/** Where frames go. The Android implementation posts to the main thread and invalidates the ink view. */
fun interface InkSink {
    fun render(frame: InkFrame)
}

/**
 * The agent's drawing hand on the ink layer: the [Overlay] of the planner loop (spec 4.5). It holds the marks and the pointer, hands every
 * change to the [InkSink] as a new immutable [InkFrame] and never touches the screen of another app. It is not touchable (the window has
 * `FLAG_NOT_TOUCHABLE`), so nothing drawn here can take a tap, and it is excluded from what the model is shown and from the hit-test.
 *
 * Text that came from the model or from the screen is cut and passed through `displayText` before it is kept.
 */
class InkOverlay(private val sink: InkSink, private val maxMarks: Int = MAX_MARKS) : Overlay {
    private val lock = Any()
    private var frame = InkFrame()

    val current: InkFrame get() = synchronized(lock) { frame }

    private fun publish(next: InkFrame) {
        synchronized(lock) { frame = next }
        sink.render(next)
    }

    private fun cut(s: String?): String = displayText(s ?: "").let { if (it.length > MAX_LABEL) it.take(MAX_LABEL - 1) + "\u2026" else it }

    override suspend fun moveTo(x: Double, y: Double, label: String?, ms: Int) {
        publish(current.copy(pointer = PointerState(x, y, cut(label))))
        if (ms > 0) delay(ms.coerceAtMost(MAX_FLIGHT_MS).toLong())
    }

    override fun setState(state: String, label: String) {
        publish(current.copy(state = state, stateLabel = cut(label)))
    }

    override fun pulse() {
        val c = current
        publish(c.copy(pulses = c.pulses + 1))
    }

    override fun clear() {
        publish(current.copy(marks = emptyList(), pointer = null))
    }

    /** Shows the badges of a label session (or none) together with the marks. */
    fun setBadges(badges: List<Badge>) {
        publish(current.copy(badges = badges))
    }

    override fun draw(cmd: Command): Pair<Double, Double>? {
        val a = cmd.args
        val e = a.element
        val label = cut(a.label)
        val mark: Ink? = when (cmd.verb) {
            Verb.CLEAR -> { clear(); return null }
            Verb.POINT -> targetPoint(cmd)?.let { (x, y) -> Ink.Point(x, y, label) }
            Verb.LABEL -> targetPoint(cmd)?.let { (x, y) -> Ink.Text(x, y, label) }
            Verb.BOX -> if (e != null && e.x != null && e.y != null) Ink.Box(e.x!!, e.y!!, e.w ?: 0.0, e.h ?: 0.0, label, a.keep == true)
            else if (a.x != null && a.y != null && a.w != null && a.h != null) Ink.Box(a.x, a.y, a.w, a.h, label, a.keep == true) else null
            Verb.CIRCLE -> if (e != null) targetPoint(cmd)?.let { (x, y) -> Ink.Circle(x, y, Math.max(8.0, Math.max(e.w ?: 0.0, e.h ?: 0.0) / 2 + 6), label) }
            else if (a.x != null && a.y != null) Ink.Circle(a.x, a.y, a.r ?: 24.0, label) else null
            Verb.ARROW -> if (e != null) targetPoint(cmd)?.let { (x, y) -> Ink.Arrow(x - 60, y - 60, x, y, label) }
            else if (a.x != null && a.y != null && a.x2 != null && a.y2 != null) Ink.Arrow(a.x, a.y, a.x2, a.y2, label) else null
            Verb.STEP -> targetPoint(cmd)?.let { (x, y) -> Ink.Step((a.k ?: 1.0).toInt().coerceIn(1, 99), x, y, label) }
            else -> null
        }
        if (mark == null) return null
        val c = current
        publish(c.copy(marks = (c.marks + mark).takeLast(maxMarks)))
        return when (mark) {
            is Ink.Box -> (mark.x + mark.w / 2) to (mark.y + mark.h / 2)
            is Ink.Arrow -> mark.x2 to mark.y2
            is Ink.Point -> mark.x to mark.y
            is Ink.Circle -> mark.x to mark.y
            is Ink.Step -> mark.x to mark.y
            is Ink.Text -> mark.x to mark.y
        }
    }

    companion object {
        const val MAX_MARKS = 40
        const val MAX_LABEL = 60
        const val MAX_FLIGHT_MS = 400
    }
}
