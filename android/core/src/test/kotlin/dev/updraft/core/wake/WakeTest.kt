package dev.updraft.core.wake

import dev.updraft.core.settings.Settings
import dev.updraft.core.settings.SettingsSanitizer
import dev.updraft.core.voice.AudioHub
import dev.updraft.core.voice.Clock
import dev.updraft.core.voice.CountingSink
import dev.updraft.core.voice.FRAME_SAMPLES
import dev.updraft.core.voice.ScriptSource
import dev.updraft.core.voice.SinkKind
import dev.updraft.core.voice.StartTrigger
import dev.updraft.core.voice.VoiceStartRules
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private val h1 = "a".repeat(64)
private val h2 = "b".repeat(64)
private val h3 = "c".repeat(64)

private class FakeEnv : WakeEnv {
    var screen = true; var lock = false; var saver = false
    override fun screenOn() = screen
    override fun locked() = lock
    override fun batterySaver() = saver
}

/** Phase A11: the wake word as an interface, a state machine and a policy. No engine and no model exist yet, so these use scripted fakes (the numerics are not tested: there is nothing to test them against). */
class WakeTest {
    private class Scripted(val scores: MutableList<Float> = ArrayList()) : WakeWordEngine {
        override val phrase = "Hey Updraft"
        var resets = 0
        var closed = 0
        var calls = 0
        var constant: Float? = null

        /** With no script: quiet for this many frames, then a loud phrase. */
        var quietFrames = 0
        override fun score(frame: ShortArray): Float {
            constant?.let { return it }
            calls++
            if (scores.isNotEmpty()) return scores.removeAt(0)
            return if (calls > quietFrames) 0.9f else 0f
        }
        override fun reset() { resets++ }
        override fun close() { closed++ }
    }

    private fun frame() = ShortArray(FRAME_SAMPLES)
    private fun detector(e: WakeWordEngine, t: Double = 0.5, got: MutableList<WakeEvent>) = WakeDetector(e, { t }, onWake = { got.add(it) })

    // ---------- the detector ----------

    @Test fun twoConsecutiveFramesAtTheThresholdAreOneDetection() {
        val got = ArrayList<WakeEvent>()
        val d = detector(Scripted(mutableListOf(0.6f, 0.7f)), got = got)
        d.onFrame(frame(), 0); assertTrue(got.isEmpty())
        d.onFrame(frame(), 80); assertEquals(1, got.size)
        assertEquals(80L, got[0].atMs)
    }

    @Test fun oneFrameAboveTheThresholdIsNotEnoughAndALowFrameResetsTheStreak() {
        val got = ArrayList<WakeEvent>()
        val d = detector(Scripted(mutableListOf(0.9f, 0.1f, 0.9f, 0.1f)), got = got)
        for (i in 0 until 4) d.onFrame(frame(), i * 80L)
        assertTrue(got.isEmpty())
    }

    @Test fun theThresholdIsAdjustableAndClamped() {
        val got = ArrayList<WakeEvent>()
        detector(Scripted(mutableListOf(0.6f, 0.6f)), t = 0.8, got = got).let { it.onFrame(frame(), 0); it.onFrame(frame(), 80) }
        assertTrue("0.6 is under a threshold of 0.8", got.isEmpty())
        // 0.1 is clamped up to 0.3: a score of 0.2 never counts
        detector(Scripted(mutableListOf(0.2f, 0.2f)), t = 0.1, got = got).let { it.onFrame(frame(), 0); it.onFrame(frame(), 80) }
        assertTrue(got.isEmpty())
        assertEquals(0.3, WakeLimits.clampThreshold(0.1), 0.0)
        assertEquals(0.9, WakeLimits.clampThreshold(5.0), 0.0)
        assertEquals(0.5, WakeLimits.clampThreshold(Double.NaN), 0.0)
    }

