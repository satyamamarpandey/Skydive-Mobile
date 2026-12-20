package dev.updraft.android

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `play`: a live conversation can talk and explain; the `act` tool is not declared and nothing in this flavor builds the class that would carry it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayRealtimeTest {
    @Test fun thePlayContainersLiveHostNeverDeclaresAct() {
        val app = ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication
        assertFalse(Flavor.MODEL_PLANNED_DRIVE)
        assertFalse(app.container.realtime.canAct)
    }

    @Test fun thePlayFlavorHasNoPathFromTheRealtimeModelToTheExecutor() {
        val host = File("src/main/kotlin/dev/updraft/android/realtime/RealtimeHost.kt").readText()
        assertTrue(host.contains("actAllowedByFlavor && liveAct != null"))
        assertFalse(File("src/play").walkTopDown().filter { it.isFile }.any { it.readText().contains("realtimeAct") || it.readText().contains("AgentActRunner") })
    }
}
