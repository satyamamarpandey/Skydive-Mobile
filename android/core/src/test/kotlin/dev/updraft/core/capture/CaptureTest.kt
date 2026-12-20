package dev.updraft.core.capture

import dev.updraft.core.screen.FakeScreenState
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase A12: the screenshot file, the recording of at most 30 s, and where they live (docs/NATIVE-APPS-SPEC.md 4.12). */
class CaptureTest {
    private val dir: File = Files.createTempDirectory("updraft-capture").toFile()
    private var now = 1_000_000L
    private val store = CaptureStore(dir, { now }, ttlMs = 10_000, sharedGraceMs = 2_000)

    @After fun cleanUp() { dir.deleteRecursively() }

    private fun write(kind: CaptureKind, bytes: Int = 4): File = store.reserve(kind).also { it.writeBytes(ByteArray(bytes) { 1 }) }

    // ---------- the store ----------

    @Test fun aFinishedCaptureIsPendingUntilDeleted() {
        val f = write(CaptureKind.SCREENSHOT)
        assertNull(store.pending())
        assertTrue(store.commit(CaptureKind.SCREENSHOT, f))
        assertEquals(f, store.pending()!!.file)
        assertEquals("image/png", store.pending()!!.kind.mime)
        store.delete()
        assertFalse(f.exists())
        assertNull(store.pending())
    }

    @Test fun aNewCaptureDeletesTheOldOneSoThereIsNeverMoreThanOne() {
        val a = write(CaptureKind.SCREENSHOT); store.commit(CaptureKind.SCREENSHOT, a)
        now += 5
        val b = write(CaptureKind.RECORDING); store.commit(CaptureKind.RECORDING, b)
        assertFalse(a.exists())
        assertEquals(1, dir.listFiles()!!.size)
        assertEquals(CaptureKind.RECORDING, store.pending()!!.kind)
    }

    @Test fun anUnsharedCaptureExpiresAfterTheTtl() {
        val f = write(CaptureKind.RECORDING); store.commit(CaptureKind.RECORDING, f)
        now += 9_999
        assertNotNull(store.pending())
        now += 1
        assertNull(store.pending())
        assertFalse(f.exists())
    }

    @Test fun aSharedCaptureIsDeletedShortlyAfterTheShare() {
        val f = write(CaptureKind.RECORDING); store.commit(CaptureKind.RECORDING, f)
        now += 1_000
        assertTrue(store.markShared())
        now += 1_999
        assertNotNull("the receiving app still has time to read it", store.pending())
        now += 1
        assertNull(store.pending())
        assertFalse(f.exists())
        assertFalse("nothing is shared when nothing is pending", store.markShared())
    }

    @Test fun startingUpEmptiesTheFolderOfWhatAnEarlierProcessLeft() {
        File(dir, "rec-1.mp4").writeBytes(byteArrayOf(1)); File(dir, "shot-2.png").writeBytes(byteArrayOf(1))
        store.sweep()
        assertEquals(0, dir.listFiles()!!.size)
        assertNull(store.pending())
    }

    @Test fun anEmptyOrForeignFileIsNeverCommitted() {
        val empty = store.reserve(CaptureKind.RECORDING); empty.writeBytes(ByteArray(0))
        assertFalse(store.commit(CaptureKind.RECORDING, empty))
        assertFalse(empty.exists())
        val other = File.createTempFile("foreign", ".mp4"); other.writeBytes(byteArrayOf(1))
        assertFalse(store.commit(CaptureKind.RECORDING, other))
        assertFalse(other.exists())
        assertNull(store.pending())
    }

    // ---------- recording ----------

    private class Recorder : ScreenRecorder {
        var consentAsked = 0
        var answer: ((Boolean) -> Unit)? = null
        var started: File? = null
        var maxMs = 0L
        var startOk = true
        var stops = 0
        var ended: ((Boolean) -> Unit)? = null
        override fun requestConsent(onResult: (Boolean) -> Unit) { consentAsked++; answer = onResult }
        override fun start(file: File, maxMs: Long, onEnded: (Boolean) -> Unit): Boolean {
            if (!startOk) return false
            started = file; this.maxMs = maxMs; ended = onEnded
            return true
        }
        override fun stop() { stops++ }
    }

