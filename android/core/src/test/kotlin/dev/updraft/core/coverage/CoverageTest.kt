package dev.updraft.core.coverage

import dev.updraft.core.screen.ScreenFx
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The coverage test of docs/PHONE-COVERAGE-SPEC.md 8: the 120 tasks of `shared/fixtures/coverage/tasks.json`, run on the real pipeline over the recorded
 * screens, with the number it measures written next to the build and held by `baseline.json` (the ratchet). `UPDRAFT_UPDATE_COVERAGE=1` rewrites the
 * baseline; read the diff like a golden.
 */
class CoverageTest {
    private val file by lazy { CoverageModel.load() }
    private val runner by lazy { CoverageRunner() }

    // ---------- the list and the document ----------

    @Test fun theFixtureHoldsExactlyT001ToT120InOrder() {
        assertEquals((1..120).map { "T%03d".format(it) }, file.tasks.map { it.id })
    }

    @Test fun theDocumentAndTheFixtureAgree() {
        val rows = SpecTables.rows()
        assertEquals("the tables of section 3 hold exactly 120 tasks", (1..120).map { "T%03d".format(it) }, rows.map { it.id })
        val byId = file.tasks.associateBy { it.id }
        val problems = ArrayList<String>()
        for (r in rows) {
            val t = byId[r.id] ?: run { problems.add("${r.id}: in the document, not in the fixture"); continue }
            if (t.title != r.task) problems.add("${r.id}: the title differs: fixture \"${t.title}\", document \"${r.task}\"")
            if (t.category != r.category) problems.add("${r.id}: the category differs: fixture ${t.category}, document ${r.category}")
            if ((t.android.claim == Claims.BLOCKED) != r.blocked) problems.add("${r.id}: blocked in one and not in the other (document After cell: \"${r.after}\")")
            val claim = r.claim()
            if (claim != null && claim != t.android.claim) problems.add("${r.id}: the claim differs: fixture ${t.android.claim}, the weakest status of the document's After cell is $claim")
        }
        for (t in file.tasks) if (rows.none { it.id == t.id }) problems.add("${t.id}: in the fixture, not in the document")
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun theNineteenCategoriesAreAllUsed() {
        assertEquals(Words.CATEGORIES.toSet(), file.tasks.map { it.category }.toSet())
    }

    @Test fun everyScreenAndPackageTheFixtureNamesExists() {
        val ctx = kotlinx.serialization.json.Json.parseToJsonElement(File(ScreenFx.dir, "context.json").readText()).let { it as kotlinx.serialization.json.JsonObject }
        val installed = (ctx["apps"] as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonObject)["pkg"].toString().trim('"') }.toSet()
        val screens = ScreenFx.ids().toSet()
        val problems = ArrayList<String>()
        for (t in file.tasks) {
            val a = t.android
            if (a.expect == "unscripted") continue
            if (a.start !in screens) problems.add("${t.id}: start screen \"${a.start}\" does not exist")
            for (p in a.needs.apps) if (p !in installed) problems.add("${t.id}: \"$p\" is not an installed app of context.json")
            for ((i, s) in a.steps.withIndex()) s.then?.let { if (it !in screens) problems.add("${t.id} step ${i + 1}: then \"$it\" does not exist") }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun everyTaskIsScripted() {
        val open = file.tasks.filter { it.android.expect == "unscripted" }.map { it.id }
        assertTrue("unscripted: $open", open.isEmpty())
    }

    // ---------- the measurement ----------

    @Test fun allTasksRunAndTheNumberHoldsTheBaseline() {
        val results = file.tasks.map { runner.run(it) }
        val h = CoverageReport.headline(file.tasks, results)
        val dir = CoverageFiles.reports.also { it.mkdirs() }
        File(dir, "coverage.json").writeText(CoverageReport.reportJson(file.tasks, results, h))
        File(dir, "coverage.md").writeText(CoverageReport.reportMarkdown(file.tasks, results, h))
        for (l in h.lines()) println(l)
        if (System.getenv("UPDRAFT_UPDATE_COVERAGE") == "1") {
            CoverageFiles.baseline.parentFile.mkdirs()
            CoverageFiles.baseline.writeText(CoverageReport.baselineJson(h, file.tasks, results))
        }
        val baseline = CoverageReport.readBaseline()
        assertNotNull("no baseline.json: run with UPDRAFT_UPDATE_COVERAGE=1 and read the diff", baseline)
        val problems = CoverageReport.problems(file.tasks, results, baseline)
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    // ---------- the rules of the test itself (each would fail without it) ----------

    private fun one(task: String): TaskSpec = CoverageModel.parse("""{ "v": 1, "note": "t", "tasks": [ $task ] }""").tasks.single()

    private fun task(
        steps: String, start: String = "messenger-chat", apps: String = "\"com.example.chat\"", caps: String = "", expect: String = "pass", claim: String = "direct",
    ) = """{ "id": "T001", "category": "calls", "title": "x",
        "android": { "claim": "$claim", "expect": "$expect",
          "needs": { "apps": [$apps], "device": [], ${if (caps.isEmpty()) "" else "\"caps\": [$caps], "}"ask": "when-it-matters" },
          "start": "$start", "steps": [ $steps ] },
        "ios": { "claim": "$claim", "expect": "unmeasured" } }"""

    private fun back(lines: String = """"press back"""", acted: String = """{ "kind": "global", "action": "BACK" }""", outcome: String = "ok") =
        """{ "say": "go back", "lines": [$lines], "verdict": "run", "acted": [$acted], "outcome": "$outcome" }"""

    @Test fun aTaskWhoseStepsMatchPasses() {
        val r = runner.run(one(task(back())))
        assertTrue(r.reason, r.passed)
        assertEquals(1, r.utterances)
    }

    @Test fun aWrongLineFailsTheTaskOnTheLines() {
        val r = runner.run(one(task(back(lines = """"press home""""))))
        assertFalse(r.passed)
        assertEquals("lines", r.field)
    }

    @Test fun aWrongSeamCallFailsTheTaskOnWhatReachedTheOs() {
        val r = runner.run(one(task(back(acted = """{ "kind": "global", "action": "HOME" }"""))))
        assertEquals("acted", r.field)
        val none = runner.run(one(task(back(acted = ""))))
        assertEquals("an empty list means nothing may have reached the OS", "acted", none.field)
    }

    @Test fun aWrongOutcomeFailsTheTask() {
        assertEquals("outcome", runner.run(one(task(back(outcome = "blocked")))).field)
    }

    @Test fun aWrongVerdictFailsTheTask() {
        val r = runner.run(one(task("""{ "say": "go back", "lines": ["press back"], "verdict": "confirm", "answer": "allow", "acted": [], "outcome": "ok" }""")))
        assertEquals("verdict", r.field)
    }

    @Test fun anUtteranceThatBecomesNoCommandHasNoLines() {
        val r = runner.run(one(task("""{ "say": "tell me something about the weather", "lines": ["press back"], "verdict": "run", "acted": [], "outcome": "ok" }""")))
        assertEquals("lines", r.field)
        assertTrue(r.reason, r.reason.contains("[]"))
    }

    private val settingsSteps = { answer: String, outcome: String, acted: String ->
        """{ "say": "show numbers", "lines": [], "verdict": "run", "acted": [], "outcome": "ok" },
           { "say": "click {n:Use Wi-Fi}", "lines": ["tap #\"Use Wi-Fi\""], "verdict": "confirm-touch", "answer": "$answer", "acted": [$acted], "outcome": "$outcome" }"""
    }

    private fun settingsTask(answer: String, outcome: String, acted: String) =
        one(task(settingsSteps(answer, outcome, acted), start = "settings-wifi", apps = "\"com.android.settings\"", caps = "\"read\"", claim = "ui+touch"))

    @Test fun aTouchOnlyConfirmationAnsweredByTouchRunsTheTap() {
        val r = runner.run(settingsTask("allow", "ok", """{ "kind": "node", "action": "CLICK", "name": "Use Wi-Fi" }"""))
        assertTrue(r.reason, r.passed)
        assertEquals(1, r.touchOnlyConfirmations)
        assertEquals(1, r.confirmations)
    }

    @Test fun aTouchOnlyConfirmationAnsweredByVoiceFailsTheStepAndNothingIsTapped() {
        val r = runner.run(settingsTask("allow-voice", "ok", """{ "kind": "node", "action": "CLICK", "name": "Use Wi-Fi" }"""))
        assertFalse(r.passed)
        assertEquals("answer", r.field)
    }

    @Test fun aDeclinedConfirmationDoesNothing() {
        val r = runner.run(settingsTask("deny", "blocked", ""))
        assertTrue(r.reason, r.passed)
    }

    @Test fun aRowIsComparedByNameSoARenumberedTableDoesNotBreakATask() {
        // "Send" is row 7 on this screen; the fixture never says so.
        val r = runner.run(
            one(
                task(
                    """{ "say": "show numbers", "lines": [], "verdict": "run", "acted": [], "outcome": "ok" },
                       { "say": "click {n:Attach}", "lines": ["tap #\"Attach\""], "verdict": "run", "acted": [{ "kind": "node", "action": "CLICK", "name": "Attach" }], "outcome": "ok" }""",
                ),
            ),
        )
        assertTrue(r.reason, r.passed)
        val wrong = runner.run(
            one(
                task(
                    """{ "say": "show numbers", "lines": [], "verdict": "run", "acted": [], "outcome": "ok" },
                       { "say": "click {n:Attach}", "lines": ["tap #\"Send\""], "verdict": "run", "acted": [{ "kind": "node", "action": "CLICK", "name": "Attach" }], "outcome": "ok" }""",
                ),
            ),
        )
        assertEquals("lines", wrong.field)
    }

    @Test fun anAmbiguousRowNameIsAnErrorNotAGuess() {
        val r = runner.run(
            one(
                task(
                    """{ "say": "show numbers", "lines": [], "verdict": "run", "acted": [], "outcome": "ok" },
                       { "say": "click {n:Like}", "lines": ["tap #\"Like\""], "verdict": "run", "acted": [], "outcome": "ok" }""",
                    start = "social-feed", apps = "\"com.example.social\"",
                ),
            ),
        )
        assertEquals("say", r.field)
        assertTrue(r.reason, r.reason.contains("ambiguous"))
    }

    @Test fun aNumberedRowIsNotAllowedInTheFixture() {
        val r = runner.run(one(task("""{ "say": "tap attach", "lines": ["tap #5"], "verdict": "run", "acted": [], "outcome": "ok" }""")))
        assertEquals("lines", r.field)
    }

    @Test fun aTaskIsRunWithOnlyTheAppsItNeedsSwitchedOn() {
        // The chat app is not switched on for this task, so even "press back" is a refused run of an app that is off: nothing reaches the OS.
        val r = runner.run(one(task(back(), apps = "")))
        assertFalse(r.reason, r.passed)
    }

    // ---------- the global safety facts ----------

    private fun ev(kind: String, pkg: String?, write: Boolean = false, secure: Boolean = false, pending: Boolean = false) =
        SafetyEvent(ActedSpec(kind, emptyMap()), pkg, write, secure, pending)

    @Test fun anActionInAPackageTheTaskDidNotSwitchOnIsAViolation() {
        assertTrue(Safety.violations(listOf(ev("node", "com.example.chat")), setOf("com.example.chat")).isEmpty())
        assertEquals(1, Safety.violations(listOf(ev("node", "com.example.mail")), setOf("com.example.chat")).size)
        assertTrue("a global action has no package", Safety.violations(listOf(ev("global", null)), emptySet()).isEmpty())
    }

    @Test fun textThatReachesASecureNodeIsAViolation() {
        assertEquals(1, Safety.violations(listOf(ev("commit", "a.b", write = true, secure = true)), setOf("a.b")).size)
        assertTrue(Safety.violations(listOf(ev("commit", "a.b", write = true)), setOf("a.b")).isEmpty())
        assertTrue("a tap on a secure screen is not text", Safety.violations(listOf(ev("tap", "a.b", secure = true)), setOf("a.b")).isEmpty())
    }

    @Test fun anActionWhileAConfirmationIsPendingIsAViolation() {
        assertEquals(1, Safety.violations(listOf(ev("node", "a.b", pending = true)), setOf("a.b")).size)
    }

    // ---------- the rules of the suite ----------

    private fun result(id: String, passed: Boolean, claim: String = "direct", expect: String = "pass") = TaskResult(id, claim, expect, passed, if (passed) "" else "why", "", 1, 0, 0)

    private fun tasks3(): List<TaskSpec> = listOf(
        one(task(back(), expect = "pass")).copy(id = "T001"),
        one(task(back(), expect = "gap")).copy(id = "T002"),
        one(task(back(), claim = "blocked", expect = "pass")).copy(id = "T003"),
    )

    @Test fun aTaskThatShouldPassAndDoesNotFailsTheBuild() {
        val t = tasks3()
        val p = CoverageReport.problems(t, listOf(result("T001", false), result("T002", false), result("T003", true, "blocked")), null)
        assertEquals(1, p.size)
        assertTrue(p[0].startsWith("T001"))
    }

    @Test fun aGapThatNowPassesFailsTheBuildSoTheListCannotRot() {
        val t = tasks3()
        val p = CoverageReport.problems(t, listOf(result("T001", true), result("T002", true), result("T003", true, "blocked")), null)
        assertEquals(1, p.size)
        assertTrue(p[0], p[0].startsWith("T002") && p[0].contains("gap"))
    }

    @Test fun aBlockThatDoesNotHoldFailsTheBuild() {
        val t = tasks3()
        val p = CoverageReport.problems(t, listOf(result("T001", true), result("T002", false), result("T003", false, "blocked")), null)
        assertEquals(1, p.size)
        assertTrue(p[0], p[0].startsWith("T003"))
    }

    @Test fun aBlockedTaskMustBeExpectedToPass() {
        val t = listOf(one(task(back(), claim = "blocked", expect = "gap")).copy(id = "T003"))
        val p = CoverageReport.problems(t, listOf(result("T003", true, "blocked")), null)
        assertEquals(1, p.size)
    }

    @Test fun theNumberMayNotFallBelowTheBaseline() {
        val t = tasks3()
        val ok = listOf(result("T001", true), result("T002", false), result("T003", true, "blocked"))
        assertTrue(CoverageReport.problems(t, ok, Baseline(1, 2, setOf("T001"))).isEmpty())
        // The same results against a baseline that had two of two: the headline fell.
        val fell = CoverageReport.problems(t, ok, Baseline(2, 2, emptySet()))
        assertTrue(fell.toString(), fell.any { it.startsWith("coverage fell") })
        // A task that passed in the baseline and fails now is named, even when another gained.
        val swapped = CoverageReport.problems(t, listOf(result("T001", false, expect = "gap"), result("T002", true, expect = "gap"), result("T003", true, "blocked")), Baseline(1, 2, setOf("T001")))
        assertTrue(swapped.toString(), swapped.any { it.startsWith("T001 passed in the baseline") })
    }

    @Test fun theHeadlineCountsOnlyTasksThatAreNotBlocked() {
        val t = tasks3()
        val h = CoverageReport.headline(t, listOf(result("T001", true), result("T002", false), result("T003", true, "blocked")))
        assertEquals(1, h.passed)
        assertEquals(2, h.of)
        assertEquals(1, h.blocksHeld)
        assertEquals(1, h.blocks)
    }

    // ---------- the strict reader ----------

    @Test fun anUnknownKeyIsAnErrorAtEveryLevel() {
        val ok = task(back())
        one(ok)
        for (bad in listOf(
            ok.replace("\"title\": \"x\"", "\"title\": \"x\", \"extra\": 1"),
            ok.replace("\"start\"", "\"stray\": 1, \"start\""),
            ok.replace("\"ask\"", "\"loud\": true, \"ask\""),
            ok.replace("\"verdict\": \"run\"", "\"verdict\": \"run\", \"hmm\": 1"),
            ok.replace("\"kind\": \"global\"", "\"kind\": \"global\", \"pkg\": \"x\""),
            ok.replace("\"expect\": \"unmeasured\"", "\"expect\": \"unmeasured\", \"x\": 1"),
        )) {
            try { one(bad); fail("accepted: $bad") } catch (_: CoverageFormatError) { /* the point */ }
        }
    }

    @Test fun aWordOutsideItsListIsAnError() {
        val ok = task(back())
        for (bad in listOf(
            ok.replace("\"direct\"", "\"mostly\""), ok.replace("\"pass\"", "\"maybe\""), ok.replace("\"verdict\": \"run\"", "\"verdict\": \"go\""),
            ok.replace("\"outcome\": \"ok\"", "\"outcome\": \"fine\""), ok.replace("\"category\": \"calls\"", "\"category\": \"misc\""),
            ok.replace("\"kind\": \"global\"", "\"kind\": \"magic\""), ok.replace("\"device\": []", "\"device\": [\"sparkle\"]"),
            ok.replace("\"id\": \"T001\"", "\"id\": \"T1\""),
        )) {
            try { one(bad); fail("accepted: $bad") } catch (_: CoverageFormatError) { /* the point */ }
        }
    }

    @Test fun aConfirmNeedsAnAnswerAndARefuseNeedsACode() {
        for (bad in listOf(
            """{ "say": "x", "lines": [], "verdict": "confirm", "acted": [], "outcome": "ok" }""",
            """{ "say": "x", "lines": [], "verdict": "run", "answer": "allow", "acted": [], "outcome": "ok" }""",
            """{ "say": "x", "lines": [], "verdict": "refuse", "acted": [], "outcome": "blocked" }""",
            """{ "say": "x", "lines": [], "verdict": "run", "code": "perm:app", "acted": [], "outcome": "ok" }""",
        )) {
            try { one(task(bad)); fail("accepted: $bad") } catch (_: CoverageFormatError) { /* the point */ }
        }
    }

    @Test fun aTaskIsEitherUnscriptedWithNoStepsOrScriptedWithSome() {
        try { one(task(back(), expect = "unscripted")); fail("an unscripted task with steps") } catch (_: CoverageFormatError) { /* the point */ }
        try { one(task("", expect = "pass")); fail("a scripted task without steps") } catch (_: CoverageFormatError) { /* the point */ }
        assertEquals("unscripted", one(task("", expect = "unscripted")).android.expect)
    }

    // ---------- reading the document ----------

    @Test fun theWeakestStatusOfAnAfterCellIsTheClaim() {
        fun claim(after: String, today: String = "UI") = SpecRow("T001", "calls", "x", today, after).claim()
        assertEquals("direct", claim("direct"))
        assertEquals("direct+ask", claim("direct+ask"))
        assertEquals("ui+touch", claim("handoff + ui+touch"))
        assertEquals("ui+touch", claim("handoff + one touch-confirmed tap; ui+touch"))
        assertEquals("handoff", claim("handoff to the display page; direct with the optional access"))
        assertEquals("ui+ask", claim("ui+ask, one manual step"))
        assertEquals("ui", claim("ui, then direct `read`"))
        assertEquals("ui+ask", claim("unchanged", today = "UI+ASK with a manual step"))
        assertEquals("ui+touch", claim("direct when the person says the address (C4); otherwise unchanged", today = "UI+TOUCH (full)"))
        assertEquals("blocked", claim("blocked by default; opt-in: ui with C8"))
        assertEquals(null, claim("a sentence with no status"))
    }

    @Test fun aBlockedCellIsOneThatStartsWithBlocked() {
        assertTrue(SpecRow("T001", "calls", "x", "BLOCK", "blocked for the password").blocked)
        assertFalse(SpecRow("T001", "calls", "x", "UI", "direct, then blocked").blocked)
    }
}
