package dev.updraft.android.service

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.UpdraftAccessibilityService
import dev.updraft.android.UpdraftApplication
import dev.updraft.core.agent.Utterance
import dev.updraft.core.settings.Settings
import dev.updraft.core.settings.SettingsSanitizer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The clause door of the service host (docs/REALTIME-VOICE-SPEC.md 6.3, R12): the same door as a run, with a deferred verdict and the holds of the account and of a call. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamHostTest {
    private val container get() = (ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication).container
    private fun settingsFile() = File(ApplicationProvider.getApplicationContext<UpdraftApplication>().filesDir, "settings.json")

    private fun agree() {
        settingsFile().writeText(SettingsSanitizer.encode(Settings().copy(disclosureVersion = dev.updraft.android.model.DISCLOSURE_VERSION), null)!!)
    }

    private fun connected(): org.robolectric.android.controller.ServiceController<UpdraftAccessibilityService> {
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        return c
    }

    private fun awaitWorld() {
        val until = System.nanoTime() + 5_000_000_000L
        while (container.worldFeed.world == null && System.nanoTime() < until) Thread.sleep(5)
        assertNotNull(container.worldFeed.world)
    }

    private class Ended { val got = CopyOnWriteArrayList<Pair<Boolean, Boolean>>(); fun cb(d: Boolean, ok: Boolean) { got.add(d to ok) } }

    private fun await(what: () -> Boolean) {
        val until = System.nanoTime() + 8_000_000_000L
        while (!what() && System.nanoTime() < until) Thread.sleep(5)
    }

    @Test fun withoutAWorldTheServiceHoldsAndNothingStarts() {
        settingsFile().delete()
        val c = connected()
        val host = container.host!!
        assertEquals("service", host.holdReason())
        val ended = Ended()
        assertFalse(host.startClause(Utterance.spoken("go back"), true, ended::cb))
        assertTrue(ended.got.isEmpty())
        c.destroy()
    }

    @Test fun anAttachedHoldStopsEveryClauseUntilItLetsGo() {
        agree()
        val c = connected()
        awaitWorld()
        val host = container.host as ServiceHost
        assertNull(host.holdReason())
        var latch: String? = "latch" // the account's ActionHold attaches here (ACCOUNTS-SPEC section 5)
        host.holds.add { latch }
        assertEquals("latch", host.holdReason())
        val ended = Ended()
        assertFalse("a clause while the account hold is held", host.startClause(Utterance.spoken("go back"), true, ended::cb))
        assertFalse("also at the final", host.startClause(Utterance.spoken("go back"), false, ended::cb))
        assertTrue(ended.got.isEmpty())
        assertFalse(host.running())
        latch = null
        assertNull(host.holdReason())
        c.destroy()
    }

    @Test fun aHoldThatFailsHolds() {
        agree()
        val c = connected()
        awaitWorld()
        val host = container.host as ServiceHost
        host.holds.add { throw IllegalStateException("broken") }
        assertEquals("service", host.holdReason())
        c.destroy()
    }

    @Test fun aStreamedClauseWhoseVerdictIsNotRunEndsDeferredWithNothingRecorded() {
        agree()
        val c = connected()
        awaitWorld()
        val host = container.host!!
        val before = container.auditLog.list().size
        val states = CopyOnWriteArrayList<Boolean>()
        container.runEvents.add(object : RunListener { override fun running(on: Boolean) { states.add(on) } })
        val ended = Ended()
        // No window is in front in this test, so the gate cannot say run: the clause is deferred, not refused
        assertTrue(host.startClause(Utterance.spoken("go back"), true, ended::cb))
        await { ended.got.isNotEmpty() }
        assertEquals(listOf(true to false), ended.got.toList())
        assertEquals(before, container.auditLog.list().size)
        assertTrue(host.confirmations()?.view == null)
        await { !host.running() }
        assertFalse(host.running())
        c.destroy()
    }

    @Test fun aClauseAtTheFinalIsAnOrdinaryRunThatReportsItsEnd() {
        agree()
        val c = connected()
        awaitWorld()
        val host = container.host!!
        val ended = Ended()
        assertTrue(host.startClause(Utterance.spoken("go back"), false, ended::cb))
        await { ended.got.isNotEmpty() }
        assertEquals(1, ended.got.size)
        assertFalse("an ordinary run is never deferred", ended.got[0].first)
        c.destroy()
    }

    @Test fun onlyOneRunOrClauseAtATime() {
        agree()
        val c = connected()
        awaitWorld()
        val host = container.host!!
        val a = Ended()
        val b = Ended()
        assertTrue(host.startClause(Utterance.spoken("go back"), false, a::cb))
        assertFalse(host.startClause(Utterance.spoken("go home"), false, b::cb))
        assertFalse(host.start(Utterance.spoken("go home")))
        await { a.got.isNotEmpty() }
        assertTrue(b.got.isEmpty())
        c.destroy()
    }

    @Test fun theHostTakesTheVoiceLayersListeningStateForThePrefetch() {
        agree()
        val c = connected()
        val host = container.host as ServiceHost
        assertFalse(host.prefetch.active)
        host.prefetch(true)
        assertTrue(host.prefetch.active)
        host.prefetch(false)
        assertFalse(host.prefetch.active)
        c.destroy()
    }

    @Test fun theCaptionAndTheHapticAreOnlyAskedOfTheHostNeverOfTheRunSide() {
        val src = File("src/main/kotlin/dev/updraft/android/service/ServiceHost.kt").readText().lines().joinToString("\n") { it.substringBefore("//") }
        assertTrue(src.contains("overlay.showCaption(view, state, textShown, note)"))
        assertTrue(src.contains("overlay.haptic()"))
        assertFalse(src.contains("Utterance.")) // the host never makes an utterance
    }
}
