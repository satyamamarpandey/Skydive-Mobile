package dev.updraft.android.service

import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.Blocked
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Utterance
import dev.updraft.core.confirm.ConfirmationController
import dev.updraft.core.instant.InstantMatcher
import dev.updraft.core.workflow.LastRun
import dev.updraft.core.workflow.WorkflowStart
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The run side as the voice code and the screens see it (docs/NATIVE-APPS-SPEC.md A14). [start] takes an [Utterance], the one type that proves the words are the
 * person's (typed in Updraft's own field, or recognised from the microphone the person opened). The service host implements it; nothing else does.
 */
interface HostLink {
    fun running(): Boolean
    fun confirmations(): ConfirmationController?

    /** Starts a run for [u]. False when none could start (one is on already, the service is not connected, nothing was agreed to). */
    fun start(u: Utterance): Boolean

    /**
     * Starts a workflow (4.11). A [WorkflowStart] can be made only by the person's voice ([dev.updraft.core.workflow.WorkflowVoice], inside [start]) or by
     * a tap in Updraft's own screen. [dryRun] plans every step and moves nothing. False when none could start.
     */
    fun startWorkflow(s: WorkflowStart, dryRun: Boolean = false): Boolean = false

    /** What the last task that acted did, for "save what I just did" (4.11); null when nothing ran or it was forgotten. */
    fun lastRun(): LastRun? = null

    /** Forgets the follow-up memory and what the last task did (Stop-all, Revoke all, screen lock, a provider change; 4.10). */
    fun forgetFollowUp() {}

    /** The kill switch's stop. */
    fun stopRun()

    /** May `say` text be spoken? Only when the app in front allows `read` (spec 4.8). */
    fun readAllowed(): Boolean

    /**
     * What a live (realtime) conversation may use (A14): the agent's own tool-line runner, the screen as the model sees it, and the one picture a `look` may
     * ask for. Null when there is no session. The runner reaches the Actor through the same gates as any other command.
     */
    fun realtimeAct(mode: dev.updraft.core.gate.Mode): dev.updraft.android.realtime.LiveAct? = null

    /** A live conversation started (true) or ended (false): the service is Running while one is on, so its kill switches work (4.6, 4.9). */
    fun liveState(on: Boolean) {}

    /** The matcher of the agent, so that early commands and "again" share one memory of the last scroll. */
    fun instant(): InstantMatcher?
}

/** What a run tells the screens. Every callback may come from any thread. */
interface RunListener {
    fun running(on: Boolean) {}
    fun say(text: String) {}
    fun answer(text: String) {}
    fun error(message: String) {}
    fun blocked(b: Blocked) {}
}

class RunEvents {
    private val listeners = CopyOnWriteArrayList<RunListener>()
    fun add(l: RunListener) { listeners.addIfAbsent(l) }
    fun remove(l: RunListener) { listeners.remove(l) }
    fun each(f: (RunListener) -> Unit) { for (l in listeners) try { f(l) } catch (_: RuntimeException) { /* a screen that is gone */ } }
}

/** The agent's window to the screens and to speech: replies go to the answer card and, when the person turned it on, are spoken. Never carries a choice to the agent (D6). */
class RunUi(
    private val events: RunEvents,
    /** A sentence of the app's own catalog, in the language in use, for a [key] the agent named; null when the catalog has none. */
    private val catalog: (String) -> String? = { null },
    /** Spoken when the person spoke the request or turned spoken replies on. Only catalog sentences go here, nothing a model or a screen wrote. */
    private val speakCatalog: (String) -> Unit = {},
    /** Spoken only when the person turned spoken replies on (and `read` allows it): text a model or a screen may have supplied. */
    private val speakSay: (String) -> Unit,
) : AgentUi {
    override fun say(text: String, key: String?) {
        val own = key?.let(catalog)
        if (own != null) {
            // "There is no number 9 on the screen", "Numbers are on": the app's own words, shown in the answer card and heard by a person who spoke.
            events.each { it.say(own) }
            speakCatalog(own)
            return
        }
        events.each { it.say(text) }
        speakSay(text)
    }

    override fun answer(text: String) { events.each { it.answer(text) } }
    override fun error(message: String) { events.each { it.error(message) } }
    override fun blocked(blocked: Blocked, result: RunResult) { events.each { it.blocked(blocked) } }
}
