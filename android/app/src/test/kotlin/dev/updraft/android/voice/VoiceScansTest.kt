package dev.updraft.android.voice

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source scans for invariants A10 and A14 on the voice code: audio is never stored or sent by Updraft, no download is started, the microphone service
 * starts only behind a permit, and no background trigger exists. They are tested on deliberate violations so that they cannot pass by finding nothing.
 */
class VoiceScansTest {
    private val root = File("src/main/kotlin")
    private val sources = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    private fun rel(f: File) = f.invariantSeparatorsPath.substringAfter("src/main/kotlin/")
    private fun code(text: String): String = Regex("/\\*[\\s\\S]*?\\*/").replace(text, "").lines().joinToString("\n") { it.substringBefore("//") }
    private val voiceFiles = sources.filter { rel(it).startsWith("dev/updraft/android/voice/") || rel(it) == "dev/updraft/android/VoiceService.kt" }

    private val storageWords = listOf(
        "java.io.File", "FileOutputStream", "FileWriter", "RandomAccessFile", "java.nio.file", "openFileOutput", "MediaRecorder(", "MediaCodec", "MediaMuxer",
        "okhttp3", "java.net.", "Socket", "HttpURLConnection", "ContentResolver", "MediaStore", "getExternal", "cacheDir", "filesDir", "SharedPreferences", "FileTextStore", "AuditEntry",
    )

    private fun storageUses(text: String): List<String> = code(text).let { c -> storageWords.filter { c.contains(it) } }

