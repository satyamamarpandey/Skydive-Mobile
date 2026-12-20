package dev.updraft.core.capture

import dev.updraft.core.screen.ScreenState
import java.io.File

/** The longest a recording can be (spec 4.12). */
const val MAX_RECORD_SECONDS = 30
const val MIN_RECORD_SECONDS = 1

/**
 * The request to record the screen. Like [dev.updraft.core.agent.Utterance], it can be made only by [fromTouch], and a source scan allows that call
 * only in the screens of the app: a model reply, a screen, an intent, a workflow, the tile, a notification action or the voice code cannot make one.
 * The request holds nothing but a number of seconds (1 to 30).
 */
class RecordRequest private constructor(val seconds: Int) {
    override fun toString(): String = "RecordRequest($seconds s)"

    companion object {
        /** The person touched a record button in Updraft's own screen. */
        fun fromTouch(seconds: Int): RecordRequest = RecordRequest(seconds.coerceIn(MIN_RECORD_SECONDS, MAX_RECORD_SECONDS))
    }
}

/**
 * The platform side of a recording (MediaProjection): the system consent dialog (a protected surface that no agent can press, 6.2), then a service of
 * type `mediaProjection` that writes video, with no audio, to the path it is given.
 */
interface ScreenRecorder {
    /** Shows the system consent dialog. [onResult] is called once with the person's answer. Every recording asks again. */
    fun requestConsent(onResult: (granted: Boolean) -> Unit)

    /** Starts writing H.264 to [file] for at most [maxMs]. False when it could not start. [onEnded] is called once when it ends, with whether the file is good. */
    fun start(file: File, maxMs: Long, onEnded: (ok: Boolean) -> Unit): Boolean

    /** Ends the recording now (the file is finished if it can be). */
    fun stop()
}

enum class RecordPhase { IDLE, CONSENT, RECORDING, READY }

/**
 * A screen recording of at most 30 s (docs/NATIVE-APPS-SPEC.md 4.12), start to finish. It starts only from a [RecordRequest] (the person's touch),
 * asks the system for consent each time, stops by itself at the length asked for, when the display goes off or the phone locks (A7), on Stop and on
 * revoke, and ends with a file in the [CaptureStore] (private cache) that the person shares or deletes. The recording is never given to a model.
 */
class RecordingController(
    private val recorder: ScreenRecorder,
    private val store: CaptureStore,
    private val screen: ScreenState,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onPhase: (RecordPhase) -> Unit = {},
) {
    @Volatile var phase: RecordPhase = RecordPhase.IDLE
        private set

    private var request: RecordRequest? = null
    private var file: File? = null
    private var deadline = 0L
    private var generation = 0

    private fun set(p: RecordPhase) { phase = p; onPhase(p) }

    /** Begins. False when one is already on its way or the phone is asleep or locked. The consent dialog follows; nothing is recorded before it is answered yes. */
    @Synchronized
    fun begin(r: RecordRequest): Boolean {
        if (phase == RecordPhase.CONSENT || phase == RecordPhase.RECORDING) return false
        if (!screen.awake || screen.locked) return false
        store.delete()
        request = r
        val g = ++generation
        set(RecordPhase.CONSENT)
        recorder.requestConsent { granted -> onConsent(g, granted) }
        return true
    }

    @Synchronized
    private fun onConsent(g: Int, granted: Boolean) {
        if (g != generation || phase != RecordPhase.CONSENT) return // a stale answer
        val r = request
        if (!granted || r == null || !screen.awake || screen.locked) { finish(null); return }
        val f = store.reserve(CaptureKind.RECORDING)
        file = f
        val ms = Math.min(r.seconds, MAX_RECORD_SECONDS) * 1000L
        deadline = clock() + ms
        set(RecordPhase.RECORDING)
        if (!recorder.start(f, ms) { ok -> onEnded(g, ok) }) { finish(null); return }
    }

    @Synchronized
    private fun onEnded(g: Int, ok: Boolean) {
        if (g != generation || phase != RecordPhase.RECORDING) return
        finish(if (ok) file else null)
    }

    private fun finish(done: File?) {
        val f = file
        file = null
        request = null
        if (done != null && store.commit(CaptureKind.RECORDING, done)) set(RecordPhase.READY)
        else { f?.delete(); set(RecordPhase.IDLE) }
    }

    /** Ends a recording early; the part that was made is kept. */
    @Synchronized
    fun stop() {
        when (phase) {
            RecordPhase.RECORDING -> recorder.stop() // the recorder calls onEnded
            RecordPhase.CONSENT -> { generation++; finish(null) }
            else -> Unit
        }
    }

    /** The kill switch's revoke: ends everything and deletes whatever there is. */
    @Synchronized
    fun abort() {
        val was = phase
        generation++
        if (was == RecordPhase.RECORDING) recorder.stop()
        file?.delete()
        file = null
        request = null
        store.delete()
        if (was != RecordPhase.IDLE) set(RecordPhase.IDLE)
    }

    /** The person deleted it, or it expired: back to idle. */
    @Synchronized
    fun cleared() {
        if (phase == RecordPhase.READY && store.pending() == null) set(RecordPhase.IDLE)
    }

    /** Called about every 250 ms by the runtime: the length limit, the display going off, and the expiry of a finished file. */
    @Synchronized
    fun tick() {
        if (phase == RecordPhase.RECORDING && (clock() >= deadline || !screen.awake || screen.locked)) recorder.stop()
        if (phase == RecordPhase.READY) cleared()
    }
}

/**
 * The one-time permit between the consent of the person (the system dialog they answered yes) and the service that records. The service starts the
 * recording only when it can [consume] a permit that [grant] made a moment before: a stray start, a restart of the service after the process died or a
 * start from anything but the recorder finds none and stops itself.
 */
class RecordPermit(private val clock: () -> Long = System::currentTimeMillis, private val ttlMs: Long = TTL_MS) {
    private var grantedAt = Long.MIN_VALUE

    @Synchronized fun grant() { grantedAt = clock() }

    @Synchronized
    fun consume(): Boolean {
        val ok = grantedAt != Long.MIN_VALUE && clock() - grantedAt in 0..ttlMs
        grantedAt = Long.MIN_VALUE
        return ok
    }

    companion object { const val TTL_MS = 10_000L }
}