    @Test fun oneDetectionPerPhraseThenQuietForTwoSeconds() {
        val got = ArrayList<WakeEvent>()
        val e = Scripted().also { it.constant = 0.95f }
        val d = detector(e, got = got)
        var t = 0L
        repeat(10) { d.onFrame(frame(), t); t += 80 } // 800 ms of a loud phrase
        assertEquals(1, got.size)
        assertEquals("the engine is reset after a detection", 1, e.resets)
        t = 3_000
        d.onFrame(frame(), t); d.onFrame(frame(), t + 80)
        assertEquals(2, got.size)
    }

    @Test fun aNonNumberScoreCountsAsZeroAndAFrameOfTheWrongSizeIsIgnored() {
        val got = ArrayList<WakeEvent>()
        val e = Scripted(mutableListOf(Float.NaN, Float.NaN, 0.9f, 0.9f))
        val d = detector(e, got = got)
        d.onFrame(frame(), 0); d.onFrame(frame(), 80)
        d.onFrame(ShortArray(10), 160)
        assertEquals(2L, d.scored)
        assertTrue(got.isEmpty())
    }

    @Test fun theDetectionCarriesNoTextAndTheSinkIsOfTheWakeWordKind() {
        assertEquals("WakeEvent", WakeEvent(5).toString())
        assertEquals(SinkKind.WAKE_WORD, detector(Scripted(), got = ArrayList()).kind)
    }

    // ---------- the model lock ----------

    private fun lock(mel: String = h1, emb: String = h2, head: String = h3, melFile: String = "wake/mel.onnx", phrase: String = "Hey Updraft") =
        """{"schema":1,"models":{"wakeword":{"phrase":"$phrase","mel":{"file":"$melFile","sha256":"$mel"},"embedding":{"file":"wake/emb.onnx","sha256":"$emb"},"head":{"file":"wake/head.onnx","sha256":"$head"}},"vad":null}}"""

    private class Files(val lock: String?, val files: Map<String, ByteArray>) : WakeModelSource {
        override fun lock() = lock
        override fun read(file: String) = files[file]
    }

    @Test fun noLockFileANullEntryOrGarbageMeansNoModel() {
        assertEquals(WakeModelStatus.Absent, WakeModels.status(Files(null, emptyMap())))
        assertEquals(WakeModelStatus.Absent, WakeModels.status(Files("""{"schema":1,"models":{"wakeword":null}}""", emptyMap())))
        assertEquals(WakeModelStatus.Absent, WakeModels.status(Files("not json", emptyMap())))
        assertEquals(WakeModelStatus.Absent, WakeModels.status(Files("""{"schema":2,"models":{"wakeword":null}}""", emptyMap())))
        assertEquals(WakeModelStatus.Absent, WakeModels.status(Files("""{"schema":1}""", emptyMap())))
    }

    @Test fun anEntryThatIsNotThreePinnedFilesIsInvalid() {
        fun st(text: String) = WakeModels.status(Files(text, emptyMap()))
        assertTrue(st(lock(mel = "ABC")) is WakeModelStatus.Invalid)
        assertTrue(st(lock(mel = "A".repeat(64))) is WakeModelStatus.Invalid)
        assertTrue(st(lock(melFile = "../etc/passwd")) is WakeModelStatus.Invalid)
        assertTrue(st(lock(melFile = "/abs/mel.onnx")) is WakeModelStatus.Invalid)
        assertTrue(st(lock(phrase = "")) is WakeModelStatus.Invalid)
        assertTrue(st("""{"schema":1,"models":{"wakeword":{"phrase":"x"}}}""") is WakeModelStatus.Invalid)
        assertTrue(st("""{"schema":1,"models":{"wakeword":"yes"}}""") is WakeModelStatus.Invalid)
        val dup = lock().replace("wake/emb.onnx", "wake/mel.onnx")
        assertTrue(st(dup) is WakeModelStatus.Invalid)
    }

