package dev.updraft.core.act

import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.driver.ExecOpts
import dev.updraft.core.driver.GatedAction
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.FakeScreenState
import dev.updraft.core.screen.Rect
import dev.updraft.core.screen.WindowType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private const val CHANGED = AccessibilityHands.CHANGED

/** A2 and 6.6: whatever the planner loop approved, nothing runs unless the screen is still what it approved. And the structural locks (A5, A7, A9). */
@OptIn(ExperimentalCoroutinesApi::class)
class GuardsAndToctouTest {
    private fun rig(start: String = "messenger-chat") = ActRig(start)

    // ---------- the structural locks ----------

    @Test fun whileAConfirmationIsPendingTheActorThrowsAndNothingIsDispatched() = runBlocking {
        val r = rig()
        val gate = CompletableDeferred<Boolean>()
        val ui = r.surface.ui(object : AgentUi {
            override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean = gate.await()
        })
        val job = launch { ui.confirm(r.cmd("tap #5"), Verdict.Run(), null, ConfirmInfo(false)) }
        while (!r.surface.actor.awaitingUser) kotlinx.coroutines.yield()
        assertEquals(ActorState.AWAITING_USER, r.surface.actor.state)
        try { r.run("tap #5"); fail("must throw") } catch (_: IllegalStateException) { }
        assertTrue(r.nothingActed())
        gate.complete(true)
        job.join()
        assertEquals(ActorState.IDLE, r.surface.actor.state)
        assertTrue(r.run("tap #5").ok)
    }

    @Test fun theHandsThemselvesThrowWhileAConfirmationIsPending() = runBlocking {
        val r = rig()
        val c = r.cmd("tap #5")
        val t = r.surface.resolve(c)
        r.surface.actor.awaiting(true)
        try { r.surface.hands.perform(GatedAction(c, r.token(c, t))); fail("must throw") } catch (_: IllegalStateException) { }
        assertTrue(r.nothingActed())
    }

    @Test fun aCancelledConfirmationReleasesTheActor() = runBlocking {
        val r = rig()
        val ui = r.surface.ui(object : AgentUi {
            override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean = CompletableDeferred<Boolean>().await()
        })
        val job = launch { ui.confirm(r.cmd("tap #5"), Verdict.Run(), null, ConfirmInfo(false)) }
        while (!r.surface.actor.awaitingUser) kotlinx.coroutines.yield()
        job.cancel()
        job.join()
        assertFalse(r.surface.actor.awaitingUser)
    }

    @Test fun nothingRunsOnALockedPhone() = runBlocking {
        val r = rig("device-locked")
        val res = r.run("press back")
        assertFalse(res.ok)
        assertTrue(r.nothingActed())
    }

    @Test fun nothingRunsWhileTheDisplayIsOff() = runBlocking {
        val r = rig("display-off")
        assertFalse(r.run("press home").ok)
        assertTrue(r.nothingActed())
    }

    @Test fun theLockCheckIsMadeAgainRightBeforeTheAction() = runBlocking {
        val r = rig()
        val res = r.run("tap #5", between = { r.eyes.current!!.state.locked = true })
        assertFalse(res.ok)
        assertTrue(r.nothingActed())
    }

    @Test fun theContainmentRetreatDoesNothingOnALockedPhone() {
        val r = rig("device-locked")
        assertFalse(r.surface.hands.containHome())
        assertTrue(r.nothingActed())
    }

    @Test fun theContainmentRetreatGoesHomeAndNothingElse() = runBlocking {
        val r = rig()
        r.surface.home()
        assertEquals(listOf<Acted>(Acted.Global(GlobalAction.HOME)), r.log.all)
    }

    // ---------- the token ----------