    private val screen = FakeScreenState()
    private val rec = Recorder()
    private val phases = ArrayList<RecordPhase>()
    private val ctl = RecordingController(rec, store, screen, { now }, { phases.add(it) })

    private fun record(seconds: Int = 20): Boolean = ctl.begin(RecordRequest.fromTouch(seconds))

    private fun recordTo(done: Boolean = true, seconds: Int = 20) {
        assertTrue(record(seconds)); rec.answer!!(true)
        rec.started!!.writeBytes(ByteArray(8) { 2 })
        if (done) rec.ended!!(true)
    }

    @Test fun nothingRecordsBeforeTheSystemConsentIsAnsweredYes() {
        assertTrue(record())
        assertEquals(RecordPhase.CONSENT, ctl.phase)
        assertEquals(1, rec.consentAsked)
        assertNull("no recording started", rec.started)
    }

    @Test fun aNoToTheConsentDialogRecordsNothingAndLeavesNothing() {
        record(); rec.answer!!(false)
        assertEquals(RecordPhase.IDLE, ctl.phase)
        assertNull(rec.started)
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun everyRecordingAsksForConsentAgain() {
        recordTo(); assertEquals(RecordPhase.READY, ctl.phase)
        recordTo()
        assertEquals(2, rec.consentAsked)
    }

    @Test fun theLengthIsWhatWasAskedForAndNeverMoreThanThirtySeconds() {
        record(20); rec.answer!!(true)
        assertEquals(20_000L, rec.maxMs)
        ctl.abort()
        record(120); rec.answer!!(true)
        assertEquals(30_000L, rec.maxMs)
        assertEquals(30, RecordRequest.fromTouch(999).seconds)
        assertEquals(1, RecordRequest.fromTouch(-4).seconds)
    }

    @Test fun theRecordingEndsByItselfWhenTheTimeIsUp() {
        record(5); rec.answer!!(true)
        now += 4_999; ctl.tick(); assertEquals(0, rec.stops)
        now += 1; ctl.tick(); assertEquals(1, rec.stops)
    }

    @Test fun aFinishedRecordingWaitsInThePrivateFolderForShareOrDelete() {
        recordTo()
        assertEquals(RecordPhase.READY, ctl.phase)
        val c = store.pending()!!
        assertEquals(dir.canonicalFile, c.file.parentFile.canonicalFile)
        assertEquals("video/mp4", c.kind.mime)
        store.delete(); ctl.tick()
        assertEquals(RecordPhase.IDLE, ctl.phase)
    }

    @Test fun aRecordingThatFailedLeavesNoFile() {
        record(); rec.answer!!(true)
        rec.started!!.writeBytes(byteArrayOf(1, 2))
        rec.ended!!(false)
        assertEquals(RecordPhase.IDLE, ctl.phase)
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun aRecorderThatCannotStartEndsInIdle() {
        rec.startOk = false
        record(); rec.answer!!(true)
        assertEquals(RecordPhase.IDLE, ctl.phase)
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun onlyOneRecordingAtATime() {
        assertTrue(record())
        assertFalse(record())
        rec.answer!!(true)
        assertFalse(record())
        assertEquals(1, rec.consentAsked)
    }

    @Test fun noRecordingOnALockedPhoneOrWithTheDisplayOffAndOneInProgressStops() {
        screen.locked = true
        assertFalse(record())
        screen.locked = false; screen.awake = false
        assertFalse(record())
        screen.awake = true
        record(); rec.answer!!(true)
        screen.awake = false
        ctl.tick()
        assertEquals("the display went off: it stops", 1, rec.stops)
    }

    @Test fun anAnswerToTheDialogAfterStopOrRevokeStartsNothing() {
        record()
        val late = rec.answer!!
        ctl.stop()
        late(true)
        assertNull(rec.started)
        assertEquals(RecordPhase.IDLE, ctl.phase)
        record(); val late2 = rec.answer!!
        ctl.abort()
        late2(true)
        assertNull(rec.started)
    }

    @Test fun revokeStopsARecordingAndDeletesWhatThereIs() {
        recordTo(done = false)
        ctl.abort()
        assertEquals(1, rec.stops)
        assertEquals(RecordPhase.IDLE, ctl.phase)
        assertEquals(0, dir.listFiles()!!.size)
        recordTo()
        ctl.abort()
        assertNull(store.pending())
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun aNewRecordingDeletesThePreviousCapture() {
        val shot = write(CaptureKind.SCREENSHOT); store.commit(CaptureKind.SCREENSHOT, shot)
        record()
        assertFalse(shot.exists())
    }

    @Test fun theRequestHoldsOnlyASecondsNumberAndHasNoPublicConstructor() {
        assertEquals("RecordRequest(20 s)", RecordRequest.fromTouch(20).toString())
        assertTrue(RecordRequest::class.java.declaredConstructors.none { !it.isSynthetic && java.lang.reflect.Modifier.isPublic(it.modifiers) })
    }

    @Test fun onlyTheCapturePackageMentionsTheRequestInTheCore() {
        val core = File("src/main/kotlin/dev/updraft/core")
        val offenders = core.walkTopDown().filter { it.isFile && it.extension == "kt" && !it.invariantSeparatorsPath.contains("/capture/") }
            .filter { Regex("RecordRequest|RecordingController|ScreenRecorder").containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals("a model path, a screen or a command cannot start a recording", emptyList<String>(), offenders)
    }

    // ---------- the screenshot command ----------

    private val en = listOf("en-US")

    @Test fun theWholeUtteranceMustBeTheCommand() {
        for (t in listOf("take a screenshot", "Screenshot", "screenshot.", "Take a screenshot!", "  take   a screenshot ")) assertTrue(t, UserScreenshotCommand.matches(t, en))
        for (t in listOf("take a screenshot and send it to bob", "open screenshots", "screenshot of my bank", "", "take a photo", "x".repeat(200))) assertFalse(t, UserScreenshotCommand.matches(t, en))
    }

    @Test fun theCommandIsKnownInTheLanguagesOfTheApp() {
        assertTrue(UserScreenshotCommand.matches("captura de pantalla", listOf("es-ES")))
        assertTrue(UserScreenshotCommand.matches("Fais une capture d'écran", listOf("fr-FR")))
        assertTrue(UserScreenshotCommand.matches("mach einen Screenshot", listOf("de-DE")))
        assertTrue(UserScreenshotCommand.matches("スクリーンショット", listOf("ja-JP")))
        assertTrue(UserScreenshotCommand.matches("截图", listOf("zh-CN")))
        assertTrue(UserScreenshotCommand.matches("لقطة شاشة", listOf("ar-SA")))
        assertTrue(UserScreenshotCommand.matches("स्क्रीनशॉट", listOf("hi-IN")))
        assertFalse("another language's phrase is not matched", UserScreenshotCommand.matches("captura de pantalla", en))
        assertTrue("English always counts", UserScreenshotCommand.matches("take a screenshot", listOf("es-ES")))
    }

    @Test fun theCommandIsLookedAtOnlyOnTheServiceHostsRunEntryAndNeverInTheAgentOrTheModelPath() {
        val core = File("src/main/kotlin/dev/updraft/core")
        val offenders = core.walkTopDown().filter { it.isFile && it.extension == "kt" && !it.invariantSeparatorsPath.contains("/capture/") }
            .filter { it.readText().contains("UserScreenshotCommand") }.map { it.name }.toList()
        assertEquals(emptyList<String>(), offenders)
    }
}
