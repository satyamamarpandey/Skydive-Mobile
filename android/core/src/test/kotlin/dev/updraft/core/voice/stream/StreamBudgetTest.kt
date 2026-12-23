package dev.updraft.core.voice.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CPU time of ClauseStream on the JVM (docs/REALTIME-VOICE-SPEC.md 10.2: median 1 / p95 5 ms for one partial of 12 tokens with 2 languages, 3 / 12 ms for
 * 300 characters in 6 clauses of a compact language, 0.3 / 2 ms from a stop word to `control`, the whole fixture set in under 2 s), and the logical-time
 * bounds of the same table, which come from the clock of the trace and do not depend on the machine. The CPU numbers are multiplied by 3 on CI (the
 * multiplier of the other budget tests) so that a shared runner does not fail them.
 */
class StreamBudgetTest {
    private val mult = if (System.getenv("CI") != null) 3.0 else 1.0
    private val world = StreamHarness.World(StreamHarness.read("world.json"))

    private class Stats(val med: Double, val p95: Double)

    private fun stats(a: List<Double>): Stats { val s = a.sorted(); return Stats(s[s.size / 2], s[minOf(s.size - 1, (s.size * 0.95).toInt())]) }

    private fun bench(langs: List<String>, texts: List<String>, rounds: Int, warm: Int = 20): Stats {
        val times = ArrayList<Double>()
        for (r in 0 until rounds + warm) {
            val cs = ClauseStream(langs, StreamFlavor.FULL, StreamConfig(true, true, 350), StreamWorld(apps = world.apps))
            cs.feed(StreamInput.Listen(0))
            var t = 300L
            for (text in texts) {
                val a = System.nanoTime()
                cs.feed(StreamInput.Partial(t, text))
                if (r >= warm) times.add((System.nanoTime() - a) / 1e6)
                t += 250
            }
        }
        return stats(times)
    }

    @Test
    fun onePartialOf12TokensWithTwoLanguagesTakesAboutAMillisecond() {
        val w = "scroll down then go back and open mail then scroll up a".split(' ')
        assertEquals(12, w.size)
        val s = bench(listOf("es", "en"), w.indices.map { i -> w.take(i + 1).joinToString(" ") }, 200)
        assertTrue("median ${s.med} ms, p95 ${s.p95} ms", s.med <= 1 * mult && s.p95 <= 5 * mult)
    }

    @Test
    fun onePartialOf300CharactersInSixClausesOfACompactLanguage() {
        val zh = "\u5411\u4e0b\u6eda\u52a8\u7136\u540e\u5411\u4e0a\u6eda\u52a8\u7136\u540e".repeat(30).take(300)
        assertEquals(300, zh.length)
        val texts = (3..300 step 9).map { zh.take(it) }
        val s = bench(listOf("zh", "en"), texts, 30)
        assertTrue("zh median ${s.med} ms, p95 ${s.p95} ms", s.med <= 3 * mult && s.p95 <= 12 * mult)
        val en = "scroll down then go back then ".repeat(11).take(300).split(' ')
        val s2 = bench(listOf("en"), en.indices.map { i -> en.take(i + 1).joinToString(" ") }, 30)
        assertTrue("en median ${s2.med} ms, p95 ${s2.p95} ms", s2.med <= 3 * mult && s2.p95 <= 12 * mult)
    }

    @Test
    fun aStopWordOnAPartialGivesControlWithinAFractionOfAMillisecond() {
        val times = ArrayList<Double>()
        for (r in 0 until 320) {
            val cs = ClauseStream(listOf("en"), StreamFlavor.FULL, StreamConfig(true, true, 350), StreamWorld(apps = world.apps))
            cs.feed(StreamInput.Listen(0))
            cs.feed(StreamInput.Partial(300, "scroll down then go back and open mail"))
            val a = System.nanoTime()
            val out = cs.feed(StreamInput.Partial(400, "scroll down then go back and open mail, stop"))
            if (r >= 20) times.add((System.nanoTime() - a) / 1e6)
            assertTrue(out.any { it is StreamEvent.Control && it.c == "stop" })
        }
        val s = stats(times)
        assertTrue("median ${s.med} ms, p95 ${s.p95} ms", s.med <= 0.3 * mult && s.p95 <= 2 * mult)
    }

