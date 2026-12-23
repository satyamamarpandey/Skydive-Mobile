package dev.updraft.core.voice.stream

import dev.updraft.core.agent.Utterance
import dev.updraft.core.confirm.ConfirmationController
import dev.updraft.core.voice.ClauseStart
import dev.updraft.core.voice.Earcon
import dev.updraft.core.voice.FakeEngine
import dev.updraft.core.voice.ListenOrigin
import dev.updraft.core.voice.StreamNote
import dev.updraft.core.voice.VoiceController
import dev.updraft.core.voice.VoiceRig
import dev.updraft.core.voice.VoiceSettings
import dev.updraft.core.voice.VoiceStage
import dev.updraft.core.voice.VoiceTargets
import dev.updraft.core.voice.VoiceUi
import dev.updraft.core.voice.Availability
import dev.updraft.core.voice.SpeechError
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A host that reports the end of every clause it starts, answers with scripted verdicts and records what the controller asked of it. */
internal class StreamTargets(private val clock: () -> Long) : VoiceTargets {
    class Clause(val t: Long, val text: String, val streamed: Boolean, val ended: (Boolean, Boolean) -> Unit)

    val clauses = ArrayList<Clause>()
    val runs = ArrayList<Pair<Long, String>>()
    val confirmed = ArrayList<String>()
    var stops = 0
    var cancels = 0
    var running = false
    var pending = false
    var hold: String? = null
    var refuseStart = false
    override fun running() = running
    override fun confirmationPending() = pending
    override fun confirmVoice(text: String, langs: List<String>?): ConfirmationController.VoiceResult { confirmed.add(text); return ConfirmationController.VoiceResult.NONE }
    override fun cancelConfirmation(): Boolean { cancels++; val was = pending; pending = false; return was }
    override fun stop() { stops++; running = false }
    val preludes = ArrayList<List<String>?>()
    override fun startRun(u: Utterance): Boolean { if (refuseStart) return false; runs.add(clock() to u.text); running = true; return true }
    override fun startRun(u: Utterance, prelude: dev.updraft.core.agent.RunPrelude?): Boolean { preludes.add(prelude?.done); return startRun(u) }
    override val reportsClauseEnd: Boolean get() = true
    override fun holdReason(): String? = hold
    override fun startClause(u: Utterance, streamed: Boolean, ended: (deferred: Boolean, ok: Boolean) -> Unit): ClauseStart {
        if (refuseStart) return ClauseStart.FAILED
        clauses.add(Clause(clock(), u.text, streamed, ended))
        running = true
        return ClauseStart.STARTED
    }
}

internal class StreamUi : VoiceUi {
    val states = ArrayList<String>()
    val notes = ArrayList<StreamNote>()
    val ticks = ArrayList<Int>()
    val notUnderstood = ArrayList<String>()
    var captions = 0
    var last: CaptionView? = null
    override fun listening(on: Boolean) {}
    override fun partial(text: String) {}
    override fun unavailable(tag: String, availability: Availability) {}
    override fun failed(error: SpeechError) {}
    override fun state(state: String) { states.add(state) }
    override fun caption(view: CaptionView?) { captions++; last = view }
    override fun tick() { ticks.add(ticks.size) }
    override fun note(note: StreamNote) { notes.add(note) }
    override fun notUnderstood(text: String, done: List<String>, refer: Boolean) { notUnderstood.add(text) }
}

