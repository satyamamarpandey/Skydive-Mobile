package dev.updraft.core.voice

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/NATIVE-APPS-SPEC.md 4.7: the hub owns the one microphone, fans out 80 ms frames, keeps 1.5 s in memory only. */
class AudioHubTest {
    private val src = ScriptSource()
    private val clock = Clock()
    private val hub = AudioHub(src, clock)

    @Test fun aFrameIsEightyMillisecondsAtSixteenKilohertz() {
        assertEquals(1280, FRAME_SAMPLES)
        assertEquals(18, RING_FRAMES)
    }

    @Test fun openUsesVoiceRecognitionFirst() {
        assertTrue(hub.open())
        assertEquals(listOf(MicSource.VOICE_RECOGNITION), src.opened)
    }

    @Test fun anUnopenableMicrophoneIsReportedAndNothingIsRead() {
        src.canOpen = false
        assertFalse(hub.open())
        assertFalse(hub.step())
    }

    @Test fun aFrameGoesToEverySink() {
        val a = CountingSink(SinkKind.RECOGNISER)
        val b = CountingSink(SinkKind.VAD)
        hub.open(); hub.attach(a); hub.attach(b)
        src.feed(2)
        assertTrue(hub.step()); assertTrue(hub.step())
        assertEquals(2, a.frames.size)
        assertEquals(2, b.frames.size)
    }

    @Test fun shortReadsAreJoinedIntoWholeFrames() {
        val a = CountingSink(SinkKind.RECOGNISER)
        hub.open(); hub.attach(a)
        src.feedSamples(FRAME_SAMPLES - 100)
        hub.step()
        assertEquals(0, a.frames.size)
        src.feedSamples(100)
        hub.step()
        assertEquals(1, a.frames.size)
    }

    @Test fun theRingKeepsOneAndAHalfSecondsOldestFirst() {
        hub.open()
        for (i in 1..30) { src.feed(1, i.toShort()); hub.step() }
        val ring = hub.preRoll()
        assertEquals(RING_FRAMES * FRAME_SAMPLES, ring.size)
        assertEquals(13, ring[0].toInt()) // 30 - 18 + 1
        assertEquals(30, ring[ring.size - 1].toInt())
    }

    @Test fun aSinkAttachedWithPreRollGetsTheRingFirst() {
        hub.open()
        for (i in 1..3) { src.feed(1, i.toShort()); hub.step() }
        val rec = CountingSink(SinkKind.RECOGNISER)
        hub.attach(rec, withPreRoll = true)
        assertEquals(listOf<Short>(1, 2, 3), rec.firstSamples)
        src.feed(1, 4); hub.step()
        assertEquals(listOf<Short>(1, 2, 3, 4), rec.firstSamples)
    }

    @Test fun aSinkAttachedWithoutPreRollHearsOnlyWhatComesNext() {
        hub.open()
        src.feed(2, 9); hub.step(); hub.step()
        val rec = CountingSink(SinkKind.RECOGNISER)
        hub.attach(rec)
        assertEquals(0, rec.frames.size)
    }

    @Test fun clearRingForgetsWhatWasHandled() {
        hub.open(); src.feed(2); hub.step(); hub.step()
        hub.clearRing()
        assertEquals(0, hub.preRoll().size)
    }

    @Test fun speakingSwitchesToTheEchoCancellingSourceAndBack() {
        hub.open()
        assertTrue(hub.setSpeaking(true))
        assertEquals(MicSource.VOICE_COMMUNICATION, hub.micSource)
        assertTrue(hub.setSpeaking(false))
        assertEquals(listOf(MicSource.VOICE_RECOGNITION, MicSource.VOICE_COMMUNICATION, MicSource.VOICE_RECOGNITION), src.opened)
        assertEquals(2, src.closes)
    }

    @Test fun speakingWhileClosedOnlyRemembersTheChoice() {
        hub.setSpeaking(true)
        assertTrue(src.opened.isEmpty())
        hub.open()
        assertEquals(listOf(MicSource.VOICE_COMMUNICATION), src.opened)
    }

    @Test fun releaseClosesTheMicrophoneAndForgetsTheRing() {
        hub.open(); src.feed(1); hub.step()
        hub.release()
        assertFalse(hub.opened)
        assertEquals(1, src.closes)
        assertEquals(0, hub.preRoll().size)
        assertFalse(hub.step())
    }

    @Test fun aClosedSourceEndsTheLoop() {
        hub.open()
        assertFalse(hub.step()) // nothing queued: the script source reports the end
        assertFalse(hub.opened)
    }

    @Test fun theHubCanOnlyHoldTheKindsOfSinkThatKeepAudioInMemory() {
        hub.open()
        hub.attach(CountingSink(SinkKind.RECOGNISER)); hub.attach(CountingSink(SinkKind.VAD)); hub.attach(CountingSink(SinkKind.WAKE_WORD)); hub.attach(CountingSink(SinkKind.RING))
        assertEquals(setOf(SinkKind.RECOGNISER, SinkKind.VAD, SinkKind.WAKE_WORD), hub.sinkKinds.toSet())
        assertEquals(setOf("RING", "RECOGNISER", "VAD", "WAKE_WORD", "REALTIME"), SinkKind.entries.map { it.name }.toSet())
    }

    @Test fun readingAWholeUtteranceCreatesNoFileAnywhere() {
        val tmp = File(System.getProperty("java.io.tmpdir")).walkTopDown().maxDepth(1).map { it.name }.filter { !it.startsWith("robolectric-") /* the app's tests run in another JVM at the same time */ }.toSet()
        hub.open(); hub.attach(CountingSink(SinkKind.RECOGNISER), withPreRoll = true)
        src.feed(40); while (hub.step()) { /* read everything */ }
        hub.release()
        val after = File(System.getProperty("java.io.tmpdir")).walkTopDown().maxDepth(1).map { it.name }.filter { !it.startsWith("robolectric-") /* the app's tests run in another JVM at the same time */ }.toSet()
        assertEquals(emptySet<String>(), after - tmp)
    }

    @Test fun theRingCopyIsNotTheHubsBuffer() {
        hub.open(); src.feed(1, 5); hub.step()
        val a = hub.preRoll(); a[0] = 99
        assertArrayEquals(shortArrayOf(5), hub.preRoll().copyOf(1))
    }

    @Test fun noVoiceSourceMentionsFilesSocketsOrMediaRecorders() {
        val banned = listOf("java.io.File", "FileOutputStream", "FileWriter", "RandomAccessFile", "java.nio.file", "openFileOutput", "MediaRecorder", "java.net.", "okhttp3", "Socket", "Files.write", "writeBytes", "writeText", "DataOutputStream")
        val bad = ArrayList<String>()
        File("src/main/kotlin/dev/updraft/core/voice").listFiles { f -> f.extension == "kt" }!!.forEach { f ->
            val code = f.readText().lines().joinToString("\n") { it.substringBefore("//") }.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            banned.filter { code.contains(it) }.forEach { bad.add("${f.name}: $it") }
        }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun theScanFindsAFileApiWhenThereIsOne() {
        val code = "val f = java.io.File(\"x\")"
        assertTrue(listOf("java.io.File").any { code.contains(it) })
    }
}