    @Test
    fun theWholeFixtureSetReplaysInUnderTwoSeconds() {
        val cases = StreamHarness.allCases()
        StreamHarness.allCases().take(40).forEach { StreamHarness.run(it, world) } // warm up
        val t0 = System.nanoTime()
        for (c in cases) StreamHarness.run(c, world)
        val ms = (System.nanoTime() - t0) / 1e6
        assertTrue(cases.size >= 168 + 36)
        assertTrue("${cases.size} cases in $ms ms", ms <= 2000 * mult)
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // logical time (10.2): exact, from the trace clock. Each row is built here from the rule, not read off a fixture.

    private fun run(vararg inputs: StreamInput, earlyOpen: Boolean = true): List<StreamEvent> {
        val cs = ClauseStream(listOf("en"), StreamFlavor.FULL, StreamConfig(true, earlyOpen, 350), StreamWorld(apps = world.apps))
        val out = ArrayList<StreamEvent>()
        out += cs.feed(StreamInput.Listen(0))
        val sorted = inputs.sortedBy { it.t }
        val end = sorted.last().t + 1000
        var tick = 0L
        var i = 0
        while (tick <= end || i < sorted.size) {
            // at equal times the inputs come before the tick, as in the shared harness
            if (i < sorted.size && sorted[i].t <= tick) { out += cs.feed(sorted[i]); i++ } else { out += cs.feed(StreamInput.Tick(tick)); tick += 50 }
        }
        return out
    }

    private fun commits(out: List<StreamEvent>) = out.filterIsInstance<StreamEvent.Commit>()

    @Test
    fun aTierANowTailClauseCommitsOnTheVeryResultThatCompletesIt() {
        for (t in listOf(300L, 301L, 733L)) {
            val out = run(StreamInput.Partial(t - 100, "scroll"), StreamInput.Partial(t, "scroll down"))
            assertEquals(t, commits(out)[0].t)
        }
    }

    @Test
    fun aTierAHoldTailClauseCommits150MsLaterAtMost200OnATick() {
        for (t in listOf(300L, 330L, 349L, 520L)) {
            val c = commits(run(StreamInput.Partial(t, "go back")))[0]
            assertTrue("${c.t - t} ms", c.t - t in 150..200)
        }
    }

    @Test
    fun aClosedTierANowClauseCommitsOnTheSecondResultOrAfter100Ms() {
        for (t in listOf(300L, 320L, 349L)) {
            val c = commits(run(StreamInput.Partial(t, "scroll down,")))[0]
            assertTrue("${c.t - t} ms", c.t - t in 100..150)
        }
    }

    @Test
    fun aClosedTierAHoldClauseCommits150MsAfterItsTextFirstAppeared() {
        assertEquals(450L, commits(run(StreamInput.Partial(300, "go back"), StreamInput.Partial(340, "go back then")))[0].t)
    }

    @Test
    fun aClosedTierBClauseCommits250MsAfterItAppearedWithEarlyOpenAndNeverWithoutIt() {
        val input = arrayOf(StreamInput.Partial(300, "open mail"), StreamInput.Partial(450, "open mail then"), StreamInput.Partial(520, "open mail then scroll"))
        val on = commits(run(*input))[0]
        assertEquals("partial", on.phase)
        assertTrue("${on.t - 300} ms", on.t - 300 in 250..300)
        val off = commits(run(*input, StreamInput.Final(600, "open mail then scroll down"), earlyOpen = false))[0]
        assertEquals("final", off.phase)
        assertEquals(600L, off.t)
    }

    @Test
    fun anEventOfARetiredRecognitionIsDroppedAtOnceAndNothingElseComesOutOfIt() {
        val out = run(StreamInput.Partial(300, "scroll down"), StreamInput.Final(400, "scroll down"), StreamInput.Partial(450, "go back", rec = 1))
        val drops = out.filterIsInstance<StreamEvent.Drop>()
        assertEquals(listOf(450L to "stale"), drops.map { it.t to it.why })
        assertTrue(out.none { it.t >= 450 && (it is StreamEvent.Commit || it is StreamEvent.Tail) })
    }

    @Test
    fun stopOrCancelGivesControlOnTheEventThatCarriesItWithTheQueueEmpty() {
        for (word in listOf("stop", "cancel")) {
            val out = run(StreamInput.Partial(300, "open mail then go back"), StreamInput.Partial(437, "open mail then go back, $word"), earlyOpen = false)
            val ctl = out.filterIsInstance<StreamEvent.Control>().first()
            assertEquals(437L to word, ctl.t to ctl.c)
            assertTrue(commits(out).isEmpty())
        }
    }

    @Test
    fun atTheFinalTheFirstRemainingClauseIsCommittedOrTheTailStartedOnTheSameEvent() {
        val a = run(StreamInput.Partial(300, "open mail"), StreamInput.Final(520, "open mail"), earlyOpen = false)
        assertEquals(listOf(520L to "final"), commits(a).map { it.t to it.phase })
        val b = run(StreamInput.Partial(300, "turn on wifi"), StreamInput.Final(520, "turn on wifi"))
        assertEquals(520L, b.filterIsInstance<StreamEvent.Tail>().first().t)
    }
}
