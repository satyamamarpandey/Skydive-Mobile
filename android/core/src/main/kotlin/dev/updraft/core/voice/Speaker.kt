package dev.updraft.core.voice

/**
 * What may be spoken (spec 4.8): the `say` text of a run (600 characters), fixed catalog strings, and the screen read aloud at the person's own request
 * (`read`, docs/PHONE-COVERAGE-SPEC.md 5.9: 1,200 characters). There is no other way to make one.
 */
class SpokenText private constructor(val text: String, val fromScreenTable: Boolean) {
    override fun toString(): String = "SpokenText(${text.length})"

    companion object {
        const val SAY_MAX = 600

        /** One part of a screen read aloud (`read`). */
        const val SCREEN_MAX = 1200

        /** The `say` text of the agent. It may repeat things the model read from the screen, so it is spoken only when the app in front allows `read`. */
        fun say(text: String): SpokenText = SpokenText(text.take(SAY_MAX), true)

        /**
         * Text of the screen in front that the person asked to hear (the `read` command): spoken only when the app in front allows `read`, like [say]. The third maker
         * (5.9, an amendment of 4.8): called from the `read` path of the app only, and a source scan checks that.
         */
        fun screen(text: String): SpokenText = SpokenText(text.take(SCREEN_MAX), true)

        /** A catalog string of the app (a prompt, a status word). It holds nothing from the screen. */
        fun catalog(text: String): SpokenText = SpokenText(text.take(SAY_MAX), false)
    }
}

/** Why speech was cut off (spec 4.8): the list of barge-in causes. */
enum class BargeIn { WAKE_WORD, MIC, STOP_WORD, TOUCH, STOP, NEW_TASK, PAUSE }

interface TtsListener {
    fun onStart(token: Long)
    fun onDone(token: Long, ok: Boolean)
}

/** Platform text-to-speech. The Android implementation is `TextToSpeech`; tests use a fake that completes chunks by hand. */
interface TtsEngine {
    fun voices(): List<VoiceInfo>

    /** Queues one chunk after what is already queued. */
    fun speak(chunk: String, voice: VoiceInfo?, lang: String, rate: Double, token: Long)

    /** Stops what is speaking and empties the queue. */
    fun stop()

    fun setListener(listener: TtsListener)
}

data class SpeakResult(val spoken: Boolean, val chunks: Int = 0, val reason: String = "")

/**
 * The ported `Speaker` (js/voice.js): sentences in order ([chunkText]), a voice for the chosen language or text only, rate 0.5 to 2. [speaking] is
 * what the recogniser's own-speech discard asks: true while chunks are queued or playing and for [tailMs] after the last one ends (the echo of
 * the room). A barge-in ([cancel]) stops at once and leaves no tail.
 */
class Speaker(
    private val tts: TtsEngine,
    private val lang: () -> String,
    private val rate: () -> Double = { 1.0 },
    private val clock: () -> Long = System::currentTimeMillis,
    private val splitter: SentenceSplitter = JdkSentences,
    val tailMs: Long = TAIL_MS,
    private val perf: VoicePerf? = null,
    /** Told when speech starts or ends, so the hub can switch the microphone source (echo cancellation). */
    private val onSpeaking: (Boolean) -> Unit = {},
) : TtsListener {
    private val pending = LinkedHashSet<Long>()
    private var nextToken = 1L
    private var endedAt = Long.MIN_VALUE
    private var announced = false
    private var requestedAt = -1L

    @Volatile var lastBarge: BargeIn? = null
        private set

    @Volatile var bargeIns: Int = 0
        private set

    /** The text of the chunks queued now (for the controller's own-speech check); never logged. */
    @Volatile var current: String = ""
        private set

    init { tts.setListener(this) }

    @Synchronized
    fun speaking(): Boolean = pending.isNotEmpty() || (endedAt != Long.MIN_VALUE && clock() - endedAt < tailMs)

    @Synchronized
    fun speak(text: SpokenText, readAllowed: Boolean = true): SpeakResult {
        if (text.fromScreenTable && !readAllowed) return SpeakResult(false, reason = "read-off")
        if (text.text.isBlank()) return SpeakResult(false, reason = "none")
        val tag = lang()
        val voice = pickVoice(tts.voices(), tag) ?: return SpeakResult(false, reason = "no-voice")
        val chunks = chunkText(text.text, tag, splitter = splitter)
        if (chunks.isEmpty()) return SpeakResult(false, reason = "none")
        val r = (rate().takeIf { it.isFinite() } ?: 1.0).coerceIn(0.5, 2.0)
        if (pending.isEmpty()) requestedAt = clock()
        for (c in chunks) {
            val token = nextToken++
            pending.add(token)
            tts.speak(c, voice, voice.lang, r, token)
        }
        current = (if (current.isEmpty()) "" else "$current ") + chunks.joinToString(" ")
        setSpeaking(true)
        return SpeakResult(true, chunks.size)
    }

    /** Barge-in: speech stops now (wake word, the mic, "stop", a touch, Stop, a new task, a pause). Safe when nothing is speaking. */
    @Synchronized
    fun cancel(reason: BargeIn) {
        val was = pending.isNotEmpty()
        pending.clear()
        current = ""
        endedAt = Long.MIN_VALUE
        try { tts.stop() } catch (_: Exception) { /* nothing speaking */ }
        if (was) { lastBarge = reason; bargeIns++ }
        setSpeaking(false)
    }

    @Synchronized
    override fun onStart(token: Long) {
        if (requestedAt >= 0 && token in pending) { perf?.record(VoiceStage.SPEAK_TO_FIRST_AUDIO, clock() - requestedAt); requestedAt = -1 }
    }

    @Synchronized
    override fun onDone(token: Long, ok: Boolean) {
        if (!pending.remove(token)) return // a chunk of speech that was cancelled
        if (pending.isEmpty()) {
            endedAt = clock()
            current = ""
            setSpeaking(false)
        }
    }

    private fun setSpeaking(on: Boolean) {
        if (announced == on) return
        announced = on
        onSpeaking(on)
    }

    companion object {
        const val TAIL_MS = 300L
    }
}
