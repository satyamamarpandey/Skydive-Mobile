package dev.updraft.core.act

import dev.updraft.core.driver.ExecOpts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A7 (docs/NATIVE-APPS-SPEC.md 7.2): nothing acts while the device is locked or the display is off, at the last seam before the OS. */
class LockedPhoneTest {
    @Test fun aTapOnALockedPhoneReachesNothing() = runBlocking {
        val r = ActRig("messenger-chat")
        val c = r.cmd("tap #5")
        val t = r.surface.resolve(c)
        val tok = r.token(c, t)
        r.eyes.screen("messenger-chat").state.locked = true
        val res = r.surface.execute(c, tok, ExecOpts())
        assertFalse(res.ok)
        assertTrue(r.nothingActed())
    }

    @Test fun aTapWhileTheDisplayIsOffReachesNothing() = runBlocking {
        val r = ActRig("messenger-chat")
        val c = r.cmd("tap #5")
        val t = r.surface.resolve(c)
        val tok = r.token(c, t)
        r.eyes.screen("messenger-chat").state.awake = false
        assertFalse(r.surface.execute(c, tok, ExecOpts()).ok)
        assertTrue(r.nothingActed())
    }

    @Test fun typingAndKeysOnALockedPhoneReachNothing() = runBlocking {
        val r = ActRig("messenger-chat")
        val c = r.cmd("type \"hello\"")
        val t = r.surface.resolve(c)
        val tok = r.token(c, t)
        r.eyes.screen("messenger-chat").state.locked = true
        assertFalse(r.surface.execute(c, tok, ExecOpts()).ok)
        assertTrue(r.nothingActed())
    }

    @Test fun aLockedPhoneReadsAsEmptyAndTheTableSaysWhy() {
        val r = ActRig("messenger-chat")
        r.eyes.screen("messenger-chat").state.locked = true
        val snap = r.reader.read()
        assertTrue(snap.screen.elements.isEmpty())
        assertEquals(dev.updraft.core.screen.Unread.ASLEEP, snap.unread)
    }

    @Test fun anAwakeUnlockedPhoneStillActsSoTheTestsAboveProveSomething() = runBlocking {
        val r = ActRig("messenger-chat")
        assertTrue(r.run("tap #5").ok)
    }
}
