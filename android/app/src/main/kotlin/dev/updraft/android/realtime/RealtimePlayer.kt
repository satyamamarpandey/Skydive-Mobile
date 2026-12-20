package dev.updraft.android.realtime

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import dev.updraft.core.realtime.RealtimePlayer
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.withLock

/** Where the model's voice goes: 24 kHz mono PCM16 little-endian. The Android one is an [AudioTrack]; tests use a fake. Nothing here is stored. */
interface PcmSink {
    /** Hands the samples to the output. May block while the output's own buffer is full. */
    fun write(pcm: ByteArray)

    /** Drops what the output has not played yet, now (barge-in). */
    fun flush()

    /** Frames handed over and not yet played. */
    fun pendingFrames(): Long
    fun release()
}

/**
 * The player of a realtime session (spec 4.9): chunks wait in a queue in memory and one worker feeds the sink, so the thread that receives the model's
 * events never waits for the speaker. [flush] empties the queue and the sink at once; the worker's [step] is public so a test can run it by hand.
 */
class QueuedRealtimePlayer(private val sink: PcmSink, startWorker: Boolean = true) : RealtimePlayer {
    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val cond = lock.newCondition()
    private val queue = ArrayDeque<ByteArray>()
    private var cb: (() -> Unit)? = null
    private var wrote = false
    private var inFlight = false
    @Volatile private var released = false

    /** Chunks that were thrown away by [flush] (for the tests and the diagnostics; never content). */
    @Volatile var flushes = 0
        private set

    init {
        if (startWorker) Thread({ while (!released) { if (!step()) lock.withLock { if (!released && queue.isEmpty()) cond.await(IDLE_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } } }, "updraft-live-out").also { it.isDaemon = true; it.start() }
    }

    override fun play(pcm: ByteArray) {
        if (pcm.isEmpty() || released) return
        lock.withLock { queue.addLast(pcm); cond.signalAll() }
    }

    override fun flush() {
        flushes++
        lock.withLock { queue.clear(); wrote = false; cond.signalAll() }
        sink.flush()
    }

    override fun playing(): Boolean = lock.withLock { queue.isNotEmpty() || inFlight } || sink.pendingFrames() > 0

    override fun onDrained(cb: (() -> Unit)?) { lock.withLock { this.cb = cb } }

    /** One unit of work: writes the next chunk, or reports that everything queued has been played. False when there was nothing to do. */
    fun step(): Boolean {
        var chunk: ByteArray? = null
        var drained: (() -> Unit)? = null
        lock.withLock {
            if (queue.isEmpty()) {
                if (!wrote || sink.pendingFrames() != 0L) return false
                wrote = false
                drained = cb
                if (drained == null) return false
            } else {
                chunk = queue.removeFirst()
                inFlight = true
                wrote = true
            }
        }
        val done = drained
        if (done != null) {
            try { done() } catch (_: RuntimeException) { /* the session is going away */ }
            return true
        }
        val c = chunk ?: return false
        try { sink.write(c) } finally { lock.withLock { inFlight = false } }
        return true
    }

    fun release() {
        released = true
        lock.withLock { queue.clear(); cond.signalAll() }
        sink.release()
    }

    private companion object { const val IDLE_MS = 20L }
}

/**
 * The speaker output: an `AudioTrack` of 24 kHz mono PCM16 for voice. A small buffer (a quarter of a second) keeps barge-in quick: [flush] pauses, drops
 * what is queued and starts again. The usage is voice communication, so the platform's echo cancellation that [dev.updraft.core.voice.AudioHub] asks for
 * while the model speaks has the signal it needs. **(device)**: how quickly the audible tail stops after a flush is measured on a phone.
 */
class AudioTrackSink : PcmSink {
    private val track: AudioTrack
    private val written = AtomicLong(0)
    @Volatile private var headBase = 0L
    @Volatile private var started = false

    init {
        val bytes = Math.max(AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE / 2)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(bytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    override fun write(pcm: ByteArray) {
        if (!started) { track.play(); started = true }
        var off = 0
        while (off < pcm.size) {
            val n = track.write(pcm, off, pcm.size - off, AudioTrack.WRITE_BLOCKING)
            if (n <= 0) break
            off += n
            written.addAndGet((n / 2).toLong())
        }
    }

    override fun flush() {
        try {
            track.pause()
            track.flush()
            if (started) track.play()
        } catch (_: IllegalStateException) { /* released */ }
        written.set(0)
        headBase = try { track.playbackHeadPosition.toLong() } catch (_: IllegalStateException) { 0L }
    }

    override fun pendingFrames(): Long {
        val head = try { track.playbackHeadPosition.toLong() } catch (_: IllegalStateException) { return 0L }
        return Math.max(0L, written.get() - (head - headBase))
    }

    override fun release() {
        try { track.pause(); track.flush() } catch (_: IllegalStateException) { /* gone */ }
        track.release()
    }

    private companion object { const val RATE = 24_000 }
}