/** The controller with streaming on, every port a fake. */
internal class StreamRig(
    stream: Boolean = true,
    earlyOpen: Boolean = true,
    play: Boolean = false,
    langs: List<String> = listOf("en-US"),
    val origin: ListenOrigin = ListenOrigin.PILL_MIC,
    apps: List<StreamApp> = listOf(StreamApp(listOf("Settings")), StreamApp(listOf("Mail")), StreamApp(listOf("Wallet"), sensitive = true)),
) {
    val base = VoiceRig(settings = VoiceSettings("en-US", langs, stream = stream, earlyOpen = earlyOpen, play = play))
    val targets = StreamTargets { base.clock.now }
    val ui = StreamUi()
    val controller = VoiceController(base.engine, null, base.hub, base.speaker, base.earcons, base.perf, targets, base.early, { base.settings }, ui, base.clock, { apps })
    val engine: FakeEngine get() = base.engine
    val clock get() = base.clock

    fun listen() { controller.start(origin); engine.ready() }

    /** Advances the clock by [ms], calling the tick every 50 ms as the service does. */
    fun advance(ms: Long) {
        var left = ms
        while (left > 0) { val d = minOf(50, left); clock.now += d; controller.tick(); left -= d }
    }

    fun say(text: String) = engine.partial(text)
    fun texts(streamed: Boolean? = null) = targets.clauses.filter { streamed == null || it.streamed == streamed }.map { it.text }
    fun finishClause(i: Int, ok: Boolean = true) { val c = targets.clauses[i]; targets.running = false; c.ended(false, ok) }
}

/** The driver of the streaming layer inside the controller (A-S2, A-S3a): replays of the shared fixtures and the rules the driver must keep. */
class StreamControllerTest {
    private val world = StreamHarness.World(StreamHarness.read("world.json"))

    // ---------------------------------------------------------------------------------------------------------------------------
    // replay of the fixtures through the controller

    private class Timed(val t: Long, val order: Int, val seq: Int, val run: () -> Unit)

    private fun replayable(c: JsonObject): Boolean {
        val kinds = c["in"]!!.jsonArray.map { it.jsonObject }
        if (kinds.any { it["k"]!!.jsonPrimitive.content !in setOf("listen", "partial", "final", "hold") }) return false
        if (kinds.any { it.containsKey("rec") || it.containsKey("finalPrefix") || it.containsKey("unstableFrom") }) return false
        if (kinds.any { it["k"]!!.jsonPrimitive.content == "hold" && it["why"]?.jsonPrimitive?.content == "call" }) return false
        val needs = c["needs"]!!.jsonArray.map { it.jsonPrimitive.content }
        return needs.none { it == "device" || it == "undo" } // no DeviceMatcher yet (R13); no matcher knows `undo` yet
    }

    private class Observed(val commits: List<Triple<Long, String, String>>, val runs: List<Pair<Long, String>>)

