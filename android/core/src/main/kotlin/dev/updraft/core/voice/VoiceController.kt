package dev.updraft.core.voice

import dev.updraft.core.agent.Utterance
import dev.updraft.core.confirm.ConfirmationController

/** What the voice code needs from the run side. Implemented by the service host; a fake in tests. None of it can carry text except [startRun], which takes the one type that proves it is the person's. */
interface VoiceTargets {
    fun running(): Boolean
    fun confirmationPending(): Boolean

    /** A final result while a pill is up ("confirm 47"). */
    fun confirmVoice(text: String, langs: List<String>?): ConfirmationController.VoiceResult

    /** A spoken cancel or "no": the pill that is up completes with no. True when there was one. */
    fun cancelConfirmation(): Boolean

    /** The kill switch's `stop` (stream, gesture, confirmation, speech). */
    fun stop()

    /** Starts a run for what the person said. False when it could not start (already running, service not connected). */
    fun startRun(u: Utterance): Boolean
}

/** What the screens see of listening. Calls come from the controller's thread. */
interface VoiceUi {
    fun listening(on: Boolean)
    fun partial(text: String)
    fun unavailable(tag: String, availability: Availability)
    fun failed(error: SpeechError)
}

enum class ListenOrigin(val preRoll: Boolean) {
    /** The mic of the ask box: one utterance. */
    ASK_MIC(false),

    /** The mic of the status pill: listens until switched off. */
    PILL_MIC(false),

    /** Reserved for the wake word (A10 ships no wake-word model): its pre-roll is handed to the recogniser. */
    WAKE_WORD(true),
}

data class VoiceSettings(
    /** The recognition tag (`speechTag`). */
    val tag: String,
    /** Grammar languages, most specific first. */
    val langs: List<String>,
    val networkOn: Boolean = false,
    val stableMs: Int = STABLE_MS,
)

enum class StartOutcome { STARTED, ALREADY, LANGUAGE_UNAVAILABLE, NO_MICROPHONE }

/**
 * Listening, end to end (spec 4.7, 4.8): one recognition at a time on the chosen [SpeechEngine], partial results, early instant commands,
 * spoken stop and cancel, the confirmation number, and the discard of whatever the recogniser hears while Updraft is speaking.
 *
 * A request starts a run only as `Utterance.spoken` through [VoiceTargets.startRun]; there is no other call that starts anything. While a run
 * is on (or a confirmation is up) the microphone keeps listening for stop, cancel and the confirmation number; every other utterance is dropped.
 *
 * Everything is called from one thread (the main looper on the phone); the clock and the tick are given, so tests need no timers.
 */
