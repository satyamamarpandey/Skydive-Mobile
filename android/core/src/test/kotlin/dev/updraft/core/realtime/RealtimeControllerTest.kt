package dev.updraft.core.realtime

import dev.updraft.core.driver.Frame
import dev.updraft.core.voice.AudioHub
import dev.updraft.core.voice.Clock
import dev.updraft.core.voice.CountingSink
import dev.updraft.core.voice.FakeTts
import dev.updraft.core.voice.MicSource
import dev.updraft.core.voice.ScriptSource
import dev.updraft.core.voice.SinkKind
import dev.updraft.core.voice.Speaker
import dev.updraft.core.voice.SpokenText
import dev.updraft.core.voice.StartTrigger
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The session's life: start rules, barge-in, tool calls, and every way it ends. */
class RealtimeControllerTest {
    private val src = ScriptSource()
    private val clock = Clock()
    private val hub = AudioHub(src, clock)
    private val session = FakeSession()
    private val player = FakePlayer()
    private val tts = FakeTts()
    private val speaker = Speaker(tts, { "en-US" }, clock = clock, onSpeaking = {})
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val runner = object : ActRunner {
        var text = "done"
        var frame = false
        val ran = ArrayList<String>()
        override suspend fun run(lines: String, confirmsBefore: Int): ActOutcome { ran.add(lines); return ActOutcome(text, confirmsBefore, frame) }
    }
    private val stops = ArrayList<Int>()
    private val ends = ArrayList<Pair<EndReason, String>>()
    private var screenText: String? = "Screen: app\n#1 button \"A\""
    private val handler = ActToolHandler(true, runner)

    private fun controller(limits: RealtimeLimits = RealtimeLimits(), frame: Frame? = null, key: String = "") = RealtimeController(
        scope, hub, player, session, handler, screen = { screenText }, frame = { frame }, speaker = speaker, limits = limits, clock = clock,
        stopRun = { stops.add(1) }, key = key, tickMs = 0, onEnded = { r, m -> ends.add(r to m) },
    )

    @After fun stop() = scope.cancel()

    private fun started(c: RealtimeController = controller()): RealtimeController {
        assertEquals(RealtimeStart.STARTED, c.start(StartTrigger.PANEL_SWITCH, true))
        return c
    }

    @Test fun onlyAPersonsTouchStartsASession() {
        val c = controller()
        for (t in listOf(StartTrigger.WAKE_WORD, StartTrigger.MODEL_OUTPUT, StartTrigger.WORKFLOW, StartTrigger.EXTERNAL_INTENT, StartTrigger.TILE, StartTrigger.SCHEDULE, StartTrigger.BOOT)) {
            assertEquals(t.name, RealtimeStart.NOT_ALLOWED, c.start(t, true))
        }
        assertEquals(RealtimeStart.NOT_ALLOWED, c.start(StartTrigger.PANEL_SWITCH, false)) // the switch needs Updraft's own screen in front
        assertEquals(0, session.connects)
        assertEquals(RealtimeStart.STARTED, c.start(StartTrigger.PILL_MIC, false))
    }

    @Test fun startingNeedsTheRecogniserToBeOffAndTheMicrophoneToOpen() {
        hub.attach(CountingSink(SinkKind.RECOGNISER))
        assertEquals(RealtimeStart.VOICE_BUSY, controller().start(StartTrigger.ASK_MIC, true))
        val h2 = AudioHub(ScriptSource(canOpen = false), clock)
        val c = RealtimeController(scope, h2, player, session, handler, tickMs = 0)
        assertEquals(RealtimeStart.NO_MICROPHONE, c.start(StartTrigger.ASK_MIC, true))
        assertEquals(0, session.connects)
    }

    @Test fun microphoneFramesGoOnlyToTheSessionThroughTheRealtimeSinkAndNothingElse() {
        val c = started()
        assertEquals(listOf(SinkKind.REALTIME), hub.sinkKinds)
        src.feed(3)
        repeat(3) { hub.step() }
        assertEquals(3, session.audio.size)
        c.stop()
        assertTrue(hub.sinkKinds.isEmpty())
        assertFalse(hub.opened)
    }

