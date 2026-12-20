package dev.updraft.android.realtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeSink : PcmSink {
    val written = ArrayList<ByteArray>()
    var flushes = 0
    var pending = 0L
    var released = false
    override fun write(pcm: ByteArray) { written.add(pcm); pending += pcm.size / 2 }
    override fun flush() { flushes++; pending = 0 }
    override fun pendingFrames() = pending
    override fun release() { released = true }
}

/** The Android player's queue: in memory, one chunk at a time to the output, and dropped at once on barge-in. */
class LivePlayerTest {
    private val sink = FakeSink()
    private val player = QueuedRealtimePlayer(sink, startWorker = false)

    @Test fun chunksReachTheOutputInOrderOneAtATime() {
        player.play(byteArrayOf(1, 0, 2, 0)); player.play(byteArrayOf(3, 0))
        assertTrue(player.playing())
        assertTrue(player.step()); assertEquals(1, sink.written.size)
        assertTrue(player.step()); assertEquals(listOf(4, 2), sink.written.map { it.size })
        assertEquals(1.toByte(), sink.written[0][0])
    }

    @Test fun flushOnBargeInDropsTheQueueAndTheOutputsOwnBuffer() {
        player.play(ByteArray(960)); player.play(ByteArray(960)); player.play(ByteArray(960))
        player.step()
        player.flush()
        assertEquals(1, sink.flushes)
        assertFalse("nothing is left to write", player.step())
        assertEquals(1, sink.written.size)
        assertFalse(player.playing())
    }

    @Test fun playingStaysTrueWhileTheOutputHasUnplayedFrames() {
        player.play(ByteArray(480)); player.step()
        assertTrue(player.playing())
        sink.pending = 0
        assertFalse(player.playing())
    }

    @Test fun theDrainedCallbackFiresOnceWhenEverythingWasPlayed() {
        var drained = 0
        player.onDrained { drained++ }
        player.play(ByteArray(480)); player.step()
        assertFalse("not while frames are pending", player.step())
        assertEquals(0, drained)
        sink.pending = 0
        assertTrue(player.step())
        assertEquals(1, drained)
        assertFalse(player.step())
        assertEquals(1, drained)
    }

    @Test fun aFlushedPlayerDoesNotReportADrain() {
        var drained = 0
        player.onDrained { drained++ }
        player.play(ByteArray(480)); player.step(); player.flush()
        sink.pending = 0
        player.step()
        assertEquals(0, drained)
    }

    @Test fun emptyChunksAndChunksAfterReleaseAreIgnored() {
        player.play(ByteArray(0))
        assertFalse(player.playing())
        player.release()
        player.play(ByteArray(480))
        assertFalse(player.step())
        assertTrue(sink.released)
    }
}