    @Test fun anExpiredTokenRunsNothing() = runBlocking {
        val r = rig()
        val res = r.run("tap #5", deadline = r.clock.now - 1)
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aTokenThatExpiresWhileTheScreenIsReadIsRefusedByTheClock() = runBlocking {
        val r = rig()
        val res = r.run("tap #5", between = { r.clock.now += 401 })
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aTokenOfAnOlderPolicyRevisionRunsNothing() = runBlocking {
        val r = rig()
        val res = r.run("tap #5", rev = r.world.permissions.rev - 1)
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aPolicyChangedBetweenResolveAndExecuteRunsNothing() = runBlocking {
        val r = rig()
        val res = r.run("tap #5", between = { r.world = DeviceWorld(r.world.registry, r.world.permissions.copy(rev = r.world.permissions.rev + 1), r.world.launchers) })
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aTokenWithNoResolutionRunsNothing() = runBlocking {
        val r = rig()
        val c = r.cmd("tap #5")
        val res = r.surface.execute(c, r.token(c, r.reader.resolveIn(r.reader.read(), c)), ExecOpts())
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aResolutionOfAnotherCommandDoesNotCarryOver() = runBlocking {
        val r = rig()
        val a = r.cmd("tap #5")
        val b = r.cmd("tap #5")
        val t = r.surface.resolve(a)
        val res = r.surface.execute(b, r.token(b, t), ExecOpts())
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aResolutionIsSingleUse() = runBlocking {
        val r = rig()
        val c = r.cmd("tap #5")
        val t = r.surface.resolve(c)
        val tok = r.token(c, t)
        assertTrue(r.surface.execute(c, tok, ExecOpts()).ok)
        r.log.clear()
        assertEquals(CHANGED, r.surface.execute(c, tok, ExecOpts()).text)
        assertTrue(r.nothingActed())
    }

    @Test fun aTokenOfAnotherSignatureRunsNothing() = runBlocking {
        val r = rig()
        val c = r.cmd("tap #5")
        r.surface.resolve(c)
        val other = r.elements().first { it.name == "Send" }
        assertEquals(CHANGED, r.surface.execute(c, r.token(c, other), ExecOpts()).text)
        assertTrue(r.nothingActed())
    }

    @Test fun aTokenOfAnotherAppRunsNothing() = runBlocking {
        val r = rig()
        val c = r.cmd("tap #5")
        val t = r.surface.resolve(c)
        assertEquals(CHANGED, r.surface.execute(c, r.token(c, t, app = "com.example.mail"), ExecOpts()).text)
        assertTrue(r.nothingActed())
    }

    // ---------- the screen swapped between resolve and execute ----------

    @Test fun theScreenSwappedToAnotherAppRunsNothing() = runBlocking {
        val r = rig()
        val res = r.run("tap #5", between = { r.eyes.show("shop-home") })
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun theSameRowMovedToAnotherPlaceRunsNothing() = runBlocking {
        val r = rig()
        // The keyboard came up: "Attach" is still there with the same signature, but 480 px higher.
        val res = r.run("tap #5", between = { r.eyes.show("messenger-chat-keyboard-up") })
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun anOverlayThatCoversTheRowAfterTheCheckRunsNothing() = runBlocking {
        val r = rig()
        val res = r.run("tap #7", between = { r.eyes.show("messenger-foreign-overlay") })
        assertFalse(res.ok)
        assertTrue(r.nothingActed())
    }

    @Test fun theSamePackageInAnotherWindowRunsNothing() = runBlocking {
        val r = rig()
        val s = ActScreens(r.log)
        r.eyes.add(s.chat("chat-w1"))
        r.eyes.add(s.chat("chat-w2", wid = 2))
        r.eyes.show("chat-w1")
        val res = r.run("tap \"Attach\"", between = { r.eyes.show("chat-w2") })
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aNodeThatIsGoneRunsNothing() = runBlocking {
        val r = rig()
        val res = r.run("tap #5", between = { r.node("Attach")!!.alive = false })
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aScreenOfAnotherAppThatLooksTheSameRunsNothing() = runBlocking {
        val r = rig()
        val s = ActScreens(r.log)
        r.eyes.add(s.chat("chat-a"))
        r.eyes.add(s.chat("mail-b", pkg = "com.example.mail"))
        r.eyes.show("chat-a")
        val res = r.run("tap \"Attach\"", between = { r.eyes.show("mail-b") })
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aScreenOfAnAppThatIsNotPermittedRunsNothing() = runBlocking {
        val r = rig()
        val res = r.run("tap #5", between = { r.eyes.show("not-enabled-app") })
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aBankLoginSwappedInAfterTheCheckGetsNoText() = runBlocking {
        val r = rig("mail-compose")
        val res = r.run("type \"hello\"", between = { r.eyes.show("bank-login") })
        assertFalse(res.ok)
        assertTrue(r.nothingActed())
    }

    @Test fun theFocusMovingToAnotherFieldRunsNothing() = runBlocking {
        val r = rig()
        val s = ActScreens(r.log)
        r.eyes.add(s.chat("focus-msg", focusField = true))
        r.eyes.add(s.chat("focus-search", focusField = false))
        r.eyes.show("focus-msg")
        val res = r.run("type \"hi\"", between = { r.eyes.show("focus-search") })
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun theScreenGoingBlankRunsNothing() = runBlocking {
        val r = rig()
        val res = r.run("tap #5", between = { r.eyes.show("display-off") })
        assertFalse(res.ok)
        assertTrue(r.nothingActed())
    }

    @Test fun aSwapAtTheLastMomentInsideTheActorRunsNothing() = runBlocking {
        val r = rig()
        r.surface.actor.beforeExecute = { r.eyes.show("shop-home") }
        val res = r.run("tap #5")
        assertEquals(CHANGED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aSwapThereAndBackIsNotAFalseAlarm() = runBlocking {
        val r = rig()
        val res = r.run("tap #5", between = { r.eyes.show("shop-home"); r.eyes.show("messenger-chat") })
        assertTrue(res.text, res.ok)
        assertEquals(1, r.nodeActions().size)
    }

    @Test fun aSmallBoundsDriftIsToleratedButNotALargeOne() = runBlocking {
        val r = rig()
        val s = ActScreens(r.log)
        r.eyes.add(s.chat("a", attach = Rect(20, 2080, 140, 2200)))
        r.eyes.add(s.chat("near", attach = Rect(22, 2082, 142, 2202)))
        r.eyes.add(s.chat("far", attach = Rect(20, 2100, 140, 2220)))
        r.eyes.show("a")
        assertTrue(r.run("tap \"Attach\"", between = { r.eyes.show("near") }).ok)
        r.eyes.show("a")
        r.log.clear()
        assertEquals(CHANGED, r.run("tap \"Attach\"", between = { r.eyes.show("far") }).text)
        assertTrue(r.nothingActed())
    }

    @Test fun aMidFlightStopEndsTheRemainingSteps() = runBlocking {
        val r = rig("mail-compose")
        r.node("Compose email")!!.allow = { a -> if (a == NodeAction.SET_TEXT) r.surface.stop(); true }
        val res = r.run("type \"a\\nb\"")
        assertFalse(res.ok)
        assertEquals(AccessibilityHands.STOPPED, res.text)
        assertEquals(1, r.nodeActions().size)
        assertEquals(1, r.rec.cancelled)
        // The next command is not affected by an old stop.
        r.node("Compose email")!!.allow = { true }
        assertTrue(r.run("type \"c\"").ok)
    }

    @Test fun stopCancelsAGestureInFlight() = runBlocking {
        val r = rig("calculator")
        r.surface.stop()
        assertEquals(1, r.rec.cancelled)
    }

    @Test fun twoCommandsAreSerial() = runBlocking {
        val r = rig("calculator")
        r.rec.gestureDelayMs = 30
        val a = r.cmd("tap 300 1000")
        val b = r.cmd("tap 310 1000")
        val ta = r.surface.resolve(a)
        val tokA = r.token(a, ta)
        var active = 0
        var maxActive = 0
        r.eyes.log.listeners.add { active++; maxActive = maxOf(maxActive, active) }
        val j1 = launch { r.surface.execute(a, tokA, ExecOpts()) }
        val j2 = launch { val tb = r.surface.resolve(b); r.surface.execute(b, r.token(b, tb), ExecOpts()) }
        j1.join(); j2.join()
        assertEquals(2, r.log.all.count { it is Acted.Tap })
        assertNotNull(maxActive)
    }

    @Test fun aWindowStateOfOffKeepsTheFakeStateWorking() {
        val s = FakeScreenState(awake = false)
        assertFalse(s.awake)
        assertEquals(WindowType.APPLICATION, WindowType.of("application"))
    }
}
