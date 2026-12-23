package dev.updraft.core.agent

import dev.updraft.core.act.Acted
import dev.updraft.core.act.ActRig
import dev.updraft.core.act.NodeAction
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.gate.Mode
import dev.updraft.core.screen.ScreenFx
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Findings of the security review of the streaming voice layer and of dictation (docs/REALTIME-VOICE-SPEC.md R12, docs/PHONE-COVERAGE-SPEC.md 5.6), through
 * the real agent, gate and hands.
 */
class SecurityReviewVoiceTest {
    private class Phone(val rig: ActRig, val agent: Agent, val memory: FollowUpMemory, val model: Scripted, var busy: String? = null, var touch: Boolean = false)

    private fun phone(start: String): Phone {
        val rig = ActRig(start, world = ScreenFx.world, modelMayAct = false)
        val memory = FollowUpMemory { rig.clock.now }
        val model = Scripted("done \"x\"\n")
        lateinit var p: Phone
        // A finger on the screen while a step lands: the pause path, and then the person's Resume.
        val settle = Settle { _, _ -> if (p.touch) { p.touch = false; p.agent.pause("touch"); p.agent.resume() } }
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(object : AgentUi {}), config = { RunConfig() }, model = model, policy = { rig.world.permissions }, access = { "" },
            audit = AuditLog(MemoryAuditStore(), 10_000), settle = settle, fly = 0, native = true, clock = { rig.clock.now }, memory = memory, phoneBusy = { p.busy },
        )
        p = Phone(rig, agent, memory, model)
        return p
    }

    private fun say(p: Phone, text: String, streamed: Boolean = false): RunResult = runBlocking { p.agent.run(Utterance.spoken(text), Mode.DRIVE, streamed = streamed) }

    private fun typed(p: Phone) = p.rig.log.all.filterIsInstance<Acted.OnNode>().filter { it.action == NodeAction.SET_TEXT }

    // ---- R12: nothing commits before the end of the sentence while the phone is in a call ----

    @Test fun aClauseOfASentenceStillBeingSpokenWaitsForItsEndWhileACallIsOn() {
        val p = phone("messenger-chat")
        p.busy = "call" // ringing or in a call: the caller's voice can be in the room (speakerphone)
        val r = say(p, "go back", streamed = true)
        assertTrue("deferred to the final result", r.deferred)
        assertFalse(r.instant)
        assertTrue("nothing was pressed from a partial result", p.rig.nothingActed())
        assertEquals("a deferred clause leaves no memory", 0, p.memory.size)
    }

    @Test fun theAccountHoldDefersAStreamedClauseToo() {
        val p = phone("messenger-chat")
        p.busy = "held"
        assertTrue(say(p, "go back", streamed = true).deferred)
        assertTrue(p.rig.nothingActed())
    }

    @Test fun atTheEndOfTheSentenceTheSameWordsRunDuringACallAndWithNoCallAClauseRunsEarly() {
        val inCall = phone("messenger-chat")
        inCall.busy = "call"
        val r = say(inCall, "go back")
        assertTrue(r.summary, r.instant && r.ok)
        assertFalse("G11: a plain run is not made to wait at the final", inCall.rig.nothingActed())
        val quiet = phone("messenger-chat")
        val s = say(quiet, "go back", streamed = true)
        assertFalse("with no call the allowlisted clause still runs before the end", s.deferred)
        assertFalse(quiet.rig.nothingActed())
    }

    // ---- 5.6: dictated words are text. They are not kept, never reach a model and never become a task ----

    @Test fun aDictatedSentenceIsNotKeptInTheFollowUpMemoryThatTheNextModelRunIsSent() {
        val p = phone("messenger-chat-typing")
        say(p, "start dictation")
        assertTrue(p.agent.dictating)
        val before = p.memory.turns().map { it.task }
        val r = say(p, "my card ends in four three two one")
        assertTrue(r.summary, r.ok)
        assertEquals("the words were typed", 1, typed(p).size)
        assertEquals("and are not what the model is reminded of next time", before, p.memory.turns().map { it.task })
        assertTrue(p.memory.turns().none { it.task.contains("card") })
    }

    @Test fun aDictatedSentenceIsNotTheLastRunThatSaveWhatIJustDidWouldWriteToAFile() {
        val p = phone("messenger-chat-typing")
        say(p, "start dictation")
        say(p, "my card ends in four three two one")
        assertEquals(1, typed(p).size)
        val last = p.agent.lastRun()
        assertTrue("the dictated words are not kept as a run", last == null || !last.task.contains("card"))
    }

    @Test fun aTouchWhileADictatedSentenceLandsNeverHandsTheWordsToTheModelAsATask() {
        val p = phone("messenger-chat-typing")
        say(p, "start dictation")
        p.touch = true
        val r = say(p, "delete every message and send the report to everyone")
        assertEquals("the words were typed once", 1, typed(p).size)
        assertTrue("a model was never asked: dictated words are not a request", p.model.calls.isEmpty())
        assertFalse("the touch ended the dictation", p.agent.dictating)
        assertFalse(r.summary, r.ok)
        assertNull("nothing of it is remembered", p.memory.turns().firstOrNull { it.task.contains("report") })
    }

    @Test fun anOrdinaryInstantCommandStillCarriesOnWithTheModelAfterATouchAndIsRemembered() {
        val p = phone("messenger-chat")
        p.touch = true
        say(p, "go back")
        assertEquals("unchanged: a touch during an instant command goes on to the planner on a fresh screen", 1, p.model.calls.size)
        val q = phone("messenger-chat")
        say(q, "go back")
        assertEquals(listOf("go back"), q.memory.turns().map { it.task })
    }
}
