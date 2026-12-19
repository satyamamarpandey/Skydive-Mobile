package dev.updraft.core.agent

import dev.updraft.core.commands.Command
import dev.updraft.core.driver.ExecResult
import dev.updraft.core.gate.Mode
import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.provider.ModelStream
import dev.updraft.core.policy.Cap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of tests/unit/agent-pacing.test.mjs. The fixed `pace` of the PWA is replaced by the [Settle] hook (A4): the driver waits
 * for the screen to settle, and the loop calls the hook once per batch, never between commands that arrive together.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentSettleTest {
    private val els = (1..3).map { Fx.row(it, "app", "A$it", "app" to "home", "risk" to "none", "opens" to listOf("directory", "messages", "shop")[it - 1], x = it * 10, y = 10, w = 20, h = 20) }
    private fun perms() = Fx.on(Fx.base(), "directory", "messages", "shop")
    private fun oneChunk(text: String) = ModelStream { flow { emit(text) } }

    private class Recorder : Settle {
        val calls = ArrayList<Pair<String, ExecResult?>>()
        override suspend fun settle(cmd: Command, result: ExecResult?) { calls.add(cmd.raw to result) }
    }

    private class MoveLog : Overlay {
        val moves = ArrayList<Int>()
        override suspend fun moveTo(x: Double, y: Double, label: String?, ms: Int) { moves.add(ms) }
        override fun draw(cmd: Command): Pair<Double, Double> = 5.0 to 5.0
    }

    private fun agent(reply: String, settle: Settle, overlay: Overlay, fly: Int): Agent =
        Agent(FakeSurface("home", els), config = { RunConfig() }, model = oneChunk(reply), policy = { perms() }, overlay = overlay, settle = settle, fly = fly)

    @Test fun threeCommandsInOneChunkSettleOnceNotThreeTimes() = runTest {
        val rec = Recorder()
        agent("box #1\ncircle #2\npoint #3\n", rec, MoveLog(), 180).run("show me", Mode.GUIDE)
        assertEquals(1, rec.calls.size)
        assertEquals("point #3", rec.calls[0].first)
    }

    @Test fun theFlyTimeIsPassedToEveryCompanionMove() = runTest {
        val moves = MoveLog()
        agent("box #1\npoint #2\n", Recorder(), moves, 123).run("show me", Mode.GUIDE)
        assertTrue(moves.moves.size >= 2)
        assertTrue(moves.moves.toString(), moves.moves.all { it == 123 })
    }

    @Test fun instantPaceFlyZeroAndNoWaiting() = runTest {
        val moves = MoveLog()
        val a = agent("box #1\npoint #2\n", Settle.pace(0), moves, 0)
        a.run("show me", Mode.GUIDE)
        assertTrue(moves.moves.all { it == 0 })
        assertEquals(0, currentTime)
    }

    @Test fun aCommandAloneInItsChunkStillSettles() = runTest {
        val rec = Recorder()
        agent("box #1\n", rec, MoveLog(), 10).run("show me", Mode.GUIDE)
        assertEquals(1, rec.calls.size)
    }

    @Test fun thePaceHookWaitsItsMilliseconds() = runTest {
        agent("box #1\n", Settle.pace(50), MoveLog(), 0).run("show me", Mode.GUIDE)
        assertEquals(50, currentTime)
    }

    @Test fun anActingCommandSettlesAfterExecuteAndTheHookSeesTheResult() = runTest {
        val s = FakeSurface("notes", listOf(Fx.row(1, "button", "Save", "app" to "notes", "risk" to "none")))
        val rec = Recorder()
        val order = ArrayList<String>()
        s.onExecute = { order.add("execute") }
        val settle = Settle { c, r -> order.add("settle"); rec.settle(c, r) }
        val a = Agent(s, config = { RunConfig() }, model = dev.updraft.core.agent.Scripted("tap #1\n", "done \"x\"\n"), policy = { Fx.on(Fx.base(), "notes") }, settle = settle)
        a.run("save", Mode.DRIVE)
        assertEquals(listOf("execute", "settle"), order.take(2))
        assertNotNull(rec.calls[0].second)
        assertEquals("ok", rec.calls[0].second!!.text)
    }

    @Test fun aShowCommandSettlesWithNoExecutionResult() = runTest {
        val rec = Recorder()
        agent("point #1\n", rec, MoveLog(), 0).run("show me", Mode.GUIDE)
        assertNull(rec.calls[0].second)
    }

    @Test fun aRefusedCommandNeverSettles() = runTest {
        val rec = Recorder()
        val s = FakeSurface("home", els)
        val a = Agent(s, config = { RunConfig() }, model = oneChunk("open \"Shop\"\n"), policy = { Fx.on(Fx.base(), "directory") }, settle = rec)
        a.run("go", Mode.DRIVE)
        assertEquals(0, rec.calls.size)
        assertEquals(0, s.executed.size)
        assertEquals(Cap.READ.id, "read")
    }
}
