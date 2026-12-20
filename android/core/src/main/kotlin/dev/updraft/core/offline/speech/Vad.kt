package dev.updraft.core.offline.speech

/** A voice-activity model over frames of [FRAME_SAMPLES] samples at 16 kHz (Silero VAD's frame, 32 ms). The ONNX implementation is the runtime's. */
interface VadModel {
    /** The probability that [frame] holds speech. The model keeps its own state between frames; [reset] forgets it. */
    fun probability(frame: ShortArray): Float
    fun reset()

    companion object { const val FRAME_SAMPLES = 512; const val FRAME_MS = 32 }
}

sealed interface VadEvent {
    /** Speech began [atMs] after the start (already moved back by the padding). */
    data class Started(val atMs: Long) : VadEvent

    /** Speech ended: [forced] when the longest utterance was reached while the person was still speaking. */
    data class Ended(val atMs: Long, val forced: Boolean) : VadEvent
}

class EndPointConfig(
    val threshold: Float = 0.5f,
    /** A frame below this counts as silence once speech has started (hysteresis, so a breath inside a word does not end it). */
    val negThreshold: Float = 0.35f,
    val minSpeechMs: Int = 250,
    /** Silence this long ends the utterance. */
    val minSilenceMs: Int = 600,
    val padMs: Int = 120,
    /** Whisper takes 30 s at most. */
    val maxSpeechMs: Int = 30_000,
)

/**
 * End-pointing from per-frame speech probabilities (docs/NATIVE-APPS-SPEC.md 4.7): speech starts after [EndPointConfig.minSpeechMs] of frames above the
 * threshold and ends after [EndPointConfig.minSilenceMs] below the lower one. Pure state, no model: the Silero model only supplies the probabilities.
 */
class EndPointer(private val cfg: EndPointConfig = EndPointConfig()) {
    private var t = 0L
    private var speaking = false
    private var run = 0
    private var silent = 0
    private var startedAt = 0L

    val inSpeech: Boolean get() = speaking

    fun accept(p: Float): VadEvent? {
        t += VadModel.FRAME_MS
        if (!speaking) {
            run = if (p >= cfg.threshold) run + 1 else 0
            if (run * VadModel.FRAME_MS >= cfg.minSpeechMs) {
                speaking = true
                silent = 0
                startedAt = Math.max(0L, t - run * VadModel.FRAME_MS - cfg.padMs)
                run = 0
                return VadEvent.Started(startedAt)
            }
            return null
        }
        silent = if (p < cfg.negThreshold) silent + 1 else 0
        if (silent * VadModel.FRAME_MS >= cfg.minSilenceMs) return end(forced = false)
        if (t - startedAt >= cfg.maxSpeechMs) return end(forced = true)
        return null
    }

    private fun end(forced: Boolean): VadEvent {
        speaking = false
        run = 0
        val at = t - silent * VadModel.FRAME_MS + cfg.padMs
        silent = 0
        return VadEvent.Ended(Math.min(at, t), forced)
    }

    fun reset() { t = 0; speaking = false; run = 0; silent = 0; startedAt = 0 }
}

/** Cuts the hub's 80 ms frames (1280 samples) into the VAD's 512-sample frames, and keeps what is left over for the next call. */
class Rechunker(private val size: Int = VadModel.FRAME_SAMPLES) {
    private var rest = ShortArray(0)

    fun feed(frame: ShortArray): List<ShortArray> {
        val all = rest + frame
        val out = ArrayList<ShortArray>()
        var i = 0
        while (all.size - i >= size) { out.add(all.copyOfRange(i, i + size)); i += size }
        rest = all.copyOfRange(i, all.size)
        return out
    }

    fun reset() { rest = ShortArray(0) }
}

/**
 * The offline recogniser (the `WhisperPack` engine of spec 4.7) as far as it can be built without a runtime: frames in, a transcript out when the VAD says the
 * utterance ended. Audio is kept in memory only, for the one utterance, and dropped with it. The two models behind [vad] and [net] are the runtime's.
 */
class WhisperPack(private val vad: VadModel, private val net: WhisperNetwork, private val decoder: WhisperDecoder, cfg: EndPointConfig = EndPointConfig()) {
    private val pointer = EndPointer(cfg)
    private val chunker = Rechunker()
    private val utterance = ArrayList<ShortArray>()
    private val preRoll = ArrayDeque<ShortArray>()
    // The start is only known after minSpeechMs of speech: the frames before it (and the padding) come from this ring, not from the lost past.
    private val padFrames = (cfg.minSpeechMs + cfg.padMs) / VadModel.FRAME_MS + 1

    /** Feeds one frame of the hub. Returns the transcript when the utterance that this frame ended has been decoded, else null. */
    fun accept(frame: ShortArray, language: String? = null): String? {
        var text: String? = null
        for (f in chunker.feed(frame)) {
            when (val e = pointer.accept(vad.probability(f))) {
                is VadEvent.Started -> { utterance.clear(); utterance.addAll(preRoll); utterance.add(f) }
                is VadEvent.Ended -> { utterance.add(f); text = transcribe(language) }
                null -> if (pointer.inSpeech) utterance.add(f)
            }
            if (!pointer.inSpeech) { preRoll.addLast(f); while (preRoll.size > padFrames) preRoll.removeFirst() }
        }
        return text
    }

    private fun transcribe(language: String?): String {
        val pcm = ShortArray(utterance.sumOf { it.size })
        var o = 0
        for (f in utterance) { f.copyInto(pcm, o); o += f.size }
        utterance.clear()
        vad.reset()
        pointer.reset()
        net.encode(LogMel.fromPcm16(pcm))
        return decoder.decode(net, language)
    }

    /** Drops what was heard without decoding it (Stop, a new task, the service going away). */
    fun cancel() { utterance.clear(); preRoll.clear(); chunker.reset(); pointer.reset(); vad.reset() }
}