    private fun replay(c: JsonObject): Observed {
        val cfg = StreamHarness.config(c)
        val play = c["flavor"]!!.jsonPrimitive.content == "play"
        val langs = c["langs"]!!.jsonArray.map { it.jsonPrimitive.content }
        val rig = StreamRig(stream = true, earlyOpen = cfg.earlyOpen, play = play, langs = langs, apps = world.apps)
        val rigSettings = VoiceSettings("en-US", langs, stableMs = cfg.stableMs.toInt(), stream = true, earlyOpen = cfg.earlyOpen, play = play)
        val targets = StreamTargets { rig.clock.now }
        val ui = StreamUi()
        val vc = VoiceController(rig.engine, null, rig.base.hub, rig.base.speaker, rig.base.earcons, rig.base.perf, targets, rig.base.early, { rigSettings }, ui, rig.clock, { world.apps })
        val expectedCommits = c["out"]!!.jsonArray.map { it.jsonObject }.filter { it["e"]!!.jsonPrimitive.content == "commit" }
        val verdicts = (c["world"] as? JsonObject)?.get("verdicts")?.jsonObject?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
        val dur = HashMap(world.durations)
        (c["world"] as? JsonObject)?.get("durations")?.jsonObject?.forEach { dur[it.key] = it.value.jsonPrimitive.long }
        val tailMs = ((c["world"] as? JsonObject)?.get("tailMs"))?.jsonPrimitive?.long
        val queue = ArrayList<Timed>()
        var seq = 0
        val seen = HashSet<Int>()
        val ins = c["in"]!!.jsonArray.map { it.jsonObject }
        val t0 = ins.first()["t"]!!.jsonPrimitive.long
        val tEnd = ins.maxOf { it["t"]!!.jsonPrimitive.long } + 1000
        // the answers of the fake world: when a clause or the tail started, schedule its end
        var handled = 0
        fun schedule() {
            while (handled < targets.clauses.size) {
                val cl = targets.clauses[handled++]
                val exp = expectedCommits.firstOrNull { it["t"]!!.jsonPrimitive.long == cl.t && it["text"]!!.jsonPrimitive.content == cl.text }
                    ?: throw AssertionError("${c["id"]!!.jsonPrimitive.content}: an unexpected clause start at ${cl.t}: ${cl.text}")
                val id = exp["id"]!!.jsonPrimitive.long.toInt()
                val v = verdicts[id.toString()]
                val d = dur[exp["kind"]!!.jsonPrimitive.content] ?: dur["default"]!!
                if ((v == "confirm" || v == "refuse") && cl.streamed) queue.add(Timed(cl.t, 0, seq++) { targets.running = false; cl.ended(true, true) })
                else if (v == "refuse") queue.add(Timed(cl.t, 0, seq++) { targets.running = false; cl.ended(false, false) })
                else queue.add(Timed(cl.t + d, 0, seq++) { targets.running = false; cl.ended(false, v != "fail") })
            }
            while (seen.size < targets.runs.size) {
                val r = targets.runs[seen.size]
                seen.add(seen.size)
                if (tailMs != null) queue.add(Timed(r.first + tailMs, 0, seq++) { targets.running = false; vc.onRunEnded() })
            }
        }
        for ((i, o) in ins.withIndex()) {
            val t = o["t"]!!.jsonPrimitive.long
            queue.add(
                Timed(t, 1, i) {
                    when (o["k"]!!.jsonPrimitive.content) {
                        "listen" -> { vc.start(ListenOrigin.PILL_MIC); rig.engine.ready() }
                        "partial" -> rig.engine.partial(o["text"]!!.jsonPrimitive.content)
                        "final" -> rig.engine.final(o["text"]!!.jsonPrimitive.content)
                        "hold" -> {
                            val on = o["on"]!!.jsonPrimitive.content == "true"
                            when (o["why"]?.jsonPrimitive?.content) {
                                "confirm" -> targets.pending = on
                                else -> targets.hold = if (on) o["why"]?.jsonPrimitive?.content ?: "service" else null
                            }
                        }
                    }
                },
            )
        }
        var tick = t0
        while (tick <= tEnd) { val tt = tick; queue.add(Timed(tt, 2, 0) { vc.tick() }); tick += 50 }
        while (queue.isNotEmpty()) {
            val next = queue.minWithOrNull(compareBy<Timed>({ it.t }, { it.order }, { it.seq }))!!
            queue.remove(next)
            rig.clock.now = next.t
            next.run()
            schedule()
        }
        return Observed(targets.clauses.map { Triple(it.t, it.text, if (it.streamed) "partial" else "final") }, targets.runs)
    }

