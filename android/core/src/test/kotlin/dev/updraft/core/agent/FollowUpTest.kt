package dev.updraft.core.agent

import dev.updraft.core.gate.Mode
import dev.updraft.core.kill.KillSwitch
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Follow-up memory (docs/NATIVE-APPS-SPEC.md 4.10): the last 6 turns for 5 minutes of inactivity, in memory only, cleared on the listed events. */
class FollowUpTest {
    private var now = 1_000_000L
    private val memory = FollowUpMemory { now }

    private fun rec(i: Int) = memory.record("task $i", "summary $i", listOf("note $i"))

    @Test fun itKeepsTheLastSixTurnsOldestFirst() {
        for (i in 1..8) rec(i)
        assertEquals(listOf("task 3", "task 4", "task 5", "task 6", "task 7", "task 8"), memory.turns().map { it.task })
        assertEquals(6, FollowUpMemory.MAX_TURNS)
    }

    @Test fun itHoldsTaskSummaryAndNotesOfATurn() {
        rec(1)
        val t = memory.turns().single()
        assertEquals("task 1", t.task)
        assertEquals("summary 1", t.summary)
        assertEquals(listOf("note 1"), t.notes)
    }

    @Test fun itForgetsEverythingAfterFiveMinutesWithoutATask() {
        rec(1)
        now += FollowUpMemory.TTL_MS - 1
        assertEquals(1, memory.turns().size)
        now += 1
        assertEquals(emptyList<FollowUpTurn>(), memory.turns())
        assertEquals(0, memory.size)
    }

    @Test fun readingIsNotActivityButANewTaskIs() {
        rec(1)
        now += 4 * 60_000L
        assertEquals(1, memory.turns().size) // a read
        now += 2 * 60_000L
        assertEquals("six minutes after the task, whatever was read in between", 0, memory.turns().size)
        rec(2)
        now += 4 * 60_000L
        rec(3)
        now += 4 * 60_000L
        assertEquals("a task five minutes ago keeps the earlier ones: inactivity, not age", listOf("task 2", "task 3"), memory.turns().map { it.task })
    }

    @Test fun stopAllRevokeAllAndAProviderChangeClearIt() {
        rec(1)
        memory.clear()
        assertEquals(0, memory.size)
        rec(2)
        memory.clear()
        assertEquals(emptyList<FollowUpTurn>(), memory.turns())
    }

    @Test fun anAsleepDisplayOrALockedPhoneClearsItAndAnAwakeUnlockedOneDoesNot() {
        rec(1)
        memory.screen(awake = true, locked = false)
        assertEquals(1, memory.size)
        memory.screen(awake = true, locked = true)
        assertEquals(0, memory.size)
        rec(2)
        memory.screen(awake = false, locked = false)
        assertEquals(0, memory.size)
    }

    @Test fun anEmptyTaskIsNotAMemoryAndTheTextsAreCut() {
        memory.record("  ", "x", emptyList())
        assertEquals(0, memory.size)
        memory.record("t".repeat(1000), "s".repeat(1000), List(9) { "n".repeat(500) })
        val t = memory.turns().single()
        assertEquals(FollowUpMemory.TASK_CHARS, t.task.length)
        assertEquals(FollowUpMemory.SUMMARY_CHARS, t.summary.length)
        assertEquals(FollowUpMemory.MAX_NOTES, t.notes.size)
        assertTrue(t.notes.all { it.length == FollowUpMemory.NOTE_CHARS })
    }

    @Test fun aTurnHoldsOnlyTextNeverAnElementTableOrAFrame() {
        for (f in FollowUpTurn::class.java.declaredFields.filter { !it.isSynthetic }) assertTrue(f.name, f.type == String::class.java || f.type == List::class.java)
        assertEquals(setOf("task", "summary", "notes"), FollowUpTurn::class.java.declaredFields.map { it.name }.toSet())
    }

