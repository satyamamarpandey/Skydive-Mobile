package dev.updraft.core.voice

import dev.updraft.core.agent.RunPrelude
import dev.updraft.core.agent.Utterance
import dev.updraft.core.confirm.ConfirmationController
import dev.updraft.core.instant.grammarOrder
import dev.updraft.core.overlay.NumberCommand
import dev.updraft.core.overlay.NumberCommands
import dev.updraft.core.voice.stream.CaptionView
import dev.updraft.core.voice.stream.ClauseStream
import dev.updraft.core.voice.stream.NumberHit
import dev.updraft.core.voice.stream.StreamApp
import dev.updraft.core.voice.stream.StreamConfig
import dev.updraft.core.voice.stream.StreamEvent
import dev.updraft.core.voice.stream.StreamFlavor
import dev.updraft.core.voice.stream.StreamInput
import dev.updraft.core.voice.stream.StreamWorld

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

    /**
     * The tail of a sentence whose first parts already ran (docs/REALTIME-VOICE-SPEC.md 6.3, phase A-S4): [u] is the whole final sentence, [prelude] what was done.
     * The host passes it to the planner of the `full` flavor and nowhere else. The default knows no prelude.
     */
    fun startRun(u: Utterance, prelude: RunPrelude?): Boolean = startRun(u)

    /**
     * Starts one clause of a sentence (REALTIME-VOICE-SPEC 6.3). [streamed] means the sentence is still being spoken: only the instant path may run, and
     * a verdict that is not plain `run` ends the clause as deferred, with no pill and no refusal on record. [ended] reports `(deferred, ok)` once, from any
     * thread, when the clause is over (the host must not call it before this returns). The default knows no streaming: a streamed clause is deferred, and
     * a clause at the final is an ordinary run that [VoiceController.onRunEnded] ends.
     */
    fun startClause(u: Utterance, streamed: Boolean, ended: (deferred: Boolean, ok: Boolean) -> Unit): ClauseStart =
        if (streamed) ClauseStart.DEFERRED else if (startRun(u)) ClauseStart.STARTED else ClauseStart.FAILED

    /** True when [startClause] reports the end of every clause it started through `ended`; otherwise a clause ends with [VoiceController.onRunEnded]. */
    val reportsClauseEnd: Boolean get() = false

    /**
     * R12: why a run could not start now besides a pending confirmation and a run of another origin ("service": the service is not in a state that
     * allows one; "latch": the account `ActionHold`; "call": the phone is in a call). Null when nothing holds. While it is not null nothing is committed
     * before the final and the final is dropped.
     */
    fun holdReason(): String? = null

    /**
     * True while a dictation is open (docs/PHONE-COVERAGE-SPEC.md 5.6): what is said is the person's text. The voice code then runs no early command and no clause of the
     * streaming layer (a dictated sentence may begin with "back"), keeps listening, and hands every finished sentence to [startRun] whole. Stop and cancel still win.
     */
    fun dictating(): Boolean = false
}

/** What starting a clause came to. [STARTED] means accepted: the verdict (deferred or not) and the end come through `ended`. */
enum class ClauseStart { STARTED, DEFERRED, FAILED }

/** What the screens see of listening. Calls come from the controller's thread. */
interface VoiceUi {
    fun listening(on: Boolean)
    fun partial(text: String)
    fun unavailable(tag: String, availability: Availability)
    fun failed(error: SpeechError)

    /** The state of section 8 of the real-time spec: LISTENING, HEARING, ACTING, THINKING, CONFIRM, SPEAKING or OFF. Streaming only. */
    fun state(state: String) {}

    /** The live caption (shown, never stored or logged), or null when there is none. Streaming only. */
    fun caption(view: CaptionView?) {}

    /** A clause was committed before the end of the sentence: the haptic tick. */
    fun tick() {}

    /** A short notice about what happened to a part of the sentence. */
    fun note(note: StreamNote) {}

    /** The part of the sentence that is not a local command (`play` has no planner): shown, never spoken. [done] are the lines that did run. */
    fun notUnderstood(text: String, done: List<String>, refer: Boolean) {}

    /** A sentence could not be taken because the service, the account or a call holds ([reason], as R12 names it): the person is told why, never left with a tone alone. */
    fun held(reason: String) {}
}

