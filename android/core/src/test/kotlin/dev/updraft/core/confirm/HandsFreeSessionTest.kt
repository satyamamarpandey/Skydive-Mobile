package dev.updraft.core.confirm

import dev.updraft.core.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 6.3: time-boxed, started only after the device credential, ended by time, a long lock, Revoke all or the person. */
class HandsFreeSessionTest {
    private var now = 1_000L
    private val s = HandsFreeSession { now }
    private val min = 60_000L

    @Test fun itNeedsTheDeviceCredential() {
        assertFalse(s.start(30, credentialPassed = false))
        assertFalse(s.active)
    }

    @Test fun itStartsForTheMinutesPicked() {
        assertTrue(s.start(30, true))
        assertTrue(s.active)
        assertEquals(30, s.minutesLeft())
    }

    @Test fun itLastsFrom15MinutesTo8Hours() {
        assertFalse(s.start(14, true))
        assertFalse(s.start(481, true))
        assertFalse(s.start(0, true))
        assertFalse(s.start(-5, true))
        assertTrue(s.start(15, true)); s.endNow()
        assertTrue(s.start(480, true))
    }

    @Test fun itEndsWhenItsTimeIsUpEvenWithoutATick() {
        s.start(15, true)
        now += 15 * min - 1
        assertTrue(s.active)
        now += 1
        assertFalse(s.active)
    }

    @Test fun aTickAfterTheTimeRecordsWhyItEnded() {
        s.start(15, true)
        now += 16 * min
        s.tick(locked = false)
        assertEquals(HandsFreeEnd.TIME_UP, s.endedBy)
    }

    @Test fun aLockLongerThanFiveMinutesEndsIt() {
        s.start(60, true)
        s.tick(locked = true)
        now += 5 * min
        s.tick(locked = true)
        assertTrue(s.active)
        now += 1
        s.tick(locked = true)
        assertFalse(s.active)
        assertEquals(HandsFreeEnd.LOCKED, s.endedBy)
    }

    @Test fun aShortLockDoesNotEndItAndAnUnlockResetsTheCount() {
        s.start(60, true)
        s.tick(locked = true)
        now += 4 * min
        s.tick(locked = false)
        now += 4 * min
        s.tick(locked = true)
        now += 4 * min
        s.tick(locked = true)
        assertTrue(s.active)
    }

    @Test fun revokeAllEndsIt() {
        s.start(60, true)
        s.revoke()
        assertFalse(s.active)
        assertEquals(HandsFreeEnd.REVOKED, s.endedBy)
    }

    @Test fun endNowEndsIt() {
        s.start(60, true)
        s.endNow()
        assertEquals(HandsFreeEnd.USER, s.endedBy)
        assertEquals(0, s.minutesLeft())
    }

    @Test fun startingAgainWhileOnRestartsTheCountWithoutAnotherStartNotice() {
        val seen = ArrayList<Boolean>()
        s.addListener { seen.add(it) }
        s.start(15, true)
        now += 5 * min
        s.start(60, true)
        assertEquals(listOf(true), seen)
        assertEquals(60, s.minutesLeft())
    }

    @Test fun startingWithoutTheCredentialWhileOnChangesNothing() {
        s.start(15, true)
        assertFalse(s.start(480, false))
        assertEquals(15, s.minutesLeft())
    }

    @Test fun listenersHearTheStartAndTheEnd() {
        val seen = ArrayList<Boolean>()
        s.addListener { seen.add(it) }
        s.start(15, true)
        s.endNow()
        s.endNow()
        assertEquals(listOf(true, false), seen)
    }

    @Test fun aListenerThatThrowsCannotBreakTheSession() {
        s.addListener { error("boom") }
        assertTrue(s.start(15, true))
        s.endNow()
        assertFalse(s.active)
    }

    @Test fun aRemovedListenerHearsNothing() {
        val seen = ArrayList<Boolean>()
        val l: (Boolean) -> Unit = { seen.add(it) }
        s.addListener(l); s.removeListener(l)
        s.start(15, true)
        assertTrue(seen.isEmpty())
    }

    @Test fun itIsNotAPartOfAnythingThatIsStored() {
        s.start(60, true)
        val json = Settings().toJson().toString()
        assertFalse(json.contains("hands", ignoreCase = true))
        assertNull(s.endedBy)
        assertFalse(HandsFreeSession { now }.active)
    }
}
