package dev.updraft.core.voice.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** The shared fixtures of the real-time voice layer (shared/fixtures/voice), replayed against the Kotlin port exactly (A-S1). */
class StreamFixturesTest {
    private val world = StreamHarness.World(StreamHarness.read("world.json"))
    private val cases = StreamHarness.allCases()

    @Test
    fun theCaseCountsArePinnedAndNothingIsSkipped() {
        // Every kind the fixtures need is available on the JVM (numbers and device phrases come from the fakes of world.json): no skips.
        val counts = (StreamHarness.langFiles + "core").associateWith { StreamHarness.cases(it).size }
        assertTrue("core: ${counts["core"]}", counts.getValue("core") >= 36)
        for (l in StreamHarness.langFiles) assertTrue("$l: ${counts[l]}", counts.getValue(l) >= 12)
        assertTrue("${cases.size} cases", cases.size >= 168 + 36)
        assertEquals(cases.size, cases.map { it["id"]!!.jsonPrimitive.content }.toSet().size)
        val supported = setOf("scroll", "page", "again", "clear", "back", "home", "open", "type", "press", "undo", "numbers", "click", "device")
        var skipped = 0
        for (c in cases) if (!c["needs"]!!.jsonArray.all { it.jsonPrimitive.content in supported }) skipped++
        assertEquals("skipped cases", 0, skipped)
    }