class VoiceController(
    private val onDevice: SpeechEngine,
    private val network: SpeechEngine?,
    private val hub: AudioHub?,
    private val speaker: Speaker,
    private val earcons: EarconPlayer,
    private val perf: VoicePerf,
    private val targets: VoiceTargets,
    private val early: EarlyMatcher,
    private val settings: () -> VoiceSettings,
    private val ui: VoiceUi,
    private val clock: () -> Long = System::currentTimeMillis,
) : SpeechListener {
    @Volatile var listening: Boolean = false
        private set

    private var starting = false

    /** Listening is on or about to be (the wake word stays off the microphone meanwhile). */
    val busy: Boolean get() = listening || starting
    private var engine: SpeechEngine? = null
    private var sink: FrameSink? = null
    private var origin = ListenOrigin.ASK_MIC
    private var stable = StableText()
    private var guarding = false
    private var heldText: String? = null
    private var heldAt = 0L
    private var failures = 0
    private var ownMicRetried = false

    /**
     * Updraft spoke at some moment of the utterance the recogniser is hearing now. What it returns for that utterance is not the person's, however
     * late it arrives: the recogniser ends an utterance a second or so after the sound did, long after the speaker's own tail is over, and a barge-in
     * leaves no tail at all. The mark is cleared only when a new recognition starts ([relisten], [start]); see [heardOwnVoice].
     */
    private var tainted = false

    /** Results dropped because Updraft was speaking, for the tests and the diagnostics. */
    @Volatile var discarded: Int = 0
        private set

    /** The recognition ended (or did not start) with one of these. */
    @Volatile var lastError: SpeechError? = null
        private set

    private val continuous: Boolean get() = origin != ListenOrigin.ASK_MIC

    /** True when this utterance overlapped Updraft's own speech (now, or at any earlier look since the recognition began). */
    private fun heardOwnVoice(): Boolean {
        if (speaker.speaking()) tainted = true
        return tainted
    }

    // ----- start and stop -----

    fun start(origin: ListenOrigin): StartOutcome {
        if (listening || starting) return StartOutcome.ALREADY
        val s = settings()
        speaker.cancel(if (origin == ListenOrigin.WAKE_WORD) BargeIn.WAKE_WORD else BargeIn.MIC)
        perf.begin(VoiceStage.MIC_TO_LISTENING)
        val choice = EngineChooser.choose(onDevice, network, s.tag, s.networkOn)
        if (choice is EngineChoice.Unavailable) {
            earcons.play(Earcon.FAILED)
            ui.unavailable(choice.tag, choice.availability)
            perf.drop(VoiceStage.MIC_TO_LISTENING)
            return StartOutcome.LANGUAGE_UNAVAILABLE
        }
        val e = (choice as EngineChoice.Use).engine
        val sk = e.frameSink()
        if (hub != null) {
            if (sk != null) {
                if (!hub.open()) { earcons.play(Earcon.FAILED); ui.failed(SpeechError.DENIED); return StartOutcome.NO_MICROPHONE }
                hub.attach(sk, withPreRoll = origin.preRoll)
            } else {
                hub.release() // the recogniser opens the microphone itself: the slower path
            }
        }
        this.origin = origin
        engine = e
        sink = sk
        stable = StableText(s.stableMs)
        guarding = false
        heldText = null
        failures = 0
        ownMicRetried = false
        tainted = false
        starting = true
        e.start(s.tag, this)
        return StartOutcome.STARTED
    }

    /** The person ends listening (the mic again, Stop, the screen locked). Nothing more is run from what was said. */
    fun stopListening() {
        val wasOn = listening || starting
        teardown()
        if (wasOn) ui.listening(false)
    }

    /** Ends the input and takes what was heard as the final text (the mic pressed a second time). */
    fun finish() { if (listening) engine?.finish() }

    private fun teardown() {
        starting = false
        listening = false
        heldText = null
        engine?.cancel()
        sink?.let { hub?.detach(it) }
        sink = null
        engine = null
        hub?.release()
        stable.reset()
    }

    /** The run is over: listening that was only guarding a run (a one-shot mic) ends. */
    fun onRunEnded() {
        guarding = false
        if (listening && !continuous) stopListening()
    }

    /** The hub's source changes while Updraft speaks (echo cancellation). */
    fun onSpeaking(on: Boolean) { hub?.setSpeaking(on) }

    // ----- engine callbacks -----

    override fun onReady() {
        starting = false
        val first = !listening
        listening = true
        if (!first) return // a restart between utterances: no second earcon
        val own = engine?.frameSink() == null
        val ms = perf.end(VoiceStage.MIC_TO_LISTENING)
        if (own && ms != null) perf.record(VoiceStage.LISTEN_OWN_MIC, ms)
        earcons.play(Earcon.LISTENING)
        ui.listening(true)
    }

    override fun onPartial(text: String) {
        if (!listening && !starting) return
        val now = clock()
        ui.partial(text)
        val t = text.trim()
        if (t.isEmpty()) return
        stable.onResult("", t, false, now)
        val langs = settings().langs
        val ctl = SpokenControl.parse(t, langs)
        if (ctl != null) { control(ctl); return }
        if (heardOwnVoice()) {
            // Not the person's: it must not become the text the stable rule ends the utterance with either.
            discarded++
            stable.reset()
            heldText = null
            return
        }
        if (targets.running() || targets.confirmationPending()) return
        val d = early.decide(t, langs)
        if (d == null) { heldText = null; return }
        when (d.klass) {
            EarlyClass.NOW -> fire(d.text, now)
            EarlyClass.HOLD -> if (heldText != d.text) { heldText = d.text; heldAt = now }
        }
    }

    override fun onFinal(text: String) {
        if (!listening && !starting) return
        val t = text.trim()
        // The final text is the end of speech: if the stable rule has not fired, that is what ended it.
        stable.reset()
        heldText = null
        failures = 0
        handle(t, clock())
        afterUtterance()
    }

    override fun onError(error: SpeechError) {
        lastError = error
        if (error == SpeechError.AUDIO_SOURCE && (listening || starting)) {
            // The recogniser would not use the hub's audio: this is the slower path of the budget table. Let go of the microphone and start again.
            val e = engine
            if (e != null && e.frameSink() == null && !ownMicRetried) {
                ownMicRetried = true
                sink?.let { hub?.detach(it) }
                sink = null
                hub?.release()
                perf.begin(VoiceStage.MIC_TO_LISTENING)
                starting = true
                listening = false
                e.start(settings().tag, this)
                return
            }
        }
        val keepGoing = (continuous || guarding || targets.running() || targets.confirmationPending()) && (error == SpeechError.NO_MATCH || error == SpeechError.TIMEOUT)
        if (keepGoing && ++failures <= MAX_QUIET_RESTARTS) { relisten(); return }
        val fatal = error != SpeechError.NO_MATCH && error != SpeechError.TIMEOUT
        teardown()
        if (fatal) { earcons.play(Earcon.FAILED); ui.failed(error) } else earcons.play(Earcon.CLOSED)
        ui.listening(false)
    }

    // ----- the clock -----

    /** Called about every 50 ms while listening: the stable-text rule, and the early commands that wait for their partial to settle. */
    fun tick() {
        if (!listening) return
        val now = clock()
        if (heardOwnVoice()) {
            stable.reset()
            heldText = null
            // The speech (and its tail) is over, or was cut off: what the recogniser holds of it is thrown away with the recognition, and a new one
            // starts clean, so the person's next words are not lost with it.
            if (!speaker.speaking()) { engine?.cancel(); relisten(force = true) }
            return
        }
        val held = heldText
        if (held != null && now - heldAt >= early.holdMs && !targets.running() && !targets.confirmationPending()) {
            heldText = null
            fire(held, now)
            return
        }
        stable.poll(now)?.let { t ->
            engine?.cancel()
            stable.reset()
            heldText = null
            handle(t, now)
            afterUtterance(restartEngine = true)
        }
    }

    // ----- decisions -----

    private fun control(c: Spoken) {
        speaker.cancel(BargeIn.STOP_WORD)
        when (c) {
            Spoken.STOP -> targets.stop()
            Spoken.CANCEL -> if (targets.confirmationPending()) targets.cancelConfirmation() else if (targets.running()) targets.stop()
        }
        heldText = null
        stable.reset()
        earcons.play(Earcon.HEARD)
    }

    /** An early command: run the partial now, as the person's words, and ignore whatever the recogniser still says about it. */
    private fun fire(text: String, t0: Long) {
        stable.reset()
        heldText = null
        engine?.cancel()
        val ok = targets.startRun(Utterance.spoken(text))
        perf.record(VoiceStage.EARLY_DECISION_TO_ACTION, clock() - t0)
        if (ok) guarding = true
        earcons.play(if (ok) Earcon.HEARD else Earcon.FAILED)
        afterUtterance(restartEngine = true)
    }

    private fun handle(text: String, t0: Long) {
        if (text.isEmpty()) return
        val langs = settings().langs
        val ctl = SpokenControl.parse(text, langs)
        if (ctl != null) { control(ctl); return }
        if (heardOwnVoice()) { discarded++; return }
        if (targets.confirmationPending()) { targets.confirmVoice(text, langs); return }
        if (targets.running()) return
        val ok = targets.startRun(Utterance.spoken(text))
        perf.record(VoiceStage.END_OF_SPEECH_TO_FIRST_ACTION_INSTANT, clock() - t0)
        if (ok) guarding = true
        earcons.play(if (ok) Earcon.HEARD else Earcon.FAILED)
    }

    /** One utterance is done: listen again if this listening is continuous or a run still needs its stop word, else close the microphone. */
    private fun afterUtterance(restartEngine: Boolean = false) {
        if (continuous || guarding || targets.running() || targets.confirmationPending()) {
            if (restartEngine) relisten(force = true) else relisten()
        } else {
            teardown()
            earcons.play(Earcon.CLOSED)
            ui.listening(false)
        }
    }

    private fun relisten(force: Boolean = false) {
        val e = engine ?: return
        if (!listening && !force) return
        hub?.clearRing()
        sink?.let { hub?.attach(it, withPreRoll = false) }
        // A new recognition: it is tainted again at once if Updraft is still speaking.
        tainted = speaker.speaking()
        e.start(settings().tag, this)
    }

    companion object {
        const val MAX_QUIET_RESTARTS = 6
    }
}