    @Test fun aSetIsReadyOnlyWhenEveryFileIsThereAndItsHashMatches() {
        val a = "mel".toByteArray(); val b = "emb".toByteArray(); val c = "head".toByteArray()
        val text = lock(WakeModels.sha256(a), WakeModels.sha256(b), WakeModels.sha256(c))
        val ok = WakeModels.status(Files(text, mapOf("wake/mel.onnx" to a, "wake/emb.onnx" to b, "wake/head.onnx" to c)))
        assertTrue(ok is WakeModelStatus.Ready)
        assertEquals("Hey Updraft", (ok as WakeModelStatus.Ready).set.phrase)
        assertEquals(WakeModelStatus.Missing("wake/head.onnx"), WakeModels.status(Files(text, mapOf("wake/mel.onnx" to a, "wake/emb.onnx" to b))))
        assertEquals(WakeModelStatus.Mismatch("wake/emb.onnx"), WakeModels.status(Files(text, mapOf("wake/mel.onnx" to a, "wake/emb.onnx" to "evil".toByteArray(), "wake/head.onnx" to c))))
    }

    @Test fun theShippedLockFileListsNoWakeWordModelUntilTheOwnerSuppliesOne() {
        val f = File("../app/models.lock.json")
        assertTrue("android/app/models.lock.json exists", f.isFile)
        val text = f.readText()
        assertEquals(WakeModelStatus.Absent, WakeModels.status(Files(text, emptyMap())))
        val models = ModelLock.parse(text)!!
        assertEquals(setOf("wakeword", "vad", "whisper", "offline"), models.keys)
        assertTrue("no model of any kind is listed yet", models.values.all { it.toString() == "null" })
        assertTrue("no model file is committed", File("../app/src/main/assets").walkTopDown().none { it.isFile && it.extension in setOf("onnx", "tflite", "litertlm", "bin") })
    }

    // ---------- the policy ----------

    private fun inputs(
        model: Boolean = true, engine: Boolean = true, on: Boolean = true, ready: Boolean = true, screen: Boolean = true, locked: Boolean = false,
        saver: Boolean = false, whileOff: Boolean = false, listening: Boolean = false,
    ) = WakeInputs(model, engine, on, ready, screen, locked, saver, whileOff, listening)

    @Test fun theSettingIsVisibleOnlyWithAVerifiedSetAndAnEngine() {
        val set = WakeModelSet("Hey Updraft", ModelFile("a", h1), ModelFile("b", h2), ModelFile("c", h3))
        assertTrue(WakePolicy.settingVisible(WakeModelStatus.Ready(set), true))
        assertFalse(WakePolicy.settingVisible(WakeModelStatus.Ready(set), false))
        for (s in listOf(WakeModelStatus.Absent, WakeModelStatus.Invalid("x"), WakeModelStatus.Missing("x"), WakeModelStatus.Mismatch("x"))) assertFalse(s.toString(), WakePolicy.settingVisible(s, true))
    }

    @Test fun theStateTableFollowsTheSpec() {
        assertEquals(WakeState.ABSENT, WakePolicy.state(inputs(model = false)))
        assertEquals(WakeState.ABSENT, WakePolicy.state(inputs(engine = false)))
        assertEquals(WakeState.OFF, WakePolicy.state(inputs(on = false)))
        assertEquals(WakeState.PAUSED_VOICE_NOT_READY, WakePolicy.state(inputs(ready = false)))
        assertEquals(WakeState.PAUSED_BATTERY_SAVER, WakePolicy.state(inputs(saver = true)))
        assertEquals("screen off pauses by default", WakeState.PAUSED_SCREEN, WakePolicy.state(inputs(screen = false)))
        assertEquals("so does a locked phone", WakeState.PAUSED_SCREEN, WakePolicy.state(inputs(locked = true)))
        assertEquals(WakeState.ACTIVE, WakePolicy.state(inputs(screen = false, whileOff = true)))
        assertEquals("battery saver pauses even when screen-off listening was allowed", WakeState.PAUSED_BATTERY_SAVER, WakePolicy.state(inputs(screen = false, whileOff = true, saver = true)))
        assertEquals(WakeState.PAUSED_LISTENING, WakePolicy.state(inputs(listening = true)))
        assertEquals(WakeState.ACTIVE, WakePolicy.state(inputs()))
    }

