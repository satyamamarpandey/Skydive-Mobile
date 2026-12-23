package dev.updraft.core.voice

import dev.updraft.core.agent.Utterance
import dev.updraft.core.confirm.ConfirmationController
import dev.updraft.core.instant.InstantMatcher

/** A microphone that hands out scripted samples, then reports the end. */
class ScriptSource(var canOpen: Boolean = true) : AudioSource {
    val opened = ArrayList<MicSource>()
    var closes = 0
    private val queue = ArrayDeque<Short>()

    fun feed(frames: Int, value: Short = 1) { repeat(frames * FRAME_SAMPLES) { queue.addLast(value) } }
    fun feedSamples(n: Int, value: Short = 1) { repeat(n) { queue.addLast(value) } }

    override fun open(source: MicSource): Boolean { if (!canOpen) return false; opened.add(source); return true }
    override fun read(buf: ShortArray): Int {
        if (queue.isEmpty()) return -1
        val n = minOf(buf.size, queue.size)
        for (i in 0 until n) buf[i] = queue.removeFirst()
        return n
    }
    override fun close() { closes++ }
}

class CountingSink(override val kind: SinkKind) : FrameSink {
    val frames = ArrayList<Long>()
    val firstSamples = ArrayList<Short>()
    override fun onFrame(frame: ShortArray, atMs: Long) { frames.add(atMs); firstSamples.add(frame[0]) }
}

class FakeEngine(
    override val id: EngineId = EngineId.PLATFORM_ON_DEVICE,
    var sink: FrameSink? = CountingSink(SinkKind.RECOGNISER),
    var available: Availability = Availability.AVAILABLE,
    override val usesNetwork: Boolean = false,
) : SpeechEngine {
    var listener: SpeechListener? = null
    var starts = 0
    var cancels = 0
    var finishes = 0
    val tags = ArrayList<String>()
    override fun frameSink(): FrameSink? = sink
    override fun availability(tag: String): Availability = available
    override fun start(tag: String, listener: SpeechListener) { starts++; tags.add(tag); this.listener = listener }
    override fun finish() { finishes++ }
    override fun cancel() { cancels++ }

    fun ready() = listener!!.onReady()
    fun partial(t: String) = listener!!.onPartial(t)
    fun final(t: String) = listener!!.onFinal(t)
    fun error(e: SpeechError) = listener!!.onError(e)
}

class FakeTts(var voices: List<VoiceInfo> = listOf(VoiceInfo("en-us-x-local", "en-US", true), VoiceInfo("de-de", "de-DE", true))) : TtsEngine {
    class Said(val chunk: String, val voice: VoiceInfo?, val lang: String, val rate: Double, val token: Long)
    val said = ArrayList<Said>()
    var stops = 0
    private var l: TtsListener? = null
    override fun voices(): List<VoiceInfo> = voices
    override fun speak(chunk: String, voice: VoiceInfo?, lang: String, rate: Double, token: Long) { said.add(Said(chunk, voice, lang, rate, token)) }
    override fun stop() { stops++ }
    override fun setListener(listener: TtsListener) { l = listener }
    fun start(i: Int) = l!!.onStart(said[i].token)
    fun done(i: Int, ok: Boolean = true) = l!!.onDone(said[i].token, ok)
    fun doneAll() { for (i in said.indices) done(i) }
}

class Clock(var now: Long = 1_000) : () -> Long { override fun invoke(): Long = now }

class FakeTargets : VoiceTargets {
    var running = false
    var pending = false
    var canStart = true
    var dictating = false
    val runs = ArrayList<Utterance>()
    val confirmed = ArrayList<String>()
    var stops = 0
    var cancels = 0
    override fun running() = running
    override fun confirmationPending() = pending
    override fun confirmVoice(text: String, langs: List<String>?): ConfirmationController.VoiceResult { confirmed.add(text); return ConfirmationController.VoiceResult.NONE }
    override fun cancelConfirmation(): Boolean { cancels++; val was = pending; pending = false; return was }
    override fun stop() { stops++; running = false }
    override fun startRun(u: Utterance): Boolean { if (!canStart) return false; runs.add(u); return true }
    override fun dictating(): Boolean = dictating
}

class RecordingEarcons : EarconPlayer {
    val played = ArrayList<Earcon>()
    override fun play(e: Earcon) { played.add(e) }
}

class RecordingUi : VoiceUi {
    val listeningStates = ArrayList<Boolean>()
    val partials = ArrayList<String>()
    val unavailable = ArrayList<String>()
    val failures = ArrayList<SpeechError>()
    override fun listening(on: Boolean) { listeningStates.add(on) }
    override fun partial(text: String) { partials.add(text) }
    override fun unavailable(tag: String, availability: Availability) { unavailable.add(tag) }
    override fun failed(error: SpeechError) { failures.add(error) }
}

/** A controller with every port a fake. */
class VoiceRig(
    val engine: FakeEngine = FakeEngine(),
    val network: FakeEngine? = null,
    val hubSource: ScriptSource = ScriptSource(),
    val settings: VoiceSettings = VoiceSettings("en-US", listOf("en-US")),
) {
    val clock = Clock()
    val perf = VoicePerf(clock = clock)
    val tts = FakeTts()
    val hub = AudioHub(hubSource, clock)
    var speakingChanges = ArrayList<Boolean>()
    val speaker = Speaker(tts, lang = { "en-US" }, clock = clock, perf = perf, onSpeaking = { speakingChanges.add(it) })
    val earcons = RecordingEarcons()
    val targets = FakeTargets()
    val ui = RecordingUi()
    val early = EarlyMatcher(InstantMatcher(clock))
    val controller = VoiceController(engine, network, hub, speaker, earcons, perf, targets, early, { settings }, ui, clock)

    /** Starts listening and has the recogniser report ready. */
    fun listen(origin: ListenOrigin = ListenOrigin.ASK_MIC): StartOutcome {
        val r = controller.start(origin)
        if (r == StartOutcome.STARTED) engine.ready()
        return r
    }

    fun speak(text: String = "Do you want to send this message") { speaker.speak(SpokenText.catalog(text)) }
}
