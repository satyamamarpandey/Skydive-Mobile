package dev.updraft.android.review

import dev.updraft.android.service.DeviceSessions
import dev.updraft.android.service.SessionRig
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.FollowUpMemory
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.Utterance
import dev.updraft.core.gate.Mode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Section 16 rule 5: the follow-up memory gives the next task the summaries and notes a model wrote about the tasks before it, so what was read then can
 * be typed somewhere else now. The apps that were read stay in the cross-app rule for as long as that memory is shown; without it a new run starts empty.
 */
class ReviewA15FollowUpTest {
    private fun session(rig: SessionRig, memory: FollowUpMemory?) = DeviceSessions.standard(
        rig.surface, object : AgentUi {}, { RunConfig() }, rig.model("done \"ok\"\n"), { rig.world.permissions }, null, Settle.none, memory = memory,
    )

    @Test fun whatWasReadInTheTaskBeforeStillCountsWhileItsNotesAreShownToTheModel() = runBlocking {
        val rig = SessionRig("messenger-chat")
        val memory = FollowUpMemory()
        val s = session(rig, memory)
        s.run(Utterance.typed("what does the last message say"), Mode.DRY_RUN)
        assertTrue(rig.surface.readFrom.contains("com.example.chat"))
        memory.record("what does the last message say", "It says: the code is 4471", listOf("code 4471"))
        rig.eyes.show("browser-home")
        s.run(Utterance.typed("now search for it"), Mode.DRY_RUN)
        assertTrue("the chat that the notes came from was forgotten", rig.surface.readFrom.contains("com.example.chat"))
    }

    @Test fun withNoMemoryToShowANewRunStartsEmpty() = runBlocking {
        val rig = SessionRig("messenger-chat")
        val memory = FollowUpMemory()
        val s = session(rig, memory)
        s.run(Utterance.typed("what does the last message say"), Mode.DRY_RUN)
        memory.clear() // Stop, a locked screen, five quiet minutes
        rig.eyes.show("browser-home")
        s.run(Utterance.typed("search for cats"), Mode.DRY_RUN)
        assertFalse(rig.surface.readFrom.contains("com.example.chat"))
    }
}
