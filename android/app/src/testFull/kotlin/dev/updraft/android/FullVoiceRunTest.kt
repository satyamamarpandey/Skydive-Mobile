package dev.updraft.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** `full`: the run entry of the host builds a `ModelDriveSession` (and only here); the ask box and the microphone reach it through `HostLink.start`. */
class FullVoiceRunTest {
    @Test fun theFullFactoryBuildsAModelDriveSessionWithAModelMayActSurface() {
        val src = File("src/full/kotlin/dev/updraft/android/service/RunSessions.kt").readText()
        assertTrue(src.contains("modelMayAct = true"))
        assertTrue(src.contains("ModelDriveSession.create"))
        assertEquals("dev.updraft.android.service.RunSessions", Class.forName("dev.updraft.android.service.RunSessions").name)
    }

    @Test fun theFullFlavorHasTheClassTheRunEntryNeeds() {
        assertEquals("dev.updraft.android.service.ModelDriveSession", Class.forName("dev.updraft.android.service.ModelDriveSession").name)
    }
}
