package dev.updraft.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FullFlavorTest {
    @Test
    fun fullFlavorMayPlanDriveWithAModel() {
        assertEquals("full", Flavor.NAME)
        assertEquals("full", BuildConfig.FLAVOR)
        assertTrue(Flavor.MODEL_PLANNED_DRIVE)
    }
}
