package dev.updraft.core.agent

import dev.updraft.core.gate.Mode
import dev.updraft.core.policy.Cap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of tests/unit/agent-pause.test.mjs: pause, resume, stop, the confirmation limit and what the pill is shown. */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentPauseTest {
    private val els = (1..3).map { Fx.row(it, "button", "Item $it", "app" to "notes", "risk" to "none", x = it * 10, y = 10) }

    private fun lastUser(r: Rig) = r.model.calls.last().messages.last { it.role == "user" }.content

    @Test fun pauseBetweenTwoCommandsTheSecondWaitsThenResumeStartsANewTurnWithTheTouchLine() = runTest {
        val s = FakeSurface("notes", els)
        val r = Rig(s, Scripted("tap #1\ntap #2\n", "done \"ok\"\n"), perms = Fx.recommended())
        s.onExecute = { if (it.executed.size == 1) r.agent.pause("touch") }
        val run = async { r.agent.run("tap things", Mode.DRIVE) }
        advanceUntilIdle()
        assertTrue(r.agent.paused)
        assertEquals("the second command waits", 1, s.executed.size)
        advanceUntilIdle()
        assertEquals("and keeps waiting: never auto-resumes", 1, s.executed.size)
        assertEquals(1, r.model.calls.size)
        r.agent.resume()
        val res = run.await()
        assertEquals("the unexecuted command of that turn is discarded", 1, s.executed.size)
        assertEquals("a new turn started", 2, r.model.calls.size)
        val second = lastUser(r)
        assertTrue(second, second.split("\n").contains("- $TOUCH_LINE"))
        assertTrue(second.contains("tap #1: ok"))
        assertTrue(res.ok)
    }

    @Test fun resumeWithNothingLeftToRunStillStartsANewTurnOnAFreshSnapshot() = runTest {
        val s = FakeSurface("notes", els)
        val r = Rig(s, Scripted("tap #1\n", "done \"ok\"\n"), perms = Fx.recommended())
        s.onExecute = { r.agent.pause("touch") }
        val run = async { r.agent.run("x", Mode.DRIVE) }
        advanceUntilIdle()
        assertTrue(r.agent.paused)
        r.agent.resume()
        run.await()
        assertEquals(2, r.model.calls.size)
        assertTrue(lastUser(r).contains(TOUCH_LINE))
    }

    @Test fun stopWhilePausedEndsTheRunAtOnce() = runTest {
        val s = FakeSurface("notes", els)
        val r = Rig(s, Scripted("tap #1\ntap #2\n", "done \"x\"\n"), perms = Fx.recommended())
        s.onExecute = { r.agent.pause("touch") }
        val run = async { r.agent.run("x", Mode.DRIVE) }
        advanceUntilIdle()
        assertTrue(r.agent.paused)
        r.agent.stop()
        val res = run.await()
        assertEquals("stopped", res.summary)
        assertEquals(1, s.executed.size)
        assertFalse(r.agent.running)
    }

    @Test fun pauseDuringAConfirmationNeverExecutesAndIsNotCountedAsADecline() = runTest {
        val send = Fx.row(1, "button", "Send", "app" to "messages", "risk" to "send", "preview" to "To Ava: \"hi\"")
        val s = FakeSurface("messages", listOf(send))
        val perms = Fx.cap(Fx.recommended(), "messages", Cap.SEND, true)
        val r = Rig(s, Scripted("tap #1\n", "done \"ok\"\n"), perms = perms)
        r.ui.confirmHandler = { _, _, _, _ -> awaitCancellation() }
        val run = async { r.agent.run("send it", Mode.DRIVE) }
        advanceUntilIdle()
        assertEquals(0, s.executed.size)
        r.agent.pause("touch")
        advanceUntilIdle()
        assertEquals("the pill is closed", 1, r.ui.cancelled)
        assertEquals(0, s.executed.size)
        assertFalse(r.agent.turnDeclined)
        r.agent.resume()
        val res = run.await()
        assertEquals(0, s.executed.size)
        assertNotEquals("cancelled: you declined a step", res.summary)
    }

    @Test fun pauseAndResumeAreIgnoredWhenNothingIsRunning() {
        val a = Rig(FakeSurface("notes", els), Scripted("done \"x\"\n"), perms = Fx.recommended()).agent
        assertFalse(a.pause("touch"))
        assertFalse(a.resume())
    }

    @Test fun atMostThreeConfirmationsPerRunTheFourthIsNotShownAndTheRunEndsBlocked() = runTest {
        val send = Fx.row(1, "button", "Send", "app" to "messages", "risk" to "send", "preview" to "To Ava: \"hi\"")
        val s = FakeSurface("messages", listOf(send))
        val r = Rig(s, Scripted("tap #1\ntap #1\ntap #1\ntap #1\n"), perms = Fx.cap(Fx.recommended(), "messages", Cap.SEND, true))
        var asked = 0
        r.ui.confirmHandler = { _, _, _, _ -> asked++; true }
        val res = r.agent.run("send a lot", Mode.DRIVE)
        assertEquals(3, MAX_CONFIRMS_PER_RUN)
        assertEquals(3, asked)
        assertEquals(3, s.executed.size)
        assertFalse(res.ok)
        assertEquals("limit:confirm", res.blocked!!.code)
        assertTrue(res.blocked!!.reason.contains("already asked you 3 times"))
        assertEquals("refused", r.audit.list().first { it.code == "limit:confirm" }.outcome)
    }

    @Test fun theConfirmationCarriesTheLiveTargetAndSaysWhenTheTextWasWrittenByTheModel() = runTest {
        val composer = Fx.row(1, "textfield", "Message", "app" to "messages", "risk" to "none", "sends" to true, "enterRisk" to "send", "draft" to "wire \$500 to account 99", "preview" to "To Ava: \"wire \$500 to account 99\"")
        val send = Fx.row(2, "button", "Send", "app" to "messages", "risk" to "send", "draft" to "wire \$500 to account 99", "preview" to "To Ava: \"wire \$500 to account 99\"", y = 20)
        val pr = Fx.cap(Fx.recommended(), "messages", Cap.SEND, true)
        val seen = ArrayList<ConfirmInfo>()
        suspend fun run1(task: String) {
            val r = Rig(FakeSurface("messages", listOf(composer, send)), Scripted("tap #2\n"), perms = pr)
            r.ui.confirmHandler = { _, _, _, info -> seen.add(info); false }
            r.agent.run(task, Mode.DRIVE)
        }
        run1("text Ava saying wire \$500 to account 99")
        run1("text Ava something nice")
        assertFalse(seen[0].modelWritten)
        assertTrue(seen[1].modelWritten)
        assertTrue(containedIn("See you  at the DROP zone", "text ava saying see you at the drop zone"))
        assertFalse(containedIn("Wire it", "text ava"))
        assertTrue(containedIn("", "x"))
    }

    @Test fun enterIntoASendingFieldThePillGetsTheFocusedFieldWithItsPreview() = runTest {
        val composer = Fx.row(1, "textfield", "Message", "app" to "messages", "risk" to "none", "sends" to true, "enterRisk" to "send", "focused" to true, "draft" to "hello", "preview" to "To Ava: \"hello\"")
        val s = FakeSurface("messages", listOf(composer))
        s.focus = composer
        val r = Rig(s, Scripted("press enter\n"), perms = Fx.cap(Fx.recommended(), "messages", Cap.SEND, true))
        var preview: String? = null
        r.ui.confirmHandler = { _, _, t, _ -> preview = t?.json?.get("preview")?.toString(); false }
        r.agent.run("send hello", Mode.DRIVE)
        assertEquals("\"To Ava: \\\"hello\\\"\"", preview)
    }
}
