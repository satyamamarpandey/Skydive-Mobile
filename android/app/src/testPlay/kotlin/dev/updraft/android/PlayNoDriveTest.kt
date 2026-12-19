package dev.updraft.android

import dev.updraft.android.model.Dest
import dev.updraft.android.ui.ComposeHarness
import dev.updraft.android.ui.ComposeHarness.Companion.label
import dev.updraft.android.ui.UpdraftApp
import dev.updraft.core.gate.Mode
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** docs/NATIVE-APPS-SPEC.md N6 and 7.7: the `play` flavor offers no model-planned Drive anywhere in the app shell. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = ComposeHarness.PHONE)
class PlayNoDriveTest {
    private fun rig(settings: String = """{"schema":1,"onboarded":true,"mode":"drive"}""") =
        Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore(settings), modelPlannedDrive = Flavor.MODEL_PLANNED_DRIVE)

    @Test fun theSettingsScreenOffersDryRunAndGuideOnly() {
        val r = rig()
        val h = ComposeHarness { UpdraftApp(r.controller) }
        r.controller.navigate(Dest.Settings)
        h.idle()
        assertNotNull(h.nodes().firstOrNull { it.label()?.startsWith("Dry-run") == true })
        assertNotNull(h.nodes().firstOrNull { it.label()?.startsWith("Guide") == true })
        assertEquals(null, h.nodes().firstOrNull { it.label()?.startsWith("Drive") == true })
        assertFalse(h.texts().any { it.startsWith("Drive") })
        assertEquals(listOf(Mode.DRY_RUN, Mode.GUIDE), r.controller.availableModes)
    }

    @Test fun aSavedDriveModeBecomesADryRunAndDriveCannotBeSelected() {
        val r = rig()
        assertEquals(Mode.DRY_RUN, r.controller.settings.mode)
        r.controller.setMode(Mode.DRIVE)
        assertEquals(Mode.DRY_RUN, r.controller.settings.mode)
        r.controller.setTheme("dark")
        assertFalse(r.settingsStore.text.orEmpty().contains("\"drive\""))
        assertTrue(r.settingsStore.text.orEmpty().contains("\"dry-run\""))
    }

    @Test fun theContainerWiresTheFlagFromTheFlavor() {
        assertFalse(Flavor.MODEL_PLANNED_DRIVE)
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        assertFalse(AppContainer(ctx).env().modelPlannedDrive)
    }

    @Test fun noScreenOrControllerCodeNamesTheDriveModeOutsideTheFlagAndTheModeList() {
        val ui = File("src/main/kotlin/dev/updraft/android/ui").walkTopDown().filter { it.extension == "kt" }
        for (f in ui) assertTrue(f.name, !f.readText().contains("Mode.DRIVE"))
        assertTrue(File("src/play/kotlin/dev/updraft/android/Flavor.kt").readText().contains("MODEL_PLANNED_DRIVE: Boolean = false"))
    }
}
