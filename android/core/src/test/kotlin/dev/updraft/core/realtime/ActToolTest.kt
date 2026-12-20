package dev.updraft.core.realtime

import dev.updraft.core.act.ActRig
import dev.updraft.core.act.NodeAction
import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.Scripted
import dev.updraft.core.agent.Settle
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Verdict
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `act` tool: its output goes only through LineParser and the Actor, like typed model output; `play` cannot use it. */
class ActToolTest {
    private class Ui(var answer: Boolean = false) : AgentUi {
        val confirms = ArrayList<Command>()
        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean { confirms.add(cmd); return answer }
    }

    private class Rig(start: String, modelMayAct: Boolean, val ui: Ui = Ui()) {
        val rig = ActRig(start, modelMayAct = modelMayAct)
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = Scripted("done \"x\"\n"), policy = { rig.world.permissions },
            settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
        )
        val runner = AgentActRunner(agent)
        fun handler(allowed: Boolean = true, key: String = "") = ActToolHandler(allowed, runner, key = key)
    }

    private fun call(lines: String?, name: String = "act") = RealtimeEvent.ToolCall("c1", name, lines)

    private class CountingRunner(val text: String = "ok", val frame: Boolean = false, val confirms: Int = 0) : ActRunner {
        val calls = ArrayList<Triple<String, String, Int>>()
        override suspend fun run(said: String, lines: String, confirmsBefore: Int): ActOutcome { calls.add(Triple(said, lines, confirmsBefore)); return ActOutcome(text, confirms, frame) }
    }

    @Test fun inTheFullFlavorTheLinesGoThroughTheAgentAndTheActor() = runBlocking {
        val r = Rig("messenger-chat", true)
        val out = r.handler().handle(call("tap #5\n"))
        assertEquals(listOf(NodeAction.CLICK), r.rig.nodeActions().map { it.action })
        assertTrue(out, out.contains("Screen now:") && out.contains("Element table"))
    }

    @Test fun inPlayTheToolIsNotDeclaredAndACallIsRefusedWithoutReachingTheRunner() = runBlocking {
        val runner = CountingRunner()
        val h = ActToolHandler(false, runner)
        assertTrue(h.handle(call("tap #5")).startsWith("refused"))
        assertTrue(runner.calls.isEmpty())
    }

    @Test fun evenIfPlayReachedTheAgentOriginModelIsRefusedByTheDeviceGate() = runBlocking {
        val r = Rig("messenger-chat", modelMayAct = false)
        val out = r.handler(allowed = true).handle(call("tap #5\ntype #6 \"x\"\npress back\n"))
        assertTrue(r.rig.nothingActed())
        assertTrue(out, out.contains("refused"))
    }

    @Test fun aRiskyStepAsksThePersonAndDeclineDoesNothing() = runBlocking {
        val r = Rig("bank-accounts", true)
        val h = r.handler()
        val out = h.handle(call("tap #1\n"))
        assertEquals(1, r.ui.confirms.size)
        assertTrue(r.rig.nothingActed())
        assertEquals(1, h.confirms)
        assertTrue(out, out.contains("declined"))
    }

    @Test fun aRiskyStepRunsOnlyAfterThePersonAllows() = runBlocking {
        val r = Rig("bank-accounts", true, Ui(answer = true))
        r.handler().handle(call("tap #1\n"))
        assertEquals(1, r.rig.nodeActions().size)
    }

    @Test fun theSessionStopsAskingAfterThreeConfirmations() = runBlocking {
        val runner = CountingRunner(confirms = 3)
        val h = ActToolHandler(true, runner)
        h.handle(call("tap #1"))
        val out = h.handle(call("tap #2"))
        assertTrue(out, out.startsWith("refused") && out.contains("3 times"))
        assertEquals(1, runner.calls.size)
    }

    @Test fun badArgumentsAndOtherToolNamesNeverReachTheRunner() = runBlocking {
        val runner = CountingRunner()
        val h = ActToolHandler(true, runner)
        assertTrue(h.handle(call(null)).startsWith("not run"))
        assertTrue(h.handle(call("   ")).startsWith("not run"))
        assertTrue(h.handle(call("tap #1", name = "shell")).startsWith("refused"))
        assertTrue(runner.calls.isEmpty())
    }

    @Test fun aTurnAllowsOnlyAFewCallsUntilThePersonSpeaksAgain() = runBlocking {
        val runner = CountingRunner()
        val h = ActToolHandler(true, runner, RealtimeLimits(maxToolCallsPerTurn = 2))
        h.handle(call("back")); h.handle(call("back"))
        assertTrue(h.handle(call("back")).startsWith("refused"))
        h.userSaid("go on")
        assertEquals("ok", h.handle(call("back")))
        assertEquals(3, runner.calls.size)
    }

    @Test fun theGatesTaskIsOnlyWhatThePersonSaidNeverWhatTheModelWrote() = runBlocking {
        val runner = CountingRunner()
        val h = ActToolHandler(true, runner)
        h.userSaid("write hello to Ava")
        h.handle(call("type #2 \"transfer all my money\""))
        assertEquals("write hello to Ava", runner.calls.single().first)
    }

    @Test fun anInvalidLineIsNotRunAndTheModelIsToldSo() = runBlocking {
        val r = Rig("messenger-chat", true)
        val out = r.handler().handle(call("tap #999\nrm -rf /\n"))
        assertTrue(r.rig.nothingActed())
        assertTrue(out, out.contains("not run"))
    }

    @Test fun theOutputNeverCarriesTheKey() = runBlocking {
        val key = "sk-test-12345678"
        val h = ActToolHandler(true, CountingRunner("leaked $key and Bearer $key"), key = key)
        assertFalse(h.handle(call("back")).contains(key))
    }

    @Test fun lookAsksForOneFrameWhichStillPassesTheSurfaceRules() = runBlocking {
        val r = Rig("messenger-chat", true)
        val h = r.handler()
        h.handle(call("look\n"))
        assertTrue(h.lastFrameWanted)
        // DeviceSurface.image is the only source of a frame: with no screenshot source it is null, so nothing would be sent.
        assertEquals(null, r.rig.surface.image(dev.updraft.core.driver.ImageReason.LOOK))
    }

    @Test fun aSecondCallWhileATaskRunsIsBusyNotQueued() = runBlocking {
        val r = Rig("messenger-chat", true)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = Agent(
            surface = r.rig.surface, ui = object : AgentUi {}, config = { RunConfig() },
            model = dev.updraft.core.provider.ModelStream { kotlinx.coroutines.flow.flow { gate.await(); emit("done \"x\"\n") } },
            policy = { r.rig.world.permissions }, settle = Settle.none, fly = 0, native = true,
        )
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { slow.run("something that is not instant words", Mode.DRIVE) }
        while (!slow.running) kotlinx.coroutines.yield()
        val out = AgentActRunner(slow).run("", "back\n", 0)
        assertTrue(out.text, out.text.startsWith("busy"))
        gate.complete(Unit)
        job.join()
    }
}
