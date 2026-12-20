package dev.updraft.android.review

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.UpdraftAccessibilityService
import dev.updraft.android.UpdraftApplication
import dev.updraft.android.service.ServiceHost
import dev.updraft.android.service.ServiceState
import dev.updraft.core.kill.VolumeKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Section 16 rule 6: a live conversation is a state in which a model may act at any moment, so the service is Running for as long as it lasts. Before
 * this the service stayed Dormant: the volume keys were not even asked for, and no "Stop" notification was up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReviewA15LiveKillTest {
    private val container get() = (ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication).container

    @Test fun whileALiveConversationIsOnTheVolumeKeysStopIt() {
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        val host = container.host as ServiceHost
        assertEquals(ServiceState.DORMANT, host.core.state)
        assertFalse(host.controls.running())

        host.liveState(true)
        assertEquals(ServiceState.RUNNING, host.core.state)
        assertTrue(host.controls.running())
        val before = host.controls.kill.stops
        host.controls.keys.onKey(VolumeKeys.DOWN, down = true, repeat = 0, timeMs = 1_000, running = host.controls.running())
        host.controls.keys.onKey(VolumeKeys.DOWN, down = true, repeat = 0, timeMs = 1_200, running = host.controls.running())
        assertEquals(before + 1, host.controls.kill.stops)
        // A touch while the model only talks does not pause (a pause would end the conversation): it pauses only while commands are carried out.
        assertFalse(host.controls.touch.onOutside(5_000))

        host.liveState(false)
        assertEquals(ServiceState.DORMANT, host.core.state)
        c.destroy()
    }

    @Test fun switchingTheAgentOffLeavesNothingRunning() {
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        val host = container.host as ServiceHost
        host.liveState(true)
        host.controls.off()
        assertEquals(ServiceState.DORMANT, host.core.state)
        c.destroy()
    }
}