/** The notices of the live caption. They carry no text. */
enum class StreamNote { REVISED_AFTER_RUN, CLAUSE_FAILED, LOW_CONFIDENCE, BUSY }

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
    /** The streaming layer (REALTIME-VOICE-SPEC): off is exactly the earlier behaviour. */
    val stream: Boolean = false,
    /** Tier B: an `open` clause that is closed by a boundary and seen twice may run before the sentence ends (owner decision: on). */
    val earlyOpen: Boolean = true,
    /** The `play` flavor has no tail task and no planner. */
    val play: Boolean = false,
    /** The optional 40 ms tone when a clause commits before the end of the sentence (off by default; the haptic is the default cue). */
    val tickTone: Boolean = false,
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
    /** The apps the person permitted, for tier B: the name of an `open` clause must resolve to exactly one that is permitted and not sensitive. */
    private val streamApps: () -> List<StreamApp> = { emptyList() },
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
        beginStream(s)
        starting = true
        e.start(s.tag, newListener())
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
        endStream()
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
        if (cs != null) { streamRunEnded(); return }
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
        if (cs != null && !targets.dictating()) { streamPartial(text); return }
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
        if (targets.dictating()) return // 5.6: the words are text; no early command, however much of one they look like
        val d = early.decide(t, langs)
        if (d == null) { heldText = null; return }
        when (d.klass) {
            EarlyClass.NOW -> fire(d.text, now)
            EarlyClass.HOLD -> if (heldText != d.text) { heldText = d.text; heldAt = now }
        }
    }

    override fun onFinal(text: String) {
        if (!listening && !starting) return
        if (cs != null && !targets.dictating()) { streamFinal(text); return }
        val t = text.trim()
        // The final text is the end of speech: if the stable rule has not fired, that is what ended it.
        stable.reset()
        heldText = null
        failures = 0
        handle(t, clock())
        if (cs != null) streamRestart() // a dictation under the streaming layer: the layer saw none of the sentence, so it starts clean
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
                e.start(settings().tag, newListener())
                return
            }
        }
        val keepGoing = (continuous || guarding || targets.running() || targets.confirmationPending() || targets.dictating()) && (error == SpeechError.NO_MATCH || error == SpeechError.TIMEOUT)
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
            if (!speaker.speaking()) { engine?.cancel(); relisten(force = true); streamRestart() }
            if (cs != null) streamTick(now)
            return
        }
        if (cs != null) { streamTick(now); return }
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
        cs?.let { guarding = !it.idle } // streaming: the microphone is held only while something of the sentence is queued or running
        if (continuous || guarding || targets.running() || targets.confirmationPending() || targets.dictating()) {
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
        e.start(settings().tag, newListener())
    }


    // ----- the streaming layer (docs/REALTIME-VOICE-SPEC.md): the driver of ClauseStream -----
    //
    // ClauseStream is pure: it holds nothing that can act. This is the driver. It turns the recogniser's results and the clock into inputs, and the layer's
    // events into the calls that exist already: `targets.startClause` / `startRun` (the one door, with `Utterance.spoken` of a raw span of the person's own
    // words, R11), `control` (stop and cancel), the confirmation answer, the earcons and the screen. With `VoiceSettings.stream` off none of it exists.

    private enum class Cause { PARTIAL, FINAL, TICK, RUN, NONE }

    private var cs: ClauseStream? = null
    private var recId = 0
    private var csRec = 0
    private var lastSpoke = false
    private var lastHold: String? = null
    private var pendingClause: Int? = null
    private var pendingToken = 0L
    private var clauseSeq = 0L
    private var clauseSince = 0L
    private var endViaRunEnded = false
    private var pendingTail = false
    private var tailSince = 0L
    private var captionKey = ""

    /** Results of a retired recognition that were dropped at the engine boundary (R10), for the tests and the diagnostics. */
    @Volatile var staleDropped: Int = 0
        private set

    /** True while the streaming layer drives this listening. */
    val streaming: Boolean get() = cs != null

    private fun beginStream(s: VoiceSettings) {
        cs = null
        pendingClause = null
        pendingTail = false
        lastSpoke = false
        lastHold = null
        captionKey = ""
        if (!s.stream) return
        val config = StreamConfig(stream = true, earlyOpen = s.earlyOpen, stableMs = s.stableMs.toLong())
        val world = StreamWorld(apps = streamApps(), numbers = numbersHook(s.langs))
        val c = ClauseStream(s.langs, if (s.play) StreamFlavor.PLAY else StreamFlavor.FULL, config, world, STREAM_KINDS)
        c.feed(StreamInput.Listen(clock()))
        csRec = c.rec
        cs = c
    }

    private fun endStream() {
        val c = cs ?: return
        c.feed(StreamInput.StopListening(clock()))
        cs = null
        recId++ // whatever the retired recognition still says is dropped
        pendingClause = null
        pendingTail = false
        ui.caption(null)
        ui.state("OFF")
    }

    /** "show numbers", "hide numbers" and "click N" for the layer: the platform's own matcher, on the folded span. "confirm N" is never a clause. */
    private fun numbersHook(langs: List<String>): (String) -> NumberHit? = { f ->
        when (val n = NumberCommands.parse(f, langs)) {
            NumberCommand.ShowNumbers -> NumberHit("numbers", "numbers on", "numbers off")
            NumberCommand.HideNumbers -> NumberHit("numbers", "numbers off", "numbers on")
            is NumberCommand.Click -> NumberHit("click", "click ${n.n}")
            else -> null
        }
    }

    /** The listener for one recognition. With streaming each has an id and a result of a retired one is dropped before anything reads it (R10). */
    private fun newListener(): SpeechListener = if (cs == null) this else RecListener(++recId)

    private inner class RecListener(private val id: Int) : SpeechListener {
        private fun live(): Boolean = id == recId
        override fun onReady() { if (live()) this@VoiceController.onReady() }
        override fun onPartial(text: String) { if (live()) this@VoiceController.onPartial(text) else staleDropped++ }
        override fun onFinal(text: String) { if (live()) this@VoiceController.onFinal(text) else staleDropped++ }
        override fun onError(error: SpeechError) { if (live()) this@VoiceController.onError(error) }
    }

    /** R12: why a run could not start now; a pending confirmation first, then the service's own reasons, then a run of another origin. */
    private fun holdWanted(): String? = when {
        targets.confirmationPending() -> "confirm"
        else -> targets.holdReason() ?: if (targets.running() && pendingClause == null && !pendingTail) "run" else null
    }

    /** Feeds the facts the layer cannot see (Updraft's own speech, R4; the holds, R12), then the input itself; returns every event, in order. */
    private fun feedStream(make: (Long) -> StreamInput): List<StreamEvent> {
        val c = cs ?: return emptyList()
        val now = clock()
        val out = ArrayList<StreamEvent>()
        val sp = speaker.speaking()
        if (sp || sp != lastSpoke) { lastSpoke = sp; out += c.feed(StreamInput.Speaking(now, sp)) }
        val hold = holdWanted()
        if (hold != lastHold) { lastHold = hold; out += c.feed(StreamInput.Hold(now, hold != null, hold)) }
        out += c.feed(make(now))
        return out
    }

    /** Applies events; a follow-up input (a deferral, a failure) is fed back and its events applied in turn. Returns all that were applied. */
    private fun drive(first: List<StreamEvent>, cause: Cause): List<StreamEvent> {
        val c = cs ?: return emptyList()
        val all = ArrayList<StreamEvent>()
        val queue = ArrayDeque(first)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < MAX_DRIVE_STEPS) {
            val e = queue.removeFirst()
            all.add(e)
            val follow = handle(e)
            if (follow != null) queue.addAll(c.feed(follow(clock())))
        }
        if (cs === c && c.rec != csRec) { // the layer ended this recognition (R10): cancel it and start a new one, as `handle` always did
            csRec = c.rec
            when (cause) {
                Cause.TICK -> { engine?.cancel(); afterUtterance(restartEngine = true) }
                Cause.PARTIAL -> { engine?.cancel(); relisten(force = true) }
                else -> Unit
            }
        }
        if (cs === c) showCaption(c)
        return all
    }

    private fun showCaption(c: ClauseStream) {
        val v = c.caption()
        val key = if (v == null) "" else v.text + v.clauses.joinToString("|") { "${it.start},${it.end},${it.status}" }
        if (key == captionKey) return
        captionKey = key
        ui.caption(v)
    }

    private fun handle(e: StreamEvent): ((Long) -> StreamInput)? {
        when (e) {
            is StreamEvent.State -> ui.state(e.s)
            is StreamEvent.Commit -> return commit(e)
            is StreamEvent.Tail -> return tail(e)
            is StreamEvent.NotUnderstood -> {
                // `play`: nothing of the sentence ran and it is no local command at all ("run Tidy", "save what I just did as Reader", "take a screenshot",
                // or a request nothing here can do). It is the person's own request as a whole, so it goes through the one door as a sentence said with
                // streaming off would (R11: a raw span of their words), where a spoken workflow or screenshot starts and anything else is answered in
                // words by the host. Only when that door is shut is the not-understood answer given here.
                if (e.done.isEmpty() && !e.refer && targets.startRun(Utterance.spoken(e.text))) {
                    guarding = true
                    earcons.play(Earcon.HEARD)
                } else {
                    ui.notUnderstood(e.text, e.done, e.refer)
                    earcons.play(Earcon.FAILED)
                }
            }
            is StreamEvent.Control -> {
                control(if (e.c == "stop") Spoken.STOP else Spoken.CANCEL)
                pendingClause = null
                pendingTail = false
            }
            is StreamEvent.Final -> {
                if (e.lowConfidence) ui.note(StreamNote.LOW_CONFIDENCE)
                if (e.via == "stable") engine?.cancel() // R10: the recognition ends with the utterance
                // A confirmation is up: the sentence is the answer ("confirm 47"), never a command (it is not a clause, and nothing commits while it is up).
                if (lastHold == "confirm" && e.text.isNotEmpty()) targets.confirmVoice(e.text, settings().langs)
            }
            is StreamEvent.Drop -> when (e.why) {
                "tainted" -> discarded++
                "busy" -> ui.note(StreamNote.BUSY)
                // The sentence could not be taken: a run of another origin is going (silent, as it always was), or the service, the account or a call holds (said, as a start that failed is)
                "held" -> if (lastHold != null && lastHold != "confirm" && lastHold != "run") { earcons.play(Earcon.FAILED); ui.held(lastHold!!) }
            }
            is StreamEvent.RevisedAfterRun -> { perf.record(VoiceStage.REVISED_AFTER_RUN, 1); ui.note(StreamNote.REVISED_AFTER_RUN) }
            is StreamEvent.Cancel -> if (e.why == "failed") ui.note(StreamNote.CLAUSE_FAILED)
            else -> Unit
        }
        return null
    }

    /** A clause of the sentence: one start through the door that exists, with the person's own words (a raw span of the transcript, R11). */
    private fun commit(e: StreamEvent.Commit): ((Long) -> StreamInput)? {
        val t0 = clock()
        val streamed = e.phase == "partial"
        val token = ++clauseSeq
        pendingToken = token
        val r = targets.startClause(Utterance.spoken(e.text), streamed) { deferred, ok -> clauseEnded(token, deferred, ok) }
        perf.record(VoiceStage.STREAM_COMMIT_TO_START, clock() - t0)
        return when (r) {
            ClauseStart.STARTED -> {
                pendingClause = e.id
                clauseSince = t0
                endViaRunEnded = !targets.reportsClauseEnd
                guarding = true
                if (streamed) { ui.tick(); if (settings().tickTone) earcons.play(Earcon.TICK) } else earcons.play(Earcon.HEARD)
                null
            }
            ClauseStart.DEFERRED -> { pendingClause = null; { t -> StreamInput.Deferred(t, e.id) } }
            ClauseStart.FAILED -> { pendingClause = null; earcons.play(Earcon.FAILED); { t -> StreamInput.Done(t, e.id, false) } }
        }
    }

    /**
     * The first part that is not a local command, to the planner (`full`). Its task is the whole final sentence, the person's own words, so the cross-app rule
     * means what it always meant. When clauses ran before it, the planner is also told what was done ([RunPrelude], REALTIME-VOICE-SPEC 6.2 and 6.3) so that it
     * carries on from there and does not start over; nothing stands before a first tail, so that run is exactly today's.
     */
    private fun tail(e: StreamEvent.Tail): ((Long) -> StreamInput)? {
        val prelude = if (e.first || e.prelude.isEmpty()) null else RunPrelude(e.prelude)
        val ok = targets.startRun(Utterance.spoken(e.task), prelude)
        if (ok) {
            pendingTail = true
            tailSince = clock()
            guarding = true
            earcons.play(Earcon.HEARD)
            return null
        }
        earcons.play(Earcon.FAILED)
        return { t -> StreamInput.TailDone(t, false) }
    }

    private fun streamPartial(text: String) {
        val c = cs ?: return
        ui.partial(text)
        val t = text.trim()
        if (t.isEmpty()) return
        heardOwnVoice() // the recognition is Updraft's own the moment it spoke
        drive(feedStream { StreamInput.Partial(it, wordsFor(t), rec = c.rec) }, Cause.PARTIAL)
    }

    /**
     * Stop and cancel keep the form they always had: the whole utterance, polite words dropped, in 14 languages ([SpokenControl]). The layer reads the
     * same words from its own data, but a language written without spaces cannot drop a polite word it cannot see, so when [SpokenControl] says stop or
     * cancel the layer is handed that one control word instead of the sentence (R5: no state may make stop weaker). It is an input of the layer, never
     * an utterance, a clause or a command.
     */
    private fun wordsFor(t: String): String = when (SpokenControl.parse(t, settings().langs)) {
        Spoken.STOP -> "stop"
        Spoken.CANCEL -> "cancel"
        null -> t
    }

    private fun streamFinal(text: String) {
        val c = cs ?: return
        failures = 0
        val t = text.trim()
        heardOwnVoice()
        val evs = drive(feedStream { StreamInput.Final(it, wordsFor(t), rec = c.rec) }, Cause.FINAL)
        // While something runs the layer drops a sentence as busy; a pending confirmation still reads it ("confirm 47"), as it always did.
        if (lastHold == "confirm" && t.isNotEmpty() && evs.any { it is StreamEvent.Drop && it.why == "busy" }) targets.confirmVoice(t, settings().langs)
        afterUtterance()
    }

    private fun streamTick(now: Long) {
        drive(feedStream { StreamInput.Tick(it) }, Cause.TICK)
        // A host that never reported the end of a clause must not hold the sentence for ever.
        if (pendingClause != null && now - clauseSince > CLAUSE_TIMEOUT_MS) clauseEnded(pendingToken, false, false)
        if (pendingTail && now - tailSince > TAIL_GRACE_MS && !targets.running() && !targets.confirmationPending()) streamRunEnded()
    }

    private fun streamRestart() {
        drive(feedStream { StreamInput.Restart(it) }, Cause.NONE)
    }

    /** A run ended with no word of its outcome ([onRunEnded]): a clause of a host that does not report ends, or the tail. */
    private fun streamRunEnded() {
        val c = cs ?: return
        if (pendingClause != null) {
            if (endViaRunEnded) clauseEnded(pendingToken, false, true)
            return // otherwise its own report follows
        }
        if (pendingTail) {
            pendingTail = false
            drive(feedStream { StreamInput.TailDone(it, true) }, Cause.RUN)
        }
        streamIdleCheck(c)
    }

    /** The clause started with [token] is over: [deferred] (the gate wanted a confirmation or refused, nothing happened) or it ran with [ok]. */
    private fun clauseEnded(token: Long, deferred: Boolean, ok: Boolean) {
        val c = cs ?: return
        if (token != pendingToken) return
        val id = pendingClause ?: return
        pendingClause = null
        drive(feedStream { if (deferred) StreamInput.Deferred(it, id) else StreamInput.Done(it, id, ok) }, Cause.RUN)
        if (!deferred && !ok) earcons.play(Earcon.FAILED)
        streamIdleCheck(c)
    }

    /** One-shot listening closes when nothing of the sentence is left to do and nobody is speaking. */
    private fun streamIdleCheck(c: ClauseStream) {
        if (cs !== c || !c.idle || c.inUtterance) return
        guarding = false
        if (listening && !continuous) stopListening()
    }

    companion object {
        const val MAX_QUIET_RESTARTS = 6
        const val CLAUSE_TIMEOUT_MS = 8_000L
        const val TAIL_GRACE_MS = 3_000L
        private const val MAX_DRIVE_STEPS = 400

        /** The kinds the instant matcher names that the streaming layer may classify. `undo` is not among them: no matcher of the three platforms knows it yet. */
        val STREAM_KINDS = setOf("scroll", "page", "again", "clear", "back", "home", "open", "type", "press", "numbers", "click")
    }
}