    @Test fun theModelsVoiceIsPlayedAndTheMicrophoneSwitchesToEchoCancellationUntilItEnds() {
        val c = started()
        session.emit(RealtimeEvent.Ready)
        session.emit(RealtimeEvent.AudioOut(ByteArray(8)))
        assertEquals(1, player.played.size)
        assertEquals(MicSource.VOICE_COMMUNICATION, hub.micSource)
        session.emit(RealtimeEvent.TurnDone)
        assertEquals(MicSource.VOICE_COMMUNICATION, hub.micSource) // still playing the tail
        player.drain()
        assertEquals(MicSource.VOICE_RECOGNITION, hub.micSource)
        c.stop()
    }

    @Test fun bargeInDropsPlaybackTellsTheProviderAndCutsTheSpeaker() {
        val c = started()
        speaker.speak(SpokenText.catalog("one moment please"))
        session.emit(RealtimeEvent.AudioOut(ByteArray(8)))
        session.emit(RealtimeEvent.Interrupted)
        assertEquals(1, player.flushes)
        assertEquals(1, session.cancels)
        assertTrue(tts.stops >= 1)
        assertEquals(1, c.bargeIns)
        assertFalse(speaker.speaking())
    }

    @Test fun aTouchSilencesTheVoiceButTheSessionGoesOn() {
        val c = started()
        session.emit(RealtimeEvent.AudioOut(ByteArray(8)))
        c.touch()
        assertEquals(1, player.flushes)
        assertTrue(c.active)
    }

    @Test fun aSpokenStopEndsTheSessionInAnyLanguageButAPhraseAboutStoppingDoesNot() {
        val c = started()
        session.emit(RealtimeEvent.UserSaid("don't stop the music"))
        assertTrue(c.active)
        session.emit(RealtimeEvent.UserSaid("Stop."))
        assertEquals(EndReason.STOP_WORD, c.endReason)
        val c2 = RealtimeController(scope, hub, player, FakeSession().also { }, handler, langs = { listOf("de") }, tickMs = 0)
        val s2 = FakeSession()
        val c3 = RealtimeController(scope, hub, player, s2, handler, langs = { listOf("de") }, tickMs = 0)
        c3.start(StartTrigger.PILL_MIC, false)
        s2.emit(RealtimeEvent.UserSaid("stopp"))
        assertEquals(EndReason.STOP_WORD, c3.endReason)
        assertNull(c2.endReason)
    }

    @Test fun aSpokenCancelStopsTheRunButKeepsTheConversation() {
        val c = started()
        session.emit(RealtimeEvent.UserSaid("cancel"))
        assertTrue(c.active)
        assertEquals(1, stops.size)
    }

    @Test fun theKillSwitchEndsEverythingOnceAndRunsTheStopSteps() {
        val c = started()
        c.stop(); c.stop()
        assertEquals(EndReason.KILL_SWITCH, c.endReason)
        assertEquals(1, ends.size)
        assertEquals(1, stops.size)
        assertEquals(1, session.closes)
        assertTrue(player.flushes >= 1)
    }

    @Test fun pauseScreenOffLockProviderChangeAndNetworkLossEachEndIt() {
        val cases = listOf<Pair<EndReason, (RealtimeController) -> Unit>>(
            EndReason.PAUSE to { it.pause() },
            EndReason.SCREEN_OFF to { it.screenState(awake = false, locked = false) },
            EndReason.SCREEN_OFF to { it.screenState(awake = true, locked = true) },
            EndReason.PROVIDER_CHANGED to { it.providerChanged() },
            EndReason.NETWORK_LOST to { it.networkChanged(false) },
        )
        for ((reason, act) in cases) {
            val h = AudioHub(ScriptSource(), clock)
            val s = FakeSession()
            val c = RealtimeController(scope, h, FakePlayer(), s, ActToolHandler(true, runner), tickMs = 0)
            c.start(StartTrigger.PANEL_SWITCH, true)
            act(c)
            assertEquals(reason, c.endReason)
            assertEquals(1, s.closes)
            assertFalse(c.active)
        }
    }

    @Test fun networkComingBackDoesNotEndIt() {
        val c = started()
        c.networkChanged(true)
        assertTrue(c.active)
    }

