package dev.updraft.core.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthLatchTest {
    private val mono = FakeMono()
    private val latch = AuthLatch(mono)

    @Test fun heldWhileAnyHandleIsHeldAndReleasedOnce() {
        assertFalse(latch.held())
        val a = latch.acquire("a")
        val b = latch.acquire("b")
        assertEquals(listOf("a", "b"), latch.reasons())
        a.release()
        a.release()
        assertTrue(latch.held())
        b.release()
        assertFalse(latch.held())
    }

    @Test fun aGracePeriodKeepsItHeldAndThenLetsGo() {
        val h = latch.acquire("credential")
        h.release(graceMs = 2000)
        assertTrue(latch.held())
        assertFalse("a grace period is not a live holder", latch.hasLiveOther(null))
        mono.advance(1999)
        assertTrue(latch.held())
        mono.advance(1)
        assertFalse(latch.held())
    }

    @Test fun hasLiveOtherIgnoresTheCallersOwnHandle() {
        val own = latch.acquire("own")
        assertFalse(latch.hasLiveOther(own))
        val screen = latch.acquire("screen")
        assertTrue(latch.hasLiveOther(own))
        screen.release()
        assertFalse(latch.hasLiveOther(own))
    }

    @Test fun listenersHearAboutTheFirstAcquireAndTheLastRelease() {
        val seen = ArrayList<Boolean>()
        val off = latch.onChange { seen.add(it) }
        val a = latch.acquire("a")
        val b = latch.acquire("b")
        a.release(); b.release()
        assertEquals(listOf(true, false), seen)
        off()
        latch.acquire("c")
        assertEquals(2, seen.size)
    }

    @Test fun aListenerThatThrowsDoesNotBreakTheLatch() {
        latch.onChange { throw IllegalStateException("listener") }
        val h = latch.acquire("a")
        assertTrue(latch.held())
        h.release()
        assertFalse(latch.held())
    }

    @Test fun resetDropsEverything() {
        latch.acquire("a").release(5000)
        latch.acquire("b")
        latch.reset()
        assertFalse(latch.held())
    }
}
