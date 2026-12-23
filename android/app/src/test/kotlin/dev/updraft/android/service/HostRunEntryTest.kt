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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A10 and A14 on the real service host: a run starts through `HostLink.start(Utterance)` and nothing else, and only with a world the person agreed to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HostRunEntryTest {
    private val container get() = (ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication).container
    private fun settingsFile() = File(ApplicationProvider.getApplicationContext<UpdraftApplication>().filesDir, "settings.json")

    private fun agree() {
        settingsFile().writeText(SettingsSanitizer.encode(Settings().copy(disclosureVersion = dev.updraft.android.model.DISCLOSURE_VERSION), null)!!)
    }

    private fun awaitWorld() {
        val until = System.nanoTime() + 5_000_000_000L
        while (container.worldFeed.world == null && System.nanoTime() < until) Thread.sleep(5)
        assertNotNull(container.worldFeed.world)
    }

    @Test fun theConnectedServiceIsTheHostLinkOfTheProcessAndIsGoneWithIt() {
        assertNull(container.host)
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        assertTrue(container.host is ServiceHost)
        c.destroy()
        assertNull(container.host)
    }

    @Test fun withoutAgreementToTheDisclosureNoRunStarts() {
        settingsFile().delete()
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        assertFalse(container.host!!.start(Utterance.typed("go back")))
        assertFalse(container.host!!.running())
        c.destroy()
    }

    @Test fun aSpokenAndATypedUtteranceBothStartARunThatReportsItsStateToTheScreens() {
        agree()
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        awaitWorld()
        val states = CopyOnWriteArrayList<Boolean>()
        container.runEvents.add(object : RunListener { override fun running(on: Boolean) { states.add(on) } })
        assertTrue(container.host!!.start(Utterance.spoken("go back")))
        val until = System.nanoTime() + 8_000_000_000L
        while (states.size < 2 && System.nanoTime() < until) Thread.sleep(5)
        assertEquals(listOf(true, false), states.toList())
        assertTrue(container.host!!.start(Utterance.typed("go back")))
        val until2 = System.nanoTime() + 8_000_000_000L
        while (states.size < 4 && System.nanoTime() < until2) Thread.sleep(5)
        assertEquals(listOf(true, false, true, false), states.toList())
        c.destroy()
    }

    /** The outcome is said after the run has been released: an answer to it, given at once, starts the next run instead of being dropped. */
    @Test fun aCommandGivenAsSoonAsTheOutcomeIsSaidIsNotDropped() {
        agree()
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        awaitWorld()
        val accepted = CopyOnWriteArrayList<Boolean>()
        container.runEvents.add(object : RunListener {
            override fun answer(text: String) { if (accepted.isEmpty()) accepted.add(container.host!!.start(Utterance.typed("go back"))) }
        })
        assertTrue(container.host!!.start(Utterance.typed("please do a somersault")))
        val until = System.nanoTime() + 8_000_000_000L
        while (accepted.isEmpty() && System.nanoTime() < until) Thread.sleep(5)
        assertEquals(listOf(true), accepted.toList())
        c.destroy()
    }

    @Test fun theAgentsMatcherIsSharedWithTheEarlyCommandsOnceARunHasBeenBuilt() {
        agree()
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        awaitWorld()
        val host = container.host!!
        assertNull(host.instant())
        host.start(Utterance.typed("go back"))
        val until = System.nanoTime() + 8_000_000_000L
        while (host.running() && System.nanoTime() < until) Thread.sleep(5)
        val m = host.instant()
        assertNotNull(m)
        assertSame(m, host.instant())
        c.destroy()
    }

    @Test fun readIsNotAllowedWithNothingInFront() {
        agree()
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        awaitWorld()
        assertFalse(container.host!!.readAllowed())
        c.destroy()
    }

    @Test fun theConfirmationControllerIsNullBeforeARunBuiltOne() {
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        assertNull(container.host!!.confirmations())
        c.destroy()
    }

    @Test fun stoppingTheHostWithoutARunIsHarmless() {
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        container.host!!.stopRun()
        assertFalse(container.host!!.running())
        c.destroy()
    }

    @Test fun theServiceDestroyCloseTheMicrophoneSide() {
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        c.destroy()
        assertFalse(container.voice.controller.listening)
    }
}
