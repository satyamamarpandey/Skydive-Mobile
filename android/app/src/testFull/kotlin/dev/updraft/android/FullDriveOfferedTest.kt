package dev.updraft.android

import dev.updraft.android.model.Dest
import dev.updraft.android.ui.ComposeHarness
import dev.updraft.android.ui.ComposeHarness.Companion.label
import dev.updraft.android.ui.UpdraftApp
import dev.updraft.core.gate.Mode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The `full` flavor offers Drive, next to the two modes that exist everywhere. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = ComposeHarness.PHONE)
class FullDriveOfferedTest {
    @Test fun theSettingsScreenOffersAllThreeModes() {
        val r = Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}"""), modelPlannedDrive = Flavor.MODEL_PLANNED_DRIVE)
        val h = ComposeHarness { UpdraftApp(r.controller) }
        r.controller.navigate(Dest.Settings)
        h.idle()
        for (m in listOf("Dry-run", "Drive", "Guide")) assertNotNull(m, h.nodes().firstOrNull { it.label()?.startsWith(m) == true })
        r.controller.setMode(Mode.DRIVE)
        assertEquals(Mode.DRIVE, r.controller.settings.mode)
    }
}