    @Test
    fun everyCaseReplaysExactly() {
        var n = 0
        for (c in cases) {
            val id = c["id"]!!.jsonPrimitive.content
            val r = StreamHarness.run(c, world)
            val expected = c["out"]!!.jsonArray
            val got = JsonArray(r.out.map { StreamHarness.json(it) })
            if (expected != got) {
                val i = (0 until maxOf(expected.size, got.size)).first { expected.getOrNull(it) != got.getOrNull(it) }
                throw AssertionError("$id: event $i differs\n expected ${expected.getOrNull(i)}\n      got ${got.getOrNull(i)}")
            }
            assertEquals("$id: needs", c["needs"]!!.jsonArray.map { it.jsonPrimitive.content }, r.needs)
            n++
        }
        assertEquals(cases.size, n)
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // the properties of 11.3

    private fun said(c: JsonObject): List<String> = c["in"]!!.jsonArray.map { it.jsonObject }.filter { it["k"]!!.jsonPrimitive.content in setOf("partial", "final") }.map { it["text"]!!.jsonPrimitive.content }

    @Test
    fun prefixSafetyBeforeTheEndNothingButTheAllowlistHasCommittedAndNothingIsATail() {
        val allow = setOf("scroll", "page", "again", "clear", "undo", "back", "home", "numbers")
        var prefixes = 0
        for (c in cases) {
            val id = c["id"]!!.jsonPrimitive.content
            val ins = c["in"]!!.jsonArray.map { it.jsonObject }
            val firstFinal = ins.indexOfFirst { it["k"]!!.jsonPrimitive.content == "final" }
            val stop = if (firstFinal < 0) ins.size else firstFinal
            val earlyOpen = StreamHarness.config(c).earlyOpen
            for (cut in 0 until stop) {
                if (ins[cut]["k"]!!.jsonPrimitive.content != "partial") continue
                val r = StreamHarness.run(c, world, tickTail = 0, inputs = ins.subList(0, cut + 1))
                prefixes++
                for (e in r.out) {
                    assertTrue("$id: a tail from a prefix", e !is StreamEvent.Tail && e !is StreamEvent.NotUnderstood)
                    if (e !is StreamEvent.Commit) continue
                    assertEquals("$id: a commit with phase final inside a prefix", "partial", e.phase)
                    val ok = e.kind in allow || (e.kind == "open" && earlyOpen) || (e.kind == "click" && said(c).any { it == e.text })
                    assertTrue("$id: ${e.kind} committed before the final (earlyOpen $earlyOpen)", ok)
                }
            }
        }
        assertTrue("only $prefixes prefixes were checked", prefixes > 1000)
    }

    @Test
    fun ownWordsEveryCommitAndTailIsASpanOfWhatThePersonSaid() {
        for (c in cases) {
            val spoken = said(c)
            for (e in StreamHarness.run(c, world).out) {
                val text = when (e) { is StreamEvent.Commit -> e.text; is StreamEvent.Tail -> e.task; is StreamEvent.NotUnderstood -> e.text; else -> null } ?: continue
                assertTrue("${c["id"]!!.jsonPrimitive.content}: \"$text\" was not said", spoken.any { it.contains(text) })
                if (e is StreamEvent.Tail) assertTrue(spoken.any { it.contains(e.clause) })
            }
        }
    }

    @Test
    fun onceAFinalTwiceOrTheWholeUtteranceAgainUnderTheSameIdAddsNoCommitOrTail() {
        fun acts(out: List<StreamEvent>) = out.filter { it is StreamEvent.Commit || it is StreamEvent.Tail || it is StreamEvent.NotUnderstood }.map { "${it.t}:${it::class.simpleName}:${(it as? StreamEvent.Commit)?.id ?: ""}" }
        for (c in cases) {
            val ins = c["in"]!!.jsonArray.map { it.jsonObject }
            val rec = IntArray(ins.size)
            StreamHarness.run(c, world, onFeed = { _, cs, i -> if (i >= 0) rec[i] = cs.rec })
            val base = StreamHarness.run(c, world)
            fun withRec(o: JsonObject, i: Int): JsonObject = if (o["k"]!!.jsonPrimitive.content in setOf("partial", "final") && !o.containsKey("rec")) JsonObject(o + ("rec" to kotlinx.serialization.json.JsonPrimitive(rec[i]))) else o
            val twice = ArrayList<JsonObject>()
            ins.forEachIndexed { i, e -> twice.add(withRec(e, i)); if (e["k"]!!.jsonPrimitive.content == "final") twice.add(withRec(e, i)) }
            assertEquals(c["id"]!!.jsonPrimitive.content + ": a second final changed what ran", acts(base.out), acts(StreamHarness.run(c, world, inputs = twice).out))
            val last = ins.maxOf { it["t"]!!.jsonPrimitive.long }
            val again = ins.mapIndexedNotNull { i, e ->
                if (e["k"]!!.jsonPrimitive.content in setOf("partial", "final")) JsonObject(withRec(e, i) + ("t" to kotlinx.serialization.json.JsonPrimitive(e["t"]!!.jsonPrimitive.long + last + 3000))) else null
            }
            val all = ins.mapIndexed { i, e -> withRec(e, i) } + again
            assertEquals(c["id"]!!.jsonPrimitive.content + ": a replay changed what ran", acts(base.out), acts(StreamHarness.run(c, world, inputs = all).out))
        }
    }

    @Test
    fun equivalenceWhatStreamingRunsIsWhatTheFinalOnlyRunnerRunsOnTheFinalTranscript() {
        var strict = 0
        for (c in cases) {
            val needs = c["needs"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
            if ("again" in needs || "undo" in needs) continue
            val out = StreamHarness.run(c, world).out
            var finals = out.filterIsInstance<StreamEvent.Final>().filter { it.text.isNotEmpty() }.map { it.text }
            if (finals.isEmpty()) finals = said(c).takeLast(1).let { if (c["in"]!!.jsonArray.any { e -> e.jsonObject["k"]!!.jsonPrimitive.content == "partial" }) it else emptyList() }
            val (numbers, device) = world.hooks()
            val sw = StreamWorld(world.screen["width"]!!.jsonPrimitive.content.toDouble(), world.screen["height"]!!.jsonPrimitive.content.toDouble(), world.apps, numbers, device)
            val langs = c["langs"]!!.jsonArray.map { it.jsonPrimitive.content }
            val runner = ArrayList<String>()
            var corrected = false
            for (f in finals) {
                val seg = ClauseStream.segmentFinal(f, langs, config = StreamHarness.config(c), world = sw)
                var kill = -1
                seg.clauses.forEachIndexed { i, cl -> if (cl.kind == "retract" || cl.kind == "refer" || (cl.kind == "control" && cl.ctl == "cancel")) kill = i }
                if (kill >= 0) corrected = true
                for ((i, cl) in seg.clauses.withIndex()) { if (cl.role == "tail") break; if (cl.role == "local" && i > kill) runner.add(cl.line!!) }
            }
            val deferred = out.filterIsInstance<StreamEvent.Deferred>().map { it.id to it.t }.toSet()
            val ran = out.filterIsInstance<StreamEvent.Commit>().filter { (it.id to it.t) !in deferred }.map { it.line }
            val exotic = needs.any { it in setOf("numbers", "device", "click") } || out.any { it is StreamEvent.Drop && it.why == "orphan" }
            val clean = out.none { it is StreamEvent.RevisedAfterRun || it is StreamEvent.Control || it is StreamEvent.Cancel || it is StreamEvent.Drop }
            if (clean && !corrected && !exotic) { assertEquals(c["id"]!!.jsonPrimitive.content, runner, ran); strict++ }
        }
        assertTrue("$strict strict comparisons", strict > 150)
    }

    @Test
    fun aSingleClauseUtteranceRunsTheOneLineTheInstantMatcherGivesForTheWholeText() {
        var n = 0
        for (c in cases) {
            val out = StreamHarness.run(c, world).out
            val finals = out.filterIsInstance<StreamEvent.Final>().filter { it.text.isNotEmpty() }
            val commits = out.filterIsInstance<StreamEvent.Commit>()
            if (finals.size != 1 || commits.size != 1 || out.any { it is StreamEvent.RevisedAfterRun || it is StreamEvent.Control || it is StreamEvent.Cancel || it is StreamEvent.Drop || it is StreamEvent.Tail || it is StreamEvent.Deferred }) continue
            if (c["needs"]!!.jsonArray.any { it.jsonPrimitive.content in setOf("again", "undo", "numbers", "device", "click") }) continue
            val m = dev.updraft.core.instant.InstantMatcher { 0L }
            val langs = c["langs"]!!.jsonArray.map { it.jsonPrimitive.content }
            val today = m.match(finals[0].text, dev.updraft.core.instant.ScreenSize(360.0, 800.0), langs) ?: continue
            assertEquals(c["id"]!!.jsonPrimitive.content, today.trim(), commits[0].line)
            n++
        }
        assertTrue("$n single-clause cases compared", n >= 25)
    }

    @Test
    fun aFinalBelowTheConfidenceFloorIsReportedAndAStableEndSaysSo() {
        fun run(conf: Double?, upTo: Int): StreamEvent.Final? {
            val cs = ClauseStream(listOf("en"))
            cs.feed(StreamInput.Listen(0))
            cs.feed(StreamInput.Partial(300, "turn on wifi"))
            val evs = ArrayList<StreamEvent>()
            if (upTo == 3) evs += cs.feed(StreamInput.Final(550, "turn on wifi", conf))
            else { var t = 350L; while (t <= 700) { evs += cs.feed(StreamInput.Tick(t)); t += 50 } }
            return evs.filterIsInstance<StreamEvent.Final>().firstOrNull()
        }
        assertTrue(run(0.3, 3)!!.lowConfidence)
        assertFalse(run(0.5, 3)!!.lowConfidence)
        assertFalse(run(null, 3)!!.lowConfidence)
        val stable = run(null, 2)!!
        assertEquals("stable", stable.via)
        assertEquals(650L, stable.t)
    }

    @Test
    fun theStopCancelAndFillWordsOfTheStreamGrammarsAreTheWordsOfSpokenControl() {
        for (l in StreamHarness.langFiles) {
            val g = StreamGrammars.get(l)!!
            val active = listOf(g)
            for (ph in g.control.stop + g.control.cancel) {
                val text = if (g.control.compact) ph.joinToString("") else ph.joinToString(" ")
                val expected = dev.updraft.core.voice.SpokenControl.parse(text, listOf(l))
                val got = parseControl(text, active)
                assertEquals("$l: \"$text\"", expected?.name?.lowercase(), got)
            }
            if (g.control.compact) continue // a language without spaces cannot drop a polite word it cannot see: the controller hands the layer SpokenControl's word (StreamControllerTest)
            for (ph in g.control.stop) for (f in g.control.fill) {
                val text = (f + ph).joinToString(if (g.control.compact) "" else " ")
                assertEquals("$l: polite word \"$text\"", dev.updraft.core.voice.SpokenControl.parse(text, listOf(l))?.name?.lowercase(), parseControl(text, active))
            }
        }
    }

    @Test
    fun theLimitsAndTheRulesWithATestOfTheirOwn() {
        assertEquals(6, MAX_CLAUSES)
        assertEquals(300, MAX_UTTERANCE_CHARS)
        val seven = List(7) { "scroll up" }.joinToString(" then ")
        assertEquals(6, ClauseStream.segmentFinal(seven).clauses.size)
        // rule 3: an app whose name contains the connective is not cut at it
        val radio = StreamWorld(apps = listOf(StreamApp(listOf("Rock and Roll Radio"))))
        assertEquals(1, ClauseStream.segmentFinal("open rock and roll radio", world = radio).clauses.size)
        assertEquals(2, ClauseStream.segmentFinal("open rock and roll radio").clauses.size) // without rule 3 the final would cut "open rock | roll radio"
        // verb-last languages: no cut after the verb while a negation follows
        val hi = ClauseStream.segmentFinal("\u0928\u0940\u091a\u0947 \u0938\u094d\u0915\u094d\u0930\u0949\u0932 \u092e\u0924 \u0915\u0930\u094b", listOf("hi"))
        assertEquals(1, hi.clauses.size)
        assertEquals("tail", hi.clauses[0].role)
        // tokens: marks are items of their own; Han and kana are one item per code point
        assertEquals(listOf("open", "mail", ",", "then", "scroll", "."), tokenize("open mail, then scroll.").map { it.t })
        assertEquals(listOf("\u30e1", "\u30fc", "\u30eb", "\u3092", "\u958b", "\u3044", "\u3066", "\u3001", "\u4e0b", "\u306b"), tokenize("\u30e1\u30fc\u30eb\u3092\u958b\u3044\u3066\u3001\u4e0b\u306b").map { it.t })
        assertEquals(listOf("open" to 0, "mail" to 6, "\n" to 10, "maps" to 13), tokenize("open  mail\n  maps").map { it.t to it.s })
    }
}
