package dev.updraft.core.voice.stream

/*
 * The input and output of ClauseStream (docs/REALTIME-VOICE-SPEC.md 3 and 11.2). Everything is plain data: the layer holds no reference to a
 * screen, a model or anything that can act. A driver turns the output into the existing calls and feeds the answers back as input.
 */

const val TICK_MS = 50L
const val HOLD_MS = 150L
const val STABLE_MS = 350L
const val STABLE_MIN_MS = 250L
const val STABLE_MAX_MS = 600L
const val CLOSE_HOLD_MS = 100L
const val OPEN_HOLD_MS = 250L
const val SEEN_MIN = 2
const val CONF_MIN = 0.5
const val MAX_CLAUSES = 6
const val MAX_UTTERANCE_CHARS = 300
const val UNDO_WINDOW_MS = 15_000L
const val PRELUDE_MAX = 6
const val PRELUDE_CHARS = 120

/** What may run before the final, by tier (5.1). `open` is tier B and needs `earlyOpen`. */
val NOW_KINDS: Set<String> = setOf("scroll", "page", "again", "clear", "undo")
val HOLD_KINDS: Set<String> = setOf("back", "home", "numbers")
const val OPEN_KIND = "open"
val ALLOWLIST: Set<String> = NOW_KINDS + HOLD_KINDS + OPEN_KIND

/** The knobs of a stream. [earlyOpen] is on by default (owner decision) and a setting turns it off. */
data class StreamConfig(val stream: Boolean = true, val earlyOpen: Boolean = true, val stableMs: Long = STABLE_MS) {
    /** `stableMs` as the stable-text rule uses it: 250 to 600, 350 when unset. */
    val stable: Long get() = (if (stableMs <= 0) STABLE_MS else stableMs).coerceIn(STABLE_MIN_MS, STABLE_MAX_MS)
}

/** `play` has no tail task (V9); `full` sends the tail to the planner. */
enum class StreamFlavor { FULL, PLAY }

/** An app of the world: its names (folded when compared), whether the person permitted it and whether it is sensitive. */
class StreamApp(val names: List<String>, val permitted: Boolean = true, val sensitive: Boolean = false)

/** A numbers command the platform recognised (show/hide numbers, click N); [inv] is the opposite for undo. */
class NumberHit(val kind: String, val line: String, val inv: String? = null)

/** A device phrase the platform recognised (R13); [slot] is true when it takes the rest of the utterance. */
class DeviceHit(val line: String, val slot: Boolean)

/** What the layer needs to know about the phone: the screen size (for scroll amounts), the apps, and the two native matchers as functions of a folded span. */
class StreamWorld(
    val width: Double = 360.0,
    val height: Double = 800.0,
    val apps: List<StreamApp> = emptyList(),
    val numbers: ((String) -> NumberHit?)? = null,
    val device: ((String) -> DeviceHit?)? = null,
)

/** Input events: each carries the time [t] of the trace (or the clock) in milliseconds. */
sealed class StreamInput {
    abstract val t: Long

    data class Listen(override val t: Long) : StreamInput()
    data class StopListening(override val t: Long) : StreamInput()

    /** An interim result: the whole transcript so far. [rec] is the recognition id it belongs to (default: the current one). */
    data class Partial(
        override val t: Long,
        val text: String,
        val rec: Int? = null,
        val finalPrefix: String? = null,
        val unstableFrom: Int? = null,
    ) : StreamInput()

    data class Final(override val t: Long, val text: String, val conf: Double? = null, val rec: Int? = null) : StreamInput()

    /** R12: a run could not start (`why`: service, confirm, latch, call). */
    data class Hold(override val t: Long, val on: Boolean, val why: String? = null) : StreamInput()
    data class Speaking(override val t: Long, val on: Boolean) : StreamInput()
    data class Touch(override val t: Long) : StreamInput()
    data class Screen(override val t: Long, val app: String) : StreamInput()

    /** The runner finished clause [id]. */
    data class Done(override val t: Long, val id: Int, val ok: Boolean) : StreamInput()

    /** The model's run of the tail ended. */
    data class TailDone(override val t: Long, val ok: Boolean) : StreamInput()

    /** The gate said confirm or refuse for a streamed clause: it did not run and waits for the final (5.2 condition 5). */
    data class Deferred(override val t: Long, val id: Int) : StreamInput()
    data class Tick(override val t: Long) : StreamInput()

    /**
     * The driver cancelled the recognition by itself (Updraft's own speech overlapped it, or it ended for a reason the layer did not see) and started
     * a new one: the old id is retired (R10). Not part of the shared fixtures; the other drivers send it on the same occasions.
     */
    data class Restart(override val t: Long) : StreamInput()
}

/** Output events. */
sealed class StreamEvent {
    abstract val t: Long

    data class State(override val t: Long, val s: String) : StreamEvent()
    data class Commit(override val t: Long, val id: Int, val text: String, val kind: String, val line: String, val phase: String) : StreamEvent()
    data class Deferred(override val t: Long, val id: Int) : StreamEvent()
    data class Done(override val t: Long, val id: Int, val ok: Boolean) : StreamEvent()
    data class TailDone(override val t: Long, val ok: Boolean) : StreamEvent()
    data class Cancel(override val t: Long, val ids: List<Int>, val why: String) : StreamEvent()
    data class RevisedAfterRun(override val t: Long, val id: Int) : StreamEvent()
    data class Drop(override val t: Long, val why: String) : StreamEvent()
    data class Control(override val t: Long, val c: String) : StreamEvent()
    data class Final(override val t: Long, val text: String, val via: String? = null, val lowConfidence: Boolean = false) : StreamEvent()
    /**
     * [task] is the whole final transcript (the person's own words) and [prelude] the lines already run; [clause] is the tail clause alone and [first]
     * says that nothing stands before it (it is the whole sentence: today's path).
     */
    data class Tail(override val t: Long, val task: String, val prelude: List<String>, val clause: String = task, val first: Boolean = true) : StreamEvent()
    data class NotUnderstood(override val t: Long, val text: String, val done: List<String>, val refer: Boolean = false) : StreamEvent()
}

/** How a clause of the live caption stands (section 8). */
enum class CaptionStatus { LISTENING, QUEUED, RUNNING, DONE, FAILED, STRUCK }

/** A clause of the caption: UTF-16 offsets into [CaptionView.text]. */
class CaptionClause(val start: Int, val end: Int, val status: CaptionStatus)

/** What the person sees while a sentence is being said and acted on: the transcript and its clauses, each with its state. Never stored or logged. */
class CaptionView(val text: String, val clauses: List<CaptionClause>)
