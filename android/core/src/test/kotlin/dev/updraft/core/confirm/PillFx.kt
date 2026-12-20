package dev.updraft.core.confirm

import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.commands.Bounds
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.LineParser
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.gate.GateMeta
import dev.updraft.core.gate.Reason
import dev.updraft.core.gate.Verdict

/** What the pill's window was told, in order. */
class RecordingSink : ConfirmSink {
    val shown = ArrayList<ConfirmView>()
    val armed = ArrayList<Long>()
    val hidden = ArrayList<Long>()
    override fun show(view: ConfirmView) { shown.add(view) }
    override fun armed(id: Long) { armed.add(id) }
    override fun hide(id: Long) { hidden.add(id) }
}

object PillFx {
    fun row(id: Int, role: String, name: String, vararg extra: Pair<String, String>): Element =
        Element.of(id, name, role, 10, 10 + id * 100, 100, 80, extra.associate { it.first to kotlinx.serialization.json.JsonPrimitive(it.second) })

    fun cmd(line: String, vararg rows: Element): Command {
        val p = LineParser(ParseOptions(rows.toList().ifEmpty { listOf(row(1, "button", "Send")) }, Bounds(1080.0, 2400.0), true))
        return (p.feed(line + "\n") + p.flush()).single() as Command
    }

    fun confirm(vararg codes: String, cap: String? = null, app: String = "com.example.chat"): Verdict.Confirm =
        Verdict.Confirm(codes.joinToString("; ").ifEmpty { "it asks" }, GateMeta(app, cap, codes.map { Reason(it, "because $it") }))

    val sendButton: Element = row(1, "button", "Send", "risk" to "send")
    val info = ConfirmInfo(modelWritten = false)

    fun touch(action: TouchAction, t: Long, obscured: Boolean = false, source: TouchSource = TouchSource.TOUCHSCREEN, tool: ToolType = ToolType.FINGER, device: Int = 4) =
        TouchSample(action, t, source, tool, device, obscured)

    /** A whole valid press of [holdMs]. */
    fun press(c: ConfirmationController, atMs: Long, holdMs: Long = 120, allow: Boolean = true): Boolean {
        val down = touch(TouchAction.DOWN, atMs)
        val up = touch(TouchAction.UP, atMs + holdMs)
        return if (allow) { c.allowTouch(down); c.allowTouch(up) } else { c.cancelTouch(down); c.cancelTouch(up) }
    }
}
