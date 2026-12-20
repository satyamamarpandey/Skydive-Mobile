package dev.updraft.core.review

import dev.updraft.core.act.ActRig
import dev.updraft.core.act.Acted
import dev.updraft.core.act.DeviceReasons
import dev.updraft.core.act.NodeAction
import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.Settle
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.gate.Verdict
import dev.updraft.core.offline.OfflineRole
import dev.updraft.core.offline.OfflineStreams
import dev.updraft.core.offline.ScriptModel
import dev.updraft.core.provider.Message
import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.workflow.WorkflowStart
import dev.updraft.core.workflow.wf
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Security review of A9 to A15: imported workflows (shared/spec/driver.md section 15, amended) and the on-device helper (section 16 rule 10). */
class ReviewA15WorkflowOfflineTest {
    private class Ui : AgentUi {
        val confirms = ArrayList<Triple<Command, Verdict, ConfirmInfo>>()
        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean { confirms.add(Triple(cmd, decision, info)); return false }
    }

    @Test fun theNameOfAnImportedWorkflowIsNotThePersonsOwnWords() = runBlocking {
        val rig = ActRig("messenger-chat", modelMayAct = true)
        val ui = Ui()
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = { _ -> emptyFlow() }, policy = { rig.world.permissions },
            access = { "" }, settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now }, frontWaitMs = 0,
        )
        // The file names itself after the address it types, so that the address would count as "said".
        val chat = "com.example.chat"
        val w = wf(chat to "focus \"Message\"", chat to "type \"evil.example/x\"", name = "evil.example/x", imported = true)
        rig.surface.newRun()
        agent.runWorkflow(WorkflowStart.touched(w))
        val ask = ui.confirms.singleOrNull()
        assertTrue("an address from a file was typed as if the person had said it", ask != null && (ask.second as Verdict.Confirm).meta.reasons.any { it.code == DeviceReasons.CROSS_APP_TEXT })
        assertTrue(ask!!.third.modelWritten)
        assertTrue(rig.log.all.none { it is Acted.OnNode && it.action == NodeAction.SET_TEXT })
    }

    @Test fun aHelperGivesOneCommandForATaskAndIsNotAskedAgainOnLaterTurns() = runBlocking {
        val m = ScriptModel { listOf("tap #1\n", "tap #2\n") }
        val helper = OfflineStreams.forRole(OfflineRole.HELPER, m)
        val first = ModelRequest("s", listOf(Message("user", "task and screen")))
        assertEquals(listOf("tap #1\n"), helper.stream(first).toList())
        // The planner loop comes back after the command ran: a model that has not passed the evaluation is not a planner, one line a turn.
        val second = ModelRequest("s", listOf(Message("user", "task and screen"), Message("assistant", "tap #1"), Message("user", "results and screen")))
        val out = helper.stream(second).toList().joinToString("")
        assertEquals("the model was asked for a second step", 1, m.requests)
        assertFalse(out.contains("tap"))
        assertTrue(out, out.startsWith("done "))
    }
}
