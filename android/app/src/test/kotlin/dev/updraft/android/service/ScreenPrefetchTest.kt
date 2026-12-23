package dev.updraft.android.service

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screen prefetch of the voice layer (docs/REALTIME-VOICE-SPEC.md 9.2, phase A-S3b): when it builds, when it drops, and what it can never do. */
class ScreenPrefetchTest {
    private class Ports : PrefetchPorts {
        var awake = true
        var held = false
        var permitted = true
        var next = Built.OK
        var builds = 0
        var drops = 0
        val at = ArrayList<Long>()
        var clock: () -> Long = { 0L }
        override fun awake() = awake
        override fun held() = held
        override fun frontPermitted() = permitted
        override fun build(): Built { builds++; at.add(clock()); return next }
        override fun drop() { drops++ }
    }

    private class Rig {
        val ports = Ports()
        var now = 0L
        init { ports.clock = { now } }
        private class Job(val at: Long, val block: () -> Unit) { var live = true }
        private val jobs = ArrayList<Job>()
        val prefetch = ScreenPrefetch(ports, { now }, { delay, block -> val j = Job(now + delay, block); jobs.add(j); { j.live = false } })

        /** Moves the clock and runs what came due, in order. */
        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val j = jobs.filter { it.live && it.at <= end }.minByOrNull { it.at } ?: break
                now = maxOf(now, j.at)
                j.live = false
                j.block()
            }
            now = end
        }
    }

    @Test fun nothingIsBuiltWhileListeningIsOff() {
        val r = Rig()
        r.prefetch.onScreenEvent()
        r.advance(1000)
        assertEquals(0, r.ports.builds)
    }

    @Test fun listeningBuildsAheadOnceAfterTheDebounce() {
        val r = Rig()
        r.prefetch.setActive(true)
        r.advance(99)
        assertEquals(0, r.ports.builds)
        r.advance(2)
        assertEquals(1, r.ports.builds)
        assertTrue(r.prefetch.held)
    }

    @Test fun aBurstOfEventsIsOneBuild() {
        val r = Rig()
        r.prefetch.setActive(true)
        r.advance(150)
        val before = r.ports.builds
        repeat(10) { r.prefetch.onScreenEvent(); r.advance(30) }
        r.advance(200)
        assertEquals(before + 1, r.ports.builds)
    }

    @Test fun atMostFiveBuildsInAnySecond() {
        val r = Rig()
        r.prefetch.setActive(true)
        for (i in 0 until 200) { r.prefetch.onScreenEvent(); r.advance(110) }
        val times = r.ports.at
        for (t in times) assertTrue("more than 5 in the second ending at $t", times.count { it > t - 1000 && it <= t } <= ScreenPrefetch.MAX_PER_SECOND)
        assertTrue("only ${times.size} builds", times.size > 20)
    }

    @Test fun theBuildIsDroppedOnLockOrSleepAndNothingNewIsBuiltWhileItLasts() {
        val r = Rig()
        r.prefetch.setActive(true); r.advance(200)
        assertTrue(r.prefetch.held)
        r.ports.awake = false
        r.prefetch.onScreenEvent(); r.advance(200)
        assertFalse(r.prefetch.held)
        assertEquals(1, r.ports.builds)
        assertTrue(r.ports.drops >= 1)
    }

    @Test fun anAppThatIsNotPermittedIsNeverBuiltAndWhatWasBuiltGoes() {
        val r = Rig()
        r.prefetch.setActive(true); r.advance(200)
        r.ports.permitted = false
        r.prefetch.onScreenEvent(); r.advance(200)
        assertFalse(r.prefetch.held)
        assertEquals(1, r.ports.builds) // no second read of a screen that may not be read
    }

    @Test fun aCredentialScreenOrAnUnreadScreenIsDroppedAtOnce() {
        for (b in listOf(Built.CREDENTIAL, Built.UNREAD)) {
            val r = Rig()
            r.ports.next = b
            r.prefetch.setActive(true); r.advance(200)
            assertEquals(1, r.ports.builds)
            assertFalse(b.name, r.prefetch.held)
            assertTrue(b.name, r.ports.drops >= 1)
        }
    }

    @Test fun whileARunOrAConfirmationOrAHoldIsOnNothingIsBuilt() {
        val r = Rig()
        r.ports.held = true
        r.prefetch.setActive(true); r.advance(500)
        r.prefetch.onScreenEvent(); r.advance(500)
        assertEquals(0, r.ports.builds)
        assertFalse(r.prefetch.held)
    }

    @Test fun stoppingListeningDropsEverythingAndCancelsWhatWasWaiting() {
        val r = Rig()
        r.prefetch.setActive(true)
        r.advance(50)
        r.prefetch.setActive(false)
        r.advance(1000)
        assertEquals(0, r.ports.builds)
        assertFalse(r.prefetch.held)
        assertTrue(r.ports.drops >= 1)
    }

    @Test fun theBuildIsNotDoneUnderTheLockSoAScreenEventNeverWaitsForTheWalk() {
        val r = Rig()
        val queued = ArrayList<() -> Unit>()
        var reentered = false
        lateinit var p: ScreenPrefetch
        val ports = object : PrefetchPorts by r.ports {
            override fun build(): Built { p.onScreenEvent(); reentered = true; return Built.OK } // from inside the walk: must not deadlock or throw
        }
        p = ScreenPrefetch(ports, { r.now }, { _, block -> queued.add(block); {} })
        p.setActive(true)
        queued.removeFirst()()
        assertTrue(reentered)
        assertTrue("the event inside the walk scheduled the next build", queued.isNotEmpty())
        assertTrue(p.held)
    }

    @Test fun itHasNoWayToAskForAFrame() {
        val src = File("src/main/kotlin/dev/updraft/android/service/ScreenPrefetch.kt").readText().lines().joinToString("\n") { it.substringBefore("//") }.let { Regex("/\\*[\\s\\S]*?\\*/").replace(it, "") }
        for (w in listOf("image(", "ImageReason", "Frame", "takeScreenshot", "Bitmap", "MediaProjection", "ScreenshotSource", "userShot")) assertFalse(w, src.contains(w))
        for (w in listOf("File", "SharedPreferences", "okhttp", "java.net", "Log.", "println")) assertFalse(w, src.contains(w)) // in memory only, nothing logged
        assertTrue(src.contains("reader.read()") && src.contains("reader.invalidate()"))
    }

    @Test fun theServiceHostWiresItToEventsAndToTheLock() {
        val host = File("src/main/kotlin/dev/updraft/android/service/ServiceHost.kt").readText()
        assertTrue(host.contains("c.onAdmitted = { prefetch.onScreenEvent() }"))
        assertTrue(host.contains("prefetch.drop()"))
        assertTrue(host.contains("ReaderPrefetchPorts(reader"))
    }
}