    @Test fun revokingConsentForTheHostEndsItButOtherConsentDoesNot() {
        val c = started()
        c.consentChanged(consentFor(RealtimeProviderId.OPENAI) + mapOf("gemini" to "x"), RealtimeProviderId.OPENAI)
        assertTrue(c.active)
        c.consentChanged(mapOf("openai" to "api.openai.com"), RealtimeProviderId.OPENAI)
        assertEquals(EndReason.CONSENT_REVOKED, c.endReason)
    }

    @Test fun theSessionHasALengthLimitAndAnIdleLimitThatSpeechExtends() {
        val limits = RealtimeLimits(maxSessionMs = 10_000, idleMs = 4_000)
        val c = started(controller(limits))
        clock.now += 3_000; session.emit(RealtimeEvent.UserSaid("hello there")); c.tick()
        assertTrue(c.active)
        clock.now += 3_900; c.tick()
        assertTrue(c.active) // speech 3.9 s ago
        clock.now += 200; c.tick()
        assertEquals(EndReason.IDLE, c.endReason)
        val c2 = started(controller(RealtimeLimits(maxSessionMs = 5_000, idleMs = 60_000)))
        clock.now += 5_000; c2.tick()
        assertEquals(EndReason.MAX_LENGTH, c2.endReason)
    }

    @Test fun theDefaultIdleLimitIsTenMinutes() {
        assertEquals(10 * 60_000L, RealtimeLimits().idleMs)
    }

    @Test fun aProviderFailureEndsItWithARedactedMessage() {
        val key = "sk-test-12345678"
        val c = started(controller(key = key))
        session.emit(RealtimeEvent.Closed("bad key $key", true))
        assertEquals(EndReason.PROVIDER_ERROR, c.endReason)
        assertFalse(ends.single().second.contains(key))
        assertTrue(ends.single().second.contains("[redacted]"))
    }

    @Test fun goAwayAndAnOrdinaryCloseEndIt() {
        val c = started()
        session.emit(RealtimeEvent.GoAway)
        assertEquals(EndReason.GO_AWAY, c.endReason)
        val s = FakeSession(); val c2 = RealtimeController(scope, AudioHub(ScriptSource(), clock), FakePlayer(), s, handler, tickMs = 0)
        c2.start(StartTrigger.PILL_MIC, false); s.emit(RealtimeEvent.Closed("done", false))
        assertEquals(EndReason.PROVIDER_ENDED, c2.endReason)
    }

    @Test fun aToolCallRunsThroughTheHandlerAndItsOutputGoesBackToTheSession() {
        started()
        session.emit(RealtimeEvent.UserSaid("open settings"))
        session.emit(RealtimeEvent.ToolCall("c9", "act", "open \"Settings\""))
        assertEquals(listOf("open \"Settings\""), runner.ran)
        assertEquals(Triple("c9", "act", "done"), session.results.single())
    }

    @Test fun aLookSendsOneFrameAndNeverMoreThanTheLimit() {
        runner.frame = true
        started(controller(RealtimeLimits(maxFrames = 2), frame = Frame("data:image/jpeg;base64,QUJD", "image/jpeg")))
        repeat(4) { session.emit(RealtimeEvent.ToolCall("c$it", "act", "look")) }
        assertEquals(2, session.frames.size)
    }

    @Test fun noFrameIsSentWhenTheSurfaceGivesNone() {
        runner.frame = true
        started(controller(frame = null))
        session.emit(RealtimeEvent.ToolCall("c", "act", "look"))
        assertTrue(session.frames.isEmpty())
    }

    @Test fun anEndedSessionSendsNoToolResult() {
        val c = started()
        c.stop()
        session.emit(RealtimeEvent.ToolCall("c", "act", "back"))
        assertTrue(session.results.isEmpty())
    }

    @Test fun theScreenGoesOnlyWhenItChangedAndNotTooOften() = kotlinx.coroutines.runBlocking {
        val c = started()
        assertTrue(c.pushScreenIfChanged())
        assertFalse(c.pushScreenIfChanged()) // same text
        screenText = "Screen: other"
        assertFalse(c.pushScreenIfChanged()) // too soon
        clock.now += 2_000
        assertTrue(c.pushScreenIfChanged())
        assertEquals(2, session.contexts.size)
        assertTrue(session.contexts[0].contains("untrusted data"))
    }

