package dev.updraft.core.voice

/** Capture format (docs/NATIVE-APPS-SPEC.md 4.7): 16 kHz, mono, PCM 16, frames of 80 ms, a ring of 1.5 s. */
const val SAMPLE_RATE: Int = 16_000
const val FRAME_MS: Int = 80
const val FRAME_SAMPLES: Int = SAMPLE_RATE / 1000 * FRAME_MS
const val RING_MS: Int = 1_500
const val RING_FRAMES: Int = RING_MS / FRAME_MS

/** The microphone source: `VOICE_RECOGNITION` normally, `VOICE_COMMUNICATION` while Updraft speaks (echo cancellation). */
enum class MicSource { VOICE_RECOGNITION, VOICE_COMMUNICATION }

/** The one microphone. The Android implementation is an `AudioRecord`; tests use a scripted source. Nothing here may write to storage. */
interface AudioSource {
    /** Opens the microphone with [source]. False when it cannot be opened (permission, another app holds it). */
    fun open(source: MicSource): Boolean

    /** Blocks until up to [buf].size samples are read. The number of samples, or -1 when the source is closed or failed. */
    fun read(buf: ShortArray): Int

    fun close()
}

/**
 * Where a frame may go. This is a closed list on purpose: the hub accepts a sink only by one of these kinds, and none of them is a file, a
 * socket or a log (A10: audio is never stored). The recogniser sink of the Android engine writes into the pipe of `EXTRA_AUDIO_SOURCE`.
 */
enum class SinkKind { RING, RECOGNISER, VAD, WAKE_WORD, REALTIME }

interface FrameSink {
    val kind: SinkKind

    /**
     * One frame of [FRAME_SAMPLES] samples. The buffer is reused by the hub: a sink that needs the samples later copies them, and never keeps
     * the array. [atMs] is the hub clock when the frame was complete.
     */
    fun onFrame(frame: ShortArray, atMs: Long)
}

/** The last [RING_FRAMES] frames, in memory only. [copy] returns the oldest-first samples. */
class FrameRing(private val capacity: Int = RING_FRAMES) : FrameSink {
    override val kind: SinkKind = SinkKind.RING
    private val frames = ArrayList<ShortArray>(capacity)
    private var head = 0

    @Synchronized
    override fun onFrame(frame: ShortArray, atMs: Long) {
        val c = frame.copyOf()
        if (frames.size < capacity) frames.add(c) else { frames[head] = c; head = (head + 1) % capacity }
    }

    @Synchronized
    fun size(): Int = frames.size

    @Synchronized
    fun copy(): ShortArray {
        val out = ShortArray(frames.size * FRAME_SAMPLES)
        for (i in frames.indices) frames[(head + i) % frames.size].copyInto(out, i * FRAME_SAMPLES)
        return out
    }

    @Synchronized
    fun clear() { frames.clear(); head = 0 }

    /** Keeps only the newest [keep] frames. */
    @Synchronized
    fun keepLast(keep: Int) {
        if (frames.size <= keep) return
        val all = copy()
        val n = Math.max(0, keep)
        frames.clear(); head = 0
        val from = all.size - n * FRAME_SAMPLES
        for (i in 0 until n) frames.add(all.copyOfRange(from + i * FRAME_SAMPLES, from + (i + 1) * FRAME_SAMPLES))
    }
}

/**
 * The owner of the only microphone (spec 4.7). It reads 80 ms frames and fans them out to its sinks (recogniser, VAD, wake word) and keeps a
 * 1.5 s ring for the pre-roll that follows a wake word. Audio stays in memory: the sinks are [SinkKind]s, a source scan keeps file and socket
 * classes out of this package, and [sinkKinds] lets a test look at what is attached.
 *
 * [step] is one read-and-fan-out; the Android thread calls it in a loop and tests call it by hand.
 */
class AudioHub(private val source: AudioSource, private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private val ring = FrameRing()
    private val sinks = java.util.concurrent.CopyOnWriteArrayList<FrameSink>()
    private val frame = ShortArray(FRAME_SAMPLES)
    private var filled = 0
    private var generation = 0

    @Volatile var opened: Boolean = false
        private set

    @Volatile var micSource: MicSource = MicSource.VOICE_RECOGNITION
        private set

    /** Frames read since the start; for the tests and the diagnostics. */
    @Volatile var framesRead: Long = 0
        private set

    val sinkKinds: List<SinkKind> get() = sinks.map { it.kind }

    /** The memory of the last 1.5 s. Empty when nothing has been read. */
    fun preRoll(): ShortArray = ring.copy()

    /** Opens the microphone with [src], or with the source that was chosen last (the echo-cancelling one while Updraft speaks). */
    fun open(src: MicSource? = null): Boolean = synchronized(lock) {
        if (opened) return true
        micSource = src ?: micSource
        filled = 0
        generation++
        if (!source.open(micSource)) return false
        opened = true
        true
    }

    /** Closes the microphone and forgets the ring. Used when the recogniser has to open the microphone itself, and on Stop. Never waits for a read. */
    fun release() {
        synchronized(lock) {
            if (!opened) return
            opened = false
            generation++
            source.close()
            ring.clear()
            filled = 0
        }
    }

    /** Updraft starts or stops speaking: the source changes so the platform can cancel the echo. A closed hub only remembers the choice. */
    fun setSpeaking(on: Boolean): Boolean = synchronized(lock) {
        val want = if (on) MicSource.VOICE_COMMUNICATION else MicSource.VOICE_RECOGNITION
        if (want == micSource) return true
        if (!opened) { micSource = want; return true }
        source.close()
        opened = false
        micSource = want
        open(want)
    }

    /** Adds a sink. With [withPreRoll] it first receives the frames of the ring, oldest first (the words said just before it was attached). */
    fun attach(sink: FrameSink, withPreRoll: Boolean = false) {
        if (sink.kind == SinkKind.RING) return // the hub owns the ring
        if (withPreRoll) {
            val pre = ring.copy()
            val f = ShortArray(FRAME_SAMPLES)
            for (i in 0 until pre.size / FRAME_SAMPLES) { pre.copyInto(f, 0, i * FRAME_SAMPLES, (i + 1) * FRAME_SAMPLES); sink.onFrame(f, clock()) }
        }
        sinks.addIfAbsent(sink)
    }

    fun detach(sink: FrameSink) { sinks.remove(sink) }

    /** Keeps only the newest [keep] frames of the ring: what was said before a wake phrase is not handed to the recogniser (A10: a fresh utterance). */
    fun trimRing(keep: Int) { ring.keepLast(keep) }

    /** Forgets the last 1.5 s: what was heard and handled must not be replayed to the next recognition. */
    fun clearRing() { ring.clear() }

    /** Reads until one frame is complete and gives it to the ring and the sinks. False when the source is closed. */
    fun step(): Boolean {
        val gen: Int
        val chunk: ShortArray
        synchronized(lock) {
            if (!opened) return false
            gen = generation
            chunk = ShortArray(FRAME_SAMPLES - filled)
        }
        val n = source.read(chunk) // outside the lock: a release from another thread must not wait for the microphone
        synchronized(lock) {
            if (gen != generation) return opened // closed, or reopened with another source, while reading: this read is dropped
            if (n < 0) { opened = false; return false }
            chunk.copyInto(frame, filled, 0, n)
            filled += n
            if (filled < FRAME_SAMPLES) return true
            filled = 0
            framesRead++
            val at = clock()
            ring.onFrame(frame, at)
            for (s in sinks) s.onFrame(frame, at)
            return true
        }
    }
}