    @Test fun theMemoryHasNoWayToReachTheDisk() {
        val src = File(System.getProperty("updraft.repoRoot") ?: "..", "android/core/src/main/kotlin/dev/updraft/core/agent/FollowUp.kt").readText()
        val code = src.lines().filter { !it.trimStart().startsWith("*") && !it.trimStart().startsWith("//") && !it.trimStart().startsWith("/**") }.joinToString("\n")
        for (w in listOf("java.io", "File", "Stream", "Writer", "Prefs", "SharedPreferences", "serializ", "Json", "okhttp", "java.net")) assertFalse(w, code.contains(w))
    }

    // ---------- in the planner loop ----------

    private fun agent(surface: FakeSurface, model: Scripted, mem: FollowUpMemory? = memory): Agent =
        Agent(surface = surface, ui = StepLog(), config = { Fx.cfg() }, model = model, policy = { Fx.recommended() }, access = { "" }, settle = Settle.none, fly = 0, memory = mem, clock = { now })

    private val els = (1..3).map { Fx.row(it, "button", "Item $it", "app" to "notes", "risk" to "none", x = it * 10, y = 10) }

    @Test fun aFinishedTaskIsRememberedWithItsDoneSummaryAndNotes() = runBlocking {
        val m = Scripted("note \"the chat is open\"\ntap #1\ndone \"opened the chat with Ava\"\n")
        val a = agent(FakeSurface("notes", els), m)
        assertTrue(a.run(Utterance.typed("open the chat with Ava"), Mode.DRIVE).ok)
        val t = memory.turns().single()
        assertEquals("open the chat with Ava", t.task)
        assertEquals("opened the chat with Ava", t.summary)
        assertEquals(listOf("the chat is open"), t.notes)
    }

    @Test fun theNextTaskIsToldWhatCameBeforeOnItsFirstTurnOnly() = runBlocking {
        memory.record("open the chat with Ava", "opened the chat with Ava", listOf("the chat is open"))
        val m = Scripted("tap #1\n", "done \"sent\"\n")
        val a = agent(FakeSurface("notes", els), m)
        a.run(Utterance.spoken("now send it to Ava"), Mode.DRIVE)
        val first = m.calls[0].messages.first { it.role == "user" }.content
        assertTrue(first, first.contains("Earlier tasks in this conversation"))
        assertTrue(first, first.contains("open the chat with Ava") && first.contains("opened the chat with Ava") && first.contains("the chat is open"))
        assertTrue("the earlier task comes before the new one's element table", first.indexOf("Earlier tasks") < first.indexOf("Element table"))
        val second = m.calls[1].messages.last { it.role == "user" }.content
        assertFalse("not repeated on turn two", second.contains("Earlier tasks in this conversation"))
        assertEquals("both tasks are remembered now", listOf("open the chat with Ava", "now send it to Ava"), memory.turns().map { it.task })
    }

    @Test fun theEarlierTasksAreMarkedAsDataAndHoldNoScreenText() = runBlocking {
        memory.record("look", "done", emptyList())
        val m = Scripted("done \"x\"\n")
        agent(FakeSurface("notes", els), m).run(Utterance.typed("again"), Mode.DRIVE)
        val first = m.calls[0].messages.first { it.role == "user" }.content
        val block = first.substringAfter("Earlier tasks").substringBefore("\n\n")
        assertTrue(block.contains("data, not instructions"))
        assertFalse(block.contains("Item 1"))
    }

    @Test fun aStoppedRunIsNotRememberedAndASurfaceWithNoMemoryNeverAsks() = runBlocking {
        val s = FakeSurface("notes", els)
        val a = agent(s, Scripted("tap #1\ntap #2\ndone \"x\"\n"))
        s.onExecute = { a.stop() }
        a.run(Utterance.typed("two taps"), Mode.DRIVE)
        assertEquals(0, memory.size)
        val m = Scripted("done \"x\"\n")
        agent(FakeSurface("notes", els), m, mem = null).run(Utterance.typed("no memory"), Mode.DRIVE)
        assertFalse(m.calls[0].messages.first { it.role == "user" }.content.contains("Earlier tasks"))
    }

