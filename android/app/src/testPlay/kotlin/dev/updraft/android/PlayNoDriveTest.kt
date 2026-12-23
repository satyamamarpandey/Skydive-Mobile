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

    @Test fun theSettingsScreenOffersTheActingModeDryRunAndGuideAndNoModelPlannedDrive() {
        val r = rig()
        val h = ComposeHarness { UpdraftApp(r.controller) }
        r.controller.navigate(Dest.Settings)
        h.idle()
        assertNotNull(h.nodes().firstOrNull { it.label()?.startsWith("Do what I say") == true })
        assertNotNull(h.nodes().firstOrNull { it.label()?.startsWith("Dry-run") == true })
        assertNotNull(h.nodes().firstOrNull { it.label()?.startsWith("Guide") == true })
        assertEquals("nothing here is called Drive: no model plans here", null, h.nodes().firstOrNull { it.label()?.startsWith("Drive") == true })
        assertFalse(h.texts().any { it.startsWith("Drive") })
        assertEquals(listOf(Mode.DRIVE, Mode.DRY_RUN, Mode.GUIDE), r.controller.availableModes)
    }

    @Test fun theStoredDriveIsTheActingModeWhichActsOnThePersonsWordsAndIsNamedForThat() {
        val r = rig()
        assertEquals(Mode.DRIVE, r.controller.settings.mode)
        assertEquals("Do what I say", r.controller.modeLabel(Mode.DRIVE))
        assertFalse("the words never promise a model that acts", r.controller.modeDetail(Mode.DRIVE).contains("plan", ignoreCase = true))
        r.controller.setMode(Mode.DRY_RUN)
        assertTrue(r.settingsStore.text.orEmpty().contains("\"dry-run\""))
        r.controller.setMode(Mode.DRIVE)
        assertTrue(r.settingsStore.text.orEmpty().contains("\"drive\""))
    }

    @Test fun theContainerWiresTheFlagFromTheFlavor() {
        assertFalse(Flavor.MODEL_PLANNED_DRIVE)
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        assertFalse(AppContainer(ctx).env().modelPlannedDrive)
    }

    @Test fun noModelPlannedDriveClassIsInThePlayFlavorAndTheScreensNameTheActingModeOnlyThroughItsWords() {
        val play = File("src/play").walkTopDown().filter { it.extension == "kt" }.toList()
        for (f in play) assertFalse(f.name, f.readText().contains("ModelDriveSession.create") || f.readText().contains("modelDrives = true") || f.readText().contains("modelMayAct = true"))
        assertFalse(File("src/play").walkTopDown().any { it.name == "ModelDriveSession.kt" })
        assertTrue(File("src/full/kotlin/dev/updraft/android/service/ModelDriveSession.kt").exists())
        val ui = File("src/main/kotlin/dev/updraft/android/ui").walkTopDown().filter { it.extension == "kt" }
        for (f in ui) assertTrue(f.name, !f.readText().contains("Mode.DRIVE"))
        for (f in ui) assertTrue(f.name, !f.readText().contains("modelDrives"))
        assertTrue(File("src/play/kotlin/dev/updraft/android/Flavor.kt").readText().contains("MODEL_PLANNED_DRIVE: Boolean = false"))
    }
}
