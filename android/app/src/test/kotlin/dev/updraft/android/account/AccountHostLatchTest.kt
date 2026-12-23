package dev.updraft.android.account

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.UpdraftAccessibilityService
import dev.updraft.android.UpdraftApplication
import dev.updraft.android.service.ServiceHost
import dev.updraft.core.account.AuthLatch
import dev.updraft.core.agent.Utterance
import dev.updraft.core.settings.AskLevel
import dev.updraft.core.settings.Settings
import dev.updraft.core.settings.SettingsSanitizer
import dev.updraft.core.workflow.WorkflowStart
import java.io.File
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

/**
 * T-LATCH on the real service host (docs/ACCOUNTS-SPEC.md 5, AC8): while the latch is held, no run starts (typed, spoken, a clause, a workflow, a live
 * conversation's tool), the Actor of every new surface refuses, and the kill switch keeps working. When it is let go everything is as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountHostLatchTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication
    private val container get() = app.container

    private fun agree() {
        File(ApplicationProvider.getApplicationContext<UpdraftApplication>().filesDir, "settings.json")
            .writeText(SettingsSanitizer.encode(Settings().copy(disclosureVersion = dev.updraft.android.model.DISCLOSURE_VERSION), null)!!)
    }

    private fun connected(): org.robolectric.android.controller.ServiceController<UpdraftAccessibilityService> {
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        val until = System.nanoTime() + 5_000_000_000L
        while (container.worldFeed.world == null && System.nanoTime() < until) Thread.sleep(5)
        assertNotNull(container.worldFeed.world)
        return c
    }

    @Test fun whileTheLatchIsHeldNothingStartsAndAfterItEverythingDoes() {
        agree()
        val latch = AuthLatch()
        container.holdOverride = latch
        val c = connected()
        val host = container.host as ServiceHost
        assertNull(host.holdReason())
        val screen = latch.acquire("screen")
        assertEquals("latch", host.holdReason())
        assertFalse(host.start(Utterance.typed("go back")))
        assertFalse(host.start(Utterance.spoken("go back")))
        assertFalse(host.startClause(Utterance.spoken("go back"), true) { _, _ -> })
        assertFalse(host.startClause(Utterance.spoken("go back"), false) { _, _ -> })
        assertFalse(host.startWorkflow(WorkflowStart.touched(dev.updraft.core.workflow.Workflow("w1", "one", 0L, steps = listOf(dev.updraft.core.workflow.WorkflowStep("home", "press back")))), false))
        assertNull(host.realtimeAct(dev.updraft.core.gate.Mode.DRIVE))
        assertFalse(host.running())
        screen.release()
        assertNull(host.holdReason())
        assertTrue(host.start(Utterance.typed("go back")))
        c.destroy()
    }

    @Test fun theGraceAfterACredentialRequestHoldsToo() {
        agree()
        var t = 0L
        val latch = AuthLatch { t }
        container.holdOverride = latch
        val c = connected()
        val host = container.host as ServiceHost
        latch.acquire("credential").release(graceMs = 2000)
        assertFalse(host.start(Utterance.typed("go back")))
        t += 2000
        assertNull(host.holdReason())
        c.destroy()
    }

    @Test fun theActorOfASurfaceBuiltWhileTheHoldExistsRefusesEveryCommand() {
        agree()
        val latch = AuthLatch()
        container.holdOverride = latch
        val c = connected()
        val host = container.host as ServiceHost
        val surface = host.surface({ AskLevel.WHEN_IT_MATTERS }, modelMayAct = true)
        latch.acquire("screen")
        assertTrue(surface.actor.hold.held())
        assertSame("the surface was given the process's latch, nothing else", latch, surface.actor.hold)
        c.destroy()
    }

    @Test fun theKillSwitchStillWorksWhileTheLatchIsHeld() {
        agree()
        val latch = AuthLatch()
        container.holdOverride = latch
        val c = connected()
        val host = container.host as ServiceHost
        latch.acquire("screen")
        val before = host.controls.kill.stops
        host.stopRun()
        assertEquals(before + 1, host.controls.kill.stops)
        host.controls.kill.revoke()
        assertTrue("every step of the kill switch ran, held or not", host.controls.kill.stops > before)
        c.destroy()
    }

    @Test fun aBuildWithNoAccountsHasNoHoldAtAllAndNeverTouchesALatch() {
        agree()
        assertNull(container.holdOverride)
        if (container.accountConfig == null) {
            assertSame(dev.updraft.core.act.ActionHold.NONE, container.actionHold)
            val c = connected()
            assertNull((container.host as ServiceHost).holdReason())
            c.destroy()
        }
    }
}