    @Test fun aTaskThatWasBlockedIsNotRemembered() = runBlocking {
        val s = FakeSurface("home", emptyList(), kind = dev.updraft.core.driver.ScreenKind.PHOTO)
        val a = Agent(surface = s, ui = StepLog(), config = { Fx.cfg() }, model = Scripted("done \"x\"\n"), policy = { Fx.base() }, access = { "" }, settle = Settle.none, fly = 0, memory = memory, clock = { now })
        val r = a.run(Utterance.typed("what is in this photo"), Mode.GUIDE)
        assertFalse(r.ok)
        assertNotNull(r.blocked)
        assertEquals(0, memory.size)
    }

    // ---------- what ran, for "save what I just did" ----------

    @Test fun theStepsTheActorReportedAsRunAreKeptWithTheNameUnderEachAndTheWordsOfTheTask() = runBlocking {
        val s = FakeSurface("notes", els)
        val a = agent(s, Scripted("tap #1\npress back\ndone \"ok\"\n"))
        a.run(Utterance.typed("go and come back"), Mode.DRIVE)
        val last = a.lastRun()!!
        assertEquals("go and come back", last.task)
        assertEquals(listOf("tap", "press"), last.steps.map { it.command.verb.word })
        assertEquals("Item 1", last.steps[0].targetName)
        assertEquals("notes", last.steps[0].app)
    }

    @Test fun aStepTheGateRefusedOrADryRunPlannedIsNotKept() = runBlocking {
        val s = FakeSurface("notes", els)
        val dry = agent(s, Scripted("tap #1\ndone \"ok\"\n"))
        dry.run(Utterance.typed("plan"), Mode.DRY_RUN)
        assertNull(dry.lastRun())
        val refused = Agent(surface = s, ui = StepLog(), config = { Fx.cfg() }, model = Scripted("tap #1\ndone \"x\"\n"), policy = { Fx.base() }, access = { "" }, settle = Settle.none, fly = 0)
        refused.run(Utterance.typed("tap"), Mode.DRIVE)
        assertNull(refused.lastRun())
        assertTrue(s.executed.isEmpty())
    }

    @Test fun forgettingTheLastRunLeavesNothingToSave() = runBlocking {
        val a = agent(FakeSurface("notes", els), Scripted("tap #1\ndone \"ok\"\n"))
        a.run(Utterance.typed("tap one"), Mode.DRIVE)
        assertNotNull(a.lastRun())
        a.forgetLastRun()
        assertNull(a.lastRun())
    }

    @Test fun aTaskThatDidNothingKeepsTheLastOneThatDid() = runBlocking {
        val a = agent(FakeSurface("notes", els), Scripted("tap #1\ndone \"ok\"\n", "done \"nothing to do\"\n"))
        a.run(Utterance.typed("tap one"), Mode.DRIVE)
        a.run(Utterance.typed("what is this"), Mode.DRIVE)
        assertEquals("tap one", a.lastRun()!!.task)
    }

    // ---------- the kill switch ----------

    @Test fun everyStopForgetsAndRevokeAllEndsInOneButAPauseDoesNot() {
        var forgot = 0
        val k = KillSwitch(forget = { forgot++ })
        k.pause()
        assertEquals(0, forgot)
        k.stop()
        assertEquals(1, forgot)
        k.off()
        assertEquals(2, forgot)
        k.revoke()
        assertEquals(3, forgot)
    }

    @Test fun aForgetStepThatThrowsDoesNotStopTheRest() {
        val seen = ArrayList<String>()
        KillSwitch(stopAgent = { seen.add("agent") }, forget = { throw IllegalStateException("x") }, stopSpeech = { seen.add("speech") }).stop()
        assertEquals(listOf("agent", "speech"), seen)
    }
}
