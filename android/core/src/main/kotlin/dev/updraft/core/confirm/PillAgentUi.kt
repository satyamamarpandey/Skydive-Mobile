package dev.updraft.core.confirm

import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.Blocked
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.RunResult
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.gate.Verdict

/** Where the Blocked card goes (the overlay, and the panel of the app). */
interface BlockedSink {
    fun show(blocked: Blocked)
    fun hide()
}

/** What the status pill shows: the agent's state words, paused by touch (with Resume), and nothing else. */
interface StatusSink {
    fun state(state: String, label: String)
    fun paused(on: Boolean, reason: String)
    fun idle()
}

/**
 * The agent's window to the person on a phone: every confirmation goes to the [ConfirmationController] (and so to the pill), a pause
 * cancels the pill that is up, a run that ends blocked puts up the Blocked card, and the state words go to the status pill. Everything
 * else is passed through to [inner].
 *
 * [dev.updraft.core.act.ActorUi] wraps this one: it marks the Actor `AwaitingUser` around [confirm], which is what makes Allow possible.
 */
class PillAgentUi(
    private val inner: AgentUi,
    private val confirmations: ConfirmationController,
    private val blockedSink: BlockedSink? = null,
    private val status: StatusSink? = null,
) : AgentUi by inner {
    override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean =
        confirmations.ask(cmd, decision, target, info)

    override fun cancelConfirm() {
        confirmations.cancel(CancelCause.PAUSE)
        inner.cancelConfirm()
    }

    override fun state(state: String, label: String) {
        status?.state(state, label)
        inner.state(state, label)
    }

    override fun paused(on: Boolean, reason: String) {
        status?.paused(on, reason)
        inner.paused(on, reason)
    }

    override fun blocked(blocked: Blocked, result: RunResult) {
        blockedSink?.show(blocked)
        inner.blocked(blocked, result)
    }

    override fun done(result: RunResult) {
        status?.idle()
        inner.done(result)
    }

    override fun error(message: String) {
        status?.idle()
        inner.error(message)
    }
}
