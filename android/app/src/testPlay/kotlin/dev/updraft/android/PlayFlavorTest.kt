package dev.updraft.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PlayFlavorTest {
    @Test
    fun playFlavorHasNoModelPlannedDrive() {
        assertEquals("play", Flavor.NAME)
        assertEquals("play", BuildConfig.FLAVOR)
        assertFalse(Flavor.MODEL_PLANNED_DRIVE)
    }
}
