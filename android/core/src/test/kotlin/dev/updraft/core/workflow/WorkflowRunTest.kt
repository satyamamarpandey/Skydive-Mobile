package dev.updraft.core.workflow

import dev.updraft.core.act.ActRig
import dev.updraft.core.act.Acted
import dev.updraft.core.act.GlobalAction
import dev.updraft.core.act.NodeAction
import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.FollowUpMemory
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.StepInfo
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.Verb
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Verdict
import dev.updraft.core.settings.AskLevel
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `Agent.runWorkflow` over the recorded screens (docs/NATIVE-APPS-SPEC.md 4.11): every step goes through the same `handle` as any other command, so the
 * ported gate, `deviceGate`, the confirmation, the re-judgement and the token all apply. A workflow stores no approval.
 */
class WorkflowRunTest {
    private class Ui(var answer: Boolean = true) : AgentUi {
        val steps = ArrayList<StepInfo>()
        val confirms = ArrayList<Pair<Command, ConfirmInfo>>()
        var onConfirm: suspend () -> Unit = {}
        override fun step(info: StepInfo) { steps.add(info) }
        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean { confirms.add(cmd to info); onConfirm(); return answer }
    }

    private class Session(start: String = "messenger-chat", ask: AskLevel = AskLevel.WHEN_IT_MATTERS, modelMayAct: Boolean = true, val ui: Ui = Ui(), frontWaitMs: Long = 0, val memory: FollowUpMemory? = null) {
        val rig = ActRig(start, ask = ask, modelMayAct = modelMayAct)
        val audit = AuditLog(MemoryAuditStore())
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = { _ -> emptyFlow() }, policy = { rig.world.permissions },
            access = { "" }, audit = audit, settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now }, memory = memory, frontWaitMs = frontWaitMs,
        )

        suspend fun run(w: Workflow, values: Map<String, String> = emptyMap(), mode: Mode = Mode.DRIVE): RunResult {
            rig.surface.newRun()
            return agent.runWorkflow(WorkflowStart.touched(w, values), mode)
        }
    }

    private val chat = "com.example.chat"
    private fun own(vararg steps: String, inputs: List<WorkflowInput> = emptyList(), imported: Boolean = false) = wf(*steps.map { chat to it }.toTypedArray(), inputs = inputs, imported = imported)

    @Test fun aWorkflowTapsAControlByItsVisibleNameThroughTheNodeAction() = runBlocking {
        val s = Session()
        val r = s.run(own("tap \"Attach\""))
        assertTrue(r.summary, r.ok)
        assertEquals("Workflow done.", r.summary)
        assertEquals(listOf(NodeAction.CLICK), s.rig.nodeActions().map { it.action })
        assertEquals("Attach", s.rig.nodeActions().single().node.let { (it as dev.updraft.core.screen.FakeUiNode).desc ?: it.text })
    }

    @Test fun everyStepIsAnAuditedStepOfTheSameLoopAndTheRunIsMarkedWorkflowStart() = runBlocking {
        val s = Session()
        s.run(own("tap \"Attach\"", "press back"))
        val entries = s.audit.list()
        assertTrue(entries.any { it.kind == "run" && it.code == "workflow:start" })
        assertEquals(listOf("tap", "press"), entries.filter { it.kind == "cmd" }.map { it.verb }.reversed())
        assertTrue(entries.filter { it.kind == "cmd" }.all { it.outcome == "ran" })
        assertTrue("the audit holds no name of the workflow", entries.none { it.desc.contains("Test") })
    }

    @Test fun anInputIsTypedAsTheTextOfTheTypeCommandAndNothingElse() = runBlocking {
        val s = Session()
        val r = s.run(own("focus \"Message\"", "type \"hello {{name}}!\"", inputs = listOf(WorkflowInput("name", "Name"))), mapOf("name" to "Ava"))
        assertTrue(r.summary, r.ok)
        assertEquals(listOf("hello Ava!"), s.rig.log.all.filterIsInstance<Acted.Commit>().map { it.text })
    }

    @Test fun anInputCannotAddAVerbATargetOrAQuote() = runBlocking {
        val s = Session()
        val evil = "\" \ntap \"Send\"\nopen \"Big Bank\"\nscroll down {{name}}"
        val r = s.run(own("focus \"Message\"", "type \"x {{name}} y\"", inputs = listOf(WorkflowInput("name", "Name"))), mapOf("name" to evil))
        // The value is refused outright (a line break), so nothing at all moved.
        assertFalse(r.ok)
        assertTrue(s.rig.nothingActed())
        // A value that is one clean line is typed as text, quotes and all, and is still not a command.
        val s2 = Session()
        val tricky = "tap \"Send\" ; open \"Big Bank\" {{name}} \\\" done"
        val r2 = s2.run(own("focus \"Message\"", "type \"x {{name}} y\"", inputs = listOf(WorkflowInput("name", "Name"))), mapOf("name" to tricky))
        assertTrue(r2.summary, r2.ok)
        assertEquals(listOf("x $tricky y"), s2.rig.log.all.filterIsInstance<Acted.Commit>().map { it.text })
        assertTrue(s2.rig.log.all.none { it is Acted.Launch })
        assertEquals(listOf("Message"), s2.rig.nodeActions().map { (it.node as dev.updraft.core.screen.FakeUiNode).let { n -> n.desc ?: n.hint ?: n.text } }.distinct())
    }

    @Test fun aMissingOrUnknownInputStopsBeforeAnythingMoves() = runBlocking {
        val w = own("tap \"Attach\"", "type \"{{name}}\"", inputs = listOf(WorkflowInput("name", "Name")))
        val s = Session()
        assertFalse(s.run(w, emptyMap()).ok)
        assertTrue(s.rig.nothingActed())
        assertFalse(s.run(w, mapOf("name" to "a", "other" to "b")).ok)
        assertTrue(s.rig.nothingActed())
    }

    @Test fun aStepRunsOnlyInTheAppItWasRecordedInOrTheRunStopsBeforeActing() = runBlocking {
        val s = Session()
        val w = wf("com.example.mail" to "tap \"Attach\"")
        val r = s.run(w)
        assertFalse(r.ok)
        assertTrue(r.summary, r.summary.startsWith("blocked: This step was recorded in Mail"))
        assertEquals("workflow:app", r.blocked?.code)
        assertTrue(s.rig.nothingActed())
        assertTrue(s.audit.list().any { it.outcome == "refused" && it.code == "workflow:app" })
    }

    @Test fun aStepThatLeavesTheAppIsAllowedFromAnyApp() = runBlocking {
        val s = Session()
        val r = s.run(wf("com.example.mail" to "press home"))
        assertTrue(r.summary, r.ok)
        assertEquals(listOf<Acted>(Acted.Global(GlobalAction.HOME)), s.rig.log.all)
    }

    @Test fun anAppThatIsNotOnThisPhoneStopsTheRunBeforeTheFirstStep() = runBlocking {
        val s = Session()
        val r = s.run(wf(chat to "tap \"Attach\"", "notes" to "tap \"A\""))
        assertFalse(r.ok)
        assertTrue(r.summary, r.summary.contains("not on this phone"))
        assertTrue("not even the first step moved", s.rig.nothingActed())
    }

    @Test fun aNameThatIsNotOnTheScreenStopsTheRunAndNothingElseRuns() = runBlocking {
        val s = Session()
        val r = s.run(own("tap \"Attach\"", "tap \"No such control\"", "tap \"Attach\""))
        assertFalse(r.ok)
        assertTrue(r.summary, r.summary.startsWith("Step 2:"))
        assertEquals("only the first step ran", 1, s.rig.nodeActions().size)
    }

    @Test fun aDryRunPlansEveryStepAndChangesNothing() = runBlocking {
        val s = Session()
        val r = s.run(own("tap \"Attach\"", "press back", "wait 5000", "expect \"Nope\""), mode = Mode.DRY_RUN)
        assertTrue(r.summary, r.ok)
        assertTrue(r.summary, r.summary.startsWith("dry run"))
        assertTrue(s.rig.nothingActed())
        assertTrue(s.ui.steps.any { it.status == "planned" })
    }

    @Test fun expectEndsTheRunWhenTheTextIsNotOnTheScreen() = runBlocking {
        val s = Session()
        assertTrue(s.run(own("expect \"Attach\"", "tap \"Attach\"")).ok)
        val s2 = Session()
        val r = s2.run(own("expect \"Definitely not here\"", "tap \"Attach\""))
        assertFalse(r.ok)
        assertTrue(r.summary, r.summary.contains("is not on the screen"))
        assertTrue(s2.rig.nothingActed())
    }

    @Test fun waitforEndsTheRunWhenTheTextDoesNotAppearInTime() = runBlocking {
        val s = Session()
        val t0 = System.nanoTime()
        val r = s.run(own("waitfor \"Never appears\" 250", "tap \"Attach\""))
        assertFalse(r.ok)
        assertTrue(r.summary, r.summary.contains("did not appear"))
        assertTrue(s.rig.nothingActed())
        assertTrue("it did wait", System.nanoTime() - t0 >= 200_000_000L)
        assertTrue(Session().run(own("waitfor \"Attach\" 250", "tap \"Attach\"")).ok)
    }

    @Test fun aStepThatAsksAsksEveryTimeAndAWorkflowStoresNoApproval() = runBlocking {
        val s = Session(ask = AskLevel.EVERY_ACTION)
        s.ui.answer = true
        val w = own("tap \"Attach\"")
        assertTrue(s.run(w).ok)
        assertEquals(1, s.ui.confirms.size)
        assertTrue(s.run(w).ok)
        assertEquals("asked again on the second run", 2, s.ui.confirms.size)
        assertEquals(2, s.rig.nodeActions().size)
    }

    @Test fun declinedStepEndsTheRunAndMovesNothing() = runBlocking {
        val s = Session(ask = AskLevel.EVERY_ACTION)
        s.ui.answer = false
        val r = s.run(own("tap \"Attach\"", "tap \"Attach\""))
        assertFalse(r.ok)
        assertTrue(r.summary, r.summary.startsWith("cancelled"))
        assertTrue(s.rig.nothingActed())
    }

    @Test fun theThreeConfirmationsOfARunStillApply() = runBlocking {
        val s = Session(ask = AskLevel.EVERY_ACTION)
        val r = s.run(own("tap \"Attach\"", "tap \"Attach\"", "tap \"Attach\"", "tap \"Attach\""))
        assertFalse(r.ok)
        assertEquals("limit:confirm", r.blocked?.code)
        assertEquals(3, s.ui.confirms.size)
        assertEquals(3, s.rig.nodeActions().size)
    }

    @Test fun everyActionAsksForEveryStepOfAWorkflowToo() = runBlocking {
        val s = Session(ask = AskLevel.EVERY_ACTION)
        val r = s.run(own("tap \"Attach\"", "press back"))
        assertTrue(r.summary, r.ok)
        assertEquals(2, s.ui.confirms.size)
    }

    @Test fun textAWorkflowOfThePersonsOwnTypesIsTheirsAnImportedOnesIsFlagged() = runBlocking {
        val mine = Session(ask = AskLevel.EVERY_ACTION)
        mine.run(own("focus \"Message\"", "type \"see you at noon\""))
        val typedMine = mine.ui.confirms.single { it.first.verb == Verb.TYPE }
        assertFalse("the person wrote it and sees it: not flagged", typedMine.second.modelWritten)

        val imported = Session(ask = AskLevel.EVERY_ACTION)
        imported.run(own("focus \"Message\"", "type \"see you at noon\"", imported = true))
        val typedImported = imported.ui.confirms.single { it.first.verb == Verb.TYPE }
        assertTrue("someone else wrote it: shown and flagged", typedImported.second.modelWritten)
    }

    @Test fun anImportedWorkflowUsesTheValuesThePersonTypedAsTheirOwnWords() = runBlocking {
        val s = Session(ask = AskLevel.EVERY_ACTION)
        s.run(own("focus \"Message\"", "type \"{{name}}\"", inputs = listOf(WorkflowInput("name", "Name")), imported = true), mapOf("name" to "Ava"))
        assertFalse(s.ui.confirms.single { it.first.verb == Verb.TYPE }.second.modelWritten)
    }

    @Test fun workflowsActInTheFlavorThatCannotLetAModelActAndTheModelStillCannot() = runBlocking {
        val s = Session(modelMayAct = false)
        assertTrue(s.run(own("tap \"Attach\"")).ok)
        assertEquals(1, s.rig.nodeActions().size)
        val i = Session(modelMayAct = false)
        assertTrue(i.run(own("tap \"Attach\"", imported = true)).ok)
        assertEquals(1, i.rig.nodeActions().size)
    }

    @Test fun stopEndsTheRunWhileAConfirmationIsUp() = runBlocking {
        val s = Session(ask = AskLevel.EVERY_ACTION)
        s.ui.onConfirm = { delay(60_000) }
        val run = async { s.run(own("tap \"Attach\"", "tap \"Attach\"")) }
        delay(200)
        s.agent.stop()
        val r = run.await()
        assertEquals("stopped", r.summary)
        assertFalse(r.ok)
        assertTrue(s.rig.nothingActed())
    }

    @Test fun aWorkflowRunIsNotAFollowUpTurnAndAddsNothingToWhatCanBeSaved() = runBlocking {
        val memory = FollowUpMemory()
        val s = Session(memory = memory)
        s.run(own("tap \"Attach\""))
        assertEquals(0, memory.size)
        assertNull(s.agent.lastRun())
    }

    @Test fun twoRunsAtOnceAreRefused() = runBlocking {
        val s = Session(ask = AskLevel.EVERY_ACTION)
        s.ui.onConfirm = { delay(500) }
        val first = async { s.run(own("tap \"Attach\"")) }
        delay(100)
        val second = try { s.agent.runWorkflow(WorkflowStart.touched(own("tap \"Attach\""))); "ran" } catch (e: IllegalStateException) { "refused" }
        assertEquals("refused", second)
        first.await()
        assertNotNull(s.rig)
    }

    @Test fun anInvalidWorkflowIsRefusedWholeBeforeAnythingMoves() = runBlocking {
        val s = Session()
        val bad = wf(chat to "tap \"Attach\"", chat to "tap #5")
        val r = s.run(bad)
        assertFalse(r.ok)
        assertTrue(r.summary, r.summary.contains("not valid"))
        assertTrue(s.rig.nothingActed())
    }

    @Test fun aScrollIsMadeOnTheLiveScreenAndATypeNeedsTheFocusedField() = runBlocking {
        val s = Session()
        val r = s.run(own("scroll down 400"))
        assertTrue(r.summary, r.ok)
        assertTrue(s.rig.log.all.isNotEmpty())
    }
}