    @Test fun theWakeWordCanNeverGrantTheMicrophoneService() {
        assertFalse(VoiceStartRules.allowed(StartTrigger.WAKE_WORD, uiVisible = true))
        assertFalse(StartTrigger.WAKE_WORD.userTap)
    }

    // ---------- the controller ----------

    private class Rig(
        ready: Boolean = true, model: Boolean = true, engine: Boolean = true, enabled: Boolean = true,
    ) {
        val src = ScriptSource()
        val clock = Clock(1_000)
        val hub = AudioHub(src, clock)
        val engineMade = ArrayList<Scripted>()
        val env = FakeEnv()
        var voiceReady = ready
        var listening = false
        var enabled = enabled
        var whileOff = false
        var modelReady = model
        var engineOk = engine
        var opened = 0
        var quiet = 1_000_000
        val set = WakeModelSet("Hey Updraft", ModelFile("a", h1), ModelFile("b", h2), ModelFile("c", h3))
        val controller = WakeController(
            hub, { if (modelReady) WakeModelStatus.Ready(set) else WakeModelStatus.Absent },
            { if (engineOk) Scripted().also { it.quietFrames = quiet; engineMade.add(it) } else null },
            env, { WakeSettings(this.enabled, 0.5, whileOff) }, { voiceReady }, { listening }, { opened++ },
        )
    }


    @Test fun withNoModelNothingIsBuiltAndTheMicrophoneIsNeverOpened() {
        val r = Rig(model = false)
        assertEquals(WakeState.ABSENT, r.controller.evaluate())
        assertTrue(r.engineMade.isEmpty())
        assertTrue(r.src.opened.isEmpty())
        assertFalse(r.controller.attached)
    }

    @Test fun anEngineIsNotBuiltWhileTheSettingIsOffOrVoiceIsNotReady() {
        val r = Rig(enabled = false)
        assertEquals(WakeState.OFF, r.controller.evaluate())
        r.enabled = true; r.voiceReady = false
        assertEquals(WakeState.PAUSED_VOICE_NOT_READY, r.controller.evaluate())
        assertTrue(r.engineMade.isEmpty())
        assertTrue("it never opens the microphone for a service that is not up", r.src.opened.isEmpty())
    }

    @Test fun activeOpensTheHubAndAttachesTheSinkThenScreenOffLetsGoOfBoth() {
        val r = Rig()
        assertEquals(WakeState.ACTIVE, r.controller.evaluate())
        assertEquals(listOf(SinkKind.WAKE_WORD), r.hub.sinkKinds)
        assertTrue(r.hub.opened)
        r.env.screen = false
        assertEquals(WakeState.PAUSED_SCREEN, r.controller.evaluate())
        assertTrue(r.hub.sinkKinds.isEmpty())
        assertFalse("the microphone is closed again", r.hub.opened)
        assertEquals(1, r.engineMade[0].closed)
    }

    @Test fun batterySaverPausesAndTheEndOfItResumes() {
        val r = Rig()
        r.controller.evaluate()
        r.env.saver = true
        assertEquals(WakeState.PAUSED_BATTERY_SAVER, r.controller.evaluate())
        assertFalse(r.hub.opened)
        r.env.saver = false
        assertEquals(WakeState.ACTIVE, r.controller.evaluate())
        assertTrue(r.hub.opened)
        assertEquals(2, r.engineMade.size)
    }

    @Test fun whileTheRecogniserHasTheMicrophoneTheSinkIsOffButTheMicrophoneStaysOpen() {
        val r = Rig()
        r.controller.evaluate()
        r.listening = true
        assertEquals(WakeState.PAUSED_LISTENING, r.controller.evaluate())
        assertTrue(r.hub.sinkKinds.isEmpty())
        assertTrue("the recogniser's microphone is not closed under it", r.hub.opened)
    }