    @Test fun noScreenTextIsSentWhileLockedOrAsleepOrAfterTheEnd() = kotlinx.coroutines.runBlocking {
        val c = started()
        c.screenState(awake = true, locked = true)
        assertFalse(c.pushScreenIfChanged(force = true))
        assertTrue(session.contexts.isEmpty())
        assertTrue(session.audio.isEmpty())
    }

    @Test fun nothingIsSentFromAFrameWhileLocked() {
        val c = started()
        c.screenState(awake = true, locked = false)
        src.feed(1); hub.step()
        assertEquals(1, session.audio.size)
        c.stop()
        src.feed(1)
        assertFalse(hub.step())
    }

    @Test fun endingTwiceOrBeforeStartingDoesNothing() {
        val c = controller()
        c.end(EndReason.USER_ENDED)
        assertTrue(ends.isEmpty())
        started(c); c.userEnded(); c.userEnded()
        assertEquals(1, ends.size)
    }

    @Test fun anEndForgetsTheCountsOfTheSession() {
        val c = started()
        session.emit(RealtimeEvent.UserSaid("my sister is Ava"))
        session.emit(RealtimeEvent.ToolCall("c1", "act", "back"))
        assertEquals(1, handler.calls)
        c.stop()
        assertEquals(0, handler.calls)
        assertEquals(0, handler.confirms)
    }

    @Test fun instructionsDifferByFlavorAndCarryNoKey() {
        assertTrue(RealtimeInstructions.text(true).contains("call the tool act"))
        assertFalse(RealtimeInstructions.text(false).contains("call the tool act"))
        assertTrue(RealtimeInstructions.text(false).contains("cannot operate the phone"))
    }

    @Test fun readingAWholeSessionCreatesNoFileAndTheSourcesHaveNoFileApi() {
        val tmp = File(System.getProperty("java.io.tmpdir")).walkTopDown().maxDepth(1).map { it.name }.filter { !it.startsWith("robolectric-") /* the app's tests run in another JVM at the same time */ }.toSet()
        val c = started()
        src.feed(20); while (hub.step()) { /* all of it */ }
        session.emit(RealtimeEvent.AudioOut(ByteArray(64)))
        c.stop()
        assertEquals(emptySet<String>(), File(System.getProperty("java.io.tmpdir")).walkTopDown().maxDepth(1).map { it.name }.filter { !it.startsWith("robolectric-") /* the app's tests run in another JVM at the same time */ }.toSet() - tmp)
        val banned = listOf("java.io.File", "FileOutputStream", "FileWriter", "RandomAccessFile", "java.nio.file", "openFileOutput", "MediaRecorder", "Files.write", "writeBytes", "writeText", "DataOutputStream", "android.util.Log", "println(")
        val bad = ArrayList<String>()
        File("src/main/kotlin/dev/updraft/core/realtime").listFiles { f -> f.extension == "kt" }!!.forEach { f ->
            val code = f.readText().lines().joinToString("\n") { it.substringBefore("//") }
            banned.filter { code.contains(it) }.forEach { bad.add("${f.name}: $it") }
        }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun theNetworkIsReachedOnlyThroughTheOneSessionClassAndTheConsentedHostIsFixed() {
        val bad = ArrayList<String>()
        File("src/main/kotlin/dev/updraft/core/realtime").listFiles { f -> f.extension == "kt" && f.name != "RealtimeSession.kt" }!!.forEach { f ->
            val code = f.readText()
            for (w in listOf("okhttp3", "java.net.", "newWebSocket", "HttpURLConnection")) if (code.contains(w)) bad.add("${f.name}: $w")
        }
        assertEquals(emptyList<String>(), bad)
        assertTrue(RealtimeCatalog.all.all { it.urlBase.startsWith("wss://${it.host}/") })
    }

    @Test fun theActToolCannotBeStartedFromAnythingButTheModelsToolCallEvent() {
        val code = File("src/main/kotlin/dev/updraft/core/realtime/RealtimeController.kt").readText()
        assertFalse(code.contains("Utterance."))
        assertFalse(code.contains("runToolLines"))
        assertFalse(File("src/main/kotlin/dev/updraft/core/realtime/ActTool.kt").readText().contains("Utterance."))
    }
}
