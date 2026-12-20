package dev.updraft.android.voice

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.UpdraftApplication
import dev.updraft.core.wake.ModelLock
import dev.updraft.core.wake.WakeModelStatus
import dev.updraft.core.wake.WakeModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A11 on the phone: the lock file reaches the assets, says there is no model, and so the setting is absent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WakeAppTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication

    @Test fun theLockFileIsInTheAssetsAndListsNoModel() {
        val text = AssetWakeModels(app).lock()
        assertNotNull("the build copies models.lock.json into the assets", text)
        assertEquals(WakeModelStatus.Absent, WakeModels.status(AssetWakeModels(app)))
        assertEquals(setOf("wakeword", "vad", "whisper", "offline"), ModelLock.parse(text)!!.keys)
    }

    @Test fun aModelFileThatIsNotThereReadsAsNull() {
        assertNull(AssetWakeModels(app).read("wake/melspectrogram.onnx"))
    }

    @Test fun theRuntimeOffersNoWakeWordSetting() {
        assertFalse(app.container.voice.wakeAvailable)
        assertEquals("", app.container.voice.wakePhrase)
        app.container.voice.wakeChanged()
    }

    @Test fun thisBuildHasNoEngineSoEvenAReadyModelSetWouldNotShowTheSetting() {
        assertFalse(WakeEngines.AVAILABLE)
        assertNull(WakeEngines.create(dev.updraft.core.wake.WakeModelSet("x", f(), f(), f())))
        assertFalse(dev.updraft.core.wake.WakePolicy.settingVisible(WakeModelStatus.Ready(dev.updraft.core.wake.WakeModelSet("x", f(), f(), f())), WakeEngines.AVAILABLE))
    }

    private fun f() = dev.updraft.core.wake.ModelFile("a", "a".repeat(64))

    @Test fun theEnvironmentReadsTheScreenAndBatterySaverWithoutAPermission() {
        val e = AndroidWakeEnv(app)
        assertTrue(e.screenOn())
        assertFalse(e.locked())
        e.batterySaver() // answers; the value is the phone's
    }
}
