package dev.updraft.android.realtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source scans for A14: the one way a live conversation starts, where its audio can go, and that every end condition has a caller. */
class RealtimeScansTest {
    private val root = File("src/main/kotlin")
    private val sources = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    private fun rel(f: File) = f.invariantSeparatorsPath.substringAfter("src/main/kotlin/")
    private fun code(text: String): String = Regex("/\\*[\\s\\S]*?\\*/").replace(text, "").lines().joinToString("\n") { it.substringBefore("//") }
    private fun src(path: String) = code(File("src/main/kotlin/$path").readText())

    @Test fun onlyTheControllerOfTheScreensCallsTalk() {
        val callers = sources.filter { Regex("""\.talk\(\)""").containsMatchIn(code(it.readText())) }.map { rel(it) }
        assertEquals(listOf("dev/updraft/android/model/AppController.kt"), callers)
        val ui = sources.filter { rel(it).startsWith("dev/updraft/android/ui/") }.filter { code(it.readText()).contains(".talk()") }
        assertTrue("a screen reaches talk only through AppController.talkLive", ui.isEmpty())
    }

    @Test fun theLiveStartTriggerIsUsedOnlyByTheHostAndTheVoiceRuntime() {
        val users = sources.filter { code(it.readText()).contains("StartTrigger.TALK_LIVE") }.map { rel(it) }.sorted()
        assertEquals(listOf("dev/updraft/android/realtime/RealtimeHost.kt", "dev/updraft/android/voice/VoiceRuntime.kt"), users)
    }

    @Test fun theLiveCodeHasNoFileAndNoSocketOfItsOwn() {
        val bad = listOf("java.io.File", "FileOutputStream", "FileWriter", "RandomAccessFile", "java.nio.file", "MediaRecorder(", "MediaCodec", "okhttp3", "java.net.", "Socket", "SharedPreferences", "cacheDir", "filesDir", "ContentResolver", "MediaStore")
        val files = sources.filter { rel(it).startsWith("dev/updraft/android/realtime/") }
        assertTrue(files.size >= 2)
        val hits = files.flatMap { f -> code(f.readText()).let { c -> bad.filter { c.contains(it) }.map { "${rel(f)}: $it" } } }
        assertEquals(emptyList<String>(), hits)
    }

    @Test fun theSessionIsMadeByTheCoreFactoryWhichRefusesWithoutConsent() {
        val c = src("dev/updraft/android/AppContainer.kt")
        assertTrue(c.contains("WsRealtimeSession.create("))
        assertEquals("one place builds a session", 1, sources.count { code(it.readText()).contains("WsRealtimeSession.create(") })
    }

    @Test fun actIsDeclaredOnlyWhenTheFlavorAllowsItAndFromNowhereElse() {
        val c = src("dev/updraft/android/AppContainer.kt")
        assertTrue(c.contains("actAllowedByFlavor = Flavor.MODEL_PLANNED_DRIVE"))
        val h = src("dev/updraft/android/realtime/RealtimeHost.kt")
        assertTrue(h.contains("val withAct = actAllowedByFlavor && liveAct != null"))
        val makers = sources.filter { code(it.readText()).let { t -> t.contains("ActToolHandler(") || t.contains("AgentActRunner(") } }.map { rel(it) }.sorted()
        assertEquals(listOf("dev/updraft/android/realtime/RealtimeHost.kt", "dev/updraft/android/service/ServiceHost.kt"), makers)
    }

    @Test fun everyEndConditionHasACallerInTheApp() {
        val host = src("dev/updraft/android/service/ServiceHost.kt")
        assertTrue("Stop and Revoke all", host.contains("stopRealtime = { container.realtime.stop() }"))
        assertTrue("touch to pause", host.contains("pauseRealtime = { container.realtime.pause() }"))
        assertTrue("screen state", host.contains("container.realtime.screenState("))
        assertTrue("a touch outside", host.contains("container.realtime.touch()"))
        assertTrue("the service going away", host.contains("container.realtime.stop()"))
        val voice = src("dev/updraft/android/voice/VoiceRuntime.kt")
        assertTrue("the microphone service off", voice.contains("container.realtime.stop()"))
        val ctl = src("dev/updraft/android/model/AppController.kt")
        assertTrue("provider and consent changes", ctl.contains("env.realtime?.settingsChanged(next)"))
        val rt = src("dev/updraft/android/realtime/RealtimeHost.kt")
        for (w in listOf("fun stop()", "fun pause()", "fun screenState(", "fun networkChanged(", "override fun settingsChanged(", "override fun end()", "tickJob = scope.launch")) assertTrue(w, rt.contains(w))
        assertTrue("an unreachable server ends it as a lost network", rt.contains("it.unreachable"))
    }

    @Test fun noNetworkStatePermissionIsNeededBecauseNoneIsRequested() {
        assertFalse(sources.any { code(it.readText()).let { c -> c.contains("ConnectivityManager") || c.contains("ACCESS_NETWORK_STATE") } })
    }

    @Test fun theMicrophoneButtonsRefuseWhileALiveConversationHasTheMicrophone() {
        val v = src("dev/updraft/android/voice/VoiceRuntime.kt")
        assertTrue(v.indexOf("container.realtime.active") in 0 until v.indexOf("onDevice.prefetch(tag())\n        return when (controller"))
    }

    @Test fun theKeyIsReadFromTheControllerAtStartAndNeverStored() {
        val rt = src("dev/updraft/android/realtime/RealtimeHost.kt")
        assertFalse(rt.contains("putString") || rt.contains("write("))
        assertTrue(rt.contains("keys?.invoke("))
    }
}
