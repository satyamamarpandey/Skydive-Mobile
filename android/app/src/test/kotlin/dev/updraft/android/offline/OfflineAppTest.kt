package dev.updraft.android.offline

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.UpdraftApplication
import dev.updraft.core.offline.EvalSuite
import dev.updraft.core.offline.OfflineRole
import dev.updraft.core.offline.PackManifest
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A15 in the built app: the assets, the lock file that pins nothing, and a runtime that is not there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineAppTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication

    @Test fun thisBuildHoldsNoOnDeviceRuntimeAndTheDependencyListSaysTheSame() {
        assertFalse(OnDeviceRuntimes.AVAILABLE)
        assertFalse(OnDeviceRuntimes.NONE.available)
        val allowed = File(System.getProperty("updraft.repoRoot") ?: "..", "android/gradle/allowed-deps.txt").readText()
        assertFalse("flipping AVAILABLE needs the runtime on the list (spec 1.3) and in this test", allowed.contains("litertlm") || allowed.contains("onnxruntime"))
    }

    @Test fun theSettingIsHiddenInTheBuiltApp() {
        assertFalse(app.container.offline.visible)
        assertNull(app.container.offline.modelStream())
        runBlocking { assertEquals(OfflineRole.NONE, app.container.offline.role()) }
    }

    @Test fun theLockFileInTheAssetsPinsNoPack() {
        val text = dev.updraft.android.voice.AssetWakeModels(app).lock()
        assertTrue(PackManifest.parse(text).packs.isEmpty())
    }

    @Test fun theEvaluationSuiteAndTheRecordedScreensAreInTheAssets() {
        val a = AssetEval(app).load()
        assertNotNull(a)
        val tasks = EvalSuite.parse(a!!.tasksJson)!!
        assertEquals(40, tasks.size)
        assertEquals("the assets hold the same suite as the repository", evalText, a.tasksJson)
        for (t in tasks) assertNotNull(t.screen, a.screens.screen(t.screen))
    }

    @Test fun aScreenIdThatIsAPathIsNotRead() {
        assertNull(AssetEval(app).load()!!.screens.screen("../context"))
        assertNull(AssetEval(app).load()!!.screens.screen("no-such"))
    }

    @Test fun theRecordLivesInAPrivateFileAndTheSlotIsEmptyAtFirst() {
        val f = File(app.noBackupFilesDir, "offline-eval.json")
        assertFalse(f.exists())
        val slot = FileRecordSlot(dev.updraft.android.data.FileTextStore(f))
        assertNull(slot.read())
        slot.write("{}")
        assertEquals("{}", slot.read())
        slot.delete()
        assertNull(slot.read())
    }
}
