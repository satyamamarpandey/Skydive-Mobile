package dev.updraft.core.wake

import dev.updraft.core.voice.AudioHub

/**
 * What a detection is allowed to do: open listening. The call has no argument and no result, so it cannot carry text or start a run (A10: a wake-word
 * detection never runs a command). Whatever is then said is a fresh utterance that the recogniser hears and the person's words start, as ever.
 */
fun interface ListenOpener {
    fun openListening()
}

class WakeSettings(val enabled: Boolean, val threshold: Double, val whileScreenOff: Boolean)

/**
 * Keeps the wake-word sink on the hub exactly while [WakePolicy] says ACTIVE (docs/NATIVE-APPS-SPEC.md 4.7). [evaluate] is called about every
 * [WakeLimits.EVALUATE_MS] by the voice runtime (main thread) and after a setting changes. It never starts the microphone service: the hub is
 * opened only while voice is already ready, and closed again when the policy pauses it (unless the recogniser has it).
 *
 * A detection trims the hub's ring to [WakeLimits.PREROLL_FRAMES] (what was said before the phrase is not handed to the recogniser), takes the
 * sink off the hub, and calls [opener] once. Nothing else.
 */
class WakeController(
    private val hub: AudioHub,
    private val status: () -> WakeModelStatus,
    private val engineFactory: (WakeModelSet) -> WakeWordEngine?,
    private val env: WakeEnv,
    private val settings: () -> WakeSettings,
    private val voiceReady: () -> Boolean,
    private val listening: () -> Boolean,
    private val opener: ListenOpener,
) {
    @Volatile private var engine: WakeWordEngine? = null
    @Volatile private var detector: WakeDetector? = null
    private var openedHub = false

    @Volatile var state: WakeState = WakeState.ABSENT
        private set

    /** The engine the build can run for a ready set; null when there is none (this build: always). */
    private fun engineFor(st: WakeModelStatus): WakeWordEngine? = (st as? WakeModelStatus.Ready)?.let { engineFactory(it.set) }

    fun evaluate(): WakeState {
        val st = status()
        val s = settings()
        val ready = st is WakeModelStatus.Ready
        // The engine is only asked for when everything else says go: nothing is built (or loaded) for a setting that is off.
        val provisional = WakePolicy.state(
            WakeInputs(ready, true, s.enabled, voiceReady(), env.screenOn(), env.locked(), env.batterySaver(), s.whileScreenOff, listening()),
        )
        if (provisional != WakeState.ACTIVE) { detach(releaseHub = provisional != WakeState.PAUSED_LISTENING); state = provisional; return provisional }
        if (detector == null) {
            val e = engineFor(st)
            if (e == null) { detach(true); state = WakeState.ABSENT; return state }
            if (!hub.open()) { e.close(); state = WakeState.PAUSED_VOICE_NOT_READY; return state }
            openedHub = true
            engine = e
            e.reset()
            val d = WakeDetector(e, { settings().threshold }, onWake = { detected() })
            detector = d
            hub.attach(d)
        }
        state = WakeState.ACTIVE
        return state
    }

    private fun detected() {
        val d = detector
        if (d != null) hub.detach(d)
        detector = null
        engine?.close()
        engine = null
        hub.trimRing(WakeLimits.PREROLL_FRAMES)
        opener.openListening()
    }

    private fun detach(releaseHub: Boolean) {
        detector?.let { hub.detach(it) }
        detector = null
        engine?.close()
        engine = null
        if (openedHub && releaseHub && !listening()) hub.release()
        openedHub = false
    }

    /** Voice goes away (the service stops): the sink and the microphone are let go. */
    fun stop() { detach(true); state = WakeState.OFF }

    /** Whether the sink is on the hub now. */
    val attached: Boolean get() = detector != null
}