    @Test fun aDetectionOpensListeningOnceAndOnlyThat() {
        val r = Rig()
        r.quiet = 3
        r.controller.evaluate()
        r.src.feed(12)
        repeat(12) { r.hub.step() }
        assertEquals("one open, however long the phrase", 1, r.opened)
        assertFalse("the sink is off the hub at once", r.controller.attached)
        assertTrue(r.hub.sinkKinds.isEmpty())
    }

    @Test fun aDetectionHandsOnlyTheNewestSecondOfTheRingToTheRecogniser() {
        val r = Rig()
        r.quiet = 12
        r.controller.evaluate()
        r.src.feed(14, value = 5)
        repeat(14) { r.hub.step() }
        assertEquals("the sink went off the hub at the detection", 1, r.opened)
        val rec = CountingSink(SinkKind.RECOGNISER)
        r.hub.attach(rec, withPreRoll = true)
        assertEquals("what was said before the phrase is not replayed", WakeLimits.PREROLL_FRAMES, rec.frames.size)
        assertTrue(rec.frames.size < 14)
    }

    @Test fun stopLetsGoOfEverything() {
        val r = Rig()
        r.controller.evaluate()
        r.controller.stop()
        assertFalse(r.controller.attached)
        assertFalse(r.hub.opened)
        assertEquals(WakeState.OFF, r.controller.state)
    }

    @Test fun anEngineFactoryThatAnswersNullKeepsTheStateAbsent() {
        val r = Rig(engine = false)
        assertEquals(WakeState.ABSENT, r.controller.evaluate())
        assertTrue(r.src.opened.isEmpty())
    }

    // ---------- settings ----------

    @Test fun theWakeSettingsAreOffByDefaultAndSanitised() {
        val d = Settings()
        assertFalse(d.wakeWord); assertFalse(d.wakeScreenOff); assertEquals(0.5, d.wakeThreshold, 0.0)
        val s = SettingsSanitizer.sanitize(Json.parseToJsonElement("""{"wakeWord":"yes","wakeThreshold":7,"wakeScreenOff":1}"""))
        assertFalse(s.wakeWord); assertFalse(s.wakeScreenOff); assertEquals(0.9, s.wakeThreshold, 0.0)
        val t = SettingsSanitizer.sanitize(Json.parseToJsonElement("""{"wakeWord":true,"wakeThreshold":0.62,"wakeScreenOff":true}"""))
        assertTrue(t.wakeWord); assertTrue(t.wakeScreenOff); assertEquals(0.62, t.wakeThreshold, 0.0)
        assertEquals(t, SettingsSanitizer.sanitize(t.toJson()))
    }

    // ---------- scans ----------

    @Test fun nothingInTheWakePackageCanStartARunOrTheService() {
        val dir = File("src/main/kotlin/dev/updraft/core/wake")
        val files = dir.listFiles { f -> f.extension == "kt" }!!.toList()
        assertTrue(files.size >= 4)
        for (f in files) {
            val code = Regex("/\\*[\\s\\S]*?\\*/").replace(f.readText(), "").lines().joinToString("\n") { it.substringBefore("//") }
            for (w in listOf("Utterance", "startRun", "StartPermit", "StartTrigger", "Agent", "Command", "VoiceTargets", "Socket", "java.io", "java.net")) {
                assertFalse("${f.name} mentions $w", code.contains(w))
            }
            assertFalse("${f.name} opens a file", Regex("\\bFile\\(").containsMatchIn(code))
        }
        assertEquals("the opener returns nothing", Void.TYPE, ListenOpener::class.java.methods.single { it.name == "openListening" }.returnType)
        assertEquals("and takes nothing", 0, ListenOpener::class.java.methods.single { it.name == "openListening" }.parameterCount)
    }
}
