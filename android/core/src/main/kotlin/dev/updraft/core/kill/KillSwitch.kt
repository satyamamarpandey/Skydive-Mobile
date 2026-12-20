package dev.updraft.core.kill

/**
 * The only thing the tile, the notification actions, the volume keys and the Stop pill are given (spec 4.6, A14). It has three verbs and
 * none of them starts anything or carries text: a surface that holds a [StopControl] cannot start a run, because the type has no such
 * method. A source scan keeps those files from importing the agent, [dev.updraft.core.agent.Utterance] or a run entry point.
 */
interface StopControl {
    /** Ends the run: the stream, the gesture in flight, a pending confirmation, speech. Works in every state, with no network and no model. */
    fun stop()

    /** Pauses the run (touch-to-pause). Never resumes by itself. */
    fun pause()

    /** The whole agent off: [stop], the label session closed, the microphone closed, the service dormant. */
    fun off()
}

/**
 * The kill switch of docs/NATIVE-APPS-SPEC.md 4.6 and invariant A9: every surface ends in one of these calls, and each call is a fixed
 * list of small steps that run one after the other, whatever the others did. A step that throws does not stop the rest (a kill switch
 * that can be broken by its own error is not one). Nothing here reads the screen, a model or the network.
 *
 * The steps are given by the service: `rejectConfirm` first (so the Actor is released), then the hands (`Hands.stop`, within 100 ms), the
 * agent, speech.
 */
class KillSwitch(
    private val rejectConfirm: () -> Unit = {},
    private val stopHands: () -> Unit = {},
    private val stopAgent: () -> Unit = {},
    private val pauseAgent: () -> Unit = {},
    private val stopSpeech: () -> Unit = {},
    private val closeLabels: () -> Unit = {},
    private val closeMic: () -> Unit = {},
    private val goDormant: () -> Unit = {},
    private val endHandsFree: () -> Unit = {},
    /** Forgets the follow-up memory and what the last task did (4.10): every stop is a "Stop-all", and "Revoke all" ends in one. */
    private val forget: () -> Unit = {},
    /** Ends a live realtime session (A14): Stop and everything that calls it. */
    private val stopRealtime: () -> Unit = {},
    /** The touch-to-pause also ends a live session (4.9). */
    private val pauseRealtime: () -> Unit = {},
) : StopControl {
    /** How many times each verb ran, for the diagnostics and the tests. Never content. */
    @Volatile var stops = 0
        private set

    @Volatile var pauses = 0
        private set

    private fun steps(vararg s: () -> Unit) {
        for (f in s) try { f() } catch (_: Throwable) { /* the next step still runs */ }
    }

    override fun stop() {
        stops++
        steps(rejectConfirm, stopHands, stopAgent, stopRealtime, stopSpeech, forget)
    }

    override fun pause() {
        pauses++
        steps(pauseAgent, rejectConfirm, pauseRealtime)
    }

    override fun off() {
        stop()
        steps(closeLabels, closeMic, goDormant)
    }

    /** "Revoke all" in the panel: the whole agent off, and the hands-free session ends with it. */
    fun revoke() {
        steps(endHandsFree)
        off()
    }
}
