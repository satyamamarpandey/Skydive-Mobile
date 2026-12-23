package dev.updraft.core.act

import dev.updraft.core.driver.ExecOpts
import dev.updraft.core.driver.GatedAction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** ACCOUNTS-SPEC AC8: while the account's latch is held, the Actor and the hands refuse every command, whatever token it carries. */
class ActionHoldTest {
    private class Flag : ActionHold { @Volatile var on = false; override fun held() = on }

    private fun held(r: ActRig, flag: Flag) = DeviceSurface(r.reader, r.eyes.windows, { r.world }, r.eyes.state, r.rec.actuators, { r.askLevel }, true, clock = { r.clock.now }, actionHold = flag)

    @Test fun noCommandIsDispatchedWhileTheHoldIsHeldAndTheNextOneRunsAfterIt() = runBlocking {
        val r = ActRig("messenger-chat")
        val flag = Flag()
        val s = held(r, flag)
        val c = r.cmd("tap #5")
        val tok = r.token(c, s.resolve(c))
        flag.on = true
        try { s.execute(c, tok, ExecOpts()); fail("must refuse") } catch (e: IllegalStateException) { assertEquals(Actor.HELD, e.message) }
        assertTrue("nothing reached the OS", r.nothingActed())
        assertEquals("the refusal is the first check: the Actor is not left busy", ActorState.IDLE, s.actor.state)
        flag.on = false
        assertTrue(s.execute(c, r.token(c, s.resolve(c)), ExecOpts()).ok)
        assertFalse(r.nothingActed())
    }

    @Test fun theHandsRefuseToo() = runBlocking {
        val r = ActRig("messenger-chat")
        val flag = Flag()
        val s = held(r, flag)
        val c = r.cmd("tap #5")
        val t = s.resolve(c)
        flag.on = true
        try { s.hands.perform(GatedAction(c, r.token(c, t))); fail("must refuse") } catch (_: IllegalStateException) { }
        assertTrue(r.nothingActed())
    }

    @Test fun aBuildWithoutAccountsHoldsNothing() {
        assertFalse(ActionHold.NONE.held())
    }

    @Test fun theLatchIsAnActionHold() {
        val latch = dev.updraft.core.account.AuthLatch()
        val hold: ActionHold = latch
        assertFalse(hold.held())
        val h = latch.acquire("screen")
        assertTrue(hold.held())
        h.release()
        assertFalse(hold.held())
    }
}
