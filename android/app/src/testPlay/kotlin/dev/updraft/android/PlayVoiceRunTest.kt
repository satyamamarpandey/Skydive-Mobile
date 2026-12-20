package dev.updraft.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `play`: the run entry builds a standard session; nothing in this flavor can let the model's output reach the executor, whatever the voice or the ask box says. */
class PlayVoiceRunTest {
    @Test fun thePlayFactoryBuildsAStandardSessionWithAnActionlessSurface() {
        val src = File("src/play/kotlin/dev/updraft/android/service/RunSessions.kt").readText()
        assertTrue(src.contains("modelMayAct = false"))
        assertTrue(src.contains("standardSession"))
        assertFalse(src.contains("ModelDriveSession"))
        assertEquals("dev.updraft.android.service.RunSessions", Class.forName("dev.updraft.android.service.RunSessions").name)
    }

    @Test fun thereIsNoModelDriveClassInThePlayFlavorAtAll() {
        val missing = try { Class.forName("dev.updraft.android.service.ModelDriveSession"); false } catch (_: ClassNotFoundException) { true }
        assertTrue(missing)
    }
}
