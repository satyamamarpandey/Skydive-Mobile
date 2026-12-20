package dev.updraft.core.confirm

import dev.updraft.core.act.Acted
import dev.updraft.core.act.NodeAction
import dev.updraft.core.agent.Scripted
import dev.updraft.core.gate.Mode
import dev.updraft.core.kill.KillSwitch
import dev.updraft.core.screen.Rect
import dev.updraft.core.screen.UiWindow
import dev.updraft.core.screen.WindowType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The acceptance row of A9, end to end: the loop, the gates, the Actor, the pill. Nothing runs unless a real touch or the shown number says so. */
class PillIntegrationTest {
    private fun sendRig(handsFree: HandsFreeSession? = null, timeoutMs: Long = 24_000) =
        PillRig("messenger-chat", Scripted("tap #7\ndone \"sent\"\n"), handsFree = handsFree, timeoutMs = timeoutMs)

    @Test fun whileThePillIsUpTheActorIsAwaitingTheUser() = runBlocking {
        val p = sendRig()
        val r = p.run(this, "send it")
        p.pill()
        assertTrue(p.rig.surface.actor.awaitingUser)
        p.cancelByTouch()
        r.await()
        assertFalse(p.rig.surface.actor.awaitingUser)
    }

    @Test fun whileThePillIsUpNothingCanBeDispatchedNotEvenByTheAgentItself() = runBlocking {
        val p = sendRig()
        val r = p.run(this, "send it")
        p.pill()
        val c = p.rig.cmd("tap #5")
        val t = p.rig.surface.resolve(c)
        try {
            p.rig.surface.execute(c, p.rig.token(c, t), dev.updraft.core.driver.ExecOpts())
            fail("the Actor must refuse while a confirmation is pending")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("confirmation is pending"))
        }
        assertTrue(p.rig.nothingActed())
        p.cancelByTouch(); r.await()
        Unit
    }

    @Test fun aRealPressOnAllowSendsThroughANodeActionWithAFreshToken() = runBlocking {
        val p = sendRig()
        val r = p.run(this, "send it")
        p.pill()
        assertTrue(p.allow())
        val res = r.await()
        assertTrue(res.summary, res.ok)
        assertEquals(listOf(NodeAction.CLICK), p.rig.nodeActions().map { it.action })
        assertTrue(p.audit.list().any { it.confirmed })
    }

    @Test fun cancelByTouchDoesNothing() = runBlocking {
        val p = sendRig()
        val r = p.run(this, "send it")
        p.pill()
        assertTrue(p.cancelByTouch())
        val res = r.await()
        assertFalse(res.ok)
        assertTrue(p.rig.nothingActed())
    }

    @Test fun anObscuredPressDoesNotSendAnythingAndTheRunWaitsForTheTimeout() = runBlocking {
        val p = sendRig(timeoutMs = 300)
        val r = p.run(this, "send it")
        p.pill()
        p.now += 10_000
        p.controller.allowTouch(PillFx.touch(TouchAction.DOWN, p.now, obscured = true))
        assertFalse(p.controller.allowTouch(PillFx.touch(TouchAction.UP, p.now + 200, obscured = true)))
        val res = r.await()
        assertFalse(res.ok)
        assertTrue(p.rig.nothingActed())
        assertEquals(CancelCause.TIMEOUT, p.controller.lastCause)
    }

    @Test fun theTimeoutCancelsAndNeverAllows() = runBlocking {
        val p = sendRig(timeoutMs = 150)
        val r = p.run(this, "send it")
        p.pill()
        val res = r.await()
        assertFalse(res.ok)
        assertTrue(p.rig.nothingActed())
        assertEquals(CancelCause.TIMEOUT, p.controller.lastCause)
        assertNull(p.controller.view)
    }

    @Test fun stopWhileThePillIsUpCancelsAndNeverAllows() = runBlocking {
        val p = sendRig()
        val r = p.run(this, "send it")
        p.pill()
        p.agent.stop()
        val res = r.await()
        assertEquals("stopped", res.summary)
        assertTrue(p.rig.nothingActed())
        assertNull(p.controller.view)
        assertFalse(p.allow())
        assertFalse(p.rig.surface.actor.awaitingUser)
    }

    @Test fun pauseWhileThePillIsUpCancelsItAndNothingRunsUntilTheStop() = runBlocking {
        val p = sendRig()
        val r = p.run(this, "send it")
        p.pill()
        assertTrue(p.agent.pause("touch"))
        repeat(20) { yield() }
        assertNull(p.controller.view)
        assertTrue(p.rig.nothingActed())
        assertTrue(p.steps.any { it.status == "refused" && it.detail.contains("touched") })
        p.agent.stop()
        r.await()
        assertTrue(p.rig.nothingActed())
    }

    @Test fun revokeAllWhileThePillIsUpCancelsAndNeverAllows() = runBlocking {
        val p = sendRig()
        val r = p.run(this, "send it")
        p.pill()
        val k = KillSwitch(rejectConfirm = { p.controller.cancel(CancelCause.REVOKE) }, stopHands = { p.rig.surface.stop() }, stopAgent = { p.agent.stop() })
        k.revoke()
        r.await()
        assertTrue(p.rig.nothingActed())
        assertEquals(CancelCause.REVOKE, p.controller.lastCause)
    }

    @Test fun theNumberOnThePillAllowsASendByVoice() = runBlocking {
        val p = sendRig()
        val r = p.run(this, "send it")
        val v = p.pill()
        assertEquals(47, v.voiceNumber)
        p.now += 10_000
        assertEquals(ConfirmationController.VoiceResult.ALLOWED, p.controller.voice("confirm 47"))
        assertTrue(r.await().ok)
        assertEquals(1, p.rig.nodeActions().size)
    }

    @Test fun aWrongNumberByVoiceSendsNothing() = runBlocking {
        val p = sendRig(timeoutMs = 200)
        val r = p.run(this, "send it")
        p.pill()
        p.now += 10_000
        assertEquals(ConfirmationController.VoiceResult.WRONG, p.controller.voice("confirm 11"))
        r.await()
        assertTrue(p.rig.nothingActed())
    }

    @Test fun aBankTapIsTouchOnlyAndTheNumberDoesNothing() = runBlocking {
        val p = PillRig("bank-accounts", Scripted("tap #1\ndone \"ok\"\n"), timeoutMs = 200)
        val r = p.run(this, "check the first account")
        val v = p.pill()
        assertNull(v.voiceNumber)
        assertTrue(v.touchOnly)
        p.now += 10_000
        assertEquals(ConfirmationController.VoiceResult.NONE, p.controller.voice("confirm 47"))
        r.await()
        assertTrue(p.rig.nothingActed())
    }

    @Test fun aBankTapRunsOnARealTouch() = runBlocking {
        val p = PillRig("bank-accounts", Scripted("tap #1\ndone \"ok\"\n"))
        val r = p.run(this, "check the first account")
        p.pill()
        assertTrue(p.allow())
        r.await()
        assertEquals(1, p.rig.nodeActions().size)
    }

    @Test fun ifTheScreenChangesWhileThePillIsUpAllowRunsNothing() = runBlocking {
        val p = sendRig()
        val r = p.run(this, "send it")
        p.pill()
        p.rig.eyes.show("shop-home")
        p.allow()
        val res = r.await()
        assertFalse(res.ok)
        assertTrue(p.rig.nothingActed())
    }

    @Test fun aHandsFreeSessionSendsWithoutAPillAnnouncesItAndLogsIt() = runBlocking {
        val hf = HandsFreeSession().also { it.start(30, true) }
        val p = sendRig(handsFree = hf)
        val r = p.run(this, "send it")
        val res = r.await()
        assertTrue(res.summary, res.ok)
        assertTrue(p.sink.shown.isEmpty())
        assertEquals(1, p.announced.size)
        assertEquals(1, p.rig.nodeActions().size)
        assertTrue(p.audit.list().any { it.kind == "hands-free" })
    }

    @Test fun aHandsFreeSessionStillShowsThePillInASensitiveApp() = runBlocking {
        val hf = HandsFreeSession().also { it.start(30, true) }
        val p = PillRig("bank-accounts", Scripted("tap #1\ndone \"ok\"\n"), handsFree = hf, timeoutMs = 200)
        val r = p.run(this, "check the first account")
        r.await()
        assertEquals(1, p.sink.shown.size)
        assertTrue(p.announced.isEmpty())
        assertTrue(p.rig.nothingActed())
    }

    @Test fun aHandsFreeSessionThatEndedAsksAgain() = runBlocking {
        var now = 0L
        val hf = HandsFreeSession { now }.also { it.start(15, true) }
        now = 16 * 60_000L
        val p = sendRig(handsFree = hf, timeoutMs = 200)
        p.run(this, "send it").await()
        assertEquals(1, p.sink.shown.size)
        assertTrue(p.rig.nothingActed())
    }

    @Test fun anInstantCommandNeverNeedsThePillAndNeverReachesTheModel() = runBlocking {
        val model = Scripted("done \"model\"\n")
        val p = PillRig("messenger-chat", model)
        p.run(this, "go back").await()
        assertTrue(model.calls.isEmpty())
        assertTrue(p.sink.shown.isEmpty())
        assertEquals(listOf<Acted>(Acted.Global(dev.updraft.core.act.GlobalAction.BACK)), p.rig.log.all)
    }

    // ---------- Updraft's own windows ----------

    @Test fun noGestureMayLandInsideThePillOrAnyOtherWindowOfUpdraftThatIsNotTheInkLayer() {
        val own = p().rig.world.registry.ownPackage
        val app = dev.updraft.core.act.ActScreens(dev.updraft.core.act.ActionLog()).window(1, "com.example.chat", null, layer = 1)
        val pill = dev.updraft.core.act.ActScreens(dev.updraft.core.act.ActionLog()).window(5, own, null, layer = 9, type = WindowType.ACCESSIBILITY_OVERLAY, bounds = Rect(0, 1500, 1080, 2400))
        val display = Rect(0, 0, 1080, 2400)
        val w = p().rig.world
        assertEquals(dev.updraft.core.act.Landing.Refused("protected"), dev.updraft.core.act.HitTest.check(listOf(500 to 2000), listOf<UiWindow>(app, pill), 1, display, w, ignored = setOf(7)))
        // Even when a pill is given the id of the ink layer, an application-type window of Updraft is not looked through.
        assertEquals(dev.updraft.core.act.Landing.Ok, dev.updraft.core.act.HitTest.check(listOf(500 to 300), listOf<UiWindow>(app, pill), 1, display, w, ignored = setOf(5)))
    }

    private fun p() = PillRig("messenger-chat")
}