    @Test
    fun theFixturesReplayedThroughTheControllerRunTheSameClausesAtTheSameTimes() {
        var replayed = 0
        for (c in StreamHarness.allCases()) {
            if (!replayable(c) || !StreamHarness.config(c).stream) continue
            val id = c["id"]!!.jsonPrimitive.content
            val got = replay(c)
            val out = c["out"]!!.jsonArray.map { it.jsonObject }
            val commits = out.filter { it["e"]!!.jsonPrimitive.content == "commit" }.map { Triple(it["t"]!!.jsonPrimitive.long, it["text"]!!.jsonPrimitive.content, it["phase"]!!.jsonPrimitive.content) }
            assertEquals("$id: clauses started", commits, got.commits)
            val tails = out.filter { it["e"]!!.jsonPrimitive.content == "tail" }.map { it["t"]!!.jsonPrimitive.long to it["task"]!!.jsonPrimitive.content }
            assertEquals("$id: tail runs", tails.map { it.first }, got.runs.map { it.first })
            for ((i, r) in got.runs.withIndex()) assertTrue("$id: the planner is told the person's words (${r.second}) of ${tails[i].second}", tails[i].second.contains(r.second))
            replayed++
        }
        assertTrue("only $replayed cases could be replayed", replayed >= 150)
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // the rules of the driver

    @Test
    fun aClauseOfASentenceThatIsStillBeingSpokenStartsThroughTheDoorAsTheMansOwnWords() {
        val r = StreamRig()
        r.listen()
        r.say("scroll down")
        assertEquals(listOf("scroll down"), r.texts(streamed = true))
        assertEquals(1, r.ui.ticks.size) // the haptic tick
        assertNull(r.targets.runs.firstOrNull()) // the whole utterance is not run as a task, and the recognition was not cancelled
        assertEquals(0, r.engine.cancels)
    }

    @Test
    fun theSecondClauseWaitsForTheFirstAndAFailureCancelsTheRest() {
        val r = StreamRig()
        r.listen()
        r.say("scroll down then go back")
        r.advance(300)
        assertEquals(listOf("scroll down"), r.texts()) // order: the second waits
        r.finishClause(0, ok = false)
        r.advance(400)
        assertEquals(listOf("scroll down"), r.texts()) // a clause that failed: the rest of the sentence is not run
        assertTrue(r.ui.notes.contains(StreamNote.CLAUSE_FAILED))
        assertTrue(r.base.earcons.played.contains(Earcon.FAILED))
    }

    @Test
    fun aClauseThatTheGateWouldConfirmIsDeferredAndRunsAtTheFinalWithItsConfirmation() {
        val r = StreamRig()
        r.listen()
        r.say("scroll down then")
        r.say("scroll down then go back")
        val c = r.targets.clauses.single()
        r.targets.running = false
        c.ended(true, true) // the gate said confirm: nothing happened, no pill
        r.advance(1000) // the person went on speaking: nothing else commits before the final
        r.engine.final("scroll down then go back")
        assertEquals(listOf(true, false, false), r.targets.clauses.map { it.streamed }.take(3).let { listOf(it[0], it.getOrElse(1) { false }, it.getOrElse(2) { false }) })
        assertEquals("scroll down", r.targets.clauses[1].text) // the same words, now at the final, by today's path
        assertFalse(r.targets.clauses[1].streamed)
    }

    @Test
    fun aRecognitionThatEndedCannotSpeakAgain() {
        val r = StreamRig()
        r.listen()
        val old = r.engine.listener!!
        r.say("scroll down")
        r.advance(400) // StableText ends the utterance: the recognition is cancelled and its id retired
        assertTrue(r.engine.cancels >= 1)
        val before = r.targets.clauses.size
        old.onFinal("scroll down") // the recogniser's own late final of the cancelled recognition
        old.onPartial("scroll down and go back")
        r.advance(1000)
        assertEquals(before, r.targets.clauses.size)
        assertEquals(0, r.targets.runs.size)
        assertEquals(2, r.controller.staleDropped)
    }

    @Test
    fun aSentenceThatEndsWithStopStopsAndRestartsTheRecognition() {
        val r = StreamRig()
        r.listen()
        val starts = r.engine.starts
        r.say("open mail then scroll down, stop")
        assertEquals(1, r.targets.stops)
        assertTrue(r.engine.cancels >= 1)
        assertEquals(starts + 1, r.engine.starts)
        r.advance(2000)
        assertTrue("nothing of that sentence runs after a stop: ${r.texts()}", r.texts().isEmpty())
    }

    @Test
    fun aLastClauseCancelAnswersAPendingConfirmationNoAndNothingMoreRuns() {
        val r = StreamRig()
        r.listen()
        r.targets.pending = true
        r.say("open mail, cancel")
        assertEquals(1, r.targets.cancels)
        assertTrue(r.texts().isEmpty())
    }

    @Test
    fun stopWinsWhileAClauseRunsAndWhileTheModelThinks() {
        val r = StreamRig()
        r.listen()
        r.say("scroll down")
        assertEquals(1, r.targets.clauses.size)
        r.say("stop") // a new sentence of the same recognition: the whole text is a stop word
        assertEquals(1, r.targets.stops)
    }

    @Test
    fun aPoliteWordBeforeStopInALanguageWithoutSpacesStillStopsAsItAlwaysDid() {
        val r = StreamRig(langs = listOf("ja-JP"))
        r.listen()
        r.say("scroll down")
        r.targets.running = true
        r.say("\u304a\u9858\u3044\u3057\u307e\u3059\u6b62\u307e\u3063\u3066") // "onegai shimasu" + "tomatte"
        assertEquals(1, r.targets.stops)
        r.advance(1500)
        assertTrue("the polite stop is never taken for a task", r.targets.runs.isEmpty())
    }

    @Test
    fun nothingCommitsWhileAConfirmationIsUpAndTheSentenceIsTheAnswer() {
        val r = StreamRig()
        r.listen()
        r.targets.pending = true
        r.say("scroll down")
        r.advance(100)
        assertTrue(r.texts().isEmpty())
        r.engine.final("confirm 47")
        assertEquals(listOf("confirm 47"), r.targets.confirmed)
        assertTrue(r.targets.runs.isEmpty())
    }

    @Test
    fun theConfirmationNumberIsStillReadWhileTheModelsRunIsGoing() {
        val r = StreamRig()
        r.listen()
        r.say("turn on wifi")
        r.engine.final("turn on wifi")
        assertEquals(listOf("turn on wifi"), r.targets.runs.map { it.second })
        r.targets.pending = true // the run asks the person
        r.engine.final("confirm 47")
        assertEquals(listOf("confirm 47"), r.targets.confirmed)
    }

    @Test
    fun anUtteranceWhileTheModelThinksIsDroppedAndTheCaptionSaysBusy() {
        val r = StreamRig()
        r.listen()
        r.say("turn on wifi")
        r.engine.final("turn on wifi")
        r.say("scroll down")
        r.advance(300)
        r.engine.final("scroll down")
        assertEquals(1, r.targets.runs.size)
        assertTrue(r.texts().isEmpty())
        assertTrue(r.ui.notes.contains(StreamNote.BUSY))
    }

    @Test
    fun updraftsOwnSpeechTaintsTheWholeRecognitionAndNothingOfItRuns() {
        val r = StreamRig()
        r.listen()
        r.base.speak()
        r.say("scroll down")
        r.say("scroll down then go back")
        r.engine.final("scroll down")
        r.advance(2000)
        assertTrue(r.texts().isEmpty())
        assertTrue(r.targets.runs.isEmpty())
        assertTrue(r.controller.discarded >= 1)
        assertEquals("SPEAKING", r.ui.states.last { it == "SPEAKING" || it == "LISTENING" || it == "HEARING" })
    }

    @Test
    fun aHoldFromTheServiceAccountLatchOrACallCommitsNothingAndDropsTheFinal() {
        for (why in listOf("service", "latch", "call")) {
            val r = StreamRig()
            r.listen()
            r.targets.hold = why
            r.say("scroll down")
            r.advance(100)
            r.engine.final("scroll down")
            r.advance(500)
            assertTrue("$why: ${r.texts()}", r.texts().isEmpty())
            assertTrue(why, r.targets.runs.isEmpty())
        }
    }

    @Test
    fun aSentenceThatCouldNotBeTakenBecauseOfAHoldIsSaidWithTheFailedToneButOneBehindAnotherRunIsSilent() {
        val held = StreamRig()
        held.listen()
        held.targets.hold = "latch"
        held.say("scroll down")
        held.engine.final("scroll down")
        assertTrue(held.base.earcons.played.contains(Earcon.FAILED))
        val busy = StreamRig()
        busy.listen()
        busy.targets.running = true
        busy.say("scroll down")
        busy.engine.final("scroll down")
        assertFalse(busy.base.earcons.played.contains(Earcon.FAILED))
    }

    @Test
    fun aRunOfAnotherOriginHoldsTheSentenceToo() {
        val r = StreamRig()
        r.listen()
        r.targets.running = true // started from the ask box
        r.say("scroll down")
        r.advance(100)
        r.engine.final("scroll down")
        assertTrue(r.texts().isEmpty() && r.targets.runs.isEmpty())
    }

    @Test
    fun theOpenOfAPermittedAppRunsBeforeTheEndOnlyWithEarlyOpenAndOnlyWhenTheNameIsOneAppThatIsNotSensitive() {
        fun opens(early: Boolean, said: String): List<String> {
            val r = StreamRig(earlyOpen = early)
            r.listen()
            var t = ""
            for (w in said.split(' ')) { t = if (t.isEmpty()) w else "$t $w"; r.say(t); r.advance(120) }
            return r.texts(streamed = true)
        }
        assertEquals(listOf("open settings"), opens(true, "open settings and scroll down"))
        assertEquals(emptyList<String>(), opens(false, "open settings and scroll down"))
        assertEquals(emptyList<String>(), opens(true, "open wallet and scroll down")) // sensitive
        assertEquals(emptyList<String>(), opens(true, "open maps and scroll down")) // not a permitted app of this phone
        assertEquals(emptyList<String>(), opens(true, "open settings")) // tail-open: never before the final
    }

    @Test
    fun theTailGoesToThePlannerWithTheWholeSentenceAndAPreludeOfWhatAlreadyRan() {
        val a = StreamRig()
        a.listen()
        a.say("turn on wifi")
        a.engine.final("turn on wifi")
        assertEquals(listOf("turn on wifi"), a.targets.runs.map { it.second })
        assertEquals("nothing stood before it: today's run, no prelude", listOf<List<String>?>(null), a.targets.preludes)
        val b = StreamRig()
        b.listen()
        b.say("scroll down then turn on wifi")
        b.engine.final("scroll down then turn on wifi")
        assertEquals(listOf("scroll down"), b.texts())
        b.finishClause(0)
        b.advance(100)
        // the whole sentence is the task (the person's own words), and the planner is told what already ran so it does not scroll again
        assertEquals(listOf("scroll down then turn on wifi"), b.targets.runs.map { it.second })
        val pre = b.targets.preludes.single()!!
        assertEquals(1, pre.size)
        assertTrue(pre.single(), pre.single().startsWith("scroll"))
    }

    @Test
    fun theLinesOfAPreludeAreAtMostSixAndAtMost120CharactersEach() {
        val p = dev.updraft.core.agent.RunPrelude(List(10) { "line $it " + "x".repeat(300) })
        assertEquals(6, p.done.size)
        assertTrue(p.done.all { it.length <= 120 })
        assertEquals("line 4", p.done.first().take(6)) // the newest six
        assertEquals("RunPrelude(6)", p.toString())
        assertTrue(dev.updraft.core.agent.RunPrelude(listOf("  ", "")).isEmpty)
    }

    @Test
    fun thePlayFlavorHasNoTailTaskAndSaysWhatItDidNotUnderstand() {
        val r = StreamRig(play = true)
        r.listen()
        r.say("scroll down then turn on wifi")
        r.engine.final("scroll down then turn on wifi")
        r.finishClause(0)
        r.advance(200)
        assertTrue(r.targets.runs.isEmpty())
        assertEquals(listOf("turn on wifi"), r.ui.notUnderstood)
    }

    @Test
    fun inThePlayFlavorASentenceThatIsNoLocalCommandAtAllGoesThroughTheOneDoorAsAWhole() {
        // "run Tidy" (a spoken workflow) is not a clause of the stream grammar: with nothing of the sentence done it is the person's request as a
        // whole and reaches the host as one utterance, the way it would with streaming off; no prelude, and no not-understood answer from here.
        val r = StreamRig(play = true)
        r.listen()
        r.say("run Tidy")
        r.engine.final("run Tidy")
        r.advance(200)
        assertEquals(listOf("run Tidy"), r.targets.runs.map { it.second })
        assertTrue(r.ui.notUnderstood.isEmpty())
        assertEquals(listOf<List<String>?>(), r.targets.preludes)
    }

    @Test
    fun inThePlayFlavorASentenceTheHostCannotTakeIsStillSaidToBeNotUnderstood() {
        val r = StreamRig(play = true)
        r.targets.refuseStart = true
        r.listen()
        r.say("turn on wifi")
        r.engine.final("turn on wifi")
        r.advance(200)
        assertTrue(r.targets.runs.isEmpty())
        assertEquals(listOf("turn on wifi"), r.ui.notUnderstood)
    }

    @Test
    fun theOneShotMicrophoneStaysOpenForTheSentenceAndClosesWhenEverythingIsDone() {
        val r = StreamRig(origin = ListenOrigin.ASK_MIC)
        r.listen()
        r.say("scroll down")
        r.finishClause(0)
        assertTrue("the sentence is not over", r.controller.listening)
        r.advance(400) // the stable rule ends it; nothing is left to do
        assertFalse(r.controller.listening)
    }

    @Test
    fun streamingOffIsTheEarlierBehaviourExactly() {
        val r = StreamRig(stream = false)
        r.listen()
        assertFalse(r.controller.streaming)
        r.say("scroll down")
        assertEquals(listOf("scroll down"), r.targets.runs.map { it.second }) // the whole partial is run as a task and the recognition cancelled
        assertTrue(r.targets.clauses.isEmpty())
        assertTrue(r.engine.cancels >= 1)
    }

    @Test
    fun aSingleClauseUtteranceIsHandledAsBeforeInBothSettings() {
        for (stream in listOf(false, true)) {
            val r = StreamRig(stream = stream)
            r.listen()
            r.say("turn on wifi")
            r.engine.final("turn on wifi")
            assertEquals("stream=$stream", listOf("turn on wifi"), r.targets.runs.map { it.second })
        }
    }

    @Test
    fun theCaptionFollowsTheSentenceAndIsClearedWhenListeningEnds() {
        val r = StreamRig()
        r.listen()
        r.say("scroll down then go back")
        r.advance(100) // a closed clause is taken after 100 ms with one result
        val v = r.ui.last
        assertNotNull(v)
        assertEquals("scroll down then go back", v!!.text)
        assertEquals(CaptionStatus.RUNNING, v.clauses.first().status)
        r.controller.stopListening()
        assertNull(r.ui.last)
        assertEquals("OFF", r.ui.states.last())
    }

    @Test
    fun aRevisionAfterTheClauseRanIsCountedWithoutText() {
        val r = StreamRig()
        r.listen()
        r.say("scroll down")
        r.finishClause(0)
        r.say("scroll up")
        assertTrue(r.ui.notes.contains(StreamNote.REVISED_AFTER_RUN))
        assertEquals(1, r.base.perf.list().count { it.stage == VoiceStage.REVISED_AFTER_RUN })
        assertEquals(1, r.texts().size) // not run again
    }

    @Test
    fun aHostThatNeverReportsTheEndOfAClauseDoesNotHoldTheSentenceForEver() {
        val r = StreamRig()
        r.listen()
        r.say("scroll down then go back")
        r.advance(100)
        assertEquals(1, r.targets.clauses.size)
        r.advance(VoiceController.CLAUSE_TIMEOUT_MS + 500)
        assertTrue(r.ui.notes.contains(StreamNote.CLAUSE_FAILED) || r.base.earcons.played.contains(Earcon.FAILED))
    }

    @Test
    fun aClauseThatCannotStartEndsTheRestOfTheSentence() {
        val r = StreamRig()
        r.listen()
        r.targets.refuseStart = true
        r.say("scroll down then go back")
        r.advance(500)
        assertTrue(r.targets.clauses.isEmpty())
        assertTrue(r.base.earcons.played.contains(Earcon.FAILED))
    }
}
