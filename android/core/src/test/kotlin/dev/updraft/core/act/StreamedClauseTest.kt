package dev.updraft.core.act

import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Scripted
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.StepInfo
import dev.updraft.core.agent.Utterance
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Verdict
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One clause of a sentence that is still being spoken (docs/REALTIME-VOICE-SPEC.md 5.2 condition 5, 6.3): only the instant path may run, and only on a plain
 * `run` verdict. Anything else is deferred with nothing shown, asked or recorded, and never reaches the model.
 */
class StreamedClauseTest {
    private class Ui : AgentUi {
        val steps = ArrayList<StepInfo>()
        val confirms = ArrayList<Pair<Command, Verdict>>()
        val done = ArrayList<RunResult>()
        val states = ArrayList<String>()
        override fun step(info: StepInfo) { steps.add(info) }
        override fun state(state: String, label: String) { states.add(state) }
        override fun done(result: RunResult) { done.add(result) }
        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean { confirms.add(cmd to decision); return false }
    }

    private class Session(start: String, val mode: Mode, val model: Scripted = Scripted("done \"model was asked\"\n")) {
        val ui = Ui()
        val rig = ActRig(start)
        val audit = AuditLog(MemoryAuditStore())
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = model, policy = { rig.world.permissions },
            access = { "" }, audit = audit, settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
        )
        suspend fun clause(text: String, streamed: Boolean = true): RunResult { rig.surface.newRun(); return agent.run(Utterance.spoken(text), mode, streamed = streamed) }
    }

    @Test fun aPlainRunClauseActsAndIsNotDeferred() = runBlocking {
        val s = Session("messenger-chat", Mode.DRIVE)
        val r = s.clause("go back")
        assertFalse(r.deferred)
        assertTrue(r.summary, r.ok && r.instant)
        assertEquals(listOf<Acted>(Acted.Global(GlobalAction.BACK)), s.rig.log.all)
        assertTrue(s.model.calls.isEmpty())
    }

    @Test fun aScrollClauseActsOnce() = runBlocking {
        val s = Session("messenger-chat", Mode.DRIVE)
        val r = s.clause("scroll down")
        assertTrue(r.summary, r.ok && !r.deferred)
        assertEquals(1, s.rig.log.all.size)
    }

    @Test fun aClauseTheGateWouldConfirmIsDeferredWithNoPillNoStepNoAuditAndNothingDone() = runBlocking {
        val s = Session("bank-accounts", Mode.DRIVE) // a sensitive app: every acting command asks
        val r = s.clause("go back")
        assertTrue(r.deferred)
        assertTrue(s.ui.confirms.isEmpty())
        assertTrue(s.ui.steps.isEmpty())
        assertTrue(s.ui.done.isEmpty())
        assertTrue(s.audit.list().isEmpty())
        assertTrue(s.rig.nothingActed())
        assertTrue(s.model.calls.isEmpty())
        // the same words at the final, by today's path, ask in the usual way
        val again = s.clause("go back", streamed = false)
        assertFalse(again.deferred)
        assertEquals(1, s.ui.confirms.size)
    }

    @Test fun aDryRunClauseIsDeferredToo() = runBlocking {
        val s = Session("messenger-chat", Mode.DRY_RUN)
        val r = s.clause("go back")
        assertTrue(r.deferred)
        assertTrue(s.ui.steps.isEmpty() && s.rig.nothingActed() && s.audit.list().isEmpty())
    }

    @Test fun aClauseThatIsNotALocalCommandNeverReachesTheModel() = runBlocking {
        val s = Session("messenger-chat", Mode.DRIVE)
        val r = s.clause("turn on wifi")
        assertTrue(r.deferred)
        assertTrue(s.model.calls.isEmpty())
        assertTrue(s.rig.nothingActed() && s.ui.steps.isEmpty() && s.ui.states.isEmpty())
    }

    @Test fun theFlagIsResetSoTheNextRunIsAnOrdinaryOne() = runBlocking {
        val s = Session("bank-accounts", Mode.DRIVE)
        assertTrue(s.clause("go back").deferred)
        val ordinary = s.clause("go back", streamed = false)
        assertFalse(ordinary.deferred)
        assertEquals(1, s.ui.confirms.size) // judged in the usual way, with a confirmation
    }

    @Test fun anOrdinaryRunWithTheSameWordsStillRunsTheModelForWhatIsNotLocal() = runBlocking {
        val s = Session("messenger-chat", Mode.DRIVE)
        s.rig.surface.newRun()
        val r = s.agent.run(Utterance.spoken("turn on wifi"), Mode.DRIVE)
        assertFalse(r.deferred)
        assertEquals(1, s.model.calls.size)
    }
}
