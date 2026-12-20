package dev.updraft.core.review

import dev.updraft.core.confirm.ConfirmationController
import dev.updraft.core.confirm.HandsFreeEnd
import dev.updraft.core.confirm.HandsFreeSession
import dev.updraft.core.confirm.PillFx
import dev.updraft.core.confirm.TouchAction
import dev.updraft.core.confirm.TouchSample
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Security review of A9 to A15, the confirmation and the hands-free session (shared/spec/driver.md section 16 rules 8 and 9). */
class ReviewA15ConfirmTest {
    @Test fun aPressThatBeganBeforeTheArmDelayIsNotAnAllow() = runTest {
        var now = 0L
        val sink = dev.updraft.core.confirm.RecordingSink()
        val c = ConfirmationController(sink, awaiting = { true }, clock = { now })
        val answer = async(start = CoroutineStart.UNDISPATCHED) { c.ask(PillFx.cmd("tap #1", PillFx.sendButton), PillFx.confirm("label:send", cap = "send"), PillFx.sendButton, PillFx.info) }
        // The finger was already coming down where the pill appeared: down at 650 ms, lifted well after the 700 ms.
        now = 650
        assertFalse(c.allowTouch(TouchSample(TouchAction.DOWN, 650)))
        now = 900
        assertFalse("a press that began before the pill was armed allowed", c.allowTouch(TouchSample(TouchAction.UP, 900)))
        assertTrue(c.view != null)
        // A whole press after the delay is the person's answer.
        now = 1_000
        c.allowTouch(TouchSample(TouchAction.DOWN, 1_000))
        now = 1_200
        assertTrue(c.allowTouch(TouchSample(TouchAction.UP, 1_200)))
        assertTrue(answer.await())
    }

    @Test fun theNumberOnThePillComesFromASecureSource() {
        val src = File("src/main/kotlin/dev/updraft/core/confirm/ConfirmationController.kt").readText()
        assertFalse(src.contains("ThreadLocalRandom") || src.contains("kotlin.random") || src.contains("java.util.Random"))
        assertTrue(src.contains("java.security.SecureRandom()"))
    }

    @Test fun aHandsFreeAnnouncementSpeaksNoScreenTextWhenTheAppMayNotBeRead() {
        val what = "Tap button \"Send 500 to Mallory\""
        assertEquals(what, dev.updraft.core.confirm.Announcer.spoken(what, readAllowed = true))
        assertEquals("Tap", dev.updraft.core.confirm.Announcer.spoken(what, readAllowed = false))
        val host = File("../app/src/main/kotlin/dev/updraft/android/service/ServiceHost.kt").readText()
        assertTrue(host.contains("Announcer.spoken(text, readAllowed())"))
    }

    // ----- the hands-free session and a phone that slept -----

    private var now = 1_000L
    private val min = 60_000L

    @Test fun aPhoneThatSleptPastTheLockLimitEndsTheSessionEvenIfNoTickSawIt() {
        val s = HandsFreeSession { now }
        s.start(480, true)
        now += 30_000; s.tick(locked = false)
        // The screen goes off and the process stops running timers: the next tick comes two hours later, after someone unlocked the phone.
        now += 120 * min
        s.tick(locked = false)
        assertFalse("a session survived two hours of a sleeping phone", s.active)
        assertEquals(HandsFreeEnd.LOCKED, s.endedBy)
    }

    @Test fun aLockThatWasSeenBeforeTheSilenceCountsWhenTheTicksComeBack() {
        val s = HandsFreeSession { now }
        s.start(480, true)
        now += 30_000; s.tick(locked = true)
        now += 4 * min; s.tick(locked = true)
        now += 2 * min; s.tick(locked = false) // unlocked again, but it sat locked for six minutes
        assertFalse(s.active)
    }

    @Test fun ordinaryTicksAndShortLocksKeepIt() {
        val s = HandsFreeSession { now }
        s.start(60, true)
        repeat(20) { now += 30_000; s.tick(locked = false) }
        now += 30_000; s.tick(locked = true)
        now += 4 * min; s.tick(locked = true)
        now += 30_000; s.tick(locked = false)
        assertTrue(s.active)
    }
}
