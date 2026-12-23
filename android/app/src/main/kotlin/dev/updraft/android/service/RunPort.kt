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

    /**
     * Starts a run for [u]. False when none could start (one is on already, the service is not connected, nothing was agreed to). [prelude] is only for the tail of a
     * sentence whose first parts already ran (docs/REALTIME-VOICE-SPEC.md 6.3): then [u] is the whole sentence and [prelude] what was done. Only a flavor that plans a
     * tail ([RunSessions.TAIL]) hands the prelude to its session; the other drops it, so it never reaches a model there.
     */
    fun start(u: Utterance, prelude: dev.updraft.core.agent.RunPrelude? = null): Boolean

    /**
     * Starts one clause of a sentence (docs/REALTIME-VOICE-SPEC.md 6.3): the same door as [start], with [u] made by the voice code. [streamed] means the
     * sentence is still being spoken: only the instant path may run, and a verdict that is anything but plain `run` ends the clause as deferred with no pill,
     * no step, no audit entry and no refusal on record. [ended] is called once, from any thread, after this returned true, with `(deferred, ok)`. False
     * when none could start.
     */
    fun startClause(u: Utterance, streamed: Boolean, ended: (deferred: Boolean, ok: Boolean) -> Unit): Boolean = false

    /**
     * R12: why nothing may start before the end of the sentence, besides a run that is going and a confirmation that is up: "service" (no world to act on, or
     * the service is not connected), or the reason one of the holds attached by the account (`ActionHold`) or the call state gave. Null when nothing holds.
     */
    fun holdReason(): String? = null

    /** True while a dictation is open (docs/PHONE-COVERAGE-SPEC.md 5.6): the voice code runs no early command and keeps listening. */
    fun dictating(): Boolean = false

    /** The live caption of the sentence being spoken (shown over the apps, never stored or logged); null takes it away. [textShown] is false when the words must stay off the screen. */
    fun showCaption(view: dev.updraft.core.voice.stream.CaptionView?, state: String, textShown: Boolean, note: String? = null) {}

    /** The voice layer is listening, hearing or acting (true) or not (false): the screen is built ahead while it is (REALTIME-VOICE-SPEC 9.2). */
    fun prefetch(active: Boolean) {}

    /** The haptic tick of a clause that was taken before the sentence ended. */
    fun haptic() {}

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
    /** The screen read aloud for the person (`read`, 5.9): the text, and whether part of the screen is left for "continue". */
    private val speakScreen: (text: String, more: Boolean) -> Unit = { _, _ -> },
    /** A dictation opened (true) or ended (false), 5.6. */
    private val onDictation: (Boolean) -> Unit = {},
    private val speakSay: (String) -> Unit,
) : AgentUi {
    override fun say(text: String, key: String?) {
        events.each { it.say(text) }
        speakSay(text)
    }

    override fun read(reading: dev.updraft.core.agent.ScreenReading) { speakScreen(reading.text, reading.more) }

    override fun dictation(on: Boolean) { onDictation(on) }

    override fun answer(text: String) { events.each { it.answer(text) } }
    override fun error(message: String) { events.each { it.error(message) } }
    override fun blocked(blocked: Blocked, result: RunResult) { events.each { it.blocked(blocked) } }
}
