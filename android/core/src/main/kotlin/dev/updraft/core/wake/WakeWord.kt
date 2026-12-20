package dev.updraft.core.wake

import dev.updraft.core.voice.FRAME_SAMPLES
import dev.updraft.core.voice.FrameSink
import dev.updraft.core.voice.SinkKind

/**
 * The wake-word engine seam (docs/NATIVE-APPS-SPEC.md 4.7): the openWakeWord pipeline (mel-spectrogram model, speech-embedding model, phrase
 * head) behind one small interface, so a different engine can replace it without touching a caller. An engine only scores audio. It has no way to
 * carry text, start a run or touch the phone: a detection is a number, and what happens next is [WakeController]'s one decision (open listening).
 *
 * Phase A11 ships the interface and everything around it; no engine implementation exists yet because no model does (the ready-made phrase models
 * are CC BY-NC-SA and must not ship; the owner trains "Hey Updraft"). An engine is built only from a [WakeModelStatus.Ready] set.
 */
interface WakeWordEngine : AutoCloseable {
    /** The phrase the head was trained for, for the screens ("Hey Updraft"). */
    val phrase: String

    /** Feeds one frame of [FRAME_SAMPLES] samples (80 ms, 16 kHz, mono, PCM 16) and returns the phrase score of this frame, 0 to 1. */
    fun score(frame: ShortArray): Float

    /** Forgets the audio seen so far (after a detection, and when the engine is attached again). */
    fun reset()

    override fun close() {}
}

object WakeLimits {
    /** Default threshold (spec 4.7); the person may move it inside [MIN_THRESHOLD], [MAX_THRESHOLD]. */
    const val DEFAULT_THRESHOLD = 0.5
    const val MIN_THRESHOLD = 0.3
    const val MAX_THRESHOLD = 0.9

    /** Consecutive frames at or above the threshold that make a detection. */
    const val CONSECUTIVE_FRAMES = 2

    /** Quiet time after a detection, so one phrase is one detection. */
    const val COOLDOWN_MS = 2_000L

    /** The part of the 1.5 s ring that follows a detection into the recogniser: the phrase and what follows it, not what was said before it (640 ms). */
    const val PREROLL_FRAMES = 8

    /** How often the policy is looked at again while voice is ready (screen, battery saver, settings). */
    const val EVALUATE_MS = 250L

    fun clampThreshold(t: Double): Double = if (t.isNaN()) DEFAULT_THRESHOLD else Math.min(MAX_THRESHOLD, Math.max(MIN_THRESHOLD, t))
}

/** The only thing a detection carries: when. Not text, not a command. */
class WakeEvent(val atMs: Long) {
    override fun toString(): String = "WakeEvent"
}

/**
 * The wake-word sink of the hub ([SinkKind.WAKE_WORD]): scores every frame, and after [frames] frames in a row at or above the threshold reports one
 * [WakeEvent] and goes quiet for [cooldownMs]. It runs on the audio thread, so [onWake] must only hand the event on. Nothing here keeps audio.
 */
class WakeDetector(
    private val engine: WakeWordEngine,
    private val threshold: () -> Double,
    private val frames: Int = WakeLimits.CONSECUTIVE_FRAMES,
    private val cooldownMs: Long = WakeLimits.COOLDOWN_MS,
    private val onWake: (WakeEvent) -> Unit,
) : FrameSink {
    override val kind: SinkKind = SinkKind.WAKE_WORD

    private var streak = 0
    private var quietUntil = Long.MIN_VALUE

    /** Frames scored and detections reported, for the tests and the diagnostics. */
    @Volatile var scored: Long = 0
        private set
    @Volatile var detections: Int = 0
        private set

    override fun onFrame(frame: ShortArray, atMs: Long) {
        if (frame.size != FRAME_SAMPLES) return
        if (atMs < quietUntil) { streak = 0; return }
        val raw = engine.score(frame)
        scored++
        val s = if (raw.isNaN()) 0f else raw
        val t = WakeLimits.clampThreshold(threshold())
        if (s >= t) streak++ else streak = 0
        if (streak < Math.max(1, frames)) return
        streak = 0
        quietUntil = atMs + cooldownMs
        engine.reset()
        detections++
        onWake(WakeEvent(atMs))
    }

    fun reset() { streak = 0; engine.reset() }
}