    @Test fun theVoiceCodeHasNoFileSocketOrEncoderAndAudioStaysInMemory() {
        assertTrue(voiceFiles.size >= 6)
        val bad = voiceFiles.flatMap { f -> storageUses(f.readText()).map { "${rel(f)}: $it" } }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun theStorageScanFindsEachWord() {
        for (w in storageWords) assertTrue(w, storageUses("val x = $w").isNotEmpty())
        assertEquals(emptyList<String>(), storageUses("val p = ParcelFileDescriptor.createPipe()"))
    }

    @Test fun theOnlyPlaceAudioLeavesTheHubIsTheRecognisersPipe() {
        val pipes = voiceFiles.filter { code(it.readText()).contains("createPipe") }.map { rel(it) }
        assertEquals(listOf("dev/updraft/android/voice/PlatformSpeechEngine.kt"), pipes)
    }

    @Test fun noLanguageDownloadIsEverStarted() {
        val bad = sources.filter { code(it.readText()).let { c -> c.contains("triggerModelDownload") || c.contains("ACTION_INSTALL_TTS_DATA") || c.contains("DownloadManager") } }.map { rel(it) }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun theNetworkRecogniserIsCreatedOnlyForTheEngineThatIsMarkedAsUsingTheNetwork() {
        val src = code(File("src/main/kotlin/dev/updraft/android/voice/PlatformSpeechEngine.kt").readText())
        assertTrue(src.contains("override val usesNetwork: Boolean = !onDevice"))
        assertTrue(src.contains("createOnDeviceSpeechRecognizer"))
        assertTrue(src.contains("EXTRA_PREFER_OFFLINE, onDevice"))
    }

    @Test fun theMicrophoneServiceIsStartedOnlyByTheRuntimeAfterAPermit() {
        val starters = sources.filter { code(it.readText()).let { c -> c.contains("startForegroundService") || c.contains("startForeground(") } }.map { rel(it) }.sorted().filter { it != "dev/updraft/android/RecordingService.kt" && it != "dev/updraft/android/capture/CaptureRuntime.kt" } // the screen-recording pair is pinned by CaptureScansTest
        assertEquals(listOf("dev/updraft/android/VoiceService.kt", "dev/updraft/android/voice/VoiceRuntime.kt"), starters)
        val rt = code(File("src/main/kotlin/dev/updraft/android/voice/VoiceRuntime.kt").readText())
        assertTrue("a permit is granted before the service is started", rt.indexOf("permit.grant(") in 0 until rt.indexOf("startForegroundService"))
        val svc = code(File("src/main/kotlin/dev/updraft/android/VoiceService.kt").readText())
        assertTrue("the service consumes the permit before it goes foreground", svc.indexOf("permit.consume()") in 0 until svc.indexOf("startForeground("))
        assertTrue(svc.contains("FOREGROUND_SERVICE_TYPE_MICROPHONE"))
        assertTrue(svc.contains("START_NOT_STICKY"))
    }

    @Test fun theServiceReadsTheActionOfItsIntentAndNothingElse() {
        val svc = code(File("src/main/kotlin/dev/updraft/android/VoiceService.kt").readText())
        for (w in listOf("extras", "getStringExtra", "getData", "getParcelable", "getSerializable", "intent.data")) assertFalse(w, svc.contains(w))
        assertTrue(svc.contains("intent?.action"))
    }

    @Test fun noBackgroundTriggerExistsInTheApp() {
        val bad = listOf("BOOT_COMPLETED", "AlarmManager", "WorkManager", "JobScheduler", "BroadcastReceiver", "registerReceiver", "ACTION_PACKAGE_REPLACED", "SCHEDULE_EXACT_ALARM")
        val hits = sources.flatMap { f -> code(f.readText()).let { c -> bad.filter { c.contains(it) }.map { "${rel(f)}: $it" } } }
        assertEquals(emptyList<String>(), hits)
    }

    @Test fun onlyTheRuntimeStartsListeningAndOnlyFromTheTwoTouches() {
        val starts = sources.filter { code(it.readText()).contains("controller.start(") }.map { rel(it) }
        assertEquals(listOf("dev/updraft/android/voice/VoiceRuntime.kt"), starts)
        val rt = code(File("src/main/kotlin/dev/updraft/android/voice/VoiceRuntime.kt").readText())
        assertEquals("begin is called from the ask mic and the pill mic only", 2, Regex("""begin\(ListenOrigin\.""").findAll(rt).count())
        assertTrue(rt.contains("private fun begin("))
    }

    @Test fun theRunSideIsReachedOnlyThroughTheHostLinkAndTheUtteranceType() {
        val rt = code(File("src/main/kotlin/dev/updraft/android/voice/VoiceRuntime.kt").readText())
        assertTrue(rt.contains("host?.start(u)"))
        assertFalse(rt.contains("Utterance.spoken") || rt.contains("Utterance.typed"))
        val impls = sources.filter { Regex("""class\s+\w+[^{]*\)\s*:\s*HostLink\b""").containsMatchIn(code(it.readText())) }.map { rel(it) }
        assertEquals(listOf("dev/updraft/android/service/ServiceHost.kt"), impls)
    }

    @Test fun aClauseOfASentenceIsStartedThroughTheSameDoorAndTheRuntimeNeverMakesAnUtterance() {
        val rt = code(File("src/main/kotlin/dev/updraft/android/voice/VoiceRuntime.kt").readText())
        // R1, R6: the voice layer reaches the run side only through the host link, with the Utterance the controller made
        assertTrue(rt.contains("host.startClause(u, streamed)"))
        assertFalse(rt.contains("Utterance.spoken") || rt.contains("Utterance.typed"))
        for (bad in listOf("ActionExecutor", "GateToken", "Hands", "Actor", "DeviceSurface", "perform(")) assertFalse(bad, rt.contains(bad))
        val link = code(File("src/main/kotlin/dev/updraft/android/service/RunPort.kt").readText())
        assertEquals("one door for a run, one for a clause", 2, Regex("fun start(Clause)?\\(u: Utterance").findAll(link).count())
    }

    @Test fun theCaptionAndTheStatesAreShownNeverStoredAndNeverLogged() {
        val rt = code(File("src/main/kotlin/dev/updraft/android/voice/VoiceRuntime.kt").readText())
        val ui = rt.substringAfter("the live caption, the states and the haptic").substringBefore("private companion object")
        for (w in listOf("Log.", "println", "File", "SharedPreferences", "settings.copy", "auditLog", "AuditEntry", "perf.")) assertFalse(w, ui.contains(w))
        assertTrue(ui.contains("clearCaption") && ui.contains("CAPTION_CLEAR_MS"))
    }

    @Test fun theSpeakerOnlyTakesCatalogOrSayText() {
        val rt = code(File("src/main/kotlin/dev/updraft/android/voice/VoiceRuntime.kt").readText())
        assertTrue(rt.contains("SpokenText.say(text)") && rt.contains("SpokenText.catalog(text)"))
        val calls = Regex("""speaker\.speak\((.*)\)""").findAll(rt).map { it.groupValues[1] }.toList()
        assertTrue(calls.isNotEmpty() && calls.all { it.startsWith("SpokenText.") })
    }

    @Test fun theSessionIsBuiltInOnePlaceByTheFlavorsFactory() {
        val host = code(File("src/main/kotlin/dev/updraft/android/service/ServiceHost.kt").readText())
        assertEquals(1, Regex("""RunSessions\.build\(""").findAll(host).count())
        assertFalse(host.contains("ModelDriveSession"))
        val play = File("src/play/kotlin/dev/updraft/android/service/RunSessions.kt").readText()
        assertFalse(play.contains("ModelDriveSession"))
        assertTrue(File("src/full/kotlin/dev/updraft/android/service/RunSessions.kt").readText().contains("ModelDriveSession.create"))
    }
}
