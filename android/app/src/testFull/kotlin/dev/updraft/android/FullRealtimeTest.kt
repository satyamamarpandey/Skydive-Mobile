package dev.updraft.android

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `full`: a live conversation may carry the `act` tool (through the same gates), and the container says so. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FullRealtimeTest {
    @Test fun theFullContainersLiveHostMayDeclareAct() {
        val app = ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication
        assertTrue(Flavor.MODEL_PLANNED_DRIVE)
        assertTrue(app.container.realtime.canAct)
    }
}
