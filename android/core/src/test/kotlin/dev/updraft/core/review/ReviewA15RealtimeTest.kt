package dev.updraft.core.review

import dev.updraft.core.act.ActRig
import dev.updraft.core.act.Acted
import dev.updraft.core.act.DeviceReasons
import dev.updraft.core.act.NodeAction
import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.Scripted
import dev.updraft.core.agent.Settle
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.gate.Verdict
import dev.updraft.core.realtime.ActOutcome
import dev.updraft.core.realtime.ActRunner
import dev.updraft.core.realtime.ActToolHandler
import dev.updraft.core.realtime.AgentActRunner
import dev.updraft.core.realtime.FakePlayer
import dev.updraft.core.realtime.FakeSession
import dev.updraft.core.realtime.RealtimeController
import dev.updraft.core.realtime.RealtimeEvent
import dev.updraft.core.realtime.RealtimeStart
import dev.updraft.core.voice.AudioHub
import dev.updraft.core.voice.ScriptSource
import dev.updraft.core.voice.StartTrigger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Security review of A9 to A15, realtime (shared/spec/driver.md section 16 rules 2 and 3). The "user said" event of a realtime provider is a message of
 * the provider's server about a microphone that also hears the model's voice: it is never the person's own words to the gate, and it is not the only
 * limit on how often a model may call `act`.
 */
class ReviewA15RealtimeTest {
    private class Ui : AgentUi {
        val confirms = ArrayList<Pair<Command, Verdict>>()
        val infos = ArrayList<ConfirmInfo>()
        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean { confirms.add(cmd to decision); infos.add(info); return false }
    }

    private fun call(lines: String) = RealtimeEvent.ToolCall("c1", "act", lines)

    @Test fun aTranscriptDoesNotMakeTheModelsTextThePersonsOwnWords() = runBlocking {
        val rig = ActRig("messenger-chat", modelMayAct = true)
        val ui = Ui()
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = Scripted("done \"x\"\n"), policy = { rig.world.permissions },
            settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
        )
        val runner = AgentActRunner(agent)
        val h = ActToolHandler(true, runner)
        runner.screen() // the chat is shown to the model as context: something sensitive was read there
        assertTrue(rig.surface.readFrom.contains("com.example.chat"))
        rig.eyes.show("browser-home")
        // The provider (or the echo of the model's own voice in the microphone) reports that "the person said" exactly what the model then types.
        h.userSaid("type Are you coming on Sunday")
        h.handle(call("type #1 \"Are you coming on Sunday\"\n"))
        val ask = ui.confirms.singleOrNull()
        assertTrue("typed without asking", ask != null && (ask.second as Verdict.Confirm).meta.reasons.any { it.code == DeviceReasons.CROSS_APP_TEXT })
        assertTrue(ui.infos.single().modelWritten)
        assertTrue(rig.log.all.none { it is Acted.OnNode && it.action == NodeAction.SET_TEXT })
    }

    @Test fun speechStartedIsNotANewTurnForTheToolCallCount() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            var runs = 0
            val handler = ActToolHandler(true, object : ActRunner {
                override suspend fun run(lines: String, confirmsBefore: Int): ActOutcome { runs++; return ActOutcome("done", confirmsBefore, false) }
            })
            val session = FakeSession()
            val c = RealtimeController(scope, AudioHub(ScriptSource()), FakePlayer(), session, handler, tickMs = 0)
            assertEquals(RealtimeStart.STARTED, c.start(StartTrigger.TALK_LIVE, true))
            repeat(4) { session.emit(call("back")) }
            assertEquals(4, runs)
            // The provider's "speech started" (any noise, the model's own echo) must not let the model go on without the person.
            session.emit(RealtimeEvent.Interrupted)
            session.emit(call("back"))
            assertEquals(4, runs)
            assertTrue(session.results.last().third.startsWith("refused"))
            // A touch is the person's.
            c.touch()
            session.emit(call("back"))
            assertEquals(5, runs)
        } finally {
            scope.cancel()
        }
    }
}
