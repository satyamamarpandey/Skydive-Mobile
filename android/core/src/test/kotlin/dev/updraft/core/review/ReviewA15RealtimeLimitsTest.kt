package dev.updraft.core.review

import dev.updraft.core.realtime.ActOutcome
import dev.updraft.core.realtime.ActRunner
import dev.updraft.core.realtime.ActToolHandler
import dev.updraft.core.realtime.RealtimeEvent
import dev.updraft.core.realtime.RealtimeLimits
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Section 16 rule 3: a transcript resets the per-turn count, so there is a count for the whole conversation that nothing the provider sends can reset. */
class ReviewA15RealtimeLimitsTest {
    @Test fun aConversationHasACeilingOnToolCallsThatTranscriptsCannotReset() = runBlocking {
        var runs = 0
        val h = ActToolHandler(true, object : ActRunner {
            override suspend fun run(lines: String, confirmsBefore: Int): ActOutcome { runs++; return ActOutcome("done", confirmsBefore, false) }
        }, RealtimeLimits(maxToolCallsPerTurn = 2, maxToolCalls = 5))
        repeat(20) {
            h.userSaid("go on") // forged or echoed
            h.handle(RealtimeEvent.ToolCall("c", "act", "back"))
        }
        assertEquals(5, runs)
        assertTrue(h.handle(RealtimeEvent.ToolCall("c", "act", "back")).startsWith("refused"))
        h.forget() // a new conversation starts from nothing
        assertEquals("done", h.handle(RealtimeEvent.ToolCall("c", "act", "back")))
    }

    @Test fun aBlankTranscriptIsNotATurn() = runBlocking {
        var runs = 0
        val h = ActToolHandler(true, object : ActRunner {
            override suspend fun run(lines: String, confirmsBefore: Int): ActOutcome { runs++; return ActOutcome("done", confirmsBefore, false) }
        }, RealtimeLimits(maxToolCallsPerTurn = 1))
        h.handle(RealtimeEvent.ToolCall("c", "act", "back"))
        h.userSaid("  ")
        h.handle(RealtimeEvent.ToolCall("c", "act", "back"))
        assertEquals(1, runs)
    }
}
