package dev.updraft.android.capture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source scans for phases A11 and A12 (invariants A4, A10, A14): a recording cannot be started by anything but a touch in a screen, the consent dialog
 * and the projection live in one place, a capture never leaves the private cache except through the share sheet, nothing records sound, the wake word
 * has no engine in this build, and no model runtime was added.
 */
class CaptureScansTest {
    private val roots = listOf("src/main/kotlin", "src/full/kotlin", "src/play/kotlin")
    private val sources = roots.flatMap { r -> File(r).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }

    private fun code(f: File): String {
        val noBlock = Regex("/\\*[\\s\\S]*?\\*/").replace(f.readText(), "")
        return noBlock.lines().joinToString("\n") { it.substringBefore("//") }
    }

    private fun rel(f: File) = f.invariantSeparatorsPath.substringAfter("kotlin/")

    private fun filesWith(vararg words: String): Set<String> = sources.filter { f -> val c = code(f); words.any { c.contains(it) } }.map { rel(it) }.toSet()

    @Test fun onlyAScreenMakesARecordRequest() {
        assertTrue(sources.size > 40)
        val makers = filesWith("RecordRequest.fromTouch(")
        assertTrue(makers.toString(), makers.isNotEmpty())
        for (m in makers) assertTrue("$m is not a screen", m.startsWith("dev/updraft/android/ui/"))
    }

    @Test fun theControllerOfTheScreensOnlyPassesARequestOnAndNeverMakesOne() {
        val c = code(File("src/main/kotlin/dev/updraft/android/model/AppController.kt"))
        assertFalse(c.contains("fromTouch"))
        assertTrue(c.contains("fun record(r: RecordRequest)"))
    }

    @Test fun nothingStartsTheRecordingServiceExceptTheRecorderAfterConsent() {
        assertEquals(setOf("dev/updraft/android/capture/CaptureRuntime.kt"), filesWith("RecordingService::class.java").filter { !it.endsWith("RecordingService.kt") }.toSet())
        assertEquals(setOf("dev/updraft/android/capture/CaptureRuntime.kt"), filesWith("startForegroundService").filter { f -> code(File("src/main/kotlin/$f")).contains("RecordingService") }.toSet())
        val c = code(File("src/main/kotlin/dev/updraft/android/capture/CaptureRuntime.kt"))
        assertTrue("the permit is granted right before the start", c.indexOf("runtime.permit.grant()") in 0 until c.indexOf("startForegroundService"))
    }

    @Test fun theProjectionAndTheConsentDialogLiveInOnePlace() {
        assertEquals(setOf("dev/updraft/android/capture/CaptureRuntime.kt"), filesWith("MediaProjection", "createScreenCaptureIntent", "createVirtualDisplay"))
        assertEquals(setOf("dev/updraft/android/capture/CaptureRuntime.kt"), filesWith("createScreenCaptureIntent"))
        // the activity only starts the dialog and forwards the answer
        val a = code(File("src/main/kotlin/dev/updraft/android/MainActivity.kt"))
        assertTrue(a.contains("onConsentResult") && a.contains("consentLauncher"))
        assertFalse(a.contains("MediaProjection"))
    }

    @Test fun aRecordingHasNoSound() {
        val c = code(File("src/main/kotlin/dev/updraft/android/capture/CaptureRuntime.kt"))
        assertFalse(c.contains("setAudioSource") || c.contains("AudioSource") || c.contains("setAudioEncoder"))
        assertTrue(c.contains("VideoSource.SURFACE"))
    }

    @Test fun capturesAreWrittenOnlyToTheCacheFolderAndSharedOnlyThroughTheProvider() {
        val rt = code(File("src/main/kotlin/dev/updraft/android/capture/CaptureRuntime.kt"))
        assertTrue(rt.contains("File(context.cacheDir, DIR)"))
        for (bad in listOf("getExternalFilesDir", "getExternalStorage", "MediaStore", "WRITE_EXTERNAL", "filesDir", "externalCacheDir")) assertFalse(bad, rt.contains(bad))
        assertEquals(setOf("dev/updraft/android/capture/ShareSheet.kt"), filesWith("FileProvider.getUriForFile"))
        val xml = File("src/main/res/xml/capture_paths.xml").readText()
        assertEquals(1, Regex("<cache-path ").findAll(xml).count())
        assertFalse(xml.contains("<external") || xml.contains("<files-path") || xml.contains("<root-path"))
    }

    @Test fun theScreenshotCodeWritesNothingAndTheShareSheetIsTheOnlyOtherStartActivity() {
        val a = code(File("src/main/kotlin/dev/updraft/android/service/ActionExecutor.kt")).substringAfter("class AndroidScreenshots")
        for (bad in listOf("FileOutputStream", "openFileOutput", "File(", "writeBytes", "MediaStore")) assertFalse(bad, a.contains(bad))
        assertTrue(a.contains("ScreenshotSource.failure(") && a.contains("ScreenshotSource.fullFailure(") && a.contains("hw.close()"))
        assertTrue(a.contains("takeScreenshotOfWindow") && a.contains("UPSIDE_DOWN_CAKE"))
        assertTrue(a.contains("FrameSpec.scaledSize") && a.contains("FrameSpec.JPEG_QUALITY"))
        assertTrue(code(File("src/main/kotlin/dev/updraft/android/capture/ShareSheet.kt")).contains("startActivity("))
    }

    @Test fun theUsersScreenshotCommandIsLookedAtOnlyByTheServiceHostsRunEntry() {
        assertEquals(setOf("dev/updraft/android/service/ServiceHost.kt"), filesWith("UserScreenshotCommand", "userShot"))
        val h = code(File("src/main/kotlin/dev/updraft/android/service/ServiceHost.kt"))
        val entry = h.substringAfter("override fun start(u: Utterance, prelude: dev.updraft.core.agent.RunPrelude?): Boolean {").substringBefore("override fun running()")
        assertTrue("it is checked before the planner is built", entry.indexOf("UserScreenshotCommand.matches") < entry.indexOf("session()"))
    }

    @Test fun theWakeWordHasNoEngineInThisBuildAndOnlyOpensListening() {
        val w = code(File("src/main/kotlin/dev/updraft/android/voice/AndroidWake.kt"))
        assertTrue(w.contains("const val AVAILABLE = false") && w.contains("WakeWordEngine? = null"))
        val rt = code(File("src/main/kotlin/dev/updraft/android/voice/VoiceRuntime.kt"))
        val opener = rt.substringAfter("ListenOpener {").substringBefore("\n        )")
        assertTrue(opener.contains("ListenOrigin.WAKE_WORD"))
        for (bad in listOf("startRun", "Utterance", "ensureService", "permit.grant")) assertFalse("the wake path mentions $bad", opener.contains(bad))
    }

    @Test fun noModelRuntimeAndNoModelFileIsInTheBuild() {
        // The version catalog lists the libraries the spec allows later (1.3); what is on a classpath is the module files and the allowed list.
        val gradle = File("build.gradle.kts").readText() + File("../core/build.gradle.kts").readText() + File("../gradle/allowed-deps.txt").readText()
        for (bad in listOf("onnxruntime", "litert", "tensorflow", "porcupine", "vosk", "whisper")) assertFalse(bad, gradle.lowercase().contains(bad))
        assertTrue(File("src/main/assets").walkTopDown().none { it.isFile })
        assertEquals("""{"wakeword":null,"vad":null,"whisper":null,"offline":null}""", Regex("\\s+").replace(File("models.lock.json").readText().substringAfter("\"models\":").substringBeforeLast("}"), ""))
    }
}
