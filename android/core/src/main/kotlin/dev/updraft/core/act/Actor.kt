package dev.updraft.core.act

import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.driver.ExecResult
import dev.updraft.core.driver.GateToken
import dev.updraft.core.driver.ActorBase
import dev.updraft.core.driver.Hands
import dev.updraft.core.gate.Verdict
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where the Actor is: nothing to do, doing one command, or waiting for the person (A5). */
enum class ActorState { IDLE, BUSY, AWAITING_USER }

/**
 * The one place a [dev.updraft.core.driver.GatedAction] is made (docs/NATIVE-APPS-SPEC.md 3.2, 6.6 rule 1): resolve, gate, confirm, execute and
 * settle for one command are serial. [execute] takes the token the planner loop issued and nothing else, builds the action with [gated],
 * and hands it to [Hands]; there is no other path to the hands.
 *
 * While a confirmation is pending ([AwaitingUser]) [execute] throws and so does the hands: the agent that asked cannot dispatch anything,
 * to any window (A5). The state is set by [ActorUi] around the one call that shows the confirmation.
 */
class Actor(private val hands: Hands) : ActorBase() {
    private val lock = Mutex()

    @Volatile var state: ActorState = ActorState.IDLE
        private set

    /** True while a confirmation is up. The hands read this; so does the confirmation pill (it may be answered only then). */
    val awaitingUser: Boolean get() = state == ActorState.AWAITING_USER

    /** Runs just before the check of a command (a replay swaps the screen here to prove nothing runs on a changed one). */
    @Volatile var beforeExecute: (() -> Unit)? = null

    /** Marks the start and the end of a confirmation. Called by [ActorUi] only. */
    internal fun awaiting(on: Boolean) {
        state = if (on) ActorState.AWAITING_USER else ActorState.IDLE
    }

    suspend fun execute(cmd: Command, token: GateToken): ExecResult {
        if (awaitingUser) throw IllegalStateException("A confirmation is pending: nothing can be dispatched")
        return lock.withLock {
            if (awaitingUser) throw IllegalStateException("A confirmation is pending: nothing can be dispatched")
            state = ActorState.BUSY
            try {
                beforeExecute?.invoke()
                hands.perform(gated(cmd, token))
            } finally {
                if (state == ActorState.BUSY) state = ActorState.IDLE
            }
        }
    }

    fun stop() = hands.stop()
}

/**
 * The agent's window to the person, with the Actor told when a confirmation starts and ends. Everything else is passed through. A
 * confirmation that is cancelled (pause, stop) ends the state in `finally`, so the Actor is never left locked.
 */
class ActorUi(private val inner: AgentUi, private val actor: Actor) : AgentUi by inner {
    override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean {
        actor.awaiting(true)
        try {
            return inner.confirm(cmd, decision, target, info)
        } finally {
            actor.awaiting(false)
        }
    }
}
